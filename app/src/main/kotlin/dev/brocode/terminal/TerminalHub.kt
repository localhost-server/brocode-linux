package dev.brocode.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Browser
import android.util.Log
import android.widget.Toast
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.lang.ref.WeakReference
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class TabAttachEndpoint(
    val tabId: Int,
    val label: String,
    val port: Int,
    val token: String,
)

data class SessionTab(
    val id: Int,
    val label: String,
    val session: TerminalSession,
    val isSshMirror: Boolean = false,
    val attachPort: Int? = null,
    val attachToken: String? = null,
)

data class RemoteJobEntry(
    val timestamp: String,
    val command: String,
    val exitCode: Int?,
    val durationMs: Long?,
    val preview: String,
)

data class TerminalThemePalette(
    val id: String,
    val name: String,
    val bgHex: String,
    val fgHex: String,
    val cursorHex: String,
    val ansi16: List<String>,
)

val BROCU_THEMES: List<TerminalThemePalette> = listOf(
    TerminalThemePalette(
        id = "bro_default",
        name = "BroCU Default (Pitch Black)",
        bgHex = "#000000",
        fgHex = "#FFFFFF",
        cursorHex = "#FFFFFF",
        ansi16 = listOf(
            "#000000", "#CC0000", "#4E9A06", "#C4A000", "#3465A4", "#75507B", "#06989A", "#D3D7CF",
            "#555753", "#EF2929", "#8AE234", "#FCE94F", "#729FCF", "#AD7FA8", "#34E2E2", "#EEEEEC"
        )
    ),
    TerminalThemePalette(
        id = "obsidian",
        name = "Obsidian Dark",
        bgHex = "#0B0E14",
        fgHex = "#E6EDF3",
        cursorHex = "#80DEEA",
        ansi16 = listOf(
            "#0B0E14", "#F85149", "#2EA043", "#D29922", "#58A6FF", "#BC8CFF", "#39C5CF", "#B1BAC4",
            "#484F58", "#FF7B72", "#3FB950", "#E3B341", "#79C0FF", "#D2A8FF", "#56D4DD", "#FFFFFF"
        )
    ),
    TerminalThemePalette(
        id = "dracula",
        name = "Dracula",
        bgHex = "#282A36",
        fgHex = "#F8F8F2",
        cursorHex = "#FF79C6",
        ansi16 = listOf(
            "#21222C", "#FF5555", "#50FA7B", "#F1FA8C", "#BD93F9", "#FF79C6", "#8BE9FD", "#F8F8F2",
            "#6272A4", "#FF6E6E", "#69FF94", "#FFFFA5", "#D6ACFF", "#FF92DF", "#A4FFFF", "#FFFFFF"
        )
    ),
    TerminalThemePalette(
        id = "tokyonight",
        name = "Tokyo Night",
        bgHex = "#1A1B26",
        fgHex = "#C0CAF5",
        cursorHex = "#7AA2F7",
        ansi16 = listOf(
            "#15161E", "#F7768E", "#9ECE6A", "#E0AF68", "#7AA2F7", "#BB9AF7", "#7DCFFF", "#A9B1D6",
            "#414868", "#F7768E", "#9ECE6A", "#E0AF68", "#7AA2F7", "#BB9AF7", "#7DCFFF", "#C0CAF5"
        )
    ),
    TerminalThemePalette(
        id = "gruvbox",
        name = "Gruvbox Dark",
        bgHex = "#1D2021",
        fgHex = "#EBDBB2",
        cursorHex = "#FE8019",
        ansi16 = listOf(
            "#282828", "#CC241D", "#98971A", "#D79921", "#458588", "#B16286", "#689D6A", "#A89984",
            "#928374", "#FB4934", "#B8BB26", "#FABD2F", "#83A598", "#D3869B", "#8EC07C", "#EBDBB2"
        )
    ),
    TerminalThemePalette(
        id = "nord",
        name = "Nord",
        bgHex = "#2E3440",
        fgHex = "#D8DEE9",
        cursorHex = "#88C0D0",
        ansi16 = listOf(
            "#3B4252", "#BF616A", "#A3BE8C", "#EBCB8B", "#81A1C1", "#B48EAD", "#88C0D0", "#E5E9F0",
            "#4C566A", "#BF616A", "#A3BE8C", "#EBCB8B", "#81A1C1", "#B48EAD", "#8FBCBB", "#ECEFF4"
        )
    ),
    TerminalThemePalette(
        id = "monokai",
        name = "Monokai",
        bgHex = "#272822",
        fgHex = "#F8F8F2",
        cursorHex = "#F92672",
        ansi16 = listOf(
            "#272822", "#F92672", "#A6E22E", "#F4BF75", "#66D9EF", "#AE81FF", "#A1EFE4", "#F8F8F2",
            "#75715E", "#F92672", "#A6E22E", "#F4BF75", "#66D9EF", "#AE81FF", "#A1EFE4", "#F9F8F5"
        )
    )
)

