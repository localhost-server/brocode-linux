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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.brocode.terminal.BroSshManager
import dev.brocode.terminal.ui.BroDialogColors

@Composable
internal fun SshServerDialog(
    activity: Activity,
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sshRunning by BroSshManager.running.collectAsState()
    val sshBusy by BroSshManager.busy.collectAsState()
    val sshWifiIp by BroSshManager.wifiIp.collectAsState()
    val sshPassword by BroSshManager.password.collectAsState()
    val sshMirrorToTabs by BroSshManager.mirrorToTabs.collectAsState()
    val sshStatusMsg by BroSshManager.statusMessage.collectAsState()
    val sshErrorMsg by BroSshManager.errorMessage.collectAsState()

    var editingPassword by remember { mutableStateOf(false) }
    var passwordDraft by remember { mutableStateOf("") }

    fun saveCustomPassword() {
        BroSshManager.setCustomPassword(context, passwordDraft) { ok, msg ->
            activity.runOnUiThread {
                if (ok) {
                    editingPassword = false
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val displayIp = sshWifiIp ?: "<device-wifi-ip>"
    val sshCmd = "ssh -p ${BroSshManager.SSH_PORT} bro@$displayIp"

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SSH Server (Wi-Fi)",
                            color = colors.uiText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = sshStatusMsg,
                            color = if (sshRunning) colors.uiText else colors.uiTextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    if (sshBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = colors.uiBorder
                        )
                    } else {
                        Switch(
                            checked = sshRunning,
                            onCheckedChange = { wantOn ->
                                BroSshManager.setEnabled(context, wantOn) { ok, err ->
                                    activity.runOnUiThread {
                                        if (err != null) {
                                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                if (wantOn && ok) "SSH Server ON (port ${BroSshManager.SSH_PORT})" else "SSH Server OFF",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = colors.uiBorder,
                                uncheckedThumbColor = colors.uiTextMuted,
                                uncheckedTrackColor = colors.chipFill
                            )
                        )
                    }
                }

                if (!sshErrorMsg.isNullOrBlank()) {
                    Text(
                        text = sshErrorMsg ?: "",
                        color = Color(0xFFF87171),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Compact Command Row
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
                        text = sshCmd,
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
                                cb?.setPrimaryClip(ClipData.newPlainText("SSH Command", sshCmd))
                                Toast.makeText(context, "Copied SSH command", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                if (sshWifiIp == null) {
                    Text(
                        text = "Connect to the same Wi-Fi as your PC to get a LAN IP.",
                        color = colors.uiBorder,
                        fontSize = 10.5.sp
                    )
                }

                // Compact Password Row (view, copy, inline edit, or regenerate)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(1.dp, if (editingPassword) colors.uiBorder else colors.effectiveBorderSubtle, RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Pass:",
                        color = colors.uiTextMuted,
                        fontSize = 11.sp
                    )
                    if (editingPassword) {
                        BasicTextField(
                            value = passwordDraft,
                            onValueChange = { if (it.length <= 64) passwordDraft = it },
                            singleLine = true,
                            cursorBrush = SolidColor(colors.uiBorder),
                            textStyle = TextStyle(
                                color = colors.uiText,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { saveCustomPassword() }),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.popupBg)
                                .border(1.dp, colors.effectiveBorder, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                        Text(
                            text = "SAVE",
                            color = Color.Black,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.uiBorder)
                                .clickable { saveCustomPassword() }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                        Text(
                            text = "✕",
                            color = colors.uiTextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { editingPassword = false }
                                .padding(horizontal = 4.dp, vertical = 3.dp)
                        )
                    } else {
                        Text(
                            text = sshPassword.ifBlank { "—" },
                            color = colors.uiText,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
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
                                    cb?.setPrimaryClip(ClipData.newPlainText("SSH Password", sshPassword))
                                    Toast.makeText(context, "Copied SSH password", Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                        Text(
                            text = "EDIT",
                            color = colors.uiText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipFill)
                                .clickable {
                                    passwordDraft = sshPassword
                                    editingPassword = true
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                        Text(
                            text = "NEW",
                            color = colors.uiText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipFill)
                                .clickable {
                                    BroSshManager.regeneratePassword(context) { _, err ->
                                        activity.runOnUiThread {
                                            Toast.makeText(
                                                context,
                                                err ?: "Generated new SSH password",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }

                // Compact Stream-to-Tabs Toggle Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.chipFill)
                        .border(1.dp, colors.effectiveBorderSubtle, RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Stream SSH to Tabs",
                        color = colors.uiText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = sshMirrorToTabs,
                        onCheckedChange = { enabled ->
                            BroSshManager.setMirrorToTabs(context, enabled)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = colors.uiBorder,
                            uncheckedThumbColor = colors.uiTextMuted,
                            uncheckedTrackColor = colors.chipFill
                        )
                    )
                }

                // Compact Footer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Same Wi-Fi · Stops on Exit",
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
