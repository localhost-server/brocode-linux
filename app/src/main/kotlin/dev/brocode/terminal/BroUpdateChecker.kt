package dev.brocode.terminal

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant

enum class UpdateState {
    CHECKING,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    REBUILD_AVAILABLE,
    LOCAL_AHEAD,
    ERROR,
}

data class UpdateCheckResult(
    val state: UpdateState,
    val message: String,
    val installedVersion: String,
    val latestTag: String? = null,
    val downloadUrl: String? = null,
    val releaseUrl: String = BroUpdateChecker.RELEASES_PAGE_URL,
    val localSha256Short: String? = null,
    val remoteSha256Short: String? = null,
)

object BroUpdateChecker {
    const val REPO_SLUG = "localhost-server/brocode-linux"
    const val RELEASES_API_URL = "https://api.github.com/repos/$REPO_SLUG/releases/latest"
    const val RELEASES_PAGE_URL = "https://github.com/$REPO_SLUG/releases"

    @Volatile
    private var cachedApkSha256: String? = null

    fun getInstalledVersion(context: Context): String {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pi.versionName ?: "0.1.0"
        } catch (_: Throwable) {
            "0.1.0"
        }
    }

    private fun getInstalledUpdateTimeMs(context: Context): Long {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pi.lastUpdateTime
        } catch (_: Throwable) {
            0L
        }
    }

    fun getInstalledApkSha256(context: Context): String? {
        cachedApkSha256?.let { return it }
        return try {
            val apkFile = File(context.applicationInfo.sourceDir)
            if (!apkFile.isFile) return null
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(apkFile).use { fis ->
                val buf = ByteArray(65536)
                var n: Int
                while (fis.read(buf).also { n = it } > 0) {
                    md.update(buf, 0, n)
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            cachedApkSha256 = hex
            hex
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        return cleaned.split(".").map { it.toIntOrNull() ?: 0 }
    }

    private fun compareVersions(a: String, b: String): Int {
        val pa = parseVersionParts(a)
        val pb = parseVersionParts(b)
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun checkLatestRelease(context: Context): UpdateCheckResult {
        val installedVer = getInstalledVersion(context)
        val localSha = getInstalledApkSha256(context)
        val localShort = localSha?.take(8)
        val installedAtMs = getInstalledUpdateTimeMs(context)

        return try {
            val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "BroCodeLinux/$installedVer")
            }
            val (code, body) = try {
                val c = conn.responseCode
                val b = (if (c in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    .orEmpty()
                c to b
            } finally {
                conn.disconnect()
            }

            if (code !in 200..299 || body.isBlank()) {
                return UpdateCheckResult(
                    state = UpdateState.ERROR,
                    message = "Unable to reach GitHub (HTTP $code)",
                    installedVersion = installedVer,
                    localSha256Short = localShort,
                )
            }

            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "").ifBlank { "v$installedVer" }
            val htmlUrl = json.optString("html_url", RELEASES_PAGE_URL).ifBlank { RELEASES_PAGE_URL }
            val assets = json.optJSONArray("assets")

            var apkDownloadUrl: String? = null
            var remoteSha: String? = null
            var remoteUpdatedMs = 0L

            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkDownloadUrl = asset.optString("browser_download_url", "").ifBlank { null }
                        val digest = asset.optString("digest", "")
                        if (digest.startsWith("sha256:", ignoreCase = true)) {
                            remoteSha = digest.substringAfter(":").trim().lowercase()
                        }
                        val updatedStr = asset.optString("updated_at", "")
                        if (updatedStr.isNotBlank()) {
                            remoteUpdatedMs = try {
                                Instant.parse(updatedStr).toEpochMilli()
                            } catch (_: Throwable) {
                                0L
                            }
                        }
                        break
                    }
                }
            }

            val remoteShort = remoteSha?.take(8)
            val targetUrl = apkDownloadUrl ?: htmlUrl
            val cmp = compareVersions(tagName, installedVer)

            when {
                cmp > 0 -> UpdateCheckResult(
                    state = UpdateState.UPDATE_AVAILABLE,
                    message = "Update available: $tagName",
                    installedVersion = installedVer,
                    latestTag = tagName,
                    downloadUrl = targetUrl,
                    releaseUrl = htmlUrl,
                    localSha256Short = localShort,
                    remoteSha256Short = remoteShort,
                )
                cmp == 0 && !remoteSha.isNullOrBlank() && remoteSha.equals(localSha, ignoreCase = true) -> UpdateCheckResult(
                    state = UpdateState.UP_TO_DATE,
                    message = "Up to date ($tagName)",
                    installedVersion = installedVer,
                    latestTag = tagName,
                    downloadUrl = targetUrl,
                    releaseUrl = htmlUrl,
                    localSha256Short = localShort,
                    remoteSha256Short = remoteShort,
                )
                cmp == 0 && !remoteSha.isNullOrBlank() && remoteUpdatedMs > installedAtMs + 60_000L -> UpdateCheckResult(
                    state = UpdateState.REBUILD_AVAILABLE,
                    message = "Newer build available for $tagName",
                    installedVersion = installedVer,
                    latestTag = tagName,
                    downloadUrl = targetUrl,
                    releaseUrl = htmlUrl,
                    localSha256Short = localShort,
                    remoteSha256Short = remoteShort,
                )
                cmp == 0 && !remoteSha.isNullOrBlank() -> UpdateCheckResult(
                    state = UpdateState.LOCAL_AHEAD,
                    message = "Local build ($tagName · ahead of GitHub)",
                    installedVersion = installedVer,
                    latestTag = tagName,
                    downloadUrl = targetUrl,
                    releaseUrl = htmlUrl,
                    localSha256Short = localShort,
                    remoteSha256Short = remoteShort,
                )
                else -> UpdateCheckResult(
                    state = UpdateState.UP_TO_DATE,
                    message = "Up to date (v$installedVer)",
                    installedVersion = installedVer,
                    latestTag = tagName,
                    downloadUrl = targetUrl,
                    releaseUrl = htmlUrl,
                    localSha256Short = localShort,
                    remoteSha256Short = remoteShort,
                )
            }
        } catch (_: Throwable) {
            UpdateCheckResult(
                state = UpdateState.ERROR,
                message = "Offline (could not check GitHub)",
                installedVersion = installedVer,
                localSha256Short = localShort,
            )
        }
    }
}