internal fun nextActiveTabIndexAfterClose(closedIdx: Int, remainingSize: Int): Int {
    if (remainingSize <= 0) return -1
    return closedIdx.coerceIn(0, remainingSize - 1)
}

internal fun <T> reorderList(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
    if (items.size < 2 || fromIndex == toIndex) return items
    if (fromIndex !in items.indices || toIndex !in items.indices) return items
    val mutable = items.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return mutable
}

internal fun isBroShellMirrorPeer(peer: String): Boolean =
    peer.trim().equals("ADB", ignoreCase = true)

object TerminalHub {
    private const val TAG = "BroCodeHub"
    private val URL_REGEX = Regex("""https?://[^\s"'<>()\[\]]+""")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var containerManager: UbuntuContainerManager? = null
    private var appContext: Context? = null
    private var terminalViewRef: WeakReference<TerminalView>? = null
    private var nextTabId = 1
    private var nextLocalTabNum = 1
    private var nextBroTabNum = 1
    private var nextSshTabNum = 1
    private val brokerWaiters = ConcurrentHashMap<Int, CompletableFuture<TabAttachEndpoint?>>()
    private val tabRemoteAttachCounts = ConcurrentHashMap<Int, AtomicInteger>()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _statusText = MutableStateFlow("Bootstrapping Ubuntu 24.04...")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _errorText = MutableStateFlow<String?>(null)
    val errorText: StateFlow<String?> = _errorText.asStateFlow()

    private val _tabs = MutableStateFlow<List<SessionTab>>(emptyList())
    val tabs: StateFlow<List<SessionTab>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(0)
    val activeTabId: StateFlow<Int> = _activeTabId.asStateFlow()

    private val _agyInstalled = MutableStateFlow(false)
    val agyInstalled: StateFlow<Boolean> = _agyInstalled.asStateFlow()

    private val _storageLinked = MutableStateFlow(false)
    val storageLinked: StateFlow<Boolean> = _storageLinked.asStateFlow()

    private val _remoteJobs = MutableStateFlow<List<RemoteJobEntry>>(emptyList())
    val remoteJobs: StateFlow<List<RemoteJobEntry>> = _remoteJobs.asStateFlow()

    private val _ctrlLatched = MutableStateFlow(false)
    val ctrlLatched: StateFlow<Boolean> = _ctrlLatched.asStateFlow()

    private val _altLatched = MutableStateFlow(false)
    val altLatched: StateFlow<Boolean> = _altLatched.asStateFlow()

    private val _activeTheme = MutableStateFlow(BROCU_THEMES.first())
    val activeTheme: StateFlow<TerminalThemePalette> = _activeTheme.asStateFlow()

    private val _termBgOverrideHex = MutableStateFlow<String?>(null)
    val termBgOverrideHex: StateFlow<String?> = _termBgOverrideHex.asStateFlow()

    private val _termFgOverrideHex = MutableStateFlow<String?>(null)
    val termFgOverrideHex: StateFlow<String?> = _termFgOverrideHex.asStateFlow()

    private val _termPromptOverrideHex = MutableStateFlow<String?>(null)
    val termPromptOverrideHex: StateFlow<String?> = _termPromptOverrideHex.asStateFlow()

    @Volatile
    private var initializing = false

    @Volatile
    var onAppExitRequested: (() -> Unit)? = null

    fun ensureTabWhenResumed(context: Context) {
        appContext = context.applicationContext
        if (_isReady.value && _tabs.value.isEmpty()) {
            createNewTab()
        }
    }

    fun shutdownAllAndExit(context: Context? = appContext, stopServiceToo: Boolean = true) {
        mainHandler.post {
            val existing = _tabs.value
            _tabs.value = emptyList()
            _activeTabId.value = 0
            terminalViewRef = null
            pendingSessionInputs.clear()
            brokerWaiters.values.forEach { it.complete(null) }
            brokerWaiters.clear()
            tabRemoteAttachCounts.clear()
            nextTabId = 1
            nextLocalTabNum = 1
            nextBroTabNum = 1
            nextSshTabNum = 1
            for (tab in existing) {
                notifyTabBrokerCloseAsync(tab)
                try {
                    tab.session.finishIfRunning()
                } catch (_: Exception) {}
            }
            if (stopServiceToo) {
                context?.let { ctx ->
                    try {
                        BroCodeLinuxService.requestExit(ctx)
                    } catch (_: Exception) {}
                }
            }
            onAppExitRequested?.invoke()
        }
    }

