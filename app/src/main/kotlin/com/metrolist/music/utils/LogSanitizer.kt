/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

/**
 * Redacts credentials, tokens, session cookies, and PII before crash reports or diagnostics
 * are persisted to disk or shared externally.
 */
object LogSanitizer {
    private val BEARER_REGEX = Regex("""Bearer\s+[A-Za-z0-9._\-~+/]+=*""", RegexOption.IGNORE_CASE)
    private val DEEPL_AUTH_REGEX = Regex("""DeepL-Auth-Key\s+[A-Za-z0-9._\-:]+""", RegexOption.IGNORE_CASE)
    private val AUTH_HEADER_REGEX = Regex("""(Authorization\s*[:=]\s*)(?!(?:Bearer|DeepL-Auth-Key)\s)[^\r\n,;]+""", RegexOption.IGNORE_CASE)
    private val SK_KEY_REGEX = Regex("""sk-[A-Za-z0-9_\-]{8,}""")
    private val DEEPL_KEY_REGEX = Regex("""\b[A-Za-z0-9\-]{16,}:fx\b""")
    private val COOKIE_HEADER_REGEX = Regex("""\bCookie\s*[:=]\s*[^\r\n]+""", RegexOption.IGNORE_CASE)
    private val SENSITIVE_COOKIE_PAIR_REGEX = Regex(
        """\b(?:__Secure-[13]P(?:API)?SID|SAPISID|APISID|LOGIN_INFO|SIDCC|HSID|SSID|SID)=([^;\s,"']+)""",
    )
    private val QUERY_SECRET_REGEX = Regex(
        """([?&](?:key|token|auth|code|access_token|refresh_token|id_token|pot|po_token|password|secret|sig)=)([^&\s#"']+)""",
        RegexOption.IGNORE_CASE,
    )
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_REGEX = Regex("""(?<!\w)\+\d{7,15}\b""")

    fun redact(raw: String?): String {
        if (raw.isNullOrEmpty()) return raw.orEmpty()
        var redacted = raw
        redacted = BEARER_REGEX.replace(redacted, "Bearer [REDACTED]")
        redacted = DEEPL_AUTH_REGEX.replace(redacted, "DeepL-Auth-Key [REDACTED]")
        redacted = AUTH_HEADER_REGEX.replace(redacted, "$1[REDACTED]")
        redacted = SK_KEY_REGEX.replace(redacted, "[REDACTED_KEY]")
        redacted = DEEPL_KEY_REGEX.replace(redacted, "[REDACTED_KEY]")
        redacted = COOKIE_HEADER_REGEX.replace(redacted, "Cookie: [REDACTED]")
        redacted = SENSITIVE_COOKIE_PAIR_REGEX.replace(redacted) { match ->
            val key = match.value.substringBefore('=')
            "$key=[REDACTED]"
        }
        redacted = QUERY_SECRET_REGEX.replace(redacted, "$1[REDACTED]")
        redacted = EMAIL_REGEX.replace(redacted, "[REDACTED_EMAIL]")
        redacted = PHONE_REGEX.replace(redacted, "[REDACTED_PHONE]")
        return redacted
    }
}
