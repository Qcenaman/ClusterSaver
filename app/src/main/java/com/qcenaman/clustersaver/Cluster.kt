package com.qcenaman.clustersaver

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.qcenaman.clustersaver.core.Announcement
import com.qcenaman.clustersaver.core.BenchCard
import com.qcenaman.clustersaver.core.ChatApi
import com.qcenaman.clustersaver.core.HostPick
import com.qcenaman.clustersaver.core.Cores
import com.qcenaman.clustersaver.core.Held
import com.qcenaman.clustersaver.core.Member
import com.qcenaman.clustersaver.core.ModelProfile
import com.qcenaman.clustersaver.core.Paired
import com.qcenaman.clustersaver.core.PeerSeen
import com.qcenaman.clustersaver.core.Planner
import com.qcenaman.clustersaver.core.Scripts
import com.qcenaman.clustersaver.core.Share
import com.qcenaman.clustersaver.core.SplitView
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The app's brain: one per process. Drives llama.cpp (as shell, through Shizuku), freezing, discovery and the host watchdog. */
object Cluster {
    enum class State(val label: String) {
        IDLE("Idle"),
        SETTING_UP("Installing llama.cpp…"),
        STARTING("Starting…"),
        WORKER_RUNNING("Worker running"),
        PREPARING_MODEL("Getting the model ready…"),
        LOADING("Loading the model across devices…"),
        SERVING("Model running"),
        FAILED("Stopped with an error"),
        STOPPING("Stopping…"),
    }

    data class Peer(val ann: Announcement, val lastSeenMs: Long)

    private const val PEER_TIMEOUT_MS = 20_000L
    private const val MAX_RESTARTS = 3
    private const val HOST_FRESH_MS = 15_000L
    private const val HEALTH_EVERY_TICKS = 12 // one minute
    private const val AWAIT_WORKERS_MS = 180_000L

    @Volatile var state = State.IDLE
        private set
    @Volatile var listener: (() -> Unit)? = null
    /** Told when a remote command changed the saved settings, so an open screen shows them. */
    @Volatile var configListener: (() -> Unit)? = null
    @Volatile var activeEndpoints: List<String> = emptyList()
        private set

    /** Workers heard from, filed under their device ID (their address for v0.1 workers). */
    val peers = ConcurrentHashMap<String, Peer>()

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val lines = ArrayDeque<String>()

    @Volatile private var role = Role.WORKER
    @Volatile private var model: ModelProfile? = null
    @Volatile private var modelBytes = 0L
    @Volatile private var modelPath = ""
    @Volatile private var loadingSince = 0L
    @Volatile private var healthFails = 0
    @Volatile private var restarts = 0
    @Volatile private var rpcMisses = 0
    /** Worker: the rpc-server process is up (it may be too busy to answer a connection while the host loads). */
    @Volatile private var rpcUp = false
    @Volatile private var busyNoted = false
    @Volatile private var restartPending = false
    @Volatile private var paired: List<Paired> = emptyList()
    @Volatile private var hostAddr: InetAddress? = null
    @Volatile private var hostSeenMs = 0L
    @Volatile private var ticks = 0
    @Volatile private var throttled = false
    @Volatile private var shares: List<Share> = emptyList()
    /** Host started by Start cluster: the device IDs of the workers that were picked (null = any worker heard). */
    @Volatile private var planned: Set<String>? = null
    @Volatile private var pendingSplit: Pair<String, Map<String, Long>>? = null

    /** Already running in this part of this cluster: a second Start cluster for the same thing changes nothing. */
    fun runningAs(r: Role, modelUrl: String?, workers: Set<String>?): Boolean =
        busy && role == r && (r == Role.WORKER || (model?.url == modelUrl && planned == workers))

    /** Host: how the model is spread over the devices, as text bars. */
    @Volatile var splitText = ""
        private set

