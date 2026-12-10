package com.qcenaman.clustersaver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.qcenaman.clustersaver.core.Announcement
import com.qcenaman.clustersaver.core.HostPick
import com.qcenaman.clustersaver.core.Pairing
import com.qcenaman.clustersaver.core.Roster
import com.qcenaman.clustersaver.core.StayPolicy
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

object Discovery {
    fun send(a: Announcement) {
        val data = a.encode().toByteArray()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                Net.broadcastTargets().forEach { addr ->
                    runCatching { s.send(DatagramPacket(data, data.size, addr, Net.DISCOVERY_PORT)) }
                }
            }
        }
    }

    /** Any short text to every device on the Wi-Fi. */
    fun sendText(text: String) {
        val data = text.toByteArray()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                Net.broadcastTargets().forEach { addr ->
                    runCatching { s.send(DatagramPacket(data, data.size, addr, Net.DISCOVERY_PORT)) }
                }
            }
        }
    }

    /** Straight to one device, for routers that drop broadcasts. */
    fun sendTo(text: String, to: InetAddress) {
        val data = text.toByteArray()
        runCatching { DatagramSocket().use { it.send(DatagramPacket(data, data.size, to, Net.DISCOVERY_PORT)) } }
    }

    fun sendLeaving(ctx: Context) {
        val cfg = Prefs.config(ctx)
        val ip = Net.localIp() ?: return
        val a = Announcement(cfg.name, ip, cfg.rpcPort, 0, cfg.sharePct, false, true, Prefs.deviceId(ctx), Bench.lastGbps)
        repeat(3) {
            send(a)
            Thread.sleep(300)
        }
    }
}

/**
 * Runs only while you use ClusterSaver: from when you open it until you tap Quit or swipe it away from Recents
 * (it then closes as soon as nothing is running). While it runs it keeps this device in every device's list and
 * listens for Start cluster; while the cluster or Kill all runs it also keeps the Wi-Fi radio at full speed and
 * runs the watchdogs. It never starts by itself at boot or after an update.
 */
