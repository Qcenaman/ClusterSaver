package com.qcenaman.clustersaver.core

import kotlin.math.roundToInt

/** What a worker broadcasts on the LAN every few seconds. Plain text so it needs no JSON library. */
data class Announcement(
    val name: String,
    val ip: String,
    val port: Int,
    val freeMb: Long,
    val sharePct: Int,
    val ready: Boolean,
    val leaving: Boolean,
    /** Permanent device ID, so the host knows the worker again after its IP changes. Empty from v0.1 workers. */
    val id: String = "",
    /** Memory read speed in GB/s (0 = not measured). Ranks devices by how fast they generate. */
    val speed: Double = 0.0,
) {
    val endpoint: String get() = "$ip:$port"

    /** What the host files this worker under. */
    val key: String get() = id.ifEmpty { endpoint }

    fun encode(): String = listOf(
        PREFIX,
        Pairing.cleanName(name),
        ip,
        port,
        freeMb,
        sharePct,
        if (ready) 1 else 0,
        if (leaving) 1 else 0,
        id,
        (speed * 10).roundToInt().coerceIn(0, 9999),
    ).joinToString("|")

    companion object {
        const val PREFIX = "CS2"
        private const val OLD_PREFIX = "CS1"
        private val IP = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        fun decode(text: String): Announcement? {
            val p = text.trim().split("|")
            val v2 = p.size == 10 && p[0] == PREFIX
            val v1 = p.size == 8 && p[0] == OLD_PREFIX
            if (!(v1 || v2) || !IP.matches(p[2])) return null
            if (v2 && p[8].isNotEmpty() && !Pairing.ID.matches(p[8])) return null
            return try {
                val port = p[3].toInt()
                if (port !in 1..65535) return null
                Announcement(
                    name = p[1],
                    ip = p[2],
                    port = port,
                    freeMb = p[4].toLong(),
                    sharePct = p[5].toInt().coerceIn(0, 100),
                    ready = p[6] == "1",
                    leaving = p[7] == "1",
                    id = if (v2) p[8] else "",
                    speed = if (v2) p[9].toInt().coerceIn(0, 9999) / 10.0 else 0.0,
                )
            } catch (e: NumberFormatException) {
                null
            }
        }
    }
}
