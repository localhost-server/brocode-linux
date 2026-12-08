package dev.brocode.terminal.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

@Composable
internal fun BroCheckbox(
    checked: Boolean,
    checkedColor: Color,
    uncheckedBorderColor: Color,
) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (checked) checkedColor else Color.Transparent)
            .border(
                width = 1.5.dp,
                color = if (checked) checkedColor else uncheckedBorderColor,
                shape = RoundedCornerShape(4.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Canvas(modifier = Modifier.size(11.dp)) {
                val stroke = 2.dp.toPx()
                drawLine(
                    color = Color.Black,
                    start = Offset(size.width * 0.14f, size.height * 0.52f),
                    end = Offset(size.width * 0.42f, size.height * 0.80f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = Color.Black,
                    start = Offset(size.width * 0.42f, size.height * 0.80f),
                    end = Offset(size.width * 0.88f, size.height * 0.22f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

@Composable
internal fun ColorPickerTriggerRow(
    label: String,
    hex: String,
    swatchColor: Color,
    chipBg: Color,
    borderColor: Color,
    showBorder: Boolean,
    textColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(7.dp))
            .background(chipBg)
            .border(
                width = if (showBorder) 1.dp else 0.dp,
                color = if (showBorder) borderColor else Color.Transparent,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = hex,
                color = textColor.copy(alpha = 0.82f),
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace
            )
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(swatchColor)
                    .border(1.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(5.dp))
            )
        }
    }
}

@Composable
internal fun UnlimitedColorPickerDialog(
    title: String,
    initialHex: String,
    popupBgColor: Color,
    chipBgColor: Color,
    uiBorderColor: Color,
    uiTextColor: Color,
    uiTextMutedColor: Color,
    transparentOnly: Boolean,
    onDismiss: () -> Unit,
    onApply: (String) -> Unit,
) {
    val initHsv = remember(initialHex) {
        val out = FloatArray(3)
        val c = try {
            AndroidColor.parseColor(normalizeHexColor(initialHex) ?: "#FF7A18")
        } catch (_: Exception) {
            AndroidColor.parseColor("#FF7A18")
        }
        AndroidColor.colorToHSV(c, out)
        out
    }
    var hue by remember { mutableFloatStateOf(initHsv[0]) }
    var sat by remember { mutableFloatStateOf(initHsv[1]) }
    var value by remember { mutableFloatStateOf(initHsv[2]) }
    var hexInput by remember { mutableStateOf(hsvToHex(initHsv[0], initHsv[1], initHsv[2])) }

    val currentColor = Color.hsv(hue.coerceIn(0f, 360f), sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
    val huePureColor = Color.hsv(hue.coerceIn(0f, 360f), 1f, 1f)

    fun syncHexFromHsv() {
        hexInput = hsvToHex(hue, sat, value)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 350.dp)
                .border(
                    width = if (transparentOnly) 0.dp else 1.dp,
                    color = uiBorderColor.copy(alpha = 0.8f),
                    shape = RoundedCornerShape(12.dp)
                ),
            shape = RoundedCornerShape(12.dp),
            color = popupBgColor.copy(alpha = popupBgColor.alpha.coerceAtLeast(0.88f)),
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title,
                    color = uiTextColor,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold
                )

                // 2D Saturation (X) x Brightness (Y) Square — cached brushes via drawWithCache
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(185.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, uiBorderColor.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .pointerInput(Unit) {
                            detectTapGestures { pos ->
                                sat = (pos.x / size.width.toFloat()).coerceIn(0f, 1f)
                                value = (1f - (pos.y / size.height.toFloat())).coerceIn(0f, 1f)
                                syncHexFromHsv()
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                sat = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                value = (1f - (change.position.y / size.height.toFloat())).coerceIn(0f, 1f)
                                syncHexFromHsv()
                            }
                        }
                        .drawWithCache {
                            val satBrush = Brush.horizontalGradient(
                                colors = listOf(Color.White, Color.Transparent)
                            )
                            val valBrush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black)
                            )
                            val outerStroke = Stroke(width = 2.5.dp.toPx(), join = StrokeJoin.Round)
                            val innerStroke = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round)
                            val outerRadius = 9.dp.toPx()
                            val innerRadius = 7.dp.toPx()
                            onDrawBehind {
                                drawRect(color = huePureColor)
                                drawRect(brush = satBrush)
                                drawRect(brush = valBrush)
                                val cx = (sat * size.width).coerceIn(0f, size.width)
                                val cy = ((1f - value) * size.height).coerceIn(0f, size.height)
                                val center = Offset(cx, cy)
                                drawCircle(
                                    color = Color.Black,
                                    radius = outerRadius,
                                    center = center,
                                    style = outerStroke
                                )
                                drawCircle(
                                    color = Color.White,
                                    radius = innerRadius,
                                    center = center,
                                    style = innerStroke
                                )
                            }
                        }
                )

                // 360-degree Rainbow Hue Bar — cached rainbow gradient via drawWithCache
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .border(1.dp, uiBorderColor.copy(alpha = 0.55f), RoundedCornerShape(13.dp))
                        .pointerInput(Unit) {
                            detectTapGestures { pos ->
                                hue = ((pos.x / size.width.toFloat()).coerceIn(0f, 1f)) * 360f
                                syncHexFromHsv()
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                hue = ((change.position.x / size.width.toFloat()).coerceIn(0f, 1f)) * 360f
                                syncHexFromHsv()
                            }
                        }
                        .drawWithCache {
                            val rainbowBrush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color(0xFFFF0000),
                                    Color(0xFFFFFF00),
                                    Color(0xFF00FF00),
                                    Color(0xFF00FFFF),
                                    Color(0xFF0000FF),
                                    Color(0xFFFF00FF),
                                    Color(0xFFFF0000)
                                )
                            )
                            val outerStroke = Stroke(width = 2.5.dp.toPx())
                            val innerStroke = Stroke(width = 2.dp.toPx())
                            val outerRadius = 10.dp.toPx()
                            val innerRadius = 8.dp.toPx()
                            val edgeInset = 6.dp.toPx()
                            onDrawBehind {
                                drawRect(brush = rainbowBrush)
                                val hx = ((hue / 360f) * size.width).coerceIn(edgeInset, size.width - edgeInset)
                                val center = Offset(hx, size.height / 2f)
                                drawCircle(
                                    color = Color.Black,
                                    radius = outerRadius,
                                    center = center,
                                    style = outerStroke
                                )
                                drawCircle(
                                    color = Color.White,
                                    radius = innerRadius,
                                    center = center,
                                    style = innerStroke
                                )
                            }
                        }
                )

                // Live color preview swatch + editable #RRGGBB hex field
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(currentColor)
                            .border(1.5.dp, Color.White.copy(alpha = 0.75f), RoundedCornerShape(7.dp))
                    )
                    BasicTextField(
                        value = hexInput,
                        onValueChange = { raw ->
                            if (raw.length <= 7) {
                                hexInput = raw
                                val norm = normalizeHexColor(raw)
                                if (norm != null) {
                                    val arr = FloatArray(3)
                                    AndroidColor.colorToHSV(AndroidColor.parseColor(norm), arr)
                                    hue = arr[0]
                                    sat = arr[1]
                                    value = arr[2]
                                }
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = uiTextColor,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        cursorBrush = SolidColor(currentColor),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(chipBgColor)
                            .border(1.dp, uiBorderColor.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }

                // Footer: Cancel & Apply
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Cancel",
                        color = uiTextMutedColor,
                        fontSize = 12.5.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val applyTextColor = if (currentColor.luminance() > 0.35f) Color.Black else Color.White
                    Text(
                        text = "Apply",
                        color = applyTextColor,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(currentColor)
                            .border(1.dp, uiBorderColor.copy(alpha = 0.6f), RoundedCornerShape(5.dp))
                            .clickable { onApply(hsvToHex(hue, sat, value)) }
                            .padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}