    fun getManager(context: Context): UbuntuContainerManager {
        synchronized(this) {
            appContext = context.applicationContext
            var mgr = containerManager
            if (mgr == null) {
                mgr = UbuntuContainerManager(context.applicationContext)
                containerManager = mgr
            }
            return mgr
        }
    }

    fun startBootstrapIfNeeded(context: Context) {
        val mgr = getManager(context)
        val prefs = context.getSharedPreferences("brocu_prefs", Context.MODE_PRIVATE)
        val savedThemeId = prefs.getString("theme_id_v2", "bro_default")
        _activeTheme.value = BROCU_THEMES.firstOrNull { it.id == savedThemeId } ?: BROCU_THEMES.first()
        _termBgOverrideHex.value = prefs.getString("term_bg_override_hex", null)
        _termFgOverrideHex.value = prefs.getString("term_fg_override_hex", null)
        _termPromptOverrideHex.value = prefs.getString("term_prompt_override_hex", null)

        if (_isReady.value || initializing) return
        initializing = true
        _errorText.value = null

        ioScope.launch {
            try {
                mgr.ensureInitialized { msg ->
                    _statusText.value = msg
                }
                _storageLinked.value = mgr.isStorageLinked()
                _agyInstalled.value = mgr.isAgyInstalled()
                _isReady.value = true
                _statusText.value = "Ready"
                mainHandler.post {
                    if (_tabs.value.isEmpty()) {
                        createNewTab()
                    }
                }
                // Ensure `adb` platform-tools is installed in the background for Wireless ADB (no-op if already present)
                appContext?.let { BroWirelessAdbManager.ensureAdbInstalledAsync(it) }
            } catch (e: Exception) {
                Log.e(TAG, "Ubuntu bootstrap failed", e)
                _errorText.value = e.message ?: e.toString()
                _statusText.value = "Bootstrap error"
            } finally {
                initializing = false
            }
        }
    }

    @Volatile
    private var pendingStorageLinkAfterPermission = false

    fun markPendingStorageLink() {
        pendingStorageLinkAfterPermission = true
    }

    fun completePendingStorageLinkIfPermitted(context: Context): Boolean {
        if (!pendingStorageLinkAfterPermission) return false
        val mgr = getManager(context)
        if (!mgr.hasAllFilesStorageAccess()) return false
        pendingStorageLinkAfterPermission = false
        setStorageLinked(context, true)
        return true
    }

    fun syncStorageState(context: Context) {
        val appCtx = context.applicationContext
        ioScope.launch {
            val mgr = getManager(appCtx)
            mgr.syncStorageLinkState()
            _storageLinked.value = mgr.isStorageLinked()
        }
    }

    fun setStorageLinked(context: Context, enabled: Boolean, onDone: (Boolean) -> Unit = {}) {
        val appCtx = context.applicationContext
        ioScope.launch {
            val mgr = getManager(appCtx)
            mgr.setStorageLinked(enabled)
            val linkedNow = mgr.isStorageLinked()
            _storageLinked.value = linkedNow
            mainHandler.post {
                onDone(linkedNow)
            }
        }
    }

