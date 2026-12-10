package com.qcenaman.clustersaver.core

/**
 * ClusterSaver runs only while you use it: while its screen is open (or still in Recents), or while a run you
 * started is going. It never starts by itself at boot or after an update.
 */
object StayPolicy {
    /**
     * True when the service should close itself: it isn't held open by the app's screen, nothing is running
     * (no cluster, no Kill all, no host comparison) and apps left frozen by an earlier run are back on.
     */
    fun shouldClose(heldByScreen: Boolean, busy: Boolean, killAll: Boolean, comparing: Boolean, cleaning: Boolean): Boolean =
        !heldByScreen && !busy && !killAll && !comparing && !cleaning

    /** Remote commands that start something long-running and so need the service; the rest answer without it. */
    fun needsService(cmd: RemoteCmd): Boolean = when (cmd) {
        RemoteCmd.Start, RemoteCmd.Go, RemoteCmd.KillAll, RemoteCmd.Setup, RemoteCmd.Compare, RemoteCmd.Rebalance -> true
        else -> false
    }
}
