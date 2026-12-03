package com.qcenaman.clustersaver.core

/** One device taking part in a model run. [speed] is its memory speed in GB/s (0 = unknown). */
data class Member(
    val endpoint: String,
    val name: String,
    val freeMb: Long,
    val sharePct: Int,
    val speed: Double = 0.0,
)

/** How much of the model a device was given. */
data class Share(val member: Member, val mb: Long)

/** Last thing heard from a worker. */
data class PeerSeen(val leaving: Boolean, val lastSeenMs: Long)

object Planner {
    /** Memory kept free on every device so Android and the server itself have room. */
    const val RESERVE_MB = 1024L

    /**
     * Extra room kept free on the host only. llama-server streams the whole model file from storage while it
     * loads; with the host's share packed to the brim, Android pushed the host's rpc-server out to swap
     * (seen on the Red Magic: 5.7 GB in RAM fell to a few MB), which slows every token and can end the run.
     */
    const val HOST_RESERVE_MB = 3072L
    const val MIN_USABLE_MB = 512L
    const val LOCAL_PREFIX = "127.0.0.1:"
    private const val MIB = 1024L * 1024L

    private fun isLocal(m: Member) = m.endpoint.startsWith(LOCAL_PREFIX)
    private val stableOrder = compareBy<Member>({ !isLocal(it) }, { it.endpoint })

    fun usableMb(m: Member): Long {
        val reserve = if (isLocal(m)) RESERVE_MB + HOST_RESERVE_MB else RESERVE_MB
        return (m.freeMb - reserve).coerceAtLeast(0) * m.sharePct.coerceIn(0, 100) / 100
    }

    /** Devices worth using, in a stable order: local first, then by endpoint. */
    fun select(members: List<Member>): List<Member> =
        members.filter { usableMb(it) >= MIN_USABLE_MB }.sortedWith(stableOrder)

    /** llama.cpp --tensor-split values, in the same order as the --rpc list. */
    fun tensorSplit(members: List<Member>): List<Long> = members.map { usableMb(it) }

    fun totalUsableMb(members: List<Member>): Long = members.sumOf { usableMb(it) }

    /** Weights plus ~10% and 512 MB for context and buffers. */
    fun needMb(modelBytes: Long): Long = modelBytes / MIB * 11 / 10 + 512

    /** Rough size of the output layer and token embedding, which stay inside llama-server on the host. */
    fun hostKeepMb(modelBytes: Long): Long = modelBytes / MIB * 8 / 100

    fun fits(members: List<Member>, modelBytes: Long): Boolean = totalUsableMb(members) >= needMb(modelBytes)

    /**
     * Who holds how much. The host is filled first: its layers cost no Wi-Fi hop at all. Then the workers,
     * fastest first, up to their usable memory; workers that aren't needed are left out (one less hop each).
     * If the size is unknown or the model is a tight fit, every device is used by its usable memory.
     * [hostKeepMb] is taken off the host's own share because llama-server keeps those tensors itself.
     */
    fun plan(members: List<Member>, modelBytes: Long, hostKeepMb: Long = 0, useAll: Boolean = false): List<Share> {
        val caps = capacities(members, hostKeepMb)
        val need = needMb(modelBytes) - hostKeepMb
        if (modelBytes <= 0 || caps.sumOf { it.mb } <= need) return caps
        if (useAll) return spread(caps, need)

        val slowestKnown = caps.map { it.member.speed }.filter { it > 0 }.minOrNull() ?: 1.0
        fun speed(s: Share) = if (s.member.speed > 0) s.member.speed else slowestKnown
        val fastestFirst = caps.sortedWith(
            compareBy<Share> { !isLocal(it.member) }.thenByDescending { speed(it) }.thenBy { it.member.endpoint }
        )
        val out = mutableListOf<Share>()
        var left = need
        for (s in fastestFirst) {
            if (left <= 0) break
            val take = minOf(s.mb, left)
            // A sliver isn't worth another hop; the 10% allowance covers it.
            if (take < MIN_USABLE_MB / 2 && out.isNotEmpty()) break
            out += Share(s.member, take)
            left -= take
        }
        return out.sortedWith(compareBy({ !isLocal(it.member) }, { it.member.endpoint }))
    }

    private fun capacities(members: List<Member>, hostKeepMb: Long): List<Share> = select(members)
        .map { Share(it, if (isLocal(it)) usableMb(it) - hostKeepMb else usableMb(it)) }
        .filter { it.mb >= MIN_USABLE_MB }

    /**
     * Every device picked for the run gets a part (Start cluster with the devices ticked by hand), each in
     * proportion to the room it has, so none is packed to the brim.
     */
    private fun spread(caps: List<Share>, need: Long): List<Share> {
        val room = caps.sumOf { it.mb }.toDouble()
        return caps.map { Share(it.member, minOf(it.mb, Math.ceil(it.mb * need / room).toLong())) }
    }

    /**
     * The split of the last run that loaded this model, when the same devices take part and each still has
     * room for its part. Keeping it means every worker finds its part saved on its own storage, so nothing
     * goes over Wi-Fi again. Null when it can't be used.
     */
    fun reuse(last: Map<String, Long>, members: List<Member>, modelBytes: Long, hostKeepMb: Long = 0): List<Share>? {
        if (last.isEmpty() || modelBytes <= 0) return null
        val caps = capacities(members, hostKeepMb)
        if (caps.map { it.member.name }.toSet() != last.keys) return null
        if (last.values.sum() < needMb(modelBytes) - hostKeepMb) return null
        val shares = caps.map { Share(it.member, last.getValue(it.member.name)) }
        return if (shares.zip(caps).all { (s, c) -> s.mb <= c.mb }) shares else null
    }

    /** Workers in the current run that left, went quiet or vanished. The host's own device is never "lost". */
    fun lostMembers(
        active: List<String>,
        seen: Map<String, PeerSeen>,
        nowMs: Long,
        timeoutMs: Long,
    ): List<String> = active.filter { ep ->
        if (ep.startsWith(LOCAL_PREFIX)) return@filter false
        val s = seen[ep] ?: return@filter true
        s.leaving || nowMs - s.lastSeenMs > timeoutMs
    }
}