    fun runBackupHomeToDownloads(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            Toast.makeText(appCtx, "Backing up /home/bro to Downloads...", Toast.LENGTH_SHORT).show()
        }
        ioScope.launch {
            val res = getManager(appCtx).backupHomeToDownloads()
            val msg = res.fold(
                onSuccess = { "Saved /sdcard/Download/$it" },
                onFailure = { "Backup failed: ${it.message}" }
            )
            mainHandler.post {
                Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun runRestoreLatestFromDownloads(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            Toast.makeText(appCtx, "Restoring latest backup from Downloads...", Toast.LENGTH_SHORT).show()
        }
        ioScope.launch {
            val res = getManager(appCtx).restoreLatestFromDownloads()
            val msg = res.fold(
                onSuccess = { "Restored $it" },
                onFailure = { "Restore failed: ${it.message}" }
            )
            mainHandler.post {
                Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun refreshAgyStatus() {
        val mgr = containerManager ?: return
        _agyInstalled.value = mgr.isAgyInstalled()
    }

    fun attachTerminalView(view: TerminalView) {
        terminalViewRef = WeakReference(view)
        val active = getActiveSession()
        if (active != null && view.currentSession !== active) {
            view.attachSession(active)
            applyThemeToSession(active, _activeTheme.value)
        }
    }

    fun getActiveSession(): TerminalSession? {
        val currentId = _activeTabId.value
        return _tabs.value.firstOrNull { it.id == currentId }?.session
            ?: _tabs.value.firstOrNull()?.session
    }

    fun createNewTab(isBroTab: Boolean = false): SessionTab? {
        val mgr = containerManager ?: return null
        if (!_isReady.value) return null

        val tabId = nextTabId++
        val label = if (isBroTab) "BTab${nextBroTabNum++}" else "Tab${nextLocalTabNum++}"
        val session = mgr.createInteractiveSession(tabId, sessionClient)
        val newTab = SessionTab(
            id = tabId,
            label = label,
            session = session,
            isSshMirror = false
        )
        _tabs.value = _tabs.value + newTab
        _activeTabId.value = tabId
        terminalViewRef?.get()?.let { view ->
            view.attachSession(session)
            applyThemeToSession(session, _activeTheme.value)
            view.onScreenUpdated()
        }
        appContext?.let { BroCodeLinuxService.refreshNotification(it) }
        return newTab
    }

    fun registerTabBroker(tabId: Int, port: Int, token: String): Boolean {
        val matching = _tabs.value.firstOrNull { it.id == tabId } ?: return false
        _tabs.value = _tabs.value.map {
            if (it.id == tabId) it.copy(attachPort = port, attachToken = token) else it
        }
        val endpoint = TabAttachEndpoint(tabId = tabId, label = matching.label, port = port, token = token)
        brokerWaiters.remove(tabId)?.complete(endpoint)
        return true
    }

    fun openBroTabAndAwaitBroker(cols: Int = 80, rows: Int = 24, timeoutMs: Long = 10_000L): TabAttachEndpoint? {
        val createdFuture = CompletableFuture<Pair<SessionTab, CompletableFuture<TabAttachEndpoint?>>?>()
        mainHandler.post {
            val tab = createNewTab(isBroTab = true)
            if (tab == null) {
                createdFuture.complete(null)
            } else {
                val waiter = brokerWaiters.computeIfAbsent(tab.id) { CompletableFuture() }
                if (tab.session.emulator == null) {
                    try {
                        tab.session.initializeEmulator(cols.coerceIn(20, 500), rows.coerceIn(5, 200))
                    } catch (_: Exception) {}
                }
                createdFuture.complete(tab to waiter)
            }
        }
        val pair = try {
            createdFuture.get(5_000L, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        } ?: return null
        val (tab, waiter) = pair
        _tabs.value.firstOrNull { it.id == tab.id }?.let { live ->
            if (live.attachPort != null && live.attachToken != null) {
                return TabAttachEndpoint(live.id, live.label, live.attachPort, live.attachToken)
            }
        }
        return try {
            waiter.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            brokerWaiters.remove(tab.id, waiter)
            null
        }
    }

    private fun notifyTabBrokerCloseAsync(tab: SessionTab) {
        val port = tab.attachPort ?: return
        val token = tab.attachToken ?: return
        ioScope.launch {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 1000)
                    s.soTimeout = 1000
                    s.getOutputStream().write("CLOSE $token\n".toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().flush()
                }
            } catch (_: Exception) {}
        }
    }

    fun findAttachableTab(query: String): TabAttachEndpoint? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        val liveTabs = _tabs.value
        val match = when {
            trimmed.equals("active", ignoreCase = true) || trimmed.equals("current", ignoreCase = true) -> {
                val curId = _activeTabId.value
                liveTabs.firstOrNull { it.id == curId } ?: liveTabs.firstOrNull()
            }
            trimmed.toIntOrNull() != null -> {
                val targetId = trimmed.toInt()
                liveTabs.firstOrNull { it.id == targetId }
            }
            else -> {
                liveTabs.firstOrNull { it.label.equals(trimmed, ignoreCase = true) }
            }
        } ?: return null
        if (match.isSshMirror) return null
        val port = match.attachPort ?: return null
        val token = match.attachToken ?: return null
        return TabAttachEndpoint(match.id, match.label, port, token)
    }

    fun markTabRemoteAttached(tabId: Int) {
        tabRemoteAttachCounts.computeIfAbsent(tabId) { AtomicInteger(0) }.incrementAndGet()
    }

    fun markTabRemoteDetached(tabId: Int) {
        tabRemoteAttachCounts[tabId]?.let { c ->
            if (c.decrementAndGet() <= 0) {
                tabRemoteAttachCounts.remove(tabId, c)
            }
        }
    }

    fun isTabRemoteAttached(tabId: Int): Boolean =
        (tabRemoteAttachCounts[tabId]?.get() ?: 0) > 0

    fun openSshMirrorTab(port: Int, token: String, peer: String, onOpened: ((String?) -> Unit)? = null) {
        mainHandler.post {
            val mgr = containerManager
            if (mgr == null || !_isReady.value) {
                onOpened?.invoke(null)
                return@post
            }
            val tabId = nextTabId++
            val isBroShell = isBroShellMirrorPeer(peer)
            val label = if (isBroShell) "BTab${nextBroTabNum++}" else "SSH${nextSshTabNum++}"
            val session = mgr.createSshMirrorSession(port, token, peer, sessionClient)
            val newTab = SessionTab(
                id = tabId,
                label = label,
                session = session,
                isSshMirror = !isBroShell,
                attachPort = port,
                attachToken = token
            )
            _tabs.value = _tabs.value + newTab
            _activeTabId.value = tabId
            terminalViewRef?.get()?.let { view ->
                view.attachSession(session)
                applyThemeToSession(session, _activeTheme.value)
                view.onScreenUpdated()
            }
            appContext?.let { BroCodeLinuxService.refreshNotification(it) }
            onOpened?.invoke(label)
        }
    }

    fun renameTab(tabId: Int, newName: String) {
        val clean = newName.trim().take(24)
        if (clean.isEmpty()) return
        _tabs.value = _tabs.value.map { if (it.id == tabId) it.copy(label = clean) else it }
    }

    fun moveTab(fromIndex: Int, toIndex: Int) {
        val current = _tabs.value
        val updated = reorderList(current, fromIndex, toIndex)
        if (updated !== current) {
            _tabs.value = updated
        }
    }

    fun selectTab(tabId: Int) {
        val target = _tabs.value.firstOrNull { it.id == tabId } ?: return
        _activeTabId.value = tabId
        terminalViewRef?.get()?.let { view ->
            if (view.currentSession !== target.session) {
                view.attachSession(target.session)
            }
            applyThemeToSession(target.session, _activeTheme.value)
            view.onScreenUpdated()
        }
    }

    fun closeTab(tabId: Int) {
        val current = _tabs.value
        val closedIdx = current.indexOfFirst { it.id == tabId }
        if (closedIdx < 0) return
        val target = current[closedIdx]
        brokerWaiters.remove(tabId)?.complete(null)
        tabRemoteAttachCounts.remove(tabId)
        notifyTabBrokerCloseAsync(target)
        target.session.finishIfRunning()
        val remaining = current.filterNot { it.id == tabId }
        _tabs.value = remaining
        if (remaining.isEmpty()) {
            shutdownAllAndExit()
        } else {
            if (_activeTabId.value == tabId) {
                val nextIdx = nextActiveTabIndexAfterClose(closedIdx, remaining.size)
                selectTab(remaining[nextIdx].id)
            }
            appContext?.let { BroCodeLinuxService.refreshNotification(it) }
        }
    }

    fun resetActiveSession() {
        mainHandler.post {
            val session = getActiveSession() ?: return@post
            if (session.emulator != null) {
                session.reset()
                applyThemeToSession(session, _activeTheme.value)
            }
            terminalViewRef?.get()?.onScreenUpdated()
        }
    }

    private fun deleteSymlinkSafe(target: File) {
        if (!target.exists() && !Files.isSymbolicLink(target.toPath())) return
        if (Files.isSymbolicLink(target.toPath())) {
            try {
                Files.deleteIfExists(target.toPath())
            } catch (_: Exception) {
                target.delete()
            }
            return
        }
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                deleteSymlinkSafe(child)
            }
        }
        try {
            Files.deleteIfExists(target.toPath())
        } catch (_: Exception) {
            target.delete()
        }
    }

