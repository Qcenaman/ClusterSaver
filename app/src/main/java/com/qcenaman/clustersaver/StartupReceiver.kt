package com.qcenaman.clustersaver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After a reboot or an update: back in the device list and listening for Start cluster, with no screen needed. */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching { ClusterService.start(ctx.applicationContext) }
    }
}
