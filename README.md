<p align="center">
  <img src="docs/assets/brocode-icon-512.png" width="128" alt="BroCode Linux Icon" />
</p>

<h1 align="center">BroCode Linux</h1>

<p align="center">
  <strong>Self-Contained Ubuntu 24.04.5 LTS Linux Terminal for Android</strong><br />
  Standalone APK &middot; Zero Root &middot; Zero Manual Setup &middot; Open Source (Apache-2.0)
</p>

<p align="center">
  <a href="https://github.com/localhost-server/brocode-linux/releases/latest"><img src="https://img.shields.io/github/v/release/localhost-server/brocode-linux?style=flat-square&color=FF7A18" alt="Latest Release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square" alt="Apache-2.0 License" /></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fadd%2Fhttps%3A%2F%2Fgithub.com%2Flocalhost-server%2Fbrocode-linux"><img src="https://img.shields.io/badge/Obtainium-1--Click%20Auto--Update-8b5cf6?style=flat-square" alt="Add to Obtainium" /></a>
  <a href="https://localhost-server.github.io/brocode-linux/"><img src="https://img.shields.io/badge/Docs-Website-22c55e?style=flat-square" alt="Official Website" /></a>
</p>

<p align="center">
  <strong>Official Website:</strong> <a href="https://localhost-server.github.io/brocode-linux/">https://localhost-server.github.io/brocode-linux/</a>
</p>

<p align="center">
  <img src="screenshots/brocode-demo.gif" width="840" alt="BroCode Linux Interactive Ubuntu 24.04 + /voice Audio Bridge Demo" />
</p>

---

## Direct Downloads (`v0.1.0` — 100% Free & Open Source)

