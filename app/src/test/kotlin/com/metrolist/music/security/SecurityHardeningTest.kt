/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.security

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.utils.CrashHandler
import com.metrolist.music.utils.IntentSecurityValidator
import com.metrolist.music.utils.LogSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SecurityHardeningTest {

    @Test
    fun `LogSanitizer redacts tokens cookies query secrets emails and phones`() {
        val raw = """
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig
            Authorization: DeepL-Auth-Key 12345678-aaaa-bbbb-cccc-1234567890ab:fx
            Key sk-or-v1-secretapikey987654321
            Cookie: SAPISID=secret_sapisid_123; __Secure-3PSID=secret_3psid_456; LOGIN_INFO=secret_login_789
            URL https://music.youtube.com/youtubei/v1/player?key=AIzaSySecretKey123&pot=secretPoToken999&sig=sigVal
            User alice.smith@example.com phone +14155550199
        """.trimIndent()

        val redacted = LogSanitizer.redact(raw)

        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9.payload.sig"))
        assertFalse(redacted.contains("12345678-aaaa-bbbb-cccc-1234567890ab:fx"))
        assertFalse(redacted.contains("sk-or-v1-secretapikey987654321"))
        assertFalse(redacted.contains("secret_sapisid_123"))
        assertFalse(redacted.contains("secret_3psid_456"))
        assertFalse(redacted.contains("secret_login_789"))
        assertFalse(redacted.contains("AIzaSySecretKey123"))
        assertFalse(redacted.contains("secretPoToken999"))
        assertFalse(redacted.contains("sigVal"))
        assertFalse(redacted.contains("alice.smith@example.com"))
        assertFalse(redacted.contains("+14155550199"))
        assertTrue(redacted.contains("[REDACTED"))
    }

    @Test
    fun `CrashHandler buildCrashLog sanitizes sensitive exception details`() {
        val handler = CrashHandler(ApplicationProvider.getApplicationContext())
        val exception = IllegalStateException(
            "Auth failed for bob@example.com (+919876543210) with Bearer secret_token_xyz and SAPISID=sapisid_secret",
        )

        val crashLog = handler.buildCrashLog(exception)

        assertTrue(crashLog.contains("Sargam Crash Report"))
        assertFalse(crashLog.contains("bob@example.com"))
        assertFalse(crashLog.contains("+919876543210"))
        assertFalse(crashLog.contains("secret_token_xyz"))
        assertFalse(crashLog.contains("sapisid_secret"))
        assertTrue(crashLog.contains("[REDACTED_EMAIL]"))
        assertTrue(crashLog.contains("[REDACTED_PHONE]"))
    }

    @Test
    fun `IntentSecurityValidator sanitizes route segments and top songs limits`() {
        assertEquals("PL_123-abc.xyz~1", IntentSecurityValidator.sanitizeRouteSegment("  PL_123-abc.xyz~1  "))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment(null))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment(""))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment("."))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment(".."))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment("../settings"))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment("id/with/slash"))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment("id?query=1"))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment("id#frag"))
        assertNull(IntentSecurityValidator.sanitizeRouteSegment("a".repeat(129)))

        assertEquals("50", IntentSecurityValidator.sanitizeTopSongsLimit(null))
        assertEquals("50", IntentSecurityValidator.sanitizeTopSongsLimit("0"))
        assertEquals("50", IntentSecurityValidator.sanitizeTopSongsLimit("-10"))
        assertEquals("50", IntentSecurityValidator.sanitizeTopSongsLimit("1001"))
        assertEquals("50", IntentSecurityValidator.sanitizeTopSongsLimit("50/evil"))
        assertEquals("100", IntentSecurityValidator.sanitizeTopSongsLimit("100"))
    }

    @Test
    fun `IntentSecurityValidator enforces Listen Together URL and room code validation`() {
        assertTrue(IntentSecurityValidator.isValidListenRoomCode("ABCD12"))
        assertFalse(IntentSecurityValidator.isValidListenRoomCode("AB"))
        assertFalse(IntentSecurityValidator.isValidListenRoomCode("../admin"))
        assertFalse(IntentSecurityValidator.isValidListenRoomCode("ROOM_12"))

        assertTrue(IntentSecurityValidator.isTrustedListenUrl("https://metrolist.cc/listen?code=ABCD12"))
        assertTrue(IntentSecurityValidator.isTrustedListenUrl("https://www.metrolist.cc/listen/ABCD12"))
        assertTrue(IntentSecurityValidator.isTrustedListenUrl("sargam://listen?code=ABCD12"))
        assertTrue(IntentSecurityValidator.isTrustedListenUrl("sargam://listen/ABCD12"))
        assertTrue(IntentSecurityValidator.isTrustedListenUrl("sargam://listen"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("http://metrolist.cc/listen?code=ABCD12"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("https://evil.example/listen?code=ABCD12"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("https://user@metrolist.cc/listen?code=ABCD12"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("sargam://user@listen?code=ABCD12"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("sargam://listen:8080?code=ABCD12"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("sargam://listen/extra/path"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("sargam://listen/../admin"))
        assertFalse(IntentSecurityValidator.isTrustedListenUrl("sargam://other?code=ABCD12"))
    }

    @Test
    fun `IntentSecurityValidator validates YouTube Discord OAuth and WebView login URLs`() {
        assertTrue(IntentSecurityValidator.isTrustedYouTubeUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(IntentSecurityValidator.isTrustedYouTubeUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(IntentSecurityValidator.isTrustedYouTubeUrl("vnd.youtube://dQw4w9WgXcQ"))
        assertFalse(IntentSecurityValidator.isTrustedYouTubeUrl("javascript:alert(1)"))
        assertFalse(IntentSecurityValidator.isTrustedYouTubeUrl("https://evil.example/watch?v=123"))
        assertFalse(IntentSecurityValidator.isTrustedYouTubeUrl("https://user@music.youtube.com/watch?v=123"))

        assertTrue(
            IntentSecurityValidator.isTrustedDiscordOAuthIntent(
                action = "android.intent.action.VIEW",
                url = "metrolistdiscord://oauth2/callback?code=abc123",
            ),
        )
        assertFalse(
            IntentSecurityValidator.isTrustedDiscordOAuthIntent(
                action = "android.intent.action.MAIN",
                url = "metrolistdiscord://oauth2/callback?code=abc123",
            ),
        )
        assertFalse(
            IntentSecurityValidator.isTrustedDiscordOAuthIntent(
                action = "android.intent.action.VIEW",
                url = "metrolistdiscord://evil/callback?code=abc123",
            ),
        )
        assertFalse(
            IntentSecurityValidator.isTrustedDiscordOAuthIntent(
                action = "android.intent.action.VIEW",
                url = "https://metrolistdiscord/oauth2/callback?code=abc123",
            ),
        )

        assertTrue(IntentSecurityValidator.isTrustedLoginUrl("https://accounts.google.com/ServiceLogin"))
        assertTrue(IntentSecurityValidator.isTrustedLoginUrl("https://music.youtube.com/"))
        assertFalse(IntentSecurityValidator.isTrustedLoginUrl("http://accounts.google.com/ServiceLogin"))
        assertFalse(IntentSecurityValidator.isTrustedLoginUrl("https://user@accounts.google.com/"))
        assertFalse(IntentSecurityValidator.isTrustedLoginUrl("https://accounts.google.com.evil.example/"))

        assertTrue(IntentSecurityValidator.isMusicYouTubeLoginCompletionUrl("https://music.youtube.com/"))
        assertFalse(IntentSecurityValidator.isMusicYouTubeLoginCompletionUrl("https://accounts.google.com/"))
        assertFalse(IntentSecurityValidator.isMusicYouTubeLoginCompletionUrl("http://music.youtube.com/"))
    }
}
