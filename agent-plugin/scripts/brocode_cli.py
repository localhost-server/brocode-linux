#!/usr/bin/env python3
"""
BroCode Linux PC CLI (`brocode`) — Interactive control & remote build offload
for Android devices running BroCode Linux.
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import brocode_core as core  # noqa: E402


def cmd_devices(args: argparse.Namespace) -> int:
    devs = core.discover_devices(scan_lan=args.scan)
    if args.json:
        print(json.dumps(devs, indent=2))
        return 0
    if not devs:
        print("No BroCode Linux devices found. Try: brocode devices --scan")
        return 1
    for d in devs:
        star = "*" if d.get("isDefault") else " "
        status = "ONLINE" if d.get("bridgeOnline") else "ASLEEP"
        mem = f"{d.get('availMemMb')}/{d.get('totalMemMb')}MB" if d.get("totalMemMb") else "?"
        disk = f"{d.get('freeDiskGb')}GB free" if d.get("freeDiskGb") is not None else "?"
        print(
            f"{star} {d['alias']:<12} {d['deviceModel']:<22} [{status}/{d['transport']}] "
            f"CPUs={d.get('cpus') or '?'} RAM={mem} Disk={disk} ({d['serial']})"
        )
    return 0


def cmd_use(args: argparse.Namespace) -> int:
    if args.device in ("auto", "none", "clear"):
        cfg = core.load_config()
        cfg["default_device"] = None
        core.save_config(cfg)
        print("Cleared default device (will auto-select fastest online BroCode device).")
        return 0
    dev = core.resolve_device(args.device)
    cfg = core.load_config()
    cfg["default_device"] = dev["alias"]
    core.save_config(cfg)
    print(f"Default device set to: {dev['alias']} ({dev['deviceModel']} · {dev['serial']})")
    return 0


def _clean_remainder_cmd(tokens: list[str]) -> str:
    cleaned = list(tokens)
    if cleaned and cleaned[0] == "--":
        cleaned = cleaned[1:]
    return " ".join(cleaned).strip()


def cmd_exec(args: argparse.Namespace) -> int:
    command = _clean_remainder_cmd(args.command)
    if not command:
        print("Usage: brocode exec [-d <device>] [--boost] [--cwd <dir>] -- <command>", file=sys.stderr)
        return 2
    res = core.exec_on_device(
        cmd=command,
        device=args.device,
        cwd=args.cwd,
        boost=args.boost,
        timeout_sec=args.timeout,
        keep_background=args.bg,
    )
    if res.get("stdout"):
        sys.stdout.write(res["stdout"])
    if res.get("stderr"):
        sys.stderr.write(res["stderr"])
    elif not res.get("ok", True) and res.get("error"):
        print(f"brocode exec error: {res['error']}", file=sys.stderr)
    return int(res.get("exitCode", 0 if res.get("ok", False) else 1))


def cmd_run(args: argparse.Namespace) -> int:
    command = _clean_remainder_cmd(args.command)
    if not command:
        print("Usage: brocode run [--dir <dir>] [--pull <artifact>] -- <build command>", file=sys.stderr)
        return 2
    res = core.sync_and_build(
        local_dir=args.dir,
        build_cmd=command,
        device=args.device,
        remote_dir=args.remote_dir,
        pull_artifacts=args.pull or [],
        boost=not args.no_boost,
        timeout_sec=args.timeout,
        clean_remote=args.clean,
    )
    print(
        f"[brocode] device={res['device']} ({res['deviceModel']}) "
        f"synced={res['filesSynced']} files ({res['syncMs']}ms) build={res['buildMs']}ms exit={res['exitCode']}",
        file=sys.stderr,
    )
    if res.get("stdout"):
        sys.stdout.write(res["stdout"])
    if res.get("stderr"):
        sys.stderr.write(res["stderr"])
    elif not res.get("ok", True) and res.get("error"):
        print(f"brocode run error: {res['error']}", file=sys.stderr)
    for p in res.get("pulledArtifacts", []):
        print(f"[brocode] pulled {p['remotePath']} -> {p['localPath']}", file=sys.stderr)
    return int(res.get("exitCode", 0 if res.get("ok", False) else 1))


def cmd_push(args: argparse.Namespace) -> int:
    res = core.push_to_device(args.local_path, args.remote_path, device=args.device)
    print(
        f"Pushed {res['filesTransferred']} file(s) ({res['compressedBytes']} B compressed) "
        f"to {res['device']}:{res['remotePath']}"
    )
    return 0


def cmd_pull(args: argparse.Namespace) -> int:
    res = core.pull_from_device(args.remote_path, args.local_path, device=args.device)
    print(f"Pulled {res['device']}:{res['remotePath']} -> {res['localPath']} ({res['compressedBytes']} B)")
    return 0


def cmd_hardware(args: argparse.Namespace) -> int:
    data = core.get_hardware_summary(device=args.device)
    print(json.dumps(data, indent=2))
    return 0


def cmd_tabs(args: argparse.Namespace) -> int:
    data = core.list_tabs(device=args.device)
    if getattr(args, "json", False):
        print(json.dumps(data, indent=2))
        return 0
    tabs = data.get("tabs", [])
    print(f"Open tabs on {data['device']} ({data['deviceModel']}):")
    if not tabs:
        print("  (none)")
        return 0
    for t in tabs:
        flags = []
        if t.get("active"):
            flags.append("active")
        if t.get("attached"):
            flags.append("attached")
        if t.get("attachable"):
            flags.append("attachable")
        elif t.get("isSshMirror"):
            flags.append("ssh-mirror")
        else:
            flags.append("local-only")
        print(f"  [{t['id']}] {t['label']:<10} ({', '.join(flags)})")
    print(f"\nReconnect to any attachable tab: brocode shell -d {data['device']} --attach <label|id>")
    return 0


def cmd_shell(args: argparse.Namespace) -> int:
    import shutil

    if getattr(args, "list_tabs", False):
        return cmd_tabs(args)

    dev = core.resolve_device(args.device)
    tab_cmd = _clean_remainder_cmd(args.command)
    if tab_cmd and args.tab and not args.attach:
        core.open_in_android_tab(tab_cmd, device=dev["serial"])
        print(f"Opened live terminal tab on {dev['alias']} ({dev['deviceModel']}).")
        return 0

    if os.name == "nt":
        raise RuntimeError(
            "Interactive raw PTY 'brocode shell' requires a POSIX terminal (Linux/macOS/WSL). "
            "On Windows, use 'brocode exec', 'brocode shell --tab -- <cmd>', or the MCP brocode_session_* tools."
        )

    import select
    import signal
    import termios
    import tty

    tsize = shutil.get_terminal_size((120, 36))
    sess = core.PersistentPtySession(
        session_id="cli",
        dev=dev,
        cols=tsize.columns,
        rows=tsize.lines,
        mirror_tab=bool(args.tab),
        attach_tab=args.attach,
    )

    winch_dirty = [False]

    def _on_winch(_signum: int, _frame: object) -> None:
        winch_dirty[0] = True

    old_winch = signal.getsignal(signal.SIGWINCH) if hasattr(signal, "SIGWINCH") else None
    if hasattr(signal, "SIGWINCH"):
        signal.signal(signal.SIGWINCH, _on_winch)

    stdin_fd = sys.stdin.fileno()
    is_tty = sys.stdin.isatty()
    old_tty = termios.tcgetattr(stdin_fd) if is_tty else None
    stdin_eof = False
    try:
        if is_tty:
            tty.setraw(stdin_fd)
        while sess.is_alive:
            if winch_dirty[0]:
                winch_dirty[0] = False
                ns = shutil.get_terminal_size((120, 36))
                sess.resize(ns.lines, ns.columns)
            delta = sess.read(mode="delta", wait_ms=0, raw_ansi=True)
            if delta["output"]:
                os.write(sys.stdout.fileno(), delta["output"].encode("utf-8", errors="replace"))
            if stdin_eof:
                delta2 = sess.read(mode="delta", wait_ms=300, idle_ms=150, raw_ansi=True)
                if delta2["output"]:
                    os.write(sys.stdout.fileno(), delta2["output"].encode("utf-8", errors="replace"))
                else:
                    break
                continue
            rlist, _, _ = select.select([stdin_fd], [], [], 0.03)
            if stdin_fd in rlist:
                inp = os.read(stdin_fd, 4096)
                if not inp:
                    stdin_eof = True
                    continue
                sess.send_raw(inp)
        # Flush any trailing output on clean exit
        final_delta = sess.read(mode="delta", wait_ms=0, raw_ansi=True)
        if final_delta["output"]:
            os.write(sys.stdout.fileno(), final_delta["output"].encode("utf-8", errors="replace"))
    finally:
        if old_tty is not None:
            termios.tcsetattr(stdin_fd, termios.TCSADRAIN, old_tty)
        if hasattr(signal, "SIGWINCH") and old_winch is not None:
            signal.signal(signal.SIGWINCH, old_winch)
        tab_label = sess.tab_label
        sess.close()
        if is_tty and tab_label:
            try:
                live = core.list_tabs(device=dev["serial"]).get("tabs", [])
                if any(t.get("label") == tab_label for t in live):
                    print(
                        f"\n[BroCode] Detached from {tab_label} (still running on {dev['alias']}). "
                        f"Reconnect: brocode shell -d {dev['alias']} --attach {tab_label}",
                        file=sys.stderr,
                    )
            except Exception:
                pass
    return 0


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        prog="brocode",
        description="BroCode Linux PC client — discover devices, run commands, and offload builds to Android.",
    )
    sub = p.add_subparsers(dest="subcmd", required=True)

    p_dev = sub.add_parser("devices", aliases=["ls", "scan"], help="List reachable BroCode Linux Android devices")
    p_dev.add_argument("--scan", action="store_true", help="Sweep local Wi-Fi subnet for devices")
    p_dev.add_argument("--json", action="store_true", help="Print JSON output")
    p_dev.set_defaults(func=cmd_devices)

    p_use = sub.add_parser("use", help="Set default target device alias (or 'auto')")
    p_use.add_argument("device", help="Device alias (e.g. oneplus, lenovo), serial, or 'auto'")
    p_use.set_defaults(func=cmd_use)

    p_ex = sub.add_parser("exec", help="Execute a command inside Ubuntu on Android")
    p_ex.add_argument("-d", "--device", default=None, help="Target device alias or serial")
    p_ex.add_argument("--cwd", default=None, help="Working directory inside Ubuntu")
    p_ex.add_argument("--boost", action="store_true", help="Run with bro-boost (all cores + wake lock)")
    p_ex.add_argument("--bg", action="store_true", help="Keep background processes alive after exit")
    p_ex.add_argument("--timeout", type=int, default=180, help="Timeout in seconds")
    p_ex.add_argument("command", nargs=argparse.REMAINDER, help="Command to execute")
    p_ex.set_defaults(func=cmd_exec)

    p_run = sub.add_parser("run", aliases=["build"], help="Sync current project to Android, run build with bro-boost, and pull artifacts")
    p_run.add_argument("-d", "--device", default=None, help="Target device alias or serial")
    p_run.add_argument("--dir", default=os.getcwd(), help="Local project directory (default: current directory)")
    p_run.add_argument("--remote-dir", default=None, help="Remote Ubuntu build directory")
    p_run.add_argument("--pull", action="append", help="Relative artifact path to pull back (repeatable)")
    p_run.add_argument("--no-boost", action="store_true", help="Disable bro-boost wrapper")
    p_run.add_argument("--clean", action="store_true", help="Clean remote directory before syncing")
    p_run.add_argument("--timeout", type=int, default=600, help="Build timeout in seconds")
    p_run.add_argument("command", nargs=argparse.REMAINDER, help="Build command to execute")
    p_run.set_defaults(func=cmd_run)

    p_push = sub.add_parser("push", help="Push a local file or directory to Ubuntu on Android")
    p_push.add_argument("-d", "--device", default=None)
    p_push.add_argument("local_path")
    p_push.add_argument("remote_path")
    p_push.set_defaults(func=cmd_push)

    p_pull = sub.add_parser("pull", help="Pull a file or directory from Ubuntu on Android")
    p_pull.add_argument("-d", "--device", default=None)
    p_pull.add_argument("remote_path")
    p_pull.add_argument("local_path")
    p_pull.set_defaults(func=cmd_pull)

    p_hw = sub.add_parser("hardware", aliases=["hw"], help="Show full Android device hardware JSON")
    p_hw.add_argument("-d", "--device", default=None)
    p_hw.set_defaults(func=cmd_hardware)

    p_tabs = sub.add_parser("tabs", help="List open Android BroCU tabs that can be attached/reconnected")
    p_tabs.add_argument("-d", "--device", default=None)
    p_tabs.add_argument("--json", action="store_true", help="Print JSON output")
    p_tabs.set_defaults(func=cmd_tabs)

    p_sh = sub.add_parser("shell", help="Open interactive Ubuntu PTY shell or attach/reconnect to an Android tab")
    p_sh.add_argument("-d", "--device", default=None)
    p_sh.add_argument("--tab", action="store_true", help="Open a persistent Android BroCU BTab (survives PC disconnect)")
    p_sh.add_argument("-a", "--attach", default=None, help="Reconnect to an existing Android tab by label (e.g. BTab1, Tab1), ID, or 'active'")
    p_sh.add_argument("--list", dest="list_tabs", action="store_true", help="List open Android tabs")
    p_sh.add_argument("command", nargs=argparse.REMAINDER)
    p_sh.set_defaults(func=cmd_shell)

    return p


def main() -> int:
    parser = build_parser()
    if len(sys.argv) >= 2 and sys.argv[1] == "scan":
        sys.argv[1:2] = ["devices", "--scan"]
    args = parser.parse_args()
    try:
        return args.func(args)
    except Exception as e:
        print(f"brocode error: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
