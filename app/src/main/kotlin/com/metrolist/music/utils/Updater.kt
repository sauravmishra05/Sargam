/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.metrolist.music.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import timber.log.Timber

internal data class ApkIdentity(
    val packageName: String,
    val signerCertificateSha256: List<String>
)

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val description: String,
    val releaseDate: String,
    val assets: List<ReleaseAsset>,
    val isCritical: Boolean = description.contains("[critical]", ignoreCase = true) || description.contains("[security]", ignoreCase = true)
) {
    val cleanedDescription: String
        get() = cleanReleaseNotes(description)

    companion object {
        fun cleanReleaseNotes(raw: String): String {
            if (raw.isBlank()) return raw
            val lines = raw.lines().mapNotNull { line ->
                val trimmed = line.trim()
                val lower = trimmed.lowercase()
                if (lower.startsWith("released by") ||
                    lower.startsWith("new contributors:") ||
                    lower.startsWith("contributors:")
                ) {
                    null
                } else {
                    var processed = line.replace(Regex("""\s*\(@[A-Za-z0-9_-]+(?:\s+@[A-Za-z0-9_-]+)*\)"""), "")
                    processed = processed.replace(Regex("""(?<=\s|^)@[A-Za-z0-9_-]+\b"""), "")
                    processed = processed
                        .replace("Metrolist-KMP", "Sargam KMP")
                        .replace("Metrolist KMP", "Sargam KMP")
                        .replace("Metrolist", "Sargam")
                    processed
                }
            }
            return lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        }
    }
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val size: Long,
    val architecture: String,
    val variant: String, // "foss" or "gms"
    val sha256: String = ""
)

object Updater {
    @set:androidx.annotation.VisibleForTesting
    var client = HttpClient()
    @set:androidx.annotation.VisibleForTesting
    internal var httpConnectionFactory: (URL) -> HttpURLConnection = {
        it.openConnection() as HttpURLConnection
    }
    var lastCheckTime = -1L
        private set
    
    private var cachedReleaseInfo: ReleaseInfo? = null
    private var cachedAllReleases: List<ReleaseInfo> = emptyList()
    
    private const val CHECK_INTERVAL_MILLIS = 2 * 60 * 60 * 1000L // 2 hours
    private const val GITHUB_API_BASE = "https://api.github.com/repos/sauravmishra05/Sargam"
    private const val TRUSTED_PACKAGE_NAME = "com.metrolist.music"
    private const val TRUSTED_SIGNER_SHA256 = "5d5524b7daec75e2b8843587c615b2143af09b9381708f8e7d47a341197a982c"
    const val KMP_APK_NAME = "Sargam.apk"

    @set:androidx.annotation.VisibleForTesting
    internal var apkIdentityReader: (Context, File) -> ApkIdentity? = ::readApkIdentity

    /**
     * Extracts a clean semantic version string from tag_name or release_name.
     * Example: "v13.7.0" or "Sargam 13.7.0" -> "13.7.0"
     */
    fun extractVersionName(tagName: String, releaseName: String): String {
        val tagCleaned = tagName.trim().removePrefix("v").removePrefix("V")
        if (tagCleaned.matches(Regex("""\d+(\.\d+)+.*"""))) {
            return tagCleaned
        }
        val match = Regex("""\d+(\.\d+)+""").find(releaseName)
        if (match != null) {
            return match.value
        }
        return tagCleaned.ifBlank { releaseName }
    }

    /**
     * Compares two version strings.
     * Returns: 1 if v1 > v2, -1 if v1 < v2, 0 if equal
     */
    fun compareVersions(v1: String, v2: String): Int {
        val v1Parts = v1.removePrefix("v").removePrefix("V").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val v2Parts = v2.removePrefix("v").removePrefix("V").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val maxLength = maxOf(v1Parts.size, v2Parts.size)
        
        for (i in 0 until maxLength) {
            val part1 = v1Parts.getOrNull(i) ?: 0
            val part2 = v2Parts.getOrNull(i) ?: 0
            when {
                part1 > part2 -> return 1
                part1 < part2 -> return -1
            }
        }
        return 0
    }

