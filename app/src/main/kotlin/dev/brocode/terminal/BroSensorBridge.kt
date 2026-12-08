package dev.brocode.terminal

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Vibrator
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Dynamic Hardware Sensor, Camera2 & Location Bridge for BroCU.
 *
 * Dynamically discovers whatever hardware sensors, cameras, and location providers
 * exist on the specific Android device (phone, tablet, foldable, etc.) with zero
 * hardcoded hardware assumptions and graceful opt-in permission handling.
 */
object BroSensorBridge {
    private const val TAG = "BroSensorBridge"

    @Volatile
    var onRequestPermission: ((String) -> Unit)? = null

    private val cameraLock = Any()

    data class PhotoResult(
        val ok: Boolean,
        val jpegBytes: ByteArray? = null,
        val cameraId: String = "",
        val facing: String = "",
        val width: Int = 0,
        val height: Int = 0,
        val captureMs: Long = 0,
        val error: String? = null
    )

    fun hasCameraPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasActivityPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    // =========================================================================
    // 1. ALL HARDWARE SENSORS (SensorManager.TYPE_ALL)
    // =========================================================================

    fun sensorAlias(type: Int): String = when (type) {
        Sensor.TYPE_ACCELEROMETER -> "accelerometer"
        Sensor.TYPE_MAGNETIC_FIELD -> "magnetic"
        3 -> "orientation"
        Sensor.TYPE_GYROSCOPE -> "gyroscope"
        Sensor.TYPE_LIGHT -> "light"
        Sensor.TYPE_PRESSURE -> "pressure"
        Sensor.TYPE_PROXIMITY -> "proximity"
        Sensor.TYPE_GRAVITY -> "gravity"
        Sensor.TYPE_LINEAR_ACCELERATION -> "linear_acceleration"
        Sensor.TYPE_ROTATION_VECTOR -> "rotation_vector"
        Sensor.TYPE_RELATIVE_HUMIDITY -> "humidity"
        Sensor.TYPE_AMBIENT_TEMPERATURE -> "ambient_temperature"
        Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> "magnetic_uncalibrated"
        Sensor.TYPE_GAME_ROTATION_VECTOR -> "game_rotation_vector"
        Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> "gyroscope_uncalibrated"
        Sensor.TYPE_SIGNIFICANT_MOTION -> "significant_motion"
        Sensor.TYPE_STEP_DETECTOR -> "step_detector"
        Sensor.TYPE_STEP_COUNTER -> "step_counter"
        Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> "geomagnetic_rotation_vector"
        Sensor.TYPE_HEART_RATE -> "heart_rate"
        27 -> "device_orientation"
        Sensor.TYPE_POSE_6DOF -> "pose_6dof"
        Sensor.TYPE_STATIONARY_DETECT -> "stationary_detect"
        Sensor.TYPE_MOTION_DETECT -> "motion_detect"
        Sensor.TYPE_HEART_BEAT -> "heart_beat"
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> "accelerometer_uncalibrated"
        36 -> "hinge_angle"
        else -> "type_$type"
    }

    fun sensorUnit(type: Int): String = when (type) {
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_LINEAR_ACCELERATION,
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> "m/s^2"
        Sensor.TYPE_GYROSCOPE,
        Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> "rad/s"
        Sensor.TYPE_MAGNETIC_FIELD,
        Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> "uT"
        3 -> "deg"
        Sensor.TYPE_LIGHT -> "lx"
        Sensor.TYPE_PRESSURE -> "hPa"
        Sensor.TYPE_PROXIMITY -> "cm"
        Sensor.TYPE_RELATIVE_HUMIDITY -> "%"
        Sensor.TYPE_AMBIENT_TEMPERATURE -> "C"
        Sensor.TYPE_STEP_COUNTER -> "steps"
        Sensor.TYPE_HEART_RATE -> "bpm"
        27 -> "quadrant"
        Sensor.TYPE_ROTATION_VECTOR,
        Sensor.TYPE_GAME_ROTATION_VECTOR,
        Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> "quaternion"
        36 -> "deg"
        else -> ""
    }

