package com.qcenaman.clustersaver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import com.qcenaman.clustersaver.core.ChargeGuard
import com.qcenaman.clustersaver.core.KillPlan

/**
 * Safety net run when a run ends and Restore is done: if ChargeHold was stopped anyway, it says so in the
 * log, the status lines, ClusterSaver's notification and a notification of its own.
 */
object ChargeCheck {
    private const val CHANNEL = "chargehold"
    private const val NOTIF_ID = 8

    /** Shown in the status lines and the notification; empty when ChargeHold is fine. */
    @Volatile var warning = ""
        private set

    fun run(ctx: Context) {
        if (!ShizukuShell.granted()) return
        val app = ctx.applicationContext
        val out = runCatching { ShizukuShell.exec(ChargeGuard.STATE_SCRIPT).second }.getOrNull() ?: return
        val problem = ChargeGuard.problem(ChargeGuard.parse(out, Freezer.userId()))
        val was = warning
        warning = problem ?: ""
        val nm = app.getSystemService(NotificationManager::class.java)
        if (problem == null) {
            if (was.isNotEmpty()) runCatching { nm.cancel(NOTIF_ID) }
        } else {
            Cluster.log("WARNING: $problem")
            runCatching { notify(app, nm, problem) }
        }
        if (problem != null || was.isNotEmpty()) ClusterService.update(app)
    }

    private fun notify(app: Context, nm: NotificationManager, text: String) {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "ChargeHold check", NotificationManager.IMPORTANCE_HIGH))
        val open = app.packageManager.getLaunchIntentForPackage(KillPlan.CHARGE_HOLD)
            ?.let { PendingIntent.getActivity(app, 1, it, PendingIntent.FLAG_IMMUTABLE) }
        nm.notify(
            NOTIF_ID,
            Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("ChargeHold was stopped")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .apply { if (open != null) setContentIntent(open) }
                .build(),
        )
    }
}