    /**
     * Checks if the latest version is newer than the current version.
     * Returns true if an update is available (latestVersion > currentVersion)
     */
    fun isUpdateAvailable(currentVersion: String, latestVersion: String): Boolean {
        return compareVersions(latestVersion, currentVersion) > 0
    }

    /**
     * Get the current app's architecture and variant
     */
    private fun getCurrentAppVariant(): Pair<String, String> {
        val architecture = BuildConfig.ARCHITECTURE
        val variant = if (BuildConfig.CAST_AVAILABLE) "gms" else "foss"
        return architecture to variant
    }

    /**
     * Safely extracts a 64-character hex SHA-256 digest from a string, supporting "sha256:<hash>" format.
     */
    fun extractSha256(hashStr: String): String {
        val trimmed = hashStr.trim()
        val cleaned = if (trimmed.startsWith("sha256:", ignoreCase = true)) {
            trimmed.substringAfter(':').trim()
        } else {
            trimmed
        }
        return if (cleaned.length == 64 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            cleaned
        } else {
            ""
        }
    }

    private val supportedApkNames = setOf(
        "Sargam.apk",
        "Sargam-with-Google-Cast.apk",
        "app-universal-release.apk",
        "app-universal-with-Google-Cast.apk"
    )

    private fun isOfficialSargamAssetUrl(urlStr: String, expectedAssetName: String? = null): Boolean {
        val uri = try {
            URI(urlStr)
        } catch (_: Exception) {
            return false
        }
        if (uri.isOpaque || uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1 && uri.port != 443) {
            return false
        }
        if (uri.host?.equals("github.com", ignoreCase = true) != true) return false
        if (uri.rawFragment != null || uri.rawPath != uri.path || uri.rawQuery != null) return false

        val parts = uri.path.orEmpty().split('/').drop(1)
        if (parts.size != 6 ||
            parts[0] != "sauravmishra05" ||
            parts[1] != "Sargam" ||
            parts[2] != "releases" ||
            parts[3] != "download" ||
            parts[4].isBlank() ||
            !parts[4].matches(Regex("[A-Za-z0-9._-]+")) ||
            parts[5] !in supportedApkNames
        ) {
            return false
        }
        return expectedAssetName == null || parts[5] == expectedAssetName
    }

    private fun isTrustedReleaseRedirectUrl(urlStr: String): Boolean {
        val uri = try {
            URI(urlStr)
        } catch (_: Exception) {
            return false
        }
        if (uri.isOpaque || uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1 && uri.port != 443) {
            return false
        }
        if (uri.rawFragment != null || uri.rawPath != uri.path) return false

        val host = uri.host?.lowercase() ?: return false
        if (host != "objects.githubusercontent.com" && host != "release-assets.githubusercontent.com") {
            return false
        }
        val path = uri.path.orEmpty()
        return (path.startsWith("/github-production-release-asset/") ||
            path.startsWith("/github-production-release-asset-")) &&
            '\\' !in path &&
            path.split('/').none { it == "." || it == ".." }
    }

    /**
     * Validates download URLs and redirect destinations to allow only official HTTPS GitHub release hosts.
     */
    fun isValidDownloadUrl(urlStr: String): Boolean {
        return isOfficialSargamAssetUrl(urlStr) || isTrustedReleaseRedirectUrl(urlStr)
    }

    /**
     * Extracts SHA-256 for a specific asset name from JSON metadata or release body notes.
     * Enforces mandatory valid 64-character hex digest. Returns empty string if unavailable.
     */
    fun extractSha256ForAsset(assetName: String, assetJson: JSONObject, releaseBody: String): String {
        val rawHash = if (assetJson.has("sha256")) assetJson.optString("sha256", "") else assetJson.optString("digest", "")
        val directHash = extractSha256(rawHash)
        if (directHash.isNotBlank()) return directHash

        if (releaseBody.isBlank()) return ""

        // Search release body text for a line mentioning assetName with a 64-char hex string
        val lines = releaseBody.lines()
        for (line in lines) {
            if (!line.contains(assetName, ignoreCase = true)) continue
            val hexMatch = Regex("""\b[0-9a-fA-F]{64}\b""").find(line)
            if (hexMatch != null) {
                return hexMatch.value.lowercase(java.util.Locale.US)
            }
        }
        return ""
    }

