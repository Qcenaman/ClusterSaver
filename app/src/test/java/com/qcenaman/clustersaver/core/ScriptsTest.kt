package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptsTest {
    private val endpoints = listOf("127.0.0.1:50052", "192.168.1.20:50052")
    private val model = "/sdcard/Download/Qwen3-14B-Q4_K_M.gguf"
    private val bin = "/data/local/tmp/clustersaver/${Scripts.LLAMA_BUILD}"

    /** Every pkill/pgrep -f pattern in [script]. */
    private fun killPatterns(script: String): List<String> =
        Regex("p(?:kill|grep) -f '([^']*)'").findAll(script).map { it.groupValues[1] }.toList()

    @Test
    fun processPatternsFindTheServersButNeverTheScriptItself() {
        val scripts = listOf(
            Scripts.health(),
            Scripts.rpcAlive(),
            Scripts.startRpc("0.0.0.0", 50052, 4),
            Scripts.startServer(model, endpoints, listOf(1, 1), 4096, 4),
            Scripts.stopServer(),
            Scripts.stopAll(),
        )
        for (s in scripts) {
            val patterns = killPatterns(s)
            assertTrue("no pkill/pgrep found in: $s", patterns.isNotEmpty())
            // What pgrep -f sees for the script itself: Shizuku runs it as sh -c <script>.
            val own = "sh -c " + s.replace('\n', ' ')
            for (p in patterns) assertFalse("pattern '$p' matches its own script", Regex(p).containsMatchIn(own))
        }
        val rpc = Regex(Scripts.RPC_PATTERN)
        val llama = Regex(Scripts.SERVER_PATTERN)
        assertEquals(listOf(llama.pattern, rpc.pattern), killPatterns(Scripts.stopAll()))
        assertTrue(rpc.containsMatchIn("$bin/ggml-rpc-server -H 0.0.0.0 -p 50052 -t 4 -c"))
        assertTrue(llama.containsMatchIn("$bin/llama-server -m $model --rpc 1.2.3.4:50052"))
        assertFalse(rpc.containsMatchIn("/data/data/com.termux/files/home/llama.cpp/build/bin/rpc-server -H 0.0.0.0"))
    }

    @Test
    fun runsTheOfficialBuildAsShellPinnedToTheBigCores() {
        val s = Scripts.startRpc("0.0.0.0", 50052, 0)
        assertFalse(s.contains("termux"))
        assertTrue(s.contains("export HOME=/data/local/tmp/clustersaver LD_LIBRARY_PATH=$bin"))
        assertTrue(s.contains("setsid nohup \$TS $bin/ggml-rpc-server -H 0.0.0.0 -p 50052 -t \"\$T\" -c"))
        assertTrue(s.contains("T=\$CS_N\n"))
        assertTrue(s.contains("TS=\"taskset \$CS_MASK\""))
        // Big cores: at least 70% of the fastest core's top frequency, the same rule as Cores.fastCount.
        assertTrue(s.contains("-ge \$(( top * 70 ))"))
        assertFalse(s.contains("@"))
        assertTrue(Scripts.startRpc("0.0.0.0", 50052, 6).contains("T=6\n"))
    }

    @Test
    fun installsThePinnedReleaseAndKeepsOnlyWhatTheClusterRuns() {
        assertTrue(Scripts.LLAMA_URL.endsWith("/${Scripts.LLAMA_BUILD}/llama-${Scripts.LLAMA_BUILD}-bin-android-arm64.tar.gz"))
        assertEquals(64, Scripts.LLAMA_SHA256.length)
        val s = Scripts.install("/storage/emulated/0/Android/data/com.qcenaman.clustersaver/files/llama.tar.gz")
        assertTrue(s.contains("tar -xzf '/storage/emulated/0/Android/data/com.qcenaman.clustersaver/files/llama.tar.gz' --no-same-owner -C "))
        assertTrue(s.contains("if [ \"\$f\" != llama-server ]; then rm -f \"\$f\"; fi"))
        assertTrue(s.contains("if [ \"\$f\" != libllama-server-impl.so ]; then rm -f \"\$f\"; fi"))
        assertTrue(s.contains("echo SETUP_OK"))
        assertTrue(Scripts.installed().contains("test -x $bin/ggml-rpc-server"))
    }

    @Test
    fun looksForTheModelInDownloadFirstAndReadsItsSizeThroughSymlinks() {
        val paths = Scripts.modelPaths("m.gguf", "/storage/emulated/0/Android/data/x/files/models")
        assertEquals(listOf("/sdcard/Download/m.gguf", "/storage/emulated/0/Android/data/x/files/models/m.gguf"), paths)
        val s = Scripts.locateModel(paths)
        assertTrue(s.contains("SIZE=\$(stat -L -c %s \"\$p\")"))
        assertTrue(s.contains("echo MISSING"))
        assertEquals(listOf("/sdcard/Download/m.gguf"), Scripts.modelPaths("m.gguf", null))
    }

    @Test
    fun serverCommandHasSplitRpcAndTheModelPath() {
        val s = Scripts.startServer(model, endpoints, listOf(8976, 3585), 4096, 4)
        assertTrue(s.contains("--rpc 127.0.0.1:50052,192.168.1.20:50052"))
        assertTrue(s.contains("--tensor-split 8976,3585"))
        assertTrue(s.contains("-ngl 999"))
        assertTrue(s.contains("-m '$model'"))
        assertTrue(s.contains("-ot '^(output|token_embd)\\.weight\$=CPU'"))
        assertTrue(s.contains("--fit off"))
        assertTrue("one chat gets the whole context", s.contains(" -np 1 -c 4096 "))
        assertFalse(Scripts.startServer(model, endpoints, listOf(1, 1), 4096, 4, keepOutputOnHost = false).contains(" -ot "))
    }

    @Test
    fun benchRunsTheAppsOwnCodeAsShell() {
        // A real install path from the tablet: the folder names contain ~~ and ==.
        val apk = "/data/app/~~16oPlcTX68zt7Gt_J2Pk_A==/com.qcenaman.clustersaver-nRmHsEOL7kNumlpJqlLoig==/base.apk"
        val s = Scripts.bench(apk)
        assertTrue(s.contains("\$TS app_process -Djava.class.path='$apk' /system/bin com.qcenaman.clustersaver.BenchMain \$CS_N 5"))
    }

    @Test
    fun rejectsUnsafeInput() {
        val bad = listOf<() -> Unit>(
            { Scripts.startServer("/sdcard/a b;rm -rf.gguf", endpoints, listOf(1, 1), 4096, 4) },
            { Scripts.modelPaths("a b;rm -rf.gguf", null) },
            { Scripts.startServer(model, listOf("1.2.3.4:5;reboot"), listOf(1), 4096, 4) },
            { Scripts.install("/sdcard/x';reboot;'.tar.gz") },
            { Scripts.bench("relative/base.apk") },
        )
        for (f in bad) {
            val e = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { f() }
            assertTrue(e.message.orEmpty().isNotEmpty() || e is IllegalArgumentException)
        }
    }

    @Test
    fun quoting() {
        assertEquals("'it'\\''s'", Scripts.quote("it's"))
    }

    @Test
    fun parseValues() {
        assertEquals(1234L, Scripts.parseSize("MODEL=/sdcard/Download/m.gguf\nSIZE=1234\n"))
        assertEquals("/sdcard/Download/m.gguf", Scripts.parseValue("MODEL=/sdcard/Download/m.gguf\nSIZE=1", "MODEL"))
        assertNull(Scripts.parseSize("MISSING"))
        assertEquals("3-7", Scripts.parseValue("CPUS=3-7\nCGROUP=4:cpuset:/ \nTHREADS=5\nRPC_OK", "CPUS"))
    }

    @Test
    fun fileFromUrl() {
        assertEquals("m.gguf", Scripts.fileFromUrl("https://huggingface.co/a/b/resolve/main/m.gguf?download=true"))
        assertTrue(Scripts.isValidModelFile("Qwen3-1.7B-Q4_K_M.gguf"))
        assertFalse(Scripts.isValidModelFile("readme.md"))
    }
}
