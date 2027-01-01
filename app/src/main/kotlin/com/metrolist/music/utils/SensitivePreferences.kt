/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.FirebaseAuthEmailKey
import com.metrolist.music.constants.FirebaseAuthIdTokenKey
import com.metrolist.music.constants.FirebaseAuthProviderIdsKey
import com.metrolist.music.constants.FirebaseAuthRefreshTokenKey
import com.metrolist.music.constants.FirebaseAuthTokenExpiryKey
import com.metrolist.music.constants.FirebaseAuthUidKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.ProxyPasswordKey
import com.metrolist.music.constants.ProxyUsernameKey
import com.metrolist.music.constants.VisitorDataKey
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Protects sensitive String credentials in Jetpack DataStore using
 * Android Keystore-backed AES-256-GCM authenticated encryption at rest.
 *
 * Stored format: `sargam_ks_v1:<base64(12-byte IV || ciphertext+tag)>`
 * with the preference key name bound as GCM AAD to prevent cross-key swaps.
 */
object SensitivePreferences {
    private const val TAG = "SensitivePrefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "sargam_sensitive_prefs_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

    internal const val ENCRYPTED_PREFIX = "sargam_ks_v1:"

    /**
     * Signals that a sensitive credential could not be encrypted for storage.
     * Extends [IOException] so [safeDataStoreEdit] aborts atomically and reports failure.
     */
    class SensitiveStorageException(
        message: String,
        cause: Throwable? = null,
    ) : IOException(message, cause)

    internal val ENCRYPTED_STRING_KEYS: List<Preferences.Key<String>> = listOf(
        InnerTubeCookieKey,
        VisitorDataKey,
        DataSyncIdKey,
        AccountEmailKey,
        AccountChannelHandleKey,
        OpenRouterApiKey,
        DeeplApiKey,
        ProxyUsernameKey,
        ProxyPasswordKey,
        LastFMSessionKey,
        ListenTogetherSessionTokenKey,
        ListenTogetherRoomCodeKey,
        ListenTogetherUserIdKey,
        FirebaseAuthIdTokenKey,
        FirebaseAuthRefreshTokenKey,
        FirebaseAuthTokenExpiryKey,
        FirebaseAuthUidKey,
        FirebaseAuthEmailKey,
        FirebaseAuthProviderIdsKey,
    )

    private val ENCRYPTED_KEY_NAMES: Set<String> = ENCRYPTED_STRING_KEYS.mapTo(linkedSetOf()) { it.name }

    internal interface KeyProvider {
        fun getOrCreateSecretKey(): SecretKey
        fun getExistingSecretKey(): SecretKey?
    }

    private object AndroidKeyStoreKeyProvider : KeyProvider {
        private val lock = Any()

        override fun getOrCreateSecretKey(): SecretKey = synchronized(lock) {
            getExistingSecretKey()?.let { return it }
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
                init(spec)
                generateKey()
            }
        }

