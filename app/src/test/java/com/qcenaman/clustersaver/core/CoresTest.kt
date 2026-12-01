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
    fun countsOnlyFastCoresTheProcessMayUse() {
        // Foreground group (cores 0-6): five cores within 80% of the best one.
        assertEquals(5, Cores.fastCount(s24.filterKeys { it <= 6 }))
        // Samsung's background/abnormal group (0-1, 5-6): only two.
        assertEquals(2, Cores.fastCount(s24.filterKeys { it in setOf(0, 1, 5, 6) }))
        // No frequency information: half the cores, within 2..6.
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
