package com.qcenaman.clustersaver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.qcenaman.clustersaver.core.Remote
import com.qcenaman.clustersaver.core.RemoteCmd
import com.qcenaman.clustersaver.core.Roster
import com.qcenaman.clustersaver.core.Scripts
import com.qcenaman.clustersaver.core.StayPolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * Remote control for adb / MobileTokenSaver. The manifest only lets holders of DUMP (the shell) send to it:
 *   am broadcast -n com.qcenaman.clustersaver/.RemoteReceiver -a com.qcenaman.clustersaver.REMOTE --es cmd status
 * The answer is JSON in the broadcast's result data.
 */
class RemoteReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Remote.ACTION) return
        val app = ctx.applicationContext
        Cluster.init(app)
        Devices.init(app)
        val args = HashMap<String, String>()
        Remote.KEYS.forEach { k -> intent.getStringExtra(k)?.let { args[k] = it } }
        val cmd = Remote.parse(args)
        // Only what starts a run brings the service up; status, stop, restore and quit leave ClusterSaver closed.
        // Started this way it closes again by itself once the run is over.
        if (StayPolicy.needsService(cmd)) runCatching { ClusterService.start(app) }
        val out = runCatching { handle(app, cmd) }
            .getOrElse { fail("${it.javaClass.simpleName}: ${it.message}") }
        resultCode = if (out.optBoolean("ok")) 1 else 0
        resultData = out.toString()
    }

    private fun ok(msg: String): JSONObject = JSONObject().put("ok", true).put("msg", msg)
    private fun fail(msg: String): JSONObject = JSONObject().put("ok", false).put("error", msg)

    private fun handle(app: Context, cmd: RemoteCmd): JSONObject = when (cmd) {
        is RemoteCmd.Bad -> fail(cmd.error)
        RemoteCmd.Status -> status(app)
        is RemoteCmd.Log -> ok(Cluster.logText().lines().takeLast(cmd.lines).joinToString("\n"))
        is RemoteCmd.Configure -> configure(app, cmd)
        is RemoteCmd.Pair -> { Cluster.addPaired(cmd.worker); ok("paired with ${cmd.worker.name}") }
        RemoteCmd.Forget -> { Cluster.forgetPaired(); ok("forgot paired workers") }
        is RemoteCmd.Profile -> {
            val list = Prefs.profiles(app)
            val i = list.indexOfFirst { it.name == cmd.profile.name }
            if (i >= 0) list[i] = cmd.profile else list.add(cmd.profile)
            Prefs.saveProfiles(app, list)
            Prefs.setSelectedProfile(app, if (i >= 0) i else list.size - 1)
            Cluster.configChanged()
            ok("model profile set: ${cmd.profile.name}")
        }
        is RemoteCmd.Select -> {
            val i = Prefs.profiles(app).indexOfFirst { it.name.equals(cmd.name, ignoreCase = true) }
            if (i < 0) fail("no model profile called ${cmd.name}") else {
                Prefs.setSelectedProfile(app, i)
                Cluster.configChanged()
                ok("model profile selected")
            }
        }
        is RemoteCmd.Context -> context(app, cmd.ctx)
        RemoteCmd.Start -> start(app)
        RemoteCmd.Stop -> { Cluster.stop(); ok("stopping") }
        RemoteCmd.Rebalance -> { Cluster.rebalance(); ok("rebalance requested") }
        RemoteCmd.Setup -> if (Cluster.busy) fail("stop the cluster first") else { Cluster.setup(); ok("setup requested") }
        RemoteCmd.KillAll -> when {
            KillAll.active -> ok("Kill all is already on")
            !ShizukuShell.granted() -> fail("Kill all needs Shizuku running and allowed")
            else -> { KillAll.start(app); ok("Kill all requested") }
        }
        RemoteCmd.Bench -> if (Cluster.busy) fail("stop the cluster before measuring") else JSONObject()
            .put("ok", true)
            .put("memGbps", Math.round(Bench.fresh() * 10) / 10.0)
            .put("fastCores", Bench.fastCores())
            .put("cores", Bench.allowedCpus().size)
            .put("freeMb", Net.freeMb(app))
            .put("totalMb", Net.totalMb(app))
        RemoteCmd.Compare -> {
            Cluster.compare()
            ok("comparing for 45 s; read the result with status (ranking, hostAdvice)")
        }
        RemoteCmd.Restore -> {
            KillAll.stop(app)
            Thread { Cluster.restoreApps() }.start()
            ok("restored")
        }
        RemoteCmd.Go -> {
            val profiles = Prefs.profiles(app)
            val problem = Devices.go(profiles.getOrNull(Prefs.selectedProfile(app).coerceIn(0, maxOf(0, profiles.size - 1))))
            if (problem != null) fail(problem) else ok("cluster start sent").put("plan", planJson())
        }
        RemoteCmd.StopAll -> { Devices.stopAll(); ok("cluster stop sent") }
        RemoteCmd.Quit -> { ClusterService.quit(app); ok("closing: stopping what runs, putting apps back, then ClusterSaver stops") }
        RemoteCmd.Devices -> ok("${Devices.known.size} device(s)").put("plan", planJson()).put("devices", devicesJson())
        is RemoteCmd.SetPlan -> setPlan(cmd)
    }

    private fun setPlan(cmd: RemoteCmd.SetPlan): JSONObject {
        val list = Devices.known
        val host = cmd.host?.let { h -> if (h.isEmpty()) "" else Roster.resolve(list, h) ?: return fail("no device matches host=$h") }
        val workers = cmd.workers?.map { w -> Roster.resolve(list, w) ?: return fail("no device matches worker $w") }?.toSet()
        Devices.setPlan(host, workers)
        return ok("plan saved and sent to every device").put("plan", planJson())
    }

    private fun planJson(): JSONObject {
        val p = Devices.plan
        return JSONObject()
            .put("version", p.version)
            .put("host", if (p.hostId.isEmpty()) "" else Devices.nameOf(p.hostId))
            .put("workers", JSONArray(p.workerIds.map { Devices.nameOf(it) }.sorted()))
    }

    private fun devicesJson(): JSONArray {
        val now = System.currentTimeMillis()
        val a = JSONArray()
        Roster.ordered(Devices.known, Devices.plan).forEach { k ->
            a.put(
                JSONObject().put("id", k.id).put("name", k.name).put("ip", k.ip).put("speed", k.speed)
                    .put("freeMb", k.freeMb).put("totalMb", k.totalMb).put("state", k.state)
                    .put("online", Roster.online(k, now)).put("secondsAgo", (now - k.seenMs) / 1000)
                    .put("part", if (Devices.plan.isHost(k.id)) "host" else if (Devices.plan.isWorker(k.id)) "worker" else ""),
            )
        }
        return a
    }

    private fun configure(app: Context, c: RemoteCmd.Configure): JSONObject {
        val old = Prefs.config(app)
        val role = when (c.host) { null -> old.role; true -> Role.HOST; false -> Role.WORKER }
        if (role != old.role && Cluster.busy) return fail("stop the cluster before changing the role")
        Prefs.saveConfig(app, old.copy(
            name = c.name ?: old.name,
            role = role,
            sharePct = c.sharePct ?: old.sharePct,
            threads = c.threads ?: old.threads,
            keep = c.keep ?: old.keep,
            freeze = c.freeze ?: old.freeze,
        ))
        Cluster.configChanged()
        Cluster.log("Remote: this device is now a ${role.name.lowercase()}")
        // Picked as host: check whether another device would host better (the answer shows in status).
        if (c.host == true && !Cluster.busy) runCatching { Cluster.compare() }
        return ok("saved").put("role", role.name.lowercase())
    }

    /** Sets the selected model's context size, and reloads the model when it is running with another one. */
    private fun context(app: Context, ctx: Int): JSONObject {
        val list = Prefs.profiles(app)
        if (list.isEmpty()) return fail("no model profile")
        val i = Prefs.selectedProfile(app).coerceIn(0, list.size - 1)
        list[i] = list[i].copy(ctx = ctx)
        Prefs.saveProfiles(app, list)
        Cluster.configChanged()
        val running = Cluster.runningCtx()
        val reload = running != null && running != ctx
        if (reload) Cluster.setContext(ctx)
        return ok("context set to $ctx for ${list[i].name}" + if (reload) "; reloading the model" else "")
    }

    private fun start(app: Context): JSONObject {
        if (Cluster.busy) return ok("already running").put("state", Cluster.state.name)
        val cfg = Prefs.config(app)
        val profiles = Prefs.profiles(app)
        val profile = profiles.getOrNull(Prefs.selectedProfile(app).coerceIn(0, maxOf(0, profiles.size - 1)))
        if (cfg.role == Role.HOST && profile == null) return fail("the host has no model profile")
        if (!ShizukuShell.granted()) return fail("Shizuku isn't running or ClusterSaver isn't allowed in it")
        return try {
            Cluster.start(profile)
            ok("starting as ${cfg.role.name.lowercase()}")
        } catch (e: IllegalStateException) {
            // Android refused a background start: open the app once (am start) and send start again.
            Cluster.stop()
            fail("Android blocked the background start; open the app first, then start again (${e.message})")
        }
    }

    private fun status(app: Context): JSONObject {
        val cfg = Prefs.config(app)
        val profiles = Prefs.profiles(app)
        val paired = JSONArray()
        Prefs.paired(app).forEach { paired.put(JSONObject().put("id", it.id).put("name", it.name).put("ip", it.ip).put("port", it.port)) }
        return JSONObject()
            .put("ok", true)
            .put("version", runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "")
            .put("id", Prefs.deviceId(app))
            .put("name", cfg.name)
            .put("role", cfg.role.name.lowercase())
            .put("state", Cluster.state.name)
            .put("busy", Cluster.busy)
            .put("ip", Net.localIp() ?: "")
            .put("rpcPort", cfg.rpcPort)
            .put("share", cfg.sharePct)
            .put("threads", cfg.threads)
            .put("freeze", cfg.freeze)
            .put("killAll", KillAll.active)
            .put("killAllStatus", KillAll.status())
            .put("chargeHoldWarning", ChargeCheck.warning)
            .put("shizuku", runCatching { ShizukuShell.granted() }.getOrDefault(false))
            .put("llama", Scripts.LLAMA_BUILD)
            .put("setupDone", Llama.ready)
            .put("freeMb", Net.freeMb(app))
            .put("totalMb", Net.totalMb(app))
            .put("heldMb", Cluster.heldMb)
            .put("profile", profiles.getOrNull(Prefs.selectedProfile(app))?.name ?: "")
            .put("ctx", profiles.getOrNull(Prefs.selectedProfile(app))?.ctx ?: 0)
            .put("runningCtx", Cluster.runningCtx() ?: 0)
            .put("profiles", JSONArray(profiles.map { it.name }))
            .put("serverUrl", Cluster.serverUrl())
            .put("workers", Cluster.peersSummary())
            .put("split", Cluster.splitText)
            .put("comparing", Cluster.comparing)
            .put("ranking", Cluster.compareText())
            .put("hostAdvice", Cluster.hostAdviceText())
            .put("paired", paired)
            .put("plan", planJson())
            .put("devices", Devices.known.size)
    }
}
