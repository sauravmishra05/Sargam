/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.ReplayGainMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Pure ReplayGain metadata parser, peak-protection calculator, and normalization-priority resolver.
 *
 * Keeps a strict single-stage gain policy so ReplayGain and YouTube Volume Normalization never
 * double-normalize the same audio stream.
 */
@UnstableApi
object ReplayGainHelper {

    internal const val MIN_REPLAYGAIN_MB = -2400 // -24.0 dB
    internal const val MAX_REPLAYGAIN_MB = 1200 // +12.0 dB (when peak-protected)
    internal const val MAX_REPLAYGAIN_NO_PEAK_MB = 600 // +6.0 dB conservative cap if peak tag missing
    private const val MAX_PARSEABLE_GAIN_ABS_DB = 60.0
    private const val MAX_VALID_PEAK = 10.0

    private val GAIN_REGEX = Regex("""^\s*([+-]?\d+(?:[.,]\d+)?)\s*(?:db)?\s*$""", RegexOption.IGNORE_CASE)
    private val PEAK_REGEX = Regex("""^\s*([+]?\d+(?:[.,]\d+)?)\s*$""")

    data class ReplayGainMetadata(
        val trackGainDb: Double? = null,
        val trackPeak: Double? = null,
        val albumGainDb: Double? = null,
        val albumPeak: Double? = null,
    ) {
        fun isEmpty(): Boolean =
            trackGainDb == null &&
                trackPeak == null &&
                albumGainDb == null &&
                albumPeak == null
    }

    enum class NormalizationSource {
        NONE,
        REPLAYGAIN_TRACK,
        REPLAYGAIN_ALBUM,
        VOLUME_NORMALIZATION,
    }

    data class NormalizationDecision(
        val enabled: Boolean,
        val gainMb: Int,
        val source: NormalizationSource,
        val peakProtected: Boolean = false,
    )

    private class MutableAccumulator {
        var trackGainDb: Double? = null
        var trackPeak: Double? = null
        var albumGainDb: Double? = null
        var albumPeak: Double? = null
        var r128TrackGainDb: Double? = null
        var r128AlbumGainDb: Double? = null
        var rva2TrackGainDb: Double? = null
        var rva2AlbumGainDb: Double? = null

        fun applyTag(rawKey: String?, rawValue: String?) {
            val key = rawKey?.trim()?.trimEnd('\u0000')?.uppercase(Locale.US) ?: return
            val value = rawValue?.trim()?.trimEnd('\u0000') ?: return
            if (key.isEmpty() || value.isEmpty()) return

            when (key) {
                "REPLAYGAIN_TRACK_GAIN" -> {
                    parseGainDb(value)?.let { trackGainDb = it }
                }
                "REPLAYGAIN_TRACK_PEAK" -> {
                    parsePeak(value)?.let { trackPeak = it }
                }
                "REPLAYGAIN_ALBUM_GAIN" -> {
                    parseGainDb(value)?.let { albumGainDb = it }
                }
                "REPLAYGAIN_ALBUM_PEAK" -> {
                    parsePeak(value)?.let { albumPeak = it }
                }
                "R128_TRACK_GAIN" -> {
                    parseR128GainDb(value)?.let { r128TrackGainDb = it }
                }
                "R128_ALBUM_GAIN" -> {
                    parseR128GainDb(value)?.let { r128AlbumGainDb = it }
                }
            }
        }

        fun build(): ReplayGainMetadata? {
            val resolvedTrackGain = trackGainDb ?: r128TrackGainDb ?: rva2TrackGainDb
            val resolvedAlbumGain = albumGainDb ?: r128AlbumGainDb ?: rva2AlbumGainDb
            val result = ReplayGainMetadata(
                trackGainDb = resolvedTrackGain,
                trackPeak = trackPeak,
                albumGainDb = resolvedAlbumGain,
                albumPeak = albumPeak,
            )
            return if (result.isEmpty()) null else result
        }
    }

    /**
     * Parses a ReplayGain gain tag value such as `"-6.50 dB"`, `"+2.3 dB"`, or `"-4.1"`.
     * Returns `null` on missing, malformed, non-finite, or absurd out-of-range values.
     */
    fun parseGainDb(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val match = GAIN_REGEX.matchEntire(raw) ?: return null
        val numericText = match.groupValues[1].replace(',', '.')
        val parsed = numericText.toDoubleOrNull() ?: return null
        if (!parsed.isFinite() || parsed < -MAX_PARSEABLE_GAIN_ABS_DB || parsed > MAX_PARSEABLE_GAIN_ABS_DB) {
            return null
        }
        return parsed
    }

