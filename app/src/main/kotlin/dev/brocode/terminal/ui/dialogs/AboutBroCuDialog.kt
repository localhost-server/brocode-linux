package dev.brocode.terminal.ui.dialogs

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.window.Dialog
import dev.brocode.terminal.BroCodeLinuxService
import dev.brocode.terminal.BroUpdateChecker
import dev.brocode.terminal.TerminalHub
import dev.brocode.terminal.UpdateCheckResult
import dev.brocode.terminal.UpdateState
import dev.brocode.terminal.ui.BroDialogColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AboutBroCuDialog(
    agyInstalled: Boolean,
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val installedVer = remember { BroUpdateChecker.getInstalledVersion(context) }
    var lanIp by remember { mutableStateOf("…") }
    var updateCheck by remember {
        mutableStateOf(
            UpdateCheckResult(
                state = UpdateState.CHECKING,
                message = "Checking GitHub Releases…",
                installedVersion = installedVer
            )
        )
    }
    LaunchedEffect(Unit) {
        val (ip, check) = withContext(Dispatchers.IO) {
            BroCodeLinuxService.getLanIpv4() to BroUpdateChecker.checkLatestRelease(context)
        }
        lanIp = ip
        updateCheck = check
    }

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
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text(
                    text = "About BroCU",
                    color = colors.uiText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "BroCU v$installedVer • Ubuntu 24.04.5 LTS (ARM64)",
                    color = colors.uiText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )

                // Compact GitHub Update Status Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(
                            width = if (colors.transparentOnly) 0.dp else 1.dp,
                            color = colors.effectiveBorder.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(7.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (updateCheck.state == UpdateState.CHECKING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = colors.uiBorder
                        )
                    }
                    Text(
                        text = updateCheck.message,
                        color = colors.uiText,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    if (updateCheck.state == UpdateState.UPDATE_AVAILABLE ||
                        updateCheck.state == UpdateState.REBUILD_AVAILABLE
                    ) {
                        Text(
                            text = "DOWNLOAD",
                            color = Color.Black,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.uiBorder)
                                .clickable {
                                    val url = updateCheck.downloadUrl ?: updateCheck.releaseUrl
                                    try {
                                        TerminalHub.openUrlInBrowser(context, url)
                                    } catch (_: Exception) {}
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    } else if (updateCheck.state != UpdateState.CHECKING) {
                        Text(
                            text = "GITHUB",
                            color = colors.uiText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipFill)
                                .border(
                                    width = if (colors.transparentOnly) 0.dp else 1.dp,
                                    color = colors.effectiveBorder.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(4.dp)
                                )
                                .clickable {
                                    try {
                                        TerminalHub.openUrlInBrowser(context, updateCheck.releaseUrl)
                                    } catch (_: Exception) {}
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }

                Text(
                    text = "Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})\n" +
                        "CPUs: ${Runtime.getRuntime().availableProcessors()} cores • User: bro (sudo enabled)\n" +
                        "LAN IP: $lanIp\n" +
                        "Antigravity CLI (agy): ${if (agyInstalled) "Installed" else "Pending"}",
                    color = colors.uiText,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                HorizontalDivider(color = colors.effectiveDivider)
                Text(
                    text = "Built-in CLI commands:\n" +
                        "pkg, bro-boost, bro-gpu, bro-native, bro-hardware, bro-sensor, bro-camera, bro-location, bro-audio, pw-record/pw-play, arecord/aplay, parec/paplay, pactl, bro-setup-storage, bro-open, bro-torch, bro-clipboard-get/set, bro-toast, bro-notification, bro-battery-status, bro-wifi-connectioninfo, bro-volume, bro-tts-speak, bro-vibrate, bro-share, bro-wake-lock/unlock",
                    color = colors.uiTextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = "Close",
                        color = colors.uiText,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.chipFill)
                            .border(
                                width = if (colors.transparentOnly) 0.dp else 1.dp,
                                color = colors.effectiveBorder,
                                shape = RoundedCornerShape(5.dp)
                            )
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}
