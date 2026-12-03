package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yTest {
    private val xgesture = "com.slideindex.app/com.slideindex.app.service.SlideIndexAccessibilityService"
    private val mts = "com.qcenaman.mobiletokensaver/.service.A11yService"

    @Test
    fun readsTheSwitchedOnServices() {
        assertEquals(listOf(mts, xgesture), A11y.parseEnabled("$mts:$xgesture:$mts\n"))
        assertEquals(emptyList<String>(), A11y.parseEnabled("null"))
        assertEquals(emptyList<String>(), A11y.parseEnabled("bad;reboot"))
        assertEquals(setOf("com.qcenaman.mobiletokensaver", "com.slideindex.app"), A11y.packages(listOf(mts, xgesture)))
    }

    @Test
    fun killAllNeverStopsAccessibilityPartsOrAppsWithAServiceOn() {
        val user = listOf(Pkg("com.slideindex.app", 10563), Pkg("com.whatsapp", 10400), Pkg("com.example.reader", 10401))
        val system = listOf(
            Pkg("com.google.android.marvin.talkback", 10200),
            Pkg("com.android.systemui.accessibility.accessibilitymenu", 10201),
            Pkg("com.sec.bloat", 10202),
        )
        val killable = setOf("com.google.android.marvin.talkback", "com.android.systemui.accessibility.accessibilitymenu", "com.sec.bloat")
        // com.example.reader has a service switched on, so it comes in through keep, like the launcher.
        val targets = KillPlan.targets(user, system, killable, keep = setOf("com.example.reader"))
        assertEquals(listOf("com.sec.bloat", "com.whatsapp"), targets.map { it.name })
        assertTrue(FreezePlan.candidates(listOf("com.google.android.marvin.talkback", "com.whatsapp"), emptySet()) == listOf("com.whatsapp"))
    }

    @Test
    fun aDroppedOrRestartedServiceIsPutBack() {
        val wanted = listOf(xgesture)
        val before = mapOf("com.slideindex.app" to "10389")
        assertFalse(A11y.needsRestore(wanted, wanted, before, before))
        // Switched off.
        assertTrue(A11y.needsRestore(wanted, emptyList(), before, before))
        // No process.
        assertTrue(A11y.needsRestore(wanted, wanted, before, mapOf("com.slideindex.app" to "GONE")))
        // Restarted: back without its service bound, as on the Red Magic at 11:25.
        assertTrue(A11y.needsRestore(wanted, wanted, before, mapOf("com.slideindex.app" to "20111")))
        val s = A11y.restoreScript(wanted, listOf(mts))
        assertTrue(s.contains("settings put secure enabled_accessibility_services ''"))
        assertTrue(s.contains("settings put secure enabled_accessibility_services '$mts:$xgesture'"))
    }

    @Test
    fun onlyServicesWithARunningAppAreWatched() {
        val pids = mapOf("com.slideindex.app" to "10389", "com.qcenaman.mobiletokensaver" to "GONE")
        assertEquals(listOf(xgesture), A11y.running(listOf(mts, xgesture), pids))
        assertEquals(emptyList<String>(), A11y.running(listOf(xgesture), emptyMap()))
    }

    @Test
    fun pidScriptAndItsOutput() {
        val s = A11y.pidScript(listOf("com.slideindex.app", "bad;reboot"))
        assertEquals("P=\$(pidof com.slideindex.app | cut -d' ' -f1); echo \"com.slideindex.app \${P:-GONE}\"", s)
        assertEquals(mapOf("com.slideindex.app" to "10389", "com.x.y" to "GONE"), A11y.parsePids("com.slideindex.app 10389\ncom.x.y GONE\njunk\n"))
    }
}
