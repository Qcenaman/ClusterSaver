package com.qcenaman.clustersaver.core

import kotlin.math.abs
import kotlin.math.roundToInt

/** A device that has run ClusterSaver on this Wi-Fi, kept in every device's list. */
data class Known(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    /** Memory speed in GB/s (0 = not measured yet). */
    val speed: Double,
    val freeMb: Long,
    val totalMb: Long,
    /** Cluster state name, plus "+K" while Kill all is on. Empty when only heard of through another device. */
    val state: String,
    val seenMs: Long,
)

/** Who is host and who are workers: the same on every device, the newest version wins. */
data class Plan(val version: Long, val hostId: String, val workerIds: Set<String>) {
    val members: Set<String> get() = if (hostId.isEmpty()) workerIds else workerIds + hostId

    fun isHost(id: String): Boolean = id.isNotEmpty() && id == hostId
    fun isWorker(id: String): Boolean = id in workerIds

    /** Host is one device only: ticking it moves the host here and takes this device off the workers. */
    fun withHost(id: String, on: Boolean, version: Long): Plan = when {
        on -> Plan(version, id, workerIds - id)
        id == hostId -> Plan(version, "", workerIds)
        else -> this
    }

    fun withWorker(id: String, on: Boolean, version: Long): Plan = when {
        on -> Plan(version, if (id == hostId) "" else hostId, workerIds + id)
        id in workerIds -> Plan(version, hostId, workerIds - id)
        else -> this
    }

    fun without(id: String, version: Long): Plan =
        if (id in members) Plan(version, if (id == hostId) "" else hostId, workerIds - id) else this

    companion object {
        val EMPTY = Plan(0, "", emptySet())
    }
}

/** The order to start, sent from whichever device Start cluster was pressed on. */
data class Go(val stamp: Long, val plan: Plan, val profile: ModelProfile)

/** The device list and the plan on the Wi-Fi: plain text datagrams, checked before anything is used. */
object Roster {
    const val PRESENCE = "CSP"
    const val LIST = "CSR"
    const val PLAN = "CSL"
    const val GO = "CSG"
    const val STOP = "CSX"
    const val FORGET = "CSF"
    const val MODELS = "CSM"
    const val ONLINE_MS = 15_000L
    /** Start and stop orders older than this (or this far in the future) are ignored. */
    const val ORDER_MAX_AGE_MS = 300_000L

    private val IP = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val STATE = Regex("^[A-Z_]{0,20}(\\+K)?$")
    private val UNSAFE = Regex("[|,;\\r\\n]")

    fun clean(name: String): String = name.replace(UNSAFE, " ").trim().take(40)

    fun validId(id: String): Boolean = Pairing.ID.matches(id)

    fun online(k: Known, now: Long): Boolean = now - k.seenMs < ONLINE_MS

    fun nextVersion(p: Plan, now: Long): Long = maxOf(now, p.version + 1)

    fun fresh(stamp: Long, now: Long): Boolean = abs(now - stamp) <= ORDER_MAX_AGE_MS

    private fun speed10(v: Double): Int = (v * 10).roundToInt().coerceIn(0, 9999)

    private fun port(s: String): Int? = s.toIntOrNull()?.takeIf { it in 1..65535 }

    // ---- presence: one device about itself, every 3 s ----

    fun encodePresence(k: Known, planVersion: Long): String = listOf(
        PRESENCE, k.id, clean(k.name), k.ip, k.port, speed10(k.speed), k.freeMb, k.totalMb, k.state, planVersion,
    ).joinToString("|")

    /** The device as it reports itself, seen now, and the plan version it holds. */
    fun decodePresence(text: String, now: Long): Pair<Known, Long>? {
        val p = text.trim().split("|")
        if (p.size != 10 || p[0] != PRESENCE) return null
        if (!validId(p[1]) || !IP.matches(p[3]) || !STATE.matches(p[8])) return null
        val port = port(p[4]) ?: return null
        val speed = p[5].toIntOrNull() ?: return null
        val free = p[6].toLongOrNull() ?: return null
        val total = p[7].toLongOrNull() ?: return null
        val plan = p[9].toLongOrNull() ?: return null
        val k = Known(
            p[1], clean(p[2]).ifEmpty { "Device" }, p[3], port, speed.coerceIn(0, 9999) / 10.0,
            free.coerceAtLeast(0), total.coerceAtLeast(0), p[8], now,
        )
        return k to plan
    }

    // ---- the whole list, every 15 s, so a device that is off still shows everywhere ----

    fun encodeList(list: List<Known>): String = LIST + "|" + list.joinToString(";") { k ->
        listOf(k.id, clean(k.name), k.ip, k.port, speed10(k.speed), k.totalMb, k.seenMs / 1000).joinToString(",")
    }

    fun decodeList(text: String): List<Known> {
        val t = text.trim()
        if (!t.startsWith("$LIST|")) return emptyList()
        return t.removePrefix("$LIST|").split(";").mapNotNull { e ->
            val f = e.split(",")
            if (f.size != 7 || !validId(f[0]) || !IP.matches(f[2])) return@mapNotNull null
            val port = port(f[3]) ?: return@mapNotNull null
            val speed = f[4].toIntOrNull() ?: return@mapNotNull null
            val total = f[5].toLongOrNull() ?: return@mapNotNull null
            val seen = f[6].toLongOrNull() ?: return@mapNotNull null
            Known(f[0], clean(f[1]).ifEmpty { "Device" }, f[2], port, speed.coerceIn(0, 9999) / 10.0, 0, total.coerceAtLeast(0), "", seen * 1000)
        }.distinctBy { it.id }
    }

