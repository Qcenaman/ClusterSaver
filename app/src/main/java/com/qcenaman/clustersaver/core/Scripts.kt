package com.qcenaman.clustersaver.core

/**
 * Shell scripts run as the shell user through Shizuku. llama.cpp is the official Android build, unpacked in
 * [DIR]. Running it as shell keeps it out of the slow-core groups Android puts background apps in while the
 * screen is off, and taskset pins it to the big cores. Every script logs to a file and prints its tail so
 * results come back short.
 *
 * Scripts are written with '@' in place of the shell's dollar sign; [sh] swaps it back.
 */
object Scripts {
    const val SERVER_PORT = 8080

    /** Official llama.cpp release every device runs: the same build everywhere, so their RPC versions match. */
    const val LLAMA_BUILD = "b12930"
    const val LLAMA_URL =
        "https://github.com/ggml-org/llama.cpp/releases/download/$LLAMA_BUILD/llama-$LLAMA_BUILD-bin-android-arm64.tar.gz"
    const val LLAMA_SHA256 = "388c992a8d71978ce2ebaf79e87303f65787414b75c11442bbeea3ddf1d3db52"

    /** Turns Android logging back on where the phone ships with it suppressed (Red Magic sets log.tag=S at boot). */
    const val LOGGING_ON = "if [ \"\$(getprop log.tag)\" = S ]; then setprop log.tag V; echo LOGGING_ON; fi\n"

    const val DIR = "/data/local/tmp/clustersaver"
    const val BIN = "$DIR/$LLAMA_BUILD"

    /** Models are looked for here first, then in the app's own download folder. */
    const val DOWNLOADS = "/sdcard/Download"

    /**
     * llama-server --override-tensor value that keeps the output layer and token embedding inside
     * llama-server on the host. Otherwise they go to the last worker and a score per vocabulary entry
     * crosses Wi-Fi on every token.
     */
    const val HOST_TENSORS = "^(output|token_embd)\\.weight\$=CPU"

    /*
     * pkill/pgrep -f patterns are anchored to the program path at the start of the command line. The script
     * itself runs as `sh -c <script>`, and its text (the pattern and the launch line) is then in sh's own
     * command line, so an unanchored pattern would make the script kill itself.
     */
    const val RPC_PATTERN = "^[^ ]*/clustersaver/[^ ]*/[g]gml-rpc-server"
    const val SERVER_PATTERN = "^[^ ]*/clustersaver/[^ ]*/[l]lama-server"

    private val FILE = Regex("^[A-Za-z0-9._-]+\\.gguf$")
    private val PATH = Regex("^/[A-Za-z0-9._/-]+$")
    /** Android installs apps in folders like /data/app/~~Xy==/pkg-Ab==/base.apk, so ~ = + are allowed here. */
    private val APK = Regex("^/[A-Za-z0-9._/~=+-]+\\.apk$")
    private val ENDPOINT = Regex("^\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5}$")
    private val BIND = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    private fun sh(text: String): String = text.trimIndent().replace('@', '$')

