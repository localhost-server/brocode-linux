package dev.brocode.terminal

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Auto-provisions the built-in global Antigravity CLI (agy) plugin under
 * ~/.gemini/config/plugins/brocode-android/ containing:
 *  - plugin.json
 *  - rules/AGENTS.md (always-on concise Android hardware CLI cheatsheet + live device profile)
 *  - skills/brocode-android/SKILL.md (full on-demand reference & workflows)
 *
 * Runs on every app startup/update (before or after agy is installed) without
 * modifying user config.json or other plugins.
 */
object BroAgyPluginProvisioner {
    private const val TAG = "BroAgyPlugin"

    fun install(context: Context, rootfsDir: File) {
        val pluginJson = """
            {
              "name": "brocode-android",
              "version": "0.1.0",
              "description": "Native Android hardware, volume, audio, torch, sensor, Camera2, location, and Vulkan GPU CLI integration for BroCode Linux (BroCU).",
              "author": "BroCode Linux",
              "homepage": "https://localhost-server.github.io/brocode-linux/",
              "repository": "https://github.com/localhost-server/brocode-linux"
            }
        """.trimIndent() + "\n"

        val deviceInfoBlock = buildDeviceInfoMarkdown(context)

        val agentsMd = """
            # BroCode Linux (BroCU) — Native Android Hardware Bridge

            You are running inside **BroCode Linux (BroCU)**, an Ubuntu 24.04.5 LTS ARM64 userland on an Android device bridged directly to Android hardware via `/usr/local/bin/bro-*` commands.
        """.trimIndent() + "\n\n" + deviceInfoBlock + "\n\n" + """
            ## Core Rules
            - You already know this device's static specs above — answer hardware/model/sensor-availability questions immediately without redundant shell calls, and use `bro-*` commands for live readings or actions.
            - **ALWAYS use `bro-*` CLI commands** for Android device control, hardware telemetry, sensors, camera, location, audio routing, clipboard, notifications, URLs, and GPU/native offload.
            - **NEVER** attempt desktop-only tools like `amixer`, `wpctl`, `pactl set-sink-volume`, `brightnessctl`, `v4l2`, `gpsd`, or `adb` to control this device — they do not reach Android hardware here.
            - Every `bro-*` command supports `--help` and returns clean JSON or structured text.
            - If a command reports a missing Android runtime permission (`camera`, `location`, `microphone`, `activity`), run `<cmd> grant` once to trigger the Android permission dialog, ask the user to tap Allow, then retry.

            ## Quick Command Cheatsheet
            - **Volume:** `bro-volume` (list all streams + `%`) | `bro-volume [music|ring|notification|alarm|system|call] <0..N|50%|+10%|-10%|+2|-2|up|down|mute|max>` (default stream: `music`)
            - **Audio / Voice:** `bro-audio devices` | `bro-audio mic <id|auto>` | `bro-audio speaker <id|auto>` | `bro-audio test` | `bro-audio test-mic [sec] [--playback]` | `bro-audio grant` (plus `pw-record`, `pw-play`, `arecord`, `aplay`, `pactl`)
            - **Flashlight:** `bro-torch <on|off|toggle|status>`
            - **Vibrate:** `bro-vibrate [ms]` or `bro-vibrate -d <ms>` (10..5000, default 250)
            - **Speak aloud (TTS):** `bro-tts-speak "<text>"`
            - **Toast / Notification:** `bro-toast "<msg>"` | `bro-notification -t "<title>" -c "<body>"`
            - **Open URL / File:** `bro-open <url-or-path>` (alias: `xdg-open`)
            - **Clipboard / Share:** `bro-clipboard-get` | `bro-clipboard-set "<text>"` | `bro-share "<text-or-file>"`
            - **Battery & Wi-Fi:** `bro-battery-status` | `bro-wifi-connectioninfo`
            - **Full Hardware Discovery:** `bro-hardware [--json]`
            - **Sensors (Zero Idle Drain):** `bro-sensor list [--json]` | `bro-sensor read <acc|gyro|light|magnetic|pressure|proximity|all> [--json]` | `bro-sensor stream <sensor> [-n N] [-t sec] [--delay ui|game|fastest]`
            - **Camera2 Photos:** `bro-camera info [--json]` | `bro-camera photo <out.jpg> [--facing back|front] [--id N] [--width 1280] [--flash on|off] [--quality 90]` | `bro-camera grant`
            - **GPS / Location:** `bro-location [--provider auto|gps|network|fused] [--timeout 8]` | `bro-location grant`
            - **Vulkan 1.3 GPU & Native Compute:** `bro-gpu <info|matmul|fma|bench>` | `bro-native <info|matmul|fsbench|exec>`
            - **Heavy Builds & Wake Lock:** `bro-boost <command>` (all cores + auto-releasing wake lock) | `bro-wake-lock [status]` | `bro-wake-unlock`
            - **Shared Storage & Packages:** `bro-setup-storage` / `bro-unlink-storage` (`/sdcard` <-> `~/storage/*`) | `pkg <install|upgrade|search|remove>`

            For multi-step sensor streaming, Camera2 workflows, audio routing, or GPU compute recipes, load the `brocode-android` skill.
        """.trimIndent() + "\n"

        val skillMd = """
            ---
            name: brocode-android
            description: >-
              Control and query this Android device natively from BroCode Linux (BroCU) using built-in
              bro-* commands: volume, audio mic/speaker routing, flashlight, vibration, TTS, toasts,
              notifications, opening URLs/files, clipboard, sharing, battery, Wi-Fi, hardware sensors
              (JSON snapshots & real-time NDJSON streams), Camera2 photo capture, GPS/location,
              zero-root Vulkan 1.3 GPU compute, native host offload, wake locks, and storage linking.
              Use whenever the user asks to interact with Android hardware, device settings, media
              volume, sensors, camera, location, or heavy on-device compute.
            ---

            # BroCode Linux (`bro-*`) Android Hardware & Device Skill

            All commands talk to BroCode Linux's local Android bridge on `127.0.0.1:14321` and run natively inside Ubuntu without root or ADB.

            ## 1. Volume & Audio Controls
            - **Inspect all streams:** `bro-volume` -> JSON array with `stream`, `volume`, `max_volume`, `percent`.
            - **Adjust volume (works identically on any device regardless of max_volume 15 vs 160):**
              - `bro-volume 50%` (sets `music` to 50%)
              - `bro-volume +10%` / `bro-volume -10%` / `bro-volume up` / `bro-volume down`
              - `bro-volume music mute` / `bro-volume music max`
              - `bro-volume ring 80%` / `bro-volume alarm max` / `bro-volume notification 50%` / `bro-volume system 30%` / `bro-volume call 70%`
            - **Mic & speaker routing (built-in, USB-C, Bluetooth SCO/LE):**
              - `bro-audio devices` (inspects hardware IDs & active routing)
              - `bro-audio mic <id|auto>` / `bro-audio speaker <id|auto>`
              - `bro-audio test` (plays speaker verification chime)
              - `bro-audio test-mic [sec] [--playback]` (live terminal mic VU meter + routed mic check)
              - `bro-audio grant` (prompts for `RECORD_AUDIO` permission if denied)
            - **Text-to-speech:** `bro-tts-speak "Your build is complete"`

            ## 2. Flashlight, Haptics, Notifications, UI & System Info
            - **Torch:** `bro-torch on` | `bro-torch off` | `bro-torch toggle` | `bro-torch status`
            - **Vibrate:** `bro-vibrate 300` (milliseconds, 10..5000; default 250)
            - **Toast & Notification:** `bro-toast "Saved"` | `bro-notification -t "Title" -c "Message"`
            - **Open URLs or files in Android apps:** `bro-open https://example.com` or `bro-open ./out.jpg`
            - **Clipboard & Share sheet:** `bro-clipboard-get`, `bro-clipboard-set "text"`, `bro-share file.txt`
            - **Telemetry:** `bro-battery-status` (JSON), `bro-wifi-connectioninfo` (JSON), `bro-hardware --json`

            ## 3. Dynamic Hardware Sensors (`bro-sensor`)
            Sensors are discovered dynamically per device via `SensorManager.TYPE_ALL` and auto-unregister on exit (**zero idle battery drain**).
            - **List available sensors & aliases:** `bro-sensor list` or `bro-sensor list --json`
            - **One-shot JSON snapshot:** `bro-sensor read gyro --json` (or `acc`, `light`, `magnetic`, `pressure`, `proximity`, `gravity`, `rotation`, `all`)
            - **Real-time NDJSON stream (1 JSON object per line):**
              ```bash
              bro-sensor stream gyro --delay game -n 20
              ```
              Each line contains `{"timestampNs":..., "sensor":..., "alias":..., "values":[x,y,z], "accuracy":3, "unit":"rad/s"}`.
            - **Python live consumer pattern:**
              ```python
              import json, subprocess
              proc = subprocess.Popen(
                  ["bro-sensor", "stream", "acc", "--delay", "game", "-n", "10"],
                  stdout=subprocess.PIPE, text=True
              )
              for line in proc.stdout:
                  sample = json.loads(line)
                  print(sample["values"])
              ```

            ## 4. Camera2 Photo Capture & GPS/Location
            - **Camera info:** `bro-camera info` (lists `id`, `facing`, `hasFlash`, max resolution, `hardwareLevel`, and permission state).
            - **If permission denied:** Run `bro-camera grant`, tell the user to tap Allow on Android, then capture:
              `bro-camera photo photo.jpg --facing back --width 1280 --flash off --quality 90`
            - **Location:** Run `bro-location --provider auto --timeout 8` (providers: `auto|gps|network|fused`). If permission denied, run `bro-location grant` first.

            ## 5. High-Speed Compute, Vulkan 1.3 GPU & Storage
            - **Heavy builds (keeps CPU + Wi-Fi awake even with screen off):** `bro-boost <command>` (auto-releases wake lock on exit).
            - **Vulkan 1.3 GPU compute:** `bro-gpu info`, `bro-gpu bench 1024`, `bro-gpu matmul 1024 5`, `bro-gpu fma`
            - **Zero-PRoot native host compute / fast directory scan:** `bro-native info`, `bro-native fsbench /usr/lib --hash`, `bro-native exec <busybox-cmd>`
            - **Shared `/sdcard` storage:** Isolated by default. Run `bro-setup-storage` to opt-in mount at `~/storage/*`, or `bro-unlink-storage` to re-isolate.

            ## 6. Troubleshooting
            - If any `bro-*` command fails with connection refused, verify the BroCU Android foreground service is active.
            - If `bro-volume` returns HTTP 403 on `ring`/`notification`, Android Do Not Disturb is active — inform the user or adjust `music`/`alarm` instead.
        """.trimIndent() + "\n"

        val homeDirs = listOf(File(rootfsDir, "home/bro"), File(rootfsDir, "root"))
        for (homeDir in homeDirs) {
            if (!homeDir.exists()) continue
            try {
                val pluginDir = File(homeDir, ".gemini/config/plugins/brocode-android")
                val rulesDir = File(pluginDir, "rules")
                val skillDir = File(pluginDir, "skills/brocode-android")
                rulesDir.mkdirs()
                skillDir.mkdirs()

                val files = listOf(
                    File(pluginDir, "plugin.json") to pluginJson,
                    File(rulesDir, "AGENTS.md") to agentsMd,
                    File(skillDir, "SKILL.md") to skillMd
                )
                for ((f, content) in files) {
                    if (!f.isFile || runCatching { f.readText() }.getOrNull() != content) {
                        f.writeText(content)
                    }
                    f.setReadable(true, false)
                    f.setWritable(true, false)
                }
                for (d in listOf(
                    File(homeDir, ".gemini"),
                    File(homeDir, ".gemini/config"),
                    File(homeDir, ".gemini/config/plugins"),
                    pluginDir,
                    rulesDir,
                    File(pluginDir, "skills"),
                    skillDir
                )) {
                    d.setReadable(true, false)
                    d.setWritable(true, false)
                    d.setExecutable(true, false)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to install agy brocode-android plugin in ${homeDir.name}: ${e.message}")
            }
        }
    }

    private fun buildDeviceInfoMarkdown(context: Context): String {
        return try {
            if (BroAudioBridge.inputs.value.isEmpty() && BroAudioBridge.outputs.value.isEmpty()) {
                BroAudioBridge.refreshDevices(context)
            }
            val hw = BroSensorBridge.hardwareSummary(context)
            val model = hw.optString("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            val soc = hw.optString("socModel", Build.HARDWARE)
            val androidRel = hw.optString("androidRelease", Build.VERSION.RELEASE)
            val sdkInt = hw.optInt("sdkInt", Build.VERSION.SDK_INT)
            val cpus = hw.optInt("cpus", Runtime.getRuntime().availableProcessors())
            val gpuObj = hw.optJSONObject("gpu")
            val gpuLine = if (gpuObj != null && gpuObj.optBoolean("vulkanAvailable", false)) {
                "${gpuObj.optString("deviceName", "Vulkan GPU")} (Vulkan ${gpuObj.optString("apiVersion", "1.3")}, ${gpuObj.optLong("deviceLocalHeapMb", 0)} MB)"
            } else {
                "No Vulkan compute GPU detected"
            }
            val camArr = hw.optJSONArray("cameras")
            val camList = buildList {
                if (camArr != null) {
                    for (i in 0 until camArr.length()) {
                        val c = camArr.optJSONObject(i) ?: continue
                        val flashTag = if (c.optBoolean("hasFlash", false)) "+flash" else ""
                        add("id=${c.optString("id")}:${c.optString("facing")}${flashTag}(${c.optInt("maxJpegWidth")}x${c.optInt("maxJpegHeight")})")
                    }
                }
            }
            val camSummary = if (camList.isEmpty()) "none" else "${camList.size} (${camList.joinToString(", ")})"
            val sensorAliasesArr = hw.optJSONArray("sensorAliases")
            val aliases = buildList {
                if (sensorAliasesArr != null) {
                    for (i in 0 until sensorAliasesArr.length()) {
                        val a = sensorAliasesArr.optString(i, "")
                        if (a.isNotBlank()) add(a)
                    }
                }
            }
            val sensorsCount = hw.optInt("sensorsCount", 0)
            val sensorsSummary = if (aliases.isEmpty()) "$sensorsCount detected" else "$sensorsCount detected (${aliases.joinToString(", ")})"
            val locArr = hw.optJSONArray("locationProviders")
            val locProviders = buildList {
                if (locArr != null) {
                    for (i in 0 until locArr.length()) {
                        val p = locArr.optString(i, "")
                        if (p.isNotBlank()) add(p)
                    }
                }
            }.ifEmpty { listOf("none") }
            val featObj = hw.optJSONObject("features")
            val feats = buildList {
                if (featObj != null) {
                    val keys = featObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (featObj.optBoolean(k, false)) add(k)
                    }
                }
            }
            val micsCount = hw.optInt("audioMicsCount", 0)
            val speakersCount = hw.optInt("audioSpeakersCount", 0)
            """
            ## This Device (Auto-Detected at Launch)
            - **Device:** $model (SoC: `$soc`, Android $androidRel / SDK $sdkInt, $cpus ARM64 CPU cores)
            - **Vulkan GPU:** $gpuLine
            - **Cameras:** $camSummary
            - **Sensors:** $sensorsSummary
            - **Audio:** $micsCount mic(s), $speakersCount speaker(s) | **Location providers:** ${locProviders.joinToString(", ")}
            - **Hardware features:** ${feats.joinToString(", ")}
            """.trimIndent()
        } catch (e: Exception) {
            Log.w(TAG, "Device summary snapshot fallback: ${e.message}")
            """
            ## This Device (Auto-Detected at Launch)
            - **Device:** ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT}, ${Runtime.getRuntime().availableProcessors()} ARM64 CPU cores)
            """.trimIndent()
        }
    }
}
