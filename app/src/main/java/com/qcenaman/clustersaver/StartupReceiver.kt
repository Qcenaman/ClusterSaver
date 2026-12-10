package com.qcenaman.clustersaver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * After a reboot or an update ClusterSaver stays closed: it runs only when you open it.
 * The one thing done here is the safety net: apps a run left frozen (phone rebooted or app crashed mid-run)
 * are switched back on as soon as Shizuku is up. With nothing frozen it does nothing at all.
 */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = ctx.applicationContext
        if (Prefs.frozen(app).isEmpty() && Prefs.disabled(app).isEmpty()) return
        val pending = goAsync()
        Thread {
            try {
                // Shizuku's connection arrives a moment after the process starts, longer right after a boot.
                repeat(40) { if (!ShizukuShell.granted()) Thread.sleep(500) }
                if (ShizukuShell.granted()) {
                    runCatching { KillAll.unfreeze(app) }
                    runCatching { Freezer.restore(app) }
                }
                // Without Shizuku the apps go back the next time ClusterSaver is opened.
            } finally {
                pending.finish()
            }
        }.start()
    }
}
