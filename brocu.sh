#!/usr/bin/env bash
set -euo pipefail

# BroCode Linux — PC <-> Android Terminal & Compute Bridge
# Smart multi-device ADB auto-detection:
#   - Use -s <serial> or BROCODE_ADB_SERIAL=<serial> to target a specific device
#   - Use -p <port>   or BROCODE_BRIDGE_PORT=<port>  to pick a custom local bridge port
#   - If multiple ADB devices are connected, automatically filters for dev.brocode.terminal
#     and shows an interactive picker when 2+ devices have BroCode Linux installed.

PKG_NAME="dev.brocode.terminal"
SERIAL="${BROCODE_ADB_SERIAL:-}"
PORT_RANGE="${BROCODE_ADB_PORT_RANGE:-5000-6000}"
NO_AUTO_SCAN="${BROCODE_NO_AUTO_SCAN:-0}"
PORT_EXPLICIT=0
if [ -n "${BROCODE_BRIDGE_PORT:-}" ]; then
  BRIDGE_PORT="$BROCODE_BRIDGE_PORT"
  PORT_EXPLICIT=1
else
  BRIDGE_PORT="14321"
fi

# Parse optional global flags before the subcommand: [-s <serial>] [-p <port>] [--ports <start-end>]
while [ "$#" -gt 0 ]; do
  case "$1" in
    -s|--serial)
      if [ "$#" -lt 2 ]; then
        echo "Error: $1 requires an ADB device serial." >&2
        exit 1
      fi
      SERIAL="$2"
      shift 2
      ;;
    -p|--port)
      if [ "$#" -lt 2 ]; then
        echo "Error: $1 requires a TCP port number." >&2
        exit 1
      fi
      BRIDGE_PORT="$2"
      PORT_EXPLICIT=1
      shift 2
      ;;
    --ports)
      if [ "$#" -lt 2 ]; then
        echo "Error: $1 requires a port range like 5000-6000." >&2
        exit 1
      fi
      PORT_RANGE="$2"
      shift 2
      ;;
    --)
      shift
      break
      ;;
    *)
      break
      ;;
  esac
done

BRIDGE_URL="http://127.0.0.1:${BRIDGE_PORT}"

list_online_serials() {
  adb devices | awk 'NR>1 && $2=="device" {print $1}'
}

has_brocode_linux() {
  local s="$1"
  adb -s "$s" shell pm path "$PKG_NAME" 2>/dev/null | grep -q '^package:'
}

device_label() {
  local s="$1"
  local mfg model
  mfg="$(adb -s "$s" shell getprop ro.product.manufacturer 2>/dev/null | tr -d '\r' || true)"
  model="$(adb -s "$s" shell getprop ro.product.model 2>/dev/null | tr -d '\r' || true)"
  if [ -n "$mfg" ] || [ -n "$model" ]; then
    printf '%s %s (%s)' "$mfg" "$model" "$s" | sed 's/^ //'
  else
    printf '%s' "$s"
  fi
}

scan_lan_adb() {
  local range="${1:-$PORT_RANGE}"
  local scan_all="${2:-0}"
  python3 - "$range" "$PKG_NAME" "$scan_all" <<'PYEOF'
import errno
import ipaddress
import os
import re
import selectors
import shutil
import socket
import subprocess
import sys
import time

port_range_arg = sys.argv[1]
pkg_name = sys.argv[2]
scan_all = sys.argv[3] == "1"

m = re.match(r"^\s*(\d+)(?:\s*-\s*(\d+))?\s*$", port_range_arg)
if not m:
    sys.stderr.write(f"Invalid --ports range '{port_range_arg}' (expected e.g. 5000-6000)\n")
    sys.exit(1)
p_start = max(1025, min(65535, int(m.group(1))))
p_end = max(p_start, min(65535, int(m.group(2) or m.group(1))))

cache_dir = os.path.expanduser("~/.config/brocu")
cache_file = os.path.join(cache_dir, "adb-ports")

def load_cached_ports():
    out = []
    try:
        with open(cache_file, "r", encoding="utf-8") as f:
            for line in f:
                s = line.strip()
                if s.isdigit():
                    p = int(s)
                    if 1025 <= p <= 65535 and p not in out:
                        out.append(p)
    except OSError:
        pass
    return out

def save_cached_port(port):
    try:
        os.makedirs(cache_dir, exist_ok=True)
        existing = [p for p in load_cached_ports() if p != port]
        ports = [port] + existing[:15]
        with open(cache_file, "w", encoding="utf-8") as f:
            for p in ports:
                f.write(f"{p}\n")
    except OSError:
        pass

def run_cmd(args, timeout=3.0):
    try:
        r = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=timeout)
        return r.returncode, r.stdout, r.stderr
    except Exception:
        return -1, "", ""

