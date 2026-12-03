#!/usr/bin/env python3
"""
BroCode Linux MCP Server (stdio JSON-RPC 2.0, pure Python 3 stdlib).

Exposes connected Android devices running BroCode Linux as first-class native
AI agent tools (Antigravity `agy` & Claude Code) for persistent PTY shells,
remote command execution, cross-compilation build offload (including linux/amd64
binaries), file transfer, hardware telemetry, and Android terminal tab mirroring.
"""

from __future__ import annotations

import json
import sys
import traceback
from pathlib import Path
from typing import Any

# Ensure sibling brocode_core.py is importable regardless of cwd
sys.path.insert(0, str(Path(__file__).resolve().parent))
import brocode_core as core  # noqa: E402

SERVER_INFO = {
    "name": "brocode-linux",
    "version": "0.1.0",
}

TOOLS: list[dict[str, Any]] = [
    {
        "name": "brocode_list_devices",
        "description": (
            "Discover all Android phones and tablets running BroCode Linux (Ubuntu 24.04 ARM64) "
            "connected via USB ADB, Wireless ADB, or Wi-Fi LAN HTTP bridge (:14321). "
            "Returns device aliases (e.g. 'oneplus', 'lenovo'), models, CPU cores, free RAM/disk, "
            "and transport status. Set scan_lan=true if a device's Wi-Fi IP changed or ADB is offline."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "scan_lan": {
                    "type": "boolean",
                    "description": "Sweep local /24 Wi-Fi subnets for BroCode Linux bridges and reconnect Wireless ADB.",
                    "default": False,
                }
            },
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_exec",
        "description": (
            "Execute a shell command inside Ubuntu 24.04 ARM64 on a connected BroCode Linux Android device. "
            "Supports running compilers, tests, Python/Node/Go/Rust/C toolchains, and native Android bro-* "
            "hardware commands (bro-gpu, bro-sensor, bro-camera, bro-audio, bro-volume, bro-torch, etc.)."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "command": {
                    "type": "string",
                    "description": "Shell command to run inside Ubuntu as user 'bro'.",
                },
                "device": {
                    "type": "string",
                    "description": "Optional device alias (e.g. 'oneplus', 'lenovo'), serial, or model substring. Omit to auto-select default or fastest online device.",
                },
                "cwd": {
                    "type": "string",
                    "description": "Optional working directory inside Ubuntu (created automatically if missing, e.g. '/home/bro/builds/myapp').",
                },
                "boost": {
                    "type": "boolean",
                    "description": "Wrap command with 'bro-boost' to hold Android CPU/Wi-Fi wake lock and all CPU cores for heavy builds.",
                    "default": False,
                },
                "timeout_sec": {
                    "type": "integer",
                    "description": "Timeout in seconds (5 to 3600, default 180).",
                    "default": 180,
                },
                "keep_background": {
                    "type": "boolean",
                    "description": "Set true only when launching persistent background daemons so PRoot keeps child processes alive after exit.",
                    "default": False,
                },
            },
            "required": ["command"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_sync_and_build",
        "description": (
            "Offload a project build, test suite, or cross-compilation (including linux/amd64 Go/C/C++/Rust "
            "binaries for the PC) onto a fast BroCode Linux Android device (such as OnePlus Snapdragon). "
            "Automatically packs and syncs local_dir (skipping .git, node_modules, build, target), runs "
            "build_command with bro-boost, and optionally pulls compiled artifacts back into local_dir."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "local_dir": {
                    "type": "string",
                    "description": "Absolute path to the local PC project directory to sync.",
                },
                "build_command": {
                    "type": "string",
                    "description": "Build/compile/test command to execute inside the synced project directory on Android (e.g. 'GOOS=linux GOARCH=amd64 go build -o bin/mytool .' or 'make -j8').",
                },
                "device": {
                    "type": "string",
                    "description": "Optional device alias (e.g. 'oneplus', 'lenovo') or serial. Omit to auto-select default or fastest device.",
                },
                "remote_dir": {
                    "type": "string",
                    "description": "Optional remote Ubuntu directory (defaults to /home/bro/builds/<project-name>).",
                },
                "pull_artifacts": {
                    "type": "array",
                    "items": {"type": "string"},
                    "description": "Optional list of paths relative to the project root to pull back from Android to local_dir after a successful build (e.g. ['bin/mytool']).",
                },
                "boost": {
                    "type": "boolean",
                    "description": "Hold CPU/Wi-Fi wake lock via bro-boost during the build (default true).",
                    "default": True,
                },
                "timeout_sec": {
                    "type": "integer",
                    "description": "Build timeout in seconds (default 600).",
                    "default": 600,
                },
                "clean_remote": {
                    "type": "boolean",
                    "description": "Wipe remote_dir before syncing for a clean rebuild (default false).",
                    "default": False,
                },
            },
            "required": ["local_dir", "build_command"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_push",
        "description": "Copy a local PC file or directory into Ubuntu 24.04 on a BroCode Linux Android device.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "local_path": {
                    "type": "string",
                    "description": "Absolute path to the local file or directory on the PC.",
                },
                "remote_path": {
                    "type": "string",
                    "description": "Destination path inside Ubuntu on the Android device (e.g. '/home/bro/work/app').",
                },
                "device": {
                    "type": "string",
                    "description": "Optional device alias or serial.",
                },
            },
            "required": ["local_path", "remote_path"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_pull",
        "description": "Copy a file or directory (such as a compiled binary, log, or Camera2 photo) from Ubuntu on a BroCode Linux Android device back to the PC.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "remote_path": {
                    "type": "string",
                    "description": "Path inside Ubuntu on the Android device (e.g. '/home/bro/builds/app/dist/tool').",
                },
                "local_path": {
                    "type": "string",
                    "description": "Destination file or directory path on the PC.",
                },
                "device": {
                    "type": "string",
                    "description": "Optional device alias or serial.",
                },
            },
            "required": ["remote_path", "local_path"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_hardware",
        "description": (
            "Query live Android hardware capabilities and telemetry for a BroCode Linux device: "
            "SoC, CPU cores, Vulkan 1.3 GPU (device name, memory, API version), Camera2 lenses, "
            "available sensors, audio mics/speakers, location providers, and runtime permission states."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "device": {
                    "type": "string",
                    "description": "Optional device alias or serial.",
                }
            },
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_open_tab",
        "description": "Launch a command visibly inside a live Android terminal tab on the BroCode Linux device screen.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "command": {
                    "type": "string",
                    "description": "Command to execute inside a live visible BroCU terminal tab on Android.",
                },
                "device": {
                    "type": "string",
                    "description": "Optional device alias or serial.",
                },
            },
            "required": ["command"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_session_open",
        "description": (
            "Open a persistent interactive Ubuntu 24.04 PTY shell session on a BroCode Linux Android device. "
            "State (working directory, exported env vars, activated virtualenvs, interactive REPLs like python3/node/gdb, "
            "and background jobs) persists across multiple brocode_session_send calls until closed. "
            "Set mirror_tab=true to also stream the session live inside a visible BroCU tab on the Android screen."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "device": {
                    "type": "string",
                    "description": "Optional device alias (e.g. 'oneplus', 'lenovo') or serial.",
                },
                "name": {
                    "type": "string",
                    "description": "Optional custom session ID (auto-generated if omitted).",
                },
                "initial_cwd": {
                    "type": "string",
                    "description": "Optional initial working directory inside Ubuntu.",
                },
                "mirror_tab": {
                    "type": "boolean",
                    "description": "If true, mirrors the live interactive session visibly in a tab on the Android screen (default false).",
                    "default": False,
                },
                "cols": {
                    "type": "integer",
                    "description": "Terminal columns (default 120).",
                    "default": 120,
                },
                "rows": {
                    "type": "integer",
                    "description": "Terminal rows (default 36).",
                    "default": 36,
                },
            },
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_session_send",
        "description": (
            "Type a command or interactive keystrokes into an open persistent BroCode Linux PTY session and return "
            "the newly produced terminal output. Supports consecutive stateful commands (e.g. cd, export, venv, interactive prompts) "
            "and control signals (pass ctrl_c=true to send Ctrl+C, or set add_newline=false for raw keystrokes)."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "session_id": {
                    "type": "string",
                    "description": "Session ID returned by brocode_session_open.",
                },
                "input": {
                    "type": "string",
                    "description": "Command or text to type into the persistent session (can be empty if ctrl_c=true).",
                    "default": "",
                },
                "add_newline": {
                    "type": "boolean",
                    "description": "Append Enter/CR after input (default true). Set false for raw keystrokes or Ctrl+C.",
                    "default": True,
                },
                "ctrl_c": {
                    "type": "boolean",
                    "description": "Send Ctrl+C (SIGINT, 0x03) before any input to interrupt a running command.",
                    "default": False,
                },
                "wait_ms": {
                    "type": "integer",
                    "description": "Maximum milliseconds to wait for command output (default 4000, up to 120000). Set 0 to return immediately.",
                    "default": 4000,
                },
                "idle_ms": {
                    "type": "integer",
                    "description": "Stop waiting once output has been quiet for this many milliseconds (default 450).",
                    "default": 450,
                },
                "raw_ansi": {
                    "type": "boolean",
                    "description": "Return raw ANSI escape codes instead of cleaned plain text (default false).",
                    "default": False,
                },
            },
            "required": ["session_id"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_session_read",
        "description": (
            "Read output from an open persistent BroCode Linux PTY session without sending input. "
            "Use mode='delta' (default) to fetch only new output since the last send/read, or mode='tail' to inspect recent scrollback."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "session_id": {
                    "type": "string",
                    "description": "Session ID returned by brocode_session_open.",
                },
                "mode": {
                    "type": "string",
                    "enum": ["delta", "tail"],
                    "description": "'delta' returns only unread output; 'tail' returns the last tail_chars of scrollback.",
                    "default": "delta",
                },
                "tail_chars": {
                    "type": "integer",
                    "description": "Max characters to return when mode='tail' (default 8000).",
                    "default": 8000,
                },
                "wait_ms": {
                    "type": "integer",
                    "description": "Optional wait time in milliseconds for new output in delta mode (default 0).",
                    "default": 0,
                },
                "raw_ansi": {
                    "type": "boolean",
                    "description": "Keep raw ANSI escape codes (default false).",
                    "default": False,
                },
            },
            "required": ["session_id"],
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_session_list",
        "description": "List all currently open persistent BroCode Linux PTY sessions.",
        "inputSchema": {
            "type": "object",
            "properties": {},
            "additionalProperties": False,
        },
    },
    {
        "name": "brocode_session_close",
        "description": "Close an open persistent BroCode Linux PTY session and release its connection resources.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "session_id": {
                    "type": "string",
                    "description": "Session ID to close.",
                }
            },
            "required": ["session_id"],
            "additionalProperties": False,
        },
    },
]