    fun factoryResetContainer(context: Context) {
        val appCtx = context.applicationContext
        val mgr = getManager(appCtx)
        // Update ready/initializing synchronously before launching ioScope to avoid race with startBootstrapIfNeeded
        _isReady.value = false
        initializing = false
        _errorText.value = null
        _statusText.value = "Resetting Ubuntu 24.04 container..."
        val finishLatch = CountDownLatch(1)
        mainHandler.post {
            try {
                for (tab in _tabs.value) {
                    try { tab.session.finishIfRunning() } catch (_: Exception) {}
                }
                _tabs.value = emptyList()
                _activeTabId.value = 0
                pendingSessionInputs.clear()
                brokerWaiters.values.forEach { it.complete(null) }
                brokerWaiters.clear()
                tabRemoteAttachCounts.clear()
                nextTabId = 1
                nextLocalTabNum = 1
                nextBroTabNum = 1
                nextSshTabNum = 1
            } finally {
                finishLatch.countDown()
            }
        }
        ioScope.launch {
            try {
                finishLatch.await(2, TimeUnit.SECONDS)
                // Critical: unlink /sdcard symlinks FIRST and never follow symlinks during recursive delete
                mgr.unlinkStorageSymlinks()
                deleteSymlinkSafe(mgr.rootfsDir)
                deleteSymlinkSafe(mgr.supportDir)
            } catch (e: Exception) {
                Log.w(TAG, "factoryResetContainer cleanup warning: ${e.message}")
            }
            startBootstrapIfNeeded(appCtx)
        }
    }

