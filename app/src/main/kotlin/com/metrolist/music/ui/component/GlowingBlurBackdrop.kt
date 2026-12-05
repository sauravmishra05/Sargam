/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.metrolist.music.ui.theme.SargamDeepNavyBg

/**
 * Animated translucent glowing background surface driven by active album art colors.
 */
@Composable
fun GlowingBlurBackdrop(
    thumbnailUrl: String?,
    modifier: Modifier = Modifier,
    blurRadius: Int = 48,
    overlayAlpha: Float = 0.65f
) {
    Box(modifier = modifier.fillMaxSize()) {
        if (!thumbnailUrl.isNullOrBlank()) {
            AsyncImage(
                model = thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(blurRadius.dp)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = overlayAlpha - 0.2f),
                            SargamDeepNavyBg.copy(alpha = overlayAlpha)
                        )
                    )
                )
        )
    }
}
