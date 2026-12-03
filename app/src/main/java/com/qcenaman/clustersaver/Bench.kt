package com.qcenaman.clustersaver

import com.qcenaman.clustersaver.core.Cores
import com.qcenaman.clustersaver.core.Scripts
import java.io.File

/** Measures this device: its big cores and how fast it reads memory. */
object Bench {
    @Volatile private var cached = 0.0

    /** The app's APK, so the measurement can run as shell on the big cores. Set by [Cluster.init]. */
    @Volatile var apkPath: String? = null

    /** The cores this app may use right now (Android narrows this for background apps). */
    fun allowedCpus(): List<Int> = runCatching {
        File("/proc/self/status").readLines()
            .first { it.startsWith("Cpus_allowed_list:") }
            .substringAfter(':')
            .let(Cores::parseCpuList)
    }.getOrDefault(emptyList()).ifEmpty { (0 until Runtime.getRuntime().availableProcessors()).toList() }

    /** Every core the phone has, whatever group this app is in. llama.cpp runs as shell and may use all of them. */
    fun allCpus(): List<Int> = runCatching {
        Cores.parseCpuList(File("/sys/devices/system/cpu/present").readText())
    }.getOrDefault(emptyList()).ifEmpty { allowedCpus() }

    fun fastCores(): Int = Cores.fastCount(
        allCpus().associateWith { cpu ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            }.getOrDefault(0L)
        }
    )

    val lastGbps: Double get() = cached

    /**
     * Memory read speed in GB/s. Token generation is limited by how fast weights stream from RAM, so this
     * ranks devices better than core counts do. Measured once per app start.
     */
    fun memGbps(): Double {
        if (cached > 0) return cached
        cached = best(1)
        return cached
    }

    /**
     * Measures again (best of [runs]) and returns the best speed known for this device: a test that ran while
     * the phone was busy (Kill all, the freezer, another test) can't push a fast device down the ranking.
     * One test at a time, so two callers never slow each other down.
     */
    @Synchronized
    fun fresh(runs: Int = 5): Double {
        remember(best(runs))
        return cached
    }

    /** Keeps [gbps] if it beats what is known (for the best result saved from earlier runs). */
    fun remember(gbps: Double) {
        if (gbps > cached) cached = gbps
    }

    /**
     * Runs as shell on the big cores through Shizuku, the way llama.cpp runs. Measured inside the app instead,
     * a screen-off phone gives a fraction of its real speed, because Android keeps background apps on little cores.
     */
    private fun best(runs: Int): Double {
        val apk = apkPath
        if (apk != null && ShizukuShell.granted()) {
            val out = runCatching { ShizukuShell.exec(Scripts.bench(apk, runs)).second }
                .getOrElse { "error: ${it.message}" }
            val v = Scripts.parseValue(out, "GBPS")?.toDoubleOrNull()
            if (v != null && v > 0) return v
            Cluster.log("Memory test as shell failed, measuring inside the app instead (slower): " + out.trim().takeLast(200))
        }
        return (1..runs).maxOf { runCatching { measure(fastCores()) }.getOrDefault(0.0) }
    }

    /** Reads 128 MB with [n] threads; returns GB/s. */
    fun measure(n: Int): Double {
        val threads = n.coerceIn(1, 16)
        val per = (128 shl 20) / 8 / threads
        val data = Array(threads) { LongArray(per) { 1L } }
        val sums = LongArray(threads)
        val passes = 4
        val work = { t: Int ->
            val p = data[t]
            var a = 0L; var b = 0L; var c = 0L; var d = 0L
            repeat(passes) {
                var i = 0
                while (i + 4 <= per) {
                    a += p[i]; b += p[i + 1]; c += p[i + 2]; d += p[i + 3]
                    i += 4
                }
            }
            sums[t] = a + b + c + d
        }
        work(0) // warm up
        val start = System.nanoTime()
        val pool = (0 until threads).map { t -> Thread { work(t) }.apply { start() } }
        pool.forEach { it.join() }
        val secs = (System.nanoTime() - start) / 1e9
        val bytes = threads.toDouble() * per * 8 * passes
        return if (secs > 0 && sums[0] > 0) bytes / secs / 1e9 else 0.0
    }
}

/** Entry point for app_process: the memory test run as shell (see [Scripts.bench]). Prints GBPS=<value>. */
object BenchMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val n = args.getOrNull(0)?.toIntOrNull() ?: Bench.fastCores()
        val runs = (args.getOrNull(1)?.toIntOrNull() ?: 5).coerceIn(1, 7)
        val best = (1..runs).maxOf { runCatching { Bench.measure(n) }.getOrDefault(0.0) }
        println("GBPS=$best")
    }
}
