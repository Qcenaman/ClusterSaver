package com.qcenaman.clustersaver.core

import java.net.URLDecoder
import java.net.URLEncoder

/** A worker the host was paired with by QR code. [id] never changes; [ip] is the last address seen. */
data class Paired(val id: String, val name: String, val ip: String, val port: Int)

object Pairing {
    /** Sent by the host straight to a worker; the worker answers with its announcement. */
    const val PROBE = "CSQ1"
    private const val PREFIX = "clustersaver://worker?"
    val ID = Regex("^[a-f0-9]{12}$")
    private val IP = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun cleanName(name: String): String = name.replace("|", " ").trim().take(40)

    fun qr(p: Paired): String =
        PREFIX + "id=" + p.id + "&ip=" + p.ip + "&port=" + p.port + "&name=" + URLEncoder.encode(cleanName(p.name), "UTF-8")

    fun parse(text: String): Paired? {
        val t = text.trim()
        if (!t.startsWith(PREFIX)) return null
        val q = try {
            t.removePrefix(PREFIX).split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to URLDecoder.decode(it.substring(i + 1), "UTF-8")
            }.toMap()
        } catch (e: IllegalArgumentException) {
            return null
        }
        val id = q["id"] ?: return null
        val ip = q["ip"] ?: return null
        val port = q["port"]?.toIntOrNull() ?: return null
        if (!ID.matches(id) || !IP.matches(ip) || port !in 1..65535) return null
        return Paired(id, cleanName(q["name"] ?: "").ifEmpty { "Worker" }, ip, port)
    }
}