def _dispatch_tool(name: str, args: dict[str, Any]) -> Any:
    if name == "brocode_list_devices":
        devices = core.discover_devices(scan_lan=bool(args.get("scan_lan", False)))
        return {"ok": True, "count": len(devices), "devices": devices}

    if name == "brocode_exec":
        return core.exec_on_device(
            cmd=str(args["command"]),
            device=args.get("device"),
            cwd=args.get("cwd"),
            boost=bool(args.get("boost", False)),
            timeout_sec=int(args.get("timeout_sec", 180)),
            keep_background=bool(args.get("keep_background", False)),
        )

    if name == "brocode_sync_and_build":
        return core.sync_and_build(
            local_dir=str(args["local_dir"]),
            build_cmd=str(args["build_command"]),
            device=args.get("device"),
            remote_dir=args.get("remote_dir"),
            pull_artifacts=args.get("pull_artifacts"),
            boost=bool(args.get("boost", True)),
            timeout_sec=int(args.get("timeout_sec", 600)),
            clean_remote=bool(args.get("clean_remote", False)),
        )

    if name == "brocode_push":
        return core.push_to_device(
            local_path=str(args["local_path"]),
            remote_path=str(args["remote_path"]),
            device=args.get("device"),
        )

    if name == "brocode_pull":
        return core.pull_from_device(
            remote_path=str(args["remote_path"]),
            local_path=str(args["local_path"]),
            device=args.get("device"),
        )

    if name == "brocode_hardware":
        return core.get_hardware_summary(device=args.get("device"))

    if name == "brocode_open_tab":
        return core.open_in_android_tab(
            cmd=str(args["command"]),
            device=args.get("device"),
        )

    if name == "brocode_session_open":
        return core.SESSION_MANAGER.open_session(
            device=args.get("device"),
            name=args.get("name"),
            mirror_tab=bool(args.get("mirror_tab", False)),
            cols=int(args.get("cols", 120)),
            rows=int(args.get("rows", 36)),
            initial_cwd=args.get("initial_cwd"),
        )

    if name == "brocode_session_send":
        sess = core.SESSION_MANAGER.get(str(args["session_id"]))
        text = str(args.get("input", ""))
        add_nl = bool(args.get("add_newline", True))
        if bool(args.get("ctrl_c", False)):
            text = "\x03" + text
            if text == "\x03":
                add_nl = False
        return sess.send(
            text=text,
            add_newline=add_nl,
            wait_ms=int(args.get("wait_ms", 4000)),
            idle_ms=int(args.get("idle_ms", 450)),
            raw_ansi=bool(args.get("raw_ansi", False)),
        )

    if name == "brocode_session_read":
        sess = core.SESSION_MANAGER.get(str(args["session_id"]))
        return sess.read(
            mode=str(args.get("mode", "delta")),
            tail_chars=int(args.get("tail_chars", 8000)),
            wait_ms=int(args.get("wait_ms", 0)),
            raw_ansi=bool(args.get("raw_ansi", False)),
        )

    if name == "brocode_session_list":
        items = core.SESSION_MANAGER.list_sessions()
        return {"ok": True, "count": len(items), "sessions": items}

    if name == "brocode_session_close":
        return core.SESSION_MANAGER.close_session(str(args["session_id"]))

    raise ValueError(f"Unknown tool: {name}")