    /**
     * Parses a ReplayGain peak amplitude value (e.g. `"0.988525"` or `"1.0421"`).
     * Peak must be strictly positive, finite, and within sane digital bounds.
     */
    fun parsePeak(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val match = PEAK_REGEX.matchEntire(raw) ?: return null
        val numericText = match.groupValues[1].replace(',', '.')
        val parsed = numericText.toDoubleOrNull() ?: return null
        if (!parsed.isFinite() || parsed <= 0.0 || parsed > MAX_VALID_PEAK) {
            return null
        }
        return parsed
    }

    /**
     * Parses an Opus R128 Q7.8 integer gain tag (relative to -23 LUFS) and converts it
     * to the ReplayGain -18 LUFS reference (+5.0 dB offset).
     */
    fun parseR128GainDb(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val q78 = raw.trim().toIntOrNull() ?: return null
        val db = (q78 / 256.0) + 5.0
        if (!db.isFinite() || db < -MAX_PARSEABLE_GAIN_ABS_DB || db > MAX_PARSEABLE_GAIN_ABS_DB) {
            return null
        }
        return db
    }

    /**
     * Parses a key-value map of metadata tags (e.g. Vorbis Comments or ID3 TXXX pairs).
     */
    fun parseFromTagMap(tags: Map<String, String>): ReplayGainMetadata? {
        if (tags.isEmpty()) return null
        val acc = MutableAccumulator()
        tags.forEach { (key, value) -> acc.applyTag(key, value) }
        return acc.build()
    }

