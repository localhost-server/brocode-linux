package dev.brocode.terminal

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.termux.view.TerminalView
import dev.brocode.terminal.ui.AccentOrange
import dev.brocode.terminal.ui.BroBlack
import dev.brocode.terminal.ui.BroColorUtils
import dev.brocode.terminal.ui.BroDialogColors
import dev.brocode.terminal.ui.BroExtraKeysMatrix
import dev.brocode.terminal.ui.BroTopBar
import dev.brocode.terminal.ui.ChipBg
import dev.brocode.terminal.ui.TextPrimary
import dev.brocode.terminal.ui.TopBarBg
import dev.brocode.terminal.ui.UnlimitedColorPickerDialog
import dev.brocode.terminal.ui.createTerminalViewClient
import dev.brocode.terminal.ui.dialogs.AboutBroCuDialog
import dev.brocode.terminal.ui.dialogs.AudioRoutingDialog
import dev.brocode.terminal.ui.dialogs.DetectedUrlsDialog
import dev.brocode.terminal.ui.dialogs.RenameTabDialog
import dev.brocode.terminal.ui.dialogs.ResetContainerDialog
import dev.brocode.terminal.ui.dialogs.RestoreConfirmDialog
import dev.brocode.terminal.ui.dialogs.SshServerDialog
import dev.brocode.terminal.ui.dialogs.StyleSettingsDialog
import dev.brocode.terminal.ui.dialogs.WirelessAdbDialog
import dev.brocode.terminal.ui.normalizeHexColor
import dev.brocode.terminal.ui.parseHexColorSafe
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    val isFullScreenFlow = MutableStateFlow(false)
    val topBarRevealedFlow = MutableStateFlow(true)
    val topBarTouchTickFlow = MutableStateFlow(0L)

    @Volatile
    var isDropdownMenuOpen: Boolean = false

    private var swipeDownStartX = 0f
    private var swipeDownStartY = 0f
    private var trackingTopEdgeSwipe = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#12141A")),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#161616")),
        )
        super.onCreate(savedInstanceState)

        applyWindowFullScreen(false)

        requestStartupPermissionsIfNeeded()
        BroAudioBridge.init(this)
        BroSshManager.init(this)
        BroWirelessAdbManager.init(this)
        BroAudioBridge.onRequestMicPermission = { runOnUiThread { requestMicrophonePermissionIfNeeded() } }
        BroSensorBridge.onRequestPermission = { kind -> runOnUiThread { requestSensorPermission(kind) } }
        TerminalHub.onAppExitRequested = { finishAndRemoveTask() }
        startComputeService(intent)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = BroBlack,
                    surface = TopBarBg,
                    primary = AccentOrange,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary,
                )
            ) {
                BroCuHybridTerminalApp(activity = this)
            }
        }
    }

    fun applyWindowFullScreen(fullScreen: Boolean) {
        isFullScreenFlow.value = fullScreen
        if (!fullScreen) {
            topBarRevealedFlow.value = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val barTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.captionBar()
        if (fullScreen) {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            controller.hide(barTypes)
        } else {
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            controller.show(barTypes)
        }
        window.decorView.requestApplyInsets()
    }

    fun revealTopBar() {
        topBarRevealedFlow.value = true
        topBarTouchTickFlow.value = System.currentTimeMillis()
    }

    override fun onResume() {
        super.onResume()
        applyWindowFullScreen(isFullScreenFlow.value)
        TerminalHub.ensureTabWhenResumed(this)
        BroAudioBridge.refreshDevices(this)
        BroSshManager.refreshStatus(this)
        BroWirelessAdbManager.refreshStatus(this)
        if (BroAudioBridge.hasMicPermission(this)) {
            BroCodeLinuxService.refreshNotification(this)
        }
        if (TerminalHub.isReady.value) {
            if (TerminalHub.completePendingStorageLinkIfPermitted(this)) {
                Toast.makeText(this, "Storage (/sdcard) linked to ~/storage", Toast.LENGTH_SHORT).show()
            } else {
                TerminalHub.syncStorageState(this)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isFullScreenFlow.value) {
            applyWindowFullScreen(true)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val dm = resources.displayMetrics
        val density = dm.density
        val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
        val topSwipeZonePx = 48f * density
        val topBarHeightPx = 56f * density * fontScale
        val swipeTriggerPx = 20f * density

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDownStartX = ev.rawX
                swipeDownStartY = ev.rawY
                trackingTopEdgeSwipe = (ev.rawY <= topSwipeZonePx)
                if (isFullScreenFlow.value && topBarRevealedFlow.value && !isDropdownMenuOpen) {
                    if (ev.rawY <= topBarHeightPx) {
                        topBarTouchTickFlow.value = System.currentTimeMillis()
                    } else {
                        topBarRevealedFlow.value = false
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.rawY - swipeDownStartY
                val dx = abs(ev.rawX - swipeDownStartX)
                if (trackingTopEdgeSwipe && dy >= swipeTriggerPx && dy > dx * 1.1f) {
                    trackingTopEdgeSwipe = false
                    revealTopBar()
                } else if (
                    isFullScreenFlow.value &&
                    topBarRevealedFlow.value &&
                    !isDropdownMenuOpen &&
                    swipeDownStartY <= topBarHeightPx &&
                    dy <= -16f * density
                ) {
                    topBarRevealedFlow.value = false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                trackingTopEdgeSwipe = false
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        TerminalHub.onAppExitRequested = null
        BroAudioBridge.onRequestMicPermission = null
        BroSensorBridge.onRequestPermission = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        BroAudioBridge.refreshDevices(this)
        BroCodeLinuxService.refreshNotification(this)
        if (requestCode == 1001) {
            requestBatteryOptimizationExemptionIfNeeded()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startComputeService(intent)
    }

    private fun startComputeService(incoming: Intent?) {
        @Suppress("UNUSED_VARIABLE")
        val ignored = incoming
        TerminalHub.startBootstrapIfNeeded(this)
        val svcIntent = Intent(this, BroCodeLinuxService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
        } catch (_: Exception) {
            try {
                startService(svcIntent)
            } catch (_: Exception) {}
        }
    }

    private fun requestStartupPermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1001)
        } else {
            requestBatteryOptimizationExemptionIfNeeded()
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemptionIfNeeded() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val prefs = getSharedPreferences("brocu_prefs", Context.MODE_PRIVATE)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            if (!prefs.getBoolean("battery_opt_prompted", false)) {
                prefs.edit().putBoolean("battery_opt_prompted", true).apply()
            }
            return
        }
        if (prefs.getBoolean("battery_opt_prompted", false)) return
        prefs.edit().putBoolean("battery_opt_prompted", true).apply()
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Throwable) {}
        }
    }

    fun requestMicrophonePermissionIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1002)
        } else {
            BroAudioBridge.refreshDevices(this)
            BroCodeLinuxService.refreshNotification(this)
        }
    }

    fun requestSensorPermission(kind: String) {
        val perms = when (kind.lowercase()) {
            "camera" -> arrayOf(Manifest.permission.CAMERA)
            "location" -> arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            "activity" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf(Manifest.permission.ACTIVITY_RECOGNITION)
            } else {
                emptyArray()
            }
            "all" -> buildList {
                add(Manifest.permission.CAMERA)
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(Manifest.permission.ACTIVITY_RECOGNITION)
                }
            }.toTypedArray()
            else -> emptyArray()
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1003)
        } else {
            BroCodeLinuxService.refreshNotification(this)
        }
    }
}

