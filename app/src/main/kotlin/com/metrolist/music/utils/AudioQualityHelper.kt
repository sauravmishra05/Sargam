/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import java.util.Locale

enum class AudioQualityCategory {
    HI_RES_LOSSLESS,
    LOSSLESS,
    HIGH_QUALITY,
    LOSSY,
    STANDARD,
    UNKNOWN;

    val label: String
        get() = when (this) {
            HI_RES_LOSSLESS -> "Hi-Res Lossless"
            LOSSLESS -> "Lossless"
            HIGH_QUALITY -> "High Quality"
            LOSSY, STANDARD -> "Standard"
            UNKNOWN -> "Unknown"
        }
}

/**
 * Metadata provided directly by the media container or source stream header.
 */
data class SourceAudioMetadata(
    val mimeType: String? = null,
    val containerFormat: String? = null,
    val codec: String? = null,
    val bitrate: Int? = null,
    val sampleRate: Int? = null,      // Source sample rate from container metadata
    val bitsPerSample: Int? = null,   // Source bit depth from container metadata
)

/**
 * Metadata produced by the MediaCodec or Media3 audio decoder / renderer.
 * NEVER used to infer original source bit depth or losslessness.
 */
data class DecodedPcmMetadata(
    val pcmEncoding: Int? = null,
    val decodedBitsPerSample: Int? = null,
    val decodedSampleRate: Int? = null,
    val channelCount: Int? = null,
)

data class AudioQualityInfo(
    val category: AudioQualityCategory,
    val sourceFormatLabel: String,
    val isLosslessSource: Boolean,
    val isProcessingActive: Boolean,
    val summaryBadgeText: String,
)

data class AudioPipelineStatus(
    val isAnyDspActive: Boolean,
    val activeDspNames: List<String>,
    val isDirectBypassEnabled: Boolean,
    val isOffloadActive: Boolean,
    val isBitPerfectVerified: Boolean,
    val summaryText: String,
)

enum class OffloadBlockReason {
    NONE,
    CROSSFADE,
    VOLUME_BOOSTER,
    AUTO_EQ,
    CROSSFEED,
    REPLAY_GAIN,
    EQUALIZER,
    NORMALIZATION,
    SKIP_SILENCE,
    SPEED_OR_PITCH,
}

data class AudioOffloadEligibility(
    val isAllowed: Boolean,
    val effectiveOffloadEnabled: Boolean,
    val blockReason: OffloadBlockReason,
)

object AudioQualityHelper {

