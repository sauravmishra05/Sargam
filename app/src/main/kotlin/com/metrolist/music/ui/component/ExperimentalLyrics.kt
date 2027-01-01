/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import android.text.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalListenTogetherManager
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.AiProviderKey
import com.metrolist.music.constants.AiSystemPromptKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.DeeplFormalityKey
import com.metrolist.music.constants.LyricsClickKey
import com.metrolist.music.constants.LyricsRomanizeAsMainKey
import com.metrolist.music.constants.LyricsRomanizeCyrillicByLineKey
import com.metrolist.music.constants.LyricsRomanizeList
import com.metrolist.music.constants.LyricsTextPositionKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.OpenRouterBaseUrlKey
import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import com.metrolist.music.constants.OpenRouterDefaultModel
import com.metrolist.music.constants.OpenRouterModelKey
import com.metrolist.music.constants.PlayerBackgroundStyle
import com.metrolist.music.constants.PlayerBackgroundStyleKey
import com.metrolist.music.constants.RespectAgentPositioningKey
import com.metrolist.music.constants.ShowIntervalIndicatorKey
import com.metrolist.music.constants.TranslateLanguageKey
import com.metrolist.music.constants.TranslateModeKey
import com.metrolist.music.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import com.metrolist.music.lyrics.ExperimentalLyricsSyncState
import com.metrolist.music.lyrics.LyricsPlaybackSync
import com.metrolist.music.lyrics.LyricsResyncHelper
import com.metrolist.music.lyrics.LyricsTranslationHelper
import com.metrolist.music.lyrics.LyricsUtils.findActiveLineIndices
import com.metrolist.music.lyrics.lyricsTextLooksSynced
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.ui.component.shimmer.ShimmerHost
import com.metrolist.music.ui.component.shimmer.TextPlaceholder
import com.metrolist.music.ui.screens.settings.LyricsPosition
import com.metrolist.music.ui.screens.settings.resolveRomanizePreferencesWithDefaults
import com.metrolist.music.ui.utils.fadingEdge
import com.metrolist.music.utils.ComposeToImage
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import com.metrolist.music.viewmodels.LyricsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

