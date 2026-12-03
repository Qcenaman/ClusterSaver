package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezePlanTest {
    @Test
    fun parsesPmOutput() {
        val out = "package:com.whatsapp\npackage:com.spotify.music\n\nWARNING junk\npackage:bad name\n"
        assertEquals(listOf("com.whatsapp", "com.spotify.music"), FreezePlan.parsePackageList(out))
    }

    @Test
    fun neverFreezesProtectedOrKeptApps() {
        val installed = listOf("com.termux", "moe.shizuku.privileged.api", "com.whatsapp", "com.spotify.music", "com.qcenaman.clustersaver")
        val keep = FreezePlan.parseKeep("com.whatsapp, nonsense")
        // Termux is no longer needed by the cluster, so it is frozen like any other app.
        assertEquals(listOf("com.spotify.music", "com.termux"), FreezePlan.candidates(installed, keep))
    }

    @Test
    fun keepRunningOnlyTakesRealPackageNames() {
        val s = FreezePlan.keepRunningScript(listOf("com.termux", "bad; rm -rf /", "com.qcenaman.clustersaver"))
        org.junit.Assert.assertEquals(
            "am unfreeze --sticky com.termux > /dev/null 2>&1\ndumpsys AutoLaunch -a com.termux > /dev/null 2>&1\n" +
                "am unfreeze --sticky com.qcenaman.clustersaver > /dev/null 2>&1\ndumpsys AutoLaunch -a com.qcenaman.clustersaver > /dev/null 2>&1",
            s,
        )
    }

    @Test
    fun scriptsSuspendAndRestore() {
        val f = FreezePlan.freezeScript(listOf("com.spotify.music", "evil;reboot"), 0)
        assertTrue(f.contains("pm suspend --user 0 com.spotify.music"))
        assertFalse(f.contains("reboot"))
        assertTrue(FreezePlan.restoreScript(listOf("com.spotify.music"), 0).contains("pm unsuspend --user 0 com.spotify.music"))
    }
}
