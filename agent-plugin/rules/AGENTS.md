# BroCode Linux — Remote Android Compute & Hardware Bridge (`brocode` MCP)

You have native **`brocode`** MCP tools available to control and offload work onto connected Android phones and tablets running **BroCode Linux** (Ubuntu 24.04 ARM64 with `bro-boost`, Vulkan GPU, Camera2, sensors, and audio).

## When to Use `brocode` Tools
- Whenever the user asks to **build, compile, test, or cross-compile** (including `linux/amd64` PC binaries) on their Android phone/tablet (e.g. OnePlus, Lenovo), or asks to **run commands, inspect hardware, capture photos, read sensors, or transfer files** on a BroCode Linux device — use the `brocode` MCP tools directly without asking for script paths or IP addresses.
- **Tool Quick Map (MCP server `brocode`):**
  - `brocode_list_devices` — auto-discover all connected BroCode Linux devices (pass `scan_lan: true` if ADB is offline or a Wi-Fi IP changed).
  - `brocode_list_tabs` — list open live terminal tabs on the Android device (`Tab1`, `BTab1`, ...) so you can reconnect to an exact tab.
  - `brocode_sync_and_build` — sync a local PC project directory to the device (auto-excluding `.git`/`node_modules`/`build`/`target`), run the build inside `bro-boost`, and pull compiled artifacts back to the PC.
  - `brocode_exec` — run a one-shot Linux or Android `bro-*` command inside Ubuntu on one device or in parallel across your fleet (`all_devices: true` or `device: "oneplus,lenovo"`, `boost: true` for heavy jobs, `keep_background: true` for daemons/workers).
  - `brocode_session_open` / `brocode_session_send` / `brocode_session_read` / `brocode_session_list` / `brocode_session_close` — **persistent interactive PTY shell sessions** that preserve `cwd`, env vars, virtualenvs, and interactive REPLs/prompts across sequential commands (pass `mirror_tab: true` to open a disconnect-safe `BTab`, or `attach_tab: "BTab1"` / `"Tab1"` to reconnect to an existing Android tab).
  - `brocode_push` / `brocode_pull` — copy files or folders to/from Ubuntu on Android (`brocode_push` supports `all_devices: true` or comma-separated `device` to pack once and upload in parallel across the fleet).
  - `brocode_reverse` — manage `adb reverse` TCP port tunnels (Android `127.0.0.1:<port>` -> PC `127.0.0.1:<local_port>`) on one or all ADB devices (`all_devices: true`) so distributed Android workers reach a PC coordinator cleanly without firewall/IP issues.
  - `brocode_hardware` — query live SoC, CPU, Vulkan GPU, Camera2, sensors, audio, and permissions.
  - `brocode_open_tab` — run a command visibly inside a live BroCU terminal tab on Android.

For `linux/amd64` cross-compilation recipes (Go, C/C++, Rust), multi-device offload strategies, and Android `bro-*` hardware workflows, load the **`brocode-linux`** skill.
