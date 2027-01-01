/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal enum class BackupContainerFormat {
    ENCRYPTED,
    LEGACY_ZIP,
    UNKNOWN,
}

internal sealed class BackupCryptoException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class PasswordRequired : BackupCryptoException("A password is required for this backup")

    class AuthenticationFailed(cause: Throwable? = null) :
        BackupCryptoException("Wrong password or tampered backup archive", cause)

    class InvalidFormat(message: String, cause: Throwable? = null) :
        BackupCryptoException(message, cause)
}

/**
 * Provides authenticated password-based encryption (`PBKDF2WithHmacSHA256` + `AES/GCM/NoPadding`)
 * for portable `.backup` archives, plus format detection for legacy unencrypted ZIP backups.
 *
 * Container binary layout:
 * - Magic (12 bytes): ASCII `SARGAM_BK_V1`
 * - Format version (1 byte): `1`
 * - KDF id (1 byte): `1` (`PBKDF2WithHmacSHA256`)
 * - Iterations (4 bytes, big-endian unsigned int)
 * - Salt length (1 byte): `16`
 * - Salt (`16` random bytes)
 * - IV length (1 byte): `12`
 * - IV (`12` random bytes)
 * - AES-256-GCM ciphertext + 16-byte authentication tag (entire header bound as GCM AAD)
 */
internal object BackupArchiveCrypto {
    private val MAGIC = "SARGAM_BK_V1".toByteArray(Charsets.US_ASCII)
    private const val VERSION: Byte = 1
    private const val KDF_PBKDF2_HMAC_SHA256: Byte = 1
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

    const val DEFAULT_PBKDF2_ITERATIONS = 210_000
    const val MIN_PBKDF2_ITERATIONS = 100_000
    const val MAX_PBKDF2_ITERATIONS = 2_000_000
    const val MIN_PASSWORD_LENGTH = 6

    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val CHUNK_BYTES = 64 * 1024
    private const val ENCRYPTED_HEADER_BYTES = 48
    private const val MIN_ENCRYPTED_FILE_BYTES = ENCRYPTED_HEADER_BYTES + (GCM_TAG_BITS / 8)

    // Centralized bounded-extraction limits shared across preview, restore, and decryption.
    const val MAX_BACKUP_ZIP_ENTRIES = 4
    const val MAX_SETTINGS_ENTRY_BYTES = 10L * 1024L * 1024L // 10 MiB
    const val MAX_DATABASE_ENTRY_BYTES = 512L * 1024L * 1024L // 512 MiB
    const val MAX_WAL_OR_SHM_ENTRY_BYTES = 64L * 1024L * 1024L // 64 MiB
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 528L * 1024L * 1024L // 528 MiB
    const val MAX_DECRYPTED_ARCHIVE_BYTES = 544L * 1024L * 1024L // 544 MiB

    private val ZIP_LOCAL_HEADER = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val ZIP_EMPTY_HEADER = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

    private val secureRandom = SecureRandom()

    fun detectFormat(context: Context, uri: Uri): BackupContainerFormat {
        val header = ByteArray(MIN_ENCRYPTED_FILE_BYTES)
        val bytesRead = context.contentResolver.openInputStream(uri)?.use { stream ->
            readUpTo(stream, header)
        } ?: return BackupContainerFormat.UNKNOWN

        return detectFormatFromHeader(header, bytesRead)
    }

    fun detectFormat(file: File): BackupContainerFormat {
        if (!file.exists() || !file.isFile) return BackupContainerFormat.UNKNOWN
        val header = ByteArray(MIN_ENCRYPTED_FILE_BYTES)
        val bytesRead = FileInputStream(file).use { stream ->
            readUpTo(stream, header)
        }
        return detectFormatFromHeader(header, bytesRead)
    }

    private fun detectFormatFromHeader(header: ByteArray, bytesRead: Int): BackupContainerFormat {
        if (bytesRead >= MAGIC.size && header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            if (bytesRead < MIN_ENCRYPTED_FILE_BYTES) {
                return BackupContainerFormat.UNKNOWN
            }
            val version = header[MAGIC.size]
            val kdfId = header[MAGIC.size + 1]
            val iterations = ByteBuffer.wrap(header, MAGIC.size + 2, 4).int
            val saltLen = header[MAGIC.size + 6].toInt() and 0xFF
            val ivLen = header[MAGIC.size + 7 + SALT_BYTES].toInt() and 0xFF
            val validHeader = version == VERSION &&
                kdfId == KDF_PBKDF2_HMAC_SHA256 &&
                iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS &&
                saltLen == SALT_BYTES &&
                ivLen == IV_BYTES
            return if (validHeader) BackupContainerFormat.ENCRYPTED else BackupContainerFormat.UNKNOWN
        }
        if (bytesRead >= 4) {
            val prefix4 = header.copyOfRange(0, 4)
            if (prefix4.contentEquals(ZIP_LOCAL_HEADER) || prefix4.contentEquals(ZIP_EMPTY_HEADER)) {
                return BackupContainerFormat.LEGACY_ZIP
            }
        }
        return BackupContainerFormat.UNKNOWN
    }

