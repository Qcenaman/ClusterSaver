package com.qcenaman.clustersaver

import android.content.Context
import android.os.Build
import com.qcenaman.clustersaver.core.ChatApi
import com.qcenaman.clustersaver.core.FreezePlan
import com.qcenaman.clustersaver.core.ModelProfile
import com.qcenaman.clustersaver.core.Paired
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Role { WORKER, HOST }

data class DeviceConfig(
    val name: String,
    val role: Role,
    val sharePct: Int,
    /** 0 = automatic: one thread per fast core llama.cpp is allowed to use. */
    val threads: Int,
    val rpcPort: Int,
    val keep: String,
    val freeze: Boolean,
)

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("clustersaver", Context.MODE_PRIVATE)

    private fun defaultShare(): Int = if (Build.MODEL.uppercase().startsWith("SM-S928")) 60 else 100

    fun config(ctx: Context): DeviceConfig {
        val p = sp(ctx)
        return DeviceConfig(
            name = p.getString("name", null) ?: Build.MODEL,
            role = runCatching { Role.valueOf(p.getString("role", Role.WORKER.name)!!) }.getOrDefault(Role.WORKER),
            sharePct = p.getInt("share", defaultShare()),
            // New key: the fixed number saved by v0.1 is dropped in favour of automatic.
            threads = p.getInt("threads2", 0),
            rpcPort = p.getInt("rpcPort", 50052),
            keep = p.getString("keep", null) ?: FreezePlan.DEFAULT_KEEP.joinToString(", "),
            freeze = p.getBoolean("freeze", true),
        )
    }

    fun saveConfig(ctx: Context, c: DeviceConfig) {
        sp(ctx).edit()
            .putString("name", c.name)
            .putString("role", c.role.name)
            .putInt("share", c.sharePct.coerceIn(1, 100))
            .putInt("threads2", c.threads.coerceIn(0, 64))
            .putInt("rpcPort", c.rpcPort)
            .putString("keep", c.keep)
            .putBoolean("freeze", c.freeze)
            .apply()
    }

    /** Made once and kept for good, so a host recognises this device after its IP changes. */
    fun deviceId(ctx: Context): String {
        val p = sp(ctx)
        p.getString("deviceId", null)?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        p.edit().putString("deviceId", id).commit()
        return id
    }

    fun paired(ctx: Context): List<Paired> {
        val raw = sp(ctx).getString("paired", null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            List(a.length()) { i ->
                val o = a.getJSONObject(i)
                Paired(o.getString("id"), o.getString("name"), o.getString("ip"), o.getInt("port"))
            }
        }.getOrDefault(emptyList())
    }

    fun savePaired(ctx: Context, list: List<Paired>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("ip", it.ip).put("port", it.port)) }
        sp(ctx).edit().putString("paired", a.toString()).apply()
    }

    fun profiles(ctx: Context): MutableList<ModelProfile> {
        val raw = sp(ctx).getString("profiles", null) ?: return ModelProfile.DEFAULTS.toMutableList()
        return runCatching {
            val a = JSONArray(raw)
            MutableList(a.length()) { i ->
                val o = a.getJSONObject(i)
                ModelProfile(o.getString("name"), o.getString("url"), ChatApi.clampCtx(o.optInt("ctx", ChatApi.CTX_MIN)))
            }
        }.getOrElse { ModelProfile.DEFAULTS.toMutableList() }
    }

    /** [version] is when the list was last changed on any device: the newest list is shared with every device. */
    fun saveProfiles(ctx: Context, list: List<ModelProfile>, version: Long = System.currentTimeMillis()) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("name", it.name).put("url", it.url).put("ctx", it.ctx)) }
        sp(ctx).edit().putString("profiles", a.toString()).putLong("profilesVersion", version).apply()
    }

    fun profilesVersion(ctx: Context): Long = sp(ctx).getLong("profilesVersion", 0L)

    fun selectedProfile(ctx: Context): Int = sp(ctx).getInt("selectedProfile", 0)
    fun setSelectedProfile(ctx: Context, i: Int) = sp(ctx).edit().putInt("selectedProfile", i).apply()

    /** The best memory speed this device has measured (GB/s). A test run while the phone is busy can't lower it. */
    fun bestGbps(ctx: Context): Double = sp(ctx).getFloat("bestGbps", 0f).toDouble()
    fun setBestGbps(ctx: Context, v: Double) = sp(ctx).edit().putFloat("bestGbps", v.toFloat()).apply()

    /** Chat: the model server's address typed by hand; empty = found by itself. */
    fun chatUrl(ctx: Context): String = sp(ctx).getString("chatUrl", "") ?: ""
    fun setChatUrl(ctx: Context, v: String) = sp(ctx).edit().putString("chatUrl", v).apply()

    /** Whether the Chat tab was the one open last. */
    fun chatTab(ctx: Context): Boolean = sp(ctx).getBoolean("chatTab", false)
    fun setChatTab(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("chatTab", v).apply()

    /** Every device seen on the Wi-Fi, the host/worker plan and the forgotten devices, in their wire format. */
    fun roster(ctx: Context): String = sp(ctx).getString("roster", "") ?: ""
    fun setRoster(ctx: Context, v: String) = sp(ctx).edit().putString("roster", v).apply()
    fun plan(ctx: Context): String = sp(ctx).getString("plan", "") ?: ""
    fun setPlan(ctx: Context, v: String) = sp(ctx).edit().putString("plan", v).apply()
    fun forgotten(ctx: Context): String = sp(ctx).getString("forgotten", "") ?: ""
    fun setForgotten(ctx: Context, v: String) = sp(ctx).edit().putString("forgotten", v).apply()

    /** Apps Kill all froze (disabled) because they kept coming back; switched back on by Restore. */
    fun disabled(ctx: Context): Set<String> = sp(ctx).getStringSet("disabled", emptySet())!!.toSet()
    fun setDisabled(ctx: Context, s: Set<String>) = sp(ctx).edit().putStringSet("disabled", s).commit()

    /** Host: the split of the last run that loaded [file] (device name to MB). */
    fun lastSplit(ctx: Context, file: String): Map<String, Long> = runCatching {
        val o = JSONObject(sp(ctx).getString("lastSplit", "{}")!!)
        if (o.optString("file") != file) return emptyMap()
        val s = o.getJSONObject("shares")
        s.keys().asSequence().associateWith { s.getLong(it) }
    }.getOrDefault(emptyMap())

    fun setLastSplit(ctx: Context, file: String, shares: Map<String, Long>) {
        val s = JSONObject()
        shares.forEach { (k, v) -> s.put(k, v) }
        sp(ctx).edit().putString("lastSplit", JSONObject().put("file", file).put("shares", s).toString()).apply()
    }

    fun frozen(ctx: Context): Set<String> = sp(ctx).getStringSet("frozen", emptySet())!!.toSet()
    fun setFrozen(ctx: Context, s: Set<String>) = sp(ctx).edit().putStringSet("frozen", s).commit()

}