    /** Worker: memory the local rpc-server holds right now (mostly its part of the model). */
    @Volatile var heldMb = 0L
        private set

    fun init(ctx: Context) {
        if (!::app.isInitialized) {
            app = ctx.applicationContext
            role = Prefs.config(app).role
            paired = Prefs.paired(app)
            Bench.apkPath = app.applicationInfo.sourceDir
            Thread {
                runCatching { Llama.check() }
                // Red Magic ships with logging suppressed (log.tag=S) and puts it back at every boot.
                if (ShizukuShell.granted()) runCatching { ShizukuShell.exec(Scripts.LOGGING_ON) }
                notifyUi()
            }.apply { isDaemon = true; start() }
            // First thing on the work queue, before any start: undo what a run that ended in a crash or a
            // force-close left behind (servers still holding memory, frozen apps).
            io.execute { cleanUpLeftovers() }
        }
    }

    val busy: Boolean get() = state != State.IDLE && state != State.FAILED

    /** True while apps an earlier run left frozen are being put back: the service doesn't close before that's done. */
    @Volatile var cleaning = true
        private set

    private fun cleanUpLeftovers() {
        try {
            // Shizuku's connection arrives a moment after the app starts.
            repeat(20) { if (!ShizukuShell.granted()) Thread.sleep(500) }
            if (busy || KillAll.active || !ShizukuShell.granted()) return
            runCatching { ShizukuShell.exec(Scripts.stopAll()) }
            val unfrozen = KillAll.unfreeze(app)
            if (unfrozen > 0) log("Switched $unfrozen apps back on that the last run left frozen")
            if (Prefs.frozen(app).isNotEmpty()) restoreApps() else ChargeCheck.run(app)
        } finally {
            cleaning = false
        }
    }

    /**
     * Quit: everything back as it was before ClusterSaver ran. The run is stopped, Kill all is off, frozen apps
     * are back on, the llama.cpp servers are gone and the other devices drop this one from their list.
     * Blocks until done, so call it off the main thread.
     */
    fun shutdown() {
        if (busy) {
            main.post { stop() }
            // stop() does its work on the work queue: wait for it there (a model unload can take a while).
            Thread.sleep(300)
            runCatching { io.submit {}.get(90, TimeUnit.SECONDS) }
        }
        KillAll.stop(app)
        if (ShizukuShell.granted()) runCatching { ShizukuShell.exec(Scripts.stopAll()) }
        KillAll.unfreeze(app)
        restoreApps()
        runCatching { Discovery.sendLeaving(app) }
        log("ClusterSaver closed")
    }

