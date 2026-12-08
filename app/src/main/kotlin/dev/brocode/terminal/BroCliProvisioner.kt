package dev.brocode.terminal

import android.system.Os
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * Provisions all BroCode Linux (BroCU) `/usr/local/bin` CLI commands and audio/URL symlinks.
 *
 * Computes a SHA-256 fingerprint of the generated script payload and skips rewriting unchanged
 * files on cold startup when every expected binary/symlink is already present on disk.
 */
object BroCliProvisioner {
    private const val TAG = "BroCliProvisioner"
    private const val FINGERPRINT_FILE = "cli-tools.sha256"

    fun install(rootfsDir: File, supportDir: File) {
        val bin = File(rootfsDir, "usr/local/bin")
        bin.mkdirs()

        val scripts = LinkedHashMap<String, String>()
        val symlinks = LinkedHashMap<String, String>()

        fun writeExecutableScript(file: File, content: String) {
            scripts[file.name] = content
        }

        fun forceSymlink(target: String, linkFile: File) {
            symlinks[linkFile.name] = target
        }

        val httpHelper = """
            brocu_http() {
              METHOD="${'$'}1"
              ENDPOINT="${'$'}2"
              BODY="${'$'}{3:-}"
              if command -v curl >/dev/null 2>&1; then
                if [ "${'$'}METHOD" = "POST" ]; then
                  printf '%s' "${'$'}BODY" | curl -sS -X POST -H "X-BroCode-Client: cli" -H "Content-Type: text/plain; charset=utf-8" --data-binary @- "http://127.0.0.1:${BroCodeLinuxService.BRIDGE_PORT}${'$'}ENDPOINT"
                else
                  curl -sS -H "X-BroCode-Client: cli" "http://127.0.0.1:${BroCodeLinuxService.BRIDGE_PORT}${'$'}ENDPOINT"
                fi
              elif command -v python3 >/dev/null 2>&1; then
                python3 - "${'$'}METHOD" "${'$'}ENDPOINT" "${'$'}BODY" <<'PY'
            import sys, urllib.request, urllib.error
            method, ep, body = sys.argv[1], sys.argv[2], sys.argv[3].encode('utf-8')
            req = urllib.request.Request(
                f"http://127.0.0.1:${BroCodeLinuxService.BRIDGE_PORT}{ep}",
                data=body if method == "POST" else None,
                method=method,
                headers={"Content-Type": "text/plain; charset=utf-8", "X-BroCode-Client": "cli"}
            )
            try:
                with urllib.request.urlopen(req, timeout=15) as r:
                    sys.stdout.write(r.read().decode('utf-8', 'replace'))
            except urllib.error.HTTPError as e:
                sys.stdout.write(e.read().decode('utf-8', 'replace'))
            PY
              else
                LC_ALL=C /bin/bash -c '
                  exec 3<>/dev/tcp/127.0.0.1/${BroCodeLinuxService.BRIDGE_PORT}
                  LEN=${'$'}{#3}
                  printf "%s %s HTTP/1.1\r\nHost: 127.0.0.1\r\nX-BroCode-Client: cli\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s" "${'$'}1" "${'$'}2" "${'$'}LEN" "${'$'}3" >&3
                  sed "1,/^\r$/d" <&3
                ' _ "${'$'}METHOD" "${'$'}ENDPOINT" "${'$'}BODY"
              fi
            }
        """.trimIndent()

        // 1. 'pkg' wrapper -> apt/dpkg
        writeExecutableScript(
            File(bin, "pkg"),
            """
            #!/bin/sh
            set -e
            CMD="${'$'}{1:-help}"
            if [ "${'$'}#" -gt 0 ]; then shift; fi
            case "${'$'}CMD" in
              in|install|add)
                sudo apt-get update && exec sudo apt-get install -y "${'$'}@"
                ;;
              un|uninstall|rm|remove|delete)
                exec sudo apt-get remove -y "${'$'}@"
                ;;
              up|update|upgrade)
                sudo apt-get update && exec sudo apt-get upgrade -y "${'$'}@"
                ;;
              se|search)
                exec apt-cache search "${'$'}@"
                ;;
              sh|show|info)
                exec apt-cache show "${'$'}@"
                ;;
              list-installed)
                exec dpkg-query -W -f='${'$'}{binary:Package}\t${'$'}{Version}\n' "${'$'}@"
                ;;
              list-all)
                exec apt-cache pkgnames "${'$'}@"
                ;;
              files)
                exec dpkg -L "${'$'}@"
                ;;
              autoclean|clean)
                sudo apt-get autoremove -y && exec sudo apt-get clean
                ;;
              *)
                cat <<EOF
            Usage: pkg <command> [arguments]
            Package wrapper for BroCU Ubuntu APT:
              install <pkgs>     Install packages
              uninstall <pkgs>   Remove packages
              upgrade            Update index & upgrade packages
              search <query>     Search APT repositories
              show <pkg>         Show package details
              list-installed     List installed packages
              list-all           List all available packages
              files <pkg>        List files installed by package
              clean              Clean APT package cache
            EOF
                ;;
            esac
            """.trimIndent() + "\n"
        )

        // 2. rm root/sdcard safety guard + bro-setup-storage / bro-unlink-storage
        writeExecutableScript(
            File(bin, "rm"),
            """
            #!/bin/sh
            REC=0
            for arg in "${'$'}@"; do
              case "${'$'}arg" in
                --) break ;;
                -r|-R|--recursive) REC=1 ;;
                -[rR]*|-[!-]*[rR]*) REC=1 ;;
              esac
            done
            if [ "${'$'}REC" = "1" ]; then
              END_OPTS=0
              for arg in "${'$'}@"; do
                if [ "${'$'}END_OPTS" = "0" ]; then
                  case "${'$'}arg" in
                    --) END_OPTS=1; continue ;;
                    -*) continue ;;
                  esac
                fi
                CANON="${'$'}(realpath -m "${'$'}arg" 2>/dev/null || echo "${'$'}arg")"
                CANON_NO_SLASH="${'$'}{CANON%/}"
                [ -z "${'$'}CANON_NO_SLASH" ] && CANON_NO_SLASH="/"
                case "${'$'}CANON_NO_SLASH" in
                  /|/bin|/etc|/home|/lib|/opt|/root|/usr|/var|/sdcard|/storage|/storage/emulated|/storage/emulated/0|/sdcard/Download|/sdcard/DCIM|/sdcard/Documents|/sdcard/Pictures|/sdcard/Movies|/sdcard/Music|/home/bro/storage|/home/bro/storage/*)
                    echo "brocu-rm: refused recursive delete of protected system or shared storage root (${'$'}arg -> ${'$'}CANON_NO_SLASH)." >&2
                    exit 1
                    ;;
                esac
              done
            fi
            exec /bin/rm "${'$'}@"
            """.trimIndent() + "\n"
        )

        writeExecutableScript(
            File(bin, "bro-setup-storage"),
            """
            #!/bin/bash
            set -e
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-setup-storage  (opt-in link /sdcard -> ~/storage/*)"
              exit 0
            fi
            $httpHelper
            RESP="${'$'}(brocu_http POST /api/setup-storage "")"
            if echo "${'$'}RESP" | grep -q '"linked":true'; then
              echo "Storage linked: ~/storage/{shared,downloads,documents,dcim,pictures,movies,music} -> /sdcard"
            else
              echo "Opened Android All-Files Access screen — grant permission, then check 'Storage (/sdcard)' in the ⋮ menu."
            fi
            """.trimIndent() + "\n"
        )

        writeExecutableScript(
            File(bin, "bro-unlink-storage"),
            """
            #!/bin/bash
            set -e
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-unlink-storage  (isolate /sdcard from Ubuntu container)"
              exit 0
            fi
            $httpHelper
            brocu_http POST /api/unlink-storage "" >/dev/null
            echo "Storage unlinked: /sdcard is now isolated from the Ubuntu container."
            """.trimIndent() + "\n"
        )

        // 3. bro-open / bro-open-url / xdg-open
        val openScript = """
            #!/bin/bash
            set -e
            $httpHelper
            TARGET="${'$'}{1:-}"
            if [ -z "${'$'}TARGET" ] || [ "${'$'}TARGET" = "-h" ] || [ "${'$'}TARGET" = "--help" ]; then
              echo "Usage: ${'$'}(basename "${'$'}0") <url-or-file-path>" >&2
              [ -n "${'$'}TARGET" ] && exit 0 || exit 1
            fi
            RESP="${'$'}(brocu_http POST /api/open "${'$'}TARGET")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
        """.trimIndent() + "\n"
        writeExecutableScript(File(bin, "bro-open"), openScript)
        writeExecutableScript(File(bin, "bro-open-url"), openScript)
        writeExecutableScript(File(bin, "xdg-open"), openScript)

        // 4. bro-clipboard-get & bro-clipboard-set
        writeExecutableScript(
            File(bin, "bro-clipboard-get"),
            """
            #!/bin/bash
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-clipboard-get  (prints Android clipboard text)"
              exit 0
            fi
            $httpHelper
            brocu_http GET /api/clipboard
            """.trimIndent() + "\n"
        )
        writeExecutableScript(
            File(bin, "bro-clipboard-set"),
            """
            #!/bin/bash
            $httpHelper
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-clipboard-set <text>  (or pipe via stdin)"
              exit 0
            fi
            if [ "${'$'}#" -gt 0 ]; then
              DATA="${'$'}*"
            elif [ ! -t 0 ]; then
              DATA="${'$'}(cat)"
            else
              echo "Usage: bro-clipboard-set <text>  (or pipe via stdin)" >&2
              exit 1
            fi
            RESP="${'$'}(brocu_http POST /api/clipboard "${'$'}DATA")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            """.trimIndent() + "\n"
        )

        // 5. bro-toast
        writeExecutableScript(
            File(bin, "bro-toast"),
            """
            #!/bin/bash
            $httpHelper
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                -h|--help) echo "Usage: bro-toast <message>  (or pipe via stdin)"; exit 0 ;;
                -b|-c|-g) [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                -s) shift ;;
                *) break ;;
              esac
            done
            if [ "${'$'}#" -gt 0 ]; then
              MSG="${'$'}*"
            elif [ ! -t 0 ]; then
              MSG="${'$'}(cat)"
            else
              echo "Usage: bro-toast <message>  (or pipe via stdin)" >&2
              exit 1
            fi
            RESP="${'$'}(brocu_http POST /api/toast "${'$'}MSG")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            """.trimIndent() + "\n"
        )

        // 6. bro-notification
        writeExecutableScript(
            File(bin, "bro-notification"),
            """
            #!/bin/bash
            $httpHelper
            TITLE="BroCU Terminal"
            CONTENT=""
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                -h|--help) echo "Usage: bro-notification [-t|--title <title>] [-c|--content <text>] [text]"; exit 0 ;;
                -t|--title) TITLE="${'$'}{2:-}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                -c|--content) CONTENT="${'$'}{2:-}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                --id|-i) [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                *) CONTENT="${'$'}*"; break ;;
              esac
            done
            if [ -z "${'$'}CONTENT" ] && [ ! -t 0 ]; then CONTENT="${'$'}(cat)"; fi
            if [ -z "${'$'}CONTENT" ] && [ "${'$'}TITLE" = "BroCU Terminal" ]; then
              echo "Usage: bro-notification [-t|--title <title>] [-c|--content <text>] [text]" >&2
              exit 1
            fi
            RESP="${'$'}(brocu_http POST /api/notification "${'$'}{TITLE}|||${'$'}{CONTENT}")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            """.trimIndent() + "\n"
        )

        // 7. bro-vibrate
        writeExecutableScript(
            File(bin, "bro-vibrate"),
            """
            #!/bin/bash
            $httpHelper
            DUR="250"
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                -h|--help) echo "Usage: bro-vibrate [-d|--duration <ms>] | [ms]  (default 250, range 10..5000)"; exit 0 ;;
                -d|--duration) DUR="${'$'}{2:-250}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                -f|--force) shift ;;
                [0-9]*) DUR="${'$'}1"; shift ;;
                *) shift ;;
              esac
            done
            RESP="${'$'}(brocu_http POST /api/vibrate "${'$'}DUR")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            """.trimIndent() + "\n"
        )

        // 8. bro-battery-status & bro-wifi-connectioninfo
        writeExecutableScript(
            File(bin, "bro-battery-status"),
            """
            #!/bin/bash
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-battery-status  (prints battery JSON)"
              exit 0
            fi
            $httpHelper
            brocu_http GET /api/battery
            echo ""
            """.trimIndent() + "\n"
        )
        writeExecutableScript(
            File(bin, "bro-wifi-connectioninfo"),
            """
            #!/bin/bash
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-wifi-connectioninfo  (prints Wi-Fi IP/RSSI/speed JSON)"
              exit 0
            fi
            $httpHelper
            brocu_http GET /api/wifi
            echo ""
            """.trimIndent() + "\n"
        )

        // 9. bro-share
        writeExecutableScript(
            File(bin, "bro-share"),
            """
            #!/bin/bash
            $httpHelper
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                -h|--help) echo "Usage: bro-share <text-or-file>  (or pipe via stdin)"; exit 0 ;;
                -a|-c|-t) [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                -d) shift ;;
                *) break ;;
              esac
            done
            if [ "${'$'}#" -gt 0 ] && [ -f "${'$'}1" ]; then
              DATA="${'$'}(cat "${'$'}1")"
            elif [ "${'$'}#" -gt 0 ]; then
              DATA="${'$'}*"
            elif [ ! -t 0 ]; then
              DATA="${'$'}(cat)"
            else
              echo "Usage: bro-share <text-or-file>  (or pipe via stdin)" >&2
              exit 1
            fi
            RESP="${'$'}(brocu_http POST /api/share "${'$'}DATA")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            """.trimIndent() + "\n"
        )

        // 10. bro-wake-lock, bro-wake-unlock & bro-boost
        writeExecutableScript(
            File(bin, "bro-wake-lock"),
            """
            #!/bin/bash
            $httpHelper
            case "${'$'}{1:-acquire}" in
              -h|--help) echo "Usage: bro-wake-lock [status]  (holds CPU & Wi-Fi wake lock)"; exit 0 ;;
              status) brocu_http POST /api/wakelock "status"; echo "" ;;
              *) brocu_http POST /api/wakelock "acquire"; echo "" ;;
            esac
            """.trimIndent() + "\n"
        )
        writeExecutableScript(
            File(bin, "bro-wake-unlock"),
            """
            #!/bin/bash
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-wake-unlock  (releases CPU & Wi-Fi wake lock)"
              exit 0
            fi
            $httpHelper
            brocu_http POST /api/wakelock "release"
            echo ""
            """.trimIndent() + "\n"
        )
        writeExecutableScript(
            File(bin, "bro-boost"),
            """
            #!/bin/bash
            $httpHelper
            CORES="${'$'}(nproc 2>/dev/null || echo 4)"
            if [ "${'$'}#" -eq 0 ] || [ "${'$'}1" = "--help" ] || [ "${'$'}1" = "-h" ] || [ "${'$'}1" = "--info" ] || [ "${'$'}1" = "status" ]; then
              WL_STATE="${'$'}(brocu_http GET /api/wakelock 2>/dev/null || echo '{"wakeLockHeld":false}')"
              CPUS_ALLOWED="${'$'}(awk '/^Cpus_allowed_list:/ {print ${'$'}2}' /proc/self/status 2>/dev/null || echo "0-${'$'}((CORES-1))")"
              CGROUP="${'$'}(grep -m1 ':cpuset:' /proc/self/cgroup 2>/dev/null | cut -d: -f3 || echo "/")"
              MEM_LINE="${'$'}(free -h 2>/dev/null | awk 'NR==2 {print ${'$'}2" total, "${'$'}7" avail"}' || echo "unknown")"
              echo "BroCU Compute Boost"
              echo "  CPU Cores    : ${'$'}CORES (allowed: ${'$'}CPUS_ALLOWED, cgroup: ${'$'}CGROUP)"
              echo "  Memory       : ${'$'}MEM_LINE"
              echo "  WakeLock     : ${'$'}WL_STATE"
              echo "  Parallel Env : MAKEFLAGS=-j${'$'}CORES  CMAKE_BUILD_PARALLEL_LEVEL=${'$'}CORES  CARGO_BUILD_JOBS=${'$'}CORES"
              echo "                 OMP_NUM_THREADS=${'$'}CORES  OPENBLAS_NUM_THREADS=${'$'}CORES  MKL_NUM_THREADS=${'$'}CORES"
              echo ""
              echo "Usage: bro-boost <any-command> [args...]"
              echo "  Holds Android CPU/Wi-Fi wake locks + all-core flags while <command> runs, then auto-releases."
              echo ""
              echo "Examples:"
              echo "  bro-boost make                          # C/C++ builds (auto -j${'$'}CORES)"
              echo "  bro-boost cargo build --release         # Rust builds (all cores)"
              echo "  bro-boost python3 train.py              # ML / NumPy / PyTorch (all OpenMP/BLAS threads)"
              echo "  bro-boost ffmpeg -i in.mp4 out.mp4      # Media encoding (no Doze throttling)"
              echo "  bro-boost ./gradlew assembleRelease     # Gradle / JVM builds"
              exit 0
            fi

            WAS_HELD=0
            if brocu_http GET /api/wakelock 2>/dev/null | grep -q '"wakeLockHeld":true'; then
              WAS_HELD=1
            else
              brocu_http POST /api/wakelock "acquire" >/dev/null 2>&1 || true
            fi

            cleanup_boost() {
              if [ "${'$'}WAS_HELD" = "0" ]; then
                brocu_http POST /api/wakelock "release" >/dev/null 2>&1 || true
              fi
            }
            trap cleanup_boost EXIT INT TERM

            export MAKEFLAGS="-j${'$'}CORES"
            export CMAKE_BUILD_PARALLEL_LEVEL="${'$'}CORES"
            export CARGO_BUILD_JOBS="${'$'}CORES"
            export OMP_NUM_THREADS="${'$'}CORES"
            export OPENBLAS_NUM_THREADS="${'$'}CORES"
            export MKL_NUM_THREADS="${'$'}CORES"
            export NUMEXPR_NUM_THREADS="${'$'}CORES"
            if [ -z "${'$'}{GRADLE_OPTS:-}" ]; then
              export GRADLE_OPTS="-Djava.net.preferIPv4Stack=true"
            fi

            "${'$'}@"
            RC=${'$'}?
            exit "${'$'}RC"
            """.trimIndent() + "\n"
        )

        // 10b. bro-gpu & bro-native (Zero-Root Hybrid Native CPU + Vulkan 1.3 GPU)
        writeExecutableScript(
            File(bin, "bro-gpu"),
            """
            #!/bin/bash
            $httpHelper
            _is_int() { case "${'$'}1" in ''|*[!0-9]*) return 1 ;; *) return 0 ;; esac; }
            CMD="${'$'}{1:-info}"
            case "${'$'}CMD" in
              info|status)
                brocu_http GET /api/compute/info
                echo ""
                ;;
              matmul)
                N="${'$'}{2:-1024}"
                IT="${'$'}{3:-5}"
                if ! _is_int "${'$'}N" || ! _is_int "${'$'}IT"; then
                  echo "Usage: bro-gpu matmul [N:64..2048] [iterations:1..50]" >&2
                  exit 1
                fi
                brocu_http POST /api/compute/gpu/matmul "{\"n\":${'$'}N,\"iterations\":${'$'}IT}"
                echo ""
                ;;
              fma)
                TH="${'$'}{2:-262144}"
                IT="${'$'}{3:-2000}"
                if ! _is_int "${'$'}TH" || ! _is_int "${'$'}IT"; then
                  echo "Usage: bro-gpu fma [threads:65536..4194304] [iters:100..50000]" >&2
                  exit 1
                fi
                brocu_http POST /api/compute/gpu/fma "{\"threads\":${'$'}TH,\"iters\":${'$'}IT}"
                echo ""
                ;;
              bench)
                N="${'$'}{2:-1024}"
                if ! _is_int "${'$'}N"; then
                  echo "Usage: bro-gpu bench [N:64..2048]" >&2
                  exit 1
                fi
                echo "=== GPU Hardware ==="
                brocu_http GET /api/compute/info
                echo ""
                echo "=== Vulkan GPU Tiled FP32 Matmul (${'$'}Nx${'$'}N) ==="
                brocu_http POST /api/compute/gpu/matmul "{\"n\":${'$'}N,\"iterations\":5}"
                echo ""
                echo "=== Native Host CPU NEON Matmul (${'$'}Nx${'$'}N) ==="
                brocu_http POST /api/compute/cpu/matmul "{\"n\":${'$'}N,\"iterations\":3}"
                echo ""
                echo "=== Vulkan GPU FP32 FMA Peak Throughput ==="
                brocu_http POST /api/compute/gpu/fma "{\"threads\":262144,\"iters\":2000}"
                echo ""
                ;;
              *)
                echo "Usage: bro-gpu <info | matmul [N] [iters] | fma [threads] [iters] | bench [N]>"
                ;;
            esac
            """.trimIndent() + "\n"
        )

        writeExecutableScript(
            File(bin, "bro-native"),
            """
            #!/bin/bash
            $httpHelper
            _is_int() { case "${'$'}1" in ''|*[!0-9]*) return 1 ;; *) return 0 ;; esac; }
            CMD="${'$'}{1:-info}"
            shift 2>/dev/null || true
            case "${'$'}CMD" in
              info)
                brocu_http GET /api/compute/info
                echo ""
                ;;
              matmul)
                N="${'$'}{1:-1024}"
                TH="${'$'}{2:-${'$'}(nproc 2>/dev/null || echo 8)}"
                IT="${'$'}{3:-3}"
                if ! _is_int "${'$'}N" || ! _is_int "${'$'}TH" || ! _is_int "${'$'}IT"; then
                  echo "Usage: bro-native matmul [N:64..2048] [threads:1..16] [iterations:1..20]" >&2
                  exit 1
                fi
                brocu_http POST /api/compute/cpu/matmul "{\"n\":${'$'}N,\"threads\":${'$'}TH,\"iterations\":${'$'}IT}"
                echo ""
                ;;
              fsbench)
                DIR=""
                HASH_FLAG="false"
                for arg in "${'$'}@"; do
                  if [ "${'$'}arg" = "--hash" ]; then
                    HASH_FLAG="true"
                  elif [ -z "${'$'}DIR" ]; then
                    DIR="${'$'}arg"
                  fi
                done
                [ -z "${'$'}DIR" ] && DIR="/usr/lib"
                ABS_DIR="${'$'}(realpath -m "${'$'}DIR" 2>/dev/null || echo "${'$'}DIR")"
                ESC_DIR="${'$'}{ABS_DIR//\\/\\\\}"
                ESC_DIR="${'$'}{ESC_DIR//\"/\\\"}"
                brocu_http POST /api/compute/fsbench "{\"path\":\"${'$'}ESC_DIR\",\"hash\":${'$'}HASH_FLAG}"
                echo ""
                ;;
              exec)
                if [ "${'$'}#" -eq 0 ]; then
                  echo "Usage: bro-native exec <busybox-cmd> [args...]" >&2
                  exit 1
                fi
                python3 -c 'import json,sys,urllib.request; payload=json.dumps({"cwd":sys.argv[1],"args":sys.argv[2:]}).encode(); req=urllib.request.Request("http://127.0.0.1:14321/api/compute/exec",data=payload,method="POST",headers={"Content-Type":"application/json","X-BroCode-Client":"cli"}); res=json.loads(urllib.request.urlopen(req,timeout=130).read().decode()); sys.stdout.write(res.get("stdout","")); sys.stderr.write(res.get("stderr","")); sys.exit(int(res.get("exitCode",1)))' "${'$'}PWD" "${'$'}@"
                ;;
              *)
                echo "Usage: bro-native <info | matmul [N] [threads] [iters] | fsbench [dir] [--hash] | exec <cmd...>>"
                ;;
            esac
            """.trimIndent() + "\n"
        )

        // 10c. bro-sensor, bro-camera, bro-location & bro-hardware (Dynamic Device Sensors, Camera2 & Location)
        writeExecutableScript(
            File(bin, "bro-sensor"),
            """
            #!/bin/bash
            $httpHelper
            CMD="${'$'}{1:-list}"
            shift 2>/dev/null || true
            case "${'$'}CMD" in
              list|ls)
                if [ "${'$'}{1:-}" = "--json" ]; then
                  brocu_http GET /api/sensors/list
                  echo ""
                else
                  brocu_http GET /api/sensors/list | python3 -c 'import json,sys; d=json.load(sys.stdin); print("Sensors detected: %d  |  Aliases: %s\n" % (d.get("count",0), ", ".join(d.get("standardAliases",[])))); [print("  [%3d] %-26s %-32s (%s, %s)" % (s["type"], s["alias"], s["name"][:32], s["reportingMode"], s.get("unit") or "-")) for s in d.get("sensors",[])]'
                fi
                ;;
              read|get)
                SENSOR="all"
                SAMPLES="1"
                DELAY="ui"
                TIMEOUT="2000"
                JSON_OUT=0
                while [ "${'$'}#" -gt 0 ]; do
                  case "${'$'}1" in
                    --samples|-n) SAMPLES="${'$'}{2:-1}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --delay|-d) DELAY="${'$'}{2:-ui}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --timeout|-t) TIMEOUT="${'$'}{2:-2000}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --json) JSON_OUT=1; shift ;;
                    *) SENSOR="${'$'}1"; shift ;;
                  esac
                done
                QS="${'$'}(python3 -c 'import sys,urllib.parse; print(urllib.parse.urlencode({"type":sys.argv[1],"samples":sys.argv[2],"delay":sys.argv[3],"timeout":sys.argv[4]}))' "${'$'}SENSOR" "${'$'}SAMPLES" "${'$'}DELAY" "${'$'}TIMEOUT")"
                RESP="${'$'}(brocu_http GET "/api/sensors/read?${'$'}QS")"
                if [ "${'$'}JSON_OUT" = "1" ]; then
                  printf '%s\n' "${'$'}RESP"
                else
                  printf '%s' "${'$'}RESP" | python3 -c 'import json,sys; d=json.load(sys.stdin); (print(d.get("error","Failed")) or sys.exit(1)) if not d.get("ok") else None; [print("  %-26s %s %s" % (r["alias"], r["values"], r.get("unit","")) if "values" in r else "  %-26s %d samples (%s)" % (r["alias"], len(r.get("samples",[])), r.get("unit",""))) for r in d.get("readings",[])]; w=d.get("waitingForChange",[]); print("\n  On-change/idle (no event yet): %s" % ", ".join(x["alias"] for x in w)) if w else None'
                fi
                ;;
              stream)
                SENSOR="${'$'}{1:-accelerometer}"
                shift 2>/dev/null || true
                DELAY="ui"
                SAMPLES="0"
                DUR="15"
                while [ "${'$'}#" -gt 0 ]; do
                  case "${'$'}1" in
                    --delay|-d) DELAY="${'$'}{2:-ui}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --samples|-n) SAMPLES="${'$'}{2:-0}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --duration|-t) DUR="${'$'}{2:-15}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    *) shift ;;
                  esac
                done
                QS="${'$'}(python3 -c 'import sys,urllib.parse; print(urllib.parse.urlencode({"type":sys.argv[1],"delay":sys.argv[2],"samples":sys.argv[3],"duration":sys.argv[4]}))' "${'$'}SENSOR" "${'$'}DELAY" "${'$'}SAMPLES" "${'$'}DUR")"
                exec curl -sS --no-buffer "http://127.0.0.1:14321/api/sensors/stream?${'$'}QS"
                ;;
              grant)
                PERM="${'$'}{1:-all}"
                brocu_http POST /api/sensors/request-permission "{\"permission\":\"${'$'}PERM\"}"
                echo ""
                ;;
              *)
                echo "Usage: bro-sensor <list [--json] | read [sensor|all] [-n N] [--delay ui|game|fastest] [--json] | stream <sensor> [-n N] [-t sec] | grant [activity|all]>"
                ;;
            esac
            """.trimIndent() + "\n"
        )

        writeExecutableScript(
            File(bin, "bro-camera"),
            """
            #!/bin/bash
            $httpHelper
            CMD="${'$'}{1:-info}"
            shift 2>/dev/null || true
            case "${'$'}CMD" in
              info|list)
                if [ "${'$'}{1:-}" = "--json" ]; then
                  brocu_http GET /api/camera/info
                  echo ""
                else
                  brocu_http GET /api/camera/info | python3 -c 'import json,sys; d=json.load(sys.stdin); perm="GRANTED" if d.get("cameraPermissionGranted") else "DENIED (run: bro-camera grant)"; print("Camera Permission: %s  |  Cameras detected: %d" % (perm, d.get("count",0))); [print("  [id=%s] facing=%-8s flash=%-5s max=%dx%d level=%s" % (c["id"], c["facing"], c["hasFlash"], c["maxJpegWidth"], c["maxJpegHeight"], c["hardwareLevel"])) for c in d.get("cameras",[])]'
                fi
                ;;
              photo|snap|capture)
                OUT_FILE=""
                CAM_ID=""
                FACING=""
                WIDTH="1280"
                FLASH="off"
                QUALITY="90"
                while [ "${'$'}#" -gt 0 ]; do
                  case "${'$'}1" in
                    --id) CAM_ID="${'$'}{2:-}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --facing) FACING="${'$'}{2:-}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --width|-w) WIDTH="${'$'}{2:-1280}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --flash) FLASH="${'$'}{2:-off}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    --quality|-q) QUALITY="${'$'}{2:-90}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                    *) [ -z "${'$'}OUT_FILE" ] && OUT_FILE="${'$'}1"; shift ;;
                  esac
                done
                [ -z "${'$'}OUT_FILE" ] && OUT_FILE="photo.jpg"
                ABS_OUT="${'$'}(realpath -m "${'$'}OUT_FILE" 2>/dev/null || echo "${'$'}PWD/${'$'}OUT_FILE")"
                PAYLOAD="${'$'}(python3 -c 'import json,sys; d={"out":sys.argv[1],"width":int(sys.argv[4]),"flash":sys.argv[5],"quality":int(sys.argv[6])}; sys.argv[2] and d.update({"id":sys.argv[2]}); sys.argv[3] and d.update({"facing":sys.argv[3]}); print(json.dumps(d))' "${'$'}ABS_OUT" "${'$'}CAM_ID" "${'$'}FACING" "${'$'}WIDTH" "${'$'}FLASH" "${'$'}QUALITY")"
                RESP="${'$'}(brocu_http POST /api/camera/photo "${'$'}PAYLOAD")"
                printf '%s\n' "${'$'}RESP"
                printf '%s' "${'$'}RESP" | grep -q '"ok":true' || exit 1
                ;;
              grant)
                brocu_http POST /api/camera/request-permission ""
                echo ""
                ;;
              *)
                echo "Usage: bro-camera <info [--json] | photo <out.jpg> [--id N | --facing back|front] [--width 1280] [--flash on|off] [--quality 90] | grant>"
                ;;
            esac
            """.trimIndent() + "\n"
        )

        writeExecutableScript(
            File(bin, "bro-location"),
            """
            #!/bin/bash
            $httpHelper
            if [ "${'$'}{1:-}" = "grant" ]; then
              brocu_http POST /api/location/request-permission ""
              echo ""
              exit 0
            fi
            PROVIDER="auto"
            TIMEOUT="8"
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                --provider|-p) PROVIDER="${'$'}{2:-auto}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                --timeout|-t) TIMEOUT="${'$'}{2:-8}"; [ "${'$'}#" -ge 2 ] && shift 2 || shift ;;
                -h|--help) echo "Usage: bro-location [--provider auto|gps|network|fused] [--timeout 8] | grant"; exit 0 ;;
                *) shift ;;
              esac
            done
            brocu_http GET "/api/location?provider=${'$'}PROVIDER&timeout=${'$'}TIMEOUT"
            echo ""
            """.trimIndent() + "\n"
        )

        writeExecutableScript(
            File(bin, "bro-hardware"),
            """
            #!/bin/bash
            $httpHelper
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-hardware [--json]  (full device CPU/GPU/camera/sensor/audio/location summary)"
              exit 0
            fi
            if [ "${'$'}{1:-}" = "--json" ]; then
              brocu_http GET /api/hardware
              echo ""
            else
              brocu_http GET /api/hardware | python3 -c 'import json,sys; d=json.load(sys.stdin); f=d.get("features",{}); p=d.get("permissions",{}); g=d.get("gpu",{}); print("Device      : %s (SoC: %s, Android %s, %s CPUs)" % (d.get("deviceModel"), d.get("socModel"), d.get("androidRelease"), d.get("cpus"))); print("Vulkan GPU  : %s (Vulkan %s, %s MB)" % (g.get("deviceName","N/A"), g.get("apiVersion","-"), g.get("deviceLocalHeapMb",0))); print("Cameras     : %d  [perm: %s]" % (d.get("camerasCount",0), "GRANTED" if p.get("camera") else "DENIED")); print("Sensors     : %d  (%s)" % (d.get("sensorsCount",0), ", ".join(d.get("sensorAliases",[])))); print("Audio       : %d mics, %d speakers  [perm: %s]" % (d.get("audioMicsCount",0), d.get("audioSpeakersCount",0), "GRANTED" if p.get("microphone") else "DENIED")); print("Location    : %s  [perm: %s]" % (", ".join(d.get("locationProviders",[])), "GRANTED" if p.get("location") else "DENIED")); avail=[k for k,v in f.items() if v]; print("HW Features : %s" % ", ".join(avail))'
            fi
            """.trimIndent() + "\n"
        )

        // 11. bro-torch (on | off | toggle | status)
        writeExecutableScript(
            File(bin, "bro-torch"),
            """
            #!/bin/bash
            $httpHelper
            MODE="${'$'}{1:-status}"
            if [ "${'$'}MODE" = "-h" ] || [ "${'$'}MODE" = "--help" ]; then
              echo "Usage: bro-torch <on|off|toggle|status>"
              exit 0
            fi
            RESP="${'$'}(brocu_http POST /api/torch "${'$'}MODE")"
            printf '%s\n' "${'$'}RESP"
            if echo "${'$'}RESP" | grep -q '"ok":true'; then
              exit 0
            else
              exit 1
            fi
            """.trimIndent() + "\n"
        )

        // 12. bro-volume & bro-tts-speak
        writeExecutableScript(
            File(bin, "bro-volume"),
            """
            #!/bin/bash
            $httpHelper
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-volume                                              # list all streams (JSON)"
              echo "       bro-volume <stream>                                     # query one stream"
              echo "       bro-volume [stream] <0..N|50%|+10%|-10%|+2|-2|up|down|mute|max>"
              echo "Streams: music (default), ring, notification, alarm, system, call"
              exit 0
            fi
            if [ "${'$'}#" -eq 0 ]; then
              brocu_http GET /api/volume
            else
              RESP="${'$'}(brocu_http POST /api/volume "${'$'}*")"
              printf '%s\n' "${'$'}RESP"
              echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            fi
            """.trimIndent() + "\n"
        )
        writeExecutableScript(
            File(bin, "bro-tts-speak"),
            """
            #!/bin/bash
            $httpHelper
            if [ "${'$'}{1:-}" = "-h" ] || [ "${'$'}{1:-}" = "--help" ]; then
              echo "Usage: bro-tts-speak <text>  (or pipe via stdin)"
              exit 0
            fi
            if [ "${'$'}#" -gt 0 ]; then
              MSG="${'$'}*"
            elif [ ! -t 0 ]; then
              MSG="${'$'}(cat)"
            else
              echo "Usage: bro-tts-speak <text>  (or pipe via stdin)" >&2
              exit 1
            fi
            RESP="${'$'}(brocu_http POST /api/tts "${'$'}MSG")"
            printf '%s\n' "${'$'}RESP"
            echo "${'$'}RESP" | grep -q '"ok":true' || exit 1
            """.trimIndent() + "\n"
        )

        // 13. Native Android Audio Bridge (bro-audio + pw-record/pw-play + arecord/aplay + parec/paplay + pactl)
        val bridgePort = BroCodeLinuxService.BRIDGE_PORT
        writeExecutableScript(
            File(bin, "bro-audio"),
            """
            #!/usr/bin/env python3
            import json
            import os
            import signal
            import socket
            import struct
            import sys
            import time
            import urllib.parse
            import urllib.request

            BRIDGE_HOST = "127.0.0.1"
            BRIDGE_PORT = $bridgePort
            BASE_URL = f"http://{BRIDGE_HOST}:{BRIDGE_PORT}"


            def api_json(method, path, payload=None):
                data = None
                headers = {}
                if payload is not None:
                    data = json.dumps(payload).encode("utf-8")
                    headers["Content-Type"] = "application/json; charset=utf-8"
                req = urllib.request.Request(BASE_URL + path, data=data, method=method, headers=headers)
                with urllib.request.urlopen(req, timeout=15) as resp:
                    return json.loads(resp.read().decode("utf-8"))


            def norm_format(fmt):
                f = (fmt or "s16le").lower().strip()
                mapping = {
                    "s16": "s16le",
                    "s16_le": "s16le",
                    "s16le": "s16le",
                    "signed-integer": "s16le",
                    "cd": "s16le",
                    "dat": "s16le",
                    "u8": "u8",
                    "s32": "s32le",
                    "s32_le": "s32le",
                    "s32le": "s32le",
                    "f32": "f32le",
                    "f32le": "f32le",
                    "float_le": "f32le",
                    "float32le": "f32le",
                }
                return mapping.get(f, "s16le")


            def bytes_per_sample(fmt):
                if fmt in ("f32le", "s32le"):
                    return 4
                if fmt == "u8":
                    return 1
                return 2


            def make_wav_header(rate, channels, fmt, data_size=0):
                bps = bytes_per_sample(fmt)
                bits = bps * 8
                audio_fmt = 3 if fmt == "f32le" else 1
                byte_rate = rate * channels * bps
                block_align = channels * bps
                return struct.pack(
                    "<4sI4s4sIHHIIHH4sI",
                    b"RIFF",
                    36 + data_size,
                    b"WAVE",
                    b"fmt ",
                    16,
                    audio_fmt,
                    channels,
                    rate,
                    byte_rate,
                    block_align,
                    bits,
                    b"data",
                    data_size,
                )


            def parse_wav_prefix(buf):
                if len(buf) < 44 or buf[0:4] != b"RIFF" or buf[8:12] != b"WAVE":
                    return None
                pos = 12
                rate, channels, fmt = 24000, 1, "s16le"
                while pos + 8 <= len(buf):
                    cid = buf[pos : pos + 4]
                    csize = struct.unpack_from("<I", buf, pos + 4)[0]
                    pos += 8
                    if cid == b"fmt " and pos + 16 <= len(buf):
                        afmt, ch, sr, _br, _ba, bits = struct.unpack_from("<HHIIHH", buf, pos)
                        channels = ch or 1
                        rate = sr or 24000
                        if afmt == 3 and bits == 32:
                            fmt = "f32le"
                        elif bits == 32:
                            fmt = "s32le"
                        elif bits == 8:
                            fmt = "u8"
                        else:
                            fmt = "s16le"
                    elif cid == b"data":
                        return (rate, channels, fmt, buf[pos:])
                    pos += csize + (csize & 1)
                return None


            def open_http_stream(method, path):
                s = socket.create_connection((BRIDGE_HOST, BRIDGE_PORT), timeout=10)
                s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                s.settimeout(None)
                req = (
                    f"{method} {path} HTTP/1.1\r\n"
                    f"Host: {BRIDGE_HOST}:{BRIDGE_PORT}\r\n"
                    f"Connection: close\r\n\r\n"
                ).encode("utf-8")
                s.sendall(req)
                return s


            def read_http_headers(sock):
                buf = b""
                while b"\r\n\r\n" not in buf:
                    chunk = sock.recv(1024)
                    if not chunk:
                        break
                    buf += chunk
                    if len(buf) > 32768:
                        break
                if b"\r\n\r\n" in buf:
                    hdr, rest = buf.split(b"\r\n\r\n", 1)
                else:
                    hdr, rest = buf, b""
                lines = hdr.decode("utf-8", errors="replace").split("\r\n")
                status = 0
                if lines and len(lines[0].split(" ")) >= 2:
                    try:
                        status = int(lines[0].split(" ")[1])
                    except ValueError:
                        status = 0
                return status, rest


            def do_record(rate, channels, fmt, device, out_path, raw_mode, duration_sec):
                stop_flag = [False]

                def handle_sig(_signum, _frame):
                    stop_flag[0] = True

                signal.signal(signal.SIGINT, handle_sig)
                signal.signal(signal.SIGTERM, handle_sig)
                if hasattr(signal, "SIGPIPE"):
                    signal.signal(signal.SIGPIPE, signal.SIG_DFL)

                qs = urllib.parse.urlencode(
                    {
                        "rate": str(rate),
                        "channels": str(channels),
                        "format": fmt,
                        "device": device or "",
                    }
                )
                sock = open_http_stream("GET", f"/api/audio/record?{qs}")
                status, first_bytes = read_http_headers(sock)
                if status != 200:
                    err_data = first_bytes
                    try:
                        while True:
                            c = sock.recv(4096)
                            if not c:
                                break
                            err_data += c
                    except Exception:
                        pass
                    sock.close()
                    sys.stderr.write(f"bro-audio record error ({status}): {err_data.decode('utf-8', errors='replace').strip()}\n")
                    return 1

                to_stdout = (not out_path) or (out_path == "-")
                write_wav = (not to_stdout) and (not raw_mode)
                out_fp = None
                out_fd = 1
                if not to_stdout:
                    out_fp = open(out_path, "wb")
                    if write_wav:
                        out_fp.write(make_wav_header(rate, channels, fmt, 0))
                    out_fd = out_fp.fileno()

                total = 0
                deadline = (time.monotonic() + duration_sec) if duration_sec and duration_sec > 0 else None

                def emit(data):
                    nonlocal total
                    if not data:
                        return True
                    if out_fp is not None:
                        out_fp.write(data)
                        total += len(data)
                        return True
                    view = memoryview(data)
                    written = 0
                    while written < len(data):
                        n = os.write(out_fd, view[written:])
                        if n <= 0:
                            return False
                        written += n
                    total += written
                    return True

                try:
                    if first_bytes and not emit(first_bytes):
                        return 0
                    while not stop_flag[0]:
                        if deadline is not None and time.monotonic() >= deadline:
                            break
                        chunk = sock.recv(4096)
                        if not chunk:
                            break
                        if not emit(chunk):
                            break
                except (BrokenPipeError, KeyboardInterrupt):
                    pass
                finally:
                    try:
                        sock.close()
                    except Exception:
                        pass
                    if out_fp is not None:
                        if write_wav:
                            try:
                                out_fp.seek(0)
                                out_fp.write(make_wav_header(rate, channels, fmt, total))
                            except Exception:
                                pass
                        out_fp.close()
                return 0


            def do_play(rate, channels, fmt, volume, device, in_path, raw_mode):
                from_stdin = (not in_path) or (in_path == "-")
                in_fp = None
                if from_stdin:
                    in_fd = 0
                else:
                    in_fp = open(in_path, "rb")
                    in_fd = in_fp.fileno()

                prefix = b""
                if not raw_mode:
                    # Peek initial bytes to auto-detect WAV header
                    try:
                        chunk = os.read(in_fd, 4096)
                        if chunk:
                            wav = parse_wav_prefix(chunk)
                            if wav is not None:
                                rate, channels, fmt, prefix = wav
                            else:
                                prefix = chunk
                    except Exception:
                        pass

                qs = urllib.parse.urlencode(
                    {
                        "rate": str(rate),
                        "channels": str(channels),
                        "format": fmt,
                        "volume": f"{volume:.3f}",
                        "device": device or "",
                    }
                )
                sock = open_http_stream("POST", f"/api/audio/play?{qs}")
                try:
                    if prefix:
                        sock.sendall(prefix)
                    while True:
                        chunk = os.read(in_fd, 4096)
                        if not chunk:
                            break
                        sock.sendall(chunk)
                    try:
                        sock.shutdown(socket.SHUT_WR)
                    except Exception:
                        pass
                    # Wait for Android AudioTrack to finish draining
                    while True:
                        resp = sock.recv(1024)
                        if not resp:
                            break
                except (BrokenPipeError, KeyboardInterrupt):
                    pass
                finally:
                    try:
                        sock.close()
                    except Exception:
                        pass
                    if in_fp is not None:
                        in_fp.close()
                return 0


            def print_devices(kind="all", style="pretty"):
                info = api_json("GET", "/api/audio/devices")
                inputs = info.get("inputs", [])
                outputs = info.get("outputs", [])
                if style == "pipewire":
                    items = inputs if kind == "input" else outputs
                    print("Available targets (\"*\" denotes default):")
                    eff = info.get("effectiveMicId" if kind == "input" else "effectiveSpeakerId")
                    for d in items:
                        mark = "*" if d.get("id") == eff else " "
                        print(f"\t{mark} {d['id']}: {d['name']} ({d['typeLabel']})")
                    return 0
                if style == "alsa":
                    items = inputs if kind == "input" else outputs
                    title = "CAPTURE" if kind == "input" else "PLAYBACK"
                    print(f"**** List of {title} Hardware Devices ****")
                    for idx, d in enumerate(items):
                        print(f"card {idx}: BroAndroid [Android Audio], device {d['id']}: {d['name']} [{d['typeLabel']}]")
                    return 0
                if style == "alsa-pcm":
                    items = inputs if kind == "input" else outputs
                    print("default\n    Android Audio Default")
                    for d in items:
                        print(f"android:{d['id']}\n    {d['name']} ({d['typeLabel']})")
                    return 0
                if style == "pactl-short":
                    items = inputs if kind == "input" else outputs
                    for d in items:
                        safe = f"android_{d['direction']}_{d['id']}"
                        print(f"{d['id']}\t{safe}\tmodule-android-audio\ts16le 1ch 16000Hz\tRUNNING")
                    return 0
                if style == "pactl-long":
                    items = inputs if kind == "input" else outputs
                    label = "Source" if kind == "input" else "Sink"
                    for d in items:
                        safe = f"android_{d['direction']}_{d['id']}"
                        print(f"{label} #{d['id']}")
                        print(f"\tState: RUNNING")
                        print(f"\tName: {safe}")
                        print(f"\tDescription: {d['name']}")
                        print(f"\tSample Specification: s16le 1ch 16000Hz")
                    return 0

                # Pretty output for bro-audio
                perm = "GRANTED" if info.get("micPermissionGranted") else "DENIED (run 'bro-audio grant')"
                print(f"Microphone Permission: {perm}")
                bt_comm = "ACTIVE" if info.get("bluetoothCommunicationActive") else "inactive"
                live_mic = info.get("activeRoutedMic") or "idle"
                live_spk = info.get("activeRoutedSpeaker") or "idle"
                print(f"Live Hardware Routing: mic={live_mic} | speaker={live_spk} | bt-duplex={bt_comm}")
                print(f"\nMicrophones ({len(inputs)} detected) [active: {info.get('effectiveMicName') or 'None'}]:")
                for d in inputs:
                    star = "*" if d.get("id") == info.get("effectiveMicId") else " "
                    rates = ",".join(str(r) for r in d.get("sampleRates", [])) or "any"
                    print(f"  {star} [{d['id']}] {d['name']}  (rates: {rates})")
                print(f"\nSpeakers / Outputs ({len(outputs)} detected) [active: {info.get('effectiveSpeakerName') or 'None'}]:")
                for d in outputs:
                    star = "*" if d.get("id") == info.get("effectiveSpeakerId") else " "
                    rates = ",".join(str(r) for r in d.get("sampleRates", [])) or "any"
                    print(f"  {star} [{d['id']}] {d['name']}  (rates: {rates})")
                return 0


            def parse_pw_args(args, is_record):
                rate = 16000 if is_record else 24000
                channels = 1
                fmt = "s16le"
                raw_mode = False
                device = None
                volume = 1.0
                target_file = None
                i = 0
                while i < len(args):
                    a = args[i]
                    if a in ("-h", "--help"):
                        print("pw-record / pw-play (BroCode Android Audio Bridge)")
                        return ("exit", 0)
                    if a == "--version":
                        print("pw-cat 1.2.0 (BroCode Android Audio Bridge)")
                        return ("exit", 0)
                    if a == "--list-targets":
                        return ("list", "input" if is_record else "output")
                    if a == "--raw":
                        raw_mode = True
                    elif a.startswith("--rate="):
                        rate = int(a.split("=", 1)[1])
                    elif a == "--rate" and i + 1 < len(args):
                        i += 1
                        rate = int(args[i])
                    elif a.startswith("--channels="):
                        channels = int(a.split("=", 1)[1])
                    elif a == "--channels" and i + 1 < len(args):
                        i += 1
                        channels = int(args[i])
                    elif a.startswith("--format="):
                        fmt = norm_format(a.split("=", 1)[1])
                    elif a == "--format" and i + 1 < len(args):
                        i += 1
                        fmt = norm_format(args[i])
                    elif a.startswith("--target="):
                        device = a.split("=", 1)[1]
                    elif a == "--target" and i + 1 < len(args):
                        i += 1
                        device = args[i]
                    elif a.startswith("--volume="):
                        volume = float(a.split("=", 1)[1])
                    elif a == "--volume" and i + 1 < len(args):
                        i += 1
                        volume = float(args[i])
                    elif a in ("--latency", "--media-type", "--media-category", "--media-role", "--channel-map", "-R", "--remote", "-q", "--quality", "-P", "--properties") and i + 1 < len(args):
                        i += 1
                    elif a.startswith("--") or a in ("-v", "--verbose", "-p", "--playback", "-r", "--record"):
                        pass
                    else:
                        target_file = a
                    i += 1
                return ("run", (rate, channels, fmt, volume, device, target_file, raw_mode, None))


            def parse_alsa_args(args, is_record):
                rate = 16000 if is_record else 24000
                channels = 1
                fmt = "s16le"
                raw_mode = False
                device = None
                duration = None
                target_file = None
                i = 0
                while i < len(args):
                    a = args[i]
                    if a in ("-h", "--help"):
                        print("arecord / aplay (BroCode Android Audio Bridge)")
                        return ("exit", 0)
                    if a == "--version":
                        print("aplay/arecord 1.2.11 (BroCode Android Audio Bridge)")
                        return ("exit", 0)
                    if a in ("-l", "--list-devices"):
                        return ("list-alsa", "input" if is_record else "output")
                    if a in ("-L", "--list-pcms"):
                        return ("list-alsa-pcm", "input" if is_record else "output")
                    if a in ("-f", "--format") and i + 1 < len(args):
                        i += 1
                        v = args[i]
                        if v.lower() == "cd":
                            rate, channels, fmt = 44100, 2, "s16le"
                        elif v.lower() == "dat":
                            rate, channels, fmt = 48000, 2, "s16le"
                        else:
                            fmt = norm_format(v)
                    elif a.startswith("--format="):
                        fmt = norm_format(a.split("=", 1)[1])
                    elif a in ("-r", "--rate") and i + 1 < len(args):
                        i += 1
                        rate = int(args[i])
                    elif a.startswith("--rate="):
                        rate = int(a.split("=", 1)[1])
                    elif a in ("-c", "--channels") and i + 1 < len(args):
                        i += 1
                        channels = int(args[i])
                    elif a.startswith("--channels="):
                        channels = int(a.split("=", 1)[1])
                    elif a in ("-t", "--file-type") and i + 1 < len(args):
                        i += 1
                        raw_mode = args[i].lower() == "raw"
                    elif a.startswith("--file-type="):
                        raw_mode = a.split("=", 1)[1].lower() == "raw"
                    elif a in ("-D", "--device") and i + 1 < len(args):
                        i += 1
                        device = args[i]
                    elif a.startswith("--device="):
                        device = a.split("=", 1)[1]
                    elif a in ("-d", "--duration") and i + 1 < len(args):
                        i += 1
                        duration = float(args[i])
                    elif a.startswith("--duration="):
                        duration = float(a.split("=", 1)[1])
                    elif a in ("-q", "--quiet", "-N", "--nonblock", "-v", "--verbose"):
                        pass
                    elif a in ("-B", "--buffer-time", "-F", "--period-time", "--buffer-size", "--period-size") and i + 1 < len(args):
                        i += 1
                    elif a.startswith("-") and a != "-":
                        pass
                    else:
                        target_file = a
                    i += 1
                return ("run", (rate, channels, fmt, 1.0, device, target_file, raw_mode, duration))


            def parse_pa_args(args, is_record):
                rate = 16000 if is_record else 24000
                channels = 1
                fmt = "s16le"
                raw_mode = True if is_record else False
                device = None
                volume = 1.0
                target_file = None
                i = 0
                while i < len(args):
                    a = args[i]
                    if a in ("-h", "--help"):
                        print("parec / paplay (BroCode Android Audio Bridge)")
                        return ("exit", 0)
                    if a == "--raw":
                        raw_mode = True
                    elif a.startswith("--rate="):
                        rate = int(a.split("=", 1)[1])
                    elif a == "--rate" and i + 1 < len(args):
                        i += 1
                        rate = int(args[i])
                    elif a.startswith("--channels="):
                        channels = int(a.split("=", 1)[1])
                    elif a == "--channels" and i + 1 < len(args):
                        i += 1
                        channels = int(args[i])
                    elif a.startswith("--format="):
                        fmt = norm_format(a.split("=", 1)[1])
                    elif a == "--format" and i + 1 < len(args):
                        i += 1
                        fmt = norm_format(args[i])
                    elif a.startswith("--device="):
                        device = a.split("=", 1)[1]
                    elif a in ("-d", "--device") and i + 1 < len(args):
                        i += 1
                        device = args[i]
                    elif a.startswith("--volume="):
                        v = float(a.split("=", 1)[1])
                        volume = v / 65536.0 if v > 1.0 else v
                    elif a.startswith("-") and a != "-":
                        pass
                    else:
                        target_file = a
                    i += 1
                return ("run", (rate, channels, fmt, volume, device, target_file, raw_mode, None))


            def handle_pactl(args):
                if not args or args[0] == "info":
                    info = api_json("GET", "/api/audio/devices")
                    print("Server Name: BroCode Android Audio Bridge (PulseAudio-compatible)")
                    print(f"Default Sink: android_output_{info.get('effectiveSpeakerId') or 0}")
                    print(f"Default Source: android_input_{info.get('effectiveMicId') or 0}")
                    return 0
                if args[0] == "list":
                    short = "short" in args
                    if "sources" in args:
                        return print_devices("input", "pactl-short" if short else "pactl-long")
                    if "sinks" in args:
                        return print_devices("output", "pactl-short" if short else "pactl-long")
                    print_devices("input", "pactl-short" if short else "pactl-long")
                    return print_devices("output", "pactl-short" if short else "pactl-long")
                if args[0] == "set-default-source" and len(args) > 1:
                    val = args[1].replace("android_input_", "")
                    api_json("POST", "/api/audio/select", {"micId": None if val in ("auto", "default", "0") else int(val)})
                    return 0
                if args[0] == "set-default-sink" and len(args) > 1:
                    val = args[1].replace("android_output_", "")
                    api_json("POST", "/api/audio/select", {"speakerId": None if val in ("auto", "default", "0") else int(val)})
                    return 0
                return print_devices("all", "pretty")


            def do_test_mic(args):
                import math
                duration_sec = 3.0
                playback = False
                device = None
                i = 0
                while i < len(args):
                    a = args[i]
                    if a in ("-h", "--help"):
                        print("Usage: bro-audio test-mic [seconds] [--playback|-p] [--device <id>]")
                        print("  Records from the active Android microphone with a live terminal VU meter (default: 3s).")
                        return 0
                    elif a in ("--playback", "-p"):
                        playback = True
                    elif a in ("--device", "-d") and i + 1 < len(args):
                        i += 1
                        device = args[i]
                    else:
                        try:
                            duration_sec = max(0.5, min(30.0, float(a)))
                        except ValueError:
                            pass
                    i += 1

                info = api_json("GET", "/api/audio/devices")
                if not info.get("micPermissionGranted", False):
                    sys.stderr.write("Microphone permission is denied. Run: bro-audio grant\n")
                    return 1

                rate = 16000
                qs = urllib.parse.urlencode({"rate": str(rate), "channels": "1", "format": "s16le", "device": device or ""})
                sock = open_http_stream("GET", f"/api/audio/record?{qs}")
                status, first_bytes = read_http_headers(sock)
                if status != 200:
                    sock.close()
                    sys.stderr.write(f"bro-audio test-mic failed (HTTP {status})\n")
                    return 1

                is_tty = sys.stdout.isatty()
                recorded = bytearray() if playback else None
                routed_mic = info.get("effectiveMicName") or "Default Mic"
                checked_route = False
                max_rms = 0.0
                max_peak = 0
                total_samples = 0
                sum_sq_total = 0.0
                pending = bytearray()
                start_t = time.monotonic()
                deadline = start_t + duration_sec
                print(f"Testing microphone ({duration_sec:.1f}s) — speak now... [target: {routed_mic}]")

                def process_bytes(data):
                    nonlocal max_rms, max_peak, total_samples, sum_sq_total, checked_route, routed_mic
                    if not data:
                        return
                    if recorded is not None:
                        recorded.extend(data)
                    pending.extend(data)
                    even_len = len(pending) & ~1
                    if even_len < 2560:  # ~80ms window
                        return
                    block = bytes(pending[:even_len])
                    del pending[:even_len]
                    n = even_len // 2
                    samples = struct.unpack(f"<{n}h", block)
                    ss = 0.0
                    pk = 0
                    for s in samples:
                        a_s = -s if s < 0 else s
                        if a_s > pk:
                            pk = a_s
                        ss += s * s
                    rms = math.sqrt(ss / n)
                    if rms > max_rms:
                        max_rms = rms
                    if pk > max_peak:
                        max_peak = pk
                    total_samples += n
                    sum_sq_total += ss
                    if not checked_route and (time.monotonic() - start_t) >= 0.25:
                        checked_route = True
                        try:
                            live = api_json("GET", "/api/audio/devices")
                            if live.get("activeRoutedMic"):
                                routed_mic = live["activeRoutedMic"]
                        except Exception:
                            pass
                    if is_tty:
                        lvl = min(1.0, rms / 6000.0)
                        filled = int(round(lvl * 24))
                        bar = "#" * filled + "-" * (24 - filled)
                        elapsed = min(duration_sec, time.monotonic() - start_t)
                        sys.stdout.write(f"\r  [{bar}] rms={int(rms):5d} peak={pk:5d}  ({elapsed:.1f}s/{duration_sec:.1f}s)")
                        sys.stdout.flush()

                try:
                    if first_bytes:
                        process_bytes(first_bytes)
                    while time.monotonic() < deadline:
                        chunk = sock.recv(4096)
                        if not chunk:
                            break
                        process_bytes(chunk)
                except KeyboardInterrupt:
                    pass
                finally:
                    try:
                        sock.close()
                    except Exception:
                        pass

                if is_tty:
                    sys.stdout.write("\n")
                avg_rms = math.sqrt(sum_sq_total / total_samples) if total_samples > 0 else 0.0
                verdict = "OK (live mic signal detected)" if max_peak >= 150 else "LOW/SILENT (speak louder or switch mic with 'bro-audio mic <id>')"
                print(f"Mic routed : {routed_mic}")
                print(f"Captured   : {total_samples / rate:.2f}s ({total_samples} samples @ {rate}Hz)")
                print(f"Level      : avg_rms={int(avg_rms)}  max_rms={int(max_rms)}  peak={max_peak}  -> {verdict}")

                if playback and recorded:
                    print("Playing back recorded clip on active speaker...")
                    p_qs = urllib.parse.urlencode({"rate": str(rate), "channels": "1", "format": "s16le", "volume": "1.0", "device": ""})
                    psock = open_http_stream("POST", f"/api/audio/play?{p_qs}")
                    try:
                        psock.sendall(bytes(recorded))
                        try:
                            psock.shutdown(socket.SHUT_WR)
                        except Exception:
                            pass
                        while psock.recv(1024):
                            pass
                    finally:
                        psock.close()
                return 0


            def main():
                prog = os.path.basename(sys.argv[0])
                args = sys.argv[1:]

                if prog == "pactl":
                    return handle_pactl(args)

                if prog in ("pw-record", "pw-play"):
                    is_rec = prog == "pw-record"
                    action, payload = parse_pw_args(args, is_rec)
                    if action == "exit":
                        return payload
                    if action == "list":
                        return print_devices(payload, "pipewire")
                    rate, ch, fmt, vol, dev, fpath, raw_m, dur = payload
                    return do_record(rate, ch, fmt, dev, fpath, raw_m, dur) if is_rec else do_play(rate, ch, fmt, vol, dev, fpath, raw_m)

                if prog in ("arecord", "aplay"):
                    is_rec = prog == "arecord"
                    action, payload = parse_alsa_args(args, is_rec)
                    if action == "exit":
                        return payload
                    if action == "list-alsa":
                        return print_devices(payload, "alsa")
                    if action == "list-alsa-pcm":
                        return print_devices(payload, "alsa-pcm")
                    rate, ch, fmt, vol, dev, fpath, raw_m, dur = payload
                    return do_record(rate, ch, fmt, dev, fpath, raw_m, dur) if is_rec else do_play(rate, ch, fmt, vol, dev, fpath, raw_m)

                if prog in ("parec", "paplay"):
                    is_rec = prog == "parec"
                    action, payload = parse_pa_args(args, is_rec)
                    if action == "exit":
                        return payload
                    rate, ch, fmt, vol, dev, fpath, raw_m, dur = payload
                    return do_record(rate, ch, fmt, dev, fpath, raw_m, dur) if is_rec else do_play(rate, ch, fmt, vol, dev, fpath, raw_m)

                # Direct 'bro-audio' CLI
                cmd = args[0] if args else "devices"
                if cmd in ("devices", "list", "status"):
                    return print_devices("all", "pretty")
                if cmd == "mic" and len(args) > 1:
                    val = args[1]
                    mic_id = None if val.lower() in ("auto", "default", "0") else int(val)
                    api_json("POST", "/api/audio/select", {"micId": mic_id})
                    return print_devices("all", "pretty")
                if cmd == "speaker" and len(args) > 1:
                    val = args[1]
                    spk_id = None if val.lower() in ("auto", "default", "0") else int(val)
                    api_json("POST", "/api/audio/select", {"speakerId": spk_id})
                    return print_devices("all", "pretty")
                if cmd == "test":
                    spk = args[1] if len(args) > 1 else ""
                    res = api_json("POST", "/api/audio/test", {"speaker": spk})
                    print(f"Played test chime on: {res.get('speaker', 'default')}")
                    return 0
                if cmd in ("test-mic", "testmic", "mic-test"):
                    return do_test_mic(args[1:])
                if cmd == "grant":
                    res = api_json("POST", "/api/audio/request-permission", {})
                    if res.get("micPermissionGranted"):
                        print("Microphone permission is already granted.")
                    else:
                        print("Requested Android Microphone permission — approve the prompt on screen.")
                    return 0

                print("Usage: bro-audio <devices|mic <id|auto>|speaker <id|auto>|test [id]|test-mic [sec] [--playback]|grant>")
                return 0


            if __name__ == "__main__":
                sys.exit(main())
            """.trimIndent() + "\n"
        )
        for (audioCmd in listOf("pw-record", "pw-play", "arecord", "aplay", "parec", "paplay", "pactl")) {
            forceSymlink("bro-audio", File(bin, audioCmd))
        }

        // Persistent tab PTY broker: Android tab owns the shell so PC clients can disconnect & re-attach anytime
        writeExecutableScript(
            File(bin, "bro-tab-broker"),
            """
            #!/usr/bin/env python3
            import fcntl
            import json
            import os
            import pty
            import re
            import secrets
            import select
            import signal
            import socket
            import struct
            import sys
            import termios
            import threading
            import time
            import tty
            import urllib.request

            BRIDGE = "http://127.0.0.1:${BroCodeLinuxService.BRIDGE_PORT}"

            def exec_plain_shell():
                os.execv("/bin/bash", ["/bin/bash", "-l"])

            if not sys.stdin.isatty():
                exec_plain_shell()

            tab_id_raw = os.environ.get("BROCODE_TAB_ID", "").strip()
            try:
                tab_id = int(tab_id_raw)
            except ValueError:
                tab_id = 0

            if tab_id <= 0:
                exec_plain_shell()

            # Strip automatic terminal query replies from remote PC side so Android's TerminalView
            # answers DSR/DA/Kitty/OSC queries cleanly once without leaking garbage into the shell.
            _TERM_REPLY_RE = re.compile(
                rb"\x1b\[\d+;\d+R"
                rb"|\x1b\[[?>=][\d;]*c"
                rb"|\x1b\[\?[\d;]*u"
                rb"|\x1b\[\?[\d;]*\${'$'}y"
                rb"|\x1b\](?:10|11|12);[^\x07\x1b]*(?:\x07|\x1b\\)"
            )

            token = secrets.token_hex(16)
            srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            srv.bind(("127.0.0.1", 0))
            port = srv.getsockname()[1]
            srv.listen(4)
            srv.setblocking(False)

            def register_tab():
                payload = json.dumps({"tabId": tab_id, "port": port, "token": token}).encode("utf-8")
                for _ in range(25):
                    try:
                        req = urllib.request.Request(
                            f"{BRIDGE}/api/tabs/register",
                            data=payload,
                            method="POST",
                            headers={"Content-Type": "application/json", "X-BroCode-Client": "cli"},
                        )
                        with urllib.request.urlopen(req, timeout=2.0) as r:
                            if r.status == 200:
                                return
                    except Exception:
                        pass
                    time.sleep(0.25)

            threading.Thread(target=register_tab, daemon=True).start()

            pid, master_fd = pty.fork()
            if pid == 0:
                srv.close()
                os.execv("/bin/bash", ["/bin/bash", "-l"])

            remote_winsz = None
            remote_sock = None
            pending_sock = None
            auth_buf = b""
            remote_out_buf = bytearray()
            backlog = bytearray()
            MAX_BACKLOG = 32768
            MAX_OUT_BUF = 262144
            stop_requested = False
            initial_ppid = os.getppid()

            def get_phone_winsz():
                try:
                    ws = fcntl.ioctl(0, termios.TIOCGWINSZ, b"\x00" * 8)
                    r, c, _, _ = struct.unpack("HHHH", ws)
                    if r > 0 and c > 0:
                        return (r, c)
                except Exception:
                    pass
                return (24, 80)

            def sync_winsz(_signum=None, _frame=None, force_redraw=False):
                try:
                    pr, pc = get_phone_winsz()
                    if remote_sock is not None and remote_winsz is not None:
                        rr, rc = remote_winsz
                        eff_r = max(10, min(pr, rr))
                        eff_c = max(40, min(pc, rc))
                    else:
                        eff_r, eff_c = pr, pc
                    if force_redraw and eff_c > 40:
                        fcntl.ioctl(master_fd, termios.TIOCSWINSZ, struct.pack("HHHH", eff_r, eff_c - 1, 0, 0))
                    fcntl.ioctl(master_fd, termios.TIOCSWINSZ, struct.pack("HHHH", eff_r, eff_c, 0, 0))
                except Exception:
                    pass

            def on_term_signal(_signum=None, _frame=None):
                global stop_requested
                stop_requested = True

            sync_winsz()
            signal.signal(signal.SIGWINCH, sync_winsz)
            signal.signal(signal.SIGTERM, on_term_signal)
            signal.signal(signal.SIGHUP, on_term_signal)

            old_tty = None
            try:
                old_tty = termios.tcgetattr(0)
                tty.setraw(0)
            except Exception:
                old_tty = None

            def write_all(fd, data):
                view = memoryview(data)
                while view:
                    try:
                        n = os.write(fd, view)
                        if n <= 0:
                            break
                        view = view[n:]
                    except InterruptedError:
                        continue

            def append_backlog(chunk):
                if not chunk:
                    return
                backlog.extend(chunk)
                if len(backlog) > MAX_BACKLOG:
                    overflow = len(backlog) - MAX_BACKLOG
                    nl = backlog.find(b"\n", overflow)
                    if nl != -1 and nl < len(backlog) - 1:
                        del backlog[: nl + 1]
                    else:
                        del backlog[:overflow]

            def drop_pending():
                global pending_sock, auth_buf
                if pending_sock is not None:
                    try:
                        pending_sock.close()
                    except Exception:
                        pass
                pending_sock = None
                auth_buf = b""

            def drop_remote():
                global remote_sock, remote_winsz
                if remote_sock is not None:
                    try:
                        remote_sock.close()
                    except Exception:
                        pass
                remote_sock = None
                remote_winsz = None
                remote_out_buf.clear()
                # Restore full phone dimensions when PC disconnects
                sync_winsz()

            def enqueue_remote(chunk):
                if remote_sock is None or not chunk:
                    return
                if len(remote_out_buf) + len(chunk) > MAX_OUT_BUF:
                    overflow = (len(remote_out_buf) + len(chunk)) - MAX_OUT_BUF
                    del remote_out_buf[:overflow]
                remote_out_buf.extend(chunk)

            try:
                while not stop_requested:
                    if initial_ppid > 1 and os.getppid() != initial_ppid:
                        break
                    watch = [0, master_fd, srv]
                    wwatch = []
                    if remote_sock is not None:
                        watch.append(remote_sock)
                        if remote_out_buf:
                            wwatch.append(remote_sock)
                    if pending_sock is not None:
                        watch.append(pending_sock)
                    try:
                        rlist, wlist, _ = select.select(watch, wwatch, [], 0.5)
                    except InterruptedError:
                        continue

                    if remote_sock is not None and remote_sock in wlist and remote_out_buf:
                        try:
                            sent = remote_sock.send(remote_out_buf[:16384])
                            if sent > 0:
                                del remote_out_buf[:sent]
                        except BlockingIOError:
                            pass
                        except OSError:
                            drop_remote()

                    if srv in rlist:
                        try:
                            conn, _ = srv.accept()
                            conn.setblocking(False)
                            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                            drop_pending()
                            pending_sock = conn
                            auth_buf = b""
                        except OSError:
                            pass

                    if master_fd in rlist:
                        try:
                            data = os.read(master_fd, 4096)
                        except OSError:
                            break
                        if not data:
                            break
                        try:
                            write_all(1, data)
                        except OSError:
                            break
                        append_backlog(data)
                        if remote_sock is not None:
                            enqueue_remote(data)
                            try:
                                sent = remote_sock.send(remote_out_buf[:16384])
                                if sent > 0:
                                    del remote_out_buf[:sent]
                            except BlockingIOError:
                                pass
                            except OSError:
                                drop_remote()

                    if 0 in rlist:
                        try:
                            data = os.read(0, 4096)
                        except OSError:
                            break
                        if not data:
                            break
                        try:
                            write_all(master_fd, data)
                        except OSError:
                            break

                    if pending_sock is not None and pending_sock in rlist:
                        try:
                            data = pending_sock.recv(4096)
                        except BlockingIOError:
                            data = None
                        except OSError:
                            drop_pending()
                            data = None
                        if data is not None:
                            if len(data) == 0:
                                drop_pending()
                            else:
                                auth_buf += data
                                if b"\n" in auth_buf:
                                    line, rest = auth_buf.split(b"\n", 1)
                                    parts = line.decode("utf-8", "replace").strip().split()
                                    if len(parts) >= 2 and parts[0] == "CLOSE" and parts[1] == token:
                                        drop_pending()
                                        drop_remote()
                                        stop_requested = True
                                        break
                                    elif len(parts) >= 2 and parts[0] == "AUTH" and parts[1] == token:
                                        drop_remote()
                                        remote_sock = pending_sock
                                        pending_sock = None
                                        auth_buf = b""
                                        if len(parts) >= 4 and parts[2].isdigit() and parts[3].isdigit():
                                            remote_winsz = (int(parts[2]), int(parts[3]))
                                        enqueue_remote(b"OK\n")
                                        if backlog:
                                            enqueue_remote(bytes(backlog))
                                        sync_winsz(force_redraw=bool(backlog))
                                        if rest:
                                            filtered = _TERM_REPLY_RE.sub(b"", rest)
                                            if filtered:
                                                try:
                                                    write_all(master_fd, filtered)
                                                except OSError:
                                                    break
                                        continue
                                    elif (
                                        len(parts) == 4
                                        and parts[0] == "RESIZE"
                                        and parts[1] == token
                                        and parts[2].isdigit()
                                        and parts[3].isdigit()
                                    ):
                                        remote_winsz = (int(parts[2]), int(parts[3]))
                                        sync_winsz()
                                        try:
                                            pending_sock.sendall(b"OK\n")
                                        except OSError:
                                            pass
                                        drop_pending()
                                    else:
                                        drop_pending()
                                elif len(auth_buf) > 256:
                                    drop_pending()

                    if remote_sock is not None and remote_sock in rlist:
                        try:
                            data = remote_sock.recv(4096)
                        except BlockingIOError:
                            data = None
                        except OSError:
                            drop_remote()
                            data = None
                        if data is None:
                            continue
                        if len(data) == 0:
                            # PC disconnected — keep Android tab and shell alive!
                            drop_remote()
                            continue
                        filtered = _TERM_REPLY_RE.sub(b"", data)
                        if filtered:
                            try:
                                write_all(master_fd, filtered)
                            except OSError:
                                break
            finally:
                if old_tty is not None:
                    try:
                        termios.tcsetattr(0, termios.TCSADRAIN, old_tty)
                    except Exception:
                        pass
                drop_pending()
                drop_remote()
                try:
                    srv.close()
                except Exception:
                    pass
                try:
                    os.close(master_fd)
                except Exception:
                    pass
                try:
                    os.kill(pid, signal.SIGHUP)
                except Exception:
                    pass
                try:
                    os.waitpid(pid, 0)
                except Exception:
                    pass
            """.trimIndent() + "\n"
        )

        val fingerprint = computeFingerprint(scripts, symlinks)
        val marker = File(supportDir, FINGERPRINT_FILE)
        if (isUpToDate(bin, marker, fingerprint, scripts.keys, symlinks.keys)) {
            return
        }

        for ((name, content) in scripts) {
            val f = File(bin, name)
            f.writeText(content)
            f.setExecutable(true, false)
            f.setReadable(true, false)
        }
        for ((name, target) in symlinks) {
            createSymlink(target, File(bin, name))
        }
        try {
            supportDir.mkdirs()
            marker.writeText(fingerprint + "\n")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write CLI fingerprint marker: ${e.message}")
        }
    }

