#!/usr/bin/env python3
"""
Cross-platform CI test suite for BroCode Linux PC client & MCP server.
Runs without a physical Android device by spinning up a real loopback HTTP + duplex
PTY mock bridge server on 127.0.0.1, exercising brocode_core.py, brocode_cli.py
(including Win32 _run_windows_shell / _Win32RawConsole on Windows), and brocode_mcp.py
over real stdio JSON-RPC across Windows, Linux, and macOS.
"""

from __future__ import annotations

import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPTS_DIR = REPO_ROOT / "agent-plugin" / "scripts"
sys.path.insert(0, str(SCRIPTS_DIR))

import brocode_cli as cli  # noqa: E402
import brocode_core as core  # noqa: E402


class MockBroCodeBridge:
    """Minimal HTTP/1.1 + raw duplex /shell TCP server mimicking BroCodeLinuxService."""

    def __init__(self) -> None:
        self._sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self._sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self._sock.bind(("127.0.0.1", 0))
        self.port = self._sock.getsockname()[1]
        self._sock.listen(16)
        self._stop = threading.Event()
        self.resize_events: list[dict] = []
        self.terminal_inputs: list[str] = []
        self.opened_tabs: list[str] = []
        self.played_audio_bytes = bytearray()
        self.played_audio_qs: dict[str, list[str]] = {}
        self._thread = threading.Thread(target=self._serve, name="MockBridge", daemon=True)
        self._thread.start()

    def close(self) -> None:
        self._stop.set()
        try:
            self._sock.close()
        except OSError:
            pass

    def _serve(self) -> None:
        self._sock.settimeout(0.2)
        while not self._stop.is_set():
            try:
                conn, _ = self._sock.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._handle_conn, args=(conn,), daemon=True).start()

    def _send_json(self, conn: socket.socket, status: int, obj: dict) -> None:
        body = json.dumps(obj).encode("utf-8")
        hdr = (
            f"HTTP/1.1 {status} OK\r\n"
            f"Content-Type: application/json; charset=utf-8\r\n"
            f"Content-Length: {len(body)}\r\n"
            f"Connection: close\r\n\r\n"
        ).encode("ascii")
        conn.sendall(hdr + body)

    def _handle_conn(self, conn: socket.socket) -> None:
        try:
            conn.settimeout(5.0)
            raw = bytearray()
            while b"\r\n\r\n" not in raw:
                chunk = conn.recv(4096)
                if not chunk:
                    return
                raw.extend(chunk)
            sep = raw.index(b"\r\n\r\n")
            header_text = raw[:sep].decode("utf-8", errors="replace")
            lines = header_text.splitlines()
            method, target, _ = lines[0].split(" ", 2)
            headers: dict[str, str] = {}
            for ln in lines[1:]:
                if ":" in ln:
                    k, v = ln.split(":", 1)
                    headers[k.strip().lower()] = v.strip()
            clen = int(headers.get("content-length", "0") or "0")
            body = bytearray(raw[sep + 4 :])
            while len(body) < clen:
                chunk = conn.recv(4096)
                if not chunk:
                    break
                body.extend(chunk)

            parsed = urlsplit(target)
            path = parsed.path
            qs = parse_qs(parsed.query)

            if path == "/health":
                self._send_json(
                    conn,
                    200,
                    {
                        "ok": True,
                        "ready": True,
                        "deviceModel": "MockPhone",
                        "cpus": 8,
                        "totalMemMb": 12288,
                        "availMemMb": 8192,
                        "freeDiskGb": 64.5,
                        "lanIp": "127.0.0.1",
                    },
                )
                return

            if path == "/api/hardware":
                self._send_json(
                    conn,
                    200,
                    {
                        "ok": True,
                        "deviceModel": "MockPhone",
                        "cpus": 8,
                        "gpu": {"vulkan": "1.3", "renderer": "MockGPU"},
                    },
                )
                return

            if path == "/tabs":
                self._send_json(
                    conn,
                    200,
                    {
                        "ok": True,
                        "tabs": [
                            {"id": 1, "label": "Tab1", "active": False, "attachable": True, "attached": False},
                            {"id": 2, "label": "BTab1", "active": True, "attachable": True, "attached": False},
                        ],
                    },
                )
                return

            if path == "/terminal-screen":
                self._send_json(conn, 200, {"ok": True, "transcript": "bro@localhost:~$ echo hello\nhello\n"})
                return

            if path == "/terminal-input":
                data = json.loads(bytes(body).decode("utf-8"))
                self.terminal_inputs.append(data.get("text", ""))
                self._send_json(conn, 200, {"ok": True})
                return

            if path == "/terminal-open-tab":
                data = json.loads(bytes(body).decode("utf-8"))
                self.opened_tabs.append(data.get("cmd", ""))
                self._send_json(conn, 200, {"ok": True})
                return

            if path == "/api/tabs/resize":
                data = json.loads(bytes(body).decode("utf-8"))
                self.resize_events.append(data)
                self._send_json(conn, 200, {"ok": True})
                return

            if path == "/exec":
                data = json.loads(bytes(body).decode("utf-8"))
                cmd = data.get("cmd", "")
                self._send_json(
                    conn,
                    200,
                    {
                        "ok": True,
                        "exitCode": 0,
                        "stdout": f"MOCK_EXEC:{cmd}\n",
                        "stderr": "",
                    },
                )
                return

            if path == "/api/audio/record":
                hdr = (
                    "HTTP/1.1 200 OK\r\n"
                    "Content-Type: application/octet-stream\r\n"
                    "Connection: close\r\n\r\n"
                ).encode("ascii")
                conn.sendall(hdr + (b"\x01\x02" * 640))
                return

            if path == "/api/audio/play":
                self.played_audio_qs = qs
                played = bytearray(body)
                while True:
                    chunk = conn.recv(4096)
                    if not chunk:
                        break
                    played.extend(chunk)
                self.played_audio_bytes.extend(played)
                self._send_json(conn, 200, {"ok": True, "bytesPlayed": len(played)})
                return

            if path == "/shell":
                tab_label = qs.get("attach", [""])[0] or ("BTab1" if qs.get("tab", ["0"])[0] == "1" else "")
                hdr = (
                    "HTTP/1.1 200 OK\r\n"
                    "Content-Type: application/octet-stream\r\n"
                    "X-BroCode-Tab-Id: 2\r\n"
                    f"X-BroCode-Tab-Label: {tab_label or 'BTab1'}\r\n"
                    "\r\n"
                ).encode("ascii")
                conn.sendall(hdr + b"bro@mock:~$ ")
                conn.settimeout(2.0)
                while not self._stop.is_set():
                    try:
                        inp = conn.recv(4096)
                    except socket.timeout:
                        break
                    if not inp:
                        break
                    should_exit = False
                    for line in inp.splitlines(keepends=True):
                        if b"exit" in line:
                            conn.sendall(b"bye\r\n")
                            should_exit = True
                            break
                        conn.sendall(b"ECHO:" + line)
                    if should_exit:
                        break
                return

            self._send_json(conn, 404, {"ok": False, "error": f"Unknown path {path}"})
        except Exception:
            pass
        finally:
            try:
                conn.close()
            except OSError:
                pass


