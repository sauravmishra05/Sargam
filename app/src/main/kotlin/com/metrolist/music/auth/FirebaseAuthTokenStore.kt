/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.metrolist.music.constants.FirebaseAuthEmailKey
import com.metrolist.music.constants.FirebaseAuthIdTokenKey
import com.metrolist.music.constants.FirebaseAuthProviderIdsKey
import com.metrolist.music.constants.FirebaseAuthRefreshTokenKey
import com.metrolist.music.constants.FirebaseAuthTokenExpiryKey
import com.metrolist.music.constants.FirebaseAuthUidKey
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.setSensitive
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.io.File

/**
 * Encrypted Firebase authentication session snapshot persisted via [SensitivePreferences].
 * Never holds plaintext passwords.
 */
data class StoredFirebaseSession(
    val uid: String,
    val email: String? = null,
    val idToken: String,
    val refreshToken: String,
    val expiresAtEpochMs: Long,
    val providerIds: Set<String>,
) {
    fun isTokenExpired(
        nowEpochMs: Long,
        skewMs: Long = DEFAULT_EXPIRY_SKEW_MS,
    ): Boolean = expiresAtEpochMs <= 0L || nowEpochMs >= (expiresAtEpochMs - skewMs)

    fun toAuthAccount(): AuthAccount =
        AuthAccount(
            uid = uid,
            email = email,
            providerIds = providerIds,
            isAnonymous = false,
        )

    companion object {
        const val DEFAULT_EXPIRY_SKEW_MS = 60_000L
    }
}

/**
 * Manages persistence of Firebase authentication tokens inside a dedicated DataStore using
 * [SensitivePreferences] Android Keystore AES-256-GCM authenticated encryption.
 *
 * - Fails closed on encryption errors (propagates [SensitivePreferences.SensitiveStorageException]).
 * - Never writes tokens into the ordinary app preferences DataStore.
 * - Never touches YouTube Music credential keys when clearing Firebase auth state.
 */
class FirebaseAuthTokenStore(
    private val dataStore: DataStore<Preferences>,
) {
    @Volatile
    private var cached: StoredFirebaseSession? = null

    fun cachedSession(): StoredFirebaseSession? = cached

    fun cachedAccount(): AuthAccount? =
        cached?.toAuthAccount()?.takeIf { it.isValidAuthenticatedSession }

    /**
     * Atomically encrypts and persists [session]. Throws [SensitivePreferences.SensitiveStorageException]
     * if Android Keystore encryption fails so plaintext tokens are never written to disk.
     */
    suspend fun saveSession(session: StoredFirebaseSession) {
        val normalizedUid = session.uid.trim()
        val normalizedIdToken = session.idToken.trim()
        val normalizedRefreshToken = session.refreshToken.trim()
        val normalizedProviders = normalizeProviderIds(session.providerIds)
        require(normalizedUid.isNotEmpty()) { "Firebase UID must not be blank" }
        require(normalizedIdToken.isNotEmpty()) { "Firebase ID token must not be blank" }
        require(normalizedRefreshToken.isNotEmpty()) { "Firebase refresh token must not be blank" }
        require(normalizedProviders.isNotEmpty()) { "Firebase session must include a supported provider" }
        require(
            PASSWORD_AUTH_PROVIDER_ID in normalizedProviders ||
                GOOGLE_AUTH_PROVIDER_ID in normalizedProviders,
        ) { "Firebase session must include password or google.com provider" }

        val normalizedSession =
            session.copy(
                uid = normalizedUid,
                email = session.email?.trim()?.takeIf { it.isNotEmpty() },
                idToken = normalizedIdToken,
                refreshToken = normalizedRefreshToken,
                providerIds = normalizedProviders,
            )

        dataStore.edit { prefs ->
            prefs.setSensitive(FirebaseAuthUidKey, normalizedSession.uid)
            prefs.setSensitive(FirebaseAuthIdTokenKey, normalizedSession.idToken)
            prefs.setSensitive(FirebaseAuthRefreshTokenKey, normalizedSession.refreshToken)
            prefs.setSensitive(FirebaseAuthTokenExpiryKey, normalizedSession.expiresAtEpochMs.toString())
            if (normalizedSession.email != null) {
                prefs.setSensitive(FirebaseAuthEmailKey, normalizedSession.email)
            } else {
                prefs.remove(FirebaseAuthEmailKey)
            }
            prefs.setSensitive(
                FirebaseAuthProviderIdsKey,
                normalizedSession.providerIds.sorted().joinToString(","),
            )
        }
        cached = normalizedSession
    }

    /**
     * Reads and decrypts the persisted Firebase session, updating the in-memory cache.
     * Returns `null` if no session exists or if decryption fails / required fields are missing.
     */
    suspend fun loadSession(): StoredFirebaseSession? {
        val prefs =
            try {
                dataStore.data.first()
            } catch (e: Exception) {
                Timber.tag(TAG).w("Failed reading encrypted Firebase auth store (type=%s)", e.javaClass.simpleName)
                cached = null
                return null
            }

        val uid = prefs.getSensitive(FirebaseAuthUidKey)?.trim().orEmpty()
        val idToken = prefs.getSensitive(FirebaseAuthIdTokenKey)?.trim().orEmpty()
        val refreshToken = prefs.getSensitive(FirebaseAuthRefreshTokenKey)?.trim().orEmpty()
        if (uid.isEmpty() || idToken.isEmpty() || refreshToken.isEmpty()) {
            cached = null
            return null
        }

        val email = prefs.getSensitive(FirebaseAuthEmailKey)?.trim()?.takeIf { it.isNotEmpty() }
        val expiryMs = prefs.getSensitive(FirebaseAuthTokenExpiryKey)?.trim()?.toLongOrNull() ?: 0L
        val rawProviders = prefs.getSensitive(FirebaseAuthProviderIdsKey).orEmpty()
        val providerIds = normalizeProviderIds(rawProviders.split(","))

        val session =
            StoredFirebaseSession(
                uid = uid,
                email = email,
                idToken = idToken,
                refreshToken = refreshToken,
                expiresAtEpochMs = expiryMs,
                providerIds = providerIds,
            )
        if (!session.toAuthAccount().isValidAuthenticatedSession) {
            Timber.tag(TAG).w("Ignoring persisted Firebase session with invalid provider set")
            cached = null
            return null
        }
        cached = session
        return session
    }

    /**
     * Removes only the six Firebase authentication keys from the store and clears the cache.
     * Does NOT modify YouTube Music credentials or any other preferences.
     */
    suspend fun clear() {
        cached = null
        dataStore.edit { prefs ->
            prefs.remove(FirebaseAuthIdTokenKey)
            prefs.remove(FirebaseAuthRefreshTokenKey)
            prefs.remove(FirebaseAuthTokenExpiryKey)
            prefs.remove(FirebaseAuthUidKey)
            prefs.remove(FirebaseAuthEmailKey)
            prefs.remove(FirebaseAuthProviderIdsKey)
        }
    }

    companion object {
        private const val TAG = "FirebaseTokenStore"
        internal const val DATASTORE_FILE_NAME = "sargam_firebase_auth_secure.preferences_pb"

        internal fun normalizeProviderIds(raw: Iterable<String>): Set<String> =
            raw.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "firebase" }
                .toSet()

        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { File(context.applicationContext.filesDir, "datastore/$DATASTORE_FILE_NAME") },
            )
    }
}
