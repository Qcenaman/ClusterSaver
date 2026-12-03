package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptsTest {
    private val endpoints = listOf("127.0.0.1:50052", "192.168.1.20:50052")

    /** Every pkill/pgrep -f pattern in [script]. */
    private fun killPatterns(script: String): List<String> =
        Regex("p(?:kill|grep) -f '([^']*)'").findAll(script).map { it.groupValues[1] }.toList()

    @Test
    fun processPatternsNeverMatchTheScriptsOwnCommandLine() {
        // A plain 'build/bin/rpc-server' also matches the "bash -c" running the script, so pkill killed itself.
        val scripts = listOf(
            Scripts.health(),
            Scripts.startRpc("0.0.0.0", 50052, 4),
            Scripts.startServer("m.gguf", endpoints, listOf(1, 1), 4096, 4),
            Scripts.stopServer(),
            Scripts.stopAll(),
        )
        for (s in scripts) {
            val patterns = killPatterns(s)
            assertTrue("no pkill/pgrep found in: $s", patterns.isNotEmpty())
            // What pgrep -f sees for the script itself: Termux runs it as bash -c <script>.
            val ownCommandLine = "/data/data/com.termux/files/usr/bin/bash -c " + s.replace('\n', ' ')
            for (p in patterns) {
                assertFalse("pattern '$p' matches the script's own command line", Regex(p).containsMatchIn(ownCommandLine))
            }
        }
        val rpc = Regex("^[^ ]*build/bin/[r]pc-server")
        val llama = Regex("^[^ ]*build/bin/[l]lama-server")
        assertEquals(listOf(llama.pattern, rpc.pattern), killPatterns(Scripts.stopAll()))
        val home = "/data/data/com.termux/files/home/llama.cpp/build/bin"
        assertTrue(rpc.containsMatchIn("$home/rpc-server -H 0.0.0.0 -p 50052 -t 4 -c"))
        assertTrue(llama.containsMatchIn("$home/llama-server -m x.gguf --rpc 1.2.3.4:50052"))
    }

    @Test
    fun modelSizeIsReadThroughASymlink() {
        // A model symlinked from /sdcard was measured as the link itself (0 MB) and the host tried to load it alone.
        val s = Scripts.prepareModel("https://example.com/m.gguf", "m.gguf")
        assertTrue(s.contains("SIZE=\$(stat -L -c %s 'm.gguf')"))
        assertFalse(Regex("stat -c").containsMatchIn(s))
    }

    @Test
    fun serverCommandHasSplitAndRpc() {
        val s = Scripts.startServer("Qwen3-14B-Q4_K_M.gguf", endpoints, listOf(8976, 3585), 4096, 4)
        assertTrue(s.contains("--rpc 127.0.0.1:50052,192.168.1.20:50052"))
        assertTrue(s.contains("--tensor-split 8976,3585"))
        assertTrue(s.contains("-ngl 999"))
        assertTrue(s.contains("\$HOME/models/Qwen3-14B-Q4_K_M.gguf"))
        assertFalse(s.contains("@"))
    }

    @Test
    fun serverKeepsTheOutputLayerOnTheHostWhenTheBuildCan() {
        val s = Scripts.startServer("m.gguf", endpoints, listOf(1, 1), 4096, 4)
        assertTrue(s.contains("grep -q -e '--override-tensor'; then OT='^(output|token_embd)\\.weight\$=CPU'; fi"))
        assertTrue(s.contains("\${OT:+-ot \"\$OT\"}"))
        assertFalse(Scripts.startServer("m.gguf", endpoints, listOf(1, 1), 4096, 4, keepOutputOnHost = false).contains("--override-tensor"))
    }

    @Test
    fun setupBuildsTheRpcServerUnderItsNewOrOldName() {
        val s = Scripts.setup()
        org.junit.Assert.assertTrue(s.contains("--target ggml-rpc-server || "))
        org.junit.Assert.assertTrue(s.contains("ln -sf ggml-rpc-server build/bin/rpc-server"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsafeFileName() {
        Scripts.prepareModel("https://x/y.gguf", "a b;rm -rf.gguf")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBadEndpoint() {
        Scripts.startServer("m.gguf", listOf("1.2.3.4:5;reboot"), listOf(1), 4096, 4)
    }

    @Test
    fun quoting() {
        assertEquals("'it'\\''s'", Scripts.quote("it's"))
    }

    @Test
    fun parseValues() {
        assertEquals(1234L, Scripts.parseSize("downloading\nSIZE=1234\n"))
        assertNull(Scripts.parseSize("nothing"))
        assertEquals("0-6", Scripts.parseValue("CPUS=0-6\nCGROUP=4:cpuset:/foreground \nTHREADS=5\nRPC_OK", "CPUS"))
    }

    @Test
    fun fileFromUrl() {
        assertEquals("m.gguf", Scripts.fileFromUrl("https://huggingface.co/a/b/resolve/main/m.gguf?download=true"))
        assertTrue(Scripts.isValidModelFile("Qwen3-1.7B-Q4_K_M.gguf"))
        assertFalse(Scripts.isValidModelFile("readme.md"))
    }

    @Test
    fun rpcBindsWhereAskedWithFixedOrAutomaticThreads() {
        val fixed = Scripts.startRpc("0.0.0.0", 50052, 6)
        assertTrue(fixed.contains("T=6\n"))
        assertTrue(fixed.contains("rpc-server -H 0.0.0.0 -p 50052 -t \"\$T\" -c"))
        assertTrue(Scripts.startRpc("0.0.0.0", 50052, 0).contains("T=\$(cs_threads)\n"))
    }
}
