package com.qcenaman.clustersaver

import android.content.Context
import com.qcenaman.clustersaver.core.A11y

/**
 * Keeps every accessibility service that was on when Kill all or the freezer started (XGesture's gestures)
 * running: checked every 10 s while Kill all is on or the cluster runs, and switched straight back on if it
 * dropped.
 */
object A11yGuard {
    @Volatile private var wanted: List<String> = emptyList()
    @Volatile private var pids: Map<String, String> = emptyMap()

    /** Packages behind the services switched on right now, read through Shizuku (falls back to the app's own read). */
    fun enabledPackages(ctx: Context): Set<String> = A11y.packages(enabled(ctx))

    private fun enabled(ctx: Context): List<String> {
        if (ShizukuShell.granted()) {
            runCatching { return A11y.parseEnabled(ShizukuShell.exec(A11y.READ_SCRIPT).second) }
        }
        return runCatching {
            A11y.parseEnabled(android.provider.Settings.Secure.getString(ctx.contentResolver, A11y.SETTING).orEmpty())
        }.getOrDefault(emptyList())
    }

    /** Remembers the services that are on now. Called when Kill all or the freezer starts. */
    fun snapshot(ctx: Context) {
        if (!ShizukuShell.granted()) return
        val all = (wanted + enabled(ctx)).distinct()
        val seen = A11y.parsePids(runCatching { ShizukuShell.exec(A11y.pidScript(A11y.packages(all))).second }.getOrDefault(""))
        wanted = A11y.running(all, seen)
        pids = seen
    }

    /** Puts back any remembered service that dropped. Off the main thread. */
    fun check(ctx: Context) {
        val w = wanted
        if (w.isEmpty() || !ShizukuShell.granted()) return
        runCatching {
            val enabledNow = enabled(ctx)
            val now = A11y.parsePids(ShizukuShell.exec(A11y.pidScript(A11y.packages(w))).second)
            if (A11y.needsRestore(w, enabledNow, pids, now)) {
                ShizukuShell.exec(A11y.restoreScript(w, enabledNow))
                Thread.sleep(3000)
                pids = A11y.parsePids(ShizukuShell.exec(A11y.pidScript(A11y.packages(w))).second)
                // A service that still has no process after one restore is not watched again (no toggle loop).
                wanted = A11y.running(w, pids)
                Cluster.log("An accessibility service (${A11y.packages(w).joinToString()}) dropped; switched it back on")
            } else {
                pids = now
            }
        }
    }

    /** Nothing to watch once the cluster and Kill all are both off. */
    fun clear() {
        wanted = emptyList()
        pids = emptyMap()
    }
}
