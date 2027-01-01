/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import com.metrolist.music.BuildConfig
import kotlinx.serialization.Serializable
import java.net.URI
import java.util.Locale

@Serializable
data class ListenTogetherServer(
    val name: String,
    val url: String,
    val location: String,
    val operator: String,
    val isDevelopment: Boolean = false,
)

enum class EndpointErrorCode {
    MALFORMED_URL,
    UNSUPPORTED_SCHEME,
    INSECURE_TRANSPORT,
    MISSING_HOST,
    INVALID_PORT,
    UNSUPPORTED_HOST,
}

sealed interface EndpointValidation {
    data object NotConfigured : EndpointValidation

    data class Valid(
        val normalizedUrl: String,
        val isLocalDevelopment: Boolean,
    ) : EndpointValidation

    data class Invalid(
        val reason: String,
        val errorCode: EndpointErrorCode,
    ) : EndpointValidation
}

object ListenTogetherServers {
    private val LEGACY_UNAVAILABLE_HOSTS = setOf(
        "walker-talks-information-needed.trycloudflare.com",
        "metroserver.meowery.eu",
    )

    private val LEGACY_WEBSOCKET_SCHEMES = setOf("ws", "wss")

    private val LOCAL_DEV_HOSTS = setOf(
        "localhost",
        "127.0.0.1",
        "10.0.2.2",
        "::1",
        "[::1]",
    )

    // Firebase Realtime Database URL is resolved from google-services.json (project_info.firebase_url)
    // or an optional user-configured Firebase RTDB URL; no temporary WebSocket servers are bundled.
    val productionServers: List<ListenTogetherServer> = emptyList()

    // Debug-only Firebase Realtime Database Emulator presets for local development.
    val developmentServers: List<ListenTogetherServer> = listOf(
        ListenTogetherServer(
            name = "Firebase RTDB Emulator (Android Emulator)",
            url = "http://10.0.2.2:9000/?ns=sargam-a77e6",
            location = "Emulator Dev",
            operator = "Local Firebase Emulator",
            isDevelopment = true,
        ),
        ListenTogetherServer(
            name = "Firebase RTDB Emulator (ADB reverse)",
            url = "http://127.0.0.1:9000/?ns=sargam-a77e6",
            location = "Local Dev",
            operator = "Local Firebase Emulator",
            isDevelopment = true,
        ),
    )

    val defaultServerUrl: String = ""

    val servers: List<ListenTogetherServer>
        get() = availableServers(includeDevelopment = BuildConfig.DEBUG)

    fun availableServers(includeDevelopment: Boolean = BuildConfig.DEBUG): List<ListenTogetherServer> =
        if (includeDevelopment) {
            productionServers + developmentServers
        } else {
            productionServers
        }

    fun findByUrl(
        url: String,
        includeDevelopment: Boolean = BuildConfig.DEBUG,
    ): ListenTogetherServer? =
        availableServers(includeDevelopment).firstOrNull { it.url.equals(url.trim(), ignoreCase = true) }

    fun isLegacyUnavailableDefault(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase(Locale.US)
        if (scheme in LEGACY_WEBSOCKET_SCHEMES) {
            return true
        }
        val host = parsed?.host?.lowercase(Locale.US)
        return if (host != null) {
            host in LEGACY_UNAVAILABLE_HOSTS || host.endsWith(".trycloudflare.com")
        } else {
            LEGACY_UNAVAILABLE_HOSTS.any { trimmed.contains(it, ignoreCase = true) } ||
                trimmed.contains("trycloudflare.com", ignoreCase = true)
        }
    }