    fun log(msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lines) {
            lines.addLast("$t  $msg")
            while (lines.size > 200) lines.removeFirst()
        }
        notifyUi()
    }

    fun logText(): String = synchronized(lines) { lines.joinToString("\n") }

    private fun notifyUi() {
        main.post { listener?.invoke() }
    }

    fun configChanged() {
        main.post { configListener?.invoke() }
    }

    private fun set(s: State) {
        state = s
        notifyUi()
        if (::app.isInitialized) ClusterService.update(app)
    }

    private fun gbps(v: Double): String = if (v > 0) String.format(Locale.US, "%.1f GB/s", v) else "speed unknown"

    // ---- user actions ----

    fun setup() {
        if (busy) { log("Stop the cluster first"); return }
        set(State.SETTING_UP)
        io.execute {
            runCatching { Llama.ensure(app, force = true) }.onFailure { log("Installing llama.cpp failed: ${it.message}") }
            main.post { if (state == State.SETTING_UP) set(State.IDLE) }
        }
    }

    fun start(profile: ModelProfile?, workers: Set<String>? = null) {
        if (busy) return
        val cfg = Prefs.config(app)
        role = cfg.role
        if (!ShizukuShell.granted()) {
            log("Start Shizuku and allow ClusterSaver in it first: llama.cpp runs through it")
            return
        }
        if (role == Role.HOST) {
            if (profile == null || !Scripts.isValidModelFile(profile.file)) {
                log("Pick a model profile whose URL ends in .gguf")
                return
            }
            model = profile
        }
        restarts = 0
        rpcMisses = 0
        restartPending = false
        throttled = false
        hostAddr = null
        ticks = 0
        splitText = ""
        heldMb = 0
        activeEndpoints = emptyList()
        planned = if (role == Role.HOST) workers else null
        set(State.STARTING)
        ClusterService.start(app)
        // Picked as host by hand: check, while the workers are listening, whether one of them would host better.
        if (role == Role.HOST && workers == null) compare()
        io.execute {
            // Measured first, before the freezer is busy, and never below this device's best so far.
            Bench.remember(Prefs.bestGbps(app))
            val speed = Bench.fresh()
            Prefs.setBestGbps(app, speed)
            if (cfg.freeze) {
                val n = runCatching { Freezer.freeze(app, cfg) }.getOrElse { log("Freezing failed: ${it.message}"); 0 }
                if (n > 0) log("Froze $n apps")
            }
            if (Freezer.unrestrictBattery(app)) log("Battery set to unrestricted for ClusterSaver")
            if (!Llama.ensure(app)) {
                main.post { fail("llama.cpp isn't installed on this device and couldn't be installed") }
                return@execute
            }
            log("Free memory: ${Net.freeMb(app)} of ${Net.totalMb(app)} MB, memory speed ${gbps(speed)}")
            val host = role == Role.HOST
            val script = Scripts.startRpc(if (host) "127.0.0.1" else "0.0.0.0", cfg.rpcPort, cfg.threads)
            main.post {
                if (!ShellRunner.run(if (host) "host-rpc" else "worker-rpc", script)) fail("Couldn't start rpc-server")
            }
        }
    }

    fun stop() {
        val wasWorker = role == Role.WORKER && state == State.WORKER_RUNNING
        if (state == State.IDLE) {
            io.execute { restoreApps() }
            return
        }
        set(State.STOPPING)
        io.execute {
            if (wasWorker) Discovery.sendLeaving(app)
            main.post { ShellRunner.run("stop", Scripts.stopAll()) }
            restoreApps()
            if (!KillAll.active) A11yGuard.clear()
            activeEndpoints = emptyList()
            hostAddr = null
            main.post {
                set(State.IDLE)
                log("Stopped")
                ClusterService.update(app)
            }
        }
    }

    fun restoreApps() {
        val n = runCatching { Freezer.restore(app) }.getOrElse { log("Restore failed: ${it.message}"); -1 }
        if (n > 0) log("Restored $n apps")
        ChargeCheck.run(app)
    }

    fun rebalance() {
        if (role != Role.HOST || model == null) return
        if (state == State.LOADING || state == State.SERVING || state == State.FAILED) {
            restarts = 0
            restart("rebalance requested")
        }
    }

    /** Host: remember a worker from its QR code. It is then asked directly, without waiting for a broadcast. */
    fun addPaired(p: Paired) {
        paired = paired.filter { it.id != p.id } + p
        Prefs.savePaired(app, paired)
        log("Paired with ${p.name} (${p.ip})")
    }

    fun forgetPaired() {
        paired = emptyList()
        Prefs.savePaired(app, paired)
        log("Forgot all paired workers")
    }

    // ---- best host ----

    private const val COMPARE_MS = 45_000L
    private val benchCards = ConcurrentHashMap<String, BenchCard>()
    @Volatile private var comparingUntil = 0L
    @Volatile private var hostAdvice = ""
    @Volatile private var betterHostNotice: String? = null

    val comparing: Boolean get() = System.currentTimeMillis() < comparingUntil

    private fun ownCard(fresh: Boolean): BenchCard? {
        val ip = Net.localIp() ?: return null
        val cfg = Prefs.config(app)
        val speed = if (fresh && state != State.LOADING && state != State.SERVING) Bench.fresh() else Bench.memGbps()
        return BenchCard(Prefs.deviceId(app), cfg.name, ip, Net.freeMb(app), Net.totalMb(app), speed, Bench.fastCores())
    }

    /**
     * Measures this device, asks every ClusterSaver device that is listening (started, or comparing too)
     * for its numbers, and ranks them all for hosting.
     */
    fun compare() {
        if (comparing) return
        ClusterService.start(app)
        benchCards.clear()
        hostAdvice = ""
        betterHostNotice = null
        comparingUntil = System.currentTimeMillis() + COMPARE_MS
        log("Comparing devices for ${COMPARE_MS / 1000} s to find the best host…")
        Thread {
            val own = ownCard(true)
            if (own == null) log("No Wi-Fi address: only devices on the same Wi-Fi can be compared")
            else benchCards[own.id] = own
            while (comparing) {
                Discovery.sendText(HostPick.REQUEST)
                own?.let { Discovery.sendText(it.encode()) }
                notifyUi()
                Thread.sleep(3000)
            }
            main.post { finishCompare() }
        }.start()
    }

    private fun finishCompare() {
        comparingUntil = 0
        val ownId = Prefs.deviceId(app)
        hostAdvice = HostPick.advice(benchCards.values, ownId)
        log("Best host check: $hostAdvice")
        val better = HostPick.better(benchCards.values, ownId)
        if (better != null && Prefs.config(app).role == Role.HOST) {
            betterHostNotice = "${better.name} looks better for hosting than this device:\n\n" +
                HostPick.table(benchCards.values, ownId) + "\n\nYou can keep this device as host; this is only a hint."
        }
        ClusterService.update(app)
        notifyUi()
    }

    /** Another device is comparing: send it this device's numbers. */
    fun onBenchRequest(from: InetAddress) {
        if (!::app.isInitialized) return
        Thread { ownCard(false)?.let { Discovery.sendTo(it.encode(), from) } }.start()
    }

    /** The first card per device counts, so memory given to a loading model doesn't lower a worker's rank. */
    fun onBenchCard(c: BenchCard) {
        if (comparing && benchCards.putIfAbsent(c.id, c) == null) notifyUi()
    }

    fun compareText(): String {
        if (!::app.isInitialized) return ""
        val table = HostPick.table(benchCards.values, Prefs.deviceId(app))
        return when {
            comparing -> "Comparing…\n$table"
            table.isEmpty() -> ""
            else -> "$table\n$hostAdvice"
        }
    }

    fun hostAdviceText(): String = hostAdvice

    /** Shown once on screen when a host was picked and another device would do better. */
    fun takeBetterHostNotice(): String? {
        val n = betterHostNotice
        betterHostNotice = null
        return n
    }

    private fun fail(msg: String) {
        log(msg)
        set(State.FAILED)
    }

    // ---- results and events ----

    fun onShellResult(tag: String, exit: Int, stdout: String, stderr: String) {
        val ok = exit == 0
        val tail = (stdout + "\n" + stderr).lines().filter { it.isNotBlank() }.takeLast(8).joinToString("\n")
        val cfg = Prefs.config(app)
        when (tag) {
            "worker-rpc" -> if (state == State.STARTING) {
                if (ok) {
                    rpcUp = true
                    busyNoted = false
                    set(State.WORKER_RUNNING)
                    log("Worker ready on port ${cfg.rpcPort}${runNote(stdout)}")
                    noteHealth(stdout)
                } else fail("rpc-server didn't start:\n$tail")
            }
            "worker-restart" -> log(if (ok) "rpc-server is back" else "rpc-server restart failed:\n$tail")
            "host-rpc" -> if (state == State.STARTING) {
                val m = model
                if (ok && m != null) {
                    set(State.PREPARING_MODEL)
                    log("Local rpc-server ready${runNote(stdout)}")
                    noteHealth(stdout)
                    io.execute { prepareModel(m) }
                } else fail("Local rpc-server didn't start:\n$tail")
            }
            "server" -> if (ok) {
                val kept = Scripts.parseValue(stdout, "OVERRIDE") == "on"
                log("llama-server is loading the model${runNote(stdout)}" +
                    if (kept) ", output layer kept on this device" else "")
            } else fail("llama-server didn't start:\n$tail")
            "server-log" -> log("Server log:\n$tail")
            "health" -> noteHealth(stdout)
            "split" -> noteSplit(stdout)
            else -> Unit
        }
    }

    private fun runNote(stdout: String): String {
        val t = Scripts.parseValue(stdout, "THREADS") ?: return ""
        val cpus = Scripts.parseValue(stdout, "CPUS")
        return " ($t threads" + (if (cpus.isNullOrBlank()) "" else ", cores $cpus") + ")"
    }

    /** Tells the user when Android moves llama.cpp to slow cores, and when it comes back. */
    private fun noteHealth(stdout: String) {
        Scripts.parseValue(stdout, "RSS")?.toLongOrNull()?.let { heldMb = it / 1024; notifyUi() }
        val group = Scripts.parseValue(stdout, "CGROUP") ?: return
        val cpus = Scripts.parseValue(stdout, "CPUS").orEmpty()
        val now = Cores.throttled(group)
        if (now == throttled) return
        throttled = now
        log(
            if (now) "Android moved llama.cpp to its slow-core group (cores $cpus), so this device now runs slower"
            else "llama.cpp is back on its normal cores ($cpus)"
        )
    }

    private fun deviceNames(): Map<String, String> = shares.associate { it.member.endpoint to it.member.name }

    /** What llama-server really allocated on each device, once the model is loaded. */
    private fun noteSplit(stdout: String) {
        val hostName = shares.firstOrNull { it.member.endpoint.startsWith(Planner.LOCAL_PREFIX) }?.member?.name
            ?: "${Prefs.config(app).name} (host)"
        val names = deviceNames()
        val held = SplitView.merge(SplitView.parse(stdout).map { Held(SplitView.label(it.name, names, hostName), it.mb) })
        if (held.isEmpty()) return
        splitText = "Loaded" + (SplitView.layers(stdout)?.let { " – $it" } ?: "") + ":\n" + SplitView.bars(held)
        notifyUi()
    }

    fun onAnnouncement(a: Announcement) {
        if (role != Role.HOST || a.ip == Net.localIp()) return
        val old = peers[a.key]
        peers[a.key] = Peer(a, System.currentTimeMillis())
        // The same address filed under an older key (the worker was updated and now sends an ID).
        peers.entries.removeIf { it.key != a.key && it.value.ann.endpoint == a.endpoint }
        when {
            old == null -> log("Found ${a.name} (${a.endpoint}, ${gbps(a.speed)})")
            old.ann.endpoint != a.endpoint -> log("${a.name} moved from ${old.ann.endpoint} to ${a.endpoint}")
        }
        val p = paired.firstOrNull { it.id == a.id }
        if (p != null && (p.ip != a.ip || p.port != a.port || p.name != a.name)) {
            paired = paired.map { if (it.id == a.id) Paired(a.id, a.name, a.ip, a.port) else it }
            Prefs.savePaired(app, paired)
        }
        notifyUi()
    }

    /** What this device broadcasts while it is a running worker. */
    fun ownAnnouncement(): Announcement? {
        if (!::app.isInitialized || state != State.WORKER_RUNNING) return null
        val cfg = Prefs.config(app)
        val ip = Net.localIp() ?: return null
        return Announcement(
            cfg.name, ip, cfg.rpcPort, Net.freeMb(app), cfg.sharePct,
            rpcUp, false, Prefs.deviceId(app), Bench.lastGbps,
        )
    }

    /** Worker: a host asked for us directly. Answer it, and remember it while it holds part of the model here. */
    fun onProbe(from: InetAddress, inUse: Boolean) {
        if (role != Role.WORKER) return
        if (inUse) {
            hostAddr = from
            hostSeenMs = System.currentTimeMillis()
        } else if (hostAddr == from) hostAddr = null
        ownAnnouncement()?.let { Discovery.sendTo(it.encode(), from) }
    }

    /**
     * Worker: the host to keep the Wi-Fi radio awake for. Phones doze the radio between packets and take
     * tens of milliseconds to wake it, on every token; a device that keeps sending stays awake.
     */
    fun keepAwakeTarget(): InetAddress? {
        val h = hostAddr ?: return null
        return if (state == State.WORKER_RUNNING && System.currentTimeMillis() - hostSeenMs < HOST_FRESH_MS) h else null
    }

    /** Host: addresses to ask directly (paired and known workers), and whether each is in the current run. */
    fun probeTargets(): List<Pair<String, Boolean>> {
        if (!::app.isInitialized || role != Role.HOST || !busy) return emptyList()
        val local = Net.localIp()
        val active = activeEndpoints.map { it.substringBefore(':') }.toSet()
        val picked = planned.orEmpty().mapNotNull { Devices.ipOf(it) }
        return (paired.map { it.ip } + peers.values.map { it.ann.ip } + picked)
            .distinct()
            .filter { it != local }
            .map { it to (it in active) }
    }

    // ---- host logic ----

    private fun currentMembers(): List<Member> {
        val cfg = Prefs.config(app)
        val now = System.currentTimeMillis()
        val local = Member("127.0.0.1:${cfg.rpcPort}", "${cfg.name} (host)", Net.freeMb(app), cfg.sharePct, Bench.lastGbps)
        val only = planned
        val others = peers.values
            .filter { it.ann.ready && !it.ann.leaving && now - it.lastSeenMs < PEER_TIMEOUT_MS }
            .filter { only == null || it.ann.id in only }
            .map { Member(it.ann.endpoint, it.ann.name, it.ann.freeMb, it.ann.sharePct, it.ann.speed) }
        return listOf(local) + others
    }

    /** Host, off the main thread: finds the model on this device, downloading it into the app's folder if needed. */
    private fun prepareModel(m: ModelProfile) {
        var found = Models.locate(app, m.file)
        if (found == null) {
            log("${m.file} isn't in Download: downloading it…")
            if (Models.download(app, m.url, m.file)) found = Models.locate(app, m.file)
        }
        if (found != null) planned?.let { awaitWorkers(it) }
        main.post {
            if (state != State.PREPARING_MODEL) return@post
            if (found == null) return@post fail("Model ${m.file} not found and couldn't be downloaded")
            modelPath = found.first
            modelBytes = found.second
            log("Model ready: ${found.first} (${found.second / 1_048_576} MB)")
            launch()
        }
    }

    /** Host started by Start cluster: wait until every picked worker is up before splitting the model. */
    private fun awaitWorkers(ids: Set<String>) {
        if (ids.isEmpty()) return
        val until = System.currentTimeMillis() + AWAIT_WORKERS_MS
        var noted = ""
        while (state == State.PREPARING_MODEL) {
            val now = System.currentTimeMillis()
            val missing = ids.filter { id ->
                peers[id]?.let { it.ann.ready && !it.ann.leaving && now - it.lastSeenMs < PEER_TIMEOUT_MS } != true
            }
            if (missing.isEmpty()) {
                log("All ${ids.size} worker(s) ready")
                return
            }
            val names = missing.joinToString { Devices.nameOf(it) }
            if (now > until) {
                log("Going ahead without: $names (not ready after ${AWAIT_WORKERS_MS / 1000} s)")
                return
            }
            if (names != noted) {
                log("Waiting for worker(s): $names")
                noted = names
            }
            Thread.sleep(2000)
        }
    }

    private fun launch() {
        val m = model ?: return fail("No model selected")
        val cfg = Prefs.config(app)
        val usable = Planner.select(currentMembers())
        val keep = Planner.hostKeepMb(modelBytes)
        val same = Planner.reuse(Prefs.lastSplit(app, m.file), usable, modelBytes, keep)
        // Picked by hand (Start cluster): every ticked worker gets a part.
        val shares = same ?: Planner.plan(usable, modelBytes, keep, useAll = planned != null)
        if (shares.isEmpty()) return fail("No device has enough free memory")
        if (same != null) log("Same split as the last run, so each worker loads its saved part instead of getting it over Wi-Fi")
        pendingSplit = m.file to shares.associate { it.member.name to it.mb }
        val leftOut = usable.size - shares.size
        log("Using ${shares.size} device(s): " +
            shares.joinToString { "${it.member.name} ${it.mb} MB (${gbps(it.member.speed)})" } +
            if (leftOut > 0) ". $leftOut slower device(s) not needed" else "")
        if (!Planner.fits(usable, modelBytes)) {
            log("Warning: ${Planner.totalUsableMb(usable)} MB usable for ${modelBytes / 1_048_576} MB of weights – it may not fit. Trying anyway.")
        }
        this.shares = shares
        splitText = "Planned (real numbers follow once loaded):\n" + SplitView.bars(shares.map { Held(it.member.name, it.mb) })
        activeEndpoints = shares.map { it.member.endpoint }
        loadingSince = System.currentTimeMillis()
        healthFails = 0
        set(State.LOADING)
        val script = Scripts.startServer(modelPath, activeEndpoints, shares.map { it.mb }, m.ctx, cfg.threads)
        if (!ShellRunner.run("server", script)) fail("Couldn't start llama-server")
    }

    private fun restart(reason: String) {
        if (restartPending) return
        restarts++
        if (restarts > MAX_RESTARTS) {
            fail("Restarted too many times ($reason). Check the devices, then tap Rebalance.")
            return
        }
        restartPending = true
        log("Reloading the model: $reason")
        set(State.LOADING)
        ShellRunner.run("kill-server", Scripts.stopServer())
        // Give workers time to free their memory and report it before re-planning.
        main.postDelayed({
            restartPending = false
            if (state == State.LOADING) launch()
        }, 10_000)
    }

    /** Called by the service every 5 s, off the main thread. */
    fun tick() {
        if (!::app.isInitialized) return
        val cfg = Prefs.config(app)
        val checkHealth = ++ticks % HEALTH_EVERY_TICKS == 0
        when (state) {
            State.WORKER_RUNNING -> {
                if (Net.portOpen("127.0.0.1", cfg.rpcPort)) {
                    rpcMisses = 0
                    rpcUp = true
                    busyNoted = false
                    if (checkHealth) main.post { ShellRunner.run("health", Scripts.health()) }
                } else if (++rpcMisses >= 3) {
                    rpcMisses = 0
                    // While the host sends weights the server doesn't answer new connections. Only a server
                    // that is really gone is restarted: restarting a busy one killed the model the host was loading.
                    if (rpcProcessAlive()) {
                        if (!busyNoted) log("rpc-server is busy serving the host; leaving it running")
                        busyNoted = true
                        return
                    }
                    rpcUp = false
                    busyNoted = false
                    log("rpc-server stopped – restarting it")
                    main.post { ShellRunner.run("worker-restart", Scripts.startRpc("0.0.0.0", cfg.rpcPort, cfg.threads)) }
                }
            }
            State.LOADING, State.SERVING -> if (!restartPending) {
                hostWatch()
                if (checkHealth && state == State.SERVING) main.post { ShellRunner.run("health", Scripts.health()) }
            }
            else -> Unit
        }
    }

    /** True unless Shizuku can confirm the rpc-server process is gone (when in doubt, don't kill a working server). */
    private fun rpcProcessAlive(): Boolean =
        runCatching { ShizukuShell.exec(Scripts.rpcAlive()).second.contains("ALIVE") }.getOrDefault(true)

    private fun hostWatch() {
        val now = System.currentTimeMillis()
        val seen = peers.values.associate { it.ann.endpoint to PeerSeen(it.ann.leaving, it.lastSeenMs) }
        val lost = Planner.lostMembers(activeEndpoints, seen, now, PEER_TIMEOUT_MS)
        if (lost.isNotEmpty()) {
            val names = lost.joinToString { ep -> peers.values.firstOrNull { it.ann.endpoint == ep }?.ann?.name ?: ep }
            main.post { restart("$names left the cluster or changed address") }
            return
        }
        val h = Net.health(Scripts.SERVER_PORT)
        if (state == State.LOADING) {
            if (h == 200) {
                restarts = 0
                main.post {
                    set(State.SERVING)
                    // Kept only once it really loaded, so a split that failed isn't tried again.
                    pendingSplit?.let { (file, split) -> Prefs.setLastSplit(app, file, split) }
                    log("Model loaded. Chat at ${serverUrl()}")
                    ShellRunner.run("split", Scripts.splitInfo())
                }
            } else if (h == -1 && now - loadingSince > 60_000) crashed()
        } else {
            if (h == 200) healthFails = 0 else if (++healthFails >= 3) crashed()
        }
    }

    private fun crashed() {
        healthFails = 0
        main.post {
            ShellRunner.run("server-log", Scripts.serverLogTail())
            restart("the server stopped responding")
        }
    }

    fun serverUrl(): String = "http://${Net.localIp() ?: "this-device"}:${Scripts.SERVER_PORT}"

    /** Where the Chat tab reaches the model: this device when it is the host, else the host using this worker. */
    fun chatServerUrl(): String? {
        if (!::app.isInitialized) return null
        if (role == Role.HOST) return "http://127.0.0.1:${Scripts.SERVER_PORT}"
        val h = hostAddr ?: return null
        return "http://${h.hostAddress}:${Scripts.SERVER_PORT}"
    }

    /** Host: the context size the model now loading or running was started with. */
    fun runningCtx(): Int? =
        if (role == Role.HOST && (state == State.LOADING || state == State.SERVING)) model?.ctx else null

    /** Host: load the running model again with a new context size. */
    fun setContext(ctx: Int) {
        val m = model ?: return
        if (role != Role.HOST) return
        val c = ChatApi.clampCtx(ctx)
        model = m.copy(ctx = c)
        if (state == State.LOADING || state == State.SERVING || state == State.FAILED) {
            restarts = 0
            restart("context size set to ${ChatApi.ctxLabel(c)}")
        }
    }

    fun peersSummary(): String {
        val now = System.currentTimeMillis()
        val seenIds = peers.values.map { it.ann.id }.toSet()
        val seen = peers.values.sortedBy { it.ann.name }.map { p ->
            val status = when {
                p.ann.leaving -> "left"
                now - p.lastSeenMs > PEER_TIMEOUT_MS -> "offline"
                !p.ann.ready -> "not ready"
                p.ann.endpoint in activeEndpoints -> "in use"
                else -> "ready"
            }
            val mark = if (paired.any { it.id == p.ann.id }) ", paired" else ""
            "• ${p.ann.name}  ${p.ann.ip}  ${p.ann.freeMb} MB free, share ${p.ann.sharePct}%, ${gbps(p.ann.speed)}$mark  – $status"
        }
        val waiting = paired.filter { it.id !in seenIds }.map { "• ${it.name}  ${it.ip}  – paired, not seen yet" }
        return (seen + waiting).joinToString("\n").ifEmpty { "No workers found yet" }
    }
}
