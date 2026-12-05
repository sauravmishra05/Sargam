/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.liquidGlassPill
import com.metrolist.music.ui.theme.pressScaleEffect
import com.metrolist.music.ui.utils.isScrollingUp

private val FabEasing = CubicBezierEasing(0.16f, 1.0f, 0.30f, 1.0f)

private val FabEnterTransition =
    slideInVertically(tween(260, easing = FabEasing)) { it } +
        scaleIn(tween(240, easing = FabEasing), initialScale = 0.88f) +
        fadeIn(tween(180))

private val FabExitTransition =
    slideOutVertically(tween(200, easing = FabEasing)) { it } +
        scaleOut(tween(180, easing = FabEasing), targetScale = 0.88f) +
        fadeOut(tween(140))

@Composable
fun BoxScope.HideOnScrollFAB(
    visible: Boolean = true,
    lazyListState: LazyListState,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    onRecognitionClick: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = visible && lazyListState.isScrollingUp(),
        enter = FabEnterTransition,
        exit = FabExitTransition,
        modifier =
        Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            ),
    ) {
        FloatingGlassFabGroup(
            icon = icon,
            onClick = onClick,
            onRecognitionClick = onRecognitionClick,
        )
    }
}

@Composable
fun BoxScope.HideOnScrollFAB(
    visible: Boolean = true,
    lazyListState: LazyGridState,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    onRecognitionClick: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = visible && lazyListState.isScrollingUp(),
        enter = FabEnterTransition,
        exit = FabExitTransition,
        modifier =
        Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            ),
    ) {
        FloatingGlassFabGroup(
            icon = icon,
            onClick = onClick,
            onRecognitionClick = onRecognitionClick,
        )
    }
}

@Composable
fun BoxScope.HideOnScrollFAB(
    visible: Boolean = true,
    scrollState: ScrollState,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    onRecognitionClick: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = visible && scrollState.isScrollingUp(),
        enter = FabEnterTransition,
        exit = FabExitTransition,
        modifier =
        Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            ),
    ) {
        FloatingGlassFabGroup(
            icon = icon,
            onClick = onClick,
            onRecognitionClick = onRecognitionClick,
        )
    }
}

@Composable
private fun FloatingGlassFabGroup(
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    onRecognitionClick: (() -> Unit)?,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accentColor = if (isDark) SargamEmeraldAccent else MaterialTheme.colorScheme.primary

    // Finite glass rim sheen that settles smoothly whenever the FAB enters composition
    val entrySheen = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        entrySheen.snapTo(0f)
        entrySheen.animateTo(1f, tween(durationMillis = 650, easing = FabEasing))
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(16.dp),
    ) {
        if (onRecognitionClick != null) {
            val micInteractionSource = remember { MutableInteractionSource() }
            val isMicPressed by micInteractionSource.collectIsPressedAsState()

            SmallFloatingActionButton(
                onClick = onRecognitionClick,
                containerColor = Color.Transparent,
                contentColor = accentColor,
                shape = CircleShape,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 0.dp,
                    pressedElevation = 0.dp,
                    focusedElevation = 0.dp,
                    hoveredElevation = 0.dp,
                ),
                interactionSource = micInteractionSource,
                modifier = Modifier
                    .size(44.dp)
                    .pressScaleEffect(
                        targetScale = 0.92f,
                        interactionSource = micInteractionSource,
                    )
                    .liquidGlassPill(accentGlow = accentColor, isDark = isDark)
                    .drawWithContent {
                        drawContent()
                        drawGlassFabRimGlow(
                            accentColor = accentColor,
                            isPressed = isMicPressed,
                            sheenProgress = entrySheen.value,
                        )
                    },
            ) {
                Icon(
                    painter = painterResource(R.drawable.mic),
                    contentDescription = stringResource(R.string.recognize_music),
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        val mainInteractionSource = remember { MutableInteractionSource() }
        val isMainPressed by mainInteractionSource.collectIsPressedAsState()

        FloatingActionButton(
            onClick = onClick,
            containerColor = Color.Transparent,
            contentColor = accentColor,
            shape = CircleShape,
            elevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = 0.dp,
                pressedElevation = 0.dp,
                focusedElevation = 0.dp,
                hoveredElevation = 0.dp,
            ),
            interactionSource = mainInteractionSource,
            modifier = Modifier
                .pressScaleEffect(
                    targetScale = 0.92f,
                    interactionSource = mainInteractionSource,
                )
                .liquidGlassPill(accentGlow = accentColor, isDark = isDark)
                .drawWithContent {
                    drawContent()
                    drawGlassFabRimGlow(
                        accentColor = accentColor,
                        isPressed = isMainPressed,
                        sheenProgress = entrySheen.value,
                    )
                },
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.drawGlassFabRimGlow(
    accentColor: Color,
    isPressed: Boolean,
    sheenProgress: Float,
) {
    val sheenEnvelope = if (sheenProgress < 1f) kotlin.math.sin(sheenProgress * Math.PI).toFloat() else 0f
    val rimAlpha = (if (isPressed) 0.48f else 0.14f) + sheenEnvelope * 0.28f
    if (rimAlpha <= 0.01f) return

    val sweepOffset = -size.width * 0.4f + size.width * 1.8f * sheenProgress
    val strokePx = 1.25.dp.toPx()
    drawCircle(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = rimAlpha * 0.8f),
                accentColor.copy(alpha = rimAlpha),
                Color.Transparent,
            ),
            start = Offset(sweepOffset - size.width * 0.5f, 0f),
            end = Offset(sweepOffset + size.width * 0.5f, size.height),
        ),
        radius = (size.minDimension - strokePx) * 0.5f,
        style = Stroke(width = strokePx),
    )
}
