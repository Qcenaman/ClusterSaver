package com.qcenaman.clustersaver.core

import java.util.Locale

data class ChatMessage(val role: String, val content: String)

/** What one line of the server's reply stream carried. Numbers are null when that line didn't have them. */
data class ChatDelta(
    val content: String = "",
    val reasoning: String = "",
    val done: Boolean = false,
    val error: String? = null,
    /** Why the answer ended ("stop", or "length" when it hit the limit). */
    val finish: String? = null,
    /** Tokens the conversation now fills in the context: the whole prompt (cached part included) plus the answer so far. */
    val contextUsed: Int? = null,
    val generated: Int? = null,
    val genPerSec: Double? = null,
    val promptTokens: Int? = null,
    val promptPerSec: Double? = null,
)

/** What llama-server's /props says: the context each chat gets, and the model file. */
data class ServerInfo(val nCtx: Int?, val model: String)

/** Talking to llama-server's OpenAI-style chat endpoint, and the steps of the context-size slider. */
object ChatApi {
    const val CTX_MIN = 8 * 1024
    const val CTX_MAX = 128 * 1024
    const val CTX_STEP = 8 * 1024
    const val SLIDER_MAX = (CTX_MAX - CTX_MIN) / CTX_STEP

    fun clampCtx(ctx: Int): Int = ctx.coerceIn(CTX_MIN, CTX_MAX)

    fun ctxFromSlider(pos: Int): Int = CTX_MIN + pos.coerceIn(0, SLIDER_MAX) * CTX_STEP

    fun sliderFromCtx(ctx: Int): Int = (clampCtx(ctx) - CTX_MIN + CTX_STEP / 2) / CTX_STEP

    fun ctxLabel(ctx: Int): String =
        if (ctx % 1024 == 0) "${ctx / 1024}k" else String.format(Locale.US, "%.1fk", ctx / 1024.0)

    fun percent(used: Int, total: Int): Int =
        if (total <= 0) 0 else (used.toLong() * 100 / total).toInt().coerceIn(0, 100)

    /** A streamed chat request that also asks for token counts and speed on every piece. */
    fun requestBody(messages: List<ChatMessage>): String = buildString {
        append("{\"messages\":[")
        messages.forEachIndexed { i, m ->
            if (i > 0) append(',')
            append("{\"role\":").append(MiniJson.quote(m.role))
            append(",\"content\":").append(MiniJson.quote(m.content)).append('}')
        }
        append("],\"stream\":true,\"stream_options\":{\"include_usage\":true},\"timings_per_token\":true,\"cache_prompt\":true}")
    }

    /**
     * One line of the reply stream ("data: {...}" or "data: [DONE]"), or a plain JSON error body.
     * Null for lines that carry nothing (blank lines, comments).
     */
    fun parseLine(line: String): ChatDelta? {
        val t = line.trim()
        val payload = when {
            t.startsWith("data:") -> t.removePrefix("data:").trim()
            t.startsWith("{") -> t
            else -> return null
        }
        if (payload == "[DONE]") return ChatDelta(done = true)
        val root = runCatching { MiniJson.parse(payload) }.getOrNull() as? Map<*, *> ?: return null
        root["error"]?.let { e ->
            val msg = (e as? Map<*, *>)?.get("message") as? String ?: e.toString()
            return ChatDelta(done = true, error = msg)
        }
        val choice = (root["choices"] as? List<*>)?.firstOrNull() as? Map<*, *>
        val delta = choice?.get("delta") as? Map<*, *>
        val usage = root["usage"] as? Map<*, *>
        val tm = root["timings"] as? Map<*, *>
        val promptN = int(tm, "prompt_n")
        val prompt = int(usage, "prompt_tokens") ?: promptN?.let { it + (int(tm, "cache_n") ?: 0) }
        val gen = int(usage, "completion_tokens") ?: int(tm, "predicted_n")
        return ChatDelta(
            content = delta?.get("content") as? String ?: "",
            reasoning = delta?.get("reasoning_content") as? String ?: "",
            finish = choice?.get("finish_reason") as? String,
            contextUsed = if (prompt != null) prompt + (gen ?: 0) else null,
            generated = gen,
            genPerSec = num(tm, "predicted_per_second")?.takeIf { it > 0 },
            promptTokens = prompt,
            promptPerSec = num(tm, "prompt_per_second")?.takeIf { it > 0 },
        )
    }

    /** Reads llama-server's /props answer. */
    fun parseInfo(props: String): ServerInfo? {
        val root = runCatching { MiniJson.parse(props) }.getOrNull() as? Map<*, *> ?: return null
        val gen = root["default_generation_settings"] as? Map<*, *>
        val n = int(gen, "n_ctx") ?: int(root, "n_ctx")
        val path = (root["model_path"] as? String).orEmpty()
        return ServerInfo(n?.takeIf { it > 0 }, path.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".gguf"))
    }

    private fun num(m: Map<*, *>?, k: String): Double? = m?.get(k) as? Double

    private fun int(m: Map<*, *>?, k: String): Int? = num(m, k)?.toInt()
}