def get_adb_map():
    rc, out, _ = run_cmd(["adb", "devices"], timeout=4.0)
    res = {}
    if rc == 0:
        for line in out.splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 2:
                res[parts[0]] = parts[1]
    return res

def cleanup_offline_tcp():
    for serial, state in get_adb_map().items():
        if state == "offline" and ":" in serial:
            run_cmd(["adb", "disconnect", serial], timeout=2.0)

def get_local_lan_subnets():
    local_ips = set()
    subnets = []
    skip_if = ("lo", "docker", "br-", "veth", "virbr", "tun", "tap", "tailscale", "wg", "utun", "awdl", "llw")
    if shutil.which("ip"):
        rc, out, _ = run_cmd(["ip", "-4", "-o", "addr", "show"], timeout=2.0)
        if rc == 0:
            for line in out.splitlines():
                parts = line.split()
                if len(parts) < 4:
                    continue
                ifname = parts[1]
                cidr = parts[3]
                if any(ifname.startswith(pfx) for pfx in skip_if):
                    continue
                try:
                    iface = ipaddress.IPv4Interface(cidr)
                    ip_str = str(iface.ip)
                    if iface.ip.is_loopback or iface.ip.is_link_local:
                        continue
                    local_ips.add(ip_str)
                    # Cap scan at /24 around local IP so /16 Wi-Fi nets don't explode
                    net = ipaddress.IPv4Network(f"{ip_str}/24", strict=False)
                    if net not in subnets:
                        subnets.append(net)
                except ValueError:
                    pass
    elif shutil.which("ifconfig"):
        rc, out, _ = run_cmd(["ifconfig"], timeout=2.0)
        cur_if = ""
        for line in out.splitlines():
            if not line.startswith((" ", "\t")) and ":" in line:
                cur_if = line.split(":", 1)[0]
            elif "inet " in line and not any(cur_if.startswith(pfx) for pfx in skip_if):
                m_ip = re.search(r"inet\s+(\d+\.\d+\.\d+\.\d+)", line)
                if m_ip:
                    ip_str = m_ip.group(1)
                    try:
                        ip_obj = ipaddress.IPv4Address(ip_str)
                        if not ip_obj.is_loopback and not ip_obj.is_link_local:
                            local_ips.add(ip_str)
                            net = ipaddress.IPv4Network(f"{ip_str}/24", strict=False)
                            if net not in subnets:
                                subnets.append(net)
                    except ValueError:
                        pass
    return local_ips, subnets

def get_arp_hosts(local_ips, subnets):
    hosts = []
    seen = set()
    def add_ip(ip_str):
        if ip_str in local_ips or ip_str in seen:
            return
        try:
            addr = ipaddress.IPv4Address(ip_str)
        except ValueError:
            return
        if subnets and not any(addr in net for net in subnets):
            return
        seen.add(ip_str)
        hosts.append(ip_str)

    if shutil.which("ip"):
        rc, out, _ = run_cmd(["ip", "neigh", "show"], timeout=2.0)
        if rc == 0:
            for line in out.splitlines():
                if "FAILED" in line or "INCOMPLETE" in line:
                    continue
                parts = line.split()
                if parts:
                    add_ip(parts[0])
    elif shutil.which("arp"):
        rc, out, _ = run_cmd(["arp", "-an"], timeout=2.0)
        if rc == 0:
            for line in out.splitlines():
                if "incomplete" in line:
                    continue
                m_ip = re.search(r"\((\d+\.\d+\.\d+\.\d+)\)", line)
                if m_ip:
                    add_ip(m_ip.group(1))
    return hosts

