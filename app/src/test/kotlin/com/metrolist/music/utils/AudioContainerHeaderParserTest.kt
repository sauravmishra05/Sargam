/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

class AudioContainerHeaderParserTest {

    @Test
    fun `parseHeader correctly extracts genuine 16-bit 44100Hz WAV header`() {
        val wavHeader = ByteArray(44)
        // "RIFF"
        wavHeader[0] = 'R'.code.toByte(); wavHeader[1] = 'I'.code.toByte()
        wavHeader[2] = 'F'.code.toByte(); wavHeader[3] = 'F'.code.toByte()
        // Size 36
        wavHeader[4] = 36; wavHeader[5] = 0; wavHeader[6] = 0; wavHeader[7] = 0
        // "WAVE"
        wavHeader[8] = 'W'.code.toByte(); wavHeader[9] = 'A'.code.toByte()
        wavHeader[10] = 'V'.code.toByte(); wavHeader[11] = 'E'.code.toByte()
        // "fmt "
        wavHeader[12] = 'f'.code.toByte(); wavHeader[13] = 'm'.code.toByte()
        wavHeader[14] = 't'.code.toByte(); wavHeader[15] = ' '.code.toByte()
        // Chunk size 16
        wavHeader[16] = 16; wavHeader[17] = 0; wavHeader[18] = 0; wavHeader[19] = 0
        // AudioFormat = 1 (PCM)
        wavHeader[20] = 1; wavHeader[21] = 0
        // Channels = 2
        wavHeader[22] = 2; wavHeader[23] = 0
        // SampleRate = 44100 (0xAC44)
        wavHeader[24] = 0x44.toByte(); wavHeader[25] = 0xAC.toByte(); wavHeader[26] = 0; wavHeader[27] = 0
        // BitsPerSample = 16 (0x0010)
        wavHeader[34] = 16; wavHeader[35] = 0

        val metadata = AudioContainerHeaderParser.parseHeader(wavHeader)
        assertNotNull(metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(44100, metadata.sampleRate)
        assertEquals(16, metadata.bitsPerSample)
        assertEquals(2, metadata.channels)
        assertTrue(metadata.isLossless)

        // Verify parseStreamHeader works identically with ByteArrayInputStream
        val streamMetadata = AudioContainerHeaderParser.parseStreamHeader(ByteArrayInputStream(wavHeader))
        assertNotNull(streamMetadata)
        assertEquals(16, streamMetadata!!.bitsPerSample)
    }

    @Test
    fun `parseHeader correctly extracts genuine 24-bit 96000Hz WAV header`() {
        val wavHeader = ByteArray(44)
        // "RIFF"
        wavHeader[0] = 'R'.code.toByte(); wavHeader[1] = 'I'.code.toByte()
        wavHeader[2] = 'F'.code.toByte(); wavHeader[3] = 'F'.code.toByte()
        // Size 36
        wavHeader[4] = 36; wavHeader[5] = 0; wavHeader[6] = 0; wavHeader[7] = 0
        // "WAVE"
        wavHeader[8] = 'W'.code.toByte(); wavHeader[9] = 'A'.code.toByte()
        wavHeader[10] = 'V'.code.toByte(); wavHeader[11] = 'E'.code.toByte()
        // "fmt "
        wavHeader[12] = 'f'.code.toByte(); wavHeader[13] = 'm'.code.toByte()
        wavHeader[14] = 't'.code.toByte(); wavHeader[15] = ' '.code.toByte()
        // Chunk size 16
        wavHeader[16] = 16; wavHeader[17] = 0; wavHeader[18] = 0; wavHeader[19] = 0
        // AudioFormat = 1 (PCM)
        wavHeader[20] = 1; wavHeader[21] = 0
        // Channels = 2
        wavHeader[22] = 2; wavHeader[23] = 0
        // SampleRate = 96000 (0x00017700)
        wavHeader[24] = 0x00; wavHeader[25] = 0x77.toByte(); wavHeader[26] = 0x01; wavHeader[27] = 0
        // BitsPerSample = 24 (0x0018)
        wavHeader[34] = 24; wavHeader[35] = 0

        val metadata = AudioContainerHeaderParser.parseHeader(wavHeader)
        assertNotNull(metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(96000, metadata.sampleRate)
        assertEquals(24, metadata.bitsPerSample)
        assertEquals(2, metadata.channels)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader correctly extracts IEEE Float 32-bit 48000Hz WAV header`() {
        val floatWavHeader = ByteArray(44)
        // "RIFF"
        floatWavHeader[0] = 'R'.code.toByte(); floatWavHeader[1] = 'I'.code.toByte()
        floatWavHeader[2] = 'F'.code.toByte(); floatWavHeader[3] = 'F'.code.toByte()
        floatWavHeader[4] = 36; floatWavHeader[5] = 0; floatWavHeader[6] = 0; floatWavHeader[7] = 0
        // "WAVE"
        floatWavHeader[8] = 'W'.code.toByte(); floatWavHeader[9] = 'A'.code.toByte()
        floatWavHeader[10] = 'V'.code.toByte(); floatWavHeader[11] = 'E'.code.toByte()
        // "fmt "
        floatWavHeader[12] = 'f'.code.toByte(); floatWavHeader[13] = 'm'.code.toByte()
        floatWavHeader[14] = 't'.code.toByte(); floatWavHeader[15] = ' '.code.toByte()
        floatWavHeader[16] = 16; floatWavHeader[17] = 0; floatWavHeader[18] = 0; floatWavHeader[19] = 0
        // AudioFormat = 3 (IEEE Float)
        floatWavHeader[20] = 3; floatWavHeader[21] = 0
        floatWavHeader[22] = 2; floatWavHeader[23] = 0
        // SampleRate = 48000 (0xBB80)
        floatWavHeader[24] = 0x80.toByte(); floatWavHeader[25] = 0xBB.toByte(); floatWavHeader[26] = 0; floatWavHeader[27] = 0
        // BitsPerSample = 32
        floatWavHeader[34] = 32; floatWavHeader[35] = 0

        val metadata = AudioContainerHeaderParser.parseHeader(floatWavHeader)
        assertNotNull(metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(48000, metadata.sampleRate)
        assertEquals(32, metadata.bitsPerSample)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader correctly parses WAVE_FORMAT_EXTENSIBLE 24-bit PCM WAV header`() {
        val extWavHeader = ByteArray(68)
        // "RIFF"
        extWavHeader[0] = 'R'.code.toByte(); extWavHeader[1] = 'I'.code.toByte()
        extWavHeader[2] = 'F'.code.toByte(); extWavHeader[3] = 'F'.code.toByte()
        extWavHeader[4] = 60; extWavHeader[5] = 0; extWavHeader[6] = 0; extWavHeader[7] = 0
        // "WAVE"
        extWavHeader[8] = 'W'.code.toByte(); extWavHeader[9] = 'A'.code.toByte()
        extWavHeader[10] = 'V'.code.toByte(); extWavHeader[11] = 'E'.code.toByte()
        // "fmt "
        extWavHeader[12] = 'f'.code.toByte(); extWavHeader[13] = 'm'.code.toByte()
        extWavHeader[14] = 't'.code.toByte(); extWavHeader[15] = ' '.code.toByte()
        // Chunk size 40
        extWavHeader[16] = 40; extWavHeader[17] = 0; extWavHeader[18] = 0; extWavHeader[19] = 0
        // AudioFormat = 0xFFFE (Extensible)
        extWavHeader[20] = 0xFE.toByte(); extWavHeader[21] = 0xFF.toByte()
        extWavHeader[22] = 2; extWavHeader[23] = 0
        // SampleRate = 96000
        extWavHeader[24] = 0x00; extWavHeader[25] = 0x77.toByte(); extWavHeader[26] = 0x01; extWavHeader[27] = 0
        // Container containerBitsPerSample = 32
        extWavHeader[34] = 32; extWavHeader[35] = 0
        // cbSize = 22
        extWavHeader[36] = 22; extWavHeader[37] = 0
        // validBitsPerSample = 24
        extWavHeader[38] = 24; extWavHeader[39] = 0
        // SubFormat GUID at offset 12 + 8 + 24 = 44
        // KSDATAFORMAT_SUBTYPE_PCM (00000001-0000-0010-8000-00AA00389B71)
        extWavHeader[44] = 1; extWavHeader[45] = 0
        extWavHeader[46] = 0; extWavHeader[47] = 0; extWavHeader[48] = 0x00; extWavHeader[49] = 0x00
        extWavHeader[50] = 0x10; extWavHeader[51] = 0x00; extWavHeader[52] = 0x80.toByte(); extWavHeader[53] = 0x00
        extWavHeader[54] = 0x00; extWavHeader[55] = 0xAA.toByte(); extWavHeader[56] = 0x00; extWavHeader[57] = 0x38
        extWavHeader[58] = 0x9B.toByte(); extWavHeader[59] = 0x71.toByte()

        val metadata = AudioContainerHeaderParser.parseHeader(extWavHeader)
        assertNotNull(metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(96000, metadata.sampleRate)
        assertEquals(24, metadata.bitsPerSample)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader correctly parses WAVE_FORMAT_EXTENSIBLE IEEE Float WAV header`() {
        val extWavHeader = ByteArray(68)
        extWavHeader[0] = 'R'.code.toByte(); extWavHeader[1] = 'I'.code.toByte()
        extWavHeader[2] = 'F'.code.toByte(); extWavHeader[3] = 'F'.code.toByte()
        extWavHeader[4] = 60; extWavHeader[5] = 0; extWavHeader[6] = 0; extWavHeader[7] = 0
        extWavHeader[8] = 'W'.code.toByte(); extWavHeader[9] = 'A'.code.toByte()
        extWavHeader[10] = 'V'.code.toByte(); extWavHeader[11] = 'E'.code.toByte()
        extWavHeader[12] = 'f'.code.toByte(); extWavHeader[13] = 'm'.code.toByte()
        extWavHeader[14] = 't'.code.toByte(); extWavHeader[15] = ' '.code.toByte()
        extWavHeader[16] = 40; extWavHeader[17] = 0; extWavHeader[18] = 0; extWavHeader[19] = 0
        extWavHeader[20] = 0xFE.toByte(); extWavHeader[21] = 0xFF.toByte()
        extWavHeader[22] = 2; extWavHeader[23] = 0
        extWavHeader[24] = 0x80.toByte(); extWavHeader[25] = 0xBB.toByte(); extWavHeader[26] = 0; extWavHeader[27] = 0 // 48000
        extWavHeader[34] = 32; extWavHeader[35] = 0
        extWavHeader[36] = 22; extWavHeader[37] = 0
        extWavHeader[38] = 32; extWavHeader[39] = 0
        // KSDATAFORMAT_SUBTYPE_IEEE_FLOAT (00000003-0000-0010-8000-00AA00389B71)
        extWavHeader[44] = 3; extWavHeader[45] = 0
        extWavHeader[46] = 0; extWavHeader[47] = 0; extWavHeader[48] = 0x00; extWavHeader[49] = 0x00
        extWavHeader[50] = 0x10; extWavHeader[51] = 0x00; extWavHeader[52] = 0x80.toByte(); extWavHeader[53] = 0x00
        extWavHeader[54] = 0x00; extWavHeader[55] = 0xAA.toByte(); extWavHeader[56] = 0x00; extWavHeader[57] = 0x38
        extWavHeader[58] = 0x9B.toByte(); extWavHeader[59] = 0x71.toByte()

        val metadata = AudioContainerHeaderParser.parseHeader(extWavHeader)
        assertNotNull(metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(48000, metadata.sampleRate)
        assertEquals(32, metadata.bitsPerSample)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader rejects WAVE_FORMAT_EXTENSIBLE with cbSize smaller than 22`() {
        val extWavHeader = ByteArray(68)
        extWavHeader[0] = 'R'.code.toByte(); extWavHeader[1] = 'I'.code.toByte()
        extWavHeader[2] = 'F'.code.toByte(); extWavHeader[3] = 'F'.code.toByte()
        extWavHeader[4] = 60; extWavHeader[5] = 0; extWavHeader[6] = 0; extWavHeader[7] = 0
        extWavHeader[8] = 'W'.code.toByte(); extWavHeader[9] = 'A'.code.toByte()
        extWavHeader[10] = 'V'.code.toByte(); extWavHeader[11] = 'E'.code.toByte()
        extWavHeader[12] = 'f'.code.toByte(); extWavHeader[13] = 'm'.code.toByte()
        extWavHeader[14] = 't'.code.toByte(); extWavHeader[15] = ' '.code.toByte()
        extWavHeader[16] = 40; extWavHeader[17] = 0; extWavHeader[18] = 0; extWavHeader[19] = 0
        extWavHeader[20] = 0xFE.toByte(); extWavHeader[21] = 0xFF.toByte()
        // Invalid cbSize = 10 (< 22)
        extWavHeader[36] = 10; extWavHeader[37] = 0

        assertNull("Extensible WAV with cbSize < 22 must be rejected", AudioContainerHeaderParser.parseHeader(extWavHeader))
    }

    @Test
    fun `parseHeader rejects WAVE_FORMAT_EXTENSIBLE when validBitsPerSample exceeds container bits`() {
        val extWavHeader = ByteArray(68)
        extWavHeader[0] = 'R'.code.toByte(); extWavHeader[1] = 'I'.code.toByte()
        extWavHeader[2] = 'F'.code.toByte(); extWavHeader[3] = 'F'.code.toByte()
        extWavHeader[4] = 60; extWavHeader[5] = 0; extWavHeader[6] = 0; extWavHeader[7] = 0
        extWavHeader[8] = 'W'.code.toByte(); extWavHeader[9] = 'A'.code.toByte()
        extWavHeader[10] = 'V'.code.toByte(); extWavHeader[11] = 'E'.code.toByte()
        extWavHeader[12] = 'f'.code.toByte(); extWavHeader[13] = 'm'.code.toByte()
        extWavHeader[14] = 't'.code.toByte(); extWavHeader[15] = ' '.code.toByte()
        extWavHeader[16] = 40; extWavHeader[17] = 0; extWavHeader[18] = 0; extWavHeader[19] = 0
        extWavHeader[20] = 0xFE.toByte(); extWavHeader[21] = 0xFF.toByte()
        // Container bits = 16
        extWavHeader[34] = 16; extWavHeader[35] = 0
        extWavHeader[36] = 22; extWavHeader[37] = 0
        // Invalid validBitsPerSample = 24 (> 16 container bits)
        extWavHeader[38] = 24; extWavHeader[39] = 0

        assertNull("validBitsPerSample > containerBits must be rejected", AudioContainerHeaderParser.parseHeader(extWavHeader))
    }

    @Test
    fun `parseHeader rejects WAVE_FORMAT_EXTENSIBLE with unsupported GUID`() {
        val extWavHeader = ByteArray(68)
        extWavHeader[0] = 'R'.code.toByte(); extWavHeader[1] = 'I'.code.toByte()
        extWavHeader[2] = 'F'.code.toByte(); extWavHeader[3] = 'F'.code.toByte()
        extWavHeader[4] = 60; extWavHeader[5] = 0; extWavHeader[6] = 0; extWavHeader[7] = 0
        extWavHeader[8] = 'W'.code.toByte(); extWavHeader[9] = 'A'.code.toByte()
        extWavHeader[10] = 'V'.code.toByte(); extWavHeader[11] = 'E'.code.toByte()
        extWavHeader[12] = 'f'.code.toByte(); extWavHeader[13] = 'm'.code.toByte()
        extWavHeader[14] = 't'.code.toByte(); extWavHeader[15] = ' '.code.toByte()
        extWavHeader[16] = 40; extWavHeader[17] = 0; extWavHeader[18] = 0; extWavHeader[19] = 0
        extWavHeader[20] = 0xFE.toByte(); extWavHeader[21] = 0xFF.toByte()
        extWavHeader[36] = 22; extWavHeader[37] = 0
        extWavHeader[38] = 24; extWavHeader[39] = 0
        // Unsupported custom GUID (first two bytes = 99 instead of 1 or 3)
        extWavHeader[44] = 99; extWavHeader[45] = 0

        assertNull("Unsupported Extensible GUID must be rejected", AudioContainerHeaderParser.parseHeader(extWavHeader))
    }

    @Test
    fun `parseHeader handles multiple chunks and odd-sized chunk word alignment before fmt`() {
        val multiChunkWav = ByteArray(68)
        // "RIFF"
        multiChunkWav[0] = 'R'.code.toByte(); multiChunkWav[1] = 'I'.code.toByte()
        multiChunkWav[2] = 'F'.code.toByte(); multiChunkWav[3] = 'F'.code.toByte()
        multiChunkWav[4] = 60; multiChunkWav[5] = 0; multiChunkWav[6] = 0; multiChunkWav[7] = 0
        // "WAVE"
        multiChunkWav[8] = 'W'.code.toByte(); multiChunkWav[9] = 'A'.code.toByte()
        multiChunkWav[10] = 'V'.code.toByte(); multiChunkWav[11] = 'E'.code.toByte()

        // Odd-sized "JUNK" chunk of size 5 at offset 12 (occupies 12..24 including 1-byte pad)
        multiChunkWav[12] = 'J'.code.toByte(); multiChunkWav[13] = 'U'.code.toByte()
        multiChunkWav[14] = 'N'.code.toByte(); multiChunkWav[15] = 'K'.code.toByte()
        multiChunkWav[16] = 5; multiChunkWav[17] = 0; multiChunkWav[18] = 0; multiChunkWav[19] = 0
        // 5 bytes payload at 20..24 + 1 byte padding -> next chunk at offset 26
        // "fmt " at offset 26
        multiChunkWav[26] = 'f'.code.toByte(); multiChunkWav[27] = 'm'.code.toByte()
        multiChunkWav[28] = 't'.code.toByte(); multiChunkWav[29] = ' '.code.toByte()
        multiChunkWav[30] = 16; multiChunkWav[31] = 0; multiChunkWav[32] = 0; multiChunkWav[33] = 0
        multiChunkWav[34] = 1; multiChunkWav[35] = 0 // PCM
        multiChunkWav[36] = 2; multiChunkWav[37] = 0 // Channels = 2
        multiChunkWav[38] = 0x44.toByte(); multiChunkWav[39] = 0xAC.toByte(); multiChunkWav[40] = 0; multiChunkWav[41] = 0
        multiChunkWav[48] = 16; multiChunkWav[49] = 0 // BitsPerSample = 16

        val metadata = AudioContainerHeaderParser.parseHeader(multiChunkWav)
        assertNotNull(metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(44100, metadata.sampleRate)
        assertEquals(16, metadata.bitsPerSample)
    }

    @Test
    fun `parseHeader correctly parses valid WAV whose data payload extends beyond 4096-byte header buffer`() {
        val wavHeader4k = ByteArray(4096)
        wavHeader4k[0] = 'R'.code.toByte(); wavHeader4k[1] = 'I'.code.toByte()
        wavHeader4k[2] = 'F'.code.toByte(); wavHeader4k[3] = 'F'.code.toByte()
        // Declared RIFF size 50MB (52428836 bytes)
        val riffSize = 52428836L
        wavHeader4k[4] = (riffSize and 0xFFL).toByte()
        wavHeader4k[5] = ((riffSize ushr 8) and 0xFFL).toByte()
        wavHeader4k[6] = ((riffSize ushr 16) and 0xFFL).toByte()
        wavHeader4k[7] = ((riffSize ushr 24) and 0xFFL).toByte()

        wavHeader4k[8] = 'W'.code.toByte(); wavHeader4k[9] = 'A'.code.toByte()
        wavHeader4k[10] = 'V'.code.toByte(); wavHeader4k[11] = 'E'.code.toByte()

        // "fmt " chunk
        wavHeader4k[12] = 'f'.code.toByte(); wavHeader4k[13] = 'm'.code.toByte()
        wavHeader4k[14] = 't'.code.toByte(); wavHeader4k[15] = ' '.code.toByte()
        wavHeader4k[16] = 16; wavHeader4k[17] = 0; wavHeader4k[18] = 0; wavHeader4k[19] = 0
        wavHeader4k[20] = 1; wavHeader4k[21] = 0 // PCM
        wavHeader4k[22] = 2; wavHeader4k[23] = 0 // Channels 2
        wavHeader4k[24] = 0x44.toByte(); wavHeader4k[25] = 0xAC.toByte(); wavHeader4k[26] = 0; wavHeader4k[27] = 0 // 44100
        wavHeader4k[34] = 24; wavHeader4k[35] = 0 // 24-bit

        // "data" chunk at offset 36 with 50MB size (exceeds 4KB header buffer)
        wavHeader4k[36] = 'd'.code.toByte(); wavHeader4k[37] = 'a'.code.toByte()
        wavHeader4k[38] = 't'.code.toByte(); wavHeader4k[39] = 'a'.code.toByte()
        val dataSize = 52428750L
        wavHeader4k[40] = (dataSize and 0xFF).toByte()
        wavHeader4k[41] = ((dataSize ushr 8) and 0xFF).toByte()
        wavHeader4k[42] = ((dataSize ushr 16) and 0xFF).toByte()
        wavHeader4k[43] = ((dataSize ushr 24) and 0xFF).toByte()

        val metadata = AudioContainerHeaderParser.parseHeader(wavHeader4k)
        assertNotNull("WAV whose data chunk extends beyond 4KB header buffer must be parsed successfully", metadata)
        assertEquals("WAV", metadata!!.formatName)
        assertEquals(24, metadata.bitsPerSample)
    }

    @Test
    fun `parseHeader rejects chunk size exceeding declared RIFF boundary`() {
        val invalidBoundaryWav = ByteArray(44)
        invalidBoundaryWav[0] = 'R'.code.toByte(); invalidBoundaryWav[1] = 'I'.code.toByte()
        invalidBoundaryWav[2] = 'F'.code.toByte(); invalidBoundaryWav[3] = 'F'.code.toByte()
        // RIFF size = 36
        invalidBoundaryWav[4] = 36; invalidBoundaryWav[5] = 0; invalidBoundaryWav[6] = 0; invalidBoundaryWav[7] = 0
        invalidBoundaryWav[8] = 'W'.code.toByte(); invalidBoundaryWav[9] = 'A'.code.toByte()
        invalidBoundaryWav[10] = 'V'.code.toByte(); invalidBoundaryWav[11] = 'E'.code.toByte()

        // "fmt " chunk claiming 100 bytes (exceeds RIFF size 36)
        invalidBoundaryWav[12] = 'f'.code.toByte(); invalidBoundaryWav[13] = 'm'.code.toByte()
        invalidBoundaryWav[14] = 't'.code.toByte(); invalidBoundaryWav[15] = ' '.code.toByte()
        invalidBoundaryWav[16] = 100; invalidBoundaryWav[17] = 0; invalidBoundaryWav[18] = 0; invalidBoundaryWav[19] = 0

        assertNull("Chunk size exceeding RIFF boundary must be rejected", AudioContainerHeaderParser.parseHeader(invalidBoundaryWav))
    }

    @Test
    fun `parseHeader rejects odd-sized chunk whose padding exceeds declared RIFF boundary`() {
        val oddPaddingWav = ByteArray(70)
        oddPaddingWav[0] = 'R'.code.toByte(); oddPaddingWav[1] = 'I'.code.toByte()
        oddPaddingWav[2] = 'F'.code.toByte(); oddPaddingWav[3] = 'F'.code.toByte()
        // Valid RIFF size 61 (declared file length 8 + 61 = 69 bytes, riffDeclaredEnd = 69)
        oddPaddingWav[4] = 61; oddPaddingWav[5] = 0; oddPaddingWav[6] = 0; oddPaddingWav[7] = 0
        oddPaddingWav[8] = 'W'.code.toByte(); oddPaddingWav[9] = 'A'.code.toByte()
        oddPaddingWav[10] = 'V'.code.toByte(); oddPaddingWav[11] = 'E'.code.toByte()

        // Odd-sized "JUNK" chunk starting at offset 12 with raw chunkSize = 49 bytes
        // chunkHeaderEnd = 12 + 8 = 20.
        // Raw payload end = 20 + 49 = 69 (matches riffDeclaredEnd 69 EXACTLY).
        // Padded chunk size = 50, chunkPaddedEnd = 20 + 50 = 70 > riffDeclaredEnd (69).
        oddPaddingWav[12] = 'J'.code.toByte(); oddPaddingWav[13] = 'U'.code.toByte()
        oddPaddingWav[14] = 'N'.code.toByte(); oddPaddingWav[15] = 'K'.code.toByte()
        oddPaddingWav[16] = 49; oddPaddingWav[17] = 0; oddPaddingWav[18] = 0; oddPaddingWav[19] = 0

        assertNull("Chunk whose padding exceeds RIFF boundary must be rejected", AudioContainerHeaderParser.parseHeader(oddPaddingWav))
    }

    @Test
    fun `parseHeader rejects chunk header crossing declared RIFF boundary`() {
        val headerCrossWav = ByteArray(48)
        headerCrossWav[0] = 'R'.code.toByte(); headerCrossWav[1] = 'I'.code.toByte()
        headerCrossWav[2] = 'F'.code.toByte(); headerCrossWav[3] = 'F'.code.toByte()
        // Valid RIFF size 36 (file declared end = 44)
        headerCrossWav[4] = 36; headerCrossWav[5] = 0; headerCrossWav[6] = 0; headerCrossWav[7] = 0
        headerCrossWav[8] = 'W'.code.toByte(); headerCrossWav[9] = 'A'.code.toByte()
        headerCrossWav[10] = 'V'.code.toByte(); headerCrossWav[11] = 'E'.code.toByte()

        // "JUNK" chunk at offset 12 of size 20 (chunkHeaderEnd = 20, chunkPaddedEnd = 40 <= 44)
        headerCrossWav[12] = 'J'.code.toByte(); headerCrossWav[13] = 'U'.code.toByte()
        headerCrossWav[14] = 'N'.code.toByte(); headerCrossWav[15] = 'K'.code.toByte()
        headerCrossWav[16] = 20; headerCrossWav[17] = 0; headerCrossWav[18] = 0; headerCrossWav[19] = 0

        // Partial 4-byte chunk header at offset 40:
        // Backing buffer size = 48 bytes -> offset + 8 <= bytes.size (40 + 8 <= 48) is TRUE.
        // Loop enters offset 40, evaluates chunkStart = 40, chunkHeaderEnd = 48 > riffDeclaredEnd (44).
        headerCrossWav[40] = 'f'.code.toByte(); headerCrossWav[41] = 'm'.code.toByte()
        headerCrossWav[42] = 't'.code.toByte(); headerCrossWav[43] = ' '.code.toByte()

        assertNull("Chunk header crossing RIFF boundary must be rejected", AudioContainerHeaderParser.parseHeader(headerCrossWav))
    }

    @Test
    fun `parseHeader rejects truncated fmt chunk when available buffer is too small`() {
        val truncatedFmtWav = ByteArray(20)
        truncatedFmtWav[0] = 'R'.code.toByte(); truncatedFmtWav[1] = 'I'.code.toByte()
        truncatedFmtWav[2] = 'F'.code.toByte(); truncatedFmtWav[3] = 'F'.code.toByte()
        truncatedFmtWav[4] = 100; truncatedFmtWav[5] = 0; truncatedFmtWav[6] = 0; truncatedFmtWav[7] = 0
        truncatedFmtWav[8] = 'W'.code.toByte(); truncatedFmtWav[9] = 'A'.code.toByte()
        truncatedFmtWav[10] = 'V'.code.toByte(); truncatedFmtWav[11] = 'E'.code.toByte()

        // "fmt " chunk header claiming 16 bytes, but buffer ends at offset 20 (needs offset 12 + 8 + 16 = 36)
        truncatedFmtWav[12] = 'f'.code.toByte(); truncatedFmtWav[13] = 'm'.code.toByte()
        truncatedFmtWav[14] = 't'.code.toByte(); truncatedFmtWav[15] = ' '.code.toByte()
        truncatedFmtWav[16] = 16; truncatedFmtWav[17] = 0; truncatedFmtWav[18] = 0; truncatedFmtWav[19] = 0

        assertNull("Truncated fmt chunk must be rejected", AudioContainerHeaderParser.parseHeader(truncatedFmtWav))
    }

    @Test
    fun `parseHeader rejects chunk size near Int MAX_VALUE`() {
        val maxIntWav = ByteArray(44)
        maxIntWav[0] = 'R'.code.toByte(); maxIntWav[1] = 'I'.code.toByte()
        maxIntWav[2] = 'F'.code.toByte(); maxIntWav[3] = 'F'.code.toByte()
        maxIntWav[4] = 100; maxIntWav[5] = 0; maxIntWav[6] = 0; maxIntWav[7] = 0
        maxIntWav[8] = 'W'.code.toByte(); maxIntWav[9] = 'A'.code.toByte()
        maxIntWav[10] = 'V'.code.toByte(); maxIntWav[11] = 'E'.code.toByte()

        // "JUNK" chunk with size Int.MAX_VALUE (0x7FFFFFFF = 2147483647L)
        maxIntWav[12] = 'J'.code.toByte(); maxIntWav[13] = 'U'.code.toByte()
        maxIntWav[14] = 'N'.code.toByte(); maxIntWav[15] = 'K'.code.toByte()
        maxIntWav[16] = 0xFF.toByte(); maxIntWav[17] = 0xFF.toByte()
        maxIntWav[18] = 0xFF.toByte(); maxIntWav[19] = 0x7F.toByte()

        assertNull("Chunk size Int.MAX_VALUE must be rejected", AudioContainerHeaderParser.parseHeader(maxIntWav))
    }

    @Test
    fun `parseHeader rejects chunk size 0xFFFFFFFF`() {
        val overflowWav = ByteArray(44)
        overflowWav[0] = 'R'.code.toByte(); overflowWav[1] = 'I'.code.toByte()
        overflowWav[2] = 'F'.code.toByte(); overflowWav[3] = 'F'.code.toByte()
        overflowWav[4] = 100; overflowWav[5] = 0; overflowWav[6] = 0; overflowWav[7] = 0
        overflowWav[8] = 'W'.code.toByte(); overflowWav[9] = 'A'.code.toByte()
        overflowWav[10] = 'V'.code.toByte(); overflowWav[11] = 'E'.code.toByte()

        // "JUNK" chunk with size 0xFFFFFFFF (4294967295L)
        overflowWav[12] = 'J'.code.toByte(); overflowWav[13] = 'U'.code.toByte()
        overflowWav[14] = 'N'.code.toByte(); overflowWav[15] = 'K'.code.toByte()
        overflowWav[16] = 0xFF.toByte(); overflowWav[17] = 0xFF.toByte()
        overflowWav[18] = 0xFF.toByte(); overflowWav[19] = 0xFF.toByte()

        assertNull("Chunk size 0xFFFFFFFF must be rejected", AudioContainerHeaderParser.parseHeader(overflowWav))
    }

    @Test
    fun `parseStreamHeader rethrows CancellationException unconditionally`() {
        val cancellingStream = object : InputStream() {
            override fun read(): Int = throw CancellationException("Test cancellation in InputStream")
        }
        val thrown = try {
            AudioContainerHeaderParser.parseStreamHeader(cancellingStream)
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue("CancellationException from stream must be rethrown", thrown)
    }

    @Test
    fun `parseSeekableChannel seeking past large mdat atom parses moov at end of file`() {
        // Create temporary synthetic MP4 file on disk with 20KB mdat atom followed by moov box
        val tempFile = File.createTempFile("synthetic_alac_mdat_seek", ".m4a")
        tempFile.deleteOnExit()

        try {
            RandomAccessFile(tempFile, "rw").use { raf ->
                val buf = ByteArray(20480)
                // 1. ftyp box (16 bytes)
                buf[0] = 0; buf[1] = 0; buf[2] = 0; buf[3] = 16
                buf[4] = 'f'.code.toByte(); buf[5] = 't'.code.toByte()
                buf[6] = 'y'.code.toByte(); buf[7] = 'p'.code.toByte()
                buf[8] = 'M'.code.toByte(); buf[9] = '4'.code.toByte()
                buf[10] = 'A'.code.toByte(); buf[11] = ' '.code.toByte()

                // 2. mdat box (size 20464 bytes at offset 16..20479)
                buf[16] = 0; buf[17] = 0; buf[18] = 0x4F.toByte(); buf[19] = 0xF0.toByte()
                buf[20] = 'm'.code.toByte(); buf[21] = 'd'.code.toByte()
                buf[22] = 'a'.code.toByte(); buf[23] = 't'.code.toByte()

                raf.write(buf)

                // 3. moov box located AFTER mdat at offset 20480..20643 (size 164 bytes)
                val moovBuf = ByteArray(164)
                moovBuf[0] = 0; moovBuf[1] = 0; moovBuf[2] = 0; moovBuf[3] = 164.toByte()
                moovBuf[4] = 'm'.code.toByte(); moovBuf[5] = 'o'.code.toByte()
                moovBuf[6] = 'o'.code.toByte(); moovBuf[7] = 'v'.code.toByte()

                // trak box
                moovBuf[8] = 0; moovBuf[9] = 0; moovBuf[10] = 0; moovBuf[11] = 156.toByte()
                moovBuf[12] = 't'.code.toByte(); moovBuf[13] = 'r'.code.toByte()
                moovBuf[14] = 'a'.code.toByte(); moovBuf[15] = 'k'.code.toByte()

                // mdia box
                moovBuf[16] = 0; moovBuf[17] = 0; moovBuf[18] = 0; moovBuf[19] = 148.toByte()
                moovBuf[20] = 'm'.code.toByte(); moovBuf[21] = 'd'.code.toByte()
                moovBuf[22] = 'i'.code.toByte(); moovBuf[23] = 'a'.code.toByte()

                // hdlr box ("soun")
                moovBuf[24] = 0; moovBuf[25] = 0; moovBuf[26] = 0; moovBuf[27] = 24
                moovBuf[28] = 'h'.code.toByte(); moovBuf[29] = 'd'.code.toByte()
                moovBuf[30] = 'l'.code.toByte(); moovBuf[31] = 'r'.code.toByte()
                moovBuf[40] = 's'.code.toByte(); moovBuf[41] = 'o'.code.toByte()
                moovBuf[42] = 'u'.code.toByte(); moovBuf[43] = 'n'.code.toByte()

                // minf box
                moovBuf[48] = 0; moovBuf[49] = 0; moovBuf[50] = 0; moovBuf[51] = 116.toByte()
                moovBuf[52] = 'm'.code.toByte(); moovBuf[53] = 'i'.code.toByte()
                moovBuf[54] = 'n'.code.toByte(); moovBuf[55] = 'f'.code.toByte()

                // stbl box
                moovBuf[56] = 0; moovBuf[57] = 0; moovBuf[58] = 0; moovBuf[59] = 108.toByte()
                moovBuf[60] = 's'.code.toByte(); moovBuf[61] = 't'.code.toByte()
                moovBuf[62] = 'b'.code.toByte(); moovBuf[63] = 'l'.code.toByte()

                // stsd box
                moovBuf[64] = 0; moovBuf[65] = 0; moovBuf[66] = 0; moovBuf[67] = 100
                moovBuf[68] = 's'.code.toByte(); moovBuf[69] = 't'.code.toByte()
                moovBuf[70] = 's'.code.toByte(); moovBuf[71] = 'd'.code.toByte()
                moovBuf[76] = 0; moovBuf[77] = 0; moovBuf[78] = 0; moovBuf[79] = 1 // entryCount = 1

                // AudioSampleEntry 'alac' (size 84, offset 80..163)
                moovBuf[80] = 0; moovBuf[81] = 0; moovBuf[82] = 0; moovBuf[83] = 84
                moovBuf[84] = 'a'.code.toByte(); moovBuf[85] = 'l'.code.toByte()
                moovBuf[86] = 'a'.code.toByte(); moovBuf[87] = 'c'.code.toByte()
                // version = 0 at offset 80 + 16 = 96
                moovBuf[96] = 0; moovBuf[97] = 0

                // Child extension box 'alac' inside Audio Sample Entry (size 48, offset 80 + 36 = 116..163)
                moovBuf[116] = 0; moovBuf[117] = 0; moovBuf[118] = 0; moovBuf[119] = 48
                moovBuf[120] = 'a'.code.toByte(); moovBuf[121] = 'l'.code.toByte()
                moovBuf[122] = 'a'.code.toByte(); moovBuf[123] = 'c'.code.toByte()
                // Version/Flags = 0 (offset 124..127)

                // ALACSpecificConfig payload (24 bytes, payload offset = 116 + 12 = 128):
                // compatibleVersion = 0 at offset 128 + 4 = 132
                moovBuf[132] = 0
                // bitDepth = 16 at offset 128 + 5 = 133
                moovBuf[133] = 16
                // numChannels = 2 at offset 128 + 9 = 137
                moovBuf[137] = 2
                // sampleRate = 48000 (0x0000BB80) at offset 128 + 20..23 = 148..151
                moovBuf[148] = 0x00
                moovBuf[149] = 0x00
                moovBuf[150] = 0xBB.toByte()
                moovBuf[151] = 0x80.toByte() // 48000 Hz

                raf.write(moovBuf)

                // Execute parseSeekableChannel via FileChannel
                val metadata = AudioContainerHeaderParser.parseSeekableChannel(raf.channel, tempFile.length())
                assertNotNull("FileChannel seeking past 20KB mdat to moov must succeed", metadata)
                assertEquals("ALAC", metadata!!.formatName)
                assertEquals(48000, metadata.sampleRate)
                assertEquals(16, metadata.bitsPerSample)
                assertEquals(2, metadata.channels)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `parseSeekableChannel rejects genuine AAC m4a file and does not identify it as ALAC`() {
        val aacFile = File("src/test/resources/aac_test_fixture.m4a")
        assertTrue("Genuine AAC M4A fixture file must exist on disk", aacFile.exists())

        RandomAccessFile(aacFile, "r").use { raf ->
            val metadata = AudioContainerHeaderParser.parseSeekableChannel(raf.channel, aacFile.length())
            assertNull("Genuine AAC M4A file must NOT be identified as ALAC", metadata)
        }
    }

    @Test
    fun `parseSeekableChannel correctly extracts metadata from genuine 16-bit 44100Hz ALAC m4a file`() {
        val alacFile = File("src/test/resources/alac_test_fixture.m4a")
        assertTrue("Genuine ALAC M4A fixture file must exist on disk", alacFile.exists())

        RandomAccessFile(alacFile, "r").use { raf ->
            val metadata = AudioContainerHeaderParser.parseSeekableChannel(raf.channel, alacFile.length())
            assertNotNull("Genuine ALAC M4A file metadata must be parsed successfully", metadata)
            assertEquals("ALAC", metadata!!.formatName)
            assertEquals(44100, metadata.sampleRate)
            assertEquals(16, metadata.bitsPerSample)
            assertEquals(2, metadata.channels)
            assertTrue(metadata.isLossless)
        }
    }

    @Test
    fun `parseSeekableChannel correctly extracts metadata from genuine 16-bit 44100Hz FLAC file`() {
        val flacFile = File("src/test/resources/flac_test_fixture.flac")
        assertTrue("Genuine FLAC fixture file must exist on disk", flacFile.exists())

        RandomAccessFile(flacFile, "r").use { raf ->
            val metadata = AudioContainerHeaderParser.parseSeekableChannel(raf.channel, flacFile.length())
            assertNotNull("Genuine FLAC file metadata must be parsed successfully", metadata)
            assertEquals("FLAC", metadata!!.formatName)
            assertEquals(44100, metadata.sampleRate)
            assertEquals(16, metadata.bitsPerSample)
            assertEquals(1, metadata.channels)
            assertTrue(metadata.isLossless)
        }
    }

    @Test
    fun `parseSeekableChannel correctly extracts metadata from genuine 16-bit 44100Hz WAV file`() {
        val wavFile = File("src/test/resources/wav_test_fixture.wav")
        assertTrue("Genuine WAV fixture file must exist on disk", wavFile.exists())

        RandomAccessFile(wavFile, "r").use { raf ->
            val metadata = AudioContainerHeaderParser.parseSeekableChannel(raf.channel, wavFile.length())
            assertNotNull("Genuine WAV file metadata must be parsed successfully", metadata)
            assertEquals("WAV", metadata!!.formatName)
            assertEquals(44100, metadata.sampleRate)
            assertEquals(16, metadata.bitsPerSample)
            assertEquals(1, metadata.channels)
            assertTrue(metadata.isLossless)
        }
    }

    @Test
    fun `parseHeader correctly parses synthetic ALAC 32-bit 384000Hz MP4 atom header`() {
        val mp4Header = ByteArray(180)
        // ftyp
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        // moov
        mp4Header[19] = 164.toByte(); mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        // trak
        mp4Header[27] = 156.toByte(); mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte(); mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()
        // mdia
        mp4Header[35] = 148.toByte(); mp4Header[36] = 'm'.code.toByte(); mp4Header[37] = 'd'.code.toByte(); mp4Header[38] = 'i'.code.toByte(); mp4Header[39] = 'a'.code.toByte()
        // hdlr ("soun")
        mp4Header[43] = 24; mp4Header[44] = 'h'.code.toByte(); mp4Header[45] = 'd'.code.toByte(); mp4Header[46] = 'l'.code.toByte(); mp4Header[47] = 'r'.code.toByte()
        mp4Header[56] = 's'.code.toByte(); mp4Header[57] = 'o'.code.toByte(); mp4Header[58] = 'u'.code.toByte(); mp4Header[59] = 'n'.code.toByte()
        // minf
        mp4Header[67] = 116.toByte(); mp4Header[68] = 'm'.code.toByte(); mp4Header[69] = 'i'.code.toByte(); mp4Header[70] = 'n'.code.toByte(); mp4Header[71] = 'f'.code.toByte()
        // stbl
        mp4Header[75] = 108.toByte(); mp4Header[76] = 's'.code.toByte(); mp4Header[77] = 't'.code.toByte(); mp4Header[78] = 'b'.code.toByte(); mp4Header[79] = 'l'.code.toByte()
        // stsd
        mp4Header[83] = 100; mp4Header[84] = 's'.code.toByte(); mp4Header[85] = 't'.code.toByte(); mp4Header[86] = 's'.code.toByte(); mp4Header[87] = 'd'.code.toByte()
        mp4Header[95] = 1 // entryCount = 1
        // AudioSampleEntry 'alac'
        mp4Header[99] = 84; mp4Header[100] = 'a'.code.toByte(); mp4Header[101] = 'l'.code.toByte(); mp4Header[102] = 'a'.code.toByte(); mp4Header[103] = 'c'.code.toByte()
        // Child box 'alac'
        mp4Header[135] = 48; mp4Header[136] = 'a'.code.toByte(); mp4Header[137] = 'l'.code.toByte(); mp4Header[138] = 'a'.code.toByte(); mp4Header[139] = 'c'.code.toByte()

        // ALACSpecificConfig payload: 32-bit 384000Hz (0x0005DC00)
        mp4Header[148] = 0 // compatibleVersion
        mp4Header[149] = 32 // 32-bit
        mp4Header[153] = 2 // 2 channels
        mp4Header[164] = 0x00
        mp4Header[165] = 0x05
        mp4Header[166] = 0xDC.toByte()
        mp4Header[167] = 0x00

        val metadata = AudioContainerHeaderParser.parseHeader(mp4Header)
        assertNotNull(metadata)
        assertEquals("ALAC", metadata!!.formatName)
        assertEquals(384000, metadata.sampleRate)
        assertEquals(32, metadata.bitsPerSample)
    }

    @Test
    fun `parseHeader correctly parses valid extended-size 64-bit MP4 atom`() {
        val mp4Header = ByteArray(188)
        // 1. ftyp box (16 bytes, 0..15)
        mp4Header[0] = 0; mp4Header[1] = 0; mp4Header[2] = 0; mp4Header[3] = 16
        mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte()
        mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        mp4Header[8] = 'M'.code.toByte(); mp4Header[9] = '4'.code.toByte()
        mp4Header[10] = 'A'.code.toByte(); mp4Header[11] = ' '.code.toByte()

        // 2. moov container box using 64-bit extended size (raw32BitSize = 1, largeSize = 172, offset 16..187)
        mp4Header[16] = 0; mp4Header[17] = 0; mp4Header[18] = 0; mp4Header[19] = 1 // 64-bit largeSize indicator
        mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte()
        mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        // 8-byte largeSize = 172 at offset 24..31 (0x00000000000000AC)
        mp4Header[24] = 0; mp4Header[25] = 0; mp4Header[26] = 0; mp4Header[27] = 0
        mp4Header[28] = 0; mp4Header[29] = 0; mp4Header[30] = 0; mp4Header[31] = 172.toByte()

        // 3. trak container box (size 156, offset 32..187)
        mp4Header[32] = 0; mp4Header[33] = 0; mp4Header[34] = 0; mp4Header[35] = 156.toByte()
        mp4Header[36] = 't'.code.toByte(); mp4Header[37] = 'r'.code.toByte()
        mp4Header[38] = 'a'.code.toByte(); mp4Header[39] = 'k'.code.toByte()

        // 4. mdia container box (size 148, offset 40..187)
        mp4Header[40] = 0; mp4Header[41] = 0; mp4Header[42] = 0; mp4Header[43] = 148.toByte()
        mp4Header[44] = 'm'.code.toByte(); mp4Header[45] = 'd'.code.toByte()
        mp4Header[46] = 'i'.code.toByte(); mp4Header[47] = 'a'.code.toByte()

        // 5. hdlr handler box (size 24, offset 48..71, handler_type = "soun")
        mp4Header[48] = 0; mp4Header[49] = 0; mp4Header[50] = 0; mp4Header[51] = 24
        mp4Header[52] = 'h'.code.toByte(); mp4Header[53] = 'd'.code.toByte()
        mp4Header[54] = 'l'.code.toByte(); mp4Header[55] = 'r'.code.toByte()
        mp4Header[64] = 's'.code.toByte(); mp4Header[65] = 'o'.code.toByte()
        mp4Header[66] = 'u'.code.toByte(); mp4Header[67] = 'n'.code.toByte()

        // 6. minf container box (size 116, offset 72..187)
        mp4Header[72] = 0; mp4Header[73] = 0; mp4Header[74] = 0; mp4Header[75] = 116.toByte()
        mp4Header[76] = 'm'.code.toByte(); mp4Header[77] = 'i'.code.toByte()
        mp4Header[78] = 'n'.code.toByte(); mp4Header[79] = 'f'.code.toByte()

        // 7. stbl container box (size 108, offset 80..187)
        mp4Header[80] = 0; mp4Header[81] = 0; mp4Header[82] = 0; mp4Header[83] = 108.toByte()
        mp4Header[84] = 's'.code.toByte(); mp4Header[85] = 't'.code.toByte()
        mp4Header[86] = 'b'.code.toByte(); mp4Header[87] = 'l'.code.toByte()

        // 8. stsd box (size 100, offset 88..187)
        mp4Header[88] = 0; mp4Header[89] = 0; mp4Header[90] = 0; mp4Header[91] = 100
        mp4Header[92] = 's'.code.toByte(); mp4Header[93] = 't'.code.toByte()
        mp4Header[94] = 's'.code.toByte(); mp4Header[95] = 'd'.code.toByte()
        mp4Header[100] = 0; mp4Header[101] = 0; mp4Header[102] = 0; mp4Header[103] = 1 // entryCount = 1

        // 9. Audio Sample Entry 'alac' (size 84, offset 104..187)
        mp4Header[104] = 0; mp4Header[105] = 0; mp4Header[106] = 0; mp4Header[107] = 84
        mp4Header[108] = 'a'.code.toByte(); mp4Header[109] = 'l'.code.toByte()
        mp4Header[110] = 'a'.code.toByte(); mp4Header[111] = 'c'.code.toByte()

        // 10. Child extension box 'alac' inside Audio Sample Entry (size 48, offset 104 + 36 = 140..187)
        mp4Header[140] = 0; mp4Header[141] = 0; mp4Header[142] = 0; mp4Header[143] = 48
        mp4Header[144] = 'a'.code.toByte(); mp4Header[145] = 'l'.code.toByte()
        mp4Header[146] = 'a'.code.toByte(); mp4Header[147] = 'c'.code.toByte()

        // ALACSpecificConfig payload (24 bytes, payload offset = 140 + 12 = 152):
        mp4Header[156] = 0 // compatibleVersion
        mp4Header[157] = 24 // 24-bit
        mp4Header[161] = 2 // 2 channels
        mp4Header[172] = 0x00
        mp4Header[173] = 0x01
        mp4Header[174] = 0x77.toByte()
        mp4Header[175] = 0x00 // 96000 Hz

        val metadata = AudioContainerHeaderParser.parseHeader(mp4Header)
        assertNotNull(metadata)
        assertEquals("ALAC", metadata!!.formatName)
        assertEquals(96000, metadata.sampleRate)
        assertEquals(24, metadata.bitsPerSample)
    }

    @Test
    fun `parseHeader rejects extended-size 64-bit atom smaller than 16-byte header`() {
        val mp4Header = ByteArray(40)
        mp4Header[0] = 0; mp4Header[1] = 0; mp4Header[2] = 0; mp4Header[3] = 16
        mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte()
        mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()

        // moov atom with raw32BitSize = 1, but largeSize = 10 (< 16 bytes required for header)
        mp4Header[16] = 0; mp4Header[17] = 0; mp4Header[18] = 0; mp4Header[19] = 1
        mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte()
        mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        mp4Header[31] = 10 // largeSize = 10

        assertNull("Extended size < 16 must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects extended-size atom exceeding parent boundary`() {
        val mp4Header = ByteArray(60)
        mp4Header[0] = 0; mp4Header[1] = 0; mp4Header[2] = 0; mp4Header[3] = 16
        mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte()
        mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()

        // moov atom with raw32BitSize = 1, largeSize = 500 (exceeds parent boundary 60)
        mp4Header[16] = 0; mp4Header[17] = 0; mp4Header[18] = 0; mp4Header[19] = 1
        mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte()
        mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        mp4Header[30] = 1; mp4Header[31] = 0xF4.toByte() // largeSize = 500

        assertNull("Extended size exceeding parent boundary must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects standard MP4 atom header truncated at 1 4 and 7 bytes`() {
        val t1 = ByteArray(1) { 'f'.code.toByte() }
        assertNull("Standard MP4 header truncated at 1 byte must be rejected", AudioContainerHeaderParser.parseHeader(t1))

        val t4 = ByteArray(4)
        t4[0] = 0; t4[1] = 0; t4[2] = 0; t4[3] = 16
        assertNull("Standard MP4 header truncated at 4 bytes must be rejected", AudioContainerHeaderParser.parseHeader(t4))

        val t7 = ByteArray(7)
        t7[0] = 0; t7[1] = 0; t7[2] = 0; t7[3] = 16
        t7[4] = 'f'.code.toByte(); t7[5] = 't'.code.toByte(); t7[6] = 'y'.code.toByte()
        assertNull("Standard MP4 header truncated at 7 bytes must be rejected", AudioContainerHeaderParser.parseHeader(t7))
    }

    @Test
    fun `parseHeader rejects extended-size MP4 header truncated at 8 12 and 15 bytes`() {
        val t8 = ByteArray(8)
        t8[0] = 0; t8[1] = 0; t8[2] = 0; t8[3] = 1
        t8[4] = 'm'.code.toByte(); t8[5] = 'o'.code.toByte(); t8[6] = 'o'.code.toByte(); t8[7] = 'v'.code.toByte()
        assertNull("Extended-size header truncated at 8 bytes must be rejected", AudioContainerHeaderParser.parseHeader(t8))

        val t12 = ByteArray(12)
        t12[0] = 0; t12[1] = 0; t12[2] = 0; t12[3] = 1
        t12[4] = 'm'.code.toByte(); t12[5] = 'o'.code.toByte(); t12[6] = 'o'.code.toByte(); t12[7] = 'v'.code.toByte()
        t12[8] = 0; t12[9] = 0; t12[10] = 0; t12[11] = 0
        assertNull("Extended-size header truncated at 12 bytes must be rejected", AudioContainerHeaderParser.parseHeader(t12))

        val t15 = ByteArray(15)
        t15[0] = 0; t15[1] = 0; t15[2] = 0; t15[3] = 1
        t15[4] = 'm'.code.toByte(); t15[5] = 'o'.code.toByte(); t15[6] = 'o'.code.toByte(); t15[7] = 'v'.code.toByte()
        for (i in 8..14) t15[i] = 0
        assertNull("Extended-size header truncated at 15 bytes must be rejected", AudioContainerHeaderParser.parseHeader(t15))
    }

    @Test
    fun `parseHeader rejects nested child atom extending beyond parent container`() {
        val mp4Header = ByteArray(200)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        // moov box at offset 16 with size 40 (ends at 56)
        mp4Header[19] = 40; mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        // trak child box at offset 24 with size 100 (ends at 124 > moov end 56, but <= buffer end 200!)
        mp4Header[27] = 100; mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte(); mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()

        assertNull("Child atom extending beyond parent must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects nested child atom declaring size smaller than 8-byte header`() {
        val mp4Header = ByteArray(100)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        mp4Header[19] = 60; mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        mp4Header[27] = 5; mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte(); mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()

        assertNull("Child atom declaring size < 8 must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects nested child exceeding enclosing container in 3-level tree C3`() {
        val mp4Header = ByteArray(200)
        // 1. ftyp box (16 bytes, 0..15)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        // 2. Level 1 moov parent box at offset 16 with size 100 (ends at 116 <= 200)
        mp4Header[19] = 100; mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        // 3. Level 2 trak child box at offset 24 with size 60 (ends at 84 <= 116)
        mp4Header[27] = 60; mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte(); mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()
        // 4. Level 3 mdia child box at offset 32 claiming size 80 (ends at 112 > trak end 84, but <= moov end 116 and <= buffer end 200!)
        mp4Header[35] = 80; mp4Header[36] = 'm'.code.toByte(); mp4Header[37] = 'd'.code.toByte(); mp4Header[38] = 'i'.code.toByte(); mp4Header[39] = 'a'.code.toByte()

        assertNull("Nested child exceeding immediate enclosing container must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects malformed child box exceeding AudioSampleEntry boundary C4`() {
        val mp4Header = ByteArray(250)
        // 1. ftyp box (16 bytes, offset 0..15)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        // 2. moov container box (size 234, offset 16..249)
        mp4Header[19] = 234.toByte(); mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        // 3. trak container box (size 226, offset 24..249)
        mp4Header[27] = 226.toByte(); mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte(); mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()
        // 4. mdia container box (size 218, offset 32..249)
        mp4Header[35] = 218.toByte(); mp4Header[36] = 'm'.code.toByte(); mp4Header[37] = 'd'.code.toByte(); mp4Header[38] = 'i'.code.toByte(); mp4Header[39] = 'a'.code.toByte()
        // 5. hdlr handler box (size 24, offset 40..63, handler_type = "soun")
        mp4Header[43] = 24; mp4Header[44] = 'h'.code.toByte(); mp4Header[45] = 'd'.code.toByte(); mp4Header[46] = 'l'.code.toByte(); mp4Header[47] = 'r'.code.toByte()
        mp4Header[56] = 's'.code.toByte(); mp4Header[57] = 'o'.code.toByte(); mp4Header[58] = 'u'.code.toByte(); mp4Header[59] = 'n'.code.toByte()
        // 6. minf container box (size 186, offset 64..249)
        mp4Header[67] = 186.toByte(); mp4Header[68] = 'm'.code.toByte(); mp4Header[69] = 'i'.code.toByte(); mp4Header[70] = 'n'.code.toByte(); mp4Header[71] = 'f'.code.toByte()
        // 7. stbl container box (size 178, offset 72..249)
        mp4Header[75] = 178.toByte(); mp4Header[76] = 's'.code.toByte(); mp4Header[77] = 't'.code.toByte(); mp4Header[78] = 'b'.code.toByte(); mp4Header[79] = 'l'.code.toByte()
        // 8. stsd box (size 170, offset 80..249)
        mp4Header[83] = 170.toByte(); mp4Header[84] = 's'.code.toByte(); mp4Header[85] = 't'.code.toByte(); mp4Header[86] = 's'.code.toByte(); mp4Header[87] = 'd'.code.toByte()
        mp4Header[95] = 1 // entryCount = 1

        // 9. AudioSampleEntry 'alac' (size 84, offset 96..179)
        mp4Header[99] = 84; mp4Header[100] = 'a'.code.toByte(); mp4Header[101] = 'l'.code.toByte(); mp4Header[102] = 'a'.code.toByte(); mp4Header[103] = 'c'.code.toByte()

        // 10. Child box 'alac' declaring size 100 (offset 132..231: ends at offset 232 > AudioSampleEntry end 180, BUT <= stsd end 250 and <= buffer end 250!)
        mp4Header[135] = 100; mp4Header[136] = 'a'.code.toByte(); mp4Header[137] = 'l'.code.toByte(); mp4Header[138] = 'a'.code.toByte(); mp4Header[139] = 'c'.code.toByte()

        assertNull("Malformed child box exceeding AudioSampleEntry boundary must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects top-level MP4 atom with 0xFFFFFFFF unsigned size`() {
        val mp4Header = ByteArray(100)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        mp4Header[16] = 0xFF.toByte(); mp4Header[17] = 0xFF.toByte(); mp4Header[18] = 0xFF.toByte(); mp4Header[19] = 0xFF.toByte()
        mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()

        assertNull("MP4 atom size 0xFFFFFFFF must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects 64-bit atom with largeSize exceeding parent or signed negative`() {
        val mp4Header = ByteArray(60)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        mp4Header[19] = 1; mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        for (i in 24..31) mp4Header[i] = 0xFF.toByte()

        assertNull("Negative largeSize must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader rejects non-ALAC mp4a entry without child alac box`() {
        val mp4Header = ByteArray(180)
        mp4Header[3] = 16; mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte(); mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        mp4Header[19] = 164.toByte(); mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte(); mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()
        mp4Header[27] = 156.toByte(); mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte(); mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()
        mp4Header[35] = 148.toByte(); mp4Header[36] = 'm'.code.toByte(); mp4Header[37] = 'd'.code.toByte(); mp4Header[38] = 'i'.code.toByte(); mp4Header[39] = 'a'.code.toByte()
        mp4Header[43] = 24; mp4Header[44] = 'h'.code.toByte(); mp4Header[45] = 'd'.code.toByte(); mp4Header[46] = 'l'.code.toByte(); mp4Header[47] = 'r'.code.toByte()
        mp4Header[56] = 's'.code.toByte(); mp4Header[57] = 'o'.code.toByte(); mp4Header[58] = 'u'.code.toByte(); mp4Header[59] = 'n'.code.toByte()
        mp4Header[67] = 116.toByte(); mp4Header[68] = 'm'.code.toByte(); mp4Header[69] = 'i'.code.toByte(); mp4Header[70] = 'n'.code.toByte(); mp4Header[71] = 'f'.code.toByte()
        mp4Header[75] = 108.toByte(); mp4Header[76] = 's'.code.toByte(); mp4Header[77] = 't'.code.toByte(); mp4Header[78] = 'b'.code.toByte(); mp4Header[79] = 'l'.code.toByte()
        mp4Header[83] = 100; mp4Header[84] = 's'.code.toByte(); mp4Header[85] = 't'.code.toByte(); mp4Header[86] = 's'.code.toByte(); mp4Header[87] = 'd'.code.toByte()
        mp4Header[95] = 1 // entryCount = 1

        // mp4a sample entry with child esds (AAC) instead of alac
        mp4Header[99] = 84; mp4Header[100] = 'm'.code.toByte(); mp4Header[101] = 'p'.code.toByte(); mp4Header[102] = '4'.code.toByte(); mp4Header[103] = 'a'.code.toByte()
        mp4Header[135] = 48; mp4Header[136] = 'e'.code.toByte(); mp4Header[137] = 's'.code.toByte(); mp4Header[138] = 'd'.code.toByte(); mp4Header[139] = 's'.code.toByte()

        assertNull("Non-ALAC mp4a entry must be rejected", AudioContainerHeaderParser.parseHeader(mp4Header))
    }

    @Test
    fun `parseHeader correctly parses genuine 16-bit 44100Hz FLAC STREAMINFO header`() {
        val flacHeader = ByteArray(42)
        // "fLaC" magic
        flacHeader[0] = 'f'.code.toByte(); flacHeader[1] = 'L'.code.toByte()
        flacHeader[2] = 'a'.code.toByte(); flacHeader[3] = 'C'.code.toByte()
        // STREAMINFO block header: blockType = 0, length = 34
        flacHeader[4] = 0; flacHeader[5] = 0; flacHeader[6] = 0; flacHeader[7] = 34

        // STREAMINFO payload at offset 8 (34 bytes):
        // Offset 10 in payload = offset 18 in file bytes:
        // SampleRate = 44100 (0x0AC44), channels = 2 (bits = 1), bitsPerSample = 16 (bits = 15 = 0x0F)
        flacHeader[18] = 0x0A.toByte()
        flacHeader[19] = 0xC4.toByte()
        flacHeader[20] = 0x42.toByte() // top 4 bits = 0x4, bits 3..1 = 1 (channels=2), bit 0 = 0
        flacHeader[21] = 0xF0.toByte() // top 4 bits = 15 (bitsPerSample=16)

        val metadata = AudioContainerHeaderParser.parseHeader(flacHeader)
        assertNotNull(metadata)
        assertEquals("FLAC", metadata!!.formatName)
        assertEquals(44100, metadata.sampleRate)
        assertEquals(16, metadata.bitsPerSample)
        assertEquals(2, metadata.channels)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader correctly parses genuine 24-bit 96000Hz FLAC STREAMINFO header`() {
        val flacHeader = ByteArray(42)
        // "fLaC" magic
        flacHeader[0] = 'f'.code.toByte(); flacHeader[1] = 'L'.code.toByte()
        flacHeader[2] = 'a'.code.toByte(); flacHeader[3] = 'C'.code.toByte()
        // STREAMINFO block header
        flacHeader[4] = 0; flacHeader[5] = 0; flacHeader[6] = 0; flacHeader[7] = 34

        // SampleRate = 96000 (0x17700), channels = 2 (bits = 1), bitsPerSample = 24 (bits = 23 = 0x17)
        flacHeader[18] = 0x17.toByte()
        flacHeader[19] = 0x70.toByte()
        flacHeader[20] = 0x03.toByte() // top 4 bits = 0, bits 3..1 = 1 (channels=2), bit 0 = 1
        flacHeader[21] = 0x70.toByte() // top 4 bits = 7 -> (1 shl 4) or 7 = 23 (bitsPerSample=24)

        val metadata = AudioContainerHeaderParser.parseHeader(flacHeader)
        assertNotNull(metadata)
        assertEquals("FLAC", metadata!!.formatName)
        assertEquals(96000, metadata.sampleRate)
        assertEquals(24, metadata.bitsPerSample)
        assertEquals(2, metadata.channels)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader correctly parses genuine 24-bit 192000Hz ALAC MP4 atom header`() {
        val mp4Header = ByteArray(180)
        // 1. ftyp box (16 bytes, 0..15)
        mp4Header[0] = 0; mp4Header[1] = 0; mp4Header[2] = 0; mp4Header[3] = 16
        mp4Header[4] = 'f'.code.toByte(); mp4Header[5] = 't'.code.toByte()
        mp4Header[6] = 'y'.code.toByte(); mp4Header[7] = 'p'.code.toByte()
        mp4Header[8] = 'M'.code.toByte(); mp4Header[9] = '4'.code.toByte()
        mp4Header[10] = 'A'.code.toByte(); mp4Header[11] = ' '.code.toByte()

        // 2. moov container box (size 164, offset 16..179)
        mp4Header[16] = 0; mp4Header[17] = 0; mp4Header[18] = 0; mp4Header[19] = 164.toByte()
        mp4Header[20] = 'm'.code.toByte(); mp4Header[21] = 'o'.code.toByte()
        mp4Header[22] = 'o'.code.toByte(); mp4Header[23] = 'v'.code.toByte()

        // 3. trak container box (size 156, offset 24..179)
        mp4Header[24] = 0; mp4Header[25] = 0; mp4Header[26] = 0; mp4Header[27] = 156.toByte()
        mp4Header[28] = 't'.code.toByte(); mp4Header[29] = 'r'.code.toByte()
        mp4Header[30] = 'a'.code.toByte(); mp4Header[31] = 'k'.code.toByte()

        // 4. mdia container box (size 148, offset 32..179)
        mp4Header[32] = 0; mp4Header[33] = 0; mp4Header[34] = 0; mp4Header[35] = 148.toByte()
        mp4Header[36] = 'm'.code.toByte(); mp4Header[37] = 'd'.code.toByte()
        mp4Header[38] = 'i'.code.toByte(); mp4Header[39] = 'a'.code.toByte()

        // 5. hdlr handler box (size 24, offset 40..63, handler_type = "soun")
        mp4Header[40] = 0; mp4Header[41] = 0; mp4Header[42] = 0; mp4Header[43] = 24
        mp4Header[44] = 'h'.code.toByte(); mp4Header[45] = 'd'.code.toByte()
        mp4Header[46] = 'l'.code.toByte(); mp4Header[47] = 'r'.code.toByte()
        // handler_type at offset 40 + 8 + 8 = 56
        mp4Header[56] = 's'.code.toByte(); mp4Header[57] = 'o'.code.toByte()
        mp4Header[58] = 'u'.code.toByte(); mp4Header[59] = 'n'.code.toByte()

        // 6. minf container box (size 116, offset 64..179)
        mp4Header[64] = 0; mp4Header[65] = 0; mp4Header[66] = 0; mp4Header[67] = 116.toByte()
        mp4Header[68] = 'm'.code.toByte(); mp4Header[69] = 'i'.code.toByte()
        mp4Header[70] = 'n'.code.toByte(); mp4Header[71] = 'f'.code.toByte()

        // 7. stbl container box (size 108, offset 72..179)
        mp4Header[72] = 0; mp4Header[73] = 0; mp4Header[74] = 0; mp4Header[75] = 108.toByte()
        mp4Header[76] = 's'.code.toByte(); mp4Header[77] = 't'.code.toByte()
        mp4Header[78] = 'b'.code.toByte(); mp4Header[79] = 'l'.code.toByte()

        // 8. stsd box (size 100, offset 80..179)
        mp4Header[80] = 0; mp4Header[81] = 0; mp4Header[82] = 0; mp4Header[83] = 100
        mp4Header[84] = 's'.code.toByte(); mp4Header[85] = 't'.code.toByte()
        mp4Header[86] = 's'.code.toByte(); mp4Header[87] = 'd'.code.toByte()
        // entryCount = 1 at offset 80 + 12 = 92
        mp4Header[92] = 0; mp4Header[93] = 0; mp4Header[94] = 0; mp4Header[95] = 1

        // 9. Audio Sample Entry 'alac' (size 84, offset 96..179)
        mp4Header[96] = 0; mp4Header[97] = 0; mp4Header[98] = 0; mp4Header[99] = 84
        mp4Header[100] = 'a'.code.toByte(); mp4Header[101] = 'l'.code.toByte()
        mp4Header[102] = 'a'.code.toByte(); mp4Header[103] = 'c'.code.toByte()
        // version = 0 at offset 96 + 16 = 112
        mp4Header[112] = 0; mp4Header[113] = 0

        // 10. Child extension box 'alac' inside Audio Sample Entry (size 48, offset 96 + 36 = 132..179)
        mp4Header[132] = 0; mp4Header[133] = 0; mp4Header[134] = 0; mp4Header[135] = 48
        mp4Header[136] = 'a'.code.toByte(); mp4Header[137] = 'l'.code.toByte()
        mp4Header[138] = 'a'.code.toByte(); mp4Header[139] = 'c'.code.toByte()
        // Version/Flags = 0 (offset 140..143)

        // 11. ALACSpecificConfig payload (24 bytes, offset 144..167):
        // compatibleVersion = 0 at offset 144 + 4 = 148
        mp4Header[148] = 0
        // bitDepth = 24 at offset 144 + 5 = 149
        mp4Header[149] = 24
        // numChannels = 2 at offset 144 + 9 = 153
        mp4Header[153] = 2
        // sampleRate = 192000 (0x0002EE00) at offset 144 + 20..23 = 164..167
        mp4Header[164] = 0x00
        mp4Header[165] = 0x02
        mp4Header[166] = 0xEE.toByte()
        mp4Header[167] = 0x00

        val metadata = AudioContainerHeaderParser.parseHeader(mp4Header)
        assertNotNull(metadata)
        assertEquals("ALAC", metadata!!.formatName)
        assertEquals(192000, metadata.sampleRate)
        assertEquals(24, metadata.bitsPerSample)
        assertEquals(2, metadata.channels)
        assertTrue(metadata.isLossless)
    }

    @Test
    fun `parseHeader rejects compressed non-PCM WAV headers`() {
        val adpcmHeader = ByteArray(44)
        // "RIFF"
        adpcmHeader[0] = 'R'.code.toByte(); adpcmHeader[1] = 'I'.code.toByte()
        adpcmHeader[2] = 'F'.code.toByte(); adpcmHeader[3] = 'F'.code.toByte()
        adpcmHeader[4] = 36; adpcmHeader[5] = 0; adpcmHeader[6] = 0; adpcmHeader[7] = 0
        // "WAVE"
        adpcmHeader[8] = 'W'.code.toByte(); adpcmHeader[9] = 'A'.code.toByte()
        adpcmHeader[10] = 'V'.code.toByte(); adpcmHeader[11] = 'E'.code.toByte()
        // "fmt "
        adpcmHeader[12] = 'f'.code.toByte(); adpcmHeader[13] = 'm'.code.toByte()
        adpcmHeader[14] = 't'.code.toByte(); adpcmHeader[15] = ' '.code.toByte()
        adpcmHeader[16] = 16; adpcmHeader[17] = 0; adpcmHeader[18] = 0; adpcmHeader[19] = 0
        // AudioFormat = 2 (MS ADPCM compressed, not PCM)
        adpcmHeader[20] = 2; adpcmHeader[21] = 0

        val metadata = AudioContainerHeaderParser.parseHeader(adpcmHeader)
        assertNull("ADPCM compressed WAV headers must be rejected", metadata)
    }

    @Test
    fun `parseHeader returns null for truncated or malformed buffers`() {
        val truncated = ByteArray(4) { 0 }
        assertNull(AudioContainerHeaderParser.parseHeader(truncated))

        val empty = ByteArray(0)
        assertNull(AudioContainerHeaderParser.parseHeader(empty))
    }

    @Test
    fun `parseHeader rejects invalid FLAC STREAMINFO block type or length`() {
        val flacHeaderInvalid = ByteArray(42)
        // "fLaC" magic
        flacHeaderInvalid[0] = 'f'.code.toByte(); flacHeaderInvalid[1] = 'L'.code.toByte()
        flacHeaderInvalid[2] = 'a'.code.toByte(); flacHeaderInvalid[3] = 'C'.code.toByte()
        // Invalid blockType = 1 (VORBIS_COMMENT, not STREAMINFO block 0)
        flacHeaderInvalid[4] = 1; flacHeaderInvalid[5] = 0; flacHeaderInvalid[6] = 0; flacHeaderInvalid[7] = 34

        assertNull("Non-STREAMINFO block 0 must be rejected", AudioContainerHeaderParser.parseHeader(flacHeaderInvalid))
    }

    @Test
    fun `parseHeader rejects WAV header with declared RIFF size smaller than 36 bytes`() {
        val invalidRiffWav = ByteArray(44)
        // "RIFF"
        invalidRiffWav[0] = 'R'.code.toByte(); invalidRiffWav[1] = 'I'.code.toByte()
        invalidRiffWav[2] = 'F'.code.toByte(); invalidRiffWav[3] = 'F'.code.toByte()
        // Invalid declared size 10 (less than minimum 36 bytes)
        invalidRiffWav[4] = 10; invalidRiffWav[5] = 0; invalidRiffWav[6] = 0; invalidRiffWav[7] = 0
        // "WAVE"
        invalidRiffWav[8] = 'W'.code.toByte(); invalidRiffWav[9] = 'A'.code.toByte()
        invalidRiffWav[10] = 'V'.code.toByte(); invalidRiffWav[11] = 'E'.code.toByte()

        assertNull("WAV with RIFF size < 36 must be rejected", AudioContainerHeaderParser.parseHeader(invalidRiffWav))
    }

    @Test
    fun `parseHeader parses 16-bit 44100Hz AIFF and 24-bit 96000Hz AIFC uncompressed headers`() {
        val aiffHeader = buildAiffHeader(
            isAifc = false,
            channels = 2,
            bitsPerSample = 16,
            sampleRate = 44100.0,
            compressionType = null,
        )
        val parsedAiff = AudioContainerHeaderParser.parseHeader(aiffHeader)
        assertNotNull(parsedAiff)
        assertEquals("AIFF", parsedAiff!!.formatName)
        assertEquals(44100, parsedAiff.sampleRate)
        assertEquals(16, parsedAiff.bitsPerSample)
        assertEquals(2, parsedAiff.channels)
        assertTrue(parsedAiff.isLossless)

        listOf("NONE", "sowt", "twos", "fl32").forEach { comp ->
            val aifcHeader = buildAiffHeader(
                isAifc = true,
                channels = 2,
                bitsPerSample = if (comp == "fl32") 32 else 24,
                sampleRate = 96000.0,
                compressionType = comp,
            )
            val parsedAifc = AudioContainerHeaderParser.parseHeader(aifcHeader)
            assertNotNull("Expected valid AIFC header for compression=$comp", parsedAifc)
            assertEquals("AIFF", parsedAifc!!.formatName)
            assertEquals(96000, parsedAifc.sampleRate)
            assertEquals(if (comp == "fl32") 32 else 24, parsedAifc.bitsPerSample)
        }
    }

    @Test
    fun `parseHeader rejects AIFC fl64 and compressed ima4 headers`() {
        val fl64Header = buildAiffHeader(
            isAifc = true,
            channels = 2,
            bitsPerSample = 64,
            sampleRate = 96000.0,
            compressionType = "fl64",
        )
        assertNull("64-bit float AIFC must be rejected", AudioContainerHeaderParser.parseHeader(fl64Header))

        val ima4Header = buildAiffHeader(
            isAifc = true,
            channels = 2,
            bitsPerSample = 16,
            sampleRate = 44100.0,
            compressionType = "ima4",
        )
        assertNull("Compressed IMA4 AIFC must be rejected", AudioContainerHeaderParser.parseHeader(ima4Header))
    }

    private fun buildAiffHeader(
        isAifc: Boolean,
        channels: Int,
        bitsPerSample: Int,
        sampleRate: Double,
        compressionType: String?,
    ): ByteArray {
        val commSize = if (isAifc) 22 else 18
        val totalSize = 12 + 8 + commSize
        val buffer = java.nio.ByteBuffer.allocate(totalSize).order(java.nio.ByteOrder.BIG_ENDIAN)

        // "FORM" + size + ("AIFF" or "AIFC")
        buffer.put("FORM".toByteArray(Charsets.US_ASCII))
        buffer.putInt(totalSize - 8)
        buffer.put((if (isAifc) "AIFC" else "AIFF").toByteArray(Charsets.US_ASCII))

        // "COMM" chunk
        buffer.put("COMM".toByteArray(Charsets.US_ASCII))
        buffer.putInt(commSize)
        buffer.putShort(channels.toShort())
        buffer.putInt(0) // sampleFrames
        buffer.putShort(bitsPerSample.toShort())

        // Encode positive sampleRate as 80-bit IEEE 754 extended float (unsigned 64-bit mantissa with explicit integer bit 63)
        val expUnbiased = kotlin.math.floor(kotlin.math.ln(sampleRate) / kotlin.math.ln(2.0)).toInt()
        val expBiased = expUnbiased + 16383
        val normalized = sampleRate / Math.scalb(1.0, expUnbiased) // [1.0, 2.0)
        val fracBits = Math.scalb(normalized - 1.0, 63).toLong()
        val mantissa = (1L shl 63) or fracBits
        buffer.putShort(expBiased.toShort())
        buffer.putLong(mantissa)

        if (isAifc && compressionType != null) {
            buffer.put(compressionType.toByteArray(Charsets.US_ASCII))
        }
        return buffer.array()
    }
}
