package com.qcenaman.clustersaver.core

/** Bash scripts sent to Termux. Every script logs to a file and prints its tail so results come back short. */
object Scripts {
    const val SERVER_PORT = 8080

    /**
     * llama-server --override-tensor value that keeps the output layer and token embedding inside
     * llama-server on the host. Otherwise they go to the last worker and a score per vocabulary entry
     * crosses Wi-Fi on every token.
     */
    const val HOST_TENSORS = "^(output|token_embd)\\.weight\$=CPU"

    private const val BIN = "\$HOME/llama.cpp/build/bin"
    private val FILE = Regex("^[A-Za-z0-9._-]+\\.gguf$")
    private val ENDPOINT = Regex("^\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5}$")
    private val BIND = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * Shell helpers, written with '@' in place of the dollar sign.
     * cs_threads: one thread per fast core this process may use (top frequency within 80% of the best), 2 to 6.
     * cs_health: which cores and which scheduler group rpc-server is in right now.
     */
    private val HELPERS = """
        cs_threads() {
          cpus=""
          for r in @(awk '/Cpus_allowed_list/{print @2}' /proc/self/status | tr ',' ' '); do
            cpus="@cpus @(seq @{r%-*} @{r#*-})"
          done
          top=0
          for c in @cpus; do
            f=@(cat /sys/devices/system/cpu/cpu@c/cpufreq/cpuinfo_max_freq 2>/dev/null || echo 0)
            [ "@{f:-0}" -gt "@top" ] && top=@f
          done
          n=0; all=0
          for c in @cpus; do
            all=@((all+1))
            f=@(cat /sys/devices/system/cpu/cpu@c/cpufreq/cpuinfo_max_freq 2>/dev/null || echo 0)
            [ "@top" -gt 0 ] && [ @(( @{f:-0} * 10 )) -ge @(( top * 8 )) ] && n=@((n+1))
          done
          [ "@top" -eq 0 ] && n=@((all/2))
          [ "@n" -lt 2 ] && n=2
          [ "@n" -gt 6 ] && n=6
          echo @n
        }
        cs_health() {
          P=@(pgrep -f '^[^ ]*build/bin/[r]pc-server' | head -n1)
          [ -n "@P" ] || return 1
          echo "CPUS=@(awk '/Cpus_allowed_list/{print @2}' /proc/@P/status)"
          echo "CGROUP=@(tr '\n' ' ' < /proc/@P/cgroup)"
          echo "RSS=@(awk '/VmRSS/{print @2}' /proc/@P/status)"
        }
    """.trimIndent().replace('@', '$')

    /*
     * pkill/pgrep -f patterns are anchored to the program path at the start of the command line. Termux runs
     * every script as `bash -c <script>`, and the script text (the pattern and the nohup launch line) is then in
     * bash's own command line, so an unanchored pattern made the script kill itself.
     */

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun logged(name: String, body: String): String =
        "LOG=\"\$HOME/cs-$name.log\"\n(\n$body\n) > \"\$LOG\" 2>&1\nrc=\$?\ntail -n 15 \"\$LOG\"\nexit \$rc\n"

    /** 0 threads means "work it out on the device". */
    private fun threadsLine(threads: Int): String = if (threads > 0) "T=$threads" else "T=\$(cs_threads)"

    fun setup(): String = logged(
        "setup",
        """
        set -e
        termux-wake-lock || true
        export DEBIAN_FRONTEND=noninteractive
        yes | pkg upgrade -y -o Dpkg::Options::=--force-confnew || true
        pkg install -y git cmake clang curl
        cd "${'$'}HOME"
        if [ -d llama.cpp/.git ]; then git -C llama.cpp pull --ff-only || true
        else git clone --depth 1 https://github.com/ggml-org/llama.cpp; fi
        cd llama.cpp
        cmake -B build -DGGML_RPC=ON -DLLAMA_CURL=OFF -DCMAKE_BUILD_TYPE=Release
        cmake --build build --config Release -j"${'$'}(nproc)" --target llama-server
        # llama.cpp renamed rpc-server to ggml-rpc-server; build whichever this checkout has and keep the old name working.
        cmake --build build --config Release -j"${'$'}(nproc)" --target ggml-rpc-server || cmake --build build --config Release -j"${'$'}(nproc)" --target rpc-server
        test -x build/bin/rpc-server || ln -sf ggml-rpc-server build/bin/rpc-server
        test -x build/bin/rpc-server && test -x build/bin/llama-server
        echo SETUP_OK
        """.trimIndent()
    )

