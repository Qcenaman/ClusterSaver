package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RosterTest {
    private val rm = "aaaaaaaaaaa1"
    private val fold = "bbbbbbbbbbb2"
    private val tab = "ccccccccccc3"
    private val s24 = "ddddddddddd4"

    private fun known(id: String, name: String, speed: Double, seen: Long, state: String = "IDLE") =
        Known(id, name, "192.168.1.${id.last()}", 50052, speed, 9000, 16000, state, seen)

    @Test
    fun presenceGoesThereAndBack() {
        val k = known(rm, "Red Magic | 12", 61.3, 5, "WORKER_RUNNING+K")
        val (back, plan) = Roster.decodePresence(Roster.encodePresence(k, 42), 1000)!!
        assertEquals(42L, plan)
        assertEquals(k.copy(name = "Red Magic   12", seenMs = 1000), back)
        assertNull(Roster.decodePresence("CSP|bad|x|192.168.1.2|1|1|1|1|IDLE|1", 0))
        assertNull(Roster.decodePresence("CSP|$rm|x|192.168.1.2|1|1|1|1|rm -rf|1", 0))
    }

    @Test
    fun theListKeepsEveryDeviceAndDropsBadEntries() {
        val list = listOf(known(rm, "Red Magic", 61.3, 1_700_000_000_000), known(fold, "Fold, 8", 48.0, 1_700_000_001_000))
        val back = Roster.decodeList(Roster.encodeList(list) + ";zz,bad,1.2.3.4,1,1,1,1")
        assertEquals(listOf(rm, fold), back.map { it.id })
        assertEquals("Fold  8", back[1].name)
        assertEquals(1_700_000_001_000, back[1].seenMs)
        assertEquals("", back[1].state)
    }

    @Test
    fun hostIsOnlyOneDevice() {
        var p = Plan.EMPTY.withHost(rm, true, 1).withWorker(fold, true, 2).withWorker(tab, true, 3)
        assertEquals(setOf(rm, fold, tab), p.members)
        p = p.withHost(fold, true, 4)
        assertEquals(fold, p.hostId)
        assertEquals(setOf(tab), p.workerIds)
        p = p.withWorker(fold, true, 5)
        assertEquals("", p.hostId)
        assertEquals(setOf(fold, tab), p.workerIds)
        assertEquals(p, p.withHost(rm, false, 6))
        assertEquals(setOf(tab), p.without(fold, 7).workerIds)
    }

    @Test
    fun planAndOrdersGoThereAndBack() {
        val plan = Plan(1234, rm, setOf(tab, fold))
        assertEquals(plan, Roster.decodePlan(Roster.encodePlan(plan)))
        assertNull(Roster.decodePlan("CSL|1|$rm|bad"))
        val g = Go(99, plan, ModelProfile("Qwen3.6 35B", "https://h.co/x/Qwen_Qwen3.6-35B-A3B-Q4_K_M.gguf", 8192))
        assertEquals(g, Roster.decodeGo(Roster.encodeGo(g)))
        assertNull(Roster.decodeGo(Roster.encodeGo(g.copy(plan = plan.copy(hostId = "")))))
        assertNull(Roster.decodeGo(Roster.encodeGo(g.copy(profile = g.profile.copy(url = "http://h.co/x/a.gguf")))))
        assertNull(Roster.decodeGo(Roster.encodeGo(g.copy(profile = g.profile.copy(url = "https://h.co/x/a.gguf; reboot")))))
        assertEquals(77L, Roster.decodeStop(Roster.encodeStop(77)))
        assertEquals(fold to 5L, Roster.decodeForget(Roster.encodeForget(fold, 5)))
        assertTrue(Roster.fresh(1_000_000, 1_100_000))
        assertFalse(Roster.fresh(1_000_000, 2_000_000))
    }

    @Test
    fun theModelListGoesThereAndBack() {
        val list = listOf(
            ModelProfile("Qwen3.6 35B-A3B (Q4)", "https://huggingface.co/b/Q/resolve/main/Qwen_Qwen3.6-35B-A3B-Q4_K_M.gguf", 65536),
            ModelProfile("Smoke, test", "https://h.co/a/Qwen3-1.7B-Q4_K_M.gguf", 8192),
        )
        val (v, back) = Roster.decodeModels(Roster.encodeModels(42, list))!!
        assertEquals(42L, v)
        assertEquals(listOf(list[0], list[1].copy(name = "Smoke  test")), back)
        assertNull(Roster.decodeModels("CSM|1|8192,x,https://h.co/a,b.gguf"))
        assertNull(Roster.decodeModels("CSM|1|8192,x,http://h.co/a.gguf"))
    }

    @Test
    fun freshestReportWinsAndForgottenStaysOut() {
        val old = known(fold, "Fold", 48.0, 100, "WORKER_RUNNING")
        var list = Roster.merge(emptyList(), old, emptyMap())
        assertEquals(list, Roster.merge(list, old.copy(name = "Older", seenMs = 50), emptyMap()))
        // Heard of through another device: newer address, but state and free memory stay as last heard first-hand.
        list = Roster.merge(list, old.copy(ip = "192.168.1.99", state = "", freeMb = 0, seenMs = 200), emptyMap())
        assertEquals("192.168.1.99", list.single().ip)
        assertEquals("WORKER_RUNNING", list.single().state)
        assertEquals(9000L, list.single().freeMb)
        assertEquals(emptyList<Known>(), Roster.merge(emptyList(), old, mapOf(fold to 100L)))
        assertEquals(1, Roster.merge(emptyList(), old.copy(seenMs = 101), mapOf(fold to 100L)).size)
    }

    @Test
    fun hostFirstThenWorkersFastestFirstAndNamesResolve() {
        val list = listOf(known(s24, "S24 Ultra", 40.0, 1), known(tab, "Tab S9", 35.0, 1), known(rm, "Red Magic", 61.0, 1), known(fold, "Fold", 48.0, 1))
        val plan = Plan(1, tab, setOf(s24, rm))
        assertEquals(listOf(tab, rm, s24, fold), Roster.ordered(list, plan).map { it.id })
        assertEquals(rm, Roster.resolve(list, "red magic"))
        assertEquals(fold, Roster.resolve(list, "fol"))
        assertEquals(s24, Roster.resolve(list, "192.168.1.4"))
        assertNull(Roster.resolve(list, "S"))
        assertEquals(mapOf(fold to 5L), Roster.parseForgotten(Roster.encodeForgotten(mapOf(fold to 5L)) + ",junk"))
    }
}
