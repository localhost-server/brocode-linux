package dev.brocode.terminal

import android.content.Context
import android.media.AudioManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Android volume stream controller and pure JVM-testable volume command parser.
 */
object BroVolumeController {
    sealed class ParsedCommand {
        data object QueryAll : ParsedCommand()
        data class QueryStream(val streamName: String, val streamId: Int) : ParsedCommand()
        data class SetStream(val streamName: String, val streamId: Int, val valueToken: String) : ParsedCommand()
        data class InvalidStream(val rawStream: String) : ParsedCommand()
    }

    private val STREAM_ALIASES: Map<String, Pair<String, Int>> = mapOf(
        "music" to ("music" to AudioManager.STREAM_MUSIC),
        "media" to ("music" to AudioManager.STREAM_MUSIC),
        "ring" to ("ring" to AudioManager.STREAM_RING),
        "ringer" to ("ring" to AudioManager.STREAM_RING),
        "notification" to ("notification" to AudioManager.STREAM_NOTIFICATION),
        "notif" to ("notification" to AudioManager.STREAM_NOTIFICATION),
        "alarm" to ("alarm" to AudioManager.STREAM_ALARM),
        "system" to ("system" to AudioManager.STREAM_SYSTEM),
        "sys" to ("system" to AudioManager.STREAM_SYSTEM),
        "call" to ("call" to AudioManager.STREAM_VOICE_CALL),
        "voice" to ("call" to AudioManager.STREAM_VOICE_CALL),
    )

    private val ALL_STREAMS: List<Pair<String, Int>> = listOf(
        "music" to AudioManager.STREAM_MUSIC,
        "ring" to AudioManager.STREAM_RING,
        "notification" to AudioManager.STREAM_NOTIFICATION,
        "alarm" to AudioManager.STREAM_ALARM,
        "system" to AudioManager.STREAM_SYSTEM,
        "call" to AudioManager.STREAM_VOICE_CALL,
    )

    fun parseCommand(bodyStr: String): ParsedCommand {
        val tokens = bodyStr.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ParsedCommand.QueryAll

        val firstLower = tokens[0].lowercase()
        return if (tokens.size == 1) {
            val matchedStream = STREAM_ALIASES[firstLower]
            if (matchedStream != null) {
                ParsedCommand.QueryStream(matchedStream.first, matchedStream.second)
            } else {
                ParsedCommand.SetStream("music", AudioManager.STREAM_MUSIC, firstLower)
            }
        } else {
            val matchedStream = STREAM_ALIASES[firstLower]
                ?: return ParsedCommand.InvalidStream(tokens[0])
            ParsedCommand.SetStream(matchedStream.first, matchedStream.second, tokens[1].lowercase())
        }
    }

    /**
     * Resolves a volume token (`50%`, `+10%`, `-10%`, `+2`, `-2`, `up`, `down`, `mute`, `max`, `0..N`)
     * into a clamped target volume index in `0..maxVol`, or `null` if invalid.
     */
    fun resolveTargetVolume(valueToken: String, currentVol: Int, maxVol: Int): Int? {
        val token = valueToken.trim().lowercase()
        val step10 = max(1, (maxVol * 0.10).roundToInt())
        val raw: Int? = when {
            token == "mute" || token == "silent" || token == "min" -> 0
            token == "max" || token == "full" -> maxVol
            token == "up" || token == "+" -> currentVol + step10
            token == "down" || token == "-" -> currentVol - step10
            token.endsWith("%") -> {
                val numStr = token.dropLast(1)
                val isRel = numStr.startsWith("+") || numStr.startsWith("-")
                val pctVal = numStr.toDoubleOrNull()
                if (pctVal == null) null
                else if (isRel) currentVol + (maxVol * (pctVal / 100.0)).roundToInt()
                else (maxVol * (pctVal / 100.0)).roundToInt()
            }
            token.startsWith("+") || token.startsWith("-") -> {
                val delta = token.toIntOrNull()
                if (delta == null) null else currentVol + delta
            }
            else -> token.toIntOrNull()
        }
        return raw?.coerceIn(0, maxVol)
    }

    fun volumePercent(volume: Int, maxVolume: Int): Int {
        return if (maxVolume > 0) ((volume * 100.0) / maxVolume).roundToInt() else 0
    }

    fun handleGet(context: Context, out: OutputStream) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val arr = JSONArray()
        if (am != null) {
            for ((name, streamId) in ALL_STREAMS) {
                val vol = am.getStreamVolume(streamId)
                val max = am.getStreamMaxVolume(streamId)
                arr.put(
                    JSONObject()
                        .put("stream", name)
                        .put("volume", vol)
                        .put("max_volume", max)
                        .put("percent", volumePercent(vol, max))
                )
            }
        }
        BroBridgeHttpUtil.sendPlainText(out, 200, arr.toString(2) + "\n")
    }

    fun handleSet(context: Context, bodyStr: String, out: OutputStream) {
        when (val cmd = parseCommand(bodyStr)) {
            is ParsedCommand.QueryAll -> {
                handleGet(context, out)
            }
            is ParsedCommand.InvalidStream -> {
                BroBridgeHttpUtil.sendJson(
                    out,
                    400,
                    JSONObject()
                        .put("ok", false)
                        .put(
                            "error",
                            "Unknown stream '${cmd.rawStream}'. Use: music|ring|notification|alarm|system|call"
                        )
                )
            }
            is ParsedCommand.QueryStream -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am == null) {
                    BroBridgeHttpUtil.sendJson(out, 500, JSONObject().put("ok", false).put("error", "AudioManager unavailable"))
                    return
                }
                val vol = am.getStreamVolume(cmd.streamId)
                val max = am.getStreamMaxVolume(cmd.streamId)
                BroBridgeHttpUtil.sendJson(
                    out,
                    200,
                    JSONObject()
                        .put("ok", true)
                        .put("stream", cmd.streamName)
                        .put("volume", vol)
                        .put("max_volume", max)
                        .put("percent", volumePercent(vol, max))
                )
            }
            is ParsedCommand.SetStream -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am == null) {
                    BroBridgeHttpUtil.sendJson(out, 500, JSONObject().put("ok", false).put("error", "AudioManager unavailable"))
                    return
                }
                val maxVol = am.getStreamMaxVolume(cmd.streamId)
                val curVol = am.getStreamVolume(cmd.streamId)
                val clamped = resolveTargetVolume(cmd.valueToken, curVol, maxVol)
                if (clamped == null) {
                    BroBridgeHttpUtil.sendJson(
                        out,
                        400,
                        JSONObject().put("ok", false).put(
                            "error",
                            "Invalid volume '${cmd.valueToken}'. Usage: bro-volume [music|ring|notification|alarm|system|call] <0..N | 50% | +10% | -10% | +2 | -2 | up | down | mute | max>"
                        )
                    )
                    return
                }
                try {
                    am.setStreamVolume(cmd.streamId, clamped, 0)
                } catch (se: SecurityException) {
                    BroBridgeHttpUtil.sendJson(
                        out,
                        403,
                        JSONObject().put("ok", false).put("error", "Permission denied (Do Not Disturb active?): ${se.message}")
                    )
                    return
                }
                val actual = am.getStreamVolume(cmd.streamId)
                BroBridgeHttpUtil.sendJson(
                    out,
                    200,
                    JSONObject()
                        .put("ok", true)
                        .put("stream", cmd.streamName)
                        .put("volume", actual)
                        .put("max_volume", maxVol)
                        .put("percent", volumePercent(actual, maxVol))
                )
            }
        }
    }
}
