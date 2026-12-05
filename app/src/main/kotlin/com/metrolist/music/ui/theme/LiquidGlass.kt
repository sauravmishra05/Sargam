/**
 * Sargam Music Player
 * ColorOS 17-inspired Luminous Liquid Glass UI & Design System
 */

package com.metrolist.music.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Sargam Brand Emerald/Aqua Accent Colors
 */
val SargamEmeraldAccent = Color(0xFF00E6A8)
val SargamAquaGlow = Color(0xFF00B4D8)
val SargamDeepNavyBg = Color(0xFF070A0F)

private val PressScaleSpringSpec = spring<Float>(
    dampingRatio = 0.65f,
    stiffness = 500f,
)

private val AmbientColorTweenSpec = tween<Color>(
    durationMillis = 850,
    easing = FastOutSlowInEasing,
)

/**
 * Press Scale Effect Modifier for tactile spring feedback on buttons & cards.
 * Pass an external [interactionSource] shared with clickable / Material components so
 * press and release states stay synchronized without extra recompositions.
 */
@Composable
fun Modifier.pressScaleEffect(
    enabled: Boolean = true,
    targetScale: Float = 0.95f,
    interactionSource: MutableInteractionSource? = null,
    onClick: (() -> Unit)? = null,
): Modifier {
    val resolvedInteractionSource = remember(interactionSource) {
        interactionSource ?: MutableInteractionSource()
    }
    val isPressed by resolvedInteractionSource.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (isPressed && enabled) targetScale else 1f,
        animationSpec = PressScaleSpringSpec,
        label = "pressScale",
    )

    return this
        .graphicsLayer {
            val scale = scaleState.value
            scaleX = scale
            scaleY = scale
        }
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = resolvedInteractionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = onClick,
                )
            } else {
                Modifier
            },
        )
}

/**
 * Luminous Liquid Glass Modifier for Cards, Sheets, and Surfaces.
 * Automatically adapts to Light, Dark, and Pure Black Material themes.
 */
@Composable
fun Modifier.liquidGlassCard(
    shape: Shape = RoundedCornerShape(22.dp),
    backgroundColor: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
    elevation: Dp = 6.dp,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
): Modifier {
    val colorScheme = MaterialTheme.colorScheme
    val isPureBlack = isDark && colorScheme.background == Color.Black

    val resolvedBg = remember(isDark, isPureBlack, backgroundColor) {
        backgroundColor ?: when {
            isPureBlack -> Color(0x2412161C)
            isDark -> Color(0x2E1D2531)
            else -> Color(0xD8FFFFFF)
        }
    }

    val borderBrush = remember(
        isDark,
        isPureBlack,
        borderColor,
        colorScheme.primary,
        colorScheme.outlineVariant,
    ) {
        val topHighlight = borderColor ?: when {
            isPureBlack -> Color(0x2EFFFFFF)
            isDark -> Color(0x3BFFFFFF)
            else -> Color.White.copy(alpha = 0.92f)
        }
        val midStop = borderColor?.copy(alpha = 0.15f) ?: when {
            isDark -> Color(0x0CFFFFFF)
            else -> colorScheme.outlineVariant.copy(alpha = 0.35f)
        }
        val bottomEdge = borderColor ?: when {
            isPureBlack -> SargamEmeraldAccent.copy(alpha = 0.22f)
            isDark -> SargamEmeraldAccent.copy(alpha = 0.28f)
            else -> colorScheme.primary.copy(alpha = 0.22f)
        }
        Brush.linearGradient(colors = listOf(topHighlight, midStop, bottomEdge))
    }

    val ambientShadow = if (isDark) Color(0x50000000) else Color(0x18000000)
    val spotShadow = if (isDark) SargamEmeraldAccent.copy(alpha = 0.18f) else Color(0x22000000)

    return this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = shape,
                    clip = false,
                    ambientColor = ambientShadow,
                    spotColor = spotShadow,
                )
            } else {
                Modifier
            },
        )
        .clip(shape)
        .background(color = resolvedBg, shape = shape)
        .border(width = borderWidth, brush = borderBrush, shape = shape)
}

/**
 * Liquid Glass Pill shape modifier for floating docks, mini-players, and controls.
 * Automatically adapts to Light, Dark, and Pure Black Material themes.
 */
