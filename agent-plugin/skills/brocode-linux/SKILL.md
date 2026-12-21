---
name: brocode-linux
description: >-
  Comprehensive guide for using the BroCode Linux MCP server (`brocode`) and PC CLI (`brocode`)
  to discover connected Android devices running BroCode Linux (Ubuntu 24.04 ARM64), offload
  heavy builds, cross-compile linux/amd64 PC binaries (Go, C/C++, Rust) on fast Snapdragon/ARM64
  Android devices, sync files, inspect Vulkan GPU/sensors/Camera2, and run commands inside
  Ubuntu or visible Android terminal tabs. Use whenever offloading builds or controlling a
  BroCode Linux phone or tablet from a PC.
---

# BroCode Linux — PC-to-Android Remote Build & Control Guide

BroCode Linux devices expose an ARM64 Ubuntu 24.04.5 LTS userland bridged to native Android hardware over USB ADB or Wireless ADB (default port `5000`, forwarding `127.0.0.1:14321`). The bundled **`brocode`** MCP server gives you native callable tools with automatic device discovery and zero manual port-forwarding.

## 1. Discovering & Selecting Devices

Always call `brocode_list_devices` first when targeting a device for the first time in a conversation:
- Pass `{}` for instant discovery over USB/Wireless ADB.
- Pass `{"scan_lan": true}` if a device isn't listed (sweeps the local `/24` subnet for Wireless ADB ports `5000`, `5555–5560`, and cached/custom `5000–6000` ports and reconnects automatically).
- Device `device` parameter accepts:
  - Friendly alias (e.g. `"oneplus"`, `"lenovo"`, `"pixel"`, `"samsung"`, `"xiaomi"`)
  - Exact ADB serial (e.g. `"192.168.1.50:5000"`) or model substring
  - Omitted / `null` — automatically picks the user's configured default or the online device with the highest RAM/CPU count.

## 2. Offloading Builds & Cross-Compiling `linux/amd64` Binaries on Android

Use **`brocode_sync_and_build`** to sync a local PC workspace, build on Android with `bro-boost` (all CPU cores + wake lock), and pull artifacts straight back to the PC:

### A. Go (`linux/amd64` static binary — zero extra packages)
```json
{
  "device": "oneplus",
  "local_dir": "/path/to/my-go-project",
  "build_command": "CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -ldflags='-s -w' -o dist/mytool-linux-amd64 .",
  "pull_artifacts": ["dist/mytool-linux-amd64"],
  "boost": true
}
```
*(If `go` is not yet installed on the device, install once via `brocode_exec` with `pkg install golang-go` or official Go ARM64 tarball.)*

### B. C / C++ Cross-Compilation for `linux/amd64`
First ensure the cross-compiler is installed once on the device:
```json
{
  "device": "oneplus",
  "command": "command -v x86_64-linux-gnu-gcc >/dev/null || pkg install gcc-x86-64-linux-gnu g++-x86-64-linux-gnu"
}
```
Then offload and pull back the `x86_64` ELF binary:
```json
{
  "device": "oneplus",
  "local_dir": "/path/to/my-c-project",
  "build_command": "make -j$(nproc) CC=x86_64-linux-gnu-gcc CXX=x86_64-linux-gnu-g++",
  "pull_artifacts": ["build/mytool"]
}
```
Verify the pulled binary on the PC with `file build/mytool` (expected: `ELF 64-bit LSB executable, x86-64`).

### C. Rust Cross-Compilation for `linux/amd64`
Install target once (`rustup target add x86_64-unknown-linux-gnu` + `gcc-x86-64-linux-gnu`), then build with:
```bash
CARGO_TARGET_X86_64_UNKNOWN_LINUX_GNU_LINKER=x86_64-linux-gnu-gcc cargo build --release --target x86_64-unknown-linux-gnu
```
and pass `"pull_artifacts": ["target/x86_64-unknown-linux-gnu/release/<bin>"]`.

### D. Native ARM64 / Python / Node / Test Suites
Pass any standard build or test command (`pytest -n auto`, `npm run build`, `make -j$(nproc) CC=clang -O3`). `brocode_sync_and_build` automatically skips `.git`, `node_modules`, `.gradle`, `build`, `target`, `dist`, `__pycache__`, `.pytest_cache`, `.venv`, `venv`, `.mypy_cache`, `.next`, `.nuxt`, and `.DS_Store` during upload so syncs are fast (explicit `brocode_push` uploads all files without sync excludes).

## 3. Persistent Interactive PTY Sessions vs. One-Shot Commands

- **Persistent Stateful Shell & Tab Reconnect (Recommended for multi-step workflows, venvs, REPLs, interactive prompts):**
  1. `brocode_list_tabs` (`device: "oneplus"`) → inspect open live Android tabs (`Tab1`, `BTab1`, ...).
  2. `brocode_session_open` (`device: "oneplus"`, optional `initial_cwd`, `mirror_tab: true` to open a disconnect-safe Android `BTab`, or `attach_tab: "BTab1"` / `"Tab1"` / `"active"` to reconnect directly to an existing live tab) → returns `sessionId` (plus `tabLabel`/`tabId`).
  3. `brocode_session_send` (`session_id`, `input: "cd /home/bro/proj && source .venv/bin/activate"`) → types into the same shell and returns clean ANSI-stripped output.
  4. Call `brocode_session_send` repeatedly (`pytest`, `python3`, interactive answers, or `ctrl_c: true` to interrupt) — `cwd`, env vars, and process state persist across every call.
  5. For long-running commands, pass `wait_ms: 0` or poll progress with `brocode_session_read` (`mode: "delta"` or `mode: "tail"`).
  6. Clean up with `brocode_session_close` (`session_id`) when finished (detaches cleanly from `BTab`/`Tab` while keeping the Android tab alive!).
