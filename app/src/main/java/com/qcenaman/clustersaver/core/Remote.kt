package com.qcenaman.clustersaver.core

/** What a remote command asks for, checked before anything on the device is changed. */
sealed interface RemoteCmd {
    object Status : RemoteCmd
    data class Log(val lines: Int) : RemoteCmd
    data class Configure(
        val host: Boolean?,
        val name: String?,
        val sharePct: Int?,
        val threads: Int?,
        val freeze: Boolean?,
        val keep: String?,
    ) : RemoteCmd
    data class Pair(val worker: Paired) : RemoteCmd
    object Forget : RemoteCmd
    data class Profile(val profile: ModelProfile) : RemoteCmd
    data class Select(val name: String) : RemoteCmd
    data class Context(val ctx: Int) : RemoteCmd
    object Start : RemoteCmd
    object Stop : RemoteCmd
    object Rebalance : RemoteCmd
    object Setup : RemoteCmd
    object KillAll : RemoteCmd
    object Restore : RemoteCmd
    object Bench : RemoteCmd
    object Compare : RemoteCmd
    /** The whole cluster, as the device list's Start cluster and Stop cluster buttons. */
    object Go : RemoteCmd
    object StopAll : RemoteCmd
    /** Close ClusterSaver: stop what runs, put every app back and stop the service, like the Quit button. */
    object Quit : RemoteCmd
    object Devices : RemoteCmd
    /** host / workers: device names, IDs or IPs; workers comma separated, "none" for no workers. */
    data class SetPlan(val host: String?, val workers: List<String>?) : RemoteCmd
    data class Bad(val error: String) : RemoteCmd
}

/**
 * Remote control: the same actions as the buttons, sent as a broadcast that only the shell
 * (adb, Shizuku, MobileTokenSaver) is allowed to send.
 */
object Remote {
    const val ACTION = "com.qcenaman.clustersaver.REMOTE"
    val KEYS = listOf("cmd", "role", "name", "share", "threads", "freeze", "keep", "id", "ip", "port", "url", "ctx", "lines", "host", "workers")
    private val IP = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private const val CTX_RANGE = "ctx must be ${ChatApi.CTX_MIN}-${ChatApi.CTX_MAX} (8k-128k)"

    private fun flag(v: String): Boolean? = when (v.trim().lowercase()) {
        "true", "1", "on", "yes" -> true
        "false", "0", "off", "no" -> false
        else -> null
    }

    fun parse(a: Map<String, String>): RemoteCmd {
        return when (a["cmd"]?.trim()?.lowercase()) {
            null, "" -> RemoteCmd.Bad("missing cmd")
            "status" -> RemoteCmd.Status
            "log" -> RemoteCmd.Log((a["lines"]?.toIntOrNull() ?: 30).coerceIn(1, 200))
            "config", "role" -> configure(a)
            "pair" -> pair(a)
            "forget" -> RemoteCmd.Forget
            "profile" -> profile(a)
            "ctx", "context" -> a["ctx"]?.trim()?.toIntOrNull()?.takeIf { it in ChatApi.CTX_MIN..ChatApi.CTX_MAX }
                ?.let { RemoteCmd.Context(it) } ?: RemoteCmd.Bad(CTX_RANGE)
            "select" -> a["name"]?.trim()?.takeIf { it.isNotEmpty() }?.let { RemoteCmd.Select(it) }
                ?: RemoteCmd.Bad("select needs name")
            "start" -> RemoteCmd.Start
            "stop" -> RemoteCmd.Stop
            "rebalance" -> RemoteCmd.Rebalance
            "setup" -> RemoteCmd.Setup
            "killall" -> RemoteCmd.KillAll
            "restore" -> RemoteCmd.Restore
            "bench" -> RemoteCmd.Bench
            "compare", "besthost" -> RemoteCmd.Compare
            "go", "startall" -> RemoteCmd.Go
            "stopall" -> RemoteCmd.StopAll
            "quit", "exit", "close" -> RemoteCmd.Quit
            "devices" -> RemoteCmd.Devices
            "plan" -> plan(a)
            else -> RemoteCmd.Bad("unknown cmd: ${a["cmd"]}")
        }
    }

    private fun configure(a: Map<String, String>): RemoteCmd {
        val host = when (a["role"]?.trim()?.lowercase()) {
            null -> null
            "host" -> true
            "worker" -> false
            else -> return RemoteCmd.Bad("role must be host or worker")
        }
        val share = a["share"]?.let { it.toIntOrNull()?.takeIf { v -> v in 1..100 } ?: return RemoteCmd.Bad("share must be 1-100") }
        val threads = a["threads"]?.let { it.toIntOrNull()?.takeIf { v -> v in 0..64 } ?: return RemoteCmd.Bad("threads must be 0-64") }
        val freeze = a["freeze"]?.let { flag(it) ?: return RemoteCmd.Bad("freeze must be true or false") }
        val name = a["name"]?.let { Pairing.cleanName(it).ifEmpty { return RemoteCmd.Bad("name is empty") } }
        val keep = a["keep"]
        if (listOf(host, share, threads, freeze, name, keep).all { it == null }) {
            return RemoteCmd.Bad("nothing to change")
        }
        return RemoteCmd.Configure(host, name, share, threads, freeze, keep)
    }

    private fun plan(a: Map<String, String>): RemoteCmd {
        val host = a["host"]?.trim()
        val workers = a["workers"]?.trim()?.let { w ->
            if (w.equals("none", ignoreCase = true)) emptyList() else w.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        if (host == null && workers == null) return RemoteCmd.Bad("plan needs host and/or workers")
        return RemoteCmd.SetPlan(host?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) } ?: host?.let { "" }, workers)
    }

    private fun pair(a: Map<String, String>): RemoteCmd {
        val id = a["id"]?.trim().orEmpty()
        val ip = a["ip"]?.trim().orEmpty()
        val port = a["port"]?.toIntOrNull() ?: 50052
        if (!Pairing.ID.matches(id)) return RemoteCmd.Bad("pair needs the worker's id (from its status)")
        if (!IP.matches(ip)) return RemoteCmd.Bad("pair needs the worker's ip")
        if (port !in 1..65535) return RemoteCmd.Bad("bad port")
        return RemoteCmd.Pair(Paired(id, Pairing.cleanName(a["name"].orEmpty()).ifEmpty { "Worker" }, ip, port))
    }

    private fun profile(a: Map<String, String>): RemoteCmd {
        val name = a["name"]?.trim().orEmpty()
        val url = a["url"]?.trim().orEmpty()
        val ctx = a["ctx"]?.toIntOrNull() ?: ChatApi.CTX_MIN
        if (name.isEmpty()) return RemoteCmd.Bad("profile needs name")
        if (!url.startsWith("https://") && !url.startsWith("http://")) return RemoteCmd.Bad("profile needs a model url")
        if (!Scripts.isValidModelFile(Scripts.fileFromUrl(url))) return RemoteCmd.Bad("the url must end in .gguf")
        if (ctx !in ChatApi.CTX_MIN..ChatApi.CTX_MAX) return RemoteCmd.Bad(CTX_RANGE)
        return RemoteCmd.Profile(ModelProfile(name, url, ctx))
    }
}
