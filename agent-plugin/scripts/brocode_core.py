#!/usr/bin/env python3
"""
BroCode Linux PC Core — Multi-device discovery, remote execution, file sync,
and cross-compilation build offload for Android devices running BroCode Linux.

Zero third-party Python dependencies (pure Python 3 standard library).
Supports USB ADB, Wireless ADB (ports 5000-6000), and direct LAN HTTP bridge (:14321).
"""

from __future__ import annotations

import atexit
import base64
import codecs
import concurrent.futures
import io
import json
import os
import re
import shlex
import shutil
import socket
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

BRIDGE_PORT = int(os.environ.get("BROCODE_BRIDGE_PORT", "14321"))
CONFIG_DIR = Path.home() / ".config" / "brocode"
CONFIG_FILE = CONFIG_DIR / "config.json"

DEFAULT_SYNC_EXCLUDES = {
    ".git",
    "node_modules",
    ".gradle",
    "build",
    "target",
    "__pycache__",
    ".pytest_cache",
    ".venv",
    "venv",
    ".mypy_cache",
    ".next",
    ".nuxt",
    "dist",
    ".DS_Store",
}


def load_config() -> dict[str, Any]:
    if not CONFIG_FILE.exists():
        return {"default_device": None, "aliases": {}, "known_ips": []}
    try:
        data = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            data.setdefault("default_device", None)
            data.setdefault("aliases", {})
            data.setdefault("known_ips", [])
            return data
    except Exception:
        pass
    return {"default_device": None, "aliases": {}, "known_ips": []}


_CONFIG_LOCK = threading.Lock()


def save_config(cfg: dict[str, Any]) -> None:
    with _CONFIG_LOCK:
        CONFIG_DIR.mkdir(parents=True, exist_ok=True)
        payload = json.dumps(cfg, indent=2) + "\n"
        fd, tmp_name = tempfile.mkstemp(prefix=".config_", suffix=".tmp", dir=str(CONFIG_DIR))
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(payload)
            os.replace(tmp_name, CONFIG_FILE)
        except Exception:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise


_ADB_BIN_CACHE: str | None = None


def _adb_bin() -> str:
    global _ADB_BIN_CACHE
    if _ADB_BIN_CACHE:
        return _ADB_BIN_CACHE
    found = shutil.which("adb")
    if found:
        _ADB_BIN_CACHE = found
        return found
    if os.name == "nt":
        candidates: list[Path] = []
        for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            val = os.environ.get(env_var)
            if val:
                candidates.append(Path(val) / "platform-tools" / "adb.exe")
        local_app = os.environ.get("LOCALAPPDATA")
        if local_app:
            candidates.append(Path(local_app) / "Android" / "Sdk" / "platform-tools" / "adb.exe")
            candidates.append(Path(local_app) / "Microsoft" / "WinGet" / "Links" / "adb.exe")
        user_profile = os.environ.get("USERPROFILE")
        if user_profile:
            candidates.append(Path(user_profile) / "scoop" / "shims" / "adb.exe")
        for c in candidates:
            if c.is_file():
                _ADB_BIN_CACHE = str(c)
                return _ADB_BIN_CACHE
    return "adb"


def _run_cmd(args: list[str], timeout: float = 15.0) -> tuple[int, str, str]:
    cmd_args = [_adb_bin(), *args[1:]] if args and args[0] == "adb" else args
    kwargs: dict[str, Any] = {
        "capture_output": True,
        "text": True,
        "encoding": "utf-8",
        "errors": "replace",
        "timeout": timeout,
    }
    if os.name == "nt":
        kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.run(cmd_args, **kwargs)
        return proc.returncode, proc.stdout, proc.stderr
    except FileNotFoundError:
        return 127, "", f"Command not found: {cmd_args[0]}"
    except subprocess.TimeoutExpired:
        return 124, "", f"Command timed out after {timeout}s: {' '.join(cmd_args)}"


def _get_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _http_request(
    host: str,
    port: int,
    method: str,
    path: str,
    body: bytes | None = None,
    content_type: str = "application/json; charset=utf-8",
    timeout: float = 30.0,
) -> tuple[int, bytes]:
    url = f"http://{host}:{port}{path}"
    headers = {"X-BroCode-Client": "bridge"}
    if body is not None:
        headers["Content-Type"] = content_type
    req = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()
    except Exception as e:
        raise RuntimeError(f"HTTP {method} {url} failed: {e}") from e


def _local_ipv4_subnets() -> list[str]:
    subnets: set[str] = set()
    try:
        if os.name == "nt":
            rc, out, _ = _run_cmd(["ipconfig"], timeout=3.0)
            if rc == 0:
                for m in re.finditer(r"IPv4 Address[^:]*:\s*(\d+\.\d+\.\d+)\.\d+", out):
                    if not m.group(1).startswith(("127.", "169.254.")):
                        subnets.add(m.group(1))
        else:
            rc, out, _ = _run_cmd(["ip", "-4", "-o", "addr", "show", "scope", "global"], timeout=3.0)
            if rc == 0:
                for line in out.splitlines():
                    if any(v in line for v in ("docker", "br-", "veth", "virbr", "tun", "wg")):
                        continue
                    m = re.search(r"inet\s+(\d+\.\d+\.\d+)\.\d+/", line)
                    if m and not m.group(1).startswith(("127.", "169.254.")):
                        subnets.add(m.group(1))
            else:
                rc2, out2, _ = _run_cmd(["ifconfig"], timeout=3.0)
                if rc2 == 0:
                    for m in re.finditer(r"inet\s+(\d+\.\d+\.\d+)\.\d+", out2):
                        if not m.group(1).startswith(("127.", "169.254.")):
                            subnets.add(m.group(1))
    except Exception:
        pass
    if not subnets:
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect(("8.8.8.8", 80))
                ip = s.getsockname()[0]
                parts = ip.split(".")
                if len(parts) == 4 and not ip.startswith(("127.", "169.254.")):
                    subnets.add(".".join(parts[:3]))
        except Exception:
            pass
    return sorted(subnets)


def _probe_tcp(ip: str, port: int, timeout: float = 0.25) -> bool:
    try:
        with socket.create_connection((ip, port), timeout=timeout):
            return True
    except Exception:
        return False


def _probe_http_bridge(ip: str, port: int = BRIDGE_PORT, timeout: float = 1.2) -> dict[str, Any] | None:
    if not _probe_tcp(ip, port, timeout=0.35):
        return None
    try:
        status, raw = _http_request(ip, port, "GET", "/health", timeout=timeout)
        if status == 200:
            data = json.loads(raw.decode("utf-8", errors="replace"))
            if isinstance(data, dict) and data.get("ok"):
                return data
    except Exception:
        pass
    return None


def _list_adb_serials() -> list[dict[str, str]]:
    rc, out, _ = _run_cmd(["adb", "devices", "-l"], timeout=5.0)
    if rc != 0:
        return []
    devices: list[dict[str, str]] = []
    for line in out.splitlines()[1:]:
        line = line.strip()
        if not line:
            continue
        parts = line.split()
        if len(parts) < 2 or parts[1] != "device":
            continue
        serial = parts[0]
        kv: dict[str, str] = {"serial": serial}
        for tok in parts[2:]:
            if ":" in tok:
                k, v = tok.split(":", 1)
                kv[k] = v
        devices.append(kv)
    return devices


def _alloc_adb_forward(serial: str) -> int:
    # Prefer atomic `tcp:0` allocation to avoid parallel port-allocation TOCTOU races
    rc, out, err = _run_cmd(["adb", "-s", serial, "forward", "tcp:0", f"tcp:{BRIDGE_PORT}"], timeout=8.0)
    if rc == 0 and out.strip().isdigit():
        return int(out.strip())
    local_port = _get_free_port()
    rc, _, err = _run_cmd(["adb", "-s", serial, "forward", f"tcp:{local_port}", f"tcp:{BRIDGE_PORT}"], timeout=8.0)
    if rc != 0:
        raise RuntimeError(f"adb forward failed for {serial}: {err.strip()}")
    return local_port


def _with_adb_bridge(serial: str, fn):
    local_port = _alloc_adb_forward(serial)
    try:
        return fn("127.0.0.1", local_port)
    finally:
        _run_cmd(["adb", "-s", serial, "forward", "--remove", f"tcp:{local_port}"], timeout=4.0)


def _derive_alias(model: str, serial: str, cfg: dict[str, Any], extra_hint: str = "") -> str:
    for alias, target in cfg.get("aliases", {}).items():
        if target == serial:
            return alias
    low = f"{model} {extra_hint}".lower()
    if "oneplus" in low:
        return "oneplus"
    if "lenovo" in low or "pad" in low or "tab" in low:
        return "lenovo"
    if "pixel" in low:
        return "pixel"
    if "samsung" in low or "sm-" in low:
        return "samsung"
    if "xiaomi" in low or "redmi" in low or "poco" in low:
        return "xiaomi"
    slug = re.sub(r"[^a-z0-9]+", "-", model.lower()).strip("-")
    return slug or serial


