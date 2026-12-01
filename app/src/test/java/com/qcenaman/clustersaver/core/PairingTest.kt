package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingTest {
    @Test
    fun qrRoundTrip() {
        val p = Paired("0123456789ab", "S24 Ultra & co", "192.168.1.20", 50052)
        assertEquals(p, Pairing.parse(Pairing.qr(p)))
    }

    @Test
    fun rejectsOtherCodes() {
        assertNull(Pairing.parse("https://example.com"))
        assertNull(Pairing.parse("privatelm://worker?host=192.168.1.20&port=50052"))
        assertNull(Pairing.parse("clustersaver://worker?id=short&ip=192.168.1.20&port=50052"))
        assertNull(Pairing.parse("clustersaver://worker?id=0123456789ab&ip=192.168.1.20;reboot&port=50052"))
        assertNull(Pairing.parse("clustersaver://worker?id=0123456789ab&ip=192.168.1.20&port=0"))
    }
}