    /**
     * Classifies audio quality using explicit source metadata.
     * Decoded PCM metadata is ignored when determining source losslessness or bit depth.
     */
    fun classifySourceAudio(
        source: SourceAudioMetadata,
        decoded: DecodedPcmMetadata? = null,
        isEqActive: Boolean = false,
        isNormalizationActive: Boolean = false,
        isDspActive: Boolean = false,
    ): AudioQualityInfo {
        val lowerMime = source.mimeType?.lowercase(Locale.US).orEmpty()
        val lowerCodec = source.codec?.lowercase(Locale.US).orEmpty()
        val lowerContainer = source.containerFormat?.lowercase(Locale.US).orEmpty()

        // Confirmed lossless codecs/containers ONLY
        val isFlac = lowerMime.contains("flac") || lowerCodec.contains("flac") || lowerContainer.contains("flac")
        val isAlac = lowerMime.contains("alac") || lowerCodec.contains("alac") || lowerContainer.contains("alac")

        // WAV / AIFF containers are lossless ONLY if underlying codec is explicitly confirmed uncompressed PCM
        // (and NOT ADPCM, GSM, G.711, A-law, mu-law, IMA4)
        val isWav = lowerMime.contains("wav") || lowerContainer.contains("wav")
        val isAiff = lowerMime.contains("aiff") || lowerMime.contains("aif") || lowerContainer.contains("aiff")
        val isCompressedPcmContainer =
            lowerCodec.contains("adpcm") ||
                lowerCodec.contains("gsm") ||
                lowerCodec.contains("g711") ||
                lowerCodec.contains("g.711") ||
                lowerCodec.contains("alaw") ||
                lowerCodec.contains("a-law") ||
                lowerCodec.contains("mulaw") ||
                lowerCodec.contains("mu-law") ||
                lowerCodec.contains("ulaw") ||
                lowerCodec.contains("u-law") ||
                lowerCodec.contains("μ-law") ||
                lowerCodec.contains("ima4") ||
                lowerMime.contains("adpcm") ||
                lowerMime.contains("gsm") ||
                lowerMime.contains("g711") ||
                lowerMime.contains("alaw") ||
                lowerMime.contains("mulaw") ||
                lowerMime.contains("ulaw")
        val isConfirmedPcmWav = isWav && !isCompressedPcmContainer && (
            lowerCodec.contains("pcm") || lowerCodec.contains("raw")
            )

        val isOpus = lowerMime.contains("opus") || lowerCodec.contains("opus")
        val isAac = lowerMime.contains("mp4a") || lowerMime.contains("aac") || lowerCodec.contains("aac")
        val isMp3 = lowerMime.contains("mpeg") || lowerMime.contains("mp3") || lowerCodec.contains("mp3")
        val isKnownLossyCodec = isOpus || isAac || isMp3 || lowerCodec.contains("vorbis")

        // AIFF is intentionally excluded because Media3 does not ship an AIFF extractor.
        val isExplicitLossless = !isKnownLossyCodec && (isFlac || isAlac || isConfirmedPcmWav)

        val isHiRes = isExplicitLossless && (
            (source.sampleRate != null && source.sampleRate > 48000) ||
                (source.bitsPerSample != null && source.bitsPerSample > 16)
            )

        // Apply bitrate thresholds ONLY to explicitly recognized lossy codecs
        val category = when {
            isHiRes -> AudioQualityCategory.HI_RES_LOSSLESS
            isExplicitLossless -> AudioQualityCategory.LOSSLESS
            isOpus && source.bitrate != null && source.bitrate >= 120_000 -> AudioQualityCategory.HIGH_QUALITY
            isAac && source.bitrate != null && source.bitrate >= 192_000 -> AudioQualityCategory.HIGH_QUALITY
            isMp3 && source.bitrate != null && source.bitrate >= 256_000 -> AudioQualityCategory.HIGH_QUALITY
            isOpus || isAac || isMp3 -> AudioQualityCategory.STANDARD
            else -> AudioQualityCategory.UNKNOWN
        }

        val formatName = when {
            isFlac -> "FLAC"
            isAlac -> "ALAC"
            isWav -> "WAV"
            isAiff -> "AIFF"
            isOpus -> "Opus"
            isAac -> "AAC"
            isMp3 -> "MP3"
            lowerMime.contains("raw") || lowerMime.contains("pcm") -> "PCM"
            source.mimeType.isNullOrBlank() -> "Unknown"
            else -> source.mimeType
        }

        // Source sample rate and bit depth labels (NEVER derived from decoded PCM)
        val sampleRateLabel = if (source.sampleRate != null && source.sampleRate > 0) "${source.sampleRate / 1000.0} kHz" else ""
        // Source bit-depth label (displayed ONLY when provided for confirmed lossless source formats)
        val bitDepthLabel = if (source.bitsPerSample != null && source.bitsPerSample > 0 && isExplicitLossless) "${source.bitsPerSample}-bit" else ""

        val sourceFormatLabel = listOf(formatName, bitDepthLabel, sampleRateLabel)
            .filter { it.isNotBlank() }
            .joinToString(" ")

        val isProcessing = isEqActive || isNormalizationActive || isDspActive
        val badgeText = when (category) {
            AudioQualityCategory.HI_RES_LOSSLESS, AudioQualityCategory.LOSSLESS ->
                if (isProcessing) "$sourceFormatLabel (DSP)" else sourceFormatLabel
            AudioQualityCategory.HIGH_QUALITY ->
                "$formatName ${if (source.bitrate != null && source.bitrate > 0) "${source.bitrate / 1000} kbps" else "HQ"}"
            AudioQualityCategory.LOSSY, AudioQualityCategory.STANDARD ->
                "$formatName ${if (source.bitrate != null && source.bitrate > 0) "${source.bitrate / 1000} kbps" else ""}".trim()
            AudioQualityCategory.UNKNOWN ->
                if (formatName != "Unknown") formatName else "Audio"
        }

        return AudioQualityInfo(
            category = category,
            sourceFormatLabel = sourceFormatLabel,
            isLosslessSource = isExplicitLossless,
            isProcessingActive = isProcessing,
            summaryBadgeText = badgeText,
        )
    }

