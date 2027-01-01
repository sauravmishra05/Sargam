/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.metrolist.music.ui.theme.SargamDeepNavyBg

/**
 * Animated translucent glowing background surface driven by active album art colors.
 * Adapts gradient overlay cleanly across Light, Dark, and Pure Black themes.
 */
@Composable
fun GlowingBlurBackdrop(
    thumbnailUrl: String?,
    modifier: Modifier = Modifier,
    blurRadius: Int = 48,
    overlayAlpha: Float = 0.65f,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f
    val isPureBlack = isDark && colorScheme.background == Color.Black

    val overlayBrush = remember(isDark, isPureBlack, overlayAlpha, colorScheme.background) {
        val topAlpha = (overlayAlpha - 0.2f).coerceIn(0f, 1f)
        val bottomAlpha = overlayAlpha.coerceIn(0f, 1f)
        val colors = when {
            isPureBlack -> listOf(
                Color.Black.copy(alpha = topAlpha),
                Color.Black.copy(alpha = (bottomAlpha + 0.15f).coerceAtMost(0.95f)),
            )
            isDark -> listOf(
                Color.Black.copy(alpha = topAlpha),
                SargamDeepNavyBg.copy(alpha = bottomAlpha),
            )
            else -> listOf(
                colorScheme.background.copy(alpha = (topAlpha + 0.15f).coerceAtMost(0.85f)),
                colorScheme.background.copy(alpha = (bottomAlpha + 0.20f).coerceAtMost(0.95f)),
            )
        }
        Brush.verticalGradient(colors = colors)
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (!thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(blurRadius.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(overlayBrush),
        )
    }
}
