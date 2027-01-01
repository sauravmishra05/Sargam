/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.GetSignInIntentRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import timber.log.Timber

// Uses Google Identity Services from the already-declared play-services-auth dependency
// to avoid adding a new compile-time dependency on googleid.
@Suppress("DEPRECATION")
object GoogleSignInHelper {
    private const val TAG = "GoogleSignIn"
    private const val WEB_CLIENT_ID_RES_NAME = "default_web_client_id"

    const val isAvailable: Boolean = true

    @SuppressLint("DiscouragedApi")
    fun resolveWebClientId(context: Context): String? {
        val resId = context.resources.getIdentifier(WEB_CLIENT_ID_RES_NAME, "string", context.packageName)
        if (resId == 0) return null
        val value = runCatching { context.getString(resId).trim() }.getOrNull() ?: return null
        if (value.isBlank() ||
            value.contains("REPLACE", ignoreCase = true) ||
            value.contains("placeholder", ignoreCase = true) ||
            value.contains("your-", ignoreCase = true)
        ) {
            return null
        }
        return value
    }

    fun isPlayServicesAvailable(context: Context): Boolean {
        val status = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        }.getOrDefault(ConnectionResult.SERVICE_MISSING)
        return status == ConnectionResult.SUCCESS
    }

    fun requestSignInPendingIntent(
        activity: Activity,
        onPendingIntentReady: (PendingIntent) -> Unit,
        onError: (String) -> Unit,
    ) {
        val webClientId = resolveWebClientId(activity)
        if (webClientId == null) {
            onError("Google Sign-In is not configured for this build (missing web client ID).")
            return
        }
        if (!isPlayServicesAvailable(activity)) {
            onError("Google Play Services is required for Google Sign-In on this device.")
            return
        }

        val request = GetSignInIntentRequest.builder()
            .setServerClientId(webClientId)
            .build()

        Identity.getSignInClient(activity)
            .getSignInIntent(request)
            .addOnSuccessListener { pendingIntent ->
                onPendingIntentReady(pendingIntent)
            }
            .addOnFailureListener { exception ->
                Timber.tag(TAG).e(exception, "Failed to obtain Google Sign-In intent")
                val outcome = mapException(exception)
                onError((outcome as? GoogleSignInClientOutcome.Error)?.message ?: "Unable to start Google Sign-In.")
            }
    }

    fun handleActivityResult(
        activity: Activity,
        resultCode: Int,
        data: Intent?,
    ): GoogleSignInClientOutcome {
        val extras = data?.extras
        if (data == null || extras == null || extras.isEmpty) {
            return if (resultCode == Activity.RESULT_CANCELED) {
                GoogleSignInClientOutcome.Cancelled
            } else {
                GoogleSignInClientOutcome.Error("Google Sign-In did not return credential data.")
            }
        }

        return try {
            val credential = Identity.getSignInClient(activity).getSignInCredentialFromIntent(data)
            val idToken = credential.googleIdToken?.trim()
            if (idToken.isNullOrBlank()) {
                GoogleSignInClientOutcome.Error("Google Sign-In did not provide a valid ID token.")
            } else {
                GoogleSignInClientOutcome.Token(idToken)
            }
        } catch (e: ApiException) {
            Timber.tag(TAG).w("Google Sign-In ApiException statusCode=%d", e.statusCode)
            mapStatusCode(e.statusCode)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Unexpected error parsing Google Sign-In result")
            GoogleSignInClientOutcome.Error("Google Sign-In failed. Please try again.")
        }
    }

    fun mapException(exception: Exception): GoogleSignInClientOutcome {
        return if (exception is ApiException) {
            mapStatusCode(exception.statusCode)
        } else {
            GoogleSignInClientOutcome.Error(
                exception.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Google Sign-In failed. Please try again.",
            )
        }
    }

    fun mapStatusCode(statusCode: Int): GoogleSignInClientOutcome {
        return when (statusCode) {
            CommonStatusCodes.CANCELED,
            GoogleSignInStatusCodes.SIGN_IN_CANCELLED,
            -> GoogleSignInClientOutcome.Cancelled

            CommonStatusCodes.NETWORK_ERROR ->
                GoogleSignInClientOutcome.Error("Network error during Google Sign-In. Please check your connection and try again.")

            CommonStatusCodes.TIMEOUT ->
                GoogleSignInClientOutcome.Error("Google Sign-In timed out. Please try again.")

            CommonStatusCodes.DEVELOPER_ERROR ->
                GoogleSignInClientOutcome.Error("Google Sign-In configuration mismatch for this app build. Check OAuth/SHA-1 setup in Firebase.")

            CommonStatusCodes.SIGN_IN_REQUIRED,
            CommonStatusCodes.INVALID_ACCOUNT,
            -> GoogleSignInClientOutcome.Error("Please select a valid Google account to continue.")

            GoogleSignInStatusCodes.SIGN_IN_CURRENTLY_IN_PROGRESS ->
                GoogleSignInClientOutcome.Error("Google Sign-In is already in progress.")

            GoogleSignInStatusCodes.SIGN_IN_FAILED ->
                GoogleSignInClientOutcome.Error("Google Sign-In failed. Please try again.")

            else ->
                GoogleSignInClientOutcome.Error("Google Sign-In failed (code $statusCode). Please try again.")
        }
    }

    fun signOutGoogleClient(context: Context) {
        runCatching {
            Identity.getSignInClient(context).signOut()
        }.onFailure { e ->
            Timber.tag(TAG).d(e, "Ignoring Google SignInClient signOut failure")
        }
    }
}