    /**
     * Safely classifies format metadata for a specific active track media ID.
     * Extracts genuine source bit depth when encoded in [formatCodec] (e.g. pcm_s24le, flac24) or supplied via [bitsPerSample].
     * Prevents stale metadata display if [formatEntityId] belongs to a previous track ([formatEntityId] != [trackMediaId]).
     */
    fun classifySourceAudioForTrack(
        trackMediaId: String?,
        formatMimeType: String?,
        formatCodec: String?,
        formatBitrate: Int?,
        formatSampleRate: Int?,
        formatEntityId: String?,
        bitsPerSample: Int? = null,
        decoded: DecodedPcmMetadata? = null,
        isEqActive: Boolean = false,
        isNormalizationActive: Boolean = false,
        isDspActive: Boolean = false,
    ): AudioQualityInfo {
        if (trackMediaId.isNullOrBlank() || formatEntityId.isNullOrBlank() || formatEntityId != trackMediaId) {
            return AudioQualityInfo(
                category = AudioQualityCategory.UNKNOWN,
                sourceFormatLabel = "",
                isLosslessSource = false,
                isProcessingActive = isEqActive || isNormalizationActive || isDspActive,
                summaryBadgeText = "Audio"
            )
        }

        val lowerCodec = formatCodec?.lowercase(Locale.US).orEmpty()
        val extractedBitsPerSample = bitsPerSample ?: when {
            lowerCodec.contains("s24le") || lowerCodec.contains("s24be") || lowerCodec.contains("24-bit") || lowerCodec.contains("24bit") || lowerCodec.contains("flac24") || lowerCodec.contains("pcm_s24") || lowerCodec.contains("alac24") -> 24
            lowerCodec.contains("s16le") || lowerCodec.contains("s16be") || lowerCodec.contains("16-bit") || lowerCodec.contains("16bit") || lowerCodec.contains("flac16") || lowerCodec.contains("pcm_s16") || lowerCodec.contains("alac16") -> 16
            lowerCodec.contains("s32le") || lowerCodec.contains("s32be") || lowerCodec.contains("32-bit") || lowerCodec.contains("32bit") || lowerCodec.contains("flac32") || lowerCodec.contains("pcm_s32") || lowerCodec.contains("pcm_f32") || lowerCodec.contains("alac32") -> 32
            lowerCodec.contains("s20le") || lowerCodec.contains("s20be") || lowerCodec.contains("20-bit") || lowerCodec.contains("20bit") || lowerCodec.contains("flac20") || lowerCodec.contains("pcm_s20") || lowerCodec.contains("alac20") -> 20
            lowerCodec.contains("8-bit") || lowerCodec.contains("8bit") || lowerCodec.contains("flac8") || lowerCodec.contains("pcm_s8") || lowerCodec.contains("pcm_u8") -> 8
            else -> null
        }

        val sourceMetadata = SourceAudioMetadata(
            mimeType = formatMimeType,
            codec = formatCodec,
            bitrate = formatBitrate,
            sampleRate = formatSampleRate,
            bitsPerSample = extractedBitsPerSample
        )

        return classifySourceAudio(
            source = sourceMetadata,
            decoded = decoded,
            isEqActive = isEqActive,
            isNormalizationActive = isNormalizationActive,
            isDspActive = isDspActive,
        )
    }

    /**
     * Single source of truth for whether Android audio offload can safely be enabled
     * across ExoPlayer configuration and Developer Settings UI.
     */
    fun evaluateOffloadEligibility(
        offloadRequested: Boolean,
        directBypassEnabled: Boolean = false,
        crossfadeEnabled: Boolean = false,
        eqActive: Boolean = false,
        autoEqActive: Boolean = false,
        normalizationActive: Boolean = false,
        replayGainActive: Boolean = false,
        smartVolumeBoosterActive: Boolean = false,
        crossfeedActive: Boolean = false,
        skipSilenceActive: Boolean = false,
        playbackSpeed: Float = 1.0f,
        playbackPitch: Float = 1.0f,
    ): AudioOffloadEligibility {
        val hasSpeedOrPitchAdjustment =
            kotlin.math.abs(playbackSpeed - 1.0f) > 0.001f ||
                kotlin.math.abs(playbackPitch - 1.0f) > 0.001f

        val blockReason = when {
            crossfadeEnabled -> OffloadBlockReason.CROSSFADE
            !directBypassEnabled && smartVolumeBoosterActive -> OffloadBlockReason.VOLUME_BOOSTER
            !directBypassEnabled && autoEqActive -> OffloadBlockReason.AUTO_EQ
            !directBypassEnabled && crossfeedActive -> OffloadBlockReason.CROSSFEED
            !directBypassEnabled && replayGainActive -> OffloadBlockReason.REPLAY_GAIN
            !directBypassEnabled && eqActive -> OffloadBlockReason.EQUALIZER
            !directBypassEnabled && normalizationActive -> OffloadBlockReason.NORMALIZATION
            !directBypassEnabled && skipSilenceActive -> OffloadBlockReason.SKIP_SILENCE
            hasSpeedOrPitchAdjustment -> OffloadBlockReason.SPEED_OR_PITCH
            else -> OffloadBlockReason.NONE
        }

        val isAllowed = blockReason == OffloadBlockReason.NONE
        return AudioOffloadEligibility(
            isAllowed = isAllowed,
            effectiveOffloadEnabled = offloadRequested && isAllowed,
            blockReason = blockReason,
        )
    }

