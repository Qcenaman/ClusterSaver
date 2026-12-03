package com.qcenaman.clustersaver

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.qcenaman.clustersaver.core.ChatApi
import java.util.Locale

/** The Chat tab: talk to the model the cluster runs, with how full the context is and the speed always in view. */
class ChatPanel(private val a: Activity) {
    private class Holder(val text: TextView, val reasoning: TextView?, val note: TextView?)

    private val main = Handler(Looper.getMainLooper())
    private val items = mutableListOf<Holder>()
    private var visible = false

    val view: LinearLayout
    private val serverTv: TextView
    private val ctxTv: TextView
    private val ctxBar: ProgressBar
    private val speedTv: TextView
    private val list: LinearLayout
    private val scroll: ScrollView
    private val input: EditText
    private val sendBtn: Button

    private val poll = object : Runnable {
        override fun run() {
            checkServer()
            main.postDelayed(this, POLL_MS)
        }
    }

    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(14).toFloat()
    }

    private fun smallButton(text: String, onClick: () -> Unit) = Button(a).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        setOnClickListener { onClick() }
    }

    init {
        view = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(6))
        }

        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(4))
            background = rounded(CARD)
        }
        serverTv = TextView(a).apply { textSize = 14f; setTypeface(typeface, Typeface.BOLD) }
        ctxTv = TextView(a).apply { textSize = 14f; setTextColor(TEXT); setPadding(0, dp(8), 0, dp(2)) }
        ctxBar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        speedTv = TextView(a).apply { textSize = 14f; setTextColor(TEXT); setPadding(0, dp(6), 0, 0) }
        card.addView(serverTv)
        card.addView(ctxTv)
        card.addView(ctxBar, LinearLayout.LayoutParams(MATCH, WRAP))
        card.addView(speedTv)
        val actions = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(smallButton("New chat") { ChatSession.newChat() })
        actions.addView(smallButton("Server address…") { editServer() })
        card.addView(actions)
        view.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))

        list = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        scroll = ScrollView(a).apply { addView(list, ViewGroup.LayoutParams(MATCH, WRAP)) }
        view.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        input = EditText(a).apply {
            hint = "Message the model"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 6
        }
        sendBtn = Button(a).apply {
            text = "Send"
            isAllCaps = false
            setOnClickListener { sendOrStop() }
        }
        row.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(sendBtn, LinearLayout.LayoutParams(WRAP, WRAP))
        view.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    fun show() {
        visible = true
        ChatSession.listener = { full -> render(full) }
        render(true)
        main.removeCallbacks(poll)
        main.post(poll)
    }

    fun hide() {
        if (!visible) return
        visible = false
        ChatSession.listener = null
        main.removeCallbacks(poll)
        a.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    /** The cluster's state changed (model loaded, stopped…): look at the server again. */
    fun clusterChanged() {
        if (!visible) return
        checkServer()
        renderStats()
    }

    /** The address typed by hand, else this device when it hosts, else the host using this worker. */
    private fun baseUrl(): String? = Prefs.chatUrl(a).ifBlank { null } ?: Cluster.chatServerUrl()

    private fun checkServer() {
        val base = baseUrl()
        if (base == null) renderStats() else ChatSession.check(base)
    }

    private fun sendOrStop() {
        if (ChatSession.busy) {
            ChatSession.stop()
            return
        }
        val text = input.text.toString()
        if (text.isBlank()) return
        val base = baseUrl()
        if (base == null) {
            Toast.makeText(a, "No model running. Start the cluster on the Cluster tab first.", Toast.LENGTH_LONG).show()
            return
        }
        input.setText("")
        ChatSession.send(base, text)
    }

    private fun editServer() {
        val auto = Cluster.chatServerUrl()
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val tip = TextView(a).apply {
            text = "Leave it empty to find the model by itself" + (auto?.let { " (now: $it)" } ?: "") +
                ". Type an address to chat with a host on another device, e.g. http://192.168.1.172:8080"
        }
        val et = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "http://…:8080"
            setText(Prefs.chatUrl(a))
        }
        box.addView(tip)
        box.addView(et)
        AlertDialog.Builder(a)
            .setTitle("Model server address")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val v = et.text.toString().trim().trimEnd('/')
                if (v.isNotEmpty() && !v.startsWith("http://") && !v.startsWith("https://")) {
                    Toast.makeText(a, "Start the address with http://", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                Prefs.setChatUrl(a, v)
                checkServer()
            }
            .setNeutralButton("Automatic") { _, _ ->
                Prefs.setChatUrl(a, "")
                checkServer()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- drawing ----

    private fun render(full: Boolean) {
        val atEnd = scroll.scrollY + scroll.height >= list.height - dp(96)
        val turns = ChatSession.turns
        if (full || items.size != turns.size) {
            list.removeAllViews()
            items.clear()
            if (turns.isEmpty()) {
                list.addView(TextView(a).apply {
                    text = "Ask the model anything. Answers stream in here; the context used and the speed show above."
                    setTextColor(DIM)
                    setPadding(dp(4), dp(16), dp(4), 0)
                })
            }
            turns.forEach { t -> items += item(t) }
        } else if (turns.isNotEmpty()) {
            fill(items.last(), turns.last())
        }
        renderStats()
        if (full || atEnd) scroll.post { scroll.scrollTo(0, list.height) }
    }

    private fun item(t: ChatSession.Turn): Holder {
        val lp = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) }
        if (t.user) {
            val tv = TextView(a).apply {
                textSize = 15f
                setTextColor(TEXT)
                setTextIsSelectable(true)
                background = rounded(USER)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            lp.gravity = Gravity.END
            lp.leftMargin = dp(48)
            list.addView(tv, lp)
            return Holder(tv, null, null).also { fill(it, t) }
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(BOT)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        lp.gravity = Gravity.START
        lp.rightMargin = dp(20)
        val r = TextView(a).apply { textSize = 13f; setTextColor(DIM); setTypeface(typeface, Typeface.ITALIC) }
        val tv = TextView(a).apply { textSize = 15f; setTextIsSelectable(true) }
        val n = TextView(a).apply { textSize = 12f; setPadding(0, dp(4), 0, 0) }
        box.addView(r)
        box.addView(tv)
        box.addView(n)
        list.addView(box, lp)
        val h = Holder(tv, r, n)
        r.setOnClickListener {
            t.showReasoning = !t.showReasoning
            fill(h, t)
        }
        fill(h, t)
        return h
    }

    private fun fill(h: Holder, t: ChatSession.Turn) {
        if (t.user || h.reasoning == null || h.note == null) {
            h.text.text = t.text
            h.text.alpha = if (t.failed) 0.55f else 1f
            return
        }
        val live = ChatSession.busy && ChatSession.turns.lastOrNull() === t
        val r = h.reasoning
        if (t.reasoning.isBlank()) {
            r.visibility = View.GONE
        } else {
            r.visibility = View.VISIBLE
            val thinkingNow = live && t.text.isEmpty()
            r.text = when {
                thinkingNow -> "💭 " + t.reasoning.trim()
                t.showReasoning -> "💭 " + t.reasoning.trim() + "\n(tap to hide)"
                else -> "💭 Thought for ${words(t.reasoning)} words · tap to show"
            }
        }
        val shown = when {
            t.text.isNotEmpty() -> t.text
            live && t.reasoning.isEmpty() -> "…reading your message"
            live -> "…thinking"
            else -> ""
        }
        h.text.text = shown
        h.text.setTextColor(if (t.text.isEmpty()) DIM else TEXT)
        h.text.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        val note = if (live) "" else t.note
        h.note.text = note
        h.note.setTextColor(if (t.failed) BAD else DIM)
        h.note.visibility = if (note.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun words(s: String): Int = s.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    private fun renderStats() {
        val s = ChatSession
        val base = baseUrl()
        val idleHere = Prefs.chatUrl(a).isBlank() &&
            (Cluster.state == Cluster.State.IDLE || Cluster.state == Cluster.State.FAILED)
        val (label, color) = when {
            base == null -> "No model running · start the cluster on the Cluster tab" to DIM
            s.checkedUrl != base || s.link == ChatSession.Link.UNKNOWN -> "Looking for the model at $base…" to DIM
            s.link == ChatSession.Link.READY -> "● " + (s.info?.model?.ifEmpty { null } ?: "Model") + " · ready" to GOOD
            s.link == ChatSession.Link.LOADING -> "● Model still loading…" to WARN
            idleHere -> "No model running · start the cluster on the Cluster tab" to DIM
            else -> "● Can't reach the model at $base" to BAD
        }
        serverTv.text = label
        serverTv.setTextColor(color)

        val total = s.info?.nCtx ?: Cluster.runningCtx() ?: 0
        val used = s.ctxUsed
        val pct = ChatApi.percent(used, total)
        if (total > 0) {
            ctxTv.text = String.format(
                Locale.US, "Context  %,d / %,d tokens (%s) · %d%% used", used, total, ChatApi.ctxLabel(total), pct,
            )
            ctxBar.progress = (used.toLong() * 1000 / total).toInt().coerceIn(0, 1000)
        } else {
            ctxTv.text = String.format(Locale.US, "Context  %,d tokens used · size shows once the model is up", used)
            ctxBar.progress = 0
        }
        ctxBar.progressTintList = ColorStateList.valueOf(
            when {
                pct >= 90 -> BAD
                pct >= 70 -> WARN
                else -> ACCENT
            },
        )

        speedTv.text = when {
            s.busy && s.liveTps > 0 -> String.format(Locale.US, "Speed  %.1f tk/s · generating", s.liveTps)
            s.busy -> "Speed  … reading your message"
            s.lastTps > 0 -> String.format(Locale.US, "Speed  %.1f tk/s on the last answer (%d tokens)", s.lastTps, s.lastTokens) +
                if (s.lastPromptTps > 0) String.format(Locale.US, " · prompt %.0f tk/s", s.lastPromptTps) else ""
            else -> "Speed  — shows while the model answers"
        }
        sendBtn.text = if (s.busy) "Stop" else "Send"
    }

    private companion object {
        const val POLL_MS = 5_000L
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        val CARD = 0xFF1E1E1E.toInt()
        val USER = 0xFF1F3B5C.toInt()
        val BOT = 0xFF2A2A2A.toInt()
        val TEXT = 0xFFEDEDED.toInt()
        val DIM = 0xFF9E9E9E.toInt()
        val GOOD = 0xFF66BB6A.toInt()
        val WARN = 0xFFFFB74D.toInt()
        val BAD = 0xFFEF5350.toInt()
        val ACCENT = 0xFF4FC3F7.toInt()
    }
}
