/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.Manifest
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import com.metrolist.music.R
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.ui.theme.SargamAquaGlow
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.liquidGlassCard
import com.metrolist.music.ui.theme.pressScaleEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure Kotlin FFT-to-logarithmic spectrum mapper with zero per-frame allocations.
 */
internal object AudioVisualizerSpectrumMapper {
    private const val MIN_FREQ_HZ = 45f
    private const val MAX_FREQ_HZ = 14_000f
    private const val DEFAULT_SAMPLING_RATE_MH = 44_100_000
    private const val ATTACK_RATE = 24f
    private const val DECAY_RATE = 10f

    /**
     * Maps Android [Visualizer] FFT bytes into normalized [0f..1f] perceptual frequency bands
     * stored in-place inside [outputBands].
     */
    fun mapFftToBands(
        fft: ByteArray,
        samplingRateMilliHz: Int,
        outputBands: FloatArray,
    ) {
        val barCount = outputBands.size
        if (barCount == 0) return
        if (fft.size < 4) {
            outputBands.fill(0f)
            return
        }

        val halfSize = fft.size / 2
        val maxBin = (halfSize - 1).coerceAtLeast(1)
        val effectiveRateMilliHz = if (samplingRateMilliHz > 0) samplingRateMilliHz else DEFAULT_SAMPLING_RATE_MH
        val nyquistHz = (effectiveRateMilliHz / 1000f) * 0.5f
        if (nyquistHz <= MIN_FREQ_HZ) {
            outputBands.fill(0f)
            return
        }

        val effectiveMaxFreq = min(MAX_FREQ_HZ, nyquistHz * 0.9f).coerceAtLeast(MIN_FREQ_HZ * 2f)
        val freqRatio = effectiveMaxFreq / MIN_FREQ_HZ
        val binBandwidthHz = nyquistHz / halfSize.toFloat()
        if (binBandwidthHz <= 0f) {
            outputBands.fill(0f)
            return
        }

        val logScaleDenom = ln(1f + (42f * 0.45f))

        for (band in 0 until barCount) {
            val t0 = band / barCount.toFloat()
            val t1 = (band + 1) / barCount.toFloat()

            val f0 = MIN_FREQ_HZ * freqRatio.pow(t0)
            val f1 = MIN_FREQ_HZ * freqRatio.pow(t1)

            val rawStart = (f0 / binBandwidthHz).roundToInt()
            val rawEnd = (f1 / binBandwidthHz).roundToInt()
            val binStart = rawStart.coerceIn(1, maxBin)
            val binEnd = max(binStart, rawEnd.coerceIn(binStart, maxBin))

            var sumSquares = 0f
            var peakMag = 0f
            var count = 0

            for (k in binStart..binEnd) {
                val realIdx = k * 2
                if (realIdx + 1 >= fft.size) break
                val real = fft[realIdx].toFloat()
                val imag = fft[realIdx + 1].toFloat()
                val mag = hypot(real, imag)
                sumSquares += mag * mag
                if (mag > peakMag) peakMag = mag
                count++
            }

            if (count == 0) {
                outputBands[band] = 0f
                continue
            }

            val rms = kotlin.math.sqrt(sumSquares / count.toFloat())
            // Blend RMS and local peak so transients pop while sustaining smooth body
            val blendedMag = rms * 0.55f + peakMag * 0.45f

            // Noise floor suppression so very quiet hiss doesn't flicker bars
            val gatedMag = (blendedMag - 1.25f).coerceAtLeast(0f)

            // Gentle perceptual tilt to compensate for natural 1/f music spectrum roll-off
            val tiltBoost = 1f + 0.65f * t0
            val tilted = gatedMag * tiltBoost

            val normalized = (ln(1f + tilted * 0.45f) / logScaleDenom)
                .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }

            outputBands[band] = normalized.pow(0.88f).coerceIn(0f, 1f)
        }
    }

    /**
     * Frame-rate-independent exponential smoothing toward [target].
     */
    fun stepSmoothValue(
        current: Float,
        target: Float,
        dtSeconds: Float,
    ): Float {
        if (dtSeconds <= 0f) return current
        val rate = if (target > current) ATTACK_RATE else DECAY_RATE
        val alpha = (1f - exp(-dtSeconds * rate)).coerceIn(0f, 1f)
        val next = current + (target - current) * alpha
        return if (next < 0.002f && target == 0f) 0f else next.coerceIn(0f, 1f)
    }
}