    fun isLocalDevelopmentHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase(Locale.US)?.removePrefix("[")?.removeSuffix("]") ?: return false
        return normalized in LOCAL_DEV_HOSTS || normalized == "::1"
    }

    fun isFirebaseRealtimeDatabaseHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase(Locale.US) ?: return false
        return (normalized.endsWith(".firebaseio.com") && normalized.length > ".firebaseio.com".length) ||
            (normalized.endsWith(".firebasedatabase.app") && normalized.length > ".firebasedatabase.app".length)
    }

    fun resolveDatabaseEndpoint(
        configuredOverrideUrl: String?,
        firebaseOptionsDatabaseUrl: String?,
        allowInsecureDev: Boolean = BuildConfig.DEBUG,
    ): EndpointValidation {
        val cleanedOverride = configuredOverrideUrl?.trim().orEmpty()
        if (cleanedOverride.isNotEmpty() && !isLegacyUnavailableDefault(cleanedOverride)) {
            return validateEndpoint(cleanedOverride, allowInsecureDev)
        }
        val cleanedFirebaseUrl = firebaseOptionsDatabaseUrl?.trim().orEmpty()
        if (cleanedFirebaseUrl.isNotEmpty()) {
            return validateEndpoint(cleanedFirebaseUrl, allowInsecureDev)
        }
        return EndpointValidation.NotConfigured
    }

    fun validateEndpoint(
        rawUrl: String?,
        allowInsecureDev: Boolean = BuildConfig.DEBUG,
    ): EndpointValidation {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return EndpointValidation.NotConfigured
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return EndpointValidation.Invalid(
                reason = "Database URL cannot contain spaces or control characters",
                errorCode = EndpointErrorCode.MALFORMED_URL,
            )
        }

        val parsed =
            try {
                URI(trimmed)
            } catch (_: Exception) {
                return EndpointValidation.Invalid(
                    reason = "Invalid Firebase Realtime Database URL format",
                    errorCode = EndpointErrorCode.MALFORMED_URL,
                )
            }

        val rawScheme = parsed.scheme?.lowercase(Locale.US)
        if (rawScheme.isNullOrBlank()) {
            return EndpointValidation.Invalid(
                reason = "Database URL must start with https://",
                errorCode = EndpointErrorCode.UNSUPPORTED_SCHEME,
            )
        }

        if (rawScheme != "https" && rawScheme != "http") {
            return EndpointValidation.Invalid(
                reason = "Unsupported protocol '$rawScheme'. Use an https:// Firebase Realtime Database URL",
                errorCode = EndpointErrorCode.UNSUPPORTED_SCHEME,
            )
        }

        val host = parsed.host?.takeIf { it.isNotBlank() }
            ?: return EndpointValidation.Invalid(
                reason = "Database URL is missing a valid hostname",
                errorCode = EndpointErrorCode.MISSING_HOST,
            )

        if (parsed.port != -1 && parsed.port !in 1..65535) {
            return EndpointValidation.Invalid(
                reason = "Port must be between 1 and 65535",
                errorCode = EndpointErrorCode.INVALID_PORT,
            )
        }

        val isLocal = isLocalDevelopmentHost(host)
        if (rawScheme == "http") {
            if (!allowInsecureDev) {
                return EndpointValidation.Invalid(
                    reason = "Encrypted https:// Firebase Realtime Database URL is required",
                    errorCode = EndpointErrorCode.INSECURE_TRANSPORT,
                )
            }
            if (!isLocal) {
                return EndpointValidation.Invalid(
                    reason = "http:// is only allowed for local Firebase Emulator hosts",
                    errorCode = EndpointErrorCode.INSECURE_TRANSPORT,
                )
            }
        } else if (!isLocal && !isFirebaseRealtimeDatabaseHost(host)) {
            return EndpointValidation.Invalid(
                reason = "URL must be a Firebase Realtime Database host (*.firebaseio.com or *.firebasedatabase.app)",
                errorCode = EndpointErrorCode.UNSUPPORTED_HOST,
            )
        }

        val normalizedPath =
            parsed.rawPath
                ?.trimEnd('/')
                ?.takeIf { it.isNotEmpty() }

        val normalizedUri =
            try {
                URI(
                    rawScheme,
                    null,
                    host.lowercase(Locale.US),
                    parsed.port,
                    normalizedPath,
                    if (isLocal) parsed.rawQuery else null,
                    null,
                )
            } catch (_: Exception) {
                return EndpointValidation.Invalid(
                    reason = "Invalid Firebase Realtime Database URL components",
                    errorCode = EndpointErrorCode.MALFORMED_URL,
                )
            }

        return EndpointValidation.Valid(
            normalizedUrl = normalizedUri.toASCIIString(),
            isLocalDevelopment = isLocal,
        )
    }

    fun redactUrlForLogging(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return "<not-configured>"
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme ?: "https"
            val host = uri.host ?: "<invalid-host>"
            val portSuffix = if (uri.port != -1) ":${uri.port}" else ""
            "$scheme://$host$portSuffix"
        }.getOrElse { "<malformed-url>" }
    }
}
