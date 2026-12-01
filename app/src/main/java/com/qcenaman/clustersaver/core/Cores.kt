package com.qcenaman.clustersaver.core

/** CPU facts that decide how many threads llama.cpp gets and whether Android is holding it back. */
object Cores {
    /** "0-3,7" -> [0, 1, 2, 3, 7] (the kernel's Cpus_allowed_list format). */
    fun parseCpuList(text: String): List<Int> = text.trim().split(',').flatMap { part ->
        val a = part.substringBefore('-').trim().toIntOrNull()
        val b = part.substringAfter('-').trim().toIntOrNull()
        if (a == null || b == null || b < a || b - a > 255) emptyList() else (a..b).toList()
    }.distinct()

    /**
     * One thread per fast core the process may run on, never more: llama.cpp threads wait for each
     * other every step, so a thread on a slow core slows all of them. [maxFreq] maps each allowed
     * core to its top frequency (0 if unknown).
     */
    fun fastCount(maxFreq: Map<Int, Long>): Int {
        if (maxFreq.isEmpty()) return 2
        val top = maxFreq.values.max()
        val fast = if (top > 0) maxFreq.count { it.value * 10 >= top * 8 } else maxFreq.size / 2
        return fast.coerceIn(2, 6)
    }

    /** Samsung parks heavy background work in an "abnormal" or background group that only has slow cores. */
    fun throttled(cgroup: String): Boolean = cgroup.split(' ', '\n').map { it.trim() }.any {
        it.endsWith("/abnormal") || it.endsWith("cpu:/background") || it.endsWith("cpuset:/background")
    }
}
