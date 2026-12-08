package dev.brocode.terminal.ui.dialogs

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.brocode.terminal.BroAudioBridge
import dev.brocode.terminal.MainActivity
import dev.brocode.terminal.ui.BroDialogColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Audio routing and live VU-meter modal.
 * Collects high-frequency [BroAudioBridge.micRmsLevel] locally so live voice sessions
 * never trigger root terminal screen recompositions when this dialog is closed.
 */
@Composable
internal fun AudioRoutingDialog(
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioInputs by BroAudioBridge.inputs.collectAsState()
    val audioOutputs by BroAudioBridge.outputs.collectAsState()
    val selectedMicId by BroAudioBridge.selectedMicId.collectAsState()
    val selectedSpeakerId by BroAudioBridge.selectedSpeakerId.collectAsState()
    val micPermissionGranted by BroAudioBridge.micPermissionGranted.collectAsState()
    val activeRoutedMic by BroAudioBridge.activeRoutedMic.collectAsState()
    val activeRoutedSpeaker by BroAudioBridge.activeRoutedSpeaker.collectAsState()
    val micTestActive by BroAudioBridge.micTestActive.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                BroAudioBridge.stopMicTestMonitor()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            BroAudioBridge.stopMicTestMonitor()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.popupBg,
        tonalElevation = 0.dp,
        title = { Text("Audio (Mic & Speakers)", color = colors.uiText, fontSize = 16.sp) },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (micPermissionGranted) "Mic Permission: Granted" else "Mic Permission: Denied",
                                color = if (micPermissionGranted) colors.uiText else colors.uiTextMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (!micPermissionGranted) {
                                TextButton(onClick = {
                                    (context as? MainActivity)?.requestMicrophonePermissionIfNeeded()
                                }) {
                                    Text("Grant", color = colors.uiText, fontSize = 12.sp)
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (micTestActive) "Stop Mic" else "Test Mic",
                                color = if (micTestActive) Color.Black else colors.uiText,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (micTestActive) colors.uiBorder else colors.chipFill)
                                    .border(1.dp, colors.effectiveBorder, RoundedCornerShape(5.dp))
                                    .clickable {
                                        if (micTestActive) {
                                            BroAudioBridge.stopMicTestMonitor()
                                        } else {
                                            BroAudioBridge.startMicTestMonitor(context)
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                            Text(
                                text = "Test Speaker",
                                color = colors.uiText,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(colors.chipFill)
                                    .border(1.dp, colors.effectiveBorder, RoundedCornerShape(5.dp))
                                    .clickable {
                                        scope.launch {
                                            val spk = withContext(Dispatchers.IO) {
                                                BroAudioBridge.playTestChime(context)
                                            }
                                            Toast.makeText(context, "Played chime on $spk", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.chipFill)
                            .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(6.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Live Hardware Routing",
                            color = colors.uiText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Mic now: ${activeRoutedMic ?: "Idle (tap Test Mic or run bro-audio test-mic)"}",
                            color = if (activeRoutedMic != null) colors.uiText else colors.uiTextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        if (activeRoutedMic != null) {
                            MicRmsBar(barColor = colors.uiBorder)
                        }
                        Text(
                            text = "Speaker now: ${activeRoutedSpeaker ?: "Idle"}",
                            color = if (activeRoutedSpeaker != null) colors.uiText else colors.uiTextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                item {
                    HorizontalDivider(color = colors.effectiveDivider)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Microphones (${audioInputs.size} detected)",
                        color = colors.uiTextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                item {
                    val autoSelected = selectedMicId == null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (autoSelected) colors.chipFill else Color.Transparent)
                            .border(1.dp, if (autoSelected) colors.effectiveBorder else colors.effectiveBorderSubtle, RoundedCornerShape(4.dp))
                            .clickable { BroAudioBridge.selectMic(context, null) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Auto (Best connected mic)", color = colors.uiText, fontSize = 12.sp)
                        if (autoSelected) Text("ACTIVE", color = colors.uiText, fontSize = 10.sp)
                    }
                }

                items(
                    items = audioInputs,
                    key = { "mic_${it.id}" },
                    contentType = { "audio_mic" }
                ) { dev ->
                    val selected = selectedMicId == dev.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected) colors.chipFill else Color.Transparent)
                            .border(1.dp, if (selected) colors.effectiveBorder else colors.effectiveBorderSubtle, RoundedCornerShape(4.dp))
                            .clickable { BroAudioBridge.selectMic(context, dev.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.name, color = colors.uiText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("ID #${dev.id} · ${dev.typeLabel}", color = colors.uiTextMuted, fontSize = 10.sp)
                        }
                        if (selected) Text("ACTIVE", color = colors.uiText, fontSize = 10.sp)
                    }
                }

                item {
                    HorizontalDivider(color = colors.effectiveDivider)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Speakers / Outputs (${audioOutputs.size} detected)",
                        color = colors.uiTextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                item {
                    val autoSelected = selectedSpeakerId == null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (autoSelected) colors.chipFill else Color.Transparent)
                            .border(1.dp, if (autoSelected) colors.effectiveBorder else colors.effectiveBorderSubtle, RoundedCornerShape(4.dp))
                            .clickable { BroAudioBridge.selectSpeaker(context, null) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Auto (Best connected speaker)", color = colors.uiText, fontSize = 12.sp)
                        if (autoSelected) Text("ACTIVE", color = colors.uiText, fontSize = 10.sp)
                    }
                }

                items(
                    items = audioOutputs,
                    key = { "spk_${it.id}" },
                    contentType = { "audio_speaker" }
                ) { dev ->
                    val selected = selectedSpeakerId == dev.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected) colors.chipFill else Color.Transparent)
                            .border(1.dp, if (selected) colors.effectiveBorder else colors.effectiveBorderSubtle, RoundedCornerShape(4.dp))
                            .clickable { BroAudioBridge.selectSpeaker(context, dev.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.name, color = colors.uiText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("ID #${dev.id} · ${dev.typeLabel}", color = colors.uiTextMuted, fontSize = 10.sp)
                        }
                        if (selected) Text("ACTIVE", color = colors.uiText, fontSize = 10.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = colors.uiText)
            }
        },
        dismissButton = {
            TextButton(onClick = { BroAudioBridge.refreshDevices(context) }) {
                Text("Refresh", color = colors.uiTextMuted)
            }
        }
    )
}

@Composable
private fun MicRmsBar(barColor: Color) {
    val micRmsLevel by BroAudioBridge.micRmsLevel.collectAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0xFF262B36))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(micRmsLevel.coerceIn(0.03f, 1f))
                .fillMaxHeight()
                .background(barColor)
        )
    }
}