def scan_lan_devices(scan_adb_ports: bool = False) -> list[str]:
    """Sweeps local /24 subnets for Wireless ADB ports (default 5000, cached & 5555-5560) and reconnects."""
    subnets = _local_ipv4_subnets()
    cfg = load_config()
    cached_ports: list[int] = []
    cache_file = Path.home() / ".config" / "brocu" / "adb-ports"
    if cache_file.is_file():
        for line in cache_file.read_text(encoding="utf-8", errors="ignore").splitlines():
            s = line.strip()
            if s.isdigit() and 1025 <= int(s) <= 65535 and int(s) != 5037:
                cached_ports.append(int(s))
    quick_ports = list(dict.fromkeys(cached_ports + [5000, 5555, 5556, 5557, 5558, 5559, 5560]))

    candidates = [f"{sub}.{host}" for sub in subnets for host in range(1, 255)]
    found_ips: list[str] = []
    connected_ips: set[str] = set()

    if candidates:
        targets = [(ip, p) for ip in candidates for p in quick_ports]

        def check_target(t: tuple[str, int]) -> tuple[str, int] | None:
            ip, p = t
            if _probe_tcp(ip, p, timeout=0.18):
                return (ip, p)
            return None

        open_targets: list[tuple[str, int]] = []
        with concurrent.futures.ThreadPoolExecutor(max_workers=96) as ex:
            for res in ex.map(check_target, targets):
                if res is not None:
                    open_targets.append(res)

        for ip, port in open_targets:
            if ip in connected_ips:
                continue
            rc, out, _ = _run_cmd(["adb", "connect", f"{ip}:{port}"], timeout=3.0)
            if rc == 0 and ("connected" in out.lower() or "already connected" in out.lower()):
                connected_ips.add(ip)
                found_ips.append(ip)

    if scan_adb_ports:
        # Also sweep custom 5000..6000 ports on previously known IPs that didn't match quick_ports
        extra_ips = [ip for ip in cfg.get("known_ips", []) if ip not in connected_ips]
        for ip in extra_ips:
            stop_ev = threading.Event()

            def _check_p(p: int) -> int | None:
                if stop_ev.is_set() or p == 5037 or p in quick_ports:
                    return None
                if _probe_tcp(ip, p, timeout=0.12):
                    rc, out, _ = _run_cmd(["adb", "connect", f"{ip}:{p}"], timeout=2.5)
                    if rc == 0 and ("connected" in out.lower() or "already connected" in out.lower()):
                        stop_ev.set()
                        return p
                return None

            pr_env = os.environ.get("BROCODE_ADB_PORT_RANGE", "5000-6000")
            m_pr = re.match(r"^\s*(\d+)(?:\s*-\s*(\d+))?\s*$", pr_env)
            p_start = max(1025, min(65535, int(m_pr.group(1)))) if m_pr else 5000
            p_end = max(p_start, min(65535, int(m_pr.group(2) or m_pr.group(1)))) if m_pr else 6000
            with concurrent.futures.ThreadPoolExecutor(max_workers=64) as pex:
                for found_p in pex.map(_check_p, range(p_start, p_end + 1)):
                    if found_p is not None:
                        connected_ips.add(ip)
                        found_ips.append(ip)
                        break

    if found_ips:
        known = list(dict.fromkeys(found_ips + cfg.get("known_ips", [])))[:16]
        cfg["known_ips"] = known
        save_config(cfg)
    return found_ips


def discover_devices(scan_lan: bool = False) -> list[dict[str, Any]]:
    """Discovers all reachable BroCode Linux Android devices over ADB and/or LAN HTTP."""
    cfg = load_config()
    if scan_lan:
        scan_lan_devices(scan_adb_ports=True)

    discovered: list[dict[str, Any]] = []
    seen_ips: set[str] = set()
    used_aliases: set[str] = set()

    def unique_alias(base: str) -> str:
        if base not in used_aliases:
            used_aliases.add(base)
            return base
        idx = 2
        while f"{base}-{idx}" in used_aliases:
            idx += 1
        name = f"{base}-{idx}"
        used_aliases.add(name)
        return name

    # 1. Online ADB devices (USB + Wireless ADB), probed in parallel so one slow/sleeping device never stalls others
    known_ips_set = set(cfg.get("known_ips", []))
    adb_devs = _list_adb_serials()

    def _probe_adb_device(dev: dict[str, str]) -> dict[str, Any] | None:
        serial = dev["serial"]
        health: dict[str, Any] | None = None
        bridge_ok = False
        try:
            def _fetch_health(host: str, port: int) -> dict[str, Any] | None:
                st, raw = _http_request(host, port, "GET", "/health", timeout=2.5)
                if st == 200:
                    return json.loads(raw.decode("utf-8", errors="replace"))
                return None

            health = _with_adb_bridge(serial, _fetch_health)
            bridge_ok = bool(health and health.get("ok"))
        except Exception:
            health = None

        lan_ip = (health or {}).get("lanIp")
        if not lan_ip and ":" in serial:
            lan_ip = serial.split(":", 1)[0]

        if not bridge_ok:
            # Check if BroCode Linux is installed even if service is currently asleep/frozen
            rc, pm_out, _ = _run_cmd(
                ["adb", "-s", serial, "shell", "cmd package path dev.brocode.terminal 2>/dev/null || pm path dev.brocode.terminal"],
                timeout=9.0,
            )
            if rc == 124 and lan_ip and lan_ip in known_ips_set:
                # Device is a known BroCode host whose Wi-Fi ADB is temporarily slow/sleeping — don't silently drop it
                pass
            elif rc != 0 or "package:" not in pm_out:
                return None

        model = (health or {}).get("deviceModel") or dev.get("model") or serial
        extra_hint = f"{dev.get('product', '')} {dev.get('device', '')}"
        if not health and "oneplus" not in f"{model} {extra_hint}".lower():
            rc_m, mfg_out, _ = _run_cmd(["adb", "-s", serial, "shell", "getprop", "ro.product.manufacturer"], timeout=3.0)
            if rc_m == 0 and mfg_out.strip():
                extra_hint = f"{mfg_out.strip()} {extra_hint}"
                if mfg_out.strip().lower() not in model.lower():
                    model = f"{mfg_out.strip()} {model}"

        return {
            "serial": serial,
            "lanIp": lan_ip,
            "bridgeOnline": bridge_ok,
            "deviceModel": model,
            "extraHint": extra_hint,
            "health": health or {},
        }

    probed_results: list[dict[str, Any]] = []
    if adb_devs:
        with concurrent.futures.ThreadPoolExecutor(max_workers=min(8, len(adb_devs))) as ex:
            for item in ex.map(_probe_adb_device, adb_devs):
                if item is not None:
                    probed_results.append(item)

    for item in probed_results:
        serial = item["serial"]
        lan_ip = item["lanIp"]
        model = item["deviceModel"]
        health = item["health"]
        if lan_ip:
            seen_ips.add(lan_ip)

        alias = unique_alias(_derive_alias(model, serial, cfg, extra_hint=item["extraHint"]))
        discovered.append(
            {
                "alias": alias,
                "serial": serial,
                "transport": "adb",
                "lanIp": lan_ip,
                "bridgeOnline": item["bridgeOnline"],
                "deviceModel": model,
                "androidRelease": health.get("androidRelease"),
                "cpus": health.get("cpus"),
                "totalMemMb": health.get("totalMemMb"),
                "availMemMb": health.get("availMemMb"),
                "freeDiskGb": health.get("freeDiskGb"),
                "agyInstalled": health.get("agyInstalled"),
                "storageLinked": health.get("storageLinked"),
                "isDefault": cfg.get("default_device") in (alias, serial),
            }
        )

    # 2. Known/scanned LAN IPs reachable via HTTP bridge even when ADB is offline
    # Only probe IPs on currently active local subnets (plus loopback), and probe them in parallel
    # so stale IPs from previous Wi-Fi networks/hotspots never add seconds of sequential timeouts.
    active_subnets = set(_local_ipv4_subnets())
    lan_candidates = [
        ip
        for ip in cfg.get("known_ips", [])
        if ip not in seen_ips
        and (
            not active_subnets
            or ip.startswith("127.")
            or ".".join(str(ip).split(".")[:3]) in active_subnets
        )
    ]
    if lan_candidates:
        def _probe_lan(ip: str) -> tuple[str, dict[str, Any]] | None:
            if not _probe_tcp(ip, BRIDGE_PORT, timeout=0.2):
                return None
            h = _probe_http_bridge(ip, BRIDGE_PORT, timeout=0.8)
            return (ip, h) if h else None

        with concurrent.futures.ThreadPoolExecutor(max_workers=min(16, len(lan_candidates))) as ex:
            for res in ex.map(_probe_lan, lan_candidates):
                if res is None:
                    continue
                ip, health = res
                if ip in seen_ips:
                    continue
                seen_ips.add(ip)
                model = health.get("deviceModel") or ip
                alias = unique_alias(_derive_alias(model, ip, cfg))
                discovered.append(
                    {
                        "alias": alias,
                        "serial": ip,
                        "transport": "http",
                        "lanIp": ip,
                        "bridgeOnline": True,
                        "deviceModel": model,
                        "androidRelease": health.get("androidRelease"),
                        "cpus": health.get("cpus"),
                        "totalMemMb": health.get("totalMemMb"),
                        "availMemMb": health.get("availMemMb"),
                        "freeDiskGb": health.get("freeDiskGb"),
                        "agyInstalled": health.get("agyInstalled"),
                        "storageLinked": health.get("storageLinked"),
                        "isDefault": cfg.get("default_device") in (alias, ip),
                    }
                )

    # Remember discovered LAN IPs for future offline-ADB resilience
    new_ips = [d["lanIp"] for d in discovered if d.get("lanIp") and not str(d["lanIp"]).startswith("127.")]
    if new_ips:
        merged = list(dict.fromkeys(new_ips + cfg.get("known_ips", [])))[:16]
        if merged != cfg.get("known_ips", []):
            cfg["known_ips"] = merged
            save_config(cfg)

    return discovered