    fun startRpc(bind: String, port: Int, threads: Int): String {
        require(BIND.matches(bind)) { "bad bind address" }
        require(port in 1..65535 && threads in 0..64)
        return logged(
            "rpc-start",
            HELPERS + "\n" + """
            termux-wake-lock || true
            pkill -f '^[^ ]*build/bin/[r]pc-server' || true
            sleep 1
            ${threadsLine(threads)}
            nohup $BIN/rpc-server -H $bind -p $port -t "${'$'}T" -c > "${'$'}HOME/cs-rpc.log" 2>&1 &
            sleep 3
            if cs_health; then echo "THREADS=${'$'}T"; echo RPC_OK; else tail -n 20 "${'$'}HOME/cs-rpc.log"; exit 1; fi
            """.trimIndent()
        )
    }

    /** The model file may be a symlink to shared storage, so its size is read through the link (stat -L). */
    fun prepareModel(url: String, file: String): String {
        require(FILE.matches(file)) { "model file name must look like name.gguf" }
        require(url.startsWith("https://")) { "model URL must start with https://" }
        val f = quote(file)
        return logged(
            "model",
            """
            set -e
            mkdir -p "${'$'}HOME/models"
            cd "${'$'}HOME/models"
            if [ ! -f $f ]; then
              curl -fL --retry 5 -C - -o $f.part ${quote(url)}
              mv $f.part $f
            fi
            echo SIZE=${'$'}(stat -L -c %s $f)
            """.trimIndent()
        )
    }

    fun startServer(
        file: String,
        endpoints: List<String>,
        split: List<Long>,
        ctx: Int,
        threads: Int,
        keepOutputOnHost: Boolean = true,
    ): String {
        require(FILE.matches(file))
        require(endpoints.isNotEmpty() && endpoints.size == split.size)
        require(endpoints.all { ENDPOINT.matches(it) })
        require(ctx in 256..262144 && threads in 0..64)
        val rpc = endpoints.joinToString(",")
        val ts = split.joinToString(",") { it.coerceAtLeast(1).toString() }
        // Only pass the option if this llama.cpp build knows it (older Termux builds don't).
        val override = if (keepOutputOnHost) {
            "if $BIN/llama-server --help 2>&1 | grep -q -e '--override-tensor'; then OT='$HOST_TENSORS'; fi"
        } else ":"
        return logged(
            "server-start",
            HELPERS + "\n" + """
            pkill -f '^[^ ]*build/bin/[l]lama-server' || true
            sleep 1
            ${threadsLine(threads)}
            OT=""
            $override
            nohup $BIN/llama-server -m "${'$'}HOME/models/$file" --rpc $rpc --tensor-split $ts -ngl 999 ${'$'}{OT:+-ot "${'$'}OT"} -c $ctx -t "${'$'}T" --host 0.0.0.0 --port $SERVER_PORT > "${'$'}HOME/cs-server.log" 2>&1 &
            sleep 2
            echo "THREADS=${'$'}T"
            echo "OVERRIDE=${'$'}{OT:+on}"
            echo SERVER_STARTED
            """.trimIndent()
        )
    }

    /** Cores and scheduler group of the running rpc-server. */
    fun health(): String = HELPERS + "\ncs_health || echo NO_RPC\n"

    /** What llama-server said about where the weights went when it loaded the model. */
    fun splitInfo(): String =
        "grep -E 'model buffer size|offloaded [0-9]+/[0-9]+ layers' \"\$HOME/cs-server.log\" 2>/dev/null | tail -n 24\necho SPLIT_DONE\n"

    fun stopServer(): String = "pkill -f '^[^ ]*build/bin/[l]lama-server' || true\necho STOPPED\n"

    fun stopAll(): String =
        "pkill -f '^[^ ]*build/bin/[l]lama-server' || true\npkill -f '^[^ ]*build/bin/[r]pc-server' || true\ntermux-wake-unlock || true\necho STOPPED\n"

    fun serverLogTail(): String = "tail -n 25 \"\$HOME/cs-server.log\" 2>/dev/null || echo 'no server log'\n"

    /** Value of a KEY=value line a script printed. */
    fun parseValue(stdout: String, key: String): String? =
        stdout.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$key=") }?.removePrefix("$key=")

    fun parseSize(stdout: String): Long? = parseValue(stdout, "SIZE")?.toLongOrNull()

    fun fileFromUrl(url: String): String = url.substringBefore('?').substringAfterLast('/')

    fun isValidModelFile(file: String): Boolean = FILE.matches(file)
}
