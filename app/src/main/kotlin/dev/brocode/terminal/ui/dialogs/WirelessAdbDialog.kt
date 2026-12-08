package dev.brocode.terminal.ui.dialogs

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.brocode.terminal.BroWirelessAdbManager
import dev.brocode.terminal.ui.BroDialogColors
import kotlinx.coroutines.delay

@Composable
internal fun WirelessAdbDialog(
    activity: Activity,
    initialPortText: String,
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val wadbTargetPort by BroWirelessAdbManager.targetPort.collectAsState()
    val wadbConnectPort by BroWirelessAdbManager.connectPort.collectAsState()
    val wadbPairingPort by BroWirelessAdbManager.pairingPort.collectAsState()
    val wadbFixedOpen by BroWirelessAdbManager.fixedPortOpen.collectAsState()
    val wadbActiveFixedPort by BroWirelessAdbManager.activeFixedPort.collectAsState()
    val wadbPaired by BroWirelessAdbManager.paired.collectAsState()
    val wadbPairingMode by BroWirelessAdbManager.pairingMode.collectAsState()
    val wadbBusy by BroWirelessAdbManager.busy.collectAsState()
    val wadbWifiIp by BroWirelessAdbManager.wifiIp.collectAsState()
    val wadbStatusMsg by BroWirelessAdbManager.statusMessage.collectAsState()
    val wadbErrorMsg by BroWirelessAdbManager.errorMessage.collectAsState()

    var wadbPortInput by remember { mutableStateOf(initialPortText) }
    var wadbPairCodeInput by remember { mutableStateOf("") }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(Unit) {
        BroWirelessAdbManager.startDiscovery(context)
        onDispose {
            BroWirelessAdbManager.stopDiscovery(keepIfPairing = true)
        }
    }
    LaunchedEffect(lifecycleOwner) {
        while (true) {
            delay(3000L)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                BroWirelessAdbManager.refreshStatus(context)
            }
        }
    }

    val parsedPort = wadbPortInput.toIntOrNull()?.takeIf { it in 1025..65535 } ?: wadbTargetPort
    val displayPort = if (wadbPortInput.isNotBlank()) parsedPort else (wadbActiveFixedPort ?: wadbTargetPort)
    val adbConnectCmd = "adb connect ${wadbWifiIp ?: "<device-wifi-ip>"}:$displayPort"

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 370.dp)
                .border(
                    width = if (colors.transparentOnly) 0.dp else 1.dp,
                    color = colors.effectiveBorder.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(12.dp)
                ),
            shape = RoundedCornerShape(12.dp),
            color = colors.popupBg,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header + Dev Opts shortcut
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Wireless ADB",
                            color = colors.uiText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = wadbStatusMsg,
                            color = when {
                                wadbFixedOpen -> colors.uiText
                                wadbConnectPort != null || wadbPairingPort != null -> colors.uiText
                                else -> colors.uiTextMuted
                            },
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    if (wadbBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.uiBorder
                        )
                    } else {
                        Text(
                            text = "DEV OPTS",
                            color = colors.uiText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.chipFill)
                                .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(5.dp))
                                .clickable { BroWirelessAdbManager.openDeveloperOptions(context) }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        )
                    }
                }

                if (!wadbErrorMsg.isNullOrBlank()) {
                    Text(
                        text = wadbErrorMsg ?: "",
                        color = Color(0xFFF87171),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Auto-detected Wireless debugging + Fixed port status strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (wadbConnectPort != null) "Wireless dbg: :$wadbConnectPort" else "Wireless dbg: Off",
                        color = if (wadbConnectPort != null) colors.uiText else colors.uiTextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    val rightText = when {
                        wadbPairingPort != null -> "Pairing: :$wadbPairingPort"
                        wadbFixedOpen -> "Fixed: :${wadbActiveFixedPort ?: wadbTargetPort}"
                        else -> "Pairing: —"
                    }
                    val rightColor = when {
                        wadbPairingPort != null -> colors.uiText
                        wadbFixedOpen -> colors.uiText
                        else -> colors.uiTextMuted
                    }
                    Text(
                        text = rightText,
                        color = rightColor,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Fixed Port + 1-Tap Restart Port (tcpip)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "Port:", color = colors.uiTextMuted, fontSize = 11.sp)
                    Box(
                        modifier = Modifier
                            .width(66.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.chipFill)
                            .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(4.dp))
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        BasicTextField(
                            value = wadbPortInput,
                            onValueChange = { v ->
                                wadbPortInput = v.filter { it.isDigit() }.take(5)
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = TextStyle(
                                color = colors.uiText,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            cursorBrush = SolidColor(colors.uiBorder),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = if (wadbBusy) "Working…" else "Restart Port",
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (wadbBusy) colors.uiTextMuted else colors.uiBorder)
                            .clickable(enabled = !wadbBusy) {
                                BroWirelessAdbManager.restartOnFixedPort(context, parsedPort) { _, msg ->
                                    activity.runOnUiThread {
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                // PC adb connect command + COPY
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = adbConnectCmd,
                        color = colors.uiText,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "COPY",
                        color = colors.uiBorder,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.chipFill)
                            .clickable {
                                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cb?.setPrimaryClip(ClipData.newPlainText("ADB Command", adbConnectCmd))
                                Toast.makeText(context, "Copied ADB command", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                // One-Time Pairing Row (notification reply OR split-screen inline code)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (wadbPairingPort != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipFill)
                                .border(1.dp, colors.effectiveBorder, RoundedCornerShape(4.dp))
                                .padding(horizontal = 7.dp, vertical = 5.dp)
                        ) {
                            if (wadbPairCodeInput.isEmpty()) {
                                Text("6-digit code", color = colors.uiTextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            BasicTextField(
                                value = wadbPairCodeInput,
                                onValueChange = { wadbPairCodeInput = it.filter { c -> c.isDigit() }.take(6) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = TextStyle(
                                    color = colors.uiText,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                cursorBrush = SolidColor(colors.uiBorder),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Text(
                            text = "PAIR",
                            color = Color.Black,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.uiBorder)
                                .clickable(enabled = !wadbBusy) {
                                    BroWirelessAdbManager.pairWithCode(context, wadbPairingPort, wadbPairCodeInput) { ok, msg ->
                                        activity.runOnUiThread {
                                            if (ok) wadbPairCodeInput = ""
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    } else {
                        val pairHintText = when {
                            wadbPairingMode -> "Listening for pairing…"
                            wadbPaired -> "Paired · Re-pair if revoked"
                            else -> "First-time setup?"
                        }
                        val pairHintColor = when {
                            wadbPairingMode -> colors.uiText
                            wadbPaired -> colors.uiText
                            else -> colors.uiTextMuted
                        }
                        val pairBtnText = when {
                            wadbPairingMode -> "STOP"
                            wadbPaired -> "RE-PAIR"
                            else -> "PAIR"
                        }
                        val pairBtnColor = if (wadbPairingMode) Color(0xFFF87171) else colors.uiText
                        Text(
                            text = pairHintText,
                            color = pairHintColor,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = pairBtnText,
                            color = pairBtnColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipFill)
                                .clickable {
                                    if (wadbPairingMode) {
                                        BroWirelessAdbManager.cancelPairingFlow(context)
                                    } else {
                                        BroWirelessAdbManager.startPairingFlow(context)
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }

                // Footer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Zero USB cable · Same Wi-Fi",
                        color = colors.uiTextMuted,
                        fontSize = 10.5.sp
                    )
                    Text(
                        text = "Close",
                        color = colors.uiBorder,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}