def resolve_device(selector: str | None = None, scan_if_missing: bool = True) -> dict[str, Any]:
    """Resolves a target device by alias, serial, model substring, default config, or fastest available."""
    devices = discover_devices(scan_lan=False)
    if not devices and scan_if_missing:
        devices = discover_devices(scan_lan=True)
    if not devices:
        raise RuntimeError(
            "No BroCode Linux Android devices found. Ensure BroCode Linux is open on your phone/tablet "
            "and connected over USB, Wireless ADB, or the same Wi-Fi network."
        )

    cfg = load_config()
    want = (selector or "").strip() or (cfg.get("default_device") or "").strip()

    if want:
        low = want.lower()
        for d in devices:
            if d["alias"].lower() == low or d["serial"].lower() == low or (d.get("lanIp") or "").lower() == low:
                return d
        for d in devices:
            if low in d["deviceModel"].lower() or low in d["alias"].lower() or low in d["serial"].lower():
                return d
        avail = ", ".join(f"{d['alias']} ({d['deviceModel']})" for d in devices)
        raise RuntimeError(f"Device '{want}' not found. Online BroCode devices: {avail}")

    # No selector and no default: prefer online bridge with most RAM/CPUs
    online = [d for d in devices if d.get("bridgeOnline")]
    pool = online or devices
    pool.sort(key=lambda d: (d.get("totalMemMb") or 0, d.get("cpus") or 0), reverse=True)
    return pool[0]


def _match_device_from_list(devices: list[dict[str, Any]], selector: str) -> dict[str, Any]:
    low = selector.strip().lower()
    for d in devices:
        if d["alias"].lower() == low or d["serial"].lower() == low or (d.get("lanIp") or "").lower() == low:
            return d
    for d in devices:
        if low in d["deviceModel"].lower() or low in d["alias"].lower() or low in d["serial"].lower():
            return d
    avail = ", ".join(f"{d['alias']} ({d['deviceModel']})" for d in devices)
    raise RuntimeError(f"Device '{selector}' not found. Online BroCode devices: {avail}")


def resolve_devices(
    devices: list[str] | str | None = None,
    all_devices: bool = False,
    scan_if_missing: bool = True,
) -> list[dict[str, Any]]:
    """
    Resolves one or more target BroCode Linux devices in a single discovery pass.
    Supports all_devices=True, selector='all', comma-separated aliases ('oneplus,lenovo'),
    a list of selectors, or None (single default/fastest device).
    """
    selectors: list[str] = []
    want_all = bool(all_devices)
    if isinstance(devices, str):
        raw_parts = [p.strip() for p in devices.split(",") if p.strip()]
        if len(raw_parts) == 1 and raw_parts[0].lower() == "all":
            want_all = True
        else:
            selectors = raw_parts
    elif isinstance(devices, list):
        for item in devices:
            for p in str(item).split(","):
                p = p.strip()
                if not p:
                    continue
                if p.lower() == "all":
                    want_all = True
                else:
                    selectors.append(p)

    if not want_all and not selectors:
        return [resolve_device(None, scan_if_missing=scan_if_missing)]
    if not want_all and len(selectors) == 1:
        return [resolve_device(selectors[0], scan_if_missing=scan_if_missing)]

    found = discover_devices(scan_lan=False)
    if not found and scan_if_missing:
        found = discover_devices(scan_lan=True)
    if not found:
        raise RuntimeError(
            "No BroCode Linux Android devices found. Ensure BroCode Linux is open on your phone/tablet "
            "and connected over USB, Wireless ADB, or the same Wi-Fi network."
        )

    if want_all:
        # Sort online devices first, then by RAM/CPU descending for deterministic ordering
        ordered = sorted(
            found,
            key=lambda d: (bool(d.get("bridgeOnline")), d.get("totalMemMb") or 0, d.get("cpus") or 0),
            reverse=True,
        )
        return ordered

    selected: list[dict[str, Any]] = []
    seen_serials: set[str] = set()
    for sel in selectors:
        dev = _match_device_from_list(found, sel)
        if dev["serial"] not in seen_serials:
            seen_serials.add(dev["serial"])
            selected.append(dev)
    return selected


_WAKE_LOCKS_GUARD = threading.Lock()
_WAKE_LOCKS: dict[str, threading.Lock] = {}


def _get_wake_lock(serial: str) -> threading.Lock:
    with _WAKE_LOCKS_GUARD:
        lock = _WAKE_LOCKS.get(serial)
        if lock is None:
            lock = threading.Lock()
            _WAKE_LOCKS[serial] = lock
        return lock


def ensure_bridge_running(dev: dict[str, Any]) -> None:
    """Starts or unfreezes BroCode Linux foreground service via ADB if installed but asleep (deduplicated per device)."""
    if dev.get("bridgeOnline") or dev.get("transport") != "adb":
        return
    serial = dev["serial"]

    def _ping(host: str, port: int) -> bool:
        st, _ = _http_request(host, port, "GET", "/health", timeout=2.0)
        return st == 200

    with _get_wake_lock(serial):
        # 1. Re-check if already awake (avoids duplicate wakes from concurrent calls or transient probe timeouts)
        try:
            if _with_adb_bridge(serial, _ping):
                dev["bridgeOnline"] = True
                return
        except Exception:
            pass

        # 2. Try waking/unfreezing the foreground service silently (works even with screen locked)
        rc, out, err = _run_cmd(
            ["adb", "-s", serial, "shell", "am", "start-foreground-service", "-n", "dev.brocode.terminal/.BroCodeLinuxService"],
            timeout=8.0,
        )
        svc_rejected = (rc != 0) or ("error" in f"{out} {err}".lower()) or ("not allowed" in f"{out} {err}".lower())
        if not svc_rejected:
            for _ in range(12):  # Up to 6s so normal unfreeze/startup finishes without triggering a second launch
                time.sleep(0.5)
                try:
                    if _with_adb_bridge(serial, _ping):
                        dev["bridgeOnline"] = True
                        return
                except Exception:
                    pass

        # 3. Fallback: launch singleTask MainActivity only if foreground-service start was rejected or didn't respond
        _run_cmd(["adb", "-s", serial, "shell", "am", "start", "-n", "dev.brocode.terminal/.MainActivity"], timeout=8.0)
        for _ in range(15):
            time.sleep(0.6)
            try:
                if _with_adb_bridge(serial, _ping):
                    dev["bridgeOnline"] = True
                    return
            except Exception:
                pass
        raise RuntimeError(f"BroCode Linux service did not become ready on {dev['alias']} ({serial}).")


def call_bridge(
    dev: dict[str, Any],
    method: str,
    path: str,
    body: bytes | None = None,
    content_type: str = "text/plain; charset=utf-8",
    timeout: float = 120.0,
) -> tuple[int, bytes]:
    ensure_bridge_running(dev)
    if dev["transport"] == "adb":
        return _with_adb_bridge(
            dev["serial"],
            lambda h, p: _http_request(h, p, method, path, body=body, content_type=content_type, timeout=timeout),
        )
    return _http_request(dev["lanIp"], BRIDGE_PORT, method, path, body=body, content_type=content_type, timeout=timeout)


