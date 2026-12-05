package com.metrolist.music.utils

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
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
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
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
        Updater.client.close()
        Updater.client = HttpClient()
        Updater.httpConnectionFactory = { it.openConnection() as HttpURLConnection }
        Updater.apkIdentityReader = { context, file -> Updater.readApkIdentity(context, file) }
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
        val headers: Map<String, String> = emptyMap()
    )

    private class FakeHttpURLConnection(
        url: URL,
        private val response: FakeResponse
    ) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = response.statusCode
        override fun getHeaderField(name: String?): String? = name?.let(response.headers::get)
        override fun getInputStream(): InputStream = ByteArrayInputStream(response.body)
        override fun getContentLengthLong(): Long = -1L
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