def _write_message(msg: dict[str, Any], use_content_length: bool) -> None:
    encoded = json.dumps(msg, ensure_ascii=False).encode("utf-8")
    if use_content_length:
        header = f"Content-Length: {len(encoded)}\r\n\r\n".encode("ascii")
        sys.stdout.buffer.write(header + encoded)
    else:
        sys.stdout.buffer.write(encoded + b"\n")
    sys.stdout.buffer.flush()


def _read_message() -> tuple[dict[str, Any] | None, bool]:
    """Reads either newline-delimited JSON or Content-Length framed JSON-RPC."""
    stdin = sys.stdin.buffer
    while True:
        line = stdin.readline()
        if not line:
            return None, False
        stripped = line.strip()
        if not stripped:
            continue
        if stripped.startswith(b"{"):
            return json.loads(stripped.decode("utf-8")), False
        # Content-Length framing fallback
        if stripped.lower().startswith(b"content-length:"):
            length = int(stripped.split(b":", 1)[1].strip())
            while True:
                hdr = stdin.readline()
                if not hdr or hdr.strip() == b"":
                    break
            body = stdin.read(length)
            return json.loads(body.decode("utf-8")), True


def main() -> int:
    while True:
        try:
            req, use_cl = _read_message()
        except Exception as e:
            sys.stderr.write(f"[brocode-mcp] parse error: {e}\n")
            sys.stderr.flush()
            continue

        if req is None:
            return 0

        req_id = req.get("id")
        method = req.get("method", "")
        params = req.get("params") or {}

        # Notifications have no id and expect no response
        if req_id is None and method.startswith("notifications/"):
            continue

        try:
            if method == "initialize":
                client_proto = params.get("protocolVersion") or "2024-11-05"
                result = {
                    "protocolVersion": client_proto,
                    "capabilities": {"tools": {"listChanged": False}},
                    "serverInfo": SERVER_INFO,
                }
            elif method == "ping":
                result = {}
            elif method == "tools/list":
                result = {"tools": TOOLS}
            elif method == "tools/call":
                tool_name = params.get("name", "")
                tool_args = params.get("arguments") or {}
                try:
                    data = _dispatch_tool(tool_name, tool_args)
                    result = {
                        "content": [{"type": "text", "text": json.dumps(data, indent=2, ensure_ascii=False)}],
                        "isError": False,
                    }
                except Exception as te:
                    result = {
                        "content": [{"type": "text", "text": json.dumps({"ok": False, "error": str(te)}, indent=2)}],
                        "isError": True,
                    }
            else:
                if req_id is not None:
                    _write_message(
                        {
                            "jsonrpc": "2.0",
                            "id": req_id,
                            "error": {"code": -32601, "message": f"Method not found: {method}"},
                        },
                        use_cl,
                    )
                continue

            if req_id is not None:
                _write_message({"jsonrpc": "2.0", "id": req_id, "result": result}, use_cl)

        except Exception as e:
            sys.stderr.write(f"[brocode-mcp] internal error: {traceback.format_exc()}\n")
            sys.stderr.flush()
            if req_id is not None:
                _write_message(
                    {
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "error": {"code": -32603, "message": str(e)},
                    },
                    use_cl,
                )


if __name__ == "__main__":
    sys.exit(main())
