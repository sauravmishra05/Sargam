/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Genuine binary parser for audio container headers.
 * Extracts original source bit depth, sample rate, channels, and format name directly
 * from FLAC STREAMINFO blocks, WAV fmt chunks, AIFF/AIFC COMM chunks, and ALAC stsd atom payload headers.
 */
object AudioContainerHeaderParser {

    data class ParsedHeaderMetadata(
        val formatName: String,
        val sampleRate: Int?,
        val bitsPerSample: Int?,
        val channels: Int?,
        val isLossless: Boolean
    )

    /**
     * Safely reads header metadata from a local media URI on Dispatchers.IO.
     * Manages descriptor lifecycle with single exclusive ownership and preserves CancellationException.
     */
    suspend fun parseUriHeader(context: Context, uri: Uri): ParsedHeaderMetadata? = withContext(Dispatchers.IO) {
        try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                val metadata = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
                    val isSeekable = try {
                        stream.channel.position(0L)
                        true
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        false
                    }

                    if (isSeekable) {
                        val channelSize = try {
                            stream.channel.size()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            -1L
                        }
                        if (channelSize >= 12L) {
                            parseSeekableChannel(stream.channel, channelSize)
                        } else null
                    } else null
                }
                if (metadata != null) return@withContext metadata
            }

            // Non-seekable fallback: open a FRESH InputStream from ContentResolver
            context.contentResolver.openInputStream(uri)?.use { stream ->
                parseStreamHeader(stream)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    /**
     * Reads up to 4096 bytes using a bounded read loop from an input stream and parses the container header.
     */
    fun parseStreamHeader(stream: InputStream): ParsedHeaderMetadata? {
        return try {
            val buffer = ByteArray(4096)
            var totalRead = 0
            while (totalRead < buffer.size) {
                val read = stream.read(buffer, totalRead, buffer.size - totalRead)
                if (read <= 0) break
                totalRead += read
            }
            if (totalRead > 0) {
                parseHeader(buffer.copyOf(totalRead))
            } else null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    internal fun parseSeekableChannel(channel: FileChannel, fileSize: Long): ParsedHeaderMetadata? {
        if (fileSize < 12L) return null
        return try {
            val headerBuffer = ByteBuffer.allocate(12)
            channel.position(0L)
            var read = 0
            while (read < 12) {
                val r = channel.read(headerBuffer)
                if (r <= 0) break
                read += r
            }
            if (read < 12) return null

            val bytes = headerBuffer.array()
            // Check FLAC: "fLaC"
            if (bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()) {
                val targetLen = if (fileSize in 1L..4096L) fileSize.toInt() else 4096
                val buf = ByteArray(targetLen)
                val byteBuf = ByteBuffer.wrap(buf)
                channel.position(0L)
                var flacRead = 0
                while (flacRead < buf.size) {
                    val r = channel.read(byteBuf)
                    if (r <= 0) break
                    flacRead += r
                }
                return if (flacRead >= 12) parseFlacStreamInfo(buf.copyOf(flacRead)) else null
            }

            // Check WAV: "RIFF" / "WAVE"
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
                bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()) {
                val targetLen = if (fileSize in 1L..4096L) fileSize.toInt() else 4096
                val buf = ByteArray(targetLen)
                val byteBuf = ByteBuffer.wrap(buf)
                channel.position(0L)
                var wavRead = 0
                while (wavRead < buf.size) {
                    val r = channel.read(byteBuf)
                    if (r <= 0) break
                    wavRead += r
                }
                return if (wavRead >= 12) parseWavHeader(buf.copyOf(wavRead)) else null
            }

            // Check AIFF / AIFC: "FORM" / "AIFF" or "AIFC"
            if (isAiffContainer(bytes)) {
                val targetLen = if (fileSize in 1L..4096L) fileSize.toInt() else 4096
                val buf = ByteArray(targetLen)
                val byteBuf = ByteBuffer.wrap(buf)
                channel.position(0L)
                var aiffRead = 0
                while (aiffRead < buf.size) {
                    val r = channel.read(byteBuf)
                    if (r <= 0) break
                    aiffRead += r
                }
                return if (aiffRead >= 12) parseAiffHeader(buf.copyOf(aiffRead)) else null
            }

            // Check MP4 Container
            if (isMp4Container(bytes)) {
                return parseMp4ChannelBoxes(channel, 0L, fileSize, isTopLevel = true)
            }

            null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    private fun parseMp4ChannelBoxes(
        channel: FileChannel,
        parentOffset: Long,
        parentEnd: Long,
        isTopLevel: Boolean
    ): ParsedHeaderMetadata? {
        var currentOffset = parentOffset

        while (currentOffset in 0L until parentEnd) {
            val remainingInParent = parentEnd - currentOffset
            if (remainingInParent < 8L) break

            val headerBuffer = ByteBuffer.allocate(16)
            channel.position(currentOffset)
            var read = 0
            while (read < 8) {
                val r = channel.read(headerBuffer)
                if (r <= 0) break
                read += r
            }
            if (read < 8) break

            headerBuffer.flip()
            val raw32BitSize = headerBuffer.int.toLong() and 0xFFFFFFFFL
            val atomTypeBytes = ByteArray(4)
            headerBuffer.get(atomTypeBytes)
            val atomType = String(atomTypeBytes, Charsets.US_ASCII)

            val headerSize: Long
            val effectiveAtomSize: Long

            when (raw32BitSize) {
                0L -> {
                    if (isTopLevel) {
                        effectiveAtomSize = remainingInParent
                        headerSize = 8L
                    } else {
                        return null // ISO BMFF: Nested size 0 is INVALID
                    }
                }
                1L -> {
                    if (remainingInParent < 16L) break
                    while (read < 16) {
                        val r = channel.read(headerBuffer)
                        if (r <= 0) break
                        read += r
                    }
                    if (read < 16) break
                    val largeSize = headerBuffer.long
                    if (largeSize < 16L || largeSize > remainingInParent) break
                    headerSize = 16L
                    effectiveAtomSize = largeSize
                }
                else -> {
                    if (raw32BitSize < 8L || raw32BitSize > remainingInParent) break
                    headerSize = 8L
                    effectiveAtomSize = raw32BitSize
                }
            }

            val payloadOffset = currentOffset + headerSize
            val atomEnd = currentOffset + effectiveAtomSize

            if (atomType in listOf("moov", "trak", "mdia", "minf", "stbl")) {
                val metadata = parseMp4ChannelBoxes(
                    channel = channel,
                    parentOffset = payloadOffset,
                    parentEnd = atomEnd,
                    isTopLevel = false
                )
                if (metadata != null) return metadata
            } else if (atomType == "hdlr") {
                val hdlrBuffer = ByteBuffer.allocate(12)
                channel.position(payloadOffset)
                var hRead = 0
                while (hRead < 12) {
                    val r = channel.read(hdlrBuffer)
                    if (r <= 0) break
                    hRead += r
                }
                if (hRead >= 12) {
                    val handlerType = String(hdlrBuffer.array(), 8, 4, Charsets.US_ASCII)
                    if (handlerType != "soun") {
                        return null
                    }
                }
            } else if (atomType == "stsd") {
                val stsdPayloadSize = (atomEnd - payloadOffset).toInt()
                if (stsdPayloadSize in 16..131072) {
                    val stsdBuffer = ByteBuffer.allocate(stsdPayloadSize)
                    channel.position(payloadOffset)
                    var sRead = 0
                    while (sRead < stsdPayloadSize) {
                        val r = channel.read(stsdBuffer)
                        if (r <= 0) break
                        sRead += r
                    }
                    if (sRead >= 16) {
                        val metadata = parseStsdBox(stsdBuffer.array(), 0L, sRead.toLong())
                        if (metadata != null) return metadata
                    }
                }
            }

            currentOffset = atomEnd
        }
        return null
    }

    fun parseHeader(bytes: ByteArray): ParsedHeaderMetadata? {
        if (bytes.size < 12) return null

        // Check FLAC: "fLaC" magic at offset 0
        if (bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
            bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()) {
            return parseFlacStreamInfo(bytes)
        }

        // Check WAV: "RIFF" at 0..3 and "WAVE" at 8..11
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()) {
            return parseWavHeader(bytes)
        }

        // Check AIFF / AIFC: "FORM" at 0..3 and "AIFF" or "AIFC" at 8..11
        if (isAiffContainer(bytes)) {
            return parseAiffHeader(bytes)
        }

        // Check MP4 / M4A ALAC
        if (isMp4Container(bytes)) {
            return parseMp4ContainerBoxes(bytes, 0L, bytes.size.toLong(), isTopLevel = true)
        }

        return null
    }

    private fun isAiffContainer(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 'F'.code.toByte() && bytes[1] == 'O'.code.toByte() &&
            bytes[2] == 'R'.code.toByte() && bytes[3] == 'M'.code.toByte() &&
            bytes[8] == 'A'.code.toByte() && bytes[9] == 'I'.code.toByte() &&
            bytes[10] == 'F'.code.toByte() &&
            (bytes[11] == 'F'.code.toByte() || bytes[11] == 'C'.code.toByte())
    }

    private fun parseAiffHeader(bytes: ByteArray): ParsedHeaderMetadata? {
        if (!isAiffContainer(bytes)) return null

        val isAifc = bytes[11] == 'C'.code.toByte()
        val formDeclaredSize = ((bytes[4].toLong() and 0xFF) shl 24) or
            ((bytes[5].toLong() and 0xFF) shl 16) or
            ((bytes[6].toLong() and 0xFF) shl 8) or
            (bytes[7].toLong() and 0xFF)
        if (formDeclaredSize < 4L) return null
        val formDeclaredEnd = 8L + formDeclaredSize

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkStart = offset.toLong()
            val chunkHeaderEnd = chunkStart + 8L
            if (chunkHeaderEnd > formDeclaredEnd) break

            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = ((bytes[offset + 4].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 5].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 6].toLong() and 0xFF) shl 8) or
                (bytes[offset + 7].toLong() and 0xFF)

            if (chunkSize <= 0L || chunkSize > Int.MAX_VALUE.toLong()) break

            val paddedChunkSize = if (chunkSize % 2L != 0L) chunkSize + 1L else chunkSize
            val chunkPaddedEnd = chunkHeaderEnd + paddedChunkSize
            if (chunkPaddedEnd > formDeclaredEnd) break

            if (chunkId == "COMM") {
                val minCommSize = if (isAifc) 22 else 18
                if (chunkSize < minCommSize || offset + 8 + minCommSize > bytes.size) return null

                val dataOffset = offset + 8
                val channels = ((bytes[dataOffset].toInt() and 0xFF) shl 8) or
                    (bytes[dataOffset + 1].toInt() and 0xFF)
                val bitsPerSample = ((bytes[dataOffset + 6].toInt() and 0xFF) shl 8) or
                    (bytes[dataOffset + 7].toInt() and 0xFF)
                val sampleRate = parseIeeeExtended80SampleRate(bytes, dataOffset + 8) ?: return null

                if (isAifc) {
                    val compressionType = String(bytes, dataOffset + 18, 4, Charsets.US_ASCII)
                    val isUncompressedPcmOrFloat = compressionType == "NONE" ||
                        compressionType == "sowt" ||
                        compressionType == "twos" ||
                        compressionType == "fl32"
                    if (!isUncompressedPcmOrFloat) return null
                }

                if (bitsPerSample !in 8..32 || sampleRate <= 0 || channels !in 1..8) {
                    return null
                }

                return ParsedHeaderMetadata(
                    formatName = "AIFF",
                    sampleRate = sampleRate,
                    bitsPerSample = bitsPerSample,
                    channels = channels,
                    isLossless = true
                )
            }

            val nextOffsetLong = offset.toLong() + 8L + paddedChunkSize
            if (nextOffsetLong > bytes.size.toLong()) break
            offset = nextOffsetLong.toInt()
        }
        return null
    }

    private fun parseIeeeExtended80SampleRate(bytes: ByteArray, offset: Int): Int? {
        if (offset + 10 > bytes.size) return null
        val expSign = ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
        val sign = (expSign ushr 15) and 1
        val exponent = expSign and 0x7FFF
        if (sign != 0 || exponent == 0 || exponent == 0x7FFF) return null

        val unbiasedExponent = exponent - 16383
        if (unbiasedExponent !in 8..20) return null

        val mantissa = ((bytes[offset + 2].toLong() and 0xFF) shl 56) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 48) or
            ((bytes[offset + 4].toLong() and 0xFF) shl 40) or
            ((bytes[offset + 5].toLong() and 0xFF) shl 32) or
            ((bytes[offset + 6].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 7].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 8].toLong() and 0xFF) shl 8) or
            (bytes[offset + 9].toLong() and 0xFF)

        if (mantissa == 0L) return null
        val significand = (mantissa ushr 11).toDouble()
        val rate = Math.scalb(significand, unbiasedExponent - 52)
        if (!rate.isFinite() || rate <= 0.0 || rate > Int.MAX_VALUE.toDouble()) return null
        return kotlin.math.round(rate).toInt().takeIf { it > 0 }
    }

    private fun parseFlacStreamInfo(bytes: ByteArray): ParsedHeaderMetadata? {
        if (bytes.size < 8 + 34) return null
        val blockHeaderType = bytes[4].toInt() and 0x7F
        val blockHeaderLength = ((bytes[5].toInt() and 0xFF) shl 16) or
                ((bytes[6].toInt() and 0xFF) shl 8) or
                (bytes[7].toInt() and 0xFF)

        if (blockHeaderType != 0 || blockHeaderLength != 34) return null

        val b0 = bytes[18].toInt() and 0xFF
        val b1 = bytes[19].toInt() and 0xFF
        val b2 = bytes[20].toInt() and 0xFF
        val b3 = bytes[21].toInt() and 0xFF

        val sampleRate = (b0 shl 12) or (b1 shl 4) or (b2 ushr 4)
        val channels = ((b2 ushr 1) and 0x07) + 1
        val bitsPerSample = (((b2 and 0x01) shl 4) or (b3 ushr 4)) + 1

        if (sampleRate <= 0 || bitsPerSample !in 8..32) return null

        return ParsedHeaderMetadata(
            formatName = "FLAC",
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            channels = channels,
            isLossless = true
        )
    }

    private fun parseWavHeader(bytes: ByteArray): ParsedHeaderMetadata? {
        if (bytes.size < 12) return null

        val riffDeclaredSize = (bytes[4].toLong() and 0xFF) or
                ((bytes[5].toLong() and 0xFF) shl 8) or
                ((bytes[6].toLong() and 0xFF) shl 16) or
                ((bytes[7].toLong() and 0xFF) shl 24)

        val riffDeclaredEnd = 8L + riffDeclaredSize

        if (riffDeclaredSize < 36L) return null

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val chunkStart = offset.toLong()
            val chunkHeaderEnd = chunkStart + 8L

            if (chunkHeaderEnd > riffDeclaredEnd) break

            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = (bytes[offset + 4].toLong() and 0xFF) or
                    ((bytes[offset + 5].toLong() and 0xFF) shl 8) or
                    ((bytes[offset + 6].toLong() and 0xFF) shl 16) or
                    ((bytes[offset + 7].toLong() and 0xFF) shl 24)

            if (chunkSize <= 0L || chunkSize > Int.MAX_VALUE.toLong()) break

            val paddedChunkSize = if (chunkSize % 2L != 0L) chunkSize + 1L else chunkSize
            val chunkPaddedEnd = chunkHeaderEnd + paddedChunkSize

            if (chunkPaddedEnd > riffDeclaredEnd) break

            val chunkIntSize = chunkSize.toInt()

            if (chunkId == "fmt ") {
                if (chunkIntSize < 16 || offset + 8 + 16 > bytes.size) return null

                val audioFormat = (bytes[offset + 8].toInt() and 0xFF) or
                        ((bytes[offset + 9].toInt() and 0xFF) shl 8)
                val channels = (bytes[offset + 10].toInt() and 0xFF) or
                        ((bytes[offset + 11].toInt() and 0xFF) shl 8)
                val sampleRate = (bytes[offset + 12].toInt() and 0xFF) or
                        ((bytes[offset + 13].toInt() and 0xFF) shl 8) or
                        ((bytes[offset + 14].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 15].toInt() and 0xFF) shl 24)
                val containerBitsPerSample = (bytes[offset + 22].toInt() and 0xFF) or
                        ((bytes[offset + 23].toInt() and 0xFF) shl 8)
                var effectiveBitsPerSample = containerBitsPerSample

                var isLosslessPcm = false

                if (audioFormat == 1 || audioFormat == 3) {
                    isLosslessPcm = true
                } else if (audioFormat == 0xFFFE) {
                    if (chunkIntSize >= 40 && offset + 8 + 40 <= bytes.size) {
                        val cbSize = (bytes[offset + 24].toInt() and 0xFF) or
                                ((bytes[offset + 25].toInt() and 0xFF) shl 8)

                        val validBitsPerSample = (bytes[offset + 26].toInt() and 0xFF) or
                                ((bytes[offset + 27].toInt() and 0xFF) shl 8)

                        if (cbSize >= 22 && validBitsPerSample > 0 && validBitsPerSample <= containerBitsPerSample) {
                            effectiveBitsPerSample = validBitsPerSample

                            val subFormatFirstTwoBytes = (bytes[offset + 32].toInt() and 0xFF) or
                                    ((bytes[offset + 33].toInt() and 0xFF) shl 8)
                            val subFormatRemainingMatches =
                                bytes[offset + 34] == 0.toByte() && bytes[offset + 35] == 0.toByte() &&
                                        bytes[offset + 36] == 0x00.toByte() && bytes[offset + 37] == 0x00.toByte() &&
                                        bytes[offset + 38] == 0x10.toByte() && bytes[offset + 39] == 0x00.toByte() &&
                                        bytes[offset + 40] == 0x80.toByte() && bytes[offset + 41] == 0x00.toByte() &&
                                        bytes[offset + 42] == 0x00.toByte() && bytes[offset + 43] == 0xAA.toByte() &&
                                        bytes[offset + 44] == 0x00.toByte() && bytes[offset + 45] == 0x38.toByte() &&
                                        bytes[offset + 46] == 0x9B.toByte() && bytes[offset + 47] == 0x71.toByte()

                            if (subFormatRemainingMatches && (subFormatFirstTwoBytes == 1 || subFormatFirstTwoBytes == 3)) {
                                isLosslessPcm = true
                            }
                        }
                    }
                }

                if (!isLosslessPcm || effectiveBitsPerSample !in 8..32 || sampleRate <= 0 || channels !in 1..8) {
                    return null
                }

                return ParsedHeaderMetadata(
                    formatName = "WAV",
                    sampleRate = sampleRate,
                    bitsPerSample = effectiveBitsPerSample,
                    channels = channels,
                    isLossless = true
                )
            }

            val nextOffsetLong = offset.toLong() + 8L + paddedChunkSize
            if (nextOffsetLong > bytes.size.toLong()) break
            offset = nextOffsetLong.toInt()
        }
        return null
    }

    private fun isMp4Container(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val ftyp = String(bytes, 4, 4, Charsets.US_ASCII)
        return ftyp == "ftyp"
    }

    private fun parseMp4ContainerBoxes(
        buffer: ByteArray,
        parentOffset: Long,
        parentEnd: Long,
        isTopLevel: Boolean
    ): ParsedHeaderMetadata? {
        var currentOffset = parentOffset

        while (currentOffset in 0L until parentEnd) {
            val remainingInParent = parentEnd - currentOffset
            if (remainingInParent < 8L) break

            val iOffset = currentOffset.toInt()
            val raw32BitSize = ((buffer[iOffset].toLong() and 0xFF) shl 24) or
                    ((buffer[iOffset + 1].toLong() and 0xFF) shl 16) or
                    ((buffer[iOffset + 2].toLong() and 0xFF) shl 8) or
                    (buffer[iOffset + 3].toLong() and 0xFF)

            val atomType = String(buffer, iOffset + 4, 4, Charsets.US_ASCII)

            val headerSize: Long
            val effectiveAtomSize: Long

            when (raw32BitSize) {
                0L -> {
                    if (isTopLevel) {
                        effectiveAtomSize = remainingInParent
                        headerSize = 8L
                    } else {
                        return null // ISO BMFF: Nested size 0 is INVALID
                    }
                }
                1L -> {
                    if (remainingInParent < 16L) break
                    headerSize = 16L
                    val largeSize = ((buffer[iOffset + 8].toLong() and 0xFF) shl 56) or
                            ((buffer[iOffset + 9].toLong() and 0xFF) shl 48) or
                            ((buffer[iOffset + 10].toLong() and 0xFF) shl 40) or
                            ((buffer[iOffset + 11].toLong() and 0xFF) shl 32) or
                            ((buffer[iOffset + 12].toLong() and 0xFF) shl 24) or
                            ((buffer[iOffset + 13].toLong() and 0xFF) shl 16) or
                            ((buffer[iOffset + 14].toLong() and 0xFF) shl 8) or
                            (buffer[iOffset + 15].toLong() and 0xFF)

                    if (largeSize < 16L || largeSize > remainingInParent) break
                    effectiveAtomSize = largeSize
                }
                else -> {
                    if (raw32BitSize < 8L || raw32BitSize > remainingInParent) break
                    headerSize = 8L
                    effectiveAtomSize = raw32BitSize
                }
            }

            val payloadOffset = currentOffset + headerSize
            val atomEnd = currentOffset + effectiveAtomSize

            if (atomType in listOf("moov", "trak", "mdia", "minf", "stbl")) {
                val metadata = parseMp4ContainerBoxes(
                    buffer = buffer,
                    parentOffset = payloadOffset,
                    parentEnd = atomEnd,
                    isTopLevel = false
                )
                if (metadata != null) return metadata
            } else if (atomType == "hdlr") {
                if (atomEnd - payloadOffset >= 12L) {
                    val handlerType = String(buffer, payloadOffset.toInt() + 8, 4, Charsets.US_ASCII)
                    if (handlerType != "soun") {
                        return null
                    }
                }
            } else if (atomType == "stsd") {
                val metadata = parseStsdBox(buffer, payloadOffset, atomEnd)
                if (metadata != null) return metadata
            }

            currentOffset = atomEnd
        }
        return null
    }

    private fun parseStsdBox(buffer: ByteArray, stsdOffset: Long, stsdEnd: Long): ParsedHeaderMetadata? {
        val remainingInStsd = stsdEnd - stsdOffset
        if (remainingInStsd < 8L) return null

        val iOffset = stsdOffset.toInt()
        val entryCount = ((buffer[iOffset + 4].toLong() and 0xFF) shl 24) or
                ((buffer[iOffset + 5].toLong() and 0xFF) shl 16) or
                ((buffer[iOffset + 6].toLong() and 0xFF) shl 8) or
                (buffer[iOffset + 7].toLong() and 0xFF)

        if (entryCount < 1L) return null

        var entryOffset = stsdOffset + 8L
        var foundAlacMetadata: ParsedHeaderMetadata? = null

        repeat(entryCount.toInt()) {
            if (entryOffset > stsdEnd) return null
            val remainingInEntries = stsdEnd - entryOffset
            if (remainingInEntries < 36L) return null

            val eOffset = entryOffset.toInt()
            val sampleEntrySize = ((buffer[eOffset].toLong() and 0xFF) shl 24) or
                    ((buffer[eOffset + 1].toLong() and 0xFF) shl 16) or
                    ((buffer[eOffset + 2].toLong() and 0xFF) shl 8) or
                    (buffer[eOffset + 3].toLong() and 0xFF)

            if (sampleEntrySize < 36L || sampleEntrySize > remainingInEntries) return null

            val sampleEntryType = String(buffer, eOffset + 4, 4, Charsets.US_ASCII)
            if (sampleEntryType == "alac" || sampleEntryType == "mp4a") {
                val entryVersion = ((buffer[eOffset + 16].toInt() and 0xFF) shl 8) or
                        (buffer[eOffset + 17].toInt() and 0xFF)

                val childOffsetHeader = when (entryVersion) {
                    0 -> 36L
                    1 -> 52L
                    2 -> 72L
                    else -> return null // REJECT UNKNOWN AudioSampleEntry VERSION
                }

                val sampleEntryEnd = entryOffset + sampleEntrySize
                if (childOffsetHeader > sampleEntrySize) return null

                var childOffset = entryOffset + childOffsetHeader
                while (childOffset < sampleEntryEnd) {
                    val remainingInChild = sampleEntryEnd - childOffset
                    if (remainingInChild < 8L) break

                    val cOffset = childOffset.toInt()
                    val childBoxSize = ((buffer[cOffset].toLong() and 0xFF) shl 24) or
                            ((buffer[cOffset + 1].toLong() and 0xFF) shl 16) or
                            ((buffer[cOffset + 2].toLong() and 0xFF) shl 8) or
                            (buffer[cOffset + 3].toLong() and 0xFF)

                    val childBoxType = String(buffer, cOffset + 4, 4, Charsets.US_ASCII)

                    if (childBoxSize < 8L || childBoxSize > remainingInChild) return null

                    if (childBoxType == "alac" && childBoxSize >= 36L) {
                        val alacPayloadOffset = cOffset + 12
                        if (sampleEntryEnd - alacPayloadOffset >= 24L) {
                            val compatibleVersion = buffer[alacPayloadOffset + 4].toInt() and 0xFF
                            val bitDepth = buffer[alacPayloadOffset + 5].toInt() and 0xFF
                            val numChannels = buffer[alacPayloadOffset + 9].toInt() and 0xFF
                            val rawSampleRate = ((buffer[alacPayloadOffset + 20].toLong() and 0xFF) shl 24) or
                                    ((buffer[alacPayloadOffset + 21].toLong() and 0xFF) shl 16) or
                                    ((buffer[alacPayloadOffset + 22].toLong() and 0xFF) shl 8) or
                                    (buffer[alacPayloadOffset + 23].toLong() and 0xFF)

                            if (compatibleVersion == 0 && rawSampleRate in 1L..Int.MAX_VALUE.toLong() && bitDepth in listOf(16, 20, 24, 32) && numChannels in 1..8) {
                                foundAlacMetadata = ParsedHeaderMetadata(
                                    formatName = "ALAC",
                                    sampleRate = rawSampleRate.toInt(),
                                    bitsPerSample = bitDepth,
                                    channels = numChannels,
                                    isLossless = true
                                )
                            }
                        }
                    }
                    childOffset += childBoxSize
                }
                if (childOffset != sampleEntryEnd) return null // Malformed trailing bytes in Sample Entry
            }
            entryOffset += sampleEntrySize
        }

        if (entryOffset != stsdEnd) return null

        return foundAlacMetadata
    }
}
