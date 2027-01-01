package com.metrolist.music.lyrics

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsPlusProviderTest {
    private fun captureV2Request(
        duration: Int,
        album: String? = "Test Album",
    ): Url =
        runBlocking {
            var capturedUrl: Url? = null
            val engine =
                MockEngine { request ->
                    capturedUrl = request.url
                    respond(
                        content = "{}",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            val httpClient = HttpClient(engine)
            try {
                LyricsPlusProvider.fetchV2Response(
                    url = "https://lyricsplus.example.com",
                    title = "Test Song",
                    artist = "Test Artist",
                    duration = duration,
                    album = album,
                    httpClient = httpClient,
                )
            } finally {
                httpClient.close()
            }
            requireNotNull(capturedUrl) { "Expected /v2/lyrics/get request to be issued" }
        }

    @Test
    fun `fetchV2Response sends duration 215 in seconds without dividing by 1000`() {
        val url = captureV2Request(duration = 215)
        assertEquals("/v2/lyrics/get", url.encodedPath)
        assertEquals("Test Song", url.parameters["title"])
        assertEquals("Test Artist", url.parameters["artist"])
        assertEquals("Test Album", url.parameters["album"])
        assertEquals("215", url.parameters["duration"])
    }

    @Test
    fun `fetchV2Response sends duration 180 in seconds`() {
        val url = captureV2Request(duration = 180)
        assertEquals("180", url.parameters["duration"])
    }

    @Test
    fun `fetchV2Response sends short duration 45 in seconds`() {
        val url = captureV2Request(duration = 45)
        assertEquals("45", url.parameters["duration"])
    }

    @Test
    fun `fetchV2Response sends long duration 1200 unchanged`() {
        val url = captureV2Request(duration = 1200)
        assertEquals("1200", url.parameters["duration"])
    }

    @Test
    fun `fetchV2Response omits duration parameter when duration is zero`() {
        val url = captureV2Request(duration = 0)
        assertNull(url.parameters["duration"])
    }

    @Test
    fun `fetchV2Response omits duration parameter when duration is negative`() {
        val url = captureV2Request(duration = -1)
        assertNull(url.parameters["duration"])
    }

    @Test
    fun `fetchV2Response omits blank album while keeping duration in seconds`() {
        val url = captureV2Request(duration = 215, album = "   ")
        assertNull(url.parameters["album"])
        assertEquals("215", url.parameters["duration"])
    }
}
