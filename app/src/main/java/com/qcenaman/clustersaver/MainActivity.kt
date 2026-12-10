package com.qcenaman.clustersaver

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.integration.android.IntentIntegrator
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.qcenaman.clustersaver.core.ChatApi
import com.qcenaman.clustersaver.core.Known
import com.qcenaman.clustersaver.core.Plan
import com.qcenaman.clustersaver.core.Roster
import com.qcenaman.clustersaver.core.ModelProfile
import com.qcenaman.clustersaver.core.Paired
import com.qcenaman.clustersaver.core.Pairing
import com.qcenaman.clustersaver.core.Scripts
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private lateinit var stateTv: TextView
    private lateinit var checksTv: TextView
    private lateinit var peersTv: TextView
    private lateinit var urlTv: TextView
    private lateinit var logTv: TextView
    private lateinit var killTv: TextView
    private lateinit var splitTv: TextView
    private lateinit var compareTv: TextView
    private var loadingConfig = false
    private lateinit var nameEt: EditText
    private lateinit var shareEt: EditText
    private lateinit var threadsEt: EditText
    private lateinit var keepEt: EditText
    private lateinit var freezeCb: CheckBox
    private lateinit var workerRb: RadioButton
    private lateinit var hostRb: RadioButton
    private lateinit var hostBox: LinearLayout
    private lateinit var profileSp: Spinner
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var shizukuBtn: Button
    private lateinit var batteryBtn: Button
    private var profiles = mutableListOf<ModelProfile>()
    private lateinit var chat: ChatPanel
    private lateinit var clusterView: View
    private lateinit var tabCluster: TextView
    private lateinit var tabChat: TextView
    private lateinit var ctxTv: TextView
    private lateinit var ctxSeek: SeekBar
    private lateinit var ctxApplyBtn: Button
    private lateinit var devicesBox: LinearLayout
    private lateinit var planTv: TextView
    private lateinit var goBtn: Button
    private var devicesSig = ""

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cluster.init(this)
        Devices.init(this)
        setContentView(buildRoot())
        loadConfig()
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuListener) }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
        }
    }

    override fun onResume() {
        super.onResume()
        // Runs while the app is open (or in Recents) and closes on Quit; it never starts by itself.
        runCatching { ClusterService.start(this, fromScreen = true) }
        Cluster.listener = { refresh() }
        Cluster.configListener = { loadConfig(); refresh() }
        Devices.listener = { renderDevices() }
        loadConfig()
        refresh()
        showTab(Prefs.chatTab(this))
    }

    override fun onPause() {
        chat.hide()
        saveConfig()
        Cluster.listener = null
        Cluster.configListener = null
        Devices.listener = null
        super.onPause()
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        refresh()
    }

    // ---- UI ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun header(text: String) = TextView(this).apply {
        this.text = text
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun label(text: String) = TextView(this).apply { this.text = text; setPadding(0, dp(8), 0, 0) }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun edit(type: Int) = EditText(this).apply { inputType = type }

    private fun seekListener(onChange: () -> Unit, onDone: () -> Unit = {}) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) = onChange()
        override fun onStartTrackingTouch(s: SeekBar?) = Unit
        override fun onStopTrackingTouch(s: SeekBar?) = onDone()
    }

    /** Two tabs: Cluster (all the settings, as before) and Chat (talk to the model). */
    private fun buildRoot(): View {
        chat = ChatPanel(this)
        clusterView = buildUi()
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabCluster = tab("Cluster") { showTab(false) }
        tabChat = tab("Chat") { showTab(true) }
        bar.addView(tabCluster, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(tabChat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(tab("Quit") { quitApp() }.apply { setPadding(dp(16), dp(12), dp(16), dp(12)) })
        val frame = FrameLayout(this)
        frame.addView(clusterView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(chat.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        applyInsets(root)
        showTab(Prefs.chatTab(this))
        return root
    }

    /** Close ClusterSaver completely: stop what runs here, put every app back, stop the service. */
    private fun quitApp() {
        val close = {
            ClusterService.quit(this)
            finishAndRemoveTask()
        }
        if (Cluster.busy || KillAll.active) {
            AlertDialog.Builder(this)
                .setTitle("Quit ClusterSaver?")
                .setMessage("Something is running on this device. Quit stops it, turns Kill all off and puts every app back.")
                .setPositiveButton("Quit") { _, _ -> close() }
                .setNegativeButton("Cancel", null)
                .show()
        } else close()
    }

    private fun tab(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 16f
        gravity = Gravity.CENTER
        setPadding(0, dp(12), 0, dp(12))
        setOnClickListener { onClick() }
    }

    private fun styleTab(t: TextView, on: Boolean) {
        t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        t.setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFF9E9E9E.toInt())
        t.setBackgroundColor(if (on) 0xFF2C2C2C.toInt() else 0xFF161616.toInt())
    }

    private fun showTab(chatOn: Boolean) {
        clusterView.visibility = if (chatOn) View.GONE else View.VISIBLE
        chat.view.visibility = if (chatOn) View.VISIBLE else View.GONE
        styleTab(tabCluster, !chatOn)
        styleTab(tabChat, chatOn)
        Prefs.setChatTab(this, chatOn)
        if (chatOn) chat.show() else chat.hide()
    }

    /** Keeps the tabs below the status bar and the chat's text box above the keyboard. */
    private fun applyInsets(root: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
                )
                v.setPadding(i.left, i.top, i.right, i.bottom)
                WindowInsets.CONSUMED
            }
        } else {
            // Android 10 and older (the Note 9): no inset types yet, and resizing the window is how the
            // text box stays above the keyboard there. Deprecated only from Android 11, which takes the branch above.
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        stateTv = TextView(this).apply { textSize = 20f; setTypeface(typeface, Typeface.BOLD) }
        root.addView(stateTv)
        urlTv = TextView(this).apply { textSize = 15f; setTextIsSelectable(true) }
        root.addView(urlTv)

        root.addView(header("Devices"))
        root.addView(label("ClusterSaver runs only while it's open: open it on every device you want in the cluster. Quit (top right) closes it and puts every app back. Tick Host on one device and Worker on the others. The list and the ticks are the same on every device. Start cluster, on any of them, runs Kill all on the ticked devices, starts the workers, then the host. Long-press a device to forget it."))
        devicesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        root.addView(devicesBox)
        planTv = TextView(this).apply { setTypeface(typeface, Typeface.BOLD) }
        root.addView(planTv)
        goBtn = button("Start cluster") {
            saveConfig()
            val problem = Devices.go(profiles.getOrNull(profileSp.selectedItemPosition))
            if (problem != null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            refresh()
        }
        root.addView(goBtn)
        root.addView(button("Stop cluster (every device)") { Devices.stopAll(); refresh() })

        val modelBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(modelBox)

        root.addView(header("Checks"))
        checksTv = TextView(this)
        root.addView(checksTv)
        shizukuBtn = button("Allow Shizuku") { ShizukuShell.request(1) }
        batteryBtn = button("Set battery to Unrestricted") { askBattery() }
        root.addView(shizukuBtn); root.addView(batteryBtn)
        root.addView(label("llama.cpp runs through Shizuku on the big cores; no Termux needed. Start installs it if it's missing."))
        root.addView(button("Install llama.cpp (${Scripts.LLAMA_BUILD})") { saveConfig(); Cluster.setup() })

        root.addView(header("This device"))
        root.addView(label("Name"))
        nameEt = edit(InputType.TYPE_CLASS_TEXT); root.addView(nameEt)
        val roleGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        workerRb = RadioButton(this).apply { text = "Worker"; id = View.generateViewId() }
        hostRb = RadioButton(this).apply { text = "Host"; id = View.generateViewId() }
        roleGroup.addView(workerRb); roleGroup.addView(hostRb)
        roleGroup.setOnCheckedChangeListener { _, _ ->
            hostBox.visibility = if (hostRb.isChecked) View.VISIBLE else View.GONE
            // Picked as host by hand: check whether another device would do the job better.
            if (!loadingConfig && hostRb.isChecked && !Cluster.busy) {
                saveConfig()
                runCatching { Cluster.compare() }
            }
        }
        root.addView(label("Role")); root.addView(roleGroup)
        root.addView(label("Share of free memory to give (%)"))
        shareEt = edit(InputType.TYPE_CLASS_NUMBER); root.addView(shareEt)
        root.addView(label("CPU threads (0 = automatic: one per fast core)"))
        threadsEt = edit(InputType.TYPE_CLASS_NUMBER); root.addView(threadsEt)
        freezeCb = CheckBox(this).apply { text = "Freeze other apps while running" }
        root.addView(freezeCb)
        root.addView(label("Apps to keep running (package names, comma separated)"))
        keepEt = edit(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE); root.addView(keepEt)
        root.addView(button("Show pairing QR code (on a worker)") { showQr() })

        modelBox.addView(header("Model"))
        modelBox.addView(label("Start cluster uses the model selected on the device where it is pressed."))
        profileSp = Spinner(this)
        modelBox.addView(profileSp)
        val profRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        profRow.addView(button("New") { editProfile(-1) })
        profRow.addView(button("Edit") { editProfile(profileSp.selectedItemPosition) })
        profRow.addView(button("Delete") { deleteProfile(profileSp.selectedItemPosition) })
        modelBox.addView(profRow)
        ctxTv = label("").apply { textSize = 16f; setTypeface(typeface, Typeface.BOLD) }
        modelBox.addView(ctxTv)
        ctxSeek = SeekBar(this).apply { max = ChatApi.SLIDER_MAX; setPadding(dp(8), dp(12), dp(8), dp(12)) }
        ctxSeek.setOnSeekBarChangeListener(seekListener({ showCtx() }, { saveCtx() }))
        modelBox.addView(ctxSeek)
        modelBox.addView(label("8k to 128k tokens, saved for the selected model. More context lets a chat run longer but needs more memory on every device; if loading fails, go lower. Used on the next Start."))
        ctxApplyBtn = button("Reload the running model with this context") {
            Cluster.setContext(ChatApi.ctxFromSlider(ctxSeek.progress))
            refresh()
        }
        modelBox.addView(ctxApplyBtn)
        hostBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hostBox.addView(header("Model split"))
        splitTv = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f; setTextIsSelectable(true) }
        hostBox.addView(splitTv)
        hostBox.addView(header("Workers"))
        peersTv = TextView(this)
        hostBox.addView(peersTv)
        hostBox.addView(button("Rebalance now (reload with current devices)") { Cluster.rebalance() })
        hostBox.addView(button("Scan a worker's QR code") { scanQr() })
        hostBox.addView(button("Forget paired workers") { Cluster.forgetPaired(); refresh() })
        root.addView(hostBox)

        root.addView(header("Best host"))
        root.addView(label("Measures this device and every other device where ClusterSaver is started or running this same test, then ranks them (memory speed x free memory). Takes 45 seconds. It also runs by itself when you pick Host."))
        root.addView(button("Find best host") { runCatching { Cluster.compare() }; refresh() })
        compareTv = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f; setTextIsSelectable(true) }
        root.addView(compareTv)

        root.addView(header("This device only"))
        startBtn = button("Start this device only") {
            saveConfig()
            Cluster.start(profiles.getOrNull(profileSp.selectedItemPosition))
        }
        stopBtn = button("Stop this device") { Cluster.stop() }
        root.addView(startBtn); root.addView(stopBtn)
        root.addView(header("Free memory"))
        killTv = TextView(this)
        root.addView(killTv)
        root.addView(label("Kill all stops every app that isn't needed for the shared model. RustDesk is stopped too. Tailscale, MobileTokenSaver, ChargeHold, Claude, XGesture, Nova, every accessibility service and the app on screen stay. Apps that keep coming back are frozen for the run instead of being stopped over and over. Restore switches everything back on (and so does the next start of ClusterSaver if it was closed mid-run)."))
        root.addView(button("Kill all") { KillAll.start(this); refresh() })
        root.addView(button("Restore") {
            KillAll.stop(this)
            // Off the screen's thread: putting hundreds of apps back takes a while (it froze the app before).
            Thread { Cluster.restoreApps(); runOnUiThread { refresh() } }.start()
            refresh()
        })

        root.addView(header("Log"))
        logTv = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        root.addView(logTv)

        return ScrollView(this).apply {
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun loadConfig() {
        loadingConfig = true
        val c = Prefs.config(this)
        nameEt.setText(c.name)
        shareEt.setText(c.sharePct.toString())
        threadsEt.setText(c.threads.toString())
        keepEt.setText(c.keep)
        freezeCb.isChecked = c.freeze
        if (c.role == Role.HOST) hostRb.isChecked = true else workerRb.isChecked = true
        hostBox.visibility = if (c.role == Role.HOST) View.VISIBLE else View.GONE
        profiles = Prefs.profiles(this)
        bindProfiles(Prefs.selectedProfile(this))
        loadingConfig = false
    }

    private fun bindProfiles(select: Int) {
        profileSp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, profiles.map { it.name })
        if (profiles.isNotEmpty()) profileSp.setSelection(select.coerceIn(0, profiles.size - 1))
        profileSp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                Prefs.setSelectedProfile(this@MainActivity, pos)
                profiles.getOrNull(pos)?.let { ctxSeek.progress = ChatApi.sliderFromCtx(it.ctx) }
                showCtx()
            }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
    }

    private fun saveConfig() {
        val old = Prefs.config(this)
        Prefs.saveConfig(this, DeviceConfig(
            name = nameEt.text.toString().trim().ifEmpty { Build.MODEL },
            role = if (hostRb.isChecked) Role.HOST else Role.WORKER,
            sharePct = shareEt.text.toString().toIntOrNull() ?: old.sharePct,
            threads = threadsEt.text.toString().toIntOrNull() ?: old.threads,
            rpcPort = old.rpcPort,
            keep = keepEt.text.toString(),
            freeze = freezeCb.isChecked,
        ))
    }

    private fun editProfile(index: Int) {
        val p = profiles.getOrNull(index)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = edit(InputType.TYPE_CLASS_TEXT).apply { hint = "Name"; setText(p?.name ?: "") }
        val url = edit(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply { hint = "https://…/model.gguf"; setText(p?.url ?: "") }
        val ctxLabel = label("")
        val ctx = SeekBar(this).apply {
            max = ChatApi.SLIDER_MAX
            progress = ChatApi.sliderFromCtx(p?.ctx ?: ChatApi.CTX_MIN)
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        val showDialogCtx = { ctxLabel.text = "Context size: ${ChatApi.ctxLabel(ChatApi.ctxFromSlider(ctx.progress))} tokens" }
        ctx.setOnSeekBarChangeListener(seekListener(showDialogCtx))
        showDialogCtx()
        box.addView(name); box.addView(url); box.addView(ctxLabel); box.addView(ctx)
        AlertDialog.Builder(this)
            .setTitle(if (p == null) "New model" else "Edit model")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val np = ModelProfile(
                    name.text.toString().trim().ifEmpty { "Model" },
                    url.text.toString().trim(),
                    ChatApi.ctxFromSlider(ctx.progress),
                )
                if (!np.url.startsWith("https://") || !Scripts.isValidModelFile(np.file)) {
                    Toast.makeText(this, "The URL must be https and end in a .gguf file name", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val sel = if (p == null) { profiles.add(np); profiles.size - 1 } else { profiles[index] = np; index }
                Prefs.saveProfiles(this, profiles)
                bindProfiles(sel)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteProfile(index: Int) {
        if (index !in profiles.indices) return
        profiles.removeAt(index)
        Prefs.saveProfiles(this, profiles)
        bindProfiles(0)
    }

    /** Worker: a QR code with this device's permanent ID and address. Closes itself so it can't burn in. */
    private fun showQr() {
        saveConfig()
        val cfg = Prefs.config(this)
        val ip = Net.localIp()
        if (ip == null) {
            Toast.makeText(this, "Connect to Wi-Fi first", Toast.LENGTH_LONG).show()
            return
        }
        val text = Pairing.qr(Paired(Prefs.deviceId(this), cfg.name, ip, cfg.rpcPort))
        val size = dp(260)
        val image = ImageView(this).apply {
            setImageBitmap(BarcodeEncoder().encodeBitmap(text, BarcodeFormat.QR_CODE, size, size))
            setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Scan this on the host")
            .setMessage("${cfg.name} · $ip")
            .setView(image)
            .setPositiveButton("Done", null)
            .show()
        image.postDelayed({ if (dialog.isShowing) dialog.dismiss() }, 60_000)
    }

    private fun scanQr() {
        IntentIntegrator(this)
            .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Point at the QR code on the worker")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .initiateScan()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result == null) {
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val text = result.contents ?: return
        val worker = Pairing.parse(text)
        if (worker == null) {
            Toast.makeText(this, "That isn't a ClusterSaver worker code", Toast.LENGTH_LONG).show()
        } else {
            Cluster.addPaired(worker)
        }
        refresh()
    }

    private fun askBattery() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun refresh() {
        val st = Cluster.state
        stateTv.text = st.label
        urlTv.text = if (st == Cluster.State.SERVING) "Model running · talk to it in the Chat tab (or any browser on your Wi-Fi: ${Cluster.serverUrl()})" else ""
        tabChat.text = if (st == Cluster.State.SERVING) "Chat ●" else "Chat"
        val shizukuOk = ShizukuShell.granted()
        val batteryOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        checksTv.text = listOf(
            (if (shizukuOk) "✓" else "✗") + " Shizuku " + when {
                shizukuOk -> "ready"
                ShizukuShell.running() -> "running, needs permission"
                else -> "not running"
            },
            (if (Llama.ready) "✓" else "✗") + " llama.cpp ${Scripts.LLAMA_BUILD} " + if (Llama.ready) "installed" else "not installed yet",
            (if (batteryOk) "✓" else "✗") + " battery unrestricted",
            "Frozen apps: ${Prefs.frozen(this).size}",
            if (ChargeCheck.warning.isNotEmpty()) "✗ ${ChargeCheck.warning}" else "✓ ChargeHold left running",
            if (st == Cluster.State.WORKER_RUNNING && Cluster.heldMb > 0) "Holding ${Cluster.heldMb} MB for the host" else "Holding nothing for a host",
            "Wi-Fi IP: ${Net.localIp() ?: "none"}",
            "Device ID: ${Prefs.deviceId(this)}",
            "Memory speed: " + (if (Bench.lastGbps > 0) String.format(java.util.Locale.US, "%.1f GB/s", Bench.lastGbps) else "measured on Start") +
                ", ${Bench.fastCores()} fast cores",
        ).joinToString("\n")
        shizukuBtn.visibility = if (shizukuOk) View.GONE else View.VISIBLE
        batteryBtn.visibility = if (batteryOk) View.GONE else View.VISIBLE
        startBtn.isEnabled = !Cluster.busy
        stopBtn.isEnabled = Cluster.state != Cluster.State.IDLE
        peersTv.text = Cluster.peersSummary()
        killTv.text = KillAll.status()
        splitTv.text = Cluster.splitText.ifEmpty { "Shown here once a model is loading" }
        compareTv.text = Cluster.compareText()
        Cluster.takeBetterHostNotice()?.let { notice ->
            android.app.AlertDialog.Builder(this)
                .setTitle("A better host is available")
                .setMessage(notice)
                .setPositiveButton("OK", null)
                .show()
        }
        logTv.text = Cluster.logText()
        renderDevices()
        showCtx()
        chat.clusterChanged()
    }

    /** The shared device list: Host / Worker ticks in front of every name. Rebuilt only when something changed. */
    private fun renderDevices() {
        val now = System.currentTimeMillis()
        val plan = Devices.plan
        val list = Roster.ordered(Devices.known, plan)
        val sig = list.joinToString(";") {
            "${it.id},${it.name},${it.ip},${Roster.online(it, now)},${it.state},${(it.speed * 10).toInt()},${it.freeMb / 256},${(now - it.seenMs) / 60_000}"
        } + "|" + Roster.encodePlan(plan)
        if (sig == devicesSig) return
        devicesSig = sig
        devicesBox.removeAllViews()
        if (list.isEmpty()) devicesBox.addView(label("No devices yet: open ClusterSaver once on each device (same Wi-Fi)."))
        val me = Prefs.deviceId(this)
        list.forEach { devicesBox.addView(deviceRow(it, plan, me, now)) }
        planTv.text = if (plan.hostId.isEmpty()) {
            "Tick Host on one device to start a cluster"
        } else {
            "Host: ${Devices.nameOf(plan.hostId)} · Workers: " + plan.workerIds.map { Devices.nameOf(it) }.sorted().joinToString().ifEmpty { "none" }
        }
        goBtn.isEnabled = plan.hostId.isNotEmpty()
    }

    private fun deviceRow(k: Known, plan: Plan, me: String, now: Long): View {
        val online = Roster.online(k, now)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val host = CheckBox(this).apply {
            text = "Host"
            isChecked = plan.isHost(k.id)
            setOnCheckedChangeListener { _, on -> Devices.setHost(k.id, on) }
        }
        val worker = CheckBox(this).apply {
            text = "Worker"
            isChecked = plan.isWorker(k.id)
            setOnCheckedChangeListener { _, on -> Devices.setWorker(k.id, on) }
        }
        val speed = if (k.speed > 0) String.format(java.util.Locale.US, "%.1f GB/s", k.speed) else "speed not measured"
        val memory = when {
            k.freeMb > 0 -> String.format(java.util.Locale.US, " · %.1f of %.0f GB free", k.freeMb / 1024.0, k.totalMb / 1024.0)
            k.totalMb > 0 -> String.format(java.util.Locale.US, " · %.0f GB", k.totalMb / 1024.0)
            else -> ""
        }
        val info = TextView(this).apply {
            text = (if (online) "● " else "○ ") + k.name + (if (k.id == me) " (this device)" else "") +
                "\n${k.ip} · $speed$memory\n" + stateText(k, online, now)
            setTextColor(if (online) 0xFFFFFFFF.toInt() else 0xFF9E9E9E.toInt())
            setPadding(dp(8), 0, 0, 0)
        }
        row.addView(host)
        row.addView(worker)
        row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (k.id != me) {
            val forget = View.OnLongClickListener { confirmForget(k); true }
            row.setOnLongClickListener(forget)
            info.setOnLongClickListener(forget)
        }
        return row
    }

    private fun stateText(k: Known, online: Boolean, now: Long): String {
        if (!online) {
            val m = (now - k.seenMs) / 60_000
            return "offline · seen " + when {
                m < 1 -> "just now"
                m < 60 -> "$m min ago"
                m < 1440 -> "${m / 60} h ago"
                else -> "${m / 1440} days ago"
            }
        }
        val base = k.state.removeSuffix("+K")
        val label = runCatching { Cluster.State.valueOf(base).label }.getOrDefault("online")
        return label + if (k.state.endsWith("+K")) " · Kill all on" else ""
    }

    private fun confirmForget(k: Known) {
        AlertDialog.Builder(this)
            .setTitle("Forget ${k.name}?")
            .setMessage("It is taken off the list on every device. It comes back by itself if ClusterSaver is still running on it.")
            .setPositiveButton("Forget") { _, _ -> Devices.forget(k.id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCtx() {
        val ctx = ChatApi.ctxFromSlider(ctxSeek.progress)
        val running = Cluster.runningCtx()
        val differs = running != null && running != ctx
        ctxTv.text = "Context size: ${ChatApi.ctxLabel(ctx)} tokens" +
            if (differs) "  (running now with ${ChatApi.ctxLabel(running ?: 0)})" else ""
        ctxApplyBtn.visibility = if (differs) View.VISIBLE else View.GONE
    }

    private fun saveCtx() {
        val i = profileSp.selectedItemPosition
        val p = profiles.getOrNull(i) ?: return
        val ctx = ChatApi.ctxFromSlider(ctxSeek.progress)
        if (p.ctx != ctx) {
            profiles[i] = p.copy(ctx = ctx)
            Prefs.saveProfiles(this, profiles)
        }
        showCtx()
    }
}
