package com.qcenaman.clustersaver.core

/** A share of the model's weights: who holds it and how much. */
data class Held(val name: String, val mb: Long)

/** Shows how the model is spread over the devices, from what llama-server reports after loading. */
object SplitView {
    private val BUFFER = Regex("(\\S+) model buffer size\\s*=\\s*([\\d.]+) MiB")
    private val LAYERS = Regex("offloaded (\\d+)/(\\d+) layers")
    private val ENDPOINT = Regex("\\[([^\\]]+)]")
    private const val BAR = 12

    /** One entry per buffer llama-server allocated, named as llama.cpp names it (e.g. "RPC0[192.168.1.20:50052]"). */
    fun parse(log: String): List<Held> = BUFFER.findAll(log).map {
        Held(it.groupValues[1], it.groupValues[2].toDouble().toLong())
    }.filter { it.mb > 0 }.toList()

    fun layers(log: String): String? =
        LAYERS.findAll(log).lastOrNull()?.let { "${it.groupValues[1]} of ${it.groupValues[2]} layers shared out" }

    /**
     * Turns llama.cpp's buffer names into device names. [names] maps a worker's address to its name;
     * anything that isn't a worker is the host's own part (the output layer and token embedding).
     */
    fun label(raw: String, names: Map<String, String>, hostPart: String): String {
        val endpoint = ENDPOINT.find(raw)?.groupValues?.get(1) ?: return hostPart
        return names[endpoint] ?: endpoint
    }

    /** Buffers of the same device added together, biggest first. */
    fun merge(items: List<Held>): List<Held> =
        items.groupBy { it.name }.map { Held(it.key, it.value.sumOf { h -> h.mb }) }.sortedByDescending { it.mb }

    /** A text bar per device with its size and share of the whole. For a monospace view. */
    fun bars(items: List<Held>): String {
        val total = items.sumOf { it.mb }
        if (total <= 0) return ""
        val width = items.maxOf { it.name.length }.coerceAtMost(28)
        return items.joinToString("\n") {
            val filled = ((it.mb * BAR + total / 2) / total).toInt().coerceIn(if (it.mb > 0) 1 else 0, BAR)
            val pct = (it.mb * 100 + total / 2) / total
            it.name.take(width).padEnd(width) + "  " + "█".repeat(filled) + "░".repeat(BAR - filled) +
                "  ${it.mb} MB  $pct%"
        } + "\nTotal ${total} MB"
    }
}
