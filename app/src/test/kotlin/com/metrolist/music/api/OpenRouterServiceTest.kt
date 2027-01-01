package com.metrolist.music.api

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterServiceTest {

    @After
    fun tearDown() {
        OpenRouterService.customClient = null
    }

    private fun setMockInterceptor(handler: (Interceptor.Chain) -> Response) {
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain) })
            .build()
        OpenRouterService.customClient = mockClient
    }

    private fun createJsonResponse(chain: Interceptor.Chain, statusCode: Int, body: String): Response {
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(statusCode)
            .message(if (statusCode == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Test
    fun `generateAiPlaylistSuggestions handles valid 5 song response`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}, {\"title\": \"Song 2\", \"artist\": \"Artist 2\"}, {\"title\": \"Song 3\", \"artist\": \"Artist 3\"}, {\"title\": \"Song 4\", \"artist\": \"Artist 4\"}, {\"title\": \"Song 5\", \"artist\": \"Artist 5\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key", targetCount = 5)

        assertTrue(result.exceptionOrNull()?.message ?: "Success", result.isSuccess)
        assertTrue(result.getOrNull()!!.contains("Song 5"))
    }

    @Test
    fun `generateAiPlaylistSuggestions handles valid 15 song response`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 15\", \"artist\": \"Artist 15\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("party", "fake_key", targetCount = 15)

        assertTrue(result.exceptionOrNull()?.message ?: "Success", result.isSuccess)
        assertTrue(result.getOrNull()!!.contains("Song 15"))
    }

    @Test
    fun `generateAiPlaylistSuggestions handles valid 50 song response`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 50\", \"artist\": \"Artist 50\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("workout", "fake_key", targetCount = 50)

        assertTrue(result.exceptionOrNull()?.message ?: "Success", result.isSuccess)
        assertTrue(result.getOrNull()!!.contains("Song 50"))
    }

    @Test
    fun `generateAiPlaylistSuggestions accepts JSON with valid escaped backslash`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"AC\\\\DC Track\", \"artist\": \"AC\\\\DC\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("rock", "fake_key")

        assertTrue(result.isSuccess)
        val content = result.getOrNull()!!
        assertEquals("[{\"title\": \"AC\\\\DC Track\", \"artist\": \"AC\\\\DC\"}]", content)
    }

    @Test
    fun `generateAiPlaylistSuggestions accepts JSON containing all four permitted JSON whitespace characters`() = runBlocking {
        val jsonBody = "{\r\n\t\"choices\": [\r\n\t\t{\r\n\t\t\t\"finish_reason\": \"stop\",\r\n\t\t\t\"message\": {\r\n\t\t\t\t\"content\": \"[ { \\\"title\\\": \\\"Song 1\\\", \\\"artist\\\": \\\"Artist 1\\\" } ]\"\r\n\t\t\t}\r\n\t\t}\r\n\t]\r\n}"

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrNull()!!.contains("Song 1"))
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects invalid escape sequence`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song \q\", \"artist\": \"Artist\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("Invalid escape sequence"))
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects unescaped control characters in strings`() = runBlocking {
        val jsonBody = "{\n\"choices\": [{\n\"finish_reason\": \"stop\",\n\"message\": {\n\"content\": \"[{\\\"title\\\": \\\"Song\nTitle\\\", \\\"artist\\\": \\\"Artist\\\"}]\"\n}\n}]\n}"

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions handles valid unicode escapes and quotes`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song \\u0020 Title\", \"artist\": \"Artist \\\"One\\\"\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isSuccess)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects leading zero numbers in response`() = runBlocking {
        val jsonBody = """
            {
                "code": 01,
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("Leading zero not allowed"))
    }

    @Test
    fun `generateAiPlaylistSuggestions handles valid negative numbers decimals and exponents`() = runBlocking {
        val jsonBody = """
            {
                "temp": -42.5e+2,
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isSuccess)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects incomplete decimals and exponents`() = runBlocking {
        val incompleteDecimal = """{"temp": 1., "choices": [{"finish_reason": "stop", "message": {"content": "[]"}}]}"""
        setMockInterceptor { chain -> createJsonResponse(chain, 200, incompleteDecimal) }
        assertTrue(OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key").isFailure)

        val incompleteExponent = """{"temp": 1e, "choices": [{"finish_reason": "stop", "message": {"content": "[]"}}]}"""
        setMockInterceptor { chain -> createJsonResponse(chain, 200, incompleteExponent) }
        assertTrue(OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key").isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects non JSON whitespace`() = runBlocking {
        val nonJsonWhitespace = "{\u00A0\"choices\": []}"
        setMockInterceptor { chain -> createJsonResponse(chain, 200, nonJsonWhitespace) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects invalid JSON inside square brackets`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[ invalid json string inside brackets ]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects missing comma between objects`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"} {\"title\": \"Song 2\", \"artist\": \"Artist 2\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue("Missing comma between objects must return failure", result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects primitive array elements`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[1, 2, 3]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue("Primitive array elements must return failure", result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects track object with blank title or artist`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"\", \"artist\": \"Artist 1\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue("Track with blank title must return failure", result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects empty JSON array`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects missing finish_reason`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("Missing finish_reason"))
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects missing response body`() = runBlocking {
        setMockInterceptor { chain -> createJsonResponse(chain, 200, "") }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects missing choices array`() = runBlocking {
        setMockInterceptor { chain -> createJsonResponse(chain, 200, "{}") }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects missing message`() = runBlocking {
        val jsonBody = """{"choices": [{"finish_reason": "stop"}]}"""
        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects unrelated JSON field containing fake content`() = runBlocking {
        val jsonBody = """{"unrelated_fake_field": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}]"}"""
        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions processes only the first choice when multiple choices are present`() = runBlocking {
        val jsonBody = """
            {
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": "[{\"title\": \"First Choice Song\", \"artist\": \"Artist 1\"}]"
                        }
                    },
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": "[{\"title\": \"Second Choice Song\", \"artist\": \"Artist 2\"}]"
                        }
                    }
                ]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrNull()!!.contains("First Choice Song"))
        assertFalse(result.getOrNull()!!.contains("Second Choice Song"))
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects truncated json response with finish_reason length`() = runBlocking {
        val truncatedJsonBody = """
            {
                "choices": [{
                    "finish_reason": "length",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}, {\"title\": \"Song 2\", \"artist\": \"Artist 2\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, truncatedJsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("workout", "fake_key", targetCount = 50)

        assertTrue("Truncated response with finish_reason=length must return failure", result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("finish_reason=length"))
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects finish_reason length with malformed JSON`() = runBlocking {
        val truncatedJsonBody = """
            {
                "choices": [{
                    "finish_reason": "length",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}, {\"title\": \"Song 2\""
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, truncatedJsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("workout", "fake_key", targetCount = 50)

        assertTrue(result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions rejects incomplete json array missing closing bracket`() = runBlocking {
        val incompleteJsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, incompleteJsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("workout", "fake_key")

        assertTrue("Incomplete JSON array missing closing bracket must return failure", result.isFailure)
    }

    @Test
    fun `generateAiPlaylistSuggestions handles finish_reason stop`() = runBlocking {
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Kesariya\", \"artist\": \"Arijit Singh\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain -> createJsonResponse(chain, 200, jsonBody) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("love", "fake_key")

        assertTrue(result.exceptionOrNull()?.message ?: "Success", result.isSuccess)
        assertEquals("[{\"title\": \"Kesariya\", \"artist\": \"Arijit Singh\"}]", result.getOrNull())
    }

    @Test
    fun `generateAiPlaylistSuggestions handles HTTP 429 rate limit error`() = runBlocking {
        val errorJson = """{"error": {"message": "Rate limit exceeded"}}"""
        setMockInterceptor { chain -> createJsonResponse(chain, 429, errorJson) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("Rate limit exceeded"))
    }

    @Test
    fun `generateAiPlaylistSuggestions retries HTTP 5xx server error`() = runBlocking {
        var attempts = 0
        setMockInterceptor { chain ->
            attempts++
            if (attempts == 1) {
                createJsonResponse(chain, 500, "Internal Server Error")
            } else {
                val successBody = """{"choices": [{"finish_reason": "stop", "message": {"content": "[{\"title\": \"Maan\", \"artist\": \"Pawan Singh\"}]"}}]}"""
                createJsonResponse(chain, 200, successBody)
            }
        }

        val result = OpenRouterService.generateAiPlaylistSuggestions("bhojpuri", "fake_key")

        assertTrue(result.exceptionOrNull()?.message ?: "Success", result.isSuccess)
        assertEquals(2, attempts)
    }

    @Test
    fun `generateAiPlaylistSuggestions handles HTTP 4xx client error without retrying`() = runBlocking {
        var attempts = 0
        val errorJson = """{"error": {"message": "Invalid API key"}}"""
        setMockInterceptor { chain ->
            attempts++
            createJsonResponse(chain, 401, errorJson)
        }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "invalid_key")

        assertTrue(result.isFailure)
        assertEquals(1, attempts)
    }

    @Test
    fun `generateAiPlaylistSuggestions enforces retry limit on persistent failures`() = runBlocking {
        var attempts = 0
        setMockInterceptor { chain ->
            attempts++
            createJsonResponse(chain, 500, "Persistent Error")
        }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", "fake_key", maxRetries = 2)

        assertTrue(result.isFailure)
        assertEquals(2, attempts)
    }

    @Test
    fun `validateAndResolveBaseUrl accepts https and loopback http and rejects insecure remote or credentialed urls`() {
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            OpenRouterService.validateAndResolveBaseUrl(""),
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            OpenRouterService.validateAndResolveBaseUrl("https://openrouter.ai/api/v1/chat/completions"),
        )
        assertEquals(
            "http://localhost:11434/v1/chat/completions",
            OpenRouterService.validateAndResolveBaseUrl("http://localhost:11434/v1/chat/completions"),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1/chat/completions",
            OpenRouterService.validateAndResolveBaseUrl("http://127.0.0.1:8080/v1/chat/completions"),
        )

        val rejected = listOf(
            "http://evil.example/v1/chat/completions",
            "file:///etc/passwd",
            "https://user:pass@openrouter.ai/api/v1/chat/completions",
            "not-a-valid-url",
        )
        for (url in rejected) {
            var threw = false
            try {
                OpenRouterService.validateAndResolveBaseUrl(url)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for $url", threw)
        }
    }

    @Test
    fun `generateAiPlaylistSuggestions and translate reject insecure remote baseUrl before sending Authorization`() = runBlocking {
        var networkCalled = false
        setMockInterceptor { chain ->
            networkCalled = true
            createJsonResponse(chain, 200, "{}")
        }

        val suggestionResult = OpenRouterService.generateAiPlaylistSuggestions(
            prompt = "chill",
            apiKey = "sk-or-v1-supersecret123456",
            baseUrl = "http://insecure.example.com/v1/chat/completions",
        )
        assertTrue(suggestionResult.isFailure)
        assertFalse("HTTP client must not be invoked for insecure remote baseUrl", networkCalled)

        val translateResult = OpenRouterService.translate(
            text = "Hello",
            targetLanguage = "es",
            apiKey = "sk-or-v1-supersecret123456",
            baseUrl = "http://insecure.example.com/v1/chat/completions",
            model = "google/gemini-2.5-flash-lite",
            mode = "Literal",
        )
        assertTrue(translateResult.isFailure)
        assertFalse("HTTP client must not be invoked for insecure remote baseUrl", networkCalled)
    }

    @Test
    fun `generateAiPlaylistSuggestions redacts leaked API key from HTTP error response`() = runBlocking {
        val leakedKey = "sk-or-v1-secretkeyvalue99887766"
        val errorJson = """{"error": {"message": "Invalid credentials for Bearer $leakedKey and $leakedKey"}}"""
        setMockInterceptor { chain -> createJsonResponse(chain, 401, errorJson) }

        val result = OpenRouterService.generateAiPlaylistSuggestions("relaxing", leakedKey)

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertFalse("Error message leaked API key: $message", message.contains(leakedKey))
        assertTrue(message.contains("[REDACTED"))
    }

    @Test
    fun `generateAiPlaylistSuggestions safely escapes control characters in prompt and model`() = runBlocking {
        var capturedBody = ""
        val jsonBody = """
            {
                "choices": [{
                    "finish_reason": "stop",
                    "message": {
                        "content": "[{\"title\": \"Song 1\", \"artist\": \"Artist 1\"}]"
                    }
                }]
            }
        """.trimIndent()

        setMockInterceptor { chain ->
            val buffer = okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            capturedBody = buffer.readUtf8()
            createJsonResponse(chain, 200, jsonBody)
        }

        val result = OpenRouterService.generateAiPlaylistSuggestions(
            prompt = "line1\r\nline2\t\"quoted\"\\slash",
            apiKey = "fake_key",
            model = "custom\"model\tname",
        )

        assertTrue(result.isSuccess)
        val parsed = StructuralJsonParser(capturedBody).parseValue()
        assertTrue(parsed is JsonNode.Obj)
    }

    @Test
    fun `sanitizeErrorMessage redacts OpenRouter DeepL and Bearer credentials`() {
        val sanitized = OpenRouterService.sanitizeErrorMessage(
            "Failed with Bearer my.secret.token and DeepL-Auth-Key abcd1234-5678-90ab-cdef:fx and sk-proj-1234567890",
        ).orEmpty()

        assertFalse(sanitized.contains("my.secret.token"))
        assertFalse(sanitized.contains("abcd1234-5678-90ab-cdef:fx"))
        assertFalse(sanitized.contains("sk-proj-1234567890"))
    }
}

