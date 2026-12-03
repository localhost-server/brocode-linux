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
        if (pass.length < 8) {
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
                    PubkeyAuthentication no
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
                        command = "pkill -x sshd 2>/dev/null || true; rm -f /home/bro/.ssh/sshd.pid",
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
        _running.value = false
        _statusMessage.value = "Stopped"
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
            import sys
            import termios
            import threading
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
                        headers={"Content-Type": "application/json"},
                    )
                    urllib.request.urlopen(req, timeout=3.0).read()
                except Exception:
                    pass

            threading.Thread(target=notify_android, daemon=True).start()

            pid, master_fd = pty.fork()
            if pid == 0:
                srv.close()
                os.execv("/bin/bash", ["/bin/bash", "-l"])

            def sync_winsz(_signum=None, _frame=None):
                try:
                    ws = fcntl.ioctl(0, termios.TIOCGWINSZ, b"\x00" * 8)
                    fcntl.ioctl(master_fd, termios.TIOCSWINSZ, ws)
                except Exception:
                    pass

            sync_winsz()
            signal.signal(signal.SIGWINCH, sync_winsz)

            old_tty = None
            try:
                old_tty = termios.tcgetattr(0)
                tty.setraw(0)
            except Exception:
                old_tty = None

            mirror_sock = None
            authed = False
            auth_buf = b""
            backlog = bytearray()
            MAX_BACKLOG = 65536

            def write_all(fd, data):
                view = memoryview(data)
                while view:
                    n = os.write(fd, view)
                    if n <= 0:
                        break
                    view = view[n:]

            def drop_mirror():
                global mirror_sock, authed, auth_buf
                if mirror_sock is not None:
                    try:
                        mirror_sock.close()
                    except Exception:
                        pass
                mirror_sock = None
                authed = False
                auth_buf = b""

            try:
                while True:
                    watch = [0, master_fd, srv]
                    if mirror_sock is not None:
                        watch.append(mirror_sock)
                    try:
                        rlist, _, _ = select.select(watch, [], [], 0.5)
                    except InterruptedError:
                        continue

                    if srv in rlist:
                        try:
                            conn, _ = srv.accept()
                            conn.setblocking(False)
                            drop_mirror()
                            mirror_sock = conn
                            authed = False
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
                        if mirror_sock is not None and authed:
                            try:
                                mirror_sock.settimeout(0.15)
                                mirror_sock.sendall(data)
                                mirror_sock.setblocking(False)
                            except socket.timeout:
                                try:
                                    mirror_sock.setblocking(False)
                                except Exception:
                                    pass
                            except OSError:
                                drop_mirror()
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

                    if mirror_sock is not None and mirror_sock in rlist:
                        try:
                            data = mirror_sock.recv(4096)
                        except BlockingIOError:
                            data = b""
                        except OSError:
                            drop_mirror()
                            data = None
                        if data is None:
                            continue
                        if len(data) == 0:
                            # Tablet closed SSH tab; keep PC SSH alive!
                            drop_mirror()
                            continue
                        if not authed:
                            auth_buf += data
                            if b"\n" in auth_buf:
                                line, rest = auth_buf.split(b"\n", 1)
                                if line.decode("utf-8", "replace").strip() == f"AUTH {token}":
                                    authed = True
                                    auth_buf = b""
                                    try:
                                        if backlog:
                                            mirror_sock.sendall(bytes(backlog))
                                            backlog.clear()
                                    except OSError:
                                        drop_mirror()
                                    if rest:
                                        try:
                                            write_all(master_fd, rest)
                                        except OSError:
                                            break
                                else:
                                    drop_mirror()
                            elif len(auth_buf) > 256:
                                drop_mirror()
                        else:
                            try:
                                write_all(master_fd, data)
                            except OSError:
                                break
            finally:
                if old_tty is not None:
                    try:
                        termios.tcsetattr(0, termios.TCSADRAIN, old_tty)
                    except Exception:
                        pass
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
                    os.waitpid(pid, 0)
                except Exception:
                    pass
        """.trimIndent() + "\n"

        val attachScript = """
            #!/usr/bin/env python3
            import os
            import select
            import socket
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

            os.write(1, f"\033[36m[SSH live two-way session · {peer}]\033[0m\r\n".encode())

            sock = None
            for _ in range(30):
                try:
                    s = socket.create_connection(("127.0.0.1", port), timeout=1.0)
                    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                    s.sendall(f"AUTH {token}\n".encode("ascii"))
                    s.setblocking(False)
                    sock = s
                    break
                except OSError:
                    time.sleep(0.1)

            if sock is None:
                os.write(1, f"\r\n\033[33m[Could not attach to SSH session ({peer}) — tap × to close]\033[0m\r\n".encode())
                while True:
                    time.sleep(3600)

            old_tty = None
            try:
                old_tty = termios.tcgetattr(0)
                tty.setraw(0)
            except Exception:
                old_tty = None

            try:
                while True:
                    try:
                        rlist, _, _ = select.select([0, sock], [], [])
                    except InterruptedError:
                        continue
                    if sock in rlist:
                        try:
                            data = sock.recv(4096)
                        except BlockingIOError:
                            continue
                        except OSError:
                            break
                        if not data:
                            break
                        os.write(1, data)
                    if 0 in rlist:
                        try:
                            data = os.read(0, 4096)
                        except OSError:
                            break
                        if not data:
                            break
                        try:
                            sock.sendall(data)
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

            os.write(1, f"\r\n\033[33m[SSH session ({peer}) ended — tap × to close tab]\033[0m\r\n".encode())
            while True:
                time.sleep(3600)
        """.trimIndent() + "\n"

        val mirrorFile = File(binDir, "bro-ssh-mirror")
        val attachFile = File(binDir, "bro-ssh-attach")
        mirrorFile.writeText(mirrorScript)
        attachFile.writeText(attachScript)
        mirrorFile.setExecutable(true, false)
        attachFile.setExecutable(true, false)
    }
}