    /**
     * Extracts ReplayGain metadata from Media3 [Tracks] across audio track groups.
     */
    fun extractFromTracks(tracks: Tracks): ReplayGainMetadata? {
        val acc = MutableAccumulator()
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val metadata = group.getTrackFormat(i).metadata ?: continue
                collectFromMetadata(metadata, acc)
            }
        }
        return acc.build()
    }

    /**
     * Extracts ReplayGain metadata from a single Media3 [Metadata] container.
     */
    fun extractFromMetadata(metadata: Metadata?): ReplayGainMetadata? {
        if (metadata == null || metadata.length() == 0) return null
        val acc = MutableAccumulator()
        collectFromMetadata(metadata, acc)
        return acc.build()
    }

    private fun collectFromMetadata(metadata: Metadata, acc: MutableAccumulator) {
        for (i in 0 until metadata.length()) {
            when (val entry = metadata[i]) {
                is VorbisComment -> {
                    acc.applyTag(entry.key, entry.value)
                }
                is TextInformationFrame -> {
                    if (entry.id.equals("TXXX", ignoreCase = true) ||
                        entry.id.equals("TXX", ignoreCase = true)
                    ) {
                        acc.applyTag(entry.description, entry.values.firstOrNull())
                    }
                }
                is InternalFrame -> {
                    if (entry.description.startsWith("replaygain_", ignoreCase = true) ||
                        entry.description.startsWith("r128_", ignoreCase = true)
                    ) {
                        acc.applyTag(entry.description, entry.text)
                    }
                }
                is MdtaMetadataEntry -> {
                    if (entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING) {
                        val strVal = entry.value.toString(Charsets.UTF_8)
                        acc.applyTag(entry.key, strVal)
                    } else if (entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_FLOAT32 &&
                        entry.value.size == 4
                    ) {
                        val floatVal = ByteBuffer.wrap(entry.value).order(ByteOrder.BIG_ENDIAN).float
                        if (floatVal.isFinite()) {
                            acc.applyTag(entry.key, floatVal.toString())
                        }
                    }
                }
                is BinaryFrame -> {
                    if (entry.id.equals("RVA2", ignoreCase = true)) {
                        parseRva2Frame(entry.data)?.let { (isAlbum, gainDb) ->
                            if (isAlbum) {
                                if (acc.rva2AlbumGainDb == null) acc.rva2AlbumGainDb = gainDb
                            } else {
                                if (acc.rva2TrackGainDb == null) acc.rva2TrackGainDb = gainDb
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Parses ID3v2.4 `RVA2` relative volume adjustment frame (master channel `0x01`).
     * Returns `(isAlbum, gainDb)` or `null` if malformed/missing master channel.
     */
    internal fun parseRva2Frame(data: ByteArray): Pair<Boolean, Double>? {
        if (data.size < 5) return null
        var nulIndex = -1
        for (idx in data.indices) {
            if (data[idx] == 0.toByte()) {
                nulIndex = idx
                break
            }
        }
        if (nulIndex < 0) return null
        val identification = String(data, 0, nulIndex, Charsets.ISO_8859_1).trim().lowercase(Locale.US)
        val isAlbum = identification == "album"

        var offset = nulIndex + 1
        while (offset + 4 <= data.size) {
            val channelType = data[offset].toInt() and 0xFF
            val rawAdj = ((data[offset + 1].toInt()) shl 8) or (data[offset + 2].toInt() and 0xFF)
            val peakBits = data[offset + 3].toInt() and 0xFF
            val peakBytes = (peakBits + 7) / 8
            offset += 4 + peakBytes
            if (offset > data.size) break

            if (channelType == 0x01) {
                val gainDb = rawAdj / 512.0
                if (gainDb.isFinite() && gainDb in -MAX_PARSEABLE_GAIN_ABS_DB..MAX_PARSEABLE_GAIN_ABS_DB) {
                    return isAlbum to gainDb
                }
            }
        }
        return null
    }

    /**
     * Computes peak-protected ReplayGain gain in millibels along with whether peak limiting engaged.
     */
    internal fun computePeakProtectedGainMb(
        rawGainDb: Double,
        peak: Double?,
    ): Pair<Int, Boolean> {
        val validPeak = peak?.takeIf { it.isFinite() && it > 0.0 && it <= MAX_VALID_PEAK }
        val maxGainMb = if (validPeak != null) MAX_REPLAYGAIN_MB else MAX_REPLAYGAIN_NO_PEAK_MB

        var effectiveGainDb = rawGainDb
        var peakProtected = false
        if (validPeak != null) {
            val maxSafeGainDb = -20.0 * log10(validPeak)
            if (effectiveGainDb > maxSafeGainDb) {
                effectiveGainDb = maxSafeGainDb
                peakProtected = true
            }
        }

        val gainMb = (effectiveGainDb * 100.0).roundToInt().coerceIn(MIN_REPLAYGAIN_MB, maxGainMb)
        return gainMb to peakProtected
    }

    /**
     * Resolves the single authoritative normalization gain for the current track without ever
     * stacking ReplayGain and Volume Normalization together.
     *
     * Policy:
     * 1. When [replayGainMode] != [ReplayGainMode.OFF] and valid ReplayGain tags exist for that
     *    mode ([ReplayGainMode.ALBUM] falls back to track gain if album gain tag is absent),
     *    ReplayGain takes priority with peak protection and Volume Normalization is bypassed.
     * 2. Otherwise (mode is OFF or ReplayGain tags are missing/invalid), if [volumeNormalizationEnabled]
     *    is true and stream loudness metadata is available, Volume Normalization runs unchanged.
     * 3. Otherwise, normalization is disabled (unity 0 mB gain; never invents values).
     */
    fun resolveEffectiveNormalization(
        replayGainMode: ReplayGainMode,
        replayGainMetadata: ReplayGainMetadata?,
        volumeNormalizationEnabled: Boolean,
        loudnessLevel: LoudnessLevel,
        formatPerceptualLoudnessDb: Double?,
        formatLoudnessDb: Double?,
        minVolumeNormGainMb: Int,
        maxVolumeNormGainMb: Int,
    ): NormalizationDecision {
        if (replayGainMode != ReplayGainMode.OFF && replayGainMetadata != null) {
            val selected = when (replayGainMode) {
                ReplayGainMode.OFF -> null
                ReplayGainMode.TRACK -> replayGainMetadata.trackGainDb?.let { gainDb ->
                    Triple(gainDb, replayGainMetadata.trackPeak, NormalizationSource.REPLAYGAIN_TRACK)
                }
                ReplayGainMode.ALBUM -> when {
                    replayGainMetadata.albumGainDb != null -> Triple(
                        replayGainMetadata.albumGainDb,
                        replayGainMetadata.albumPeak ?: replayGainMetadata.trackPeak,
                        NormalizationSource.REPLAYGAIN_ALBUM,
                    )
                    replayGainMetadata.trackGainDb != null -> Triple(
                        replayGainMetadata.trackGainDb,
                        replayGainMetadata.trackPeak,
                        NormalizationSource.REPLAYGAIN_TRACK,
                    )
                    else -> null
                }
            }

            if (selected != null) {
                val (rawGainDb, peak, source) = selected
                val (gainMb, peakProtected) = computePeakProtectedGainMb(rawGainDb, peak)
                return NormalizationDecision(
                    enabled = true,
                    gainMb = gainMb,
                    source = source,
                    peakProtected = peakProtected,
                )
            }
        }

        if (volumeNormalizationEnabled) {
            val measuredLufs: Double? = formatPerceptualLoudnessDb
                ?: formatLoudnessDb?.let { it + LoudnessLevel.AGGRESSIVE.targetLufs }
            if (measuredLufs != null && measuredLufs.isFinite()) {
                val loudnessDb = measuredLufs - loudnessLevel.targetLufs
                val targetGain = (-loudnessDb * 100.0).toInt().coerceIn(minVolumeNormGainMb, maxVolumeNormGainMb)
                return NormalizationDecision(
                    enabled = true,
                    gainMb = targetGain,
                    source = NormalizationSource.VOLUME_NORMALIZATION,
                    peakProtected = false,
                )
            }
        }

        return NormalizationDecision(
            enabled = false,
            gainMb = 0,
            source = NormalizationSource.NONE,
            peakProtected = false,
        )
    }
}
