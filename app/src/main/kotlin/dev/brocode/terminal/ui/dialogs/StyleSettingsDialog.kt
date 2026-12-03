package dev.brocode.terminal.ui.dialogs

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.brocode.terminal.BROCU_THEMES
import dev.brocode.terminal.TerminalHub
import dev.brocode.terminal.TerminalThemePalette
import dev.brocode.terminal.ui.AccentGreen
import dev.brocode.terminal.ui.BroCheckbox
import dev.brocode.terminal.ui.BroDialogColors
import dev.brocode.terminal.ui.ColorPickerTriggerRow
import dev.brocode.terminal.ui.parseHexColorSafe

@Composable
internal fun StyleSettingsDialog(
    colors: BroDialogColors,
    effectiveBorderWidth: Dp,
    textSizePx: Int,
    uiTransparencyPct: Int,
    syncTextToBorder: Boolean,
    uiBorderHex: String,
    uiTextHex: String,
    effectiveTermFgHex: String,
    effectiveTermPromptHex: String,
    effectiveTermBgHex: String,
    termBgColor: Color,
    activeTheme: TerminalThemePalette,
    termBgOverrideHex: String?,
    termFgOverrideHex: String?,
    termPromptOverrideHex: String?,
    onUpdateFontSize: (Int) -> Unit,
    onUpdateTransparencyPct: (Int) -> Unit,
    onUpdateSyncTextToBorder: (Boolean) -> Unit,
    onOpenColorPicker: (String) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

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
                    .heightIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Style & Font",
                    color = colors.uiText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )

                // Live standardized UI preview strip (tabs, +, ESC, ⋮ with live transparency & borders)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(termBgColor)
                        .border(
                            width = if (colors.transparentOnly) 0.dp else 1.dp,
                            color = colors.effectiveBorderSubtle,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Tab1",
                        color = colors.uiText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.chipFill)
                            .border(
                                width = if (colors.transparentOnly) 0.dp else 1.dp,
                                color = colors.effectiveBorder,
                                shape = RoundedCornerShape(5.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                    Text(
                        text = "+",
                        color = colors.uiText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.chipFill)
                            .border(
                                width = if (colors.transparentOnly) 0.dp else 1.dp,
                                color = colors.effectiveBorder,
                                shape = RoundedCornerShape(5.dp)
                            )
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                    Text(
                        text = "ESC",
                        color = colors.uiText,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.chipFill)
                            .border(
                                width = if (colors.transparentOnly) 0.dp else 1.dp,
                                color = colors.effectiveBorder,
                                shape = RoundedCornerShape(5.dp)
                            )
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "⋮",
                        color = if (colors.transparentOnly) colors.uiText else colors.uiBorder,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.chipFill)
                            .border(
                                width = if (colors.transparentOnly) 0.dp else 1.dp,
                                color = colors.effectiveBorder,
                                shape = RoundedCornerShape(5.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                // 1. Font size row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Font Size: ${textSizePx}px", color = colors.uiText, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "A-",
                            color = colors.uiText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.chipFill)
                                .border(effectiveBorderWidth, colors.effectiveBorder, RoundedCornerShape(5.dp))
                                .clickable { onUpdateFontSize(textSizePx - 2) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                        Text(
                            text = "A+",
                            color = colors.uiText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.chipFill)
                                .border(effectiveBorderWidth, colors.effectiveBorder, RoundedCornerShape(5.dp))
                                .clickable { onUpdateFontSize(textSizePx + 2) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                HorizontalDivider(color = colors.effectiveDivider)

                // 2. Compact Transparency Row (0%..100% in steps of 10%; 100% = AMOLED pure text)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Transparency: ${uiTransparencyPct}%",
                        color = colors.uiText,
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "-10%",
                            color = colors.uiText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.chipFill)
                                .border(effectiveBorderWidth, colors.effectiveBorder, RoundedCornerShape(5.dp))
                                .clickable { onUpdateTransparencyPct(uiTransparencyPct - 10) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        Text(
                            text = "+10%",
                            color = colors.uiText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.chipFill)
                                .border(effectiveBorderWidth, colors.effectiveBorder, RoundedCornerShape(5.dp))
                                .clickable { onUpdateTransparencyPct(uiTransparencyPct + 10) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                HorizontalDivider(color = colors.effectiveDivider)

                // 3. Match Text & Border Color toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onUpdateSyncTextToBorder(!syncTextToBorder) }
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BroCheckbox(
                        checked = syncTextToBorder,
                        checkedColor = colors.uiBorder,
                        uncheckedBorderColor = colors.uiTextMuted
                    )
                    Column {
                        Text(
                            text = "Match Text & Border Color",
                            color = colors.uiText,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (syncTextToBorder) "Single unified color ($uiBorderHex)" else "Pick border & text colors separately",
                            color = colors.uiTextMuted,
                            fontSize = 10.5.sp
                        )
                    }
                }

                // 4. Conditional Unlimited Color Picker Row(s) for UI Chrome
                if (syncTextToBorder) {
                    ColorPickerTriggerRow(
                        label = "Border & Text Color",
                        hex = uiBorderHex,
                        swatchColor = colors.uiBorder,
                        chipBg = colors.chipFill,
                        borderColor = colors.effectiveBorder,
                        showBorder = !colors.transparentOnly,
                        textColor = colors.uiText,
                        onClick = { onOpenColorPicker("both") }
                    )
                } else {
                    ColorPickerTriggerRow(
                        label = "Border Color",
                        hex = uiBorderHex,
                        swatchColor = colors.uiBorder,
                        chipBg = colors.chipFill,
                        borderColor = colors.effectiveBorder,
                        showBorder = !colors.transparentOnly,
                        textColor = colors.uiText,
                        onClick = { onOpenColorPicker("border") }
                    )
                    ColorPickerTriggerRow(
                        label = "UI Text Color",
                        hex = uiTextHex,
                        swatchColor = colors.uiText,
                        chipBg = colors.chipFill,
                        borderColor = colors.effectiveBorder,
                        showBorder = !colors.transparentOnly,
                        textColor = colors.uiText,
                        onClick = { onOpenColorPicker("text") }
                    )
                }

                HorizontalDivider(color = colors.effectiveDivider)

                // 5. Terminal Colors
                Text(
                    text = "Terminal Colors",
                    color = colors.uiText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                ColorPickerTriggerRow(
                    label = "Terminal Text",
                    hex = effectiveTermFgHex,
                    swatchColor = parseHexColorSafe(effectiveTermFgHex, Color.White),
                    chipBg = colors.chipFill,
                    borderColor = colors.effectiveBorder,
                    showBorder = !colors.transparentOnly,
                    textColor = colors.uiText,
                    onClick = { onOpenColorPicker("term_fg") }
                )
                ColorPickerTriggerRow(
                    label = "Prompt & Cursor (bro@localhost)",
                    hex = effectiveTermPromptHex,
                    swatchColor = parseHexColorSafe(effectiveTermPromptHex, AccentGreen),
                    chipBg = colors.chipFill,
                    borderColor = colors.effectiveBorder,
                    showBorder = !colors.transparentOnly,
                    textColor = colors.uiText,
                    onClick = { onOpenColorPicker("term_prompt") }
                )
                ColorPickerTriggerRow(
                    label = "Terminal Background",
                    hex = effectiveTermBgHex,
                    swatchColor = termBgColor,
                    chipBg = colors.chipFill,
                    borderColor = colors.effectiveBorder,
                    showBorder = !colors.transparentOnly,
                    textColor = colors.uiText,
                    onClick = { onOpenColorPicker("term_bg") }
                )

                HorizontalDivider(color = colors.effectiveDivider)

                // 6. Terminal Palette Presets (16 ANSI syntax colors)
                Text(
                    text = "Terminal Palette",
                    color = colors.uiText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                for (palette in BROCU_THEMES) {
                    val selected = palette.id == activeTheme.id &&
                        termBgOverrideHex == null &&
                        termFgOverrideHex == null &&
                        termPromptOverrideHex == null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (selected) colors.chipFill else Color.Transparent)
                            .border(
                                effectiveBorderWidth,
                                if (selected) colors.effectiveBorder else colors.effectiveBorderSubtle,
                                RoundedCornerShape(5.dp)
                            )
                            .clickable { TerminalHub.setTheme(context, palette) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(palette.name, color = colors.uiText, fontSize = 12.5.sp)
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(Color(AndroidColor.parseColor(palette.bgHex)))
                                .border(1.dp, colors.uiBorder.copy(alpha = 0.7f), CircleShape)
                        )
                    }
                }

                // Footer: Reset & Done
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Reset",
                        color = colors.uiTextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .clickable(onClick = onResetDefaults)
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                    Text(
                        text = "Done",
                        color = colors.uiText,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.chipFill)
                            .border(effectiveBorderWidth, colors.effectiveBorder, RoundedCornerShape(5.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}