| Platform | Download | Details |
| :--- | :--- | :--- |
| **Android 8.0+ (`arm64-v8a`)** | [**Download `brocode-linux-0.1.0-arm64.apk`**](https://github.com/localhost-server/brocode-linux/releases/latest/download/brocode-linux-0.1.0-arm64.apk) | Lightweight `~8.2 MB` standalone APK &bull; Bundles PRoot, BusyBox, Vulkan compute &amp; audio bridge; downloads SHA-256-verified Ubuntu 24.04.5 LTS ARM64 on first launch |
| **PC Bridge (`Windows / Linux / macOS`)** | [**`brocu.sh`**](https://raw.githubusercontent.com/localhost-server/brocode-linux/main/brocu.sh) &bull; [**`brocu.ps1`**](https://raw.githubusercontent.com/localhost-server/brocode-linux/main/brocu.ps1) | Cross-platform PC bridge (Bash on Linux/macOS, PowerShell on Windows 10/11) &bull; USB/Wireless ADB auto-discovery (`5000–6000`), interactive PTY shell, tab mirror &amp; reconnect, exec &amp; key-auth SSH |
| **SHA-256 Checksums** | [**`SHA256SUMS.txt`**](https://github.com/localhost-server/brocode-linux/releases/latest/download/SHA256SUMS.txt) | Verify integrity of official release APK |

> **Auto-Updates on Android via [Obtainium](https://github.com/ImranR98/Obtainium):** Tap [**Add to Obtainium (1-Click)**](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fadd%2Fhttps%3A%2F%2Fgithub.com%2Flocalhost-server%2Fbrocode-linux) or paste `https://github.com/localhost-server/brocode-linux` into Obtainium to receive automatic APK updates directly from GitHub Releases.

---

## Key Features

- **Self-Contained Ubuntu 24.04.5 LTS (`arm64`) — Standalone APK, Zero Root:**
  - Bundles Android 8–16+ SELinux-compliant PRoot (`AOXP` with automatic 64KB-page compatibility fallback) and static BusyBox inside a lightweight `~8.2 MB` APK, then automatically downloads and SHA-256-verifies Canonical's official Ubuntu 24.04.5 LTS ARM64 rootfs on first launch (cached in Android app cache for fast offline **Reset Container**).
  - Provisions a `sudo`-enabled `bro` user, standard `apt` / `pkg` package management, and `pip` out of the box.
- **Native Android Audio Bridge for `/voice` & Linux Audio Tools:**
  - Bridges Android's `AudioRecord` (with hardware Acoustic Echo Cancellation & Noise Suppression) and low-latency `AudioTrack` directly into Ubuntu over loopback — no external PulseAudio daemon or companion apps needed.
  - Exposes drop-in `pw-record`, `pw-play`, `arecord`, `aplay`, `parec`, `paplay`, `pactl`, and `bro-audio` shims inside `/usr/local/bin` so Google Antigravity CLI (`/voice` live & dictate) and standard Linux audio commands work immediately.
  - Dynamically detects built-in, wired, USB-C, Classic Bluetooth (SCO/A2DP), and Bluetooth LE Audio mics & speakers — automatically entering `MODE_IN_COMMUNICATION` duplex routing for Bluetooth earbuds **and** hardware speakerphone AEC (`16 kHz VOIP_RX`) for built-in speakers so `/voice duplex on` works cleanly even without headphones, with live hardware routing + mic levels under **⋮ → Audio (Mic & Speakers)**.
- **Auto-Provisioned Google Antigravity CLI (`agy`) + Native Android Plugin (`brocode-android`):**
  - Automatically installs `curl`, `git`, `python3`, `tzdata`, and `agy` on first launch, and bundles an auto-provisioned global `agy` plugin (`~/.gemini/config/plugins/brocode-android/`) with a live auto-detected device hardware profile (model, SoC, Vulkan GPU, cameras, sensors) + always-on rule & detailed skill so `agy` natively controls Android volume, flashlight, sensors, Camera2, location, audio routing, clipboard, and Vulkan GPU on turn 1.
- **Immersive Multi-Tab Native Terminal UI (`BroCU`) with AMOLED Custom Styling:**
  - Embedded native `TerminalView` emulator with on-demand immersive full screen (tap the fullscreen toggle pinned on the rightmost end of the single-row extra-keys bar — featuring `ESC`, `TAB`, `CTRL`, `ALT`, arrows, and **`F1`–`F10` function keys** with `CTRL`/`ALT` modifier support for voice/TUI controls — and swipe down from the top edge in full screen to reveal tabs).
  - Compact draggable multi-tab sessions (`Tab1`, persistent `BTab1`, live `SSH1`/`SSH2`) with a **permanently visible `+` button** & auto-scroll, browser-style right-neighbor tab-close focus, active-tab-only `×` close protection, 7 dark color palettes, **unlimited 2D HSV color pickers** for Border, UI Text, Terminal Text, Prompt (`bro@localhost` locally / `bro@<wifi-ip>` over SSH), and Terminal Background, plus **`0%–100%` stepped transparency** (`100%` = pure-text AMOLED mode with zero borders/fills across tabs, `⋮` menu, extra keys, and popups).
  - Adjustable font size, Gboard suggestions/swipe toggle, URL picker, transcript sharing, and built-in GitHub release update check under **⋮ → About BroCU**.
- **Dynamic Device Sensors, Camera2 Photo & GPS/Location Bridge (`bro-sensor`, `bro-camera`, `bro-location`, `bro-hardware`):**
  - Automatically discovers whatever hardware sensors (`SensorManager.TYPE_ALL` — accelerometer, gyroscope, magnetometer, light, proximity, barometer, gravity, rotation vectors, step counter, hinge angle, etc.), Camera2 lenses (`back`/`front`/ultrawide/telephoto), and location providers exist on your specific device.
  - Supports structured JSON snapshots (`bro-sensor read gyro --json`), real-time unbuffered **NDJSON telemetry streams** (`bro-sensor stream acc --delay game`) for Python/Node/AI tools with **zero idle battery drain** (listeners auto-unregister on exit), and 2-phase AE/AF Camera2 JPEG photo capture (`bro-camera photo out.jpg`) with opt-in permissions.
- **Built-In Android Hardware CLI Bridge (`bro-*` Commands):**
  - Interact with Android directly from Ubuntu bash via loopback (`127.0.0.1:14321`): `bro-open`/`xdg-open`, `bro-clipboard-get`/`set`, `bro-toast`, `bro-notification`, `bro-battery-status`, `bro-wifi-connectioninfo`, `bro-volume`, `bro-tts-speak`, `bro-torch`, `bro-vibrate`, `bro-share`, `bro-wake-lock`/`unlock`, and `bro-boost`.
- **All-Core Compute Boost (`bro-boost`) & Zero-Root Vulkan GPU / Native Compute (`bro-gpu`, `bro-native`):**
  - Automatic all-core parallel defaults (`MAKEFLAGS`, `CARGO_BUILD_JOBS`, `CMAKE_BUILD_PARALLEL_LEVEL`, `OMP_NUM_THREADS`) plus `bro-boost <cmd>` to hold CPU/Wi-Fi wake locks during heavy builds (preventing Android Doze/screen-off throttling).
  - Bundles a 16 KB page-aligned native ARM64 JNI engine (`libbro_compute.so`) outside PRoot that directly accesses Android's `/system/lib64/libvulkan.so` with **zero root** — verified across **Qualcomm Adreno 830** (`351 GFLOP/s` tiled FP32 GEMM, `1.74 TFLOP/s` FMA) and **ARM Mali-G615 MC5** (`150 GFLOP/s` tiled FP32 GEMM, `2.10 TFLOP/s` FMA) alongside a zero-PRoot raw-syscall filesystem engine (`56×–103×` faster `stat()` tree scans).
- **Wi-Fi SSH Server, Live Tab Mirroring, Zero-USB Wireless ADB & PC AI Agent Plugin (`agy` & Claude Code):**
  - Built-in **⋮ → SSH Server (Wi-Fi)** ON/OFF toggle (`:8022`) with editable custom/auto-generated password (`COPY · EDIT · NEW`), automatic connected-IP shell prompt (`bro@<wifi-ip>:~$`), active session disconnect on toggle OFF or tab `×` close, and **Stream SSH to Tabs** to auto-open live two-way `SSH1`/`SSH2` tabs (no ADB needed).
  - Built-in **⋮ → Wireless ADB** (Android 11+) with automatic mDNS port detection, inline notification pairing (works even in Do Not Disturb), and 1-tap `adb tcpip` fixed-port restart — zero USB cable required.
  - Bundles a dual-compatible PC **AI Agent Plugin** ([`agent-plugin/`](agent-plugin/)) for both **Antigravity (`agy`)** and **Claude Code** plus the **`brocode`** PC CLI — exposing **14 native MCP tools** for auto-discovery, persistent disconnect-safe Android tabs (`BTab` & `Tab` via `bro-tab-broker` — reconnect anytime with `brocode tabs` / `brocode shell --attach <tab>`), multi-device parallel fleet fan-out (`--all` push/exec + `brocode reverse` port tunneling), `bro-boost` build offload (`linux/amd64` cross-compilation), file push/pull, and Android hardware/GPU control.
  - Keeps `/sdcard` isolated by default until you explicitly enable **Storage (`/sdcard`)** in the `⋮` menu, backed by a recursive-`rm` safety guard, 1-tap multi-core **`pigz`** `/home/bro` `.tar.gz` backup/restore, and smart multi-device [`brocu.sh`](brocu.sh) with automatic LAN discovery (`scan`, ports `5000–6000`).

---

## Feature Demos

### 1. Wi-Fi SSH Server (`:8022`) & Live Two-Way `SSH1` Tab Mirroring
Connect from any PC on the same Wi-Fi without ADB — toggle **⋮ → SSH Server (Wi-Fi)** ON, and watch interactive PC sessions mirror live two-way into cyan **`SSH1` / `SSH2`** tabs on your Android screen:

<p align="center">
  <img src="screenshots/brocode-ssh-mirror.gif" width="840" alt="BroCode Linux Wi-Fi SSH Server and Live Two-Way SSH1 Tab Mirroring Demo" />
</p>

### 2. Zero-USB Wireless ADB (`Android 11+`) & `5000–6000` LAN Auto-Discovery
Pair once straight from **BroCU**'s notification shade (works even with **Do Not Disturb** enabled), lock ADB to any fixed port (`5000–6000`), and reconnect automatically after Wi-Fi IP changes with `./brocu.sh scan`:

<p align="center">
  <img src="screenshots/brocode-wireless-adb.gif" width="840" alt="BroCode Linux Zero-USB Wireless ADB Notification Pairing and brocu.sh 5000-6000 LAN Scan Demo" />
</p>

### 3. AMOLED Custom UI (`0%–100%` Transparency + 2D Color Picker), Device Sensors, Camera2 & Vulkan GPU
Customize Border, UI Text, Terminal Text, Prompt (`bro@localhost`), and Background with an unlimited 2D HSV picker, dial transparency up to `100%` pure-text AMOLED mode, and access every sensor, camera lens, and Vulkan-capable GPU (Vulkan 1.0–1.3+) straight from Ubuntu:

<p align="center">
  <img src="screenshots/brocode-ui-sensors.gif" width="840" alt="BroCode Linux AMOLED Custom UI, Unlimited 2D HSV Color Picker, Dynamic Sensors, Camera2 and Vulkan GPU Demo" />
</p>

### 4. PC AI Agent MCP Plugin (`agy` & Claude Code) + 8-Core `bro-boost` Build Offload
Let Antigravity (`agy`) or Claude Code on your PC discover connected Android phones/tablets via **14 native MCP tools**, sync your workspace, cross-compile `linux/amd64` binaries across all CPU cores with `bro-boost`, and stream artifacts straight back to your PC:

<p align="center">
  <img src="screenshots/brocode-mcp-offload.gif" width="840" alt="BroCode Linux PC AI Agent MCP Plugin and 8-Core bro-boost Cross-Compile Offload Demo" />
</p>

---

## Architecture

<p align="center">
  <img src="screenshots/brocode-architecture.png" width="880" alt="BroCode Linux System Architecture: Android Host App, BroAudioBridge, PRoot Sandbox, and Ubuntu 24.04.5 LTS Userland" />
</p>

---

## Built-In CLI Reference (`bro-*`)

All Android hardware & utility commands work straight from Ubuntu bash (and return JSON where applicable for scripts/AI tools):

| Command | Syntax & Quick Example | Purpose |
| :--- | :--- | :--- |
| **`bro-volume`** | `bro-volume` · `bro-volume 50%` · `bro-volume +10%` · `bro-volume ring mute` | Read all stream volumes (JSON with `percent` & `max_volume`) or set `music` (default) / `ring` / `notification` / `alarm` / `system` / `call` via raw level, `%`, `+`/`-`, `up`/`down`/`mute`/`max` |
| **`bro-audio`** | `bro-audio devices` · `bro-audio mic auto` · `bro-audio speaker 3` · `bro-audio test` · `bro-audio test-mic [sec] [--playback]` · `bro-audio grant` | List built-in/USB/Bluetooth mics & speakers, switch devices, test speaker chime or live mic VU meter, or request mic permission |
| **Linux audio shims** | `pw-record out.wav` · `pw-play out.wav` · `arecord` / `aplay` / `pactl list sources` | Standard Linux audio capture/playback bridged directly to Android audio hardware |
| **`bro-tts-speak`** | `bro-tts-speak "Build finished"` | Speak text aloud via Android Text-to-Speech (also accepts stdin) |
| **`bro-torch`** | `bro-torch on` · `bro-torch off` · `bro-torch toggle` · `bro-torch status` | Turn the device camera flashlight ON, OFF, toggle, or check status |
| **`bro-vibrate`** | `bro-vibrate` · `bro-vibrate 500` · `bro-vibrate -d 500` | Trigger haptic vibration (duration in ms, `10..5000`, default `250`) |
| **`bro-toast`** | `bro-toast "Deploy done"` | Display a short Android toast popup (also accepts stdin) |
| **`bro-notification`** | `bro-notification -t "Build" -c "APK ready"` | Post a system notification (`-t` title, `-c` content) |
| **`bro-open` / `xdg-open`** | `bro-open https://github.com` | Open a URL in the Android browser |
| **`bro-clipboard-*`** | `bro-clipboard-get` · `bro-clipboard-set "copied text"` | Read from or write to the Android system clipboard (`bro-clipboard-set` also accepts stdin) |
| **`bro-share`** | `bro-share "text"` · `bro-share report.txt` | Share text or text-file contents via the Android Share sheet |
| **`bro-battery-status`** | `bro-battery-status` | Print battery percentage, charging status & temperature (JSON) |
| **`bro-wifi-connectioninfo`** | `bro-wifi-connectioninfo` | Print Wi-Fi IP, SSID, RSSI & link speed (JSON) |
| **`bro-hardware`** | `bro-hardware` · `bro-hardware --json` | Summary of CPU, Vulkan GPU, cameras, sensors, audio, location & permissions |
| **`bro-sensor`** | `bro-sensor list` · `bro-sensor read gyro --json` · `bro-sensor stream acc -n 10 --delay game` | Inspect or read any device sensor (`acc`, `gyro`, `light`, `magnetic`, `pressure`, `proximity`, `all`) as JSON or real-time NDJSON (zero idle drain) |
| **`bro-camera`** | `bro-camera info` · `bro-camera photo out.jpg --facing back --width 1280` · `bro-camera grant` | List Camera2 lenses and capture auto-exposed JPEG photos (`--facing back\|front`, `--id N`, `--flash on\|off`, `--quality 90`) |
| **`bro-location`** | `bro-location` · `bro-location --provider gps --timeout 8` · `bro-location grant` | Fetch GPS / network / fused coordinates as JSON (opt-in permission) |
| **`bro-gpu`** | `bro-gpu info` · `bro-gpu bench 1024` · `bro-gpu matmul 2048 5` · `bro-gpu fma` | Inspect device Vulkan GPU (1.0–1.3+) and run zero-root SPIR-V compute kernels |
| **`bro-native`** | `bro-native info` · `bro-native fsbench /usr/lib --hash` · `bro-native exec ls -la` | Zero-PRoot host ARM64 NEON compute, raw-syscall tree scans, or native BusyBox exec |
| **`bro-boost`** | `bro-boost --info` · `bro-boost <cmd>` (e.g. `make`, `cargo build`, `python3 train.py`, `ffmpeg`) | Run **any** heavy build, ML, or media command with CPU/Wi-Fi wake locks + all-core parallelism (`MAKEFLAGS`, `CARGO_BUILD_JOBS`, `CMAKE_BUILD_PARALLEL_LEVEL`, `OMP`/`OPENBLAS`/`MKL_NUM_THREADS`, `GRADLE_OPTS`), auto-releasing on exit |
| **`bro-wake-lock`** | `bro-wake-lock` · `bro-wake-unlock` | Manually hold or release CPU/Wi-Fi wake locks |
| **`bro-setup-storage`** | `bro-setup-storage` · `bro-unlink-storage` | Opt-in link `/sdcard` to `~/storage/*` or isolate it again |
| **`pkg`** | `pkg install ripgrep` · `pkg upgrade` · `pkg search <name>` | Shorthand wrapper for Ubuntu `apt` |

---

## How to Use

### 1. On Android (Phone or Tablet)
1. Install [**`brocode-linux-0.1.0-arm64.apk`**](https://github.com/localhost-server/brocode-linux/releases/latest/download/brocode-linux-0.1.0-arm64.apk) and open **BroCode Linux**.
2. Approve **Notifications** and **Microphone** permissions when prompted. On first launch, Ubuntu 24.04.5 LTS extracts and automatically installs base dev tools + `agy` (~15 seconds).
3. **Test audio & launch `agy`:**
   ```bash
   bro-audio devices             # Inspect all detected mics & speakers + live routing
   bro-audio test                # Play a verification chime on the active speaker
   bro-audio test-mic 3 -p       # Live terminal mic VU meter + playback check
   agy                           # Launch Google Antigravity CLI (then run /voice or /voice dictate)
   ```
   Open **⋮ → Audio (Mic & Speakers)** anytime to pick **Auto**, a specific mic/speaker (built-in, USB-C, or Bluetooth earbuds), check the **Live Hardware Routing** meter, or run **Test Mic** / **Test Speaker**.
4. **Full-Screen Toggle & Keyboard Controls:**
   - Opens with the top tab bar & extra-keys bar ready immediately; tap the fullscreen toggle on the rightmost end of the bottom extra-keys bar anytime to enter edge-to-edge immersive full screen (swipe down from the top edge in full screen to reveal tabs & `⋮`).
   - Tap **`+`** in the top bar for new tabs, long-press a tab to rename it, and long-press inside the terminal for **Select / Open URL**, **Share Transcript**, or **Reset Terminal**.
   - Toggle **⋮ → Keyboard Suggestions** for Gboard swipe/autocorrect vs. raw char-by-char mode.
5. **Wi-Fi SSH Server (No ADB Needed):**
   - Open **⋮ → SSH Server (Wi-Fi)** and flip the toggle **ON** to start OpenSSH on port `8022` over your local Wi-Fi.
   - Copy the shown `ssh -p 8022 bro@<wifi-ip>` command and use the auto-generated password — or tap **EDIT** to set your own custom password (4–64 chars). Connected SSH shells automatically show `bro@<wifi-ip>:~$` in the prompt so you never confuse remote vs. local tabs; toggling SSH Server **OFF** or closing an `SSH` tab (`×`) immediately disconnects that remote session.
   - Keep **Stream SSH to Tabs** enabled to automatically open live two-way **`SSH1` / `SSH2`** tabs on your Android screen mirroring each interactive PC SSH session (or turn it OFF to run SSH quietly in the background).
6. **Zero-USB Wireless ADB (Android 11+):**
   - Open **⋮ → Wireless ADB** to pair once straight from BroCU's notification shade (no split-screen required, works even with Do Not Disturb on) and restart ADB onto a fixed TCP port (default `5000`, customizable anywhere in `5000–6000` such as `5051`) without ever plugging in a USB cable.
   - Once active, you can turn Android's **Wireless debugging** back OFF and your fixed port stays open until reboot. Android remembers the pairing across toggles, Wi-Fi changes, and reboots — after a reboot, just toggle Wireless debugging ON and tap **Restart Port**.
7. **Storage & Multi-Core Backups (`pigz`):**
   - `/sdcard` is isolated by default. Enable **⋮ → Storage (`/sdcard`)** (or run `bro-setup-storage`) to mount shared storage under `~/storage/*`.
   - Use **⋮ → Backup `/home/bro`** / **Restore Backup** to save or restore `.tar.gz` snapshots in `/sdcard/Download` using **all CPU cores (`pigz`)**.

### 2. AI Agent Plugin (`agy` & Claude Code) + `brocode` PC CLI

[![M8ven Score](https://m8ven.ai/badge/mcp/localhost-server-brocode-linux-vgw4vu?v=1114ca52e7a9f21d0b0aab6091654f47)](https://m8ven.ai/mcp/localhost-server-brocode-linux-vgw4vu?s=readme)
[![Glama MCP Server](https://img.shields.io/badge/Glama-MCP%20Server-6366f1?style=flat-square)](https://glama.ai/mcp/servers/localhost-server/brocode-linux)

<a href="https://glama.ai/mcp/servers/localhost-server/brocode-linux">
  <img width="380" height="200" src="https://glama.ai/mcp/servers/localhost-server/brocode-linux/badge" alt="BroCode Linux MCP server on Glama" />
</a>

> Browse the 14 MCP tools and quality score on the [Glama MCP Server listing](https://glama.ai/mcp/servers/localhost-server/brocode-linux) or test it via [MCP Inspector](https://glama.ai/mcp/inspector).

Let **Antigravity (`agy`)** or **Claude Code** on your PC automatically discover connected Android phones/tablets, open or reconnect to persistent Android tabs (`BTab` / `Tab`), orchestrate parallel multi-device worker fleets (`--all` push/exec + `adb reverse` tunnels), offload heavy builds or `linux/amd64` cross-compilations with `bro-boost`, sync files, and inspect Vulkan GPU/sensor hardware via **14 native MCP tools** (pure Python 3 stdlib — zero pip dependencies).

- **Fastest setup — ask your AI agent:**
  > *"Check `https://github.com/localhost-server/brocode-linux` and set up the BroCode Linux agent plugin on this PC."*
- **Or install in one command** (auto-detects installed `agy` and/or `claude`, installs the shared `brocode-linux` skill + MCP server + `brocode` CLI on your `PATH`):
  ```bash
  # Linux / macOS:
  git clone https://github.com/localhost-server/brocode-linux.git
  ./brocode-linux/agent-plugin/install.sh          # Auto-detect (or pass: --agy | --claude | --all | --cli-only)
  ```
  ```powershell
  # Windows (PowerShell 5.1 / 7 — native Win32 VT100 shell, no WSL required):
  git clone https://github.com/localhost-server/brocode-linux.git
  .\brocode-linux\agent-plugin\install.ps1         # Auto-detect (or pass: -Agy | -Claude | -All | -CliOnly)
  ```
- **Direct Claude Code plugin flag** (without running the installer): `claude --plugin-dir ./brocode-linux/agent-plugin`
- **Included MCP tools (14):** `brocode_list_devices`, `brocode_list_tabs`, `brocode_exec` (single or parallel fleet via `all_devices`), `brocode_sync_and_build`, `brocode_push` (single or parallel fleet via `all_devices`), `brocode_pull`, `brocode_reverse` (single or fleet `adb reverse` port tunneling), `brocode_hardware`, `brocode_open_tab`, plus persistent interactive PTY tools (`brocode_session_open` with `mirror_tab=true` or `attach_tab="BTab1"`, `brocode_session_send`, `brocode_session_read`, `brocode_session_list`, `brocode_session_close`).
- **PC CLI quick examples:**
  ```bash
  brocode devices                         # Auto-discover phones & tablets (USB/Wireless ADB or LAN)
  brocode shell --tab                     # Open a persistent Android BTab (survives PC disconnect)
  brocode tabs                            # List open live Android tabs (Tab1, BTab1, ...)
  brocode shell --attach BTab1            # Reconnect to the exact same running tab (even Tab1)
  brocode exec -d oneplus "bro-gpu info"  # Run a one-shot command on a specific device
  brocode push --all ./worker /home/bro/w # Pack once & push in parallel to every connected device
  brocode exec --all --boost "nproc"      # Run a command in parallel across your entire fleet
  brocode reverse 9500 --all              # Tunnel PC :9500 -> Android 127.0.0.1:9500 on all ADB devices
  brocode build --dir . --pull bin/app -- "GOOS=linux GOARCH=amd64 go build -o bin/app ."
  brocode mic start                       # Stream Android mic as a Linux PC virtual mic ('brocode_mic')
  brocode speaker start                   # Stream PC audio output to Android speaker/earbuds ('brocode_speaker')
  brocode audio start                     # 2-way headset mode: BOTH Android mic + speaker in one command
  brocode audio start --ssh 192.168.1.50  # Same over Wi-Fi SSH (:8022) with ADB completely disabled
  brocode audio stop                      # Stop mic + speaker streams & restore PC audio defaults
  ```
- **2-Way Wireless Android Audio (`brocode mic`, `brocode speaker`, `brocode audio` / `brocode headset`):**
  - Streams raw PCM bidirectionally between your PC and your Android device's active mic/speaker (built-in, USB-C headset, or Bluetooth earbuds) through BroCode's encrypted loopback tunnel — either **USB/Wireless ADB** (`brocode audio start`) or **Wi-Fi SSH** (`brocode audio start --ssh <ip>`, zero ADB needed) — so Android's `:14321` bridge stays strictly loopback-only and never opens an unauthenticated LAN port.
  - **Linux (PulseAudio / PipeWire-Pulse):**
    - `brocode mic start` creates a native virtual microphone (`brocode_mic`) and sets it as your default PC input.
    - `brocode speaker start` creates a native virtual output sink (`brocode_speaker`), sets it as your default PC output (moving active apps over so PC speakers stay silent), and streams PC audio live to your phone/earbuds.
    - `brocode audio start` (alias: `brocode headset start`) launches both together persistently via `systemd --user`; `brocode audio stop` cleanly restores your original PC mic and speaker.
  - **Windows / macOS:** Use `brocode mic stream` (raw `16 kHz s16le` mono PCM to `stdout`) and `brocode speaker play` (raw `s16le` PCM from `stdin`) with any virtual audio cable (VB-Cable / BlackHole), `ffmpeg`, `ffplay`, or OBS.

### 3. From a PC via PC Bridge Script ([`brocu.sh`](https://raw.githubusercontent.com/localhost-server/brocode-linux/main/brocu.sh) / [`brocu.ps1`](brocu.ps1))
Requires `adb` and `python3` on your PC (**Windows 10/11, Linux, or macOS** — plus `curl` for standalone `brocu.sh`).

#### Direct Download & Install
```bash
# Linux / macOS — download standalone brocu.sh (no repo clone required):
curl -fsSL https://raw.githubusercontent.com/localhost-server/brocode-linux/main/brocu.sh -o brocu.sh && chmod +x brocu.sh

# Or install globally as `brocu` on your PATH:
mkdir -p ~/.local/bin && curl -fsSL https://raw.githubusercontent.com/localhost-server/brocode-linux/main/brocu.sh -o ~/.local/bin/brocu && chmod +x ~/.local/bin/brocu
```
```powershell
# Windows (PowerShell / Windows Terminal — standalone single-file or from cloned repo, no WSL required):
Invoke-WebRequest -UseBasicParsing https://raw.githubusercontent.com/localhost-server/brocode-linux/main/brocu.ps1 -OutFile brocu.ps1
powershell -ExecutionPolicy Bypass -File .\brocu.ps1 scan                  # Auto-discover Wireless ADB over Wi-Fi
powershell -ExecutionPolicy Bypass -File .\brocu.ps1 shell --tab           # Native Win32 VT100 interactive shell (BTab1)
powershell -ExecutionPolicy Bypass -File .\brocu.ps1 shell --attach BTab1  # Reconnect to the exact same running tab
# Tip: Run `Set-ExecutionPolicy -Scope CurrentUser RemoteSigned` once to invoke `.\brocu.ps1` directly.
```

#### How Multi-Device & Wi-Fi Auto-Discovery Works
- **Automatic Wi-Fi Reconnect:** When no ADB device is attached (or after a phone/tablet switches Wi-Fi IP), `brocu.sh` automatically scans your local subnet via **mDNS + TCP ports `5000–6000`** (remembering known ports in `~/.config/brocu/adb-ports`) and reconnects Wireless ADB automatically.
- **Smart Multi-Device Picker:** When multiple ADB devices are connected, `brocu.sh` filters for devices with **BroCode Linux** (`dev.brocode.terminal`) installed and displays an interactive device picker if 2+ devices are found — or pass `-s <serial>` to target one directly.

#### Command Reference (`brocu.sh`)
| Command | Description |
| :--- | :--- |
| `./brocu.sh scan` | Auto-discover & connect Wireless ADB devices on Wi-Fi (mDNS + ports `5000–6000`) |
| `./brocu.sh devices` | List online ADB devices and show which ones have BroCode Linux installed |
| `./brocu.sh tabs` | List open live Android BroCU tabs (`Tab1`, `BTab1`, ...) that can be reconnected |
| `./brocu.sh shell [--tab \| --attach <tab>]` | Open a persistent `BTab` (`--tab`) or reconnect to any existing Android tab (`--attach BTab1` / `Tab1`) |
| `./brocu.sh open` | Wake/launch the BroCode Linux app on Android and print bridge health status |
| `./brocu.sh status` | Inspect Android hardware, free RAM/disk, storage state, audio bridge, and `agy` status (JSON) |
| `./brocu.sh exec "<cmd>"` | Execute a Linux command inside Ubuntu on Android and stream stdout/stderr + exit code back to PC |
| `./brocu.sh send "<cmd>"` | Type a command live onto the Android device's currently visible terminal tab |
| `./brocu.sh screen` | Read back the current visible transcript text from the Android terminal tab |
| `./brocu.sh install-agy` | Install or update the official ARM64 Google Antigravity CLI (`agy`) inside Ubuntu |
| `./brocu.sh ssh-setup` | Auto-generate/install your PC's `id_ed25519` key, start OpenSSH on `:8022`, and forward it (`ssh -p 8022 bro@127.0.0.1` or VS Code Remote-SSH) |

#### Global Options & Environment Variables
| Flag (before command) | Environment Variable | Purpose |
| :--- | :--- | :--- |
| `-s, --serial <serial>` | `BROCODE_ADB_SERIAL` | Target a specific ADB device serial (e.g. `192.168.1.50:5000`) |
| `-p, --port <port>` | `BROCODE_BRIDGE_PORT` | Local forwarded bridge port (default: `14321`, auto-picks free port if busy) |
| `--ports <start-end>` | `BROCODE_ADB_PORT_RANGE` | Wi-Fi LAN scan port range (default: `5000-6000`) |
| *(env only)* | `BROCODE_NO_AUTO_SCAN=1` | Disable automatic LAN scan when no ADB device is connected |

```bash
# Quick examples:
./brocu.sh scan                                         # Auto-discover & reconnect Wireless ADB over Wi-Fi
./brocu.sh shell --tab                                  # Interactive Ubuntu shell mirrored live on Android
./brocu.sh -s 192.168.1.50:5000 exec "bro-gpu info"     # Target a specific device directly
./brocu.sh ssh-setup && ssh -p 8022 bro@127.0.0.1       # Passwordless key-auth SSH / SCP / VS Code Remote-SSH
```

### 4. Build from Source
```bash
git clone https://github.com/localhost-server/brocode-linux.git
cd brocode-linux
./gradlew assembleRelease
# Output APK: app/build/outputs/apk/release/app-release.apk
```

---

## Architecture Support

- **Supported ABI:** **`arm64-v8a`** (64-bit ARM — virtually all Android 8.0+ phones & tablets).
- **Why no 32-bit ARM (`armeabi-v7a`) APK:** Both the Ubuntu 24.04.5 LTS ARM64 rootfs/PRoot runtime and Google Antigravity CLI (`agy`) require 64-bit (`arm64` / `amd64`) architectures.

---

## Verification & Official Signing Fingerprint

- **Android APK Signing Certificate (`SHA-256`):**
  ```text
  ec28685571cf7f6eb124987f24ea270f8d142f9086ff0dddb065b5f67d384edd
  ```
- Verify downloads against [`SHA256SUMS.txt`](https://github.com/localhost-server/brocode-linux/releases/latest/download/SHA256SUMS.txt):
  ```bash
  sha256sum -c SHA256SUMS.txt
  ```

---

## Support Development

BroCode Linux is **100% free, open-source, and ad-free**. If it helps your mobile development workflow, you can support ongoing development:

- **Ko-fi:** [https://ko-fi.com/kaliansh](https://ko-fi.com/kaliansh)
- **Ethereum / ERC20 (`ETH` / `USDT` / `USDC`):**
  ```text
  0x9d7fa4d4b1daad6464d64851fa021f49f6e54836
  ```

---

## License & Third-Party Notices

- BroCode Linux source code is licensed under the [Apache License 2.0](LICENSE). Distributed APKs also bundle third-party GPLv2/LGPLv3 open-source binaries (`PRoot`, `libtalloc`, `BusyBox`) — see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), [PRIVACY.md](PRIVACY.md), and [SECURITY.md](SECURITY.md).
- **Trademarks:** Ubuntu® is a registered trademark of Canonical Ltd. Google® and Antigravity are trademarks of Google LLC. BroCode Linux is an independent open-source project and is not affiliated with or endorsed by Canonical Ltd. or Google LLC.
