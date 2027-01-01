package com.metrolist.music.utils

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import android.os.StatFs
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class UpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun resetUpdaterTestHooks() {
        Updater.cancelActiveDownload()
        Updater.client.close()
        Updater.client = HttpClient()
        Updater.httpConnectionFactory = { it.openConnection() as HttpURLConnection }
        Updater.apkIdentityReader = { context, file -> Updater.readApkIdentity(context, file) }
        Updater.apkUriProvider = { context, file ->
            FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
        }
        Updater.availableStorageBytesProvider = { dir ->
            try {
                val statFsAvailable = StatFs(dir.absolutePath).availableBytes
                if (statFsAvailable > 0L) statFsAvailable else dir.usableSpace
            } catch (_: Exception) {
                dir.usableSpace.takeIf { it > 0L } ?: Long.MAX_VALUE
            }
        }
        Updater.progressDispatcher = Dispatchers.Main
        Updater.clearCache()
    }

    @Test
    fun `version comparison identifies updates correctly`() {
        assertEquals(0, Updater.compareVersions("13.7.0", "13.7.0"))
        assertEquals(-1, Updater.compareVersions("13.7.0", "13.8.0"))
        assertEquals(1, Updater.compareVersions("13.8.0", "13.7.0"))
        assertEquals(-1, Updater.compareVersions("v13.6.6", "v13.7.0"))

        assertFalse(Updater.isUpdateAvailable("13.7.0", "13.7.0"))
        assertTrue(Updater.isUpdateAvailable("13.7.0", "13.8.0"))
        assertFalse(Updater.isUpdateAvailable("13.8.0", "13.7.0"))
    }

    @Test
    fun `extractVersionName parses version tags and release titles`() {
        assertEquals("13.7.0", Updater.extractVersionName("v13.7.0", "13.7.0"))
        assertEquals("13.7.0", Updater.extractVersionName("v13.7.0", "Sargam Release 13.7.0"))
        assertEquals("13.8.1", Updater.extractVersionName("v13.8.1", ""))
    }

    @Test
    fun `parseAssets rejects Metrolist APKs and extracts Sargam assets`() {
        val assetsJson = JSONArray("""[
            {
                "name": "Metrolist.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Metrolist.apk",
                "size": 25000000
            },
            {
                "name": "Metrolist-with-Google-Cast.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Metrolist-with-Google-Cast.apk",
                "size": 27000000
            },
            {
                "name": "Sargam.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk",
                "size": 25000000,
                "sha256": "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
            },
            {
                "name": "Sargam-with-Google-Cast.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam-with-Google-Cast.apk",
                "size": 27000000,
                "sha256": "fa53a5dc39151924f128a67df16ca18e6202c6e9a4041dc1a27aa6e26d588646"
            }
        ]""")

        val assets = Updater.parseAssets(assetsJson)

        // Metrolist assets must be rejected by the guard
        assertNull(assets.find { it.name == "Metrolist.apk" })
        assertNull(assets.find { it.name == "Metrolist-with-Google-Cast.apk" })

        // Sargam assets must be accepted
        assertEquals(2, assets.size)

        val fossAsset = assets.find { it.name == "Sargam.apk" }
        assertNotNull(fossAsset)
        assertEquals("universal", fossAsset!!.architecture)
        assertEquals("foss", fossAsset.variant)
        assertEquals("6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527", fossAsset.sha256)

        val gmsAsset = assets.find { it.name == "Sargam-with-Google-Cast.apk" }
        assertNotNull(gmsAsset)
        assertEquals("universal", gmsAsset!!.architecture)
        assertEquals("gms", gmsAsset.variant)
    }

    @Test
    fun `parseAssets extracts SHA-256 digest from release body notes when JSON lacks sha256 property`() {
        val standardGithubAssetsJson = JSONArray("""[
            {
                "name": "Sargam.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk",
                "size": 25000000
            }
        ]""")

        val releaseBody = """
            Sargam v13.7.0
            
            Checksums:
            Sargam.apk: 6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527
        """.trimIndent()

        val assets = Updater.parseAssets(standardGithubAssetsJson, releaseBody)

        assertEquals(1, assets.size)
        val fossAsset = assets.first()
        assertEquals("Sargam.apk", fossAsset.name)
        assertEquals("6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527", fossAsset.sha256)
    }

    @Test
    fun `parseAssets rejects assets missing SHA-256 in both JSON and release body`() {
        val assetsJson = JSONArray("""[
            {
                "name": "Sargam.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk",
                "size": 25000000
            }
        ]""")

        val releaseBody = "No checksums provided in this release body"

        val assets = Updater.parseAssets(assetsJson, releaseBody)

        // Asset must be rejected because no SHA-256 digest was found
        assertTrue(assets.isEmpty())
    }

    @Test
    fun `verifySha256 strictly enforces valid 64-character hash matching`() {
        val testFile = tempFolder.newFile("sample_apk.apk")
        val sampleContent = "Sargam Test APK Binary Content".toByteArray()
        testFile.writeBytes(sampleContent)

        // Calculate expected SHA-256
        val digest = MessageDigest.getInstance("SHA-256")
        val expectedHash = digest.digest(sampleContent).joinToString("") { "%02x".format(it) }

        // Test matching hash
        assertTrue(Updater.verifySha256(testFile, expectedHash))
        assertTrue(Updater.verifySha256(testFile, expectedHash.uppercase()))

        // Test missing hash (empty or blank)
        assertFalse(Updater.verifySha256(testFile, ""))
        assertFalse(Updater.verifySha256(testFile, "   "))

        // Test invalid length hash
        assertFalse(Updater.verifySha256(testFile, "1234567890"))

        // Test mismatching hash
        val wrongHash = expectedHash.substring(0, 63) + (if (expectedHash.last() == 'a') 'b' else 'a')
        assertFalse(Updater.verifySha256(testFile, wrongHash))
    }

    @Test
    fun `APK identity accepts expected package and trusted signer`() {
        assertTrue(
            Updater.isTrustedApkIdentity(
                ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256))
            )
        )
    }

    @Test
    fun `APK identity rejects unexpected package name`() {
        assertFalse(
            Updater.isTrustedApkIdentity(
                ApkIdentity("com.metrolist.music.debug", listOf(trustedSignerSha256))
            )
        )
    }

    @Test
    fun `APK identity rejects unexpected signing certificate`() {
        assertFalse(
            Updater.isTrustedApkIdentity(
                ApkIdentity("com.metrolist.music", listOf("0".repeat(64)))
            )
        )
    }

    @Test
    fun `APK identity rejects missing or multiple signers`() {
        assertFalse(Updater.isTrustedApkIdentity(null))
        assertFalse(Updater.isTrustedApkIdentity(ApkIdentity("com.metrolist.music", emptyList())))
        assertFalse(
            Updater.isTrustedApkIdentity(
                ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256, trustedSignerSha256))
            )
        )
    }

    @Test
    fun `signed APK fixture yields actual package and signer and passes identity and checksum checks`() {
        val fixture = signedApkFixture()
        val identity = parseTestApkIdentity(fixture)

        assertNotNull(identity)
        assertEquals("com.metrolist.music", identity!!.packageName)
        assertEquals(listOf(testFixtureSignerSha256), identity.signerCertificateSha256)
        assertTrue(Updater.verifySha256(fixture, sha256(fixture)))
        assertTrue(
            Updater.matchesApkIdentity(
                identity,
                "com.metrolist.music",
                testFixtureSignerSha256
            )
        )
        assertFalse(Updater.isTrustedApkIdentity(identity))
    }

    @Test
    fun `installer rejects wrong package ID without launching PackageInstaller`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = signedApkFixture()
        val apkFile = copyToCache(context, fixture)
        val actualIdentity = requireNotNull(parseTestApkIdentity(fixture))
        Updater.apkIdentityReader = { _, _ ->
            actualIdentity.copy(packageName = "com.metrolist.music.debug")
        }
        val capturingContext = CapturingContext(context)

        assertFalse(Updater.launchApkInstaller(capturingContext, apkFile, sha256(fixture)))
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    @Test
    fun `installer rejects wrong signer without launching PackageInstaller`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = signedApkFixture()
        val apkFile = copyToCache(context, fixture)
        val actualIdentity = requireNotNull(parseTestApkIdentity(fixture))
        Updater.apkIdentityReader = { _, _ ->
            actualIdentity.copy(signerCertificateSha256 = listOf("0".repeat(64)))
        }
        val capturingContext = CapturingContext(context)

        assertFalse(Updater.launchApkInstaller(capturingContext, apkFile, sha256(fixture)))
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    @Test
    fun `installer rejects corrupted APK without launching PackageInstaller`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val apkFile = File(context.cacheDir, "corrupted_${System.nanoTime()}.apk").apply {
            writeText("not an APK archive")
        }
        val capturingContext = CapturingContext(context)

        assertNull(Updater.readApkIdentity(context, apkFile))
        assertFalse(Updater.launchApkInstaller(capturingContext, apkFile, sha256(apkFile)))
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    @Test
    fun `installer rejects unsigned APK without launching PackageInstaller`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unsignedApk = tempFolder.newFile("unsigned.apk")
        stripApkSigningFiles(signedApkFixture(), unsignedApk)
        val apkFile = copyToCache(context, unsignedApk)
        val unsignedIdentity = parseTestApkIdentity(apkFile)
        Updater.apkIdentityReader = { _, file -> parseTestApkIdentity(file) }
        val capturingContext = CapturingContext(context)

        assertTrue(unsignedIdentity == null || unsignedIdentity.signerCertificateSha256.isEmpty())
        assertFalse(Updater.launchApkInstaller(capturingContext, apkFile, sha256(unsignedApk)))
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    @Test
    fun `installer rejects checksum mismatch without launching PackageInstaller`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = signedApkFixture()
        val apkFile = copyToCache(context, fixture)
        val capturingContext = CapturingContext(context)
        val wrongHash = sha256(fixture).replaceFirstChar { if (it == '0') '1' else '0' }

        assertFalse(Updater.launchApkInstaller(capturingContext, apkFile, wrongHash))
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    @Test
    fun `cleanedDescription strips contributor lines and rebrands Metrolist to Sargam`() {
        val rawNotes = """
            Released by @botuser
            
            ## Highlights
            - Upgraded playback engine for Metrolist and Metrolist-KMP
            - Improved lyrics display (@developer1 @developer2)
            
            New contributors: @contributor1 (@contributor2)
            
            **Full changelog**: https://github.com/MetrolistGroup/Metrolist/compare/v13.6.3...v13.7.0
        """.trimIndent()

        val cleaned = ReleaseInfo.cleanReleaseNotes(rawNotes)

        assertFalse(cleaned.contains("Released by"))
        assertFalse(cleaned.contains("New contributors:"))
        assertFalse(cleaned.contains("@botuser"))
        assertFalse(cleaned.contains("Metrolist-KMP"))

        assertTrue(cleaned.contains("Sargam KMP"))
        assertTrue(cleaned.contains("Sargam"))
        assertTrue(cleaned.contains("Upgraded playback engine"))
    }

    @Test
    fun `extractSha256 extracts 64 hex characters from raw or prefixed strings`() {
        val rawHash = "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
        assertEquals(rawHash, Updater.extractSha256(rawHash))
        assertEquals(rawHash, Updater.extractSha256("sha256:$rawHash"))
        assertEquals(rawHash, Updater.extractSha256("SHA256:$rawHash"))

        assertEquals("", Updater.extractSha256("invalid_hash"))
        assertEquals("", Updater.extractSha256(""))
    }

    @Test
    fun `isValidDownloadUrl validates official GitHub HTTPS hosts and rejects lookalike domains`() {
        assertTrue(Updater.isValidDownloadUrl("https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk"))
        assertTrue(Updater.isValidDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset-2026/Sargam.apk"))
        assertTrue(Updater.isValidDownloadUrl("https://release-assets.githubusercontent.com/github-production-release-asset/file.apk?token=abc"))

        assertFalse(Updater.isValidDownloadUrl("https://evilgithub.com/sauravmishra05/Sargam/releases/download/Sargam.apk"))
        assertFalse(Updater.isValidDownloadUrl("https://github.com.evil.com/sauravmishra05/Sargam/releases/download/Sargam.apk"))
        assertFalse(Updater.isValidDownloadUrl("https://github.com/another-owner/Sargam/releases/download/v13.7.0/Sargam.apk"))
        assertFalse(Updater.isValidDownloadUrl("https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/unknown.apk"))
        assertFalse(Updater.isValidDownloadUrl("https://cdn.github.com/github-production-release-asset/file.apk"))

        assertFalse(Updater.isValidDownloadUrl("http://github.com/sauravmishra05/Sargam/releases/download/Sargam.apk"))

        // User info in authority (user:pass@)
        assertFalse(Updater.isValidDownloadUrl("https://user:pass@github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk"))

        assertFalse(Updater.isValidDownloadUrl("https://user@github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk"))
        assertFalse(Updater.isValidDownloadUrl("https://github.com:8443/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk"))

        assertFalse(Updater.isValidDownloadUrl("https://github.com/unrelated-org/unrelated-repo/download/Sargam.apk"))
        assertFalse(Updater.isValidDownloadUrl("https://github.com/sauravmishra05/Sargam/releases%2Fdownload/v13.7.0/Sargam.apk"))
    }

    @Test
    fun `parseAssets rejects unrecognized APK filenames`() {
        val assetsJson = JSONArray("""[
            {
                "name": "third-party-gms.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/third-party-gms.apk",
                "size": 25000000,
                "sha256": "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
            },
            {
                "name": "Sargam.apk",
                "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk",
                "size": 25000000,
                "sha256": "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
            }
        ]""")

        val assets = Updater.parseAssets(assetsJson)
        assertEquals(1, assets.size)
        assertEquals("Sargam.apk", assets[0].name)
    }

    @Test
    fun `parseAssets rejects assets outside official repository and missing or malformed hashes`() {
        val validHash = "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
        val assetsJson = JSONArray(
            """[
                {
                    "name": "Sargam.apk",
                    "browser_download_url": "https://github.com/another-owner/Sargam/releases/download/v13.7.0/Sargam.apk",
                    "sha256": "$validHash"
                },
                {
                    "name": "Sargam.apk",
                    "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk"
                },
                {
                    "name": "Sargam.apk",
                    "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk",
                    "sha256": "not-a-sha256"
                }
            ]""".trimIndent()
        )

        assertTrue(Updater.parseAssets(assetsJson).isEmpty())
    }

    @Test
    fun `getReleaseAssetForCurrentVariant selects FOSS or GMS asset`() {
        val fossAsset = ReleaseAsset("Sargam.apk", "https://example.com/Sargam.apk", 25000000L, "universal", "foss")
        val gmsAsset = ReleaseAsset("Sargam-with-Google-Cast.apk", "https://example.com/Sargam-with-Google-Cast.apk", 27000000L, "universal", "gms")

        val releaseInfo = ReleaseInfo(
            tagName = "v13.7.0",
            versionName = "13.7.0",
            description = "Test release",
            releaseDate = "2026-09-22",
            assets = listOf(fossAsset, gmsAsset)
        )

        val asset = Updater.getReleaseAssetForCurrentVariant(releaseInfo)
        assertNotNull(asset)
        assertEquals("universal", asset!!.architecture)
        assertEquals(if (com.metrolist.music.BuildConfig.CAST_AVAILABLE) "gms" else "foss", asset.variant)
    }

    @Test
    fun `download follows only trusted redirects and verifies downloaded bytes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = "verified Sargam APK".toByteArray()
        val expectedHash = sha256(bytes)
        val requestedUrls = mutableListOf<String>()
        val connections = mutableListOf<FakeHttpURLConnection>()
        val responses = mutableListOf(
            FakeResponse(
                HttpURLConnection.HTTP_MOVED_TEMP,
                headers = mapOf(
                    "Location" to "https://objects.githubusercontent.com/github-production-release-asset-123/Sargam.apk?token=signature"
                )
            ),
            FakeResponse(HttpURLConnection.HTTP_OK, bytes)
        )
        Updater.httpConnectionFactory = { url ->
            requestedUrls.add(url.toString())
            FakeHttpURLConnection(url, responses.removeAt(0)).also { connections.add(it) }
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256))
        }

        val result = Updater.downloadAndVerifyApk(context, officialApkUrl, expectedHash)

        assertNotNull(result)
        assertEquals(2, requestedUrls.size)
        assertTrue(connections.all { !it.instanceFollowRedirects })
        assertTrue(Updater.verifySha256(result!!, expectedHash))
        assertTrue(result.delete())
    }

    @Test
    fun `download rejects wrong package identity and deletes APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = "APK with wrong package".toByteArray()
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(url, FakeResponse(HttpURLConnection.HTTP_OK, bytes))
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music.debug", listOf(trustedSignerSha256))
        }

        val result = Updater.downloadAndVerifyApk(context, officialApkUrl, sha256(bytes))

        assertNull(result)
        assertFalse(tempApk.exists())
    }

    @Test
    fun `download rejects unexpected signing certificate and deletes APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = "APK with wrong signer".toByteArray()
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(url, FakeResponse(HttpURLConnection.HTTP_OK, bytes))
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf("0".repeat(64)))
        }

        val result = Updater.downloadAndVerifyApk(context, officialApkUrl, sha256(bytes))

        assertNull(result)
        assertFalse(tempApk.exists())
    }

    @Test
    fun `installer rejects and deletes APK with wrong identity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = "APK with unexpected package".toByteArray()
        val apkFile = File(context.cacheDir, "installer_identity_failure.apk").apply {
            writeBytes(bytes)
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music.debug", listOf(trustedSignerSha256))
        }

        assertFalse(Updater.launchApkInstaller(context, apkFile, sha256(bytes)))
        assertFalse(apkFile.exists())
    }

    @Test
    fun `download rejects unsafe redirects without following them`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var connectionCount = 0
        Updater.httpConnectionFactory = { url ->
            connectionCount++
            FakeHttpURLConnection(
                url,
                FakeResponse(
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    headers = mapOf("Location" to "https://attacker.example/file.apk")
                )
            )
        }

        val result = Updater.downloadAndVerifyApk(context, officialApkUrl, validTestHash)

        assertNull(result)
        assertEquals(1, connectionCount)
        assertFalse(File(context.cacheDir, "sargam_update_installer.apk").exists())
    }

    @Test
    fun `download rejects invalid URL and missing hash without creating an APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        tempApk.writeText("stale")
        var connectionCount = 0
        Updater.httpConnectionFactory = {
            connectionCount++
            throw AssertionError("Invalid input must not open a connection")
        }

        assertNull(Updater.downloadAndVerifyApk(context, "https://github.com/other/repo/file.apk", validTestHash))
        assertFalse(tempApk.exists())

        tempApk.writeText("stale")
        assertNull(Updater.downloadAndVerifyApk(context, officialApkUrl, ""))
        assertFalse(tempApk.exists())
        assertEquals(0, connectionCount)
    }

    @Test
    fun `download rejects non-200 responses and deletes temporary APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(
                url,
                FakeResponse(HttpURLConnection.HTTP_PARTIAL, "partial content".toByteArray())
            )
        }

        val result = Updater.downloadAndVerifyApk(context, officialApkUrl, validTestHash)

        assertNull(result)
        assertFalse(tempApk.exists())
    }

    @Test
    fun `download deletes temporary APK after SHA-256 mismatch`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(url, FakeResponse(HttpURLConnection.HTTP_OK, "different APK".toByteArray()))
        }

        val result = Updater.downloadAndVerifyApk(context, officialApkUrl, validTestHash)

        assertNull(result)
        assertFalse(tempApk.exists())
    }

    @Test
    fun `getLatestRelease handles HTTP 200 OK release response`() = runBlocking {
        val mockEngine = MockEngine { request ->
            respond(
                content = ByteReadChannel("""{
                    "tag_name": "v13.8.0",
                    "name": "13.8.0",
                    "body": "Sargam 13.8.0 Release Notes",
                    "published_at": "2026-09-22T00:00:00Z",
                    "assets": [
                        {
                            "name": "Sargam.apk",
                            "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.8.0/Sargam.apk",
                            "size": 25000000,
                            "sha256": "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
                        }
                    ]
                }"""),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        Updater.client = HttpClient(mockEngine)

        val result = Updater.getLatestRelease(forceRefresh = true)
        assertTrue(result.isSuccess)
        val releaseInfo = result.getOrThrow()
        assertEquals("13.8.0", releaseInfo.versionName)
        assertEquals(1, releaseInfo.assets.size)
        assertEquals("Sargam.apk", releaseInfo.assets[0].name)
    }

    @Test
    fun `getLatestRelease handles HTTP 403 rate limit response`() = runBlocking {
        val mockEngine = MockEngine { request ->
            respond(
                content = ByteReadChannel("""{"message":"API rate limit exceeded"}"""),
                status = HttpStatusCode.Forbidden,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        Updater.client = HttpClient(mockEngine)

        val result = Updater.getLatestRelease(forceRefresh = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("rate limit", ignoreCase = true) == true)
    }

    @Test
    fun `getLatestRelease handles HTTP 404 release unavailable response`() = runBlocking {
        val mockEngine = MockEngine { request ->
            respond(
                content = ByteReadChannel("""{"message":"Not Found"}"""),
                status = HttpStatusCode.NotFound,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        Updater.client = HttpClient(mockEngine)

        val result = Updater.getLatestRelease(forceRefresh = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("could not be verified", ignoreCase = true) == true)
    }

    @Test
    fun `getLatestRelease handles HTTP 500 server error response`() = runBlocking {
        val mockEngine = MockEngine { request ->
            respond(
                content = ByteReadChannel("""{"message":"Internal Server Error"}"""),
                status = HttpStatusCode.InternalServerError,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        Updater.client = HttpClient(mockEngine)

        val result = Updater.getLatestRelease(forceRefresh = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("500") == true)
    }

    @Test
    fun `parseUpdateManifest accepts valid release manifest and normalizes fields`() {
        val manifestJson = """
            {
              "versionCode": 155,
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music",
              "apkUrl": "https://github.com/sauravmishra05/Sargam/releases/download/v13.6.6/Sargam.apk",
              "sha256": "58622AC18AA39AA2CCEAD247440EF2ECE66D302BFB8294C160BFE3C41AE8052A",
              "releaseNotes": ["Sargam 13.6.6 release", "Playback stability"],
              "forceUpdate": false
            }
        """.trimIndent()

        val result = Updater.parseUpdateManifest(manifestJson)

        assertTrue(result.isSuccess)
        val manifest = result.getOrThrow()
        assertEquals(155, manifest.versionCode)
        assertEquals("13.6.6", manifest.versionName)
        assertEquals("com.metrolist.music", manifest.packageName)
        assertEquals("https://github.com/sauravmishra05/Sargam/releases/download/v13.6.6/Sargam.apk", manifest.apkUrl)
        assertEquals("58622ac18aa39aa2ccead247440ef2ece66d302bfb8294c160bfe3c41ae8052a", manifest.sha256)
        assertEquals("Sargam 13.6.6 release\nPlayback stability", manifest.releaseNotes)
        assertFalse(manifest.forceUpdate)
    }

    @Test
    fun `parseUpdateManifest rejects debug APKs and untrusted URLs`() {
        val debugRelativeManifest = """
            {
              "versionCode": 155,
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music",
              "apkUrl": "./downloads/app-universal-foss-debug.apk",
              "sha256": "$validTestHash"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(debugRelativeManifest).isFailure)

        val debugGithubManifest = """
            {
              "versionCode": 155,
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music",
              "apkUrl": "https://github.com/sauravmishra05/Sargam/releases/download/v13.6.6/Sargam-debug.apk",
              "sha256": "$validTestHash"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(debugGithubManifest).isFailure)

        val wrongRepoWebManifest = """
            {
              "versionCode": 155,
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music",
              "apkUrl": "https://github.com/sauravmishra05/sargam-web/raw/main/downloads/app-foss-release.apk",
              "sha256": "$validTestHash"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(wrongRepoWebManifest).isFailure)
    }

    @Test
    fun `parseUpdateManifest rejects missing or malformed fields and wrong package`() {
        assertTrue(Updater.parseUpdateManifest("not json").isFailure)

        val missingVersionCode = """
            {
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music",
              "apkUrl": "$officialApkUrl",
              "sha256": "$validTestHash"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(missingVersionCode).isFailure)

        val malformedVersionName = """
            {
              "versionCode": 155,
              "versionName": "invalid-version",
              "packageName": "com.metrolist.music",
              "apkUrl": "$officialApkUrl",
              "sha256": "$validTestHash"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(malformedVersionName).isFailure)

        val wrongPackageManifest = """
            {
              "versionCode": 155,
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music.debug",
              "apkUrl": "$officialApkUrl",
              "sha256": "$validTestHash"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(wrongPackageManifest).isFailure)

        val missingHashManifest = """
            {
              "versionCode": 155,
              "versionName": "13.6.6",
              "packageName": "com.metrolist.music",
              "apkUrl": "$officialApkUrl"
            }
        """.trimIndent()
        assertTrue(Updater.parseUpdateManifest(missingHashManifest).isFailure)
    }

    @Test
    fun `debuggable APK identity and debug APK filenames are rejected`() = runBlocking {
        assertFalse(
            Updater.isTrustedApkIdentity(
                ApkIdentity(
                    packageName = "com.metrolist.music",
                    signerCertificateSha256 = listOf(trustedSignerSha256),
                    isDebuggable = true
                )
            )
        )

        val debugAssetsJson = JSONArray(
            """[
                {
                    "name": "app-foss-debug.apk",
                    "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.6.6/app-foss-debug.apk",
                    "sha256": "$validTestHash"
                },
                {
                    "name": "Sargam-debug.apk",
                    "browser_download_url": "https://github.com/sauravmishra05/Sargam/releases/download/v13.6.6/Sargam-debug.apk",
                    "sha256": "$validTestHash"
                }
            ]""".trimIndent()
        )
        assertTrue(Updater.parseAssets(debugAssetsJson).isEmpty())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = "debuggable APK payload".toByteArray()
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(url, FakeResponse(HttpURLConnection.HTTP_OK, bytes))
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = true)
        }

        val result = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, sha256(bytes))
        assertTrue(result is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.IDENTITY_MISMATCH, (result as DownloadResult.Failure).reason)
        assertFalse(File(context.cacheDir, "sargam_update_installer.apk").exists())
    }

    @Test
    fun `download failure cleans temp file and allows retry to succeed`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val validBytes = "verified Sargam release APK".toByteArray()
        val expectedHash = sha256(validBytes)
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        val responses = mutableListOf(
            FakeResponse(HttpURLConnection.HTTP_INTERNAL_ERROR),
            FakeResponse(HttpURLConnection.HTTP_OK, "corrupted bytes".toByteArray()),
            FakeResponse(HttpURLConnection.HTTP_OK, validBytes)
        )
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(url, responses.removeAt(0))
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }

        val firstAttempt = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(firstAttempt is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.NETWORK_OR_HTTP_ERROR, (firstAttempt as DownloadResult.Failure).reason)
        assertFalse(tempApk.exists())

        val secondAttempt = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(secondAttempt is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.CHECKSUM_MISMATCH, (secondAttempt as DownloadResult.Failure).reason)
        assertFalse(tempApk.exists())

        val retrySuccess = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(retrySuccess is DownloadResult.Success)
        val downloadedFile = (retrySuccess as DownloadResult.Success).file
        assertTrue(downloadedFile.exists())
        assertTrue(Updater.verifySha256(downloadedFile, expectedHash))
        assertTrue(downloadedFile.delete())
    }

    @Test
    fun `installer handoff launches package archive intent for verified release APK`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = signedApkFixture()
        val apkFile = File(context.cacheDir, "sargam_update_installer.apk").apply {
            fixture.copyTo(this, overwrite = true)
        }
        val expectedHash = sha256(apkFile)
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }
        Updater.apkUriProvider = { _, file ->
            Uri.parse("content://${BuildConfig.APPLICATION_ID}.provider/cache/${file.name}")
        }
        val capturingContext = CapturingContext(context)

        val launched = Updater.launchApkInstaller(capturingContext, apkFile, expectedHash)

        assertTrue(launched)
        assertEquals(1, capturingContext.startedIntents.size)
        val intent = capturingContext.startedIntents.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertEquals("content", intent.data?.scheme)
        assertTrue(apkFile.delete())
    }

    @Test
    fun `repository update manifests parse cleanly and agree with updater rules`() {
        val manifestPaths = listOf(
            "../update.json",
            "../sargam-update.json",
            "../sargam-web/update.json",
            "../sargam-web/sargam-update.json"
        ).mapNotNull { path ->
            File(path).takeIf { it.exists() } ?: File(path.removePrefix("../")).takeIf { it.exists() }
        }

        assertEquals(4, manifestPaths.size)
        manifestPaths.forEach { file ->
            val parsed = Updater.parseUpdateManifest(file.readText())
            assertTrue("Manifest ${file.path} failed validation: ${parsed.exceptionOrNull()}", parsed.isSuccess)
            val manifest = parsed.getOrThrow()
            assertEquals("com.metrolist.music", manifest.packageName)
            assertTrue(manifest.apkUrl.startsWith("https://github.com/sauravmishra05/Sargam/releases/download/"))
            assertTrue(manifest.apkUrl.endsWith("/Sargam.apk"))
        }
    }

    @Test
    fun `cancelActiveDownload disconnects active connection deletes partial APK and allows retry`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Updater.progressDispatcher = Dispatchers.Unconfined
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        val firstChunkRead = CountDownLatch(1)
        val disconnected = AtomicBoolean(false)
        val releaseBlockedRead = CountDownLatch(1)
        val validBytes = "verified Sargam APK after cancel retry".toByteArray()
        val expectedHash = sha256(validBytes)
        val attemptCount = AtomicInteger(0)

        Updater.httpConnectionFactory = { url ->
            val attempt = attemptCount.incrementAndGet()
            if (attempt == 1) {
                val stream = object : InputStream() {
                    private var chunkReturned = false
                    override fun read(): Int = -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (!chunkReturned) {
                            chunkReturned = true
                            val chunk = "partial-apk-bytes".toByteArray()
                            System.arraycopy(chunk, 0, b, off, chunk.size)
                            firstChunkRead.countDown()
                            return chunk.size
                        }
                        releaseBlockedRead.await(5, TimeUnit.SECONDS)
                        throw SocketException("Connection reset by cancel")
                    }
                }
                FakeHttpURLConnection(
                    url = url,
                    response = FakeResponse(
                        statusCode = HttpURLConnection.HTTP_OK,
                        contentLength = 1024L,
                        inputStreamFactory = { stream },
                        onDisconnect = {
                            disconnected.set(true)
                            releaseBlockedRead.countDown()
                        },
                    ),
                )
            } else {
                FakeHttpURLConnection(
                    url = url,
                    response = FakeResponse(
                        statusCode = HttpURLConnection.HTTP_OK,
                        body = validBytes,
                        contentLength = validBytes.size.toLong(),
                    ),
                )
            }
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }

        val deferred = async(Dispatchers.Default) {
            Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        }

        assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
        assertTrue(Updater.isDownloadInProgress())
        assertTrue(Updater.cancelActiveDownload())

        val cancelledResult = deferred.await()
        assertTrue(cancelledResult is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.CANCELLED, (cancelledResult as DownloadResult.Failure).reason)
        assertTrue(disconnected.get())
        assertFalse(Updater.isDownloadInProgress())
        assertFalse(tempApk.exists())

        val retryResult = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(retryResult is DownloadResult.Success)
        val downloaded = (retryResult as DownloadResult.Success).file
        assertTrue(downloaded.exists())
        assertTrue(downloaded.delete())
    }

    @Test
    fun `cancelling download coroutine disconnects connection and cleans up partial APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Updater.progressDispatcher = Dispatchers.Unconfined
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        val firstChunkRead = CountDownLatch(1)
        val disconnected = AtomicBoolean(false)
        val releaseBlockedRead = CountDownLatch(1)

        Updater.httpConnectionFactory = { url ->
            val stream = object : InputStream() {
                private var chunkReturned = false
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (!chunkReturned) {
                        chunkReturned = true
                        val chunk = "partial-coroutine-cancel".toByteArray()
                        System.arraycopy(chunk, 0, b, off, chunk.size)
                        firstChunkRead.countDown()
                        return chunk.size
                    }
                    releaseBlockedRead.await(5, TimeUnit.SECONDS)
                    throw SocketException("Closed on coroutine cancel")
                }
            }
            FakeHttpURLConnection(
                url = url,
                response = FakeResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    contentLength = 2048L,
                    inputStreamFactory = { stream },
                    onDisconnect = {
                        disconnected.set(true)
                        releaseBlockedRead.countDown()
                    },
                ),
            )
        }

        val job = async(Dispatchers.Default) {
            Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, validTestHash)
        }

        assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
        job.cancel()

        val thrown = runCatching { job.await() }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertTrue(disconnected.get())
        assertFalse(Updater.isDownloadInProgress())
        assertFalse(tempApk.exists())
    }

    @Test
    fun `duplicate simultaneous download is rejected without disrupting active download or partial APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Updater.progressDispatcher = Dispatchers.Unconfined
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        val firstChunkRead = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val firstPart = "first-half-".toByteArray()
        val secondPart = "second-half-apk".toByteArray()
        val fullBytes = firstPart + secondPart
        val expectedHash = sha256(fullBytes)
        val connectionAttempts = AtomicInteger(0)

        Updater.httpConnectionFactory = { url ->
            connectionAttempts.incrementAndGet()
            val stream = object : InputStream() {
                private var stage = 0
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    when (stage) {
                        0 -> {
                            stage = 1
                            System.arraycopy(firstPart, 0, b, off, firstPart.size)
                            firstChunkRead.countDown()
                            firstPart.size
                        }
                        1 -> {
                            stage = 2
                            allowFinish.await(5, TimeUnit.SECONDS)
                            System.arraycopy(secondPart, 0, b, off, secondPart.size)
                            secondPart.size
                        }
                        else -> -1
                    }
            }
            FakeHttpURLConnection(
                url = url,
                response = FakeResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    contentLength = fullBytes.size.toLong(),
                    inputStreamFactory = { stream },
                ),
            )
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }

        val firstJob = async(Dispatchers.Default) {
            Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        }

        assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
        assertTrue(tempApk.exists())

        val duplicateResult = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(duplicateResult is DownloadResult.Failure)
        assertEquals(
            UpdateFailureReason.DOWNLOAD_ALREADY_IN_PROGRESS,
            (duplicateResult as DownloadResult.Failure).reason,
        )
        // Must not open a second connection or delete the active download's partial APK
        assertEquals(1, connectionAttempts.get())
        assertTrue(tempApk.exists())

        allowFinish.countDown()
        val firstResult = firstJob.await()
        assertTrue(firstResult is DownloadResult.Success)
        val downloaded = (firstResult as DownloadResult.Success).file
        assertTrue(Updater.verifySha256(downloaded, expectedHash))
        assertFalse(Updater.isDownloadInProgress())
        assertTrue(downloaded.delete())
    }

    @Test
    fun `timeout error returns TIMEOUT deletes partial APK and recovers on retry`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Updater.progressDispatcher = Dispatchers.Unconfined
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        val validBytes = "verified APK after timeout".toByteArray()
        val expectedHash = sha256(validBytes)
        val attemptCount = AtomicInteger(0)

        Updater.httpConnectionFactory = { url ->
            if (attemptCount.incrementAndGet() == 1) {
                val stream = object : InputStream() {
                    private var first = true
                    override fun read(): Int = -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (first) {
                            first = false
                            val chunk = "partial".toByteArray()
                            System.arraycopy(chunk, 0, b, off, chunk.size)
                            return chunk.size
                        }
                        throw SocketTimeoutException("Read timed out")
                    }
                }
                FakeHttpURLConnection(
                    url = url,
                    response = FakeResponse(
                        statusCode = HttpURLConnection.HTTP_OK,
                        contentLength = 512L,
                        inputStreamFactory = { stream },
                    ),
                )
            } else {
                FakeHttpURLConnection(
                    url = url,
                    response = FakeResponse(
                        statusCode = HttpURLConnection.HTTP_OK,
                        body = validBytes,
                        contentLength = validBytes.size.toLong(),
                    ),
                )
            }
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }

        val timeoutResult = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(timeoutResult is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.TIMEOUT, (timeoutResult as DownloadResult.Failure).reason)
        assertFalse(tempApk.exists())

        val retryResult = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(retryResult is DownloadResult.Success)
        assertTrue((retryResult as DownloadResult.Success).file.delete())
    }

    @Test
    fun `insufficient storage pre-check and ENOSPC error return INSUFFICIENT_STORAGE and clean up temp APK`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Updater.progressDispatcher = Dispatchers.Unconfined
        val tempApk = File(context.cacheDir, "sargam_update_installer.apk")
        val payload = "Sargam APK storage check payload".toByteArray()
        val expectedHash = sha256(payload)

        // Pre-check: available storage smaller than Content-Length
        Updater.availableStorageBytesProvider = { 10L }
        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(
                url = url,
                response = FakeResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    body = payload,
                    contentLength = 10_000L,
                ),
            )
        }

        val preCheckResult = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(preCheckResult is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.INSUFFICIENT_STORAGE, (preCheckResult as DownloadResult.Failure).reason)
        assertFalse(tempApk.exists())

        // Mid-stream ENOSPC failure
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        Updater.httpConnectionFactory = { url ->
            val stream = object : InputStream() {
                private var first = true
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (first) {
                        first = false
                        val chunk = "partial".toByteArray()
                        System.arraycopy(chunk, 0, b, off, chunk.size)
                        return chunk.size
                    }
                    throw IOException("write failed: ENOSPC (No space left on device)")
                }
            }
            FakeHttpURLConnection(
                url = url,
                response = FakeResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    contentLength = 1024L,
                    inputStreamFactory = { stream },
                ),
            )
        }

        val enospcResult = Updater.downloadAndVerifyApkDetailed(context, officialApkUrl, expectedHash)
        assertTrue(enospcResult is DownloadResult.Failure)
        assertEquals(UpdateFailureReason.INSUFFICIENT_STORAGE, (enospcResult as DownloadResult.Failure).reason)
        assertFalse(tempApk.exists())
    }

    @Test
    fun `download reports accurate throttled progress updates from 0 to 100 percent`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Updater.progressDispatcher = Dispatchers.Unconfined
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        val payload = ByteArray(20_000) { (it % 251).toByte() }
        val expectedHash = sha256(payload)
        val reportedProgress = mutableListOf<Float>()

        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(
                url = url,
                response = FakeResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    body = payload,
                    contentLength = payload.size.toLong(),
                ),
            )
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }

        val result = Updater.downloadAndVerifyApkDetailed(
            context = context,
            downloadUrl = officialApkUrl,
            expectedSha256 = expectedHash,
        ) { progress ->
            reportedProgress += progress
        }

        assertTrue(result is DownloadResult.Success)
        assertTrue(reportedProgress.isNotEmpty())
        assertEquals(0f, reportedProgress.first(), 0.0001f)
        assertEquals(1f, reportedProgress.last(), 0.0001f)
        assertTrue(reportedProgress.zipWithNext().all { (a, b) -> b >= a })
        assertTrue((result as DownloadResult.Success).file.delete())
    }

    @Test
    fun `pre-install verification rejects APK tampered after download before launching installer`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = signedApkFixture()
        val apkFile = File(context.cacheDir, "sargam_update_installer.apk").apply {
            fixture.copyTo(this, overwrite = true)
        }
        val expectedHash = sha256(apkFile)

        // Tamper APK bytes after initial verification
        apkFile.appendBytes("tampered".toByteArray())

        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }
        val capturingContext = CapturingContext(context)

        assertFalse(Updater.launchApkInstaller(capturingContext, apkFile, expectedHash))
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    @Test
    fun `download completion does not automatically launch package installer and requires explicit install trigger`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val capturingContext = CapturingContext(context)
        Updater.progressDispatcher = Dispatchers.Unconfined
        Updater.availableStorageBytesProvider = { Long.MAX_VALUE }
        val fixtureBytes = signedApkFixture().readBytes()
        val expectedHash = sha256(fixtureBytes)

        Updater.httpConnectionFactory = { url ->
            FakeHttpURLConnection(
                url = url,
                response = FakeResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    body = fixtureBytes,
                    contentLength = fixtureBytes.size.toLong(),
                ),
            )
        }
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }
        Updater.apkUriProvider = { _, apkFile ->
            Uri.parse("content://com.metrolist.music.provider/cache/${apkFile.name}")
        }

        val downloadResult = Updater.downloadAndVerifyApkDetailed(
            context = capturingContext,
            downloadUrl = officialApkUrl,
            expectedSha256 = expectedHash,
        )
        assertTrue(downloadResult is DownloadResult.Success)
        val verifiedFile = (downloadResult as DownloadResult.Success).file
        assertTrue(verifiedFile.exists())
        // Download alone must never launch the Android package installer.
        assertTrue(capturingContext.startedIntents.isEmpty())

        // Without install permission, explicit install request does not launch installer.
        assertEquals(
            ExplicitInstallOutcome.PERMISSION_REQUIRED,
            Updater.tryInstallVerifiedUpdate(
                context = capturingContext,
                apkFile = verifiedFile,
                expectedSha256 = expectedHash,
                canInstallChecker = { false },
            ),
        )
        assertTrue(capturingContext.startedIntents.isEmpty())

        // Explicit install tap with permission granted launches the package installer intent.
        assertEquals(
            ExplicitInstallOutcome.LAUNCHED,
            Updater.tryInstallVerifiedUpdate(
                context = capturingContext,
                apkFile = verifiedFile,
                expectedSha256 = expectedHash,
                canInstallChecker = { true },
            ),
        )
        assertEquals(1, capturingContext.startedIntents.size)
        val installerIntent = capturingContext.startedIntents.single()
        assertEquals(Intent.ACTION_VIEW, installerIntent.action)
        assertEquals("application/vnd.android.package-archive", installerIntent.type)
        assertTrue((installerIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertTrue((installerIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue(verifiedFile.delete())
    }

    @Test
    fun `tryInstallVerifiedUpdate rejects missing or tampered APK before launching installer`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val capturingContext = CapturingContext(context)
        val missingFile = File(context.cacheDir, "missing_update_installer.apk").apply { delete() }

        assertEquals(
            ExplicitInstallOutcome.NOT_DOWNLOADED,
            Updater.tryInstallVerifiedUpdate(
                context = capturingContext,
                apkFile = missingFile,
                expectedSha256 = validTestHash,
                canInstallChecker = { true },
            ),
        )
        assertTrue(capturingContext.startedIntents.isEmpty())

        val apkFile = File(context.cacheDir, "sargam_update_installer.apk").apply {
            signedApkFixture().copyTo(this, overwrite = true)
        }
        val expectedHash = sha256(apkFile)
        apkFile.appendBytes("tampered".toByteArray())
        Updater.apkIdentityReader = { _, _ ->
            ApkIdentity("com.metrolist.music", listOf(trustedSignerSha256), isDebuggable = false)
        }

        assertEquals(
            ExplicitInstallOutcome.VERIFICATION_FAILED,
            Updater.tryInstallVerifiedUpdate(
                context = capturingContext,
                apkFile = apkFile,
                expectedSha256 = expectedHash,
                canInstallChecker = { true },
            ),
        )
        assertTrue(capturingContext.startedIntents.isEmpty())
        assertFalse(apkFile.exists())
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun signedApkFixture(): File {
        val fixture = tempFolder.newFile("signed-test-fixture.apk")
        val fixtureResource = javaClass.getResourceAsStream(TEST_APK_RESOURCE)
            ?: error("Signed APK test resource is missing: $TEST_APK_RESOURCE")
        fixtureResource.use { input -> fixture.outputStream().use(input::copyTo) }
        return fixture
    }

    private fun parseTestApkIdentity(apkFile: File): ApkIdentity? {
        return ZipFile(apkFile).use { apk ->
            val manifest = apk.getEntry("AndroidManifest.xml")
                ?: error("APK fixture has no AndroidManifest.xml")
            val packageName = apk.getInputStream(manifest).use {
                readManifestPackageName(it.readBytes())
            }
            val signerCertificates = apk.entries().asSequence()
                .filter { entry ->
                    entry.name.startsWith("META-INF/", ignoreCase = true) &&
                        entry.name.substringAfterLast('/').substringAfterLast('.')
                            .uppercase() in setOf("RSA", "DSA", "EC")
                }
                .flatMap { entry ->
                    apk.getInputStream(entry).use { input ->
                        CertificateFactory.getInstance("X.509")
                            .generateCertificates(input)
                            .asSequence()
                    }
                }
                .map { certificate ->
                    android.content.pm.Signature(certificate.encoded)
                }
                .toList()
                .toTypedArray()
            Updater.createApkIdentity(packageName, signerCertificates)
        }
    }

    private fun readManifestPackageName(manifestBytes: ByteArray): String {
        val data = ByteBuffer.wrap(manifestBytes).order(ByteOrder.LITTLE_ENDIAN)
        check(unsignedShort(data, 0) == RES_XML_TYPE) { "AndroidManifest.xml is not binary XML" }
        val documentSize = data.getInt(4)
        var strings: List<String> = emptyList()
        var offset = unsignedShort(data, 2)

        while (offset < documentSize) {
            val chunkType = unsignedShort(data, offset)
            val chunkHeaderSize = unsignedShort(data, offset + 2)
            val chunkSize = data.getInt(offset + 4)
            check(chunkSize > 0 && offset + chunkSize <= documentSize) {
                "Invalid Android binary XML chunk"
            }

            when (chunkType) {
                RES_STRING_POOL_TYPE -> strings = readStringPool(data, offset, chunkHeaderSize)
                RES_XML_START_ELEMENT_TYPE -> {
                    val elementName = strings[data.getInt(offset + 20)]
                    if (elementName == "manifest") {
                        val attributeStart = unsignedShort(data, offset + 24)
                        val attributeSize = unsignedShort(data, offset + 26)
                        val attributeCount = unsignedShort(data, offset + 28)
                        var attributeOffset = offset + 16 + attributeStart
                        repeat(attributeCount) {
                            val nameIndex = data.getInt(attributeOffset + 4)
                            val rawValueIndex = data.getInt(attributeOffset + 8)
                            val valueType = data.get(attributeOffset + 15).toInt() and 0xff
                            val valueData = data.getInt(attributeOffset + 16)
                            if (strings[nameIndex] == "package") {
                                return when {
                                    rawValueIndex >= 0 -> strings[rawValueIndex]
                                    valueType == TYPE_STRING -> strings[valueData]
                                    else -> error("APK package attribute is not a string")
                                }
                            }
                            attributeOffset += attributeSize
                        }
                    }
                }
            }
            offset += chunkSize
        }
        error("APK manifest did not contain a package attribute")
    }

    private fun readStringPool(data: ByteBuffer, offset: Int, headerSize: Int): List<String> {
        val stringCount = data.getInt(offset + 8)
        val flags = data.getInt(offset + 16)
        val stringsStart = offset + data.getInt(offset + 20)
        val offsetsStart = offset + headerSize
        val utf8 = flags and UTF8_FLAG != 0

        return List(stringCount) { index ->
            val stringOffset = stringsStart + data.getInt(offsetsStart + index * 4)
            if (utf8) {
                var cursor = stringOffset
                cursor += readLength8(data, cursor).second
                val (byteLength, byteLengthSize) = readLength8(data, cursor)
                cursor += byteLengthSize
                val bytes = ByteArray(byteLength)
                for (i in bytes.indices) bytes[i] = data.get(cursor + i)
                String(bytes, Charsets.UTF_8)
            } else {
                var cursor = stringOffset
                val charLength = readLength16(data, cursor)
                cursor += if (unsignedShort(data, cursor) and 0x8000 != 0) 4 else 2
                val chars = CharArray(charLength) { i ->
                    data.getShort(cursor + i * 2).toInt().toChar()
                }
                String(chars)
            }
        }
    }

    private fun readLength8(data: ByteBuffer, offset: Int): Pair<Int, Int> {
        val first = data.get(offset).toInt() and 0xff
        return if (first and 0x80 == 0) first to 1 else {
            (((first and 0x7f) shl 8) or (data.get(offset + 1).toInt() and 0xff)) to 2
        }
    }

    private fun readLength16(data: ByteBuffer, offset: Int): Int {
        val first = unsignedShort(data, offset)
        return if (first and 0x8000 == 0) first else {
            ((first and 0x7fff) shl 16) or unsignedShort(data, offset + 2)
        }
    }

    private fun unsignedShort(data: ByteBuffer, offset: Int): Int =
        data.getShort(offset).toInt() and 0xffff

    private fun copyToCache(context: Context, source: File): File =
        File.createTempFile("sargam_updater_test_", ".apk", context.cacheDir).also {
            source.copyTo(it, overwrite = true)
        }

    private fun stripApkSigningFiles(signedApk: File, outputApk: File) {
        ZipInputStream(signedApk.inputStream().buffered()).use { input ->
            ZipOutputStream(outputApk.outputStream().buffered()).use { output ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (!entry.isApkSignatureFile()) {
                        output.putNextEntry(ZipEntry(entry.name))
                        input.copyTo(output)
                        output.closeEntry()
                    }
                    input.closeEntry()
                }
            }
        }
    }

    private fun ZipEntry.isApkSignatureFile(): Boolean {
        if (!name.startsWith("META-INF/", ignoreCase = true)) return false
        val signatureEntry = name.substringAfterLast('/')
        return signatureEntry.equals("MANIFEST.MF", ignoreCase = true) ||
            signatureEntry.substringAfterLast('.').uppercase() in setOf("SF", "RSA", "DSA", "EC")
    }

    private data class FakeResponse(
        val statusCode: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val contentLength: Long = -1L,
        val inputStreamFactory: (() -> InputStream)? = null,
        val onDisconnect: (() -> Unit)? = null,
    )

    private class FakeHttpURLConnection(
        url: URL,
        private val response: FakeResponse
    ) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() {
            response.onDisconnect?.invoke()
        }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = response.statusCode
        override fun getHeaderField(name: String?): String? = name?.let(response.headers::get)
        override fun getInputStream(): InputStream =
            response.inputStreamFactory?.invoke() ?: ByteArrayInputStream(response.body)
        override fun getContentLengthLong(): Long = response.contentLength
    }

    private class CapturingContext(base: Context) : ContextWrapper(base) {
        val startedIntents = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            startedIntents += intent
        }
    }

    private companion object {
        const val TEST_APK_RESOURCE =
            "/com/metrolist/music/utils/updater-identity-fixture.apk"
        const val testFixtureSignerSha256 =
            "122f130ea5332ccfee86bb7ff508e120d5c69409103e35c7613c1f6b89fba15c"
        const val RES_XML_TYPE = 0x0003
        const val RES_STRING_POOL_TYPE = 0x0001
        const val RES_XML_START_ELEMENT_TYPE = 0x0102
        const val UTF8_FLAG = 0x00000100
        const val TYPE_STRING = 0x03
        const val trustedSignerSha256 =
            "5d5524b7daec75e2b8843587c615b2143af09b9381708f8e7d47a341197a982c"
        const val officialApkUrl =
            "https://github.com/sauravmishra05/Sargam/releases/download/v13.7.0/Sargam.apk"
        const val validTestHash =
            "6d52643d29cf78fd5f10464c7a64012439f29767e48830064b06df40fe97d527"
    }
}
