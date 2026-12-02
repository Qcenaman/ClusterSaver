package com.qcenaman.clustersaver.core

import java.util.Locale
import kotlin.math.roundToInt

/** One device's numbers for the "who should host" comparison, sent as plain text over the LAN. */
data class BenchCard(
    val id: String,
    val name: String,
    val ip: String,
    val freeMb: Long,
    val totalMb: Long,
    /** Memory read speed in GB/s. */
    val speed: Double,
    val fastCores: Int,
) {
    /** Memory speed (GB/s) times free memory (GB): a host needs both to be high. */
    val score: Double get() = speed * freeMb / 1024.0

    fun encode(): String = listOf(
        HostPick.PREFIX,
        id,
        Pairing.cleanName(name),
        ip,
        freeMb,
        totalMb,
        (speed * 10).roundToInt().coerceIn(0, 9999),
        fastCores,
    ).joinToString("|")
}

/** Ranks devices for hosting and says when another device would do better than this one. */
object HostPick {
    /** Broadcast by the device that is comparing; every listening ClusterSaver answers with its card. */
    const val REQUEST = "CSBQ"
    const val PREFIX = "CSB1"

    /** Another device has to score this much higher before it is called better. */
    const val CLEARLY = 1.15

    private val IP = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun decode(text: String): BenchCard? {
        val p = text.trim().split('|')
        if (p.size < 8 || p[0] != PREFIX) return null
        val free = p[4].toLongOrNull() ?: return null
        val total = p[5].toLongOrNull() ?: return null
        val speed = p[6].toIntOrNull() ?: return null
        val cores = p[7].toIntOrNull() ?: return null
        if (!Pairing.ID.matches(p[1]) || !IP.matches(p[3])) return null
        if (free < 0 || total < 0 || speed !in 0..9999) return null
        return BenchCard(p[1], Pairing.cleanName(p[2]).ifEmpty { "Device" }, p[3], free, total, speed / 10.0, cores.coerceIn(0, 64))
    }

    fun rank(cards: Collection<BenchCard>): List<BenchCard> =
        cards.filter { it.speed > 0 }.distinctBy { it.id }.sortedByDescending { it.score }

    /** The device that is clearly better for hosting than [ownId], or null when this one is fine. */
    fun better(cards: Collection<BenchCard>, ownId: String): BenchCard? {
        val ranked = rank(cards)
        val own = ranked.firstOrNull { it.id == ownId } ?: return null
        val best = ranked.first()
        return if (best.id != ownId && best.score > own.score * CLEARLY) best else null
    }

    fun line(c: BenchCard): String = String.format(
        Locale.US, "%s  %.1f GB/s, %.1f GB free of %.0f, score %.0f",
        c.name, c.speed, c.freeMb / 1024.0, c.totalMb / 1024.0, c.score,
    )

    fun table(cards: Collection<BenchCard>, ownId: String): String =
        rank(cards).mapIndexed { i, c ->
            "${i + 1}. ${line(c)}" + (if (c.id == ownId) "  (this device)" else "") + (if (i == 0) "  <- best host" else "")
        }.joinToString("\n")

    fun advice(cards: Collection<BenchCard>, ownId: String): String {
        val ranked = rank(cards)
        val better = better(cards, ownId)
        return when {
            ranked.size < 2 -> "No other device answered. Start ClusterSaver or tap Find best host on the others, then try again."
            better != null -> "${better.name} looks better for hosting than this device."
            ranked.first().id == ownId -> "This device is the best host of the ${ranked.size} compared."
            else -> "This device is about as good as the best one (${ranked.first().name})."
        }
    }
}
