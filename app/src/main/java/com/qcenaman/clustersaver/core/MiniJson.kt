package com.qcenaman.clustersaver.core

import java.util.Locale

/**
 * A small JSON reader and string quoter for the chat code, so it runs (and is tested) without Android's org.json.
 * Objects come back as Map<String, Any?>, arrays as List<Any?>, numbers as Double.
 */
object MiniJson {
    fun parse(text: String): Any? {
        val r = Reader(text)
        val v = r.value()
        r.ws()
        if (r.i != text.length) throw IllegalArgumentException("extra text after the JSON value at ${r.i}")
        return v
    }

    fun quote(s: String): String {
        val b = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when (c) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                '\b' -> b.append("\\b")
                '\u000C' -> b.append("\\f")
                else -> if (c < ' ') b.append(String.format(Locale.US, "\\u%04x", c.code)) else b.append(c)
            }
        }
        return b.append('"').toString()
    }

    private class Reader(val s: String) {
        var i = 0

        fun ws() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun bad(what: String): Nothing = throw IllegalArgumentException("$what at $i")

        private fun next(): Char = if (i < s.length) s[i++] else bad("unexpected end")

        fun value(): Any? {
            ws()
            if (i >= s.length) bad("unexpected end")
            val c = s[i]
            return when {
                c == '{' -> obj()
                c == '[' -> arr()
                c == '"' -> str()
                c == 't' -> lit("true", true)
                c == 'f' -> lit("false", false)
                c == 'n' -> lit("null", null)
                c == '-' || c.isDigit() -> num()
                else -> bad("unexpected '$c'")
            }
        }

        private fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) bad("bad literal")
            i += word.length
            return v
        }

        private fun num(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: bad("bad number")
        }

        private fun str(): String {
            i++ // opening quote
            val b = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return b.toString()
                    '\\' -> when (val e = next()) {
                        'n' -> b.append('\n')
                        't' -> b.append('\t')
                        'r' -> b.append('\r')
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) bad("short unicode escape")
                            b.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: bad("bad unicode escape"))
                            i += 4
                        }
                        else -> b.append(e)
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun obj(): Map<String, Any?> {
            i++ // {
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') bad("expected a key")
                val k = str()
                ws()
                if (next() != ':') bad("expected ':'")
                m[k] = value()
                ws()
                when (next()) {
                    ',' -> continue
                    '}' -> return m
                    else -> bad("expected ',' or '}'")
                }
            }
        }

        private fun arr(): List<Any?> {
            i++ // [
            val l = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                l.add(value())
                ws()
                when (next()) {
                    ',' -> continue
                    ']' -> return l
                    else -> bad("expected ',' or ']'")
                }
            }
        }
    }
}
