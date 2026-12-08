package dev.brocode.terminal

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

data class BroAudioDevice(
    val id: Int,
    val name: String,
    val type: Int,
    val typeLabel: String,
    val isInput: Boolean,
    val address: String,
    val sampleRates: List<Int>,
    val channelCounts: List<Int>,
) {
    fun toJson(selected: Boolean): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("type", type)
        .put("typeLabel", typeLabel)
        .put("direction", if (isInput) "input" else "output")
        .put("address", address)
        .put("sampleRates", JSONArray(sampleRates))
        .put("channelCounts", JSONArray(channelCounts))
        .put("selected", selected)
}

object BroAudioBridge {
    private const val TAG = "BroAudioBridge"
    private const val PREFS_NAME = "brocu_prefs"
    private const val KEY_MIC_ID = "selected_mic_id"
    private const val KEY_SPEAKER_ID = "selected_speaker_id"

    private val _inputs = MutableStateFlow<List<BroAudioDevice>>(emptyList())
    val inputs: StateFlow<List<BroAudioDevice>> = _inputs.asStateFlow()

    private val _outputs = MutableStateFlow<List<BroAudioDevice>>(emptyList())
    val outputs: StateFlow<List<BroAudioDevice>> = _outputs.asStateFlow()

    private val _selectedMicId = MutableStateFlow<Int?>(null)
    val selectedMicId: StateFlow<Int?> = _selectedMicId.asStateFlow()

    private val _selectedSpeakerId = MutableStateFlow<Int?>(null)
    val selectedSpeakerId: StateFlow<Int?> = _selectedSpeakerId.asStateFlow()

    private val _micPermissionGranted = MutableStateFlow(false)
    val micPermissionGranted: StateFlow<Boolean> = _micPermissionGranted.asStateFlow()

    // Live hardware routing state (actual AudioRecord.routedDevice / AudioTrack.routedDevice)
    private val _activeRoutedMic = MutableStateFlow<String?>(null)
    val activeRoutedMic: StateFlow<String?> = _activeRoutedMic.asStateFlow()

    private val _activeRoutedSpeaker = MutableStateFlow<String?>(null)
    val activeRoutedSpeaker: StateFlow<String?> = _activeRoutedSpeaker.asStateFlow()

    private val _micRmsLevel = MutableStateFlow(0f) // normalized 0.0..1.0
    val micRmsLevel: StateFlow<Float> = _micRmsLevel.asStateFlow()

    private val _micTestActive = MutableStateFlow(false)
    val micTestActive: StateFlow<Boolean> = _micTestActive.asStateFlow()
    private val micTestRunning = AtomicBoolean(false)

    @Volatile
    var onRequestMicPermission: (() -> Unit)? = null

    // Tracks active Bluetooth SCO / BLE communication device when mic recording requires duplex HFP/BLE
    private val commLock = Any()
    private val activeCommUsers = AtomicInteger(0)
    private val routingGeneration = AtomicInteger(0)

    @Volatile
    private var activeCommOutputDevice: AudioDeviceInfo? = null

    @Volatile
    private var activeCommMicCount = 0

    // Tracks active built-in speakerphone communication mode so Android hardware AEC
    // cancels built-in speaker playback from the built-in mic during full-duplex voice
    @Volatile
    private var activeSpeakerphoneOutputDevice: AudioDeviceInfo? = null

    @Volatile
    private var activeSpeakerphoneCommCount = 0

    // Tracks speakerphone utterance onset so Qualcomm/Snapdragon hardware AEC can converge
    // (~520ms) without its initial cold-start echo spike tripping full-duplex voice barge-in
    @Volatile
    private var speakerphoneAecWarmupUntilMs = 0L

    @Volatile
    private var lastSpeakerphoneAudioMs = 0L

