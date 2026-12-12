package dev.mate.assistant

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.mate.network.HttpRequestSpec
import dev.mate.network.NetworkMode
import dev.mate.tools.JsonCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Long,
    val downloadUrl: String,
    val assetName: String,
    val releaseNotes: String
)

internal sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val currentVersion: String, val currentCode: Long) : AppUpdateState
    data class Available(val release: GitHubReleaseInfo) : AppUpdateState
    data class Downloading(val progressPct: Int, val assetName: String) : AppUpdateState
    data class ReadyToInstall(val apkFile: File, val versionName: String) : AppUpdateState
    data class PermissionRequired(val apkFile: File, val versionName: String) : AppUpdateState
    data class Error(val message: String) : AppUpdateState
}

/**
 * In-app updater powered by GitHub Releases built by GitHub Actions.
 * Strictly honors Privacy Mode and NetworkPolicyGate allowlisting.
 */
internal class AppUpdater(private val app: MateApp) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state = _state.asStateFlow()

    suspend fun checkForUpdates(allowEnableNetwork: Boolean = false) = withContext(Dispatchers.IO) {
        if (app.preferences.privacyMode) {
            _state.value = AppUpdateState.Error("Disable Privacy Mode to check GitHub Releases for updates.")
            return@withContext
        }
        if (allowEnableNetwork) {
            if (app.network.currentMode() != NetworkMode.ALLOWLISTED_CONNECTORS) {
                app.preferences.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
            }
            app.network.addAllowlistedHost(GITHUB_API_HOST)
        }
        if (!app.network.isNetworkEnabled() ||
            app.network.currentMode() != NetworkMode.ALLOWLISTED_CONNECTORS ||
            GITHUB_API_HOST !in app.network.allowlistedHosts()
        ) {
            _state.value = AppUpdateState.Error("Allowlist api.github.com in Allowlisted Connectors mode first.")
            return@withContext
        }

        _state.value = AppUpdateState.Checking
        runCatching {
            val resp = app.network.httpClient.execute(
                HttpRequestSpec(
                    url = LATEST_RELEASE_URL,
                    method = "GET",
                    headers = mapOf(
                        "Accept" to "application/vnd.github+json",
                        "User-Agent" to "MateAgent-Android/${BuildConfig.VERSION_NAME}"
                    ),
                    toolId = "app.updater",
                    requiredHttpsHost = GITHUB_API_HOST,
                    timeoutMs = 15_000,
                    maxResponseBytes = 256 * 1024
                )
            )
            if (resp.statusCode == 404) {
                _state.value = AppUpdateState.UpToDate(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
                return@withContext
            }
            if (resp.statusCode !in 200..299) {
                throw IllegalStateException("GitHub API returned HTTP ${resp.statusCode}")
            }
            val parsed = parseLatestRelease(resp.body, BuildConfig.VERSION_CODE.toLong())
            if (parsed == null) {
                _state.value = AppUpdateState.UpToDate(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
            } else {
                _state.value = AppUpdateState.Available(parsed)
            }
        }.onFailure { err ->
            _state.value = AppUpdateState.Error(err.message ?: "Update check failed")
        }
    }

    suspend fun downloadAndInstall(release: GitHubReleaseInfo) = withContext(Dispatchers.IO) {
        if (app.preferences.privacyMode || !app.network.isNetworkEnabled()) {
            _state.value = AppUpdateState.Error("Download blocked by Privacy Mode or Offline policy.")
            return@withContext
        }
        _state.value = AppUpdateState.Downloading(0, release.assetName)
        runCatching {
            val updatesDir = File(app.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, "mate-update.apk")
            downloadWithSafeRedirects(release.downloadUrl, apkFile) { pct ->
                _state.value = AppUpdateState.Downloading(pct, release.assetName)
            }
            if (!apkFile.exists() || apkFile.length() < 1024L) {
                throw IllegalStateException("Downloaded APK is invalid or empty.")
            }
            // Verify ZIP/APK signature magic header ('PK')
            apkFile.inputStream().use { ins ->
                val b0 = ins.read()
                val b1 = ins.read()
                if (b0 != 0x50 || b1 != 0x4B) {
                    apkFile.delete()
                    throw IllegalStateException("Downloaded file is not a valid Android APK archive.")
                }
            }
            launchInstall(apkFile, release.versionName)
        }.onFailure { err ->
            _state.value = AppUpdateState.Error(err.message ?: "Failed to download update")
        }
    }

    fun launchInstall(apkFile: File, versionName: String) {
        if (!apkFile.exists()) {
            _state.value = AppUpdateState.Error("Downloaded APK not found.")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !app.packageManager.canRequestPackageInstalls()) {
            _state.value = AppUpdateState.PermissionRequired(apkFile, versionName)
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${app.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(permIntent)
            return
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        _state.value = AppUpdateState.ReadyToInstall(apkFile, versionName)
        app.startActivity(installIntent)
    }

    private fun downloadWithSafeRedirects(
        startUrl: String,
        targetFile: File,
        onProgress: (Int) -> Unit
    ) {
        var currentUrl = startUrl
        for (hop in 0..4) {
            val uri = URI(currentUrl)
            val host = uri.host?.lowercase().orEmpty()
            require(uri.scheme.equals("https", ignoreCase = true)) { "Update URL must use HTTPS." }
            require(isTrustedDownloadHost(host)) { "Untrusted update download host: $host" }
            val resolved = InetAddress.getAllByName(host)
            require(
                resolved.isNotEmpty() && resolved.all { addr ->
                    !addr.isAnyLocalAddress && !addr.isLoopbackAddress && !addr.isLinkLocalAddress &&
                        !addr.isSiteLocalAddress && !addr.isMulticastAddress
                }
            ) {
                "Download host resolved to non-public address."
            }

            val conn = (URL(currentUrl).openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "MateAgent-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/octet-stream")
            }
            try {
                conn.connect()
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect missing Location header")
                    currentUrl = uri.resolve(loc).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Download failed with HTTP $code")
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                val buf = ByteArray(16 * 1024)
                conn.inputStream.use { input ->
                    FileOutputStream(targetFile).use { out ->
                        while (true) {
                            if (app.preferences.privacyMode) {
                                throw SecurityException("Download aborted: Privacy Mode enabled.")
                            }
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            if (total > 0) {
                                onProgress(((downloaded * 100L) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
                onProgress(100)
                return
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Too many redirects while downloading update APK.")
    }

    companion object {
        const val GITHUB_API_HOST = "api.github.com"
        const val REPO_PATH = "Ahmad-Hassan-421/Project-Mate"
        const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO_PATH/releases/latest"

        fun isTrustedDownloadHost(host: String): Boolean {
            val h = host.lowercase()
            return h == "github.com" || h == "api.github.com" || h.endsWith(".githubusercontent.com")
        }

        fun parseLatestRelease(json: String, currentVersionCode: Long): GitHubReleaseInfo? {
            val root = JsonCodec.parseStrictObject(json).getOrNull() ?: return null
            if (root["draft"] == true) return null
            val tag = root["tag_name"]?.toString()?.trim().orEmpty()
            val body = root["body"]?.toString().orEmpty()
            val assets = (root["assets"] as? List<*>) ?: return null
            val apkAsset = assets.mapNotNull { it as? Map<*, *> }.firstOrNull { asset ->
                val name = asset["name"]?.toString().orEmpty().lowercase()
                name.endsWith(".apk")
            } ?: return null

            val url = apkAsset["browser_download_url"]?.toString()?.trim().orEmpty()
            if (!url.startsWith("https://")) return null
            val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            if (!isTrustedDownloadHost(host)) return null

            val remoteCode = extractVersionCode(tag, body) ?: return null
            if (remoteCode <= currentVersionCode) return null

            val versionName = tag.removePrefix("v").ifBlank { remoteCode.toString() }
            return GitHubReleaseInfo(
                tagName = tag,
                versionName = versionName,
                versionCode = remoteCode,
                downloadUrl = url,
                assetName = apkAsset["name"]?.toString() ?: "MateAgent-update.apk",
                releaseNotes = body.take(400)
            )
        }

        internal fun extractVersionCode(tag: String, body: String): Long? {
            Regex("versionCode\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE).find(body)
                ?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            Regex("(?:build|code)[._-]?(\\d+)$", RegexOption.IGNORE_CASE).find(tag)
                ?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            val parts = tag.removePrefix("v").split('.').mapNotNull { it.filter(Char::isDigit).toLongOrNull() }
            if (parts.size >= 3) return parts[0] * 10000L + parts[1] * 100L + parts[2]
            return null
        }
    }
}
