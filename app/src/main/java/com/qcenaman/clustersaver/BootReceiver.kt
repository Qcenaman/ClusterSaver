package com.qcenaman.clustersaver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After a reboot: Kill all is over by itself; the one thing to put back is Tailscale (done in Cluster.init). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) Cluster.init(context)
    }
}
