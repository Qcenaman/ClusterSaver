package com.qcenaman.clustersaver

import android.os.Handler
import android.os.Looper
import com.qcenaman.clustersaver.core.ChatApi
import com.qcenaman.clustersaver.core.ChatDelta
import com.qcenaman.clustersaver.core.ChatMessage
import com.qcenaman.clustersaver.core.ServerInfo
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The chat with the cluster's model. Lives as long as the app, so turning the phone or switching tabs keeps it.
 * Everything here is read and changed on the main thread; network work runs on [io] and posts back.
 */
object ChatSession {
    class Turn(val user: Boolean) {
        var text = ""
        var reasoning = ""
        /** Speed line or error shown under an answer. */
        var note = ""
        /** Left out of what is sent to the model (an answer that failed, and the question it belonged to). */
        var failed = false
        var showReasoning = false
    }

    enum class Link { UNKNOWN, OFFLINE, LOADING, READY }

    val turns = mutableListOf<Turn>()

    /** Told after every change: true when the whole list must be redrawn, false when only the last answer and the numbers changed. */
    var listener: ((Boolean) -> Unit)? = null

    var busy = false
        private set
    var link = Link.UNKNOWN
        private set
    var info: ServerInfo? = null
        private set
    var checkedUrl: String? = null
        private set
    var ctxUsed = 0
        private set
    var liveTps = 0.0
        private set
    var lastTps = 0.0
        private set
    var lastPromptTps = 0.0
        private set
    var lastTokens = 0
        private set

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    @Volatile private var conn: HttpURLConnection? = null
    @Volatile private var cancelled = false
    private var checking = false
    private var finish: String? = null

    private fun changed(full: Boolean) {
        listener?.invoke(full)
    }

    /** Asks the server at [base] whether it is up and how big its context is. */
    fun check(base: String) {
        if (checking || busy) return
        checking = true
        io.execute {
            var code = -1
            var body: String? = null
            try {
                val c = URL("$base/props").openConnection() as HttpURLConnection
                c.connectTimeout = 2500
                c.readTimeout = 4000
                try {
                    code = c.responseCode
                    if (code == 200) body = c.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    c.disconnect()
                }
            } catch (e: IOException) {
                code = -1 // not reachable: shown as "can't reach the model"
            }
            val parsed = body?.let { ChatApi.parseInfo(it) }
            main.post {
                checking = false
                if (base != checkedUrl) info = null
                checkedUrl = base
                link = when {
                    parsed != null -> Link.READY
                    code == 503 -> Link.LOADING
                    else -> Link.OFFLINE
                }
                if (parsed != null) info = parsed
                changed(false)
            }
        }
    }

    fun send(base: String, text: String) {
        val question = text.trim()
        if (busy || question.isEmpty()) return
        val history = turns.filter { !it.failed && (it.user || it.text.isNotEmpty()) }
            .map { ChatMessage(if (it.user) "user" else "assistant", it.text) } + ChatMessage("user", question)
        val asked = Turn(true).apply { this.text = question }
        val answer = Turn(false)
        turns += asked
        turns += answer
        busy = true
        cancelled = false
        liveTps = 0.0
        lastTokens = 0
        finish = null
        changed(true)
        val body = ChatApi.requestBody(history)
        io.execute { stream(base, body, asked, answer) }
    }

    fun stop() {
        if (!busy) return
        cancelled = true
        io.execute { runCatching { conn?.disconnect() } }
    }

    fun newChat() {
        stop()
        turns.clear()
        ctxUsed = 0
        liveTps = 0.0
        changed(true)
    }

    private fun stream(base: String, body: String, asked: Turn, answer: Turn) {
        var error: String? = null
        var firstAt = 0L
        var pieces = 0
        try {
            val c = URL("$base/v1/chat/completions").openConnection() as HttpURLConnection
            conn = c
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 5000
            c.readTimeout = 600_000 // a big prompt on phones can take minutes before the first token
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "text/event-stream")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code >= 400) {
                val text = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                error = ChatApi.parseLine(text)?.error ?: "the server answered HTTP $code"
            } else {
                BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        val d = ChatApi.parseLine(line) ?: continue
                        val now = System.nanoTime()
                        if (d.content.isNotEmpty() || d.reasoning.isNotEmpty()) {
                            if (firstAt == 0L) firstAt = now
                            pieces++
                        }
                        val local = if (pieces > 1) (pieces - 1) / ((now - firstAt) / 1e9) else 0.0
                        main.post { take(answer, d, local) }
                        if (d.error != null) error = d.error
                        if (d.done) break
                    }
                }
            }
        } catch (e: ConnectException) {
            error = "can't reach the model at $base (${e.message}). Is the cluster running?"
        } catch (e: SocketTimeoutException) {
            error = "the model didn't answer in time (${e.message})"
        } catch (e: IOException) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            conn?.disconnect()
            conn = null
        }
        main.post { finished(asked, answer, error) }
    }

    private fun take(answer: Turn, d: ChatDelta, localTps: Double) {
        answer.text += d.content
        answer.reasoning += d.reasoning
        d.contextUsed?.let { ctxUsed = it }
        d.generated?.let { lastTokens = it }
        d.promptPerSec?.let { lastPromptTps = it }
        d.finish?.let { finish = it }
        val tps = d.genPerSec ?: localTps
        if (tps > 0) liveTps = tps
        changed(false)
    }

    private fun finished(asked: Turn, answer: Turn, error: String?) {
        busy = false
        val tps = liveTps
        if (tps > 0) lastTps = tps
        liveTps = 0.0
        val speed = if (tps > 0) String.format(Locale.US, " · %d tokens at %.1f tk/s", lastTokens, tps) else ""
        val empty = answer.text.isEmpty() && answer.reasoning.isEmpty()
        when {
            cancelled -> {
                answer.note = "Stopped$speed"
                answer.failed = empty
            }
            error != null -> {
                answer.note = "Error: $error"
                answer.failed = true
            }
            empty -> answer.note = "(empty answer)"
            else -> answer.note = speed.removePrefix(" · ") +
                if (finish == "length") " · cut off: the context is full, start a new chat or raise the context size" else ""
        }
        // A question with no answer text is left out of what is sent next, so user and model turns still alternate.
        if (answer.failed || answer.text.isEmpty()) asked.failed = true
        changed(true)
    }
}