def exec_on_device(
    cmd: str,
    device: str | None = None,
    cwd: str | None = None,
    boost: bool = False,
    timeout_sec: int = 180,
    keep_background: bool = False,
    _resolved_dev: dict[str, Any] | None = None,
) -> dict[str, Any]:
    if not cmd or not cmd.strip():
        raise ValueError("Command must not be empty.")
    dev = _resolved_dev if _resolved_dev is not None else resolve_device(device)
    clamped_timeout = max(5, min(3600, int(timeout_sec)))
    full_cmd = cmd
    if cwd:
        full_cmd = f"mkdir -p {shlex.quote(cwd)} && cd {shlex.quote(cwd)} && {{ {full_cmd}\n}}"
    if boost:
        full_cmd = f"bro-boost bash -lc {shlex.quote(full_cmd)}"

    payload = json.dumps(
        {
            "cmd": full_cmd,
            "timeoutSec": clamped_timeout,
            "keepBackground": bool(keep_background),
            "user": "bro",
        }
    ).encode("utf-8")

    st, raw = call_bridge(
        dev,
        "POST",
        "/exec",
        body=payload,
        content_type="application/json; charset=utf-8",
        timeout=float(clamped_timeout) + 20.0,
    )
    text = raw.decode("utf-8", errors="replace")
    try:
        res = json.loads(text)
    except Exception:
        res = {"ok": st == 200, "exitCode": 0 if st == 200 else 1, "stdout": text, "stderr": ""}
    if st != 200 and "exitCode" not in res:
        res["exitCode"] = 1
    res["device"] = dev["alias"]
    res["deviceModel"] = dev["deviceModel"]
    return res


