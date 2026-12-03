package com.qcenaman.clustersaver.core

/**
 * After a run: checks that ChargeHold can still run. Force-stopped, it stays down (even after a reboot) until
 * it is opened by hand, and the battery is left at whatever limit was set last.
 */
object ChargeGuard {
    data class State(val stopped: Boolean, val suspended: Boolean, val disabled: Boolean)

    const val STATE_SCRIPT = "dumpsys package ${KillPlan.CHARGE_HOLD} | grep -E 'User [0-9]+:.*stopped='"

    private val USER = Regex("User (\\d+):(.*)")

    private fun field(line: String, key: String): String? =
        Regex("(?:^|\\s)$key=(\\S+)").find(line)?.groupValues?.get(1)

    /** ChargeHold's state for [userId], or null when it isn't installed there. */
    fun parse(output: String, userId: Int): State? {
        val line = output.lineSequence().mapNotNull { USER.find(it) }
            .firstOrNull { it.groupValues[1].toIntOrNull() == userId }?.groupValues?.get(2) ?: return null
        if (field(line, "installed") == "false") return null
        // 2 disabled, 3 disabled by the user (how the freezer freezes), 4 disabled until used.
        val enabled = field(line, "enabled")?.toIntOrNull() ?: 0
        return State(
            stopped = field(line, "stopped") == "true",
            suspended = field(line, "suspended") == "true",
            disabled = enabled in 2..4,
        )
    }

    /** What to tell the user, or null when ChargeHold is fine or not installed. */
    fun problem(s: State?): String? {
        if (s == null) return null
        val what = listOfNotNull(
            "force-stopped".takeIf { s.stopped },
            "suspended".takeIf { s.suspended },
            "disabled".takeIf { s.disabled },
        )
        if (what.isEmpty()) return null
        return "ChargeHold is ${what.joinToString(" and ")}, so the battery limits aren't being kept. Open ChargeHold once to start it again."
    }
}
