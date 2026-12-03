package dev.brocode.terminal.ui

import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.termux.view.TerminalView
import dev.brocode.terminal.BroAudioBridge
import dev.brocode.terminal.BroCodeLinuxService
import dev.brocode.terminal.BroSshManager
import dev.brocode.terminal.BroWirelessAdbManager
import dev.brocode.terminal.MainActivity
import dev.brocode.terminal.SessionTab
import dev.brocode.terminal.TerminalHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BroTopBar(
    activity: MainActivity,
    isFullScreen: Boolean,
    isReady: Boolean,
    tabs: List<SessionTab>,
    activeTabId: Int,
    storageLinked: Boolean,
    keyboardSuggestions: Boolean,
    menuExpanded: Boolean,
    terminalViewInstance: TerminalView?,
    barBgColor: Color,
    menuBgColor: Color,
    uiBorderSubtleColor: Color,
    colors: BroDialogColors,
    onMenuExpandedChange: (Boolean) -> Unit,
    onRequestRenameTab: (SessionTab) -> Unit,
    onToggleKeyboardSuggestions: () -> Unit,
    onOpenThemeDialog: () -> Unit,
    onOpenAudioDialog: () -> Unit,
    onOpenSshDialog: () -> Unit,
    onOpenWirelessAdbDialog: (initialPort: String) -> Unit,
    onOpenRestoreConfirm: () -> Unit,
    onOpenResetConfirm: () -> Unit,
    onOpenAboutDialog: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(barBgColor)
                .padding(
                    start = 10.dp,
                    end = 10.dp,
                    top = if (isFullScreen) 4.dp else 0.dp,
                    bottom = 4.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (isReady) colors.uiBorder else colors.uiBorder.copy(alpha = 0.45f))
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = "BroCU",
                color = colors.uiText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )

            Spacer(modifier = Modifier.width(12.dp))

            val tabScrollState = rememberScrollState()
            var prevTabCount by remember { mutableIntStateOf(tabs.size) }
            var pendingScrollToEnd by remember { mutableStateOf(false) }
            SideEffect {
                if (tabs.size != prevTabCount) {
                    if (tabs.size > prevTabCount) {
                        pendingScrollToEnd = true
                    }
                    prevTabCount = tabs.size
                }
            }
            LaunchedEffect(pendingScrollToEnd, tabScrollState.maxValue) {
                if (pendingScrollToEnd) {
                    tabScrollState.animateScrollTo(tabScrollState.maxValue)
                    pendingScrollToEnd = false
                }
            }

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isReady) {
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .horizontalScroll(tabScrollState),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (tab in tabs) {
                            val selected = tab.id == activeTabId
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) colors.chipFill else Color.Transparent)
                                    .border(
                                        width = if (colors.transparentOnly) 0.dp else 1.dp,
                                        color = if (selected) colors.effectiveBorder else colors.effectiveBorderSubtle,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .combinedClickable(
                                        onClick = { TerminalHub.selectTab(tab.id) },
                                        onLongClick = { onRequestRenameTab(tab) }
                                    )
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = tab.label,
                                    color = if (selected) colors.uiText else colors.uiTextMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                                if (selected && tabs.size > 1) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "×",
                                        color = colors.uiText,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clickable { TerminalHub.closeTab(tab.id) }
                                            .padding(start = 4.dp, end = 2.dp)
                                    )
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.chipFill)
                            .border(
                                width = if (colors.transparentOnly) 0.dp else 1.dp,
                                color = colors.effectiveBorder,
                                shape = RoundedCornerShape(6.dp)
                            )
                            .clickable { TerminalHub.createNewTab() }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(text = "+", color = colors.uiText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(modifier = Modifier.width(6.dp))
            Box {
                TopActionPill(
                    text = "⋮",
                    bgColor = colors.chipFill,
                    borderColor = colors.effectiveBorder,
                    textColor = if (colors.transparentOnly) colors.uiText else colors.uiBorder,
                    showBorder = !colors.transparentOnly
                ) {
                    val decor = activity.window.decorView
                    val imeOpen = ViewCompat.getRootWindowInsets(decor)
                        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    if (imeOpen) {
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        val targetView = terminalViewInstance ?: decor
                        imm?.hideSoftInputFromWindow(targetView.windowToken, 0)
                        scope.launch {
                            var waited = 0L
                            while (waited < 360L) {
                                delay(25L)
                                waited += 25L
                                val stillOpen = ViewCompat.getRootWindowInsets(decor)
                                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                                if (!stillOpen) break
                            }
                            delay(40L)
                            onMenuExpandedChange(true)
                        }
                    } else {
                        onMenuExpandedChange(true)
                    }
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { onMenuExpandedChange(false) },
                    containerColor = menuBgColor,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    border = if (colors.transparentOnly) null else BorderStroke(
                        1.dp,
                        colors.effectiveBorder.copy(alpha = 0.7f)
                    ),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.widthIn(min = 220.dp, max = 260.dp)
                ) {
                    // Collected strictly inside the open menu so status updates never recompose
                    // the root terminal screen when the menu is closed.
                    BroOverflowMenuContent(
                        storageLinked = storageLinked,
                        keyboardSuggestions = keyboardSuggestions,
                        uiBorderSubtleColor = uiBorderSubtleColor,
                        colors = colors,
                        onDismiss = { onMenuExpandedChange(false) },
                        onToggleKeyboardSuggestions = onToggleKeyboardSuggestions,
                        onOpenThemeDialog = onOpenThemeDialog,
                        onOpenAudioDialog = onOpenAudioDialog,
                        onOpenSshDialog = onOpenSshDialog,
                        onOpenWirelessAdbDialog = onOpenWirelessAdbDialog,
                        onOpenRestoreConfirm = onOpenRestoreConfirm,
                        onOpenResetConfirm = onOpenResetConfirm,
                        onOpenAboutDialog = onOpenAboutDialog
                    )
                }
            }
        }
        HorizontalDivider(color = colors.effectiveDivider, thickness = 1.dp)
    }
}

