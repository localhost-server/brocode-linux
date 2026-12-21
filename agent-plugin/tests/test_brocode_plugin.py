#!/usr/bin/env python3
"""
End-to-end test suite for the BroCode Linux AI Agent Plugin (agy + Claude Code + brocode CLI).

Usage:
  python3 agent-plugin/tests/test_brocode_plugin.py             # Run static + installer + live device tests
  python3 agent-plugin/tests/test_brocode_plugin.py --offline   # Run static + isolated installer tests only
"""

from __future__ import annotations

import hashlib
import json
import os
import py_compile
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any

PLUGIN_DIR = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = PLUGIN_DIR / "scripts"
MCP_SCRIPT = SCRIPTS_DIR / "brocode_mcp.py"
CLI_SCRIPT = SCRIPTS_DIR / "brocode_cli.py"
INSTALL_SH = PLUGIN_DIR / "install.sh"

EXPECTED_TOOLS = {
    "brocode_list_devices",
    "brocode_list_tabs",
    "brocode_exec",
    "brocode_sync_and_build",
    "brocode_push",
    "brocode_pull",
    "brocode_reverse",
    "brocode_hardware",
    "brocode_open_tab",
    "brocode_session_open",
    "brocode_session_send",
    "brocode_session_read",
    "brocode_session_list",
    "brocode_session_close",
}


def run_cmd(cmd: list[str], env: dict[str, str] | None = None, timeout: int = 60) -> subprocess.CompletedProcess[str]:
    return subprocess.run(cmd, capture_output=True, text=True, env=env, timeout=timeout)