    fun encryptFileToStream(
        sourceZip: File,
        outputStream: OutputStream,
        password: CharArray,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    ) {
        if (password.isEmpty() || password.all { it.isWhitespace() }) {
            throw BackupCryptoException.PasswordRequired()
        }
        require(iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            "Invalid iteration count"
        }

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val header = buildHeader(iterations = iterations, salt = salt, iv = iv)

        val keyBytes = deriveKey(password = password, salt = salt, iterations = iterations)
        try {
            val secretKey = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)

            outputStream.write(header)

            val buffer = ByteArray(CHUNK_BYTES)
            FileInputStream(sourceZip).buffered().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    val outBytes = cipher.update(buffer, 0, read)
                    if (outBytes != null && outBytes.isNotEmpty()) {
                        outputStream.write(outBytes)
                    }
                }
            }
            val finalBytes = cipher.doFinal()
            if (finalBytes != null && finalBytes.isNotEmpty()) {
                outputStream.write(finalBytes)
            }
            outputStream.flush()
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decryptStreamToFile(
        inputStream: InputStream,
        destinationZip: File,
        password: CharArray,
        maxDecryptedBytes: Long = MAX_DECRYPTED_ARCHIVE_BYTES,
    ) {
        if (password.isEmpty()) {
            throw BackupCryptoException.PasswordRequired()
        }
        require(maxDecryptedBytes > 0L) {
            "Maximum decrypted backup size must be positive"
        }

        val magicBuf = readExactOrThrow(inputStream, MAGIC.size, "Truncated backup header")
        if (!magicBuf.contentEquals(MAGIC)) {
            throw BackupCryptoException.InvalidFormat("Invalid encrypted backup header")
        }

        val metaBuf = readExactOrThrow(inputStream, 7, "Truncated backup metadata")
        val version = metaBuf[0]
        if (version != VERSION) {
            throw BackupCryptoException.InvalidFormat("Unsupported backup format version: $version")
        }
        val kdfId = metaBuf[1]
        if (kdfId != KDF_PBKDF2_HMAC_SHA256) {
            throw BackupCryptoException.InvalidFormat("Unsupported KDF algorithm: $kdfId")
        }
        val iterations = ByteBuffer.wrap(metaBuf, 2, 4).int
        if (iterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            throw BackupCryptoException.InvalidFormat("Unsupported KDF iteration count")
        }
        val saltLen = metaBuf[6].toInt() and 0xFF
        if (saltLen != SALT_BYTES) {
            throw BackupCryptoException.InvalidFormat("Invalid salt length: $saltLen")
        }
        val salt = readExactOrThrow(inputStream, saltLen, "Truncated salt in backup header")
        val ivLenByte = readExactOrThrow(inputStream, 1, "Truncated IV length")[0].toInt() and 0xFF
        if (ivLenByte != IV_BYTES) {
            throw BackupCryptoException.InvalidFormat("Invalid IV length: $ivLenByte")
        }
        val iv = readExactOrThrow(inputStream, ivLenByte, "Truncated IV in backup header")

        val header = buildHeader(iterations = iterations, salt = salt, iv = iv)
        val keyBytes = deriveKey(password = password, salt = salt, iterations = iterations)

        var decryptionSucceeded = false
        try {
            val secretKey = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)

            destinationZip.parentFile?.mkdirs()
            if (destinationZip.exists()) {
                destinationZip.delete()
            }

            val buffer = ByteArray(CHUNK_BYTES)
            FileOutputStream(destinationZip).buffered().use { out ->
                var totalRead = 0L
                var totalPlaintextBytes = 0L
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read == -1) break
                    totalRead += read
                    val plainChunk = cipher.update(buffer, 0, read)
                    if (plainChunk != null && plainChunk.isNotEmpty()) {
                        totalPlaintextBytes += plainChunk.size
                        if (totalPlaintextBytes > maxDecryptedBytes) {
                            throw BackupCryptoException.InvalidFormat(
                                "Decrypted backup archive exceeds maximum allowed size ($maxDecryptedBytes bytes)",
                            )
                        }
                        out.write(plainChunk)
                    }
                }
                if (totalRead < GCM_TAG_BITS / 8) {
                    throw BackupCryptoException.InvalidFormat("Encrypted payload is too short")
                }
                val finalChunk = cipher.doFinal()
                if (finalChunk != null && finalChunk.isNotEmpty()) {
                    totalPlaintextBytes += finalChunk.size
                    if (totalPlaintextBytes > maxDecryptedBytes) {
                        throw BackupCryptoException.InvalidFormat(
                            "Decrypted backup archive exceeds maximum allowed size ($maxDecryptedBytes bytes)",
                        )
                    }
                    out.write(finalChunk)
                }
                out.flush()
            }
            decryptionSucceeded = true
        } catch (e: AEADBadTagException) {
            throw BackupCryptoException.AuthenticationFailed(e)
        } catch (e: GeneralSecurityException) {
            throw BackupCryptoException.AuthenticationFailed(e)
        } catch (e: BackupCryptoException) {
            throw e
        } catch (e: IOException) {
            throw BackupCryptoException.InvalidFormat("Failed to read encrypted backup stream", e)
        } finally {
            keyBytes.fill(0)
            if (!decryptionSucceeded) {
                destinationZip.delete()
            }
        }
    }

    private fun buildHeader(
        iterations: Int,
        salt: ByteArray,
        iv: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream(MAGIC.size + 8 + salt.size + iv.size)
        out.write(MAGIC)
        out.write(VERSION.toInt())
        out.write(KDF_PBKDF2_HMAC_SHA256.toInt())
        out.write(ByteBuffer.allocate(4).putInt(iterations).array())
        out.write(salt.size)
        out.write(salt)
        out.write(iv.size)
        out.write(iv)
        return out.toByteArray()
    }

    private fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
        val keySpec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        return try {
            factory.generateSecret(keySpec).encoded
        } finally {
            keySpec.clearPassword()
        }
    }

    private fun readUpTo(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = stream.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    private fun readExactOrThrow(stream: InputStream, length: Int, errorMessage: String): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = stream.read(buf, offset, length - offset)
            if (read == -1) {
                throw BackupCryptoException.InvalidFormat(errorMessage, EOFException())
            }
            offset += read
        }
        return buf
    }
}
