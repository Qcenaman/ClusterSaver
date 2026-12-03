package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoresTest {
    // Top frequencies measured on the S24 Ultra.
    private val s24 = mapOf(
        0 to 2_265_600L, 1 to 2_265_600L, 2 to 3_148_800L, 3 to 3_148_800L,
        4 to 3_148_800L, 5 to 2_956_800L, 6 to 2_956_800L, 7 to 3_398_400L,
    )

    @Test
    fun parsesTheKernelCpuList() {
        assertEquals(listOf(0, 1, 2, 3, 7), Cores.parseCpuList(" 0-3,7\n"))
        assertEquals(listOf(0, 1, 5, 6), Cores.parseCpuList("0-1,5-6"))
        assertEquals(emptyList<Int>(), Cores.parseCpuList("junk"))
    }

    @Test
    fun countsTheBigCoresAndLeavesTheLittleOnesOut() {
        // S24 Ultra: everything but the two 2.27 GHz little cores.
        assertEquals(6, Cores.fastCount(s24))
        // Tab S9 Ultra: 3x 2.02 GHz little, 4x 2.8 GHz, 1x 3.36 GHz.
        val tab = (0..2).associateWith { 2_016_000L } + (3..6).associateWith { 2_803_200L } + mapOf(7 to 3_360_000L)
        assertEquals(5, Cores.fastCount(tab))
        // A phone with no little cores (2 prime, 6 performance) uses all eight.
        val allBig = (0..1).associateWith { 4_600_000L } + (2..7).associateWith { 3_600_000L }
        assertEquals(8, Cores.fastCount(allBig))
        // No frequency information: half the cores, within 2..8.
        assertEquals(4, Cores.fastCount((0..7).associateWith { 0L }))
        assertEquals(2, Cores.fastCount(emptyMap()))
    }

    @Test
    fun spotsSamsungThrottling() {
        assertTrue(Cores.throttled("5:cpuset:/abnormal 4:cpu:/ "))
        assertTrue(Cores.throttled("3:cpuset:/background\n2:cpu:/background"))
        assertFalse(Cores.throttled("5:cpuset:/foreground 4:cpu:/ "))
    }
}