    fun sensorAxesLabels(type: Int): List<String> = when (type) {
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_LINEAR_ACCELERATION,
        Sensor.TYPE_GYROSCOPE,
        Sensor.TYPE_MAGNETIC_FIELD -> listOf("x", "y", "z")
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED,
        Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
        Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> listOf("x", "y", "z", "bias_x", "bias_y", "bias_z")
        Sensor.TYPE_LIGHT -> listOf("lux")
        Sensor.TYPE_PRESSURE -> listOf("hPa")
        Sensor.TYPE_PROXIMITY -> listOf("cm")
        Sensor.TYPE_RELATIVE_HUMIDITY -> listOf("percent")
        Sensor.TYPE_AMBIENT_TEMPERATURE -> listOf("celsius")
        Sensor.TYPE_STEP_COUNTER -> listOf("steps")
        Sensor.TYPE_ROTATION_VECTOR,
        Sensor.TYPE_GAME_ROTATION_VECTOR,
        Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> listOf("x", "y", "z", "scalar", "heading_accuracy")
        36 -> listOf("degrees")
        else -> emptyList()
    }

    private fun reportingModeName(mode: Int): String = when (mode) {
        Sensor.REPORTING_MODE_CONTINUOUS -> "continuous"
        Sensor.REPORTING_MODE_ON_CHANGE -> "on_change"
        Sensor.REPORTING_MODE_ONE_SHOT -> "one_shot"
        Sensor.REPORTING_MODE_SPECIAL_TRIGGER -> "special_trigger"
        else -> "unknown"
    }

    private fun sensorToJson(s: Sensor): JSONObject = JSONObject()
        .put("name", s.name)
        .put("vendor", s.vendor)
        .put("type", s.type)
        .put("alias", sensorAlias(s.type))
        .put("stringType", s.stringType ?: "")
        .put("unit", sensorUnit(s.type))
        .put("reportingMode", reportingModeName(s.reportingMode))
        .put("maxRange", s.maximumRange.toDouble())
        .put("resolution", s.resolution.toDouble())
        .put("minDelayUs", s.minDelay)
        .put("powerMa", s.power.toDouble())
        .put("wakeUp", s.isWakeUpSensor)

