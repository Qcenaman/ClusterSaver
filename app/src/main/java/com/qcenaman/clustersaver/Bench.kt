package com.qcenaman.clustersaver

import com.qcenaman.clustersaver.core.Cores
import java.io.File

/** Measures this device: which cores it may use and how fast it reads memory. */
object Bench {
    @Volatile private var cached = 0.0

    fun allowedCpus(): List<Int> = runCatching {
        File("/proc/self/status").readLines()
            .first { it.startsWith("Cpus_allowed_list:") }
            .substringAfter(':')
            .let(Cores::parseCpuList)
    }.getOrDefault(emptyList()).ifEmpty { (0 until Runtime.getRuntime().availableProcessors()).toList() }

    fun fastCores(): Int = Cores.fastCount(
        allowedCpus().associateWith { cpu ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            }.getOrDefault(0L)
        }
    )

    val lastGbps: Double get() = cached

    /**
     * Memory read speed in GB/s. Token generation is limited by how fast weights stream from RAM, so this
     * ranks devices better than core counts do. Takes well under a second; measured once per app start.
     */
    fun memGbps(): Double {
        if (cached > 0) return cached
        cached = try {
            measure()
        } catch (t: Throwable) {
            0.0
        }
        return cached
    }

    /** Measures again (best of [runs]) instead of using the value kept from the app's start. */
    fun fresh(runs: Int = 3): Double {
        val best = (1..runs).maxOf { runCatching { measure() }.getOrDefault(0.0) }
        if (best > 0) cached = best
        return best
    }

    private fun measure(): Double {
        val n = fastCores()
        val per = (64 shl 20) / 8 / n // 64 MB in total
        val data = Array(n) { LongArray(per) { 1L } }
        val sums = LongArray(n)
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
        val pool = (0 until n).map { t -> Thread { work(t) }.apply { start() } }
        pool.forEach { it.join() }
        val secs = (System.nanoTime() - start) / 1e9
        val bytes = n.toDouble() * per * 8 * passes
        return if (secs > 0 && sums[0] > 0) bytes / secs / 1e9 else 0.0
    }
}