        override fun getExistingSecretKey(): SecretKey? = synchronized(lock) {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val entry = ks.getKey(KEY_ALIAS, null)
            entry as? SecretKey
        }
    }

    @Volatile
    private var overrideKeyProvider: KeyProvider? = null

    @VisibleForTesting
    internal fun setTestKeyProvider(provider: KeyProvider?) {
        overrideKeyProvider = provider
    }

    @VisibleForTesting
    internal fun setTestKey(secretKey: SecretKey?) {
        overrideKeyProvider = secretKey?.let { key ->
            object : KeyProvider {
                override fun getOrCreateSecretKey(): SecretKey = key
                override fun getExistingSecretKey(): SecretKey = key
            }
        }
    }

    private fun currentKeyProvider(): KeyProvider = overrideKeyProvider ?: AndroidKeyStoreKeyProvider

    fun isEncryptedAtRestKey(key: Preferences.Key<*>): Boolean = key.name in ENCRYPTED_KEY_NAMES

    fun isEncryptedValue(value: String?): Boolean = value?.startsWith(ENCRYPTED_PREFIX) == true

    internal fun encryptValue(
        keyName: String,
        plaintext: String,
    ): String {
        if (plaintext.isEmpty()) return ""
        val secretKey = currentKeyProvider().getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        if (iv == null || iv.size != GCM_IV_BYTES) {
            throw GeneralSecurityException("Unexpected GCM IV length: ${iv?.size ?: -1}")
        }
        cipher.updateAAD(keyName.toByteArray(StandardCharsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(GCM_IV_BYTES + ciphertext.size)
        iv.copyInto(combined, destinationOffset = 0)
        ciphertext.copyInto(combined, destinationOffset = GCM_IV_BYTES)
        return ENCRYPTED_PREFIX + Base64.getEncoder().encodeToString(combined)
    }

    internal fun decryptValue(
        keyName: String,
        storedValue: String?,
    ): String? {
        if (storedValue == null) return null
        if (storedValue.isEmpty()) return ""
        if (!storedValue.startsWith(ENCRYPTED_PREFIX)) {
            // Legacy unencrypted value — return transparently without deleting so migration can encrypt it.
            return storedValue
        }
        return try {
            val encodedPayload = storedValue.substring(ENCRYPTED_PREFIX.length)
            val combined = Base64.getDecoder().decode(encodedPayload)
            if (combined.size <= GCM_IV_BYTES) {
                throw IllegalArgumentException("Encrypted payload truncated")
            }
            val secretKey = currentKeyProvider().getExistingSecretKey()
                ?: throw GeneralSecurityException("Keystore key unavailable for decryption")
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(keyName.toByteArray(StandardCharsets.UTF_8))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            Timber.tag(TAG).w("Unable to decrypt credential for key=$keyName (${e.javaClass.simpleName})")
            null
        } catch (e: IllegalArgumentException) {
            Timber.tag(TAG).w("Invalid encrypted payload for key=$keyName (${e.javaClass.simpleName})")
            null
        } catch (e: Exception) {
            Timber.tag(TAG).w("Credential decryption error for key=$keyName (${e.javaClass.simpleName})")
            null
        }
    }

    data class MigrationResult(
        val migratedKeys: Set<String> = emptySet(),
        val alreadyEncryptedKeys: Set<String> = emptySet(),
        val failedKeys: Set<String> = emptySet(),
    )

    /**
     * Safely and idempotently migrates any legacy plaintext sensitive credentials in [dataStore]
     * to Keystore-encrypted envelopes. If Keystore is unavailable for a key, the existing
     * value is preserved untouched on disk so a future launch can retry non-destructively.
     */
    suspend fun migratePlaintextCredentials(dataStore: DataStore<Preferences>): MigrationResult {
        val snapshot = try {
            dataStore.data.first()
        } catch (e: Exception) {
            Timber.tag(TAG).w("Skipping credential migration; unable to read DataStore (${e.javaClass.simpleName})")
            return MigrationResult()
        }

        val migrated = linkedSetOf<String>()
        val alreadyEncrypted = linkedSetOf<String>()
        val failed = linkedSetOf<String>()
        val pendingWrites = linkedMapOf<Preferences.Key<String>, Pair<String, String>>()

        for (key in ENCRYPTED_STRING_KEYS) {
            val raw = snapshot[key] ?: continue
            if (raw.isEmpty()) continue
            if (isEncryptedValue(raw)) {
                alreadyEncrypted.add(key.name)
                continue
            }
            try {
                val encrypted = encryptValue(key.name, raw)
                pendingWrites[key] = raw to encrypted
                migrated.add(key.name)
            } catch (e: Exception) {
                failed.add(key.name)
                Timber.tag(TAG).w("Keystore unavailable while migrating key=${key.name} (${e.javaClass.simpleName})")
            }
        }

        if (pendingWrites.isEmpty()) {
            return MigrationResult(
                migratedKeys = migrated,
                alreadyEncryptedKeys = alreadyEncrypted,
                failedKeys = failed,
            )
        }

        try {
            dataStore.edit { mutable ->
                pendingWrites.forEach { (key, expectedAndEncrypted) ->
                    val (expectedPlaintext, encryptedValue) = expectedAndEncrypted
                    val currentValue = mutable[key]
                    if (currentValue == expectedPlaintext) {
                        mutable[key] = encryptedValue
                    } else if (currentValue != null && currentValue.isNotEmpty() && !isEncryptedValue(currentValue)) {
                        // Value changed concurrently before edit acquired lock; re-encrypt latest plaintext.
                        runCatching { encryptValue(key.name, currentValue) }
                            .onSuccess { mutable[key] = it }
                            .onFailure {
                                migrated.remove(key.name)
                                failed.add(key.name)
                            }
                    } else {
                        migrated.remove(key.name)
                    }
                }
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Failed to commit credential migration (${e.javaClass.simpleName})")
            failed.addAll(migrated)
            migrated.clear()
        }

        if (migrated.isNotEmpty() || failed.isNotEmpty()) {
            Timber.tag(TAG).i(
                "Credential migration finished (migrated=${migrated.size}, alreadyEncrypted=${alreadyEncrypted.size}, deferred=${failed.size})",
            )
        }

        return MigrationResult(
            migratedKeys = migrated,
            alreadyEncryptedKeys = alreadyEncrypted,
            failedKeys = failed,
        )
    }

    /**
     * Reads [key] from [Preferences], transparently decrypting if stored as an encrypted envelope.
     */
    fun getFromPreferences(
        preferences: Preferences,
        key: Preferences.Key<String>,
    ): String? {
        val raw = preferences[key] ?: return null
        return if (isEncryptedAtRestKey(key)) {
            decryptValue(key.name, raw)
        } else {
            raw
        }
    }

    private fun isValidEncryptedEnvelope(
        keyName: String,
        value: String,
    ): Boolean {
        if (!isEncryptedValue(value)) return false
        return try {
            val encodedPayload = value.substring(ENCRYPTED_PREFIX.length)
            val combined = Base64.getDecoder().decode(encodedPayload)
            if (combined.size <= GCM_IV_BYTES + GCM_TAG_BYTES) return false
            val secretKey = currentKeyProvider().getExistingSecretKey() ?: return false
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(keyName.toByteArray(StandardCharsets.UTF_8))
            cipher.doFinal(ciphertext)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Writes [value] for [key] into [MutablePreferences], encrypting at rest when [key] is sensitive.
     * Fails closed by throwing [SensitiveStorageException] if Keystore encryption fails so callers
     * never silently persist raw plaintext credentials.
     */
    fun putIntoPreferences(
        preferences: MutablePreferences,
        key: Preferences.Key<String>,
        value: String?,
    ) {
        if (value == null) {
            preferences.remove(key)
            return
        }
        if (value.isEmpty() || !isEncryptedAtRestKey(key)) {
            preferences[key] = value
            return
        }
        val toStore =
            if (isEncryptedValue(value) && isValidEncryptedEnvelope(key.name, value)) {
                value
            } else {
                try {
                    encryptValue(key.name, value)
                } catch (e: SensitiveStorageException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Keystore encryption failed for key=${key.name} (${e.javaClass.simpleName})")
                    throw SensitiveStorageException(
                        "Unable to encrypt sensitive credential for key=${key.name}",
                        e,
                    )
                }
            }
        preferences[key] = toStore
    }

    internal fun keyForName(name: String): Preferences.Key<String>? =
        ENCRYPTED_STRING_KEYS.firstOrNull { it.name == name } ?: stringPreferencesKey(name).takeIf { isEncryptedAtRestKey(it) }
}

fun Preferences.getSensitive(key: Preferences.Key<String>): String? =
    SensitivePreferences.getFromPreferences(this, key)

fun MutablePreferences.setSensitive(
    key: Preferences.Key<String>,
    value: String?,
) {
    SensitivePreferences.putIntoPreferences(this, key, value)
}
