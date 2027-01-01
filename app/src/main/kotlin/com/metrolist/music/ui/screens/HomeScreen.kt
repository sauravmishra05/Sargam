/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.pressScaleEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.metrolist.music.playback.MoodType
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.metrolist.music.LocalNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.models.YTItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.innertube.utils.completed
import com.metrolist.innertube.utils.parseCookieString
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalListenTogetherManager
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.constants.GridItemSize
import com.metrolist.music.constants.GridItemsSizeKey
import com.metrolist.music.constants.GridThumbnailHeight
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.ListItemHeight
import com.metrolist.music.constants.ListThumbnailSize
import com.metrolist.music.constants.RandomizeHomeOrderKey
import com.metrolist.music.constants.SmallGridThumbnailHeight
import com.metrolist.music.constants.ThumbnailCornerRadius
import com.metrolist.music.db.entities.Album
import com.metrolist.music.db.entities.Artist
import com.metrolist.music.db.entities.LocalItem
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.LocalAlbumRadio
import com.metrolist.music.playback.queues.YouTubeAlbumRadio
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.ui.component.AlbumGridItem
import com.metrolist.music.ui.component.ArtistGridItem
import com.metrolist.music.ui.component.ChipsRow
import com.metrolist.music.ui.component.HideOnScrollFAB
import com.metrolist.music.ui.component.LocalBottomSheetPageState
import com.metrolist.music.ui.component.LocalMenuState
import com.metrolist.music.ui.component.MenuState
import com.metrolist.music.ui.component.NavigationTitle
import com.metrolist.music.ui.component.RandomizeGridItem
import com.metrolist.music.ui.component.SongGridItem
import com.metrolist.music.ui.component.SongListItem
import com.metrolist.music.ui.component.SpeedDialGridItem
import com.metrolist.music.ui.component.YouTubeGridItem
import com.metrolist.music.ui.component.YouTubeListItem
import com.metrolist.music.ui.component.shimmer.GridItemPlaceHolder
import com.metrolist.music.ui.component.shimmer.ShimmerHost
import com.metrolist.music.ui.component.shimmer.TextPlaceholder
import com.metrolist.music.ui.menu.AlbumMenu
import com.metrolist.music.ui.menu.ArtistMenu
import com.metrolist.music.ui.menu.SongMenu
import com.metrolist.music.ui.menu.YouTubeAlbumMenu
import com.metrolist.music.ui.menu.YouTubeArtistMenu
import com.metrolist.music.ui.menu.YouTubePlaylistMenu
import com.metrolist.music.ui.menu.YouTubeSongMenu
import com.metrolist.music.ui.utils.SnapLayoutInfoProvider
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.utils.joinByBullet
import com.metrolist.music.utils.joinToArtistString
import com.metrolist.music.utils.makeTimeString
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import com.metrolist.music.viewmodels.CommunityPlaylistItem
import com.metrolist.music.viewmodels.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.random.Random

sealed class HomeSection(
    val id: String,
    val baseWeight: Int,
) {
    data object SpeedDial : HomeSection("speed_dial", 100)

    data object QuickPicks : HomeSection("quick_picks", 90)

    data object DailyDiscover : HomeSection("daily_discover", 80)

    data object KeepListening : HomeSection("keep_listening", 50)

    data object AccountPlaylists : HomeSection("account_playlists", 40)

    data object ForgottenFavorites : HomeSection("forgotten_favorites", 30)

    data object FromTheCommunity : HomeSection("from_the_community", 20)

    data class SimilarRecommendation(
        val index: Int,
    ) : HomeSection("similar_recommendation_$index", 10)

    data class HomePageSection(
        val index: Int,
    ) : HomeSection("home_page_section_$index", 10)

    data object MoodAndGenres : HomeSection("mood_and_genres", 5)
}

private val HomeCardShape28 = RoundedCornerShape(28.dp)
private val HomeCardShape12 = RoundedCornerShape(12.dp)

private val DailyDiscoverMessages = listOf(
    R.string.daily_discover_sounds_like,
    R.string.daily_discover_because_you_listen_to,
    R.string.daily_discover_similar_to,
    R.string.daily_discover_based_on,
    R.string.daily_discover_for_fans_of,
)

private val DailyDiscoverScrimBrush = Brush.verticalGradient(
    colors = listOf(
        Color.Black.copy(alpha = 0.3f),
        Color.Transparent,
        Color.Black.copy(alpha = 0.6f),
        Color.Black.copy(alpha = 0.9f),
    ),
)

private data class ProcessedHomeSection(
    val section: HomePage.Section,
    val uniqueItems: List<YTItem>,
    val songs: List<SongItem>,
    val uniqueSongs: List<SongItem>,
    val isSongsOnly: Boolean,
)