def probe_targets_nonblocking(targets, timeout=0.22, batch_size=96, collect_refused=False):
    open_list = []
    refused_hosts = set()
    for i in range(0, len(targets), batch_size):
        batch = targets[i:i + batch_size]
        sel = selectors.DefaultSelector()
        socks = {}
        for host, port in batch:
            s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            s.setblocking(False)
            try:
                err = s.connect_ex((host, port))
            except OSError:
                s.close()
                continue
            if err == 0:
                open_list.append((host, port))
                s.close()
            elif err in (errno.EINPROGRESS, errno.EWOULDBLOCK, errno.EALREADY):
                try:
                    sel.register(s, selectors.EVENT_WRITE, (host, port))
                    socks[s] = (host, port)
                except Exception:
                    s.close()
            elif collect_refused and err == errno.ECONNREFUSED:
                refused_hosts.add(host)
                s.close()
            else:
                s.close()
        deadline = time.monotonic() + timeout
        while socks:
            rem = deadline - time.monotonic()
            if rem <= 0:
                break
            events = sel.select(rem)
            if not events:
                break
            for key, _ in events:
                s = key.fileobj
                host, port = key.data
                try:
                    err = s.getsockopt(socket.SOL_SOCKET, socket.SO_ERROR)
                except OSError:
                    err = -1
                if err == 0:
                    open_list.append((host, port))
                elif collect_refused and err == errno.ECONNREFUSED:
                    refused_hosts.add(host)
                try:
                    sel.unregister(s)
                except Exception:
                    pass
                s.close()
                socks.pop(s, None)
        for s in list(socks.keys()):
            try:
                sel.unregister(s)
            except Exception:
                pass
            s.close()
        sel.close()
    return open_list, refused_hosts

def discover_mdns_candidates():
    cands = []
    seen = set()
    rc, out, _ = run_cmd(["adb", "mdns", "services"], timeout=2.0)
    if rc == 0:
        for line in out.splitlines():
            m_hp = re.search(r"(\d+\.\d+\.\d+\.\d+):(\d+)", line)
            if m_hp:
                hp = (m_hp.group(1), int(m_hp.group(2)))
                if hp not in seen:
                    seen.add(hp)
                    cands.append(hp)
    if shutil.which("avahi-browse"):
        rc, out, _ = run_cmd(["avahi-browse", "-ptr", "_adb-tls-connect._tcp"], timeout=2.0)
        if rc == 0:
            for line in out.splitlines():
                if not line.startswith("="):
                    continue
                parts = line.split(";")
                if len(parts) >= 9 and re.match(r"^\d+\.\d+\.\d+\.\d+$", parts[7]) and parts[8].isdigit():
                    hp = (parts[7], int(parts[8]))
                    if hp not in seen:
                        seen.add(hp)
                        cands.append(hp)
    return cands

def try_adb_connect(host, port):
    target = f"{host}:{port}"
    cur = get_adb_map()
    if cur.get(target) == "device":
        rc, out, _ = run_cmd(["adb", "-s", target, "shell", "pm", "path", pkg_name], timeout=3.0)
        return ("bro" if rc == 0 and "package:" in out else "other"), target
    run_cmd(["adb", "connect", target], timeout=2.5)
    after = get_adb_map()
    state = after.get(target)
    if state == "device":
        save_cached_port(port)
        rc, out, _ = run_cmd(["adb", "-s", target, "shell", "pm", "path", pkg_name], timeout=3.0)
        return ("bro" if rc == 0 and "package:" in out else "other"), target
    if state == "unauthorized":
        return "unauthorized", target
    # Not a valid ADB endpoint (e.g., AirPlay/HTTP/etc.) — clean up immediately
    if target in after:
        run_cmd(["adb", "disconnect", target], timeout=1.5)
    return "none", target

cleanup_offline_tcp()
found_bro = []
found_other = []
tried = set()

def check_candidates(candidates):
    for host, port in candidates:
        if (host, port) in tried:
            continue
        tried.add((host, port))
        kind, serial = try_adb_connect(host, port)
        if kind == "bro":
            if serial not in found_bro:
                found_bro.append(serial)
                sys.stderr.write(f"  + Connected BroCode Linux: {serial}\n")
        elif kind == "other":
            if serial not in found_other:
                found_other.append(serial)
                sys.stderr.write(f"  + Connected Android ADB:   {serial}\n")
        elif kind == "unauthorized":
            sys.stderr.write(f"  ! Found unauthorized ADB:  {serial} (accept prompt or pair in BroCU)\n")

# 1. mDNS (_adb-tls-connect._tcp)
mdns_cands = discover_mdns_candidates()
if mdns_cands:
    check_candidates(mdns_cands)

# 2. Discover live hosts on local Wi-Fi / LAN subnets
local_ips, subnets = get_local_lan_subnets()
arp_hosts = get_arp_hosts(local_ips, subnets)
sweep_ips = []
for net in subnets:
    for ip_obj in net.hosts():
        s = str(ip_obj)
        if s not in local_ips:
            sweep_ips.append(s)