@Composable
fun Modifier.liquidGlassPill(
    backgroundColor: Color? = null,
    accentGlow: Color = SargamEmeraldAccent,
    elevation: Dp = 10.dp,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
): Modifier {
    val colorScheme = MaterialTheme.colorScheme
    val isPureBlack = isDark && colorScheme.background == Color.Black

    val bgBrush = remember(isDark, isPureBlack, backgroundColor) {
        val topColor = backgroundColor ?: when {
            isPureBlack -> Color(0xD8080A0D)
            isDark -> Color(0x38222C38)
            else -> Color(0xE8FFFFFF)
        }
        val bottomColor = when {
            backgroundColor == Color.Black -> Color.Black
            backgroundColor != null -> backgroundColor.copy(alpha = (backgroundColor.alpha * 0.88f).coerceAtLeast(0.75f))
            isPureBlack -> Color(0xE6040507)
            isDark -> Color(0x28161E28)
            else -> Color(0xCCFFFFFF)
        }
        Brush.verticalGradient(colors = listOf(topColor, bottomColor))
    }

    val borderBrush = remember(isDark, isPureBlack, accentGlow) {
        val topRim = if (isDark) Color(0x50FFFFFF) else Color.White.copy(alpha = 0.95f)
        val midRim = accentGlow.copy(alpha = if (isDark) 0.30f else 0.32f)
        val bottomRim = if (isDark) Color(0x12FFFFFF) else Color(0x1C000000)
        Brush.verticalGradient(colors = listOf(topRim, midRim, bottomRim))
    }

    val ambientShadow = if (isDark) Color(0x70000000) else Color(0x20000000)
    val spotShadow = accentGlow.copy(alpha = if (isDark) 0.35f else 0.24f)

    return this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = CircleShape,
                    clip = false,
                    spotColor = spotShadow,
                    ambientColor = ambientShadow,
                )
            } else {
                Modifier
            },
        )
        .clip(CircleShape)
        .background(brush = bgBrush)
        .border(width = 1.dp, brush = borderBrush, shape = CircleShape)
}

/**
 * Liquid Glass Bar modifier for Top Bars and Navigation Surfaces.
 */
@Composable
fun Modifier.liquidGlassBar(
    shape: Shape = RoundedCornerShape(0.dp),
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
): Modifier {
    val isPureBlack = isDark && MaterialTheme.colorScheme.background == Color.Black

    val bgBrush = remember(isDark, isPureBlack) {
        Brush.verticalGradient(
            colors = when {
                isPureBlack -> listOf(Color(0xE6000000), Color(0xCC000000))
                isDark -> listOf(Color(0x55070A0F), Color(0x25070A0F))
                else -> listOf(Color(0xE8FFFFFF), Color(0xC8FFFFFF))
            },
        )
    }

    val borderBrush = remember(isDark) {
        Brush.verticalGradient(
            colors = if (isDark) {
                listOf(Color(0x28FFFFFF), Color(0x08FFFFFF))
            } else {
                listOf(Color.White.copy(alpha = 0.85f), Color(0x18000000))
            },
        )
    }

    return this
        .clip(shape)
        .background(brush = bgBrush)
        .border(width = 0.5.dp, brush = borderBrush, shape = shape)
}

/**
 * Luminous Ambient Background Wrapper Component.
 * Renders a theme-aware background with smooth, draw-phase ambient color transitions
 * and zero recompositions of child content.
 */
@Composable
fun LuminousAmbientBackground(
    modifier: Modifier = Modifier,
    ambientColor: Color = SargamEmeraldAccent,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    pureBlack: Boolean = isDark && MaterialTheme.colorScheme.background == Color.Black,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        LuminousAmbientLayer(
            ambientColor = ambientColor,
            isDark = isDark,
            pureBlack = pureBlack,
        )
        content()
    }
}

@Composable
private fun LuminousAmbientLayer(
    ambientColor: Color,
    isDark: Boolean,
    pureBlack: Boolean,
) {
    val targetBase = when {
        pureBlack && isDark -> Color.Black
        isDark -> SargamDeepNavyBg
        else -> MaterialTheme.colorScheme.background
    }
    val baseColorState = animateColorAsState(
        targetValue = targetBase,
        animationSpec = AmbientColorTweenSpec,
        label = "ambientBaseColor",
    )
    val primaryGlowState = animateColorAsState(
        targetValue = ambientColor,
        animationSpec = AmbientColorTweenSpec,
        label = "ambientPrimaryGlow",
    )
    val secondaryGlowTarget = remember(ambientColor, isDark) {
        if (isDark) SargamAquaGlow else ambientColor
    }
    val secondaryGlowState = animateColorAsState(
        targetValue = secondaryGlowTarget,
        animationSpec = AmbientColorTweenSpec,
        label = "ambientSecondaryGlow",
    )

    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(color = baseColorState.value)

                if (pureBlack && isDark) {
                    return@drawBehind
                }

                val width = size.width
                val height = size.height
                val primaryAlpha = if (isDark) 0.20f else 0.10f
                val secondaryAlpha = if (isDark) 0.13f else 0.06f

                val topRightCenter = Offset(width * 0.85f, height * 0.12f)
                val topRightRadius = width * 0.85f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primaryGlowState.value.copy(alpha = primaryAlpha), Color.Transparent),
                        center = topRightCenter,
                        radius = topRightRadius,
                    ),
                    center = topRightCenter,
                    radius = topRightRadius,
                )

                val bottomLeftCenter = Offset(width * 0.15f, height * 0.82f)
                val bottomLeftRadius = width * 0.9f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(secondaryGlowState.value.copy(alpha = secondaryAlpha), Color.Transparent),
                        center = bottomLeftCenter,
                        radius = bottomLeftRadius,
                    ),
                    center = bottomLeftCenter,
                    radius = bottomLeftRadius,
                )
            },
    )
}
