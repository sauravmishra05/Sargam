/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.metrolist.innertube.YouTube
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.UserPromptedForNameKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.AlbumArtistMap
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.PlayCountEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.PodcastEntity
import com.metrolist.music.db.entities.RecognitionHistory
import com.metrolist.music.db.entities.RelatedSongMap
import com.metrolist.music.db.entities.SearchHistory
import com.metrolist.music.db.entities.SetVideoIdEntity
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SpeedDialItem
import com.metrolist.music.listentogether.ListenTogetherClient
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.playback.MusicService
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SessionIdentity {
    data object SignedOut : SessionIdentity

    data class LocalGuest(
        val localGuestId: String,
    ) : SessionIdentity

    data class GoogleAuthenticated(
        val uid: String,
    ) : SessionIdentity
}

@Serializable
data class SessionIsolationState(
    val activeLocalUid: String? = null,
    val knownUids: Set<String> = emptySet(),
    val legacyDataStaged: Boolean = false,
    val legacyHandledByUids: Set<String> = emptySet(),
    val legacyImportedByUid: String? = null,
    val legacyPlayerCacheOwnerUid: String? = null,
    val localGuestId: String? = null,
    val activeWorkspaceIsLocalGuest: Boolean = false,
)

@Serializable
private data class OwnedDownloadsState(
    val songIds: Set<String> = emptySet(),
)

@Serializable
internal data class LegacyMigrationProgress(
    val targetUid: String,
    val dbMerged: Boolean = false,
    val preferencesMerged: Boolean = false,
    val downloadsClaimed: Boolean = false,
    val queueRestored: Boolean = false,
)

@Serializable
internal data class LegacyMigrationProgressStore(
    val byUid: Map<String, LegacyMigrationProgress> = emptyMap(),
)

data class LegacyLocalDataSummary(
    val likedSongsCount: Int,
    val playlistCount: Int,
    val historyCount: Int,
    val hasPreferencesOrQueue: Boolean,
)

interface SessionPlaybackController {
    suspend fun onBeforeSessionSwitch(previousUid: String?)

    suspend fun onSessionActivated(newUid: String?)
}

/**
 * Isolates all user-owned local data (Room database, user preferences, persistent queue,
 * and download ownership metadata) by Firebase Google UID without altering the Room DB schema.
 *
 * Each Google UID has an encrypted/private profile directory under `filesDir/user_profiles/{uid}/`.
 * When signed out, no user's DB, preferences, playback queue, or downloads remain active.
 * Pre-existing unowned/guest/phone-OTP data is never overwritten or silently merged; it is safely
 * staged in `_legacy_unowned/` until the signed-in Google user explicitly chooses to import or keep separate.
 */