private const val LYRICS_ANCHOR_RATIO = 0.35f
private val LYRICS_ITEM_FALLBACK_HEIGHT_DP = 68.dp
private val LYRICS_ITEM_GAP_DP = 16.dp
private val LYRICS_FADE_TOP_DP = 130.dp
private val LYRICS_FADE_BOTTOM_DP = 160.dp
private const val LYRICS_STAGGER_DELAY_PER_DISTANCE = 20
private const val LYRICS_STAGGER_DELAY_MAX_MS = 200
private const val LYRICS_PREVIEW_TIME = 3500L

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class
)
@SuppressLint("UnusedBoxWithConstraintsScope", "StringFormatInvalid")
@Composable
fun ExperimentalLyrics(
    sliderPositionProvider: () -> Long?,
    modifier: Modifier = Modifier,
    showLyrics: Boolean,
    lyricsViewModel: LyricsViewModel = hiltViewModel()
) {
    val playerConnection = LocalPlayerConnection.current ?: return
    val database = LocalDatabase.current
    val density = LocalDensity.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val listenTogetherManager = LocalListenTogetherManager.current
    val isGuest = listenTogetherManager?.isInRoom == true && !listenTogetherManager.isHost

    val lyricsTextPosition by rememberEnumPreference(LyricsTextPositionKey, LyricsPosition.CENTER)
    val changeLyrics by rememberPreference(LyricsClickKey, true)
    val romanizeLyricsList = rememberPreference(LyricsRomanizeList, "")
    val romanizeAsMain by rememberPreference(LyricsRomanizeAsMainKey, true)
    val romanizeCyrillicByLine by rememberPreference(LyricsRomanizeCyrillicByLineKey, false)
    val respectAgentPositioning by rememberPreference(RespectAgentPositioningKey, true)
    val showIntervalIndicator by rememberPreference(ShowIntervalIndicatorKey, true)
    
    // AI Translation Preferences
    val openRouterApiKey by rememberPreference(OpenRouterApiKey, "")
    val deeplApiKey by rememberPreference(DeeplApiKey, "")
    val aiProvider by rememberPreference(AiProviderKey, "OpenRouter")
    val openRouterBaseUrl by rememberPreference(OpenRouterBaseUrlKey, OpenRouterDefaultBaseUrl)
    val openRouterModel by rememberPreference(OpenRouterModelKey, OpenRouterDefaultModel)
    val translateLanguage by rememberPreference(TranslateLanguageKey, "en")
    val translateMode by rememberPreference(TranslateModeKey, "Literal")
    val deeplFormality by rememberPreference(DeeplFormalityKey, "default")
    val aiSystemPrompt by rememberPreference(AiSystemPromptKey, "")
    
    val scope = rememberCoroutineScope()

    val mediaMetadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()
    val translationStatus by LyricsTranslationHelper.status.collectAsStateWithLifecycle()
    val currentLyricsEntity by playerConnection.currentLyrics.collectAsStateWithLifecycle(initialValue = null)
    var lastValidLyricsEntity by remember { mutableStateOf<com.metrolist.music.db.entities.LyricsEntity?>(null) }
    
    LaunchedEffect(currentLyricsEntity) {
        if (currentLyricsEntity != null) {
            lastValidLyricsEntity = currentLyricsEntity
        }
    }
    
    val lyricsEntity = remember(currentLyricsEntity, translationStatus) {
        if (currentLyricsEntity != null) {
            currentLyricsEntity
        } else if (translationStatus is LyricsTranslationHelper.TranslationStatus.Translating || translationStatus is LyricsTranslationHelper.TranslationStatus.Success) {
            lastValidLyricsEntity
        } else {
            null
        }
    }
    val currentSong by playerConnection.currentSong.collectAsStateWithLifecycle(initialValue = null)
    val lyrics = remember(lyricsEntity) { lyricsEntity?.lyrics?.trim() }

    val playerBackground by rememberEnumPreference(
        key = PlayerBackgroundStyleKey,
        defaultValue = PlayerBackgroundStyle.DEFAULT
    )

    val enabledLanguages =
        remember(romanizeLyricsList.value) {
            resolveRomanizePreferencesWithDefaults(romanizeLyricsList.value)
                .filter { it.second }
                .map { it.first }
        }

    val lines by lyricsViewModel.lines.collectAsStateWithLifecycle()
    val mergedLyricsList by lyricsViewModel.mergedLyricsList.collectAsStateWithLifecycle()

    LaunchedEffect(lyrics, enabledLanguages, romanizeCyrillicByLine, showIntervalIndicator) {
        lyricsViewModel.processLyrics(lyrics, enabledLanguages, romanizeCyrillicByLine, showIntervalIndicator)
    }

    val isSynced = remember(lyrics) { lyricsTextLooksSynced(lyrics) }
    val hasWordTimings = remember(lines) { lines.any { it.words?.isNotEmpty() == true } }

    DisposableEffect(Unit) {
        LyricsTranslationHelper.setCompositionActive(true)
        onDispose {
            LyricsTranslationHelper.setCompositionActive(false)
            LyricsTranslationHelper.cancelTranslation()
        }
    }
    
    LaunchedEffect(lines, lyricsEntity, translateLanguage, translateMode) {
        if (lines.isNotEmpty() && lyricsEntity != null) {
            LyricsTranslationHelper.loadTranslationsFromDatabase(
                lyrics = lines,
                lyricsEntity = lyricsEntity,
                targetLanguage = translateLanguage,
                mode = translateMode
            )
        }
    }
    
    val aiApiKeyRequiredText = stringResource(R.string.ai_api_key_required)

    LaunchedEffect(
        showLyrics, 
        lines, 
        aiProvider, 
        openRouterApiKey, 
        deeplApiKey, 
        openRouterBaseUrl, 
        openRouterModel, 
        translateLanguage, 
        translateMode,
        deeplFormality,
        aiSystemPrompt,
        currentSong,
        database
    ) {
        LyricsTranslationHelper.manualTrigger.collectLatest {
            val effectiveApiKey = if (aiProvider == "DeepL") deeplApiKey else openRouterApiKey
            if (showLyrics && lines.isNotEmpty() && effectiveApiKey.isNotBlank()) {
                LyricsTranslationHelper.translateLyrics(
                    lyrics = lines,
                    targetLanguage = translateLanguage,
                    apiKey = openRouterApiKey,
                    baseUrl = openRouterBaseUrl,
                    model = openRouterModel,
                    mode = translateMode,
                    scope = scope,
                    context = context,
                    provider = aiProvider,
                    deeplApiKey = deeplApiKey,
                    deeplFormality = deeplFormality,
                    useStreaming = true,
                    songId = currentSong?.id ?: "",
                    database = database,
                    systemPrompt = aiSystemPrompt,
                )
            } else if (effectiveApiKey.isBlank()) {
                Toast.makeText(context, aiApiKeyRequiredText, Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    LaunchedEffect(lines) {
        LyricsTranslationHelper.clearTranslationsTrigger.collectLatest {
            lines.forEach { it.translatedTextFlow.value = null }
        }
    }

    val expressiveAccent = when (playerBackground) {
        PlayerBackgroundStyle.DEFAULT -> MaterialTheme.colorScheme.primary
        PlayerBackgroundStyle.BLUR, PlayerBackgroundStyle.GRADIENT -> Color.White
    }

    var activeLineIndices by remember { mutableStateOf(emptySet<Int>()) }
    var bgVisibleIndices by remember { mutableStateOf(emptySet<Int>()) }
    var activeIndicatorAfterLineIndices by remember { mutableStateOf(emptySet<Int>()) }
    var scrollTargetIndex by rememberSaveable { mutableIntStateOf(-1) }
    var syncState by remember { mutableStateOf(ExperimentalLyricsSyncState()) }

    // Keep playbackPositionState in a state holder without reading `.longValue` in list composition.
    val playbackPositionState = remember { mutableLongStateOf(0L) }
    val stablePositionProvider = remember(playbackPositionState) { { playbackPositionState.longValue } }
    var deferredCurrentLineIndex by rememberSaveable { mutableIntStateOf(0) }
    var lastPreviewTime by rememberSaveable { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var showProgressDialog by remember { mutableStateOf(false) }
    var showShareDialog by remember { mutableStateOf(false) }
    var showColorPickerDialog by remember { mutableStateOf(false) }
    var shareDialogData by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var isSelectionModeActive by rememberSaveable { mutableStateOf(false) }
    val selectedIndices = remember { mutableStateListOf<Int>() }
    var showMaxSelectionToast by remember { mutableStateOf(false) }
    val isLyricsProviderShown = lyricsEntity != null && lyricsEntity.provider != "Unknown" && lyricsEntity.provider != "Manual" && !isSelectionModeActive
    var isAutoScrollEnabled by rememberSaveable { mutableStateOf(true) }
    var isUnsyncedAutoPaceEnabled by rememberSaveable { mutableStateOf(true) }

    BackHandler(enabled = isSelectionModeActive) {
        isSelectionModeActive = false
        selectedIndices.clear()
    }

    val maxSelectionLimit = 5
    val maxSelectionLimitText = stringResource(R.string.max_selection_limit, maxSelectionLimit)
    LaunchedEffect(showMaxSelectionToast) {
        if (showMaxSelectionToast) {
            Toast.makeText(context, maxSelectionLimitText, Toast.LENGTH_SHORT).show()
            showMaxSelectionToast = false
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppInForeground by remember {
        mutableStateOf(
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, _ ->
                isAppInForeground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isPlayerReady by playerConnection.service.isPlayerReady.collectAsStateWithLifecycle()
    val isEffectivelyPlaying by playerConnection.isEffectivelyPlaying.collectAsStateWithLifecycle()
    var playerSyncNonce by remember { mutableIntStateOf(0) }

    DisposableEffect(playerConnection, isPlayerReady) {
        val listener =
            object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    playerSyncNonce++
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    playerSyncNonce++
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playerSyncNonce++
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    playerSyncNonce++
                }

                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    playerSyncNonce++
                }
            }
        val attachedPlayer = safeGetPlayer(playerConnection, isPlayerReady)
        attachedPlayer?.addListener(listener)
        onDispose {
            attachedPlayer?.removeListener(listener)
        }
    }

    val latestAutoScrollEnabled by rememberUpdatedState(isAutoScrollEnabled)
    val latestLyricsOffsetMs by rememberUpdatedState((currentSong?.song?.lyricsOffset ?: 0).toLong())
    val latestMergedLyricsList by rememberUpdatedState(mergedLyricsList)

    fun applySyncPosition(positionMs: Long, isSeekingNow: Boolean) {
        playbackPositionState.longValue = positionMs
        val next =
            LyricsPlaybackSync.computeExperimentalSync(
                lines = lines,
                mergedLyricsList = latestMergedLyricsList,
                positionMs = positionMs,
                lyricsOffsetMs = latestLyricsOffsetMs,
                hasWordTimings = hasWordTimings,
                isSeeking = isSeekingNow,
                isAutoScrollEnabled = latestAutoScrollEnabled,
                previousState = syncState,
            )
        syncState = next
        if (activeLineIndices != next.activeLineIndices) {
            activeLineIndices = next.activeLineIndices
        }
        if (bgVisibleIndices != next.bgVisibleIndices) {
            bgVisibleIndices = next.bgVisibleIndices
        }
        if (activeIndicatorAfterLineIndices != next.activeIndicatorAfterLineIndices) {
            activeIndicatorAfterLineIndices = next.activeIndicatorAfterLineIndices
        }
        if (next.scrollTargetIndex != scrollTargetIndex) {
            scrollTargetIndex = next.scrollTargetIndex
        }
    }

    // Event-driven updates when the seek slider or Cast position provider changes, even while paused.
    LaunchedEffect(showLyrics, isAppInForeground, isSynced, lyrics, lines) {
        if (!showLyrics || !isAppInForeground || !isSynced || lines.isEmpty()) return@LaunchedEffect
        snapshotFlow { sliderPositionProvider() }.collect { sliderPos ->
            isSeeking = sliderPos != null
            val targetPos = sliderPos ?: safePlayerPosition(playerConnection, isPlayerReady)
            applySyncPosition(targetPos, isSeekingNow = sliderPos != null)
        }
    }

    LaunchedEffect(
        showLyrics,
        isAppInForeground,
        isEffectivelyPlaying,
        isSynced,
        lyrics,
        lines,
        mergedLyricsList,
        currentSong?.song?.lyricsOffset,
        playerSyncNonce,
        isAutoScrollEnabled,
    ) {
        if (!showLyrics || !isAppInForeground || lyrics.isNullOrEmpty() || lines.isEmpty()) {
            if (lyrics.isNullOrEmpty() || lines.isEmpty()) {
                syncState = ExperimentalLyricsSyncState()
                activeLineIndices = emptySet()
                bgVisibleIndices = emptySet()
                activeIndicatorAfterLineIndices = emptySet()
            }
            return@LaunchedEffect
        }

        val initialSliderPos = sliderPositionProvider()
        isSeeking = initialSliderPos != null
        val initialPos = initialSliderPos ?: safePlayerPosition(playerConnection, isPlayerReady)
        applySyncPosition(initialPos, isSeekingNow = isSeeking)

        if (!LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = showLyrics,
                isAppInForeground = isAppInForeground,
                isSynced = isSynced,
                hasLines = lines.isNotEmpty(),
                isPlaying = isEffectivelyPlaying,
            )
        ) {
            return@LaunchedEffect
        }

        var lastPlayerPos = safePlayerPosition(playerConnection, isPlayerReady)
        var lastUpdateTime = System.currentTimeMillis()

        while (isActive) {
            withFrameNanos { _ -> }
            val now = System.currentTimeMillis()
            val sliderPos = sliderPositionProvider()
            isSeeking = sliderPos != null

            val position =
                if (sliderPos != null) {
                    lastPlayerPos = sliderPos
                    lastUpdateTime = now
                    sliderPos
                } else {
                    val playerPos = safePlayerPosition(playerConnection, isPlayerReady)
                    if (playerPos != lastPlayerPos) {
                        lastPlayerPos = playerPos
                        lastUpdateTime = now
                    }
                    LyricsPlaybackSync.computeInterpolatedPosition(
                        lastPlayerPositionMs = lastPlayerPos,
                        elapsedWallMs = now - lastUpdateTime,
                        isPlaying = true,
                        playbackSpeed = safePlaybackSpeed(playerConnection, isPlayerReady),
                    )
                }

            applySyncPosition(position, isSeekingNow = isSeeking)
        }
    }

    LaunchedEffect(isSeeking, lastPreviewTime, isSelectionModeActive, isSynced) {
        if (isSeeking) {
            lastPreviewTime = 0L
        } else if (lastPreviewTime != 0L && !isSelectionModeActive) {
            delay(LYRICS_PREVIEW_TIME)
            lastPreviewTime = 0L
            if (isSynced && !isSelectionModeActive && !isSeeking) {
                isAutoScrollEnabled = true
            }
        }
    }

    LaunchedEffect(
        showLyrics,
        isAppInForeground,
        isEffectivelyPlaying,
        isSynced,
        isUnsyncedAutoPaceEnabled,
        isAutoScrollEnabled,
        mergedLyricsList,
    ) {
        if (!showLyrics || !isAppInForeground || isSynced || !isUnsyncedAutoPaceEnabled || !isAutoScrollEnabled || mergedLyricsList.size <= 1) {
            return@LaunchedEffect
        }
        while (isActive) {
            val player = safeGetPlayer(playerConnection, isPlayerReady)
            val durationMs = player?.duration?.takeIf { it > 0L } ?: ((mediaMetadata?.duration ?: 0) * 1000L)
            val positionMs = sliderPositionProvider() ?: player?.currentPosition ?: 0L
            playbackPositionState.longValue = positionMs
            if (durationMs > 0L) {
                val paceListPos = LyricsPlaybackSync.computeUnsyncedPaceLineIndex(
                    lineCount = mergedLyricsList.size,
                    positionMs = positionMs,
                    durationMs = durationMs,
                )
                val paceLineIndex = (mergedLyricsList.getOrNull(paceListPos) as? LyricsListItem.Line)?.index
                if (paceLineIndex != null && paceLineIndex != deferredCurrentLineIndex) {
                    deferredCurrentLineIndex = paceLineIndex
                }
            }
            if (!isEffectivelyPlaying) break
            delay(500L)
        }
    }

    LaunchedEffect(scrollTargetIndex, isAutoScrollEnabled) {
        if (scrollTargetIndex != -1 && isAutoScrollEnabled) {
            deferredCurrentLineIndex = scrollTargetIndex
        }
    }

    var userManualOffset by remember { mutableFloatStateOf(0f) }
    var lastSyncedSongId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastSyncedLyricsText by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(mediaMetadata?.id, lyrics) {
        val currentSongId = mediaMetadata?.id
        val songChanged = lastSyncedSongId != null && currentSongId != lastSyncedSongId
        val lyricsChanged = lastSyncedLyricsText != null && !lyrics.isNullOrEmpty() && lyrics != lastSyncedLyricsText
        if (songChanged || lyricsChanged) {
            isAutoScrollEnabled = true
            userManualOffset = 0f
            scrollTargetIndex = -1
            deferredCurrentLineIndex = 0
            isSelectionModeActive = false
            selectedIndices.clear()
            syncState = ExperimentalLyricsSyncState()
            activeLineIndices = emptySet()
            bgVisibleIndices = emptySet()
            activeIndicatorAfterLineIndices = emptySet()
        }
        if (currentSongId != null) {
            lastSyncedSongId = currentSongId
        }
        if (!lyrics.isNullOrEmpty()) {
            lastSyncedLyricsText = lyrics
        }
    }
    
    var flingJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val velocityTracker = remember { VelocityTracker() }
    val decayAnimSpec = remember { exponentialDecay<Float>(frictionMultiplier = 1.8f) }
    val itemHeights = remember(lyrics, mergedLyricsList) { mutableStateMapOf<Int, Int>() }
    var heightsVersion by remember(lyrics, mergedLyricsList) { mutableIntStateOf(0) }
    var isInitialLayout by remember(lyrics, mergedLyricsList) { mutableStateOf(true) }

    val activeListIndex by remember(mergedLyricsList, deferredCurrentLineIndex) {
        derivedStateOf {
            val exactLineIdx = mergedLyricsList.indexOfFirst {
                it is LyricsListItem.Line && it.index == deferredCurrentLineIndex
            }
            if (exactLineIdx >= 0) {
                exactLineIdx
            } else {
                val indicatorIdx = mergedLyricsList.indexOfFirst {
                    it is LyricsListItem.Indicator && it.afterLineIndex == deferredCurrentLineIndex
                }
                if (indicatorIdx >= 0) {
                    indicatorIdx
                } else {
                    // Never snap back to line 0 if deferredCurrentLineIndex points at a filtered/blank line.
                    val precedingLineIdx = mergedLyricsList.indexOfLast {
                        it is LyricsListItem.Line && it.index <= deferredCurrentLineIndex
                    }
                    if (precedingLineIdx >= 0) {
                        precedingLineIdx
                    } else {
                        mergedLyricsList.indexOfFirst {
                            it is LyricsListItem.Line && it.index > deferredCurrentLineIndex
                        }.coerceAtLeast(0)
                    }
                }
            }
        }
    }

    DisposableEffect(showLyrics, isAppInForeground) {
        val activity = context as? Activity
        if (showLyrics && isAppInForeground) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    BoxWithConstraints(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier.fillMaxSize().padding(bottom = 12.dp)
    ) {
        val maxHeightPx = constraints.maxHeight.toFloat()
        val anchorY = maxHeightPx * LYRICS_ANCHOR_RATIO
        val lineHeightPx = with(density) { LYRICS_ITEM_FALLBACK_HEIGHT_DP.toPx() }
        val indicatorHeightPx = with(density) { 72.dp.toPx() }
        
        // Use a more permissive fallback for constraints to prevent "locks" if items are not measured yet
        val constraintLineHeightPx = with(density) { 120.dp.toPx() }

        val positions = remember(heightsVersion, activeListIndex, mergedLyricsList) {
            val map = mutableMapOf<Int, Float>()
            if (activeListIndex == -1 || mergedLyricsList.isEmpty()) return@remember map
            
            map[activeListIndex] = 0f
            var currentY = 0f
            for (i in activeListIndex - 1 downTo 0) {
                val item = mergedLyricsList[i]
                val height = itemHeights[i]?.toFloat() ?: (if (item is LyricsListItem.Indicator) indicatorHeightPx else lineHeightPx)
                val noGap = (item as? LyricsListItem.Line)?.entry?.isBackground == true || item is LyricsListItem.Indicator
                currentY -= (height + if (noGap) 0f else with(density) { LYRICS_ITEM_GAP_DP.toPx() })
                map[i] = currentY
            }
            currentY = 0f
            for (i in activeListIndex until mergedLyricsList.size - 1) {
                val currentItem = mergedLyricsList[i]
                val nextItem = mergedLyricsList[i + 1]
                val height = itemHeights[i]?.toFloat() ?: (if (currentItem is LyricsListItem.Indicator) indicatorHeightPx else lineHeightPx)
                val nextNoGap = (nextItem as? LyricsListItem.Line)?.entry?.isBackground == true || nextItem is LyricsListItem.Indicator
                currentY += (height + if (nextNoGap) 0f else with(density) { LYRICS_ITEM_GAP_DP.toPx() })
                map[i + 1] = currentY
            }
            map
        }

        val minOffset = remember(heightsVersion, mergedLyricsList, activeListIndex, anchorY) {
            if (mergedLyricsList.isEmpty() || activeListIndex == -1) return@remember 0f
            val totalBelow = (activeListIndex until mergedLyricsList.size - 1).sumOf { i ->
                val currentItem = mergedLyricsList[i]
                val nextItem = mergedLyricsList[i + 1]
                val height = itemHeights[i]?.toFloat() ?: (if (currentItem is LyricsListItem.Indicator) indicatorHeightPx else constraintLineHeightPx)
                val nextNoGap = (nextItem as? LyricsListItem.Line)?.entry?.isBackground == true || nextItem is LyricsListItem.Indicator
                (height + if (nextNoGap) 0f else with(density) { LYRICS_ITEM_GAP_DP.toPx() }).toDouble()
            }.toFloat()
            val lastItem = mergedLyricsList.last()
            val lastHeight = itemHeights[mergedLyricsList.size - 1]?.toFloat() ?: (if (lastItem is LyricsListItem.Indicator) indicatorHeightPx else constraintLineHeightPx)
            with(density) { 100.dp.toPx() } - anchorY - totalBelow - lastHeight
        }

        val maxOffset = remember(heightsVersion, mergedLyricsList, activeListIndex, maxHeightPx, anchorY) {
            if (mergedLyricsList.isEmpty() || activeListIndex == -1) return@remember 0f
            val totalAbove = (0 until activeListIndex).sumOf { i ->
                val item = mergedLyricsList[i]
                val height = itemHeights[i]?.toFloat() ?: (if (item is LyricsListItem.Indicator) indicatorHeightPx else constraintLineHeightPx)
                val noGap = (item as? LyricsListItem.Line)?.entry?.isBackground == true || item is LyricsListItem.Indicator
                (height + if (noGap) 0f else with(density) { LYRICS_ITEM_GAP_DP.toPx() }).toDouble()
            }.toFloat()
            maxHeightPx - with(density) { 150.dp.toPx() } - anchorY + totalAbove
        }

        // Clamp to real content bounds only. minOffset/maxOffset already use conservative height
        // fallbacks (constraintLineHeightPx) for items not yet measured; a large buffer here caused
        // effectively unbounded overscroll away from the lyrics.
        val scrollClampMin = minOf(minOffset, maxOffset)
        val scrollClampMax = maxOf(minOffset, maxOffset)

        LaunchedEffect(scrollClampMin, scrollClampMax) {
            if (userManualOffset < scrollClampMin || userManualOffset > scrollClampMax) {
                userManualOffset = userManualOffset.coerceIn(scrollClampMin, scrollClampMax)
            }
        }

        LaunchedEffect(isAutoScrollEnabled, lines) {
            if (isAutoScrollEnabled) {
                flingJob?.cancel()
                val start = userManualOffset
                if (abs(start) < 1f) {
                    userManualOffset = 0f
                    return@LaunchedEffect
                }
                val anim = Animatable(start)
                var lastValue = start
                anim.animateTo(0f, tween((abs(start) / 4f).toInt().coerceIn(200, 600), easing = FastOutSlowInEasing)) {
                    userManualOffset += (value - lastValue)
                    lastValue = value
                }
                userManualOffset = 0f
            }
        }

        LaunchedEffect(showLyrics, lyrics, mergedLyricsList.size) {
            if (showLyrics && mergedLyricsList.isNotEmpty()) {
                isInitialLayout = true
                // Guard against unmeasured/hidden items keeping isInitialLayout stuck true forever.
                withTimeoutOrNull(400L) {
                    snapshotFlow {
                        val windowStart = (activeListIndex - 8).coerceAtLeast(0)
                        val windowEnd = (activeListIndex + 12).coerceAtMost(mergedLyricsList.size - 1)
                        (windowStart..windowEnd).all { itemHeights.containsKey(it) }
                    }.first { it }
                }
                isInitialLayout = false
            }
        }

        val latestShowLyrics by rememberUpdatedState(showLyrics)
        val latestResyncLyrics by rememberUpdatedState(
            newValue = {
                flingJob?.cancel()
                var target = scrollTargetIndex
                if (target == -1) {
                    target =
                        findActiveLineIndices(
                            lines,
                            playbackPositionState.longValue + (currentSong?.song?.lyricsOffset ?: 0),
                        ).maxOrNull() ?: -1
                }
                if (target != -1) {
                    val listIdx =
                        mergedLyricsList.indexOfFirst {
                            it is LyricsListItem.Line && it.index == target
                        }.coerceAtLeast(0)
                    userManualOffset += positions[listIdx] ?: 0f
                    deferredCurrentLineIndex = target
                    scrollTargetIndex = target
                }
                isAutoScrollEnabled = true
            },
        )

        LaunchedEffect(Unit) {
            LyricsResyncHelper.resyncTrigger.collect {
                if (latestShowLyrics) {
                    latestResyncLyrics()
                }
            }
        }

        LyricsTranslationHeader(
            status = translationStatus,
            modifier = Modifier.zIndex(1f).padding(top = 56.dp)
        )

        if (lyrics == LYRICS_NOT_FOUND) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SargamEmptyState(
                    icon = R.drawable.lyrics,
                    title = stringResource(R.string.lyrics_not_found),
                )
            }
        } else if (lyrics == null && (translationStatus is LyricsTranslationHelper.TranslationStatus.Idle || translationStatus is LyricsTranslationHelper.TranslationStatus.Error)) {
             Column(modifier = Modifier.padding(top = 100.dp)) {
                 ShimmerHost { repeat(10) { Box(contentAlignment = when (lyricsTextPosition) {
                     LyricsPosition.LEFT -> Alignment.CenterStart; LyricsPosition.CENTER -> Alignment.Center; else -> Alignment.CenterEnd
                 }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)) { TextPlaceholder() } } }
             }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .fadingEdge(top = LYRICS_FADE_TOP_DP, bottom = LYRICS_FADE_BOTTOM_DP)
                    .clipToBounds()
                    .nestedScroll(remember {
                        object : NestedScrollConnection {
                            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                                if (source == NestedScrollSource.UserInput) isAutoScrollEnabled = false
                                if (!isSelectionModeActive) lastPreviewTime = System.currentTimeMillis()
                                return super.onPostScroll(consumed, available, source)
                            }
                            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                                isAutoScrollEnabled = false
                                if (!isSelectionModeActive) lastPreviewTime = System.currentTimeMillis()
                                return super.onPostFling(consumed, available)
                            }
                        }
                    })
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (isInitialLayout) continue
                                var dragStarted = false
                                val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                                    dragStarted = true
                                    flingJob?.cancel()
                                    velocityTracker.resetTracking()
                                    isAutoScrollEnabled = false
                                    if (!isSelectionModeActive) {
                                        lastPreviewTime = System.currentTimeMillis()
                                    }
                                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                                    userManualOffset = (userManualOffset + change.positionChange().y).coerceIn(scrollClampMin, scrollClampMax)
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    change.consume()
                                }
                                if (!dragStarted || drag == null) continue
                                verticalDrag(drag.id) { change ->
                                    userManualOffset = (userManualOffset + change.positionChange().y).coerceIn(scrollClampMin, scrollClampMax)
                                    if (!isSelectionModeActive) {
                                        lastPreviewTime = System.currentTimeMillis()
                                    }
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    change.consume()
                                }
                                if (!isSelectionModeActive) {
                                    lastPreviewTime = System.currentTimeMillis()
                                }
                                val velocity = velocityTracker.calculateVelocity().y
                                flingJob = scope.launch {
                                    AnimationState(initialValue = userManualOffset, initialVelocity = velocity).animateDecay(decayAnimSpec) {
                                        val clamped = value.coerceIn(scrollClampMin, scrollClampMax)
                                        userManualOffset = clamped
                                        if (value != clamped) cancelAnimation()
                                    }
                                }
                            }
                        }
                    }
            ) {
                val lyricsOffsetVal = (currentSong?.song?.lyricsOffset ?: 0).toLong()
                
                if (isLyricsProviderShown) {
                    val targetProviderBase = anchorY + (positions[0] ?: 0f) - with(density) { 32.dp.toPx() }
                    val animatedProviderBase by animateFloatAsState(
                        targetValue = targetProviderBase,
                        animationSpec = if (isInitialLayout || !isAutoScrollEnabled) snap()
                        else {
                            tween(750, 0, FastOutSlowInEasing)
                        },
                        label = "lyricsProviderOffset"
                    )
                    Text(
                        text = stringResource(R.string.lyrics_from_provider, lyricsEntity.provider),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth().offset { IntOffset(0, (animatedProviderBase + userManualOffset).roundToInt()) }.padding(horizontal = 24.dp, vertical = 4.dp)
                    )
                }

                mergedLyricsList.forEachIndexed { listIndex, listItem ->
                    key(listItem) {
                        val distance = abs(listIndex - activeListIndex)
                        val targetOffset = anchorY + positions.getOrDefault(listIndex, (listIndex - activeListIndex) * lineHeightPx)
                        val frozenOffset = remember { mutableFloatStateOf(targetOffset) }
                        LaunchedEffect(isAutoScrollEnabled, targetOffset, isInitialLayout) {
                            if (isAutoScrollEnabled || isInitialLayout) frozenOffset.floatValue = targetOffset
                        }
                        val animatedOffset by animateFloatAsState(
                            targetValue = if (isAutoScrollEnabled) targetOffset else frozenOffset.floatValue,
                            animationSpec = if (isInitialLayout || !isAutoScrollEnabled) snap() 
                                            else {
                                                tween(750, (distance * LYRICS_STAGGER_DELAY_PER_DISTANCE).coerceAtMost(LYRICS_STAGGER_DELAY_MAX_MS), FastOutSlowInEasing)
                                            },
                            label = "lyricStaggeredOffset_$listIndex"
                        )

                        Box(
                            modifier = Modifier.fillMaxWidth().layout { m, c -> 
                                val p = m.measure(c.copy(maxHeight = Constraints.Infinity))
                                layout(p.width, 0) { p.place(0, 0) }
                            }.offset { IntOffset(0, (animatedOffset + userManualOffset).roundToInt()) }
                        ) {
                            when (listItem) {
                                is LyricsListItem.Indicator -> {
                                    val visible = listItem.afterLineIndex in activeIndicatorAfterLineIndices
                                    val onIndicatorSizeChanged = remember(listIndex) {
                                        { h: Int ->
                                            if (itemHeights[listIndex] != h) {
                                                itemHeights[listIndex] = h
                                                heightsVersion++
                                            }
                                        }
                                    }
                                    IntervalIndicator(
                                        gapStartMs = listItem.gapStartMs,
                                        gapEndMs = listItem.gapEndMs - 650L,
                                        positionProvider = stablePositionProvider,
                                        visible = visible,
                                        color = expressiveAccent,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onSizeChanged { onIndicatorSizeChanged(it.height) }
                                            .padding(horizontal = 24.dp)
                                            .wrapContentWidth(Alignment.CenterHorizontally)
                                    )
                                }
                                is LyricsListItem.Line -> {
                                    val index = listItem.index
                                    val item = listItem.entry
                                    val isActiveLine = index in activeLineIndices
                                    val bgVisible = item.isBackground && (index in bgVisibleIndices)
                                    val onLineSizeChanged = remember(listIndex) {
                                        { h: Int ->
                                            if (itemHeights[listIndex] != h) {
                                                itemHeights[listIndex] = h
                                                heightsVersion++
                                            }
                                        }
                                    }
                                    val onLineClick = remember<() -> Unit>(index, item, isSelectionModeActive, changeLyrics, isGuest, lyricsOffsetVal) {
                                        {
                                            if (isSelectionModeActive) {
                                                if (selectedIndices.contains(index)) {
                                                    selectedIndices.remove(index)
                                                    if (selectedIndices.isEmpty()) isSelectionModeActive = false
                                                } else if (selectedIndices.size < maxSelectionLimit) {
                                                    selectedIndices.add(index)
                                                } else {
                                                    showMaxSelectionToast = true
                                                }
                                            } else if (changeLyrics && !isGuest) {
                                                val player = safeGetPlayer(playerConnection, isPlayerReady)
                                                val duration = player?.duration ?: 0L
                                                if (item.time < duration + 30000L) {
                                                    playerConnection.seekTo((item.time - lyricsOffsetVal).coerceAtLeast(0))
                                                } else {
                                                    scrollTargetIndex = index
                                                    deferredCurrentLineIndex = index
                                                }
                                                isAutoScrollEnabled = true
                                                lastPreviewTime = 0L
                                            }
                                        }
                                    }
                                    val onLineLongClick = remember<() -> Unit>(index, isSelectionModeActive) {
                                        {
                                            if (!isSelectionModeActive) {
                                                isSelectionModeActive = true
                                                selectedIndices.add(index)
                                            }
                                        }
                                    }

                                    LyricsLine(
                                        index = index,
                                        item = item,
                                        isSynced = isSynced,
                                        isActiveLine = isActiveLine,
                                        bgVisible = bgVisible,
                                        isSelected = selectedIndices.contains(index),
                                        isSelectionModeActive = isSelectionModeActive,
                                        positionProvider = stablePositionProvider,
                                        lyricsOffset = lyricsOffsetVal,
                                        lyricsTextSize = 36f,
                                        lyricsLineSpacing = 1.3f,
                                        expressiveAccent = expressiveAccent,
                                        lyricsTextPosition = lyricsTextPosition,
                                        respectAgentPositioning = respectAgentPositioning,
                                        isAutoScrollEnabled = isAutoScrollEnabled,
                                        displayedCurrentLineIndex = deferredCurrentLineIndex,
                                        romanizeAsMain = romanizeAsMain,
                                        enabledLanguages = enabledLanguages,
                                        romanizeLyrics = currentSong?.romanizeLyrics != false,
                                        onSizeChanged = onLineSizeChanged,
                                        onClick = onLineClick,
                                        onLongClick = onLineLongClick
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        LyricsActionOverlay(
            modifier = Modifier.align(Alignment.BottomCenter),
            isAutoScrollEnabled = isAutoScrollEnabled,
            isSynced = isSynced,
            isSelectionModeActive = isSelectionModeActive,
            anySelected = selectedIndices.isNotEmpty(),
            onSyncClick = latestResyncLyrics,
            onCancelSelection = { isSelectionModeActive = false; selectedIndices.clear() },
            onShareSelection = {
                val text = selectedIndices.sorted().mapNotNull { lines.getOrNull(it)?.text }.joinToString("\n")
                if (text.isNotBlank()) {
                    shareDialogData = Triple(text, mediaMetadata?.title ?: "", mediaMetadata?.artists?.joinToString { it.name } ?: "")
                    showShareDialog = true
                }
                isSelectionModeActive = false; selectedIndices.clear()
            },
            lyricsOffsetMs = currentSong?.song?.lyricsOffset,
            onLyricsOffsetChange = currentSong?.song?.let { songEntity ->
                { newOffset: Int ->
                    database.query {
                        upsert(songEntity.copy(lyricsOffset = newOffset))
                    }
                }
            },
            showUnsyncedPaceToggle = !isSynced && lines.size > 1,
            isUnsyncedPaceEnabled = isUnsyncedAutoPaceEnabled,
            onToggleUnsyncedPace = {
                val next = !isUnsyncedAutoPaceEnabled
                isUnsyncedAutoPaceEnabled = next
                if (next) isAutoScrollEnabled = true
            },
        )
    }

    if (showProgressDialog) {
        BasicAlertDialog(onDismissRequest = {}) {
            SargamGlassDialogSurface {
                Row(
                    modifier = Modifier.padding(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    Text(
                        text = stringResource(R.string.generating_image) + "\n" + stringResource(R.string.please_wait),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }

    if (showShareDialog && shareDialogData != null) {
        val (txt, title, arts) = shareDialogData!!
        LyricsShareDialog(
            txt = txt, title = title, arts = arts, songId = mediaMetadata?.id ?: "",
            onDismiss = { showShareDialog = false },
            onShareAsImage = {
                showShareDialog = false
                showColorPickerDialog = true
            },
            onShareAsStoryCard = {
                showShareDialog = false
                LyricsShareCardGenerator.generateAndShareLyricCard(
                    context = context,
                    songTitle = title,
                    artistName = arts,
                    lyricText = txt,
                    artworkUrl = mediaMetadata?.thumbnailUrl,
                )
            },
        )
    }

    if (showColorPickerDialog && shareDialogData != null) {
        val (txt, title, arts) = shareDialogData!!
        val shareLyricsTitle = stringResource(R.string.share_lyrics)
        val failedToCreateImageTemplate = stringResource(R.string.failed_to_create_image, "%s")
        LyricsColorPickerDialog(
            txt = txt, title = title, arts = arts, thumbnailUrl = mediaMetadata?.thumbnailUrl,
            lyricsTextPosition = lyricsTextPosition,
            onDismiss = { showColorPickerDialog = false },
            onShare = { bgColor, textColor, secTextColor, style ->
                showColorPickerDialog = false
                showProgressDialog = true
                scope.launch {
                    try {
                        val image = ComposeToImage.createLyricsImage(
                            context, mediaMetadata?.thumbnailUrl, title, arts, txt,
                            (configuration.screenWidthDp * density.density).toInt(),
                            (configuration.screenHeightDp * density.density).toInt(),
                            bgColor.toArgb(),
                            when(style) {
                                LyricsBackgroundStyle.SOLID -> LyricsBackgroundStyle.SOLID
                                LyricsBackgroundStyle.BLUR -> LyricsBackgroundStyle.BLUR
                                LyricsBackgroundStyle.GRADIENT -> LyricsBackgroundStyle.GRADIENT
                            },
                            textColor.toArgb(), secTextColor.toArgb(),
                            when (lyricsTextPosition) {
                                LyricsPosition.LEFT -> Layout.Alignment.ALIGN_NORMAL
                                LyricsPosition.CENTER -> Layout.Alignment.ALIGN_CENTER
                                else -> Layout.Alignment.ALIGN_OPPOSITE
                            }
                        )
                        val uri = ComposeToImage.saveBitmapAsFile(context, image, "lyrics_${System.currentTimeMillis()}")
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }, shareLyricsTitle))
                    } catch (e: Exception) {
                        Toast.makeText(context, String.format(failedToCreateImageTemplate, e.message ?: ""), Toast.LENGTH_SHORT).show()
                    } finally {
                        showProgressDialog = false
                    }
                }
            }
        )
    }
}

private fun safeGetPlayer(
    playerConnection: PlayerConnection,
    isPlayerReady: Boolean,
): Player? =
    try {
        if (isPlayerReady && playerConnection.service.isPlayerReady.value) {
            playerConnection.player
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

private fun safePlayerPosition(
    playerConnection: PlayerConnection,
    isPlayerReady: Boolean,
): Long = safeGetPlayer(playerConnection, isPlayerReady)?.currentPosition ?: 0L

private fun safePlaybackSpeed(
    playerConnection: PlayerConnection,
    isPlayerReady: Boolean,
): Float = safeGetPlayer(playerConnection, isPlayerReady)?.playbackParameters?.speed ?: 1f