class McpClient:
    def __init__(self, script: Path):
        self.proc = subprocess.Popen(
            [sys.executable, str(script)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            bufsize=1,
        )
        self._id = 0

    def request(self, method: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        self._id += 1
        req: dict[str, Any] = {"jsonrpc": "2.0", "id": self._id, "method": method}
        if params is not None:
            req["params"] = params
        assert self.proc.stdin and self.proc.stdout
        self.proc.stdin.write(json.dumps(req) + "\n")
        self.proc.stdin.flush()
        line = self.proc.stdout.readline()
        assert line, f"EOF waiting for response to {method}; stderr={self.proc.stderr.read() if self.proc.stderr else ''}"
        return json.loads(line)

    def notify(self, method: str, params: dict[str, Any] | None = None) -> None:
        msg: dict[str, Any] = {"jsonrpc": "2.0", "method": method}
        if params is not None:
            msg["params"] = params
        assert self.proc.stdin
        self.proc.stdin.write(json.dumps(msg) + "\n")
        self.proc.stdin.flush()

    def call_tool(self, name: str, arguments: dict[str, Any] | None = None) -> tuple[bool, Any]:
        resp = self.request("tools/call", {"name": name, "arguments": arguments or {}})
        assert "result" in resp, f"RPC error for {name}: {resp}"
        res = resp["result"]
        is_err = bool(res.get("isError", False))
        text = res["content"][0]["text"]
        try:
            parsed = json.loads(text)
        except Exception:
            parsed = text
        return is_err, parsed

    def close(self) -> None:
        try:
            if self.proc.stdin:
                self.proc.stdin.close()
        except Exception:
            pass
        try:
            self.proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.proc.kill()


def test_manifests_and_syntax() -> None:
    print("[1/7] Validating manifests, Python syntax, shell syntax, and branding...")
    agy_manifest = json.loads((PLUGIN_DIR / "plugin.json").read_text(encoding="utf-8"))
    mcp_cfg = json.loads((PLUGIN_DIR / "mcp_config.json").read_text(encoding="utf-8"))
    claude_manifest = json.loads((PLUGIN_DIR / ".claude-plugin" / "plugin.json").read_text(encoding="utf-8"))

    assert agy_manifest["name"] == "brocode-linux"
    assert claude_manifest["name"] == "brocode-linux"
    assert agy_manifest["version"] == claude_manifest["version"]
    assert (PLUGIN_DIR / agy_manifest["logo"]).is_file(), "Missing logo asset"
    assert "brocode" in mcp_cfg.get("mcpServers", {})
    assert "brocode" in claude_manifest.get("mcpServers", {})

    skill_md = PLUGIN_DIR / "skills" / "brocode-linux" / "SKILL.md"
    rule_md = PLUGIN_DIR / "rules" / "AGENTS.md"
    assert skill_md.is_file() and "---" in skill_md.read_text(encoding="utf-8")[:20]
    assert rule_md.is_file()

    for py_file in sorted(SCRIPTS_DIR.glob("*.py")):
        py_compile.compile(str(py_file), doraise=True)

    r_bash = run_cmd(["bash", "-n", str(INSTALL_SH)])
    assert r_bash.returncode == 0, f"bash -n failed: {r_bash.stderr}"

    # Verify zero forbidden branding words across agent-plugin (excluding this test file)
    forbidden = "ter" + "mux"
    for p in PLUGIN_DIR.rglob("*"):
        if p.is_file() and p.suffix in {".md", ".py", ".sh", ".json"} and p.resolve() != Path(__file__).resolve():
            txt = p.read_text(encoding="utf-8", errors="ignore").lower()
            assert forbidden not in txt, f"Forbidden branding string found in {p}"

    print("  OK: JSON manifests, Python bytecode, install.sh syntax, and branding clean.")


def test_agent_validators() -> None:
    print("[2/7] Running native agy & Claude Code plugin validators...")
    if shutil.which("agy"):
        r = run_cmd(["agy", "plugin", "validate", "--strict", str(PLUGIN_DIR)])
        assert r.returncode == 0, f"agy plugin validate --strict failed:\n{r.stdout}\n{r.stderr}"
        print("  OK: agy plugin validate --strict PASSED (0 warnings).")
    else:
        print("  SKIP: agy CLI not on PATH.")

    if shutil.which("claude"):
        r = run_cmd(["claude", "plugin", "validate", str(PLUGIN_DIR)])
        assert r.returncode == 0, f"claude plugin validate failed:\n{r.stdout}\n{r.stderr}"
        print("  OK: claude plugin validate PASSED.")
    else:
        print("  SKIP: claude CLI not on PATH.")


def test_isolated_installer() -> None:
    print("[3/7] Testing install.sh --all in an isolated temporary HOME...")
    with tempfile.TemporaryDirectory(prefix="brocode_install_test_") as tmp_home:
        env = os.environ.copy()
        env["HOME"] = tmp_home
        # Ensure fallback ~/.claude.json path is exercised even when claude binary exists by also testing fallback
        # First test with full PATH (exercises real agy + real claude if installed)
        r = run_cmd(["bash", str(INSTALL_SH), "--all"], env=env, timeout=60)
        assert r.returncode == 0, f"install.sh --all failed:\n{r.stdout}\n{r.stderr}"

        share = Path(tmp_home) / ".local" / "share" / "brocode-linux-plugin"
        agy_dir = Path(tmp_home) / ".gemini" / "config" / "plugins" / "brocode-linux"
        claude_skill = Path(tmp_home) / ".claude" / "skills" / "brocode-linux" / "SKILL.md"
        cli_bin = Path(tmp_home) / ".local" / "bin" / "brocode"

        assert (share / "scripts" / "brocode_mcp.py").is_file()
        assert (agy_dir / "plugin.json").is_file()
        assert claude_skill.is_file()
        assert cli_bin.is_symlink() and os.access(cli_bin, os.X_OK)

        if shutil.which("agy"):
            rv = run_cmd(["agy", "plugin", "validate", "--strict", str(agy_dir)], env=env)
            assert rv.returncode == 0, f"Installed agy plugin failed strict validate:\n{rv.stdout}\n{rv.stderr}"

        # Verify ~/.claude.json contains brocode MCP registration
        claude_json = Path(tmp_home) / ".claude.json"
        assert claude_json.is_file(), f"Expected {claude_json} to be written"
        cfg = json.loads(claude_json.read_text(encoding="utf-8"))
        assert "brocode" in cfg.get("mcpServers", {}), f"brocode missing from {claude_json}: {cfg}"

        # Also test fallback ~/.claude.json writer when claude binary is NOT on PATH
        with tempfile.TemporaryDirectory(prefix="brocode_install_fallback_") as tmp_home2:
            env2 = os.environ.copy()
            env2["HOME"] = tmp_home2
            env2["PATH"] = "/usr/bin:/bin"
            r2 = run_cmd(["bash", str(INSTALL_SH), "--claude"], env=env2, timeout=30)
            assert r2.returncode == 0, f"install.sh --claude fallback failed:\n{r2.stdout}\n{r2.stderr}"
            cj2 = json.loads((Path(tmp_home2) / ".claude.json").read_text(encoding="utf-8"))
            assert cj2["mcpServers"]["brocode"]["command"] == "python3"
            assert cj2["mcpServers"]["brocode"]["args"][0].endswith("scripts/brocode_mcp.py")

    print("  OK: Isolated install.sh (--all and fallback --claude) PASSED.")


def test_mcp_protocol_and_live_devices() -> str:
    print("[4/7] Testing MCP JSON-RPC protocol + device discovery + hardware + exec...")
    client = McpClient(MCP_SCRIPT)
    try:
        # Test initialize + ping + tools/list
        init = client.request("initialize", {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "test", "version": "1.0"}})
        assert init["result"]["serverInfo"]["name"] == "brocode-linux"
        client.notify("notifications/initialized")

        ping = client.request("ping")
        assert ping["result"] == {}

        tools_resp = client.request("tools/list")
        tool_names = {t["name"] for t in tools_resp["result"]["tools"]}
        assert tool_names == EXPECTED_TOOLS, f"Tool set mismatch: {tool_names ^ EXPECTED_TOOLS}"

        # Invalid tool must return isError: True
        is_err, err_msg = client.call_tool("nonexistent_tool", {})
        assert is_err, f"Expected error for nonexistent_tool, got: {err_msg}"

        # List devices
        is_err, devs = client.call_tool("brocode_list_devices", {"scan_lan": False})
        assert not is_err, f"brocode_list_devices failed: {devs}"
        devices = devs.get("devices", [])
        assert len(devices) >= 1, "No online BroCode Linux devices found via ADB/LAN"
        aliases = [d["alias"] for d in devices]
        target = "oneplus" if "oneplus" in aliases else aliases[0]
        print(f"  Connected devices: {aliases} (testing primary target: '{target}')")

        # Hardware telemetry
        is_err, hw = client.call_tool("brocode_hardware", {"device": target})
        assert not is_err, f"brocode_hardware failed: {hw}"
        assert "device" in hw and ("hardware" in hw or "gpu" in hw or "model" in str(hw).lower())

        # Exec (normal + bro-boost)
        is_err, ex1 = client.call_tool("brocode_exec", {"device": target, "command": "echo BROCODE_TEST_OK && uname -m"})
        assert not is_err and ex1["exitCode"] == 0 and "BROCODE_TEST_OK" in ex1["stdout"], f"exec failed: {ex1}"

        is_err, ex2 = client.call_tool("brocode_exec", {"device": target, "command": "echo BOOST_OK", "boost": True})
        assert not is_err and ex2["exitCode"] == 0 and "BOOST_OK" in ex2["stdout"], f"boost exec failed: {ex2}"

        print("  OK: MCP protocol (14 tools), list_devices, hardware, exec, and bro-boost PASSED.")
        return target
    finally:
        client.close()


def test_push_pull_and_sync_build(target: str) -> None:
    print(f"[5/7] Testing push/pull SHA-256 round-trip & sync_and_build on '{target}'...")
    client = McpClient(MCP_SCRIPT)
    remote_tmp = "/tmp/brocode_plugin_test_rt"
    remote_build = "/home/bro/builds/brocode_plugin_selftest"
    try:
        client.request("initialize", {"protocolVersion": "2025-03-26", "capabilities": {}, "clientInfo": {"name": "test", "version": "1.0"}})
        with tempfile.TemporaryDirectory(prefix="brocode_rt_") as td:
            src_dir = Path(td) / "src"
            src_dir.mkdir()
            payload = os.urandom(32768)
            src_file = src_dir / "blob.bin"
            src_file.write_bytes(payload)
            expected_sha = hashlib.sha256(payload).hexdigest()

            # Push single file
            is_err, p_res = client.call_tool("brocode_push", {
                "device": target,
                "local_path": str(src_file),
                "remote_path": f"{remote_tmp}/blob.bin",
            })
            assert not is_err, f"push failed: {p_res}"

            # Pull single file back
            pulled_file = Path(td) / "pulled_blob.bin"
            is_err, pl_res = client.call_tool("brocode_pull", {
                "device": target,
                "remote_path": f"{remote_tmp}/blob.bin",
                "local_path": str(pulled_file),
            })
            assert not is_err, f"pull failed: {pl_res}"
            actual_sha = hashlib.sha256(pulled_file.read_bytes()).hexdigest()
            assert actual_sha == expected_sha, f"SHA-256 mismatch: {actual_sha} != {expected_sha}"

            # Sync and build a tiny program (C ELF if clang/gcc installed, else portable python3 artifact)
            proj_dir = Path(td) / "hello_c"
            proj_dir.mkdir()
            (proj_dir / "hello.c").write_text(
                '#include <stdio.h>\nint main(void) { puts("BROCODE_BUILD_OK"); return 0; }\n',
                encoding="utf-8",
            )
            build_cmd = (
                'CC=$(command -v clang || command -v gcc || true); '
                'mkdir -p out; '
                'if [ -n "$CC" ]; then "$CC" -O2 hello.c -o out/hello && ./out/hello; '
                'else printf "#!/usr/bin/env python3\\nprint(\\"BROCODE_BUILD_OK\\")\\n" > out/hello && chmod +x out/hello && ./out/hello; fi'
            )
            is_err, sb_res = client.call_tool("brocode_sync_and_build", {
                "device": target,
                "local_dir": str(proj_dir),
                "remote_dir": remote_build,
                "build_command": build_cmd,
                "pull_artifacts": ["out/hello"],
                "boost": True,
                "clean_remote": True,
            })
            assert not is_err and sb_res.get("exitCode") == 0, f"sync_and_build failed: {sb_res}"
            assert "BROCODE_BUILD_OK" in sb_res.get("stdout", ""), f"Unexpected build stdout: {sb_res}"
            pulled_bin = proj_dir / "out" / "hello"
            raw_head = pulled_bin.read_bytes()[:4] if pulled_bin.is_file() else b""
            assert raw_head in (b"\x7fELF", b"#!/u"), f"Pulled artifact invalid: {raw_head!r}"

        print("  OK: push/pull SHA-256 round-trip & sync_and_build PASSED.")
    finally:
        try:
            client.call_tool("brocode_exec", {"device": target, "command": f"rm -rf {remote_tmp} {remote_build}"})
        except Exception:
            pass
        client.close()


def test_persistent_pty_sessions(target: str) -> None:
    print(f"[6/7] Testing persistent interactive PTY sessions on '{target}'...")
    client = McpClient(MCP_SCRIPT)
    sid = None
    try:
        client.request("initialize", {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "test", "version": "1.0"}})

        # Open session
        is_err, opened = client.call_tool("brocode_session_open", {
            "device": target,
            "name": "selftest-pty",
            "initial_cwd": "/tmp",
            "mirror_tab": False,
        })
        assert not is_err and opened.get("alive"), f"session_open failed: {opened}"
        sid = opened["sessionId"]

        # Verify persistent state across sequential commands
        is_err, s1 = client.call_tool("brocode_session_send", {
            "session_id": sid,
            "input": "export BRO_PERSIST_VAR=4242 && mkdir -p /tmp/bro_pty_dir && cd /tmp/bro_pty_dir",
            "wait_ms": 3000,
        })
        assert not is_err, f"session_send 1 failed: {s1}"

        is_err, s2 = client.call_tool("brocode_session_send", {
            "session_id": sid,
            "input": "echo STATE_CHECK:$(pwd):$BRO_PERSIST_VAR",
            "wait_ms": 3000,
        })
        assert not is_err and "STATE_CHECK:/tmp/bro_pty_dir:4242" in s2.get("output", ""), f"State did not persist: {s2}"

        # Interactive Python REPL + Ctrl+C + exit
        is_err, s3 = client.call_tool("brocode_session_send", {
            "session_id": sid,
            "input": "python3 -q",
            "wait_ms": 3000,
        })
        assert not is_err, f"python3 launch failed: {s3}"

        is_err, s4 = client.call_tool("brocode_session_send", {
            "session_id": sid,
            "input": "print('REPL_MATH', 17 * 23)",
            "wait_ms": 3000,
        })
        assert not is_err and "REPL_MATH 391" in s4.get("output", ""), f"REPL output missing: {s4}"

        is_err, s5 = client.call_tool("brocode_session_send", {
            "session_id": sid,
            "input": "exit()",
            "ctrl_c": True,
            "wait_ms": 3000,
        })
        assert not is_err, f"REPL exit failed: {s5}"

        # Read tail scrollback & list sessions
        is_err, rd = client.call_tool("brocode_session_read", {"session_id": sid, "mode": "tail", "tail_chars": 4000})
        assert not is_err and "REPL_MATH 391" in rd.get("output", ""), f"session_read tail missing output: {rd}"

        is_err, lst = client.call_tool("brocode_session_list", {})
        assert not is_err and any(s["sessionId"] == sid for s in lst.get("sessions", [])), f"session_list missing {sid}: {lst}"

        # Clean up temp dir inside session then close
        client.call_tool("brocode_session_send", {"session_id": sid, "input": "cd /tmp && rm -rf /tmp/bro_pty_dir", "wait_ms": 2000})
        is_err, closed = client.call_tool("brocode_session_close", {"session_id": sid})
        assert not is_err and closed.get("closed") is True, f"session_close failed: {closed}"
        sid = None

        # Verify brocode_list_tabs (if device runs v0.1.0+ with /tabs endpoint)
        is_err_tabs, tabs_res = client.call_tool("brocode_list_tabs", {"device": target})
        if not is_err_tabs:
            assert tabs_res.get("ok") is True and isinstance(tabs_res.get("tabs"), list), f"Unexpected list_tabs: {tabs_res}"
            print(f"  OK: brocode_list_tabs returned {len(tabs_res['tabs'])} live tab(s).")

        print("  OK: Persistent PTY (cwd/env persistence, Python REPL, Ctrl+C, read, list, close) PASSED.")
    finally:
        if sid:
            try:
                client.call_tool("brocode_session_close", {"session_id": sid})
            except Exception:
                pass
        client.close()


