package com.metrolist.music.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import com.metrolist.music.constants.AutoEqSelectionMode
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.eq.AutoEQManager
import com.metrolist.music.eq.AutoEqConfig
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.SargamAudioEngine
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.audio.CrossfeedAudioProcessor
import com.metrolist.music.playback.audio.SilenceDetectorAudioProcessor
import com.metrolist.music.playback.audio.SmartVolumeBoosterAudioProcessor
import com.metrolist.music.playback.audio.VolumeNormalizationAudioProcessor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SmartCrossfadeTest {

    @Test
    fun `normal crossfade respects 1s, 5s, and 15s durations and schedules 5s pre-prepare lead`() {
        listOf(1_000L, 5_000L, 15_000L).forEach { requestedMs ->
            val plan = SmartCrossfadeHelper.computeCrossfadePlan(
                crossfadeEnabled = true,
                requestedDurationMs = requestedMs,
                crossfadeGapless = true,
                isNextItemGapless = false,
                currentDurationMs = 180_000L,
                nextDurationMs = 200_000L,
                currentMediaItemIndex = 0,
                nextMediaItemIndex = 1,
                nextMediaId = "next_track",
                repeatMode = Player.REPEAT_MODE_OFF,
            )

            assertNotNull("Expected plan for ${requestedMs}ms crossfade", plan)
            assertEquals(requestedMs, plan!!.effectiveDurationMs)
            assertEquals(180_000L - requestedMs, plan.triggerPositionMs)
            assertEquals(180_000L - requestedMs - SmartCrossfadeHelper.PRE_PREPARE_LEAD_MS, plan.preparePositionMs)
            assertEquals(1, plan.targetIndex)
            assertEquals("next_track", plan.targetMediaId)
        }
    }

    @Test
    fun `equalPowerGains preserves constant acoustic energy without volume dips`() {
        val (inStart, outStart) = SmartCrossfadeHelper.equalPowerGains(0f)
        assertEquals(0f, inStart, 1e-5f)
        assertEquals(1f, outStart, 1e-5f)

        val (inEnd, outEnd) = SmartCrossfadeHelper.equalPowerGains(1f)
        assertEquals(1f, inEnd, 1e-5f)
        assertEquals(0f, outEnd, 1e-5f)

        for (step in 0..20) {
            val p = step / 20f
            val (fadeIn, fadeOut) = SmartCrossfadeHelper.equalPowerGains(p)
            val powerSum = fadeIn * fadeIn + fadeOut * fadeOut
            assertEquals("Equal-power invariant failed at progress=$p", 1.0f, powerSum, 1e-4f)
        }
    }

    @Test
    fun `gapless album transition disables crossfade when crossfadeGapless is true`() {
        val track1 = mediaItem(id = "t1")
        val track2 = mediaItem(id = "t2")
        val isGapless = GaplessPlaybackHelper.isGaplessAlbumTransition(track1, track2)
        assertTrue(isGapless)

        val blockedPlan = SmartCrossfadeHelper.computeCrossfadePlan(
            crossfadeEnabled = true,
            requestedDurationMs = 5_000L,
            crossfadeGapless = true,
            isNextItemGapless = isGapless,
            currentDurationMs = 180_000L,
            nextDurationMs = 180_000L,
            currentMediaItemIndex = 0,
            nextMediaItemIndex = 1,
            nextMediaId = track2.mediaId,
            repeatMode = Player.REPEAT_MODE_OFF,
        )
        assertNull("Crossfade must yield to gapless album transition", blockedPlan)

        val allowedWhenSettingOff = SmartCrossfadeHelper.computeCrossfadePlan(
            crossfadeEnabled = true,
            requestedDurationMs = 5_000L,
            crossfadeGapless = false,
            isNextItemGapless = isGapless,
            currentDurationMs = 180_000L,
            nextDurationMs = 180_000L,
            currentMediaItemIndex = 0,
            nextMediaItemIndex = 1,
            nextMediaId = track2.mediaId,
            repeatMode = Player.REPEAT_MODE_OFF,
        )
        assertNotNull(allowedWhenSettingOff)
    }

    @Test
    fun `short tracks clamp crossfade safely and skip ultra-short tracks`() {
        // Ultra-short current track (< 4s) -> skip crossfade
        assertEquals(
            0L,
            SmartCrossfadeHelper.computeEffectiveDurationMs(
                requestedDurationMs = 5_000L,
                currentDurationMs = 3_500L,
                nextDurationMs = 180_000L,
            ),
        )

        // Ultra-short incoming track (< 4s) -> skip crossfade so incoming track is not swallowed
        assertEquals(
            0L,
            SmartCrossfadeHelper.computeEffectiveDurationMs(
                requestedDurationMs = 5_000L,
                currentDurationMs = 180_000L,
                nextDurationMs = 3_000L,
            ),
        )

        // 6s track with 5s crossfade requested -> clamped safely to 3s (50% max)
        val clampedPlan = SmartCrossfadeHelper.computeCrossfadePlan(
            crossfadeEnabled = true,
            requestedDurationMs = 5_000L,
            crossfadeGapless = false,
            isNextItemGapless = false,
            currentDurationMs = 6_000L,
            nextDurationMs = 120_000L,
            currentMediaItemIndex = 0,
            nextMediaItemIndex = 1,
            nextMediaId = "next_track",
            repeatMode = Player.REPEAT_MODE_OFF,
        )
        assertNotNull(clampedPlan)
        assertEquals(3_000L, clampedPlan!!.effectiveDurationMs)
        assertEquals(3_000L, clampedPlan.triggerPositionMs)
        assertEquals(0L, clampedPlan.preparePositionMs)

        // 5s incoming next track limits 10s requested crossfade to 2.5s
        assertEquals(
            2_500L,
            SmartCrossfadeHelper.computeEffectiveDurationMs(
                requestedDurationMs = 10_000L,
                currentDurationMs = 180_000L,
                nextDurationMs = 5_000L,
            ),
        )
    }

    @Test
    fun `buffering readiness and remaining-time checks prevent premature cutoff or pause jumps`() {
        // Secondary player still buffering or mismatched -> not ready
        assertFalse(SmartCrossfadeHelper.isSecondaryPlayerReady(Player.STATE_BUFFERING, "track_2", "track_2"))
        assertFalse(SmartCrossfadeHelper.isSecondaryPlayerReady(Player.STATE_IDLE, "track_2", "track_2"))
        assertFalse(SmartCrossfadeHelper.isSecondaryPlayerReady(Player.STATE_READY, "track_1", "track_2"))
        assertTrue(SmartCrossfadeHelper.isSecondaryPlayerReady(Player.STATE_READY, "track_2", "track_2"))

        // Paused playback must not start crossfade
        assertFalse(
            SmartCrossfadeHelper.canStartCrossfadeNow(
                isPlaying = false,
                currentPositionMs = 175_000L,
                currentDurationMs = 180_000L,
            ),
        )

        // Too little track left (< 1s) after long network stall -> do not cut off / skip stunted fade
        assertFalse(
            SmartCrossfadeHelper.canStartCrossfadeNow(
                isPlaying = true,
                currentPositionMs = 179_400L,
                currentDurationMs = 180_000L,
            ),
        )

        // Resumed with >= 1s left and ready secondary -> safe to crossfade
        assertTrue(
            SmartCrossfadeHelper.canStartCrossfadeNow(
                isPlaying = true,
                currentPositionMs = 177_000L,
                currentDurationMs = 180_000L,
            ),
        )
    }

    @Test
    fun `repeat modes and preserved shuffle order work cleanly across crossfade boundaries`() {
        // REPEAT_MODE_ONE crossfades back into currentMediaItemIndex even when crossfadeGapless is true
        val repeatOnePlan = SmartCrossfadeHelper.computeCrossfadePlan(
            crossfadeEnabled = true,
            requestedDurationMs = 5_000L,
            crossfadeGapless = true,
            isNextItemGapless = true,
            currentDurationMs = 180_000L,
            nextDurationMs = 180_000L,
            currentMediaItemIndex = 2,
            nextMediaItemIndex = C.INDEX_UNSET,
            nextMediaId = "same_track",
            repeatMode = Player.REPEAT_MODE_ONE,
        )
        assertNotNull(repeatOnePlan)
        assertEquals(2, repeatOnePlan!!.targetIndex)

        // REPEAT_MODE_OFF at end of queue -> null
        val endOfQueuePlan = SmartCrossfadeHelper.computeCrossfadePlan(
            crossfadeEnabled = true,
            requestedDurationMs = 5_000L,
            crossfadeGapless = true,
            isNextItemGapless = false,
            currentDurationMs = 180_000L,
            nextDurationMs = null,
            currentMediaItemIndex = 4,
            nextMediaItemIndex = C.INDEX_UNSET,
            nextMediaId = null,
            repeatMode = Player.REPEAT_MODE_OFF,
        )
        assertNull(endOfQueuePlan)

        // Preserving shuffle order from an active Timeline keeps exact upcoming & previous sequence
        val shuffleSequence = intArrayOf(3, 0, 4, 1, 2)
        val fakeTimeline = object : Timeline() {
            override fun getWindowCount(): Int = shuffleSequence.size
            override fun getPeriodCount(): Int = shuffleSequence.size
            override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionMs: Long): Window =
                window.set(
                    windowIndex,
                    MediaItem.Builder().setMediaId("id_$windowIndex").build(),
                    null,
                    0L,
                    0L,
                    0L,
                    true,
                    false,
                    null,
                    0L,
                    C.TIME_UNSET,
                    windowIndex,
                    windowIndex,
                    0L,
                )

            @Deprecated("Deprecated in Java")
            override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
                period.set(periodIndex, periodIndex, periodIndex, C.TIME_UNSET, 0L)

            override fun getIndexOfPeriod(uid: Any): Int = uid as? Int ?: C.INDEX_UNSET
            override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex

            override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
                val pos = shuffleSequence.indexOf(windowIndex)
                return if (pos in 0 until shuffleSequence.lastIndex) shuffleSequence[pos + 1] else C.INDEX_UNSET
            }

            override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
                val pos = shuffleSequence.indexOf(windowIndex)
                return if (pos > 0) shuffleSequence[pos - 1] else C.INDEX_UNSET
            }
        }

        val extracted = SmartCrossfadeHelper.extractPreservedShuffleOrder(fakeTimeline, startIndex = 4)
        assertArrayEquals(shuffleSequence, extracted)
    }

    @Test
    fun `dual primary and secondary pipelines preserve EQ, AutoEQ, Crossfeed, Booster, and Normalization across swap`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val eqService = EqualizerService()
            val booster = SmartVolumeBooster()
            val crossfeedManager = CrossfeedManager()
            val audioEngine = SargamAudioEngine(context, eqService)
            val eqRepo = EQProfileRepository(context)
            val autoEqProfile = SavedEQProfile(
                id = "autoeq_xm4",
                name = "WH-1000XM4",
                deviceModel = "Sony WH-1000XM4",
                bands = listOf(ParametricEQBand(105.0, -3.5, 0.7, FilterType.LSC, true)),
                preamp = -2.0,
                source = "oratory1990",
                rig = "HMS II.3",
                isCustom = true,
            )
            eqRepo.saveProfiles(listOf(autoEqProfile))
            val autoEQManager = AutoEQManager(audioEngine, eqService, eqRepo)

            val primaryNorm = VolumeNormalizationAudioProcessor().apply {
                enabled = true
                setTargetGain(-300)
            }
            val primaryEq = CustomEqualizerAudioProcessor()
            val primarySilence = SilenceDetectorAudioProcessor {}
            val primaryCrossfeed = CrossfeedAudioProcessor()
            val primaryBooster = SmartVolumeBoosterAudioProcessor()

            eqService.addAudioProcessor(primaryEq)
            crossfeedManager.addAudioProcessor(primaryCrossfeed)
            booster.addAudioProcessor(primaryBooster)

            // Enable manual EQ, Crossfeed, Smart Volume Booster, and AutoEQ override
            eqService.applyProfile(
                SavedEQProfile(
                    id = "manual_eq",
                    name = "Manual",
                    deviceModel = "Generic",
                    bands = listOf(ParametricEQBand(1000.0, 2.0, 1.41, FilterType.PK, true)),
                    preamp = -1.0,
                ),
            )
            crossfeedManager.setMode(CrossfeedMode.MEDIUM)
            booster.setConfig(enabled = true, level = VolumeBoosterLevel.BALANCED)
            autoEQManager.updateConfig(
                AutoEqConfig(
                    enabled = true,
                    selectionMode = AutoEqSelectionMode.MANUAL,
                    manualProfileId = autoEqProfile.id,
                ),
                smoothTransition = false,
            )

            val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
            val primaryPipeline = AudioProcessingPipeline(
                ImmutableList.of(primaryNorm, primaryEq, primarySilence, primaryCrossfeed, primaryBooster),
            )
            primaryPipeline.configure(format)
            primaryPipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

            // Pre-prepare secondary pipeline concurrently while primary is running
            val secondaryNorm = VolumeNormalizationAudioProcessor().apply {
                enabled = true
                setTargetGain(200)
            }
            val secondaryEq = CustomEqualizerAudioProcessor()
            val secondarySilence = SilenceDetectorAudioProcessor {}
            val secondaryCrossfeed = CrossfeedAudioProcessor()
            val secondaryBooster = SmartVolumeBoosterAudioProcessor()

            eqService.addAudioProcessor(secondaryEq)
            crossfeedManager.addAudioProcessor(secondaryCrossfeed)
            booster.addAudioProcessor(secondaryBooster)

            val secondaryPipeline = AudioProcessingPipeline(
                ImmutableList.of(secondaryNorm, secondaryEq, secondarySilence, secondaryCrossfeed, secondaryBooster),
            )
            secondaryPipeline.configure(format)
            secondaryPipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

            // Both pipelines render valid non-zero audio simultaneously during crossfade overlap
            primaryPipeline.queueInput(sine16(440.0))
            val primaryOut = primaryPipeline.output
            assertTrue(primaryOut.remaining() > 0)

            secondaryPipeline.queueInput(sine16(660.0))
            val secondaryOut = secondaryPipeline.output
            assertTrue(secondaryOut.remaining() > 0)

            assertTrue(primaryEq.isEnabled())
            assertTrue(secondaryEq.isEnabled())
            assertEquals(CrossfeedMode.MEDIUM, primaryCrossfeed.mode)
            assertEquals(CrossfeedMode.MEDIUM, secondaryCrossfeed.mode)
            assertTrue(primaryBooster.enabled)
            assertTrue(secondaryBooster.enabled)

            // Detach outgoing (fading) player's processors upon cleanup -> new primary remains active
            eqService.removeAudioProcessor(primaryEq)
            crossfeedManager.removeAudioProcessor(primaryCrossfeed)
            booster.removeAudioProcessor(primaryBooster)
            primaryPipeline.reset()

            assertFalse(primaryEq.isEnabled())
            assertEquals(CrossfeedMode.OFF, primaryCrossfeed.mode)
            assertFalse(primaryBooster.enabled)

            assertTrue(secondaryEq.isEnabled())
            assertEquals(CrossfeedMode.MEDIUM, secondaryCrossfeed.mode)
            assertTrue(secondaryBooster.enabled)
            assertTrue(autoEQManager.state.value.isOverridingEq)

            secondaryPipeline.reset()
            autoEQManager.release()
        }

    private fun mediaItem(id: String): MediaItem =
        MediaMetadata(
            id = id,
            title = "Track $id",
            artists = listOf(MediaMetadata.Artist(id = "art_$id", name = "Artist")),
            duration = 180,
            album = MediaMetadata.Album(id = "alb_1", title = "Concept Album"),
        ).toMediaItem()

    private fun sine16(freqHz: Double): ByteBuffer {
        val frames = 512
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (0.25 * sin(2.0 * PI * freqHz * i / 44100.0) * 32767.0).toInt().toShort()
            buf.putShort(s)
            buf.putShort(s)
        }
        buf.flip()
        return buf
    }
}