    fun listSensors(context: Context): JSONObject {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return JSONObject().put("ok", false).put("error", "SensorManager unavailable")

        val all = sm.getSensorList(Sensor.TYPE_ALL) ?: emptyList()
        val arr = JSONArray()
        val availableAliases = linkedSetOf<String>()
        for (s in all) {
            arr.put(sensorToJson(s))
            val alias = sensorAlias(s.type)
            if (!alias.startsWith("type_")) {
                availableAliases.add(alias)
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("count", all.size)
            .put("standardAliases", JSONArray(availableAliases.toList()))
            .put("activityPermissionGranted", hasActivityPermission(context))
            .put("sensors", arr)
    }

    private fun resolveSensors(sm: SensorManager, queryRaw: String): List<Sensor> {
        val q = queryRaw.trim().lowercase()
        val all = sm.getSensorList(Sensor.TYPE_ALL) ?: return emptyList()

        if (q.isEmpty() || q == "all") {
            // Pick the default sensor for each distinct standard readable sensor type on this device
            val seenTypes = linkedSetOf<Int>()
            val chosen = mutableListOf<Sensor>()
            for (s in all) {
                if (s.reportingMode == Sensor.REPORTING_MODE_ONE_SHOT ||
                    s.reportingMode == Sensor.REPORTING_MODE_SPECIAL_TRIGGER
                ) continue
                if (s.type < 65536 && seenTypes.add(s.type)) {
                    val def = sm.getDefaultSensor(s.type) ?: s
                    chosen.add(def)
                }
            }
            return chosen
        }

        // Common friendly shorthands -> Android Sensor.TYPE_*
        val shorthandType: Int? = when (q) {
            "acc", "accel", "accelerometer" -> Sensor.TYPE_ACCELEROMETER
            "gyro", "gyroscope", "gyrometer" -> Sensor.TYPE_GYROSCOPE
            "mag", "magnetic", "magnetometer", "compass" -> Sensor.TYPE_MAGNETIC_FIELD
            "light", "lux", "als", "ambient_light" -> Sensor.TYPE_LIGHT
            "pressure", "barometer", "baro" -> Sensor.TYPE_PRESSURE
            "prox", "proximity" -> Sensor.TYPE_PROXIMITY
            "gravity", "grav" -> Sensor.TYPE_GRAVITY
            "linear", "linear_acc", "linear_acceleration" -> Sensor.TYPE_LINEAR_ACCELERATION
            "rot", "rotation", "rotation_vector", "orientation" -> Sensor.TYPE_ROTATION_VECTOR
            "game_rot", "game_rotation", "game_rotation_vector" -> Sensor.TYPE_GAME_ROTATION_VECTOR
            "geo_rot", "geomagnetic_rotation_vector" -> Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR
            "humidity", "relative_humidity" -> Sensor.TYPE_RELATIVE_HUMIDITY
            "temp", "temperature", "ambient_temperature" -> Sensor.TYPE_AMBIENT_TEMPERATURE
            "step", "steps", "step_counter" -> Sensor.TYPE_STEP_COUNTER
            "step_detector" -> Sensor.TYPE_STEP_DETECTOR
            "heart", "heart_rate" -> Sensor.TYPE_HEART_RATE
            "hinge", "hinge_angle" -> 36
            else -> q.toIntOrNull()
        }

        if (shorthandType != null) {
            val def = sm.getDefaultSensor(shorthandType)
            if (def != null) return listOf(def)
            val fallback = all.firstOrNull { it.type == shorthandType }
            if (fallback != null) return listOf(fallback)
            return emptyList()
        }

        // Exact or substring match against alias, stringType, or hardware name
        val exact = all.firstOrNull {
            sensorAlias(it.type).equals(q, true) ||
                (it.stringType ?: "").equals(q, true) ||
                it.name.equals(q, true)
        }
        if (exact != null) return listOf(exact)

        val partial = all.firstOrNull {
            sensorAlias(it.type).contains(q, true) ||
                (it.stringType ?: "").contains(q, true) ||
                it.name.contains(q, true)
        }
        return if (partial != null) listOf(partial) else emptyList()
    }

    private fun parseDelayMode(mode: String): Int = when (mode.lowercase()) {
        "fastest" -> SensorManager.SENSOR_DELAY_FASTEST
        "game" -> SensorManager.SENSOR_DELAY_GAME
        "ui" -> SensorManager.SENSOR_DELAY_UI
        else -> SensorManager.SENSOR_DELAY_NORMAL
    }

    private fun eventToJson(sensor: Sensor, event: SensorEvent): JSONObject {
        val vals = JSONArray()
        for (v in event.values) {
            vals.put(if (v.isFinite()) v.toDouble() else 0.0)
        }
        val obj = JSONObject()
            .put("sensor", sensor.name)
            .put("type", sensor.type)
            .put("alias", sensorAlias(sensor.type))
            .put("unit", sensorUnit(sensor.type))
            .put("accuracy", event.accuracy)
            .put("timestampNs", event.timestamp)
            .put("values", vals)

        val labels = sensorAxesLabels(sensor.type)
        if (labels.isNotEmpty()) {
            val named = JSONObject()
            val count = minOf(labels.size, event.values.size)
            for (i in 0 until count) {
                val v = event.values[i]
                named.put(labels[i], if (v.isFinite()) v.toDouble() else 0.0)
            }
            obj.put("named", named)
        }
        return obj
    }

    fun readSensors(
        context: Context,
        query: String = "all",
        samples: Int = 1,
        delayMode: String = "ui",
        timeoutMs: Long = 2000L
    ): JSONObject {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return JSONObject().put("ok", false).put("error", "SensorManager unavailable")

        val targets = resolveSensors(sm, query)
        if (targets.isEmpty()) {
            return JSONObject()
                .put("ok", false)
                .put("error", "Sensor not available on this device: '$query'")
                .put("hint", "Run 'bro-sensor list' to see all sensors present on this device")
        }

        val targetSamples = samples.coerceIn(1, 50)
        val clampedTimeout = timeoutMs.coerceIn(300L, 15_000L)
        val samplingPeriod = parseDelayMode(delayMode)

        val ht = HandlerThread("BroSensorRead").apply { start() }
        val handler = Handler(ht.looper)

        val readingsMap = LinkedHashMap<String, MutableList<JSONObject>>()
        val remainingSensors = AtomicInteger(targets.size)
        val doneLatch = CountDownLatch(1)
        val listeners = mutableListOf<SensorEventListener>()

        try {
            for (sensor in targets) {
                val key = "${sensorAlias(sensor.type)}:${sensor.type}"
                synchronized(readingsMap) { readingsMap[key] = mutableListOf() }
                val sensorDone = AtomicBoolean(false)
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        if (sensorDone.get()) return
                        val rec = eventToJson(sensor, event)
                        val reached = synchronized(readingsMap) {
                            val list = readingsMap[key] ?: return@synchronized false
                            if (list.size < targetSamples) {
                                list.add(rec)
                            }
                            list.size >= targetSamples
                        }
                        if (reached && sensorDone.compareAndSet(false, true)) {
                            sm.unregisterListener(this, sensor)
                            if (remainingSensors.decrementAndGet() <= 0) {
                                doneLatch.countDown()
                            }
                        }
                    }

                    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
                }
                listeners.add(listener)
                val registered = sm.registerListener(listener, sensor, samplingPeriod, handler)
                if (!registered && sensorDone.compareAndSet(false, true)) {
                    if (remainingSensors.decrementAndGet() <= 0) {
                        doneLatch.countDown()
                    }
                }
            }

            doneLatch.await(clampedTimeout, TimeUnit.MILLISECONDS)
        } finally {
            for (l in listeners) {
                try { sm.unregisterListener(l) } catch (_: Exception) {}
            }
            ht.quitSafely()
        }

        val outReadings = JSONArray()
        val noEventYet = JSONArray()
        synchronized(readingsMap) {
            for (sensor in targets) {
                val key = "${sensorAlias(sensor.type)}:${sensor.type}"
                val list = readingsMap[key] ?: emptyList()
                if (list.isNotEmpty()) {
                    if (targetSamples == 1) {
                        outReadings.put(list.first())
                    } else {
                        outReadings.put(
                            JSONObject()
                                .put("sensor", sensor.name)
                                .put("type", sensor.type)
                                .put("alias", sensorAlias(sensor.type))
                                .put("unit", sensorUnit(sensor.type))
                                .put("samples", JSONArray(list))
                        )
                    }
                } else {
                    noEventYet.put(
                        JSONObject()
                            .put("sensor", sensor.name)
                            .put("alias", sensorAlias(sensor.type))
                            .put("reportingMode", reportingModeName(sensor.reportingMode))
                    )
                }
            }
        }

        return JSONObject()
            .put("ok", true)
            .put("query", query)
            .put("matchedCount", targets.size)
            .put("readingsCount", outReadings.length())
            .put("readings", outReadings)
            .put("waitingForChange", noEventYet)
    }

