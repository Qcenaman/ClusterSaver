package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerTest {
    private val host = Member("127.0.0.1:50052", "Tab", 10_000, 100)
    private val s24 = Member("192.168.1.20:50052", "S24", 7_000, 60)
    private val flip = Member("192.168.1.21:50052", "Flip", 4_000, 100)
    private val tiny = Member("192.168.1.22:50052", "Note9", 1_200, 100)

    private val gb = 1024L * 1024 * 1024

    @Test
    fun usableRespectsReserveAndShare() {
        // The host also keeps HOST_RESERVE_MB free for llama-server streaming the model: (10000 - 1024 - 3072).
        assertEquals(5_904, Planner.usableMb(host))
        assertEquals(3_585, Planner.usableMb(s24))
        assertEquals(0, Planner.usableMb(Member("x", "x", 500, 100)))
    }

    @Test
    fun selectDropsTinyDevicesAndPutsHostFirst() {
        val sel = Planner.select(listOf(flip, tiny, s24, host))
        assertEquals(listOf(host, s24, flip), sel)
        assertEquals(listOf(5_904L, 3_585L, 2_976L), Planner.tensorSplit(sel))
    }

    @Test
    fun fitCheck() {
        val all = listOf(host, s24, flip)
        assertTrue(Planner.fits(all, 9 * gb))
        assertFalse(Planner.fits(all, 18 * gb))
    }

    @Test
    fun hostIsFilledFirstThenTheFastestWorkersAndTheRestLeftOut() {
        // The host measured slowest on purpose: it still comes first, its layers cost no Wi-Fi hop.
        val host = Member("127.0.0.1:50052", "Red Magic", 6_000, 100, 20.0)
        val fast = Member("192.168.1.20:50052", "Fold", 9_000, 100, 40.0)
        val slow = Member("192.168.1.21:50052", "Flip", 9_000, 100, 10.0)
        // 8 GB of weights need 9523 MB: the host takes its full 1904, the faster Fold the rest, the Flip nothing.
        val plan = Planner.plan(listOf(slow, host, fast), 8 * gb)
        assertEquals(listOf("Red Magic" to 1_904L, "Fold" to 7_619L), plan.map { it.member.name to it.mb })
        // With a big enough host, the workers aren't needed at all.
        val bigHost = host.copy(freeMb = 14_000)
        assertEquals(listOf("Red Magic" to 9_523L), Planner.plan(listOf(slow, bigHost, fast), 8 * gb).map { it.member.name to it.mb })
    }

    @Test
    fun tightFitUsesEveryDeviceByItsMemory() {
        val tab = Member("127.0.0.1:50052", "Tab", 10_000, 100, 20.0)
        val fast = Member("192.168.1.20:50052", "S24", 9_000, 100, 30.0)
        val plan = Planner.plan(listOf(tab, fast), 30 * gb)
        assertEquals(listOf(5_904L, 7_976L), plan.map { it.mb })
        // The host gives up room for the tensors llama-server keeps itself.
        assertEquals(listOf(4_904L, 7_976L), Planner.plan(listOf(tab, fast), 30 * gb, 1_000).map { it.mb })
    }

    @Test
    fun lostMembers() {
        val active = listOf(host.endpoint, s24.endpoint, flip.endpoint)
        val seen = mapOf(
            s24.endpoint to PeerSeen(leaving = true, lastSeenMs = 1_000),
            flip.endpoint to PeerSeen(leaving = false, lastSeenMs = 1_000),
        )
        assertEquals(listOf(s24.endpoint), Planner.lostMembers(active, seen, 5_000, 20_000))
        assertEquals(listOf(s24.endpoint, flip.endpoint), Planner.lostMembers(active, seen, 30_000, 20_000))
        assertEquals(listOf(flip.endpoint), Planner.lostMembers(listOf(host.endpoint, flip.endpoint), emptyMap(), 0, 20_000))
    }
}
