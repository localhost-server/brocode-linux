package dev.brocode.terminal

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors

object BroSshManager {
    private const val TAG = "BroSshManager"
    const val SSH_PORT = 8022
    private const val PREFS_NAME = "brocu_prefs"
    private const val KEY_SSH_PASSWORD = "ssh_wifi_password"
    private const val KEY_SSH_MIRROR = "ssh_mirror_tabs"
    private const val PASS_ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private val executor = Executors.newSingleThreadExecutor()
    private val rng = SecureRandom()

    @Volatile
    private var sshdProcess: Process? = null

    @Volatile
    private var appCtxRef: Context? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _wifiIp = MutableStateFlow<String?>(null)
    val wifiIp: StateFlow<String?> = _wifiIp

    private val _password = MutableStateFlow("")
    val password: StateFlow<String> = _password

    private val _authorizedKeyCount = MutableStateFlow(0)
    val authorizedKeyCount: StateFlow<Int> = _authorizedKeyCount

    private val _statusMessage = MutableStateFlow("Stopped")
    val statusMessage: StateFlow<String> = _statusMessage

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val _mirrorToTabs = MutableStateFlow(true)
    val mirrorToTabs: StateFlow<Boolean> = _mirrorToTabs

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appCtxRef = appCtx
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _mirrorToTabs.value = prefs.getBoolean(KEY_SSH_MIRROR, true)
        ensurePassword(appCtx)
        refreshStatus(appCtx)
    }

    fun setMirrorToTabs(context: Context, enabled: Boolean) {
        _mirrorToTabs.value = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SSH_MIRROR, enabled)
            .apply()
    }

    private fun ensurePassword(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var pass = prefs.getString(KEY_SSH_PASSWORD, null).orEmpty()
        if (pass.length < 4) {
            pass = generatePassword(10)
            prefs.edit().putString(KEY_SSH_PASSWORD, pass).apply()
        }
        _password.value = pass
        return pass
    }

    private fun generatePassword(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(PASS_ALPHABET[rng.nextInt(PASS_ALPHABET.length)])
        }
        return sb.toString()
    }

    fun detectLocalLanIp(): String? {
        return try {
            val candidates = mutableListOf<Pair<Int, String>>()
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("wifi") -> 0
                    name.startsWith("eth") || name.startsWith("en") -> 1
                    name.startsWith("ap") || name.startsWith("swlan") -> 2
                    name.startsWith("tun") || name.startsWith("wg") -> 3
                    else -> 4
                }
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val bonus = if (addr.isSiteLocalAddress) 0 else 10
                        candidates.add((priority + bonus) to ip)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (t: Throwable) {
            Log.w(TAG, "LAN IP detection failed: ${t.message}")
            null
        }
    }

    private fun isPortOpen(port: Int = SSH_PORT): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), 250)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun countAuthorizedKeys(context: Context): Int {
        return try {
            val rootfs = TerminalHub.getManager(context).rootfsDir
            val authKeys = File(rootfs, "home/bro/.ssh/authorized_keys")
            if (!authKeys.isFile) return 0
            authKeys.readLines().count { line ->
                val t = line.trim()
                t.isNotEmpty() && !t.startsWith("#")
            }
        } catch (_: Throwable) {
            0
        }
    }

    fun refreshStatus(context: Context) {
        val appCtx = context.applicationContext
        ensurePassword(appCtx)
        executor.execute {
            val ip = detectLocalLanIp()
            val listening = isPortOpen(SSH_PORT)
            val keyCount = countAuthorizedKeys(appCtx)
            _wifiIp.value = ip
            _running.value = listening
            _authorizedKeyCount.value = keyCount
            if (!_busy.value) {
                _statusMessage.value = if (listening) {
                    if (ip != null) "Running on $ip:$SSH_PORT" else "Running on port $SSH_PORT"
                } else {
                    "Stopped"
                }
            }
        }
    }

    fun setEnabled(context: Context, enable: Boolean, onDone: ((Boolean, String?) -> Unit)? = null) {
        if (enable) startServer(context, onDone) else stopServer(context, onDone)
    }

    fun startServer(context: Context, onDone: ((Boolean, String?) -> Unit)? = null) {
        val appCtx = context.applicationContext
        val pass = ensurePassword(appCtx)
        executor.execute {
            if (_busy.value) {
                onDone?.invoke(_running.value, "SSH operation already in progress")
                return@execute
            }
            _busy.value = true
            _errorMessage.value = null
            _statusMessage.value = "Starting OpenSSH server..."
            try {
                if (!TerminalHub.isReady.value) {
                    val err = "Ubuntu container is still starting"
                    _errorMessage.value = err
                    _statusMessage.value = "Stopped"
                    onDone?.invoke(false, err)
                    return@execute
                }

                val mgr = TerminalHub.getManager(appCtx)
                installMirrorHelpers(mgr)
                val escapedPass = pass.replace("'", "'\\''")
                val prepCmd = """
                    set -e
                    if [ ! -x /usr/sbin/sshd ]; then
                        apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends openssh-server
                    fi
                    mkdir -p /run/sshd /home/bro/.ssh
                    chmod 755 /run/sshd
                    chmod 700 /home/bro/.ssh
                    if [ ! -f /home/bro/.ssh/brocu_host_ed25519_key ]; then
                        ssh-keygen -t ed25519 -N '' -f /home/bro/.ssh/brocu_host_ed25519_key >/dev/null
                    fi
                    printf 'bro:%s\n' '$escapedPass' | chpasswd
                    usermod -U bro 2>/dev/null || true
                    usermod -aG shadow bro 2>/dev/null || true
                    chgrp shadow /etc/shadow 2>/dev/null || true
                    chmod 640 /etc/shadow 2>/dev/null || true
                    touch /home/bro/.ssh/authorized_keys
                    chmod 600 /home/bro/.ssh/authorized_keys
                    chown -R bro:bro /home/bro/.ssh
                    cat > /home/bro/.ssh/sshd_wifi_config <<'EOF'
                    Port $SSH_PORT
                    ListenAddress 0.0.0.0
                    HostKey /home/bro/.ssh/brocu_host_ed25519_key
                    PidFile /home/bro/.ssh/sshd.pid
                    PasswordAuthentication yes
                    PubkeyAuthentication yes
                    AuthorizedKeysFile /home/bro/.ssh/authorized_keys
                    PermitRootLogin no
                    AllowUsers bro
                    UsePAM no
                    StrictModes no
                    ForceCommand /usr/local/bin/bro-ssh-mirror
                    SetEnv PATH=/home/bro/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
                    Subsystem sftp internal-sftp
                    EOF
                    chown bro:bro /home/bro/.ssh/sshd_wifi_config
                    pkill -x sshd 2>/dev/null || true
                """.trimIndent()

                val prep = mgr.execCommand(command = prepCmd, timeoutSec = 240L, user = "root")
                if (prep.exitCode != 0) {
                    val detail = (prep.stderr.ifBlank { prep.stdout }).trim().take(240)
                    val err = "SSH setup failed: ${detail.ifBlank { "exit ${prep.exitCode}" }}"
                    _errorMessage.value = err
                    _running.value = false
                    _statusMessage.value = "Failed to start"
                    onDone?.invoke(false, err)
                    return@execute
                }

                try {
                    sshdProcess?.destroyForcibly()
                } catch (_: Throwable) {}
                sshdProcess = null

                val cmdList = listOf(
                    mgr.busyboxBin,
                    "sh",
                    mgr.launchScript.absolutePath,
                    "/bin/su",
                    "-w",
                    "TERM,COLORTERM,LANG,TZ,BROCODE_ANDROID_REL,DEBIAN_FRONTEND",
                    "-",
                    UbuntuContainerManager.DEFAULT_USER,
                    "-c",
                    "/usr/sbin/sshd -D -e -f /home/bro/.ssh/sshd_wifi_config"
                )
                val pb = ProcessBuilder(cmdList)
                pb.directory(mgr.filesDir)
                pb.redirectErrorStream(true)
                val env = pb.environment()
                env.remove("LD_PRELOAD")
                env["BROCODE_CWD"] = UbuntuContainerManager.DEFAULT_HOME
                env["DEBIAN_FRONTEND"] = "noninteractive"
                env["BROCODE_KEEP_BG"] = "1"

                val proc = pb.start()
                proc.outputStream.close()
                sshdProcess = proc

                val logBuffer = StringBuilder()
                Thread {
                    try {
                        proc.inputStream.bufferedReader().use { reader ->
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                if (logBuffer.length < 2048) {
                                    logBuffer.append(line).append('\n')
                                }
                                Log.d(TAG, "sshd: $line")
                            }
                        }
                    } catch (_: Throwable) {}
                }.apply { isDaemon = true; start() }

                var ready = false
                for (i in 0 until 25) {
                    if (isPortOpen(SSH_PORT)) {
                        ready = true
                        break
                    }
                    if (!proc.isAlive) break
                    Thread.sleep(200L)
                }

                val ip = detectLocalLanIp()
                _wifiIp.value = ip
                _authorizedKeyCount.value = countAuthorizedKeys(appCtx)
                if (ready) {
                    _running.value = true
                    _errorMessage.value = null
                    _statusMessage.value = if (ip != null) "Running on $ip:$SSH_PORT" else "Running on port $SSH_PORT"
                    onDone?.invoke(true, null)
                } else {
                    val err = "sshd exited before listening: ${logBuffer.toString().trim().take(200)}"
                    _running.value = false
                    _errorMessage.value = err
                    _statusMessage.value = "Failed to start"
                    onDone?.invoke(false, err)
                }
            } catch (t: Throwable) {
                val err = "SSH error: ${t.message}"
                Log.e(TAG, err, t)
                _running.value = false
                _errorMessage.value = err
                _statusMessage.value = "Failed to start"
                onDone?.invoke(false, err)
            } finally {
                _busy.value = false
            }
        }
    }

    fun stopServer(context: Context, onDone: ((Boolean, String?) -> Unit)? = null) {
        val appCtx = context.applicationContext
        executor.execute {
            if (_busy.value) {
                onDone?.invoke(_running.value, "SSH operation already in progress")
                return@execute
            }
            _busy.value = true
            _errorMessage.value = null
            _statusMessage.value = "Stopping OpenSSH server..."
            try {
                try {
                    sshdProcess?.destroyForcibly()
                } catch (_: Throwable) {}
                sshdProcess = null

                if (TerminalHub.isReady.value) {
                    val mgr = TerminalHub.getManager(appCtx)
                    mgr.execCommand(
                        command = "pkill -x sshd 2>/dev/null || true; pkill -f '[s]shd: |[s]shd-session|[b]ro-ssh-mirror' 2>/dev/null || true; rm -f /home/bro/.ssh/sshd.pid",
                        timeoutSec = 15L,
                        user = "root"
                    )
                }
                Thread.sleep(200L)
                val stillOpen = isPortOpen(SSH_PORT)
                _running.value = stillOpen
                _wifiIp.value = detectLocalLanIp()
                _statusMessage.value = if (stillOpen) "Still listening on port $SSH_PORT" else "Stopped"
                onDone?.invoke(!stillOpen, null)
            } catch (t: Throwable) {
                val err = "Stop SSH failed: ${t.message}"
                _errorMessage.value = err
                onDone?.invoke(false, err)
            } finally {
                _busy.value = false
            }
        }
    }

    fun stopImmediate() {
        try {
            sshdProcess?.destroyForcibly()
        } catch (_: Throwable) {}
        sshdProcess = null
        val ctx = appCtxRef
        if (ctx != null && TerminalHub.isReady.value) {
            Thread {
                try {
                    TerminalHub.getManager(ctx).execCommand(
                        command = "pkill -x sshd 2>/dev/null || true; rm -f /home/bro/.ssh/sshd.pid",
                        timeoutSec = 5L,
                        user = "root"
                    )
                } catch (_: Throwable) {}
            }.apply { isDaemon = true; start() }
        }
        _running.value = false
        _statusMessage.value = "Stopped"
    }

    fun setCustomPassword(
        context: Context,
        rawPassword: String,
        onDone: ((Boolean, String) -> Unit)? = null,
    ) {
        val cleaned = rawPassword.trim()
        if (cleaned.length < 4) {
            onDone?.invoke(false, "Password must be at least 4 characters")
            return
        }
        if (cleaned.length > 64) {
            onDone?.invoke(false, "Password must be 64 characters or fewer")
            return
        }
        if (cleaned.any { it == '\n' || it == '\r' || it.code < 0x20 || it.code == 0x7f }) {
            onDone?.invoke(false, "Password cannot contain control characters")
            return
        }
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SSH_PASSWORD, cleaned)
            .apply()
        _password.value = cleaned
        executor.execute {
            if (!TerminalHub.isReady.value) {
                onDone?.invoke(true, "SSH password saved")
                return@execute
            }
            try {
                val mgr = TerminalHub.getManager(appCtx)
                val escapedPass = cleaned.replace("'", "'\\''")
                val res = mgr.execCommand(
                    command = "printf 'bro:%s\\n' '$escapedPass' | chpasswd && usermod -U bro 2>/dev/null || true",
                    timeoutSec = 20L,
                    user = "root"
                )
                if (res.exitCode == 0) {
                    onDone?.invoke(true, "SSH password updated")
                } else {
                    onDone?.invoke(false, "Password saved, apply failed: ${res.stderr.trim()}")
                }
            } catch (t: Throwable) {
                onDone?.invoke(false, t.message ?: "Failed to apply password")
            }
        }
    }

    fun regeneratePassword(context: Context, onDone: ((String, String?) -> Unit)? = null) {
        val appCtx = context.applicationContext
        val nextPass = generatePassword(10)
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SSH_PASSWORD, nextPass)
            .apply()
        _password.value = nextPass
        executor.execute {
            if (!TerminalHub.isReady.value) {
                onDone?.invoke(nextPass, null)
                return@execute
            }
            try {
                val mgr = TerminalHub.getManager(appCtx)
                val escapedPass = nextPass.replace("'", "'\\''")
                val res = mgr.execCommand(
                    command = "printf 'bro:%s\\n' '$escapedPass' | chpasswd && usermod -U bro 2>/dev/null || true",
                    timeoutSec = 20L,
                    user = "root"
                )
                if (res.exitCode == 0) {
                    onDone?.invoke(nextPass, null)
                } else {
                    onDone?.invoke(nextPass, "Password saved, apply failed: ${res.stderr.trim()}")
                }
            } catch (t: Throwable) {
                onDone?.invoke(nextPass, t.message)
            }
        }
    }

    fun addAuthorizedKey(context: Context, rawKey: String, onDone: ((Boolean, String) -> Unit)? = null) {
        val appCtx = context.applicationContext
        val key = rawKey.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        if (key.isEmpty() || !(key.startsWith("ssh-") || key.startsWith("ecdsa-") || key.startsWith("sk-"))) {
            onDone?.invoke(false, "Paste a valid public key (starts with ssh-ed25519 / ssh-rsa / ecdsa-...)")
            return
        }
        executor.execute {
            try {
                val mgr = TerminalHub.getManager(appCtx)
                val escapedKey = key.replace("'", "'\\''")
                val cmd = """
                    set -e
                    mkdir -p /home/bro/.ssh
                    chmod 700 /home/bro/.ssh
                    touch /home/bro/.ssh/authorized_keys
                    grep -qxF '$escapedKey' /home/bro/.ssh/authorized_keys 2>/dev/null || printf '%s\n' '$escapedKey' >> /home/bro/.ssh/authorized_keys
                    chmod 600 /home/bro/.ssh/authorized_keys
                    chown -R bro:bro /home/bro/.ssh
                """.trimIndent()
                val res = mgr.execCommand(command = cmd, timeoutSec = 20L, user = "root")
                val count = countAuthorizedKeys(appCtx)
                _authorizedKeyCount.value = count
                if (res.exitCode == 0) {
                    onDone?.invoke(true, "SSH key added ($count key${if (count == 1) "" else "s"} authorized)")
                } else {
                    onDone?.invoke(false, "Failed to add key: ${res.stderr.trim().ifBlank { "exit ${res.exitCode}" }}")
                }
            } catch (t: Throwable) {
                onDone?.invoke(false, "Error adding key: ${t.message}")
            }
        }
    }

    @Synchronized
    internal fun installMirrorHelpers(mgr: UbuntuContainerManager) {
        val binDir = File(mgr.rootfsDir, "usr/local/bin")
        binDir.mkdirs()

        val mirrorScript = """
            #!/usr/bin/env python3
            import fcntl
            import json
            import os
            import pty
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

            BRIDGE = "http://127.0.0.1:14321"

            def exec_plain_shell():
                os.execv("/bin/bash", ["/bin/bash", "-l"])

            orig = os.environ.get("SSH_ORIGINAL_COMMAND")
            if orig:
                if orig.strip() == "internal-sftp" and os.path.exists("/usr/lib/openssh/sftp-server"):
                    os.execv("/usr/lib/openssh/sftp-server", ["/usr/lib/openssh/sftp-server"])
                os.execv("/bin/bash", ["/bin/bash", "-lc", orig])

            if not sys.stdin.isatty():
                exec_plain_shell()

            mirror_on = os.environ.get("BROCODE_FORCE_MIRROR") == "1"
            if not mirror_on:
                try:
                    with urllib.request.urlopen(f"{BRIDGE}/api/ssh/mirror-enabled", timeout=0.8) as r:
                        mirror_on = bool(json.loads(r.read().decode()).get("mirror", False))
                except Exception:
                    mirror_on = False

            if not mirror_on:
                exec_plain_shell()

            peer = os.environ.get("BROCODE_MIRROR_PEER") or (os.environ.get("SSH_CLIENT", "").split() or ["PC"])[0]
            token = secrets.token_hex(16)

            srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            srv.bind(("127.0.0.1", 0))
            port = srv.getsockname()[1]
            srv.listen(2)
            srv.setblocking(False)

            def notify_android():
                try:
                    payload = json.dumps({"port": port, "token": token, "peer": peer}).encode()
                    req = urllib.request.Request(
                        f"{BRIDGE}/api/ssh/session-open",
                        data=payload,
                        method="POST",
                        headers={"Content-Type": "application/json", "X-BroCode-Client": "cli"},
                    )
                    urllib.request.urlopen(req, timeout=3.0).read()
                except Exception:
                    pass

            threading.Thread(target=notify_android, daemon=True).start()

            pid, master_fd = pty.fork()
            if pid == 0:
                srv.close()
                os.execv("/bin/bash", ["/bin/bash", "-l"])

            mirror_winsz = None

            def get_pc_winsz():
                try:
                    ws = fcntl.ioctl(0, termios.TIOCGWINSZ, b"\x00" * 8)
                    r, c, _, _ = struct.unpack("HHHH", ws)
                    if r > 0 and c > 0:
                        return (r, c)
                except Exception:
                    pass
                return (24, 80)

            def sync_winsz(_signum=None, _frame=None):
                try:
                    pc_r, pc_c = get_pc_winsz()
                    if mirror_sock is not None and mirror_winsz is not None:
                        mr, mc = mirror_winsz
                        eff_r = max(10, min(pc_r, mr))
                        eff_c = max(40, min(pc_c, mc))
                    else:
                        eff_r, eff_c = pc_r, pc_c
                    ws = struct.pack("HHHH", eff_r, eff_c, 0, 0)
                    fcntl.ioctl(master_fd, termios.TIOCSWINSZ, ws)
                except Exception:
                    pass

            mirror_sock = None
            pending_sock = None
            auth_buf = b""
            mirror_in_buf = bytearray()
            mirror_out_buf = bytearray()
            backlog = bytearray()
            MAX_BACKLOG = 65536
            MAX_OUT_BUF = 262144

            stop_requested = False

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

            def drop_pending():
                global pending_sock, auth_buf
                if pending_sock is not None:
                    try:
                        pending_sock.close()
                    except Exception:
                        pass
                pending_sock = None
                auth_buf = b""

            def drop_mirror():
                global mirror_sock, mirror_winsz
                if mirror_sock is not None:
                    try:
                        mirror_sock.close()
                    except Exception:
                        pass
                mirror_sock = None
                mirror_winsz = None
                mirror_in_buf.clear()
                mirror_out_buf.clear()
                # Restore full PC terminal dimensions when phone tab closes
                sync_winsz()

            def enqueue_mirror(chunk):
                if mirror_sock is None or not chunk:
                    return
                if len(mirror_out_buf) + len(chunk) > MAX_OUT_BUF:
                    # Drop oldest buffered bytes only if phone tab completely stalls
                    overflow = (len(mirror_out_buf) + len(chunk)) - MAX_OUT_BUF
                    del mirror_out_buf[:overflow]
                mirror_out_buf.extend(chunk)

            def process_mirror_frames():
                global mirror_winsz
                while len(mirror_in_buf) >= 5:
                    kind, length = struct.unpack("!BI", mirror_in_buf[:5])
                    if length > 65536:
                        drop_mirror()
                        return True
                    if len(mirror_in_buf) < 5 + length:
                        break
                    payload = bytes(mirror_in_buf[5 : 5 + length])
                    del mirror_in_buf[: 5 + length]
                    if kind == 1 and payload:
                        try:
                            write_all(master_fd, payload)
                        except OSError:
                            return False
                    elif kind == 2 and len(payload) == 4:
                        mr, mc = struct.unpack("!HH", payload)
                        if mr > 0 and mc > 0:
                            mirror_winsz = (mr, mc)
                            sync_winsz()
                return True

            try:
                while not stop_requested:
                    watch = [0, master_fd, srv]
                    wwatch = []
                    if mirror_sock is not None:
                        watch.append(mirror_sock)
                        if mirror_out_buf:
                            wwatch.append(mirror_sock)
                    if pending_sock is not None:
                        watch.append(pending_sock)
                    try:
                        rlist, wlist, _ = select.select(watch, wwatch, [], 0.5)
                    except InterruptedError:
                        continue

                    if mirror_sock is not None and mirror_sock in wlist and mirror_out_buf:
                        try:
                            sent = mirror_sock.send(mirror_out_buf[:16384])
                            if sent > 0:
                                del mirror_out_buf[:sent]
                        except BlockingIOError:
                            pass
                        except OSError:
                            # BroCU SSH tab was closed — terminate this SSH session cleanly
                            try:
                                write_all(1, b"\r\n[SSH session closed from BroCU tab]\r\n")
                            except OSError:
                                pass
                            drop_mirror()
                            break

                    if srv in rlist:
                        try:
                            conn, _ = srv.accept()
                            conn.setblocking(False)
                            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                            # Keep active authenticated mirror alive until the new peer authenticates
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
                        if mirror_sock is not None:
                            enqueue_mirror(data)
                            try:
                                sent = mirror_sock.send(mirror_out_buf[:16384])
                                if sent > 0:
                                    del mirror_out_buf[:sent]
                            except BlockingIOError:
                                pass
                            except OSError:
                                try:
                                    write_all(1, b"\r\n[SSH session closed from BroCU tab]\r\n")
                                except OSError:
                                    pass
                                drop_mirror()
                                break
                        else:
                            backlog.extend(data)
                            if len(backlog) > MAX_BACKLOG:
                                del backlog[:-MAX_BACKLOG]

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
                                        try:
                                            write_all(1, b"\r\n[SSH session closed from BroCU tab]\r\n")
                                        except OSError:
                                            pass
                                        drop_mirror()
                                        stop_requested = True
                                        break
                                    elif len(parts) >= 2 and parts[0] == "AUTH" and parts[1] == token:
                                        drop_mirror()
                                        mirror_sock = pending_sock
                                        pending_sock = None
                                        auth_buf = b""
                                        if len(parts) >= 4 and parts[2].isdigit() and parts[3].isdigit():
                                            mirror_winsz = (int(parts[2]), int(parts[3]))
                                            sync_winsz()
                                        if backlog:
                                            enqueue_mirror(bytes(backlog))
                                            backlog.clear()
                                        if rest:
                                            mirror_in_buf.extend(rest)
                                            if not process_mirror_frames():
                                                break
                                        # Do not re-read promoted socket in the same select() cycle
                                        continue
                                    else:
                                        drop_pending()
                                elif len(auth_buf) > 256:
                                    drop_pending()

                    if mirror_sock is not None and mirror_sock in rlist:
                        try:
                            data = mirror_sock.recv(4096)
                        except BlockingIOError:
                            data = None
                        except OSError:
                            # BroCU SSH tab was closed — disconnect the remote SSH session too
                            try:
                                write_all(1, b"\r\n[SSH session closed from BroCU tab]\r\n")
                            except OSError:
                                pass
                            drop_mirror()
                            break
                        if data is None:
                            continue
                        if len(data) == 0:
                            # BroCU SSH tab was closed — disconnect the remote SSH session too
                            try:
                                write_all(1, b"\r\n[SSH session closed from BroCU tab]\r\n")
                            except OSError:
                                pass
                            drop_mirror()
                            break
                        mirror_in_buf.extend(data)
                        if not process_mirror_frames():
                            break
            finally:
                if old_tty is not None:
                    try:
                        termios.tcsetattr(0, termios.TCSADRAIN, old_tty)
                    except Exception:
                        pass
                drop_pending()
                drop_mirror()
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
                    for _ in range(10):
                        wpid, _ = os.waitpid(pid, os.WNOHANG)
                        if wpid == pid:
                            break
                        time.sleep(0.05)
                    else:
                        os.kill(pid, signal.SIGKILL)
                        os.waitpid(pid, 0)
                except Exception:
                    pass
        """.trimIndent() + "\n"

        val attachScript = """
            #!/usr/bin/env python3
            import fcntl
            import os
            import re
            import select
            import signal
            import socket
            import struct
            import sys
            import termios
            import time
            import tty

            if len(sys.argv) < 3:
                sys.stderr.write("Usage: bro-ssh-attach <port> <token> [peer]\n")
                sys.exit(1)

            port = int(sys.argv[1])
            token = sys.argv[2]
            peer = sys.argv[3] if len(sys.argv) > 3 else "PC"

            # Strip automatic terminal query replies (DSR/CPR ^[[29;3R, DA1/DA2, Kitty kbd, DECRQM, OSC colors)
            # so only the primary PC terminal answers queries without leaking garbage into the shell/TUI.
            _TERM_REPLY_RE = re.compile(
                rb"\x1b\[\d+;\d+R"
                rb"|\x1b\[[?>=][\d;]*c"
                rb"|\x1b\[\?[\d;]*u"
                rb"|\x1b\[\?[\d;]*\${'$'}y"
                rb"|\x1b\](?:10|11|12);[^\x07\x1b]*(?:\x07|\x1b\\)"
            )

            def get_winsz():
                try:
                    ws = fcntl.ioctl(0, termios.TIOCGWINSZ, b"\x00" * 8)
                    r, c, _, _ = struct.unpack("HHHH", ws)
                    if r > 0 and c > 0:
                        return (r, c)
                except Exception:
                    pass
                return (24, 80)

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

            def send_frame(sock_obj, kind, payload):
                frame = struct.pack("!BI", kind, len(payload)) + payload
                sock_obj.settimeout(1.0)
                sock_obj.sendall(frame)
                sock_obj.setblocking(False)

            initial_ppid = os.getppid()
            is_bro_shell = peer.upper() == "ADB"
            if is_bro_shell:
                write_all(1, "\033[36m[BroCode live two-way shell · ADB]\033[0m\r\n".encode("utf-8"))
            else:
                write_all(1, f"\033[36m[SSH live two-way session · {peer}]\033[0m\r\n".encode("utf-8"))

            r0, c0 = get_winsz()
            sock = None
            for _ in range(30):
                try:
                    s = socket.create_connection(("127.0.0.1", port), timeout=1.0)
                    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                    s.sendall(f"AUTH {token} {r0} {c0}\n".encode("ascii"))
                    s.setblocking(False)
                    sock = s
                    break
                except OSError:
                    time.sleep(0.1)

            if sock is None:
                if is_bro_shell:
                    write_all(1, "\r\n\033[33m[Could not attach to BroCode shell — tap × to close]\033[0m\r\n".encode("utf-8"))
                else:
                    write_all(1, f"\r\n\033[33m[Could not attach to SSH session ({peer}) — tap × to close]\033[0m\r\n".encode("utf-8"))
                while initial_ppid <= 1 or os.getppid() == initial_ppid:
                    time.sleep(0.5)
                sys.exit(0)

            winsz_dirty = [False]
            def on_winch(_signum=None, _frame=None):
                winsz_dirty[0] = True
            signal.signal(signal.SIGWINCH, on_winch)

            old_tty = None
            try:
                old_tty = termios.tcgetattr(0)
                tty.setraw(0)
            except Exception:
                old_tty = None

            tab_closed = False

            try:
                while True:
                    if initial_ppid > 1 and os.getppid() != initial_ppid:
                        tab_closed = True
                        break
                    if winsz_dirty[0]:
                        winsz_dirty[0] = False
                        nr, nc = get_winsz()
                        try:
                            send_frame(sock, 2, struct.pack("!HH", nr, nc))
                        except OSError:
                            break
                    try:
                        rlist, _, _ = select.select([0, sock], [], [], 0.2)
                    except InterruptedError:
                        continue
                    if sock in rlist:
                        try:
                            data = sock.recv(16384)
                        except BlockingIOError:
                            continue
                        except OSError:
                            break
                        if not data:
                            break
                        write_all(1, data)
                    if 0 in rlist:
                        try:
                            data = os.read(0, 4096)
                        except OSError:
                            break
                        if not data:
                            break
                        filtered = _TERM_REPLY_RE.sub(b"", data)
                        if not filtered:
                            continue
                        try:
                            send_frame(sock, 1, filtered)
                        except OSError:
                            break
            finally:
                if old_tty is not None:
                    try:
                        termios.tcsetattr(0, termios.TCSADRAIN, old_tty)
                    except Exception:
                        pass
                try:
                    sock.close()
                except Exception:
                    pass

            if tab_closed:
                sys.exit(0)
            if is_bro_shell:
                write_all(1, "\r\n\033[33m[BroCode shell ended — tap × to close tab]\033[0m\r\n".encode("utf-8"))
            else:
                write_all(1, f"\r\n\033[33m[SSH session ({peer}) ended — tap × to close tab]\033[0m\r\n".encode("utf-8"))
            while initial_ppid <= 1 or os.getppid() == initial_ppid:
                time.sleep(0.5)
        """.trimIndent() + "\n"

        val mirrorFile = File(binDir, "bro-ssh-mirror")
        val attachFile = File(binDir, "bro-ssh-attach")
        mirrorFile.writeText(mirrorScript)
        attachFile.writeText(attachScript)
        mirrorFile.setExecutable(true, false)
        attachFile.setExecutable(true, false)
    }
}