    /**
     * Parse release assets from GitHub API response
     */
    fun parseAssets(assetsArray: JSONArray, releaseBody: String = ""): List<ReleaseAsset> {
        val assets = mutableListOf<ReleaseAsset>()
        
        for (i in 0 until assetsArray.length()) {
            val asset = assetsArray.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            
            // Skip non-APK files
            if (!name.endsWith(".apk", ignoreCase = true)) continue

            if (name !in supportedApkNames) {
                Timber.tag("Updater").w("Skipping unrecognized APK asset: $name")
                continue
            }

            val downloadUrl = asset.optString("browser_download_url", "")
            if (!isOfficialSargamAssetUrl(downloadUrl, name)) continue

            val size = asset.optLong("size", 0L)
            val sha256 = extractSha256ForAsset(name, asset, releaseBody)
            if (sha256.isBlank()) {
                Timber.tag("Updater").w("Skipping APK asset with missing or malformed SHA-256: $name")
                continue
            }
            
            // Parse architecture and variant from Sargam release filename
            val (arch, variant) = when {
                name == "Sargam-with-Google-Cast.apk" ||
                    name == "app-universal-with-Google-Cast.apk" -> "universal" to "gms"

                name == "Sargam.apk" ||
                    name == "app-universal-release.apk" -> "universal" to "foss"

                else -> null to null
            }

            if (arch == null || variant == null) {
                Timber.tag("Updater").w("Skipping unrecognized APK asset: $name")
                continue
            }

            assets.add(ReleaseAsset(name, downloadUrl, size, arch, variant, sha256))
        }
        
        return assets
    }

    /**
     * Fetch latest release from official Sargam GitHub API
     */
    suspend fun getLatestRelease(forceRefresh: Boolean = false): Result<ReleaseInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (cachedReleaseInfo != null && !forceRefresh) {
                    return@runCatching cachedReleaseInfo!!
                }

                val response = client.get("$GITHUB_API_BASE/releases/latest")
                val statusCode = response.status.value
                val responseText = response.bodyAsText()

                if (statusCode == 403 || responseText.contains("API rate limit exceeded", ignoreCase = true)) {
                    throw java.io.IOException("GitHub API rate limit exceeded. Please try again later.")
                }

                if (statusCode == 404) {
                    throw java.io.IOException(
                        "HTTP 404 from the official Sargam release endpoint; repository and release availability could not be verified"
                    )
                }

                if (statusCode != 200) {
                    throw java.io.IOException("HTTP $statusCode from $GITHUB_API_BASE")
                }

                val json = JSONObject(responseText)

                if (!json.has("tag_name")) {
                    val msg = json.optString("message", "Invalid release metadata")
                    throw java.io.IOException(msg)
                }

                val tagName = json.optString("tag_name", "")
                val rawName = json.optString("name", "")
                val parsedVersionName = extractVersionName(tagName, rawName)
                val body = json.optString("body", "")

                val releaseInfo = ReleaseInfo(
                    tagName = tagName,
                    versionName = parsedVersionName,
                    description = body,
                    releaseDate = json.optString("published_at", ""),
                    assets = parseAssets(json.optJSONArray("assets") ?: JSONArray(), body)
                )

