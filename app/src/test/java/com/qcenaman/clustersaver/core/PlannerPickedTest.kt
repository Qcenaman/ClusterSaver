package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerPickedTest {
    private val host = Member("127.0.0.1:50052", "Tab", 10_000, 100)
    private val s24 = Member("192.168.1.20:50052", "S24", 7_000, 60)
    private val flip = Member("192.168.1.21:50052", "Flip", 4_000, 100)
    private val model = 6L * 1024 * 1024 * 1024

    @Test
    fun tickedWorkersAllGetAPart() {
        val all = listOf(host, s24, flip)
        // Left to itself the planner fills the host and one worker and leaves the Flip out.
        assertEquals(listOf("Tab", "S24"), Planner.plan(all, model).map { it.member.name })
        val picked = Planner.plan(all, model, useAll = true)
        assertEquals(listOf("Tab", "S24", "Flip"), picked.map { it.member.name })
        assertTrue(picked.all { it.mb <= Planner.usableMb(it.member) && it.mb > 0 })
        assertTrue(picked.sumOf { it.mb } >= Planner.needMb(model))
        // Each gets a part in proportion to its room: the host the most, the Flip the least.
        assertTrue(picked[0].mb > picked[1].mb && picked[1].mb > picked[2].mb)
    }

    @Test
    fun theLastSplitIsKeptWhileItStillFits() {
        val all = listOf(host, s24, flip)
        val last = Planner.plan(all, model, useAll = true).associate { it.member.name to it.mb }
        val again = Planner.reuse(last, all, model)!!
        assertEquals(last, again.associate { it.member.name to it.mb })
        // A device less (the Flip has no room left), another device, a part that no longer fits: worked out again.
        assertNull(Planner.reuse(last, listOf(host, s24, flip.copy(freeMb = 1_200)), model))
        assertNull(Planner.reuse(last - "Flip", all, model))
        assertNull(Planner.reuse(last + ("Flip" to 9_999L), all, model))
        assertNull(Planner.reuse(last, all, 12L * 1024 * 1024 * 1024))
        assertNull(Planner.reuse(emptyMap(), all, model))
    }
}