# Fast 0.35s wakeup/liveness probe across /24 (catches both open :5555 and TCP RST from live phones/tablets)
open_5555, refused_hosts = probe_targets_nonblocking([(h, 5555) for h in sweep_ips], timeout=0.35, batch_size=256, collect_refused=True)
if open_5555:
    check_candidates(open_5555)

live_hosts = []
live_set = set()
for h in arp_hosts + [hp[0] for hp in open_5555] + sorted(refused_hosts) + get_arp_hosts(local_ips, subnets):
    if h not in local_ips and h not in live_set:
        live_set.add(h)
        live_hosts.append(h)

if live_hosts and (scan_all or not found_bro):
    # 3. Fast-path ports: cached ports + common ADB ports (5555..5565)
    fast_ports = []
    for p in load_cached_ports() + list(range(5555, 5566)):
        if p_start <= p <= p_end and p not in fast_ports:
            fast_ports.append(p)
    if fast_ports:
        fast_open, _ = probe_targets_nonblocking([(h, p) for h in live_hosts for p in fast_ports], timeout=0.22, batch_size=256)
        check_candidates(fast_open)

if live_hosts and (scan_all or not found_bro):
    # 4. Full range sweep across live LAN hosts (default 5000-6000)
    fast_set = set(load_cached_ports() + list(range(5555, 5566)))
    rest_ports = [p for p in range(p_start, p_end + 1) if p not in fast_set]
    if rest_ports:
        sys.stderr.write(f"[BroCode Linux] Sweeping ports {p_start}-{p_end} across {len(live_hosts)} live LAN host(s)...\n")
        rest_open, _ = probe_targets_nonblocking([(h, p) for h in live_hosts for p in rest_ports], timeout=0.20, batch_size=256)
        check_candidates(rest_open)

for s in found_bro:
    print(s)
PYEOF
}

resolve_serial() {
  if [ -n "$SERIAL" ]; then
    if ! list_online_serials | grep -qxF "$SERIAL"; then
      echo "Error: ADB device '${SERIAL}' is not connected/online." >&2
      echo "Connected devices:" >&2
      adb devices >&2
      exit 1
    fi
    printf '%s\n' "$SERIAL"
    return 0
  fi

  local all_serials=()
  local s
  while IFS= read -r s; do
    [ -n "$s" ] && all_serials+=("$s")
  done < <(list_online_serials)

  local bro_serials=()
  for s in "${all_serials[@]}"; do
    if has_brocode_linux "$s"; then
      bro_serials+=("$s")
    fi
  done

  if [ "${#bro_serials[@]}" -eq 0 ] && [ "$NO_AUTO_SCAN" != "1" ]; then
    echo "[BroCode Linux] No online BroCode device found — scanning LAN (ports ${PORT_RANGE})..." >&2
    scan_lan_adb "$PORT_RANGE" 0 >/dev/null || true
    all_serials=()
    while IFS= read -r s; do
      [ -n "$s" ] && all_serials+=("$s")
    done < <(list_online_serials)
    bro_serials=()
    for s in "${all_serials[@]}"; do
      if has_brocode_linux "$s"; then
        bro_serials+=("$s")
      fi
    done
  fi

  if [ "${#all_serials[@]}" -eq 0 ]; then
    echo "Error: No connected ADB device found on USB or LAN (ports ${PORT_RANGE})." >&2
    echo "Tip: Open BroCU -> ⋮ -> Wireless ADB, or run: $0 scan --ports 5000-6000" >&2
    exit 1
  fi

  if [ "${#bro_serials[@]}" -eq 0 ]; then
    echo "Error: None of the connected ADB devices have BroCode Linux (${PKG_NAME}) installed:" >&2
    for s in "${all_serials[@]}"; do
      echo "  - $(device_label "$s")" >&2
    done
    exit 1
  fi

  if [ "${#bro_serials[@]}" -eq 1 ]; then
    printf '%s\n' "${bro_serials[0]}"
    return 0
  fi

  # Multiple connected devices have BroCode Linux installed
  echo "Multiple devices with BroCode Linux found:" >&2
  local i=1
  for s in "${bro_serials[@]}"; do
    echo "  ${i}) $(device_label "$s")" >&2
    i=$((i + 1))
  done

  if [ -t 0 ] && [ -t 2 ]; then
    local choice
    while true; do
      printf "Select device [1-%d]: " "${#bro_serials[@]}" >&2
      read -r choice
      if [[ "$choice" =~ ^[0-9]+$ ]] && [ "$choice" -ge 1 ] && [ "$choice" -le "${#bro_serials[@]}" ]; then
        printf '%s\n' "${bro_serials[$((choice - 1))]}"
        return 0
      fi
      echo "Invalid selection. Enter a number from 1 to ${#bro_serials[@]}." >&2
    done
  else
    echo "Specify one with: $0 -s <serial> ...  (or set BROCODE_ADB_SERIAL=<serial>)" >&2
    exit 1
  fi
}

