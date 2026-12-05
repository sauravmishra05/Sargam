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

/**
 * Returns a concise, user-friendly error message based on the exception.
 * Raw internal exception stack traces or hostnames are never shown directly to users.
 */
fun Throwable?.toUserFriendlyMessage(context: Context): String {
    if (this == null) return context.getString(R.string.something_went_wrong)

    return when {
        this is UnknownHostException ||
        this is ConnectException ||
        this is NoRouteToHostException ||
        this is SocketException ||
        (this is IOException && this.message?.contains("Unable to resolve host", ignoreCase = true) == true) -> {
            context.getString(R.string.no_internet_connection) + "\n" + context.getString(R.string.check_connection_retry)
        }

        this is SocketTimeoutException || this is TimeoutCancellationException -> {
            context.getString(R.string.connection_timed_out)
        }

        this is ResponseException -> {
            context.getString(R.string.service_unavailable)
        }

        this is kotlinx.serialization.SerializationException ||
        this is org.json.JSONException -> {
            context.getString(R.string.unable_to_process_response)
        }

        else -> {
            context.getString(R.string.something_went_wrong)
        }
    }
}
