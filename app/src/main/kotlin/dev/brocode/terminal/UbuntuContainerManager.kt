package dev.brocode.terminal

import android.content.Context
import android.os.Build
import android.os.Environment
import android.system.Os
import android.util.Log
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class ExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
)

class UbuntuContainerManager(private val context: Context) {
    companion object {
        private const val TAG = "BroCodeUbuntu"
        private const val READY_MARKER = ".ubuntu_24_04_5_ready_v1"
        private const val USER_BRO_MARKER = ".bro_user_ready_v2"
        private const val STORAGE_LINKED_MARKER = ".storage_linked_enabled"
        const val DEFAULT_USER = "bro"
        const val DEFAULT_HOME = "/home/bro"
    }

    val filesDir: File = context.filesDir
    val nativeLibDir: String = context.applicationInfo.nativeLibraryDir
    val supportDir: File = File(filesDir, "support")
    val rootfsDir: File = File(filesDir, "rootfs")
    val launchScript: File = File(supportDir, "launch-ubuntu.sh")
    val busyboxBin: String
        get() = "$nativeLibDir/lib_busybox.so"

    @Volatile
    var activeProotBin: String = "$nativeLibDir/lib_proot.so"
        private set

    @Volatile
    var activeLoaderBin: String = "$nativeLibDir/lib_loader.so"
        private set

    @Volatile
    var activeLoader32Bin: String = "$nativeLibDir/lib_loader32.so"
        private set

    fun isReady(): Boolean {
        return File(supportDir, READY_MARKER).exists() &&
            File(rootfsDir, "usr/bin/env").exists() &&
            File(rootfsDir, "bin/bash").exists() &&
            launchScript.exists()
    }

    fun isAgyInstalled(): Boolean {
        return File(rootfsDir, "home/bro/.local/bin/agy").exists() ||
            File(rootfsDir, "usr/local/bin/agy").exists() ||
            File(rootfsDir, "root/.local/bin/agy").exists()
    }

    fun hasAllFilesStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun isStorageLinked(): Boolean {
        return File(supportDir, STORAGE_LINKED_MARKER).exists() && hasAllFilesStorageAccess()
    }

    fun setStorageLinked(enabled: Boolean) {
        supportDir.mkdirs()
        val marker = File(supportDir, STORAGE_LINKED_MARKER)
        if (enabled && hasAllFilesStorageAccess()) {
            marker.writeText("1\n")
            setupStorageSymlinks()
        } else {
            try {
                marker.delete()
            } catch (_: Exception) {}
            unlinkStorageSymlinks()
        }
    }

    fun syncStorageLinkState() {
        if (isStorageLinked()) {
            setupStorageSymlinks()
        } else {
            try {
                File(supportDir, STORAGE_LINKED_MARKER).delete()
            } catch (_: Exception) {}
            unlinkStorageSymlinks()
        }
    }

    fun getDeviceTimezoneId(): String {
        val raw = TimeZone.getDefault().id ?: "UTC"
        return when (raw) {
            "Asia/Calcutta" -> "Asia/Kolkata"
            "Asia/Saigon" -> "Asia/Ho_Chi_Minh"
            "Asia/Katmandu" -> "Asia/Kathmandu"
            else -> raw.ifBlank { "UTC" }
        }
    }

    @Synchronized
    fun ensureInitialized(onProgress: (String) -> Unit = {}) {
        supportDir.mkdirs()
        rootfsDir.mkdirs()
        File(rootfsDir, "tmp").mkdirs()
        File(rootfsDir, "dev").mkdirs()
        File(rootfsDir, "proc").mkdirs()
        File(rootfsDir, "sys").mkdirs()
        File(rootfsDir, "root").mkdirs()
        File(rootfsDir, "home").mkdirs()
        File(rootfsDir, "sdcard").mkdirs()
        File(rootfsDir, "storage/emulated/0").mkdirs()
        File(rootfsDir, "support").mkdirs()

        // Always refresh symlinks & launcher because adb install -r rotates nativeLibraryDir
        onProgress("Linking ARM64 PRoot & BusyBox runtime...")
        setupSupportBinaries()

        val marker = File(supportDir, READY_MARKER)
        if (!marker.exists() || !File(rootfsDir, "usr/bin/env").exists()) {
            onProgress("Staging Ubuntu 24.04.5 LTS ARM64 archive...")
            val stagedTar = File(supportDir, "ubuntu-rootfs.tar.gz")
            context.assets.open("ubuntu-rootfs.bin").use { input ->
                stagedTar.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 128 * 1024)
                }
            }

