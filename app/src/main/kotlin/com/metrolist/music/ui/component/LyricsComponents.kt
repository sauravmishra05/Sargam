/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.widget.Toast
import timber.log.Timber
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.util.Locale
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.music.R
import com.metrolist.music.lyrics.LyricsTranslationHelper
import com.metrolist.music.models.MediaMetadata
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.luminance
import com.metrolist.music.ui.screens.settings.LyricsPosition
import com.metrolist.music.ui.theme.liquidGlassCard
import com.metrolist.music.ui.theme.pressScaleEffect
import com.metrolist.music.utils.ComposeToImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LyricsTranslationHeader(
    status: LyricsTranslationHelper.TranslationStatus,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = status !is LyricsTranslationHelper.TranslationStatus.Idle,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        when (status) {
            is LyricsTranslationHelper.TranslationStatus.Translating -> {
                TranslationCard(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = stringResource(R.string.ai_translating_lyrics),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            is LyricsTranslationHelper.TranslationStatus.Error -> {
                TranslationCard(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Icon(
                        painter = painterResource(R.drawable.error),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = status.message,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            is LyricsTranslationHelper.TranslationStatus.Success -> {
                TranslationCard(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                ) {
                    Icon(
                        painter = painterResource(R.drawable.check),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.ai_lyrics_translated),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            else -> {}
        }
    }
}

@Composable
private fun TranslationCard(
    containerColor: Color,
    contentColor: Color,
    content: @Composable RowScope.() -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Row(
        modifier = Modifier
            .liquidGlassCard(
                shape = RoundedCornerShape(18.dp),
                backgroundColor = containerColor.copy(alpha = if (isDark) 0.85f else 0.92f),
                elevation = 0.dp,
                isDark = isDark,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

internal const val LYRICS_QUICK_OFFSET_STEP_MS = 500
internal const val LYRICS_OFFSET_MIN_MS = -3000
internal const val LYRICS_OFFSET_MAX_MS = 3000

@Composable
internal fun LyricsQuickOffsetPill(
    lyricsOffsetMs: Int,
    onOffsetChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val haptic = LocalHapticFeedback.current
    val pillShape = CircleShape
    val offsetLabel = remember(lyricsOffsetMs) {
        val seconds = lyricsOffsetMs / 1000.0
        val sign = if (lyricsOffsetMs > 0) "+" else ""
        String.format(Locale.US, "%s%.1fs", sign, seconds)
    }

    val minusCd = stringResource(R.string.lyrics_offset_decrease)
    val plusCd = stringResource(R.string.lyrics_offset_increase)
    val resetCd = stringResource(R.string.lyrics_offset_reset)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .liquidGlassCard(shape = pillShape, elevation = 0.dp, isDark = isDark)
            .clip(pillShape)
            .padding(horizontal = 4.dp),
    ) {
        val minusInteraction = remember { MutableInteractionSource() }
        val resetInteraction = remember { MutableInteractionSource() }
        val plusInteraction = remember { MutableInteractionSource() }

        val canDecrease = lyricsOffsetMs > LYRICS_OFFSET_MIN_MS
        val canIncrease = lyricsOffsetMs < LYRICS_OFFSET_MAX_MS

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 56.dp, height = 48.dp)
                .clip(CircleShape)
                .pressScaleEffect(enabled = canDecrease, targetScale = 0.92f, interactionSource = minusInteraction)
                .clickable(
                    enabled = canDecrease,
                    interactionSource = minusInteraction,
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOffsetChange((lyricsOffsetMs - LYRICS_QUICK_OFFSET_STEP_MS).coerceIn(LYRICS_OFFSET_MIN_MS, LYRICS_OFFSET_MAX_MS))
                    },
                )
                .semantics { contentDescription = minusCd },
        ) {
            Text(
                text = stringResource(R.string.lyrics_offset_short_minus),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (canDecrease) 0.9f else 0.35f),
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .pressScaleEffect(enabled = lyricsOffsetMs != 0, targetScale = 0.94f, interactionSource = resetInteraction)
                .clickable(
                    enabled = lyricsOffsetMs != 0,
                    interactionSource = resetInteraction,
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOffsetChange(0)
                    },
                )
                .padding(horizontal = 8.dp)
                .semantics { contentDescription = resetCd },
        ) {
            Text(
                text = offsetLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (lyricsOffsetMs != 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 56.dp, height = 48.dp)
                .clip(CircleShape)
                .pressScaleEffect(enabled = canIncrease, targetScale = 0.92f, interactionSource = plusInteraction)
                .clickable(
                    enabled = canIncrease,
                    interactionSource = plusInteraction,
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOffsetChange((lyricsOffsetMs + LYRICS_QUICK_OFFSET_STEP_MS).coerceIn(LYRICS_OFFSET_MIN_MS, LYRICS_OFFSET_MAX_MS))
                    },
                )
                .semantics { contentDescription = plusCd },
        ) {
            Text(
                text = stringResource(R.string.lyrics_offset_short_plus),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (canIncrease) 0.9f else 0.35f),
            )
        }
    }
}

@Composable
internal fun LyricsUnsyncedPacePill(
    isEnabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val label = stringResource(if (isEnabled) R.string.lyrics_auto_pace_on else R.string.lyrics_auto_pace_off)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .liquidGlassCard(shape = CircleShape, elevation = 0.dp, isDark = isDark)
            .clip(CircleShape)
            .pressScaleEffect(targetScale = 0.94f, interactionSource = interaction)
            .clickable(
                interactionSource = interaction,
                role = Role.Switch,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle()
                },
            )
            .padding(horizontal = 16.dp),
    ) {
        Icon(
            painter = painterResource(if (isEnabled) R.drawable.sync else R.drawable.pause),
            contentDescription = null,
            tint = if (isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (isEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
        )
    }
}

@Composable
internal fun LyricsActionOverlay(
    isAutoScrollEnabled: Boolean,
    isSynced: Boolean,
    isSelectionModeActive: Boolean,
    anySelected: Boolean,
    onSyncClick: () -> Unit,
    onCancelSelection: () -> Unit,
    onShareSelection: () -> Unit,
    modifier: Modifier = Modifier,
    lyricsOffsetMs: Int? = null,
    onLyricsOffsetChange: ((Int) -> Unit)? = null,
    showUnsyncedPaceToggle: Boolean = false,
    isUnsyncedPaceEnabled: Boolean = false,
    onToggleUnsyncedPace: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(
            visible = !isAutoScrollEnabled && isSynced && !isSelectionModeActive,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            val syncInteraction = remember { MutableInteractionSource() }
            FilledTonalButton(
                onClick = onSyncClick,
                interactionSource = syncInteraction,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .pressScaleEffect(targetScale = 0.94f, interactionSource = syncInteraction),
            ) {
                Icon(painterResource(R.drawable.sync), stringResource(R.string.auto_scroll), Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.auto_scroll))
            }
        }

        AnimatedVisibility(
            visible = isSynced && !isSelectionModeActive && lyricsOffsetMs != null && onLyricsOffsetChange != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            if (lyricsOffsetMs != null && onLyricsOffsetChange != null) {
                LyricsQuickOffsetPill(
                    lyricsOffsetMs = lyricsOffsetMs,
                    onOffsetChange = onLyricsOffsetChange,
                )
            }
        }

        AnimatedVisibility(
            visible = !isSynced && !isSelectionModeActive && showUnsyncedPaceToggle && onToggleUnsyncedPace != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            if (onToggleUnsyncedPace != null) {
                LyricsUnsyncedPacePill(
                    isEnabled = isUnsyncedPaceEnabled,
                    onToggle = onToggleUnsyncedPace,
                )
            }
        }
        
        AnimatedVisibility(
            visible = isSelectionModeActive,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val cancelInteraction = remember { MutableInteractionSource() }
                val shareInteraction = remember { MutableInteractionSource() }
                FilledTonalButton(
                    onClick = onCancelSelection,
                    interactionSource = cancelInteraction,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScaleEffect(targetScale = 0.94f, interactionSource = cancelInteraction),
                ) {
                    Icon(painterResource(R.drawable.close), stringResource(R.string.cancel), Modifier.size(20.dp))
                }
                FilledTonalButton(
                    onClick = onShareSelection,
                    enabled = anySelected,
                    interactionSource = shareInteraction,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScaleEffect(
                            enabled = anySelected,
                            targetScale = 0.94f,
                            interactionSource = shareInteraction,
                        ),
                ) {
                    Icon(painterResource(R.drawable.share), stringResource(R.string.share_selected), Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.share))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsShareDialog(
    txt: String,
    title: String,
    arts: String,
    songId: String,
    onDismiss: () -> Unit,
    onShareAsImage: () -> Unit,
    onShareAsStoryCard: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val shareLyricsTitle = stringResource(R.string.share_lyrics)
    BasicAlertDialog(onDismissRequest = onDismiss) {
        SargamGlassDialogSurface(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth(),
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(
                    text = shareLyricsTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(16.dp))
                
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            val intent = Intent().apply {
                                action = Intent.ACTION_SEND
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "\"$txt\"\n\n$title - $arts\nhttps://music.youtube.com/watch?v=$songId")
                            }
                            context.startActivity(Intent.createChooser(intent, shareLyricsTitle))
                            onDismiss()
                        }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(painterResource(R.drawable.share), null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.share_as_text), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                }
                
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            onShareAsImage()
                        }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(painterResource(R.drawable.share), null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.share_as_image), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                }

                if (onShareAsStoryCard != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                onShareAsStoryCard()
                            }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(painterResource(R.drawable.palette), null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(stringResource(R.string.share_story_card), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                text = stringResource(R.string.share_story_card_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.cancel),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsColorPickerDialog(
    txt: String,
    title: String,
    arts: String,
    thumbnailUrl: String?,
    lyricsTextPosition: LyricsPosition,
    onDismiss: () -> Unit,
    onShare: (backgroundColor: Color, textColor: Color, secondaryTextColor: Color, style: LyricsBackgroundStyle) -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    
    val pal = remember { mutableStateListOf<Color>() }
    var bgStyle by remember { mutableStateOf(LyricsBackgroundStyle.SOLID) }
    var previewBackgroundColor by remember { mutableStateOf(Color(0xFF242424)) }
    var previewTextColor by remember { mutableStateOf(Color.White) }
    var previewSecondaryTextColor by remember { mutableStateOf(Color.White.copy(alpha = 0.7f)) }
    
    val align = when (lyricsTextPosition) {
        LyricsPosition.LEFT -> TextAlign.Left
        LyricsPosition.CENTER -> TextAlign.Center
        else -> TextAlign.Right
    }
    
    LaunchedEffect(thumbnailUrl) {
        if (thumbnailUrl != null) {
            withContext(Dispatchers.IO) {
                try {
                    val res = ImageLoader(context).execute(ImageRequest.Builder(context).data(thumbnailUrl).allowHardware(false).build())
                    val bmp = res.image?.toBitmap()
                    if (bmp != null) {
                        val swatches = Palette.from(bmp).generate().swatches.sortedByDescending { it.population }
                        pal.clear()
                        pal.addAll(swatches.map { Color(it.rgb) }.filter { 
                            val hsv = FloatArray(3)
                            android.graphics.Color.colorToHSV(it.toArgb(), hsv)
                            hsv[1] > 0.2f
                        }.take(5))
                    }
                } catch (e: Exception) {
                    Timber.e(e, "Failed to extract palette colors")
                }
            }
        }
    }

    BasicAlertDialog(onDismissRequest = onDismiss) {
        SargamGlassDialogSurface(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(20.dp)
            ) {
                Text(stringResource(R.string.customize_colors), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                
                Text(stringResource(R.string.player_background_style), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                    LyricsBackgroundStyle.entries.forEach { style ->
                        val label = when(style) {
                            LyricsBackgroundStyle.SOLID -> stringResource(R.string.player_background_solid)
                            LyricsBackgroundStyle.BLUR -> stringResource(R.string.player_background_blur)
                            else -> stringResource(R.string.gradient)
                        }
                        FilterChip(selected = bgStyle == style, onClick = { bgStyle = style }, label = { Text(label) })
                    }
                }
                
                Box(Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp).clip(RoundedCornerShape(12.dp))) {
                    LyricsImageCard(
                        lyricText = txt,
                        mediaMetadata = MediaMetadata(
                            id = "",
                            title = title,
                            artists = listOf(MediaMetadata.Artist(name = arts, id = null)),
                            thumbnailUrl = thumbnailUrl,
                            duration = 0
                        ),
                        darkBackground = true,
                        backgroundColor = previewBackgroundColor,
                        backgroundStyle = bgStyle,
                        textColor = previewTextColor,
                        secondaryTextColor = previewSecondaryTextColor,
                        textAlign = align
                    )
                }
                
                Spacer(Modifier.height(18.dp))
                
                val backgroundLabel = stringResource(R.string.background_color)
                Text(backgroundLabel, style = MaterialTheme.typography.titleMedium)
                ColorSwatchRow(
                    colors = (pal + listOf(Color(0xFF242424), Color(0xFF121212), Color.White, Color.Black, Color(0xFFF5F5F5))).distinct().take(8),
                    selectedColor = previewBackgroundColor,
                    groupLabel = backgroundLabel,
                    onSelectColor = { previewBackgroundColor = it },
                )
                
                val textLabel = stringResource(R.string.text_color)
                Text(textLabel, style = MaterialTheme.typography.titleMedium)
                ColorSwatchRow(
                    colors = (pal + listOf(Color.White, Color.Black, Color(0xFF1DB954))).distinct().take(8),
                    selectedColor = previewTextColor,
                    groupLabel = textLabel,
                    onSelectColor = { previewTextColor = it },
                )
                
                val secondaryTextLabel = stringResource(R.string.secondary_text_color)
                Text(secondaryTextLabel, style = MaterialTheme.typography.titleMedium)
                ColorSwatchRow(
                    colors = (pal.map { it.copy(alpha = 0.7f) } + listOf(Color.White.copy(alpha = 0.7f), Color.Black.copy(alpha = 0.7f), Color(0xFF1DB954))).distinct().take(8),
                    selectedColor = previewSecondaryTextColor,
                    groupLabel = secondaryTextLabel,
                    onSelectColor = { previewSecondaryTextColor = it },
                )
                
                Spacer(Modifier.height(12.dp))
                
                val shareButtonInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = {
                        onShare(previewBackgroundColor, previewTextColor, previewSecondaryTextColor, bgStyle)
                    },
                    interactionSource = shareButtonInteraction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .pressScaleEffect(targetScale = 0.96f, interactionSource = shareButtonInteraction),
                ) {
                    Text(stringResource(R.string.share))
                }
            }
        }
    }
}

@Composable
private fun ColorSwatchRow(
    colors: List<Color>,
    selectedColor: Color,
    groupLabel: String,
    onSelectColor: (Color) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        colors.forEachIndexed { index, color ->
            val isSelected = selectedColor == color
            val description = stringResource(R.string.cd_color_swatch, groupLabel, index + 1)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelectColor(color) },
                    )
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(color, RoundedCornerShape(8.dp))
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            },
                            shape = RoundedCornerShape(8.dp),
                        ),
                )
            }
        }
    }
}

// Helper for coroutine scope
typealias CoroutineScope = kotlinx.coroutines.CoroutineScope