@Composable
private fun BroOverflowMenuContent(
    storageLinked: Boolean,
    keyboardSuggestions: Boolean,
    uiBorderSubtleColor: Color,
    colors: BroDialogColors,
    onDismiss: () -> Unit,
    onToggleKeyboardSuggestions: () -> Unit,
    onOpenThemeDialog: () -> Unit,
    onOpenAudioDialog: () -> Unit,
    onOpenSshDialog: () -> Unit,
    onOpenWirelessAdbDialog: (initialPort: String) -> Unit,
    onOpenRestoreConfirm: () -> Unit,
    onOpenResetConfirm: () -> Unit,
    onOpenAboutDialog: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioInputs by BroAudioBridge.inputs.collectAsState()
    val audioOutputs by BroAudioBridge.outputs.collectAsState()
    val micPermissionGranted by BroAudioBridge.micPermissionGranted.collectAsState()
    val sshRunning by BroSshManager.running.collectAsState()
    val sshWifiIp by BroSshManager.wifiIp.collectAsState()
    val wadbTargetPort by BroWirelessAdbManager.targetPort.collectAsState()
    val wadbFixedOpen by BroWirelessAdbManager.fixedPortOpen.collectAsState()
    val wadbActiveFixedPort by BroWirelessAdbManager.activeFixedPort.collectAsState()
    val wadbWifiIp by BroWirelessAdbManager.wifiIp.collectAsState()

    CompactMenuItem(onClick = {
        onDismiss()
        onOpenThemeDialog()
    }) {
        Text("Style & Font", color = colors.uiText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    CompactMenuItem(onClick = {
        onDismiss()
        BroAudioBridge.refreshDevices(context)
        onOpenAudioDialog()
    }) {
        MenuStatusDot(active = micPermissionGranted, activeColor = colors.uiBorder, inactiveBorderColor = uiBorderSubtleColor)
        Column {
            Text(
                text = "Audio (Mic & Speakers)",
                color = colors.uiText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 16.sp
            )
            Text(
                text = if (micPermissionGranted) {
                    "${audioInputs.size} mic(s) · ${audioOutputs.size} speaker(s)"
                } else {
                    "Mic permission needed"
                },
                color = colors.uiTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 13.sp
            )
        }
    }
    CompactMenuItem(onClick = {
        onDismiss()
        BroSshManager.refreshStatus(context)
        onOpenSshDialog()
    }) {
        MenuStatusDot(active = sshRunning, activeColor = colors.uiBorder, inactiveBorderColor = uiBorderSubtleColor)
        Column {
            Text(
                text = "SSH Server (Wi-Fi)",
                color = colors.uiText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 16.sp
            )
            Text(
                text = if (sshRunning) {
                    "ON · ${sshWifiIp ?: "port"}:${BroSshManager.SSH_PORT}"
                } else {
                    "OFF · Connect from PC over Wi-Fi"
                },
                color = colors.uiTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 13.sp
            )
        }
    }
    CompactMenuItem(onClick = {
        onDismiss()
        val initPort = (wadbActiveFixedPort ?: wadbTargetPort).toString()
        BroWirelessAdbManager.refreshStatus(context)
        onOpenWirelessAdbDialog(initPort)
    }) {
        MenuStatusDot(active = wadbFixedOpen, activeColor = colors.uiBorder, inactiveBorderColor = uiBorderSubtleColor)
        Column {
            Text(
                text = "Wireless ADB",
                color = colors.uiText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 16.sp
            )
            Text(
                text = if (wadbFixedOpen) {
                    "Active · ${wadbWifiIp ?: "port"}:${wadbActiveFixedPort ?: wadbTargetPort}"
                } else {
                    "Auto-detect & fixed port"
                },
                color = colors.uiTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 13.sp
            )
        }
    }
    CompactMenuItem(onClick = {
        onDismiss()
        onToggleKeyboardSuggestions()
    }) {
        BroCheckbox(
            checked = keyboardSuggestions,
            checkedColor = colors.uiBorder,
            uncheckedBorderColor = colors.uiTextMuted
        )
        Column {
            Text(
                text = "Keyboard Suggestions",
                color = colors.uiText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 16.sp
            )
            Text(
                text = if (keyboardSuggestions) "Gboard suggestions & swipe ON" else "Raw char-by-char mode",
                color = colors.uiTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 13.sp
            )
        }
    }
    CompactMenuItem(onClick = {
        onDismiss()
        val mgr = TerminalHub.getManager(context)
        if (storageLinked) {
            TerminalHub.setStorageLinked(context, false) {
                Toast.makeText(context, "Storage (/sdcard) unlinked & isolated", Toast.LENGTH_SHORT).show()
            }
        } else if (!mgr.hasAllFilesStorageAccess()) {
            TerminalHub.markPendingStorageLink()
            BroCodeLinuxService.openAllFilesAccessSettings(context)
        } else {
            TerminalHub.setStorageLinked(context, true) {
                Toast.makeText(context, "Storage (/sdcard) linked to ~/storage", Toast.LENGTH_SHORT).show()
            }
        }
    }) {
        BroCheckbox(
            checked = storageLinked,
            checkedColor = colors.uiBorder,
            uncheckedBorderColor = colors.uiTextMuted
        )
        Column {
            Text(
                text = "Storage (/sdcard)",
                color = colors.uiText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 16.sp
            )
            Text(
                text = if (storageLinked) "Linked to ~/storage" else "Unlinked (isolated)",
                color = colors.uiTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 13.sp
            )
        }
    }
    HorizontalDivider(
        color = colors.effectiveDivider,
        modifier = Modifier.padding(vertical = 3.dp)
    )
    CompactMenuItem(onClick = {
        onDismiss()
        Toast.makeText(context, "Backing up /home/bro to Downloads...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                TerminalHub.getManager(context).backupHomeToDownloads()
            }
            val msg = res.fold(
                onSuccess = { "Saved /sdcard/Download/$it" },
                onFailure = { "Backup failed: ${it.message}" }
            )
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }) {
        Text("Backup ~/bro", color = colors.uiText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    CompactMenuItem(onClick = {
        onDismiss()
        onOpenRestoreConfirm()
    }) {
        Text("Restore Backup", color = colors.uiText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    CompactMenuItem(onClick = {
        onDismiss()
        onOpenResetConfirm()
    }) {
        Text("Reset Container", color = colors.uiText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    HorizontalDivider(
        color = colors.effectiveDivider,
        modifier = Modifier.padding(vertical = 3.dp)
    )
    CompactMenuItem(onClick = {
        onDismiss()
        onOpenAboutDialog()
    }) {
        Text("About BroCU", color = colors.uiText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    CompactMenuItem(onClick = {
        onDismiss()
        TerminalHub.shutdownAllAndExit(context)
    }) {
        Text("Exit", color = colors.uiText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun CompactMenuItem(
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun MenuStatusDot(
    active: Boolean,
    activeColor: Color,
    inactiveBorderColor: Color,
) {
    Box(
        modifier = Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(if (active) activeColor else Color.Transparent)
            .border(1.dp, if (active) activeColor else inactiveBorderColor, CircleShape)
    )
}