- **One-shot stateless command:** `brocode_exec` (`command`, optional `device`, `cwd`, `boost`, `timeout_sec`).
- **Background daemon:** Pass `keep_background: true` in `brocode_exec` so PRoot omits `--kill-on-exit`.
- **File transfers:** Use `brocode_push` / `brocode_pull` (safe for large files via chunked compressed tar streaming, works even when ADB is offline).
- **Show a one-shot command on the phone screen:** Use `brocode_open_tab` to launch a command inside a visible BroCU tab on Android.

## 4. Native Android Hardware Commands (via `brocode_exec` or `brocode_hardware`)

Inside `brocode_exec`, all native BroCode Linux `bro-*` commands are on `PATH`:
- **Hardware inventory:** `brocode_hardware` (or `bro-hardware --json`)
- **Vulkan GPU & native compute:** `bro-gpu info`, `bro-gpu bench 1024`, `bro-native fsbench /usr/lib --hash`
- **Sensors:** `bro-sensor list`, `bro-sensor read gyro --json`, `bro-sensor stream acc -n 10 --delay game`
- **Camera2 photos:** `bro-camera photo /tmp/shot.jpg --facing back --width 1280` (then `brocode_pull` `/tmp/shot.jpg` to the PC)
- **Audio & volume:** `bro-audio devices`, `bro-audio test-mic 2`, `bro-volume 50%`, `bro-tts-speak "Build complete"`
- **Device alerts:** `bro-toast "Done"`, `bro-notification -t "Build" -c "Finished"`, `bro-vibrate 250`, `bro-torch toggle`

## 5. Multi-Device Fleet & Distributed Compute (Parallel Workers)

When running distributed workloads across multiple Android phones/tablets at once (e.g., parallel RL rollouts, distributed simulations, parameter sweeps, or test sharding against a PC coordinator):

1. **Discover & size the fleet:** Call `brocode_list_devices` (and `brocode_hardware` if needed) to inspect each device's CPU count, RAM, and SoC. Treat mobile fleets as **heterogeneous** — assign more worker threads/environments to flagship devices (e.g. Snapdragon 8 Elite) than mid-range/tablet nodes, or use asynchronous/non-blocking worker rollouts so a slower device never stalls faster ones.
2. **Tunnel your PC coordinator port to every ADB device (`brocode_reverse`):**
   - MCP: `brocode_reverse` with `{"action": "forward", "remote_port": 9500, "all_devices": true}`
   - CLI: `brocode reverse 9500 --all` (or `brocode reverse 9500 9500 -d oneplus,lenovo`)
   - Every Android worker can now connect to `127.0.0.1:9500` over USB or Wireless ADB — no PC firewall rules, hotspot subnet mismatches, or changing LAN IPs to manage.
   - Check or clean up tunnels anytime with `brocode reverse --list --all` or `brocode reverse --remove 9500 --all`.
   - *(Note: `adb reverse` requires USB or Wireless ADB transport. If a device is connected over LAN HTTP/SSH without ADB, connect workers directly to the PC's LAN IP or open an `ssh -R` tunnel.)*
3. **Deploy worker code/binaries in parallel (packed once, uploaded concurrently):**
   - MCP: `brocode_push` with `{"local_path": "/path/to/worker", "remote_path": "/home/bro/worker", "all_devices": true}`
   - CLI: `brocode push --all ./worker /home/bro/worker` (or `-d oneplus,lenovo`)
4. **Launch or manage workers across the fleet in parallel:**
   - MCP: `brocode_exec` with `{"all_devices": true, "boost": true, "keep_background": true, "cwd": "/home/bro/worker", "command": "nohup ./worker --coordinator 127.0.0.1:9500 > /tmp/worker.log 2>&1 &"}`
   - CLI: `brocode exec --all --boost --bg --cwd /home/bro/worker -- "nohup ./worker --coordinator 127.0.0.1:9500 > /tmp/worker.log 2>&1 &"`
   - Use **`boost: true`** (`bro-boost`) so Android holds CPU/Wi-Fi wake locks during long runs (prevents Doze throttling when screens turn off), and **`keep_background: true`** so PRoot leaves background daemons running after `brocode_exec` returns.
   - Monitor or stop the entire fleet in one shot: `brocode exec --all "tail -n 20 /tmp/worker.log"` or `brocode exec --all "pkill -f worker || true"`.

## 6. Human Terminal CLI (`brocode`)

If the user runs commands manually from their PC shell (when `scripts/brocode_cli.py` is linked as `brocode`):
- `brocode devices` / `brocode scan` — list or sweep LAN for BroCode Linux devices
- `brocode use oneplus` — set persistent default device
- `brocode exec -d oneplus --boost "uname -a"` — run command on one device
- `brocode exec --all "uname -m && nproc"` — run command in parallel across all devices (or `-d oneplus,lenovo`)
- `brocode push --all ./dist/worker /home/bro/worker` — pack once and push in parallel to all devices
- `brocode reverse 9500 --all` / `brocode reverse --list --all` / `brocode reverse --remove 9500 --all` — tunnel a PC TCP port to Android `127.0.0.1:9500` across the fleet
- `brocode run -d oneplus --pull dist/app "GOOS=linux GOARCH=amd64 go build -o dist/app ."` — sync, build, and pull
- `brocode shell -d oneplus --tab` — open a persistent disconnect-safe `BTab` on Android
- `brocode tabs -d oneplus` — list open live Android tabs (`Tab1`, `BTab1`, ...)
- `brocode shell -d oneplus --attach BTab1` — reconnect to an existing Android tab (`BTab1`, `Tab1`, or `active`)