class ClusterService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var multicast: WifiManager.MulticastLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var wifiLowLatency: WifiManager.WifiLock? = null
    private var sched: ScheduledExecutorService? = null
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var alive = true
    /** The app's screen is open or still in Recents: stay. Otherwise close once nothing runs (see [StayPolicy]). */
    @Volatile private var heldByScreen = false
    @Volatile private var quitting = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Cluster.init(this)
        Devices.init(this)
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cluster", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, build())
        }
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClusterSaver:run").apply { acquire() }
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        multicast = wm.createMulticastLock("ClusterSaver").apply { setReferenceCounted(false); acquire() }
        // Keep Wi-Fi out of power save while the cluster runs: a sleeping radio adds latency to every token.
        @Suppress("DEPRECATION")
        wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ClusterSaver").apply { setReferenceCounted(false) }
        if (Build.VERSION.SDK_INT >= 29) {
            wifiLowLatency = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ClusterSaver:lowLatency").apply {
                setReferenceCounted(false)
            }
        }
        syncRadio()
        sched = Executors.newScheduledThreadPool(3).also { s ->
            s.scheduleWithFixedDelay({ runCatching { announceAndProbe() } }, 1, 3, TimeUnit.SECONDS)
            s.scheduleWithFixedDelay({ runCatching { Devices.tick(); syncRadio() } }, 0, 3, TimeUnit.SECONDS)
            s.scheduleWithFixedDelay({ runCatching { Cluster.tick() } }, 5, 5, TimeUnit.SECONDS)
            s.scheduleWithFixedDelay({ runCatching { KillAll.round(this) } }, 10, 10, TimeUnit.SECONDS)
            s.scheduleWithFixedDelay({
                runCatching { if (KillAll.active || Cluster.busy) A11yGuard.check(this) }
            }, 15, 10, TimeUnit.SECONDS)
            // Not held open by the screen and nothing left to do: close, so it only runs while it's used.
            s.scheduleWithFixedDelay({
                runCatching {
                    if (StayPolicy.shouldClose(heldByScreen, Cluster.busy, KillAll.active, Cluster.comparing, Cluster.cleaning)) {
                        Cluster.log("Nothing running and the app isn't open: closing")
                        quit()
                    }
                }
            }, 20, 5, TimeUnit.SECONDS)
        }
        Thread(::listen, "discovery").apply { isDaemon = true; start() }
        // Phones that freeze apps with the screen off (Red Magic) would stop this service from hearing anyone.
        val app = applicationContext
        Thread { Freezer.keepRunning(app) }.apply { isDaemon = true; start() }
        Thread(::keepRadioAwake, "radio-awake").apply { isDaemon = true; start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent?.action == ACTION_QUIT -> quit()
            intent?.getBooleanExtra(EXTRA_SCREEN, false) == true -> heldByScreen = true
            // intent == null: Android brought it back after its process was killed. Cluster.init puts back any
            // apps the run left frozen; then it closes by itself, as nothing holds it open.
        }
        // Sticky only so a killed run still gets its apps put back; it doesn't keep ClusterSaver around.
        return START_STICKY
    }

    /** Swiped away from Recents: close as soon as nothing runs (right away when idle). */
    override fun onTaskRemoved(rootIntent: Intent?) {
        heldByScreen = false
        super.onTaskRemoved(rootIntent)
    }

    /** Quit: stop the run and Kill all, put every app back, leave the device list, then stop the service. */
    fun quit() {
        if (quitting) return
        quitting = true
        heldByScreen = false
        update(this)
        Thread {
            runCatching { Cluster.shutdown() }.onFailure { Cluster.log("Quit: ${it.message}") }
            mainHandler.post {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
        }.apply { name = "quit"; start() }
    }

    /** Full-speed Wi-Fi only while something runs. */
    private fun syncRadio() {
        val on = Cluster.busy || KillAll.active
        listOfNotNull(wifi, wifiLowLatency).forEach { l ->
            runCatching { if (on && !l.isHeld) l.acquire() else if (!on && l.isHeld) l.release() }
        }
    }

    /** Worker: broadcast what we have. Host: ask paired and known workers directly as well. */
    private fun announceAndProbe() {
        Cluster.ownAnnouncement()?.let { Discovery.send(it) }
        Cluster.probeTargets().forEach { (ip, inUse) ->
            Discovery.sendTo("${Pairing.PROBE}|${if (inUse) 1 else 0}", InetAddress.getByName(ip))
        }
    }

    private fun listen() {
        try {
            val s = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(Net.DISCOVERY_PORT))
            }
            socket = s
            val buf = ByteArray(8192)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val text = String(p.data, 0, p.length)
                val lan = p.address.isSiteLocalAddress
                if (text.startsWith(Roster.PRESENCE + "|")) {
                    if (lan) Roster.decodePresence(text, System.currentTimeMillis())?.let { (k, v) -> Devices.onPresence(k, v, p.address) }
                } else if (text.startsWith(Roster.LIST + "|")) {
                    if (lan) Devices.onList(Roster.decodeList(text))
                } else if (text.startsWith(Roster.PLAN + "|")) {
                    if (lan) Roster.decodePlan(text)?.let { Devices.onPlan(it) }
                } else if (text.startsWith(Roster.GO + "|")) {
                    if (lan) Roster.decodeGo(text)?.let { Devices.onGo(it) }
                } else if (text.startsWith(Roster.STOP + "|")) {
                    if (lan) Roster.decodeStop(text)?.let { Devices.onStop(it) }
                } else if (text.startsWith(Roster.MODELS + "|")) {
                    if (lan) Roster.decodeModels(text)?.let { (v, list) -> Devices.onModels(v, list) }
                } else if (text.startsWith(Roster.FORGET + "|")) {
                    if (lan) Roster.decodeForget(text)?.let { (id, stamp) -> Devices.onForget(id, stamp) }
                } else if (text.startsWith(HostPick.REQUEST)) {
                    if (p.address.isSiteLocalAddress) Cluster.onBenchRequest(p.address)
                } else if (text.startsWith(HostPick.PREFIX)) {
                    HostPick.decode(text)?.let { Cluster.onBenchCard(it) }
                } else if (text.startsWith(Pairing.PROBE)) {
                    if (p.address.isSiteLocalAddress) Cluster.onProbe(p.address, text.trim().endsWith("|1"))
                } else {
                    Announcement.decode(text)?.let { Cluster.onAnnouncement(it) }
                }
            }
        } catch (e: Exception) {
            // Also when the port could not be opened at all (socket still null): that must not stay silent.
            if (socket?.isClosed != true) Cluster.log("Discovery stopped: ${e.message}")
        }
    }

    /**
     * While a host holds part of the model here, send it one tiny datagram (discard port) every 20 ms.
     * A radio that is transmitting stays out of power save, with the screen off too. About 50 bytes a second.
     */
    private fun keepRadioAwake() {
        val byte = ByteArray(1)
        runCatching {
            DatagramSocket().use { s ->
                while (alive) {
                    val to = Cluster.keepAwakeTarget()
                    if (to == null) {
                        Thread.sleep(500)
                    } else {
                        runCatching { s.send(DatagramPacket(byte, 1, to, 9)) }
                        Thread.sleep(20)
                    }
                }
            }
        }
    }

    private fun build(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val quitIntent = PendingIntent.getService(
            this, 1, Intent(this, ClusterService::class.java).setAction(ACTION_QUIT), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("ClusterSaver")
            .setContentText(
                (if (quitting) "Closing · putting apps back" else if (Cluster.state == Cluster.State.IDLE) "Idle · ready for Start cluster" else Cluster.state.label) +
                    (if (KillAll.active) " · Kill all on" else "") +
                    (if (ChargeCheck.warning.isNotEmpty()) " · ChargeHold was stopped: open it" else ""),
            )
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Quit", quitIntent).build())
            .build()
    }

    override fun onDestroy() {
        instance = null
        alive = false
        sched?.shutdownNow()
        socket?.close()
        runCatching { wake?.release() }
        runCatching { multicast?.release() }
        runCatching { wifi?.release() }
        runCatching { wifiLowLatency?.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "cluster"
        private const val NOTIF_ID = 7
        private const val ACTION_QUIT = "com.qcenaman.clustersaver.QUIT"
        private const val EXTRA_SCREEN = "screen"
        @Volatile private var instance: ClusterService? = null

        val running: Boolean get() = instance != null

        /** [fromScreen]: opened from the app's screen, which then holds it open until Quit or a swipe from Recents. */
        fun start(ctx: Context, fromScreen: Boolean = false) {
            val s = instance
            if (s != null && !s.quitting) {
                if (fromScreen) s.heldByScreen = true
                update(ctx)
                return
            }
            ctx.startForegroundService(Intent(ctx, ClusterService::class.java).putExtra(EXTRA_SCREEN, fromScreen))
        }

        /** Quit from anywhere (button, notification, remote command). With the service already closed it only puts apps back. */
        fun quit(ctx: Context) {
            val s = instance
            if (s != null) s.quit() else Thread { runCatching { Cluster.shutdown() } }.start()
        }

        fun update(ctx: Context) {
            val s = instance ?: return
            ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, s.build())
        }
    }
}
