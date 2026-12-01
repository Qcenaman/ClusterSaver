package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitViewTest {
    private val log = """
        load_tensors: offloading 40 repeating layers to GPU
        load_tensors: offloaded 41/41 layers to GPU
        load_tensors:   CPU_Mapped model buffer size =   612.50 MiB
        load_tensors: RPC0[127.0.0.1:50052] model buffer size =  1547.20 MiB
        load_tensors: RPC1[192.168.1.20:50052] model buffer size =  6040.90 MiB
    """.trimIndent()

    @Test
    fun readsWhatEachDeviceHolds() {
        val names = mapOf("127.0.0.1:50052" to "Tab (host)", "192.168.1.20:50052" to "S24")
        val held = SplitView.merge(SplitView.parse(log).map { Held(SplitView.label(it.name, names, "Tab (host)"), it.mb) })
        // The host's own layers and the output layer it keeps are one device.
        assertEquals(listOf(Held("S24", 6040), Held("Tab (host)", 2159)), held)
        assertEquals("41 of 41 layers shared out", SplitView.layers(log))
    }

    @Test
    fun drawsOneBarPerDevice() {
        val text = SplitView.bars(listOf(Held("S24", 6000), Held("Tab (host)", 2000)))
        val lines = text.lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("S24         █████████░░░  6000 MB  75%"))
        assertTrue(lines[1].startsWith("Tab (host)  ███░░░░░░░░░  2000 MB  25%"))
        assertEquals("Total 8000 MB", lines[2])
        assertEquals("", SplitView.bars(emptyList()))
    }
}