    /**
     * cs_fast: the big cores (top frequency at least 70% of the fastest core), as CS_N, CS_MASK (hex, for
     * taskset) and CS_LIST. Little cores are left out: llama.cpp threads wait for each other every step.
     * cs_health: cores, scheduler group and memory of the running rpc-server.
     */
    private val HELPERS = sh(
        """
        cs_fast() {
          top=0
          for f in /sys/devices/system/cpu/cpu[0-9]*/cpufreq/cpuinfo_max_freq; do
            v=@(cat "@f" 2>/dev/null || echo 0)
            if [ "@{v:-0}" -gt "@top" ]; then top=@v; fi
          done
          CS_N=0; CS_LIST=""; m=0
          for d in /sys/devices/system/cpu/cpu[0-9]*; do
            c=@{d##*cpu}
            v=@(cat "@d/cpufreq/cpuinfo_max_freq" 2>/dev/null || echo 0)
            if [ "@top" -eq 0 ] || [ @(( @{v:-0} * 100 )) -ge @(( top * 70 )) ]; then
              CS_N=@((CS_N+1)); CS_LIST="@CS_LIST @c"; m=@(( m | (1 << c) ))
            fi
          done
          CS_MASK=@(printf '%x' "@m")
          if [ "@CS_N" -lt 2 ]; then CS_N=2; fi
          if [ "@CS_N" -gt 8 ]; then CS_N=8; fi
          TS=""
          if [ "@m" -gt 0 ] && taskset "@CS_MASK" true 2>/dev/null; then TS="taskset @CS_MASK"; fi
        }
        cs_health() {
          P=@(pgrep -f '$RPC_PATTERN' | head -n1)
          [ -n "@P" ] || return 1
          echo "CPUS=@(awk '/Cpus_allowed_list/{print @2}' /proc/@P/status)"
          echo "CGROUP=@(tr '\n' ' ' < /proc/@P/cgroup)"
          echo "RSS=@(awk '/VmRSS/{print @2}' /proc/@P/status)"
        }
        export HOME=$DIR LD_LIBRARY_PATH=$BIN
        """
    )

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun logged(name: String, body: String): String =
        "mkdir -p $DIR\nLOG=\"$DIR/cs-$name.log\"\n(\n$body\n) > \"\$LOG\" 2>&1\nrc=\$?\ntail -n 15 \"\$LOG\"\nexit \$rc\n"

    /** 0 threads means "one per big core". */
    private fun threadsLine(threads: Int): String = if (threads > 0) "T=$threads" else "T=\$CS_N"

    /** Prints INSTALLED when this device has the pinned llama.cpp build. */
    fun installed(): String = "test -x $BIN/ggml-rpc-server && test -x $BIN/llama-server && echo INSTALLED\n"

    /**
     * Unpacks the downloaded release in [tar] into [BIN], keeps only what the cluster runs, removes older builds.
     * --no-same-owner: older Android's tar (Note 9) otherwise tries to give files the archive's owner and fails.
     */
    fun install(tar: String): String {
        require(PATH.matches(tar)) { "bad archive path" }
        return logged(
            "install",
            sh(
                """
                set -e
                rm -rf $DIR/unpack
                mkdir -p $DIR/unpack
                tar -xzf ${quote(tar)} --no-same-owner -C $DIR/unpack
                SRC=@(ls -d $DIR/unpack/llama-* | head -n1)
                [ -d "@SRC" ]
                rm -rf $BIN
                mv "@SRC" $BIN
                rm -rf $DIR/unpack
                cd $BIN
                for f in llama llama-*; do if [ "@f" != llama-server ]; then rm -f "@f"; fi; done
                for f in libllama-*-impl.so; do if [ "@f" != libllama-server-impl.so ]; then rm -f "@f"; fi; done
                chmod 755 $BIN/*
                for d in $DIR/b*; do if [ "@d" != $BIN ]; then rm -rf "@d"; fi; done
                export HOME=$DIR LD_LIBRARY_PATH=$BIN
                ./llama-server --version 2>&1 | tail -n 2
                test -x ./ggml-rpc-server
                echo SETUP_OK
                """
            )
        )
    }

    fun startRpc(bind: String, port: Int, threads: Int): String {
        require(BIND.matches(bind)) { "bad bind address" }
        require(port in 1..65535 && threads in 0..64)
        return logged(
            "rpc-start",
            HELPERS + "\n" + sh(
                """
                if [ ! -x $BIN/ggml-rpc-server ]; then echo "llama.cpp $LLAMA_BUILD is not installed on this device"; exit 1; fi
                pkill -f '$RPC_PATTERN' || true
                sleep 1
                cs_fast
                ${threadsLine(threads)}
                cd $BIN
                setsid nohup @TS $BIN/ggml-rpc-server -H $bind -p $port -t "@T" -c > $DIR/cs-rpc.log 2>&1 < /dev/null &
                sleep 3
                if cs_health; then echo "THREADS=@T"; echo RPC_OK; else tail -n 20 $DIR/cs-rpc.log; exit 1; fi
                """
            )
        )
    }

