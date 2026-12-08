package dev.brocode.terminal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

object BroWirelessAdbManager {
    private const val TAG = "BroWirelessAdb"
    private const val PREFS_NAME = "brocu_prefs"
    private const val KEY_TARGET_PORT = "wadb_target_port"
    private const val KEY_PAIRED = "wadb_paired"
    private const val DEFAULT_TARGET_PORT = 5000
    private const val ADB_SERVER_PORT = 5037
    private const val DETECT_PORT_MIN = 5000
    private const val DETECT_PORT_MAX = 6000

    private const val SERVICE_PAIRING = "_adb-tls-pairing._tcp."
    private const val SERVICE_CONNECT = "_adb-tls-connect._tcp."

    private const val LEGACY_PAIR_CHANNEL_ID = "brocode_wireless_adb_pair"
    private const val PAIR_CHANNEL_ID = "brocode_wireless_adb_pair_v2"
    private const val PAIR_NOTIF_ID = 14325

    const val ACTION_PAIR_REPLY = "dev.brocode.terminal.ACTION_WADB_PAIR_REPLY"
    const val ACTION_PAIR_CANCEL = "dev.brocode.terminal.ACTION_WADB_PAIR_CANCEL"
    const val EXTRA_PAIR_PORT = "pair_port"
    const val KEY_PAIR_CODE_INPUT = "wadb_pair_code"

    private val executor = Executors.newSingleThreadExecutor()
    private val adbInstallExecutor = Executors.newSingleThreadExecutor()
    private val nsdExecutor = Executors.newCachedThreadPool()
    private val adbInstallLock = Any()
    @Volatile
    private var adbInstallRunning = false

    private val _targetPort = MutableStateFlow(DEFAULT_TARGET_PORT)
    val targetPort: StateFlow<Int> = _targetPort

    private val _pairingPort = MutableStateFlow<Int?>(null)
    val pairingPort: StateFlow<Int?> = _pairingPort

    private val _connectPort = MutableStateFlow<Int?>(null)
    val connectPort: StateFlow<Int?> = _connectPort

    private val _fixedPortOpen = MutableStateFlow(false)
    val fixedPortOpen: StateFlow<Boolean> = _fixedPortOpen

    private val _activeFixedPort = MutableStateFlow<Int?>(null)
    val activeFixedPort: StateFlow<Int?> = _activeFixedPort

    private val _paired = MutableStateFlow(false)
    val paired: StateFlow<Boolean> = _paired

    private val _discovering = MutableStateFlow(false)
    val discovering: StateFlow<Boolean> = _discovering

    private val _pairingMode = MutableStateFlow(false)
    val pairingMode: StateFlow<Boolean> = _pairingMode

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _wifiIp = MutableStateFlow<String?>(null)
    val wifiIp: StateFlow<String?> = _wifiIp

    private val _statusMessage = MutableStateFlow("Turn on Wireless debugging")
    val statusMessage: StateFlow<String> = _statusMessage

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    @Volatile
    private var appContext: Context? = null

