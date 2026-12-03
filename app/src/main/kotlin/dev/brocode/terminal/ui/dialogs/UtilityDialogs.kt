package dev.brocode.terminal.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.brocode.terminal.SessionTab
import dev.brocode.terminal.TerminalHub
import dev.brocode.terminal.ui.BroDialogColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RenameTabDialog(
    target: SessionTab,
    renameInput: String,
    onRenameInputChange: (String) -> Unit,
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.popupBg,
        tonalElevation = 0.dp,
        title = { Text("Rename Tab", color = colors.uiText, fontSize = 16.sp) },
        text = {
            OutlinedTextField(
                value = renameInput,
                onValueChange = onRenameInputChange,
                singleLine = true,
                label = { Text("Tab name", color = colors.uiTextMuted) }
            )
        },
        confirmButton = {
            TextButton(onClick = {
                TerminalHub.renameTab(target.id, renameInput)
                onDismiss()
            }) {
                Text("Save", color = colors.uiText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.uiTextMuted)
            }
        }
    )
}

@Composable
internal fun DetectedUrlsDialog(
    urls: List<String>,
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.popupBg,
        tonalElevation = 0.dp,
        title = { Text("Select URL", color = colors.uiText, fontSize = 16.sp) },
        text = {
            if (urls.isEmpty()) {
                Text("No URLs found on the terminal screen.", color = colors.uiTextMuted, fontSize = 13.sp)
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(
                        items = urls,
                        key = { idx, url -> "${idx}_$url" },
                        contentType = { _, _ -> "url_row" }
                    ) { _, url ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipFill)
                                .clickable {
                                    onDismiss()
                                    try {
                                        TerminalHub.openUrlInBrowser(context, url)
                                    } catch (_: Exception) {}
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = url,
                                color = colors.uiText,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "COPY",
                                color = colors.uiText,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .clickable {
                                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cb?.setPrimaryClip(ClipData.newPlainText("URL", url))
                                        Toast.makeText(context, "Copied URL", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = colors.uiText)
            }
        }
    )
}

@Composable
internal fun RestoreConfirmDialog(
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.popupBg,
        tonalElevation = 0.dp,
        title = { Text("Restore Latest Backup?", color = colors.uiText, fontSize = 16.sp) },
        text = {
            Text(
                "This will unpack the newest brocu-backup-*.tar.gz from /sdcard/Download into /home/bro.",
                color = colors.uiTextMuted,
                fontSize = 13.sp
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        TerminalHub.getManager(context).restoreLatestFromDownloads()
                    }
                    val msg = res.fold(
                        onSuccess = { "Restored from $it" },
                        onFailure = { "Restore failed: ${it.message}" }
                    )
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }) {
                Text("Restore", color = colors.uiText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.uiTextMuted)
            }
        }
    )
}

@Composable
internal fun ResetContainerDialog(
    colors: BroDialogColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.popupBg,
        tonalElevation = 0.dp,
        title = { Text("Reset Ubuntu Container?", color = colors.uiText, fontSize = 16.sp) },
        text = {
            Text(
                "This wipes the Ubuntu container (/home/bro & installed packages) and sets up a clean Ubuntu 24.04 + agy environment from scratch. Files in /sdcard are untouched.",
                color = colors.uiTextMuted,
                fontSize = 13.sp
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                TerminalHub.factoryResetContainer(context)
            }) {
                Text("Reset Container", color = colors.uiText, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.uiTextMuted)
            }
        }
    )
}
