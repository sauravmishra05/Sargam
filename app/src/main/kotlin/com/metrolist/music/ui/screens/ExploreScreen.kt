/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.ListItemHeight
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.ui.component.LocalMenuState
import com.metrolist.music.ui.component.NavigationTitle
import com.metrolist.music.ui.component.SargamEmptyState
import com.metrolist.music.ui.component.SargamErrorState
import com.metrolist.music.ui.component.SargamTopAppBar
import com.metrolist.music.ui.component.SargamTopBarIconButton
import com.metrolist.music.ui.component.YouTubeGridItem
import com.metrolist.music.ui.component.YouTubeListItem
import com.metrolist.music.ui.component.shimmer.GridItemPlaceHolder
import com.metrolist.music.ui.component.shimmer.ShimmerHost
import com.metrolist.music.ui.component.shimmer.TextPlaceholder
import com.metrolist.music.ui.menu.YouTubeAlbumMenu
import com.metrolist.music.ui.menu.YouTubeArtistMenu
import com.metrolist.music.ui.menu.YouTubePlaylistMenu
import com.metrolist.music.ui.menu.YouTubeSongMenu
import com.metrolist.music.ui.theme.liquidGlassCard
import com.metrolist.music.ui.theme.pressScaleEffect
import com.metrolist.music.ui.utils.SnapLayoutInfoProvider
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.viewmodels.ChartsViewModel
import com.metrolist.music.viewmodels.ExploreViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ExploreScreen(
    navController: NavController,
    exploreViewModel: ExploreViewModel = hiltViewModel(),
    chartsViewModel: ChartsViewModel = hiltViewModel(),
) {
    val menuState = LocalMenuState.current
    val haptic = LocalHapticFeedback.current
    val playerConnection = LocalPlayerConnection.current ?: return
    val isPlaying by playerConnection.isEffectivelyPlaying.collectAsStateWithLifecycle()
    val mediaMetadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()

    val explorePage by exploreViewModel.explorePage.collectAsStateWithLifecycle()
    val isExploreLoading by exploreViewModel.isLoading.collectAsStateWithLifecycle()
    val exploreError by exploreViewModel.error.collectAsStateWithLifecycle()

    val chartsPage by chartsViewModel.chartsPage.collectAsStateWithLifecycle()
    val isChartsLoading by chartsViewModel.isLoading.collectAsStateWithLifecycle()
    val chartsError by chartsViewModel.error.collectAsStateWithLifecycle()

    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val scrollToTop by backStackEntry
        ?.savedStateHandle
        ?.getStateFlow("scrollToTop", false)
        ?.collectAsStateWithLifecycle() ?: return

    LaunchedEffect(Unit) {
        if (chartsPage == null) {
            chartsViewModel.loadCharts()
        }
    }

    LaunchedEffect(scrollToTop) {
        if (scrollToTop) {
            scrollState.animateScrollTo(0)
            backStackEntry?.savedStateHandle?.set("scrollToTop", false)
        }
    }

    val isInitialLoading =
        (isChartsLoading && chartsPage == null) ||
            (isExploreLoading && explorePage == null && chartsError == null && exploreError == null)
    val hasAnyContent =
        !chartsPage?.sections.isNullOrEmpty() ||
            !explorePage?.newReleaseAlbums.isNullOrEmpty() ||
            !explorePage?.moodAndGenres.isNullOrEmpty()

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            SargamTopAppBar(
                title = stringResource(R.string.explore),
                onNavigateUp = navController::navigateUp,
                onNavigateUpLongClick = navController::backToMain,
                actions = {
                    SargamTopBarIconButton(
                        onClick = { navController.navigate("charts_screen") },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.trending_up),
                            contentDescription = stringResource(R.string.charts),
                        )
                    }
                },
            )
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            when {
                isInitialLoading && !hasAnyContent -> {
                    Column(
                        modifier = Modifier.verticalScroll(scrollState),
                    ) {
                        ShimmerHost {
                            TextPlaceholder(
                                height = 36.dp,
                                modifier =
                                    Modifier
                                        .padding(12.dp)
                                        .fillMaxWidth(0.5f),
                            )
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val horizontalLazyGridItemWidthFactor =
                                    if (maxWidth * 0.475f >= 320.dp) 0.475f else 0.9f
                                val horizontalLazyGridItemWidth =
                                    maxWidth * horizontalLazyGridItemWidthFactor

                                LazyHorizontalGrid(
                                    rows = GridCells.Fixed(4),
                                    contentPadding = PaddingValues(start = 4.dp),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(ListItemHeight * 4),
                                ) {
                                    items(4) {
                                        Row(
                                            modifier =
                                                Modifier
                                                    .width(horizontalLazyGridItemWidth)
                                                    .padding(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(ListItemHeight - 16.dp)
                                                        .clip(RoundedCornerShape(4.dp))
                                                        .background(MaterialTheme.colorScheme.onSurface),
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column(
                                                modifier = Modifier.fillMaxHeight(),
                                                verticalArrangement = Arrangement.Center,
                                            ) {
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .height(16.dp)
                                                            .width(120.dp)
                                                            .background(MaterialTheme.colorScheme.onSurface),
                                                )
                                                Spacer(modifier = Modifier.height(8.dp))
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .height(12.dp)
                                                            .width(80.dp)
                                                            .background(MaterialTheme.colorScheme.onSurface),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            TextPlaceholder(
                                height = 36.dp,
                                modifier =
                                    Modifier
                                        .padding(vertical = 12.dp, horizontal = 12.dp)
                                        .width(250.dp),
                            )
                            Row {
                                repeat(2) {
                                    GridItemPlaceHolder()
                                }
                            }

                            TextPlaceholder(
                                height = 36.dp,
                                modifier =
                                    Modifier
                                        .padding(vertical = 12.dp, horizontal = 12.dp)
                                        .width(250.dp),
                            )
                            repeat(4) {
                                Row {
                                    repeat(2) {
                                        TextPlaceholder(
                                            height = MoodAndGenresButtonHeight,
                                            modifier =
                                                Modifier
                                                    .padding(horizontal = 6.dp)
                                                    .width(200.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                !hasAnyContent && (exploreError != null || chartsError != null) -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        SargamErrorState(
                            message = exploreError ?: chartsError ?: stringResource(R.string.explore_load_error),
                            onRetry = {
                                exploreViewModel.retry()
                                chartsViewModel.retry()
                            },
                        )
                    }
                }

                !hasAnyContent -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        SargamEmptyState(
                            icon = R.drawable.explore_outlined,
                            title = stringResource(R.string.empty_explore),
                            actionLabel = stringResource(R.string.retry),
                            onAction = {
                                exploreViewModel.retry()
                                chartsViewModel.retry()
                            },
                        )
                    }
                }

                else -> {
                    Column(
                        modifier = Modifier.verticalScroll(scrollState),
                    ) {
                        if (chartsPage == null && chartsError != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .liquidGlassCard(
                                        shape = RoundedCornerShape(18.dp),
                                        borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
                                        elevation = 0.dp,
                                        isDark = isDark,
                                    )
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = chartsError ?: stringResource(R.string.charts_load_error),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f),
                                )
                                val retryChartsInteraction = remember { MutableInteractionSource() }
                                OutlinedButton(
                                    onClick = { chartsViewModel.retry() },
                                    interactionSource = retryChartsInteraction,
                                    shape = CircleShape,
                                    modifier = Modifier.pressScaleEffect(
                                        targetScale = 0.95f,
                                        interactionSource = retryChartsInteraction,
                                    ),
                                ) {
                                    Text(stringResource(R.string.retry))
                                }
                            }
                        }

                        chartsPage?.sections?.filter { it.title != "Top music videos" }?.forEach { section ->
                            val songItems = section.items.filterIsInstance<SongItem>().distinctBy { it.id }
                            val otherItems = section.items.filterNot { it is SongItem }.distinctBy { "${it::class.simpleName}_${it.id}" }

                            if (songItems.isNotEmpty() || otherItems.isNotEmpty()) {
                                NavigationTitle(
                                    title =
                                        when (section.title) {
                                            "Trending" -> stringResource(R.string.trending)
                                            else -> section.title.ifEmpty { stringResource(R.string.charts) }
                                        },
                                    onClick = { navController.navigate("charts_screen") },
                                )
                            }

                            if (songItems.isNotEmpty()) {
                                BoxWithConstraints(
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    val horizontalLazyGridItemWidthFactor =
                                        if (maxWidth * 0.475f >= 320.dp) 0.475f else 0.9f
                                    val horizontalLazyGridItemWidth =
                                        maxWidth * horizontalLazyGridItemWidthFactor

                                    val lazyGridState = rememberLazyGridState()
                                    val snapLayoutInfoProvider =
                                        remember(lazyGridState) {
                                            SnapLayoutInfoProvider(
                                                lazyGridState = lazyGridState,
                                                positionInLayout = { layoutSize, itemSize ->
                                                    (layoutSize * horizontalLazyGridItemWidthFactor / 2f - itemSize / 2f)
                                                },
                                            )
                                        }

                                    LazyHorizontalGrid(
                                        state = lazyGridState,
                                        rows = GridCells.Fixed(4),
                                        flingBehavior = rememberSnapFlingBehavior(snapLayoutInfoProvider),
                                        contentPadding =
                                            WindowInsets.systemBars
                                                .only(WindowInsetsSides.Horizontal)
                                                .asPaddingValues(),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(ListItemHeight * 4),
                                    ) {
                                        items(
                                            items = songItems,
                                            key = { "explore_song_${section.title}_${it.id}" },
                                        ) { song ->
                                            YouTubeListItem(
                                                item = song,
                                                isActive = song.id == mediaMetadata?.id,
                                                isPlaying = isPlaying,
                                                isSwipeable = false,
                                                trailingContent = {
                                                    IconButton(
                                                        onClick = {
                                                            menuState.show {
                                                                YouTubeSongMenu(
                                                                    song = song,
                                                                    onDismiss = menuState::dismiss,
                                                                )
                                                            }
                                                        },
                                                    ) {
                                                        Icon(
                                                            painter = painterResource(R.drawable.more_vert),
                                                            contentDescription = null,
                                                        )
                                                    }
                                                },
                                                modifier =
                                                    Modifier
                                                        .width(horizontalLazyGridItemWidth)
                                                        .combinedClickable(
                                                            onClick = {
                                                                if (song.id == mediaMetadata?.id) {
                                                                    playerConnection.togglePlayPause()
                                                                } else {
                                                                    playerConnection.playQueue(
                                                                        YouTubeQueue(
                                                                            endpoint = WatchEndpoint(videoId = song.id),
                                                                            preloadItem = song.toMediaMetadata(),
                                                                        ),
                                                                    )
                                                                }
                                                            },
                                                            onLongClick = {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                menuState.show {
                                                                    YouTubeSongMenu(
                                                                        song = song,
                                                                        onDismiss = menuState::dismiss,
                                                                    )
                                                                }
                                                            },
                                                        ),
                                            )
                                        }
                                    }
                                }
                            }

                            if (otherItems.isNotEmpty()) {
                                LazyRow(
                                    contentPadding =
                                        WindowInsets.systemBars
                                            .only(WindowInsetsSides.Horizontal)
                                            .asPaddingValues(),
                                ) {
                                    items(
                                        items = otherItems,
                                        key = { "explore_chart_${section.title}_${it::class.simpleName}_${it.id}" },
                                    ) { item ->
                                        YouTubeGridItem(
                                            item = item,
                                            isActive = (item as? AlbumItem)?.id == mediaMetadata?.album?.id,
                                            isPlaying = isPlaying,
                                            coroutineScope = coroutineScope,
                                            modifier =
                                                Modifier
                                                    .combinedClickable(
                                                        onClick = {
                                                            when (item) {
                                                                is AlbumItem -> navController.navigate("album/${item.id}")
                                                                is PlaylistItem -> navController.navigate("online_playlist/${item.id}")
                                                                is ArtistItem -> navController.navigate("artist/${item.id}")
                                                                else -> {}
                                                            }
                                                        },
                                                        onLongClick = {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            menuState.show {
                                                                when (item) {
                                                                    is AlbumItem -> YouTubeAlbumMenu(item, onDismiss = menuState::dismiss)
                                                                    is PlaylistItem -> YouTubePlaylistMenu(item, coroutineScope = coroutineScope, onDismiss = menuState::dismiss)
                                                                    is ArtistItem -> YouTubeArtistMenu(item, onDismiss = menuState::dismiss)
                                                                    else -> {}
                                                                }
                                                            }
                                                        },
                                                    ).animateItem(),
                                        )
                                    }
                                }
                            }
                        }

                        explorePage?.newReleaseAlbums?.takeIf { it.isNotEmpty() }?.let { newReleaseAlbums ->
                            NavigationTitle(
                                title = stringResource(R.string.new_release_albums),
                                onClick = {
                                    navController.navigate("new_release")
                                },
                            )
                            LazyRow(
                                contentPadding =
                                    WindowInsets.systemBars
                                        .only(WindowInsetsSides.Horizontal)
                                        .asPaddingValues(),
                            ) {
                                items(
                                    items = newReleaseAlbums.distinctBy { it.id },
                                    key = { "explore_album_${it.id}" },
                                ) { album ->
                                    YouTubeGridItem(
                                        item = album,
                                        isActive = mediaMetadata?.album?.id == album.id,
                                        isPlaying = isPlaying,
                                        coroutineScope = coroutineScope,
                                        modifier =
                                            Modifier
                                                .combinedClickable(
                                                    onClick = {
                                                        navController.navigate("album/${album.id}")
                                                    },
                                                    onLongClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        menuState.show {
                                                            YouTubeAlbumMenu(
                                                                albumItem = album,
                                                                onDismiss = menuState::dismiss,
                                                            )
                                                        }
                                                    },
                                                ).animateItem(),
                                    )
                                }
                            }
                        }

                        chartsPage?.sections?.find { it.title == "Top music videos" }?.let { topVideosSection ->
                            val videos = topVideosSection.items.filterIsInstance<SongItem>().distinctBy { it.id }
                            if (videos.isNotEmpty()) {
                                NavigationTitle(
                                    title = stringResource(R.string.top_music_videos),
                                    onClick = { navController.navigate("charts_screen") },
                                )
                                LazyRow(
                                    contentPadding =
                                        WindowInsets.systemBars
                                            .only(WindowInsetsSides.Horizontal)
                                            .asPaddingValues(),
                                ) {
                                    items(
                                        items = videos,
                                        key = { "explore_video_${it.id}" },
                                    ) { video ->
                                        YouTubeGridItem(
                                            item = video,
                                            isActive = video.id == mediaMetadata?.id,
                                            isPlaying = isPlaying,
                                            coroutineScope = coroutineScope,
                                            modifier =
                                                Modifier
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (video.id == mediaMetadata?.id) {
                                                                playerConnection.togglePlayPause()
                                                            } else {
                                                                playerConnection.playQueue(
                                                                    YouTubeQueue(
                                                                        endpoint = WatchEndpoint(videoId = video.id),
                                                                        preloadItem = video.toMediaMetadata(),
                                                                    ),
                                                                )
                                                            }
                                                        },
                                                        onLongClick = {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            menuState.show {
                                                                YouTubeSongMenu(
                                                                    song = video,
                                                                    onDismiss = menuState::dismiss,
                                                                )
                                                            }
                                                        },
                                                    ).animateItem(),
                                        )
                                    }
                                }
                            }
                        }

                        explorePage?.moodAndGenres?.takeIf { it.isNotEmpty() }?.let { moodAndGenres ->
                            val uniqueMoods = remember(moodAndGenres) {
                                moodAndGenres.distinctBy { "${it.title}_${it.endpoint.browseId}_${it.endpoint.params}" }
                            }
                            NavigationTitle(
                                title = stringResource(R.string.mood_and_genres),
                                onClick = {
                                    navController.navigate("mood_and_genres")
                                },
                            )
                            LazyHorizontalGrid(
                                rows = GridCells.Fixed(4),
                                contentPadding = PaddingValues(6.dp),
                                modifier = Modifier.height((MoodAndGenresButtonHeight + 12.dp) * 4 + 12.dp),
                            ) {
                                items(
                                    items = uniqueMoods,
                                    key = { "explore_mood_${it.title}_${it.endpoint.browseId}_${it.endpoint.params}" },
                                ) { mood ->
                                    MoodAndGenresButton(
                                        title = mood.title,
                                        onClick = {
                                            navController.navigate(
                                                youtubeBrowseRoute(mood.endpoint.browseId, mood.endpoint.params),
                                            )
                                        },
                                        modifier =
                                            Modifier
                                                .padding(6.dp)
                                                .width(180.dp),
                                    )
                                }
                            }
                        }

                        if (explorePage == null && exploreError != null) {
                            Text(
                                text = exploreError ?: stringResource(R.string.explore_load_error),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }

                        Spacer(
                            Modifier.height(
                                LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
                            ),
                        )
                    }
                }
            }
        }
    }
}
