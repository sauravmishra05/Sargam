/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.navigation.NavController
import com.metrolist.music.utils.IntentSecurityValidator
import java.util.Locale

internal sealed interface ListenDeepLinkParseResult {
    data object NotListenLink : ListenDeepLinkParseResult
    data object UntrustedOrMalformed : ListenDeepLinkParseResult
    data class MissingOrInvalidRoomCode(val rawCode: String?) : ListenDeepLinkParseResult
    data class ValidInvite(
        val roomCode: String,
        val canonicalKey: String,
    ) : ListenDeepLinkParseResult
}

internal enum class ListenDeepLinkHandleOutcome {
    NOT_LISTEN_LINK,
    IGNORED_UNTRUSTED_OR_DUPLICATE,
    ROUTED_VALID_INVITE,
    ROUTED_INVALID_INVITE,
}

internal object ListenTogetherDeepLinkHandler {
    private const val EXTRA_CONSUMED = "com.metrolist.music.extra.LISTEN_DEEP_LINK_CONSUMED"
    private const val DEDUP_WINDOW_MS = 1_500L
    const val ROUTE_PREFIX = "listen_together_from_topbar"
    private val LISTEN_SHARE_TEXT_REGEX =
        Regex("""(?:sargam://[^\s]+|https://(?:www\.)?metrolist\.cc/listen[^\s]*)""", RegexOption.IGNORE_CASE)

    private var lastHandledKey: String? = null
    private var lastHandledAtMs: Long = 0L

    fun routeForInvite(roomCode: String): String =
        "$ROUTE_PREFIX?inviteCode=$roomCode&invalidInvite=false"

    fun routeForInvalidInvite(): String =
        "$ROUTE_PREFIX?invalidInvite=true"

    fun parseUri(uri: Uri?): ListenDeepLinkParseResult {
        val rawUri = uri?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ListenDeepLinkParseResult.NotListenLink
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US)
        val path = uri.path.orEmpty()

        val looksLikeListenIntent =
            scheme == "sargam" ||
                ((host == "metrolist.cc" || host == "www.metrolist.cc") &&
                    (path == "/listen" || path.startsWith("/listen/")))

        if (!looksLikeListenIntent) {
            return ListenDeepLinkParseResult.NotListenLink
        }

        if (!IntentSecurityValidator.isTrustedListenUrl(rawUri)) {
            return ListenDeepLinkParseResult.UntrustedOrMalformed
        }

        val queryCode = uri.getQueryParameter("code") ?: uri.getQueryParameter("room")
        val pathCode =
            when (scheme) {
                "sargam" -> uri.pathSegments.getOrNull(0)
                else -> uri.pathSegments.getOrNull(1)
            }

        // Reject ambiguous links that carry conflicting room codes in both path and query.
        if (!queryCode.isNullOrBlank() &&
            !pathCode.isNullOrBlank() &&
            !queryCode.trim().equals(pathCode.trim(), ignoreCase = true)
        ) {
            return ListenDeepLinkParseResult.MissingOrInvalidRoomCode(queryCode)
        }

        val rawCode = (queryCode ?: pathCode)?.trim()
        if (!IntentSecurityValidator.isValidListenRoomCode(rawCode)) {
            return ListenDeepLinkParseResult.MissingOrInvalidRoomCode(rawCode)
        }

        val normalizedCode = rawCode!!.uppercase(Locale.US)
        return ListenDeepLinkParseResult.ValidInvite(
            roomCode = normalizedCode,
            canonicalKey = "valid:$normalizedCode",
        )
    }

    /**
     * Parses, validates, deduplicates, and routes a Listen Together invite [Intent] to the
     * Listen Together screen for explicit user confirmation — never auto-joining a room.
     */
    fun handleIntent(
        intent: Intent?,
        navController: NavController,
        nowMs: Long = System.currentTimeMillis(),
        onBeforeNavigate: () -> Unit = {},
    ): ListenDeepLinkHandleOutcome {
        if (intent == null) return ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK
        if (intent.getBooleanExtra(EXTRA_CONSUMED, false)) {
            return ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE
        }

        val action = intent.action
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND) {
            return ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK
        }

        val candidateUri =
            intent.data ?: intent.extras?.getString(Intent.EXTRA_TEXT)?.trim()?.let { text ->
                val extractedUrl =
                    if (text.startsWith("sargam://", ignoreCase = true) ||
                        text.startsWith("https://metrolist.cc/listen", ignoreCase = true) ||
                        text.startsWith("https://www.metrolist.cc/listen", ignoreCase = true)
                    ) {
                        text
                    } else {
                        LISTEN_SHARE_TEXT_REGEX.find(text)?.value
                    }
                extractedUrl?.let { raw -> runCatching { raw.toUri() }.getOrNull() }
            } ?: return ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK

        return when (val parsed = parseUri(candidateUri)) {
            ListenDeepLinkParseResult.NotListenLink -> ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK

            ListenDeepLinkParseResult.UntrustedOrMalformed -> {
                consumeIntent(intent)
                ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE
            }

            is ListenDeepLinkParseResult.MissingOrInvalidRoomCode -> {
                consumeIntent(intent)
                val dedupKey = "invalid:${parsed.rawCode.orEmpty()}"
                if (isDuplicateDelivery(dedupKey, navController, nowMs)) {
                    return ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE
                }
                recordHandled(dedupKey, nowMs)
                onBeforeNavigate()
                navController.navigate(routeForInvalidInvite()) {
                    launchSingleTop = true
                }
                ListenDeepLinkHandleOutcome.ROUTED_INVALID_INVITE
            }

            is ListenDeepLinkParseResult.ValidInvite -> {
                consumeIntent(intent)
                if (isDuplicateDelivery(parsed.canonicalKey, navController, nowMs)) {
                    return ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE
                }
                recordHandled(parsed.canonicalKey, nowMs)
                onBeforeNavigate()
                navController.navigate(routeForInvite(parsed.roomCode)) {
                    launchSingleTop = true
                }
                ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE
            }
        }
    }

    internal fun resetForTest() {
        lastHandledKey = null
        lastHandledAtMs = 0L
    }

    private fun consumeIntent(intent: Intent) {
        intent.putExtra(EXTRA_CONSUMED, true)
        intent.data = null
        intent.removeExtra(Intent.EXTRA_TEXT)
    }

    private fun isDuplicateDelivery(
        key: String,
        navController: NavController,
        nowMs: Long,
    ): Boolean {
        val currentRoute = navController.currentDestination?.route
        val isOnListenScreen = currentRoute?.startsWith(ROUTE_PREFIX) == true
        val sameKeyWithinWindow = lastHandledKey == key && (nowMs - lastHandledAtMs) in 0L..DEDUP_WINDOW_MS
        if (sameKeyWithinWindow) return true
        if (isOnListenScreen && lastHandledKey == key) {
            val currentInviteCode = navController.currentBackStackEntry?.arguments?.getString("inviteCode")
            val currentInvalidInvite = navController.currentBackStackEntry?.arguments?.getBoolean("invalidInvite") == true
            if (key == "valid:$currentInviteCode" || (key.startsWith("invalid:") && currentInvalidInvite)) {
                return true
            }
        }
        return false
    }

    private fun recordHandled(key: String, nowMs: Long) {
        lastHandledKey = key
        lastHandledAtMs = nowMs
    }
}
