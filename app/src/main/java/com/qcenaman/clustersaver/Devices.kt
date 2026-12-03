package com.qcenaman.clustersaver

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.qcenaman.clustersaver.core.Go
import com.qcenaman.clustersaver.core.Known
import com.qcenaman.clustersaver.core.ModelProfile
import com.qcenaman.clustersaver.core.Plan
import com.qcenaman.clustersaver.core.Roster
import com.qcenaman.clustersaver.core.Scripts
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * Every device that runs ClusterSaver on this Wi-Fi, and who is host and who are workers. The list and the
 * plan are kept on every device and shared all the time, so Start cluster works from any of them.
 */
object Devices {
    private const val LIST_EVERY = 5 // ticks of 3 s
    private const val SAVE_EVERY = 20 // one minute
    private const val STOP_WAIT_MS = 120_000L

    @Volatile var known: List<Known> = emptyList()
        private set
    @Volatile var plan: Plan = Plan.EMPTY
        private set
    /** Told on the main thread when the list or the plan changed. */
    @Volatile var listener: (() -> Unit)? = null

    @Volatile private var forgotten: Map<String, Long> = emptyMap()
    @Volatile private var lastGo = 0L
    @Volatile private var lastStop = 0L
    @Volatile private var lastSig = ""
    @Volatile private var ticks = 0
    @Volatile private var modelsSent = -1L
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val out = Executors.newSingleThreadExecutor()

