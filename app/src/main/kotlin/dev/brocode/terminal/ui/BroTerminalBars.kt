package dev.brocode.terminal.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.brocode.terminal.TerminalHub
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun TopActionPill(
    text: String,
    bgColor: Color,
    borderColor: Color,
    textColor: Color,
    showBorder: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .border(
                width = if (showBorder) 1.dp else 0.dp,
                color = if (showBorder) borderColor else Color.Transparent,
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/**
 * Returns the standard xterm-256color escape sequence for function keys F1–F10
 * (including xterm modifier parameter when CTRL and/or ALT is latched).
 */
internal fun functionKeySequence(fNum: Int, ctrl: Boolean = false, alt: Boolean = false): String {
    val mod = 1 + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
    return when (fNum) {
        1 -> if (mod == 1) "\u001bOP" else "\u001b[1;${mod}P"
        2 -> if (mod == 1) "\u001bOQ" else "\u001b[1;${mod}Q"
        3 -> if (mod == 1) "\u001bOR" else "\u001b[1;${mod}R"
        4 -> if (mod == 1) "\u001bOS" else "\u001b[1;${mod}S"
        5 -> if (mod == 1) "\u001b[15~" else "\u001b[15;${mod}~"
        6 -> if (mod == 1) "\u001b[17~" else "\u001b[17;${mod}~"
        7 -> if (mod == 1) "\u001b[18~" else "\u001b[18;${mod}~"
        8 -> if (mod == 1) "\u001b[19~" else "\u001b[19;${mod}~"
        9 -> if (mod == 1) "\u001b[20~" else "\u001b[20;${mod}~"
        10 -> if (mod == 1) "\u001b[21~" else "\u001b[21;${mod}~"
        else -> ""
    }
}

@Composable
internal fun BroExtraKeysMatrix(
    ctrlLatched: Boolean,
    altLatched: Boolean,
    isFullScreen: Boolean,
    barBgColor: Color,
    chipBgColor: Color,
    borderColor: Color,
    activeBgColor: Color,
    textColor: Color,
    transparentOnly: Boolean,
    dividerColor: Color,
    onPaste: () -> Unit,
    onToggleFullScreen: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(color = dividerColor, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(barBgColor)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KeyChip("ESC", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b") }
                KeyChip("TAB", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\t") }
                KeyChip("CTRL", active = ctrlLatched, chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.toggleCtrl() }
                KeyChip("ALT", active = altLatched, chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.toggleAlt() }
                KeyChip("^C", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u0003") }
                KeyChip("^D", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u0004") }
                KeyChip("^L", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u000c") }
                KeyChip("/", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("/") }
                KeyChip("-", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("-") }
                KeyChip("|", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("|") }
                KeyChip("~", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("~") }
                RepeatableKeyChip("←", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b[D") }
                RepeatableKeyChip("↓", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b[B") }
                RepeatableKeyChip("↑", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b[A") }
                RepeatableKeyChip("→", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b[C") }
                RepeatableKeyChip("BKSP", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u007f") }
                KeyChip("HOME", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b[H") }
                KeyChip("END", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\u001b[F") }
                KeyChip("PASTE", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly, onClick = onPaste)
                KeyChip("ENTER", chipBgColor = chipBgColor, borderColor = borderColor, activeBgColor = activeBgColor, textColor = textColor, transparentOnly = transparentOnly) { TerminalHub.sendToActiveSession("\r") }
                for (fNum in 1..10) {
                    KeyChip(
                        label = "F$fNum",
                        chipBgColor = chipBgColor,
                        borderColor = borderColor,
                        activeBgColor = activeBgColor,
                        textColor = textColor,
                        transparentOnly = transparentOnly,
                    ) {
                        val ctrl = TerminalHub.consumeCtrl()
                        val alt = TerminalHub.consumeAlt()
                        TerminalHub.sendToActiveSession(functionKeySequence(fNum, ctrl = ctrl, alt = alt))
                    }
                }
            }
            if (!transparentOnly) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 5.dp)
                        .width(1.dp)
                        .height(22.dp)
                        .background(borderColor.copy(alpha = 0.45f))
                )
            } else {
                Spacer(modifier = Modifier.width(6.dp))
            }
            FullScreenToggleChip(
                isFullScreen = isFullScreen,
                chipBgColor = chipBgColor,
                borderColor = borderColor,
                activeBgColor = activeBgColor,
                iconColor = textColor,
                transparentOnly = transparentOnly,
                onClick = onToggleFullScreen
            )
        }
    }
}

@Composable
internal fun FullScreenToggleChip(
    isFullScreen: Boolean,
    chipBgColor: Color,
    borderColor: Color,
    activeBgColor: Color,
    iconColor: Color,
    transparentOnly: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .semantics {
                contentDescription = if (isFullScreen) "Exit full screen" else "Enter full screen"
            }
            .clip(RoundedCornerShape(5.dp))
            .background(if (isFullScreen && !transparentOnly) activeBgColor else chipBgColor)
            .border(
                width = if (transparentOnly) 0.dp else 1.dp,
                color = if (transparentOnly) Color.Transparent else borderColor,
                shape = RoundedCornerShape(5.dp)
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val w = size.width
            val h = size.height
            val arm = w * 0.32f
            val stroke = 1.8.dp.toPx()
            val c = if (isFullScreen && !transparentOnly) Color.Black else iconColor
            if (!isFullScreen) {
                drawLine(c, Offset(0f, arm), Offset(0f, 0f), stroke, StrokeCap.Round)
                drawLine(c, Offset(0f, 0f), Offset(arm, 0f), stroke, StrokeCap.Round)
                drawLine(c, Offset(w - arm, 0f), Offset(w, 0f), stroke, StrokeCap.Round)
                drawLine(c, Offset(w, 0f), Offset(w, arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(0f, h - arm), Offset(0f, h), stroke, StrokeCap.Round)
                drawLine(c, Offset(0f, h), Offset(arm, h), stroke, StrokeCap.Round)
                drawLine(c, Offset(w - arm, h), Offset(w, h), stroke, StrokeCap.Round)
                drawLine(c, Offset(w, h - arm), Offset(w, h), stroke, StrokeCap.Round)
            } else {
                drawLine(c, Offset(0f, arm), Offset(arm, arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(arm, 0f), Offset(arm, arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(w - arm, 0f), Offset(w - arm, arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(w - arm, arm), Offset(w, arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(0f, h - arm), Offset(arm, h - arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(arm, h - arm), Offset(arm, h), stroke, StrokeCap.Round)
                drawLine(c, Offset(w - arm, h - arm), Offset(w, h - arm), stroke, StrokeCap.Round)
                drawLine(c, Offset(w - arm, h - arm), Offset(w - arm, h), stroke, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun KeyChip(
    label: String,
    active: Boolean = false,
    chipBgColor: Color,
    borderColor: Color,
    activeBgColor: Color,
    textColor: Color,
    transparentOnly: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (active) activeBgColor else chipBgColor)
            .border(
                width = if (transparentOnly && !active) 0.dp else 1.dp,
                color = if (transparentOnly && !active) Color.Transparent else borderColor.copy(alpha = if (active) 1f else 0.72f),
                shape = RoundedCornerShape(5.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (active) Color.Black else textColor,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
internal fun RepeatableKeyChip(
    label: String,
    chipBgColor: Color,
    borderColor: Color,
    activeBgColor: Color,
    textColor: Color,
    transparentOnly: Boolean,
    onTrigger: () -> Unit,
) {
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    var pressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (pressed) activeBgColor else chipBgColor)
            .border(
                width = if (transparentOnly && !pressed) 0.dp else 1.dp,
                color = if (transparentOnly && !pressed) Color.Transparent else borderColor.copy(alpha = if (pressed) 1f else 0.72f),
                shape = RoundedCornerShape(5.dp)
            )
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        var repeated = false
                        val job = launch {
                            delay(340L)
                            repeated = true
                            currentOnTrigger()
                            while (true) {
                                delay(55L)
                                currentOnTrigger()
                            }
                        }
                        val up = waitForUpOrCancellation()
                        job.cancel()
                        pressed = false
                        // Only trigger single press if gesture finished as an uncancelled UP (not a horizontal bar scroll)
                        if (up != null && !up.isConsumed && !repeated && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                            currentOnTrigger()
                        }
                    }
                }
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (pressed) Color.Black else textColor,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
    }
}
