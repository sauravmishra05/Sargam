/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import java.net.URI
import java.util.Locale

/**
 * Pure validation helpers for external Intents, deep links, widget targets,
 * Discord OAuth callbacks, and WebView login URLs.
 */
object IntentSecurityValidator {
    private val SAFE_ROUTE_SEGMENT_REGEX = Regex("""^[A-Za-z0-9._~-]{1,128}$""")
    private val LISTEN_ROOM_CODE_REGEX = Regex("""^[A-Za-z0-9]{4,10}$""")

    private val TRUSTED_YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "m.youtube.com",
        "www.youtube.com",
        "music.youtube.com",
        "youtu.be",
    )

    private val TRUSTED_LISTEN_HOSTS = setOf(
        "metrolist.cc",
        "www.metrolist.cc",
    )

    private val TRUSTED_LOGIN_EXACT_HOSTS = setOf(
        "accounts.google.com",
        "music.youtube.com",
        "accounts.youtube.com",
        "myaccount.google.com",
        "consent.youtube.com",
        "consent.google.com",
        "www.youtube.com",
        "m.youtube.com",
    )

    fun sanitizeRouteSegment(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed == "." || trimmed == ".." || trimmed.contains("..")) {
            return null
        }
        return trimmed.takeIf { SAFE_ROUTE_SEGMENT_REGEX.matches(it) }
    }

    fun sanitizeTopSongsLimit(raw: String?): String {
        val parsed = raw?.trim()?.toIntOrNull()
        return if (parsed != null && parsed in 1..1000) parsed.toString() else "50"
    }

    fun isValidListenRoomCode(code: String?): Boolean {
        val trimmed = code?.trim() ?: return false
        return LISTEN_ROOM_CODE_REGEX.matches(trimmed)
    }

    fun isTrustedListenUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        if (uri.rawUserInfo != null) return false
        if (uri.port != -1) return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        val path = uri.path.orEmpty()
        if (path.contains("..")) return false

        return when (scheme) {
            "https" -> {
                if (host !in TRUSTED_LISTEN_HOSTS) return false
                val normalized = path.trimEnd('/')
                if (normalized == "/listen") return true
                if (!normalized.startsWith("/listen/")) return false
                val remainder = normalized.removePrefix("/listen/")
                remainder.isNotEmpty() && !remainder.contains('/')
            }
            "sargam" -> {
                if (host != "listen") return false
                val normalized = path.trimEnd('/')
                if (normalized.isEmpty()) return true
                val remainder = normalized.removePrefix("/")
                remainder.isNotEmpty() && !remainder.contains('/')
            }
            else -> false
        }
    }

    fun isTrustedYouTubeUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        if (uri.rawUserInfo != null) return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        return when (scheme) {
            "https", "http" -> {
                val host = uri.host?.lowercase(Locale.US) ?: return false
                host in TRUSTED_YOUTUBE_HOSTS
            }
            "vnd.youtube", "vnd.youtube.launch" -> true
            else -> false
        }
    }

    fun isTrustedDiscordOAuthIntent(action: String?, url: String?): Boolean {
        if (action != "android.intent.action.VIEW") return false
        val uri = parseUri(url) ?: return false
        if (uri.rawUserInfo != null) return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        val path = uri.path.orEmpty()
        return scheme == "metrolistdiscord" &&
            host == "oauth2" &&
            (path == "/callback" || path.startsWith("/callback/"))
    }

    fun isTrustedLoginHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase(Locale.US)
        return lower in TRUSTED_LOGIN_EXACT_HOSTS ||
            lower.endsWith(".accounts.google.com") ||
            lower.endsWith(".music.youtube.com")
    }

    fun isTrustedLoginUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        if (uri.rawUserInfo != null) return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "https") return false
        return isTrustedLoginHost(uri.host)
    }

    fun isMusicYouTubeLoginCompletionUrl(url: String?): Boolean {
        if (!isTrustedLoginUrl(url)) return false
        val host = parseUri(url)?.host?.lowercase(Locale.US) ?: return false
        return host == "music.youtube.com"
    }

    private fun parseUri(raw: String?): URI? {
        if (raw.isNullOrBlank()) return null
        return try {
            URI(raw.trim())
        } catch (_: Exception) {
            null
        }
    }
}
