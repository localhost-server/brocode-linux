package dev.brocode.terminal

import android.os.Environment
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Zero-Root Hybrid Native Compute Engine (Option 3 Prototype).
 *
 * Bridges two zero-root native execution paths running OUTSIDE PRoot (0% ptrace tax,
 * 100% Android 16 targetSdk=36 W^X & 16KB-page compliant):
 *   1. Native Host Multi-Core ARM64 NEON CPU + Raw-Syscall Filesystem Engine (libbro_compute.so)
 *   2. Native Android Vulkan 1.3 GPU Compute (libbro_compute.so -> /system/lib64/libvulkan.so)
 *   3. Native Host BusyBox Execution (lib_busybox.so outside PRoot)
 */
object BroNativeCompute {
    private const val TAG = "BroNativeCompute"

    @Volatile
    var loaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    private val vulkanLock = Any()
    private val cpuComputeLock = Any()

    init {
        try {
            System.loadLibrary("bro_compute")
            loaded = true
        } catch (t: Throwable) {
            loadError = t.message ?: t.toString()
            Log.e(TAG, "Failed to load libbro_compute.so", t)
        }
    }

    @JvmStatic
    private external fun nativeGpuInfo(): String

    @JvmStatic
    private external fun nativeGpuMatmul(n: Int, iterations: Int): String

    @JvmStatic
    private external fun nativeGpuFma(count: Int, iters: Int): String

    @JvmStatic
    private external fun nativeCpuMatmul(n: Int, threads: Int, iterations: Int): String

    @JvmStatic
    private external fun nativeFsBench(rootPath: String, hashContents: Boolean): String

