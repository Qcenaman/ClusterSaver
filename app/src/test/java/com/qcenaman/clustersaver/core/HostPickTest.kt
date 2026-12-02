package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostPickTest {
    private val fold = BenchCard("aaaaaaaaaaaa", "Fold", "192.168.1.120", 9000, 15000, 40.9, 6)
    private val flip = BenchCard("bbbbbbbbbbbb", "Flip", "192.168.1.61", 3100, 7100, 31.8, 4)
    private val redMagic = BenchCard("cccccccccccc", "Red Magic", "192.168.1.172", 7100, 15200, 20.7, 5)

    @Test
    fun roundTrip() {
        assertEquals(fold, HostPick.decode(fold.encode()))
        assertNull(HostPick.decode("CS2|x|1.2.3.4|1|2|3|4|5"))
        assertNull(HostPick.decode("CSB1|notanid|Fold|192.168.1.120|1|2|3|4"))
        assertNull(HostPick.decode("CSB1|aaaaaaaaaaaa|Fold|evil host|1|2|3|4"))
    }

    @Test
    fun fastButSmallDeviceDoesNotOutrankARoomyOne() {
        assertEquals(listOf("Fold", "Red Magic", "Flip"), HostPick.rank(listOf(flip, redMagic, fold)).map { it.name })
    }

    @Test
    fun saysWhenAnotherDeviceIsClearlyBetter() {
        val all = listOf(fold, flip, redMagic)
        assertEquals(fold, HostPick.better(all, redMagic.id))
        assertNull(HostPick.better(all, fold.id))
        val twin = fold.copy(id = "dddddddddddd", name = "Twin", speed = 42.0)
        assertNull(HostPick.better(listOf(fold, twin), fold.id))
        assertTrue(HostPick.advice(all, redMagic.id).startsWith("Fold looks better"))
        assertTrue(HostPick.advice(listOf(fold), fold.id).startsWith("No other device answered"))
        assertTrue(HostPick.table(all, fold.id).lines().first().endsWith("(this device)  <- best host"))
    }
}
