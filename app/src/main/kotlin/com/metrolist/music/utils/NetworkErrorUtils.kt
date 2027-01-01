/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import com.metrolist.music.R
import io.ktor.client.plugins.ResponseException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.TimeoutCancellationException

private fun safeGetString(context: Context, resId: Int, fallback: String): String =
    try {
        context.getString(resId)
    } catch (_: android.content.res.Resources.NotFoundException) {
        fallback
    }

/**
 * Returns a concise, user-friendly error message based on the exception.
 * Raw internal exception stack traces or hostnames are never shown directly to users.
 */
fun Throwable?.toUserFriendlyMessage(context: Context): String {
    if (this == null) return safeGetString(context, R.string.something_went_wrong, "Something went wrong")

    return when {
        this is UnknownHostException ||
        this is ConnectException ||
        this is NoRouteToHostException ||
        this is SocketException ||
        (this is IOException && this.message?.contains("Unable to resolve host", ignoreCase = true) == true) -> {
            val title = safeGetString(context, R.string.no_internet_connection, "No internet connection")
            val retry = safeGetString(context, R.string.check_connection_retry, "Please check your connection and try again.")
            "$title\n$retry"
        }

        this is SocketTimeoutException || this is TimeoutCancellationException -> {
            safeGetString(context, R.string.connection_timed_out, "Connection timed out")
        }

        this is ResponseException -> {
            safeGetString(context, R.string.service_unavailable, "Service temporarily unavailable")
        }

        this is kotlinx.serialization.SerializationException ||
        this is org.json.JSONException -> {
            safeGetString(context, R.string.unable_to_process_response, "Unable to process response")
        }

        else -> {
            safeGetString(context, R.string.something_went_wrong, "Something went wrong")
        }
    }
}

fun Throwable?.toUserFriendlyMessage(): String {
    if (this == null) return "Something went wrong"

    return when {
        this is UnknownHostException ||
        this is ConnectException ||
        this is NoRouteToHostException ||
        this is SocketException ||
        (this is IOException && this.message?.contains("Unable to resolve host", ignoreCase = true) == true) -> {
            "No internet connection. Please check your connection and try again."
        }

        this is SocketTimeoutException || this is TimeoutCancellationException -> {
            "Connection timed out"
        }

        this is ResponseException -> {
            "Service temporarily unavailable"
        }

        this is kotlinx.serialization.SerializationException ||
        this is org.json.JSONException -> {
            "Unable to process response"
        }

        else -> {
            "Something went wrong"
        }
    }
}