@Singleton
class UserSessionDataManager internal constructor(
    private val context: Context,
    private val database: MusicDatabase,
    private val liveDataStore: DataStore<Preferences>,
    private val googleAuthRepository: GoogleAuthRepository,
    private val cloudSyncMetadataStore: CloudSyncMetadataStore,
    private val downloadUtil: DownloadUtil,
    private val dbFileName: String = InternalDatabase.DB_NAME,
    private val databaseDirectoryProvider: () -> File = {
        context.getDatabasePath(InternalDatabase.DB_NAME).parentFile
            ?: File(context.applicationInfo.dataDir, "databases")
    },
    private val clearWebViewCookies: suspend () -> Unit = {
        val clearAction = {
            runCatching {
                android.webkit.CookieManager.getInstance().apply {
                    removeAllCookies(null)
                    flush()
                }
            }.onFailure { e ->
                Timber.tag(TAG).w(e, "Failed to clear WebView cookies")
            }
            Unit
        }
        // Never use withContext(Dispatchers.Main) here: App.onCreate() calls initializeOnStartup()
        // inside runBlocking(Dispatchers.IO) on the Main thread, which would deadlock immediately.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            clearAction()
        } else {
            Handler(Looper.getMainLooper()).post(clearAction)
        }
    },
    private val legacyPreferencesMerger: suspend (DataStore<Preferences>, File) -> Unit =
        UserPreferenceIsolation::mergeNonSensitiveLegacyPreferences,
    private val sargamAuthRepository: SargamAuthRepository? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: MusicDatabase,
        googleAuthRepository: GoogleAuthRepository,
        sargamAuthRepository: SargamAuthRepository,
        cloudSyncMetadataStore: CloudSyncMetadataStore,
        downloadUtil: DownloadUtil,
    ) : this(
        context = context,
        database = database,
        liveDataStore = context.dataStore,
        googleAuthRepository = googleAuthRepository,
        cloudSyncMetadataStore = cloudSyncMetadataStore,
        downloadUtil = downloadUtil,
        sargamAuthRepository = sargamAuthRepository,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val sessionMutex = Mutex()

    private val _sessionIdentity = MutableStateFlow<SessionIdentity>(SessionIdentity.SignedOut)
    val sessionIdentity: StateFlow<SessionIdentity> = _sessionIdentity.asStateFlow()

    val sessionIdentityValue: SessionIdentity
        get() = _sessionIdentity.value

    val hasActiveWorkspace: Boolean
        get() = _sessionIdentity.value !is SessionIdentity.SignedOut

    val isAuthenticated: Boolean
        get() = _isolatedUid.value != null && _sessionIdentity.value is SessionIdentity.GoogleAuthenticated

    val isLocalGuest: Boolean
        get() = _sessionIdentity.value is SessionIdentity.LocalGuest

    val workspaceKey: String?
        get() = when (val identity = _sessionIdentity.value) {
            SessionIdentity.SignedOut -> null
            is SessionIdentity.LocalGuest -> formatLocalGuestWorkspaceKey(identity.localGuestId)
            is SessionIdentity.GoogleAuthenticated -> identity.uid
        }

    // Strictly Google-authentication-only; never populated with localGuestId.
    private val _isolatedUid = MutableStateFlow<String?>(null)
    val isolatedUid: StateFlow<String?> = _isolatedUid.asStateFlow()

    val isolatedUidValue: String?
        get() = _isolatedUid.value

    private val _isSwitchingAccount = MutableStateFlow(false)
    val isSwitchingAccount: StateFlow<Boolean> = _isSwitchingAccount.asStateFlow()

    private val _pendingLegacyImportPrompt = MutableStateFlow<LegacyLocalDataSummary?>(null)
    val pendingLegacyImportPrompt: StateFlow<LegacyLocalDataSummary?> = _pendingLegacyImportPrompt.asStateFlow()

    @Volatile
    private var playbackController: SessionPlaybackController? = null

    @Volatile
    private var widgetRefreshHandler: (suspend (String?) -> Unit)? = null

    @Volatile
    private var onSessionDataMutated: (() -> Unit)? = null

    private var authObserverJob: Job? = null

    private fun profilesRoot(): File = File(context.filesDir, PROFILES_ROOT_DIR)

    private fun sessionStateFile(): File = File(profilesRoot(), SESSION_STATE_FILE)

    private fun sessionStateTempFile(): File = File(profilesRoot(), "$SESSION_STATE_FILE.tmp")

    private fun legacyDir(): File = File(profilesRoot(), LEGACY_UNOWNED_DIR)

    internal fun localGuestDir(): File = File(profilesRoot(), LOCAL_GUEST_DIR)

    internal fun profileDir(uid: String): File = File(profilesRoot(), sanitizeUidToDirName(uid))

    private fun workspaceDir(ownerKey: String): File =
        if (ownerKey.startsWith(LOCAL_GUEST_WORKSPACE_PREFIX)) {
            localGuestDir()
        } else {
            profileDir(ownerKey)
        }

    private fun setSessionIdentity(identity: SessionIdentity) {
        when (identity) {
            SessionIdentity.SignedOut -> {
                _sessionIdentity.value = SessionIdentity.SignedOut
                _isolatedUid.value = null
            }
            is SessionIdentity.GoogleAuthenticated -> {
                val validUid = identity.uid.takeIf(::isValidAuthenticatedUid)
                if (validUid == null) {
                    Timber.tag(TAG).w("Refused invalid authenticated identity; remaining SignedOut")
                    _sessionIdentity.value = SessionIdentity.SignedOut
                    _isolatedUid.value = null
                } else {
                    _sessionIdentity.value = SessionIdentity.GoogleAuthenticated(validUid)
                    _isolatedUid.value = validUid
                }
            }
            is SessionIdentity.LocalGuest -> {
                // Guest mode is retired; never activate a LocalGuest identity.
                Timber.tag(TAG).w("Blocked LocalGuest identity activation; remaining SignedOut")
                _sessionIdentity.value = SessionIdentity.SignedOut
                _isolatedUid.value = null
            }
        }
    }

    private fun isValidAuthenticatedUid(uid: String?): Boolean =
        !uid.isNullOrBlank() &&
            !uid.startsWith(LOCAL_GUEST_WORKSPACE_PREFIX) &&
            uid != LOCAL_GUEST_DIR &&
            uid != LEGACY_UNOWNED_DIR

    private fun resolveAuthenticatedAccount(): AuthAccount? =
        if (sargamAuthRepository != null) {
            sargamAuthRepository.currentAccount.value?.takeIf {
                it.isValidAuthenticatedSession && isValidAuthenticatedUid(it.uid)
            }
        } else if (googleAuthRepository.isAvailable) {
            googleAuthRepository.currentAccount.value?.takeIf {
                it.isValidGoogleSession && isValidAuthenticatedUid(it.uid)
            }
        } else {
            null
        }

    private fun liveDbFile(): File {
        val dbDir = databaseDirectoryProvider()
        dbDir.mkdirs()
        return File(dbDir, dbFileName)
    }

    fun registerPlaybackController(controller: SessionPlaybackController?) {
        playbackController = controller
    }

    fun registerWidgetRefreshHandler(handler: (suspend (String?) -> Unit)?) {
        widgetRefreshHandler = handler
    }

    fun registerOnSessionDataMutated(callback: (() -> Unit)?) {
        onSessionDataMutated = callback
    }

    /**
     * Runs synchronously during app startup before CloudSyncManager or UI consumers observe data.
     */
    suspend fun initializeOnStartup() = sessionMutex.withLock {
        profilesRoot().mkdirs()
        downloadUtil.setOwnedDownloadsPersistenceHandler(
            onChanged = { ownerKey, songIds ->
                persistOwnedDownloads(workspaceDir(ownerKey), songIds)
            },
            isOwnedByOtherProfile = { currentOwnerKey, songId ->
                isDownloadOwnedByOtherProfileLocked(currentOwnerKey, songId)
            },
        )

        val authAccount = resolveAuthenticatedAccount()
        val targetUid = authAccount?.uid
        val stateFile = sessionStateFile()

        if (!stateFile.isFile) {
            handleFirstIsolationMigrationLocked(
                targetUid = targetUid,
                authAccount = authAccount,
            )
        } else {
            val rawState = readSessionStateLocked()
            val normalizedState =
                if (rawState.legacyPlayerCacheOwnerUid == null && !rawState.legacyDataStaged) {
                    when {
                        rawState.legacyImportedByUid != null ->
                            rawState.copy(legacyPlayerCacheOwnerUid = rawState.legacyImportedByUid)
                                .also { writeSessionStateLocked(it) }
                        rawState.knownUids.size == 1 && rawState.activeLocalUid != null ->
                            rawState.copy(legacyPlayerCacheOwnerUid = rawState.activeLocalUid)
                                .also { writeSessionStateLocked(it) }
                        else -> rawState
                    }
                } else {
                    rawState
                }
            val state =
                if (normalizedState.activeWorkspaceIsLocalGuest) {
                    // Retiring active LocalGuest workspace cleanly: archive without deleting,
                    // stage a non-destructive copy into _legacy_unowned for explicit consent later,
                    // and never re-activate LocalGuest.
                    archiveAndStageLocalGuestLocked(
                        previousState = normalizedState,
                        notifyPlayback = false,
                    )
                } else if (
                    !normalizedState.legacyDataStaged &&
                    normalizedState.legacyImportedByUid == null &&
                    hasLocalGuestArchiveData() &&
                    !legacyDir().exists()
                ) {
                    stageLocalGuestArchiveCopyLocked(normalizedState)
                } else {
                    normalizedState
                }

            if (state.activeLocalUid != targetUid) {
                switchSessionInternalLocked(
                    previousState = state,
                    targetUid = targetUid,
                    authAccount = authAccount,
                    notifyPlayback = false,
                )
            } else {
                if (targetUid != null) {
                    val dir = profileDir(targetUid)
                    dir.mkdirs()
                    if (!liveDbFile().isFile && File(dir, dbFileName).isFile) {
                        Timber.tag(TAG).w(
                            "Live DB missing for active UID %s; restoring from profile archive",
                            targetUid,
                        )
                        restoreDatabaseFromDir(dir)
                        database.reopen()
                    }
                    val dbDownloads = queryDownloadedSongIdsFromLiveDb()
                    val storedDownloads = readOwnedDownloads(dir)
                    val combinedDownloads = dbDownloads + storedDownloads
                    if (combinedDownloads != storedDownloads) {
                        persistOwnedDownloads(dir, combinedDownloads)
                    }
                    downloadUtil.setActiveUserSession(
                        uid = targetUid,
                        initialOwnedIds = combinedDownloads,
                        allowLegacyPlayerCacheFallback = (targetUid == state.legacyPlayerCacheOwnerUid),
                    )
                    ensureDisplayNamePopulated(authAccount)
                    updateLegacyPromptForUidLocked(state, targetUid)
                    setSessionIdentity(SessionIdentity.GoogleAuthenticated(targetUid))
                } else {
                    downloadUtil.setActiveUserSession(null, emptySet(), allowLegacyPlayerCacheFallback = false)
                    _pendingLegacyImportPrompt.value = null
                    setSessionIdentity(SessionIdentity.SignedOut)
                }
            }
        }
    }

    fun startObservingAuth(scope: CoroutineScope) {
        authObserverJob?.cancel()
        if (sargamAuthRepository != null) {
            authObserverJob = scope.launch(Dispatchers.IO) {
                sargamAuthRepository.currentAccount
                    .map { it?.takeIf { account -> account.isValidAuthenticatedSession && isValidAuthenticatedUid(account.uid) } }
                    .distinctUntilChanged { old, new -> old?.uid == new?.uid }
                    .collect { account ->
                        val targetUid = account?.uid
                        if (targetUid != _isolatedUid.value) {
                            switchToUid(targetUid, account)
                        }
                    }
            }
            return
        }
        if (!googleAuthRepository.isAvailable) {
            return
        }
        authObserverJob = scope.launch(Dispatchers.IO) {
            googleAuthRepository.currentAccount
                .map { it?.takeIf { account -> account.isValidGoogleSession && isValidAuthenticatedUid(account.uid) } }
                .distinctUntilChanged { old, new -> old?.uid == new?.uid }
                .collect { account ->
                    val targetUid = account?.uid
                    if (targetUid != _isolatedUid.value) {
                        switchToUid(targetUid, account)
                    }
                }
        }
    }

    suspend fun switchToUid(
        targetUid: String?,
        authAccount: AuthAccount? = resolveAuthenticatedAccount(),
    ) = sessionMutex.withLock {
        val safeTargetUid =
            targetUid?.takeIf { candidate ->
                isValidAuthenticatedUid(candidate) &&
                    (
                        authAccount == null ||
                            (
                                !authAccount.isAnonymous &&
                                    authAccount.uid == candidate &&
                                    if (sargamAuthRepository != null) {
                                        authAccount.isValidAuthenticatedSession
                                    } else {
                                        authAccount.isValidGoogleSession
                                    }
                                )
                        )
            }
        if (targetUid != null && safeTargetUid == null) {
            Timber.tag(TAG).w("Rejected switch to invalid/anonymous/guest UID; enforcing SignedOut")
        }
        val currentState = readSessionStateLocked()
        if (currentState.activeLocalUid == safeTargetUid &&
            !currentState.activeWorkspaceIsLocalGuest &&
            _isolatedUid.value == safeTargetUid &&
            !isLocalGuest
        ) {
            return@withLock
        }
        _isSwitchingAccount.value = true
        try {
            switchSessionInternalLocked(
                previousState = currentState,
                targetUid = safeTargetUid,
                authAccount = if (safeTargetUid != null) authAccount else null,
                notifyPlayback = true,
            )
        } finally {
            _isSwitchingAccount.value = false
        }
    }

    /**
     * Signs out of Sargam authentication while preserving all local user data in the user's
     * isolated profile archive and without clearing stored YouTube Music credentials inside
     * that user's archived preferences.
     */
    suspend fun signOutSargamAuth() {
        try {
            sargamAuthRepository?.signOut()
            if (googleAuthRepository.isAvailable) {
                googleAuthRepository.signOut()
            }
        } finally {
            switchToUid(targetUid = null, authAccount = null)
        }
    }

    private suspend fun handleFirstIsolationMigrationLocked(
        targetUid: String?,
        authAccount: AuthAccount?,
    ) {
        val hasLocalDbData = hasSignificantUserDataInLiveDb()
        val livePrefs = liveDataStore.data.first()
        val preExistingLanguage = livePrefs[AppLanguageKey]?.takeIf { it.isNotBlank() }
        val hasLocalPrefs = UserPreferenceIsolation.hasUserOwnedPreferences(livePrefs, includeAppLanguage = false)
        val hasPersistentFiles = persistentFilesExist()
        val hasAnyExistingData = hasLocalDbData || hasLocalPrefs || hasPersistentFiles

        if (!hasAnyExistingData) {
            val initialState = SessionIsolationState(
                activeLocalUid = targetUid,
                knownUids = targetUid?.let { setOf(it) } ?: emptySet(),
                legacyDataStaged = false,
            )
            if (targetUid != null) {
                profileDir(targetUid).mkdirs()
                ensureDisplayNamePopulated(authAccount)
                downloadUtil.setActiveUserSession(targetUid, emptySet())
                setSessionIdentity(SessionIdentity.GoogleAuthenticated(targetUid))
            } else {
                downloadUtil.setActiveUserSession(null, emptySet())
                setSessionIdentity(SessionIdentity.SignedOut)
            }
            writeSessionStateLocked(initialState)
            return
        }

        // Check if this pre-existing local data already belonged exclusively to the signed-in user UID.
        val cloudMeta = runCatching { cloudSyncMetadataStore.readState() }.getOrNull()
        val alreadyOwnedByCurrentUser = targetUid != null && cloudMeta?.lastAccountUid == targetUid

        if (alreadyOwnedByCurrentUser) {
            val dir = profileDir(targetUid)
            dir.mkdirs()
            val downloadedIds = queryDownloadedSongIdsFromLiveDb()
            persistOwnedDownloads(dir, downloadedIds)
            downloadUtil.setActiveUserSession(
                uid = targetUid,
                initialOwnedIds = downloadedIds,
                allowLegacyPlayerCacheFallback = true,
            )
            ensureDisplayNamePopulated(authAccount)
            val adoptedState = SessionIsolationState(
                activeLocalUid = targetUid,
                knownUids = setOf(targetUid),
                legacyDataStaged = false,
                legacyPlayerCacheOwnerUid = targetUid,
            )
            writeSessionStateLocked(adoptedState)
            setSessionIdentity(SessionIdentity.GoogleAuthenticated(targetUid))
            Timber.tag(TAG).i("Adopted pre-existing local workspace for UID %s", targetUid)
            return
        }

        // Preserve unowned / guest / legacy local data safely without auto-merging.
        Timber.tag(TAG).i("Staging pre-existing unowned local data into _legacy_unowned")
        val legacyDir = legacyDir().apply { mkdirs() }
        val legacyDownloads = queryDownloadedSongIdsFromLiveDb()
        persistOwnedDownloads(legacyDir, legacyDownloads)
        snapshotLiveDatabaseToDir(legacyDir, clearLiveAfterSnapshot = true)
        UserPreferenceIsolation.snapshotUserOwnedPreferences(
            liveDataStore = liveDataStore,
            destinationFile = File(legacyDir, USER_PREFS_FILE),
        )
        UserPreferenceIsolation.clearUserOwnedPreferences(liveDataStore)
        movePersistentFilesToDir(legacyDir)
        clearRuntimeAuthCaches()

        val baseState = SessionIsolationState(
            activeLocalUid = null,
            knownUids = emptySet(),
            legacyDataStaged = true,
        )
        writeSessionStateLocked(baseState)

        if (targetUid != null) {
            switchSessionInternalLocked(
                previousState = baseState,
                targetUid = targetUid,
                authAccount = authAccount,
                notifyPlayback = false,
            )
            if (preExistingLanguage != null) {
                liveDataStore.edit { prefs ->
                    if (prefs[AppLanguageKey].isNullOrBlank()) {
                        prefs[AppLanguageKey] = preExistingLanguage
                    }
                }
            }
        } else {
            database.reopen()
            downloadUtil.setActiveUserSession(null, emptySet())
            setSessionIdentity(SessionIdentity.SignedOut)
        }
    }

    private suspend fun archiveAndStageLocalGuestLocked(
        previousState: SessionIsolationState,
        notifyPlayback: Boolean,
    ): SessionIsolationState {
        Timber.tag(TAG).i("Retiring and archiving legacy local guest workspace")
        val prevGuestKey = previousState.localGuestId?.takeIf { it.isNotBlank() }?.let(::formatLocalGuestWorkspaceKey)
        if (notifyPlayback) {
            runCatching { playbackController?.onBeforeSessionSwitch(prevGuestKey) }
                .onFailure { Timber.tag(TAG).w(it, "Error notifying playback before retiring local guest workspace") }
        }

        val prevDir = localGuestDir().apply { mkdirs() }
        val hasLiveDb = hasSignificantUserDataInLiveDb()
        val livePrefs = liveDataStore.data.first()
        val hasLivePrefs = UserPreferenceIsolation.hasUserOwnedPreferences(livePrefs, includeAppLanguage = true)
        val hasLivePersistent = persistentFilesExist()
        val hasLiveData = hasLiveDb || hasLivePrefs || hasLivePersistent

        if (hasLiveData) {
            val prevOwnedDownloads = downloadUtil.getOwnedDownloadIds() + queryDownloadedSongIdsFromLiveDb()
            if (prevOwnedDownloads.isNotEmpty() || !File(prevDir, OWNED_DOWNLOADS_FILE).isFile) {
                persistOwnedDownloads(prevDir, prevOwnedDownloads)
            }
            if (hasLivePrefs) {
                UserPreferenceIsolation.snapshotUserOwnedPreferences(
                    liveDataStore = liveDataStore,
                    destinationFile = File(prevDir, USER_PREFS_FILE),
                )
            }
            if (hasLivePersistent) {
                movePersistentFilesToDir(prevDir)
            }
            if (hasLiveDb) {
                snapshotLiveDatabaseToDir(prevDir, clearLiveAfterSnapshot = true)
            }
        }

        UserPreferenceIsolation.clearUserOwnedPreferences(liveDataStore)
        deleteLivePersistentFiles()
        clearLiveDatabaseFiles()
        database.reopen()
        clearRuntimeAuthCaches()

        val clearedState = previousState.copy(
            activeLocalUid = null,
            activeWorkspaceIsLocalGuest = false,
        )
        val finalState =
            if (!clearedState.legacyDataStaged &&
                clearedState.legacyImportedByUid == null &&
                hasLocalGuestArchiveData() &&
                !legacyDir().exists()
            ) {
                stageLocalGuestArchiveCopyLocked(clearedState)
            } else {
                writeSessionStateLocked(clearedState)
                clearedState
            }
        return finalState
    }

    /**
     * Copies archived `_local_guest/` data non-destructively into `_legacy_unowned/` so the
     * existing journaled import flow can prompt after authentication while `_local_guest/`
     * remains preserved intact on disk.
     */
    private fun stageLocalGuestArchiveCopyLocked(state: SessionIsolationState): SessionIsolationState {
        val guestRoot = localGuestDir()
        if (!guestRoot.isDirectory) return state
        val targetLegacy = legacyDir()
        if (targetLegacy.exists()) return state

        val tempLegacy = File(profilesRoot(), "${LEGACY_UNOWNED_DIR}.tmp")
        return runCatching {
            if (tempLegacy.exists()) tempLegacy.deleteRecursively()
            tempLegacy.mkdirs()
            val filesToCopy = listOf(dbFileName, USER_PREFS_FILE, OWNED_DOWNLOADS_FILE) + PERSISTENT_FILES
            for (name in filesToCopy) {
                val src = File(guestRoot, name)
                if (src.isFile) {
                    src.copyTo(File(tempLegacy, name), overwrite = true)
                }
            }
            if (!tempLegacy.renameTo(targetLegacy)) {
                error("Unable to promote staged _local_guest copy to _legacy_unowned")
            }
            state.copy(legacyDataStaged = true).also { writeSessionStateLocked(it) }
        }.onFailure { e ->
            tempLegacy.deleteRecursively()
            Timber.tag(TAG).w(e, "Failed staging non-destructive copy of _local_guest archive")
        }.getOrDefault(state)
    }

    private suspend fun hasLocalGuestArchiveData(): Boolean {
        val guestRoot = localGuestDir()
        if (!guestRoot.isDirectory) return false
        val dbFile = File(guestRoot, dbFileName)
        if (dbFile.isFile && dbFile.length() > 0L) {
            val hasDbData = runCatching {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    listOf(
                        "SELECT COUNT(1) FROM song WHERE liked = 1 OR inLibrary IS NOT NULL OR totalPlayTime > 0 OR isDownloaded = 1",
                        "SELECT COUNT(1) FROM playlist",
                        "SELECT COUNT(1) FROM event",
                        "SELECT COUNT(1) FROM playCount",
                        "SELECT COUNT(1) FROM search_history",
                        "SELECT COUNT(1) FROM recognition_history",
                        "SELECT COUNT(1) FROM speed_dial_item",
                        "SELECT COUNT(1) FROM podcast",
                    ).any { sql -> querySingleInt(db, sql) > 0 }
                }
            }.getOrDefault(false)
            if (hasDbData) return true
        }
        val prefsFile = File(guestRoot, USER_PREFS_FILE)
        if (prefsFile.isFile) {
            val hasPrefs = runCatching {
                UserPreferenceIsolation.hasUserOwnedPreferences(
                    UserPreferenceIsolation.readPreferencesFile(prefsFile),
                    includeAppLanguage = true,
                )
            }.getOrDefault(false)
            if (hasPrefs) return true
        }
        if (readOwnedDownloads(guestRoot).isNotEmpty()) return true
        return PERSISTENT_FILES.any { File(guestRoot, it).isFile }
    }

    private suspend fun switchSessionInternalLocked(
        previousState: SessionIsolationState,
        targetUid: String?,
        authAccount: AuthAccount?,
        notifyPlayback: Boolean,
    ) {
        val previousUid = previousState.activeLocalUid
        val previousWasLocalGuest = previousState.activeWorkspaceIsLocalGuest
        val preExistingSingleUserLanguage =
            if (!previousWasLocalGuest && previousUid == null && targetUid != null && previousState.knownUids.size <= 1) {
                liveDataStore.data.first()[AppLanguageKey]?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        val effectivePreviousState =
            if (previousUid != null) {
                Timber.tag(TAG).i("Archiving workspace for previous UID %s", previousUid)
                if (notifyPlayback) {
                    runCatching { playbackController?.onBeforeSessionSwitch(previousUid) }
                        .onFailure { Timber.tag(TAG).w(it, "Error notifying playback before session switch") }
                }

                val prevDir = profileDir(previousUid).apply { mkdirs() }
                val prevOwnedDownloads = downloadUtil.getOwnedDownloadIds() + queryDownloadedSongIdsFromLiveDb()
                persistOwnedDownloads(prevDir, prevOwnedDownloads)

                UserPreferenceIsolation.snapshotUserOwnedPreferences(
                    liveDataStore = liveDataStore,
                    destinationFile = File(prevDir, USER_PREFS_FILE),
                )
                UserPreferenceIsolation.clearUserOwnedPreferences(liveDataStore)

                movePersistentFilesToDir(prevDir)
                snapshotLiveDatabaseToDir(prevDir, clearLiveAfterSnapshot = true)
                clearRuntimeAuthCaches()
                previousState
            } else if (previousWasLocalGuest) {
                archiveAndStageLocalGuestLocked(
                    previousState = previousState,
                    notifyPlayback = notifyPlayback,
                )
            } else {
                if (notifyPlayback) {
                    runCatching { playbackController?.onBeforeSessionSwitch(null) }
                        .onFailure { Timber.tag(TAG).w(it, "Error notifying playback when leaving signed-out state") }
                }
                UserPreferenceIsolation.clearUserOwnedPreferences(liveDataStore)
                deleteLivePersistentFiles()
                clearLiveDatabaseFiles()
                clearRuntimeAuthCaches()
                previousState
            }

        if (targetUid == null) {
            database.reopen()
            downloadUtil.setActiveUserSession(null, emptySet())
            val updatedState = effectivePreviousState.copy(
                activeLocalUid = null,
                activeWorkspaceIsLocalGuest = false,
            )
            writeSessionStateLocked(updatedState)
            _pendingLegacyImportPrompt.value = null
            setSessionIdentity(SessionIdentity.SignedOut)
            if (notifyPlayback) {
                runCatching { playbackController?.onSessionActivated(null) }
            }
            runCatching { widgetRefreshHandler?.invoke(null) }
            Timber.tag(TAG).i("Switched to signed-out isolated state")
            return
        }

        Timber.tag(TAG).i("Activating isolated workspace for UID %s", targetUid)
        val targetDir = profileDir(targetUid).apply { mkdirs() }
        restoreDatabaseFromDir(targetDir)
        database.reopen()

        UserPreferenceIsolation.restoreUserOwnedPreferences(
            liveDataStore = liveDataStore,
            sourceFile = File(targetDir, USER_PREFS_FILE),
        )
        val shouldPreservePreMigrationLanguage =
            preExistingSingleUserLanguage != null &&
                (effectivePreviousState.knownUids.isEmpty() || effectivePreviousState.knownUids == setOf(targetUid))
        if (shouldPreservePreMigrationLanguage) {
            liveDataStore.edit { prefs ->
                if (prefs[AppLanguageKey].isNullOrBlank()) {
                    prefs[AppLanguageKey] = preExistingSingleUserLanguage
                }
            }
        }
        ensureDisplayNamePopulated(authAccount)
        restorePersistentFilesFromDir(targetDir)

        val targetDownloads = readOwnedDownloads(targetDir) + queryDownloadedSongIdsFromLiveDb()
        persistOwnedDownloads(targetDir, targetDownloads)
        downloadUtil.setActiveUserSession(
            uid = targetUid,
            initialOwnedIds = targetDownloads,
            allowLegacyPlayerCacheFallback = (targetUid == effectivePreviousState.legacyPlayerCacheOwnerUid),
        )

        val updatedState = effectivePreviousState.copy(
            activeLocalUid = targetUid,
            knownUids = effectivePreviousState.knownUids + targetUid,
            activeWorkspaceIsLocalGuest = false,
        )
        writeSessionStateLocked(updatedState)
        updateLegacyPromptForUidLocked(updatedState, targetUid)

        setSessionIdentity(SessionIdentity.GoogleAuthenticated(targetUid))
        if (notifyPlayback) {
            runCatching { playbackController?.onSessionActivated(targetUid) }
        }
        runCatching { widgetRefreshHandler?.invoke(targetUid) }
    }

    suspend fun importLegacyDataForCurrentUser(): Result<Unit> = sessionMutex.withLock {
        val currentUid = _isolatedUid.value?.takeIf(::isValidAuthenticatedUid)
            ?: return@withLock Result.failure(IllegalStateException("Must be signed in to import legacy data"))
        val stateBefore = readSessionStateLocked()
        if (stateBefore.legacyImportedByUid == currentUid) {
            _pendingLegacyImportPrompt.value = null
            return@withLock Result.success(Unit)
        }
        if (stateBefore.legacyImportedByUid != null && stateBefore.legacyImportedByUid != currentUid) {
            _pendingLegacyImportPrompt.value = null
            return@withLock Result.failure(
                IllegalStateException("Legacy local data has already been imported by another account"),
            )
        }
        val legacyRoot = legacyDir()
        if (!legacyRoot.isDirectory) {
            _pendingLegacyImportPrompt.value = null
            return@withLock Result.success(Unit)
        }

        runCatching {
            var progressStore = readLegacyMigrationProgressStore(legacyRoot)
            var progress = progressStore.byUid[currentUid] ?: LegacyMigrationProgress(targetUid = currentUid)

            if (!progress.dbMerged) {
                val legacyDbFile = File(legacyRoot, dbFileName)
                if (legacyDbFile.isFile) {
                    mergeLegacySqliteDatabaseIntoActive(legacyDbFile)
                }
                progress = progress.copy(dbMerged = true)
                progressStore = progressStore.copy(byUid = progressStore.byUid + (currentUid to progress))
                writeLegacyMigrationProgressStore(legacyRoot, progressStore)
            }

            if (!progress.preferencesMerged) {
                legacyPreferencesMerger(
                    liveDataStore,
                    File(legacyRoot, USER_PREFS_FILE),
                )
                progress = progress.copy(preferencesMerged = true)
                progressStore = progressStore.copy(byUid = progressStore.byUid + (currentUid to progress))
                writeLegacyMigrationProgressStore(legacyRoot, progressStore)
            }

            if (!progress.downloadsClaimed) {
                val legacyDownloads = readOwnedDownloads(legacyRoot)
                if (legacyDownloads.isNotEmpty()) {
                    val activeOwned = downloadUtil.claimExistingCompletedDownloads(legacyDownloads)
                    if (activeOwned.isNotEmpty()) {
                        persistOwnedDownloads(profileDir(currentUid), activeOwned)
                    }
                }
                progress = progress.copy(downloadsClaimed = true)
                progressStore = progressStore.copy(byUid = progressStore.byUid + (currentUid to progress))
                writeLegacyMigrationProgressStore(legacyRoot, progressStore)
            }

            if (!progress.queueRestored) {
                // Adopt legacy persistent queue only if current account doesn't already have one
                if (!persistentFilesExist()) {
                    restorePersistentFilesFromDir(legacyRoot)
                }
                progress = progress.copy(queueRestored = true)
                progressStore = progressStore.copy(byUid = progressStore.byUid + (currentUid to progress))
                writeLegacyMigrationProgressStore(legacyRoot, progressStore)
            }

            check(
                progress.dbMerged &&
                    progress.preferencesMerged &&
                    progress.downloadsClaimed &&
                    progress.queueRestored,
            ) { "Legacy migration incomplete for $currentUid" }

            val updated = readSessionStateLocked().let { state ->
                state.copy(
                    legacyDataStaged = false,
                    legacyHandledByUids = state.legacyHandledByUids + currentUid,
                    legacyImportedByUid = currentUid,
                    legacyPlayerCacheOwnerUid = state.legacyPlayerCacheOwnerUid ?: currentUid,
                )
            }
            // Persist completion state BEFORE deleting staging directory so process death
            // cannot cause a duplicate re-import on next launch. Any original _local_guest/
            // archive remains untouched.
            writeSessionStateLocked(updated)
            downloadUtil.setLegacyPlayerCacheFallbackEnabled(updated.legacyPlayerCacheOwnerUid == currentUid)
            legacyRoot.deleteRecursively()
            _pendingLegacyImportPrompt.value = null
            onSessionDataMutated?.invoke()
            runCatching { widgetRefreshHandler?.invoke(currentUid) }
            Unit
        }
    }

    suspend fun declineLegacyDataForCurrentUser() = sessionMutex.withLock {
        val currentUid = _isolatedUid.value?.takeIf(::isValidAuthenticatedUid) ?: return@withLock
        val updated = readSessionStateLocked().let { state ->
            state.copy(legacyHandledByUids = state.legacyHandledByUids + currentUid)
        }
        writeSessionStateLocked(updated)
        _pendingLegacyImportPrompt.value = null
    }

    suspend fun clearCurrentUserDownloadsOwnership(songIds: Collection<String>) {
        val currentUid = _isolatedUid.value ?: return
        val dir = profileDir(currentUid)
        val updated = readOwnedDownloads(dir) - songIds.toSet()
        persistOwnedDownloads(dir, updated)
    }

    private fun isDownloadOwnedByOtherProfileLocked(
        currentOwnerKey: String?,
        songId: String,
    ): Boolean {
        val root = profilesRoot()
        if (!root.isDirectory) return false
        val currentDirName = currentOwnerKey?.let { key ->
            if (key.startsWith(LOCAL_GUEST_WORKSPACE_PREFIX)) {
                LOCAL_GUEST_DIR
            } else {
                sanitizeUidToDirName(key)
            }
        }
        root.listFiles()?.forEach { dir ->
            if (!dir.isDirectory || dir.name == currentDirName || dir.name == LEGACY_UNOWNED_DIR) {
                return@forEach
            }
            val owned = readOwnedDownloads(dir)
            if (songId in owned) return true
        }
        return false
    }

    private suspend fun mergeLegacySqliteDatabaseIntoActive(legacyDbFile: File) {
        val legacyDb = SQLiteDatabase.openDatabase(
            legacyDbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        try {
            database.withTransaction {
                // 1. Artists
                legacyDb.rawQuery("SELECT id, name, thumbnailUrl, channelId, lastUpdateTime, bookmarkedAt, isPodcastChannel FROM artist", null).use { c ->
                    while (c.moveToNext()) {
                        database.insert(
                            ArtistEntity(
                                id = c.getString(0),
                                name = c.getString(1),
                                thumbnailUrl = c.getStringOrNull(2),
                                channelId = c.getStringOrNull(3),
                                lastUpdateTime = c.getLocalDateTimeOrNull(4) ?: LocalDateTime.now(),
                                bookmarkedAt = c.getLocalDateTimeOrNull(5),
                                isPodcastChannel = c.getInt(6) != 0,
                            ),
                        )
                    }
                }

                // 2. Albums
                legacyDb.rawQuery(
                    "SELECT id, playlistId, title, year, thumbnailUrl, themeColor, songCount, duration, explicit, lastUpdateTime, bookmarkedAt, isUploaded, isLocal FROM album",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        database.insert(
                            AlbumEntity(
                                id = c.getString(0),
                                playlistId = c.getStringOrNull(1),
                                title = c.getString(2),
                                year = c.getIntOrNull(3),
                                thumbnailUrl = c.getStringOrNull(4),
                                themeColor = c.getIntOrNull(5),
                                songCount = c.getInt(6),
                                duration = c.getInt(7),
                                explicit = c.getInt(8) != 0,
                                lastUpdateTime = c.getLocalDateTimeOrNull(9) ?: LocalDateTime.now(),
                                bookmarkedAt = c.getLocalDateTimeOrNull(10),
                                isUploaded = c.getInt(11) != 0,
                                isLocal = c.getInt(12) != 0,
                            ),
                        )
                    }
                }

                // 3. Songs (merge liked / inLibrary / totalPlayTime without clearing existing account flags)
                legacyDb.rawQuery(
                    "SELECT id, title, duration, thumbnailUrl, albumId, albumName, explicit, year, date, dateModified, liked, likedDate, totalPlayTime, inLibrary, dateDownload, isDownloaded, isUploaded, isVideo, isEpisode, libraryAddToken, libraryRemoveToken, romanizeLyrics, isLocal, lyricsOffset, playbackPosition, uploadEntityId, isCached FROM song",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val legacySong = SongEntity(
                            id = id,
                            title = c.getString(1),
                            duration = c.getInt(2),
                            thumbnailUrl = c.getStringOrNull(3),
                            albumId = c.getStringOrNull(4),
                            albumName = c.getStringOrNull(5),
                            explicit = c.getInt(6) != 0,
                            year = c.getIntOrNull(7),
                            date = c.getLocalDateTimeOrNull(8),
                            dateModified = c.getLocalDateTimeOrNull(9),
                            liked = c.getInt(10) != 0,
                            likedDate = c.getLocalDateTimeOrNull(11),
                            totalPlayTime = c.getLong(12),
                            inLibrary = c.getLocalDateTimeOrNull(13),
                            dateDownload = c.getLocalDateTimeOrNull(14),
                            isDownloaded = false, // Re-evaluated safely via claimExistingCompletedDownloads
                            isUploaded = c.getInt(16) != 0,
                            isVideo = c.getInt(17) != 0,
                            isEpisode = c.getInt(18) != 0,
                            libraryAddToken = c.getStringOrNull(19),
                            libraryRemoveToken = c.getStringOrNull(20),
                            romanizeLyrics = c.getInt(21) != 0,
                            isLocal = c.getInt(22) != 0,
                            lyricsOffset = c.getInt(23),
                            playbackPosition = c.getLongOrNull(24),
                            uploadEntityId = c.getStringOrNull(25),
                            isCached = c.getInt(26) != 0,
                        )
                        val existing = database.songEntity(id)
                        if (existing == null) {
                            database.insert(legacySong)
                        } else {
                            database.update(
                                existing.copy(
                                    liked = existing.liked || legacySong.liked,
                                    likedDate = existing.likedDate ?: legacySong.likedDate,
                                    inLibrary = existing.inLibrary ?: legacySong.inLibrary,
                                    totalPlayTime = existing.totalPlayTime + legacySong.totalPlayTime,
                                    romanizeLyrics = existing.romanizeLyrics || legacySong.romanizeLyrics,
                                ),
                            )
                        }
                    }
                }

                // 4. Song-Artist, Song-Album, Album-Artist maps
                legacyDb.rawQuery("SELECT songId, artistId, position FROM song_artist_map", null).use { c ->
                    while (c.moveToNext()) {
                        database.insert(SongArtistMap(c.getString(0), c.getString(1), c.getInt(2)))
                    }
                }
                legacyDb.rawQuery("SELECT songId, albumId, `index` FROM song_album_map", null).use { c ->
                    while (c.moveToNext()) {
                        database.upsert(SongAlbumMap(c.getString(0), c.getString(1), c.getInt(2)))
                    }
                }
                legacyDb.rawQuery("SELECT albumId, artistId, `order` FROM album_artist_map", null).use { c ->
                    while (c.moveToNext()) {
                        database.insert(AlbumArtistMap(c.getString(0), c.getString(1), c.getInt(2)))
                    }
                }

                // 5. Playlists + PlaylistSongMap
                val existingPlaylistIds = database.playlistEntitiesByNameAsc().map { it.id }.toSet()
                val remappedPlaylistIds = mutableMapOf<String, String>()
                legacyDb.rawQuery(
                    "SELECT id, name, browseId, createdAt, lastUpdateTime, isEditable, bookmarkedAt, remoteSongCount, thumbnailUrl, playEndpointParams, shuffleEndpointParams, radioEndpointParams, isLocal, isAutoSync FROM playlist",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        val oldId = c.getString(0)
                        val newId = if (oldId in existingPlaylistIds) {
                            PlaylistEntity.generatePlaylistId().also { remappedPlaylistIds[oldId] = it }
                        } else {
                            oldId.also { remappedPlaylistIds[oldId] = it }
                        }
                        database.insert(
                            PlaylistEntity(
                                id = newId,
                                name = c.getString(1),
                                browseId = c.getStringOrNull(2),
                                createdAt = c.getLocalDateTimeOrNull(3),
                                lastUpdateTime = c.getLocalDateTimeOrNull(4),
                                isEditable = c.getInt(5) != 0,
                                bookmarkedAt = c.getLocalDateTimeOrNull(6),
                                remoteSongCount = c.getIntOrNull(7),
                                thumbnailUrl = c.getStringOrNull(8),
                                playEndpointParams = c.getStringOrNull(9),
                                shuffleEndpointParams = c.getStringOrNull(10),
                                radioEndpointParams = c.getStringOrNull(11),
                                isLocal = c.getInt(12) != 0,
                                isAutoSync = c.getInt(13) != 0,
                            ),
                        )
                    }
                }
                legacyDb.rawQuery("SELECT playlistId, songId, position, setVideoId FROM playlist_song_map ORDER BY position", null).use { c ->
                    while (c.moveToNext()) {
                        val targetPlaylistId = remappedPlaylistIds[c.getString(0)] ?: continue
                        database.insert(
                            PlaylistSongMap(
                                playlistId = targetPlaylistId,
                                songId = c.getString(1),
                                position = c.getInt(2),
                                setVideoId = c.getStringOrNull(3),
                            ),
                        )
                    }
                }

                // 6. Listening History (event) + Play Counts
                legacyDb.rawQuery("SELECT songId, timestamp, playTime FROM event", null).use { c ->
                    while (c.moveToNext()) {
                        val ts = c.getLocalDateTimeOrNull(1) ?: LocalDateTime.now()
                        database.insert(Event(songId = c.getString(0), timestamp = ts, playTime = c.getLong(2)))
                    }
                }
                legacyDb.rawQuery("SELECT song, year, month, count FROM playCount", null).use { c ->
                    while (c.moveToNext()) {
                        val songId = c.getString(0)
                        val year = c.getInt(1)
                        val month = c.getInt(2)
                        val count = c.getInt(3)
                        if (count > 0) {
                            val updatedRows = database.addToPlayCountRow(songId, year, month, count)
                            if (updatedRows == 0) {
                                database.insertPlayCountRow(PlayCountEntity(songId, year, month, count))
                            }
                        }
                    }
                }

                // 7. Search History, Recognition History, Speed Dial, Podcasts, Formats, Lyrics, Related Songs, SetVideoId
                legacyDb.rawQuery("SELECT `query` FROM search_history", null).use { c ->
                    while (c.moveToNext()) {
                        database.insert(SearchHistory(query = c.getString(0)))
                    }
                }
                legacyDb.rawQuery(
                    "SELECT trackId, title, artist, album, coverArtUrl, coverArtHqUrl, genre, releaseDate, label, shazamUrl, appleMusicUrl, spotifyUrl, isrc, youtubeVideoId, recognizedAt, liked FROM recognition_history",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        database.insert(
                            RecognitionHistory(
                                trackId = c.getString(0),
                                title = c.getString(1),
                                artist = c.getString(2),
                                album = c.getStringOrNull(3),
                                coverArtUrl = c.getStringOrNull(4),
                                coverArtHqUrl = c.getStringOrNull(5),
                                genre = c.getStringOrNull(6),
                                releaseDate = c.getStringOrNull(7),
                                label = c.getStringOrNull(8),
                                shazamUrl = c.getStringOrNull(9),
                                appleMusicUrl = c.getStringOrNull(10),
                                spotifyUrl = c.getStringOrNull(11),
                                isrc = c.getStringOrNull(12),
                                youtubeVideoId = c.getStringOrNull(13),
                                recognizedAt = c.getLocalDateTimeOrNull(14) ?: LocalDateTime.now(),
                                liked = c.getInt(15) != 0,
                            ),
                        )
                    }
                }
                legacyDb.rawQuery(
                    "SELECT id, secondaryId, title, subtitle, thumbnailUrl, type, createDate, explicit FROM speed_dial_item",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        database.speedDialDao.insert(
                            SpeedDialItem(
                                id = c.getString(0),
                                secondaryId = c.getStringOrNull(1),
                                title = c.getString(2),
                                subtitle = c.getStringOrNull(3),
                                thumbnailUrl = c.getStringOrNull(4),
                                type = c.getString(5),
                                createDate = c.getLong(6),
                                explicit = c.getInt(7) != 0,
                            ),
                        )
                    }
                }
                legacyDb.rawQuery(
                    "SELECT id, title, author, thumbnailUrl, channelId, bookmarkedAt, lastUpdateTime, libraryAddToken, libraryRemoveToken FROM podcast",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        database.insert(
                            PodcastEntity(
                                id = c.getString(0),
                                title = c.getString(1),
                                author = c.getStringOrNull(2),
                                thumbnailUrl = c.getStringOrNull(3),
                                channelId = c.getStringOrNull(4),
                                bookmarkedAt = c.getLocalDateTimeOrNull(5),
                                lastUpdateTime = c.getLocalDateTimeOrNull(6) ?: LocalDateTime.now(),
                                libraryAddToken = c.getStringOrNull(7),
                                libraryRemoveToken = c.getStringOrNull(8),
                            ),
                        )
                    }
                }
                legacyDb.rawQuery(
                    "SELECT id, itag, mimeType, codecs, bitrate, sampleRate, contentLength, loudnessDb, perceptualLoudnessDb, playbackUrl FROM format",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        database.upsert(
                            FormatEntity(
                                id = c.getString(0),
                                itag = c.getInt(1),
                                mimeType = c.getString(2),
                                codecs = c.getString(3),
                                bitrate = c.getInt(4),
                                sampleRate = c.getIntOrNull(5),
                                contentLength = c.getLong(6),
                                loudnessDb = c.getDoubleOrNull(7),
                                perceptualLoudnessDb = c.getDoubleOrNull(8),
                                playbackUrl = c.getStringOrNull(9),
                            ),
                        )
                    }
                }
                legacyDb.rawQuery("SELECT id, lyrics, provider FROM lyrics", null).use { c ->
                    while (c.moveToNext()) {
                        database.upsert(LyricsEntity(c.getString(0), c.getString(1), c.getString(2)))
                    }
                }
                legacyDb.rawQuery("SELECT songId, relatedSongId FROM related_song_map", null).use { c ->
                    while (c.moveToNext()) {
                        database.insert(RelatedSongMap(songId = c.getString(0), relatedSongId = c.getString(1)))
                    }
                }
                legacyDb.rawQuery("SELECT videoId, setVideoId FROM set_video_id", null).use { c ->
                    while (c.moveToNext()) {
                        database.insert(SetVideoIdEntity(c.getString(0), c.getString(1)))
                    }
                }
            }
        } finally {
            legacyDb.close()
        }
    }

    private suspend fun updateLegacyPromptForUidLocked(
        state: SessionIsolationState,
        uid: String,
    ) {
        if (!state.legacyDataStaged || uid in state.legacyHandledByUids) {
            _pendingLegacyImportPrompt.value = null
            return
        }
        val root = legacyDir()
        if (!root.isDirectory) {
            _pendingLegacyImportPrompt.value = null
            return
        }
        _pendingLegacyImportPrompt.value = summarizeLegacyDir(root)
    }

    private fun summarizeLegacyDir(legacyRoot: File): LegacyLocalDataSummary {
        var likedCount = 0
        var playlistCount = 0
        var historyCount = 0
        val dbFile = File(legacyRoot, dbFileName)
        if (dbFile.isFile) {
            runCatching {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    likedCount = querySingleInt(db, "SELECT COUNT(1) FROM song WHERE liked = 1")
                    playlistCount = querySingleInt(db, "SELECT COUNT(1) FROM playlist")
                    historyCount = querySingleInt(db, "SELECT COUNT(1) FROM event")
                }
            }
        }
        val hasPrefsOrQueue = File(legacyRoot, USER_PREFS_FILE).isFile ||
            PERSISTENT_FILES.any { File(legacyRoot, it).isFile }
        return LegacyLocalDataSummary(
            likedSongsCount = likedCount,
            playlistCount = playlistCount,
            historyCount = historyCount,
            hasPreferencesOrQueue = hasPrefsOrQueue,
        )
    }

    private fun hasSignificantUserDataInLiveDb(): Boolean = runCatching {
        val db = database.openHelper.writableDatabase
        val counts = listOf(
            "SELECT COUNT(1) FROM song WHERE liked = 1 OR inLibrary IS NOT NULL OR totalPlayTime > 0 OR isDownloaded = 1",
            "SELECT COUNT(1) FROM playlist",
            "SELECT COUNT(1) FROM event",
            "SELECT COUNT(1) FROM playCount",
            "SELECT COUNT(1) FROM search_history",
            "SELECT COUNT(1) FROM recognition_history",
            "SELECT COUNT(1) FROM speed_dial_item",
            "SELECT COUNT(1) FROM podcast",
        )
        counts.any { sql ->
            db.query(sql).use { c -> c.moveToFirst() && c.getInt(0) > 0 }
        }
    }.getOrDefault(false)

    private fun queryDownloadedSongIdsFromLiveDb(): Set<String> = runCatching {
        val db = database.openHelper.readableDatabase
        val result = linkedSetOf<String>()
        db.query("SELECT id FROM song WHERE isDownloaded = 1").use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.takeIf { it.isNotBlank() }?.let(result::add)
            }
        }
        result
    }.getOrDefault(emptySet())

    private fun snapshotLiveDatabaseToDir(
        destDir: File,
        clearLiveAfterSnapshot: Boolean,
    ) {
        destDir.mkdirs()
        runCatching { database.checkpoint() }
        runCatching { database.close() }
            .onFailure { Timber.tag(TAG).w("Database close reported %s during snapshot", it.javaClass.simpleName) }

        val liveDb = liveDbFile()
        if (liveDb.isFile) {
            val tmpDest = File(destDir, "$dbFileName.tmp")
            val finalDest = File(destDir, dbFileName)
            liveDb.copyTo(tmpDest, overwrite = true)

            val walFile = File("${liveDb.absolutePath}-wal")
            val shmFile = File("${liveDb.absolutePath}-shm")
            val tmpWal = File("${tmpDest.absolutePath}-wal")
            val tmpShm = File("${tmpDest.absolutePath}-shm")
            if (walFile.isFile) walFile.copyTo(tmpWal, overwrite = true)
            if (shmFile.isFile) shmFile.copyTo(tmpShm, overwrite = true)

            // Consolidate WAL into clean single-file snapshot on the temp copy
            runCatching {
                SQLiteDatabase.openDatabase(
                    tmpDest.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { sqlite ->
                    sqlite.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                    sqlite.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
                }
            }.onFailure {
                Timber.tag(TAG).w(it, "Could not truncate WAL on snapshot copy ${tmpDest.name}")
            }

            tmpWal.delete()
            tmpShm.delete()
            if (finalDest.exists()) finalDest.delete()
            if (!tmpDest.renameTo(finalDest)) {
                tmpDest.copyTo(finalDest, overwrite = true)
                tmpDest.delete()
            }
        }

        if (clearLiveAfterSnapshot) {
            clearLiveDatabaseFiles()
        }
    }

    private fun restoreDatabaseFromDir(sourceDir: File) {
        runCatching { database.close() }
            .onFailure { Timber.tag(TAG).w("Database close reported %s during restore", it.javaClass.simpleName) }
        clearLiveDatabaseFiles()
        val srcDb = File(sourceDir, dbFileName)
        if (srcDb.isFile) {
            val liveDb = liveDbFile()
            liveDb.parentFile?.mkdirs()
            val tmpLive = File("${liveDb.absolutePath}.tmp")
            srcDb.copyTo(tmpLive, overwrite = true)
            if (!tmpLive.renameTo(liveDb)) {
                tmpLive.copyTo(liveDb, overwrite = true)
                tmpLive.delete()
            }
        }
    }

    private fun clearLiveDatabaseFiles() {
        val liveDb = liveDbFile()
        liveDb.delete()
        File("${liveDb.absolutePath}-wal").delete()
        File("${liveDb.absolutePath}-shm").delete()
    }

    private fun persistentFilesExist(): Boolean =
        PERSISTENT_FILES.any { context.filesDir.resolve(it).isFile }

    private fun movePersistentFilesToDir(destDir: File) {
        destDir.mkdirs()
        for (name in PERSISTENT_FILES) {
            val liveFile = context.filesDir.resolve(name)
            val destFile = File(destDir, name)
            if (liveFile.isFile) {
                liveFile.copyTo(destFile, overwrite = true)
                liveFile.delete()
            } else {
                destFile.delete()
            }
        }
    }

    private fun restorePersistentFilesFromDir(sourceDir: File) {
        deleteLivePersistentFiles()
        for (name in PERSISTENT_FILES) {
            val srcFile = File(sourceDir, name)
            val liveFile = context.filesDir.resolve(name)
            if (srcFile.isFile) {
                srcFile.copyTo(liveFile, overwrite = true)
            }
        }
    }

    private fun deleteLivePersistentFiles() {
        for (name in PERSISTENT_FILES) {
            context.filesDir.resolve(name).delete()
        }
    }

    private suspend fun clearRuntimeAuthCaches() {
        YouTube.cookie = null
        YouTube.visitorData = null
        YouTube.dataSyncId = null
        LastFM.sessionKey = null
        runCatching { ListenTogetherClient.getInstance()?.onAuthenticationExpired("Account switched") }
        clearWebViewCookies()
    }

    private suspend fun ensureDisplayNamePopulated(authAccount: AuthAccount?) {
        val googleName = authAccount?.displayName?.takeIf { it.isNotBlank() }
            ?: authAccount?.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
            ?: return
        val prefs = liveDataStore.data.first()
        if (prefs[AccountNameKey].isNullOrBlank()) {
            File(context.filesDir, "datastore").mkdirs()
            runCatching {
                liveDataStore.edit { settings ->
                    settings[AccountNameKey] = googleName
                    settings[UserPromptedForNameKey] = true
                }
            }.onFailure { e ->
                Timber.tag(TAG).w(e, "Failed to populate display name in liveDataStore")
            }
        }
    }

    private fun readOwnedDownloads(dir: File): Set<String> {
        val file = File(dir, OWNED_DOWNLOADS_FILE)
        if (!file.isFile) return emptySet()
        return runCatching {
            json.decodeFromString(OwnedDownloadsState.serializer(), file.readText()).songIds
        }.getOrDefault(emptySet())
    }

    private fun persistOwnedDownloads(dir: File, songIds: Set<String>) {
        dir.mkdirs()
        val target = File(dir, OWNED_DOWNLOADS_FILE)
        val tmp = File(dir, "$OWNED_DOWNLOADS_FILE.tmp")
        tmp.writeText(json.encodeToString(OwnedDownloadsState.serializer(), OwnedDownloadsState(songIds)))
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun readLegacyMigrationProgressStore(legacyRoot: File): LegacyMigrationProgressStore {
        val file = File(legacyRoot, LEGACY_MIGRATION_PROGRESS_FILE)
        if (!file.isFile) return LegacyMigrationProgressStore()
        return runCatching {
            json.decodeFromString(LegacyMigrationProgressStore.serializer(), file.readText())
        }.getOrElse {
            Timber.tag(TAG).w(it, "Failed to parse %s", LEGACY_MIGRATION_PROGRESS_FILE)
            LegacyMigrationProgressStore()
        }
    }

    private fun writeLegacyMigrationProgressStore(
        legacyRoot: File,
        store: LegacyMigrationProgressStore,
    ) {
        legacyRoot.mkdirs()
        val target = File(legacyRoot, LEGACY_MIGRATION_PROGRESS_FILE)
        val tmp = File(legacyRoot, "$LEGACY_MIGRATION_PROGRESS_FILE.tmp")
        tmp.writeText(json.encodeToString(LegacyMigrationProgressStore.serializer(), store))
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun readSessionStateLocked(): SessionIsolationState {
        val file = sessionStateFile()
        if (!file.isFile) return SessionIsolationState()
        return runCatching {
            json.decodeFromString(SessionIsolationState.serializer(), file.readText())
        }.getOrElse {
            Timber.tag(TAG).w(it, "Failed to parse session_state.json")
            SessionIsolationState()
        }
    }

    private fun writeSessionStateLocked(state: SessionIsolationState) {
        profilesRoot().mkdirs()
        val tmp = sessionStateTempFile()
        val target = sessionStateFile()
        tmp.writeText(json.encodeToString(SessionIsolationState.serializer(), state))
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun sanitizeUidToDirName(uid: String): String {
        val safeChars = uid.all { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safeChars && uid.length in 1..128 && uid != LEGACY_UNOWNED_DIR && uid != LOCAL_GUEST_DIR) {
            return uid
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8))
        return "u_" + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun querySingleInt(db: SQLiteDatabase, sql: String): Int =
        runCatching {
            db.rawQuery(sql, null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
        }.getOrDefault(0)

    private fun Cursor.getStringOrNull(index: Int): String? =
        if (isNull(index)) null else getString(index)

    private fun Cursor.getIntOrNull(index: Int): Int? =
        if (isNull(index)) null else getInt(index)

    private fun Cursor.getLongOrNull(index: Int): Long? =
        if (isNull(index)) null else getLong(index)

    private fun Cursor.getDoubleOrNull(index: Int): Double? =
        if (isNull(index)) null else getDouble(index)

    private fun Cursor.getLocalDateTimeOrNull(index: Int): LocalDateTime? {
        if (isNull(index)) return null
        val millis = getLong(index)
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)
    }

    private fun formatLocalGuestWorkspaceKey(localGuestId: String): String =
        "$LOCAL_GUEST_WORKSPACE_PREFIX$localGuestId"

    companion object {
        private const val TAG = "UserSessionData"
        private const val PROFILES_ROOT_DIR = "user_profiles"
        private const val SESSION_STATE_FILE = "session_state.json"
        private const val LEGACY_UNOWNED_DIR = "_legacy_unowned"
        internal const val LOCAL_GUEST_DIR = "_local_guest"
        internal const val LOCAL_GUEST_WORKSPACE_PREFIX = "local_guest:"
        private const val LEGACY_MIGRATION_PROGRESS_FILE = "legacy_migration_progress.json"
        private const val USER_PREFS_FILE = "user_prefs.preferences_pb"
        private const val OWNED_DOWNLOADS_FILE = "owned_downloads.json"

        private val PERSISTENT_FILES = listOf(
            MusicService.PERSISTENT_QUEUE_FILE,
            MusicService.PERSISTENT_AUTOMIX_FILE,
            MusicService.PERSISTENT_PLAYER_STATE_FILE,
        )
    }
}