@Composable
private fun BroCuHybridTerminalApp(activity: MainActivity) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("brocu_prefs", Context.MODE_PRIVATE) }

    val isFullScreen by activity.isFullScreenFlow.collectAsState()
    val topBarRevealed by activity.topBarRevealedFlow.collectAsState()
    val topBarTouchTick by activity.topBarTouchTickFlow.collectAsState()

    val isReady by TerminalHub.isReady.collectAsState()
    val statusText by TerminalHub.statusText.collectAsState()
    val errorText by TerminalHub.errorText.collectAsState()
    val tabs by TerminalHub.tabs.collectAsState()
    val activeTabId by TerminalHub.activeTabId.collectAsState()
    val agyInstalled by TerminalHub.agyInstalled.collectAsState()
    val storageLinked by TerminalHub.storageLinked.collectAsState()
    val ctrlLatched by TerminalHub.ctrlLatched.collectAsState()
    val altLatched by TerminalHub.altLatched.collectAsState()
    val activeTheme by TerminalHub.activeTheme.collectAsState()
    val termBgOverrideHex by TerminalHub.termBgOverrideHex.collectAsState()
    val termFgOverrideHex by TerminalHub.termFgOverrideHex.collectAsState()
    val termPromptOverrideHex by TerminalHub.termPromptOverrideHex.collectAsState()

    var textSizePx by remember { mutableIntStateOf(prefs.getInt("font_px", 28)) }
    var keyboardSuggestions by remember { mutableStateOf(prefs.getBoolean("keyboard_suggestions", true)) }
    var uiBorderHex by remember { mutableStateOf(prefs.getString("ui_border_hex", "#FF7A18") ?: "#FF7A18") }
    var syncTextToBorder by remember { mutableStateOf(prefs.getBoolean("ui_sync_colors", true)) }
    var uiTextHex by remember { mutableStateOf(prefs.getString("ui_text_hex", "#FF7A18") ?: "#FF7A18") }
    var uiTransparencyPct by remember {
        mutableIntStateOf(BroColorUtils.clampTransparencyPercent(prefs.getInt("ui_transparency_pct", 0)))
    }
    var colorPickerTarget by remember { mutableStateOf<String?>(null) }
    var terminalViewInstance by remember { mutableStateOf<TerminalView?>(null) }

    val uiTransparentOnly = uiTransparencyPct >= 100
    val uiBgAlpha = remember(uiTransparencyPct) {
        BroColorUtils.transparencyToBgAlpha(uiTransparencyPct)
    }
    val uiBorderColor = remember(uiBorderHex) {
        parseHexColorSafe(uiBorderHex, AccentOrange)
    }
    val uiTextColor = remember(uiTextHex, uiBorderHex, syncTextToBorder) {
        if (syncTextToBorder) uiBorderColor else parseHexColorSafe(uiTextHex, AccentOrange)
    }
    val uiTextMutedColor = remember(uiTextColor) { uiTextColor.copy(alpha = 0.78f) }
    val uiBorderSubtleColor = remember(uiBorderColor) { uiBorderColor.copy(alpha = 0.55f) }

    val effectiveBorderWidth = if (uiTransparentOnly) 0.dp else 1.dp
    val barBgColor = remember(uiTransparentOnly, uiBgAlpha) {
        if (uiTransparentOnly) Color.Transparent else TopBarBg.copy(alpha = uiBgAlpha)
    }
    val chipFillColor = remember(uiTransparentOnly, uiBgAlpha) {
        if (uiTransparentOnly) Color.Transparent else ChipBg.copy(alpha = uiBgAlpha)
    }
    val effectiveBorderColor = remember(uiTransparentOnly, uiBorderColor, uiBgAlpha) {
        if (uiTransparentOnly) Color.Transparent else uiBorderColor.copy(alpha = uiBgAlpha)
    }
    val effectiveBorderSubtle = remember(uiTransparentOnly, uiBorderColor, uiBgAlpha) {
        if (uiTransparentOnly) Color.Transparent else uiBorderColor.copy(alpha = 0.55f * uiBgAlpha)
    }
    val effectiveDividerColor = remember(uiTransparentOnly, uiBorderColor, uiBgAlpha) {
        if (uiTransparentOnly) Color.Transparent else uiBorderColor.copy(alpha = 0.35f * uiBgAlpha)
    }
    val menuBgColor = remember(uiTransparentOnly, uiBgAlpha) {
        if (uiTransparentOnly) Color.Transparent else TopBarBg.copy(alpha = uiBgAlpha)
    }
    val popupBgColor = remember(uiTransparentOnly, uiBgAlpha) {
        val alpha = if (uiTransparentOnly) 0.14f else uiBgAlpha
        TopBarBg.copy(alpha = alpha)
    }
    val dialogColors = remember(
        popupBgColor,
        chipFillColor,
        uiBorderColor,
        uiTextColor,
        uiTextMutedColor,
        effectiveBorderColor,
        effectiveBorderSubtle,
        effectiveDividerColor,
        uiTransparentOnly
    ) {
        BroDialogColors(
            popupBg = popupBgColor,
            chipFill = chipFillColor,
            uiBorder = uiBorderColor,
            uiText = uiTextColor,
            uiTextMuted = uiTextMutedColor,
            effectiveBorder = effectiveBorderColor,
            effectiveBorderSubtle = effectiveBorderSubtle,
            effectiveDivider = effectiveDividerColor,
            transparentOnly = uiTransparentOnly
        )
    }

    fun updateUiTransparencyPct(rawPct: Int) {
        val snapped = BroColorUtils.clampTransparencyPercent(rawPct)
        uiTransparencyPct = snapped
        prefs.edit().putInt("ui_transparency_pct", snapped).apply()
    }

    fun updateUiBorderHex(rawHex: String) {
        val norm = normalizeHexColor(rawHex) ?: return
        uiBorderHex = norm
        prefs.edit().putString("ui_border_hex", norm).apply()
        if (syncTextToBorder) {
            uiTextHex = norm
            prefs.edit().putString("ui_text_hex", norm).apply()
        }
    }

    fun updateUiTextHex(rawHex: String) {
        val norm = normalizeHexColor(rawHex) ?: return
        uiTextHex = norm
        prefs.edit().putString("ui_text_hex", norm).apply()
    }

    fun updateSyncTextToBorder(sync: Boolean) {
        syncTextToBorder = sync
        prefs.edit().putBoolean("ui_sync_colors", sync).apply()
        if (sync) {
            uiTextHex = uiBorderHex
            prefs.edit().putString("ui_text_hex", uiBorderHex).apply()
        }
    }

    fun resetUiStyleDefaults() {
        textSizePx = 28
        terminalViewInstance?.setTextSize(28)
        syncTextToBorder = true
        uiTransparencyPct = 0
        uiBorderHex = "#FF7A18"
        uiTextHex = "#FF7A18"
        prefs.edit()
            .putInt("font_px", 28)
            .putBoolean("ui_sync_colors", true)
            .putInt("ui_transparency_pct", 0)
            .putString("ui_border_hex", "#FF7A18")
            .putString("ui_text_hex", "#FF7A18")
            .apply()
        TerminalHub.setTheme(context, BROCU_THEMES.first())
    }

    var menuExpanded by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showSshDialog by remember { mutableStateOf(false) }
    var showWirelessAdbDialog by remember { mutableStateOf(false) }
    var wadbInitialPortText by remember { mutableStateOf(BroWirelessAdbManager.targetPort.value.toString()) }
    var showUrlsDialog by remember { mutableStateOf(false) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var showResetContainerConfirm by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var detectedUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    var renameTargetTab by remember { mutableStateOf<SessionTab?>(null) }
    var renameInput by remember { mutableStateOf("") }

    val effectiveTermBgHex = termBgOverrideHex ?: activeTheme.bgHex
    val effectiveTermFgHex = termFgOverrideHex ?: activeTheme.fgHex
    val effectiveTermPromptHex = termPromptOverrideHex ?: activeTheme.ansi16.getOrElse(10) { activeTheme.cursorHex }

    val termBgColor = remember(effectiveTermBgHex) {
        parseHexColorSafe(effectiveTermBgHex, BroBlack)
    }

    fun updateFontSize(newPx: Int) {
        val clamped = newPx.coerceIn(14, 48)
        textSizePx = clamped
        prefs.edit().putInt("font_px", clamped).apply()
        terminalViewInstance?.setTextSize(clamped)
    }

    fun pasteClipboard() {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cb?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
        if (!clip.isNullOrEmpty()) {
            TerminalHub.sendToActiveSession(clip)
        }
    }

    // Synchronous SideEffect for attaching active session & applying terminal theme (no coroutine overhead)
    val lastTermSyncKey = remember { arrayOf<Any?>(null) }
    val termSyncKey = listOf(activeTabId, tabs.size, activeTheme.id, termBgOverrideHex, termFgOverrideHex, termPromptOverrideHex, terminalViewInstance)
    SideEffect {
        if (lastTermSyncKey[0] != termSyncKey) {
            lastTermSyncKey[0] = termSyncKey
            val active = TerminalHub.getActiveSession()
            val view = terminalViewInstance
            if (active != null && view != null) {
                try {
                    view.setBackgroundColor(AndroidColor.parseColor(effectiveTermBgHex))
                } catch (_: Exception) {}
                if (view.currentSession !== active) {
                    view.attachSession(active)
                }
                TerminalHub.applyThemeToSession(active, activeTheme)
                view.onScreenUpdated()
            }
        }
    }

    // Synchronous SideEffect syncing dropdown state back to Activity touch interceptor
    val lastMenuExpanded = remember { booleanArrayOf(false) }
    SideEffect {
        activity.isDropdownMenuOpen = menuExpanded
        if (lastMenuExpanded[0] && !menuExpanded && isFullScreen) {
            activity.applyWindowFullScreen(true)
        }
        lastMenuExpanded[0] = menuExpanded
    }

    // Suspending auto-hide timer for floating full-screen top bar
    LaunchedEffect(isFullScreen, topBarRevealed, menuExpanded, topBarTouchTick) {
        if (isFullScreen && topBarRevealed && !menuExpanded) {
            delay(4500L)
            if (!activity.isDropdownMenuOpen && activity.isFullScreenFlow.value) {
                activity.topBarRevealedFlow.value = false
                activity.applyWindowFullScreen(true)
            }
        }
    }

    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    val lastStatusRevealKey = remember { intArrayOf(-1) }
    val fullScreenEnteredAtMs = remember { longArrayOf(0L) }
    val statusRevealKey = if (isFullScreen && statusBarTopPx > 0) 1 else 0
    SideEffect {
        if (lastStatusRevealKey[0] != statusRevealKey) {
            lastStatusRevealKey[0] = statusRevealKey
            val elapsed = System.currentTimeMillis() - fullScreenEnteredAtMs[0]
            if (statusRevealKey == 1 && elapsed > 600L) {
                activity.revealTopBar()
            }
        }
    }

    val topBarContent: @Composable () -> Unit = {
        BroTopBar(
            activity = activity,
            isFullScreen = isFullScreen,
            isReady = isReady,
            tabs = tabs,
            activeTabId = activeTabId,
            storageLinked = storageLinked,
            keyboardSuggestions = keyboardSuggestions,
            menuExpanded = menuExpanded,
            terminalViewInstance = terminalViewInstance,
            barBgColor = barBgColor,
            menuBgColor = menuBgColor,
            uiBorderSubtleColor = uiBorderSubtleColor,
            colors = dialogColors,
            onMenuExpandedChange = { menuExpanded = it },
            onRequestRenameTab = { tab ->
                renameTargetTab = tab
                renameInput = tab.label
            },
            onToggleKeyboardSuggestions = {
                val next = !keyboardSuggestions
                keyboardSuggestions = next
                prefs.edit().putBoolean("keyboard_suggestions", next).apply()
                terminalViewInstance?.let { v ->
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.restartInput(v)
                }
            },
            onOpenThemeDialog = { showThemeDialog = true },
            onOpenAudioDialog = { showAudioDialog = true },
            onOpenSshDialog = { showSshDialog = true },
            onOpenWirelessAdbDialog = { initPort ->
                wadbInitialPortText = initPort
                showWirelessAdbDialog = true
            },
            onOpenRestoreConfirm = { showRestoreConfirm = true },
            onOpenResetConfirm = { showResetContainerConfirm = true },
            onOpenAboutDialog = { showAboutDialog = true }
        )
    }

    val surfaceModifier = if (isFullScreen) {
        Modifier
            .fillMaxSize()
            .background(termBgColor)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .imePadding()
    } else {
        Modifier
            .fillMaxSize()
            .background(termBgColor)
            .windowInsetsPadding(
                WindowInsets.systemBars
                    .union(WindowInsets.displayCutout)
                    .union(WindowInsets.captionBar)
            )
            .imePadding()
    }

    Surface(
        modifier = surfaceModifier,
        color = termBgColor
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isFullScreen) {
                topBarContent()
            }

            // Pure Pitch-Black Terminal Viewport
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(termBgColor)
            ) {
                if (!isReady) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (errorText == null) {
                            CircularProgressIndicator(color = AccentOrange)
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = statusText,
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        } else {
                            Text(
                                text = "Container Error",
                                color = Color(0xFFEF4444),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = errorText ?: "",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Retry Setup",
                                color = Color.Black,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .background(AccentOrange, androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                                    .clickable { TerminalHub.startBootstrapIfNeeded(context) }
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }
                } else {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 3.dp, vertical = 1.dp),
                        factory = { ctx ->
                            TerminalView(ctx, null).apply {
                                setBackgroundColor(AndroidColor.parseColor(effectiveTermBgHex))
                                setTerminalViewClient(
                                    createTerminalViewClient(
                                        context = ctx,
                                        view = this,
                                        getSuggestionsEnabled = { keyboardSuggestions },
                                        getScalePx = { textSizePx },
                                        setScalePx = { newPx -> updateFontSize(newPx) }
                                    )
                                )
                                setOnCreateContextMenuListener { menu, _, _ ->
                                    menu.setHeaderTitle("Terminal Session")
                                    menu.add(0, 1, 0, "Select / Open URL").setOnMenuItemClickListener {
                                        detectedUrls = TerminalHub.extractUrlsFromActiveScreen()
                                        showUrlsDialog = true
                                        true
                                    }
                                    menu.add(0, 2, 0, "Share Transcript").setOnMenuItemClickListener {
                                        val text = TerminalHub.getActiveTranscript()
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, text)
                                        }
                                        context.startActivity(Intent.createChooser(share, "Share Transcript"))
                                        true
                                    }
                                    menu.add(0, 3, 0, "Reset Terminal").setOnMenuItemClickListener {
                                        TerminalHub.resetActiveSession()
                                        true
                                    }
                                }
                                setTextSize(textSizePx)
                                setTypeface(Typeface.MONOSPACE)
                                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                                isFocusable = true
                                isFocusableInTouchMode = true
                                keepScreenOn = true
                                TerminalHub.attachTerminalView(this)
                                terminalViewInstance = this
                                post { requestFocus() }
                            }
                        },
                        update = { view ->
                            TerminalHub.attachTerminalView(view)
                        },
                        onRelease = { view ->
                            try {
                                view.setTerminalCursorBlinkerState(false, false)
                            } catch (_: Throwable) {}
                            if (terminalViewInstance === view) {
                                terminalViewInstance = null
                            }
                        }
                    )
                }

                // Swipe-down floating top bar in Full-Screen mode
                androidx.compose.animation.AnimatedVisibility(
                    visible = isFullScreen && (topBarRevealed || menuExpanded),
                    enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                    exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .zIndex(10f)
                ) {
                    topBarContent()
                }
            }

            // Flat Extra-Keys Matrix (with Full-Screen toggle pinned rightmost)
            if (isReady) {
                BroExtraKeysMatrix(
                    ctrlLatched = ctrlLatched,
                    altLatched = altLatched,
                    isFullScreen = isFullScreen,
                    barBgColor = barBgColor,
                    chipBgColor = chipFillColor,
                    borderColor = effectiveBorderColor,
                    activeBgColor = uiBorderColor,
                    textColor = uiTextColor,
                    transparentOnly = uiTransparentOnly,
                    dividerColor = effectiveDividerColor,
                    onPaste = { pasteClipboard() },
                    onToggleFullScreen = {
                        val nextFull = !isFullScreen
                        if (nextFull) {
                            fullScreenEnteredAtMs[0] = System.currentTimeMillis()
                            activity.topBarRevealedFlow.value = false
                        }
                        activity.applyWindowFullScreen(nextFull)
                    }
                )
            }
        }
    }

    if (showSshDialog) {
        SshServerDialog(
            activity = activity,
            colors = dialogColors,
            onDismiss = { showSshDialog = false }
        )
    }

    if (showWirelessAdbDialog) {
        WirelessAdbDialog(
            activity = activity,
            initialPortText = wadbInitialPortText,
            colors = dialogColors,
            onDismiss = { showWirelessAdbDialog = false }
        )
    }

    renameTargetTab?.let { target ->
        RenameTabDialog(
            target = target,
            renameInput = renameInput,
            onRenameInputChange = { renameInput = it },
            colors = dialogColors,
            onDismiss = { renameTargetTab = null }
        )
    }

    if (showUrlsDialog) {
        DetectedUrlsDialog(
            urls = detectedUrls,
            colors = dialogColors,
            onDismiss = { showUrlsDialog = false }
        )
    }

    if (showThemeDialog) {
        StyleSettingsDialog(
            colors = dialogColors,
            effectiveBorderWidth = effectiveBorderWidth,
            textSizePx = textSizePx,
            uiTransparencyPct = uiTransparencyPct,
            syncTextToBorder = syncTextToBorder,
            uiBorderHex = uiBorderHex,
            uiTextHex = uiTextHex,
            effectiveTermFgHex = effectiveTermFgHex,
            effectiveTermPromptHex = effectiveTermPromptHex,
            effectiveTermBgHex = effectiveTermBgHex,
            termBgColor = termBgColor,
            activeTheme = activeTheme,
            termBgOverrideHex = termBgOverrideHex,
            termFgOverrideHex = termFgOverrideHex,
            termPromptOverrideHex = termPromptOverrideHex,
            onUpdateFontSize = ::updateFontSize,
            onUpdateTransparencyPct = ::updateUiTransparencyPct,
            onUpdateSyncTextToBorder = ::updateSyncTextToBorder,
            onOpenColorPicker = { target -> colorPickerTarget = target },
            onResetDefaults = ::resetUiStyleDefaults,
            onDismiss = { showThemeDialog = false }
        )
    }

    colorPickerTarget?.let { target ->
        val pickerTitle = when (target) {
            "both" -> "Border & Text Color"
            "border" -> "Border Color"
            "text" -> "UI Text Color"
            "term_fg" -> "Terminal Text Color"
            "term_prompt" -> "Prompt & Cursor Color"
            "term_bg" -> "Terminal Background"
            else -> "Pick Color"
        }
        val initialHex = when (target) {
            "text" -> uiTextHex
            "term_fg" -> effectiveTermFgHex
            "term_prompt" -> effectiveTermPromptHex
            "term_bg" -> effectiveTermBgHex
            else -> uiBorderHex
        }
        UnlimitedColorPickerDialog(
            title = pickerTitle,
            initialHex = initialHex,
            popupBgColor = popupBgColor,
            chipBgColor = chipFillColor,
            uiBorderColor = uiBorderColor,
            uiTextColor = uiTextColor,
            uiTextMutedColor = uiTextMutedColor,
            transparentOnly = uiTransparentOnly,
            onDismiss = { colorPickerTarget = null },
            onApply = { chosenHex ->
                when (target) {
                    "both", "border" -> updateUiBorderHex(chosenHex)
                    "text" -> updateUiTextHex(chosenHex)
                    "term_fg" -> TerminalHub.setCustomTerminalColor(context, "fg", chosenHex)
                    "term_prompt" -> TerminalHub.setCustomTerminalColor(context, "prompt", chosenHex)
                    "term_bg" -> TerminalHub.setCustomTerminalColor(context, "bg", chosenHex)
                }
                colorPickerTarget = null
            }
        )
    }

    if (showAudioDialog) {
        AudioRoutingDialog(
            colors = dialogColors,
            onDismiss = { showAudioDialog = false }
        )
    }

    if (showRestoreConfirm) {
        RestoreConfirmDialog(
            colors = dialogColors,
            onDismiss = { showRestoreConfirm = false }
        )
    }

    if (showResetContainerConfirm) {
        ResetContainerDialog(
            colors = dialogColors,
            onDismiss = { showResetContainerConfirm = false }
        )
    }

    if (showAboutDialog) {
        AboutBroCuDialog(
            agyInstalled = agyInstalled,
            colors = dialogColors,
            onDismiss = { showAboutDialog = false }
        )
    }
}
