/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.music.R
import com.metrolist.music.constants.ThumbnailCornerRadius
import kotlinx.coroutines.delay
import kotlin.random.Random

@Composable
fun PlayingIndicator(
    color: Color,
    modifier: Modifier = Modifier,
    bars: Int = 3,
    barWidth: Dp = 4.dp,
    cornerRadius: Dp = ThumbnailCornerRadius,
    isPlaying: Boolean = true,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isVisible by remember { mutableStateOf(true) }

    val barHeights = remember(bars) { FloatArray(bars) { 0.1f } }
    val startHeights = remember(bars) { FloatArray(bars) { 0.1f } }
    val targetHeights = remember(bars) { FloatArray(bars) { 0.1f } }
    val elapsedNs = remember(bars) { LongArray(bars) }
    val holdRemainingNs = remember(bars) { LongArray(bars) }
    val frameTick = remember { mutableLongStateOf(0L) }

    LaunchedEffect(isPlaying, isVisible, lifecycleOwner, bars) {
        if (!isPlaying || !isVisible || bars <= 0) return@LaunchedEffect

        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(300)
            val animDurationNs = 320_000_000L
            val holdDurationNs = 50_000_000L

            for (i in 0 until bars) {
                if (targetHeights[i] == startHeights[i]) {
                    startHeights[i] = barHeights[i]
                    targetHeights[i] = Random.nextFloat() * 0.9f + 0.1f
                    elapsedNs[i] = 0L
                    holdRemainingNs[i] = 0L
                }
            }

            var lastFrameNs = 0L
            while (true) {
                withFrameNanos { frameTimeNs ->
                    if (lastFrameNs == 0L) {
                        lastFrameNs = frameTimeNs
                        return@withFrameNanos
                    }
                    val dt = (frameTimeNs - lastFrameNs).coerceIn(0L, 64_000_000L)
                    lastFrameNs = frameTimeNs

                    for (i in 0 until bars) {
                        if (holdRemainingNs[i] > 0L) {
                            holdRemainingNs[i] -= dt
                            if (holdRemainingNs[i] <= 0L) {
                                startHeights[i] = barHeights[i]
                                targetHeights[i] = Random.nextFloat() * 0.9f + 0.1f
                                elapsedNs[i] = 0L
                            }
                        } else {
                            elapsedNs[i] += dt
                            val fraction = (elapsedNs[i].toFloat() / animDurationNs).coerceIn(0f, 1f)
                            val eased = FastOutSlowInEasing.transform(fraction)
                            barHeights[i] = startHeights[i] + (targetHeights[i] - startHeights[i]) * eased
                            if (fraction >= 1f) {
                                barHeights[i] = targetHeights[i]
                                holdRemainingNs[i] = holdDurationNs
                            }
                        }
                    }
                    frameTick.longValue++
                }
            }
        }
    }

    val barSpacing = 6.dp
    val totalWidth = barWidth * bars + barSpacing * (bars - 1).coerceAtLeast(0)

    Spacer(
        modifier = modifier
            .width(totalWidth)
            .onVisibilityChanged(minFractionVisible = 0f) { visible ->
                isVisible = visible
            }
            .drawBehind {
                // Read frameTick inside draw phase so animation never triggers recomposition
                frameTick.longValue
                if (bars <= 0 || size.height <= 0f) return@drawBehind

                val barWidthPx = barWidth.toPx()
                val spacingPx = barSpacing.toPx()
                val cr = CornerRadius(cornerRadius.toPx())

                for (i in 0 until bars) {
                    val fraction = barHeights[i].coerceIn(0.1f, 1f)
                    val barHeight = fraction * size.height
                    val x = i * (barWidthPx + spacingPx)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x = x, y = size.height - barHeight),
                        size = Size(width = barWidthPx, height = barHeight),
                        cornerRadius = cr,
                    )
                }
            },
    )
}

@Composable
fun PlayingIndicatorBox(
    modifier: Modifier = Modifier,
    isActive: Boolean,
    playWhenReady: Boolean,
    color: Color = Color.White,
) {
    AnimatedVisibility(
        visible = isActive,
        enter = fadeIn(tween(500)),
        exit = fadeOut(tween(500)),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier,
        ) {
            if (playWhenReady) {
                PlayingIndicator(
                    color = color,
                    isPlaying = isActive,
                    modifier = Modifier.height(24.dp),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.play),
                    contentDescription = null,
                    tint = color,
                )
            }
        }
    }
}