    private fun parseSafeJson(raw: String): JSONObject {
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "Invalid native response: ${e.message}")
        }
    }

    fun gpuInfo(): JSONObject {
        if (!loaded) {
            return JSONObject().put("ok", false).put("vulkanAvailable", false).put("error", loadError ?: "libbro_compute not loaded")
        }
        return synchronized(vulkanLock) { parseSafeJson(nativeGpuInfo()) }
    }

    fun gpuMatmul(n: Int = 1024, iterations: Int = 5): JSONObject {
        if (!loaded) {
            return JSONObject().put("ok", false).put("error", loadError ?: "libbro_compute not loaded")
        }
        return synchronized(vulkanLock) {
            parseSafeJson(nativeGpuMatmul(n.coerceIn(64, 2048), iterations.coerceIn(1, 50)))
        }
    }

    fun gpuFma(threads: Int = 262144, iters: Int = 2000): JSONObject {
        if (!loaded) {
            return JSONObject().put("ok", false).put("error", loadError ?: "libbro_compute not loaded")
        }
        return synchronized(vulkanLock) {
            parseSafeJson(nativeGpuFma(threads.coerceIn(65536, 4194304), iters.coerceIn(100, 50000)))
        }
    }

    fun cpuMatmul(n: Int = 1024, threads: Int = Runtime.getRuntime().availableProcessors(), iterations: Int = 3): JSONObject {
        if (!loaded) {
            return JSONObject().put("ok", false).put("error", loadError ?: "libbro_compute not loaded")
        }
        return synchronized(cpuComputeLock) {
            parseSafeJson(nativeCpuMatmul(n.coerceIn(64, 2048), threads.coerceIn(1, 16), iterations.coerceIn(1, 20)))
        }
    }

    fun resolveUbuntuPathToHost(rootfsDir: File, ubuntuPath: String): File? {
        val cleaned = ubuntuPath.trim().ifBlank { "/home/bro" }
        val rootCanonical = rootfsDir.canonicalFile
        val rawTarget = if (cleaned.startsWith("/")) {
            File(rootCanonical, cleaned.removePrefix("/"))
        } else {
            File(File(rootCanonical, "home/bro"), cleaned)
        }
        val target = try {
            rawTarget.canonicalFile
        } catch (_: Exception) {
            return null
        }
        // Keep strictly inside rootfsDir (or /sdcard if resolved via ~/storage/* symlinks or /sdcard prefix)
        val rootPath = rootCanonical.path
        if (target.path == rootPath || target.path.startsWith("$rootPath/")) {
            return target
        }
        val extCanonical = try { Environment.getExternalStorageDirectory().canonicalFile.path } catch (_: Exception) { null }
        if (extCanonical != null && (target.path == extCanonical || target.path.startsWith("$extCanonical/"))) {
            return target
        }
        if (cleaned == "/sdcard" || cleaned.startsWith("/sdcard/")) {
            val sdTarget = try {
                File(Environment.getExternalStorageDirectory(), cleaned.removePrefix("/sdcard").removePrefix("/")).canonicalFile
            } catch (_: Exception) {
                return null
            }
            if (extCanonical != null && (sdTarget.path == extCanonical || sdTarget.path.startsWith("$extCanonical/"))) {
                return sdTarget
            }
        }
        return null
    }

    fun fsBench(rootfsDir: File, ubuntuPath: String, hashContents: Boolean): JSONObject {
        if (!loaded) {
            return JSONObject().put("ok", false).put("error", loadError ?: "libbro_compute not loaded")
        }
        val hostDir = resolveUbuntuPathToHost(rootfsDir, ubuntuPath)
            ?: return JSONObject().put("ok", false).put("error", "Path escapes Ubuntu rootfs")
        if (!hostDir.exists() || !hostDir.isDirectory) {
            return JSONObject().put("ok", false).put("error", "Directory not found: $ubuntuPath")
        }
        return parseSafeJson(nativeFsBench(hostDir.absolutePath, hashContents))
            .put("ubuntuPath", ubuntuPath)
    }

    private val allowedHostApplets = setOf(
        "find", "grep", "egrep", "fgrep", "awk", "sed", "wc", "sort", "uniq", "tr",
        "cut", "head", "tail", "cat", "ls", "stat", "du", "md5sum", "sha1sum",
        "sha256sum", "sha512sum", "tar", "gzip", "gunzip", "zcat", "xz", "unxz",
        "bzip2", "bunzip2", "cp", "mv", "rm", "mkdir", "diff", "cmp", "strings",
        "hexdump", "od", "base64"
    )

    fun nativeHostBusyboxExec(
        busyboxBin: String,
        rootfsDir: File,
        args: List<String>,
        ubuntuCwd: String,
        timeoutSec: Long = 120L
    ): JSONObject {
        if (args.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Missing command args")
        }
        val applet = args.first().trim()
        if (applet !in allowedHostApplets) {
            return JSONObject().put("ok", false).put("error", "Applet '$applet' is not permitted in native host exec")
        }
        for (a in args.drop(1)) {
            if (a.contains("shared_prefs") || a.contains("/data/data") || a.contains("/data/user") || a.contains("/proc/self")) {
                return JSONObject().put("ok", false).put("error", "Restricted host path rejected")
            }
            if (a.startsWith("/") && !a.startsWith("/sdcard")) {
                val resolved = resolveUbuntuPathToHost(rootfsDir, a)
                if (resolved == null) {
                    return JSONObject().put("ok", false).put("error", "Argument path escapes Ubuntu rootfs: $a")
                }
            }
        }
        val cwdFile = resolveUbuntuPathToHost(rootfsDir, ubuntuCwd)
            ?: return JSONObject().put("ok", false).put("error", "CWD escapes Ubuntu rootfs")
        if (!cwdFile.exists() || !cwdFile.isDirectory) {
            return JSONObject().put("ok", false).put("error", "CWD not found: $ubuntuCwd")
        }

        val cmd = mutableListOf(busyboxBin)
        cmd.addAll(args)

        val t0 = System.nanoTime()
        val pb = ProcessBuilder(cmd)
            .directory(cwdFile)
            .redirectErrorStream(false)
        val proc = pb.start()
        try { proc.outputStream.close() } catch (_: Exception) {}

        val stdoutBuf = StringBuilder()
        val stderrBuf = StringBuilder()
        val outThread = Thread {
            proc.inputStream.bufferedReader().use { r ->
                val buf = CharArray(8192)
                var total = 0
                while (true) {
                    val n = r.read(buf)
                    if (n <= 0) break
                    if (total < 1_048_576) {
                        val take = minOf(n, 1_048_576 - total)
                        stdoutBuf.append(buf, 0, take)
                        total += take
                    }
                }
            }
        }
        val errThread = Thread {
            proc.errorStream.bufferedReader().use { r ->
                val buf = CharArray(8192)
                var total = 0
                while (true) {
                    val n = r.read(buf)
                    if (n <= 0) break
                    if (total < 262_144) {
                        val take = minOf(n, 262_144 - total)
                        stderrBuf.append(buf, 0, take)
                        total += take
                    }
                }
            }
        }
        outThread.start()
        errThread.start()

        val finished = proc.waitFor(timeoutSec.coerceIn(1L, 300L), TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
        }
        outThread.join(2000)
        errThread.join(2000)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val exitCode = if (finished) proc.exitValue() else 124

        return JSONObject()
            .put("ok", finished && exitCode == 0)
            .put("engine", "native-host-zero-proot-busybox")
            .put("exitCode", exitCode)
            .put("timedOut", !finished)
            .put("elapsedMs", String.format(Locale.US, "%.3f", elapsedMs).toDouble())
            .put("stdout", stdoutBuf.toString())
            .put("stderr", stderrBuf.toString())
    }
}
