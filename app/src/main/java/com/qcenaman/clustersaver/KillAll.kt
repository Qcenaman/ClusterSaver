package com.qcenaman.clustersaver

import android.content.Context
import android.content.Intent
import com.qcenaman.clustersaver.core.KillPlan
import com.qcenaman.clustersaver.core.Pkg
import java.util.concurrent.Executors

/**
 * Kill all / Restore. While it is on, everything that isn't needed for the shared model is force-stopped
 * and stopped again whenever it comes back. Nothing is disabled, so there is nothing to undo: Restore,
 * a reboot or this app dying all simply end the stopping.
 */
object KillAll {
    private const val REPORT_EVERY_ROUNDS = 6 // one minute

    @Volatile var active = false
        private set

    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var targets: List<Pkg> = emptyList()
    @Volatile private var shared: Set<Int> = emptySet()
    private var rounds = 0
    private val comebacks = HashMap<String, Int>()

    fun status(): String = if (active) "Kill all is ON (${targets.size} apps held down)" else "Kill all is off"

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (active) return
        if (!ShizukuShell.granted()) {
            Cluster.log("Kill all needs Shizuku: start it and allow ClusterSaver first")
            return
        }
        io.execute {
            runCatching {
                val killable = KillPlan.parseKillable(app.assets.open("killable.txt").bufferedReader().readText())
                val (user, system) = KillPlan.parseLists(ShizukuShell.exec(KillPlan.listScript(Freezer.userId())).second)
                targets = KillPlan.targets(user, system, killable, Freezer.protectedNow(app))
                shared = KillPlan.sharedUids(user + system)
                if (targets.isEmpty()) {
                    Cluster.log("Kill all found nothing to stop")
                    return@execute
                }
                val before = Net.freeMb(app)
                val alive = aliveNow()
                // Only bring Tailscale back later if it was up now.
                if (KillPlan.TAILSCALE in alive) Prefs.setTailscaleDown(app, true)
                rounds = 0
                comebacks.clear()
                active = true
                ClusterService.start(app)
                ShizukuShell.exec(KillPlan.killScript(alive))
                Thread.sleep(1500)
                Cluster.log(
                    "Kill all ON: stopped ${alive.size} running apps out of ${targets.size} on the list " +
                        "(${user.size} user apps). Free memory $before MB → ${Net.freeMb(app)} MB"
                )
            }.onFailure { Cluster.log("Kill all failed: ${it.message}") }
        }
    }

    /** Restore: stop holding apps down. They come back when Android or you start them. */
    fun stop(ctx: Context) {
        if (!active) return
        active = false
        Cluster.log("Kill all OFF. Apps start again when opened; messaging apps stay quiet until you open them once.")
        io.execute { Tailscale.reconnectIfNeeded(ctx.applicationContext) }
        if (Cluster.state == Cluster.State.IDLE) ClusterService.stop(ctx.applicationContext)
        else ClusterService.update(ctx.applicationContext)
    }

    /** Called by the service every 10 s: stop whatever came back. */
    fun round(ctx: Context) {
        if (!active) return
        if (!ShizukuShell.granted()) {
            if (rounds++ % REPORT_EVERY_ROUNDS == 0) Cluster.log("Kill all is paused: Shizuku stopped")
            return
        }
        io.execute {
            if (!active) return@execute
            runCatching {
                val alive = aliveNow()
                if (alive.isNotEmpty()) {
                    ShizukuShell.exec(KillPlan.killScript(alive))
                    alive.forEach { comebacks[it] = (comebacks[it] ?: 0) + 1 }
                }
                if (++rounds % REPORT_EVERY_ROUNDS == 0 && comebacks.isNotEmpty()) {
                    val top = comebacks.entries.sortedByDescending { it.value }.take(4)
                        .joinToString { "${it.key.substringAfterLast('.')} ×${it.value}" }
                    Cluster.log("Kill all: ${comebacks.values.sum()} restarts stopped in the last minute ($top). Free ${Net.freeMb(ctx)} MB")
                    comebacks.clear()
                }
            }
        }
    }

    private fun aliveNow(): List<String> =
        KillPlan.alive(targets, shared, KillPlan.parseRunning(ShizukuShell.exec(KillPlan.RUNNING_SCRIPT).second))
}

/** Kill all stops Tailscale; this brings it back on Restore, after a reboot, or when the app starts again after dying. */
object Tailscale {
    fun reconnectIfNeeded(ctx: Context) {
        if (!Prefs.tailscaleDown(ctx) || KillAll.active) return
        var sent = false
        if (ShizukuShell.granted()) {
            sent = runCatching { ShizukuShell.exec(KillPlan.TAILSCALE_RECONNECT_SCRIPT).first == 0 }.getOrDefault(false)
        }
        // Without Shizuku (right after a reboot) the app asks Tailscale itself.
        if (!sent) {
            sent = runCatching {
                ctx.sendBroadcast(
                    Intent(KillPlan.TAILSCALE_CONNECT)
                        .setClassName(KillPlan.TAILSCALE, KillPlan.TAILSCALE_RECEIVER)
                        .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                )
            }.isSuccess
        }
        if (sent) {
            Prefs.setTailscaleDown(ctx, false)
            Cluster.log("Tailscale asked to reconnect")
        } else {
            Cluster.log("Couldn't reconnect Tailscale: open it once by hand")
        }
    }
}
