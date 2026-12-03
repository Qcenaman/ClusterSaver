package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeGuardTest {
    private val running = """
        User 0: ceDataInode=12345 installed=true hidden=false suspended=false distractionFlags=0 stopped=false notLaunched=false enabled=0 instant=false virtual=false
        User 95: ceDataInode=0 installed=false hidden=false suspended=false distractionFlags=0 stopped=true notLaunched=true enabled=0 instant=false virtual=false
    """.trimIndent()

    @Test
    fun runningIsFine() {
        val s = ChargeGuard.parse(running, 0)
        assertEquals(ChargeGuard.State(stopped = false, suspended = false, disabled = false), s)
        assertNull(ChargeGuard.problem(s))
    }

    @Test
    fun forceStoppedIsReported() {
        val s = ChargeGuard.parse(running.replace("stopped=false notLaunched", "stopped=true notLaunched"), 0)
        assertTrue(s!!.stopped)
        assertTrue(ChargeGuard.problem(s)!!.contains("force-stopped"))
    }

    @Test
    fun frozenOrSuspendedIsReported() {
        val frozen = ChargeGuard.parse(running.replace("enabled=0 instant=false virtual=false\nUser 95", "enabled=3 instant=false virtual=false\nUser 95"), 0)
        assertTrue(frozen!!.disabled)
        val suspended = ChargeGuard.parse(running.replaceFirst("suspended=false", "suspended=true"), 0)
        assertTrue(suspended!!.suspended)
        assertTrue(ChargeGuard.problem(suspended)!!.contains("suspended"))
    }

    @Test
    fun notInstalledSaysNothing() {
        assertNull(ChargeGuard.parse("", 0))
        assertNull(ChargeGuard.parse(running, 95))
        assertNull(ChargeGuard.problem(null))
    }

    @Test
    fun scriptAsksAboutChargeHold() {
        assertTrue(ChargeGuard.STATE_SCRIPT.startsWith("dumpsys package com.qcenaman.chargehold "))
    }
}