    private var nsdManager: NsdManager? = null
    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null
    private val infoCallbacks = CopyOnWriteArrayList<Any>()
    private val resolveLock = Any()

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_TARGET_PORT, DEFAULT_TARGET_PORT)
        _targetPort.value = if (saved in 1025..65535) saved else DEFAULT_TARGET_PORT
        _paired.value = prefs.getBoolean(KEY_PAIRED, false)
        refreshStatus(ctx)
    }

    private fun setPaired(context: Context, value: Boolean) {
        _paired.value = value
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PAIRED, value)
            .apply()
    }

    private fun hasAdbKey(context: Context): Boolean {
        return try {
            val rootfs = TerminalHub.getManager(context).rootfsDir
            File(rootfs, "home/bro/.android/adbkey").exists()
        } catch (_: Throwable) {
            false
        }
    }

    fun setTargetPort(context: Context, port: Int) {
        if (port !in 1025..65535) return
        _targetPort.value = port
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_TARGET_PORT, port)
            .apply()
        refreshStatus(context)
    }

    private fun isPortOpen(port: Int, host: String = "127.0.0.1", timeoutMs: Int = 200): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun detectOpenFixedAdbPort(target: Int, prevActive: Int?, wifiIp: String?): Int? {
        // Probe loopback first (fast <1ms ECONNREFUSED, immune to Wi-Fi/VPN SYN drops)
        val probeHost = "127.0.0.1"
        val quickCandidates = buildList {
            add(target)
            if (prevActive != null && prevActive != target) add(prevActive)
            add(5000)
            for (p in 5555..5560) add(p)
        }.distinct().filter { it != ADB_SERVER_PORT }

        for (p in quickCandidates) {
            if (isPortOpen(p, host = probeHost, timeoutMs = 80)) return p
        }
        if (wifiIp != null && wifiIp != "127.0.0.1") {
            for (p in quickCandidates) {
                if (isPortOpen(p, host = wifiIp, timeoutMs = 80)) return p
            }
        }
        // Only sweep 5000..6000 when local pairing key exists, preventing random dev servers from false-matching
        if (!_paired.value) return null
        for (p in DETECT_PORT_MIN..DETECT_PORT_MAX) {
            if (p == ADB_SERVER_PORT || p in quickCandidates) continue
            if (isPortOpen(p, host = probeHost, timeoutMs = 15)) return p
        }
        return null
    }

    private fun getAllLocalIpv4s(): Set<String> {
        val ips = mutableSetOf("127.0.0.1")
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ips
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address) {
                        a.hostAddress?.let { ips.add(it) }
                    }
                }
            }
        } catch (_: Throwable) {}
        return ips
    }

    fun isAdbInstalled(context: Context): Boolean {
        return try {
            val rootfs = TerminalHub.getManager(context).rootfsDir
            File(rootfs, "usr/bin/adb").exists() ||
                File(rootfs, "usr/lib/android-sdk/platform-tools/adb").exists()
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshStatus(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        executor.execute {
            val ip = BroSshManager.detectLocalLanIp()
            val target = _targetPort.value
            val prevActive = _activeFixedPort.value
            val openPort = detectOpenFixedAdbPort(target, prevActive, ip)
            _wifiIp.value = ip
            _activeFixedPort.value = openPort
            _fixedPortOpen.value = openPort != null
            if (openPort != null && !_paired.value && hasAdbKey(ctx)) {
                setPaired(ctx, true)
            }
            if (!_busy.value) {
                updateIdleStatusMessage()
            }
        }
    }

    private fun updateIdleStatusMessage() {
        val ip = _wifiIp.value
        val tp = _activeFixedPort.value ?: _targetPort.value
        val cp = _connectPort.value
        val pp = _pairingPort.value
        _statusMessage.value = when {
            _pairingMode.value && pp != null -> "Pairing port :$pp detected"
            _pairingMode.value -> "Waiting for pairing code dialog…"
            _fixedPortOpen.value -> if (ip != null) "Active on $ip:$tp" else "Active on port $tp"
            cp != null -> "Wireless debugging ready (:$cp)"
            else -> "Turn on Wireless debugging"
        }
    }

    fun startDiscovery(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        refreshStatus(ctx)
        ensureAdbInstalledAsync(ctx)
        if (_discovering.value) return
        try {
            val mgr = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            _discovering.value = true

            val pListener = createDiscoveryListener(isPairing = true)
            val cListener = createDiscoveryListener(isPairing = false)
            pairingListener = pListener
            connectListener = cListener

            mgr.discoverServices(SERVICE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pListener)
            mgr.discoverServices(SERVICE_CONNECT, NsdManager.PROTOCOL_DNS_SD, cListener)
        } catch (t: Throwable) {
            Log.w(TAG, "NSD startDiscovery failed: ${t.message}")
            _discovering.value = false
        }
    }

    fun stopDiscovery(keepIfPairing: Boolean = true) {
        if (keepIfPairing && _pairingMode.value) return
        val mgr = nsdManager
        if (mgr != null) {
            pairingListener?.let {
                try {
                    mgr.stopServiceDiscovery(it)
                } catch (_: Throwable) {}
            }
            connectListener?.let {
                try {
                    mgr.stopServiceDiscovery(it)
                } catch (_: Throwable) {}
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                for (cb in infoCallbacks) {
                    try {
                        @Suppress("UNCHECKED_CAST")
                        mgr.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
                    } catch (_: Throwable) {}
                }
            }
        }
        infoCallbacks.clear()
        pairingListener = null
        connectListener = null
        _discovering.value = false
    }

    private fun createDiscoveryListener(isPairing: Boolean): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.d(TAG, "NSD discovery started: $regType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                Log.d(TAG, "NSD found: ${serviceInfo.serviceName} (${serviceInfo.serviceType})")
                resolveServiceInfo(serviceInfo, isPairing)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.d(TAG, "NSD lost: ${serviceInfo.serviceName}")
                if (isPairing) {
                    _pairingPort.value = null
                    if (_pairingMode.value && !_busy.value) {
                        appContext?.let { cancelPairingNotification(it) }
                    }
                } else {
                    _connectPort.value = null
                }
                if (!_busy.value) updateIdleStatusMessage()
            }

            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD start failed ($serviceType): $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
    }

    private fun resolveServiceInfo(serviceInfo: NsdServiceInfo, isPairing: Boolean) {
        val mgr = nsdManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceUpdated(info: NsdServiceInfo) {
                    val hosts = info.hostAddresses
                    val port = info.port
                    val localIps = getAllLocalIpv4s()
                    val isThisDevice = hosts.any { addr ->
                        val ipStr = (addr as? Inet4Address)?.hostAddress
                        ipStr != null && localIps.contains(ipStr)
                    }
                    if (isThisDevice && port in 1025..65535) {
                        onPortResolved(isPairing, port)
                    }
                }

                override fun onServiceLost() {
                    if (isPairing) {
                        _pairingPort.value = null
                        if (_pairingMode.value && !_busy.value) {
                            appContext?.let { cancelPairingNotification(it) }
                        }
                    } else {
                        _connectPort.value = null
                    }
                    if (!_busy.value) updateIdleStatusMessage()
                }

                override fun onServiceInfoCallbackUnregistered() {}
            }
            infoCallbacks.add(cb)
            try {
                mgr.registerServiceInfoCallback(serviceInfo, nsdExecutor, cb)
            } catch (t: Throwable) {
                Log.w(TAG, "registerServiceInfoCallback failed: ${t.message}")
            }
        } else {
            nsdExecutor.execute {
                synchronized(resolveLock) {
                    try {
                        @Suppress("DEPRECATION")
                        mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val hostIp = info.host?.hostAddress
                                val port = info.port
                                val localIps = getAllLocalIpv4s()
                                if (hostIp != null && localIps.contains(hostIp) && port in 1025..65535) {
                                    onPortResolved(isPairing, port)
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun onPortResolved(isPairing: Boolean, port: Int) {
        if (isPairing) {
            if (_pairingPort.value == port) return
            Log.i(TAG, "Resolved local pairing port: $port")
            _pairingPort.value = port
            if (_pairingMode.value) {
                appContext?.let { postPairingNotification(it, port) }
            }
        } else {
            if (_connectPort.value == port) return
            Log.i(TAG, "Resolved local connect port: $port")
            _connectPort.value = port
        }
        if (!_busy.value) updateIdleStatusMessage()
    }

    fun startPairingFlow(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        _pairingMode.value = true
        _errorMessage.value = null
        startDiscovery(ctx)
        _pairingPort.value?.let { postPairingNotification(ctx, it) }
        updateIdleStatusMessage()
        openDeveloperOptions(context)
    }

    fun cancelPairingFlow(context: Context) {
        val ctx = context.applicationContext
        _pairingMode.value = false
        cancelPairingNotification(ctx)
        if (!_busy.value) updateIdleStatusMessage()
    }

    fun openDeveloperOptions(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            try {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            } catch (_: Throwable) {}
        }
    }

    private fun ensurePairingChannel(nm: NotificationManager) {
        try {
            nm.deleteNotificationChannel(LEGACY_PAIR_CHANNEL_ID)
        } catch (_: Throwable) {}
        val channel = NotificationChannel(
            PAIR_CHANNEL_ID,
            "BroCU Wireless ADB Pairing",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Silent pairing prompt to enter Wireless Debugging 6-digit code"
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun postPairingNotification(context: Context, detectedPort: Int?, statusOverride: String? = null) {
        if (statusOverride == null && detectedPort == null) {
            cancelPairingNotification(context)
            return
        }
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensurePairingChannel(nm)

            val cancelIntent = PendingIntent.getService(
                context,
                301,
                Intent(context, BroCodeLinuxService::class.java).setAction(ACTION_PAIR_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val builder = Notification.Builder(context, PAIR_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_brocode)
                .setColor(0xFFFF7A18.toInt())
                .setOngoing(statusOverride == null)
                .setAutoCancel(statusOverride != null)
                .setOnlyAlertOnce(true)

            if (statusOverride != null) {
                builder
                    .setContentTitle("BroCU Wireless ADB")
                    .setContentText(statusOverride)
                    .setTimeoutAfter(4500L)
            } else if (detectedPort != null) {
                val remoteInput = RemoteInput.Builder(KEY_PAIR_CODE_INPUT)
                    .setLabel("Enter 6-digit pairing code")
                    .build()

                val replyIntent = Intent(context, BroCodeLinuxService::class.java).apply {
                    action = ACTION_PAIR_REPLY
                    putExtra(EXTRA_PAIR_PORT, detectedPort)
                }
                val replyPi = PendingIntent.getService(
                    context,
                    302,
                    replyIntent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val replyAction = Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_stat_brocode),
                    "Enter 6-digit code",
                    replyPi
                ).addRemoteInput(remoteInput).build()

                val cancelAction = Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                    "Cancel",
                    cancelIntent
                ).build()

                builder
                    .setContentTitle("Pairing port :$detectedPort ready")
                    .setContentText("Tap 'Enter 6-digit code' (stay on Settings screen)")
                    .addAction(replyAction)
                    .addAction(cancelAction)
            }

            nm.notify(PAIR_NOTIF_ID, builder.build())
        } catch (t: Throwable) {
            Log.w(TAG, "postPairingNotification failed: ${t.message}")
        }
    }

    private fun cancelPairingNotification(context: Context) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(PAIR_NOTIF_ID)
        } catch (_: Throwable) {}
    }

    fun ensureAdbInstalledAsync(context: Context) {
        val ctx = context.applicationContext
        if (!TerminalHub.isReady.value || isAdbInstalled(ctx) || adbInstallRunning) return
        adbInstallRunning = true
        adbInstallExecutor.execute {
            try {
                if (!isAdbInstalled(ctx)) {
                    val mgr = TerminalHub.getManager(ctx)
                    val err = ensureAdbInstalled(mgr, updateStatus = false)
                    if (err != null) {
                        Log.w(TAG, "Background adb pre-install deferred: $err")
                    } else {
                        Log.i(TAG, "Background adb platform-tools pre-install complete")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Background adb pre-install error: ${t.message}")
            } finally {
                adbInstallRunning = false
            }
        }
    }

    private fun ensureAdbInstalled(mgr: UbuntuContainerManager, updateStatus: Boolean = true): String? {
        synchronized(adbInstallLock) {
            val fastPresent = File(mgr.rootfsDir, "usr/bin/adb").exists() ||
                File(mgr.rootfsDir, "usr/lib/android-sdk/platform-tools/adb").exists()
            if (fastPresent) {
                val check = mgr.execCommand("command -v adb >/dev/null 2>&1", timeoutSec = 10L, user = "bro")
                if (check.exitCode == 0) return null
            }
            if (updateStatus) {
                _statusMessage.value = "Installing adb inside Ubuntu…"
            }
            val inst = mgr.execCommand(
                command = "apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends adb",
                timeoutSec = 240L,
                user = "root"
            )
            return if (inst.exitCode == 0) null else "Failed to install adb: ${(inst.stderr.ifBlank { inst.stdout }).trim().take(180)}"
        }
    }

    fun pairWithCode(
        context: Context,
        port: Int?,
        rawCode: String,
        autoRestartFixedPort: Boolean = true,
        onDone: ((Boolean, String) -> Unit)? = null,
    ) {
        val ctx = context.applicationContext
        val code = rawCode.filter { it.isDigit() }
        val usePort = port ?: _pairingPort.value
        if (usePort == null || usePort !in 1025..65535) {
            val msg = "No pairing port detected yet. Open 'Pair device with pairing code' first."
            _errorMessage.value = msg
            onDone?.invoke(false, msg)
            return
        }
        if (code.length != 6) {
            val msg = "Enter the 6-digit pairing code."
            _errorMessage.value = msg
            if (_pairingMode.value) postPairingNotification(ctx, usePort)
            onDone?.invoke(false, msg)
            return
        }

        executor.execute {
            if (_busy.value) {
                onDone?.invoke(false, "Wireless ADB operation already running")
                return@execute
            }
            _busy.value = true
            _errorMessage.value = null
            _statusMessage.value = "Pairing with 127.0.0.1:$usePort…"
            try {
                if (!TerminalHub.isReady.value) {
                    val err = "Ubuntu container is still starting"
                    _errorMessage.value = err
                    if (_pairingMode.value) postPairingNotification(ctx, null, err)
                    onDone?.invoke(false, err)
                    return@execute
                }
                val mgr = TerminalHub.getManager(ctx)
                val instErr = ensureAdbInstalled(mgr)
                if (instErr != null) {
                    _errorMessage.value = instErr
                    postPairingNotification(ctx, null, instErr)
                    onDone?.invoke(false, instErr)
                    return@execute
                }

                val res = mgr.execCommand(
                    command = "adb pair 127.0.0.1:$usePort $code",
                    timeoutSec = 25L,
                    user = "bro"
                )
                val out = (res.stdout + "\n" + res.stderr).trim()
                if (res.exitCode == 0 && out.contains("Successfully paired", ignoreCase = true)) {
                    _pairingMode.value = false
                    _pairingPort.value = null
                    _errorMessage.value = null
                    setPaired(ctx, true)
                    _statusMessage.value = "Paired with Wireless debugging!"
                    onDone?.invoke(true, "Successfully paired with Wireless debugging!")
                    if (autoRestartFixedPort) {
                        _busy.value = false
                        restartOnFixedPort(ctx, _targetPort.value) { _, msg ->
                            postPairingNotification(ctx, null, msg)
                        }
                        return@execute
                    } else {
                        postPairingNotification(ctx, null, "Paired with Wireless debugging!")
                    }
                } else {
                    val err = "Pairing failed: ${out.take(180).ifBlank { "exit ${res.exitCode}" }}"
                    _errorMessage.value = err
                    _statusMessage.value = "Pairing failed"
                    val activePairPort = _pairingPort.value
                    if (_pairingMode.value && activePairPort != null) {
                        postPairingNotification(ctx, activePairPort)
                    } else {
                        postPairingNotification(ctx, null, err)
                    }
                    onDone?.invoke(false, err)
                }
            } catch (t: Throwable) {
                val err = "Pairing error: ${t.message}"
                _errorMessage.value = err
                if (_pairingMode.value) postPairingNotification(ctx, null, err)
                onDone?.invoke(false, err)
            } finally {
                _busy.value = false
            }
        }
    }

    fun restartOnFixedPort(
        context: Context,
        desiredPort: Int = _targetPort.value,
        onDone: ((Boolean, String) -> Unit)? = null,
    ) {
        val ctx = context.applicationContext
        val prevPort = _activeFixedPort.value ?: _targetPort.value
        val port = desiredPort.coerceIn(1025, 65535)
        setTargetPort(ctx, port)

        executor.execute {
            if (_busy.value) {
                onDone?.invoke(false, "Wireless ADB operation already running")
                return@execute
            }
            _busy.value = true
            _errorMessage.value = null
            _statusMessage.value = "Detecting Wireless debugging port…"
            try {
                if (!TerminalHub.isReady.value) {
                    val err = "Ubuntu container is still starting"
                    _errorMessage.value = err
                    if (_pairingMode.value) postPairingNotification(ctx, null, err)
                    onDone?.invoke(false, err)
                    return@execute
                }
                startDiscovery(ctx)
                // Give NSD up to 2s only if neither connect port nor an already-open fixed port is available
                if (_connectPort.value == null && !isPortOpen(prevPort) && !isPortOpen(port)) {
                    for (i in 0 until 10) {
                        if (_connectPort.value != null) break
                        Thread.sleep(200L)
                    }
                }

                val mgr = TerminalHub.getManager(ctx)
                val instErr = ensureAdbInstalled(mgr)
                if (instErr != null) {
                    _errorMessage.value = instErr
                    onDone?.invoke(false, instErr)
                    return@execute
                }

                // Prefer auto-detected Wireless debugging port; fallback to currently open fixed port (supports port switches even with Wireless debugging OFF)
                val srcPort = _connectPort.value
                    ?: when {
                        isPortOpen(prevPort) -> prevPort
                        prevPort != port && isPortOpen(port) -> port
                        else -> null
                    }
                if (srcPort == null) {
                    val err = "Wireless debugging port not detected. Turn ON Wireless debugging in Developer Options."
                    _errorMessage.value = err
                    _statusMessage.value = "Turn on Wireless debugging"
                    onDone?.invoke(false, err)
                    return@execute
                }

                _statusMessage.value = "Connecting & restarting ADB on :$port…"
                // Run start-server, connect, auth check, and tcpip in ONE shell so adbd daemon persists!
                val combinedCmd = """
                    adb start-server >/dev/null 2>&1 || true
                    CONN_OUT="${'$'}(adb connect 127.0.0.1:$srcPort 2>&1 || true)"
                    echo "CONN_OUT:${'$'}CONN_OUT"
                    DEV_OUT="${'$'}(adb devices 2>&1 || true)"
                    echo "DEV_OUT:${'$'}DEV_OUT"
                    if echo "${'$'}DEV_OUT" | grep -q "127.0.0.1:$srcPort[[:space:]]\+unauthorized"; then
                        echo "BRO_WADB_STATE:UNAUTHORIZED"
                        exit 2
                    fi
                    if ! echo "${'$'}DEV_OUT" | grep -q "127.0.0.1:$srcPort[[:space:]]\+device"; then
                        echo "BRO_WADB_STATE:NOT_CONNECTED"
                        exit 3
                    fi
                    TCP_OUT="${'$'}(adb -s 127.0.0.1:$srcPort tcpip $port 2>&1)"
                    TCP_RC=${'$'}?
                    echo "TCP_OUT:${'$'}TCP_OUT"
                    if [ "${'$'}TCP_RC" -ne 0 ]; then
                        echo "BRO_WADB_STATE:TCPIP_FAILED"
                        exit 4
                    fi
                    echo "BRO_WADB_STATE:OK"
                """.trimIndent()
                val res = mgr.execCommand(combinedCmd, timeoutSec = 30L, user = "bro")
                val out = (res.stdout + "\n" + res.stderr).trim()

                if (out.contains("BRO_WADB_STATE:UNAUTHORIZED") ||
                    (out.contains("BRO_WADB_STATE:NOT_CONNECTED") && out.contains("failed to connect", ignoreCase = true))
                ) {
                    setPaired(ctx, false)
                    val err = "Not paired yet — tap PAIR, then open 'Pair device with pairing code' in Wireless debugging."
                    _errorMessage.value = err
                    _statusMessage.value = "Pairing required"
                    onDone?.invoke(false, err)
                    return@execute
                }
                if (out.contains("BRO_WADB_STATE:NOT_CONNECTED")) {
                    val err = "Could not connect to 127.0.0.1:$srcPort — ensure Wireless debugging is ON."
                    _errorMessage.value = err
                    _statusMessage.value = "Connection failed"
                    onDone?.invoke(false, err)
                    return@execute
                }
                if (!out.contains("BRO_WADB_STATE:OK")) {
                    val err = "adb tcpip $port failed: ${out.take(180)}"
                    _errorMessage.value = err
                    _statusMessage.value = "Failed"
                    onDone?.invoke(false, err)
                    return@execute
                }
                val tcpOut = out.substringAfter("TCP_OUT:", "").substringBefore("\nBRO_WADB_STATE:").trim()

                var opened = false
                for (i in 0 until 20) {
                    if (isPortOpen(port)) {
                        opened = true
                        break
                    }
                    Thread.sleep(200L)
                }

                val ip = BroSshManager.detectLocalLanIp()
                _wifiIp.value = ip
                _fixedPortOpen.value = opened
                if (opened) {
                    _activeFixedPort.value = port
                    setPaired(ctx, true)
                    _errorMessage.value = null
                    val msg = if (ip != null) "ADB active on $ip:$port" else "ADB active on port $port"
                    _statusMessage.value = msg
                    onDone?.invoke(true, msg)
                } else {
                    val err = "Restarted adbd, waiting for port $port (output: ${tcpOut.take(120)})"
                    _errorMessage.value = err
                    _statusMessage.value = "Port $port not open yet"
                    onDone?.invoke(false, err)
                }
            } catch (t: Throwable) {
                val err = "Wireless ADB error: ${t.message}"
                _errorMessage.value = err
                onDone?.invoke(false, err)
            } finally {
                _busy.value = false
            }
        }
    }
}
