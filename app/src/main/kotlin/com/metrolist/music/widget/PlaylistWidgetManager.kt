/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.auth.SessionIdentity
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PlaylistWidgetManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val userSessionDataManager: UserSessionDataManager,
) {
    private val imageLoader
        get() = context.imageLoader
    private val stateMutex = Mutex()
    private val renderMutex = Mutex()
    private val artworkCacheLock = Any()

    private var cachedArtworkUri: String? = null
    private var cachedAlbumArt: Bitmap? = null
    private var cachedRoundedAlbumArt: Bitmap? = null
    private var cachedRoundedSource: Bitmap? = null
    private val fallbackArtworkCache = ConcurrentHashMap<FallbackArtworkKey, Bitmap>()
    private val roundedAppIconCache = ConcurrentHashMap<Int, Bitmap>()

    private var lastSessionUid: String? = null

    private var lastWidgetState = idleWidgetState()

    private var stateGeneration: Long = 0L
    private var quickPickGeneration: Long = 0L

    init {
        observeQuickPickChanges()
    }

    private fun idleWidgetState() = WidgetState(
        title = context.getString(R.string.not_playing),
        artist = context.getString(R.string.choose_something_below),
        artworkUri = null,
        isPlaying = false,
        isLiked = false,
        duration = 0,
        currentPosition = 0,
    )

    fun clearArtworkCache() {
        synchronized(artworkCacheLock) {
            clearArtworkCacheLocked()
        }
    }

    private fun clearArtworkCacheLocked() {
        cachedArtworkUri = null
        cachedAlbumArt = null
        cachedRoundedAlbumArt = null
        cachedRoundedSource = null
    }

    suspend fun updateIdleWidgets() {
        val plan = stateMutex.withLock {
            clearArtworkCache()
            val idle = idleWidgetState()
            prepareWidgetUpdateLocked(
                title = idle.title,
                artist = idle.artist,
                artworkUri = idle.artworkUri,
                isPlaying = idle.isPlaying,
                isLiked = idle.isLiked,
                duration = idle.duration,
                currentPosition = idle.currentPosition,
            )
        }
        executeRenderPlan(plan)
    }

    suspend fun updateIdleWidget(
        appWidgetId: Int,
        options: Bundle,
    ) {
        val plan = stateMutex.withLock {
            val currentUid = userSessionDataManager.workspaceKey
            val isSignedIn = currentUid != null
            val state = if (isSignedIn && lastSessionUid == currentUid) {
                lastWidgetState
            } else {
                lastSessionUid = if (isSignedIn) currentUid else null
                clearArtworkCache()
                idleWidgetState().also {
                    lastWidgetState = it
                    stateGeneration++
                }
            }
            val (artUri, artBitmap) = synchronized(artworkCacheLock) {
                cachedArtworkUri to cachedAlbumArt
            }
            RenderPlan(
                targetGeneration = stateGeneration,
                targetQuickPickGeneration = null,
                targetUid = currentUid,
                state = state,
                cachedArtworkUri = artUri,
                cachedAlbumArt = artBitmap,
            )
        }

        val appWidgetManager = AppWidgetManager.getInstance(context)
        val isSignedIn = plan.targetUid != null
        val (fetchedAlbumArt, needsArtworkCacheUpdate) = resolveAlbumArtOutsideLock(plan, isSignedIn)
        val quickPicks = if (isSignedIn) buildQuickPicks(plan.targetUid) else emptyList()
        val maxQuickPicks = balancedDisplayCount(quickPicks.size, maxQuickPicksForSize(options))
        val quickPickBitmaps = preloadQuickPickBitmaps(quickPicks, maxQuickPicks)
        val roundedAlbumArt = prepareRoundedAlbumArtOutsideLock(
            plan = plan,
            isSignedIn = isSignedIn,
            fetchedAlbumArt = fetchedAlbumArt,
            needsArtworkCacheUpdate = needsArtworkCacheUpdate,
        )
        val views = createRemoteViews(
            options = options,
            title = plan.state.title,
            artist = plan.state.artist,
            roundedAlbumArt = roundedAlbumArt,
            isPlaying = plan.state.isPlaying,
            isLiked = plan.state.isLiked,
            duration = plan.state.duration,
            currentPosition = plan.state.currentPosition,
            quickPicks = quickPicks,
            quickPickBitmaps = quickPickBitmaps,
        )

        renderMutex.withLock {
            val committed = stateMutex.withLock {
                if (!isPlanStillCurrentLocked(plan)) {
                    return@withLock false
                }
                commitArtworkCacheLocked(
                    isSignedIn = isSignedIn,
                    artworkUri = plan.state.artworkUri,
                    fetchedAlbumArt = fetchedAlbumArt,
                    roundedAlbumArt = roundedAlbumArt,
                    needsArtworkCacheUpdate = needsArtworkCacheUpdate,
                )
                true
            }
            if (committed) {
                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }
    }

    suspend fun onSessionChanged(activeUid: String?) {
        val plan = stateMutex.withLock {
            prepareSessionChangedLocked(activeUid)
        }
        executeRenderPlan(plan)
    }

    private fun prepareSessionChangedLocked(activeUid: String?): RenderPlan {
        val currentUid = userSessionDataManager.workspaceKey
        val isSignedIn = activeUid != null && currentUid == activeUid
        val changed = activeUid == null || !isSignedIn || activeUid != lastSessionUid
        lastSessionUid = if (isSignedIn) activeUid else null
        if (changed) {
            clearArtworkCache()
            lastWidgetState = idleWidgetState()
        }
        val targetGen = ++stateGeneration
        val (artUri, artBitmap) = synchronized(artworkCacheLock) {
            cachedArtworkUri to cachedAlbumArt
        }
        return RenderPlan(
            targetGeneration = targetGen,
            targetQuickPickGeneration = null,
            targetUid = if (isSignedIn) activeUid else null,
            state = lastWidgetState,
            cachedArtworkUri = artUri,
            cachedAlbumArt = artBitmap,
        )
    }

    private fun prepareWidgetUpdateLocked(
        title: String,
        artist: String,
        artworkUri: String?,
        isPlaying: Boolean,
        isLiked: Boolean,
        duration: Long,
        currentPosition: Long,
    ): RenderPlan {
        val currentUid = userSessionDataManager.workspaceKey
        val isSignedIn = currentUid != null
        val effectiveState = if (isSignedIn) {
            if (lastSessionUid != currentUid) {
                clearArtworkCache()
                lastSessionUid = currentUid
            }
            WidgetState(
                title = title,
                artist = artist,
                artworkUri = artworkUri,
                isPlaying = isPlaying,
                isLiked = isLiked,
                duration = duration,
                currentPosition = currentPosition,
            )
        } else {
            lastSessionUid = null
            clearArtworkCache()
            idleWidgetState()
        }
        lastWidgetState = effectiveState
        val targetGen = ++stateGeneration
        val (artUri, artBitmap) = synchronized(artworkCacheLock) {
            cachedArtworkUri to cachedAlbumArt
        }
        return RenderPlan(
            targetGeneration = targetGen,
            targetQuickPickGeneration = null,
            targetUid = currentUid,
            state = effectiveState,
            cachedArtworkUri = artUri,
            cachedAlbumArt = artBitmap,
        )
    }

    private fun prepareQuickPickRefreshLocked(currentUid: String): RenderPlan {
        val targetQuickPickGen = ++quickPickGeneration
        val (artUri, artBitmap) = synchronized(artworkCacheLock) {
            cachedArtworkUri to cachedAlbumArt
        }
        return RenderPlan(
            targetGeneration = stateGeneration,
            targetQuickPickGeneration = targetQuickPickGen,
            targetUid = currentUid,
            state = lastWidgetState,
            cachedArtworkUri = artUri,
            cachedAlbumArt = artBitmap,
        )
    }

    private fun isPlanStillCurrentLocked(plan: RenderPlan): Boolean {
        if (stateGeneration != plan.targetGeneration) return false
        if (plan.targetQuickPickGeneration != null && quickPickGeneration != plan.targetQuickPickGeneration) {
            return false
        }
        return userSessionDataManager.workspaceKey == plan.targetUid
    }

    suspend fun updateWidgets(
        title: String,
        artist: String,
        artworkUri: String?,
        isPlaying: Boolean,
        isLiked: Boolean,
        duration: Long = 0,
        currentPosition: Long = 0,
    ) {
        val plan = stateMutex.withLock {
            prepareWidgetUpdateLocked(
                title = title,
                artist = artist,
                artworkUri = artworkUri,
                isPlaying = isPlaying,
                isLiked = isLiked,
                duration = duration,
                currentPosition = currentPosition,
            )
        }
        executeRenderPlan(plan)
    }

    private suspend fun executeRenderPlan(plan: RenderPlan) {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        val componentName = ComponentName(context, PlaylistWidgetReceiver::class.java)
        val widgetIds = appWidgetManager.getAppWidgetIds(componentName)
        if (widgetIds.isEmpty()) return

        val widgetOptions = widgetIds.map { it to appWidgetManager.getAppWidgetOptions(it) }
        val isSignedIn = plan.targetUid != null
        val (fetchedAlbumArt, needsArtworkCacheUpdate) = resolveAlbumArtOutsideLock(plan, isSignedIn)
        val quickPicks = if (isSignedIn) buildQuickPicks(plan.targetUid) else emptyList()
        val maxQuickPicks = widgetOptions.maxOfOrNull { (_, options) ->
            balancedDisplayCount(quickPicks.size, maxQuickPicksForSize(options))
        } ?: 0
        val quickPickBitmaps = preloadQuickPickBitmaps(quickPicks, maxQuickPicks)
        val roundedAlbumArt = prepareRoundedAlbumArtOutsideLock(
            plan = plan,
            isSignedIn = isSignedIn,
            fetchedAlbumArt = fetchedAlbumArt,
            needsArtworkCacheUpdate = needsArtworkCacheUpdate,
        )
        val preparedViews = widgetOptions.map { (widgetId, options) ->
            widgetId to createRemoteViews(
                options = options,
                title = plan.state.title,
                artist = plan.state.artist,
                roundedAlbumArt = roundedAlbumArt,
                isPlaying = plan.state.isPlaying,
                isLiked = plan.state.isLiked,
                duration = plan.state.duration,
                currentPosition = plan.state.currentPosition,
                quickPicks = quickPicks,
                quickPickBitmaps = quickPickBitmaps,
            )
        }

        renderMutex.withLock {
            val committed = stateMutex.withLock {
                if (!isPlanStillCurrentLocked(plan)) {
                    return@withLock false
                }
                commitArtworkCacheLocked(
                    isSignedIn = isSignedIn,
                    artworkUri = plan.state.artworkUri,
                    fetchedAlbumArt = fetchedAlbumArt,
                    roundedAlbumArt = roundedAlbumArt,
                    needsArtworkCacheUpdate = needsArtworkCacheUpdate,
                )
                true
            }
            if (committed) {
                preparedViews.forEach { (widgetId, views) ->
                    appWidgetManager.updateAppWidget(widgetId, views)
                }
            }
        }
    }

    private suspend fun resolveAlbumArtOutsideLock(
        plan: RenderPlan,
        isSignedIn: Boolean,
    ): Pair<Bitmap?, Boolean> {
        val artworkUri = plan.state.artworkUri
        if (!isSignedIn || artworkUri == null) {
            return null to false
        }
        if (artworkUri == plan.cachedArtworkUri && plan.cachedAlbumArt != null) {
            return plan.cachedAlbumArt to false
        }
        return loadBitmap(artworkUri, 240) to true
    }

    private suspend fun preloadQuickPickBitmaps(
        quickPicks: List<QuickPick>,
        maxCount: Int,
    ): Map<String, Bitmap?> {
        if (maxCount <= 0 || quickPicks.isEmpty()) return emptyMap()
        val result = HashMap<String, Bitmap?>(maxCount)
        quickPicks.take(maxCount).forEach { item ->
            result[item.key] = item.thumbnailUrl?.let { loadBitmap(it, 180) }
        }
        return result
    }

    private fun prepareRoundedAlbumArtOutsideLock(
        plan: RenderPlan,
        isSignedIn: Boolean,
        fetchedAlbumArt: Bitmap?,
        needsArtworkCacheUpdate: Boolean,
    ): Bitmap? {
        if (!isSignedIn || plan.state.artworkUri == null || fetchedAlbumArt == null) {
            return null
        }
        if (!needsArtworkCacheUpdate) {
            synchronized(artworkCacheLock) {
                val cached = cachedRoundedAlbumArt
                if (cached != null && cachedRoundedSource === fetchedAlbumArt) {
                    return cached
                }
            }
        }
        return getRoundedCornerBitmap(fetchedAlbumArt, 36f)
    }

    private fun commitArtworkCacheLocked(
        isSignedIn: Boolean,
        artworkUri: String?,
        fetchedAlbumArt: Bitmap?,
        roundedAlbumArt: Bitmap?,
        needsArtworkCacheUpdate: Boolean,
    ) = synchronized(artworkCacheLock) {
        if (!isSignedIn || artworkUri == null) {
            clearArtworkCacheLocked()
            return@synchronized
        }
        if (needsArtworkCacheUpdate) {
            cachedAlbumArt = fetchedAlbumArt
            cachedArtworkUri = artworkUri.takeIf { fetchedAlbumArt != null }
        }
        if (fetchedAlbumArt != null && roundedAlbumArt != null) {
            cachedRoundedSource = fetchedAlbumArt
            cachedRoundedAlbumArt = roundedAlbumArt
        } else if (needsArtworkCacheUpdate) {
            cachedRoundedSource = null
            cachedRoundedAlbumArt = null
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeQuickPickChanges() {
        combine(
            database.speedDialDao.getAll().map { items ->
                items.map { item ->
                    SpeedDialSnapshot(
                        type = item.type,
                        id = item.id,
                        title = item.title,
                        thumbnailUrl = item.thumbnailUrl,
                    )
                }
            },
            database.playlistsByCreateDateAsc().map { playlists ->
                playlists.map { playlist ->
                    PlaylistSnapshot(
                        id = playlist.playlist.id,
                        browseId = playlist.playlist.browseId,
                        name = playlist.playlist.name,
                        thumbnailUrl = playlist.thumbnails.firstOrNull(),
                        isLocal = playlist.playlist.isLocal,
                    )
                }
            },
            database.likedSongsByCreateDateAsc().map { songs ->
                songs.map { song ->
                    SongSnapshot(
                        id = song.id,
                        thumbnailUrl = song.thumbnailUrl,
                    )
                }
            },
            database.downloadedSongsByCreateDateAsc().map { songs ->
                songs.map { song ->
                    SongSnapshot(
                        id = song.id,
                        thumbnailUrl = song.thumbnailUrl,
                    )
                }
            },
            database.mostPlayedSongs(fromTimeStamp = LocalDateTime.of(1970, 1, 1, 0, 0), limit = 50, offset = 0, toTimeStamp = LocalDateTime.now()).map { songs ->
                songs.map { song ->
                    SongSnapshot(
                        id = song.id,
                        thumbnailUrl = song.thumbnailUrl,
                    )
                }
            },
            userSessionDataManager.sessionIdentity.map { identity ->
                when (identity) {
                    SessionIdentity.SignedOut -> null
                    is SessionIdentity.LocalGuest ->
                        "${UserSessionDataManager.LOCAL_GUEST_WORKSPACE_PREFIX}${identity.localGuestId}"
                    is SessionIdentity.GoogleAuthenticated -> identity.uid
                }
            }.distinctUntilChanged(),
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            QuickPickSnapshot(
                speedDial = args[0] as List<SpeedDialSnapshot>,
                playlists = args[1] as List<PlaylistSnapshot>,
                likedSongs = args[2] as List<SongSnapshot>,
                downloadedSongs = args[3] as List<SongSnapshot>,
                topSongs = args[4] as List<SongSnapshot>,
                activeUid = args[5] as String?,
            )
        }
            .distinctUntilChanged()
            .debounce(500L)
            .onEach { snapshot ->
                try {
                    val plan = stateMutex.withLock {
                        val currentUid = userSessionDataManager.workspaceKey
                        when {
                            currentUid == null && lastSessionUid == null -> null
                            currentUid == null || currentUid != lastSessionUid -> prepareSessionChangedLocked(currentUid)
                            snapshot.activeUid == currentUid -> prepareQuickPickRefreshLocked(currentUid)
                            else -> null
                        }
                    }
                    if (plan != null) {
                        executeRenderPlan(plan)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag("PlaylistWidgetManager").w(e, "Failed handling quick pick snapshot")
                }
            }
            .launchIn(applicationScope)
    }

    private fun createRemoteViews(
        options: Bundle,
        title: String,
        artist: String,
        roundedAlbumArt: Bitmap?,
        isPlaying: Boolean,
        isLiked: Boolean,
        duration: Long,
        currentPosition: Long,
        quickPicks: List<QuickPick>,
        quickPickBitmaps: Map<String, Bitmap?>,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_playlist)

        views.setTextViewText(R.id.widget_playlist_song_title, title)
        views.setTextViewText(R.id.widget_playlist_artist_name, artist)

        if (roundedAlbumArt != null) {
            views.setImageViewBitmap(R.id.widget_playlist_album_art, roundedAlbumArt)
        } else {
            views.setImageViewBitmap(R.id.widget_playlist_album_art, getRoundedAppIcon(36f))
        }

        val playPauseIcon = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        views.setImageViewResource(R.id.widget_playlist_play_pause, playPauseIcon)
        views.setImageViewResource(
            R.id.widget_playlist_like_button,
            if (isLiked) R.drawable.ic_widget_heart_nav else R.drawable.ic_widget_heart_outline_nav,
        )

        val progressLevel = if (duration > 0) {
            ((currentPosition.toDouble() / duration.toDouble()) * 10000).toInt().coerceIn(0, 10000)
        } else {
            0
        }
        views.setInt(R.id.widget_playlist_progress_fill, "setImageLevel", progressLevel)

        views.setOnClickPendingIntent(R.id.widget_playlist_album_art, getOpenAppIntent())
        views.setOnClickPendingIntent(
            R.id.widget_playlist_prev_container,
            getMusicWidgetIntent(MusicWidgetReceiver.ACTION_PREVIOUS, 501),
        )
        views.setOnClickPendingIntent(
            R.id.widget_playlist_play_pause_container,
            getMusicWidgetIntent(MusicWidgetReceiver.ACTION_PLAY_PAUSE, 502),
        )
        views.setOnClickPendingIntent(
            R.id.widget_playlist_next_container,
            getMusicWidgetIntent(MusicWidgetReceiver.ACTION_NEXT, 503),
        )
        views.setOnClickPendingIntent(
            R.id.widget_playlist_like_button,
            getMusicWidgetIntent(MusicWidgetReceiver.ACTION_LIKE, 504),
        )

        bindQuickPicks(views, options, quickPicks, quickPickBitmaps)
        return views
    }

    private fun bindQuickPicks(
        views: RemoteViews,
        options: Bundle,
        quickPicks: List<QuickPick>,
        quickPickBitmaps: Map<String, Bitmap?>,
    ) {
        val maxItems = maxQuickPicksForSize(options)
        val displayCount = balancedDisplayCount(quickPicks.size, maxItems)
        val visiblePicks = quickPicks.take(displayCount)
        val visibleSlots = (0 until displayCount).toSet()
        val reservedEmptySlots = reservedEmptySlotsFor(displayCount)

        views.setViewVisibility(
            R.id.widget_playlist_quick_picks_section,
            if (displayCount > 0) View.VISIBLE else View.GONE,
        )
        views.setViewVisibility(
            R.id.widget_playlist_row_2,
            if (displayCount > 4) View.VISIBLE else View.GONE,
        )

        cardSlots.forEachIndexed { index, slot ->
            val visibility = when {
                index in visibleSlots -> View.VISIBLE
                index in reservedEmptySlots -> View.INVISIBLE
                else -> View.GONE
            }
            views.setViewVisibility(slot.containerId, visibility)
        }

        visiblePicks.forEachIndexed { index, item ->
            val slot = cardSlots[index]
            views.setTextViewText(slot.titleId, item.title)
            views.setImageViewResource(slot.playIconId, R.drawable.ic_widget_play_low)
            views.setImageViewBitmap(
                slot.artworkId,
                quickPickBitmaps[item.key]
                    ?.let { getRoundedCornerBitmap(it, 30f) }
                    ?: getFallbackArtwork(item, 30f),
            )
            views.setOnClickPendingIntent(slot.containerId, getOpenTargetIntent(item))
            views.setOnClickPendingIntent(slot.playContainerId, getPlayTargetIntent(item))
        }
    }
    // Pick the widget size bucket for the shortcut grid
    private fun maxQuickPicksForSize(options: Bundle): Int {
        val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)

        return when {
            minWidth < 210 -> 0
            minHeight < 330 -> 4
            minWidth >= 360 -> 8
            else -> 4
        }
    }
    // The widget intentionally avoids an incomplete second row:
    // show up to 4 playlists in one row, collapse 5-7 to 4, and only use two rows when 8 are available
    private fun balancedDisplayCount(available: Int, maxItems: Int): Int {
        val capped = minOf(available, maxItems, 8)
        return when {
            capped >= 8 -> 8
            capped >= 4 -> 4
            else -> capped
        }
    }


    private fun reservedEmptySlotsFor(displayCount: Int): Set<Int> = when (displayCount) {
        1 -> setOf(1, 2, 3)
        2 -> setOf(2, 3)
        3 -> setOf(3)
        else -> emptySet()
    }

    private suspend fun buildQuickPicks(expectedUid: String?): List<QuickPick> = withContext(Dispatchers.IO) {
        if (expectedUid == null || userSessionDataManager.workspaceKey != expectedUid) {
            return@withContext emptyList()
        }
        val (speedDialItems, savedPlaylists, likedSongs, downloadedSongs, topSongs) = try {
            coroutineScope {
                val speedDialItemsDeferred = async { database.speedDialDao.getAll().first() }
                val savedPlaylistsDeferred = async { database.playlistsByCreateDateAsc().first() }
                val likedSongsDeferred = async { database.likedSongsByCreateDateAsc().first() }
                val downloadedSongsDeferred = async { database.downloadedSongsByCreateDateAsc().first() }
                val topSongsDeferred = async {
                    database.mostPlayedSongs(
                        fromTimeStamp = LocalDateTime.of(1970, 1, 1, 0, 0),
                        limit = 50,
                        offset = 0,
                        toTimeStamp = LocalDateTime.now(),
                    ).first()
                }
                QuickPicksDbSnapshot(
                    speedDialItems = speedDialItemsDeferred.await(),
                    savedPlaylists = savedPlaylistsDeferred.await(),
                    likedSongs = likedSongsDeferred.await(),
                    downloadedSongs = downloadedSongsDeferred.await(),
                    topSongs = topSongsDeferred.await(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag("PlaylistWidgetManager").w(e, "Failed loading quick picks during session/database transition")
            return@withContext emptyList()
        }
        if (userSessionDataManager.workspaceKey != expectedUid) {
            return@withContext emptyList()
        }

        val result = mutableListOf<QuickPick>()
        val seen = mutableSetOf<String>()

        fun add(item: QuickPick) {
            if (seen.add(item.key)) result += item
        }

        speedDialItems
            .filter { it.type == "PLAYLIST" || it.type == "LOCAL_PLAYLIST" }
            .forEach { item ->
                if (item.type == "LOCAL_PLAYLIST") {
                    add(
                        QuickPick(
                            key = "local:${item.id}",
                            targetType = PlaylistWidgetReceiver.TARGET_TYPE_LOCAL,
                            targetId = item.id,
                            title = item.title,
                            thumbnailUrl = item.thumbnailUrl,
                            fallbackIconRes = R.drawable.playlist_play,
                        ),
                    )
                } else {
                    val saved = savedPlaylists.firstOrNull {
                        it.playlist.browseId == item.id || it.playlist.id == item.id
                    }
                    if (saved != null) {
                        add(saved.toQuickPick())
                    } else {
                        add(
                            QuickPick(
                                key = "online:${item.id}",
                                targetType = PlaylistWidgetReceiver.TARGET_TYPE_ONLINE,
                                targetId = item.id,
                                title = item.title,
                                thumbnailUrl = item.thumbnailUrl,
                                fallbackIconRes = R.drawable.playlist_play,
                            ),
                        )
                    }
                }
            }

        savedPlaylists
            .filter { it.playlist.browseId == null || it.playlist.isLocal }
            .forEach { add(it.toQuickPick()) }

        savedPlaylists
            .filter { it.playlist.browseId != null && !it.playlist.isLocal }
            .forEach { add(it.toQuickPick()) }

        if (likedSongs.isNotEmpty()) {
            add(
                QuickPick(
                    key = "auto:liked",
                    targetType = PlaylistWidgetReceiver.TARGET_TYPE_LIKED,
                    targetId = PlaylistWidgetReceiver.TARGET_TYPE_LIKED,
                    title = context.getString(R.string.liked_songs),
                    thumbnailUrl = likedSongs.firstOrNull()?.thumbnailUrl,
                    fallbackIconRes = R.drawable.ic_widget_heart_nav,
                ),
            )
        }

        if (downloadedSongs.isNotEmpty()) {
            add(
                QuickPick(
                    key = "auto:downloaded",
                    targetType = PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED,
                    targetId = PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED,
                    title = context.getString(R.string.downloaded_songs),
                    thumbnailUrl = downloadedSongs.firstOrNull()?.thumbnailUrl,
                    fallbackIconRes = R.drawable.cached,
                ),
            )
        }

        if (topSongs.isNotEmpty()) {
            add(
                QuickPick(
                    key = "auto:top50",
                    targetType = PlaylistWidgetReceiver.TARGET_TYPE_TOP,
                    targetId = "50",
                    title = context.getString(R.string.my_top),
                    thumbnailUrl = topSongs.firstOrNull()?.thumbnailUrl,
                    fallbackIconRes = R.drawable.trending_up,
                ),
            )
        }

        result
    }

    private fun Playlist.toQuickPick(): QuickPick {
        val browseId = playlist.browseId
        val isOnline = browseId != null && !playlist.isLocal
        return QuickPick(
            key = if (isOnline) "online:$browseId" else "local:${playlist.id}",
            targetType = if (isOnline) {
                PlaylistWidgetReceiver.TARGET_TYPE_ONLINE
            } else {
                PlaylistWidgetReceiver.TARGET_TYPE_LOCAL
            },
            targetId = browseId ?: playlist.id,
            title = playlist.name,
            thumbnailUrl = thumbnails.firstOrNull(),
            fallbackIconRes = R.drawable.playlist_play,
        )
    }



    private suspend fun loadBitmap(uri: String, size: Int): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val request = ImageRequest.Builder(context)
                .data(uri)
                .size(size, size)
                .allowHardware(false)
                .crossfade(false)
                .build()
            imageLoader.execute(request).image?.toBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun getRoundedCornerBitmap(bitmap: Bitmap, cornerRadius: Float): Bitmap {
        val size = minOf(bitmap.width, bitmap.height)
        val xOffset = (bitmap.width - size) / 2
        val yOffset = (bitmap.height - size) / 2
        val squareBitmap = Bitmap.createBitmap(bitmap, xOffset, yOffset, size, size)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
            shader = BitmapShader(squareBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
        if (squareBitmap != bitmap) squareBitmap.recycle()
        return output
    }

    private fun getFallbackArtwork(item: QuickPick, cornerRadius: Float): Bitmap {
        val cacheKey = FallbackArtworkKey(
            targetType = item.targetType,
            fallbackIconRes = item.fallbackIconRes,
            cornerRadius = cornerRadius.toInt(),
        )

        fallbackArtworkCache[cacheKey]?.let { return it }

        val size = 300
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val background = Paint().apply {
            isAntiAlias = true
            color = when (item.targetType) {
                PlaylistWidgetReceiver.TARGET_TYPE_LIKED -> Color.rgb(198, 40, 86)
                PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED -> Color.rgb(38, 128, 118)
                PlaylistWidgetReceiver.TARGET_TYPE_TOP -> Color.rgb(122, 86, 178)
                else -> Color.rgb(66, 72, 86)
            }
        }
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, background)

        val icon = runCatching {
            context.getDrawable(item.fallbackIconRes)?.mutate()
        }.getOrNull()
        icon?.setTint(Color.WHITE)
        val iconSize = 128
        val iconOffset = (size - iconSize) / 2
        icon?.setBounds(iconOffset, iconOffset, iconOffset + iconSize, iconOffset + iconSize)
        icon?.draw(canvas)

        fallbackArtworkCache[cacheKey] = bitmap
        return bitmap
    }

    private fun getRoundedAppIcon(cornerRadius: Float): Bitmap {
        val cacheKey = cornerRadius.toInt()
        roundedAppIconCache[cacheKey]?.let { return it }

        val drawable = runCatching {
            context.packageManager.getApplicationIcon(context.packageName)
        }.getOrElse {
            runCatching { context.packageManager.getApplicationIcon(context.applicationInfo) }.getOrNull()
        }
        val size = 300
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable?.apply {
            setBounds(0, 0, size, size)
            draw(canvas)
        }

        return getRoundedCornerBitmap(bitmap, cornerRadius).also {
            roundedAppIconCache[cacheKey] = it
        }
    }

    private fun getOpenAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
        return PendingIntent.getActivity(
            context,
            500,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun getOpenTargetIntent(item: QuickPick): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_WIDGET_TARGET
            putExtra(MainActivity.EXTRA_WIDGET_TARGET_TYPE, item.targetType)
            putExtra(MainActivity.EXTRA_WIDGET_TARGET_ID, item.targetId)
        }
        return PendingIntent.getActivity(
            context,
            item.key.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun getPlayTargetIntent(item: QuickPick): PendingIntent {
        val intent = Intent(context, PlaylistWidgetReceiver::class.java).apply {
            action = PlaylistWidgetReceiver.ACTION_PLAY_TARGET
            putExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE, item.targetType)
            putExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID, item.targetId)
            putExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TITLE, item.title)
        }
        return PendingIntent.getBroadcast(
            context,
            item.key.hashCode() xor 0x3522,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun getMusicWidgetIntent(
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, MusicWidgetReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private data class QuickPicksDbSnapshot(
        val speedDialItems: List<com.metrolist.music.db.entities.SpeedDialItem>,
        val savedPlaylists: List<Playlist>,
        val likedSongs: List<com.metrolist.music.db.entities.Song>,
        val downloadedSongs: List<com.metrolist.music.db.entities.Song>,
        val topSongs: List<com.metrolist.music.db.entities.Song>,
    )

    private data class RenderPlan(
        val targetGeneration: Long,
        val targetQuickPickGeneration: Long?,
        val targetUid: String?,
        val state: WidgetState,
        val cachedArtworkUri: String?,
        val cachedAlbumArt: Bitmap?,
    )

    private data class WidgetState(
        val title: String,
        val artist: String,
        val artworkUri: String?,
        val isPlaying: Boolean,
        val isLiked: Boolean,
        val duration: Long,
        val currentPosition: Long,
    )

    private data class QuickPickSnapshot(
        val speedDial: List<SpeedDialSnapshot>,
        val playlists: List<PlaylistSnapshot>,
        val likedSongs: List<SongSnapshot>,
        val downloadedSongs: List<SongSnapshot>,
        val topSongs: List<SongSnapshot>,
        val activeUid: String?,
    )

    private data class SpeedDialSnapshot(
        val type: String,
        val id: String,
        val title: String,
        val thumbnailUrl: String?,
    )

    private data class PlaylistSnapshot(
        val id: String,
        val browseId: String?,
        val name: String,
        val thumbnailUrl: String?,
        val isLocal: Boolean,
    )

    private data class SongSnapshot(
        val id: String,
        val thumbnailUrl: String?,
    )

    private data class QuickPick(
        val key: String,
        val targetType: String,
        val targetId: String,
        val title: String,
        val thumbnailUrl: String?,
        val fallbackIconRes: Int,
    )

    private data class CardSlot(
        val containerId: Int,
        val artworkId: Int,
        val playContainerId: Int,
        val playIconId: Int,
        val titleId: Int,
    )

    private data class FallbackArtworkKey(
        val targetType: String,
        val fallbackIconRes: Int,
        val cornerRadius: Int,
    )

    private val cardSlots = listOf(
        CardSlot(R.id.widget_playlist_card_1, R.id.widget_playlist_card_1_art, R.id.widget_playlist_card_1_play_container, R.id.widget_playlist_card_1_play, R.id.widget_playlist_card_1_title),
        CardSlot(R.id.widget_playlist_card_2, R.id.widget_playlist_card_2_art, R.id.widget_playlist_card_2_play_container, R.id.widget_playlist_card_2_play, R.id.widget_playlist_card_2_title),
        CardSlot(R.id.widget_playlist_card_3, R.id.widget_playlist_card_3_art, R.id.widget_playlist_card_3_play_container, R.id.widget_playlist_card_3_play, R.id.widget_playlist_card_3_title),
        CardSlot(R.id.widget_playlist_card_4, R.id.widget_playlist_card_4_art, R.id.widget_playlist_card_4_play_container, R.id.widget_playlist_card_4_play, R.id.widget_playlist_card_4_title),
        CardSlot(R.id.widget_playlist_card_5, R.id.widget_playlist_card_5_art, R.id.widget_playlist_card_5_play_container, R.id.widget_playlist_card_5_play, R.id.widget_playlist_card_5_title),
        CardSlot(R.id.widget_playlist_card_6, R.id.widget_playlist_card_6_art, R.id.widget_playlist_card_6_play_container, R.id.widget_playlist_card_6_play, R.id.widget_playlist_card_6_title),
        CardSlot(R.id.widget_playlist_card_7, R.id.widget_playlist_card_7_art, R.id.widget_playlist_card_7_play_container, R.id.widget_playlist_card_7_play, R.id.widget_playlist_card_7_title),
        CardSlot(R.id.widget_playlist_card_8, R.id.widget_playlist_card_8_art, R.id.widget_playlist_card_8_play_container, R.id.widget_playlist_card_8_play, R.id.widget_playlist_card_8_title),
    )
}
