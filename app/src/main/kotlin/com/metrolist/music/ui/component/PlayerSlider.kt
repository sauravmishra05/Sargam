/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * 
 * ColorOS 17 Luminous Flowing Timeline Progress Bar
 * (Tapered flowing luminous head with soft diffused bloom - NO circular knob or dot)
 */

package com.metrolist.music.ui.component

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSliderTrack(
    sliderState: SliderState,
    modifier: Modifier = Modifier,
    colors: SliderColors = SliderDefaults.colors(),
    trackHeight: Dp = 5.dp,
    isPlaying: Boolean = true
) {
    val activeColorState = rememberUpdatedState(colors.activeTrackColor)
    val inactiveColorState = rememberUpdatedState(colors.inactiveTrackColor)
    val isPlayingState = rememberUpdatedState(isPlaying)

    val pulseAlphaState = if (isPlaying) {
        val infiniteTransition = rememberInfiniteTransition(label = "glowPulse")
        infiniteTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulseAlpha"
        )
    } else {
        null
    }

    val progressPath = remember { Path() }
    val capPath = remember { Path() }

    Spacer(
        modifier
            .fillMaxWidth()
            .height(36.dp) // Clearance for soft diffused luminous light bloom
            .drawWithCache {
                val activeTrackColor = activeColorState.value
                val inactiveTrackColor = inactiveColorState.value
                val playing = isPlayingState.value

                val isRtl = layoutDirection == LayoutDirection.Rtl
                val sliderStartX = if (isRtl) size.width else 0f
                val sliderEndX = if (isRtl) 0f else size.width
                val trackSpan = abs(sliderEndX - sliderStartX)
                val centerY = size.height / 2f
                val unplayedStrokeWidth = 2.5.dp.toPx()
                val headLength = 18.dp.toPx()
                val lineHalfHeight = 1.8.dp.toPx() // ~3.6dp line thickness
                val bloomRadius = 28.dp.toPx()
                val maxBeamLength = 170.dp.toPx()

                val unplayedColor = inactiveTrackColor.copy(alpha = 0.22f)
                val capColor = Color.White.copy(alpha = 0.95f)
                val progressColors = if (isRtl) {
                    listOf(Color.White, activeTrackColor, activeTrackColor.copy(alpha = 0.85f))
                } else {
                    listOf(activeTrackColor.copy(alpha = 0.85f), activeTrackColor, Color.White)
                }

                var cachedFraction = Float.NaN
                var cachedPulseAlpha = Float.NaN
                var cachedBeamLength = 0f
                var cachedBeamLeft = 0f
                var cachedProgressBrush: Brush? = null
                var cachedBloomBrush: Brush? = null
                var cachedBeamBrush: Brush? = null

                onDrawBehind {
                    val valueRange = sliderState.valueRange
                    val activeRangeEnd = calcFraction(
                        valueRange.start,
                        valueRange.endInclusive,
                        sliderState.value.coerceIn(valueRange.start, valueRange.endInclusive)
                    )
                    val pulseAlpha = if (playing) (pulseAlphaState?.value ?: 0.50f) else 0.50f

                    // 1. Unplayed Track — Thin translucent soft grey rounded line (2.5dp)
                    drawLine(
                        color = unplayedColor,
                        start = Offset(sliderStartX, centerY),
                        end = Offset(sliderEndX, centerY),
                        strokeWidth = unplayedStrokeWidth,
                        cap = StrokeCap.Round
                    )

                    if (activeRangeEnd > 0f) {
                        val activeWidth = trackSpan * activeRangeEnd
                        val tipX = if (isRtl) sliderStartX - activeWidth else sliderStartX + activeWidth
                        val activeTipOffset = Offset(tipX, centerY)

                        if (activeRangeEnd != cachedFraction) {
                            cachedFraction = activeRangeEnd

                            // 3. Flowing Tapered Luminous Progress Path (───────────────▶)
                            val headBaseX = if (isRtl) {
                                (tipX + headLength).coerceAtMost(sliderStartX)
                            } else {
                                (tipX - headLength).coerceAtLeast(sliderStartX)
                            }

                            progressPath.rewind()
                            progressPath.moveTo(sliderStartX, centerY - lineHalfHeight)
                            progressPath.lineTo(headBaseX, centerY - lineHalfHeight)
                            progressPath.lineTo(tipX, centerY)
                            progressPath.lineTo(headBaseX, centerY + lineHalfHeight)
                            progressPath.lineTo(sliderStartX, centerY + lineHalfHeight)
                            progressPath.close()

                            // 4. Bright Luminous Flowing Cap Highlight at Tip
                            val capStartX = if (isRtl) tipX + (headLength * 0.6f) else tipX - (headLength * 0.6f)
                            capPath.rewind()
                            capPath.moveTo(capStartX, centerY - (lineHalfHeight * 1.2f))
                            capPath.lineTo(tipX, centerY)
                            capPath.lineTo(capStartX, centerY + (lineHalfHeight * 1.2f))
                            capPath.close()

                            cachedProgressBrush = if (abs(tipX - sliderStartX) > 0.5f) {
                                Brush.horizontalGradient(
                                    colors = progressColors,
                                    startX = sliderStartX,
                                    endX = tipX
                                )
                            } else {
                                null
                            }

                            cachedBeamLength = (activeWidth * 0.70f).coerceAtMost(maxBeamLength)
                            cachedBeamLeft = if (isRtl) tipX else tipX - cachedBeamLength
                            // Force pulse-dependent brushes to refresh for the new tip position
                            cachedPulseAlpha = Float.NaN
                        }

                        if (pulseAlpha != cachedPulseAlpha) {
                            cachedPulseAlpha = pulseAlpha
                            val bloomColor = activeTrackColor.copy(alpha = (pulseAlpha * 0.65f).coerceIn(0f, 1f))
                            val softBloomColor = activeTrackColor.copy(alpha = (pulseAlpha * 0.22f).coerceIn(0f, 1f))

                            cachedBloomBrush = Brush.radialGradient(
                                colors = listOf(bloomColor, softBloomColor, Color.Transparent),
                                center = activeTipOffset,
                                radius = bloomRadius
                            )

                            cachedBeamBrush = if (cachedBeamLength > 0.5f) {
                                val beamColors = if (isRtl) {
                                    listOf(bloomColor, softBloomColor, Color.Transparent)
                                } else {
                                    listOf(Color.Transparent, softBloomColor, bloomColor)
                                }
                                Brush.horizontalGradient(
                                    colors = beamColors,
                                    startX = if (isRtl) tipX else tipX - cachedBeamLength,
                                    endX = if (isRtl) tipX + cachedBeamLength else tipX
                                )
                            } else {
                                null
                            }
                        }

                        // 2. Soft Diffused Luminous Ambient Bloom around Flowing Tapered Head
                        cachedBloomBrush?.let { bloomBrush ->
                            drawCircle(
                                brush = bloomBrush,
                                center = activeTipOffset,
                                radius = bloomRadius
                            )
                        }

                        // Trailing horizontal light beam along played line
                        cachedBeamBrush?.let { beamBrush ->
                            drawRoundRect(
                                brush = beamBrush,
                                topLeft = Offset(cachedBeamLeft, centerY - (bloomRadius * 0.5f)),
                                size = Size(cachedBeamLength, bloomRadius),
                                cornerRadius = CornerRadius(bloomRadius / 2f, bloomRadius / 2f)
                            )
                        }

                        // Draw solid luminous progress path with gradient
                        cachedProgressBrush?.let { progressBrush ->
                            drawPath(
                                path = progressPath,
                                brush = progressBrush
                            )
                        }

                        // Draw bright cap highlight at tip
                        drawPath(
                            path = capPath,
                            color = capColor
                        )
                    }
                }
            }
    )
}

private fun calcFraction(a: Float, b: Float, pos: Float) =
    (if (b - a == 0f) 0f else (pos - a) / (b - a)).coerceIn(0f, 1f)
