package dev.brocode.terminal

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.speech.tts.TextToSpeech
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.termux.terminal.PtyBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class BroCodeLinuxService : Service() {
    companion object {
        private const val TAG = "BroCodeService"
        private const val CHANNEL_ID = "brocode_linux_compute"
        private const val USER_NOTIF_CHANNEL_ID = "brocode_user_notif"
        private const val NOTIF_ID = 14321
        const val BRIDGE_PORT = 14321
        const val ACTION_TOGGLE_WAKELOCK = "dev.brocode.terminal.ACTION_TOGGLE_WAKELOCK"
        const val ACTION_REFRESH_NOTIFICATION = "dev.brocode.terminal.ACTION_REFRESH_NOTIFICATION"
        const val ACTION_EXIT = "dev.brocode.terminal.ACTION_EXIT"

        fun refreshNotification(context: Context) {
            try {
                context.startService(
                    Intent(context, BroCodeLinuxService::class.java).setAction(ACTION_REFRESH_NOTIFICATION)
                )
            } catch (_: Exception) {}
        }

        fun requestExit(context: Context) {
            try {
                context.stopService(Intent(context, BroCodeLinuxService::class.java))
            } catch (_: Exception) {}
            try {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID)
            } catch (_: Exception) {}
        }

        fun getLanIpv4(): String {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                for (iface in ifaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (!ip.startsWith("169.254.")) return ip
                        }
                    }
                }
                "127.0.0.1"
            } catch (_: Exception) {
                "127.0.0.1"
            }
        }

        fun openAllFilesAccessSettings(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = try {
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                } catch (_: Exception) {
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val userNotifSeq = AtomicInteger(20_000)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var serverSocket: ServerSocket? = null
    private var ttsEngine: TextToSpeech? = null
    private val workerPool = ThreadPoolExecutor(
        4,
        48,
        60L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(64)
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile
    private var running = false

    @Volatile
    private var exiting = false

    @Volatile
    private var torchEnabled = false

    override fun onCreate() {
        super.onCreate()
        BroAudioBridge.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_EXIT -> {
                exiting = true
                running = false
                releaseLocks()
                try { serverSocket?.close() } catch (_: Exception) {}
                try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
                try {
                    (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID)
                } catch (_: Exception) {}
                stopSelf()
                TerminalHub.shutdownAllAndExit(this, stopServiceToo = false)
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_WAKELOCK -> {
                if (exiting) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (isWakeLockHeld()) {
                    releaseLocks()
                } else {
                    acquireLocks()
                }
                promoteToForeground()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_NOTIFICATION -> {
                if (exiting || !running) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                promoteToForeground()
                return START_NOT_STICKY
            }
            BroWirelessAdbManager.ACTION_PAIR_REPLY -> {
                val results = RemoteInput.getResultsFromIntent(intent)
                val code = results?.getCharSequence(BroWirelessAdbManager.KEY_PAIR_CODE_INPUT)?.toString().orEmpty()
                val portExtra = intent.getIntExtra(BroWirelessAdbManager.EXTRA_PAIR_PORT, 0)
                val port = if (portExtra in 1025..65535) portExtra else null
                BroWirelessAdbManager.pairWithCode(this, port, code, autoRestartFixedPort = true)
                return START_NOT_STICKY
            }
            BroWirelessAdbManager.ACTION_PAIR_CANCEL -> {
                BroWirelessAdbManager.cancelPairingFlow(this)
                BroWirelessAdbManager.stopDiscovery(keepIfPairing = false)
                return START_NOT_STICKY
            }
        }

        exiting = false
        promoteToForeground()
        TerminalHub.startBootstrapIfNeeded(this)
        startBridgeServer()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        BroSshManager.stopImmediate()
        BroWirelessAdbManager.stopDiscovery(keepIfPairing = false)
        try {
            ttsEngine?.stop()
            ttsEngine?.shutdown()
        } catch (_: Exception) {}
        ttsEngine = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        releaseLocks()
        workerPool.shutdownNow()
        super.onDestroy()
    }

    private fun isWakeLockHeld(): Boolean = wakeLock?.isHeld == true

    private fun promoteToForeground() {
        if (exiting) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "BroCU Session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps BroCU 24.04 terminal active in background"
            }
            nm.createNotificationChannel(channel)

            val launchIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val toggleLockIntent = PendingIntent.getService(
                this,
                101,
                Intent(this, BroCodeLinuxService::class.java).setAction(ACTION_TOGGLE_WAKELOCK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val exitIntent = PendingIntent.getService(
                this,
                102,
                Intent(this, BroCodeLinuxService::class.java).setAction(ACTION_EXIT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val held = isWakeLockHeld()
            val tabCount = TerminalHub.tabs.value.size.coerceAtLeast(1)
            val sessionLabel = if (tabCount == 1) "1 session" else "$tabCount sessions"
            val notifText = if (held) "$sessionLabel (wake lock held)" else sessionLabel
            val lockActionTitle = if (held) "Release wakelock" else "Acquire wakelock"

            val lockAction = Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_lock_idle_lock),
                lockActionTitle,
                toggleLockIntent
            ).build()
            val exitAction = Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Exit",
                exitIntent
            ).build()

            val notif = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_brocode)
                .setColor(0xFFFF7A18.toInt())
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentTitle("BroCU")
                .setContentText(notifText)
                .addAction(lockAction)
                .addAction(exitAction)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var fgTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (BroAudioBridge.hasMicPermission(this)) {
                    fgTypes = fgTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (BroSensorBridge.hasCameraPermission(this)) {
                    fgTypes = fgTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                if (BroSensorBridge.hasLocationPermission(this)) {
                    fgTypes = fgTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                try {
                    startForeground(NOTIF_ID, notif, fgTypes)
                } catch (se: SecurityException) {
                    Log.w(TAG, "Extended FGS type restricted (${se.message}); falling back to SPECIAL_USE")
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Foreground promotion skipped/restricted: ${e.message}")
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock?.isHeld != true) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BroCode::LinuxWakeLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock?.isHeld != true) {
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(lockMode, "BroCode::LinuxWifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Lock acquisition warning: ${e.message}")
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {}
    }

    @Synchronized
    private fun startBridgeServer() {
        if (running) return
        running = true
        workerPool.execute {
            try {
                val srv = ServerSocket()
                srv.reuseAddress = true
                // Bind strictly to loopback (accessible locally from PRoot and from PC via `adb forward`)
                srv.bind(InetSocketAddress("127.0.0.1", BRIDGE_PORT))
                serverSocket = srv
                Log.i(TAG, "BroCU bridge listening on 127.0.0.1:$BRIDGE_PORT")

                while (running && !srv.isClosed) {
                    val client = srv.accept()
                    try {
                        workerPool.execute {
                            try {
                                handleClient(client)
                            } catch (t: Throwable) {
                                // Never allow a dropped client / Broken pipe to crash the Android app process
                                Log.w(TAG, "Client connection closed: ${t.message}")
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        try {
                            sendJson(client.getOutputStream(), 503, JSONObject().put("ok", false).put("error", "Bridge busy"))
                        } catch (_: Exception) {}
                        try { client.close() } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                if (running) {
                    Log.e(TAG, "Bridge server stopped: ${e.message}")
                }
            }
        }
    }

    private fun waitForContainerReady(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (TerminalHub.isReady.value) return true
            if (TerminalHub.errorText.value != null) return false
            Thread.sleep(250)
        }
        return TerminalHub.isReady.value
    }

    private fun isAllowedLoopbackHost(hostHeader: String): Boolean {
        if (hostHeader.isBlank()) return true
        val h = hostHeader.trim().lowercase(Locale.US)
        return h == "127.0.0.1" ||
            h.startsWith("127.0.0.1:") ||
            h == "localhost" ||
            h.startsWith("localhost:") ||
            h == "[::1]" ||
            h.startsWith("[::1]:")
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            // Tight header read timeout to prevent Slowloris worker exhaustion
            sock.soTimeout = 10_000
            val input = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var prev3 = -1
            var prev2 = -1
            var prev1 = -1
            var cur: Int
            var headerTooLarge = false
            while (input.read().also { cur = it } != -1) {
                headerBytes.write(cur)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && cur == '\n'.code) {
                    break
                }
                prev3 = prev2
                prev2 = prev1
                prev1 = cur
                if (headerBytes.size() > 32_768) {
                    headerTooLarge = true
                    break
                }
            }
            if (headerTooLarge) {
                sendJson(out, 431, JSONObject().put("ok", false).put("error", "Request header fields too large"))
                return
            }

            val rawHeaders = headerBytes.toString("UTF-8")
            if (rawHeaders.isBlank()) return
            val lines = rawHeaders.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(" ") ?: return
            if (requestLine.size < 2) return

            val method = requestLine[0].uppercase(Locale.US)
            val rawTarget = requestLine[1]
            val path = rawTarget.substringBefore("?")

            var contentLength = -1L
            var hostHeader = ""
            var originHeader: String? = null
            var secFetchHeader: String? = null
            var contentTypeHeader = ""
            var clientHeader: String? = null
            var transferEncoding = ""
            for (line in lines.drop(1)) {
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim().lowercase(Locale.US)
                    val value = line.substring(idx + 1).trim()
                    when (key) {
                        "content-length" -> contentLength = value.toLongOrNull() ?: -1L
                        "host" -> hostHeader = value
                        "origin" -> originHeader = value
                        "sec-fetch-site", "sec-fetch-mode" -> secFetchHeader = value
                        "content-type" -> contentTypeHeader = value.lowercase(Locale.US)
                        "x-brocode-client" -> clientHeader = value
                        "transfer-encoding" -> transferEncoding = value.lowercase(Locale.US)
                    }
                }
            }

            // Enforce loopback + anti-CSRF / anti-DNS-rebinding guard for all routes
            if (sock.inetAddress?.isLoopbackAddress != true) {
                sendJson(out, 403, JSONObject().put("ok", false).put("error", "Loopback only"))
                return
            }
            if (method == "OPTIONS" || originHeader != null || secFetchHeader != null || !isAllowedLoopbackHost(hostHeader)) {
                sendJson(out, 403, JSONObject().put("ok", false).put("error", "Cross-origin or non-loopback request rejected"))
                return
            }
            // Reject browser-simple POST content types unless explicitly sent by a native BroCode client
            if (method == "POST" && clientHeader.isNullOrBlank()) {
                val allowedNonSimple = contentTypeHeader.startsWith("application/json") ||
                    contentTypeHeader.startsWith("application/octet-stream") ||
                    contentTypeHeader.startsWith("audio/") ||
                    contentTypeHeader.isBlank()
                if (!allowedNonSimple) {
                    sendJson(out, 403, JSONObject().put("ok", false).put("error", "Unsupported Content-Type for local bridge"))
                    return
                }
            }

            sock.soTimeout = 650_000

            // Streaming audio & sensor endpoints bypass full-body buffering
            if (method == "GET" && path == "/api/audio/record") {
                handleApiAudioRecord(sock, rawTarget, out)
                return
            }
            if (method == "POST" && path == "/api/audio/play") {
                if (contentLength == 0L) {
                    sendJson(out, 400, JSONObject().put("ok", false).put("error", "Empty audio stream"))
                    return
                }
                handleApiAudioPlay(sock, rawTarget, input, contentLength, out)
                return
            }
            if (method == "GET" && path == "/api/sensors/stream") {
                handleApiSensorsStream(sock, rawTarget, input, out)
                return
            }

            if (transferEncoding.contains("chunked")) {
                sendJson(out, 501, JSONObject().put("ok", false).put("error", "Chunked transfer encoding not supported on this endpoint"))
                return
            }
            val maxBodyBytes = 8L * 1024L * 1024L
            if (contentLength > maxBodyBytes) {
                sendJson(out, 413, JSONObject().put("ok", false).put("error", "Request body exceeds 8 MB limit"))
                return
            }

            val clampedLen = if (contentLength > 0) contentLength.toInt() else 0
            val bodyBuf = ByteArray(clampedLen)
            var readTotal = 0
            while (readTotal < bodyBuf.size) {
                val n = input.read(bodyBuf, readTotal, bodyBuf.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val bodyStr = String(bodyBuf, 0, readTotal, Charsets.UTF_8)

            try {
                when {
                    method == "GET" && path == "/health" -> handleHealth(out)
                    method == "GET" && path == "/shell" -> handleInteractivePtyShell(sock, rawTarget, input, out)
                    method == "GET" && path == "/tabs" -> handleTabsList(out)
                    method == "POST" && path == "/api/tabs/register" -> handleApiTabsRegister(bodyStr, out)
                    method == "POST" && path == "/api/tabs/resize" -> handleApiTabsResize(bodyStr, out)
                    method == "POST" && path == "/exec" -> handleExec(bodyStr, out)
                    method == "POST" && path == "/terminal-input" -> handleTerminalInput(bodyStr, out)
                    method == "POST" && path == "/terminal-open-tab" -> handleTerminalOpenTab(bodyStr, out)
                    method == "GET" && path == "/terminal-screen" -> handleTerminalScreen(out)
                    method == "GET" && path == "/logs" -> handleLogs(out)

                    // BroCU Android OS bridge endpoints
                    method == "POST" && path == "/api/setup-storage" -> handleApiSetupStorage(out)
                    method == "POST" && path == "/api/unlink-storage" -> handleApiUnlinkStorage(out)
                    method == "POST" && path == "/api/open" -> handleApiOpen(bodyStr, out)
                    method == "GET" && path == "/api/clipboard" -> handleApiClipboardGet(out)
                    method == "POST" && path == "/api/clipboard" -> handleApiClipboardSet(bodyStr, out)
                    method == "POST" && path == "/api/toast" -> handleApiToast(bodyStr, out)
                    method == "POST" && path == "/api/notification" -> handleApiNotification(bodyStr, out)
                    method == "POST" && path == "/api/vibrate" -> handleApiVibrate(bodyStr, out)
                    method == "GET" && path == "/api/battery" -> handleApiBattery(out)
                    method == "GET" && path == "/api/wifi" -> handleApiWifi(out)
                    method == "POST" && path == "/api/share" -> handleApiShare(bodyStr, out)
                    method == "GET" && path == "/api/wakelock" -> sendJson(out, 200, JSONObject().put("ok", true).put("wakeLockHeld", isWakeLockHeld()))
                    method == "POST" && path == "/api/wakelock" -> handleApiWakeLock(bodyStr, out)
                    method == "POST" && path == "/api/torch" -> handleApiTorch(bodyStr, out)
                    method == "GET" && path == "/api/volume" -> handleApiVolumeGet(out)
                    method == "POST" && path == "/api/volume" -> handleApiVolumeSet(bodyStr, out)
                    method == "POST" && path == "/api/tts" -> handleApiTts(bodyStr, out)
                    method == "GET" && path == "/api/audio/devices" -> handleApiAudioDevices(out)
                    method == "POST" && path == "/api/audio/select" -> handleApiAudioSelect(bodyStr, out)
                    method == "POST" && path == "/api/audio/test" -> handleApiAudioTest(bodyStr, out)
                    method == "POST" && path == "/api/audio/request-permission" -> handleApiAudioRequestPermission(out)
                    method == "GET" && path == "/api/ssh/status" -> handleApiSshStatus(out)
                    method == "POST" && path == "/api/ssh/toggle" -> handleApiSshToggle(bodyStr, out)
                    method == "POST" && path == "/api/ssh/regenerate-password" -> handleApiSshRegeneratePassword(out)
                    method == "POST" && path == "/api/ssh/add-key" -> handleApiSshAddKey(bodyStr, out)
                    method == "GET" && path == "/api/ssh/mirror-enabled" -> handleApiSshMirrorEnabled(out)
                    method == "POST" && path == "/api/ssh/mirror-toggle" -> handleApiSshMirrorToggle(bodyStr, out)
                    method == "POST" && path == "/api/ssh/session-open" -> handleApiSshSessionOpen(bodyStr, out)
                    method == "GET" && path == "/api/wadb/status" -> handleApiWadbStatus(out)
                    method == "POST" && path == "/api/wadb/discover" -> handleApiWadbDiscover(bodyStr, out)
                    method == "POST" && path == "/api/wadb/tcpip" -> handleApiWadbTcpip(bodyStr, out)
                    method == "GET" && path == "/api/update/check" -> handleApiUpdateCheck(out)
                    // Option 3 Prototype: Zero-Root Hybrid Native Compute (CPU NEON + Raw FS + Vulkan 1.3 GPU)
                    method == "GET" && path == "/api/compute/info" -> handleApiComputeInfo(out)
                    method == "POST" && path == "/api/compute/gpu/matmul" -> handleApiComputeGpuMatmul(bodyStr, out)
                    method == "POST" && path == "/api/compute/gpu/fma" -> handleApiComputeGpuFma(bodyStr, out)
                    method == "POST" && path == "/api/compute/cpu/matmul" -> handleApiComputeCpuMatmul(bodyStr, out)
                    method == "POST" && path == "/api/compute/fsbench" -> handleApiComputeFsBench(bodyStr, out)
                    method == "POST" && path == "/api/compute/exec" -> handleApiComputeNativeExec(bodyStr, out)
                    // Dynamic Hardware Sensors, Camera2 & Location Bridge
                    method == "GET" && path == "/api/hardware" -> sendJson(out, 200, BroSensorBridge.hardwareSummary(this))
                    method == "GET" && path == "/api/sensors/list" -> sendJson(out, 200, BroSensorBridge.listSensors(this))
                    method == "GET" && path == "/api/sensors/read" -> handleApiSensorsRead(rawTarget, out)
                    method == "POST" && path == "/api/sensors/request-permission" -> handleApiSensorRequestPermission(bodyStr, out)
                    method == "GET" && path == "/api/camera/info" -> sendJson(out, 200, BroSensorBridge.listCameras(this))
                    method == "POST" && path == "/api/camera/photo" -> handleApiCameraPhoto(bodyStr, out)
                    method == "POST" && path == "/api/camera/request-permission" -> handleApiSensorRequestPermission("{\"permission\":\"camera\"}", out)
                    method == "GET" && path == "/api/location" -> handleApiLocation(rawTarget, out)
                    method == "POST" && path == "/api/location/request-permission" -> handleApiSensorRequestPermission("{\"permission\":\"location\"}", out)
                    else -> sendJson(out, 404, JSONObject().put("ok", false).put("error", "Not found: $method $path"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Bridge request failed ($method $path)", e)
                try {
                    sendJson(
                        out,
                        500,
                        JSONObject().put("ok", false).put("error", e.message ?: e.toString())
                    )
                } catch (_: Exception) {}
            }
        }
    }

    private fun handleHealth(out: OutputStream) {
        val mgr = TerminalHub.getManager(this)
        TerminalHub.refreshAgyStatus()

        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val stat = StatFs(filesDir.absolutePath)
        val freeDiskGb = (stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0))

        val json = JSONObject()
            .put("ok", true)
            .put("ready", TerminalHub.isReady.value)
            .put("status", TerminalHub.statusText.value)
            .put("error", TerminalHub.errorText.value ?: JSONObject.NULL)
            .put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("androidRelease", Build.VERSION.RELEASE)
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("cpus", Runtime.getRuntime().availableProcessors())
            .put("totalMemMb", memInfo.totalMem / (1024 * 1024))
            .put("availMemMb", memInfo.availMem / (1024 * 1024))
            .put("freeDiskGb", String.format(Locale.US, "%.1f", freeDiskGb).toDouble())
            .put("storageGranted", mgr.hasAllFilesStorageAccess())
            .put("storageLinked", mgr.isStorageLinked())
            .put("lanIp", getLanIpv4())
            .put("bridgePort", BRIDGE_PORT)
            .put("rootfsPath", mgr.rootfsDir.absolutePath)
            .put("prootBinary", mgr.activeProotBin)
            .put("agyInstalled", TerminalHub.agyInstalled.value)
            .put("wakeLockHeld", isWakeLockHeld())
            .put("openTabs", TerminalHub.tabs.value.size)
            .put("micPermissionGranted", BroAudioBridge.hasMicPermission(this))
            .put("audioInputsCount", BroAudioBridge.inputs.value.size)
            .put("audioOutputsCount", BroAudioBridge.outputs.value.size)
        sendJson(out, 200, json)
    }

    private fun handleExec(bodyStr: String, out: OutputStream) {
        var cmd = bodyStr.trim()
        var cwd = UbuntuContainerManager.DEFAULT_HOME
        var timeoutSec = 600L
        var keepBackground = false
        var user = UbuntuContainerManager.DEFAULT_USER

        if (cmd.startsWith("{")) {
            val req = JSONObject(cmd)
            cmd = req.optString("cmd", "")
            cwd = req.optString("cwd", UbuntuContainerManager.DEFAULT_HOME).ifBlank { UbuntuContainerManager.DEFAULT_HOME }
            timeoutSec = req.optLong("timeoutSec", 600L).coerceIn(1L, 3600L)
            keepBackground = req.optBoolean("keepBackground", false)
            user = req.optString("user", UbuntuContainerManager.DEFAULT_USER).ifBlank { UbuntuContainerManager.DEFAULT_USER }
        }

        if (cmd.isBlank()) {
            sendJson(out, 400, JSONObject().put("ok", false).put("error", "Missing 'cmd'"))
            return
        }

        if (!waitForContainerReady(60_000L)) {
            sendJson(
                out,
                503,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Container not ready: ${TerminalHub.errorText.value ?: TerminalHub.statusText.value}")
            )
            return
        }

        val mgr = TerminalHub.getManager(this)
        if (keepBackground) {
            val fut = workerPool.submit(Callable {
                mgr.execCommand(
                    command = cmd,
                    cwd = cwd,
                    timeoutSec = timeoutSec,
                    keepBackground = true,
                    user = user
                )
            })
            try {
                val quickRes = fut.get(2500L, TimeUnit.MILLISECONDS)
                val resp = JSONObject()
                    .put("ok", quickRes.exitCode == 0)
                    .put("exitCode", quickRes.exitCode)
                    .put("stdout", quickRes.stdout)
                    .put("stderr", quickRes.stderr)
                    .put("durationMs", quickRes.durationMs)
                    .put("backgroundStarted", quickRes.exitCode == 0)
                sendJson(out, 200, resp)
            } catch (_: TimeoutException) {
                val resp = JSONObject()
                    .put("ok", true)
                    .put("exitCode", 0)
                    .put("stdout", "Background daemon running")
                    .put("stderr", "")
                    .put("durationMs", 2500)
                    .put("backgroundStarted", true)
                sendJson(out, 200, resp)
            }
            return
        }

        val result = mgr.execCommand(
            command = cmd,
            cwd = cwd,
            timeoutSec = timeoutSec,
            keepBackground = false,
            user = user
        )
        val combinedPreview = (result.stdout + if (result.stderr.isNotBlank()) "\n" + result.stderr else "").trim()
        TerminalHub.recordRemoteJob(cmd, result.exitCode, result.durationMs, combinedPreview)

        val resp = JSONObject()
            .put("ok", result.exitCode == 0)
            .put("exitCode", result.exitCode)
            .put("stdout", result.stdout)
            .put("stderr", result.stderr)
            .put("durationMs", result.durationMs)
            .put("agyInstalled", TerminalHub.agyInstalled.value)
        sendJson(out, 200, resp)
    }

    private fun handleInteractivePtyShell(
        sock: Socket,
        rawTarget: String,
        sockIn: InputStream,
        sockOut: OutputStream,
    ) {
        if (!waitForContainerReady(60_000L)) {
            sendJson(sockOut, 503, JSONObject().put("ok", false).put("error", "Container not ready"))
            return
        }
        val query = rawTarget.substringAfter("?", "")
        var cols = 120
        var rows = 36
        var mirrorTab = false
        var attachTarget = ""
        for (pair in query.split("&")) {
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2) {
                when (kv[0]) {
                    "cols" -> cols = (kv[1].toIntOrNull() ?: 120).coerceIn(20, 500)
                    "rows" -> rows = (kv[1].toIntOrNull() ?: 36).coerceIn(5, 200)
                    "tab", "mirror" -> mirrorTab = kv[1] == "1" || kv[1].equals("true", ignoreCase = true)
                    "attach" -> attachTarget = try {
                        java.net.URLDecoder.decode(kv[1], "UTF-8").trim()
                    } catch (_: Exception) {
                        kv[1].trim()
                    }
                }
            }
        }

        if (attachTarget.isNotEmpty()) {
            val endpoint = TerminalHub.findAttachableTab(attachTarget)
            if (endpoint == null) {
                val available = TerminalHub.tabs.value.joinToString(", ") {
                    "${it.label} (id=${it.id}, attachable=${it.attachPort != null})"
                }.ifEmpty { "none" }
                sendJson(
                    sockOut,
                    404,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Tab '$attachTarget' not found or not attachable. Open tabs: $available")
                )
                return
            }
            handleAttachToTabBroker(sock, sockIn, sockOut, endpoint, rows, cols)
            return
        }

        if (mirrorTab) {
            val endpoint = TerminalHub.openBroTabAndAwaitBroker(cols = cols, rows = rows, timeoutMs = 10_000L)
            if (endpoint == null) {
                sendJson(
                    sockOut,
                    503,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Failed to start persistent BTab broker (ensure python3 is installed in Ubuntu)")
                )
                return
            }
            handleAttachToTabBroker(sock, sockIn, sockOut, endpoint, rows, cols)
            return
        }

        val mgr = TerminalHub.getManager(this)
        val pidOut = IntArray(1)
        val env = arrayOf(
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "HOME=${UbuntuContainerManager.DEFAULT_HOME}",
            "LANG=C.UTF-8",
            "DEBIAN_FRONTEND=dialog",
            "PATH=${mgr.supportDir.absolutePath}:/system/bin"
        )
        val args = arrayOf(
            "sh",
            mgr.launchScript.absolutePath,
            "/bin/su",
            "-w",
            "TERM,COLORTERM,LANG,TZ,BROCODE_ANDROID_REL,DEBIAN_FRONTEND",
            "-",
            UbuntuContainerManager.DEFAULT_USER
        )
        val ptmFd = PtyBridge.createPtyProcess(
            mgr.busyboxBin,
            mgr.filesDir.absolutePath,
            args,
            env,
            pidOut,
            rows,
            cols
        )
        val childPid = pidOut[0]
        if (ptmFd < 0 || childPid <= 0) {
            sendJson(sockOut, 500, JSONObject().put("ok", false).put("error", "Failed to allocate PTY process"))
            return
        }
        sock.soTimeout = 0
        sock.tcpNoDelay = true
        sockOut.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
        sockOut.flush()

        val pfd = ParcelFileDescriptor.adoptFd(ptmFd)
        val pfdClosed = AtomicBoolean(false)
        fun closePfdOnce() {
            if (pfdClosed.compareAndSet(false, true)) {
                try { pfd.close() } catch (_: Exception) {}
            }
        }
        try {
            val ptyIn = FileInputStream(pfd.fileDescriptor)
            val ptyOut = FileOutputStream(pfd.fileDescriptor)

            val toPty = Thread {
                try {
                    val buf = ByteArray(4096)
                    var n: Int
                    while (sockIn.read(buf).also { n = it } != -1) {
                        ptyOut.write(buf, 0, n)
                        ptyOut.flush()
                    }
                } catch (_: Exception) {
                } finally {
                    // Client disconnected: terminate child PTY cleanly so PRoot processes don't linger
                    try { android.os.Process.sendSignal(childPid, 15) } catch (_: Exception) {}
                    closePfdOnce()
                }
            }
            val fromPty = Thread {
                try {
                    val buf = ByteArray(4096)
                    var n: Int
                    while (ptyIn.read(buf).also { n = it } != -1) {
                        sockOut.write(buf, 0, n)
                        sockOut.flush()
                    }
                } catch (_: Exception) {
                } finally {
                    try { sock.close() } catch (_: Exception) {}
                }
            }
            toPty.start()
            fromPty.start()
            PtyBridge.waitForPid(childPid)
            closePfdOnce()
            try { sock.close() } catch (_: Exception) {}
            toPty.join(1000)
            fromPty.join(1000)
        } finally {
            try { android.os.Process.sendSignal(childPid, 9) } catch (_: Exception) {}
            closePfdOnce()
        }
    }

    private fun readAsciiLine(input: InputStream, maxLen: Int = 64): String? {
        val sb = StringBuilder()
        while (sb.length < maxLen) {
            val b = input.read()
            if (b == -1) return null
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun handleAttachToTabBroker(
        sock: Socket,
        sockIn: InputStream,
        sockOut: OutputStream,
        endpoint: TabAttachEndpoint,
        rows: Int,
        cols: Int,
    ) {
        val brokerSock = Socket()
        try {
            brokerSock.connect(InetSocketAddress("127.0.0.1", endpoint.port), 3000)
            brokerSock.tcpNoDelay = true
            brokerSock.soTimeout = 5000
            val bIn = brokerSock.getInputStream()
            val bOut = brokerSock.getOutputStream()
            bOut.write("AUTH ${endpoint.token} $rows $cols\n".toByteArray(Charsets.US_ASCII))
            bOut.flush()
            val ack = readAsciiLine(bIn)
            if (ack != "OK") {
                try { brokerSock.close() } catch (_: Exception) {}
                sendJson(
                    sockOut,
                    503,
                    JSONObject().put("ok", false).put("error", "Tab broker handshake failed for ${endpoint.label}")
                )
                return
            }
            brokerSock.soTimeout = 0
            sock.soTimeout = 0
            sock.tcpNoDelay = true

            mainHandler.post {
                TerminalHub.selectTab(endpoint.tabId)
            }

            val headers = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "X-BroCode-Tab-Id: ${endpoint.tabId}\r\n" +
                "X-BroCode-Tab-Label: ${endpoint.label}\r\n" +
                "Connection: close\r\n\r\n"
            sockOut.write(headers.toByteArray(Charsets.US_ASCII))
            sockOut.flush()

            TerminalHub.markTabRemoteAttached(endpoint.tabId)
            try {
                val toBroker = Thread {
                    try {
                        val buf = ByteArray(4096)
                        var n: Int
                        while (sockIn.read(buf).also { n = it } != -1) {
                            bOut.write(buf, 0, n)
                            bOut.flush()
                        }
                    } catch (_: Exception) {
                    } finally {
                        // Detach cleanly without killing the Android tab or its running shell
                        try { brokerSock.close() } catch (_: Exception) {}
                    }
                }
                val fromBroker = Thread {
                    try {
                        val buf = ByteArray(4096)
                        var n: Int
                        while (bIn.read(buf).also { n = it } != -1) {
                            sockOut.write(buf, 0, n)
                            sockOut.flush()
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { sock.close() } catch (_: Exception) {}
                    }
                }
                toBroker.start()
                fromBroker.start()
                fromBroker.join()
                try { brokerSock.close() } catch (_: Exception) {}
                toBroker.join(1000)
            } finally {
                TerminalHub.markTabRemoteDetached(endpoint.tabId)
            }
        } catch (e: Exception) {
            try {
                sendJson(
                    sockOut,
                    503,
                    JSONObject().put("ok", false).put("error", "Could not attach to ${endpoint.label}: ${e.message}")
                )
            } catch (_: Exception) {}
        } finally {
            try { brokerSock.close() } catch (_: Exception) {}
        }
    }

    private fun handleTabsList(out: OutputStream) {
        val activeId = TerminalHub.activeTabId.value
        val arr = JSONArray()
        for (tab in TerminalHub.tabs.value) {
            arr.put(
                JSONObject()
                    .put("id", tab.id)
                    .put("label", tab.label)
                    .put("active", tab.id == activeId)
                    .put("attachable", !tab.isSshMirror && tab.attachPort != null && tab.attachToken != null)
                    .put("attached", TerminalHub.isTabRemoteAttached(tab.id))
                    .put("isSshMirror", tab.isSshMirror)
            )
        }
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", true)
                .put("activeTabId", activeId)
                .put("count", arr.length())
                .put("tabs", arr)
        )
    }

    private fun handleApiTabsRegister(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val tabId = req.optInt("tabId", 0)
        val port = req.optInt("port", 0)
        val token = req.optString("token", "")
        if (tabId <= 0 || port !in 1024..65535 || token.length < 16) {
            sendJson(out, 400, JSONObject().put("ok", false).put("error", "Invalid tab registration"))
            return
        }
        val ok = TerminalHub.registerTabBroker(tabId, port, token)
        sendJson(out, if (ok) 200 else 404, JSONObject().put("ok", ok))
    }

    private fun handleApiTabsResize(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val target = req.optString("tab", "").ifBlank { req.optInt("tabId", 0).takeIf { it > 0 }?.toString() ?: "" }
        val rows = req.optInt("rows", 0).coerceIn(5, 200)
        val cols = req.optInt("cols", 0).coerceIn(20, 500)
        val endpoint = TerminalHub.findAttachableTab(target)
        if (endpoint == null) {
            sendJson(out, 404, JSONObject().put("ok", false).put("error", "Tab not found or not attachable"))
            return
        }
        val resized = try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", endpoint.port), 1500)
                s.soTimeout = 1500
                s.getOutputStream().write("RESIZE ${endpoint.token} $rows $cols\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
                readAsciiLine(s.getInputStream()) == "OK"
            }
        } catch (_: Exception) {
            false
        }
        sendJson(out, 200, JSONObject().put("ok", resized).put("label", endpoint.label))
    }

    private fun handleTerminalOpenTab(bodyStr: String, out: OutputStream) {
        val cmd = if (bodyStr.trimStart().startsWith("{")) {
            JSONObject(bodyStr).optString("cmd", "")
        } else {
            bodyStr.trim()
        }
        if (cmd.isBlank()) {
            sendJson(out, 400, JSONObject().put("ok", false).put("error", "Missing 'cmd'"))
            return
        }
        if (!waitForContainerReady(60_000L)) {
            sendJson(out, 503, JSONObject().put("ok", false).put("error", "Container not ready"))
            return
        }
        TerminalHub.openTabAndRun(cmd)
        mainHandler.post {
            try {
                val launch = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                startActivity(launch)
            } catch (_: Exception) {}
        }
        sendJson(out, 200, JSONObject().put("ok", true).put("command", cmd))
    }

    private fun handleTerminalInput(bodyStr: String, out: OutputStream) {
        val text = if (bodyStr.trimStart().startsWith("{")) {
            JSONObject(bodyStr).optString("text", "")
        } else {
            bodyStr
        }
        if (!waitForContainerReady(60_000L)) {
            sendJson(out, 503, JSONObject().put("ok", false).put("error", "Container not ready"))
            return
        }
        TerminalHub.sendToActiveSession(text)
        sendJson(out, 200, JSONObject().put("ok", true).put("sentBytes", text.toByteArray().size))
    }

    private fun handleTerminalScreen(out: OutputStream) {
        val transcript = TerminalHub.getActiveTranscript()
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", true)
                .put("transcript", transcript)
                .put("activeTabId", TerminalHub.activeTabId.value)
        )
    }

    private fun handleLogs(out: OutputStream) {
        val arr = JSONArray()
        for (job in TerminalHub.remoteJobs.value) {
            arr.put(
                JSONObject()
                    .put("timestamp", job.timestamp)
                    .put("command", job.command)
                    .put("exitCode", job.exitCode)
                    .put("durationMs", job.durationMs)
                    .put("preview", job.preview)
            )
        }
        sendJson(out, 200, JSONObject().put("ok", true).put("jobs", arr))
    }

    // --- BroCU Android OS Bridge Implementations ---

    private fun handleApiSetupStorage(out: OutputStream) {
        val mgr = TerminalHub.getManager(this)
        val granted = mgr.hasAllFilesStorageAccess()
        if (granted) {
            TerminalHub.setStorageLinked(this, true)
        } else {
            mainHandler.post {
                openAllFilesAccessSettings(this)
            }
        }
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", true)
                .put("granted", granted)
                .put("linked", mgr.isStorageLinked())
        )
    }

    private fun handleApiUnlinkStorage(out: OutputStream) {
        TerminalHub.setStorageLinked(this, false)
        sendJson(out, 200, JSONObject().put("ok", true).put("linked", false))
    }

    private fun handleApiOpen(bodyStr: String, out: OutputStream) {
        val target = bodyStr.trim()
        if (target.isEmpty()) {
            sendJson(out, 400, JSONObject().put("ok", false).put("error", "Empty target"))
            return
        }
        val scheme = Uri.parse(target).scheme?.lowercase(Locale.US)
        if (scheme == null || scheme !in setOf("http", "https", "mailto", "tel", "geo")) {
            sendJson(out, 400, JSONObject().put("ok", false).put("error", "Unsupported URI scheme: ${scheme ?: "none"}"))
            return
        }
        mainHandler.post {
            try {
                TerminalHub.openUrlInBrowser(this, target)
            } catch (e: Exception) {
                Toast.makeText(this, "Cannot open: $target (${e.message})", Toast.LENGTH_SHORT).show()
            }
        }
        sendJson(out, 200, JSONObject().put("ok", true))
    }

    private fun handleApiClipboardGet(out: OutputStream) {
        val clipRef = AtomicReference("")
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipRef.set(cb?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty())
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        sendPlainText(out, 200, clipRef.get())
    }

    private fun handleApiClipboardSet(bodyStr: String, out: OutputStream) {
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cb?.setPrimaryClip(ClipData.newPlainText("BroCU", bodyStr))
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        sendJson(out, 200, JSONObject().put("ok", true))
    }

    private fun handleApiToast(bodyStr: String, out: OutputStream) {
        val msg = bodyStr.trim()
        if (msg.isNotEmpty()) {
            mainHandler.post {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
        sendJson(out, 200, JSONObject().put("ok", true))
    }

    private fun handleApiNotification(bodyStr: String, out: OutputStream) {
        val parts = bodyStr.split("|||", limit = 2)
        val title = parts.getOrNull(0)?.ifBlank { "BroCU" } ?: "BroCU"
        val content = parts.getOrNull(1).orEmpty()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            USER_NOTIF_CHANNEL_ID,
            "BroCU Notifications",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(channel)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            1,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = Notification.Builder(this, USER_NOTIF_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_brocode)
            .setColor(0xFFFF7A18.toInt())
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(userNotifSeq.incrementAndGet(), notif)
        sendJson(out, 200, JSONObject().put("ok", true))
    }

    private fun handleApiVibrate(bodyStr: String, out: OutputStream) {
        val durMs = bodyStr.trim().toLongOrNull()?.coerceIn(10L, 5000L) ?: 250L
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(durMs, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
        sendJson(out, 200, JSONObject().put("ok", true).put("durationMs", durMs))
    }

    private fun handleApiBattery(out: OutputStream) {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val sticky = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempTenths = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val pluggedInt = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val statusInt = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1

        val plugged = when (pluggedInt) {
            BatteryManager.BATTERY_PLUGGED_AC -> "PLUGGED_AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "PLUGGED_USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "PLUGGED_WIRELESS"
            else -> "UNPLUGGED"
        }
        val status = when (statusInt) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "CHARGING"
            BatteryManager.BATTERY_STATUS_FULL -> "FULL"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "NOT_CHARGING"
            else -> "DISCHARGING"
        }
        val json = JSONObject()
            .put("percentage", pct)
            .put("status", status)
            .put("plugged", plugged)
            .put("temperature", tempTenths / 10.0)
        sendJson(out, 200, json)
    }

    private fun handleApiWifi(out: OutputStream) {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val info = wm?.connectionInfo
        val json = JSONObject()
            .put("ip", getLanIpv4())
            .put("link_speed_mbps", info?.linkSpeed ?: -1)
            .put("rssi", info?.rssi ?: -1)
            .put("wifi_enabled", wm?.isWifiEnabled == true)
        sendJson(out, 200, json)
    }

    private fun handleApiShare(bodyStr: String, out: OutputStream) {
        val text = bodyStr
        mainHandler.post {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(shareIntent, "Share from BroCU").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(chooser)
        }
        sendJson(out, 200, JSONObject().put("ok", true))
    }

    private fun handleApiWakeLock(bodyStr: String, out: OutputStream) {
        val trimmed = bodyStr.trim()
        when {
            trimmed == "status" -> { /* query only */ }
            trimmed == "release" -> releaseLocks()
            trimmed.startsWith("{") -> {
                val req = try { JSONObject(trimmed) } catch (_: Exception) { JSONObject() }
                if (req.has("acquire")) {
                    if (req.optBoolean("acquire", true)) acquireLocks() else releaseLocks()
                } else {
                    acquireLocks()
                }
            }
            else -> acquireLocks()
        }
        promoteToForeground()
        sendJson(out, 200, JSONObject().put("ok", true).put("wakeLockHeld", isWakeLockHeld()))
    }

    private fun handleApiTorch(bodyStr: String, out: OutputStream) {
        val raw = bodyStr.trim().lowercase()
        val enable: Boolean? = when (raw) {
            "on", "1", "true", "enable" -> true
            "off", "0", "false", "disable" -> false
            "toggle" -> !torchEnabled
            "status", "get", "" -> null
            else -> {
                sendJson(out, 400, JSONObject().put("ok", false).put("error", "Usage: bro-torch <on|off|toggle|status>"))
                return
            }
        }
        if (enable == null) {
            sendJson(out, 200, JSONObject().put("ok", true).put("torch", if (torchEnabled) "on" else "off"))
            return
        }
        val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cm == null) {
            sendJson(out, 500, JSONObject().put("ok", false).put("error", "CameraManager unavailable"))
            return
        }
        var targetId: String? = null
        for (id in cm.cameraIdList) {
            val chars = cm.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (hasFlash) {
                targetId = id
                if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    break
                }
            }
        }
        if (targetId == null) {
            sendJson(out, 200, JSONObject().put("ok", false).put("error", "This device has no hardware torch/flash LED"))
            return
        }
        return try {
            cm.setTorchMode(targetId, enable)
            torchEnabled = enable
            val state = if (enable) "on" else "off"
            sendJson(out, 200, JSONObject().put("ok", true).put("torch", state).put("cameraId", targetId))
        } catch (e: Exception) {
            sendJson(out, 200, JSONObject().put("ok", false).put("error", e.message ?: "Torch failed"))
        }
    }

    private fun handleApiVolumeGet(out: OutputStream) {
        BroVolumeController.handleGet(this, out)
    }

    private fun handleApiVolumeSet(bodyStr: String, out: OutputStream) {
        BroVolumeController.handleSet(this, bodyStr, out)
    }

    private fun handleApiTts(bodyStr: String, out: OutputStream) {
        val text = bodyStr.trim()
        if (text.isNotEmpty()) {
            mainHandler.post {
                if (ttsEngine == null) {
                    var created: TextToSpeech? = null
                    created = TextToSpeech(applicationContext) { status ->
                        if (status == TextToSpeech.SUCCESS) {
                            created?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "brocu_tts")
                        }
                    }
                    ttsEngine = created
                } else {
                    ttsEngine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "brocu_tts")
                }
            }
        }
        sendJson(out, 200, JSONObject().put("ok", true))
    }

    private fun parseQueryParams(rawTarget: String): Map<String, String> =
        BroBridgeHttpUtil.parseQueryParams(rawTarget)

    private fun handleApiAudioDevices(out: OutputStream) {
        val json = BroAudioBridge.buildDevicesJson(this)
        sendJson(out, 200, json)
    }

    private fun handleApiAudioSelect(bodyStr: String, out: OutputStream) {
        val trimmed = bodyStr.trim()
        if (trimmed.startsWith("{")) {
            val req = JSONObject(trimmed)
            if (req.has("micId")) {
                val raw = req.opt("micId")
                val id = when (raw) {
                    JSONObject.NULL, null -> null
                    is Number -> raw.toInt().takeIf { it > 0 }
                    else -> raw.toString().toIntOrNull()?.takeIf { it > 0 }
                }
                BroAudioBridge.selectMic(this, id)
            }
            if (req.has("speakerId")) {
                val raw = req.opt("speakerId")
                val id = when (raw) {
                    JSONObject.NULL, null -> null
                    is Number -> raw.toInt().takeIf { it > 0 }
                    else -> raw.toString().toIntOrNull()?.takeIf { it > 0 }
                }
                BroAudioBridge.selectSpeaker(this, id)
            }
        }
        sendJson(out, 200, BroAudioBridge.buildDevicesJson(this))
    }

    private fun handleApiAudioTest(bodyStr: String, out: OutputStream) {
        val trimmed = bodyStr.trim()
        val speaker = if (trimmed.startsWith("{")) {
            JSONObject(trimmed).optString("speaker", "").ifBlank { null }
        } else {
            trimmed.ifBlank { null }
        }
        val used = BroAudioBridge.playTestChime(this, speaker)
        sendJson(out, 200, JSONObject().put("ok", true).put("speaker", used))
    }

    private fun handleApiAudioRequestPermission(out: OutputStream) {
        val already = BroAudioBridge.hasMicPermission(this)
        if (!already) {
            mainHandler.post { BroAudioBridge.onRequestMicPermission?.invoke() }
        }
        sendJson(out, 200, JSONObject().put("ok", true).put("micPermissionGranted", already))
    }

    private fun handleApiAudioRecord(sock: Socket, rawTarget: String, out: OutputStream) {
        sock.soTimeout = 0
        sock.tcpNoDelay = true
        val params = parseQueryParams(rawTarget)
        val rate = params["rate"]?.toIntOrNull() ?: 16000
        val channels = params["channels"]?.toIntOrNull() ?: 1
        val format = params["format"] ?: "s16le"
        val device = params["device"]
        BroAudioBridge.streamMicrophone(
            context = this,
            sampleRate = rate,
            channels = channels,
            format = format,
            requestedDevice = device,
            out = out,
            isActive = { running && !sock.isClosed }
        )
    }

    private fun handleApiAudioPlay(
        sock: Socket,
        rawTarget: String,
        input: InputStream,
        contentLength: Long,
        out: OutputStream,
    ) {
        sock.soTimeout = 0
        sock.tcpNoDelay = true
        val params = parseQueryParams(rawTarget)
        val rate = params["rate"]?.toIntOrNull() ?: 24000
        val channels = params["channels"]?.toIntOrNull() ?: 1
        val format = params["format"] ?: "s16le"
        val volume = params["volume"]?.toFloatOrNull() ?: 1.0f
        val device = params["device"]
        BroAudioBridge.streamSpeaker(
            context = this,
            sampleRate = rate,
            channels = channels,
            format = format,
            volume = volume,
            requestedDevice = device,
            input = input,
            contentLength = contentLength,
            out = out,
            isActive = { running && !sock.isClosed }
        )
    }

    private fun buildSshStatusJson(): JSONObject {
        val ip = BroSshManager.wifiIp.value ?: BroSshManager.detectLocalLanIp()
        val runningNow = BroSshManager.running.value
        val cmd = if (ip != null) "ssh -p ${BroSshManager.SSH_PORT} bro@$ip" else "ssh -p ${BroSshManager.SSH_PORT} bro@<device-wifi-ip>"
        return JSONObject()
            .put("ok", true)
            .put("running", runningNow)
            .put("busy", BroSshManager.busy.value)
            .put("wifiIp", ip ?: JSONObject.NULL)
            .put("port", BroSshManager.SSH_PORT)
            .put("user", "bro")
            .put("command", cmd)
            .put("password", BroSshManager.password.value)
            .put("mirrorToTabs", BroSshManager.mirrorToTabs.value)
            .put("authorizedKeyCount", BroSshManager.authorizedKeyCount.value)
            .put("statusMessage", BroSshManager.statusMessage.value)
            .put("error", BroSshManager.errorMessage.value ?: JSONObject.NULL)
    }

    private fun handleApiSshStatus(out: OutputStream) {
        BroSshManager.init(this)
        Thread.sleep(150L)
        sendJson(out, 200, buildSshStatusJson())
    }

    private fun handleApiSshToggle(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val target = if (req.has("enabled")) req.optBoolean("enabled", false) else !BroSshManager.running.value
        val latch = java.util.concurrent.CountDownLatch(1)
        var errMsg: String? = null
        BroSshManager.setEnabled(this, target) { _, err ->
            errMsg = err
            latch.countDown()
        }
        latch.await(180L, TimeUnit.SECONDS)
        val json = buildSshStatusJson()
        if (errMsg != null) {
            json.put("ok", false).put("error", errMsg)
        }
        sendJson(out, 200, json)
    }

    private fun handleApiSshRegeneratePassword(out: OutputStream) {
        val latch = java.util.concurrent.CountDownLatch(1)
        var errMsg: String? = null
        BroSshManager.regeneratePassword(this) { _, err ->
            errMsg = err
            latch.countDown()
        }
        latch.await(25L, TimeUnit.SECONDS)
        val json = buildSshStatusJson()
        if (errMsg != null) {
            json.put("ok", false).put("error", errMsg)
        }
        sendJson(out, 200, json)
    }

    private fun handleApiSshAddKey(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val key = req.optString("key", bodyStr).trim()
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var msg = ""
        BroSshManager.addAuthorizedKey(this, key) { success, detail ->
            ok = success
            msg = detail
            latch.countDown()
        }
        latch.await(25L, TimeUnit.SECONDS)
        sendJson(out, 200, buildSshStatusJson().put("ok", ok).put("message", msg))
    }

    private fun handleApiSshMirrorEnabled(out: OutputStream) {
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", true)
                .put("mirror", BroSshManager.mirrorToTabs.value)
        )
    }

    private fun handleApiSshMirrorToggle(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val next = if (req.has("enabled")) req.optBoolean("enabled", true) else !BroSshManager.mirrorToTabs.value
        BroSshManager.setMirrorToTabs(this, next)
        sendJson(out, 200, buildSshStatusJson())
    }

    private fun handleApiSshSessionOpen(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val port = req.optInt("port", 0)
        val token = req.optString("token", "")
        val peer = req.optString("peer", "PC")
        if (port !in 1024..65535 || token.length < 16) {
            sendJson(out, 400, JSONObject().put("ok", false).put("error", "Invalid mirror parameters"))
            return
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var label: String? = null
        TerminalHub.openSshMirrorTab(port, token, peer) { openedLabel ->
            label = openedLabel
            latch.countDown()
        }
        latch.await(5L, TimeUnit.SECONDS)
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", label != null)
                .put("label", label ?: JSONObject.NULL)
        )
    }

    private fun buildWadbStatusJson(): JSONObject {
        val ip = BroWirelessAdbManager.wifiIp.value ?: BroSshManager.detectLocalLanIp()
        val tp = BroWirelessAdbManager.targetPort.value
        val cmd = if (ip != null) "adb connect $ip:$tp" else "adb connect <device-wifi-ip>:$tp"
        return JSONObject()
            .put("ok", true)
            .put("wifiIp", ip ?: JSONObject.NULL)
            .put("targetPort", tp)
            .put("connectPort", BroWirelessAdbManager.connectPort.value ?: JSONObject.NULL)
            .put("pairingPort", BroWirelessAdbManager.pairingPort.value ?: JSONObject.NULL)
            .put("fixedPortOpen", BroWirelessAdbManager.fixedPortOpen.value)
            .put("discovering", BroWirelessAdbManager.discovering.value)
            .put("pairingMode", BroWirelessAdbManager.pairingMode.value)
            .put("adbInstalled", BroWirelessAdbManager.isAdbInstalled(this))
            .put("command", cmd)
            .put("statusMessage", BroWirelessAdbManager.statusMessage.value)
            .put("error", BroWirelessAdbManager.errorMessage.value ?: JSONObject.NULL)
    }

    private fun handleApiWadbStatus(out: OutputStream) {
        BroWirelessAdbManager.refreshStatus(this)
        Thread.sleep(150L)
        sendJson(out, 200, buildWadbStatusJson())
    }

    private fun handleApiWadbDiscover(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val enable = req.optBoolean("enabled", true)
        if (enable) {
            BroWirelessAdbManager.startDiscovery(this)
            Thread.sleep(1500L)
        } else {
            BroWirelessAdbManager.stopDiscovery(keepIfPairing = false)
        }
        sendJson(out, 200, buildWadbStatusJson())
    }

    private fun handleApiWadbTcpip(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val port = req.optInt("port", BroWirelessAdbManager.targetPort.value)
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var msg = ""
        BroWirelessAdbManager.restartOnFixedPort(this, port) { success, detail ->
            ok = success
            msg = detail
            latch.countDown()
        }
        latch.await(180L, TimeUnit.SECONDS)
        sendJson(out, 200, buildWadbStatusJson().put("ok", ok).put("message", msg))
    }

    private fun handleApiUpdateCheck(out: OutputStream) {
        val res = BroUpdateChecker.checkLatestRelease(this)
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", res.state != UpdateState.ERROR)
                .put("state", res.state.name)
                .put("message", res.message)
                .put("installedVersion", res.installedVersion)
                .put("latestTag", res.latestTag ?: JSONObject.NULL)
                .put("downloadUrl", res.downloadUrl ?: JSONObject.NULL)
                .put("releaseUrl", res.releaseUrl)
                .put("localSha256Short", res.localSha256Short ?: JSONObject.NULL)
                .put("remoteSha256Short", res.remoteSha256Short ?: JSONObject.NULL)
        )
    }

    private fun handleApiComputeInfo(out: OutputStream) {
        val gpu = BroNativeCompute.gpuInfo()
        val payload = JSONObject()
            .put("ok", true)
            .put("nativeEngineLoaded", BroNativeCompute.loaded)
            .put("nativeEngineError", BroNativeCompute.loadError ?: JSONObject.NULL)
            .put("cpus", Runtime.getRuntime().availableProcessors())
            .put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("androidRelease", Build.VERSION.RELEASE)
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("socModel", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE)
            .put("gpu", gpu)
        sendJson(out, 200, payload)
    }

    private fun handleApiComputeGpuMatmul(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val n = req.optInt("n", 1024)
        val iterations = req.optInt("iterations", 5)
        sendJson(out, 200, BroNativeCompute.gpuMatmul(n, iterations))
    }

    private fun handleApiComputeGpuFma(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val threads = req.optInt("threads", 262144)
        val iters = req.optInt("iters", 2000)
        sendJson(out, 200, BroNativeCompute.gpuFma(threads, iters))
    }

    private fun handleApiComputeCpuMatmul(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val n = req.optInt("n", 1024)
        val threads = req.optInt("threads", Runtime.getRuntime().availableProcessors())
        val iterations = req.optInt("iterations", 3)
        sendJson(out, 200, BroNativeCompute.cpuMatmul(n, threads, iterations))
    }

    private fun handleApiComputeFsBench(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val path = req.optString("path", "/usr/lib").ifBlank { "/usr/lib" }
        val hash = req.optBoolean("hash", false)
        val mgr = TerminalHub.getManager(this)
        sendJson(out, 200, BroNativeCompute.fsBench(mgr.rootfsDir, path, hash))
    }

    private fun handleApiComputeNativeExec(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val arr = req.optJSONArray("args")
        val args = mutableListOf<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                args.add(arr.optString(i, ""))
            }
        }
        val cwd = req.optString("cwd", UbuntuContainerManager.DEFAULT_HOME).ifBlank { UbuntuContainerManager.DEFAULT_HOME }
        val timeoutSec = req.optLong("timeoutSec", 120L)
        val mgr = TerminalHub.getManager(this)
        sendJson(out, 200, BroNativeCompute.nativeHostBusyboxExec(mgr.busyboxBin, mgr.rootfsDir, args, cwd, timeoutSec))
    }

    private fun handleApiSensorsRead(rawTarget: String, out: OutputStream) {
        val params = parseQueryParams(rawTarget)
        val type = params["type"]?.ifBlank { "all" } ?: "all"
        val samples = params["samples"]?.toIntOrNull() ?: 1
        val delay = params["delay"]?.ifBlank { "ui" } ?: "ui"
        val timeout = params["timeout"]?.toLongOrNull() ?: 2000L
        sendJson(out, 200, BroSensorBridge.readSensors(this, type, samples, delay, timeout))
    }

    private fun handleApiSensorsStream(sock: Socket, rawTarget: String, input: InputStream, out: OutputStream) {
        sock.soTimeout = 0
        sock.tcpNoDelay = true
        val params = parseQueryParams(rawTarget)
        val type = params["type"]?.ifBlank { "accelerometer" } ?: "accelerometer"
        val delay = params["delay"]?.ifBlank { "ui" } ?: "ui"
        val samples = params["samples"]?.toIntOrNull() ?: 0
        val duration = params["duration"]?.toIntOrNull() ?: 30
        BroSensorBridge.streamSensor(this, type, delay, samples, duration, out, input)
    }

    private fun handleApiSensorRequestPermission(bodyStr: String, out: OutputStream) {
        val kind = try {
            val t = bodyStr.trim()
            if (t.startsWith("{")) JSONObject(t).optString("permission", "all") else t.ifBlank { "all" }
        } catch (_: Exception) {
            "all"
        }
        mainHandler.post { BroSensorBridge.onRequestPermission?.invoke(kind) }
        sendJson(
            out,
            200,
            JSONObject()
                .put("ok", true)
                .put("requested", kind)
                .put("cameraPermissionGranted", BroSensorBridge.hasCameraPermission(this))
                .put("locationPermissionGranted", BroSensorBridge.hasLocationPermission(this))
                .put("activityPermissionGranted", BroSensorBridge.hasActivityPermission(this))
        )
    }

    private fun handleApiCameraPhoto(bodyStr: String, out: OutputStream) {
        val req = try {
            if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        } catch (_: Exception) {
            JSONObject()
        }
        val cameraId = req.optString("id", "").ifBlank { null }
        val facing = req.optString("facing", "").ifBlank { null }
        val width = req.optInt("width", 1280)
        val flash = req.optString("flash", "off")
        val quality = req.optInt("quality", 90)
        val outPath = req.optString("out", "").ifBlank { null }

        val res = BroSensorBridge.capturePhoto(this, cameraId, facing, width, flash, quality)
        if (!res.ok || res.jpegBytes == null) {
            sendJson(out, 200, JSONObject().put("ok", false).put("error", res.error ?: "Photo capture failed"))
            return
        }

        if (outPath != null) {
            val mgr = TerminalHub.getManager(this)
            val hostFile = BroNativeCompute.resolveUbuntuPathToHost(mgr.rootfsDir, outPath)
            if (hostFile == null) {
                sendJson(out, 400, JSONObject().put("ok", false).put("error", "Output path escapes Ubuntu rootfs"))
                return
            }
            hostFile.parentFile?.mkdirs()
            hostFile.writeBytes(res.jpegBytes)
            sendJson(
                out,
                200,
                JSONObject()
                    .put("ok", true)
                    .put("path", outPath)
                    .put("cameraId", res.cameraId)
                    .put("facing", res.facing)
                    .put("width", res.width)
                    .put("height", res.height)
                    .put("bytes", res.jpegBytes.size)
                    .put("captureMs", res.captureMs)
            )
            return
        }

        // Return raw JPEG binary directly
        try {
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: image/jpeg\r\n")
                append("Content-Length: ${res.jpegBytes.size}\r\n")
                append("X-Bro-Camera-Id: ${res.cameraId}\r\n")
                append("X-Bro-Camera-Facing: ${res.facing}\r\n")
                append("X-Bro-Camera-Width: ${res.width}\r\n")
                append("X-Bro-Camera-Height: ${res.height}\r\n")
                append("X-Bro-Capture-Ms: ${res.captureMs}\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }.toByteArray(Charsets.UTF_8)
            out.write(headers)
            out.write(res.jpegBytes)
            out.flush()
        } catch (_: Exception) {}
    }

    private fun handleApiLocation(rawTarget: String, out: OutputStream) {
        val params = parseQueryParams(rawTarget)
        val provider = params["provider"]?.ifBlank { "auto" } ?: "auto"
        val timeout = params["timeout"]?.toIntOrNull() ?: 8
        sendJson(out, 200, BroSensorBridge.getLocation(this, provider, timeout))
    }

    private fun sendPlainText(out: OutputStream, status: Int, text: String) =
        BroBridgeHttpUtil.sendPlainText(out, status, text)

    private fun sendJson(out: OutputStream, status: Int, payload: JSONObject) =
        BroBridgeHttpUtil.sendJson(out, status, payload)
}