    /** Prints MODEL=<path> and SIZE=<bytes> for the first of [paths] that exists (through symlinks), else MISSING. */
    fun locateModel(paths: List<String>): String {
        require(paths.isNotEmpty() && paths.all { PATH.matches(it) }) { "bad model path" }
        return sh(
            """
            for p in ${paths.joinToString(" ") { quote(it) }}; do
              if [ -f "@p" ]; then echo "MODEL=@p"; echo "SIZE=@(stat -L -c %s "@p")"; exit 0; fi
            done
            echo MISSING
            """
        ) + "\n"
    }

    /** Where [file] is looked for, in order: the phone's Download folder, then the app's own models folder. */
    fun modelPaths(file: String, appModelsDir: String?): List<String> {
        require(FILE.matches(file)) { "model file name must look like name.gguf" }
        return listOfNotNull("$DOWNLOADS/$file", appModelsDir?.let { "$it/$file" }?.takeIf { PATH.matches(it) })
    }

    fun startServer(
        model: String,
        endpoints: List<String>,
        split: List<Long>,
        ctx: Int,
        threads: Int,
        keepOutputOnHost: Boolean = true,
    ): String {
        require(PATH.matches(model) && model.endsWith(".gguf")) { "bad model path" }
        require(endpoints.isNotEmpty() && endpoints.size == split.size)
        require(endpoints.all { ENDPOINT.matches(it) })
        require(ctx in 256..262144 && threads in 0..64)
        val rpc = endpoints.joinToString(",")
        val ts = split.joinToString(",") { it.coerceAtLeast(1).toString() }
        val ot = if (keepOutputOnHost) " -ot ${quote(HOST_TENSORS)}" else ""
        return logged(
            "server-start",
            HELPERS + "\n" + sh(
                """
                pkill -f '$SERVER_PATTERN' || true
                sleep 1
                cs_fast
                ${threadsLine(threads)}
                cd $BIN
                setsid nohup @TS $BIN/llama-server -m ${quote(model)} --rpc $rpc --tensor-split $ts -ngl 999$ot --fit off -np 1 -c $ctx -t "@T" --host 0.0.0.0 --port $SERVER_PORT > $DIR/cs-server.log 2>&1 < /dev/null &
                sleep 2
                echo "THREADS=@T"
                echo "OVERRIDE=${if (keepOutputOnHost) "on" else ""}"
                echo SERVER_STARTED
                """
            )
        )
    }

    /** Memory speed measured by the app's own code running as shell on the big cores ([apk] is the app's APK). */
    fun bench(apk: String, runs: Int = 5): String {
        require(APK.matches(apk)) { "bad apk path" }
        require(runs in 1..7)
        return HELPERS + "\n" + sh(
            """
            cs_fast
            @TS app_process -Djava.class.path=${quote(apk)} /system/bin com.qcenaman.clustersaver.BenchMain @CS_N $runs
            """
        ) + "\n"
    }

    /** Prints ALIVE while the rpc-server process exists, busy or not. */
    fun rpcAlive(): String = "if pgrep -f '$RPC_PATTERN' > /dev/null; then echo ALIVE; else echo GONE; fi\n"

    /** Cores and scheduler group of the running rpc-server. */
    fun health(): String = HELPERS + "\ncs_health || echo NO_RPC\n"

    /** What llama-server said about where the weights went when it loaded the model. */
    fun splitInfo(): String =
        "grep -E 'model buffer size|offloaded [0-9]+/[0-9]+ layers' $DIR/cs-server.log 2>/dev/null | tail -n 24\necho SPLIT_DONE\n"

    fun stopServer(): String = "pkill -f '$SERVER_PATTERN' || true\necho STOPPED\n"

    fun stopAll(): String = "pkill -f '$SERVER_PATTERN' || true\npkill -f '$RPC_PATTERN' || true\necho STOPPED\n"

    fun serverLogTail(): String = "tail -n 25 $DIR/cs-server.log 2>/dev/null || echo 'no server log'\n"

    /** Value of a KEY=value line a script printed. */
    fun parseValue(stdout: String, key: String): String? =
        stdout.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$key=") }?.removePrefix("$key=")

    fun parseSize(stdout: String): Long? = parseValue(stdout, "SIZE")?.toLongOrNull()

    fun fileFromUrl(url: String): String = url.substringBefore('?').substringAfterLast('/')

    fun isValidModelFile(file: String): Boolean = FILE.matches(file)
}
