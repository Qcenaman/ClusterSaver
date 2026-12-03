package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTest {
    @Test
    fun setsRoleAndShare() {
        val c = Remote.parse(mapOf("cmd" to "role", "role" to "Host", "share" to "60", "name" to "Tab|S9"))
        assertEquals(RemoteCmd.Configure(true, "Tab S9", 60, null, null, null), c)
        assertEquals(RemoteCmd.Configure(false, null, null, null, false, null), Remote.parse(mapOf("cmd" to "config", "role" to "worker", "freeze" to "off")))
    }

    @Test
    fun rejectsBadValues() {
        assertTrue(Remote.parse(emptyMap()) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "role", "role" to "boss")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "role", "share" to "0")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "config")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "pair", "id" to "xyz", "ip" to "192.168.1.5")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "pair", "id" to "abcdef012345", "ip" to "phone; rm")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "profile", "name" to "x", "url" to "https://a.b/model.zip")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "dance")) is RemoteCmd.Bad)
    }

    @Test
    fun contextIsKeptBetween8kAnd128k() {
        assertEquals(RemoteCmd.Context(65536), Remote.parse(mapOf("cmd" to "ctx", "ctx" to "65536")))
        assertEquals(RemoteCmd.Context(131072), Remote.parse(mapOf("cmd" to "context", "ctx" to "131072")))
        assertTrue(Remote.parse(mapOf("cmd" to "ctx", "ctx" to "4096")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "ctx", "ctx" to "262144")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "ctx")) is RemoteCmd.Bad)
        assertTrue(Remote.parse(mapOf("cmd" to "profile", "name" to "x", "url" to "https://a.b/m.gguf", "ctx" to "2048")) is RemoteCmd.Bad)
        val p = Remote.parse(mapOf("cmd" to "profile", "name" to "x", "url" to "https://a.b/m.gguf")) as RemoteCmd.Profile
        assertEquals(8192, p.profile.ctx)
    }

    @Test
    fun pairsAWorkerWithTheDefaultPort() {
        val c = Remote.parse(mapOf("cmd" to "pair", "id" to "abcdef012345", "ip" to "192.168.1.5", "name" to "S24"))
        assertEquals(RemoteCmd.Pair(Paired("abcdef012345", "S24", "192.168.1.5", 50052)), c)
    }

    @Test
    fun plainCommands() {
        assertEquals(RemoteCmd.KillAll, Remote.parse(mapOf("cmd" to "killall")))
        assertEquals(RemoteCmd.Restore, Remote.parse(mapOf("cmd" to "RESTORE")))
        assertEquals(RemoteCmd.Bench, Remote.parse(mapOf("cmd" to "bench")))
        assertEquals(RemoteCmd.Compare, Remote.parse(mapOf("cmd" to "besthost")))
        assertEquals(RemoteCmd.Log(200), Remote.parse(mapOf("cmd" to "log", "lines" to "999")))
        val p = Remote.parse(mapOf("cmd" to "profile", "name" to "Coder", "url" to "https://a.b/m.gguf", "ctx" to "65536"))
        assertEquals(RemoteCmd.Profile(ModelProfile("Coder", "https://a.b/m.gguf", 65536)), p)
    }
}