pick_bridge_port() {
  local s="$1"
  if [ "$PORT_EXPLICIT" -eq 1 ]; then
    printf '%s\n' "$BRIDGE_PORT"
    return 0
  fi
  local forwards existing_port
  forwards="$(adb forward --list 2>/dev/null || true)"
  # Reuse an existing forward for this exact serial -> tcp:14321 if present
  existing_port="$(awk -v ser="$s" '$1==ser && $3=="tcp:14321" && $2 ~ /^tcp:/ { sub(/^tcp:/,"",$2); print $2; exit }' <<<"$forwards")"
  if [ -n "$existing_port" ]; then
    printf '%s\n' "$existing_port"
    return 0
  fi
  # Otherwise pick the first port starting at 14321 not currently forwarded to another serial
  local p=14321
  while [ "$p" -lt 14420 ]; do
    if ! awk -v port="tcp:${p}" '$2==port {found=1} END{exit !found}' <<<"$forwards"; then
      printf '%s\n' "$p"
      return 0
    fi
    p=$((p + 1))
  done
  printf '%s\n' "$BRIDGE_PORT"
}

ensure_bridge() {
  if [ -z "$SERIAL" ]; then
    SERIAL="$(resolve_serial)"
  else
    SERIAL="$(resolve_serial)"
  fi
  BRIDGE_PORT="$(python3 - "$SERIAL" "$BRIDGE_PORT" "$PORT_EXPLICIT" <<'PYEOF'
import fcntl
import os
import subprocess
import sys

serial = sys.argv[1]
requested_port = int(sys.argv[2])
explicit = sys.argv[3] == "1"

lock_path = os.path.join(os.environ.get("TMPDIR", "/tmp"), "brocu-adb-forward.lock")
with open(lock_path, "a+", encoding="utf-8") as lock_file:
    fcntl.flock(lock_file.fileno(), fcntl.LOCK_EX)

    def get_forwards():
        r = subprocess.run(["adb", "forward", "--list"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        out = []
        if r.returncode == 0:
            for line in r.stdout.splitlines():
                parts = line.split()
                if len(parts) >= 3:
                    out.append((parts[0], parts[1], parts[2]))
        return out

    if explicit:
        r = subprocess.run(
            ["adb", "-s", serial, "forward", f"tcp:{requested_port}", "tcp:14321"],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        if r.returncode != 0:
            sys.stderr.write(r.stderr or f"Failed to forward tcp:{requested_port} for {serial}\n")
            sys.exit(1)
        print(requested_port)
        sys.exit(0)

    forwards = get_forwards()
    # 1. Reuse an existing forward for this exact serial -> tcp:14321
    for f_ser, f_loc, f_rem in forwards:
        if f_ser == serial and f_rem == "tcp:14321" and f_loc.startswith("tcp:"):
            p = f_loc[4:]
            if p.isdigit():
                print(p)
                sys.exit(0)

    used_ports = {f_loc for _, f_loc, _ in forwards}
    # 2. Atomically claim the first free port in 14321..14999 using --no-rebind
    for p in range(14321, 15000):
        loc = f"tcp:{p}"
        if loc in used_ports:
            continue
        r = subprocess.run(
            ["adb", "-s", serial, "forward", "--no-rebind", loc, "tcp:14321"],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        if r.returncode == 0:
            print(p)
            sys.exit(0)

    # 3. Fallback: let adb allocate an ephemeral port atomically
    r = subprocess.run(
        ["adb", "-s", serial, "forward", "tcp:0", "tcp:14321"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    if r.returncode == 0 and r.stdout.strip().isdigit():
        print(r.stdout.strip())
        sys.exit(0)

    sys.stderr.write(r.stderr or f"Failed to allocate ADB bridge forward for {serial}\n")
    sys.exit(1)
PYEOF
)"
  BRIDGE_URL="http://127.0.0.1:${BRIDGE_PORT}"
}

wait_ready() {
  ensure_bridge
  if ! curl -fsS --max-time 2 "${BRIDGE_URL}/health" >/dev/null 2>&1; then
    adb -s "$SERIAL" shell am start -n "${PKG_NAME}/.MainActivity" >/dev/null
  fi
  local tries=0
  while [ "$tries" -lt 90 ]; do
    if resp="$(curl -fsS --max-time 3 "${BRIDGE_URL}/health" 2>/dev/null)"; then
      if python3 -c 'import json,sys; d=json.loads(sys.stdin.read()); sys.exit(0 if d.get("ready") else 1)' <<<"$resp"; then
        return 0
      fi
    fi
    sleep 1
    tries=$((tries + 1))
  done
  echo "Timed out waiting for BroCode Linux container on ${SERIAL}" >&2
  return 1
}

cmd="${1:-help}"
shift || true

case "$cmd" in
  scan|discover)
    if [ "${1:-}" = "--ports" ] && [ "$#" -ge 2 ]; then
      PORT_RANGE="$2"
      shift 2
    fi
    echo "[BroCode Linux] Scanning Wi-Fi LAN for Wireless ADB (mDNS + ports ${PORT_RANGE})..."
    scan_lan_adb "$PORT_RANGE" 1 >/dev/null || true
    all_serials=()
    while IFS= read -r s; do
      [ -n "$s" ] && all_serials+=("$s")
    done < <(list_online_serials)
    if [ "${#all_serials[@]}" -eq 0 ]; then
      echo "No online ADB devices found on LAN (ports ${PORT_RANGE})."
      exit 1
    fi
    echo "Online ADB devices:"
    for s in "${all_serials[@]}"; do
      if has_brocode_linux "$s"; then
        echo "  [BroCode Linux] $(device_label "$s")"
      else
        echo "  [other]         $(device_label "$s")"
      fi
    done
    ;;

  devices|list)
    all_serials=()
    while IFS= read -r s; do
      [ -n "$s" ] && all_serials+=("$s")
    done < <(list_online_serials)
    if [ "${#all_serials[@]}" -eq 0 ]; then
      echo "No online ADB devices found. Run '$0 scan' to auto-discover over Wi-Fi (ports ${PORT_RANGE})."
      exit 0
    fi
    for s in "${all_serials[@]}"; do
      if has_brocode_linux "$s"; then
        echo "  [BroCode Linux] $(device_label "$s")"
      else
        echo "  [other]         $(device_label "$s")"
      fi
    done
    ;;

  tabs)
    wait_ready
    curl -fsS -H "X-BroCode-Client: cli" "${BRIDGE_URL}/tabs" | python3 -m json.tool
    ;;

  shell|terminal|login)
    TAB_MIRROR=0
    ATTACH_TAB=""
    while [ "$#" -gt 0 ]; do
      case "$1" in
        --tab|--mirror)
          TAB_MIRROR=1
          shift
          ;;
        -a|--attach)
          ATTACH_TAB="${2:-}"
          shift 2
          ;;
        *)
          break
          ;;
      esac
    done
    wait_ready
    exec python3 -c '
