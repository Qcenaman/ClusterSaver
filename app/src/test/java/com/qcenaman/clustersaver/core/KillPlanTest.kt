package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Test

class KillPlanTest {
    private val killable = KillPlan.parseKillable("com.samsung.android.dialer\ncom.sec.bloat\ncom.sec.bloat.overlay.x\n\nnot a package\n")

    private val lists = """
        USER
        package:com.whatsapp uid:10301
        package:com.tailscale.ipn uid:10302
        package:com.carriez.flutter_hbb uid:10303
        package:com.qcenaman.mobiletokensaver uid:10304
        package:com.termux uid:10305
        package:com.qcenaman.clustersaver uid:10306
        SYSTEM
        package:com.samsung.android.dialer uid:10100
        package:com.sec.bloat uid:1000
        package:com.sec.bloat.overlay.x uid:10101
        package:com.android.systemui uid:10102
        package:com.android.settings uid:1000
        package:com.google.android.gms uid:10103
        package:com.sec.android.app.launcher uid:10104
    """.trimIndent()

    @Test
    fun killsUserAppsAndListedSystemAppsIncludingTailscaleAndRustDesk() {
        val (user, system) = KillPlan.parseLists(lists)
        assertEquals(6, user.size)
        assertEquals(7, system.size)
        val targets = KillPlan.targets(user, system, killable, keep = setOf("com.sec.android.app.launcher"))
        assertEquals(
            listOf(
                "com.carriez.flutter_hbb", "com.google.android.gms", "com.samsung.android.dialer",
                "com.sec.bloat", "com.tailscale.ipn", "com.whatsapp",
            ),
            targets.map { it.name },
        )
    }

    @Test
    fun findsWhatIsAliveEvenUnderAnotherProcessName() {
        val (user, system) = KillPlan.parseLists(lists)
        val targets = KillPlan.targets(user, system, killable, emptySet())
        val shared = KillPlan.sharedUids(user + system)
        assertEquals(setOf(1000), shared)
        val now = KillPlan.parseRunning(
            "UID NAME\n0 init\n1000 system_server\n1000 com.android.settings\n10103 com.google.android.gms.persistent\n10301 com.whatsapp:push\n0 [kworker/0:1]\n"
        )
        // Play services is caught by its user ID; com.sec.bloat shares a user with Settings and isn't running itself.
        assertEquals(listOf("com.google.android.gms", "com.whatsapp"), KillPlan.alive(targets, shared, now))
    }

    @Test
    fun killScriptOnlyTakesRealPackageNames() {
        assertEquals(
            "am force-stop com.whatsapp\nam kill-all\necho KILLED",
            KillPlan.killScript(listOf("com.whatsapp", "bad;reboot")),
        )
    }
}