@Composable
fun CommunityPlaylistCard(
    item: CommunityPlaylistItem,
    onClick: () -> Unit,
    onSongClick: (SongItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val playerConnection = LocalPlayerConnection.current
    val listenTogetherManager = LocalListenTogetherManager.current
    val isListenTogetherGuest = listenTogetherManager?.let { it.isInRoom && !it.isHost } ?: false
    val scope = rememberCoroutineScope()
    val isDark = isSystemInDarkTheme()
    val surfaceElevationColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp)
    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant

    val containerColor = remember(isDark, surfaceElevationColor, surfaceVariantColor) {
        if (isDark) {
            surfaceElevationColor
        } else {
            surfaceVariantColor.copy(alpha = 0.5f)
        }
    }

    val dbPlaylistFlow = remember(item.playlist.id, database) {
        database.playlistByBrowseId(item.playlist.id)
    }
    val dbPlaylist by dbPlaylistFlow.collectAsStateWithLifecycle(initialValue = null)
    val isBookmarked = dbPlaylist?.playlist?.bookmarkedAt != null
    val andString = stringResource(R.string.and)
    val authorText = remember(item.playlist.author?.name) {
        item.playlist.author?.name?.let { if (it == "YouTube Music") "Sargam" else it } ?: ""
    }
    val topSongs = remember(item.songs) { item.songs.take(3) }

    Card(
        modifier =
            modifier
                .width(320.dp)
                .height(420.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = containerColor,
            ),
        shape = HomeCardShape28,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 2x2 Grid of thumbnails
                Box(
                    modifier =
                        Modifier
                            .size(100.dp)
                            .clip(HomeCardShape12),
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(modifier = Modifier.weight(1f)) {
                            val thumb0 = item.songs.getOrNull(0)?.thumbnail
                            val model0 = remember(thumb0, context) {
                                ImageRequest.Builder(context)
                                    .data(thumb0?.resize(200, 200))
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .crossfade(false)
                                    .build()
                            }
                            AsyncImage(
                                model = model0,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxSize(),
                            )
                            val thumb1 = item.songs.getOrNull(1)?.thumbnail
                            val model1 = remember(thumb1, context) {
                                ImageRequest.Builder(context)
                                    .data(thumb1?.resize(200, 200))
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .crossfade(false)
                                    .build()
                            }
                            AsyncImage(
                                model = model1,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxSize(),
                            )
                        }
                        Row(modifier = Modifier.weight(1f)) {
                            val thumb2 = item.songs.getOrNull(2)?.thumbnail
                            val model2 = remember(thumb2, context) {
                                ImageRequest.Builder(context)
                                    .data(thumb2?.resize(200, 200))
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .crossfade(false)
                                    .build()
                            }
                            AsyncImage(
                                model = model2,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxSize(),
                            )
                            val thumb3 = item.songs.getOrNull(3)?.thumbnail
                            val model3 = remember(thumb3, context) {
                                ImageRequest.Builder(context)
                                    .data(thumb3?.resize(200, 200))
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .crossfade(false)
                                    .build()
                            }
                            AsyncImage(
                                model = model3,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxSize(),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = item.playlist.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = authorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        maxLines = 1,
                    )
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 16.dp),
            ) {
                topSongs.forEach { song ->
                    val songModel = remember(song.thumbnail, context) {
                        ImageRequest.Builder(context)
                            .data(song.thumbnail.resize(200, 200))
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .crossfade(false)
                            .build()
                    }
                    val artistLine = remember(song.artists, andString) {
                        song.artists.joinToArtistString(" $andString ") { it.name }
                    }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(HomeCardShape12)
                                .combinedClickable(onClick = { onSongClick(song) }),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AsyncImage(
                            model = songModel,
                            contentDescription = null,
                            modifier =
                                Modifier
                                    .size(56.dp)
                                    .clip(HomeCardShape12),
                            contentScale = ContentScale.Crop,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                text = artistLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            ) {
                IconButton(
                    onClick = {
                        if (!isListenTogetherGuest) {
                            item.playlist.playEndpoint?.let {
                                playerConnection?.playQueue(YouTubeQueue(it))
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .size(48.dp)
                            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_widget_play),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                }

                IconButton(
                    onClick = {
                        if (!isListenTogetherGuest) {
                            item.playlist.radioEndpoint?.let {
                                playerConnection?.playQueue(YouTubeQueue(it))
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .size(48.dp)
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f), CircleShape),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.radio),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                }

                IconButton(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            if (dbPlaylist?.playlist == null) {
                                val playlistEntity =
                                    PlaylistEntity(
                                        name = item.playlist.title,
                                        browseId = item.playlist.id,
                                        thumbnailUrl = item.playlist.thumbnail,
                                        remoteSongCount =
                                            item.playlist.songCountText
                                                ?.split(" ")
                                                ?.firstOrNull()
                                                ?.toIntOrNull(),
                                        playEndpointParams = item.playlist.playEndpoint?.params,
                                        shuffleEndpointParams = item.playlist.shuffleEndpoint?.params,
                                        radioEndpointParams = item.playlist.radioEndpoint?.params,
                                    ).toggleLike()
                                val songMetadata =
                                    item.songs
                                        .ifEmpty {
                                            YouTube
                                                .playlist(item.playlist.id)
                                                .completed()
                                                .getOrNull()
                                                ?.songs
                                                .orEmpty()
                                        }.map { it.toMediaMetadata() }
                                if (songMetadata.isNotEmpty()) {
                                    database.withTransaction {
                                        insert(playlistEntity)
                                        songMetadata.onEach { insert(it) }
                                        val songIds = songMetadata.map { it.id to it.setVideoId }
                                        val createdPlaylist = database.playlistBlocking(playlistEntity.id)
                                        if (createdPlaylist != null) {
                                            addSongsToPlaylist(createdPlaylist, songIds)
                                        }
                                    }
                                }
                            } else {
                                database.transaction {
                                    val currentPlaylist = dbPlaylist!!.playlist
                                    update(currentPlaylist.toggleLike())
                                }
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .size(48.dp)
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f), CircleShape),
                ) {
                    Icon(
                        painter = painterResource(if (isBookmarked) R.drawable.library_add_check else R.drawable.library_add),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DailyDiscoverCard(
    dailyDiscover: com.metrolist.music.viewmodels.DailyDiscoverItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val overlayThresholdPx = remember(density) { with(density) { 200.dp.toPx() } }
    val database = LocalDatabase.current
    val playCountFlow = remember(dailyDiscover.recommendation.id, database) {
        database.getLifetimePlayCount(dailyDiscover.recommendation.id)
    }
    val playCount by playCountFlow.collectAsStateWithLifecycle(initialValue = 0)
    val menuState = LocalMenuState.current
    val haptic = LocalHapticFeedback.current

    val song = dailyDiscover.recommendation as? SongItem
    val playsString = stringResource(R.string.plays)
    val andString = stringResource(R.string.and)

    val imageModel = remember(dailyDiscover.recommendation.thumbnail, context) {
        ImageRequest.Builder(context)
            .data(dailyDiscover.recommendation.thumbnail?.resize(800, 800))
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .crossfade(false)
            .build()
    }

    val subtitleText = remember(song, playCount, andString, playsString) {
        buildString {
            append(song?.artists?.joinToArtistString(" $andString ") { it.name } ?: "")
            if (playCount > 0) {
                append(" | $playCount $playsString")
            }
        }
    }

    val messageRes = remember(dailyDiscover.seed.id) {
        DailyDiscoverMessages[kotlin.math.abs(dailyDiscover.seed.id.hashCode()) % DailyDiscoverMessages.size]
    }
    val reasonSeedLabel = remember(dailyDiscover.seed.title, dailyDiscover.seed.artists, andString) {
        "${dailyDiscover.seed.title} • ${dailyDiscover.seed.artists.joinToArtistString(" $andString ") { it.name }}"
    }

    Card(
        modifier =
            modifier
                .fillMaxSize()
                .clip(HomeCardShape28)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (song != null) {
                            menuState.show {
                                YouTubeSongMenu(
                                    song = song,
                                    onDismiss = { menuState.dismiss() },
                                )
                            }
                        }
                    },
                ),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        shape = HomeCardShape28,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncImage(
                model = imageModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            // Hide scrim & text in Draw phase when the carousel compresses narrow items
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = if (size.width > overlayThresholdPx) 1f else 0f
                        },
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(brush = DailyDiscoverScrimBrush),
                )

                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = dailyDiscover.recommendation.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                        )
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.7f),
                        )
                    }

                    Text(
                        text = stringResource(messageRes, reasonSeedLabel),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    snackbarHostState: SnackbarHostState,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val navController = LocalNavController.current
    val menuState = LocalMenuState.current
    val bottomSheetPageState = LocalBottomSheetPageState.current
    val database = LocalDatabase.current
    val playerConnection = LocalPlayerConnection.current ?: return
    val haptic = LocalHapticFeedback.current
    val listenTogetherManager = LocalListenTogetherManager.current
    val isListenTogetherGuest = listenTogetherManager?.let { it.isInRoom && !it.isHost } ?: false

    val isPlaying by playerConnection.isEffectivelyPlaying.collectAsStateWithLifecycle()
    val mediaMetadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()

    val quickPicks by viewModel.quickPicks.collectAsStateWithLifecycle()
    val forgottenFavorites by viewModel.forgottenFavorites.collectAsStateWithLifecycle()
    val keepListening by viewModel.keepListening.collectAsStateWithLifecycle()
    val similarRecommendations by viewModel.similarRecommendations.collectAsStateWithLifecycle()
    val accountPlaylists by viewModel.accountPlaylists.collectAsStateWithLifecycle()
    val homePage by viewModel.homePage.collectAsStateWithLifecycle()
    val explorePage by viewModel.explorePage.collectAsStateWithLifecycle()
    val dailyDiscover by viewModel.dailyDiscover.collectAsStateWithLifecycle()
    val communityPlaylists by viewModel.communityPlaylists.collectAsStateWithLifecycle()

    val allLocalItems by viewModel.allLocalItems.collectAsStateWithLifecycle()
    val allYtItems by viewModel.allYtItems.collectAsStateWithLifecycle()
    val speedDialItems by viewModel.speedDialItems.collectAsStateWithLifecycle()
    val pinnedSpeedDialItems by viewModel.pinnedSpeedDialItems.collectAsStateWithLifecycle()
    val pinnedSpeedDialIds = remember(pinnedSpeedDialItems) { pinnedSpeedDialItems.map { it.id }.toSet() }
    val pinnedSpeedDialTypes = remember(pinnedSpeedDialItems) { pinnedSpeedDialItems.associate { it.id to it.type } }
    val selectedChip by viewModel.selectedChip.collectAsStateWithLifecycle()

    // Official podcast API data
    val savedPodcastShows by viewModel.savedPodcastShows.collectAsStateWithLifecycle()
    val episodesForLater by viewModel.episodesForLater.collectAsStateWithLifecycle()

    val isLoading: Boolean by viewModel.isLoading.collectAsStateWithLifecycle()
    val isError by viewModel.isError.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val isMoodAndGenresLoading = isLoading && explorePage?.moodAndGenres == null
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val pullRefreshState = rememberPullToRefreshState()

    val quickPicksLazyGridState = rememberLazyGridState()
    val forgottenFavoritesLazyGridState = rememberLazyGridState()
    val sectionListStates = remember { mutableMapOf<String, LazyListState>() }
    val sectionGridStates = remember { mutableMapOf<String, LazyGridState>() }
    var speedDialSavedPage by rememberSaveable { mutableIntStateOf(0) }

    val accountName by viewModel.accountName.collectAsStateWithLifecycle()
    val accountNamePref by rememberPreference(AccountNameKey, "")
    val appDisplayName = stringResource(R.string.app_name)
    val effectiveName = remember(accountName, accountNamePref, appDisplayName) {
        accountName.takeIf { it.isNotBlank() && it != appDisplayName }
            ?: accountNamePref.takeIf { it.isNotBlank() }
            ?: accountName.takeIf { it.isNotBlank() }
            ?: appDisplayName
    }
    val accountImageUrl by viewModel.accountImageUrl.collectAsStateWithLifecycle()
    val userPromptedForName by viewModel.userPromptedForName.collectAsStateWithLifecycle()
    var showNameDialog by remember { mutableStateOf(false) }

    LaunchedEffect(userPromptedForName, effectiveName) {
        if (!userPromptedForName && effectiveName.isBlank()) {
            showNameDialog = true
        }
    }
    val innerTubeCookie by rememberPreference(InnerTubeCookieKey, "")
    val (randomizeHomeOrder) = rememberPreference(RandomizeHomeOrderKey, true)
    val autoRadioQueue by rememberPreference(AutoRadioQueueKey, defaultValue = true)

    LaunchedEffect(Unit) { viewModel.loadHomeData() }

    val shouldShowWrappedCard by viewModel.showWrappedCard.collectAsStateWithLifecycle()

    val isLoggedIn =
        remember(innerTubeCookie) {
            "SAPISID" in parseCookieString(innerTubeCookie)
        }
    val url = if (isLoggedIn) accountImageUrl else null

    // Extract unique podcasts from episodes for "Podcast Channels" row
    // Cache the podcasts to prevent them from disappearing during refresh
    var cachedPodcasts by remember { mutableStateOf<List<PodcastItem>>(emptyList()) }

    val featuredPodcasts =
        remember(homePage, selectedChip) {
            if (selectedChip == null) {
                cachedPodcasts = emptyList()
                emptyList()
            } else {
                val newPodcasts =
                    homePage
                        ?.sections
                        ?.flatMap { it.items }
                        ?.filterIsInstance<EpisodeItem>()
                        ?.mapNotNull { episode ->
                            episode.podcast?.let { podcast ->
                                PodcastItem(
                                    id = podcast.id,
                                    title = podcast.name,
                                    author = episode.author,
                                    episodeCountText = null,
                                    thumbnail = episode.thumbnail,
                                    playEndpoint = null,
                                    shuffleEndpoint = null,
                                )
                            }
                        }?.distinctBy { it.id }
                        ?.shuffled()
                        ?.take(10)
                        ?: emptyList()

                // Only update cache if we got valid data; keep old data during refresh
                if (newPodcasts.isNotEmpty()) {
                    cachedPodcasts = newPodcasts
                }
                cachedPodcasts
            }
        }

    val scope = rememberCoroutineScope()
    // Track randomization job
    var randomizeJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val lazylistState = rememberLazyListState()
    val gridItemSize by rememberEnumPreference(GridItemsSizeKey, GridItemSize.BIG)
    val currentGridHeight = if (gridItemSize == GridItemSize.BIG) GridThumbnailHeight else SmallGridThumbnailHeight
    val backStackEntry by navController.currentBackStackEntryAsState()
    val scrollToTop =
        backStackEntry?.savedStateHandle?.getStateFlow("scrollToTop", false)?.collectAsStateWithLifecycle()

    val wrappedDismissed by backStackEntry
        ?.savedStateHandle
        ?.getStateFlow("wrapped_seen", false)
        ?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) }

    var randomSeed by rememberSaveable { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(isRefreshing) {
        if (isRefreshing) {
            randomSeed = System.currentTimeMillis()
        }
    }

    val foundInSettings = stringResource(R.string.found_in_settings_content)
    LaunchedEffect(wrappedDismissed) {
        if (wrappedDismissed) {
            viewModel.markWrappedAsSeen()
            scope.launch {
                snackbarHostState.showSnackbar(foundInSettings)
            }
            backStackEntry?.savedStateHandle?.set("wrapped_seen", false) // Reset the value
        }
    }

    LaunchedEffect(scrollToTop?.value) {
        if (scrollToTop?.value == true) {
            lazylistState.animateScrollToItem(0)
            backStackEntry?.savedStateHandle?.set("scrollToTop", false)
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = lazylistState.layoutInfo
            val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()
            val totalItems = layoutInfo.totalItemsCount
            lastVisibleItem != null && lastVisibleItem.index >= totalItems - 3
        }
    }

    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) {
            viewModel.loadMoreYouTubeItems(homePage?.continuation)
        }
    }

    if (selectedChip != null) {
        BackHandler {
            // if a chip is selected, go back to the normal homepage first
            viewModel.toggleChip(selectedChip)
        }
    }

    val currentMediaId = mediaMetadata?.id
    val currentAlbumId = mediaMetadata?.album?.id

    val uniqueQuickPicks = remember(quickPicks) { quickPicks?.distinctBy { it.id }.orEmpty() }
    val uniqueForgottenFavorites = remember(forgottenFavorites) { forgottenFavorites?.distinctBy { it.id }.orEmpty() }
    val uniqueKeepListening = remember(keepListening) { keepListening?.distinctBy { it.id }.orEmpty() }
    val uniqueAccountPlaylists = remember(accountPlaylists) { accountPlaylists?.distinctBy { it.id }.orEmpty() }
    val uniqueSavedPodcastShows = remember(savedPodcastShows) { savedPodcastShows.distinctBy { it.id } }
    val uniqueEpisodesForLater = remember(episodesForLater) { episodesForLater.distinctBy { it.id } }
    val uniqueMoodAndGenres = remember(explorePage?.moodAndGenres) {
        explorePage?.moodAndGenres
            ?.distinctBy { "${it.title}_${it.endpoint.browseId}_${it.endpoint.params}" }
            .orEmpty()
    }
    val processedSimilarItems = remember(similarRecommendations) {
        similarRecommendations?.map { it.items.distinctBy { item -> item.id } }.orEmpty()
    }
    val processedHomeSections = remember(homePage?.sections) {
        homePage?.sections?.map { sectionData ->
            val songs = sectionData.items.filterIsInstance<SongItem>()
            ProcessedHomeSection(
                section = sectionData,
                uniqueItems = sectionData.items.distinctBy { it.id },
                songs = songs,
                uniqueSongs = songs.distinctBy { it.id },
                isSongsOnly = sectionData.items.isNotEmpty() && sectionData.items.all { it is SongItem },
            )
        }.orEmpty()
    }
    val horizontalSystemBarsPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val context = LocalContext.current
    val density = LocalDensity.current
    val bodyLargeLineHeight = MaterialTheme.typography.bodyLarge.lineHeight
    val bodyMediumLineHeight = MaterialTheme.typography.bodyMedium.lineHeight
    val keepListeningRowHeight = remember(currentGridHeight, density, bodyLargeLineHeight, bodyMediumLineHeight) {
        currentGridHeight + with(density) {
            bodyLargeLineHeight.toDp() * 2 + bodyMediumLineHeight.toDp() * 2
        }
    }

    val homeSections =
        remember(
            randomizeHomeOrder,
            randomSeed,
            selectedChip,
            speedDialItems,
            quickPicks,
            dailyDiscover,
            keepListening,
            accountPlaylists,
            forgottenFavorites,
            communityPlaylists,
            similarRecommendations,
            homePage?.sections,
            explorePage?.moodAndGenres,
        ) {
            val list = mutableListOf<HomeSection>()
            val chipActive = selectedChip != null

            if (!chipActive && speedDialItems.isNotEmpty()) list.add(HomeSection.SpeedDial)
            if (!chipActive && quickPicks?.isNotEmpty() == true) list.add(HomeSection.QuickPicks)
            if (!chipActive && communityPlaylists?.isNotEmpty() == true) list.add(HomeSection.FromTheCommunity)
            if (!chipActive && dailyDiscover?.isNotEmpty() == true) list.add(HomeSection.DailyDiscover)
            if (!chipActive && keepListening?.isNotEmpty() == true) list.add(HomeSection.KeepListening)
            if (!chipActive && accountPlaylists?.isNotEmpty() == true) list.add(HomeSection.AccountPlaylists)
            if (!chipActive && forgottenFavorites?.isNotEmpty() == true) list.add(HomeSection.ForgottenFavorites)

            if (!chipActive) {
                similarRecommendations?.indices?.forEach { i ->
                    list.add(HomeSection.SimilarRecommendation(i))
                }
            }

            homePage?.sections?.indices?.forEach { i ->
                list.add(HomeSection.HomePageSection(i))
            }

            if (explorePage?.moodAndGenres != null) list.add(HomeSection.MoodAndGenres)

            if (randomizeHomeOrder) {
                list.sortedByDescending { section ->
                    // Use a stable seed for each section based on the session seed + section ID hash
                    // This ensures the weight for a specific section remains constant during a session (until refresh)
                    // even if other sections appear/disappear, preventing jumping.
                    val sectionRandom = Random(randomSeed + section.id.hashCode())

                    // Flatten the base values to allow for more overlap and variation
                    // All "main" sections start closer together
                    val base =
                        when (section) {
                            HomeSection.SpeedDial,
                            HomeSection.QuickPicks,
                            HomeSection.DailyDiscover,
                            -> 500

                            // Top tier starts equal

                            HomeSection.KeepListening,
                            HomeSection.AccountPlaylists,
                            HomeSection.ForgottenFavorites,
                            HomeSection.FromTheCommunity,
                            -> 300

                            // Middle tier starts equal

                            else -> 100 // Bottom tier
                        }

                    val modifier =
                        when (section) {
                            // Top tier: High variance to allow shuffling among themselves
                            // Range: [500-200, 500+400] = [300, 900]
                            HomeSection.SpeedDial,
                            HomeSection.QuickPicks,
                            HomeSection.DailyDiscover,
                            -> sectionRandom.nextInt(-200, 400)

                            // Middle tier: Can jump up to challenge top tier, or drop lower
                            // Range: [300-100, 300+400] = [200, 700]
                            // This allows them to occasionally appear above a "bad roll" top tier item
                            HomeSection.KeepListening,
                            HomeSection.AccountPlaylists,
                            HomeSection.ForgottenFavorites,
                            HomeSection.FromTheCommunity,
                            -> sectionRandom.nextInt(-100, 400)

                            // Bottom tier: Standard variance
                            else -> sectionRandom.nextInt(-50, 50)
                        }
                    base + modifier
                }
            } else {
                val defaultOrder =
                    mapOf(
                        HomeSection.SpeedDial to 100,
                        HomeSection.QuickPicks to 90,
                        HomeSection.FromTheCommunity to 80,
                        HomeSection.DailyDiscover to 70,
                        HomeSection.KeepListening to 60,
                        HomeSection.AccountPlaylists to 50,
                        HomeSection.ForgottenFavorites to 40,
                        HomeSection.MoodAndGenres to 10,
                    )

                list.sortedByDescending { section ->
                    when (section) {
                        is HomeSection.SimilarRecommendation -> 30 - section.index
                        is HomeSection.HomePageSection -> 20 - section.index
                        else -> defaultOrder[section] ?: 0
                    }
                }
            }
        }

    LaunchedEffect(quickPicks) {
        quickPicksLazyGridState.scrollToItem(0)
    }

    LaunchedEffect(forgottenFavorites) {
        forgottenFavoritesLazyGridState.scrollToItem(0)
    }

    PullToRefreshBox(
        state = pullRefreshState,
        isRefreshing = isRefreshing,
        onRefresh = viewModel::refresh,
        indicator = {
            Indicator(
                isRefreshing = isRefreshing,
                state = pullRefreshState,
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(LocalPlayerAwareWindowInsets.current.asPaddingValues()),
            )
        },
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopStart,
        ) {
            val horizontalLazyGridItemWidthFactor = if (maxWidth * 0.475f >= 320.dp) 0.475f else 0.9f
            val horizontalLazyGridItemWidth = maxWidth * horizontalLazyGridItemWidthFactor
            val quickPicksSnapLayoutInfoProvider =
                remember(quickPicksLazyGridState, horizontalLazyGridItemWidthFactor) {
                    SnapLayoutInfoProvider(
                        lazyGridState = quickPicksLazyGridState,
                        positionInLayout = { layoutSize, itemSize ->
                            (layoutSize * horizontalLazyGridItemWidthFactor / 2f - itemSize / 2f)
                        },
                    )
                }
            val forgottenFavoritesSnapLayoutInfoProvider =
                remember(forgottenFavoritesLazyGridState, horizontalLazyGridItemWidthFactor) {
                    SnapLayoutInfoProvider(
                        lazyGridState = forgottenFavoritesLazyGridState,
                        positionInLayout = { layoutSize, itemSize ->
                            (layoutSize * horizontalLazyGridItemWidthFactor / 2f - itemSize / 2f)
                        },
                    )
                }

            LazyColumn(
                state = lazylistState,
                contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues(),
            ) {
                item(key = "greeting_header", contentType = "greeting_header") {
                    GreetingHeader(
                        name = effectiveName,
                        onEditNameClick = { showNameDialog = true }
                    )
                }

                item(key = "mood_radio_bar", contentType = "mood_radio_bar") {
                    MoodRadioQuickBar(
                        onMoodSelected = { mood ->
                            scope.launch {
                                com.metrolist.music.playback.MoodRadioGenerator().createMoodRadioQueue(mood).onSuccess { queue ->
                                    playerConnection.playQueue(queue)
                                }
                            }
                        }
                    )
                }

                item(key = "home_chips_row", contentType = "home_chips_row") {
                    val chipsList = remember(homePage?.chips) { homePage?.chips?.map { it to it.title } ?: emptyList() }
                    ChipsRow(
                        chips = chipsList,
                        currentValue = selectedChip,
                        onValueUpdate = {
                            viewModel.toggleChip(it)
                        },
                    )
                }

                item(key = "personal_ai_dj_banner", contentType = "personal_ai_dj_banner") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .pressScaleEffect(targetScale = 0.96f) { navController.navigate("personal_ai_dj") },
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.radio),
                                contentDescription = null,
                                tint = SargamEmeraldAccent,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Personal AI DJ",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Start an automated personalized music session",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                painter = painterResource(R.drawable.play),
                                contentDescription = "Start DJ",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                item(key = "explore_charts_quick_entry", contentType = "explore_charts_quick_entry") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Card(
                            modifier = Modifier
                                .weight(1f)
                                .pressScaleEffect(targetScale = 0.96f) { navController.navigate("explore") },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.explore_outlined),
                                    contentDescription = null,
                                    tint = SargamEmeraldAccent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.explore),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        Card(
                            modifier = Modifier
                                .weight(1f)
                                .pressScaleEffect(targetScale = 0.96f) { navController.navigate("charts_screen") },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.trending_up),
                                    contentDescription = null,
                                    tint = SargamEmeraldAccent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.charts),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                if (isLoading && homePage?.chips.isNullOrEmpty()) {
                    item(key = "chips_shimmer", contentType = "chips_shimmer") {
                        ShimmerHost(showGradient = false) {
                            LazyRow(
                                contentPadding = horizontalSystemBarsPadding,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                items(5, contentType = { "chip_shimmer" }) {
                                    TextPlaceholder(
                                        height = 30.dp,
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier.width(72.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // Show podcast sections FIRST when podcast chip is selected (fixed at top)
                if (selectedChip?.title?.contains("Podcast", ignoreCase = true) == true) {
                    // Show "Your Shows" section from official API
                    if (uniqueSavedPodcastShows.isNotEmpty()) {
                        item(key = "00_your_shows_title", contentType = "section_title") {
                            NavigationTitle(
                                title = stringResource(R.string.your_shows),
                                onClick = {
                                    navController.navigate("youtube_browse/FEmusic_library_non_music_audio_list")
                                },
                            )
                        }

                        item(key = "00_your_shows_list", contentType = "yt_row") {
                            val rowState = remember("podcast_your_shows") {
                                sectionListStates.getOrPut("podcast_your_shows") { LazyListState() }
                            }
                            LazyRow(
                                state = rowState,
                                contentPadding = horizontalSystemBarsPadding,
                            ) {
                                items(
                                    items = uniqueSavedPodcastShows,
                                    key = { "home_saved_podcast_${it.id}" },
                                    contentType = { ytContentType(it) },
                                ) { podcast ->
                                    val isItemActive = podcast.id == currentAlbumId || podcast.id == currentMediaId
                                    HomeYouTubeGridItem(
                                        item = podcast,
                                        isActive = isItemActive,
                                        isPlaying = isPlaying && isItemActive,
                                        isListenTogetherGuest = isListenTogetherGuest,
                                        autoRadioQueue = autoRadioQueue,
                                        playerConnection = playerConnection,
                                        navController = navController,
                                        haptic = haptic,
                                        menuState = menuState,
                                        scope = scope,
                                    )
                                }
                            }
                        }
                    }

                    // Show "Episodes for Later" section from official API
                    if (uniqueEpisodesForLater.isNotEmpty()) {
                        item(key = "00_episodes_for_later_title", contentType = "section_title") {
                            NavigationTitle(
                                title = stringResource(R.string.episodes_for_later),
                                onClick = {
                                    navController.navigate("online_playlist/SE")
                                },
                            )
                        }

                        item(key = "00_episodes_for_later_list", contentType = "yt_row") {
                            val rowState = remember("podcast_episodes_for_later") {
                                sectionListStates.getOrPut("podcast_episodes_for_later") { LazyListState() }
                            }
                            LazyRow(
                                state = rowState,
                                contentPadding = horizontalSystemBarsPadding,
                            ) {
                                items(
                                    items = uniqueEpisodesForLater,
                                    key = { "home_episode_later_${it.id}" },
                                    contentType = { ytContentType(it) },
                                ) { episode ->
                                    val isItemActive = episode.id == currentAlbumId || episode.id == currentMediaId
                                    HomeYouTubeGridItem(
                                        item = episode,
                                        isActive = isItemActive,
                                        isPlaying = isPlaying && isItemActive,
                                        isListenTogetherGuest = isListenTogetherGuest,
                                        autoRadioQueue = autoRadioQueue,
                                        playerConnection = playerConnection,
                                        navController = navController,
                                        haptic = haptic,
                                        menuState = menuState,
                                        scope = scope,
                                    )
                                }
                            }
                        }
                    }

                    // Show Podcast Channels row if we have any (extracted from episodes)
                    // Only show if "Your Shows" from official API is empty (to avoid duplicates)
                    if (featuredPodcasts.isNotEmpty() && uniqueSavedPodcastShows.isEmpty()) {
                        item(key = "0_podcast_channels_title", contentType = "section_title") {
                            NavigationTitle(
                                title = stringResource(R.string.podcast_channels),
                            )
                        }

                        item(key = "0_podcast_channels_list", contentType = "yt_row") {
                            val rowState = remember("podcast_channels") {
                                sectionListStates.getOrPut("podcast_channels") { LazyListState() }
                            }
                            LazyRow(
                                state = rowState,
                                contentPadding = horizontalSystemBarsPadding,
                            ) {
                                items(
                                    items = featuredPodcasts,
                                    key = { "home_featured_podcast_${it.id}" },
                                    contentType = { ytContentType(it) },
                                ) { podcast ->
                                    val isItemActive = podcast.id == currentAlbumId || podcast.id == currentMediaId
                                    HomeYouTubeGridItem(
                                        item = podcast,
                                        isActive = isItemActive,
                                        isPlaying = isPlaying && isItemActive,
                                        isListenTogetherGuest = isListenTogetherGuest,
                                        autoRadioQueue = autoRadioQueue,
                                        playerConnection = playerConnection,
                                        navController = navController,
                                        haptic = haptic,
                                        menuState = menuState,
                                        scope = scope,
                                    )
                                }
                            }
                        }
                    }

                    // Add "Latest Episodes" header before episode sections (if we have any sections)
                    if (homeSections.any { it is HomeSection.HomePageSection }) {
                        item(key = "0_latest_episodes_title", contentType = "section_title") {
                            NavigationTitle(
                                title = stringResource(R.string.latest_episodes),
                            )
                        }
                    }

                    // Render the regular sections from the chip (episodes grouped by category)
                    // Use key prefix "1_" to ensure episodes sort after channels "0_"
                    // Skip sections that duplicate official API sections (Your Shows, Episodes for Later)
                    homeSections.filterIsInstance<HomeSection.HomePageSection>().forEach { section ->
                        val processed = processedHomeSections.getOrNull(section.index)
                        val sectionData = processed?.section
                        // Skip if this section duplicates an official API section
                        val skipTitles = listOf("your shows", "episodes for later", "podcast channels", "new episodes")
                        if (sectionData?.title?.lowercase()?.let { title -> skipTitles.any { title.contains(it) } } == true) {
                            return@forEach
                        }
                        sectionData?.let {
                            item(key = "1_chip_section_title_${section.index}", contentType = "section_title") {
                                NavigationTitle(
                                    title = sectionData.title,
                                    label = sectionData.label,
                                    thumbnail =
                                        sectionData.thumbnail?.let { thumbnailUrl ->
                                            {
                                                val shape =
                                                    if (sectionData.endpoint?.isArtistEndpoint == true) {
                                                        CircleShape
                                                    } else {
                                                        RoundedCornerShape(
                                                            ThumbnailCornerRadius,
                                                        )
                                                    }
                                                val thumbModel = remember(thumbnailUrl, context) {
                                                    ImageRequest.Builder(context)
                                                        .data(thumbnailUrl.resize(200, 200))
                                                        .memoryCachePolicy(CachePolicy.ENABLED)
                                                        .diskCachePolicy(CachePolicy.ENABLED)
                                                        .crossfade(false)
                                                        .build()
                                                }
                                                AsyncImage(
                                                    model = thumbModel,
                                                    contentDescription = null,
                                                    modifier =
                                                        Modifier
                                                            .size(ListThumbnailSize)
                                                            .clip(shape),
                                                )
                                            }
                                        },
                                    onClick =
                                        sectionData.endpoint?.let { endpoint ->
                                            {
                                                when {
                                                    endpoint.browseId == "FEmusic_moods_and_genres" -> {
                                                        navController.navigate("mood_and_genres")
                                                    }

                                                    endpoint.params != null -> {
                                                        navController.navigate(
                                                            youtubeBrowseRoute(endpoint.browseId, endpoint.params),
                                                        )
                                                    }

                                                    else -> {
                                                        navController.navigate("browse/${endpoint.browseId}")
                                                    }
                                                }
                                            }
                                        },
                                )
                            }

                            item(key = "1_chip_section_list_${section.index}", contentType = "yt_row") {
                                val rowKey = "chip_section_${section.index}"
                                val rowState = remember(rowKey) {
                                    sectionListStates.getOrPut(rowKey) { LazyListState() }
                                }
                                LazyRow(
                                    state = rowState,
                                    contentPadding = horizontalSystemBarsPadding,
                                ) {
                                    items(
                                        items = processed.uniqueItems,
                                        key = { "home_chip_section_${it.id}" },
                                        contentType = { ytContentType(it) },
                                    ) { item ->
                                        val isItemActive = item.id == currentAlbumId || item.id == currentMediaId
                                        HomeYouTubeGridItem(
                                            item = item,
                                            isActive = isItemActive,
                                            isPlaying = isPlaying && isItemActive,
                                            isListenTogetherGuest = isListenTogetherGuest,
                                            autoRadioQueue = autoRadioQueue,
                                            playerConnection = playerConnection,
                                            navController = navController,
                                            haptic = haptic,
                                            menuState = menuState,
                                            scope = scope,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (selectedChip == null) {
                    item(key = "wrapped_card", contentType = "wrapped_card") {
                        HomeWrappedCard(
                            visible = shouldShowWrappedCard,
                            wrappedManager = viewModel.wrappedManager,
                            onOpenWrapped = { navController.navigate("wrapped") },
                        )
                    }
                }

                homeSections.forEach { section ->
                    when (section) {
                        HomeSection.SpeedDial -> {
                            speedDialItems.takeIf { it.isNotEmpty() }?.let { items ->
                                item(key = "speed_dial_title", contentType = "section_title") {
                                    NavigationTitle(
                                        title = stringResource(R.string.speed_dial),
                                    )
                                }

                                item(key = "speed_dial_list", contentType = "speed_dial_pager") {
                                    val targetItemSize = 160.dp
                                    val availableWidth = maxWidth - 32.dp
                                    val columns = (availableWidth / targetItemSize).toInt().coerceAtLeast(3)
                                    val rows =
                                        if (columns >= 6) {
                                            1
                                        } else if (columns >= 4) {
                                            2
                                        } else {
                                            3
                                        }
                                    val itemsPerPage = columns * rows
                                    val itemWidth = availableWidth / columns
                                    val totalPages = ((items.size + 1 + itemsPerPage - 1) / itemsPerPage).coerceAtLeast(1)

                                    val pagerState = rememberPagerState(
                                        initialPage = speedDialSavedPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0)),
                                        pageCount = { totalPages },
                                    )
                                    LaunchedEffect(pagerState) {
                                        snapshotFlow { pagerState.currentPage }.collect { page ->
                                            speedDialSavedPage = page
                                        }
                                    }

                                    val actualRows by remember(pagerState, items.size, itemsPerPage, columns, rows) {
                                        derivedStateOf {
                                            val page = pagerState.currentPage
                                            val pageStartIndex = if (page == 0) 0 else ((itemsPerPage - 1) + (page - 1) * itemsPerPage)
                                            val maxItemsForCurrentPage = if (page == 0) (itemsPerPage - 1) else itemsPerPage
                                            val remaining = (items.size - pageStartIndex).coerceIn(0, maxItemsForCurrentPage)
                                            val totalSlotsForCurrentPage = if (page == 0) (remaining + 1) else remaining
                                            ((totalSlotsForCurrentPage + columns - 1) / columns).coerceIn(1, rows)
                                        }
                                    }

                                    Column(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth(),
                                    ) {
                                        HorizontalPager(
                                            state = pagerState,
                                            contentPadding = PaddingValues(horizontal = 16.dp),
                                            pageSpacing = 16.dp,
                                            beyondViewportPageCount = 0,
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(itemWidth * actualRows),
                                        ) { page ->
                                            val pageItems = remember(items, page, itemsPerPage) {
                                                val pStartIndex = if (page == 0) 0 else ((itemsPerPage - 1) + (page - 1) * itemsPerPage)
                                                val pMaxItems = if (page == 0) (itemsPerPage - 1) else itemsPerPage
                                                val endIndex = (pStartIndex + pMaxItems).coerceAtMost(items.size)
                                                if (pStartIndex < endIndex) items.subList(pStartIndex, endIndex) else emptyList()
                                            }
                                            val pageRows = remember(page, pageItems.size, columns, rows) {
                                                val slots = if (page == 0) (pageItems.size + 1) else pageItems.size
                                                ((slots + columns - 1) / columns).coerceIn(1, rows)
                                            }

                                            Column(modifier = Modifier.fillMaxSize()) {
                                                for (row in 0 until pageRows) {
                                                    Row(modifier = Modifier.fillMaxWidth()) {
                                                        for (col in 0 until columns) {
                                                            val itemIndex = row * columns + col

                                                            val isRandomizeSlot = (page == 0 && itemIndex == pageItems.size)

                                                            if (isRandomizeSlot) {
                                                                SpeedDialRandomizeSlot(
                                                                    itemWidth = itemWidth,
                                                                    isRandomizingFlow = viewModel.isRandomizing,
                                                                    onClick = { currentlyRandomizing ->
                                                                        if (currentlyRandomizing) {
                                                                            randomizeJob?.cancel()
                                                                        } else if (!isListenTogetherGuest) {
                                                                            randomizeJob =
                                                                                scope.launch {
                                                                                    val randomItem = viewModel.getRandomItem()
                                                                                    if (randomItem != null) {
                                                                                        when (randomItem) {
                                                                                            is SongItem -> {
                                                                                                playerConnection.playQueue(
                                                                                                    if (autoRadioQueue) {
                                                                                                        YouTubeQueue(
                                                                                                            randomItem.endpoint
                                                                                                                ?: WatchEndpoint(
                                                                                                                    videoId = randomItem.id,
                                                                                                                ),
                                                                                                            randomItem.toMediaMetadata(),
                                                                                                        )
                                                                                                    } else {
                                                                                                        ListQueue(
                                                                                                            title = randomItem.title,
                                                                                                            items = listOf(randomItem.toMediaItem())
                                                                                                        )
                                                                                                    }
                                                                                                )
                                                                                            }

                                                                                            is AlbumItem -> {
                                                                                                navController.navigate(
                                                                                                    "album/${randomItem.id}",
                                                                                                )
                                                                                            }

                                                                                            is ArtistItem -> {
                                                                                                navController.navigate(
                                                                                                    "artist/${randomItem.id}",
                                                                                                )
                                                                                            }

                                                                                            is PlaylistItem -> {
                                                                                                navController.navigate(
                                                                                                    "online_playlist/${randomItem.id}",
                                                                                                )
                                                                                            }

                                                                                            is PodcastItem -> {
                                                                                                navController.navigate(
                                                                                                    "online_podcast/${randomItem.id}",
                                                                                                )
                                                                                            }

                                                                                            is EpisodeItem -> {
                                                                                                playerConnection.playQueue(
                                                                                                    ListQueue(
                                                                                                        title = randomItem.title,
                                                                                                        items =
                                                                                                            listOf(
                                                                                                                randomItem
                                                                                                                    .toMediaMetadata()
                                                                                                                    .toMediaItem(),
                                                                                                            ),
                                                                                                    ),
                                                                                                )
                                                                                            }
                                                                                        }
                                                                                    }
                                                                                }
                                                                        }
                                                                    },
                                                                )
                                                            } else if (itemIndex < pageItems.size) {
                                                                val item = pageItems[itemIndex]
                                                                val isPinned = item.id in pinnedSpeedDialIds
                                                                val isItemActive = item.id == currentAlbumId || item.id == currentMediaId

                                                                Box(
                                                                    modifier =
                                                                        Modifier
                                                                            .width(itemWidth)
                                                                            .height(itemWidth)
                                                                            .padding(4.dp),
                                                                ) {
                                                                    SpeedDialGridItem(
                                                                        item = item,
                                                                        isPinned = isPinned,
                                                                        isActive = isItemActive,
                                                                        isPlaying = isPlaying && isItemActive,
                                                                        modifier =
                                                                            Modifier
                                                                                .fillMaxSize()
                                                                                .combinedClickable(
                                                                                    onClick = {
                                                                                        when (item) {
                                                                                            is SongItem -> {
                                                                                                if (!isListenTogetherGuest) {
                                                                                                    playerConnection.playQueue(
                                                                                                        if (autoRadioQueue) {
                                                                                                            YouTubeQueue(
                                                                                                                item.endpoint
                                                                                                                    ?: WatchEndpoint(
                                                                                                                        videoId = item.id,
                                                                                                                    ),
                                                                                                                item.toMediaMetadata(),
                                                                                                            )
                                                                                                        } else {
                                                                                                            ListQueue(
                                                                                                                title = item.title,
                                                                                                                items = listOf(item.toMediaItem())
                                                                                                            )
                                                                                                        }
                                                                                                    )
                                                                                                }
                                                                                            }

                                                                                            is AlbumItem -> {
                                                                                                navController.navigate("album/${item.id}")
                                                                                            }

                                                                                            is ArtistItem -> {
                                                                                                navController.navigate("artist/${item.id}")
                                                                                            }

                                                                                            is PlaylistItem -> {
                                                                                                val rawType = pinnedSpeedDialTypes[item.id]
                                                                                                if (rawType == "LOCAL_PLAYLIST") {
                                                                                                    navController.navigate(
                                                                                                        "local_playlist/${item.id}",
                                                                                                    )
                                                                                                } else {
                                                                                                    navController.navigate(
                                                                                                        "online_playlist/${item.id}",
                                                                                                    )
                                                                                                }
                                                                                            }

                                                                                            is PodcastItem -> {
                                                                                                navController.navigate(
                                                                                                    "online_podcast/${item.id}",
                                                                                                )
                                                                                            }

                                                                                            is EpisodeItem -> {
                                                                                                if (!isListenTogetherGuest) {
                                                                                                    playerConnection.playQueue(
                                                                                                        ListQueue(
                                                                                                            title = item.title,
                                                                                                            items =
                                                                                                                listOf(
                                                                                                                    item
                                                                                                                        .toMediaMetadata()
                                                                                                                        .toMediaItem(),
                                                                                                                ),
                                                                                                        ),
                                                                                                    )
                                                                                                }
                                                                                            }
                                                                                        }
                                                                                    },
                                                                                    onLongClick = {
                                                                                        haptic.performHapticFeedback(
                                                                                            HapticFeedbackType.LongPress,
                                                                                        )
                                                                                        menuState.show {
                                                                                            when (item) {
                                                                                                is SongItem -> {
                                                                                                    YouTubeSongMenu(
                                                                                                        song = item,
                                                                                                        onDismiss = menuState::dismiss,
                                                                                                    )
                                                                                                }

                                                                                                is AlbumItem -> {
                                                                                                    YouTubeAlbumMenu(
                                                                                                        albumItem = item,
                                                                                                        onDismiss = menuState::dismiss,
                                                                                                    )
                                                                                                }

                                                                                                is ArtistItem -> {
                                                                                                    YouTubeArtistMenu(
                                                                                                        artist = item,
                                                                                                        onDismiss = menuState::dismiss,
                                                                                                    )
                                                                                                }

                                                                                                is PlaylistItem -> {
                                                                                                    YouTubePlaylistMenu(
                                                                                                        playlist = item,
                                                                                                        coroutineScope = scope,
                                                                                                        onDismiss = menuState::dismiss,
                                                                                                    )
                                                                                                }

                                                                                                is PodcastItem -> {
                                                                                                    YouTubePlaylistMenu(
                                                                                                        playlist = item.asPlaylistItem(),
                                                                                                        coroutineScope = scope,
                                                                                                        onDismiss = menuState::dismiss,
                                                                                                    )
                                                                                                }

                                                                                                is EpisodeItem -> {
                                                                                                    YouTubeSongMenu(
                                                                                                        song = item.asSongItem(),
                                                                                                        onDismiss = menuState::dismiss,
                                                                                                    )
                                                                                                }
                                                                                            }
                                                                                        }
                                                                                    },
                                                                                ),
                                                                    )
                                                                }
                                                            } else {
                                                                Spacer(modifier = Modifier.width(itemWidth))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        if (totalPages > 1) {
                                            SpeedDialPageIndicator(pagerState = pagerState)
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.QuickPicks -> {
                            if (uniqueQuickPicks.isNotEmpty()) {
                                item(key = "quick_picks_title", contentType = "section_title") {
                                    val quickPicksTitle = stringResource(R.string.quick_picks)
                                    NavigationTitle(
                                        title = quickPicksTitle,
                                        onPlayAllClick =
                                            if (!isListenTogetherGuest) {
                                                {
                                                    playerConnection.playQueue(
                                                        ListQueue(
                                                            title = quickPicksTitle,
                                                            items = uniqueQuickPicks.map { it.toMediaItem() },
                                                        ),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                    )
                                }

                                item(key = "quick_picks_list", contentType = "song_horizontal_grid") {
                                    LazyHorizontalGrid(
                                        state = quickPicksLazyGridState,
                                        rows = GridCells.Fixed(4),
                                        flingBehavior = rememberSnapFlingBehavior(quickPicksSnapLayoutInfoProvider),
                                        contentPadding = horizontalSystemBarsPadding,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(ListItemHeight * 4),
                                        ) {
                                            items(
                                                items = uniqueQuickPicks,
                                                key = { "home_quickpick_${it.id}" },
                                                contentType = { "song_list_item" },
                                            ) { song ->
                                            val isItemActive = song.id == currentMediaId
                                            SongListItem(
                                                song = song,
                                                showInLibraryIcon = true,
                                                isActive = isItemActive,
                                                isPlaying = isPlaying && isItemActive,
                                                isSwipeable = false,
                                                trailingContent = {
                                                    IconButton(
                                                        onClick = {
                                                            menuState.show {
                                                                SongMenu(
                                                                    originalSong = song,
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
                                                                if (!isListenTogetherGuest) {
                                                                    if (isItemActive) {
                                                                        playerConnection.togglePlayPause()
                                                                    } else {
                                                                        playerConnection.playQueue(
                                                                            if (autoRadioQueue) {
                                                                                YouTubeQueue.radio(
                                                                                    song.toMediaMetadata(),
                                                                                )
                                                                            } else {
                                                                                ListQueue(
                                                                                    title = song.title,
                                                                                    items = listOf(song.toMediaItem())
                                                                                )
                                                                            }
                                                                        )
                                                                    }
                                                                }
                                                            },
                                                            onLongClick = {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                menuState.show {
                                                                    SongMenu(
                                                                        originalSong = song,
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
                        }

                        HomeSection.FromTheCommunity -> {
                            communityPlaylists?.takeIf { it.isNotEmpty() }?.let { playlists ->
                                item(key = "community_playlists_title", contentType = "section_title") {
                                    NavigationTitle(
                                        title = stringResource(R.string.from_the_community),
                                    )
                                }

                                item(key = "community_playlists_content", contentType = "community_playlists_row") {
                                    val rowState = remember("community_playlists") {
                                        sectionListStates.getOrPut("community_playlists") { LazyListState() }
                                    }
                                    LazyRow(
                                        state = rowState,
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        items(
                                            items = playlists,
                                            key = { "home_community_playlist_${it.playlist.id}" },
                                            contentType = { "community_playlist_card" },
                                        ) { item ->
                                            CommunityPlaylistCard(
                                                item = item,
                                                onClick = {
                                                    navController.navigate("online_playlist/${item.playlist.id.removePrefix("VL")}")
                                                },
                                                onSongClick = { song ->
                                                    if (!isListenTogetherGuest) {
                                                        playerConnection.playQueue(
                                                            YouTubeQueue(
                                                                song.endpoint ?: WatchEndpoint(videoId = song.id),
                                                                song.toMediaMetadata(),
                                                            ),
                                                        )
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.DailyDiscover -> {
                            dailyDiscover?.takeIf { it.isNotEmpty() }?.let { discoverList ->
                                item(key = "daily_discover_title", contentType = "section_title") {
                                    val title = stringResource(R.string.your_daily_discover)
                                    NavigationTitle(
                                        title = title,
                                        onPlayAllClick = {
                                            val queueItems =
                                                discoverList.mapNotNull {
                                                    (it.recommendation as? SongItem)?.toMediaMetadata()
                                                }

                                            if (queueItems.isNotEmpty()) {
                                                playerConnection.playQueue(
                                                    ListQueue(
                                                        title = title,
                                                        items = queueItems.map { it.toMediaItem() },
                                                    ),
                                                )
                                            }
                                        },
                                    )
                                }

                                item(key = "daily_discover_content", contentType = "daily_discover_carousel") {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(340.dp)
                                                .padding(horizontal = 16.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val carouselState = rememberCarouselState { discoverList.size }
                                        HorizontalMultiBrowseCarousel(
                                            state = carouselState,
                                            preferredItemWidth = 320.dp,
                                            itemSpacing = 16.dp,
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(320.dp),
                                        ) { i ->
                                            val item = discoverList[i]
                                            DailyDiscoverCard(
                                                dailyDiscover = item,
                                                onClick = {
                                                    if (!isListenTogetherGuest) {
                                                        val song = item.recommendation as? SongItem
                                                        val songMetadata = song?.toMediaMetadata()
                                                        if (songMetadata != null) {
                                                            playerConnection.playQueue(
                                                                if (autoRadioQueue) {
                                                                    YouTubeQueue(
                                                                        song.endpoint ?: WatchEndpoint(videoId = song.id),
                                                                        songMetadata,
                                                                    )
                                                                } else {
                                                                    ListQueue(
                                                                        title = song.title,
                                                                        items = listOf(song.toMediaItem())
                                                                    )
                                                                }
                                                            )
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.maskClip(MaterialTheme.shapes.extraLarge),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.KeepListening -> {
                            if (uniqueKeepListening.isNotEmpty()) {
                                item(key = "keep_listening_title", contentType = "section_title") {
                                    NavigationTitle(
                                        title = stringResource(R.string.keep_listening),
                                    )
                                }

                                item(key = "keep_listening_list", contentType = "keep_listening_grid") {
                                    val rows = if (uniqueKeepListening.size > 6) 2 else 1
                                    val gridState = remember("keep_listening_grid") {
                                        sectionGridStates.getOrPut("keep_listening_grid") { LazyGridState() }
                                    }
                                    LazyHorizontalGrid(
                                        state = gridState,
                                        rows = GridCells.Fixed(rows),
                                        contentPadding = horizontalSystemBarsPadding,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(keepListeningRowHeight * rows),
                                    ) {
                                        items(
                                            items = uniqueKeepListening,
                                            key = { "home_keep_listening_${it.id}" },
                                            contentType = { localContentType(it) },
                                        ) { item ->
                                            val isItemActive = when (item) {
                                                is Song -> item.id == currentMediaId
                                                is Album -> item.id == currentAlbumId
                                                else -> false
                                            }
                                            HomeLocalGridItem(
                                                item = item,
                                                isActive = isItemActive,
                                                isPlaying = isPlaying && isItemActive,
                                                isListenTogetherGuest = isListenTogetherGuest,
                                                autoRadioQueue = autoRadioQueue,
                                                playerConnection = playerConnection,
                                                navController = navController,
                                                haptic = haptic,
                                                menuState = menuState,
                                                scope = scope,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.AccountPlaylists -> {
                            if (uniqueAccountPlaylists.isNotEmpty()) {
                                item(key = "account_playlists_title", contentType = "section_title") {
                                    NavigationTitle(
                                        label = stringResource(R.string.mixes),
                                        title = accountName,
                                        thumbnail = {
                                            if (url != null) {
                                                val avatarModel = remember(url, context) {
                                                    ImageRequest
                                                        .Builder(context)
                                                        .data(url.resize(200, 200))
                                                        .memoryCachePolicy(CachePolicy.ENABLED)
                                                        .diskCachePolicy(CachePolicy.ENABLED)
                                                        .diskCacheKey(url)
                                                        .crossfade(false)
                                                        .build()
                                                }
                                                AsyncImage(
                                                    model = avatarModel,
                                                    placeholder = painterResource(id = R.drawable.person),
                                                    error = painterResource(id = R.drawable.person),
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier =
                                                        Modifier
                                                            .size(ListThumbnailSize)
                                                            .clip(CircleShape),
                                                )
                                            } else {
                                                Icon(
                                                    painter = painterResource(id = R.drawable.person),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(ListThumbnailSize),
                                                )
                                            }
                                        },
                                        onClick = {
                                            navController.navigate("account")
                                        },
                                    )
                                }

                                item(key = "account_playlists_list", contentType = "yt_row") {
                                    val rowState = remember("account_playlists") {
                                        sectionListStates.getOrPut("account_playlists") { LazyListState() }
                                    }
                                    LazyRow(
                                        state = rowState,
                                        contentPadding = horizontalSystemBarsPadding,
                                    ) {
                                        items(
                                            items = uniqueAccountPlaylists,
                                            key = { "home_account_playlist_${it.id}" },
                                            contentType = { ytContentType(it) },
                                        ) { item ->
                                            val isItemActive = item.id == currentAlbumId || item.id == currentMediaId
                                            HomeYouTubeGridItem(
                                                item = item,
                                                isActive = isItemActive,
                                                isPlaying = isPlaying && isItemActive,
                                                isListenTogetherGuest = isListenTogetherGuest,
                                                autoRadioQueue = autoRadioQueue,
                                                playerConnection = playerConnection,
                                                navController = navController,
                                                haptic = haptic,
                                                menuState = menuState,
                                                scope = scope,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.ForgottenFavorites -> {
                            if (uniqueForgottenFavorites.isNotEmpty()) {
                                item(key = "forgotten_favorites_title", contentType = "section_title") {
                                    val forgottenFavoritesTitle = stringResource(R.string.forgotten_favorites)
                                    NavigationTitle(
                                        title = forgottenFavoritesTitle,
                                        onPlayAllClick =
                                            if (!isListenTogetherGuest) {
                                                {
                                                    playerConnection.playQueue(
                                                        ListQueue(
                                                            title = forgottenFavoritesTitle,
                                                            items = uniqueForgottenFavorites.map { it.toMediaItem() },
                                                        ),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                    )
                                }

                                item(key = "forgotten_favorites_list", contentType = "song_horizontal_grid") {
                                    // take min in case list size is less than 4
                                    val rows = min(4, uniqueForgottenFavorites.size)
                                    LazyHorizontalGrid(
                                        state = forgottenFavoritesLazyGridState,
                                        rows = GridCells.Fixed(rows),
                                        contentPadding = horizontalSystemBarsPadding,
                                        flingBehavior =
                                            rememberSnapFlingBehavior(
                                                forgottenFavoritesSnapLayoutInfoProvider,
                                            ),
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(ListItemHeight * rows),
                                        ) {
                                            items(
                                                items = uniqueForgottenFavorites,
                                                key = { "home_forgotten_${it.id}" },
                                                contentType = { "song_list_item" },
                                            ) { song ->
                                            val isItemActive = song.id == currentMediaId
                                            SongListItem(
                                                song = song,
                                                showInLibraryIcon = true,
                                                isActive = isItemActive,
                                                isPlaying = isPlaying && isItemActive,
                                                isSwipeable = false,
                                                trailingContent = {
                                                    IconButton(
                                                        onClick = {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            menuState.show {
                                                                SongMenu(
                                                                    originalSong = song,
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
                                                                if (!isListenTogetherGuest) {
                                                                    if (isItemActive) {
                                                                        playerConnection.togglePlayPause()
                                                                    } else {
                                                                        playerConnection.playQueue(
                                                                            if (autoRadioQueue) {
                                                                                YouTubeQueue.radio(
                                                                                    song.toMediaMetadata(),
                                                                                )
                                                                            } else {
                                                                                ListQueue(
                                                                                    title = song.title,
                                                                                    items = listOf(song.toMediaItem())
                                                                                )
                                                                            }
                                                                        )
                                                                    }
                                                                }
                                                            },
                                                            onLongClick = {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                menuState.show {
                                                                    SongMenu(
                                                                        originalSong = song,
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
                        }

                        is HomeSection.SimilarRecommendation -> {
                            val recommendation = similarRecommendations?.getOrNull(section.index)
                            val uniqueItems = processedSimilarItems.getOrNull(section.index).orEmpty()
                            if (recommendation != null && uniqueItems.isNotEmpty()) {
                                item(key = "similar_to_title_${section.index}", contentType = "section_title") {
                                    NavigationTitle(
                                        label = stringResource(R.string.similar_to),
                                        title = recommendation.title.title,
                                        thumbnail =
                                            recommendation.title.thumbnailUrl?.let { thumbnailUrl ->
                                                {
                                                    val shape =
                                                        if (recommendation.title is Artist) {
                                                            CircleShape
                                                        } else {
                                                            RoundedCornerShape(
                                                                ThumbnailCornerRadius,
                                                            )
                                                        }
                                                    val thumbModel = remember(thumbnailUrl, context) {
                                                        ImageRequest.Builder(context)
                                                            .data(thumbnailUrl.resize(200, 200))
                                                            .memoryCachePolicy(CachePolicy.ENABLED)
                                                            .diskCachePolicy(CachePolicy.ENABLED)
                                                            .crossfade(false)
                                                            .build()
                                                    }
                                                    AsyncImage(
                                                        model = thumbModel,
                                                        contentDescription = null,
                                                        modifier =
                                                            Modifier
                                                                .size(ListThumbnailSize)
                                                                .clip(shape),
                                                    )
                                                }
                                            },
                                        onClick = {
                                            when (recommendation.title) {
                                                is Song -> {
                                                    navController.navigate("album/${recommendation.title.album!!.id}")
                                                }

                                                is Album -> {
                                                    navController.navigate("album/${recommendation.title.id}")
                                                }

                                                is Artist -> {
                                                    navController.navigate("artist/${recommendation.title.id}")
                                                }

                                                is Playlist -> {}
                                            }
                                        },
                                    )
                                }

                                item(key = "similar_to_list_${section.index}", contentType = "yt_row") {
                                    val rowKey = "similar_${section.index}"
                                    val rowState = remember(rowKey) {
                                        sectionListStates.getOrPut(rowKey) { LazyListState() }
                                    }
                                    LazyRow(
                                        state = rowState,
                                        contentPadding = horizontalSystemBarsPadding,
                                    ) {
                                        items(
                                            items = uniqueItems,
                                            key = { "home_similar_${it.id}" },
                                            contentType = { ytContentType(it) },
                                        ) { item ->
                                            val isItemActive = item.id == currentAlbumId || item.id == currentMediaId
                                            HomeYouTubeGridItem(
                                                item = item,
                                                isActive = isItemActive,
                                                isPlaying = isPlaying && isItemActive,
                                                isListenTogetherGuest = isListenTogetherGuest,
                                                autoRadioQueue = autoRadioQueue,
                                                playerConnection = playerConnection,
                                                navController = navController,
                                                haptic = haptic,
                                                menuState = menuState,
                                                scope = scope,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        is HomeSection.HomePageSection -> {
                            // Skip HomePageSection rendering when podcast chip is selected
                            // Podcast sections are handled separately with special UI
                            if (selectedChip?.title?.contains("Podcast", ignoreCase = true) == true) {
                                return@forEach
                            }
                            val processed = processedHomeSections.getOrNull(section.index)
                            processed?.let {
                                val sectionData = processed.section
                                val sectionSongs = processed.songs
                                val hasPlayableSongs = sectionSongs.isNotEmpty()
                                val isSongsOnlySection = processed.isSongsOnly

                                item(key = "home_section_title_${section.index}", contentType = "section_title") {
                                    NavigationTitle(
                                        title = sectionData.title,
                                        label = sectionData.label,
                                        thumbnail =
                                            sectionData.thumbnail?.let { thumbnailUrl ->
                                                {
                                                    val shape =
                                                        if (sectionData.endpoint?.isArtistEndpoint == true) {
                                                            CircleShape
                                                        } else {
                                                            RoundedCornerShape(
                                                                ThumbnailCornerRadius,
                                                            )
                                                        }
                                                    val thumbModel = remember(thumbnailUrl, context) {
                                                        ImageRequest.Builder(context)
                                                            .data(thumbnailUrl.resize(200, 200))
                                                            .memoryCachePolicy(CachePolicy.ENABLED)
                                                            .diskCachePolicy(CachePolicy.ENABLED)
                                                            .crossfade(false)
                                                            .build()
                                                    }
                                                    AsyncImage(
                                                        model = thumbModel,
                                                        contentDescription = null,
                                                        modifier =
                                                            Modifier
                                                                .size(ListThumbnailSize)
                                                                .clip(shape),
                                                    )
                                                }
                                            },
                                        onClick =
                                            sectionData.endpoint?.let { endpoint ->
                                                {
                                                    when {
                                                        endpoint.browseId == "FEmusic_moods_and_genres" -> {
                                                            navController.navigate("mood_and_genres")
                                                        }

                                                        // Handle podcast-related browse endpoints
                                                        endpoint.browseId.startsWith("FEmusic_library_non_music_audio") ||
                                                            endpoint.browseId.startsWith("FEmusic_non_music_audio") -> {
                                                            navController.navigate("youtube_browse/${endpoint.browseId}")
                                                        }

                                                        endpoint.params != null -> {
                                                            navController.navigate(
                                                                youtubeBrowseRoute(endpoint.browseId, endpoint.params),
                                                            )
                                                        }

                                                        else -> {
                                                            navController.navigate("browse/${endpoint.browseId}")
                                                        }
                                                    }
                                                }
                                            },
                                        onPlayAllClick =
                                            if (hasPlayableSongs && !isListenTogetherGuest) {
                                                {
                                                    playerConnection.playQueue(
                                                        ListQueue(
                                                            title = sectionData.title,
                                                            items = sectionSongs.map { it.toMediaMetadata().toMediaItem() },
                                                        ),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                    )
                                }

                                if (isSongsOnlySection) {
                                    // Render songs as a horizontal scrollable list (like Quick picks in YouTube Music)
                                    item(key = "home_section_list_${section.index}", contentType = "yt_song_horizontal_grid") {
                                        val gridKey = "section_${section.index}_grid"
                                        val gridState = remember(gridKey) {
                                            sectionGridStates.getOrPut(gridKey) { LazyGridState() }
                                        }
                                        LazyHorizontalGrid(
                                            state = gridState,
                                            rows = GridCells.Fixed(4),
                                            contentPadding = horizontalSystemBarsPadding,
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(ListItemHeight * 4),
                                        ) {
                                            items(
                                                items = processed.uniqueSongs,
                                                key = { "home_section_${section.index}_song_${it.id}" },
                                                contentType = { "yt_song_list_item" },
                                            ) { song ->
                                                val isItemActive = song.id == currentMediaId
                                                YouTubeListItem(
                                                    item = song,
                                                    isActive = isItemActive,
                                                    isPlaying = isPlaying && isItemActive,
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
                                                                    if (!isListenTogetherGuest) {
                                                                        playerConnection.playQueue(
                                                                            if (autoRadioQueue) {
                                                                                YouTubeQueue(
                                                                                    song.endpoint ?: WatchEndpoint(videoId = song.id),
                                                                                    song.toMediaMetadata(),
                                                                                )
                                                                            } else {
                                                                                ListQueue(
                                                                                    title = song.title,
                                                                                    items = listOf(song.toMediaItem())
                                                                                )
                                                                            }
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
                                } else {
                                    // Render mixed content as horizontal grid items (albums, playlists, artists, etc.)
                                    item(key = "home_section_list_${section.index}", contentType = "yt_row") {
                                        val rowKey = "section_${section.index}_row"
                                        val rowState = remember(rowKey) {
                                            sectionListStates.getOrPut(rowKey) { LazyListState() }
                                        }
                                        LazyRow(
                                            state = rowState,
                                            contentPadding = horizontalSystemBarsPadding,
                                        ) {
                                            items(
                                                items = processed.uniqueItems,
                                                key = { "home_section_${section.index}_item_${it.id}" },
                                                contentType = { ytContentType(it) },
                                            ) { item ->
                                                val isItemActive = item.id == currentAlbumId || item.id == currentMediaId
                                                HomeYouTubeGridItem(
                                                    item = item,
                                                    isActive = isItemActive,
                                                    isPlaying = isPlaying && isItemActive,
                                                    isListenTogetherGuest = isListenTogetherGuest,
                                                    autoRadioQueue = autoRadioQueue,
                                                    playerConnection = playerConnection,
                                                    navController = navController,
                                                    haptic = haptic,
                                                    menuState = menuState,
                                                    scope = scope,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.MoodAndGenres -> {
                            // Skip MoodAndGenres when podcast chip is selected
                            if (selectedChip?.title?.contains("Podcast", ignoreCase = true) == true) {
                                return@forEach
                            }
                            if (uniqueMoodAndGenres.isNotEmpty()) {
                                item(key = "mood_and_genres_title", contentType = "section_title") {
                                    NavigationTitle(
                                        title = stringResource(R.string.mood_and_genres),
                                        onClick = {
                                            navController.navigate("mood_and_genres")
                                        },
                                    )
                                }
                                item(key = "mood_and_genres_list", contentType = "mood_and_genres_grid") {
                                    val gridState = remember("mood_and_genres_grid") {
                                        sectionGridStates.getOrPut("mood_and_genres_grid") { LazyGridState() }
                                    }
                                    LazyHorizontalGrid(
                                        state = gridState,
                                        rows = GridCells.Fixed(4),
                                        contentPadding = PaddingValues(6.dp),
                                        modifier =
                                            Modifier
                                                .height((MoodAndGenresButtonHeight + 12.dp) * 4 + 12.dp),
                                    ) {
                                        items(
                                            items = uniqueMoodAndGenres,
                                            key = { "${it.title}_${it.endpoint.browseId}_${it.endpoint.params}" },
                                            contentType = { "mood_and_genres_button" },
                                        ) {
                                            MoodAndGenresButton(
                                                title = it.title,
                                                onClick = {
                                                    navController.navigate(
                                                        youtubeBrowseRoute(it.endpoint.browseId, it.endpoint.params),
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
                            }
                        }
                    }
                }

                // Only show shimmer during initial loading, not for pagination
                if (isLoading && homePage?.sections.isNullOrEmpty()) {
                    item(key = "loading_shimmer", contentType = "loading_shimmer") {
                        ShimmerHost(
                        ) {
                            repeat(2) {
                                TextPlaceholder(
                                    height = 36.dp,
                                    modifier =
                                        Modifier
                                            .padding(12.dp)
                                            .width(250.dp),
                                )
                                LazyRow(
                                    contentPadding = horizontalSystemBarsPadding,
                                ) {
                                    items(4, contentType = { "grid_item_placeholder" }) {
                                        GridItemPlaceHolder()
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
                            repeat(4) {
                                Row {
                                    repeat(2) {
                                        TextPlaceholder(
                                            height = MoodAndGenresButtonHeight,
                                            shape = RoundedCornerShape(6.dp),
                                            modifier =
                                                Modifier
                                                    .padding(horizontal = 12.dp)
                                                    .width(200.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (!isLoading && homeSections.isEmpty()) {
                    item(key = "home_empty_or_error", contentType = "home_empty_or_error") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    painter = painterResource(if (isError) R.drawable.offline else R.drawable.error),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = errorMessage ?: stringResource(R.string.no_internet_connection),
                                    style = MaterialTheme.typography.titleMedium,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = { viewModel.refresh() },
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.replay),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = stringResource(R.string.retry))
                                }
                            }
                        }
                    }
                }
            }

            HideOnScrollFAB(
                visible = allLocalItems.isNotEmpty() || allYtItems.isNotEmpty(),
                lazyListState = lazylistState,
                icon = R.drawable.shuffle,
                onClick = {
                    if (!isListenTogetherGuest) {
                        val local =
                            when {
                                allLocalItems.isNotEmpty() && allYtItems.isNotEmpty() -> Random.nextFloat() < 0.5
                                allLocalItems.isNotEmpty() -> true
                                else -> false
                            }
                        scope.launch(Dispatchers.Main) {
                            if (local) {
                                when (val luckyItem = allLocalItems.random()) {
                                    is Song -> {
                                        playerConnection.playQueue(YouTubeQueue.radio(luckyItem.toMediaMetadata()))
                                    }

                                    is Album -> {
                                        val albumWithSongs =
                                            withContext(Dispatchers.IO) {
                                                database.albumWithSongs(luckyItem.id).first()
                                            }
                                        albumWithSongs?.let {
                                            playerConnection.playQueue(LocalAlbumRadio(it))
                                        }
                                    }

                                    is Artist -> {}

                                    is Playlist -> {}
                                }
                            } else {
                                when (val luckyItem = allYtItems.random()) {
                                    is SongItem -> {
                                        playerConnection.playQueue(YouTubeQueue.radio(luckyItem.toMediaMetadata()))
                                    }

                                    is AlbumItem -> {
                                        playerConnection.playQueue(YouTubeAlbumRadio(luckyItem.playlistId))
                                    }

                                    is ArtistItem -> {
                                        luckyItem.radioEndpoint?.let {
                                            playerConnection.playQueue(YouTubeQueue(it))
                                        }
                                    }

                                    is PlaylistItem -> {
                                        luckyItem.playEndpoint?.let {
                                            playerConnection.playQueue(YouTubeQueue(it))
                                        }
                                    }

                                    is PodcastItem -> {
                                        luckyItem.playEndpoint?.let {
                                            playerConnection.playQueue(YouTubeQueue(it))
                                        }
                                    }

                                    is EpisodeItem -> {
                                        playerConnection.playQueue(
                                            ListQueue(
                                                title = luckyItem.title,
                                                items = listOf(luckyItem.toMediaMetadata().toMediaItem()),
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                onRecognitionClick = {
                    navController.navigate("recognition")
                },
            )
        }
    }

    if (showNameDialog) {
        NameInputDialog(
            currentName = effectiveName,
            onDismiss = {
                viewModel.saveCustomName(effectiveName.takeIf { it != appDisplayName }.orEmpty())
                showNameDialog = false
            },
            onSaveName = { newName ->
                viewModel.saveCustomName(newName)
                showNameDialog = false
            }
        )
    }
}

@Composable
private fun GreetingHeader(
    name: String,
    onEditNameClick: () -> Unit,
) {
    val (greetingResId, emoji) = remember {
        val hour = java.time.LocalTime.now().hour
        when (hour) {
            in 5..11 -> R.string.good_morning to "☀️"
            in 12..16 -> R.string.good_afternoon to "🌤️"
            in 17..21 -> R.string.good_evening to "🌆"
            else -> R.string.good_night to "🌙"
        }
    }
    val greetingText = stringResource(greetingResId)
    val displayName = name.ifBlank { stringResource(R.string.app_name) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .pressScaleEffect(targetScale = 0.96f) { onEditNameClick() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = emoji,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = greetingText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .pressScaleEffect(targetScale = 0.90f) { onEditNameClick() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.edit),
                    contentDescription = stringResource(R.string.edit_name),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun MoodRadioQuickBar(
    onMoodSelected: (MoodType) -> Unit
) {
    val moods = remember { MoodType.entries }

    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items = moods, key = { it.name }, contentType = { "mood_radio_chip" }) { mood ->
            Surface(
                modifier = Modifier.pressScaleEffect(targetScale = 0.93f) { onMoodSelected(mood) },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f),
                border = androidx.compose.foundation.BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                )
            ) {
                Text(
                    text = mood.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

private fun localContentType(item: LocalItem): String =
    when (item) {
        is Song -> "local_song_grid"
        is Album -> "local_album_grid"
        is Artist -> "local_artist_grid"
        is Playlist -> "local_playlist_grid"
    }

private fun ytContentType(item: YTItem): String =
    when (item) {
        is SongItem -> "yt_song_grid"
        is AlbumItem -> "yt_album_grid"
        is ArtistItem -> "yt_artist_grid"
        is PlaylistItem -> "yt_playlist_grid"
        is PodcastItem -> "yt_podcast_grid"
        is EpisodeItem -> "yt_episode_grid"
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeLocalGridItem(
    item: LocalItem,
    isActive: Boolean,
    isPlaying: Boolean,
    isListenTogetherGuest: Boolean,
    autoRadioQueue: Boolean,
    playerConnection: PlayerConnection,
    navController: NavController,
    haptic: HapticFeedback,
    menuState: MenuState,
    scope: CoroutineScope,
) {
    val itemInteractionSource = remember { MutableInteractionSource() }
    when (item) {
        is Song -> {
            SongGridItem(
                song = item,
                interactionSource = itemInteractionSource,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = itemInteractionSource,
                            indication = LocalIndication.current,
                            onClick = {
                                if (!isListenTogetherGuest) {
                                    if (isActive) {
                                        playerConnection.togglePlayPause()
                                    } else {
                                        playerConnection.playQueue(
                                            if (autoRadioQueue) {
                                                YouTubeQueue.radio(item.toMediaMetadata())
                                            } else {
                                                ListQueue(
                                                    title = item.title,
                                                    items = listOf(item.toMediaItem())
                                                )
                                            }
                                        )
                                    }
                                }
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuState.show {
                                    SongMenu(
                                        originalSong = item,
                                        onDismiss = menuState::dismiss,
                                    )
                                }
                            },
                        ),
                isActive = isActive,
                isPlaying = isPlaying,
            )
        }

        is Album -> {
            AlbumGridItem(
                album = item,
                isActive = isActive,
                isPlaying = isPlaying,
                coroutineScope = scope,
                interactionSource = itemInteractionSource,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = itemInteractionSource,
                            indication = LocalIndication.current,
                            onClick = {
                                navController.navigate("album/${item.id}")
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuState.show {
                                    AlbumMenu(
                                        originalAlbum = item,
                                        onDismiss = menuState::dismiss,
                                    )
                                }
                            },
                        ),
            )
        }

        is Artist -> {
            ArtistGridItem(
                artist = item,
                interactionSource = itemInteractionSource,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = itemInteractionSource,
                            indication = LocalIndication.current,
                            onClick = {
                                navController.navigate("artist/${item.id}")
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuState.show {
                                    ArtistMenu(
                                        originalArtist = item,
                                        coroutineScope = scope,
                                        onDismiss = menuState::dismiss,
                                    )
                                }
                            },
                        ),
            )
        }

        is Playlist -> {}
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeYouTubeGridItem(
    item: YTItem,
    isActive: Boolean,
    isPlaying: Boolean,
    isListenTogetherGuest: Boolean,
    autoRadioQueue: Boolean,
    playerConnection: PlayerConnection,
    navController: NavController,
    haptic: HapticFeedback,
    menuState: MenuState,
    scope: CoroutineScope,
) {
    val itemInteractionSource = remember { MutableInteractionSource() }
    YouTubeGridItem(
        item = item,
        isActive = isActive,
        isPlaying = isPlaying,
        coroutineScope = scope,
        thumbnailRatio = 1f,
        interactionSource = itemInteractionSource,
        modifier =
            Modifier
                .combinedClickable(
                    interactionSource = itemInteractionSource,
                    indication = LocalIndication.current,
                    onClick = {
                        when (item) {
                            is SongItem -> {
                                if (!isListenTogetherGuest) {
                                    playerConnection.playQueue(
                                        if (autoRadioQueue) {
                                            YouTubeQueue(
                                                item.endpoint ?: WatchEndpoint(videoId = item.id),
                                                item.toMediaMetadata(),
                                            )
                                        } else {
                                            ListQueue(
                                                title = item.title,
                                                items = listOf(item.toMediaItem())
                                            )
                                        }
                                    )
                                }
                            }

                            is AlbumItem -> navController.navigate("album/${item.id}")
                            is ArtistItem -> navController.navigate("artist/${item.id}")
                            is PlaylistItem -> navController.navigate("online_playlist/${item.id}")
                            is PodcastItem -> navController.navigate("online_podcast/${item.id}")
                            is EpisodeItem -> {
                                if (!isListenTogetherGuest) {
                                    playerConnection.playQueue(
                                        ListQueue(
                                            title = item.title,
                                            items = listOf(item.toMediaMetadata().toMediaItem()),
                                        ),
                                    )
                                }
                            }
                        }
                    },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuState.show {
                            when (item) {
                                is SongItem -> YouTubeSongMenu(song = item, onDismiss = menuState::dismiss)
                                is AlbumItem -> YouTubeAlbumMenu(albumItem = item, onDismiss = menuState::dismiss)
                                is ArtistItem -> YouTubeArtistMenu(artist = item, onDismiss = menuState::dismiss)
                                is PlaylistItem -> YouTubePlaylistMenu(playlist = item, coroutineScope = scope, onDismiss = menuState::dismiss)
                                is PodcastItem -> YouTubePlaylistMenu(playlist = item.asPlaylistItem(), coroutineScope = scope, onDismiss = menuState::dismiss)
                                is EpisodeItem -> YouTubeSongMenu(song = item.asSongItem(), onDismiss = menuState::dismiss)
                            }
                        }
                    },
                ),
    )
}

@Composable
private fun SpeedDialRandomizeSlot(
    itemWidth: androidx.compose.ui.unit.Dp,
    isRandomizingFlow: kotlinx.coroutines.flow.StateFlow<Boolean>,
    onClick: (Boolean) -> Unit,
) {
    val isRandomizing by isRandomizingFlow.collectAsStateWithLifecycle()
    Box(
        modifier =
            Modifier
                .width(itemWidth)
                .height(itemWidth)
                .padding(4.dp),
    ) {
        RandomizeGridItem(
            isLoading = isRandomizing,
            onClick = { onClick(isRandomizing) },
        )
    }
}

@Composable
private fun SpeedDialPageIndicator(pagerState: PagerState) {
    Row(
        modifier =
            Modifier
                .height(24.dp)
                .fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(pagerState.pageCount) { iteration ->
            val color =
                if (pagerState.currentPage == iteration) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                }
            Box(
                modifier =
                    Modifier
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(color)
                        .size(8.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HomeWrappedCard(
    visible: Boolean,
    wrappedManager: com.metrolist.music.ui.screens.wrapped.WrappedManager,
    onOpenWrapped: () -> Unit,
) {
    AnimatedVisibility(visible = visible) {
        val wrappedState by wrappedManager.state.collectAsStateWithLifecycle()
        val isWrappedDataReady = wrappedState.isDataReady
        Card(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            colors =
                CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (isWrappedDataReady) {
                    val bbhFont =
                        try {
                            FontFamily(Font(R.font.bbh_bartle_regular))
                        } catch (e: Exception) {
                            FontFamily.Default
                        }
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.wrapped_ready_title),
                            style =
                                MaterialTheme.typography.headlineLarge.copy(
                                    fontFamily = bbhFont,
                                    textAlign = TextAlign.Center,
                                ),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.wrapped_ready_subtitle),
                            style =
                                MaterialTheme.typography.bodyLarge.copy(
                                    textAlign = TextAlign.Center,
                                ),
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = onOpenWrapped) {
                            Text(stringResource(R.string.open))
                        }
                    }
                } else {
                    ContainedLoadingIndicator()
                }
            }
        }
    }
}

@Composable
private fun NameInputDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onSaveName: (String) -> Unit
) {
    val appName = stringResource(R.string.app_name)
    var nameInput by remember { mutableStateOf(currentName.takeIf { it != appName }.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.welcome_to_sargam),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.enter_name_prompt),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(stringResource(R.string.name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSaveName(nameInput.trim())
                    onDismiss()
                },
                enabled = nameInput.isNotBlank()
            ) {
                Text(stringResource(R.string.save_name))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}
