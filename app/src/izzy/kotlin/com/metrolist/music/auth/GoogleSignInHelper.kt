/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object GoogleSignInHelper {
    const val isAvailable: Boolean = false

    fun resolveWebClientId(context: Context): String? = null

    fun isPlayServicesAvailable(context: Context): Boolean = false

    fun requestSignInPendingIntent(
        activity: Activity,
        onPendingIntentReady: (PendingIntent) -> Unit,
        onError: (String) -> Unit,
    ) {
        onError(GoogleAuthRepository.UNAVAILABLE_MESSAGE)
    }

    fun handleActivityResult(
        activity: Activity,
        resultCode: Int,
        data: Intent?,
    ): GoogleSignInClientOutcome =
        GoogleSignInClientOutcome.Error(GoogleAuthRepository.UNAVAILABLE_MESSAGE)

    fun mapException(exception: Exception): GoogleSignInClientOutcome =
        GoogleSignInClientOutcome.Error(GoogleAuthRepository.UNAVAILABLE_MESSAGE)

    fun mapStatusCode(statusCode: Int): GoogleSignInClientOutcome =
        GoogleSignInClientOutcome.Error(GoogleAuthRepository.UNAVAILABLE_MESSAGE)

    fun signOutGoogleClient(context: Context) = Unit
}