    // ---- the plan ----

    fun encodePlan(p: Plan): String =
        listOf(PLAN, p.version, p.hostId, p.workerIds.sorted().joinToString(",")).joinToString("|")

    fun decodePlan(text: String): Plan? {
        val p = text.trim().split("|")
        if (p.size != 4 || p[0] != PLAN) return null
        return parsePlan(p[1], p[2], p[3])
    }

    private fun parsePlan(version: String, host: String, workers: String): Plan? {
        val v = version.toLongOrNull() ?: return null
        if (v < 0 || (host.isNotEmpty() && !validId(host))) return null
        val w = if (workers.isEmpty()) emptyList() else workers.split(",")
        if (w.any { !validId(it) }) return null
        return Plan(v, host, w.toSet() - host)
    }

    // ---- start and stop for every device ----

    fun encodeGo(g: Go): String = listOf(
        GO, g.stamp, g.plan.version, g.plan.hostId, g.plan.workerIds.sorted().joinToString(","),
        g.profile.ctx, clean(g.profile.name), g.profile.url,
    ).joinToString("|")

    fun decodeGo(text: String): Go? {
        val p = text.trim().split("|", limit = 8)
        if (p.size != 8 || p[0] != GO) return null
        val stamp = p[1].toLongOrNull() ?: return null
        val plan = parsePlan(p[2], p[3], p[4]) ?: return null
        val ctx = p[5].toIntOrNull() ?: return null
        val url = p[7]
        if (plan.hostId.isEmpty() || !url.startsWith("https://") || url.any { it.isWhitespace() || it == '|' }) return null
        val profile = ModelProfile(clean(p[6]).ifEmpty { "Model" }, url, ChatApi.clampCtx(ctx))
        if (!Scripts.isValidModelFile(profile.file)) return null
        return Go(stamp, plan, profile)
    }

    fun encodeStop(stamp: Long): String = "$STOP|$stamp"

    fun decodeStop(text: String): Long? {
        val p = text.trim().split("|")
        return if (p.size == 2 && p[0] == STOP) p[1].toLongOrNull() else null
    }

    fun encodeForget(id: String, stamp: Long): String = "$FORGET|$id|$stamp"

    fun decodeForget(text: String): Pair<String, Long>? {
        val p = text.trim().split("|")
        if (p.size != 3 || p[0] != FORGET || !validId(p[1])) return null
        return p[2].toLongOrNull()?.let { p[1] to it }
    }

    // ---- the model list, the same on every device ----

    private fun safeUrl(url: String): Boolean =
        url.startsWith("https://") && url.none { it.isWhitespace() || it == '|' || it == ';' || it == ',' } &&
            Scripts.isValidModelFile(Scripts.fileFromUrl(url))

    fun encodeModels(version: Long, list: List<ModelProfile>): String = "$MODELS|$version|" +
        list.filter { safeUrl(it.url) }.joinToString(";") { "${it.ctx},${clean(it.name)},${it.url}" }

    fun decodeModels(text: String): Pair<Long, List<ModelProfile>>? {
        val p = text.trim().split("|", limit = 3)
        if (p.size != 3 || p[0] != MODELS) return null
        val version = p[1].toLongOrNull() ?: return null
        val list = p[2].split(";").mapNotNull { e ->
            val f = e.split(",", limit = 3)
            if (f.size != 3 || !safeUrl(f[2])) return@mapNotNull null
            val ctx = f[0].toIntOrNull() ?: return@mapNotNull null
            ModelProfile(clean(f[1]).ifEmpty { "Model" }, f[2], ChatApi.clampCtx(ctx))
        }
        return if (list.isEmpty()) null else version to list
    }

    // ---- the list itself ----

    /**
     * Adds or updates one device. The fresher report wins; one forgotten after it was last seen stays out.
     * A second-hand entry (no state) keeps the state and free memory last heard from the device itself.
     */
    fun merge(list: List<Known>, k: Known, forgotten: Map<String, Long>): List<Known> {
        if ((forgotten[k.id] ?: -1L) >= k.seenMs) return list
        val old = list.firstOrNull { it.id == k.id }
        if (old != null && old.seenMs > k.seenMs) return list
        val keep = if (old != null && k.state.isEmpty()) k.copy(state = old.state, freeMb = old.freeMb) else k
        return list.filter { it.id != k.id } + keep
    }

    /** Host first, then workers, then the rest; fastest first within each. */
    fun ordered(list: List<Known>, plan: Plan): List<Known> = list.sortedWith(
        compareBy<Known>(
            { if (plan.isHost(it.id)) 0 else if (plan.isWorker(it.id)) 1 else 2 },
            { -it.speed },
            { it.name.lowercase() },
        ),
    )

    /** A device named in a remote command (its ID, IP or name, or a unique part of the name) to its ID. */
    fun resolve(list: List<Known>, key: String): String? {
        val k = key.trim()
        if (k.isEmpty()) return null
        return list.firstOrNull { it.id == k }?.id
            ?: list.firstOrNull { it.ip == k }?.id
            ?: list.firstOrNull { it.name.equals(k, ignoreCase = true) }?.id
            ?: list.filter { it.name.contains(k, ignoreCase = true) }.singleOrNull()?.id
    }

    fun parseForgotten(text: String): Map<String, Long> = text.split(",").mapNotNull { e ->
        val f = e.trim().split(":")
        if (f.size == 2 && validId(f[0])) f[1].toLongOrNull()?.let { f[0] to it } else null
    }.toMap()

    fun encodeForgotten(m: Map<String, Long>): String = m.entries.joinToString(",") { "${it.key}:${it.value}" }
}