    internal fun computeFingerprint(
        scripts: Map<String, String>,
        symlinks: Map<String, String>,
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("port=${BroCodeLinuxService.BRIDGE_PORT}\n".toByteArray(Charsets.UTF_8))
        for ((name, content) in scripts) {
            md.update("F:$name\n".toByteArray(Charsets.UTF_8))
            md.update(content.toByteArray(Charsets.UTF_8))
            md.update("\n".toByteArray(Charsets.UTF_8))
        }
        for ((name, target) in symlinks) {
            md.update("L:$name->$target\n".toByteArray(Charsets.UTF_8))
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isUpToDate(
        bin: File,
        marker: File,
        expectedFingerprint: String,
        scriptNames: Set<String>,
        symlinkNames: Set<String>,
    ): Boolean {
        if (!marker.exists()) return false
        val saved = try {
            marker.readText().trim()
        } catch (_: Exception) {
            return false
        }
        if (saved != expectedFingerprint) return false
        for (name in scriptNames) {
            val f = File(bin, name)
            if (!f.exists() || !f.canExecute()) return false
        }
        for (name in symlinkNames) {
            val f = File(bin, name)
            val exists = try {
                Os.lstat(f.absolutePath)
                true
            } catch (_: Exception) {
                false
            }
            if (!exists) return false
        }
        return true
    }

    private fun createSymlink(target: String, linkFile: File) {
        try {
            Os.remove(linkFile.absolutePath)
        } catch (_: Exception) {
            linkFile.delete()
        }
        Os.symlink(target, linkFile.absolutePath)
    }
}
