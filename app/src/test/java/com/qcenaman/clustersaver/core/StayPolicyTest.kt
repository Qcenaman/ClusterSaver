package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StayPolicyTest {
    @Test
    fun closesOnlyWhenNothingKeepsItOpen() {
        assertTrue(StayPolicy.shouldClose(heldByScreen = false, busy = false, killAll = false, comparing = false, cleaning = false))
        assertFalse(StayPolicy.shouldClose(heldByScreen = true, busy = false, killAll = false, comparing = false, cleaning = false))
        assertFalse(StayPolicy.shouldClose(heldByScreen = false, busy = true, killAll = false, comparing = false, cleaning = false))
        assertFalse(StayPolicy.shouldClose(heldByScreen = false, busy = false, killAll = true, comparing = false, cleaning = false))
        assertFalse(StayPolicy.shouldClose(heldByScreen = false, busy = false, killAll = false, comparing = true, cleaning = false))
        // Apps left frozen by a crashed run are put back before it closes.
        assertFalse(StayPolicy.shouldClose(heldByScreen = false, busy = false, killAll = false, comparing = false, cleaning = true))
    }

    @Test
    fun onlyLongRunningCommandsStartTheService() {
        listOf(RemoteCmd.Start, RemoteCmd.Go, RemoteCmd.KillAll, RemoteCmd.Setup, RemoteCmd.Compare, RemoteCmd.Rebalance)
            .forEach { assertTrue("$it", StayPolicy.needsService(it)) }
        listOf(RemoteCmd.Status, RemoteCmd.Log(30), RemoteCmd.Stop, RemoteCmd.StopAll, RemoteCmd.Restore, RemoteCmd.Quit, RemoteCmd.Devices)
            .forEach { assertFalse("$it", StayPolicy.needsService(it)) }
    }

    @Test
    fun quitHasShortNames() {
        listOf("quit", "exit", "close", "QUIT").forEach { assertEquals(RemoteCmd.Quit, Remote.parse(mapOf("cmd" to it))) }
    }
}