import os, select, shutil, socket, sys, termios, tty
from urllib.parse import quote

port = int(sys.argv[1])
tab_mirror = sys.argv[2] == "1"
attach_tab = sys.argv[3]
size = shutil.get_terminal_size((120, 36))
cols, rows = size.columns, size.lines

sock = socket.create_connection(("127.0.0.1", port), timeout=10)
sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
if attach_tab:
    qs = f"cols={cols}&rows={rows}&attach={quote(attach_tab)}"
else:
    qs = f"cols={cols}&rows={rows}" + ("&tab=1" if tab_mirror else "")
req = f"GET /shell?{qs} HTTP/1.1\r\nHost: 127.0.0.1\r\nX-BroCode-Client: cli\r\nConnection: close\r\n\r\n"
sock.sendall(req.encode("ascii"))

buf = b""
while b"\r\n\r\n" not in buf:
    chunk = sock.recv(1024)
    if not chunk:
        sys.stderr.write("Failed to attach to BroCode Linux interactive PTY\n")
        sys.exit(1)
    buf += chunk

header, initial_data = buf.split(b"\r\n\r\n", 1)
if b"200 OK" not in header.splitlines()[0]:
    sys.stderr.write(header.decode("utf-8", "replace") + "\n")
    sys.exit(1)

sock.setblocking(False)
stdin_fd = sys.stdin.fileno()
stdout_fd = sys.stdout.fileno()
is_tty = os.isatty(stdin_fd)
old_tty = termios.tcgetattr(stdin_fd) if is_tty else None