    fun setTheme(context: Context, palette: TerminalThemePalette) {
        _activeTheme.value = palette
        _termBgOverrideHex.value = null
        _termFgOverrideHex.value = null
        _termPromptOverrideHex.value = null
        context.getSharedPreferences("brocu_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("theme_id_v2", palette.id)
            .remove("term_bg_override_hex")
            .remove("term_fg_override_hex")
            .remove("term_prompt_override_hex")
            .apply()
        reapplyActiveThemeToAllTabs()
    }

    fun setCustomTerminalColor(context: Context, kind: String, hex: String) {
        val prefs = context.getSharedPreferences("brocu_prefs", Context.MODE_PRIVATE)
        when (kind) {
            "bg" -> {
                _termBgOverrideHex.value = hex
                prefs.edit().putString("term_bg_override_hex", hex).apply()
            }
            "fg" -> {
                _termFgOverrideHex.value = hex
                prefs.edit().putString("term_fg_override_hex", hex).apply()
            }
            "prompt" -> {
                _termPromptOverrideHex.value = hex
                prefs.edit().putString("term_prompt_override_hex", hex).apply()
            }
        }
        reapplyActiveThemeToAllTabs()
    }

    private fun reapplyActiveThemeToAllTabs() {
        val palette = _activeTheme.value
        val bgHex = _termBgOverrideHex.value ?: palette.bgHex
        mainHandler.post {
            for (tab in _tabs.value) {
                applyThemeToSession(tab.session, palette)
            }
            terminalViewRef?.get()?.let { view ->
                try {
                    view.setBackgroundColor(android.graphics.Color.parseColor(bgHex))
                } catch (_: Exception) {}
                view.onScreenUpdated()
            }
        }
    }

    fun applyThemeToSession(session: TerminalSession, palette: TerminalThemePalette) {
        val emu = session.emulator ?: return
        val colors = emu.mColors
        val effBg = _termBgOverrideHex.value ?: palette.bgHex
        val effFg = _termFgOverrideHex.value ?: palette.fgHex
        val effPrompt = _termPromptOverrideHex.value
        val effCursor = effPrompt ?: palette.cursorHex
        colors.tryParseColor(TextStyle.COLOR_INDEX_FOREGROUND, effFg)
        colors.tryParseColor(TextStyle.COLOR_INDEX_BACKGROUND, effBg)
        colors.tryParseColor(TextStyle.COLOR_INDEX_CURSOR, effCursor)
        palette.ansi16.forEachIndexed { idx, hex ->
            // ANSI 2 (green) & 10 (bright green) drive Ubuntu's bro@localhost prompt color
            val finalHex = if (effPrompt != null && (idx == 2 || idx == 10)) effPrompt else hex
            colors.tryParseColor(idx, finalHex)
        }
    }

    fun openUrlInBrowser(context: Context, rawUrl: String) {
        val cleaned = rawUrl.trim().trimEnd('.', ',', ';', ')', ']', '>')
        if (cleaned.isEmpty()) return
        val fullUrl = if (cleaned.startsWith("http://") || cleaned.startsWith("https://") || cleaned.contains("://")) {
            cleaned
        } else {
            "https://$cleaned"
        }
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fullUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(Browser.EXTRA_APPLICATION_ID, context.packageName)
            putExtra(Browser.EXTRA_CREATE_NEW_TAB, true)
        }
        context.startActivity(viewIntent)
    }

