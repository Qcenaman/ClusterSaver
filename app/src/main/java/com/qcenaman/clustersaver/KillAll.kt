package com.qcenaman.clustersaver

import android.content.Context
import com.qcenaman.clustersaver.core.HoldPlan
import com.qcenaman.clustersaver.core.KillPlan
import com.qcenaman.clustersaver.core.Pkg
import java.util.concurrent.Executors

/**
 * Kill all / Restore. While it is on, everything that isn't needed for the shared model is stopped once.
 * An app that keeps coming back is frozen for the run (disabled, as IceBox does) instead of being stopped
 * again every 10 s, which only burned CPU and heated the phone; the few that can't be frozen are left alone.
 * The app on screen is never touched. Restore switches the frozen apps back on, and so does the next start of
 * ClusterSaver if it was closed in the middle of a run.
 */
object KillAll {
    private const val REPORT_EVERY_ROUNDS = 6 // one minute

    @Volatile var active = false
        private set

    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var targets: List<Pkg> = emptyList()
    @Volatile private var shared: Set<Int> = emptySet()
    private var rounds = 0
    /** Stops in the last minute, for the log. */
    private val comebacks = HashMap<String, Int>()
    /** Stops since Kill all started: what reaches [HoldPlan.FREEZE_AFTER] is frozen or left alone. */
    private val total = HashMap<String, Int>()
    private val leftAlone = HashSet<String>()

    fun status(): String = if (active) {
        "Kill all is ON (${targets.size} apps held down, ${frozenCount} frozen)"
    } else "Kill all is off"

    @Volatile private var frozenCount = 0

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (active) return
        if (!ShizukuShell.granted()) {
            Cluster.log("Kill all needs Shizuku: start it and allow ClusterSaver first")
            return
        }
        io.execute {
            runCatching {
                A11yGuard.snapshot(app)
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
                rounds = 0
                comebacks.clear()
                total.clear()
                leftAlone.clear()
                frozenCount = Prefs.disabled(app).size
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

    /** Restore: stop holding apps down and switch the frozen ones back on. */
    fun stop(ctx: Context) {
        if (!active) return
        active = false
        val app = ctx.applicationContext
        if (Cluster.state == Cluster.State.IDLE) A11yGuard.clear()
        io.execute {
            val n = unfreeze(app)
            Cluster.log(
                "Kill all OFF" + (if (n > 0) ", $n frozen apps switched back on" else "") +
                    ". Apps start again when opened; messaging apps stay quiet until you open them once.",
            )
            ChargeCheck.run(app)
        }
        ClusterService.update(app)
    }

    /** Switches back on every app Kill all froze (also the ones left from a run that ended in a crash). */
    fun unfreeze(ctx: Context): Int {
        val list = Prefs.disabled(ctx)
        if (list.isEmpty() || !ShizukuShell.granted()) return 0
        runCatching { ShizukuShell.exec(HoldPlan.unfreezeScript(list, Freezer.userId())) }
            .onFailure { Cluster.log("Couldn't switch the frozen apps back on: ${it.message}"); return 0 }
        Prefs.setDisabled(ctx, emptySet())
        frozenCount = 0
        return list.size
    }

    /** Called by the service every 10 s: what came back is stopped again, or frozen once it keeps coming back. */
    fun round(ctx: Context) {
        if (!active) return
        if (!ShizukuShell.granted()) {
            if (rounds++ % REPORT_EVERY_ROUNDS == 0) Cluster.log("Kill all is paused: Shizuku stopped")
            return
        }
        val app = ctx.applicationContext
        io.execute {
            if (!active) return@execute
            runCatching {
                val top = runCatching { HoldPlan.parseForeground(ShizukuShell.exec(HoldPlan.FOREGROUND_SCRIPT).second) }.getOrNull()
                val alive = aliveNow().filter { it != top && it !in leftAlone }
                if (alive.isNotEmpty()) {
                    alive.forEach {
                        comebacks[it] = (comebacks[it] ?: 0) + 1
                        total[it] = (total[it] ?: 0) + 1
                    }
                    val again = alive.filter { (total[it] ?: 0) >= HoldPlan.FREEZE_AFTER }
                    val (freezable, stubborn) = again.partition { HoldPlan.canFreeze(it) }
                    if (freezable.isNotEmpty()) freeze(app, freezable)
                    if (stubborn.isNotEmpty()) {
                        leftAlone += stubborn
                        Cluster.log("Kill all: leaving ${stubborn.joinToString { it.substringAfterLast('.') }} running (it restarts at once and can't be frozen)")
                    }
                    val stop = alive - again.toSet()
                    if (stop.isNotEmpty()) ShizukuShell.exec(KillPlan.killScript(stop))
                }
                if (++rounds % REPORT_EVERY_ROUNDS == 0 && comebacks.isNotEmpty()) {
                    val top4 = comebacks.entries.sortedByDescending { it.value }.take(4)
                        .joinToString { "${it.key.substringAfterLast('.')} ×${it.value}" }
                    Cluster.log("Kill all: ${comebacks.values.sum()} restarts in the last minute ($top4), $frozenCount frozen. Free ${Net.freeMb(app)} MB")
                    comebacks.clear()
                }
            }
        }
    }

    private fun freeze(ctx: Context, pkgs: List<String>) {
        // Saved first, so they are switched back on even if this app dies half-way.
        Prefs.setDisabled(ctx, Prefs.disabled(ctx) + pkgs)
        val done = HoldPlan.parseFrozen(ShizukuShell.exec(HoldPlan.freezeScript(pkgs, Freezer.userId())).second)
        val refused = pkgs.toSet() - done
        if (refused.isNotEmpty()) {
            Prefs.setDisabled(ctx, Prefs.disabled(ctx) - refused)
            leftAlone += refused
        }
        frozenCount = Prefs.disabled(ctx).size
        if (done.isNotEmpty()) {
            Cluster.log("Kill all: froze ${done.size} app(s) that kept coming back: ${done.joinToString { it.substringAfterLast('.') }}")
        }
        if (refused.isNotEmpty()) {
            Cluster.log("Kill all: Android won't freeze ${refused.joinToString { it.substringAfterLast('.') }}; leaving it running")
        }
    }

    private fun aliveNow(): List<String> =
        KillPlan.alive(targets, shared, KillPlan.parseRunning(ShizukuShell.exec(KillPlan.RUNNING_SCRIPT).second))
}