    /**
     * Evaluates the honest audio output pipeline state across all app DSP processors.
     * Never claims bit-perfect playback unless the actual output path is verified.
     */
    fun evaluateAudioPipeline(
        directBypassEnabled: Boolean = false,
        eqActive: Boolean = false,
        autoEqActive: Boolean = false,
        normalizationActive: Boolean = false,
        replayGainActive: Boolean = false,
        smartVolumeBoosterActive: Boolean = false,
        crossfeedActive: Boolean = false,
        skipSilenceActive: Boolean = false,
        crossfadeActive: Boolean = false,
        playbackSpeed: Float = 1.0f,
        playbackPitch: Float = 1.0f,
        offloadEnabled: Boolean = false,
    ): AudioPipelineStatus {
        val activeNames = buildList {
            if (!directBypassEnabled) {
                if (autoEqActive) {
                    add("AutoEQ")
                } else if (eqActive) {
                    add("EQ")
                }
                if (replayGainActive) {
                    add("ReplayGain")
                } else if (normalizationActive) {
                    add("Normalization")
                }
                if (smartVolumeBoosterActive) add("Volume Booster")
                if (crossfeedActive) add("Crossfeed")
                if (skipSilenceActive) add("Skip Silence")
            }
            if (crossfadeActive) add("Crossfade")
            if (kotlin.math.abs(playbackSpeed - 1.0f) > 0.001f || kotlin.math.abs(playbackPitch - 1.0f) > 0.001f) {
                add("Speed/Pitch")
            }
        }
        val anyDsp = activeNames.isNotEmpty()
        val effectiveOffload = evaluateOffloadEligibility(
            offloadRequested = offloadEnabled,
            directBypassEnabled = directBypassEnabled,
            crossfadeEnabled = crossfadeActive,
            eqActive = eqActive,
            autoEqActive = autoEqActive,
            normalizationActive = normalizationActive,
            replayGainActive = replayGainActive,
            smartVolumeBoosterActive = smartVolumeBoosterActive,
            crossfeedActive = crossfeedActive,
            skipSilenceActive = skipSilenceActive,
            playbackSpeed = playbackSpeed,
            playbackPitch = playbackPitch,
        ).effectiveOffloadEnabled && !anyDsp
        val summary = when {
            anyDsp -> "Processed via DSP (${activeNames.joinToString(", ")}) — not bit-perfect"
            effectiveOffload -> "Audio offload requested (hardware-dependent; bit-perfect not verified)"
            directBypassEnabled -> "App DSP bypassed (Android AudioMixer may resample; bit-perfect not verified)"
            else -> "No app DSP active (Android AudioMixer may resample; bit-perfect not verified)"
        }
        return AudioPipelineStatus(
            isAnyDspActive = anyDsp,
            activeDspNames = activeNames,
            isDirectBypassEnabled = directBypassEnabled,
            isOffloadActive = effectiveOffload,
            isBitPerfectVerified = false,
            summaryText = summary,
        )
    }

    /**
     * Backward-compatible overload mapping flat parameter lists to SourceAudioMetadata.
     */
    fun classifyAudio(
        mimeType: String?,
        bitrate: Int?,
        sampleRate: Int?,
        bitsPerSample: Int?,
        codec: String? = null,
        isEqActive: Boolean = false,
        isNormalizationActive: Boolean = false,
        isDspActive: Boolean = false,
    ): AudioQualityInfo {
        return classifySourceAudio(
            source = SourceAudioMetadata(
                mimeType = mimeType,
                codec = codec,
                bitrate = bitrate,
                sampleRate = sampleRate,
                bitsPerSample = bitsPerSample,
            ),
            isEqActive = isEqActive,
            isNormalizationActive = isNormalizationActive,
            isDspActive = isDspActive,
        )
    }
}
