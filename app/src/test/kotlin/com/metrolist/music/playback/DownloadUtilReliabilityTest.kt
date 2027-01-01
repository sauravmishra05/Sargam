/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DownloadUtilReliabilityTest {

    @Test
    fun `isValidStreamUrl accepts http and https URLs and rejects invalid schemes`() {
        assertTrue(isValidStreamUrl("https://rr1---sn-example.googlevideo.com/videoplayback?itag=251"))
        assertTrue(isValidStreamUrl("http://127.0.0.1:8080/audio.webm"))

        assertFalse(isValidStreamUrl(null))
        assertFalse(isValidStreamUrl(""))
        assertFalse(isValidStreamUrl("   "))
        assertFalse(isValidStreamUrl("content://media/external/audio/media/42"))
        assertFalse(isValidStreamUrl("file:///storage/emulated/0/Music/track.mp3"))
        assertFalse(isValidStreamUrl("ftp://example.com/audio.mp3"))
        assertFalse(isValidStreamUrl("not-a-url"))
    }

    @Test
    fun `extractMimeType and extractCodecs handle missing codecs parameter safely`() {
        assertEquals("audio/mp4", extractMimeType("audio/mp4; codecs=\"mp4a.40.2\""))
        assertEquals("mp4a.40.2", extractCodecs("audio/mp4; codecs=\"mp4a.40.2\""))

        assertEquals("audio/webm", extractMimeType("audio/webm; codecs=\"opus\""))
        assertEquals("opus", extractCodecs("audio/webm; codecs=\"opus\""))

        // Previously threw IndexOutOfBoundsException when codecs= was absent
        assertEquals("audio/webm", extractMimeType("audio/webm"))
        assertEquals("", extractCodecs("audio/webm"))

        assertEquals("mp4a.40.2", extractCodecs("audio/mp4; codecs='mp4a.40.2'; profile=2"))
    }

    @Test
    fun `appendRangeIfMissing appends safely and avoids duplicate range parameters`() {
        assertEquals(
            "https://cdn.example.com/stream?range=0-12345",
            appendRangeIfMissing("https://cdn.example.com/stream", 12345L),
        )
        assertEquals(
            "https://cdn.example.com/stream?itag=251&range=0-12345",
            appendRangeIfMissing("https://cdn.example.com/stream?itag=251", 12345L),
        )
        assertEquals(
            "https://cdn.example.com/stream?itag=251&range=0-999",
            appendRangeIfMissing("https://cdn.example.com/stream?itag=251&range=0-999", 12345L),
        )
        assertEquals(
            "https://cdn.example.com/stream?itag=251",
            appendRangeIfMissing("https://cdn.example.com/stream?itag=251", 0L),
        )
    }

    @Test
    fun `parseContentRangeTotalLength parses valid Content-Range headers only`() {
        assertEquals(987654L, parseContentRangeTotalLength("bytes 0-0/987654"))
        assertEquals(4096L, parseContentRangeTotalLength("bytes 0-1023/4096"))

        assertNull(parseContentRangeTotalLength(null))
        assertNull(parseContentRangeTotalLength(""))
        assertNull(parseContentRangeTotalLength("bytes 0-0/*"))
        assertNull(parseContentRangeTotalLength("bytes 0-0/0"))
        assertNull(parseContentRangeTotalLength("items 0-0/100"))
    }

    @Test
    fun `resolveContentLength succeeds on HEAD 200 with positive Content-Length`() {
        val requests = AtomicInteger(0)
        val server = LocalTestHttpServer { req ->
            requests.incrementAndGet()
            assertEquals("HEAD", req.method)
            assertEquals("SargamTestAgent", req.headers["user-agent"])
            TestHttpResponse(
                statusCode = 200,
                headers = mapOf("Content-Length" to "54321"),
            )
        }

        server.use {
            val client = OkHttpClient()
            val url = "http://127.0.0.1:${server.port}/stream"
            val length = resolveContentLength(
                client = client,
                streamUrl = url,
                headers = mapOf("User-Agent" to "SargamTestAgent"),
            )
            assertEquals(54321L, length)
            assertEquals(1, requests.get())
        }
    }

    @Test
    fun `resolveContentLength falls back to Range GET when HEAD returns 403`() {
        val methods = mutableListOf<String>()
        val server = LocalTestHttpServer { req ->
            methods.add(req.method)
            if (req.method == "HEAD") {
                TestHttpResponse(statusCode = 403)
            } else {
                assertEquals("bytes=0-0", req.headers["range"])
                TestHttpResponse(
                    statusCode = 206,
                    headers = mapOf("Content-Range" to "bytes 0-0/987654"),
                    body = byteArrayOf(0x42),
                )
            }
        }

        server.use {
            val client = OkHttpClient()
            val url = "http://127.0.0.1:${server.port}/stream"
            val length = resolveContentLength(client = client, streamUrl = url)
            assertEquals(987654L, length)
            assertEquals(listOf("HEAD", "GET"), methods)
        }
    }

    @Test
    fun `resolveContentLength retries transient 503 responses and recovers`() {
        val attempts = AtomicInteger(0)
        val server = LocalTestHttpServer {
            val currentAttempt = attempts.incrementAndGet()
            if (currentAttempt == 1) {
                TestHttpResponse(statusCode = 503)
            } else {
                TestHttpResponse(
                    statusCode = 200,
                    headers = mapOf("Content-Length" to "77777"),
                )
            }
        }

        server.use {
            val client = OkHttpClient()
            val url = "http://127.0.0.1:${server.port}/stream"
            val length = resolveContentLength(client = client, streamUrl = url, maxAttempts = 3)
            assertEquals(77777L, length)
            assertEquals(2, attempts.get())
        }
    }

    @Test
    fun `resolveContentLength fails fast on permanent 404 without retrying`() {
        val attempts = AtomicInteger(0)
        val server = LocalTestHttpServer {
            attempts.incrementAndGet()
            TestHttpResponse(statusCode = 404)
        }

        server.use {
            val client = OkHttpClient()
            val url = "http://127.0.0.1:${server.port}/stream"
            assertThrows(IOException::class.java) {
                resolveContentLength(client = client, streamUrl = url, maxAttempts = 3)
            }
            assertEquals(1, attempts.get())
        }
    }

    @Test
    fun `resolveContentLength rejects missing or non-positive Content-Length`() {
        val server = LocalTestHttpServer {
            TestHttpResponse(
                statusCode = 200,
                headers = mapOf("Content-Length" to "0"),
            )
        }

        server.use {
            val client = OkHttpClient()
            val url = "http://127.0.0.1:${server.port}/stream"
            assertThrows(IOException::class.java) {
                resolveContentLength(client = client, streamUrl = url, maxAttempts = 2)
            }
        }
    }

    @Test
    fun `resolveContentLength respects thread interruption for cancellation`() {
        Thread.currentThread().interrupt()
        try {
            assertThrows(InterruptedIOException::class.java) {
                resolveContentLength(
                    client = OkHttpClient(),
                    streamUrl = "https://cdn.example.com/audio",
                )
            }
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `buildSharedHttpClient resolves proxy dynamically and stops infinite 407 loops`() {
        val proxyAttempts = AtomicInteger(0)
        val server = LocalTestHttpServer {
            proxyAttempts.incrementAndGet()
            TestHttpResponse(
                statusCode = 407,
                headers = mapOf("Proxy-Authenticate" to "Basic realm=\"TestProxy\""),
            )
        }

        server.use {
            var dynamicProxy: Proxy? = null
            var dynamicAuth: String? = null
            val client = buildSharedHttpClient(
                proxyProvider = { dynamicProxy },
                proxyAuthProvider = { dynamicAuth },
            )

            // Update proxy settings AFTER client construction (mirrors App startup initialization order)
            dynamicProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", server.port))
            dynamicAuth = "Basic dXNlcjpwYXNz"

            val request = Request.Builder()
                .url("http://example.com/test")
                .build()

            client.newCall(request).execute().use { response ->
                assertEquals(407, response.code)
            }
            // Initial attempt without Proxy-Authorization + 1 retry with Proxy-Authorization = 2 max
            assertEquals(2, proxyAttempts.get())
        }
    }

    @Test
    fun `isValidCompletedDownload enforces non-zero and expected byte length`() {
        val emptyCompleted = createDownload(
            id = "song_empty",
            state = Download.STATE_COMPLETED,
            contentLength = 1024L,
            bytesDownloaded = 0L,
        )
        assertFalse(isValidCompletedDownload(emptyCompleted))

        val validExact = createDownload(
            id = "song_ok",
            state = Download.STATE_COMPLETED,
            contentLength = 2048L,
            bytesDownloaded = 2048L,
        )
        assertTrue(isValidCompletedDownload(validExact))

        val validUnknownLength = createDownload(
            id = "song_unknown_len",
            state = Download.STATE_COMPLETED,
            contentLength = C.LENGTH_UNSET.toLong(),
            bytesDownloaded = 512L,
        )
        assertTrue(isValidCompletedDownload(validUnknownLength))

        val truncated = createDownload(
            id = "song_trunc",
            state = Download.STATE_COMPLETED,
            contentLength = 2048L,
            bytesDownloaded = 1024L,
        )
        assertFalse(isValidCompletedDownload(truncated))

        val failedDownload = createDownload(
            id = "song_failed",
            state = Download.STATE_FAILED,
            contentLength = 2048L,
            bytesDownloaded = 2048L,
        )
        assertFalse(isValidCompletedDownload(failedDownload))
    }

    private fun createDownload(
        id: String,
        state: Int,
        contentLength: Long,
        bytesDownloaded: Long,
    ): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("https://example.com/$id")).build()
        val progress = DownloadProgress().apply {
            this.bytesDownloaded = bytesDownloaded
            this.percentDownloaded = if (contentLength > 0) (bytesDownloaded * 100f / contentLength) else C.PERCENTAGE_UNSET.toFloat()
        }
        val failureReason =
            if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE
        return Download(
            request,
            state,
            100L,
            200L,
            contentLength,
            Download.STOP_REASON_NONE,
            failureReason,
            progress,
        )
    }

    private data class TestHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    private class TestHttpResponse(
        val statusCode: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    private class LocalTestHttpServer(
        private val handler: (TestHttpRequest) -> TestHttpResponse,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = socket.localPort

        @Volatile
        private var closed = false

        private val worker = thread(isDaemon = true, name = "test-http-$port") {
            while (!closed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                        val requestLine = reader.readLine() ?: return@use
                        val parts = requestLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty()
                        val headers = mutableMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val colonIdx = line.indexOf(':')
                            if (colonIdx > 0) {
                                headers[line.substring(0, colonIdx).trim().lowercase()] =
                                    line.substring(colonIdx + 1).trim()
                            }
                        }

                        val response = handler(TestHttpRequest(method, path, headers))
                        val out = s.getOutputStream()
                        val sb = StringBuilder()
                        sb.append("HTTP/1.1 ").append(response.statusCode).append(" OK\r\n")
                        sb.append("Connection: close\r\n")
                        response.headers.forEach { (k, v) ->
                            sb.append(k).append(": ").append(v).append("\r\n")
                        }
                        if (response.headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                            if (response.body.isNotEmpty()) {
                                sb.append("Content-Length: ").append(response.body.size).append("\r\n")
                            } else if (method != "HEAD") {
                                sb.append("Content-Length: 0\r\n")
                            }
                        }
                        sb.append("\r\n")
                        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                        if (response.body.isNotEmpty() && method != "HEAD") {
                            out.write(response.body)
                        }
                        out.flush()
                    }
                }
            }
        }

        override fun close() {
            closed = true
            runCatching { socket.close() }
            runCatching { worker.join(1_000) }
        }
    }
}