try:
    if is_tty:
        tty.setraw(stdin_fd)
    if initial_data:
        os.write(stdout_fd, initial_data)

    watch_fds = [stdin_fd, sock.fileno()]
    while True:
        rlist, _, _ = select.select(watch_fds, [], [])
        if stdin_fd in rlist:
            data = os.read(stdin_fd, 4096)
            if not data:
                try:
                    sock.shutdown(socket.SHUT_WR)
                except OSError:
                    pass
                watch_fds = [sock.fileno()]
            else:
                sock.sendall(data)
        if sock.fileno() in rlist:
            try:
                out = sock.recv(4096)
            except BlockingIOError:
                continue
            if not out:
                break
            os.write(stdout_fd, out)
finally:
    if old_tty is not None:
        termios.tcsetattr(stdin_fd, termios.TCSADRAIN, old_tty)
    sock.close()
' "$BRIDGE_PORT" "$TAB_MIRROR" "$ATTACH_TAB"
    ;;

  open|start)
    SERIAL="$(resolve_serial)"
    echo "[BroCode Linux] Opening BroCode Linux on $(device_label "$SERIAL")..."
    adb -s "$SERIAL" shell am start -n "${PKG_NAME}/.MainActivity" >/dev/null
    wait_ready
    curl -fsS "${BRIDGE_URL}/health" | python3 -m json.tool
    ;;

  status|health)
    wait_ready
    curl -fsS "${BRIDGE_URL}/health" | python3 -m json.tool
    ;;

  exec|run)
    if [ "$#" -eq 0 ]; then
      echo "Usage: $0 [-s <serial>] exec \"<linux command>\"" >&2
      exit 1
    fi
    wait_ready
    LINUX_CMD="$*"
    PAYLOAD="$(python3 -c 'import json,sys; print(json.dumps({"cmd": sys.argv[1], "timeoutSec": 900}))' "$LINUX_CMD")"
    RESP="$(curl -fsS -X POST -H "Content-Type: application/json" --data-binary "$PAYLOAD" "${BRIDGE_URL}/exec")"
    python3 -c '
import json, sys
data = json.loads(sys.stdin.read())
out = data.get("stdout", "")
err = data.get("stderr", "")
if out:
    sys.stdout.write(out)
    if not out.endswith("\n"):
        sys.stdout.write("\n")
if err:
    sys.stderr.write(err)
    if not err.endswith("\n"):
        sys.stderr.write("\n")
sys.exit(int(data.get("exitCode", 1)))
' <<<"$RESP"
    ;;

  send)
    if [ "$#" -eq 0 ]; then
      echo "Usage: $0 [-s <serial>] send \"<command to type on Android terminal screen>\"" >&2
      exit 1
    fi
    wait_ready
    TEXT="$*"$'\n'
    PAYLOAD="$(python3 -c 'import json,sys; print(json.dumps({"text": sys.argv[1]}))' "$TEXT")"
    curl -fsS -X POST -H "Content-Type: application/json" --data-binary "$PAYLOAD" "${BRIDGE_URL}/terminal-input" | python3 -m json.tool
    ;;

  screen)
    wait_ready
    curl -fsS "${BRIDGE_URL}/terminal-screen" | python3 -c 'import json,sys; print(json.loads(sys.stdin.read()).get("transcript",""))'
    ;;

  install-agy)
    wait_ready
    BROCODE_ADB_SERIAL="$SERIAL" BROCODE_BRIDGE_PORT="$BRIDGE_PORT" \
      "$0" exec "sudo apt-get update && sudo apt-get install -y sudo curl ca-certificates git python3 && curl -fsSL https://antigravity.google/cli/install.sh | bash && ~/.local/bin/agy --version"
    ;;

  ssh-setup)
    wait_ready
    mkdir -p "$HOME/.ssh"
    if [ ! -f "$HOME/.ssh/id_ed25519.pub" ]; then
      ssh-keygen -t ed25519 -N "" -f "$HOME/.ssh/id_ed25519" >/dev/null
    fi
    PUBKEY="$(cat "$HOME/.ssh/id_ed25519.pub" | tr -d '\r\n')"
    PUBKEY_B64="$(printf '%s' "$PUBKEY" | base64 | tr -d '\r\n')"

    BROCODE_ADB_SERIAL="$SERIAL" BROCODE_BRIDGE_PORT="$BRIDGE_PORT" "$0" exec "
      if [ ! -x /usr/sbin/sshd ]; then
        sudo apt-get update && sudo apt-get install -y --no-install-recommends openssh-server
      fi
      mkdir -p ~/.ssh && chmod 700 ~/.ssh
      [ -f ~/.ssh/brocu_host_ed25519_key ] || ssh-keygen -t ed25519 -N '' -f ~/.ssh/brocu_host_ed25519_key >/dev/null
      PK=\$(printf '%s' '${PUBKEY_B64}' | base64 -d)
      touch ~/.ssh/authorized_keys
      grep -qxF \"\$PK\" ~/.ssh/authorized_keys 2>/dev/null || printf '%s\n' \"\$PK\" >> ~/.ssh/authorized_keys
      chmod 600 ~/.ssh/authorized_keys
      cat > ~/.ssh/sshd_brocu_config <<'EOF'