                cachedReleaseInfo = releaseInfo
                lastCheckTime = System.currentTimeMillis()
                releaseInfo
            }
        }

    /**
     * Fetch all releases from official Sargam GitHub API (paginated)
     */
    suspend fun getAllReleases(forceRefresh: Boolean = false): Result<List<ReleaseInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (cachedAllReleases.isNotEmpty() && !forceRefresh) {
                    return@runCatching cachedAllReleases
                }

                val releases = mutableListOf<ReleaseInfo>()
                var page = 1
                var hasMore = true

                while (hasMore && page <= 10) {
                    val response = client.get("$GITHUB_API_BASE/releases?page=$page&per_page=30")
                    val statusCode = response.status.value
                    val responseText = response.bodyAsText()

                    if (statusCode == 403 || responseText.contains("API rate limit exceeded", ignoreCase = true)) {
                        throw java.io.IOException("GitHub API rate limit exceeded. Please try again later.")
                    }

                    if (statusCode == 404) {
                        throw java.io.IOException(
                            "HTTP 404 from the official Sargam release endpoint; repository and release availability could not be verified"
                        )
                    }

                    if (statusCode != 200) {
                        break
                    }

                    if (responseText.isBlank() || !responseText.trim().startsWith("[")) {
                        break
                    }

                    val json = JSONArray(responseText)
                    if (json.length() == 0) {
                        hasMore = false
                        break
                    }

                    for (i in 0 until json.length()) {
                        val releaseObj = json.optJSONObject(i) ?: continue
                        if (releaseObj.has("tag_name")) {
                            val tagName = releaseObj.optString("tag_name", "")
                            val rawName = releaseObj.optString("name", "")
                            val parsedVersionName = extractVersionName(tagName, rawName)
                            val body = releaseObj.optString("body", "")

                            releases.add(
                                ReleaseInfo(
                                    tagName = tagName,
                                    versionName = parsedVersionName,
                                    description = body,
                                    releaseDate = releaseObj.optString("published_at", ""),
                                    assets = parseAssets(releaseObj.optJSONArray("assets") ?: JSONArray(), body)
                                )
                            )
                        }
                    }

                    page++
                }

                if (releases.isNotEmpty()) {
                    cachedAllReleases = releases
                    return@runCatching releases
                } else {
                    throw java.io.IOException("No releases found on official Sargam repository")
                }
            }
        }

    /**
     * KMP releases disabled for Sargam.
     */
    suspend fun getLatestKmpRelease(): Result<ReleaseInfo?> = Result.success(null)

    fun verifySha256(file: File, expectedSha256: String): Boolean {
        val digestHex = extractSha256(expectedSha256)
        if (digestHex.length != 64) return false
        if (!file.exists() || !file.isFile || file.length() == 0L) return false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            val calculatedHash = digest.digest().joinToString("") { "%02x".format(it) }
            calculatedHash.equals(digestHex, ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    internal fun isTrustedApkIdentity(identity: ApkIdentity?): Boolean =
        matchesApkIdentity(identity, TRUSTED_PACKAGE_NAME, TRUSTED_SIGNER_SHA256)

    internal fun matchesApkIdentity(
        identity: ApkIdentity?,
        expectedPackageName: String,
        expectedSignerSha256: String
    ): Boolean =
        identity != null &&
            identity.packageName == expectedPackageName &&
            identity.signerCertificateSha256.size == 1 &&
            identity.signerCertificateSha256.single().equals(expectedSignerSha256, ignoreCase = true)

    internal fun readApkIdentity(context: Context, apkFile: File): ApkIdentity? {
        if (!apkFile.exists() || !apkFile.isFile || apkFile.length() == 0L) return null

        return try {
            val packageManager = context.packageManager
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageManager.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.GET_SIGNATURES
                )
            } ?: return null

            val signerCertificates = getCurrentSignerCertificates(packageInfo) ?: return null
            createApkIdentity(packageInfo.packageName, signerCertificates)
        } catch (e: Exception) {
            Timber.tag("Updater").e(e, "Could not inspect downloaded APK identity")
            null
        }
    }

    internal fun createApkIdentity(
        packageName: String?,
        signerCertificates: Array<android.content.pm.Signature>?
    ): ApkIdentity? {
        if (packageName.isNullOrBlank() || signerCertificates.isNullOrEmpty()) return null
        return ApkIdentity(
            packageName = packageName,
            signerCertificateSha256 = signerCertificates.map { signature ->
                MessageDigest.getInstance("SHA-256")
                    .digest(signature.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }
        )
    }

    @Suppress("DEPRECATION")
    private fun getCurrentSignerCertificates(packageInfo: PackageInfo): Array<android.content.pm.Signature>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.signingInfo?.apkContentsSigners
        } else {
            packageInfo.signatures
        }

    internal fun verifyApkIdentity(context: Context, apkFile: File): Boolean =
        isTrustedApkIdentity(apkIdentityReader(context, apkFile))

    suspend fun downloadAndVerifyApkWithProgress(
        context: Context,
        downloadUrl: String,
        expectedSha256: String,
        onProgress: (Float) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val tempApkFile = File(context.cacheDir, "sargam_update_installer.apk")
        if (tempApkFile.exists() && !tempApkFile.delete()) {
            Timber.tag("Updater").e("Refusing download: Could not remove stale temporary APK")
            return@withContext null
        }

        val digestHex = extractSha256(expectedSha256)
        if (digestHex.length != 64) {
            Timber.tag("Updater").e("Refusing download: Missing or invalid 64-char SHA-256 digest")
            return@withContext null
        }

        if (!isOfficialSargamAssetUrl(downloadUrl)) {
            Timber.tag("Updater").e("Refusing download: Invalid or unsafe URL: $downloadUrl")
            return@withContext null
        }

        var verified = false
        var connection: HttpURLConnection? = null
        try {
            var currentUrl = downloadUrl
            var redirects = 0

            while (true) {
                val url = URL(currentUrl)
                connection = httpConnectionFactory(url)
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                val statusCode = connection.responseCode

                if (statusCode in 300..399) {
                    val locationHeader = connection.getHeaderField("Location") ?: run {
                        connection.disconnect()
                        Timber.tag("Updater").e("Redirect missing Location header")
                        return@withContext null
                    }

                    val nextUrl = try {
                        URL(URL(currentUrl), locationHeader).toString()
                    } catch (_: Exception) {
                        connection.disconnect()
                        Timber.tag("Updater").e("Invalid redirect Location header: $locationHeader")
                        return@withContext null
                    }

                    connection.disconnect()

                    if (!isTrustedReleaseRedirectUrl(nextUrl)) {
                        Timber.tag("Updater").e("Refusing redirect to unsafe destination: $nextUrl")
                        return@withContext null
                    }

                    currentUrl = nextUrl
                    redirects++
                    if (redirects > 5) {
                        Timber.tag("Updater").e("Exceeded maximum allowed redirects (5)")
                        return@withContext null
                    }
                    continue
                }

                if (statusCode != HttpURLConnection.HTTP_OK) {
                    Timber.tag("Updater").e("Refusing download: Expected HTTP 200 but got $statusCode")
                    return@withContext null
                }

                val contentLength = connection.contentLengthLong
                var bytesDownloaded = 0L
                connection.inputStream.use { input ->
                    tempApkFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            bytesDownloaded += bytesRead
                            if (contentLength > 0) {
                                val progress = (bytesDownloaded.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
                                withContext(Dispatchers.Main) {
                                    onProgress(progress)
                                }
                            }
                        }
                    }
                }

                if (!verifySha256(tempApkFile, digestHex)) {
                    Timber.tag("Updater").e("Mandatory SHA-256 digest mismatch. Deleting temporary download.")
                    return@withContext null
                }

                if (!verifyApkIdentity(context, tempApkFile)) {
                    Timber.tag("Updater").e("Refusing APK with unexpected package name or signing certificate")
                    return@withContext null
                }

                verified = true
                return@withContext tempApkFile
            }
            null
        } catch (e: Exception) {
            Timber.tag("Updater").e(e, "APK download or verification failed")
            null
        } finally {
            connection?.disconnect()
            if (!verified && tempApkFile.exists() && !tempApkFile.delete()) {
                Timber.tag("Updater").e("Failed to delete unverified temporary APK")
            }
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        downloadUrl: String,
        expectedSha256: String
    ): File? = downloadAndVerifyApkWithProgress(context, downloadUrl, expectedSha256) { }

    fun launchApkInstaller(context: Context, apkFile: File, expectedSha256: String): Boolean {
        if (!verifySha256(apkFile, expectedSha256) || !verifyApkIdentity(context, apkFile)) {
            Timber.tag("Updater").e("Refusing to launch installer for an APK that failed identity or checksum verification")
            if (apkFile.exists() && !apkFile.delete()) {
                Timber.tag("Updater").e("Failed to delete rejected APK: ${apkFile.absolutePath}")
            }
            return false
        }

        try {
            Timber.tag("Updater").i("Launching PackageInstaller for APK: ${apkFile.absolutePath} (size: ${apkFile.length()} bytes)")
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.provider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return true
        } catch (e: Exception) {
            Timber.tag("Updater").e(e, "Failed to launch PackageInstaller for APK: ${apkFile.absolutePath}")
            return false
        }
    }

    fun getReleaseAssetForCurrentVariant(releaseInfo: ReleaseInfo): ReleaseAsset? {
        val (currentArch, currentVariant) = getCurrentAppVariant()
        return releaseInfo.assets.find { it.architecture == currentArch && it.variant == currentVariant }
    }

    suspend fun downloadAndInstallUpdate(context: Context): Boolean = withContext(Dispatchers.IO) {
        val releaseResult = getLatestRelease(forceRefresh = true)
        if (releaseResult.isFailure) return@withContext false
        val releaseInfo = releaseResult.getOrThrow()
        val asset = getReleaseAssetForCurrentVariant(releaseInfo) ?: return@withContext false
        val verifiedApk = downloadAndVerifyApk(context, asset.downloadUrl, asset.sha256)
        if (verifiedApk != null) {
            withContext(Dispatchers.Main) {
                launchApkInstaller(context, verifiedApk, asset.sha256)
            }
        } else false
    }

    /**
     * Get the download URL for the correct app variant
     */
    fun getDownloadUrlForCurrentVariant(releaseInfo: ReleaseInfo): String? {
        val (currentArch, currentVariant) = getCurrentAppVariant()
        
        return releaseInfo.assets
            .find { it.architecture == currentArch && it.variant == currentVariant }
            ?.downloadUrl
    }

    /**
     * Get all available download URLs for a release
     */
    fun getAllDownloadUrls(releaseInfo: ReleaseInfo): Map<String, String> {
        return releaseInfo.assets.associate { "${it.architecture}-${it.variant}" to it.downloadUrl }
    }

    /**
     * Check if update is needed (respects 2-hour cache)
     */
    suspend fun checkForUpdate(forceRefresh: Boolean = false): Result<Pair<ReleaseInfo?, Boolean>> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Check if we should fetch (2 hour interval)
                val shouldFetch = forceRefresh || 
                    (System.currentTimeMillis() - lastCheckTime) > CHECK_INTERVAL_MILLIS
                
                if (!shouldFetch && cachedReleaseInfo != null) {
                    val hasUpdate = isUpdateAvailable(
                        BuildConfig.VERSION_NAME,
                        cachedReleaseInfo!!.versionName
                    )
                    return@runCatching cachedReleaseInfo!! to hasUpdate
                }
                
                val result = getLatestRelease(forceRefresh = true)
                if (result.isSuccess) {
                    val releaseInfo = result.getOrThrow()
                    val hasUpdate = isUpdateAvailable(
                        BuildConfig.VERSION_NAME,
                        releaseInfo.versionName
                    )
                    releaseInfo to hasUpdate
                } else {
                    throw result.exceptionOrNull() ?: Exception("Unknown error")
                }
            }
        }

    /**
     * Get the download URL for the correct app variant
     * Returns null if no matching asset is found
     */
    fun getLatestDownloadUrl(): String? {
        return cachedReleaseInfo?.let { getDownloadUrlForCurrentVariant(it) }
    }
    
    /**
     * Get the latest release info (cached)
     */
    fun getCachedLatestRelease(): ReleaseInfo? = cachedReleaseInfo
}