    private fun isPureUrlLine(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty() || t.contains(' ') || t.contains('\t')) return false
        return t.all { ch -> ch.code in 33..126 }
    }

    fun resolveUrlAtTap(emu: TerminalEmulator, col: Int, row: Int): String? {
        val minRow = -emu.screen.activeTranscriptRows
        val maxRow = emu.mRows - 1
        if (row !in minRow..maxRow) return null

        fun lineAt(r: Int): String {
            if (r !in minRow..maxRow) return ""
            return try {
                emu.screen.getSelectedText(0, r, emu.mColumns, r, false, false)
                    ?.replace("\n", "")
                    ?.replace("\r", "")
                    ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        fun stitchAround(seedRow: Int): String? {
            val seed = lineAt(seedRow)
            if (isPureUrlLine(seed)) {
                var startR = seedRow
                while (startR > (seedRow - 20).coerceAtLeast(minRow)) {
                    val curTrim = lineAt(startR).trim()
                    if (curTrim.startsWith("http://") || curTrim.startsWith("https://")) {
                        break
                    }
                    val prev = lineAt(startR - 1)
                    if (!isPureUrlLine(prev)) break
                    startR--
                }
                val firstTrim = lineAt(startR).trim()
                if (firstTrim.startsWith("http://") || firstTrim.startsWith("https://") || firstTrim.startsWith("www.")) {
                    var endR = seedRow.coerceAtLeast(startR)
                    while (endR < (startR + 20).coerceAtMost(maxRow)) {
                        val next = lineAt(endR + 1)
                        val nextTrim = next.trim()
                        if (!isPureUrlLine(next)) break
                        if (nextTrim.startsWith("http://") || nextTrim.startsWith("https://")) break
                        endR++
                    }
                    return (startR..endR).joinToString("") { lineAt(it).trim() }
                }
            }

            // Inline URL on a mixed text row (optionally continuing onto pure URL lines below)
            val match = Regex("""(https?://[^\s"'<>]+|www\.[^\s"'<>]+)""").findAll(seed).firstOrNull { m ->
                col in (m.range.first - 2)..(m.range.last + 2)
            } ?: Regex("""(https?://[^\s"'<>]+|www\.[^\s"'<>]+)""").find(seed)

            if (match != null) {
                val sb = StringBuilder(match.value)
                if (match.range.last >= seed.trimEnd().length - 1) {
                    var endR = seedRow
                    while (endR < (seedRow + 15).coerceAtMost(maxRow)) {
                        val next = lineAt(endR + 1)
                        val nextTrim = next.trim()
                        if (!isPureUrlLine(next)) break
                        if (nextTrim.startsWith("http://") || nextTrim.startsWith("https://")) break
                        sb.append(nextTrim)
                        endR++
                    }
                }
                return sb.toString()
            }
            return null
        }

        stitchAround(row)?.let { return it }

        // Support tapping TUI CTA buttons like "→ Click here to authenticate" right below an OAuth URL
        val tappedLower = lineAt(row).lowercase()
        if (tappedLower.contains("click here") || tappedLower.contains("authenticate") || tappedLower.contains("open url")) {
            for (r in (row - 1) downTo (row - 15).coerceAtLeast(minRow)) {
                val candidate = stitchAround(r)
                if (candidate != null) return candidate
            }
        }
        return null
    }

    fun extractUrlsFromActiveScreen(): List<String> {
        val rawLines = getActiveSession()?.emulator?.screen?.transcriptTextWithoutJoinedLines?.lines().orEmpty()
        if (rawLines.isEmpty()) return emptyList()

        // Stitch multi-line indented URL blocks before extracting URLs
        val merged = StringBuilder()
        var inUrlBlock = false
        for (line in rawLines) {
            val t = line.trim()
            if (!inUrlBlock) {
                if (isPureUrlLine(line) && (t.startsWith("http://") || t.startsWith("https://"))) {
                    merged.append("\n").append(t)
                    inUrlBlock = true
                } else {
                    merged.append("\n").append(line)
                }
            } else {
                if (isPureUrlLine(line) && !t.startsWith("http://") && !t.startsWith("https://")) {
                    merged.append(t)
                } else if (isPureUrlLine(line) && (t.startsWith("http://") || t.startsWith("https://"))) {
                    merged.append("\n").append(t)
                } else {
                    merged.append("\n").append(line)
                    inUrlBlock = false
                }
            }
        }

        return URL_REGEX.findAll(merged.toString())
            .map { it.value.trimEnd('.', ',', ';', ')', ']') }
            .distinct()
            .toList()
            .asReversed()
    }

    private val pendingSessionInputs = LinkedHashMap<TerminalSession, StringBuilder>()

    fun onSessionEmulatorReady(session: TerminalSession) {
        applyThemeToSession(session, _activeTheme.value)
        val pending = pendingSessionInputs.remove(session)?.toString()
        if (!pending.isNullOrEmpty() && session.pid > 0) {
            val bytes = pending.toByteArray(Charsets.UTF_8)
            session.write(bytes, 0, bytes.size)
        }
        terminalViewRef?.get()?.onScreenUpdated()
    }

    fun sendToActiveSession(text: String) {
        mainHandler.post {
            val session = getActiveSession() ?: createNewTab()?.session ?: return@post
            if (session.emulator == null || session.pid <= 0) {
                val buf = pendingSessionInputs.getOrPut(session) { StringBuilder() }
                if (buf.length < 65_536) {
                    buf.append(text)
                }
                return@post
            }
            val bytes = text.toByteArray(Charsets.UTF_8)
            session.write(bytes, 0, bytes.size)
            terminalViewRef?.get()?.onScreenUpdated()
        }
    }

    fun openTabAndRun(command: String) {
        mainHandler.post {
            val tab = createNewTab(isBroTab = true) ?: return@post
            val payload = command.trimEnd() + "\n"
            if (tab.session.emulator == null || tab.session.pid <= 0) {
                pendingSessionInputs.getOrPut(tab.session) { StringBuilder() }.append(payload)
            } else {
                val bytes = payload.toByteArray(Charsets.UTF_8)
                tab.session.write(bytes, 0, bytes.size)
                terminalViewRef?.get()?.onScreenUpdated()
            }
        }
    }

    fun getActiveTranscript(): String {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val session = getActiveSession() ?: return ""
            return session.emulator?.screen?.transcriptText ?: ""
        }
        var result = ""
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val session = getActiveSession()
                result = session?.emulator?.screen?.transcriptText ?: ""
            } catch (_: Throwable) {
                result = ""
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return result
    }

    fun toggleCtrl(): Boolean {
        val next = !_ctrlLatched.value
        _ctrlLatched.value = next
        return next
    }

    fun consumeCtrl(): Boolean {
        val cur = _ctrlLatched.value
        if (cur) _ctrlLatched.value = false
        return cur
    }

    fun toggleAlt(): Boolean {
        val next = !_altLatched.value
        _altLatched.value = next
        return next
    }

    fun consumeAlt(): Boolean {
        val cur = _altLatched.value
        if (cur) _altLatched.value = false
        return cur
    }

    fun recordRemoteJob(command: String, exitCode: Int?, durationMs: Long?, preview: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = RemoteJobEntry(
            timestamp = stamp,
            command = command,
            exitCode = exitCode,
            durationMs = durationMs,
            preview = preview.take(300)
        )
        _remoteJobs.value = (listOf(entry) + _remoteJobs.value).take(30)
        refreshAgyStatus()
    }

    fun installAgyInActiveTab() {
        val cmd = "sudo apt-get update && sudo apt-get install -y sudo curl ca-certificates git python3 && curl -fsSL https://antigravity.google/cli/install.sh | bash && export PATH=\"\$HOME/.local/bin:\$PATH\" && agy --version\n"
        sendToActiveSession(cmd)
    }

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            val view = terminalViewRef?.get() ?: return
            if (view.currentSession === changedSession) {
                view.onScreenUpdated()
            }
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            terminalViewRef?.get()?.onScreenUpdated()
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            val matching = _tabs.value.firstOrNull { it.session === finishedSession } ?: return
            closeTab(matching.id)
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            if (text.isNullOrEmpty()) return
            val ctx = appContext ?: return
            val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            cb.setPrimaryClip(ClipData.newPlainText("BroCU", text))
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val ctx = appContext ?: return
            val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val clipText = cb.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: return
            if (clipText.isNotEmpty()) {
                sendToActiveSession(clipText)
            }
        }

        override fun onBell(session: TerminalSession) {}

        override fun onColorsChanged(session: TerminalSession) {
            terminalViewRef?.get()?.onScreenUpdated()
        }

        override fun onTerminalCursorStateChange(state: Boolean) {
            terminalViewRef?.get()?.setTerminalCursorBlinkerState(state, true)
        }

        override fun getTerminalCursorStyle(): Int {
            return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
        }

        override fun logError(tag: String?, message: String?) {
            Log.e(tag ?: TAG, message ?: "")
        }

        override fun logWarn(tag: String?, message: String?) {
            Log.w(tag ?: TAG, message ?: "")
        }

        override fun logInfo(tag: String?, message: String?) {
            Log.i(tag ?: TAG, message ?: "")
        }

        override fun logDebug(tag: String?, message: String?) {}

        override fun logVerbose(tag: String?, message: String?) {}

        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag ?: TAG, message ?: "", e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag ?: TAG, "Terminal exception", e)
        }
    }
}
