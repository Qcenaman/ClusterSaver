package com.qcenaman.clustersaver

import android.content.Context
import com.qcenaman.clustersaver.core.Scripts
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The official llama.cpp Android build, unpacked and run as shell through Shizuku. */
object Llama {
    /** Last known: the pinned build is unpacked on this device. */
    @Volatile var ready = false
        private set

    fun check(): Boolean {
        if (!ShizukuShell.granted()) return ready
        ready = runCatching { ShizukuShell.exec(Scripts.installed()).second.contains("INSTALLED") }.getOrDefault(false)
        return ready
    }

    /** Makes sure the pinned build is there: downloads it (checksum verified) and unpacks it if not. Blocking. */
    fun ensure(ctx: Context, force: Boolean = false): Boolean {
        if (!ShizukuShell.granted()) {
            Cluster.log("Shizuku isn't running, or ClusterSaver isn't allowed in it")
            return false
        }
        if (!force && check()) return true
        val dir = ctx.getExternalFilesDir(null)
        if (dir == null) {
            Cluster.log("No storage folder for the download")
            return false
        }
        val tar = File(dir, "llama-${Scripts.LLAMA_BUILD}.tar.gz")
        Cluster.log("Getting llama.cpp ${Scripts.LLAMA_BUILD} (official Android build, about 84 MB)…")
        if (!Download.fetch(Scripts.LLAMA_URL, tar, Scripts.LLAMA_SHA256)) return false
        val (code, out) = runCatching { ShizukuShell.exec(Scripts.install(tar.absolutePath)) }
            .getOrElse { -1 to (it.message ?: it.toString()) }
        tar.delete()
        ready = code == 0 && out.contains("SETUP_OK")
        Cluster.log(
            if (ready) "llama.cpp ${Scripts.LLAMA_BUILD} is installed"
            else "Installing llama.cpp failed:\n" + out.lines().filter { it.isNotBlank() }.takeLast(8).joinToString("\n")
        )
        return ready
    }
}

/** Model files: found in the phone's Download folder, or downloaded into the app's own folder. */
object Models {
    fun dir(ctx: Context): File? = ctx.getExternalFilesDir("models")

    /** Path and size of [file], read through symlinks by the shell, or null if it isn't on this device. */
    fun locate(ctx: Context, file: String): Pair<String, Long>? {
        val script = Scripts.locateModel(Scripts.modelPaths(file, dir(ctx)?.absolutePath))
        val out = runCatching { ShizukuShell.exec(script).second }.getOrDefault("")
        val path = Scripts.parseValue(out, "MODEL") ?: return null
        val size = Scripts.parseSize(out) ?: return null
        return if (size > 0) path to size else null
    }

    fun download(ctx: Context, url: String, file: String): Boolean {
        val d = dir(ctx) ?: return false
        return Download.fetch(url, File(d, file), null)
    }
}

object Download {
    /** Fetches [url] into [dest], resuming a partial .part file and checking [sha256] when given. Blocking. */
    fun fetch(url: String, dest: File, sha256: String?): Boolean {
        try {
            dest.parentFile?.mkdirs()
            if (dest.exists() && (sha256 == null || sha(dest) == sha256)) return true
            val part = File(dest.path + ".part")
            var have = if (part.exists()) part.length() else 0L
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val code = c.responseCode
            if (code == 200) have = 0
            else if (code != 206) {
                Cluster.log("Download failed: HTTP $code from $url")
                return false
            }
            val total = if (c.contentLengthLong > 0) have + c.contentLengthLong else -1L
            var shown = -1
            c.inputStream.use { input ->
                FileOutputStream(part, have > 0).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = have
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val tenth = (done * 10 / total).toInt()
                            if (tenth != shown) {
                                shown = tenth
                                Cluster.log("Downloaded ${tenth * 10}% of ${total / 1_048_576} MB")
                            }
                        }
                    }
                }
            }
            if (sha256 != null && sha(part) != sha256) {
                part.delete()
                Cluster.log("The download's checksum didn't match, so it was deleted")
                return false
            }
            return part.renameTo(dest)
        } catch (e: Exception) {
            Cluster.log("Download failed: ${e.message}")
            return false
        }
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
