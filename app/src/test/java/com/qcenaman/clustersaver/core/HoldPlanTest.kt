package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldPlanTest {
    @Test
    fun whatMayBeFrozen() {
        assertTrue(HoldPlan.canFreeze("com.samsung.android.app.aodservice"))
        assertTrue(HoldPlan.canFreeze("com.android.vending"))
        listOf(
            "com.google.android.gms", "com.android.systemui", "com.android.providers.media", "com.slideindex.app",
            "com.teslacoilsw.launcher", "com.anthropic.claude", "com.qcenaman.mobiletokensaver", "com.tailscale.ipn",
            "moe.shizuku.privileged.api", "com.qcenaman.clustersaver", "com.google.android.marvin.talkback",
            "com.samsung.android.honeyboard", "com.catchingnow.icebox", "bad; reboot",
        ).forEach { assertFalse(it, HoldPlan.canFreeze(it)) }
    }

    @Test
    fun freezeAndUnfreezeScripts() {
        val s = HoldPlan.freezeScript(listOf("com.samsung.android.app.aodservice", "com.google.android.gms"), 0)
        assertEquals("pm disable-user --user 0 com.samsung.android.app.aodservice 2>&1 | grep -q disabled && echo FROZE com.samsung.android.app.aodservice", s)
        assertEquals(setOf("com.a.b"), HoldPlan.parseFrozen("FROZE com.a.b\nError: nope\nFROZE bad;x\n"))
        assertEquals("pm enable --user 0 com.a.b > /dev/null 2>&1\necho UNFROZEN", HoldPlan.unfreezeScript(listOf("com.a.b", "x y"), 0))
    }

    @Test
    fun theAppOnScreen() {
        val out = "  topResumedActivity=ActivityRecord{1a2b u0 com.android.chrome/com.google.android.apps.chrome.Main t512}\n"
        assertEquals("com.android.chrome", HoldPlan.parseForeground(out))
        assertNull(HoldPlan.parseForeground(""))
    }
}
