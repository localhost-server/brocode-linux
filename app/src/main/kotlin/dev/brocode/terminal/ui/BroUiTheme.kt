package dev.brocode.terminal.ui

import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color

internal val BroBlack = Color(0xFF000000)
internal val TopBarBg = Color(0xFF12141A)
internal val ChipBg = Color(0xFF1C2029)
internal val BorderSubtle = Color(0xFF2B313F)
internal val AccentOrange = Color(0xFFFF7A18)
internal val AccentGreen = Color(0xFF22C55E)
internal val TextPrimary = Color(0xFFFFFFFF)
internal val TextMuted = Color(0xFF9CA3AF)

/**
 * Resolved color tokens shared by BroCU top chrome and modal dialogs.
 */
internal data class BroDialogColors(
    val popupBg: Color,
    val chipFill: Color,
    val uiBorder: Color,
    val uiText: Color,
    val uiTextMuted: Color,
    val effectiveBorder: Color,
    val effectiveBorderSubtle: Color,
    val effectiveDivider: Color,
    val transparentOnly: Boolean,
)

/**
 * Pure color and transparency helpers used across the BroCU UI and verified by JVM unit tests.
 */
object BroColorUtils {
    fun normalizeHexColor(raw: String): String? {
        val clean = raw.trim().removePrefix("#").uppercase()
        if (clean.length != 6) return null
        if (!clean.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return "#$clean"
    }

    fun clampTransparencyPercent(percent: Int): Int {
        val rounded = ((percent + 5) / 10) * 10
        return rounded.coerceIn(0, 100)
    }

    fun transparencyToBgAlpha(transparencyPercent: Int): Float {
        return (100 - transparencyPercent.coerceIn(0, 100)) / 100f
    }

    /**
     * Pure JVM HSV (hue 0..360, sat 0..1, value 0..1) -> "#RRGGBB" conversion.
     */
    fun hsvToHex(hue: Float, sat: Float, value: Float): String {
        val h = ((hue % 360f) + 360f) % 360f
        val s = sat.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = kotlin.math.round((r1 + m) * 255f).toInt().coerceIn(0, 255)
        val g = kotlin.math.round((g1 + m) * 255f).toInt().coerceIn(0, 255)
        val b = kotlin.math.round((b1 + m) * 255f).toInt().coerceIn(0, 255)
        return String.format("#%02X%02X%02X", r, g, b)
    }
}

internal fun normalizeHexColor(raw: String): String? = BroColorUtils.normalizeHexColor(raw)

internal fun parseHexColorSafe(hex: String, fallback: Color): Color {
    return try {
        val norm = normalizeHexColor(hex) ?: return fallback
        Color(AndroidColor.parseColor(norm))
    } catch (_: Exception) {
        fallback
    }
}

internal fun hsvToHex(hue: Float, sat: Float, value: Float): String = BroColorUtils.hsvToHex(hue, sat, value)