private enum class VisualizerPermissionState {
    GRANTED,
    MISSING,
}

private val VisualizerNativeDispatcher = Dispatchers.IO.limitedParallelism(1)

/**
 * Self-contained real-time audio visualizer bound to the active playback audio session.
 * Uses Android's read-only [Visualizer] API without modifying the playback engine, EQ, or offload.
 */
@Composable
fun RealTimePlayerVisualizer(
    playerConnection: PlayerConnection,
    isPlaying: Boolean,
    isCasting: Boolean,
    isExpanded: Boolean,
    isDarkSurface: Boolean,
    isPureBlack: Boolean,
    accentColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
    barCount: Int = 28,
    height: Dp = 42.dp,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var permissionState by remember {
        mutableStateOf(
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                VisualizerPermissionState.GRANTED
            } else {
                VisualizerPermissionState.MISSING
            },
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionState = if (granted) {
            VisualizerPermissionState.GRANTED
        } else {
            VisualizerPermissionState.MISSING
        }
    }

    var isAppStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isAppStarted = true
                Lifecycle.Event.ON_STOP -> isAppStarted = false
                Lifecycle.Event.ON_RESUME -> {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    permissionState = if (granted) {
                        VisualizerPermissionState.GRANTED
                    } else {
                        VisualizerPermissionState.MISSING
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    var isLayoutVisible by remember { mutableStateOf(value = true) }

    val activePlayer by playerConnection.service.playerFlow.collectAsStateWithLifecycle()
    var audioSessionId by remember(activePlayer) {
        mutableIntStateOf(
            runCatching { activePlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET }
                .getOrDefault(C.AUDIO_SESSION_ID_UNSET),
        )
    }

    DisposableEffect(activePlayer) {
        val player = activePlayer
        if (player == null) {
            audioSessionId = C.AUDIO_SESSION_ID_UNSET
            onDispose { }
        } else {
            audioSessionId = runCatching { player.audioSessionId }.getOrDefault(C.AUDIO_SESSION_ID_UNSET)
            val listener = object : Player.Listener {
                override fun onAudioSessionIdChanged(newSessionId: Int) {
                    audioSessionId = newSessionId
                }
            }
            player.addListener(listener)
            onDispose {
                player.removeListener(listener)
            }
        }
    }

    val targetBands = remember(barCount) { FloatArray(barCount) }
    val displayBands = remember(barCount) { FloatArray(barCount) }
    val frameTick = remember { mutableLongStateOf(0L) }

    val hasValidSession = audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0
    val shouldCapture = permissionState == VisualizerPermissionState.GRANTED &&
        isExpanded &&
        isLayoutVisible &&
        isAppStarted &&
        isPlaying &&
        !isCasting &&
        hasValidSession

    // Attach and release android.media.audiofx.Visualizer strictly aligned with session & visibility lifecycle
    LaunchedEffect(shouldCapture, audioSessionId, barCount) {
        if (!shouldCapture) {
            targetBands.fill(0f)
            return@LaunchedEffect
        }

        val visualizerHolder = arrayOfNulls<Visualizer>(1)
        var isCaptureActive = true
        try {
            val attached = withContext(VisualizerNativeDispatcher) {
                runCatching {
                    val instance = Visualizer(audioSessionId)
                    visualizerHolder[0] = instance
                    val range = runCatching { Visualizer.getCaptureSizeRange() }.getOrNull()
                    val preferredSize = if (range != null && range.size >= 2) {
                        1024.coerceIn(range[0], range[1])
                    } else {
                        512
                    }
                    runCatching { instance.enabled = false }
                    instance.captureSize = preferredSize
                    runCatching { instance.scalingMode = Visualizer.SCALING_MODE_NORMALIZED }
                    runCatching { instance.measurementMode = Visualizer.MEASUREMENT_MODE_NONE }

                    val maxRate = runCatching { Visualizer.getMaxCaptureRate() }.getOrDefault(20_000)
                    val captureRate = maxRate.coerceAtMost(20_000).coerceAtLeast(1_000)

                    val listenerStatus = instance.setDataCaptureListener(
                        object : Visualizer.OnDataCaptureListener {
                            override fun onWaveFormDataCapture(
                                v: Visualizer?,
                                waveform: ByteArray?,
                                samplingRate: Int,
                            ) = Unit

                            override fun onFftDataCapture(
                                v: Visualizer?,
                                fft: ByteArray?,
                                samplingRate: Int,
                            ) {
                                if (fft != null && isCaptureActive) {
                                    AudioVisualizerSpectrumMapper.mapFftToBands(
                                        fft = fft,
                                        samplingRateMilliHz = samplingRate,
                                        outputBands = targetBands,
                                    )
                                }
                            }
                        },
                        captureRate,
                        false,
                        true,
                    )

                    if (listenerStatus != Visualizer.SUCCESS) {
                        visualizerHolder[0] = null
                        runCatching { instance.release() }
                        return@runCatching false
                    }

                    val enableStatus = instance.setEnabled(true)
                    if (enableStatus != Visualizer.SUCCESS) {
                        visualizerHolder[0] = null
                        runCatching { instance.setDataCaptureListener(null, 0, false, false) }
                        runCatching { instance.release() }
                        return@runCatching false
                    }

                    true
                }.getOrDefault(false)
            }

            if (!attached) {
                targetBands.fill(0f)
                return@LaunchedEffect
            }

            awaitCancellation()
        } finally {
            isCaptureActive = false
            targetBands.fill(0f)
            withContext(NonCancellable + VisualizerNativeDispatcher) {
                val toRelease = visualizerHolder[0]
                visualizerHolder[0] = null
                if (toRelease != null) {
                    runCatching { toRelease.setDataCaptureListener(null, 0, false, false) }
                    runCatching { toRelease.enabled = false }
                    runCatching { toRelease.release() }
                }
            }
        }
    }

    // Smooth 60-144Hz frame loop; automatically parks at 0% CPU once bars settle to 0f when paused
    LaunchedEffect(shouldCapture, isLayoutVisible, isExpanded, barCount) {
        if (!isLayoutVisible || !isExpanded) {
            targetBands.fill(0f)
            displayBands.fill(0f)
            frameTick.longValue++
            return@LaunchedEffect
        }

        if (!shouldCapture) {
            targetBands.fill(0f)
            var hasRemainingEnergy = false
            for (i in 0 until barCount) {
                if (displayBands[i] > 0f) {
                    hasRemainingEnergy = true
                    break
                }
            }
            if (!hasRemainingEnergy) return@LaunchedEffect
        }

        var lastFrameNs = 0L
        while (true) {
            var anyActive = false
            withFrameNanos { frameTimeNs ->
                if (lastFrameNs == 0L) {
                    lastFrameNs = frameTimeNs
                    anyActive = true
                    return@withFrameNanos
                }

                val dtSec = ((frameTimeNs - lastFrameNs).coerceIn(0L, 64_000_000L)) / 1_000_000_000f
                lastFrameNs = frameTimeNs

                for (i in 0 until barCount) {
                    val next = AudioVisualizerSpectrumMapper.stepSmoothValue(
                        current = displayBands[i],
                        target = targetBands[i],
                        dtSeconds = dtSec,
                    )
                    displayBands[i] = next
                    if (next > 0f || targetBands[i] > 0f) {
                        anyActive = true
                    }
                }
                frameTick.longValue++
            }

            if (!shouldCapture && !anyActive) {
                break
            }
        }
    }

    val containerBg = remember(isDarkSurface, isPureBlack) {
        when {
            isPureBlack -> Color(0x9907090C)
            isDarkSurface -> Color(0x2E141C26)
            else -> Color(0xB8FFFFFF)
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .onVisibilityChanged(minFractionVisible = 0f) { visible ->
                isLayoutVisible = visible
            }
            .liquidGlassCard(
                shape = RoundedCornerShape(18.dp),
                backgroundColor = containerBg,
                elevation = 0.dp,
                isDark = isDarkSurface,
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        AnimatedContent(
            targetState = permissionState,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
            label = "visualizerPermissionTransition",
        ) { state ->
            when (state) {
                VisualizerPermissionState.MISSING -> {
                    val promptInteractionSource = remember { MutableInteractionSource() }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .pressScaleEffect(
                                targetScale = 0.97f,
                                interactionSource = promptInteractionSource,
                            )
                            .clickable(
                                interactionSource = promptInteractionSource,
                                indication = null,
                            ) {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.graphic_eq),
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.visualizer_enable_permission),
                            style = MaterialTheme.typography.labelMedium,
                            color = secondaryColor.copy(alpha = 0.82f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                VisualizerPermissionState.GRANTED -> {
                    AudioSpectrumVisualizer(
                        bandLevels = displayBands,
                        frameTick = frameTick,
                        isPlaying = isPlaying && !isCasting,
                        barColor = accentColor,
                        peakColor = if (isDarkSurface) Color.White else accentColor.copy(alpha = 0.95f),
                        secondaryColor = if (isDarkSurface) SargamAquaGlow else secondaryColor.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/**
 * Draw-phase-only real-time symmetric spectrum visualizer.
 * Reads [frameTick] strictly inside draw phase to guarantee zero recompositions per frame.
 */
@Composable
fun AudioSpectrumVisualizer(
    bandLevels: FloatArray,
    frameTick: LongState,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = SargamEmeraldAccent,
    peakColor: Color = Color.White,
    secondaryColor: Color = SargamAquaGlow,
) {
    val barCount = bandLevels.size
    val primaryColor = if (barColor != Color.Unspecified) barColor else MaterialTheme.colorScheme.primary

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .drawWithCache {
                val width = size.width
                val height = size.height
                val centerY = height * 0.5f

                val minBarHeightPx = 3.dp.toPx()
                val maxBarHeightPx = (height * 0.90f).coerceAtLeast(minBarHeightPx)
                val step = if (barCount > 0) width / barCount.toFloat() else width
                val barWidthPx = (step * 0.56f).coerceIn(2.dp.toPx(), 6.dp.toPx())
                val startOffsetX = (width - (step * barCount - (step - barWidthPx))) * 0.5f
                val cornerRadius = CornerRadius(barWidthPx * 0.5f, barWidthPx * 0.5f)
                val baselineAlpha = if (isPlaying) 0.22f else 0.14f

                val activeBrush = Brush.verticalGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.92f),
                        peakColor.copy(alpha = 0.96f),
                        secondaryColor.copy(alpha = 0.88f),
                        peakColor.copy(alpha = 0.96f),
                        primaryColor.copy(alpha = 0.92f),
                    ),
                )
                val idleBrush = Brush.verticalGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.34f),
                        primaryColor.copy(alpha = 0.22f),
                    ),
                )

                onDrawBehind {
                    // Subscribe draw invalidation solely to frameTick without triggering recomposition
                    frameTick.longValue

                    if (barCount <= 0 || width <= 0f || height <= 0f) return@onDrawBehind

                    // Subtle Aquamorphic center horizon line
                    drawLine(
                        color = primaryColor.copy(alpha = baselineAlpha),
                        start = Offset(0f, centerY),
                        end = Offset(width, centerY),
                        strokeWidth = 0.75.dp.toPx(),
                    )

                    for (i in 0 until barCount) {
                        val level = bandLevels[i].coerceIn(0f, 1f)
                        val barHeight = minBarHeightPx + (maxBarHeightPx - minBarHeightPx) * level
                        val topY = centerY - (barHeight * 0.5f)
                        val xPos = startOffsetX + i * step

                        if (level > 0.015f) {
                            // Soft ambient halo behind energized bars
                            if (level > 0.35f) {
                                val haloPad = barWidthPx * 0.35f
                                drawRoundRect(
                                    color = primaryColor.copy(alpha = (level - 0.35f) * 0.22f),
                                    topLeft = Offset(xPos - haloPad, topY - haloPad * 0.5f),
                                    size = Size(barWidthPx + haloPad * 2f, barHeight + haloPad),
                                    cornerRadius = CornerRadius((barWidthPx + haloPad * 2f) * 0.5f),
                                )
                            }

                            drawRoundRect(
                                brush = activeBrush,
                                topLeft = Offset(xPos, topY),
                                size = Size(barWidthPx, barHeight),
                                cornerRadius = cornerRadius,
                            )
                        } else {
                            drawRoundRect(
                                brush = idleBrush,
                                topLeft = Offset(xPos, topY),
                                size = Size(barWidthPx, barHeight),
                                cornerRadius = cornerRadius,
                            )
                        }
                    }
                }
            },
    )
}
