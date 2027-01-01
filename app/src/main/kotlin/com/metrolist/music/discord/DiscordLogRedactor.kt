package com.metrolist.music.discord

/**
 * Redacts credentials, tokens, API keys, and user/session identifiers before logging.
 */
object DiscordLogRedactor {
    private val bearerRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9\-._~+/=]+""")
    private val jsonSecretRegex = Regex(
        """(?i)"(access_token|refresh_token|token|session_id|sessionKey|sk|api_key|api_sig|secret|password|authorization|cookie)"\s*:\s*"[^"]*""""
    )
    private val querySecretRegex = Regex(
        """(?i)([?&](?:access_token|refresh_token|token|code|sk|api_key|api_sig|password|session)=)[^&\s]+"""
    )
    private val snowflakeUserRegex = Regex("""(?i)"(?:id|user_id)"\s*:\s*"\d{15,22}"""")

    fun redact(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        var sanitized = input
        sanitized = bearerRegex.replace(sanitized, "Bearer [REDACTED]")
        sanitized = jsonSecretRegex.replace(sanitized) { match ->
            val key = match.groupValues[1]
            """"$key":"[REDACTED]""""
        }
        sanitized = querySecretRegex.replace(sanitized) { match ->
            "${match.groupValues[1]}[REDACTED]"
        }
        sanitized = snowflakeUserRegex.replace(sanitized, "\"id\":\"[REDACTED]\"")
        return sanitized
    }
}