Port 8022
ListenAddress 0.0.0.0
HostKey /home/bro/.ssh/brocu_host_ed25519_key
PidFile /home/bro/.ssh/sshd.pid
AuthorizedKeysFile /home/bro/.ssh/authorized_keys
PasswordAuthentication no
PubkeyAuthentication yes
UsePAM no
StrictModes no
SetEnv PATH=/home/bro/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
Subsystem sftp internal-sftp
EOF
      if [ -x /usr/local/bin/bro-ssh-mirror ]; then
        echo 'ForceCommand /usr/local/bin/bro-ssh-mirror' >> ~/.ssh/sshd_brocu_config
      fi
      pkill -x sshd 2>/dev/null || true
    "

    PAYLOAD="$(python3 -c 'import json; print(json.dumps({"cmd": "/usr/sbin/sshd -D -f /home/bro/.ssh/sshd_brocu_config", "timeoutSec": 3600, "keepBackground": True, "user": "bro"}))')"
    SSH_RESP="$(curl -fsS -X POST -H "Content-Type: application/json" --data-binary "$PAYLOAD" "${BRIDGE_URL}/exec")"
    if ! grep -q '"ok":true' <<<"$SSH_RESP"; then
      echo "Failed to start sshd inside Ubuntu PRoot: $SSH_RESP" >&2
      exit 1
    fi
    adb -s "$SERIAL" forward tcp:8022 tcp:8022 >/dev/null
    echo "SSH Ready (key-authenticated, no password prompt)!"
    echo "  ssh -p 8022 bro@127.0.0.1        (over ADB)"
    if [[ "$SERIAL" == *:* ]]; then
      echo "  ssh -p 8022 bro@${SERIAL%%:*}   (over Wi-Fi LAN)"
    fi
    ;;

  *)
    cat <<EOF
BroCode Linux (BroCU) — PC <-> Android Terminal & Compute Bridge
Target ADB Device: ${SERIAL:-auto-detect (filters for dev.brocode.terminal)}

Options (before command):
  -s, --serial <serial>                Target a specific ADB device serial (env: BROCODE_ADB_SERIAL)
  -p, --port <port>                    Local forwarded bridge port (default: 14321; env: BROCODE_BRIDGE_PORT)
  --ports <start-end>                  Wi-Fi LAN ADB port scan range (default: 5000-6000; env: BROCODE_ADB_PORT_RANGE)

Environment:
  BROCODE_NO_AUTO_SCAN=1               Disable automatic Wi-Fi LAN scan when no ADB device is attached

Commands:
  brocu.sh scan [--all]                Auto-discover & connect Wireless ADB devices on Wi-Fi (ports 5000-6000)
  brocu.sh devices                     List connected ADB devices and show which have BroCode Linux
  brocu.sh tabs                        List open live Android BroCU tabs (Tab1, BTab1, ...) for reconnect
  brocu.sh shell [--tab | --attach T]  Open persistent BTab (--tab) or reconnect to an open tab (--attach BTab1)
  brocu.sh open                        Wake/open BroCode Linux app on Android & show status
  brocu.sh status                      Show Android hardware, RAM, disk, storage, audio & agy status
  brocu.sh exec "<cmd>"                Run a single Linux command inside Android Ubuntu from PC
  brocu.sh send "<cmd>"                Type a command live onto the device's visible Terminal tab
  brocu.sh screen                      Read current visible text on the device's Terminal screen
  brocu.sh install-agy                 Install/update official ARM64 Google Antigravity CLI (agy)
  brocu.sh ssh-setup                   Start OpenSSH on port 8022 with auto SSH-key login (ssh/scp/VS Code)
EOF
    ;;
esac