    @Synchronized
    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        forgotten = Roster.parseForgotten(Prefs.forgotten(app))
        known = Roster.decodeList(Prefs.roster(app))
        plan = Roster.decodePlan(Prefs.plan(app)) ?: Plan.EMPTY
    }

    private val ready: Boolean get() = ::app.isInitialized

    fun myId(): String = Prefs.deviceId(app)

    fun nameOf(id: String): String = known.firstOrNull { it.id == id }?.name ?: id

    fun ipOf(id: String): String? = known.firstOrNull { it.id == id }?.ip

    /** This device as the others see it. */
    private fun self(): Known? {
        val ip = Net.localIp() ?: return null
        val cfg = Prefs.config(app)
        return Known(
            myId(), cfg.name, ip, cfg.rpcPort, maxOf(Bench.lastGbps, Prefs.bestGbps(app)),
            Net.freeMb(app), Net.totalMb(app), Cluster.state.name + if (KillAll.active) "+K" else "",
            System.currentTimeMillis(),
        )
    }

    /** Every 3 s from the service: say we're here; every 15 s also the whole list and the plan. */
    fun tick() {
        if (!ready) return
        val me = self()
        if (me != null) {
            synchronized(this) { known = Roster.merge(known, me, emptyMap()) }
            Discovery.sendText(Roster.encodePresence(me, plan.version))
        }
        val n = ++ticks
        val models = Prefs.profilesVersion(app)
        if (n % LIST_EVERY == 0 || models != modelsSent) {
            sendAll(Roster.encodeList(known))
            if (plan.version > 0) sendAll(Roster.encodePlan(plan))
            if (models > 0) sendAll(Roster.encodeModels(models, Prefs.profiles(app)))
            modelsSent = models
        }
        if (n % SAVE_EVERY == 0) save()
        changed()
    }

    // ---- heard on the Wi-Fi (discovery thread) ----

    fun onPresence(k: Known, theirPlan: Long, from: InetAddress) {
        if (!ready || k.id == myId()) return
        val isNew: Boolean
        synchronized(this) {
            isNew = known.none { it.id == k.id && it.ip == k.ip && it.name == k.name }
            known = Roster.merge(known, k, forgotten)
        }
        if (isNew) save()
        // A device holding an older plan (just switched on, or missed an update) gets ours straight away.
        if (theirPlan < plan.version) Discovery.sendTo(Roster.encodePlan(plan), from)
        changed()
    }

    fun onList(list: List<Known>) {
        if (!ready) return
        val me = myId()
        synchronized(this) { list.filter { it.id != me }.forEach { known = Roster.merge(known, it, forgotten) } }
        changed()
    }

    fun onPlan(p: Plan) {
        if (!ready) return
        synchronized(this) {
            if (p.version <= plan.version) return
            plan = p
        }
        save()
        changed()
    }

    /** The model list from another device: the most recently changed list is the one every device keeps. */
    fun onModels(version: Long, list: List<ModelProfile>) {
        if (!ready || list.isEmpty()) return
        synchronized(this) {
            if (version <= Prefs.profilesVersion(app)) return
            val old = Prefs.profiles(app)
            val selected = old.getOrNull(Prefs.selectedProfile(app))
            Prefs.saveProfiles(app, list, version)
            modelsSent = version
            val i = list.indexOfFirst { it.url == selected?.url || it.name == selected?.name }
            Prefs.setSelectedProfile(app, if (i >= 0) i else 0)
        }
        Cluster.configChanged()
    }

    fun onForget(id: String, stamp: Long) {
        if (!ready || id == myId()) return
        synchronized(this) {
            if ((forgotten[id] ?: -1L) >= stamp) return
            forgotten = forgotten + (id to stamp)
            known = known.filter { !(it.id == id && it.seenMs <= stamp) }
        }
        save()
        changed()
    }

    // ---- picked on this device ----

    fun setHost(id: String, on: Boolean) = edit { it.withHost(id, on, Roster.nextVersion(it, System.currentTimeMillis())) }

    fun setWorker(id: String, on: Boolean) = edit { it.withWorker(id, on, Roster.nextVersion(it, System.currentTimeMillis())) }

    /** Remote command: a whole new plan (null keeps that part). */
    fun setPlan(hostId: String?, workerIds: Set<String>?) = edit {
        val host = hostId ?: it.hostId
        Plan(Roster.nextVersion(it, System.currentTimeMillis()), host, (workerIds ?: it.workerIds) - host)
    }

    private fun edit(f: (Plan) -> Plan) {
        if (!ready) return
        val p = synchronized(this) {
            val n = f(plan)
            if (n == plan) return
            plan = n
            n
        }
        save()
        out.execute { sendAll(Roster.encodePlan(p)) }
        changed()
    }

    /** Takes a device that is gone off every list (it comes back if it is still running ClusterSaver). */
    fun forget(id: String) {
        if (!ready || id == myId()) return
        val stamp = System.currentTimeMillis()
        onForget(id, stamp)
        edit { it.without(id, Roster.nextVersion(it, stamp)) }
        out.execute { sendAll(Roster.encodeForget(id, stamp)) }
    }

    /** Start cluster pressed here. Returns what is wrong, or null once every device was told. */
    fun go(profile: ModelProfile?): String? {
        if (!ready) return "Not ready yet"
        val p = plan
        if (p.hostId.isEmpty()) return "Tick Host on one device first"
        if (profile == null || !profile.url.startsWith("https://") || !Scripts.isValidModelFile(profile.file)) {
            return "Pick a model whose URL is https and ends in .gguf"
        }
        val g = Go(System.currentTimeMillis(), p, profile)
        Cluster.log(
            "Starting the cluster with ${profile.name}: host ${nameOf(p.hostId)}, workers " +
                p.workerIds.joinToString { nameOf(it) }.ifEmpty { "none" },
        )
        onGo(g)
        val text = Roster.encodeGo(g)
        out.execute { repeat(3) { sendAll(text); Thread.sleep(400) } }
        return null
    }

    /** Stop cluster pressed here: every device stops and lets its apps run again. */
    fun stopAll() {
        if (!ready) return
        val stamp = System.currentTimeMillis()
        onStop(stamp)
        val text = Roster.encodeStop(stamp)
        out.execute { repeat(3) { sendAll(text); Thread.sleep(400) } }
    }

    fun onGo(g: Go) {
        if (!ready) return
        synchronized(this) {
            if (g.stamp <= lastGo || !Roster.fresh(g.stamp, System.currentTimeMillis())) return
            lastGo = g.stamp
            if (g.plan.version >= plan.version) plan = g.plan
        }
        save()
        changed()
        val me = myId()
        val host = g.plan.isHost(me)
        if (!host && !g.plan.isWorker(me)) return
        Thread {
            runCatching { takePart(g, host) }.onFailure { Cluster.log("Couldn't join the cluster: ${it.message}") }
        }.apply { isDaemon = true; start() }
    }

    fun onStop(stamp: Long) {
        if (!ready) return
        synchronized(this) {
            if (stamp <= lastStop || !Roster.fresh(stamp, System.currentTimeMillis())) return
            lastStop = stamp
        }
        if (!Cluster.busy && !KillAll.active) return
        Cluster.log("Stop cluster")
        main.post {
            KillAll.stop(app)
            Cluster.stop()
        }
    }

    /** Kill all here first, then start in the part this device was given (the host waits for its workers). */
    private fun takePart(g: Go, host: Boolean) {
        val role = if (host) Role.HOST else Role.WORKER
        // Start pressed twice, or on two devices: already doing exactly this, so nothing is restarted.
        if (Cluster.runningAs(role, g.profile.url, if (host) g.plan.workerIds else null)) {
            Cluster.log("Already running as ${role.name.lowercase()} in this cluster")
            if (!KillAll.active) KillAll.start(app)
            return
        }
        if (Cluster.busy) {
            Cluster.log("New cluster start: stopping what runs here first")
            main.post { Cluster.stop() }
            // The stop waits for whatever start is still under way here, so give it time.
            val until = System.currentTimeMillis() + STOP_WAIT_MS
            while (Cluster.state != Cluster.State.IDLE && System.currentTimeMillis() < until) Thread.sleep(500)
            if (Cluster.state != Cluster.State.IDLE) {
                Cluster.log("Couldn't stop the previous run here; press Stop cluster, then Start cluster again")
                return
            }
        }
        val cfg = Prefs.config(app)
        if (cfg.role != role) {
            Prefs.saveConfig(app, cfg.copy(role = role))
            Cluster.configChanged()
        }
        if (host) useProfile(g.profile)
        if (!ShizukuShell.granted()) {
            Cluster.log("Picked as ${role.name.lowercase()}, but Shizuku isn't running here: start it, then press Start cluster again")
            return
        }
        Cluster.log("Picked as ${role.name.lowercase()} for the cluster")
        if (!KillAll.active) {
            KillAll.start(app)
            Thread.sleep(4000)
        }
        main.post { Cluster.start(if (host) g.profile else null, if (host) g.plan.workerIds else null) }
    }

    /** The host keeps the model it was started with as its selected profile. */
    private fun useProfile(p: ModelProfile) {
        val list = Prefs.profiles(app)
        val i = list.indexOfFirst { it.url == p.url || it.name == p.name }
        if (i >= 0) list[i] = p else list.add(p)
        Prefs.saveProfiles(app, list)
        Prefs.setSelectedProfile(app, if (i >= 0) i else list.size - 1)
        Cluster.configChanged()
    }

    /** Broadcast, and straight to every known device as well for routers that drop broadcasts. */
    private fun sendAll(text: String) {
        Discovery.sendText(text)
        val me = myId()
        known.filter { it.id != me }.map { it.ip }.distinct().forEach { ip ->
            runCatching { Discovery.sendTo(text, InetAddress.getByName(ip)) }
        }
    }

    private fun save() {
        if (!ready) return
        Prefs.setRoster(app, Roster.encodeList(known))
        Prefs.setPlan(app, Roster.encodePlan(plan))
        Prefs.setForgotten(app, Roster.encodeForgotten(forgotten))
    }

    /** Tells the screen only when something it shows changed. */
    private fun changed() {
        val now = System.currentTimeMillis()
        val sig = known.sortedBy { it.id }.joinToString(";") {
            "${it.id},${it.name},${it.ip},${Roster.online(it, now)},${it.state},${(it.speed * 10).toInt()},${it.freeMb / 256}"
        } + "|" + Roster.encodePlan(plan)
        if (sig == lastSig) return
        lastSig = sig
        main.post { listener?.invoke() }
    }
}