def make_mock_device() -> dict:
    return {
        "serial": "127.0.0.1:5000",
        "alias": "mockphone",
        "deviceModel": "MockPhone",
        "transport": "lan",
        "lanIp": "127.0.0.1",
        "bridgeOnline": True,
        "cpus": 8,
        "totalMemMb": 12288,
        "availMemMb": 8192,
        "freeDiskGb": 64.5,
        "isDefault": True,
    }


def run_tests() -> None:
    bridge = MockBroCodeBridge()
    old_port = core.BRIDGE_PORT
    old_resolve = core.resolve_device
    dev = make_mock_device()
    try:
        core.BRIDGE_PORT = bridge.port
        core.resolve_device = lambda selector=None, scan_if_missing=True: dev

        # 1. Core bridge helpers (health, hardware, tabs, screen, send, exec)
        health = core.get_health()
        assert health["ok"] and health["ready"], f"bad health: {health}"

        hw = core.get_hardware_summary()
        assert hw["gpu"]["vulkan"] == "1.3", f"bad hw: {hw}"

        tabs = core.list_tabs()
        assert len(tabs["tabs"]) == 2 and tabs["tabs"][1]["label"] == "BTab1", f"bad tabs: {tabs}"

        scr = core.get_terminal_screen()
        assert "echo hello" in scr["transcript"], f"bad screen: {scr}"

        core.send_terminal_input("uname -a\n")
        assert bridge.terminal_inputs == ["uname -a\n"], f"bad send: {bridge.terminal_inputs}"

        core.open_in_android_tab("htop")
        assert bridge.opened_tabs == ["htop"], f"bad open tab: {bridge.opened_tabs}"

        ex = core.exec_on_device("echo hi", boost=True)
        assert ex["exitCode"] == 0 and "bro-boost" in ex["stdout"], f"bad exec: {ex}"
        print("[PASS] 1/7 core bridge helpers")

        # 2. PersistentPtySession open, send, read, resize, close
        sess = core.PersistentPtySession(session_id="ci", dev=dev, cols=100, rows=30, mirror_tab=True)
        try:
            assert sess.tab_id == 2 and sess.tab_label == "BTab1", f"bad tab headers: {sess.tab_id}/{sess.tab_label}"
            boot = sess.read(mode="delta", wait_ms=500, idle_ms=50)
            assert "bro@mock:~$" in boot["output"], f"missing prompt: {boot}"
            sess.send_raw(b"ping\n")
            echoed = sess.read(mode="delta", wait_ms=500, idle_ms=50)
            assert "ECHO:ping" in echoed["output"], f"missing echo: {echoed}"
            sess.resize(40, 140)
            assert any(e.get("rows") == 40 and e.get("cols") == 140 for e in bridge.resize_events), (
                f"resize not received: {bridge.resize_events}"
            )
            sess.send_raw(b"exit\n")
            bye = sess.read(mode="delta", wait_ms=500, idle_ms=50)
            assert "bye" in bye["output"], f"missing bye: {bye}"
        finally:
            sess.close()
        print("[PASS] 2/7 PersistentPtySession duplex + resize")

        # 3. CLI parser + Win32 raw console context manager + piped shell E2E
        parser = cli.build_parser()
        parsed = parser.parse_args(["-s", "mockphone", "shell", "--mirror", "--attach", "BTab1"])
        assert parsed.global_device == "mockphone" and parsed.tab and parsed.attach == "BTab1"

        # Exercise _Win32RawConsole safely on every platform (calls real kernel32.dll on Windows)
        with cli._Win32RawConsole() as con:
            assert con is not None

        # Spawn real brocode_cli.py subprocess in piped shell mode via a tiny bootstrap
        runner = (
            "import sys; sys.path.insert(0, sys.argv[1]); "
            "import brocode_core as core, brocode_cli as cli; "
            f"core.BRIDGE_PORT = {bridge.port}; "
            f"core.resolve_device = lambda selector=None, scan_if_missing=True: {dev!r}; "
            "sys.argv = ['brocode', 'shell', '--tab']; "
            "raise SystemExit(cli.main())"
        )
        proc = subprocess.run(
            [sys.executable, "-c", runner, str(SCRIPTS_DIR)],
            input=b"hello_win\nexit\n",
            capture_output=True,
            timeout=15,
        )
        out_text = proc.stdout.decode("utf-8", errors="replace")
        assert proc.returncode == 0, f"cli shell rc={proc.returncode} stderr={proc.stderr.decode('utf-8', 'replace')}"
        assert "ECHO:hello_win" in out_text and "bye" in out_text, f"unexpected cli shell output: {out_text!r}"
        print("[PASS] 3/7 CLI parser + interactive/piped shell E2E")

        # 4. MCP server real stdio JSON-RPC (initialize + tools/list verifying all 14 tools)
        mcp_script = SCRIPTS_DIR / "brocode_mcp.py"
        mcp_proc = subprocess.Popen(
            [sys.executable, str(mcp_script)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            env={**os.environ, "BROCODE_BRIDGE_PORT": str(bridge.port)},
        )
        try:
            assert mcp_proc.stdin and mcp_proc.stdout
            mcp_proc.stdin.write(json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}}) + "\n")
            mcp_proc.stdin.write(json.dumps({"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}}) + "\n")
            mcp_proc.stdin.flush()
            r1 = json.loads(mcp_proc.stdout.readline())
            r2 = json.loads(mcp_proc.stdout.readline())
            assert r1["result"]["serverInfo"]["name"] == "brocode-linux", f"bad init: {r1}"
            tool_names = [t["name"] for t in r2["result"]["tools"]]
            assert len(tool_names) == 14, f"expected 14 MCP tools, got {len(tool_names)}: {tool_names}"
            assert "brocode_list_tabs" in tool_names and "brocode_session_open" in tool_names and "brocode_reverse" in tool_names
        finally:
            mcp_proc.terminate()
            try:
                mcp_proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                mcp_proc.kill()
        print("[PASS] 4/7 MCP server stdio JSON-RPC (14 tools)")

        # 5. brocode mic / speaker / audio parser & live /api/audio/{record,play} streaming
        mic_parsed = parser.parse_args(["mic", "start", "-d", "mockphone", "--rate", "16000"])
        assert mic_parsed.mic_action == "start" and mic_parsed.device == "mockphone" and mic_parsed.rate == 16000
        mic_ssh = parser.parse_args(["mic", "start", "--ssh", "192.168.1.50", "--ssh-port", "8022"])
        assert mic_ssh.ssh == "192.168.1.50" and mic_ssh.ssh_port == 8022
        spk_parsed = parser.parse_args(["speaker", "start", "-d", "mockphone", "--rate", "48000", "--channels", "2"])
        assert spk_parsed.speaker_action == "start" and spk_parsed.rate == 48000 and spk_parsed.channels == 2
        aud_parsed = parser.parse_args(["headset", "start", "-d", "mockphone", "--mic-rate", "16000", "--speaker-rate", "48000"])
        assert aud_parsed.audio_action == "start" and aud_parsed.mic_rate == 16000 and aud_parsed.speaker_rate == 48000
        got_pcm = bytearray()
        cli._stream_mic_chunks("127.0.0.1", bridge.port, 16000, lambda b: (got_pcm.extend(b), True)[1])
        assert len(got_pcm) == 1280 and got_pcm[:4] == b"\x01\x02\x01\x02", f"bad mic pcm: {len(got_pcm)}"
        spk_chunks = iter([b"\x10\x20\x30\x40" * 320, b"\x50\x60\x70\x80" * 160, b""])
        spk_res = cli._stream_speaker_pcm("127.0.0.1", bridge.port, 48000, 2, 0.9, lambda: next(spk_chunks))
        assert spk_res.get("ok") and spk_res.get("bytesPlayed") == 1920, f"bad speaker resp: {spk_res}"
        assert len(bridge.played_audio_bytes) == 1920 and bridge.played_audio_qs.get("rate") == ["48000"]
        print("[PASS] 5/7 brocode mic/speaker/audio parser + /api/audio/{record,play} stream")

        # 6. Multi-device fleet primitives (--all exec/push + brocode reverse)
        ex_all_p = parser.parse_args(["exec", "--all", "--boost", "--json", "--", "uname", "-a"])
        assert ex_all_p.all and ex_all_p.boost and ex_all_p.json
        ex_csv_p = parser.parse_args(["exec", "-d", "oneplus,lenovo", "--", "nproc"])
        assert ex_csv_p.device == "oneplus,lenovo" and cli._is_multi_device(ex_csv_p.device, False)
        push_all_p = parser.parse_args(["push", "--all", "./src", "/home/bro/src"])
        assert push_all_p.all and push_all_p.local_path == "./src" and push_all_p.remote_path == "/home/bro/src"
        rev_fwd_p = parser.parse_args(["reverse", "9500", "--all"])
        assert rev_fwd_p.remote_port == 9500 and rev_fwd_p.local_port is None and rev_fwd_p.all
        rev_map_p = parser.parse_args(["reverse", "9500", "9600", "-d", "oneplus,lenovo"])
        assert rev_map_p.remote_port == 9500 and rev_map_p.local_port == 9600 and rev_map_p.device == "oneplus,lenovo"
        rev_rm_p = parser.parse_args(["reverse", "--remove", "9500", "--all"])
        assert rev_rm_p.remove and rev_rm_p.remote_port == 9500 and rev_rm_p.all
        rev_ls_p = parser.parse_args(["reverse", "--list", "--all"])
        assert rev_ls_p.list and rev_ls_p.all

        dev2 = {**dev, "serial": "127.0.0.1:5001", "alias": "mocktab", "deviceModel": "MockTab", "totalMemMb": 8192}
        old_discover = core.discover_devices
        old_run_cmd = core._run_cmd
        try:
            core.discover_devices = lambda scan_lan=False: [dev, dev2]
            resolved_all = core.resolve_devices(all_devices=True)
            assert [d["alias"] for d in resolved_all] == ["mockphone", "mocktab"], f"bad resolve_devices: {resolved_all}"
            resolved_csv = core.resolve_devices(devices="mocktab,mockphone,mocktab")
            assert [d["alias"] for d in resolved_csv] == ["mocktab", "mockphone"], f"bad csv resolve: {resolved_csv}"

            # Parallel exec_on_devices across 2 devices
            f_exec = core.exec_on_devices("echo fleet_ok", all_devices=True, boost=True)
            assert f_exec["ok"] and f_exec["total"] == 2 and f_exec["succeeded"] == 2, f"bad fleet exec: {f_exec}"
            assert all("bro-boost" in r["stdout"] for r in f_exec["results"]), f"missing boost: {f_exec}"

            # Parallel push_to_devices (pack once, upload to 2 devices)
            with tempfile.TemporaryDirectory(prefix="brocode_fleet_push_") as td:
                f1 = Path(td) / "worker.txt"
                f1.write_text("hello fleet\n", encoding="utf-8")
                f_push = core.push_to_devices(str(f1), "/tmp/worker.txt", all_devices=True)
                assert f_push["ok"] and f_push["total"] == 2 and f_push["filesTransferred"] == 1, f"bad fleet push: {f_push}"

            # Parallel reverse_ports (ADB forward/list/remove/remove_all + non-ADB error isolation)
            adb_calls: list[list[str]] = []

            def _fake_adb(args_list: list[str], timeout: float = 15.0) -> tuple[int, str, str]:
                adb_calls.append(list(args_list))
                if "--list" in args_list:
                    return 0, "(reverse) tcp:9500 tcp:9500\n", ""
                return 0, "", ""

            core._run_cmd = _fake_adb
            adb_dev1 = {**dev, "transport": "adb", "serial": "192.168.1.10:5000", "alias": "oneplus"}
            adb_dev2 = {**dev2, "transport": "adb", "serial": "192.168.1.11:5000", "alias": "lenovo"}
            lan_dev = {**dev2, "transport": "http", "serial": "192.168.1.12", "alias": "lanonly"}

            r_fwd = core.reverse_ports(remote_port=9500, local_port=9600, _resolved_devs=[adb_dev1, adb_dev2])
            assert r_fwd["ok"] and r_fwd["succeeded"] == 2, f"bad reverse forward: {r_fwd}"
            assert ["adb", "-s", "192.168.1.10:5000", "reverse", "tcp:9500", "tcp:9600"] in adb_calls
            assert ["adb", "-s", "192.168.1.11:5000", "reverse", "tcp:9500", "tcp:9600"] in adb_calls

            r_ls = core.reverse_ports(list_only=True, _resolved_devs=[adb_dev1])
            assert r_ls["ok"] and r_ls["results"][0]["forwards"] == [{"remote": "tcp:9500", "local": "tcp:9500"}]

            r_rm = core.reverse_ports(remote_port=9500, remove=True, _resolved_devs=[adb_dev1])
            assert r_rm["ok"] and ["adb", "-s", "192.168.1.10:5000", "reverse", "--remove", "tcp:9500"] in adb_calls

            r_rm_all = core.reverse_ports(remove_all=True, _resolved_devs=[adb_dev1])
            assert r_rm_all["ok"] and ["adb", "-s", "192.168.1.10:5000", "reverse", "--remove-all"] in adb_calls

            # Mixed ADB + non-ADB: ADB succeeds, non-ADB fails cleanly without aborting ADB
            r_mix = core.reverse_ports(remote_port=9500, _resolved_devs=[adb_dev1, lan_dev])
            assert not r_mix["ok"] and r_mix["succeeded"] == 1 and r_mix["failed"] == 1, f"bad mixed reverse: {r_mix}"
        finally:
            core.discover_devices = old_discover
            core._run_cmd = old_run_cmd
        print("[PASS] 6/7 fleet --all exec/push + brocode reverse")

        # 7. Platform-specific helpers (_local_ipv4_subnets & _adb_bin)
        _ = core._local_ipv4_subnets()
        _ = core._adb_bin()
        print(f"[PASS] 7/7 platform helpers on {sys.platform} ({os.name})")
    finally:
        core.BRIDGE_PORT = old_port
        core.resolve_device = old_resolve
        bridge.close()

    print("\nALL 7/7 CROSS-PLATFORM CI TESTS PASSED.")


if __name__ == "__main__":
    run_tests()
