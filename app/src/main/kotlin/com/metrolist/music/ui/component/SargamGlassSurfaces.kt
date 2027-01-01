/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.liquidGlassCard

/**
 * Shared translucent Liquid Glass container for dialogs across Light, Dark, and Pure Black themes.
 */
@Composable
fun SargamGlassDialogSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    elevation: Dp = 12.dp,
    backgroundColor: Color? = null,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f
    val isPureBlack = isDark && colorScheme.background == Color.Black

    val resolvedBg = remember(isDark, isPureBlack, backgroundColor) {
        backgroundColor ?: when {
            isPureBlack -> Color(0xF2090C10)
            isDark -> Color(0xE2161E28)
            else -> Color(0xF2FFFFFF)
        }
    }

    Surface(
        modifier = modifier
            .widthIn(max = 560.dp)
            .liquidGlassCard(
                shape = shape,
                backgroundColor = resolvedBg,
                elevation = elevation,
                isDark = isDark,
            ),
        shape = shape,
        color = Color.Transparent,
        contentColor = contentColor,
        tonalElevation = 0.dp,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

/**
 * Shared Liquid Glass defaults for modal bottom sheets and sheet drag handles.
 */
object SargamGlassSheetDefaults {
    val SheetShape: RoundedCornerShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    @Composable
    fun containerColor(
        isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
        isPureBlack: Boolean = isDark && MaterialTheme.colorScheme.background == Color.Black,
    ): Color =
        remember(isDark, isPureBlack) {
            when {
                isPureBlack -> Color(0xF507090D)
                isDark -> Color(0xEB111822)
                else -> Color(0xF4FFFFFF)
            }
        }

    @Composable
    fun topRimBorderBrush(
        isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
        isPureBlack: Boolean = isDark && MaterialTheme.colorScheme.background == Color.Black,
        accentColor: Color = if (isDark) SargamEmeraldAccent else MaterialTheme.colorScheme.primary,
    ): Brush =
        remember(isDark, isPureBlack, accentColor) {
            val topHighlight = when {
                isPureBlack -> Color(0x2EFFFFFF)
                isDark -> Color(0x38FFFFFF)
                else -> Color.White.copy(alpha = 0.92f)
            }
            val midStop = accentColor.copy(alpha = if (isDark) 0.14f else 0.10f)
            Brush.verticalGradient(colors = listOf(topHighlight, midStop, Color.Transparent))
        }

    @Composable
    fun DragHandle(
        modifier: Modifier = Modifier,
    ) {
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val handleColor = if (isDark) {
            Color.White.copy(alpha = 0.34f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f)
        }
        Box(
            modifier = modifier
                .padding(vertical = 12.dp)
                .size(width = 40.dp, height = 4.dp)
                .clip(CircleShape)
                .background(handleColor),
        )
    }
}

/**
 * Lightweight Liquid Glass top-rim border and clipping for bottom sheets without blur overdraw.
 */
@Composable
fun Modifier.sargamGlassSheetSurface(
    shape: Shape = SargamGlassSheetDefaults.SheetShape,
): Modifier {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f
    val isPureBlack = isDark && colorScheme.background == Color.Black
    return this
        .clip(shape)
        .border(
            width = 1.dp,
            brush = SargamGlassSheetDefaults.topRimBorderBrush(
                isDark = isDark,
                isPureBlack = isPureBlack,
            ),
            shape = shape,
        )
}