def exec_on_devices(
    cmd: str,
    devices: list[str] | str | None = None,
    all_devices: bool = True,
    cwd: str | None = None,
    boost: bool = False,
    timeout_sec: int = 180,
    keep_background: bool = False,
    _resolved_devs: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Executes a command in parallel across multiple (or all) BroCode Linux devices."""
    if not cmd or not cmd.strip():
        raise ValueError("Command must not be empty.")
    devs = (
        _resolved_devs
        if _resolved_devs is not None
        else resolve_devices(devices=devices, all_devices=all_devices)
    )

    def _run_one(dev: dict[str, Any]) -> dict[str, Any]:
        t0 = time.monotonic()
        try:
            res = exec_on_device(
                cmd=cmd,
                cwd=cwd,
                boost=boost,
                timeout_sec=timeout_sec,
                keep_background=keep_background,
                _resolved_dev=dev,
            )
            elapsed_ms = int((time.monotonic() - t0) * 1000)
            exit_code = int(res.get("exitCode", 0 if res.get("ok", False) else 1))
            return {
                "device": dev["alias"],
                "deviceModel": dev["deviceModel"],
                "serial": dev["serial"],
                "ok": bool(res.get("ok", exit_code == 0)) and exit_code == 0,
                "exitCode": exit_code,
                "stdout": res.get("stdout", ""),
                "stderr": res.get("stderr", ""),
                "elapsedMs": elapsed_ms,
                **({"error": res["error"]} if res.get("error") else {}),
            }
        except Exception as e:
            return {
                "device": dev["alias"],
                "deviceModel": dev["deviceModel"],
                "serial": dev["serial"],
                "ok": False,
                "exitCode": 1,
                "stdout": "",
                "stderr": "",
                "elapsedMs": int((time.monotonic() - t0) * 1000),
                "error": str(e),
            }

    max_workers = max(1, min(16, len(devs)))
    with concurrent.futures.ThreadPoolExecutor(max_workers=max_workers) as pool:
        results = list(pool.map(_run_one, devs))

    succeeded = sum(1 for r in results if r["ok"])
    failed = len(results) - succeeded
    return {
        "ok": failed == 0,
        "total": len(results),
        "succeeded": succeeded,
        "failed": failed,
        "results": results,
    }


def _pack_push_archive(
    local_path: str,
    excludes: set[str] | None = None,
) -> tuple[bytes, int, bool, str]:
    orig_src = Path(local_path).expanduser()
    src = orig_src.resolve()
    if not src.exists():
        raise FileNotFoundError(f"Local path does not exist: {src}")

    # Explicit push does not drop build/dist unless caller explicitly passes excludes (sync_and_build passes DEFAULT_SYNC_EXCLUDES)
    excl = set() if excludes is None else excludes

    buf = io.BytesIO()
    file_count = 0
    is_file = src.is_file()
    push_name = orig_src.name if orig_src.name else src.name
    with tarfile.open(fileobj=buf, mode="w:gz", compresslevel=4) as tar:
        if is_file:
            tar.add(src, arcname=push_name)
            file_count = 1
        else:
            for root, dirs, files in os.walk(src):
                dirs[:] = [d for d in dirs if d not in excl]
                rel_root = Path(root).relative_to(src)
                if not files and not dirs and str(rel_root) != ".":
                    tar.add(root, arcname=rel_root.as_posix(), recursive=False)
                for f in files:
                    if f in excl:
                        continue
                    fp = Path(root) / f
                    if fp.is_symlink() or not fp.is_file():
                        continue
                    arc = (rel_root / f).as_posix() if str(rel_root) != "." else f
                    tar.add(fp, arcname=arc)
                    file_count += 1

    return buf.getvalue(), file_count, is_file, push_name


def _upload_tar_to_device(
    dev: dict[str, Any],
    tar_bytes: bytes,
    file_count: int,
    is_file: bool,
    push_name: str,
    remote_path: str,
) -> dict[str, Any]:
    remote_tmp = f"/tmp/bro_push_{int(time.time() * 1000)}_{os.getpid()}_{threading.get_ident()}.tar.gz"

    # Stream in 56 KB raw chunks (~75 KB base64) reusing resolved device (no repeated discovery storm)
    chunk_size = 56 * 1024
    init_res = exec_on_device(f": > {shlex.quote(remote_tmp)}", timeout_sec=20, _resolved_dev=dev)
    if init_res.get("exitCode", 1) != 0:
        raise RuntimeError(f"Failed to prepare remote temp file: {init_res}")

    try:
        for offset in range(0, len(tar_bytes), chunk_size):
            b64 = base64.b64encode(tar_bytes[offset : offset + chunk_size]).decode("ascii")
            res = exec_on_device(
                f"printf '%s' {shlex.quote(b64)} | base64 -d >> {shlex.quote(remote_tmp)}",
                timeout_sec=30,
                _resolved_dev=dev,
            )
            if res.get("exitCode", 1) != 0:
                raise RuntimeError(f"Chunk upload failed at offset {offset}: {res.get('stderr') or res}")

        if is_file:
            extract_cmd = (
                f"if [ -d {shlex.quote(remote_path)} ] || [ {shlex.quote(remote_path)} != {shlex.quote(remote_path.rstrip('/'))} ]; then "
                f"mkdir -p {shlex.quote(remote_path)} && tar -xzf {shlex.quote(remote_tmp)} -C {shlex.quote(remote_path)}; "
                f"else "
                f"mkdir -p \"$(dirname {shlex.quote(remote_path)})\" && "
                f"TD=$(mktemp -d) && (tar -xzf {shlex.quote(remote_tmp)} -C \"$TD\" && "
                f"mv \"$TD\"/{shlex.quote(push_name)} {shlex.quote(remote_path)}); RC=$?; rm -rf \"$TD\"; exit $RC; "
                f"fi"
            )
        else:
            extract_cmd = (
                f"mkdir -p {shlex.quote(remote_path)} && "
                f"tar -xzf {shlex.quote(remote_tmp)} -C {shlex.quote(remote_path)}"
            )

        ext_res = exec_on_device(extract_cmd, timeout_sec=120, _resolved_dev=dev)
        if ext_res.get("exitCode", 1) != 0:
            raise RuntimeError(f"Remote extraction failed: {ext_res.get('stderr') or ext_res}")
    finally:
        try:
            exec_on_device(f"rm -f {shlex.quote(remote_tmp)}", timeout_sec=15, _resolved_dev=dev)
        except Exception:
            pass

    return {
        "ok": True,
        "device": dev["alias"],
        "deviceModel": dev["deviceModel"],
        "serial": dev["serial"],
        "filesTransferred": file_count,
        "compressedBytes": len(tar_bytes),
        "remotePath": remote_path,
    }


def push_to_device(
    local_path: str,
    remote_path: str,
    device: str | None = None,
    excludes: set[str] | None = None,
    _resolved_dev: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Pushes a local file or directory into Ubuntu on the device (via chunked base64 tar over HTTP bridge)."""
    tar_bytes, file_count, is_file, push_name = _pack_push_archive(local_path, excludes=excludes)
    dev = _resolved_dev if _resolved_dev is not None else resolve_device(device)
    return _upload_tar_to_device(dev, tar_bytes, file_count, is_file, push_name, remote_path)


def push_to_devices(
    local_path: str,
    remote_path: str,
    devices: list[str] | str | None = None,
    all_devices: bool = True,
    excludes: set[str] | None = None,
    _resolved_devs: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Packs local_path once and pushes it in parallel to multiple (or all) BroCode Linux devices."""
    tar_bytes, file_count, is_file, push_name = _pack_push_archive(local_path, excludes=excludes)
    devs = (
        _resolved_devs
        if _resolved_devs is not None
        else resolve_devices(devices=devices, all_devices=all_devices)
    )

    def _push_one(dev: dict[str, Any]) -> dict[str, Any]:
        t0 = time.monotonic()
        try:
            res = _upload_tar_to_device(dev, tar_bytes, file_count, is_file, push_name, remote_path)
            res["elapsedMs"] = int((time.monotonic() - t0) * 1000)
            return res
        except Exception as e:
            return {
                "ok": False,
                "device": dev["alias"],
                "deviceModel": dev["deviceModel"],
                "serial": dev["serial"],
                "filesTransferred": 0,
                "compressedBytes": 0,
                "remotePath": remote_path,
                "elapsedMs": int((time.monotonic() - t0) * 1000),
                "error": str(e),
            }

    max_workers = max(1, min(16, len(devs)))
    with concurrent.futures.ThreadPoolExecutor(max_workers=max_workers) as pool:
        results = list(pool.map(_push_one, devs))

    succeeded = sum(1 for r in results if r["ok"])
    failed = len(results) - succeeded
    return {
        "ok": failed == 0,
        "total": len(results),
        "succeeded": succeeded,
        "failed": failed,
        "filesTransferred": file_count,
        "compressedBytes": len(tar_bytes),
        "remotePath": remote_path,
        "results": results,
    }


def _validate_port(port: int, label: str = "port") -> int:
    try:
        p = int(port)
    except (TypeError, ValueError) as e:
        raise ValueError(f"Invalid {label}: {port!r}") from e
    if p < 1 or p > 65535:
        raise ValueError(f"{label} must be between 1 and 65535 (got {p}).")
    return p


def reverse_port_on_device(
    remote_port: int | None = None,
    local_port: int | None = None,
    device: str | None = None,
    remove: bool = False,
    remove_all: bool = False,
    list_only: bool = False,
    _resolved_dev: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """
    Manages `adb reverse` port tunnels on a BroCode Linux Android device so Android workers
    can connect to a PC service via `127.0.0.1:<remote_port>` over USB or Wireless ADB.
    """
    dev = _resolved_dev if _resolved_dev is not None else resolve_device(device)
    if dev.get("transport") != "adb":
        raise RuntimeError(
            f"Device '{dev['alias']}' is connected via '{dev.get('transport')}' (not ADB). "
            "adb reverse requires USB or Wireless ADB transport; over Wi-Fi without ADB, "
            "connect workers to your PC's LAN IP or use an SSH -R tunnel."
        )
    serial = dev["serial"]

    if list_only:
        rc, out, err = _run_cmd(["adb", "-s", serial, "reverse", "--list"], timeout=8.0)
        if rc != 0:
            raise RuntimeError(f"adb reverse --list failed on {dev['alias']} ({serial}): {err.strip()}")
        forwards: list[dict[str, str]] = []
        for line in out.splitlines():
            s = line.strip()
            if not s:
                continue
            parts = s.split()
            if len(parts) >= 3:
                forwards.append({"remote": parts[1], "local": parts[2]})
            else:
                forwards.append({"raw": s})
        return {
            "ok": True,
            "action": "list",
            "device": dev["alias"],
            "deviceModel": dev["deviceModel"],
            "serial": serial,
            "forwards": forwards,
        }

    if remove_all:
        rc, _, err = _run_cmd(["adb", "-s", serial, "reverse", "--remove-all"], timeout=8.0)
        if rc != 0:
            raise RuntimeError(f"adb reverse --remove-all failed on {dev['alias']} ({serial}): {err.strip()}")
        return {
            "ok": True,
            "action": "remove_all",
            "device": dev["alias"],
            "deviceModel": dev["deviceModel"],
            "serial": serial,
        }

    if remote_port is None:
        raise ValueError("remote_port is required unless list_only=True or remove_all=True.")
    rport = _validate_port(remote_port, "remote_port")

    if remove:
        rc, _, err = _run_cmd(["adb", "-s", serial, "reverse", "--remove", f"tcp:{rport}"], timeout=8.0)
        if rc != 0:
            raise RuntimeError(f"adb reverse --remove tcp:{rport} failed on {dev['alias']} ({serial}): {err.strip()}")
        return {
            "ok": True,
            "action": "remove",
            "device": dev["alias"],
            "deviceModel": dev["deviceModel"],
            "serial": serial,
            "remotePort": rport,
        }

    lport = _validate_port(rport if local_port is None else local_port, "local_port")
    rc, _, err = _run_cmd(["adb", "-s", serial, "reverse", f"tcp:{rport}", f"tcp:{lport}"], timeout=8.0)
    if rc != 0:
        raise RuntimeError(
            f"adb reverse tcp:{rport} tcp:{lport} failed on {dev['alias']} ({serial}): {err.strip()}"
        )
    return {
        "ok": True,
        "action": "forward",
        "device": dev["alias"],
        "deviceModel": dev["deviceModel"],
        "serial": serial,
        "remotePort": rport,
        "localPort": lport,
        "androidEndpoint": f"127.0.0.1:{rport}",
        "pcEndpoint": f"127.0.0.1:{lport}",
    }


def reverse_ports(
    remote_port: int | None = None,
    local_port: int | None = None,
    devices: list[str] | str | None = None,
    all_devices: bool = False,
    remove: bool = False,
    remove_all: bool = False,
    list_only: bool = False,
    _resolved_devs: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Sets up, lists, or removes `adb reverse` tunnels across one or more BroCode Linux devices in parallel."""
    # Validate port arguments upfront before spawning workers
    if not list_only and not remove_all:
        if remote_port is None:
            raise ValueError("remote_port is required unless list_only=True or remove_all=True.")
        _validate_port(remote_port, "remote_port")
        if not remove and local_port is not None:
            _validate_port(local_port, "local_port")

    devs = (
        _resolved_devs
        if _resolved_devs is not None
        else resolve_devices(devices=devices, all_devices=all_devices)
    )

    def _one(dev: dict[str, Any]) -> dict[str, Any]:
        try:
            return reverse_port_on_device(
                remote_port=remote_port,
                local_port=local_port,
                remove=remove,
                remove_all=remove_all,
                list_only=list_only,
                _resolved_dev=dev,
            )
        except Exception as e:
            return {
                "ok": False,
                "device": dev["alias"],
                "deviceModel": dev["deviceModel"],
                "serial": dev["serial"],
                "error": str(e),
            }

    max_workers = max(1, min(16, len(devs)))
    with concurrent.futures.ThreadPoolExecutor(max_workers=max_workers) as pool:
        results = list(pool.map(_one, devs))

    succeeded = sum(1 for r in results if r["ok"])
    failed = len(results) - succeeded
    return {
        "ok": failed == 0,
        "total": len(results),
        "succeeded": succeeded,
        "failed": failed,
        "results": results,
    }


def _safe_extract_tar(tar: tarfile.TarFile, dst: Path) -> None:
    if sys.version_info >= (3, 12):
        tar.extractall(path=dst, filter="data")
        return
    dst_resolved = dst.resolve()
    for member in tar.getmembers():
        if member.issym() or member.islnk() or member.isdev():
            continue
        target = (dst_resolved / member.name).resolve()
        if target != dst_resolved and dst_resolved not in target.parents:
            raise RuntimeError(f"Unsafe tar member path rejected: {member.name}")
        tar.extract(member, path=dst_resolved)


def pull_from_device(
    remote_path: str,
    local_path: str,
    device: str | None = None,
    _resolved_dev: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Pulls a file or directory from Ubuntu on the Android device back to the PC."""
    dev = _resolved_dev if _resolved_dev is not None else resolve_device(device)
    dst = Path(local_path).expanduser().resolve()

    # Pack remote path to tar.gz (-h dereferences symlinks) with unique marker to ignore login dotfile output
    prep_cmd = (
        f"RP={shlex.quote(remote_path)}; "
        f"if [ ! -e \"$RP\" ]; then echo 'NOT_FOUND' >&2; exit 2; fi; "
        f"TF=\"/tmp/bro_pull_$$.tar.gz\"; "
        f"if [ -d \"$RP\" ]; then "
        f"(tar -chzf \"$TF\" -C \"$RP\" . && echo \"BROCODE_PULL_META:DIR:$(wc -c < \"$TF\"):$TF\") || {{ rm -f \"$TF\"; exit 1; }}; "
        f"else "
        f"(tar -chzf \"$TF\" -C \"$(dirname \"$RP\")\" \"$(basename \"$RP\")\" && echo \"BROCODE_PULL_META:FILE:$(wc -c < \"$TF\"):$TF:$(basename \"$RP\")\") || {{ rm -f \"$TF\"; exit 1; }}; "
        f"fi"
    )
    prep = exec_on_device(prep_cmd, timeout_sec=60, _resolved_dev=dev)
    if prep.get("exitCode", 1) != 0:
        raise RuntimeError(f"Remote path error ({remote_path}): {prep.get('stderr') or prep.get('stdout')}")

    meta_line = ""
    for line in reversed((prep.get("stdout") or "").splitlines()):
        if line.startswith("BROCODE_PULL_META:"):
            meta_line = line[len("BROCODE_PULL_META:"):]
            break
    if not meta_line:
        raise RuntimeError(f"Unexpected pull metadata output: {prep.get('stdout')!r}")
    parts = meta_line.split(":", 3)
    kind = parts[0]
    total_size = int(parts[1])
    remote_tf = parts[2]
    remote_basename = parts[3] if len(parts) > 3 else ""

    raw_chunks = bytearray()
    chunk_bytes = 256 * 1024
    try:
        offset = 0
        while offset < total_size:
            read_cmd = (
                f"python3 -c \"import base64,sys; "
                f"f=open({remote_tf!r},'rb'); f.seek({offset}); d=f.read({chunk_bytes}); "
                f"sys.stdout.write('BROCODE_CHUNK:' + base64.b64encode(d).decode('ascii'))\""
            )
            chunk_res = exec_on_device(read_cmd, timeout_sec=60, _resolved_dev=dev)
            if chunk_res.get("exitCode", 1) != 0:
                raise RuntimeError(f"Pull chunk failed at {offset}: {chunk_res.get('stderr')}")
            stdout_str = chunk_res.get("stdout", "")
            marker_idx = stdout_str.rfind("BROCODE_CHUNK:")
            b64_payload = stdout_str[marker_idx + len("BROCODE_CHUNK:"):].strip() if marker_idx >= 0 else stdout_str.strip()
            decoded = base64.b64decode(b64_payload)
            if not decoded:
                break
            raw_chunks.extend(decoded)
            offset += len(decoded)
    finally:
        try:
            exec_on_device(f"rm -f {shlex.quote(remote_tf)}", timeout_sec=15, _resolved_dev=dev)
        except Exception:
            pass

    with tarfile.open(fileobj=io.BytesIO(bytes(raw_chunks)), mode="r:gz") as tar:
        if kind == "FILE":
            member = tar.getmember(remote_basename)
            extracted = tar.extractfile(member)
            if extracted is None:
                raise RuntimeError(f"Failed to extract {remote_basename}")
            target_file = dst / remote_basename if dst.is_dir() else dst
            target_file.parent.mkdir(parents=True, exist_ok=True)
            if target_file.exists():
                try:
                    os.chmod(target_file, target_file.stat().st_mode | 0o200)
                except OSError:
                    pass
            target_file.write_bytes(extracted.read())
            if member.mode & 0o111:
                try:
                    os.chmod(target_file, (member.mode & 0o777) | 0o200)
                except OSError:
                    pass
            saved_to = str(target_file)
        else:
            dst.mkdir(parents=True, exist_ok=True)
            _safe_extract_tar(tar, dst)
            saved_to = str(dst)

    return {
        "ok": True,
        "device": dev["alias"],
        "deviceModel": dev["deviceModel"],
        "remotePath": remote_path,
        "localPath": saved_to,
        "compressedBytes": len(raw_chunks),
    }


def sync_and_build(
    local_dir: str,
    build_cmd: str,
    device: str | None = None,
    remote_dir: str | None = None,
    pull_artifacts: list[str] | None = None,
    boost: bool = True,
    timeout_sec: int = 600,
    clean_remote: bool = False,
) -> dict[str, Any]:
    """
    Syncs a local PC project to an Android BroCode Linux device, runs a build command
    (optionally wrapped in `bro-boost`), and optionally pulls built artifacts back to the PC.
    """
    src = Path(local_dir).expanduser().resolve()
    if not src.is_dir():
        raise FileNotFoundError(f"Local project directory does not exist: {src}")

    if isinstance(pull_artifacts, str):
        pull_artifacts = [pull_artifacts]

    dev = resolve_device(device)
    proj_slug = re.sub(r"[^a-zA-Z0-9._-]+", "-", src.name).strip(".-") or "project"
    target_remote = (remote_dir or f"/home/bro/builds/{proj_slug}").rstrip("/") or "/"

    t0 = time.monotonic()
    if clean_remote:
        if target_remote in ("/", "/home", "/home/bro", "/root", "/sdcard", "/tmp") or "/../" in f"{target_remote}/":
            raise ValueError(f"Refusing to clean_remote protected path: {target_remote}")
        exec_on_device(f"rm -rf {shlex.quote(target_remote)}", timeout_sec=30, _resolved_dev=dev)

    sync_info = push_to_device(str(src), target_remote, excludes=DEFAULT_SYNC_EXCLUDES, _resolved_dev=dev)
    sync_ms = int((time.monotonic() - t0) * 1000)

    t1 = time.monotonic()
    build_res = exec_on_device(
        build_cmd,
        cwd=target_remote,
        boost=boost,
        timeout_sec=timeout_sec,
        _resolved_dev=dev,
    )
    build_ms = int((time.monotonic() - t1) * 1000)

    pulled: list[dict[str, Any]] = []
    if build_res.get("exitCode") == 0 and pull_artifacts:
        for rel in pull_artifacts:
            rel_norm = rel.replace("\\", "/").lstrip("/")
            lpath_obj = (src / rel_norm).resolve()
            if lpath_obj != src and src not in lpath_obj.parents:
                raise ValueError(f"pull_artifacts path escapes local project directory: {rel}")
            rpath = f"{target_remote}/{rel_norm}"
            pulled.append(pull_from_device(rpath, str(lpath_obj), _resolved_dev=dev))

    return {
        "ok": build_res.get("exitCode") == 0,
        "exitCode": build_res.get("exitCode", 1),
        "device": dev["alias"],
        "deviceModel": dev["deviceModel"],
        "remoteDir": target_remote,
        "filesSynced": sync_info["filesTransferred"],
        "syncMs": sync_ms,
        "buildMs": build_ms,
        "stdout": build_res.get("stdout", ""),
        "stderr": build_res.get("stderr", ""),
        "pulledArtifacts": pulled,
    }


def get_hardware_summary(device: str | None = None) -> dict[str, Any]:
    dev = resolve_device(device)
    st, raw = call_bridge(dev, "GET", "/api/hardware", timeout=15.0)
    if st != 200:
        raise RuntimeError(f"/api/hardware failed (HTTP {st}): {raw.decode('utf-8', errors='replace')}")
    data = json.loads(raw.decode("utf-8", errors="replace"))
    data["device"] = dev["alias"]
    return data


def open_in_android_tab(cmd: str, device: str | None = None) -> dict[str, Any]:
    if not cmd or not cmd.strip():
        raise ValueError("Command must not be empty.")
    dev = resolve_device(device)
    payload = json.dumps({"cmd": cmd}).encode("utf-8")
    st, raw = call_bridge(
        dev,
        "POST",
        "/terminal-open-tab",
        body=payload,
        content_type="application/json; charset=utf-8",
        timeout=20.0,
    )
    if st != 200:
        raise RuntimeError(f"/terminal-open-tab failed (HTTP {st}): {raw.decode('utf-8', errors='replace')}")
    return {"ok": True, "device": dev["alias"], "deviceModel": dev["deviceModel"], "command": cmd}


def list_tabs(device: str | None = None) -> dict[str, Any]:
    dev = resolve_device(device)
    st, raw = call_bridge(dev, "GET", "/tabs", timeout=10.0)
    if st != 200:
        raise RuntimeError(f"/tabs failed (HTTP {st}): {raw.decode('utf-8', errors='replace')}")
    data = json.loads(raw.decode("utf-8", errors="replace"))
    data["device"] = dev["alias"]
    data["deviceModel"] = dev["deviceModel"]
    return data


def get_health(device: str | None = None, launch_activity: bool = False) -> dict[str, Any]:
    dev = resolve_device(device)
    if launch_activity and dev.get("transport") == "adb":
        _run_cmd(["adb", "-s", dev["serial"], "shell", "am", "start", "-n", "dev.brocode.terminal/.MainActivity"], timeout=8.0)
    st, raw = call_bridge(dev, "GET", "/health", timeout=15.0)
    if st != 200:
        raise RuntimeError(f"/health failed (HTTP {st}): {raw.decode('utf-8', errors='replace')}")
    data = json.loads(raw.decode("utf-8", errors="replace"))
    data["device"] = dev["alias"]
    return data


def get_terminal_screen(device: str | None = None) -> dict[str, Any]:
    dev = resolve_device(device)
    st, raw = call_bridge(dev, "GET", "/terminal-screen", timeout=15.0)
    if st != 200:
        raise RuntimeError(f"/terminal-screen failed (HTTP {st}): {raw.decode('utf-8', errors='replace')}")
    data = json.loads(raw.decode("utf-8", errors="replace"))
    data["device"] = dev["alias"]
    return data


def send_terminal_input(text: str, device: str | None = None) -> dict[str, Any]:
    dev = resolve_device(device)
    payload = json.dumps({"text": text}).encode("utf-8")
    st, raw = call_bridge(
        dev,
        "POST",
        "/terminal-input",
        body=payload,
        content_type="application/json; charset=utf-8",
        timeout=15.0,
    )
    if st != 200:
        raise RuntimeError(f"/terminal-input failed (HTTP {st}): {raw.decode('utf-8', errors='replace')}")
    data = json.loads(raw.decode("utf-8", errors="replace"))
    data["device"] = dev["alias"]
    return data


def setup_ssh_on_device(device: str | None = None) -> dict[str, Any]:
    dev = resolve_device(device)
    ssh_dir = Path.home() / ".ssh"
    ssh_dir.mkdir(parents=True, exist_ok=True)
    key_path = ssh_dir / "id_ed25519"
    pub_path = ssh_dir / "id_ed25519.pub"
    if not pub_path.exists():
        rc, _, err = _run_cmd(["ssh-keygen", "-t", "ed25519", "-N", "", "-f", str(key_path)], timeout=30.0)
        if rc != 0 or not pub_path.exists():
            raise RuntimeError(f"Failed to generate SSH key via ssh-keygen: {err.strip()}")
    pubkey = pub_path.read_text(encoding="utf-8").strip()
    pubkey_b64 = base64.b64encode(pubkey.encode("utf-8")).decode("ascii")

    setup_script = (
        "if [ ! -x /usr/sbin/sshd ]; then "
        "sudo apt-get update && sudo apt-get install -y --no-install-recommends openssh-server; "
        "fi && "
        "mkdir -p ~/.ssh && chmod 700 ~/.ssh && "
        "[ -f ~/.ssh/brocu_host_ed25519_key ] || ssh-keygen -t ed25519 -N '' -f ~/.ssh/brocu_host_ed25519_key >/dev/null && "
        f"PK=$(printf '%s' {shlex.quote(pubkey_b64)} | base64 -d) && "
        "touch ~/.ssh/authorized_keys && "
        "grep -qxF \"$PK\" ~/.ssh/authorized_keys 2>/dev/null || printf '%s\\n' \"$PK\" >> ~/.ssh/authorized_keys && "
        "chmod 600 ~/.ssh/authorized_keys && "
        "cat > ~/.ssh/sshd_brocu_config <<'EOF'\n"
        "Port 8022\n"
        "ListenAddress 0.0.0.0\n"
        "HostKey /home/bro/.ssh/brocu_host_ed25519_key\n"
        "PidFile /home/bro/.ssh/sshd.pid\n"
        "AuthorizedKeysFile /home/bro/.ssh/authorized_keys\n"
        "PasswordAuthentication no\n"
        "PubkeyAuthentication yes\n"
        "UsePAM no\n"
        "StrictModes no\n"
        "SetEnv PATH=/home/bro/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n"
        "Subsystem sftp internal-sftp\n"
        "EOF\n"
        "if [ -x /usr/local/bin/bro-ssh-mirror ]; then echo 'ForceCommand /usr/local/bin/bro-ssh-mirror' >> ~/.ssh/sshd_brocu_config; fi && "
        "pkill -x sshd 2>/dev/null || true"
    )
    prep = exec_on_device(setup_script, timeout_sec=300, _resolved_dev=dev)
    if prep.get("exitCode", 1) != 0:
        raise RuntimeError(f"SSH setup failed on {dev['alias']}: {prep.get('stderr') or prep.get('stdout')}")

    started = exec_on_device(
        "/usr/sbin/sshd -D -f /home/bro/.ssh/sshd_brocu_config",
        timeout_sec=3600,
        keep_background=True,
        _resolved_dev=dev,
    )
    if not started.get("ok", False):
        raise RuntimeError(f"Failed to start sshd inside Ubuntu: {started}")

    adb_forwarded = False
    if dev.get("transport") == "adb":
        rc_fwd, _, _ = _run_cmd(["adb", "-s", dev["serial"], "forward", "tcp:8022", "tcp:8022"], timeout=8.0)
        adb_forwarded = rc_fwd == 0
    lan_ip = dev.get("lanIp") or (dev["serial"].split(":")[0] if ":" in str(dev.get("serial", "")) else None)
    return {
        "ok": True,
        "device": dev["alias"],
        "deviceModel": dev["deviceModel"],
        "adbForwarded": adb_forwarded,
        "lanIp": lan_ip,
        "adbCommand": "ssh -p 8022 bro@127.0.0.1" if adb_forwarded else None,
        "lanCommand": f"ssh -p 8022 bro@{lan_ip}" if lan_ip else None,
    }


# ---------------------------------------------------------------------------
# Persistent Interactive PTY Sessions (via BroCode Linux GET /shell)
# ---------------------------------------------------------------------------

_ANSI_ESCAPE_RE = re.compile(
    r"\x1b\[[0-?]*[ -/]*[@-~]"           # CSI sequences
    r"|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)"  # OSC sequences (window title, etc.)
    r"|\x1b[PX^_][^\x1b]*\x1b\\"         # DCS / SOS / PM / APC sequences
    r"|\x1b[()#][0-9A-Za-z]"             # Charset designators (e.g. \x1b(B)
    r"|\x1b[@-Z\\-_=>]"                  # 2-byte ESC & keypad sequences
    r"|[\x07\x08]"                       # BEL / BS
)


def strip_ansi(text: str) -> str:
    cleaned = _ANSI_ESCAPE_RE.sub("", text)
    cleaned = cleaned.replace("\r\n", "\n").replace("\r", "\n")
    return cleaned


class PersistentPtySession:
    """Full-duplex persistent Ubuntu 24.04 PTY session backed by BroCode Linux GET /shell."""

    MAX_BUFFER_BYTES = 512 * 1024

    def __init__(
        self,
        session_id: str,
        dev: dict[str, Any],
        cols: int = 120,
        rows: int = 36,
        mirror_tab: bool = False,
        attach_tab: str | None = None,
    ) -> None:
        self.session_id = session_id
        self.dev = dev
        self.cols = max(20, min(500, int(cols)))
        self.rows = max(5, min(200, int(rows)))
        self.mirror_tab = bool(mirror_tab)
        self.attach_tab = (attach_tab or "").strip() or None
        self.tab_id: int | None = None
        self.tab_label: str | None = None
        self.created_at = time.time()

        self._lock = threading.Lock()
        self._cond = threading.Condition(self._lock)
        self._buf = bytearray()
        self._total_received = 0
        self._read_offset = 0
        self._last_rx_monotonic = time.monotonic()
        self._closed = False
        self._eof = False

        self._adb_local_port: int | None = None
        self._sock: socket.socket | None = None
        self._reader_thread: threading.Thread | None = None

        self._connect()

    def _connect(self) -> None:
        ensure_bridge_running(self.dev)
        self._send_lock = threading.Lock()
        if self.dev["transport"] == "adb":
            local_port = _alloc_adb_forward(self.dev["serial"])
            self._adb_local_port = local_port
            host, port = "127.0.0.1", local_port
        else:
            host, port = self.dev["lanIp"], BRIDGE_PORT

        sock = socket.create_connection((host, port), timeout=65.0)
        try:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            if self.attach_tab:
                from urllib.parse import quote
                qs = f"cols={self.cols}&rows={self.rows}&attach={quote(self.attach_tab)}"
            else:
                tab_flag = 1 if self.mirror_tab else 0
                qs = f"cols={self.cols}&rows={self.rows}&tab={tab_flag}"
            req = (
                f"GET /shell?{qs} HTTP/1.1\r\n"
                f"Host: {host}\r\n"
                f"X-BroCode-Client: bridge\r\n"
                f"Connection: close\r\n"
                f"\r\n"
            ).encode("ascii")
            sock.sendall(req)

            # Read HTTP response header up to \r\n\r\n
            hdr_buf = bytearray()
            while b"\r\n\r\n" not in hdr_buf:
                chunk = sock.recv(4096)
                if not chunk:
                    raise RuntimeError("BroCode /shell closed before HTTP header completed.")
                hdr_buf.extend(chunk)
                if len(hdr_buf) > 16384:
                    raise RuntimeError("BroCode /shell response header too large.")

            sep = hdr_buf.index(b"\r\n\r\n")
            header_text = hdr_buf[:sep].decode("utf-8", errors="replace")
            header_lines = header_text.splitlines()
            first_line = header_lines[0] if header_lines else ""
            if "200" not in first_line:
                body = hdr_buf[sep + 4 :].decode("utf-8", errors="replace")
                raise RuntimeError(f"BroCode /shell rejected connection ({first_line}): {body}")
            for hl in header_lines[1:]:
                if ":" in hl:
                    k, v = hl.split(":", 1)
                    kl = k.strip().lower()
                    if kl == "x-brocode-tab-id":
                        try:
                            self.tab_id = int(v.strip())
                        except ValueError:
                            pass
                    elif kl == "x-brocode-tab-label":
                        self.tab_label = v.strip() or None

            initial_payload = bytes(hdr_buf[sep + 4 :])
            sock.settimeout(None)
            self._sock = sock
            if initial_payload:
                self._append_rx(initial_payload)

            t = threading.Thread(target=self._read_loop, name=f"BroPty-{self.session_id}", daemon=True)
            self._reader_thread = t
            t.start()
        except Exception:
            try:
                sock.close()
            except Exception:
                pass
            self._cleanup_forward()
            raise

    def _append_rx(self, data: bytes) -> None:
        with self._cond:
            self._buf.extend(data)
            self._total_received += len(data)
            if len(self._buf) > self.MAX_BUFFER_BYTES:
                overflow = len(self._buf) - self.MAX_BUFFER_BYTES
                del self._buf[:overflow]
            self._last_rx_monotonic = time.monotonic()
            self._cond.notify_all()

    def _read_loop(self) -> None:
        sock = self._sock
        if sock is None:
            return
        try:
            while not self._closed:
                data = sock.recv(4096)
                if not data:
                    break
                self._append_rx(data)
        except Exception:
            pass
        finally:
            with self._cond:
                self._eof = True
                self._cond.notify_all()
            try:
                sock.close()
            except Exception:
                pass
            self._cleanup_forward()

    @property
    def is_alive(self) -> bool:
        return (not self._closed) and (not self._eof)

    def _slice_from_cursor(self, cursor: int) -> bytes:
        buf_start = self._total_received - len(self._buf)
        rel = max(0, cursor - buf_start)
        return bytes(self._buf[rel:])

    def wait_for_output(self, from_cursor: int, wait_ms: int = 3500, idle_ms: int = 400) -> bytes:
        """Waits until output arrives and goes quiet for idle_ms, or until wait_ms elapses."""
        wait_sec = max(0.0, min(120.0, wait_ms / 1000.0))
        idle_sec = max(0.05, min(10.0, idle_ms / 1000.0))
        deadline = time.monotonic() + wait_sec

        with self._cond:
            if wait_sec <= 0:
                data = self._slice_from_cursor(from_cursor)
                self._read_offset = self._total_received
                return data

            while True:
                now = time.monotonic()
                if self._eof or self._closed or now >= deadline:
                    break
                has_new = self._total_received > from_cursor
                if has_new:
                    quiet_for = now - self._last_rx_monotonic
                    if quiet_for >= idle_sec:
                        break
                    step = min(idle_sec - quiet_for, deadline - now)
                else:
                    step = min(0.2, deadline - now)
                self._cond.wait(timeout=max(0.01, step))

            data = self._slice_from_cursor(from_cursor)
            self._read_offset = self._total_received
            return data

    def send_raw(self, data: bytes) -> None:
        with self._send_lock:
            sock = self._sock
            if not self.is_alive or sock is None:
                raise RuntimeError(f"Session '{self.session_id}' is closed.")
            sock.sendall(data)

    def send(
        self,
        text: str,
        add_newline: bool = True,
        wait_ms: int = 4000,
        idle_ms: int = 450,
        raw_ansi: bool = False,
    ) -> dict[str, Any]:
        with self._cond:
            cursor = self._total_received
        payload = text + ("\r" if add_newline else "")
        self.send_raw(payload.encode("utf-8"))
        raw = self.wait_for_output(cursor, wait_ms=wait_ms, idle_ms=idle_ms)
        decoded = raw.decode("utf-8", errors="replace")
        return {
            "ok": True,
            "sessionId": self.session_id,
            "device": self.dev["alias"],
            "alive": self.is_alive,
            "output": decoded if raw_ansi else strip_ansi(decoded),
            "bytesRead": len(raw),
        }

    def read(
        self,
        mode: str = "delta",
        tail_chars: int = 8000,
        wait_ms: int = 0,
        idle_ms: int = 300,
        raw_ansi: bool = False,
    ) -> dict[str, Any]:
        if mode == "tail":
            with self._cond:
                raw = bytes(self._buf)
                self._read_offset = self._total_received
            decoded = raw.decode("utf-8", errors="replace")
            out_text = decoded if raw_ansi else strip_ansi(decoded)
            limit = int(tail_chars) if tail_chars and int(tail_chars) > 0 else 8000
            if len(out_text) > limit:
                out_text = out_text[-limit:]
        else:
            with self._cond:
                cursor = self._read_offset
            raw = self.wait_for_output(cursor, wait_ms=wait_ms, idle_ms=idle_ms)
            decoded = raw.decode("utf-8", errors="replace")
            out_text = decoded if raw_ansi else strip_ansi(decoded)
        return {
            "ok": True,
            "sessionId": self.session_id,
            "device": self.dev["alias"],
            "alive": self.is_alive,
            "output": out_text,
            "bytesRead": len(raw),
        }

    def resize(self, rows: int, cols: int) -> None:
        self.rows = max(5, min(200, int(rows)))
        self.cols = max(20, min(500, int(cols)))
        if self.tab_id is None:
            return
        try:
            payload = json.dumps({"tabId": self.tab_id, "rows": self.rows, "cols": self.cols}).encode("utf-8")
            call_bridge(
                self.dev,
                "POST",
                "/api/tabs/resize",
                body=payload,
                content_type="application/json; charset=utf-8",
                timeout=3.0,
            )
        except Exception:
            pass

    def info(self) -> dict[str, Any]:
        with self._cond:
            idle_sec = round(time.monotonic() - self._last_rx_monotonic, 1)
            buffered = len(self._buf)
            unread = max(0, self._total_received - self._read_offset)
        return {
            "sessionId": self.session_id,
            "device": self.dev["alias"],
            "deviceModel": self.dev["deviceModel"],
            "mirrorTab": self.mirror_tab,
            "attachTab": self.attach_tab,
            "tabId": self.tab_id,
            "tabLabel": self.tab_label,
            "alive": self.is_alive,
            "bufferedBytes": buffered,
            "unreadBytes": unread,
            "idleSec": idle_sec,
        }

    def _cleanup_forward(self) -> None:
        lp = self._adb_local_port
        self._adb_local_port = None
        if lp is not None and self.dev.get("transport") == "adb":
            _run_cmd(["adb", "-s", self.dev["serial"], "forward", "--remove", f"tcp:{lp}"], timeout=4.0)

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        sock = self._sock
        self._sock = None
        if sock is not None:
            if not self.mirror_tab and not self.attach_tab:
                try:
                    sock.settimeout(1.0)
                    sock.sendall(b"\x03\x04")
                except Exception:
                    pass
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except Exception:
                pass
            try:
                sock.close()
            except Exception:
                pass
        with self._cond:
            self._eof = True
            self._cond.notify_all()
        self._cleanup_forward()


class SessionManager:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._sessions: dict[str, PersistentPtySession] = {}
        self._counter = 0

    def open_session(
        self,
        device: str | None = None,
        name: str | None = None,
        mirror_tab: bool = False,
        attach_tab: str | None = None,
        cols: int = 120,
        rows: int = 36,
        initial_cwd: str | None = None,
    ) -> dict[str, Any]:
        dev = resolve_device(device)
        with self._lock:
            self._counter += 1
            sid = (name or "").strip() or f"{dev['alias']}-{self._counter}"
            if sid in self._sessions and self._sessions[sid].is_alive:
                raise RuntimeError(f"Session '{sid}' is already open.")

        sess = PersistentPtySession(
            session_id=sid,
            dev=dev,
            cols=cols,
            rows=rows,
            mirror_tab=mirror_tab,
            attach_tab=attach_tab,
        )
        old_sess = None
        with self._lock:
            existing = self._sessions.get(sid)
            if existing is not None:
                if existing.is_alive:
                    sess.close()
                    raise RuntimeError(f"Session '{sid}' is already open.")
                old_sess = existing
            self._sessions[sid] = sess
        if old_sess is not None:
            try:
                old_sess.close()
            except Exception:
                pass

        try:
            # Wait briefly for initial login prompt
            initial_raw = sess.wait_for_output(0, wait_ms=3000, idle_ms=450)
            initial_out = strip_ansi(initial_raw.decode("utf-8", errors="replace"))
            if initial_cwd:
                cd_res = sess.send(f"mkdir -p {shlex.quote(initial_cwd)} && cd {shlex.quote(initial_cwd)}", wait_ms=2500, idle_ms=350)
                initial_out = (initial_out + cd_res["output"]).strip()
        except Exception:
            self.close_session(sid)
            raise

        return {
            "ok": True,
            "sessionId": sid,
            "device": dev["alias"],
            "deviceModel": dev["deviceModel"],
            "mirrorTab": mirror_tab,
            "attachTab": attach_tab,
            "tabId": sess.tab_id,
            "tabLabel": sess.tab_label,
            "alive": sess.is_alive,
            "output": initial_out,
        }

    def get(self, session_id: str) -> PersistentPtySession:
        with self._lock:
            sess = self._sessions.get(session_id)
        if sess is None:
            avail = ", ".join(self._sessions.keys()) or "none"
            raise RuntimeError(f"Session '{session_id}' not found. Active sessions: {avail}")
        return sess

    def list_sessions(self) -> list[dict[str, Any]]:
        with self._lock:
            items = list(self._sessions.values())
        return [s.info() for s in items]

    def close_session(self, session_id: str) -> dict[str, Any]:
        with self._lock:
            sess = self._sessions.pop(session_id, None)
        if sess is None:
            return {"ok": True, "sessionId": session_id, "alreadyClosed": True}
        sess.close()
        return {"ok": True, "sessionId": session_id, "closed": True}

    def close_all(self) -> None:
        with self._lock:
            items = list(self._sessions.values())
            self._sessions.clear()
        for s in items:
            try:
                s.close()
            except Exception:
                pass


SESSION_MANAGER = SessionManager()
atexit.register(SESSION_MANAGER.close_all)