def _get_adb_forwards() -> set[str]:
    if not shutil.which("adb"):
        return set()
    r = run_cmd(["adb", "forward", "--list"])
    return {line.strip() for line in r.stdout.splitlines() if line.strip()}


def test_cli_and_no_leaked_forwards(target: str, initial_forwards: set[str]) -> None:
    print(f"[7/7] Testing brocode CLI & verifying zero leaked ADB forwards...")
    r_dev = run_cmd([sys.executable, str(CLI_SCRIPT), "devices"])
    assert r_dev.returncode == 0 and target in r_dev.stdout.lower(), f"cli devices failed:\n{r_dev.stdout}\n{r_dev.stderr}"

    r_exec = run_cmd([sys.executable, str(CLI_SCRIPT), "exec", "-d", target, "echo CLI_EXEC_OK"])
    assert r_exec.returncode == 0 and "CLI_EXEC_OK" in r_exec.stdout, f"cli exec failed:\n{r_exec.stdout}\n{r_exec.stderr}"

    r_hw = run_cmd([sys.executable, str(CLI_SCRIPT), "hardware", "-d", target])
    assert r_hw.returncode == 0 and "gpu" in r_hw.stdout.lower(), f"cli hardware failed:\n{r_hw.stdout}\n{r_hw.stderr}"

    r_tabs = run_cmd([sys.executable, str(CLI_SCRIPT), "tabs", "-d", target, "--json"])
    if r_tabs.returncode == 0:
        parsed_tabs = json.loads(r_tabs.stdout)
        assert parsed_tabs.get("ok") is True and isinstance(parsed_tabs.get("tabs"), list), f"cli tabs invalid: {parsed_tabs}"

    leaked = _get_adb_forwards() - initial_forwards
    assert not leaked, f"Leaked ephemeral ADB forwards detected: {sorted(leaked)}"

    print("  OK: brocode CLI (devices, exec, hardware) & zero leaked ADB forwards PASSED.")


def main() -> int:
    offline = "--offline" in sys.argv[1:]
    initial_forwards = _get_adb_forwards()
    test_manifests_and_syntax()
    test_agent_validators()
    test_isolated_installer()
    if offline:
        print("\nALL OFFLINE TESTS PASSED!")
        return 0
    target = test_mcp_protocol_and_live_devices()
    test_push_pull_and_sync_build(target)
    test_persistent_pty_sessions(target)
    test_cli_and_no_leaked_forwards(target, initial_forwards)
    print("\nALL 7/7 END-TO-END TEST SUITES PASSED!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