    private var callbackRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            appCtx?.let { refreshDevices(it) }
            routingGeneration.incrementAndGet()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            appCtx?.let { refreshDevices(it) }
            routingGeneration.incrementAndGet()
        }
    }

    @Volatile
    private var appCtx: Context? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedMic = prefs.getInt(KEY_MIC_ID, -1)
        val savedSpk = prefs.getInt(KEY_SPEAKER_ID, -1)
        _selectedMicId.value = if (savedMic > 0) savedMic else null
        _selectedSpeakerId.value = if (savedSpk > 0) savedSpk else null

        if (!callbackRegistered) {
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.registerAudioDeviceCallback(deviceCallback, mainHandler)
                callbackRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "AudioDeviceCallback registration warning: ${e.message}")
            }
        }
        refreshDevices(ctx)
    }

    fun hasMicPermission(context: Context): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        _micPermissionGranted.value = granted
        return granted
    }

    fun refreshDevices(context: Context) {
        hasMicPermission(context)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return

        val rawInputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { isUserRelevantInput(it) }
            .map { toDevice(it, isInput = true) }
            .sortedWith(compareBy<BroAudioDevice>({ inputPriority(it.type) }, { it.id }))

        val rawOutputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { isUserRelevantOutput(it) }
            .map { toDevice(it, isInput = false) }
            .sortedWith(compareBy<BroAudioDevice>({ outputPriority(it.type) }, { it.id }))

        _inputs.value = rawInputs
        _outputs.value = rawOutputs
    }

    fun selectMic(context: Context, deviceId: Int?) {
        val normalized = if (deviceId != null && deviceId > 0) deviceId else null
        _selectedMicId.value = normalized
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_MIC_ID, normalized ?: -1)
            .apply()
        refreshDevices(context)
        routingGeneration.incrementAndGet()
    }

    fun selectSpeaker(context: Context, deviceId: Int?) {
        val normalized = if (deviceId != null && deviceId > 0) deviceId else null
        _selectedSpeakerId.value = normalized
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SPEAKER_ID, normalized ?: -1)
            .apply()
        refreshDevices(context)
        routingGeneration.incrementAndGet()
    }

    fun buildDevicesJson(context: Context): JSONObject {
        refreshDevices(context)
        val selMic = _selectedMicId.value
        val selSpk = _selectedSpeakerId.value

        val inputsArr = JSONArray()
        for (d in _inputs.value) {
            inputsArr.put(d.toJson(selected = selMic == d.id))
        }
        val outputsArr = JSONArray()
        for (d in _outputs.value) {
            outputsArr.put(d.toJson(selected = selSpk == d.id))
        }

        val effectiveMic = resolveDeviceInfo(context, isInput = true, requestedIdOrName = null)
        val effectiveSpk = resolveEffectiveSpeaker(context, requestedIdOrName = null).first

        return JSONObject()
            .put("ok", true)
            .put("micPermissionGranted", _micPermissionGranted.value)
            .put("selectedMicId", selMic ?: JSONObject.NULL)
            .put("selectedSpeakerId", selSpk ?: JSONObject.NULL)
            .put("effectiveMicId", effectiveMic?.id ?: JSONObject.NULL)
            .put("effectiveMicName", effectiveMic?.let { displayLabel(it, isInput = true) } ?: JSONObject.NULL)
            .put("effectiveSpeakerId", effectiveSpk?.id ?: JSONObject.NULL)
            .put("effectiveSpeakerName", effectiveSpk?.let { displayLabel(it, isInput = false) } ?: JSONObject.NULL)
            .put("activeRoutedMic", _activeRoutedMic.value ?: JSONObject.NULL)
            .put("activeRoutedSpeaker", _activeRoutedSpeaker.value ?: JSONObject.NULL)
            .put("bluetoothCommunicationActive", activeCommOutputDevice != null)
            .put("inputs", inputsArr)
            .put("outputs", outputsArr)
    }

    fun resolveDeviceInfo(
        context: Context,
        isInput: Boolean,
        requestedIdOrName: String?,
    ): AudioDeviceInfo? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val flag = if (isInput) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS
        val candidates = am.getDevices(flag).filter {
            if (isInput) isUserRelevantInput(it) else isUserRelevantOutput(it)
        }
        if (candidates.isEmpty()) return null

        val query = requestedIdOrName?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("auto", ignoreCase = true) &&
                !it.equals("default", ignoreCase = true) &&
                !it.equals("pulse", ignoreCase = true) &&
                !it.equals("pipewire", ignoreCase = true) &&
                it != "0"
        }

        if (query != null) {
            val numericId = query.removePrefix("android:").removePrefix("bro:").toIntOrNull()
            if (numericId != null) {
                candidates.firstOrNull { it.id == numericId }?.let { return it }
            }
            candidates.firstOrNull { dev ->
                val label = displayLabel(dev, isInput).lowercase()
                val typeStr = deviceTypeLabel(dev.type, isInput).lowercase()
                label.contains(query.lowercase()) || typeStr.contains(query.lowercase())
            }?.let { return it }
        }

        val savedId = if (isInput) _selectedMicId.value else _selectedSpeakerId.value
        if (savedId != null) {
            candidates.firstOrNull { it.id == savedId }?.let { return it }
        }

        // Auto selection: prefer external connected headset/USB/Bluetooth over built-in
        return candidates.minByOrNull { dev ->
            if (isInput) inputPriority(dev.type) else outputPriority(dev.type)
        }
    }

    /**
     * Resolves the speaker device AND whether AudioTrack should use USAGE_VOICE_COMMUNICATION.
     *
     * Classic Bluetooth headsets (e.g. CMF Buds Pro 2, AirPods) expose BOTH an A2DP sink (stereo media)
     * and an SCO sink (HFP call audio). While the Bluetooth SCO mic is active, Android SUSPENDS A2DP —
     * any USAGE_MEDIA track targeting A2DP gets killed ("dead IAudioTrack") and falls back to the
     * tablet's built-in speaker! Routing speaker playback to the active SCO/BLE communication output
     * with USAGE_VOICE_COMMUNICATION keeps both mic and speaker on the earbuds seamlessly.
     */
    private fun resolveEffectiveSpeaker(
        context: Context,
        requestedIdOrName: String?,
    ): Pair<AudioDeviceInfo?, Boolean> {
        val commOut = activeCommOutputDevice
        val requestedExplicit = requestedIdOrName?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("auto", ignoreCase = true) &&
                !it.equals("default", ignoreCase = true) && it != "0"
        }
        val baseTarget = resolveDeviceInfo(context, isInput = false, requestedIdOrName = requestedIdOrName)

        // If a Bluetooth SCO/BLE mic is currently active:
        if (commOut != null) {
            val userExplicitlyPinnedNonBtSpeaker = requestedExplicit == null &&
                _selectedSpeakerId.value != null &&
                baseTarget != null &&
                baseTarget.type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
                baseTarget.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
                !(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (baseTarget.type == AudioDeviceInfo.TYPE_BLE_HEADSET || baseTarget.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))

            if (!userExplicitlyPinnedNonBtSpeaker) {
                // Route voice playback over the active Bluetooth SCO/BLE duplex link!
                return commOut to true
            }
        }

        // If built-in mic + built-in speaker are active simultaneously (speakerphone duplex),
        // route playback through USAGE_VOICE_COMMUNICATION so Android's hardware AEC cancels
        // the device's own speaker output from the mic (works universally on all Android devices).
        if (activeSpeakerphoneCommCount > 0 && baseTarget?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            return (activeSpeakerphoneOutputDevice ?: baseTarget) to true
        }

        val useVoiceUsage = baseTarget?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ||
            baseTarget?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && baseTarget?.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

        return baseTarget to useVoiceUsage
    }

    /**
     * Enters Android communication mode and activates the Bluetooth SCO / BLE headset link
     * so BOTH AudioRecord (earbud mic) and AudioTrack (earbud speaker) route through Bluetooth.
     */
    private fun acquireBluetoothCommunication(context: Context, targetMic: AudioDeviceInfo): AudioDeviceInfo? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        synchronized(commLock) {
            activeCommMicCount++
            try {
                if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                }
            } catch (e: Exception) {
                Log.w(TAG, "setMode(MODE_IN_COMMUNICATION) warning: ${e.message}")
            }

            var chosenOut: AudioDeviceInfo? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    val avail = am.availableCommunicationDevices
                    // Match same address/productName first, then matching BT type
                    val targetAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) targetMic.address else ""
                    val targetName = targetMic.productName?.toString().orEmpty()
                    chosenOut = avail.firstOrNull { d ->
                        isBluetoothOutputComm(d.type) &&
                            ((targetAddr.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && d.address == targetAddr) ||
                                (targetName.isNotEmpty() && d.productName?.toString() == targetName))
                    } ?: avail.firstOrNull { d -> d.type == targetMic.type }
                        ?: avail.firstOrNull { d -> isBluetoothOutputComm(d.type) }

                    if (chosenOut != null) {
                        val ok = am.setCommunicationDevice(chosenOut)
                        Log.i(TAG, "setCommunicationDevice(${displayLabel(chosenOut, false)}, id=${chosenOut.id}) -> $ok")
                        if (ok) {
                            // Wait briefly for Android BT HAL to bring up SCO/BLE link
                            val deadline = System.currentTimeMillis() + 900L
                            while (System.currentTimeMillis() < deadline) {
                                val cur = am.communicationDevice
                                if (cur != null && cur.id == chosenOut.id) break
                                Thread.sleep(40)
                            }
                        }
                    } else {
                        Log.w(TAG, "No Bluetooth device found in availableCommunicationDevices (${avail.size} devices)")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "setCommunicationDevice error: ${e.message}")
                }
            } else {
                @Suppress("DEPRECATION")
                try {
                    am.startBluetoothSco()
                    am.isBluetoothScoOn = true
                } catch (e: Exception) {
                    Log.w(TAG, "legacy startBluetoothSco warning: ${e.message}")
                }
                chosenOut = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            }

            activeCommOutputDevice = chosenOut
            routingGeneration.incrementAndGet()
            return chosenOut
        }
    }

    private fun releaseBluetoothCommunication(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        synchronized(commLock) {
            activeCommMicCount = (activeCommMicCount - 1).coerceAtLeast(0)
            if (activeCommMicCount == 0) {
                activeCommOutputDevice = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try { am.clearCommunicationDevice() } catch (_: Exception) {}
                } else {
                    @Suppress("DEPRECATION")
                    try {
                        am.isBluetoothScoOn = false
                        am.stopBluetoothSco()
                    } catch (_: Exception) {}
                }
                if (activeSpeakerphoneCommCount == 0) {
                    try {
                        am.mode = AudioManager.MODE_NORMAL
                    } catch (_: Exception) {}
                }
                routingGeneration.incrementAndGet()
                Log.i(TAG, "Released Bluetooth communication mode -> ${if (activeSpeakerphoneCommCount == 0) "MODE_NORMAL" else "speakerphone"}")
            }
        }
    }

    /**
     * Enters Android speakerphone communication mode (MODE_IN_COMMUNICATION + built-in speaker)
     * when recording from the built-in mic with playback on the built-in speaker, enabling
     * hardware Acoustic Echo Cancellation (AEC) across all Android devices for full-duplex voice.
     */
    private fun acquireSpeakerphoneCommunication(context: Context): AudioDeviceInfo? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        synchronized(commLock) {
            activeSpeakerphoneCommCount++
            if (activeCommMicCount > 0) {
                // Bluetooth communication duplex takes precedence while active
                return activeCommOutputDevice
            }
            try {
                if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                }
            } catch (e: Exception) {
                Log.w(TAG, "Speakerphone setMode(MODE_IN_COMMUNICATION) warning: ${e.message}")
            }

            var chosenOut: AudioDeviceInfo? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    chosenOut = am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (chosenOut != null) {
                        val ok = am.setCommunicationDevice(chosenOut)
                        Log.i(TAG, "Speakerphone AEC setCommunicationDevice(${displayLabel(chosenOut, false)}, id=${chosenOut.id}) -> $ok")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Speakerphone setCommunicationDevice error: ${e.message}")
                }
            } else {
                @Suppress("DEPRECATION")
                try {
                    am.isSpeakerphoneOn = true
                } catch (e: Exception) {
                    Log.w(TAG, "Legacy isSpeakerphoneOn warning: ${e.message}")
                }
                chosenOut = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            }

            activeSpeakerphoneOutputDevice = chosenOut
            routingGeneration.incrementAndGet()
            return chosenOut
        }
    }

    private fun releaseSpeakerphoneCommunication(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        synchronized(commLock) {
            activeSpeakerphoneCommCount = (activeSpeakerphoneCommCount - 1).coerceAtLeast(0)
            if (activeSpeakerphoneCommCount == 0) {
                activeSpeakerphoneOutputDevice = null
                if (activeCommMicCount == 0) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        try { am.clearCommunicationDevice() } catch (_: Exception) {}
                    } else {
                        @Suppress("DEPRECATION")
                        try { am.isSpeakerphoneOn = false } catch (_: Exception) {}
                    }
                    try {
                        am.mode = AudioManager.MODE_NORMAL
                    } catch (_: Exception) {}
                    Log.i(TAG, "Released speakerphone AEC communication mode -> MODE_NORMAL")
                }
                routingGeneration.incrementAndGet()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun streamMicrophone(
        context: Context,
        sampleRate: Int,
        channels: Int,
        format: String,
        requestedDevice: String?,
        out: OutputStream,
        isActive: () -> Boolean,
    ) {
        if (!hasMicPermission(context)) {
            onRequestMicPermission?.invoke()
            val errJson = JSONObject()
                .put("ok", false)
                .put("error", "RECORD_AUDIO permission not granted. Approve the Microphone prompt in BroCU.")
                .toString() + "\n"
            val bytes = errJson.toByteArray(Charsets.UTF_8)
            out.write(
                ("HTTP/1.1 403 Forbidden\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            )
            out.write(bytes)
            out.flush()
            return
        }

        val rate = sampleRate.coerceIn(8000, 48000)
        val chCount = if (channels >= 2) 2 else 1
        val channelConfig = if (chCount == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val normFormat = format.lowercase().trim()
        val isFloat = normFormat == "f32" || normFormat == "f32le" || normFormat == "float_le"
        val isS32 = normFormat == "s32" || normFormat == "s32le" || normFormat == "s32_le"
        val isU8 = normFormat == "u8"

        val minBuf = AudioRecord.getMinBufferSize(rate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
        val frameBytes16 = chCount * 2
        val targetChunk = (rate / 25) * frameBytes16 // ~40ms chunks
        val bufferSize = maxOf(if (minBuf > 0) minBuf * 2 else 8192, targetChunk * 4, 4096)

        val targetMic = resolveDeviceInfo(context, isInput = true, requestedIdOrName = requestedDevice)
        val btMic = targetMic?.takeIf { isBluetoothInput(it.type) }
        val wantsBtComm = btMic != null
        val effectiveOutForMic = resolveDeviceInfo(context, isInput = false, requestedIdOrName = null)
        val wantsSpeakerphoneAec = !wantsBtComm &&
            (targetMic == null || targetMic.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) &&
            effectiveOutForMic?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        if (btMic != null) {
            acquireBluetoothCommunication(context, btMic)
        } else if (wantsSpeakerphoneAec) {
            acquireSpeakerphoneCommunication(context)
        }

        val audioFormat = AudioFormat.Builder()
            .setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(channelConfig)
            .build()

        var recorder: AudioRecord? = null
        val sourcesToTry = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        for (src in sourcesToTry) {
            try {
                val candidate = AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(bufferSize)
                    .build()
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    recorder = candidate
                    break
                } else {
                    candidate.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord source $src init failed: ${e.message}")
            }
        }

        if (recorder == null) {
            if (wantsBtComm) releaseBluetoothCommunication(context)
            else if (wantsSpeakerphoneAec) releaseSpeakerphoneCommunication(context)
            val errJson = JSONObject()
                .put("ok", false)
                .put("error", "Failed to initialize Android AudioRecord at ${rate}Hz/${chCount}ch")
                .toString() + "\n"
            val bytes = errJson.toByteArray(Charsets.UTF_8)
            out.write(
                ("HTTP/1.1 500 Internal Server Error\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            )
            out.write(bytes)
            out.flush()
            return
        }

        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        val routingListener = AudioRouting.OnRoutingChangedListener { router ->
            val routed = router?.routedDevice
            val label = routed?.let { displayLabel(it, isInput = true) }
            _activeRoutedMic.value = label
            Log.i(TAG, "AudioRecord routedDevice -> ${label ?: "unknown"} (id=${routed?.id}, type=${routed?.type})")
        }

        try {
            val hasExplicitMicChoice = _selectedMicId.value != null ||
                (!requestedDevice.isNullOrBlank() && !requestedDevice.equals("auto", ignoreCase = true) && !requestedDevice.equals("default", ignoreCase = true))
            if (targetMic != null && (!wantsSpeakerphoneAec || hasExplicitMicChoice)) {
                try {
                    val ok = recorder.setPreferredDevice(targetMic)
                    Log.i(TAG, "AudioRecord.setPreferredDevice(${displayLabel(targetMic, true)}, id=${targetMic.id}) -> $ok")
                } catch (e: Exception) {
                    Log.w(TAG, "setPreferredDevice(mic=${targetMic.id}) warning: ${e.message}")
                }
            } else if (wantsSpeakerphoneAec) {
                Log.i(TAG, "AudioRecord using default speakerphone communication mic routing for hardware AEC")
            }
            recorder.addOnRoutingChangedListener(routingListener, mainHandler)

            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    aec = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                } catch (_: Exception) {}
            }
            if (NoiseSuppressor.isAvailable()) {
                try {
                    ns = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                } catch (_: Exception) {}
            }

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("AudioRecord failed to enter RECORDING state")
            }

            val initialRouted = recorder.routedDevice ?: targetMic
            val initialLabel = initialRouted?.let { displayLabel(it, isInput = true) } ?: "default"
            _activeRoutedMic.value = initialLabel
            Log.i(TAG, "Mic recording started: routed=$initialLabel (id=${initialRouted?.id}, type=${initialRouted?.type})")

            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/octet-stream\r\n")
                append("X-Audio-Rate: $rate\r\n")
                append("X-Audio-Channels: $chCount\r\n")
                append("X-Audio-Device: $initialLabel\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(headers.toByteArray(Charsets.UTF_8))
            out.flush()

            val readBuf = ByteArray(targetChunk.coerceIn(640, 8192))
            var chunkCounter = 0
            while (isActive()) {
                val n = recorder.read(readBuf, 0, readBuf.size)
                if (n > 0) {
                    if (wantsSpeakerphoneAec) {
                        val remMs = speakerphoneAecWarmupUntilMs - System.currentTimeMillis()
                        if (remMs > 0L) {
                            val gain = if (remMs > 120L) {
                                0.04f
                            } else {
                                0.04f + 0.96f * (1f - remMs / 120f)
                            }
                            scaleS16InPlace(readBuf, n, gain)
                        }
                    }
                    chunkCounter++
                    // Periodically update live routed mic name + VU level for UI visibility
                    if (chunkCounter % 4 == 1) {
                        val rms = computeNormalizedRmsS16(readBuf, n)
                        _micRmsLevel.value = rms
                        recorder.routedDevice?.let { dev ->
                            _activeRoutedMic.value = displayLabel(dev, isInput = true)
                        }
                    }

                    val payload = when {
                        isFloat -> convertS16ToF32(readBuf, n)
                        isS32 -> convertS16ToS32(readBuf, n)
                        isU8 -> convertS16ToU8(readBuf, n)
                        else -> null
                    }
                    if (payload != null) {
                        out.write(payload)
                    } else {
                        out.write(readBuf, 0, n)
                    }
                    out.flush()
                } else if (n < 0) {
                    Log.w(TAG, "AudioRecord.read error: $n")
                    break
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "Mic stream ended: ${e.message}")
        } finally {
            _activeRoutedMic.value = null
            _micRmsLevel.value = 0f
            try { recorder.removeOnRoutingChangedListener(routingListener) } catch (_: Exception) {}
            try { aec?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            } catch (_: Exception) {}
            try { recorder.release() } catch (_: Exception) {}
            if (wantsBtComm) {
                releaseBluetoothCommunication(context)
            } else if (wantsSpeakerphoneAec) {
                releaseSpeakerphoneCommunication(context)
            }
        }
    }

    private data class BuiltSpeakerTrack(
        val track: AudioTrack,
        val targetSpeaker: AudioDeviceInfo?,
        val effectiveRate: Int,
        val speakerphoneAecActive: Boolean,
    )

    private fun buildSpeakerTrack(
        context: Context,
        rate: Int,
        chCount: Int,
        volume: Float,
        requestedDevice: String?,
        routingListener: AudioRouting.OnRoutingChangedListener,
    ): BuiltSpeakerTrack {
        val channelOut = if (chCount == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val (targetSpeaker, useVoiceUsage) = resolveEffectiveSpeaker(context, requestedDevice)
        val speakerphoneAecActive = activeSpeakerphoneCommCount > 0 &&
            targetSpeaker?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
            useVoiceUsage
        // On Qualcomm/MediaTek VoIP DSPs, matching AudioRecord's 16 kHz VOIP rate keeps
        // AudioTrack on the native VOIP_RX path wired directly into hardware AEC (~3x-8x less echo).
        val effectiveRate = if (speakerphoneAecActive && rate != 16000) 16000 else rate

        val minBuf = AudioTrack.getMinBufferSize(effectiveRate, channelOut, AudioFormat.ENCODING_PCM_16BIT)
        val chunkBytes = (effectiveRate / 25) * chCount * 2 // ~40ms
        val bufferSize = maxOf(if (minBuf > 0) minBuf * 2 else 8192, chunkBytes * 3, 4096)

        val attrs = AudioAttributes.Builder()
            .setUsage(if (useVoiceUsage) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val fmt = AudioFormat.Builder()
            .setSampleRate(effectiveRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(channelOut)
            .build()

        val trackBuilder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !useVoiceUsage) {
            trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        val track = trackBuilder.build()
        val hasExplicitSpeakerChoice = _selectedSpeakerId.value != null ||
            (!requestedDevice.isNullOrBlank() && !requestedDevice.equals("auto", ignoreCase = true) && !requestedDevice.equals("default", ignoreCase = true))
        if (targetSpeaker != null && (!speakerphoneAecActive || hasExplicitSpeakerChoice)) {
            try {
                val ok = track.setPreferredDevice(targetSpeaker)
                Log.i(
                    TAG,
                    "AudioTrack.setPreferredDevice(${displayLabel(targetSpeaker, false)}, id=${targetSpeaker.id}, voiceUsage=$useVoiceUsage, rate=${effectiveRate}Hz) -> $ok"
                )
            } catch (e: Exception) {
                Log.w(TAG, "setPreferredDevice(speaker=${targetSpeaker.id}) warning: ${e.message}")
            }
        } else if (speakerphoneAecActive) {
            Log.i(TAG, "AudioTrack using default speakerphone communication output routing for hardware AEC (rate=${effectiveRate}Hz)")
        }
        track.addOnRoutingChangedListener(routingListener, mainHandler)
        track.setVolume(volume.coerceIn(0f, 1f))
        track.play()

        val routed = track.routedDevice ?: targetSpeaker
        val label = routed?.let { displayLabel(it, isInput = false) } ?: "default"
        _activeRoutedSpeaker.value = label
        Log.i(TAG, "Speaker playback track ready: routed=$label (id=${routed?.id}, type=${routed?.type}, voiceUsage=$useVoiceUsage, rate=${effectiveRate}Hz, aec=$speakerphoneAecActive)")
        return BuiltSpeakerTrack(track, targetSpeaker, effectiveRate, speakerphoneAecActive)
    }

    fun streamSpeaker(
        context: Context,
        sampleRate: Int,
        channels: Int,
        format: String,
        volume: Float,
        requestedDevice: String?,
        input: InputStream,
        contentLength: Long,
        out: OutputStream,
        isActive: () -> Boolean,
    ) {
        val rate = sampleRate.coerceIn(8000, 48000)
        val chCount = if (channels >= 2) 2 else 1
        val normFormat = format.lowercase().trim()
        val isFloat = normFormat == "f32" || normFormat == "f32le" || normFormat == "float_le"
        val isS32 = normFormat == "s32" || normFormat == "s32le" || normFormat == "s32_le"
        val isU8 = normFormat == "u8"

        val routingListener = AudioRouting.OnRoutingChangedListener { router ->
            val routed = router?.routedDevice
            val label = routed?.let { displayLabel(it, isInput = false) }
            _activeRoutedSpeaker.value = label
            Log.i(TAG, "AudioTrack routedDevice -> ${label ?: "unknown"} (id=${routed?.id}, type=${routed?.type})")
        }

        var track: AudioTrack? = null
        var targetSpeaker: AudioDeviceInfo? = null
        var effectiveRate = rate
        var speakerphoneAecActive = false
        var lastGen = routingGeneration.get()

        try {
            val built = buildSpeakerTrack(context, rate, chCount, volume, requestedDevice, routingListener)
            track = built.track
            targetSpeaker = built.targetSpeaker
            effectiveRate = built.effectiveRate
            speakerphoneAecActive = built.speakerphoneAecActive
            if (speakerphoneAecActive) {
                val now = System.currentTimeMillis()
                speakerphoneAecWarmupUntilMs = now + 520L
                lastSpeakerphoneAudioMs = now
            }
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack build failed: ${e.message}")
            val errJson = JSONObject().put("ok", false).put("error", e.message ?: "AudioTrack failed").toString() + "\n"
            val bytes = errJson.toByteArray(Charsets.UTF_8)
            out.write(
                ("HTTP/1.1 500 Internal Server Error\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            )
            out.write(bytes)
            out.flush()
            return
        }

        var totalBytesPlayed = 0L
        try {
            val readBuf = ByteArray(4096)
            var remaining = contentLength
            var carry: ByteArray? = null

            while (isActive()) {
                val maxToRead = if (contentLength > 0) {
                    if (remaining <= 0) break
                    minOf(readBuf.size.toLong(), remaining).toInt()
                } else {
                    readBuf.size
                }
                val n = input.read(readBuf, 0, maxToRead)
                if (n <= 0) break
                if (contentLength > 0) remaining -= n

                // Hot-swap AudioTrack if Bluetooth/speakerphone communication mode started/stopped or user switched speaker
                val curGen = routingGeneration.get()
                if (curGen != lastGen) {
                    lastGen = curGen
                    try {
                        track?.removeOnRoutingChangedListener(routingListener)
                        track?.stop()
                        track?.release()
                    } catch (_: Exception) {}
                    val rebuilt = buildSpeakerTrack(context, rate, chCount, volume, requestedDevice, routingListener)
                    track = rebuilt.track
                    targetSpeaker = rebuilt.targetSpeaker
                    effectiveRate = rebuilt.effectiveRate
                    speakerphoneAecActive = rebuilt.speakerphoneAecActive
                    if (speakerphoneAecActive) {
                        val now = System.currentTimeMillis()
                        speakerphoneAecWarmupUntilMs = now + 520L
                        lastSpeakerphoneAudioMs = now
                    }
                }

                val rawChunk = if (carry != null && carry.isNotEmpty()) {
                    val combined = ByteArray(carry.size + n)
                    System.arraycopy(carry, 0, combined, 0, carry.size)
                    System.arraycopy(readBuf, 0, combined, carry.size, n)
                    carry = null
                    combined
                } else {
                    readBuf.copyOf(n)
                }

                val sampleUnit = when {
                    isFloat || isS32 -> 4
                    isU8 -> 1
                    else -> 2
                }
                val frameUnit = sampleUnit * chCount
                val usableLen = (rawChunk.size / frameUnit) * frameUnit
                if (usableLen < rawChunk.size) {
                    carry = rawChunk.copyOfRange(usableLen, rawChunk.size)
                }
                if (usableLen == 0) continue

                val pcm16Raw = when {
                    isFloat -> convertF32ToS16(rawChunk, usableLen)
                    isS32 -> convertS32ToS16(rawChunk, usableLen)
                    isU8 -> convertU8ToS16(rawChunk, usableLen)
                    else -> if (usableLen == rawChunk.size) rawChunk else rawChunk.copyOf(usableLen)
                }
                val pcm16 = if (effectiveRate != rate) {
                    resampleS16Le(pcm16Raw, chCount, rate, effectiveRate)
                } else {
                    pcm16Raw
                }

                if (speakerphoneAecActive && hasAudibleAudioS16(pcm16)) {
                    val now = System.currentTimeMillis()
                    if (now - lastSpeakerphoneAudioMs > 900L) {
                        speakerphoneAecWarmupUntilMs = now + 520L
                    }
                    lastSpeakerphoneAudioMs = now
                }

                var offset = 0
                val activeTrack = track ?: break
                while (offset < pcm16.size && isActive()) {
                    val written = activeTrack.write(pcm16, offset, pcm16.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                    totalBytesPlayed += written
                }
                activeTrack.routedDevice?.let { dev ->
                    _activeRoutedSpeaker.value = displayLabel(dev, isInput = false)
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "Speaker stream ended: ${e.message}")
        } finally {
            _activeRoutedSpeaker.value = null
            try { track?.removeOnRoutingChangedListener(routingListener) } catch (_: Exception) {}
            try {
                if (track?.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
        }

        try {
            val resp = JSONObject()
                .put("ok", true)
                .put("bytesPlayed", totalBytesPlayed)
                .put("device", targetSpeaker?.let { displayLabel(it, isInput = false) } ?: "default")
                .toString() + "\n"
            val bytes = resp.toByteArray(Charsets.UTF_8)
            out.write(
                ("HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            )
            out.write(bytes)
            out.flush()
        } catch (_: Exception) {}
    }

    fun playTestChime(context: Context, requestedSpeaker: String? = null): String {
        val rate = 24000
        val notes = listOf(440.0 to 160, 659.25 to 220)
        val totalSamples = notes.sumOf { (_, ms) -> (rate * ms) / 1000 }
        val pcm = ByteArray(totalSamples * 2)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for ((freq, ms) in notes) {
            val count = (rate * ms) / 1000
            for (i in 0 until count) {
                val env = when {
                    i < 300 -> i / 300.0
                    i > count - 600 -> ((count - i).coerceAtLeast(0)) / 600.0
                    else -> 1.0
                }
                val sample = (sin(2.0 * PI * freq * i / rate) * 12000.0 * env).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                bb.putShort(sample)
            }
        }

        val (targetSpeaker, useVoiceUsage) = resolveEffectiveSpeaker(context, requestedSpeaker)
        val attrs = AudioAttributes.Builder()
            .setUsage(if (useVoiceUsage) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(if (useVoiceUsage) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val fmt = AudioFormat.Builder()
            .setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        return try {
            if (targetSpeaker != null) {
                try { track.setPreferredDevice(targetSpeaker) } catch (_: Exception) {}
            }
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(100)
            val actualRouted = track.routedDevice ?: targetSpeaker
            val label = actualRouted?.let { displayLabel(it, isInput = false) } ?: "System Default"
            _activeRoutedSpeaker.value = label
            Thread.sleep(360)
            label
        } finally {
            _activeRoutedSpeaker.value = null
            try { track.stop() } catch (_: Exception) {}
            try { track.release() } catch (_: Exception) {}
        }
    }

    private val micTestGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var activeMicTestRecorder: AudioRecord? = null

    /**
     * Starts a short (up to 15s) in-app live microphone monitor that drives
     * [activeRoutedMic] and [micRmsLevel] so the user can test their mic directly
     * inside the Audio dialog without needing an external CLI session.
     */
    @SuppressLint("MissingPermission")
    fun startMicTestMonitor(context: Context, maxDurationMs: Long = 15_000L): Boolean {
        val appCtx = context.applicationContext
        if (!hasMicPermission(appCtx)) {
            onRequestMicPermission?.invoke()
            return false
        }
        if (!micTestRunning.compareAndSet(false, true)) {
            return true
        }
        val myGen = micTestGeneration.incrementAndGet()
        _micTestActive.value = true
        Thread({
            val rate = 16000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val minBuf = AudioRecord.getMinBufferSize(rate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
            val chunkBytes = (rate / 25) * 2 // 40ms chunks
            val bufferSize = maxOf(if (minBuf > 0) minBuf * 2 else 8192, chunkBytes * 4, 4096)

            val targetMic = resolveDeviceInfo(appCtx, isInput = true, requestedIdOrName = null)
            val btMic = targetMic?.takeIf { isBluetoothInput(it.type) }
            var btAcquired = false
            var recorder: AudioRecord? = null
            try {
                if (btMic != null && micTestRunning.get() && micTestGeneration.get() == myGen) {
                    acquireBluetoothCommunication(appCtx, btMic)
                    btAcquired = true
                }
                if (!micTestRunning.get() || micTestGeneration.get() != myGen) return@Thread

                val fmt = AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(channelConfig)
                    .build()
                for (src in listOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC,
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                )) {
                    try {
                        val candidate = AudioRecord.Builder()
                            .setAudioSource(src)
                            .setAudioFormat(fmt)
                            .setBufferSizeInBytes(bufferSize)
                            .build()
                        if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                            recorder = candidate
                            break
                        } else {
                            candidate.release()
                        }
                    } catch (_: Exception) {}
                }
                val rec = recorder ?: return@Thread
                activeMicTestRecorder = rec
                if (targetMic != null) {
                    try { rec.setPreferredDevice(targetMic) } catch (_: Exception) {}
                }
                if (!micTestRunning.get() || micTestGeneration.get() != myGen) return@Thread
                rec.startRecording()
                val buf = ByteArray(chunkBytes)
                val deadline = System.currentTimeMillis() + maxDurationMs
                while (micTestRunning.get() && micTestGeneration.get() == myGen && System.currentTimeMillis() < deadline) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        val actual = rec.routedDevice ?: targetMic
                        _activeRoutedMic.value = actual?.let { displayLabel(it, isInput = true) } ?: "System Default Mic"
                        _micRmsLevel.value = computeNormalizedRmsS16(buf, read)
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Mic test monitor stopped: ${e.message}")
            } finally {
                if (activeMicTestRecorder === recorder) {
                    activeMicTestRecorder = null
                }
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
                if (btAcquired) {
                    releaseBluetoothCommunication(appCtx)
                }
                if (micTestGeneration.get() == myGen) {
                    micTestRunning.set(false)
                    _micTestActive.value = false
                    _activeRoutedMic.value = null
                    _micRmsLevel.value = 0f
                }
            }
        }, "BroMicTest").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stopMicTestMonitor() {
        micTestGeneration.incrementAndGet()
        micTestRunning.set(false)
        _micTestActive.value = false
        try { activeMicTestRecorder?.stop() } catch (_: Exception) {}
    }

    private fun computeNormalizedRmsS16(buf: ByteArray, len: Int): Float {
        val samples = len / 2
        if (samples <= 0) return 0f
        val bb = ByteBuffer.wrap(buf, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        for (i in 0 until samples) {
            val s = bb.short.toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / samples)
        // Map typical speech RMS (0..8000) to 0.0..1.0
        return (rms / 6000.0).toFloat().coerceIn(0f, 1f)
    }

    private fun toDevice(info: AudioDeviceInfo, isInput: Boolean): BroAudioDevice {
        val typeLabel = deviceTypeLabel(info.type, isInput)
        val rawName = info.productName?.toString()?.trim().orEmpty()
        val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.address.orEmpty()
        } else {
            ""
        }
        val cleanName = if (rawName.isNotEmpty() && !rawName.equals(Build.MODEL, ignoreCase = true)) {
            "$rawName ($typeLabel)"
        } else if (addr.isNotEmpty() && addr != "bottom" && addr != "back") {
            "$typeLabel [$addr]"
        } else if (addr.isNotEmpty()) {
            "$typeLabel ($addr)"
        } else {
            typeLabel
        }
        return BroAudioDevice(
            id = info.id,
            name = cleanName,
            type = info.type,
            typeLabel = typeLabel,
            isInput = isInput,
            address = addr,
            sampleRates = info.sampleRates.toList(),
            channelCounts = info.channelCounts.toList(),
        )
    }

    private fun displayLabel(info: AudioDeviceInfo, isInput: Boolean): String =
        toDevice(info, isInput).name

    private fun isBluetoothInput(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET) return true
        return false
    }

    private fun isBluetoothOutputComm(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) return true
        return false
    }

    private fun isUserRelevantInput(info: AudioDeviceInfo): Boolean {
        if (!info.isSource) return false
        if (info.type == 28) return false // SystemApi TYPE_ECHO_REFERENCE (internal AEC loopback)
        return when (info.type) {
            AudioDeviceInfo.TYPE_TELEPHONY,
            AudioDeviceInfo.TYPE_FM_TUNER,
            AudioDeviceInfo.TYPE_TV_TUNER,
            AudioDeviceInfo.TYPE_BUS,
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
            AudioDeviceInfo.TYPE_IP -> false
            else -> true
        }
    }

    private fun isUserRelevantOutput(info: AudioDeviceInfo): Boolean {
        if (!info.isSink) return false
        return when (info.type) {
            AudioDeviceInfo.TYPE_TELEPHONY,
            AudioDeviceInfo.TYPE_BUS,
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
            AudioDeviceInfo.TYPE_IP,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> false
            else -> true
        }
    }

    private fun inputPriority(type: Int): Int = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET -> 1
        type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE -> 2
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> 3
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 4
        type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> 5
        else -> 10
    }

    private fun outputPriority(type: Int): Int = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) -> 1
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 2
        type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE -> 3
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 4
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 5
        type == AudioDeviceInfo.TYPE_HDMI || type == AudioDeviceInfo.TYPE_HDMI_ARC -> 6
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 7
        type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> 8
        else -> 10
    }

    private fun deviceTypeLabel(type: Int, isInput: Boolean): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (type) {
                AudioDeviceInfo.TYPE_BLE_HEADSET -> return if (isInput) "Bluetooth LE Mic" else "Bluetooth LE Headset"
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> return "Bluetooth LE Speaker"
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && type == AudioDeviceInfo.TYPE_BLE_BROADCAST) {
            return "Bluetooth LE Broadcast"
        }
        return when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Mic"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in Speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> if (isInput) "Wired Headset Mic" else "Wired Headset"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Speaker"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> if (isInput) "Bluetooth Mic (SCO)" else "Bluetooth Headset (SCO)"
            AudioDeviceInfo.TYPE_USB_HEADSET -> if (isInput) "USB Headset Mic" else "USB Headset"
            AudioDeviceInfo.TYPE_USB_DEVICE -> if (isInput) "USB Mic" else "USB Audio"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Accessory Audio"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI Audio"
            AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI ARC"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> if (isInput) "Line-In Analog" else "Line-Out Analog"
            AudioDeviceInfo.TYPE_LINE_DIGITAL -> if (isInput) "Line-In Digital" else "Line-Out Digital"
            AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing Aid"
            AudioDeviceInfo.TYPE_DOCK -> "Dock Audio"
            else -> if (isInput) "Mic (type $type)" else "Speaker (type $type)"
        }
    }

    private fun convertS16ToF32(src: ByteArray, len: Int): ByteArray {
        val samples = len / 2
        val out = ByteArray(samples * 4)
        val inBb = ByteBuffer.wrap(src, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            outBb.putFloat(inBb.short.toFloat() / 32768f)
        }
        return out
    }

    private fun convertS16ToS32(src: ByteArray, len: Int): ByteArray {
        val samples = len / 2
        val out = ByteArray(samples * 4)
        val inBb = ByteBuffer.wrap(src, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            outBb.putInt(inBb.short.toInt() shl 16)
        }
        return out
    }

    private fun convertS16ToU8(src: ByteArray, len: Int): ByteArray {
        val samples = len / 2
        val out = ByteArray(samples)
        val inBb = ByteBuffer.wrap(src, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            out[i] = ((inBb.short.toInt() shr 8) + 128).coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun convertF32ToS16(src: ByteArray, len: Int): ByteArray {
        val samples = len / 4
        val out = ByteArray(samples * 2)
        val inBb = ByteBuffer.wrap(src, 0, samples * 4).order(ByteOrder.LITTLE_ENDIAN)
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val s = (inBb.float.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            outBb.putShort(s)
        }
        return out
    }

    private fun convertS32ToS16(src: ByteArray, len: Int): ByteArray {
        val samples = len / 4
        val out = ByteArray(samples * 2)
        val inBb = ByteBuffer.wrap(src, 0, samples * 4).order(ByteOrder.LITTLE_ENDIAN)
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            outBb.putShort((inBb.int shr 16).toShort())
        }
        return out
    }

    private fun convertU8ToS16(src: ByteArray, len: Int): ByteArray {
        val out = ByteArray(len * 2)
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until len) {
            val v = ((src[i].toInt() and 0xFF) - 128) shl 8
            outBb.putShort(v.toShort())
        }
        return out
    }

    private fun scaleS16InPlace(buf: ByteArray, len: Int, gain: Float) {
        val samples = len / 2
        val bb = ByteBuffer.wrap(buf, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val v = (bb.getShort(i * 2).toInt() * gain).toInt().coerceIn(-32768, 32767)
            bb.putShort(i * 2, v.toShort())
        }
    }

    private fun hasAudibleAudioS16(pcm16: ByteArray): Boolean {
        val samples = pcm16.size / 2
        val bb = ByteBuffer.wrap(pcm16, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i < samples) {
            val v = bb.getShort(i * 2).toInt()
            if (v > 320 || v < -320) return true
            i += 4
        }
        return false
    }

    private fun resampleS16Le(src: ByteArray, channels: Int, inRate: Int, outRate: Int): ByteArray {
        if (inRate == outRate || src.isEmpty()) return src
        val frameBytes = channels * 2
        val inFrames = src.size / frameBytes
        if (inFrames <= 1) return src
        val outFrames = ((inFrames.toLong() * outRate) / inRate).toInt().coerceAtLeast(1)
        val out = ByteArray(outFrames * frameBytes)
        val inBb = ByteBuffer.wrap(src, 0, inFrames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val ratio = inRate.toDouble() / outRate.toDouble()
        for (of in 0 until outFrames) {
            val pos = of * ratio
            val idx0 = pos.toInt().coerceIn(0, inFrames - 1)
            val idx1 = (idx0 + 1).coerceAtMost(inFrames - 1)
            val frac = (pos - idx0).toFloat()
            for (ch in 0 until channels) {
                val s0 = inBb.getShort((idx0 * channels + ch) * 2).toInt()
                val s1 = inBb.getShort((idx1 * channels + ch) * 2).toInt()
                val v = (s0 + (s1 - s0) * frac).toInt().coerceIn(-32768, 32767)
                outBb.putShort((of * channels + ch) * 2, v.toShort())
            }
        }
        return out
    }
}