    fun streamSensor(
        context: Context,
        query: String,
        delayMode: String,
        maxSamples: Int,
        durationSec: Int,
        out: OutputStream,
        clientIn: InputStream? = null,
    ) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val targets = if (sm != null) resolveSensors(sm, query) else emptyList()
        if (sm == null || targets.isEmpty()) {
            val err = JSONObject()
                .put("ok", false)
                .put("error", "Sensor not available on this device: '$query'")
                .toString() + "\n"
            val bytes = err.toByteArray(Charsets.UTF_8)
            val hdr = "HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
            return
        }

        val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.UTF_8))
        out.flush()

        val limitSamples = maxSamples.coerceIn(0, 100_000)
        val limitMs = durationSec.coerceIn(1, 300) * 1000L
        val samplingPeriod = parseDelayMode(delayMode)
        val ht = HandlerThread("BroSensorStream").apply { start() }
        val handler = Handler(ht.looper)
        val done = CountDownLatch(1)
        val count = AtomicInteger(0)
        val closed = AtomicBoolean(false)
        val listeners = mutableListOf<SensorEventListener>()

        try {
            for (sensor in targets) {
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        if (closed.get()) return
                        val line = eventToJson(sensor, event).toString() + "\n"
                        try {
                            synchronized(out) {
                                out.write(line.toByteArray(Charsets.UTF_8))
                                out.flush()
                            }
                            val c = count.incrementAndGet()
                            if (limitSamples > 0 && c >= limitSamples) {
                                closed.set(true)
                                done.countDown()
                            }
                        } catch (_: Exception) {
                            closed.set(true)
                            done.countDown()
                        }
                    }

                    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
                }
                listeners.add(listener)
                sm.registerListener(listener, sensor, samplingPeriod, handler)
            }
            val eofWatcher = if (clientIn != null) {
                Thread {
                    try {
                        while (!closed.get()) {
                            if (clientIn.read() == -1) break
                        }
                    } catch (_: Exception) {
                    } finally {
                        closed.set(true)
                        done.countDown()
                    }
                }.apply { isDaemon = true; start() }
            } else null
            done.await(limitMs, TimeUnit.MILLISECONDS)
            eofWatcher?.interrupt()
        } finally {
            closed.set(true)
            for (l in listeners) {
                try { sm.unregisterListener(l) } catch (_: Exception) {}
            }
            ht.quitSafely()
        }
    }

    // =========================================================================
    // 2. ALL CAMERAS (Camera2 API)
    // =========================================================================

    private fun facingName(facing: Int?): String = when (facing) {
        CameraCharacteristics.LENS_FACING_BACK -> "back"
        CameraCharacteristics.LENS_FACING_FRONT -> "front"
        CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
        else -> "unknown"
    }

    private fun hwLevelName(level: Int?): String = when (level) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN"
    }

    fun listCameras(context: Context): JSONObject {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return JSONObject().put("ok", false).put("error", "CameraManager unavailable")

        val arr = JSONArray()
        val ids = try { cm.cameraIdList } catch (_: Exception) { emptyArray() }
        for (id in ids) {
            try {
                val chars = cm.getCameraCharacteristics(id)
                val facing = facingName(chars.get(CameraCharacteristics.LENS_FACING))
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val orient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                val hwLevel = hwLevelName(chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: FloatArray(0)
                val apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES) ?: FloatArray(0)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG)
                    ?.sortedByDescending { it.width * it.height }
                    ?: emptyList()

                val topSizes = JSONArray()
                for (sz in jpegSizes.take(6)) {
                    topSizes.put("${sz.width}x${sz.height}")
                }
                val focalArr = JSONArray()
                for (f in focals) focalArr.put(f.toDouble())
                val apArr = JSONArray()
                for (a in apertures) apArr.put(a.toDouble())

                arr.put(
                    JSONObject()
                        .put("id", id)
                        .put("facing", facing)
                        .put("hasFlash", hasFlash)
                        .put("sensorOrientation", orient)
                        .put("hardwareLevel", hwLevel)
                        .put("focalLengthsMm", focalArr)
                        .put("apertures", apArr)
                        .put("maxJpegWidth", jpegSizes.firstOrNull()?.width ?: 0)
                        .put("maxJpegHeight", jpegSizes.firstOrNull()?.height ?: 0)
                        .put("sampleResolutions", topSizes)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Camera $id query warning: ${e.message}")
            }
        }

        return JSONObject()
            .put("ok", true)
            .put("cameraPermissionGranted", hasCameraPermission(context))
            .put("count", arr.length())
            .put("cameras", arr)
    }

    @SuppressLint("MissingPermission")
    fun capturePhoto(
        context: Context,
        cameraIdArg: String? = null,
        facingArg: String? = null,
        targetWidth: Int = 1280,
        flashMode: String = "off",
        jpegQuality: Int = 90
    ): PhotoResult = synchronized(cameraLock) {
        if (!hasCameraPermission(context)) {
            return PhotoResult(
                ok = false,
                error = "CAMERA permission not granted. Run 'bro-camera grant' to allow camera access."
            )
        }
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return PhotoResult(ok = false, error = "CameraManager unavailable")

        val ids = try { cm.cameraIdList } catch (e: Exception) {
            return PhotoResult(ok = false, error = "Failed to enumerate cameras: ${e.message}")
        }
        if (ids.isEmpty()) {
            return PhotoResult(ok = false, error = "No cameras found on this device")
        }

        // Resolve camera ID by explicit ID or facing ("back" / "front" / "external")
        val resolvedId: String = when {
            !cameraIdArg.isNullOrBlank() -> {
                if (ids.contains(cameraIdArg)) cameraIdArg
                else return PhotoResult(ok = false, error = "Camera ID '$cameraIdArg' not found (available: ${ids.joinToString()})")
            }
            !facingArg.isNullOrBlank() -> {
                val want = facingArg.lowercase()
                ids.firstOrNull { id ->
                    facingName(cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)) == want
                } ?: return PhotoResult(ok = false, error = "No '$facingArg' camera found on this device")
            }
            else -> {
                ids.firstOrNull { id ->
                    facingName(cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)) == "back"
                } ?: ids.first()
            }
        }

        val chars = cm.getCameraCharacteristics(resolvedId)
        val facing = facingName(chars.get(CameraCharacteristics.LENS_FACING))
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return PhotoResult(ok = false, error = "Camera $resolvedId has no stream configuration map")

        val jpegSizes = streamMap.getOutputSizes(ImageFormat.JPEG)
            ?: return PhotoResult(ok = false, error = "Camera $resolvedId does not support JPEG output")
        val clampedW = targetWidth.coerceIn(320, 8192)
        val chosenJpeg = jpegSizes.minByOrNull { abs(it.width - clampedW) } ?: jpegSizes.first()

        // Small YUV preview surface so AE/AWB/AF can converge across ~12 warmup frames before still shot
        val yuvSizes = streamMap.getOutputSizes(ImageFormat.YUV_420_888)
        val chosenPreview = yuvSizes?.minByOrNull { abs(it.width - 640) } ?: Size(640, 480)

        val t0 = System.currentTimeMillis()
        val ht = HandlerThread("BroCamera2").apply { start() }
        val handler = Handler(ht.looper)

        var camDevice: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val jpegReader = ImageReader.newInstance(chosenJpeg.width, chosenJpeg.height, ImageFormat.JPEG, 2)
        val previewReader = ImageReader.newInstance(chosenPreview.width, chosenPreview.height, ImageFormat.YUV_420_888, 3)

        try {
            val openLatch = CountDownLatch(1)
            val openError = AtomicReference<String?>(null)
            val openedRef = AtomicReference<CameraDevice?>(null)

            cm.openCamera(resolvedId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    openedRef.set(camera)
                    openLatch.countDown()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    openError.set("Camera disconnected")
                    openLatch.countDown()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    openError.set("CameraDevice error code $error")
                    openLatch.countDown()
                }
            }, handler)

            if (!openLatch.await(8, TimeUnit.SECONDS)) {
                return PhotoResult(ok = false, error = "Timed out opening camera $resolvedId")
            }
            camDevice = openedRef.get()
            if (camDevice == null) {
                return PhotoResult(ok = false, error = openError.get() ?: "Failed to open camera $resolvedId")
            }

            // Drain warmup preview frames
            val warmupFrames = AtomicInteger(0)
            val warmupLatch = CountDownLatch(1)
            previewReader.setOnImageAvailableListener({ r ->
                val img = try { r.acquireLatestImage() } catch (_: Exception) { null }
                img?.close()
                if (warmupFrames.incrementAndGet() >= 10) {
                    warmupLatch.countDown()
                }
            }, handler)

            val photoBytesRef = AtomicReference<ByteArray?>(null)
            val photoLatch = CountDownLatch(1)
            jpegReader.setOnImageAvailableListener({ r ->
                val img = try { r.acquireLatestImage() } catch (_: Exception) { null }
                if (img != null) {
                    try {
                        val buf = img.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        photoBytesRef.set(bytes)
                    } finally {
                        img.close()
                        photoLatch.countDown()
                    }
                }
            }, handler)

            val sessionLatch = CountDownLatch(1)
            val sessionRef = AtomicReference<CameraCaptureSession?>(null)
            @Suppress("DEPRECATION")
            camDevice.createCaptureSession(
                listOf(previewReader.surface, jpegReader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        sessionRef.set(s)
                        sessionLatch.countDown()
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        sessionLatch.countDown()
                    }
                },
                handler
            )

            if (!sessionLatch.await(6, TimeUnit.SECONDS)) {
                return PhotoResult(ok = false, error = "Timed out configuring Camera2 session")
            }
            session = sessionRef.get()
                ?: return PhotoResult(ok = false, error = "Camera2 session configure failed")

            // Phase 1: Warmup AE / AWB / AF on preview surface
            val useTorch = hasFlash && (flashMode.equals("on", true) || flashMode.equals("torch", true))
            val previewReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewReader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                if (useTorch) {
                    set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
                }
            }
            session.setRepeatingRequest(previewReq.build(), null, handler)
            warmupLatch.await(900, TimeUnit.MILLISECONDS)

            // Phase 2: High-res still JPEG capture
            val stillReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(jpegReader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.JPEG_QUALITY, jpegQuality.coerceIn(40, 100).toByte())
                set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation)
                if (useTorch) {
                    set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
                }
            }

            session.stopRepeating()
            session.capture(stillReq.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {}
            }, handler)

            if (!photoLatch.await(8, TimeUnit.SECONDS)) {
                return PhotoResult(ok = false, error = "Timed out waiting for JPEG image")
            }
            val bytes = photoBytesRef.get()
                ?: return PhotoResult(ok = false, error = "Empty JPEG capture")

            return PhotoResult(
                ok = true,
                jpegBytes = bytes,
                cameraId = resolvedId,
                facing = facing,
                width = chosenJpeg.width,
                height = chosenJpeg.height,
                captureMs = System.currentTimeMillis() - t0
            )
        } catch (e: Exception) {
            Log.e(TAG, "capturePhoto failed", e)
            return PhotoResult(ok = false, error = e.message ?: e.toString())
        } finally {
            try { session?.close() } catch (_: Exception) {}
            try { camDevice?.close() } catch (_: Exception) {}
            try { jpegReader.close() } catch (_: Exception) {}
            try { previewReader.close() } catch (_: Exception) {}
            ht.quitSafely()
        }
    }

    // =========================================================================
    // 3. LOCATION (GPS / Network / Fused)
    // =========================================================================

    private fun locationToJson(loc: Location, isFresh: Boolean): JSONObject {
        val ageSec = ((System.currentTimeMillis() - loc.time).coerceAtLeast(0L)) / 1000.0
        return JSONObject()
            .put("ok", true)
            .put("provider", loc.provider ?: "unknown")
            .put("latitude", loc.latitude)
            .put("longitude", loc.longitude)
            .put("altitudeM", loc.altitude)
            .put("accuracyM", loc.accuracy.toDouble())
            .put("speedMps", loc.speed.toDouble())
            .put("bearingDeg", loc.bearing.toDouble())
            .put("timestampMs", loc.time)
            .put("ageSec", String.format(Locale.US, "%.1f", ageSec).toDouble())
            .put("isFresh", isFresh)
    }

    @SuppressLint("MissingPermission")
    fun getLocation(context: Context, providerPref: String = "auto", timeoutSec: Int = 8): JSONObject {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return JSONObject().put("ok", false).put("error", "LocationManager unavailable")

        val allProviders = try { lm.allProviders } catch (_: Exception) { emptyList() }
        val enabledProviders = allProviders.filter {
            try { lm.isProviderEnabled(it) } catch (_: Exception) { false }
        }

        if (!hasLocationPermission(context)) {
            return JSONObject()
                .put("ok", false)
                .put("locationPermissionGranted", false)
                .put("providers", JSONArray(allProviders))
                .put("enabledProviders", JSONArray(enabledProviders))
                .put("error", "Location permission not granted. Run 'bro-location grant' to allow location access.")
        }

        val chosenProvider = when {
            providerPref != "auto" && allProviders.contains(providerPref) -> providerPref
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && enabledProviders.contains(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            enabledProviders.contains(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            enabledProviders.contains(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            enabledProviders.isNotEmpty() -> enabledProviders.first()
            else -> null
        }

        val freshRef = AtomicReference<Location?>(null)
        if (chosenProvider != null) {
            val latch = CountDownLatch(1)
            val clampedSec = timeoutSec.coerceIn(1, 30)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val cancel = CancellationSignal()
                try {
                    lm.getCurrentLocation(chosenProvider, cancel, context.mainExecutor) { loc ->
                        freshRef.set(loc)
                        latch.countDown()
                    }
                    if (!latch.await(clampedSec.toLong(), TimeUnit.SECONDS)) {
                        cancel.cancel()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "getCurrentLocation warning: ${e.message}")
                }
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        freshRef.set(location)
                        latch.countDown()
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                }
                try {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(chosenProvider, listener, Looper.getMainLooper())
                    latch.await(clampedSec.toLong(), TimeUnit.SECONDS)
                } catch (e: Exception) {
                    Log.w(TAG, "requestSingleUpdate warning: ${e.message}")
                } finally {
                    try { lm.removeUpdates(listener) } catch (_: Exception) {}
                }
            }
        }

        val fresh = freshRef.get()
        if (fresh != null) {
            return locationToJson(fresh, true)
                .put("locationPermissionGranted", true)
                .put("enabledProviders", JSONArray(enabledProviders))
        }

        // Fallback to newest cached lastKnownLocation across available providers
        var bestLast: Location? = null
        for (p in allProviders) {
            val candidate = try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
            if (candidate != null && (bestLast == null || candidate.time > bestLast.time)) {
                bestLast = candidate
            }
        }
        if (bestLast != null) {
            return locationToJson(bestLast, false)
                .put("locationPermissionGranted", true)
                .put("enabledProviders", JSONArray(enabledProviders))
        }

        return JSONObject()
            .put("ok", false)
            .put("locationPermissionGranted", true)
            .put("providers", JSONArray(allProviders))
            .put("enabledProviders", JSONArray(enabledProviders))
            .put("error", "No location fix available yet (ensure Location Services are ON)")
    }

    // =========================================================================
    // 4. UNIFIED DEVICE HARDWARE CAPABILITY SUMMARY
    // =========================================================================

    fun hardwareSummary(context: Context): JSONObject {
        val pm = context.packageManager
        val sensors = listSensors(context)
        val cameras = listCameras(context)
        val gpu = BroNativeCompute.gpuInfo()
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locProviders = try { lm?.allProviders ?: emptyList() } catch (_: Exception) { emptyList() }
        @Suppress("DEPRECATION")
        val hasVibrator = try {
            (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.hasVibrator() == true
        } catch (_: Exception) { false }

        val features = JSONObject()
            .put("camera", pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
            .put("cameraFlash", pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH))
            .put("microphone", pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
            .put("gps", pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS))
            .put("networkLocation", pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_NETWORK))
            .put("bluetooth", pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH))
            .put("bluetoothLe", pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE))
            .put("nfc", pm.hasSystemFeature(PackageManager.FEATURE_NFC))
            .put("wifi", pm.hasSystemFeature(PackageManager.FEATURE_WIFI))
            .put("telephony", pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
            .put("fingerprint", pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT))
            .put("vibrator", hasVibrator)
            .put("vulkanCompute", gpu.optBoolean("vulkanAvailable", false))

        val permissions = JSONObject()
            .put("microphone", BroAudioBridge.hasMicPermission(context))
            .put("camera", hasCameraPermission(context))
            .put("location", hasLocationPermission(context))
            .put("activityRecognition", hasActivityPermission(context))

        return JSONObject()
            .put("ok", true)
            .put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("androidRelease", Build.VERSION.RELEASE)
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("socModel", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE)
            .put("cpus", Runtime.getRuntime().availableProcessors())
            .put("features", features)
            .put("permissions", permissions)
            .put("gpu", gpu)
            .put("camerasCount", cameras.optInt("count", 0))
            .put("cameras", cameras.optJSONArray("cameras") ?: JSONArray())
            .put("sensorsCount", sensors.optInt("count", 0))
            .put("sensorAliases", sensors.optJSONArray("standardAliases") ?: JSONArray())
            .put("audioMicsCount", BroAudioBridge.inputs.value.size)
            .put("audioSpeakersCount", BroAudioBridge.outputs.value.size)
            .put("locationProviders", JSONArray(locProviders))
    }
}