            onProgress("Extracting Ubuntu 24.04.5 LTS inside PRoot (~5s)...")
            extractRootfsInProot(stagedTar)
            stagedTar.delete()

            if (!File(rootfsDir, "usr/bin/env").exists()) {
                throw IllegalStateException("Ubuntu rootfs extraction failed: /usr/bin/env missing")
            }
            marker.writeText("ubuntu-24.04.5-arm64\n")
        }

        val tzId = getDeviceTimezoneId()
        onProgress("Configuring Ubuntu system & CLI tools...")
        configureRootfsAndLauncher()
        BroCliProvisioner.install(rootfsDir, supportDir)
        ensureBroUserProvisioned()
        BroAgyPluginProvisioner.install(context, rootfsDir)
        syncDeviceTimezone(tzId)
        syncStorageLinkState()

        // Automatically install base developer packages & Google Antigravity CLI (agy) on first open
        if (!isAgyInstalled()) {
            autoProvisionBasePackagesAndAgy(tzId, onProgress)
        }
        onProgress("Ready")
    }

    private fun forceSymlink(target: String, linkFile: File) {
        linkFile.parentFile?.mkdirs()
        try {
            Os.remove(linkFile.absolutePath)
        } catch (_: Exception) {
            linkFile.delete()
        }
        Os.symlink(target, linkFile.absolutePath)
    }

    private fun writeExecutableScript(file: File, content: String) {
        file.parentFile?.mkdirs()
        try {
            file.setWritable(true, true)
            Os.remove(file.absolutePath)
        } catch (_: Exception) {
            file.delete()
        }
        // Guarantee byte-0 "#!" shebang even when interpolated multi-line helpers affect trimIndent()
        val normalized = content.lines().let { lines ->
            val firstNonBlank = lines.indexOfFirst { it.isNotBlank() }
            if (firstNonBlank >= 0 && lines[firstNonBlank].trimStart().startsWith("#!")) {
                val leadIndent = lines[firstNonBlank].takeWhile { it == ' ' || it == '\t' }
                lines.drop(firstNonBlank).joinToString("\n") { line ->
                    if (leadIndent.isNotEmpty() && line.startsWith(leadIndent)) line.removePrefix(leadIndent) else line
                }.trimEnd() + "\n"
            } else {
                content
            }
        }
        file.writeText(normalized)
        file.setReadable(true, false)
        file.setExecutable(true, false)
    }

    private fun setupSupportBinaries() {
        val applets = listOf("busybox", "sh", "tar", "gzip", "gunzip")
        for (applet in applets) {
            forceSymlink(busyboxBin, File(supportDir, applet))
        }

        copyAssetToFile("stat8", File(supportDir, "stat8"))
        copyAssetToFile("uptime", File(supportDir, "uptime"))
        File(supportDir, "version").writeText(
            "Linux version 6.1.138-brocode-proot (bro@brocode) #1 SMP PREEMPT aarch64 GNU/Linux\n"
        )
        File(supportDir, "overflowuid").writeText("65534\n")
        File(supportDir, "overflowgid").writeText("65534\n")
        val preload = File(supportDir, "ld.so.preload")
        if (!preload.exists()) {
            preload.writeText("")
        }

        forceSymlink("$nativeLibDir/lib_talloc2.so", File(supportDir, "libtalloc.so.2"))
        if (probeProot("$nativeLibDir/lib_proot.so", "$nativeLibDir/lib_loader.so")) {
            activeProotBin = "$nativeLibDir/lib_proot.so"
            activeLoaderBin = "$nativeLibDir/lib_loader.so"
            activeLoader32Bin = "$nativeLibDir/lib_loader32.so"
            Log.i(TAG, "Selected primary AOXP PRoot binary: $activeProotBin")
        } else {
            forceSymlink("$nativeLibDir/lib_talloc2_compat.so", File(supportDir, "libtalloc.so.2"))
            activeProotBin = "$nativeLibDir/lib_proot_compat.so"
            activeLoaderBin = "$nativeLibDir/lib_loader_compat.so"
            activeLoader32Bin = "$nativeLibDir/lib_loader32.so"
            Log.w(TAG, "Switched to 64KB-aligned compat AOXP PRoot binary: $activeProotBin")
        }
    }

    private fun probeProot(prootCandidate: String, loaderCandidate: String): Boolean {
        return try {
            val pb = ProcessBuilder(prootCandidate, "--version")
            val env = pb.environment()
            env.remove("LD_PRELOAD")
            env["LD_LIBRARY_PATH"] = supportDir.absolutePath
            env["PROOT_TMP_DIR"] = File(rootfsDir, "tmp").absolutePath
            env["PROOT_LOADER"] = loaderCandidate
            val proc = pb.redirectErrorStream(true).start()
            val done = proc.waitFor(5, TimeUnit.SECONDS)
            done && proc.exitValue() == 0
        } catch (e: Exception) {
            Log.w(TAG, "PRoot probe failed for $prootCandidate: ${e.message}")
            false
        }
    }

    private fun extractRootfsInProot(stagedTar: File) {
        val pb = ProcessBuilder(
            activeProotBin,
            "--sysvipc",
            "-0",
            "-l",
            "-L",
            "-r", rootfsDir.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${supportDir.absolutePath}:/support/common",
            "-b", "$nativeLibDir:$nativeLibDir",
            "-w", "/",
            busyboxBin,
            "tar",
            "-xzf",
            "/support/common/${stagedTar.name}",
            "--exclude=dev/*",
            "--exclude=proc/*",
            "--exclude=sys/*",
            "-C",
            "/"
        )
        val env = pb.environment()
        env.remove("LD_PRELOAD")
        env["LD_LIBRARY_PATH"] = supportDir.absolutePath
        env["PROOT_TMP_DIR"] = File(rootfsDir, "tmp").absolutePath
        env["PROOT_LOADER"] = activeLoaderBin
        env["PROOT_LOADER_32"] = activeLoader32Bin
        env["PATH"] = "/support/common:/system/bin"

        val proc = pb.redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        val exit = proc.waitFor()
        if (exit != 0) {
            Log.e(TAG, "tar extraction exited with $exit: $output")
        }
    }

    private fun configureRootfsAndLauncher() {
        File(rootfsDir, "tmp").apply {
            mkdirs()
            setReadable(true, false)
            setWritable(true, false)
            setExecutable(true, false)
        }

        val supportResolv = File(supportDir, "resolv.conf")
        supportResolv.writeText(
            "nameserver 8.8.8.8\nnameserver 1.1.1.1\nnameserver 8.8.4.4\n"
        )
        val resolvConf = File(rootfsDir, "etc/resolv.conf")
        resolvConf.parentFile?.mkdirs()
        try {
            Os.remove(resolvConf.absolutePath)
        } catch (_: Exception) {
            resolvConf.delete()
        }
        resolvConf.writeText(supportResolv.readText())

        // Ensure /var/lib/dpkg/statoverride exists so dpkg-statoverride (dbus/openssh) never fails
        val statOverride = File(rootfsDir, "var/lib/dpkg/statoverride")
        statOverride.parentFile?.mkdirs()
        if (!statOverride.exists()) {
            statOverride.writeText("")
        }

        val hostsFile = File(rootfsDir, "etc/hosts")
        hostsFile.writeText(
            "127.0.0.1 localhost brocode\n::1 localhost ip6-localhost ip6-loopback\n"
        )

        val aptConfDir = File(rootfsDir, "etc/apt/apt.conf.d")
        aptConfDir.mkdirs()
        File(aptConfDir, "99brocode-android").writeText(
            """
            APT::Sandbox::User "root";
            Acquire::Retries "3";
            """.trimIndent() + "\n"
        )

        File(rootfsDir, "etc/pip.conf").writeText(
            "[global]\nbreak-system-packages = true\n"
        )

        val sudoersDir = File(rootfsDir, "etc/sudoers.d")
        sudoersDir.mkdirs()
        sudoersDir.setReadable(true, false)
        sudoersDir.setWritable(true, true)
        sudoersDir.setExecutable(true, false)
        val broSudoers = File(sudoersDir, "99-bro")
        try {
            broSudoers.setWritable(true, true)
            Os.remove(broSudoers.absolutePath)
        } catch (_: Exception) {
            broSudoers.delete()
        }
        broSudoers.writeText("bro ALL=(ALL:ALL) NOPASSWD: ALL\n")
        broSudoers.setReadable(true, false)
        broSudoers.setWritable(false, false)

        val localBinDir = File(rootfsDir, "usr/local/bin")
        localBinDir.mkdirs()
        writeExecutableScript(
            File(localBinDir, "sudo"),
            """
            #!/bin/sh
            if [ -x /usr/bin/sudo ]; then
              exec /usr/bin/sudo "${'$'}@"
            fi
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                -E|-H|-n|-S|-k|-v) shift ;;
                -u|-g) shift 2 ;;
                -i|-s) set -- /bin/bash -l; break ;;
                --) shift; break ;;
                -*) shift ;;
                *) break ;;
              esac
            done
            if [ "${'$'}#" -eq 0 ]; then
              exec /bin/su - root
            fi
            exec /bin/su -s /bin/sh root -c 'exec "${'$'}@"' -- sh "${'$'}@"
            """.trimIndent() + "\n"
        )

        val tzId = getDeviceTimezoneId()
        File(rootfsDir, "etc/timezone").writeText("$tzId\n")
        val zoneInfoTarget = File(rootfsDir, "usr/share/zoneinfo/$tzId")
        if (zoneInfoTarget.exists()) {
            forceSymlink("/usr/share/zoneinfo/$tzId", File(rootfsDir, "etc/localtime"))
        }

        val profileDir = File(rootfsDir, "etc/profile.d")
        profileDir.mkdirs()
        File(profileDir, "brocode.sh").writeText(
            """
            export LANG="C.UTF-8"
            export TZ="$tzId"
            export TERM="${'$'}{TERM:-xterm-256color}"
            export COLORTERM="truecolor"
            export TMPDIR="/tmp"
            export DISPLAY=":0"
            export BROWSER="/usr/local/bin/xdg-open"
            export PATH="${'$'}HOME/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            _BRO_CORES="${'$'}(nproc 2>/dev/null || echo 4)"
            export MAKEFLAGS="${'$'}{MAKEFLAGS:--j${'$'}_BRO_CORES}"
            export CMAKE_BUILD_PARALLEL_LEVEL="${'$'}{CMAKE_BUILD_PARALLEL_LEVEL:-${'$'}_BRO_CORES}"
            export CARGO_BUILD_JOBS="${'$'}{CARGO_BUILD_JOBS:-${'$'}_BRO_CORES}"
            export OMP_NUM_THREADS="${'$'}{OMP_NUM_THREADS:-${'$'}_BRO_CORES}"
            export OPENBLAS_NUM_THREADS="${'$'}{OPENBLAS_NUM_THREADS:-${'$'}_BRO_CORES}"
            unset _BRO_CORES
            """.trimIndent() + "\n"
        )

        val extStoragePath = Environment.getExternalStorageDirectory().absolutePath
        val scriptContent = """
            #!$busyboxBin sh
            unset LD_PRELOAD
            export LD_LIBRARY_PATH="${supportDir.absolutePath}"
            export PROOT_TMP_DIR="${File(rootfsDir, "tmp").absolutePath}"
            export PROOT_LOADER="$activeLoaderBin"
            export PROOT_LOADER_32="$activeLoader32Bin"

            ROOTFS="${rootfsDir.absolutePath}"
            SUPPORT="${supportDir.absolutePath}"

            EXTRA_BINDS=""
            if [ ! -r /proc/stat ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b ${'$'}SUPPORT/stat8:/proc/stat"
            fi
            if [ ! -r /proc/uptime ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b ${'$'}SUPPORT/uptime:/proc/uptime"
            fi
            if [ ! -r /proc/version ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b ${'$'}SUPPORT/version:/proc/version"
            fi
            if [ ! -r /proc/sys/kernel/overflowuid ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b ${'$'}SUPPORT/overflowuid:/proc/sys/kernel/overflowuid"
            fi
            if [ ! -r /proc/sys/kernel/overflowgid ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b ${'$'}SUPPORT/overflowgid:/proc/sys/kernel/overflowgid"
            fi
            if [ -d "$extStoragePath" ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b $extStoragePath:/sdcard -b $extStoragePath:$extStoragePath"
            elif [ -d /sdcard ]; then
              EXTRA_BINDS="${'$'}EXTRA_BINDS -b /sdcard"
            fi

            KILL_FLAG="--kill-on-exit"
            if [ "${'$'}{BROCODE_KEEP_BG:-0}" = "1" ]; then
              KILL_FLAG=""
            fi

            if [ "${'$'}#" -eq 0 ]; then
              set -- /bin/su -w TERM,COLORTERM,LANG,TZ,BROCODE_ANDROID_REL,DEBIAN_FRONTEND - $DEFAULT_USER
            fi

            exec "$activeProotBin" ${'$'}KILL_FLAG -0 -l -L \
              -r "${'$'}ROOTFS" \
              -b /dev \
              -b /dev/urandom:/dev/random \
              -b /proc \
              -b /proc/self/fd:/dev/fd \
              -b /sys \
              -b /proc/mounts:/etc/mtab \
              -b "${'$'}ROOTFS/tmp:/dev/shm" \
              -b "${'$'}ROOTFS/tmp:/dev/ashmem" \
              -b "${'$'}SUPPORT/resolv.conf:/etc/resolv.conf" \
              -b "${'$'}SUPPORT/ld.so.preload:/etc/ld.so.preload" \
              ${'$'}EXTRA_BINDS \
              -w "${'$'}{BROCODE_CWD:-$DEFAULT_HOME}" \
              /usr/bin/env -i \
                HOME=/root \
                USER=root \
                LOGNAME=root \
                SHELL=/bin/bash \
                TERM="${'$'}{TERM:-xterm-256color}" \
                COLORTERM=truecolor \
                LANG=C.UTF-8 \
                TZ="$tzId" \
                DEBIAN_FRONTEND="${'$'}{DEBIAN_FRONTEND:-noninteractive}" \
                BROCODE_ANDROID_REL="${Build.VERSION.RELEASE}" \
                TMPDIR=/tmp \
                PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
                "${'$'}@"
        """.trimIndent() + "\n"

        launchScript.writeText(scriptContent)
        launchScript.setExecutable(true, false)
        launchScript.setReadable(true, true)
    }


    fun setupStorageSymlinks() {
        try {
            if (hasAllFilesStorageAccess()) {
                val ext = Environment.getExternalStorageDirectory()
                listOf("Download", "DCIM", "Documents", "Pictures", "Movies", "Music").forEach {
                    File(ext, it).mkdirs()
                }
            }
            val storageDir = File(rootfsDir, "home/bro/storage")
            storageDir.mkdirs()
            forceSymlink("/sdcard", File(storageDir, "shared"))
            forceSymlink("/sdcard/Download", File(storageDir, "downloads"))
            forceSymlink("/sdcard/DCIM", File(storageDir, "dcim"))
            forceSymlink("/sdcard/Documents", File(storageDir, "documents"))
            forceSymlink("/sdcard/Pictures", File(storageDir, "pictures"))
            forceSymlink("/sdcard/Movies", File(storageDir, "movies"))
            forceSymlink("/sdcard/Music", File(storageDir, "music"))
        } catch (e: Exception) {
            Log.w(TAG, "setupStorageSymlinks warning: ${e.message}")
        }
    }

    fun unlinkStorageSymlinks() {
        try {
            val storageDir = File(rootfsDir, "home/bro/storage")
            if (storageDir.exists()) {
                storageDir.listFiles()?.forEach { link ->
                    try {
                        Os.remove(link.absolutePath)
                    } catch (_: Exception) {
                        link.delete()
                    }
                }
                storageDir.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "unlinkStorageSymlinks warning: ${e.message}")
        }
    }

    fun backupHomeToDownloads(): Result<String> {
        return runCatching {
            if (!hasAllFilesStorageAccess()) {
                throw IllegalStateException("Grant All-Files Storage access first")
            }
            val downloadsDir = File(Environment.getExternalStorageDirectory(), "Download")
            downloadsDir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val outName = "brocu-backup-$stamp.tar.gz"
            val stagedHostFile = File(rootfsDir, "tmp/$outName")
            try {
                val res = execCommand(
                    command = "tar -czf \"/tmp/$outName\" --exclude=./storage --exclude=./.cache -C /home/bro .",
                    cwd = "/home/bro",
                    timeoutSec = 300L,
                    user = "root"
                )
                if (res.exitCode != 0 || !stagedHostFile.exists()) {
                    throw IllegalStateException(res.stderr.ifBlank { "tar exited with ${res.exitCode}" })
                }
                stagedHostFile.copyTo(File(downloadsDir, outName), overwrite = true)
            } finally {
                try { stagedHostFile.delete() } catch (_: Exception) {}
            }
            outName
        }
    }

    fun restoreLatestFromDownloads(): Result<String> {
        return runCatching {
            if (!hasAllFilesStorageAccess()) {
                throw IllegalStateException("Grant All-Files Storage access first")
            }
            val downloadsDir = File(Environment.getExternalStorageDirectory(), "Download")
            val latest = downloadsDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("brocu-backup-") && it.name.endsWith(".tar.gz") }
                ?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException("No brocu-backup-*.tar.gz found in /sdcard/Download")

            val stagedHostFile = File(rootfsDir, "tmp/${latest.name}")
            try {
                latest.copyTo(stagedHostFile, overwrite = true)
                val res = execCommand(
                    command = "tar -xzf \"/tmp/${latest.name}\" -C /home/bro && chown -R bro:bro /home/bro",
                    cwd = "/home/bro",
                    timeoutSec = 300L,
                    user = "root"
                )
                if (res.exitCode != 0) {
                    throw IllegalStateException(res.stderr.ifBlank { "tar restore exited with ${res.exitCode}" })
                }
            } finally {
                try { stagedHostFile.delete() } catch (_: Exception) {}
            }
            syncStorageLinkState()
            latest.name
        }
    }

    private fun syncDeviceTimezone(tzId: String) {
        try {
            File(rootfsDir, "etc/timezone").writeText("$tzId\n")
            val zoneFile = File(rootfsDir, "usr/share/zoneinfo/$tzId")
            if (zoneFile.exists()) {
                forceSymlink("/usr/share/zoneinfo/$tzId", File(rootfsDir, "etc/localtime"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Timezone sync warning: ${e.message}")
        }
    }

    private fun autoProvisionBasePackagesAndAgy(tzId: String, onProgress: (String) -> Unit) {
        onProgress("Setting up Ubuntu base packages...")
        val rootSetup = """
            export DEBIAN_FRONTEND=noninteractive
            export TZ="$tzId"
            echo "$tzId" > /etc/timezone
            apt-get update && apt-get install -y --no-install-recommends tzdata sudo curl ca-certificates git python3 adb
            if [ -f "/usr/share/zoneinfo/$tzId" ]; then
              ln -sfn "/usr/share/zoneinfo/$tzId" /etc/localtime
            fi
        """.trimIndent()
        val aptRes = execCommand(command = rootSetup, cwd = "/root", timeoutSec = 600L, user = "root")
        if (aptRes.exitCode != 0) {
            Log.w(TAG, "Auto base-package setup skipped/deferred (offline?): ${aptRes.stderr}")
            return
        }

        onProgress("Installing Google Antigravity CLI (agy)...")
        val agySetup = "curl -fsSL https://antigravity.google/cli/install.sh | bash && ~/.local/bin/agy --version"
        val agyRes = execCommand(command = agySetup, cwd = DEFAULT_HOME, timeoutSec = 600L, user = DEFAULT_USER)
        if (agyRes.exitCode != 0) {
            Log.w(TAG, "Auto agy install deferred: ${agyRes.stderr}")
        }
    }

    private fun ensureBroUserProvisioned() {
        val broMarker = File(supportDir, USER_BRO_MARKER)
        if (broMarker.exists() && File(rootfsDir, "home/bro/.bashrc").exists()) {
            return
        }
        val setupCmd = """
            passwd -d root >/dev/null 2>&1 || true
            if id ubuntu >/dev/null 2>&1 && ! id bro >/dev/null 2>&1; then
              usermod -l bro -d /home/bro -m -s /bin/bash ubuntu
              groupmod -n bro ubuntu 2>/dev/null || true
            elif ! id bro >/dev/null 2>&1; then
              useradd -m -s /bin/bash -u 1000 bro || useradd -m -s /bin/bash bro
            fi
            usermod -aG sudo bro 2>/dev/null || true
            mkdir -p /home/bro/.local/bin /home/bro/storage
            if [ -f /root/.local/bin/agy ] && [ ! -f /home/bro/.local/bin/agy ]; then
              cp -a /root/.local/bin/* /home/bro/.local/bin/ 2>/dev/null || true
            fi
            cp -n /etc/skel/.bashrc /etc/skel/.profile /etc/skel/.bash_logout /home/bro/ 2>/dev/null || true
            grep -q 'HOME/.local/bin' /home/bro/.bashrc || echo 'export PATH="${'$'}HOME/.local/bin:${'$'}PATH"' >> /home/bro/.bashrc
            chmod 0440 /etc/sudoers.d/99-bro 2>/dev/null || true
            chown -R bro:bro /home/bro
        """.trimIndent()

        val res = execCommand(command = setupCmd, cwd = "/root", timeoutSec = 60L, user = "root")
        if (res.exitCode == 0) {
            broMarker.writeText("bro:1000\n")
        } else {
            Log.w(TAG, "Provisioning user bro warning (${res.exitCode}): ${res.stderr}")
        }
    }


    private fun copyAssetToFile(assetName: String, dest: File) {
        context.assets.open(assetName).use { input ->
            dest.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        dest.setReadable(true, false)
    }

    fun createInteractiveSession(client: TerminalSessionClient): TerminalSession {
        val env = arrayOf(
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "HOME=$DEFAULT_HOME",
            "LANG=C.UTF-8",
            "DEBIAN_FRONTEND=dialog",
            "PATH=${supportDir.absolutePath}:/system/bin"
        )
        val args = arrayOf(
            "sh",
            launchScript.absolutePath,
            "/bin/su",
            "-w",
            "TERM,COLORTERM,LANG,TZ,BROCODE_ANDROID_REL,DEBIAN_FRONTEND",
            "-",
            DEFAULT_USER
        )
        return TerminalSession(
            busyboxBin,
            filesDir.absolutePath,
            args,
            env,
            2000,
            client
        )
    }

    fun createSshMirrorSession(
        port: Int,
        token: String,
        peer: String,
        client: TerminalSessionClient,
    ): TerminalSession {
        val safePeer = peer.replace(Regex("[^a-zA-Z0-9.:_-]"), "")
        val safeToken = token.replace(Regex("[^a-fA-F0-9]"), "")
        val env = arrayOf(
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "HOME=$DEFAULT_HOME",
            "LANG=C.UTF-8",
            "PATH=${supportDir.absolutePath}:/system/bin"
        )
        val args = arrayOf(
            "sh",
            launchScript.absolutePath,
            "/usr/bin/python3",
            "/usr/local/bin/bro-ssh-attach",
            port.toString(),
            safeToken,
            safePeer.ifBlank { "PC" }
        )
        return TerminalSession(
            busyboxBin,
            filesDir.absolutePath,
            args,
            env,
            2000,
            client
        )
    }

    fun execCommand(
        command: String,
        cwd: String = DEFAULT_HOME,
        timeoutSec: Long = 600L,
        keepBackground: Boolean = false,
        user: String = DEFAULT_USER,
    ): ExecResult {
        val startMs = System.currentTimeMillis()
        val cmdList = if (user == "root") {
            listOf(busyboxBin, "sh", launchScript.absolutePath, "/bin/bash", "-lc", command)
        } else {
            val wrapped = "cd \"${cwd.replace("\"", "\\\"")}\" 2>/dev/null || true; $command"
            listOf(
                busyboxBin,
                "sh",
                launchScript.absolutePath,
                "/bin/su",
                "-w",
                "TERM,COLORTERM,LANG,TZ,BROCODE_ANDROID_REL,DEBIAN_FRONTEND",
                "-",
                user,
                "-c",
                wrapped
            )
        }
        val pb = ProcessBuilder(cmdList)
        pb.directory(filesDir)
        val env = pb.environment()
        env.remove("LD_PRELOAD")
        env["BROCODE_CWD"] = cwd
        env["DEBIAN_FRONTEND"] = "noninteractive"
        if (keepBackground) {
            env["BROCODE_KEEP_BG"] = "1"
        }

        val proc = pb.start()
        proc.outputStream.close()

        val stdoutBuilder = StringBuilder()
        val stderrBuilder = StringBuilder()

        val outThread = Thread {
            try {
                proc.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        stdoutBuilder.append(buf, 0, n)
                    }
                }
            } catch (_: Throwable) {}
        }
        val errThread = Thread {
            try {
                proc.errorStream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        stderrBuilder.append(buf, 0, n)
                    }
                }
            } catch (_: Throwable) {}
        }
        outThread.start()
        errThread.start()

        val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        val exitCode = if (finished) {
            proc.exitValue()
        } else {
            proc.destroyForcibly()
            124
        }
        outThread.join(2000)
        errThread.join(2000)

        return ExecResult(
            exitCode = exitCode,
            stdout = stdoutBuilder.toString(),
            stderr = if (finished) stderrBuilder.toString() else stderrBuilder.toString() + "\n[BroCode] Command timed out after ${timeoutSec}s",
            durationMs = System.currentTimeMillis() - startMs,
        )
    }
}
