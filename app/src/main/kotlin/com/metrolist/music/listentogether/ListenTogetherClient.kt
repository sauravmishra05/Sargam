/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.content.Context
import android.os.SystemClock
import com.metrolist.music.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connection state for the Listen Together feature
 */
enum class ConnectionState {
    NOT_CONFIGURED,
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

/**
 * Room role for the current user
 */
enum class RoomRole {
    HOST,
    GUEST,
    NONE,
}

/**
 * User-visible session/room lifecycle notice
 */
sealed class ListenTogetherNotice {
    data class ConnectionFailed(
        val message: String,
    ) : ListenTogetherNotice()

    data class SessionExpired(
        val message: String,
    ) : ListenTogetherNotice()

    data class RoomClosed(
        val reason: String,
    ) : ListenTogetherNotice()

    data class Kicked(
        val reason: String,
    ) : ListenTogetherNotice()
}

/**
 * Log entry for debugging
 */
data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val message: String,
    val details: String? = null,
)

enum class LogLevel {
    INFO,
    WARNING,
    ERROR,
    DEBUG,
}

/**
 * Pending action to execute when connected
 */
sealed class PendingAction {
    data class CreateRoom(
        val username: String,
    ) : PendingAction()

    data class JoinRoom(
        val roomCode: String,
        val username: String,
    ) : PendingAction()
}

/**
 * Event types for the Listen Together client
 */
sealed class ListenTogetherEvent {
    // Connection events
    data object NotConfigured : ListenTogetherEvent()

    data class Connected(
        val userId: String,
    ) : ListenTogetherEvent()

    data object Disconnected : ListenTogetherEvent()

    data class ConnectionError(
        val error: String,
    ) : ListenTogetherEvent()

    data class Reconnecting(
        val attempt: Int,
        val maxAttempts: Int,
    ) : ListenTogetherEvent()

    data class SessionExpired(
        val reason: String,
    ) : ListenTogetherEvent()

    data class RoomClosed(
        val reason: String,
    ) : ListenTogetherEvent()

    // Room events
    data class RoomCreated(
        val roomCode: String,
        val userId: String,
    ) : ListenTogetherEvent()

    data class JoinRequestReceived(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class JoinApproved(
        val roomCode: String,
        val userId: String,
        val state: RoomState,
    ) : ListenTogetherEvent()

    data class JoinRejected(
        val reason: String,
    ) : ListenTogetherEvent()

    data class UserJoined(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class UserLeft(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class HostChanged(
        val newHostId: String,
        val newHostName: String,
    ) : ListenTogetherEvent()

    data class Kicked(
        val reason: String,
    ) : ListenTogetherEvent()

    data class Reconnected(
        val roomCode: String,
        val userId: String,
        val state: RoomState,
        val isHost: Boolean,
    ) : ListenTogetherEvent()

    data class UserReconnected(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class UserDisconnected(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    // Playback events
    data class PlaybackSync(
        val action: PlaybackActionPayload,
    ) : ListenTogetherEvent()

    data class BufferWait(
        val trackId: String,
        val waitingFor: List<String>,
    ) : ListenTogetherEvent()

    data class BufferComplete(
        val trackId: String,
    ) : ListenTogetherEvent()

    data class SyncStateReceived(
        val state: SyncStatePayload,
    ) : ListenTogetherEvent()

    // Error events
    data class ServerError(
        val code: String,
        val message: String,
    ) : ListenTogetherEvent()
}

/**
 * Firebase Realtime Database client for Listen Together.
 */
@Singleton
class ListenTogetherClient internal constructor(
    private val sessionStore: ListenTogetherSessionStore,
    private val backend: ListenTogetherRealtimeBackend,
    private val authProvider: ListenTogetherAuthProvider,
    private val databaseUrlProvider: ListenTogetherDatabaseUrlProvider,
    private val platformBridge: ListenTogetherPlatformBridge,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val allowInsecureDev: Boolean = BuildConfig.DEBUG,
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val actionTimeoutMs: Long = DEFAULT_ACTION_TIMEOUT_MS,
    private val joinApprovalTimeoutMs: Long = DEFAULT_JOIN_APPROVAL_TIMEOUT_MS,
    private val bufferWaitTimeoutMs: Long = DEFAULT_BUFFER_WAIT_TIMEOUT_MS,
    private val initialReconnectDelayMs: Long = DEFAULT_INITIAL_RECONNECT_DELAY_MS,
    private val maxReconnectDelayMs: Long = DEFAULT_MAX_RECONNECT_DELAY_MS,
    private val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    private val roomTtlMs: Long = DEFAULT_ROOM_TTL_MS,
    initialServerUrl: String? = null,
    private val observeServerUrlChanges: Boolean = true,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        authProvider: ListenTogetherAuthProvider,
        databaseUrlProvider: ListenTogetherDatabaseUrlProvider,
    ) : this(
        sessionStore = DataStoreListenTogetherSessionStore(context),
        backend = PlatformListenTogetherBackendFactory.create(),
        authProvider = authProvider,
        databaseUrlProvider = databaseUrlProvider,
        platformBridge =
            AndroidListenTogetherPlatformBridge(
                context = context,
                uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
            ),
    )

    companion object {
        private const val TAG = "ListenTogether"
        private const val DEFAULT_MAX_RECONNECT_ATTEMPTS = 15
        private const val DEFAULT_INITIAL_RECONNECT_DELAY_MS = 1_000L
        private const val DEFAULT_MAX_RECONNECT_DELAY_MS = 120_000L
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000L
        private const val DEFAULT_ACTION_TIMEOUT_MS = 15_000L
        private const val DEFAULT_JOIN_APPROVAL_TIMEOUT_MS = 120_000L
        private const val DEFAULT_BUFFER_WAIT_TIMEOUT_MS = 4_000L
        private const val DEFAULT_ROOM_TTL_MS = 12 * 60 * 60 * 1000L
        private const val MAX_LOG_ENTRIES = 500
        private const val SESSION_GRACE_PERIOD_MS = 10 * 60 * 1000L
        private const val BACKGROUND_DISCONNECT_DELAY_MS = 30 * 60 * 1000L
        private const val EXPIRY_CHECK_INTERVAL_MS = 30_000L
        private const val RTDB_NOT_CONFIGURED_ERROR = "Firebase Realtime Database is not configured"

        // Notification constants
        const val ACTION_APPROVE_JOIN = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_JOIN"
        const val ACTION_REJECT_JOIN = "com.metrolist.music.LISTEN_TOGETHER_REJECT_JOIN"
        const val ACTION_APPROVE_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_SUGGESTION"
        const val ACTION_REJECT_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_REJECT_SUGGESTION"
        const val EXTRA_USER_ID = "extra_user_id"
        const val EXTRA_SUGGESTION_ID = "extra_suggestion_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

        @Volatile
        private var instance: ListenTogetherClient? = null

        fun getInstance(): ListenTogetherClient? = instance

        fun setInstance(client: ListenTogetherClient) {
            instance = client
        }
    }

    private val clientExceptionHandler =
        CoroutineExceptionHandler { _, t ->
            Timber.tag("ListenTogetherClient").w(t, "Exception in ListenTogetherClient scope")
        }
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob() + clientExceptionHandler)
    private val connectionLock = Any()

    // State flows
    private val _connectionState = MutableStateFlow(ConnectionState.NOT_CONFIGURED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError: StateFlow<String?> = _connectionError.asStateFlow()

    private val _statusNotice = MutableStateFlow<ListenTogetherNotice?>(null)
    val statusNotice: StateFlow<ListenTogetherNotice?> = _statusNotice.asStateFlow()

    private val _reconnectProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val reconnectProgress: StateFlow<Pair<Int, Int>?> = _reconnectProgress.asStateFlow()

    private val _roomState = MutableStateFlow<RoomState?>(null)
    val roomState: StateFlow<RoomState?> = _roomState.asStateFlow()

    private val _role = MutableStateFlow(RoomRole.NONE)
    val role: StateFlow<RoomRole> = _role.asStateFlow()

    private val _userId = MutableStateFlow<String?>(null)
    val userId: StateFlow<String?> = _userId.asStateFlow()

    private val _isAuthenticated = MutableStateFlow(authProvider.isSignedIn())
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    private val _pendingJoinRequests = MutableStateFlow<List<JoinRequestPayload>>(emptyList())
    val pendingJoinRequests: StateFlow<List<JoinRequestPayload>> = _pendingJoinRequests.asStateFlow()

    private val _bufferingUsers = MutableStateFlow<List<String>>(emptyList())
    val bufferingUsers: StateFlow<List<String>> = _bufferingUsers.asStateFlow()

    private val _pendingSuggestions = MutableStateFlow<List<SuggestionReceivedPayload>>(emptyList())
    val pendingSuggestions: StateFlow<List<SuggestionReceivedPayload>> = _pendingSuggestions.asStateFlow()

    private val _blockedUsernames = MutableStateFlow<Set<String>>(emptySet())
    val blockedUsernames: StateFlow<Set<String>> = _blockedUsernames.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _events = MutableSharedFlow<ListenTogetherEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<ListenTogetherEvent> = _events.asSharedFlow()
    private val eventQueue = Channel<ListenTogetherEvent>(Channel.UNLIMITED)

    private val serverClock = ServerClock(elapsedRealtime)
    private val lastPlaybackRevision = AtomicLong(0L)
    private val outgoingRevision = AtomicLong(0L)
    private val sessionApplyGeneration = AtomicInteger(0)

    @Volatile
    private var cachedServerUrl: String? = initialServerUrl

    @Volatile
    private var activeDatabaseUrl: String? = null

    @Volatile
    private var connectionHandle: BackendHandle? = null

    @Volatile
    private var activeConnectionToken: Any? = null

    @Volatile
    private var roomHandle: BackendHandle? = null

    @Volatile
    private var pendingJoinHandle: BackendHandle? = null

    private var connectTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var pendingActionTimeoutJob: Job? = null
    private var backgroundDisconnectJob: Job? = null
    private var bufferWaitTimeoutJob: Job? = null
    private var expiryWatchdogJob: Job? = null
    private var reconnectAttempts = 0

    // Session info for reconnection
    private var sessionToken: String? = null
    private var storedUsername: String? = null
    private var storedRoomCode: String? = null
    private var wasHost: Boolean = false
    private var sessionStartTime: Long = 0L
    private var roomExpiresAtMs: Long = 0L

    // Incremental diff tracking
    private val seenJoinRequestIds = mutableSetOf<String>()
    private val seenSuggestionIds = mutableSetOf<String>()
    private val seenGuestSuggestionResolution = mutableMapOf<String, String>()
    private var pendingBufferTrackId: String? = null
    private var lastHandledBufferCompletedAt: Long = 0L
    private var latestPlaybackSnapshot: RtdbPlaybackState? = null
    private var userRemovedDuringSession = false

    // Pending actions to execute when connected
    private var pendingAction: PendingAction? = null

    @Volatile
    private var isNetworkAvailable = platformBridge.isNetworkCurrentlyConnected()

    init {
        setInstance(this)
        if (initialServerUrl != null) {
            cachedServerUrl = sanitizeConfiguredUrl(initialServerUrl)
            updateIdleStateForEndpoint(resolveEndpoint())
        }
        platformBridge.ensureNotificationChannel()
        platformBridge.registerLifecycleObserver { isForeground ->
            evaluateBackgroundDisconnectPolicy(if (isForeground) "app_foreground" else "app_background")
        }
        scope.launch {
            for (event in eventQueue) {
                _events.emit(event)
            }
        }
        scope.launch {
            initializeAsyncState()
            observeAuthChanges()
            if (observeServerUrlChanges) {
                observeServerUrl()
            }
            observeNetworkChanges()
        }
    }

    private fun emitEvent(event: ListenTogetherEvent) {
        if (eventQueue.trySend(event).isFailure) {
            log(LogLevel.ERROR, "Failed to queue Listen Together event", event::class.simpleName)
        }
    }

    private fun sanitizeConfiguredUrl(url: String): String =
        if (ListenTogetherServers.isLegacyUnavailableDefault(url)) "" else url.trim()

    private fun resolveEndpoint(): EndpointValidation =
        ListenTogetherServers.resolveDatabaseEndpoint(
            configuredOverrideUrl = cachedServerUrl,
            firebaseOptionsDatabaseUrl = databaseUrlProvider.getFirebaseOptionsDatabaseUrl(),
            allowInsecureDev = allowInsecureDev,
        )

    private fun updateIdleStateForEndpoint(validation: EndpointValidation) {
        synchronized(connectionLock) {
            if (_connectionState.value == ConnectionState.CONNECTED ||
                _connectionState.value == ConnectionState.CONNECTING ||
                _connectionState.value == ConnectionState.RECONNECTING
            ) {
                return
            }
            when (validation) {
                is EndpointValidation.NotConfigured -> {
                    _connectionState.value = ConnectionState.NOT_CONFIGURED
                    _connectionError.value = RTDB_NOT_CONFIGURED_ERROR
                }

                is EndpointValidation.Valid -> {
                    if (_connectionState.value == ConnectionState.NOT_CONFIGURED ||
                        _connectionState.value == ConnectionState.ERROR
                    ) {
                        _connectionState.value = ConnectionState.DISCONNECTED
                    }
                    _connectionError.value = null
                }

                is EndpointValidation.Invalid -> {
                    if (_connectionState.value == ConnectionState.NOT_CONFIGURED) {
                        _connectionState.value = ConnectionState.DISCONNECTED
                    }
                }
            }
        }
    }

    private suspend fun initializeAsyncState() {
        val generationAtLoadStart = sessionApplyGeneration.get()
        runCatching {
            val rawUrl = cachedServerUrl ?: sessionStore.getServerUrl()
            val sanitized = sanitizeConfiguredUrl(rawUrl)
            if (sanitized != rawUrl.trim() && ListenTogetherServers.isLegacyUnavailableDefault(rawUrl)) {
                log(LogLevel.INFO, "Cleared legacy Listen Together server URL")
                sessionStore.setServerUrl(sanitized)
            }
            cachedServerUrl = sanitized
            updateIdleStateForEndpoint(resolveEndpoint())
        }.onFailure { e ->
            log(LogLevel.ERROR, "Failed to load Listen Together backend config", e.message)
        }

        runCatching {
            val session = sessionStore.loadSession()
            if (session != null) {
                val age = wallClockMs() - session.timestampMs
                val currentUid = authProvider.currentUserId.value
                val uidMatches = currentUid != null && currentUid == session.userId
                if (age in 0 until SESSION_GRACE_PERIOD_MS && uidMatches) {
                    if (generationAtLoadStart == sessionApplyGeneration.get()) {
                        sessionToken = session.token
                        storedRoomCode = session.roomCode.ifEmpty { null }
                        _userId.value = session.userId.ifEmpty { null }
                        wasHost = session.isHost
                        sessionStartTime = session.timestampMs
                        log(LogLevel.INFO, "Loaded persisted session", "Host: ${session.isHost}")
                    }
                } else if (generationAtLoadStart == sessionApplyGeneration.get()) {
                    log(LogLevel.INFO, "Cleared stale persisted session")
                    sessionStore.clearSession()
                }
            }
        }.onFailure { e ->
            log(LogLevel.ERROR, "Failed to load persisted session", e.message)
        }

        runCatching {
            _blockedUsernames.value = sessionStore.getBlockedUsernames()
        }.onFailure { e ->
            log(LogLevel.ERROR, "Failed to load blocked usernames", e.message)
            _blockedUsernames.value = emptySet()
        }
    }

    private fun observeAuthChanges() {
        scope.launch {
            var previousUid: String? = authProvider.currentUserId.value
            authProvider.currentUserId.collect { uid ->
                _isAuthenticated.value = !uid.isNullOrBlank()
                if (previousUid != null && previousUid != uid) {
                    onAuthenticationExpired("Account signed out")
                } else if (uid != null && _connectionError.value?.contains("Sign in", ignoreCase = true) == true) {
                    _connectionError.value = null
                    updateIdleStateForEndpoint(resolveEndpoint())
                }
                previousUid = uid
            }
        }
    }

    private fun observeServerUrl() {
        scope.launch {
            sessionStore.observeServerUrl().collect { rawUrl ->
                val sanitized = sanitizeConfiguredUrl(rawUrl)
                if (sanitized != rawUrl.trim() && ListenTogetherServers.isLegacyUnavailableDefault(rawUrl)) {
                    sessionStore.setServerUrl(sanitized)
                }
                val previous = cachedServerUrl
                cachedServerUrl = sanitized
                if (previous != null && previous != sanitized) {
                    handleServerConfigurationChanged()
                } else {
                    updateIdleStateForEndpoint(resolveEndpoint())
                }
            }
        }
    }

    private fun handleServerConfigurationChanged() {
        val validation = resolveEndpoint()
        val hasLiveConnection =
            synchronized(connectionLock) {
                connectionHandle != null || roomHandle != null || reconnectJob?.isActive == true
            }
        if (hasLiveConnection) {
            teardownConnectionAndSession()
        }
        when (validation) {
            is EndpointValidation.NotConfigured -> {
                _connectionState.value = ConnectionState.NOT_CONFIGURED
                _connectionError.value = RTDB_NOT_CONFIGURED_ERROR
            }

            is EndpointValidation.Valid -> {
                log(
                    LogLevel.INFO,
                    "Realtime Database configuration updated",
                    ListenTogetherServers.redactUrlForLogging(validation.normalizedUrl),
                )
                _connectionState.value = ConnectionState.DISCONNECTED
                _connectionError.value = null
            }

            is EndpointValidation.Invalid -> {
                _connectionState.value = ConnectionState.ERROR
                _connectionError.value = validation.reason
            }
        }
    }

    fun refreshServerConfiguration() {
        scope.launch {
            val rawUrl = sessionStore.getServerUrl()
            val sanitized = sanitizeConfiguredUrl(rawUrl)
            if (sanitized != rawUrl.trim() && ListenTogetherServers.isLegacyUnavailableDefault(rawUrl)) {
                sessionStore.setServerUrl(sanitized)
            }
            val changed = cachedServerUrl != sanitized
            cachedServerUrl = sanitized
            if (changed) {
                handleServerConfigurationChanged()
            } else {
                updateIdleStateForEndpoint(resolveEndpoint())
            }
        }
    }

    fun clearStatusNotice() {
        _statusNotice.value = null
    }

    private fun shouldDisconnectForBackgroundIdle(): Boolean {
        val connectedOrConnecting =
            _connectionState.value == ConnectionState.CONNECTED ||
                _connectionState.value == ConnectionState.CONNECTING ||
                _connectionState.value == ConnectionState.RECONNECTING

        return !platformBridge.isAppInForeground() &&
            _roomState.value == null &&
            pendingAction == null &&
            connectedOrConnecting
    }

    private fun evaluateBackgroundDisconnectPolicy(source: String) {
        if (!shouldDisconnectForBackgroundIdle()) {
            backgroundDisconnectJob?.cancel()
            backgroundDisconnectJob = null
            return
        }

        if (backgroundDisconnectJob?.isActive == true) return

        log(
            LogLevel.INFO,
            "Scheduling background idle disconnect",
            "Disconnecting in ${BACKGROUND_DISCONNECT_DELAY_MS / 60000} minutes ($source)",
        )

        backgroundDisconnectJob =
            scope.launch {
                delay(BACKGROUND_DISCONNECT_DELAY_MS)
                if (shouldDisconnectForBackgroundIdle()) {
                    log(LogLevel.INFO, "Background idle timeout reached", "Disconnecting to save battery")
                    backgroundDisconnectJob = null
                    disconnect()
                }
            }
    }

    private fun observeNetworkChanges() {
        scope.launch {
            try {
                platformBridge.networkStatus.collect { available ->
                    val previous = isNetworkAvailable
                    isNetworkAvailable = available

                    if (available && !previous) {
                        log(LogLevel.INFO, "Network restored, checking if reconnection needed")
                        val state = _connectionState.value
                        if (state == ConnectionState.ERROR ||
                            state == ConnectionState.DISCONNECTED ||
                            state == ConnectionState.RECONNECTING
                        ) {
                            if (sessionToken != null || _roomState.value != null) {
                                reconnectAttempts = 0
                                _reconnectProgress.value = null
                                connectInternal(fromReconnect = true)
                            }
                        }
                    } else if (!available && previous) {
                        log(LogLevel.WARNING, "Network lost")
                    }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error observing network changes")
            }
        }
    }

    private fun savePersistedSession() {
        val token = sessionToken ?: return
        val snapshot =
            PersistedListenTogetherSession(
                token = token,
                roomCode = storedRoomCode ?: "",
                userId = _userId.value ?: "",
                isHost = wasHost,
                timestampMs = wallClockMs(),
            )
        scope.launch {
            runCatching { sessionStore.saveSession(snapshot) }
                .onFailure { log(LogLevel.ERROR, "Failed to save persisted session", it.message) }
        }
    }

    private fun clearPersistedSession() {
        scope.launch {
            runCatching { sessionStore.clearSession() }
                .onFailure { log(LogLevel.ERROR, "Failed to clear persisted session", it.message) }
        }
    }

    private fun calculateBackoffDelay(attempt: Int): Long {
        val shift = minOf(maxOf(attempt - 1, 0), 6)
        val exponentialDelay = initialReconnectDelayMs shl shift
        val cappedDelay = minOf(exponentialDelay, maxReconnectDelayMs)
        val jitter = (cappedDelay * 0.2 * Math.random()).toLong()
        return cappedDelay + jitter
    }

    private fun log(
        level: LogLevel,
        message: String,
        details: String? = null,
    ) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))
        val entry = LogEntry(timestamp, level, message, details)
        _logs.value = (_logs.value + entry).takeLast(MAX_LOG_ENTRIES)

        when (level) {
            LogLevel.ERROR -> Timber.tag(TAG).e("$message ${details ?: ""}")
            LogLevel.WARNING -> Timber.tag(TAG).w("$message ${details ?: ""}")
            LogLevel.DEBUG -> Timber.tag(TAG).d("$message ${details ?: ""}")
            LogLevel.INFO -> Timber.tag(TAG).i("$message ${details ?: ""}")
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun connect() {
        if (cachedServerUrl == null) {
            scope.launch {
                val url = sanitizeConfiguredUrl(sessionStore.getServerUrl())
                cachedServerUrl = url
                connectInternal(fromReconnect = false)
            }
            return
        }
        connectInternal(fromReconnect = false)
    }

    private fun requireSignedInUid(): String? {
        val uid = authProvider.currentUserId.value?.takeIf { it.isNotBlank() }
        if (uid == null) {
            val message = "Sign in to Sargam to use Listen Together"
            synchronized(connectionLock) {
                cancelTimersLocked()
                pendingAction = null
                _connectionError.value = message
                _reconnectProgress.value = null
                _statusNotice.value = ListenTogetherNotice.ConnectionFailed(message)
                _connectionState.value = ConnectionState.ERROR
            }
            log(LogLevel.WARNING, "Listen Together requires Firebase authentication")
            emitEvent(ListenTogetherEvent.ServerError("auth_required", message))
            emitEvent(ListenTogetherEvent.ConnectionError(message))
            return null
        }
        return uid
    }

    private fun connectInternal(fromReconnect: Boolean) {
        val validation = resolveEndpoint()
        when (validation) {
            is EndpointValidation.NotConfigured -> {
                synchronized(connectionLock) {
                    cancelTimersLocked()
                    pendingAction = null
                    _connectionError.value = RTDB_NOT_CONFIGURED_ERROR
                    _reconnectProgress.value = null
                    _connectionState.value = ConnectionState.NOT_CONFIGURED
                }
                log(LogLevel.WARNING, "Listen Together is not configured", RTDB_NOT_CONFIGURED_ERROR)
                emitEvent(ListenTogetherEvent.NotConfigured)
                emitEvent(ListenTogetherEvent.ConnectionError(RTDB_NOT_CONFIGURED_ERROR))
                return
            }

            is EndpointValidation.Invalid -> {
                synchronized(connectionLock) {
                    cancelTimersLocked()
                    pendingAction = null
                    _connectionError.value = validation.reason
                    _reconnectProgress.value = null
                    _statusNotice.value = ListenTogetherNotice.ConnectionFailed(validation.reason)
                    _connectionState.value = ConnectionState.ERROR
                }
                log(LogLevel.ERROR, "Invalid Firebase Realtime Database URL", validation.reason)
                emitEvent(ListenTogetherEvent.ConnectionError(validation.reason))
                return
            }

            is EndpointValidation.Valid -> Unit
        }

        val uid = requireSignedInUid() ?: return
        val dbUrl = validation.normalizedUrl

        val connectionToken = Any()
        var previousHandleToClose: BackendHandle? = null
        val shouldConnect: Boolean
        synchronized(connectionLock) {
            val currentState = _connectionState.value
            if (currentState == ConnectionState.CONNECTED || currentState == ConnectionState.CONNECTING) {
                log(LogLevel.WARNING, "Already connected or connecting")
                return
            }
            if (currentState == ConnectionState.RECONNECTING && connectionHandle != null) {
                log(LogLevel.WARNING, "Reconnection attempt already in flight")
                return
            }
            if (!fromReconnect) {
                reconnectJob?.cancel()
                reconnectJob = null
            }

            if (!isNetworkAvailable) {
                shouldConnect = false
            } else {
                _connectionError.value = null
                _statusNotice.value = null
                _connectionState.value = if (fromReconnect) ConnectionState.RECONNECTING else ConnectionState.CONNECTING
                activeDatabaseUrl = dbUrl
                _userId.value = uid
                serverClock.reset()
                previousHandleToClose = connectionHandle
                connectionHandle = null
                activeConnectionToken = connectionToken
                shouldConnect = true
            }
        }
        previousHandleToClose?.let { runCatching { it.close() } }

        if (!shouldConnect) {
            handleConnectionFailure(BackendFailure.NetworkError("No internet connection"))
            return
        }

        evaluateBackgroundDisconnectPolicy("connect")
        log(
            LogLevel.INFO,
            "Connecting to Firebase Realtime Database",
            ListenTogetherServers.redactUrlForLogging(dbUrl),
        )

        val observer =
            object : RtdbConnectionObserver {
                override fun onConnectedChanged(connected: Boolean) {
                    if (connected) {
                        val shouldHandle =
                            synchronized(connectionLock) {
                                if (activeConnectionToken !== connectionToken) {
                                    false
                                } else {
                                    connectTimeoutJob?.cancel()
                                    connectTimeoutJob = null
                                    reconnectJob?.cancel()
                                    reconnectJob = null
                                    val firstConnect = _connectionState.value != ConnectionState.CONNECTED
                                    _connectionState.value = ConnectionState.CONNECTED
                                    _connectionError.value = null
                                    _reconnectProgress.value = null
                                    reconnectAttempts = 0
                                    firstConnect
                                }
                            }
                        if (!shouldHandle) return

                        log(LogLevel.INFO, "Connected to Firebase Realtime Database")
                        evaluateBackgroundDisconnectPolicy("rtdb_connected")
                        emitEvent(ListenTogetherEvent.Connected(uid))

                        val token = sessionToken
                        val roomCode = storedRoomCode
                        if (token != null && roomCode != null) {
                            attemptSessionReconnect(dbUrl, roomCode, uid)
                        } else {
                            executePendingAction(dbUrl, uid)
                        }
                    } else {
                        var handleToClose: BackendHandle? = null
                        val wasConnected =
                            synchronized(connectionLock) {
                                if (activeConnectionToken !== connectionToken) {
                                    false
                                } else if (_connectionState.value == ConnectionState.CONNECTED) {
                                    activeConnectionToken = null
                                    handleToClose = connectionHandle
                                    connectionHandle = null
                                    true
                                } else {
                                    false
                                }
                            }
                        if (wasConnected) {
                            handleToClose?.let { runCatching { it.close() } }
                            log(LogLevel.WARNING, "Realtime Database connection interrupted")
                            handleDisconnect("Connection to Realtime Database lost")
                        }
                    }
                }

                override fun onServerTimeOffsetChanged(offsetMs: Long) {
                    if (synchronized(connectionLock) { activeConnectionToken !== connectionToken }) return
                    serverClock.updateServerTimeOffset(offsetMs, wallClockMs())
                }

                override fun onError(failure: BackendFailure) {
                    var handleToClose: BackendHandle? = null
                    val isCurrent =
                        synchronized(connectionLock) {
                            if (activeConnectionToken !== connectionToken) {
                                false
                            } else {
                                activeConnectionToken = null
                                handleToClose = connectionHandle
                                connectionHandle = null
                                connectTimeoutJob?.cancel()
                                connectTimeoutJob = null
                                true
                            }
                        }
                    if (!isCurrent) return
                    handleToClose?.let { runCatching { it.close() } }
                    log(LogLevel.ERROR, "Realtime Database connection failure", failure.message)
                    handleConnectionFailure(failure)
                }
            }

        try {
            val handle = backend.connect(dbUrl, observer)
            var staleHandleToClose: BackendHandle? = null
            synchronized(connectionLock) {
                if (activeConnectionToken !== connectionToken) {
                    staleHandleToClose = handle
                } else {
                    connectionHandle = handle
                    if (_connectionState.value != ConnectionState.CONNECTED) {
                        connectTimeoutJob?.cancel()
                        connectTimeoutJob =
                            scope.launch {
                                delay(connectTimeoutMs)
                                val timedOutHandle: BackendHandle? =
                                    synchronized(connectionLock) {
                                        if (activeConnectionToken === connectionToken && _connectionState.value != ConnectionState.CONNECTED) {
                                            activeConnectionToken = null
                                            val current = connectionHandle
                                            connectionHandle = null
                                            current
                                        } else {
                                            null
                                        }
                                    }
                                if (timedOutHandle != null) {
                                    runCatching { timedOutHandle.close() }
                                    log(LogLevel.ERROR, "Connection timed out after ${connectTimeoutMs}ms")
                                    handleConnectionFailure(BackendFailure.NetworkError("Connection timed out"))
                                }
                            }
                    }
                }
            }
            staleHandleToClose?.let { runCatching { it.close() } }
        } catch (e: Exception) {
            synchronized(connectionLock) {
                if (activeConnectionToken === connectionToken) {
                    activeConnectionToken = null
                    connectionHandle = null
                }
                connectTimeoutJob?.cancel()
                connectTimeoutJob = null
            }
            log(LogLevel.ERROR, "Failed to initiate Realtime Database connection", e.message)
            handleConnectionFailure(e)
        }
    }

    private fun startPendingActionTimeout(
        timeoutMs: Long,
        timeoutMessage: String,
    ) {
        pendingActionTimeoutJob?.cancel()
        pendingActionTimeoutJob =
            scope.launch {
                delay(timeoutMs)
                val hadPending =
                    synchronized(connectionLock) {
                        val action = pendingAction
                        pendingAction = null
                        action != null || sessionToken != null
                    }
                if (hadPending && !isInRoom) {
                    val code = storedRoomCode
                    val dbUrl = activeDatabaseUrl
                    val uid = authProvider.currentUserId.value
                    pendingJoinHandle?.close()
                    pendingJoinHandle = null
                    if (code != null && dbUrl != null && uid != null) {
                        runCatching { backend.cancelJoinRequest(dbUrl, code, uid) }
                    }
                    log(LogLevel.ERROR, "Pending room action timed out")
                    _connectionError.value = timeoutMessage
                    _statusNotice.value = ListenTogetherNotice.ConnectionFailed(timeoutMessage)
                    emitEvent(ListenTogetherEvent.ConnectionError(timeoutMessage))
                }
            }
    }

    private fun cancelPendingActionTimeout() {
        pendingActionTimeoutJob?.cancel()
        pendingActionTimeoutJob = null
    }

    private fun cancelTimersLocked() {
        connectTimeoutJob?.cancel()
        connectTimeoutJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        pendingActionTimeoutJob?.cancel()
        pendingActionTimeoutJob = null
        backgroundDisconnectJob?.cancel()
        backgroundDisconnectJob = null
        bufferWaitTimeoutJob?.cancel()
        bufferWaitTimeoutJob = null
        expiryWatchdogJob?.cancel()
        expiryWatchdogJob = null
    }

    private fun executePendingAction(
        dbUrl: String,
        uid: String,
    ) {
        val action =
            synchronized(connectionLock) {
                val next = pendingAction
                pendingAction = null
                next
            } ?: return
        evaluateBackgroundDisconnectPolicy("pending_action_started")

        when (action) {
            is PendingAction.CreateRoom -> {
                log(LogLevel.INFO, "Executing pending create room")
                startPendingActionTimeout(actionTimeoutMs, "Creating room timed out")
                performCreateRoom(dbUrl, uid, action.username)
            }

            is PendingAction.JoinRoom -> {
                log(LogLevel.INFO, "Executing pending join room")
                startPendingActionTimeout(joinApprovalTimeoutMs, "Join request timed out waiting for approval")
                performJoinRoom(dbUrl, uid, action.roomCode, action.username)
            }
        }
    }

    private fun performCreateRoom(
        dbUrl: String,
        uid: String,
        username: String,
    ) {
        scope.launch {
            val autoApproveJoins = sessionStore.isAutoApproveJoins()
            val autoApproveSuggestions = sessionStore.isAutoApproveSuggestions()
            val result =
                backend.createRoom(
                    databaseUrl = dbUrl,
                    uid = uid,
                    username = username,
                    autoApproveJoins = autoApproveJoins,
                    autoApproveSuggestions = autoApproveSuggestions,
                    ttlMs = roomTtlMs,
                )
            cancelPendingActionTimeout()
            result
                .onSuccess { snapshot ->
                    applyEnteredRoom(
                        dbUrl = dbUrl,
                        uid = uid,
                        snapshot = snapshot,
                        emitReconnected = false,
                        isNewHostRoom = true,
                    )
                }.onFailure { error ->
                    val failure = error as? BackendFailure ?: BackendFailure.NetworkError(error.message ?: "Failed to create room")
                    _connectionError.value = failure.message
                    _statusNotice.value = ListenTogetherNotice.ConnectionFailed(failure.message)
                    emitEvent(ListenTogetherEvent.ServerError(failure.code, failure.message))
                    emitEvent(ListenTogetherEvent.ConnectionError(failure.message))
                }
        }
    }

    private fun performJoinRoom(
        dbUrl: String,
        uid: String,
        roomCode: String,
        username: String,
    ) {
        scope.launch {
            storedRoomCode = roomCode
            val estimatedServerNow = serverClock.now() ?: wallClockMs()
            val result =
                backend.requestJoinRoom(
                    databaseUrl = dbUrl,
                    roomCode = roomCode,
                    uid = uid,
                    username = username,
                    estimatedServerNowMs = estimatedServerNow,
                )
            result
                .onSuccess { attempt ->
                    when (attempt) {
                        is RtdbJoinAttemptResult.Approved -> {
                            cancelPendingActionTimeout()
                            applyEnteredRoom(
                                dbUrl = dbUrl,
                                uid = uid,
                                snapshot = attempt.snapshot,
                                emitReconnected = false,
                                isNewHostRoom = false,
                            )
                        }

                        is RtdbJoinAttemptResult.PendingApproval -> {
                            pendingJoinHandle?.close()
                            pendingJoinHandle =
                                backend.observePendingJoin(
                                    databaseUrl = dbUrl,
                                    roomCode = roomCode,
                                    uid = uid,
                                    observer =
                                        object : RtdbPendingJoinObserver {
                                            override fun onApproved(snapshot: RtdbRoomSnapshot) {
                                                pendingJoinHandle?.close()
                                                pendingJoinHandle = null
                                                cancelPendingActionTimeout()
                                                applyEnteredRoom(
                                                    dbUrl = dbUrl,
                                                    uid = uid,
                                                    snapshot = snapshot,
                                                    emitReconnected = false,
                                                    isNewHostRoom = false,
                                                )
                                            }

                                            override fun onRejected(reason: String) {
                                                pendingJoinHandle?.close()
                                                pendingJoinHandle = null
                                                cancelPendingActionTimeout()
                                                storedRoomCode = null
                                                emitEvent(ListenTogetherEvent.JoinRejected(reason))
                                            }

                                            override fun onUnavailable(failure: BackendFailure) {
                                                pendingJoinHandle?.close()
                                                pendingJoinHandle = null
                                                cancelPendingActionTimeout()
                                                storedRoomCode = null
                                                when (failure) {
                                                    is BackendFailure.RoomClosed,
                                                    is BackendFailure.RoomNotFound,
                                                    is BackendFailure.RoomExpired,
                                                    -> emitEvent(ListenTogetherEvent.JoinRejected(failure.message))
                                                    else -> {
                                                        _connectionError.value = failure.message
                                                        emitEvent(ListenTogetherEvent.ServerError(failure.code, failure.message))
                                                    }
                                                }
                                            }
                                        },
                                )
                        }
                    }
                }.onFailure { error ->
                    cancelPendingActionTimeout()
                    storedRoomCode = null
                    val failure = error as? BackendFailure ?: BackendFailure.NetworkError(error.message ?: "Failed to join room")
                    log(LogLevel.WARNING, "Join room failed", failure.code)
                    when (failure) {
                        is BackendFailure.RoomNotFound,
                        is BackendFailure.RoomClosed,
                        is BackendFailure.RoomExpired,
                        is BackendFailure.Rejected,
                        -> emitEvent(ListenTogetherEvent.JoinRejected(failure.message))

                        else -> {
                            _connectionError.value = failure.message
                            emitEvent(ListenTogetherEvent.ServerError(failure.code, failure.message))
                        }
                    }
                }
        }
    }

    private fun attemptSessionReconnect(
        dbUrl: String,
        roomCode: String,
        uid: String,
    ) {
        log(LogLevel.INFO, "Attempting to reconnect to previous session")
        startPendingActionTimeout(actionTimeoutMs, "Session reconnection timed out")
        scope.launch {
            val estimatedServerNow = serverClock.now() ?: wallClockMs()
            val result = backend.reconnectToRoom(dbUrl, roomCode, uid, estimatedServerNow)
            cancelPendingActionTimeout()
            result
                .onSuccess { snapshot ->
                    applyEnteredRoom(
                        dbUrl = dbUrl,
                        uid = uid,
                        snapshot = snapshot,
                        emitReconnected = true,
                        isNewHostRoom = false,
                    )
                }.onFailure { error ->
                    val failure = error as? BackendFailure ?: BackendFailure.NetworkError(error.message ?: "Reconnect failed")
                    when (failure) {
                        is BackendFailure.RoomExpired -> {
                            clearRoomSessionState()
                            _connectionError.value = failure.message
                            _statusNotice.value = ListenTogetherNotice.SessionExpired(failure.message)
                            emitEvent(ListenTogetherEvent.SessionExpired(failure.message))
                        }

                        is BackendFailure.RoomNotFound,
                        is BackendFailure.RoomClosed,
                        -> {
                            clearRoomSessionState()
                            _connectionError.value = failure.message
                            _statusNotice.value = ListenTogetherNotice.RoomClosed(failure.message)
                            emitEvent(ListenTogetherEvent.RoomClosed(failure.message))
                        }

                        is BackendFailure.Rejected -> {
                            clearRoomSessionState()
                            _statusNotice.value = ListenTogetherNotice.Kicked(failure.message)
                            emitEvent(ListenTogetherEvent.Kicked(failure.message))
                        }

                        else -> {
                            _connectionError.value = failure.message
                            _statusNotice.value = ListenTogetherNotice.ConnectionFailed(failure.message)
                            emitEvent(ListenTogetherEvent.ConnectionError(failure.message))
                        }
                    }
                }
        }
    }

    private fun applyEnteredRoom(
        dbUrl: String,
        uid: String,
        snapshot: RtdbRoomSnapshot,
        emitReconnected: Boolean,
        isNewHostRoom: Boolean,
    ) {
        val isHostNow = snapshot.meta.hostId == uid
        val roomStateValue = snapshot.toProtocolRoomState()
        val revisionValue = snapshot.playback?.revision ?: 0L

        synchronized(connectionLock) {
            pendingAction = null
        }

        _userId.value = uid
        _role.value = if (isHostNow) RoomRole.HOST else RoomRole.GUEST
        wasHost = isHostNow
        storedRoomCode = snapshot.roomCode
        sessionToken = "rtdb:${snapshot.roomCode}:$uid"
        sessionStartTime = wallClockMs()
        roomExpiresAtMs = snapshot.meta.expiresAt
        activeDatabaseUrl = dbUrl
        latestPlaybackSnapshot = snapshot.playback
        lastPlaybackRevision.set(revisionValue)
        outgoingRevision.set(revisionValue)
        seenJoinRequestIds.clear()
        seenSuggestionIds.clear()
        seenGuestSuggestionResolution.clear()
        pendingBufferTrackId = null
        lastHandledBufferCompletedAt = 0L
        userRemovedDuringSession = false
        _connectionError.value = null
        _statusNotice.value = null
        _reconnectProgress.value = null
        reconnectAttempts = 0

        _roomState.value = roomStateValue
        savePersistedSession()
        evaluateBackgroundDisconnectPolicy("entered_room")
        platformBridge.acquireWakeLock()

        attachRoomObserver(dbUrl, snapshot.roomCode, uid, isHostNow)
        startExpiryWatchdog()

        when {
            emitReconnected -> {
                log(LogLevel.INFO, "Successfully reconnected to room", "isHost: $isHostNow")
                emitEvent(ListenTogetherEvent.Reconnected(snapshot.roomCode, uid, roomStateValue, isHostNow))
            }

            isNewHostRoom -> {
                log(LogLevel.INFO, "Room created")
                emitEvent(ListenTogetherEvent.RoomCreated(snapshot.roomCode, uid))
                platformBridge.showRoomCreatedMessage(snapshot.roomCode)
            }

            else -> {
                log(LogLevel.INFO, "Joined room")
                emitEvent(ListenTogetherEvent.JoinApproved(snapshot.roomCode, uid, roomStateValue))
            }
        }
    }

    private fun attachRoomObserver(
        dbUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
    ) {
        roomHandle?.close()
        roomHandle =
            backend.observeRoom(
                databaseUrl = dbUrl,
                roomCode = roomCode,
                uid = uid,
                isHost = isHost,
                observer =
                    object : RtdbRoomObserver {
                        override fun onRoomMetaChanged(meta: RtdbRoomMeta?) {
                            handleRoomMetaChanged(dbUrl, roomCode, uid, meta)
                        }

                        override fun onUsersChanged(users: List<RtdbRoomUser>) {
                            handleUsersChanged(uid, users)
                        }

                        override fun onPlaybackChanged(playback: RtdbPlaybackState?) {
                            handlePlaybackSnapshot(uid, playback)
                        }

                        override fun onJoinRequestsChanged(requests: List<RtdbJoinRequest>) {
                            handleJoinRequestsChanged(requests)
                        }

                        override fun onBufferingChanged(entries: List<RtdbBufferingEntry>) {
                            handleBufferingChanged(dbUrl, roomCode, uid, entries)
                        }

                        override fun onBufferSignalChanged(signal: RtdbBufferSignal?) {
                            handleBufferSignalChanged(signal)
                        }

                        override fun onSuggestionsChanged(suggestions: List<RtdbSuggestion>) {
                            handleSuggestionsChanged(uid, suggestions)
                        }

                        override fun onKicked(entry: RtdbKickedEntry) {
                            handleKickedInternal(dbUrl, roomCode, uid, entry)
                        }

                        override fun onCancelled(failure: BackendFailure) {
                            if (!isInRoom) return
                            log(LogLevel.WARNING, "Room observer cancelled", failure.code)
                            if (failure is BackendFailure.PermissionDenied) {
                                val reason = "Room closed or access expired"
                                clearRoomSessionState()
                                _connectionError.value = reason
                                _statusNotice.value = ListenTogetherNotice.RoomClosed(reason)
                                emitEvent(ListenTogetherEvent.RoomClosed(reason))
                            }
                        }
                    },
            )
    }

    private fun handleRoomMetaChanged(
        dbUrl: String,
        roomCode: String,
        uid: String,
        meta: RtdbRoomMeta?,
    ) {
        val currentRoom = _roomState.value ?: return
        if (meta == null || meta.isClosed) {
            log(LogLevel.INFO, "Room closed by host")
            clearRoomSessionState()
            val reason = "Room closed by host"
            _statusNotice.value = ListenTogetherNotice.RoomClosed(reason)
            emitEvent(ListenTogetherEvent.RoomClosed(reason))
            return
        }

        roomExpiresAtMs = meta.expiresAt
        val nowMs = serverClock.now() ?: wallClockMs()
        if (meta.expiresAt in 1..nowMs) {
            if (_role.value == RoomRole.HOST) {
                scope.launch { backend.cleanupExpiredRoom(dbUrl, roomCode, uid) }
            }
            clearRoomSessionState()
            val reason = "Room expired"
            _statusNotice.value = ListenTogetherNotice.SessionExpired(reason)
            emitEvent(ListenTogetherEvent.SessionExpired(reason))
            return
        }

        if (meta.hostId != currentRoom.hostId) {
            val newHostUser = currentRoom.users.firstOrNull { it.userId == meta.hostId }
            val newHostName = newHostUser?.username ?: ""
            val updatedUsers = currentRoom.users.map { it.copy(isHost = it.userId == meta.hostId) }
            _roomState.value = currentRoom.copy(hostId = meta.hostId, users = updatedUsers)

            val nowHost = meta.hostId == uid
            val previousRole = _role.value
            _role.value = if (nowHost) RoomRole.HOST else RoomRole.GUEST
            wasHost = nowHost
            savePersistedSession()

            if (nowHost && previousRole != RoomRole.HOST) {
                attachRoomObserver(dbUrl, roomCode, uid, isHost = true)
            } else if (!nowHost && previousRole == RoomRole.HOST) {
                _pendingJoinRequests.value = emptyList()
                _pendingSuggestions.value = emptyList()
                attachRoomObserver(dbUrl, roomCode, uid, isHost = false)
            }

            log(LogLevel.INFO, "Host role transferred")
            emitEvent(ListenTogetherEvent.HostChanged(meta.hostId, newHostName))
        }
    }

    private fun handleUsersChanged(
        currentUid: String,
        rtdbUsers: List<RtdbRoomUser>,
    ) {
        val currentRoom = _roomState.value ?: return
        val newUsers =
            rtdbUsers.map {
                UserInfo(
                    userId = it.userId,
                    username = it.username,
                    isHost = it.isHost,
                    isConnected = it.isConnected,
                )
            }

        val oldById = currentRoom.users.associateBy { it.userId }
        val newById = newUsers.associateBy { it.userId }

        _roomState.value = currentRoom.copy(users = newUsers)

        // Emit diffs for joined / left / disconnected / reconnected
        newUsers.forEach { user ->
            val prev = oldById[user.userId]
            if (prev == null) {
                _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.userId != user.userId }
                platformBridge.cancelJoinRequestNotification(user.userId)
                log(LogLevel.INFO, "Participant joined room")
                emitEvent(ListenTogetherEvent.UserJoined(user.userId, user.username))
            } else if (prev.isConnected && !user.isConnected) {
                log(LogLevel.INFO, "Participant temporarily disconnected")
                emitEvent(ListenTogetherEvent.UserDisconnected(user.userId, user.username))
            } else if (!prev.isConnected && user.isConnected) {
                log(LogLevel.INFO, "Participant reconnected")
                emitEvent(ListenTogetherEvent.UserReconnected(user.userId, user.username))
            }
        }

        currentRoom.users.forEach { prev ->
            if (prev.userId !in newById) {
                _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.userId != prev.userId }
                if (prev.userId != currentUid) {
                    log(LogLevel.INFO, "Participant left room")
                    emitEvent(ListenTogetherEvent.UserLeft(prev.userId, prev.username))
                } else {
                    userRemovedDuringSession = true
                }
            }
        }

        // Re-check buffering readiness if a waiting guest disconnected/left
        val pendingTrack = pendingBufferTrackId
        val dbUrl = activeDatabaseUrl
        val roomCode = storedRoomCode
        if (_role.value == RoomRole.HOST && pendingTrack != null && dbUrl != null && roomCode != null) {
            val remainingGuests = newUsers.filter { it.isConnected && it.userId != currentUid }
            if (remainingGuests.isEmpty()) {
                completeBufferingAsHost(dbUrl, roomCode, pendingTrack)
            }
        }
    }

    private fun handlePlaybackSnapshot(
        currentUid: String,
        playback: RtdbPlaybackState?,
    ) {
        if (playback == null) return
        val currentRoom = _roomState.value ?: return
        latestPlaybackSnapshot = playback

        if (_role.value == RoomRole.HOST && playback.updatedBy == currentUid) {
            // Host authored this snapshot; do not echo back into ListenTogetherManager.
            _roomState.value = playback.applyToRoomState(currentRoom)
            return
        }

        if (playback.revision <= lastPlaybackRevision.get()) {
            return
        }
        lastPlaybackRevision.set(playback.revision)
        outgoingRevision.updateAndGet { maxOf(it, playback.revision) }

        _roomState.value = playback.applyToRoomState(currentRoom)
        emitEvent(
            ListenTogetherEvent.PlaybackSync(
                PlaybackActionPayload(
                    action = playback.action,
                    trackId = playback.trackId,
                    position = playback.position,
                    trackInfo = playback.trackInfo,
                    queue = playback.queue,
                    queueTitle = playback.queueTitle,
                    volume = playback.volume,
                    serverTime = playback.serverTime.takeIf { it > 0L },
                    revision = playback.revision,
                ),
            ),
        )
    }

    private fun handleJoinRequestsChanged(requests: List<RtdbJoinRequest>) {
        if (_role.value != RoomRole.HOST) return
        val pending = requests.filter { it.status == "pending" }
        val filtered = mutableListOf<JoinRequestPayload>()

        for (req in pending) {
            if (isUserBlocked(req.username)) {
                log(LogLevel.INFO, "Join request from blocked user rejected")
                rejectJoin(req.userId, "You are blocked")
                continue
            }
            val payload = JoinRequestPayload(req.userId, req.username)
            filtered += payload

            if (seenJoinRequestIds.add(req.userId)) {
                log(LogLevel.INFO, "Join request received")
                scope.launch {
                    val autoApprove = sessionStore.isAutoApproveJoins()
                    if (_role.value != RoomRole.HOST) return@launch
                    if (autoApprove) {
                        log(LogLevel.INFO, "Auto-approving join request")
                        approveJoin(req.userId)
                    } else {
                        platformBridge.showJoinRequestNotification(payload)
                    }
                }
                emitEvent(ListenTogetherEvent.JoinRequestReceived(req.userId, req.username))
            }
        }

        val currentIds = filtered.map { it.userId }.toSet()
        seenJoinRequestIds.retainAll(currentIds)
        _pendingJoinRequests.value = filtered
    }

    private fun handleBufferingChanged(
        dbUrl: String,
        roomCode: String,
        currentUid: String,
        entries: List<RtdbBufferingEntry>,
    ) {
        if (_role.value != RoomRole.HOST) return
        val trackId = pendingBufferTrackId ?: return
        val connectedGuests =
            _roomState.value
                ?.users
                ?.filter { it.isConnected && it.userId != currentUid }
                .orEmpty()
        if (connectedGuests.isEmpty()) {
            completeBufferingAsHost(dbUrl, roomCode, trackId)
            return
        }

        val readyUserIds = entries.filter { it.trackId == trackId }.map { it.userId }.toSet()
        val waitingFor = connectedGuests.filter { it.userId !in readyUserIds }.map { it.userId }
        _bufferingUsers.value = waitingFor

        if (waitingFor.isEmpty()) {
            completeBufferingAsHost(dbUrl, roomCode, trackId)
        }
    }

    private fun completeBufferingAsHost(
        dbUrl: String,
        roomCode: String,
        trackId: String,
    ) {
        if (pendingBufferTrackId != trackId) return
        pendingBufferTrackId = null
        bufferWaitTimeoutJob?.cancel()
        bufferWaitTimeoutJob = null
        _bufferingUsers.value = emptyList()
        scope.launch {
            backend.writeBufferComplete(dbUrl, roomCode, trackId)
        }
    }

    private fun handleBufferSignalChanged(signal: RtdbBufferSignal?) {
        if (signal == null || signal.completedAt <= lastHandledBufferCompletedAt) return
        lastHandledBufferCompletedAt = signal.completedAt
        _bufferingUsers.value = emptyList()
        log(LogLevel.INFO, "All users buffered")
        emitEvent(ListenTogetherEvent.BufferComplete(signal.trackId))
    }

    private fun handleSuggestionsChanged(
        currentUid: String,
        suggestions: List<RtdbSuggestion>,
    ) {
        if (_role.value == RoomRole.HOST) {
            val pending = suggestions.filter { it.status == "pending" }
            val payloads = mutableListOf<SuggestionReceivedPayload>()
            for (item in pending) {
                if (isUserBlocked(item.fromUsername)) {
                    log(LogLevel.INFO, "Suggestion from blocked user ignored")
                    continue
                }
                val payload =
                    SuggestionReceivedPayload(
                        suggestionId = item.suggestionId,
                        fromUserId = item.fromUserId,
                        fromUsername = item.fromUsername,
                        trackInfo = item.trackInfo,
                    )
                if (seenSuggestionIds.add(item.suggestionId)) {
                    log(LogLevel.INFO, "Suggestion received", "Track: ${item.trackInfo.title}")
                    scope.launch {
                        val autoApprove = sessionStore.isAutoApproveSuggestions()
                        if (_role.value != RoomRole.HOST) return@launch
                        if (autoApprove) {
                            log(LogLevel.INFO, "Auto-approving suggestion")
                            approveSuggestion(item.suggestionId)
                        } else {
                            _pendingSuggestions.value = (_pendingSuggestions.value + payload).distinctBy { it.suggestionId }
                            platformBridge.showSuggestionNotification(payload)
                        }
                    }
                } else {
                    payloads += payload
                }
            }
            if (payloads.isNotEmpty() || pending.isEmpty()) {
                val pendingIds = pending.map { it.suggestionId }.toSet()
                _pendingSuggestions.value = _pendingSuggestions.value.filter { it.suggestionId in pendingIds }
            }
        } else {
            suggestions
                .filter { it.fromUserId == currentUid && it.status != "pending" }
                .forEach { item ->
                    val prevStatus = seenGuestSuggestionResolution[item.suggestionId]
                    if (prevStatus != item.status) {
                        seenGuestSuggestionResolution[item.suggestionId] = item.status
                        if (item.status == "approved") {
                            log(LogLevel.INFO, "Suggestion approved", item.trackInfo.title)
                            platformBridge.cancelSuggestionNotification(item.suggestionId)
                        } else if (item.status == "rejected") {
                            log(LogLevel.WARNING, "Suggestion rejected", item.reason ?: "")
                            platformBridge.cancelSuggestionNotification(item.suggestionId)
                        }
                    }
                }
        }
    }

    private fun handleKickedInternal(
        dbUrl: String,
        roomCode: String,
        uid: String,
        entry: RtdbKickedEntry,
    ) {
        cancelPendingActionTimeout()
        synchronized(connectionLock) { pendingAction = null }
        log(LogLevel.WARNING, "Removed from room", entry.reason)
        clearRoomSessionState()
        _statusNotice.value = ListenTogetherNotice.Kicked(entry.reason)
        emitEvent(ListenTogetherEvent.Kicked(entry.reason))
        scope.launch {
            backend.clearKickedMarker(dbUrl, roomCode, uid)
        }
    }

    private fun startExpiryWatchdog() {
        expiryWatchdogJob?.cancel()
        expiryWatchdogJob =
            scope.launch {
                while (isInRoom) {
                    delay(EXPIRY_CHECK_INTERVAL_MS)
                    val expiresAt = roomExpiresAtMs
                    val nowMs = serverClock.now() ?: wallClockMs()
                    if (expiresAt in 1..nowMs && isInRoom) {
                        val dbUrl = activeDatabaseUrl
                        val code = storedRoomCode
                        val uid = _userId.value
                        if (_role.value == RoomRole.HOST && dbUrl != null && code != null && uid != null) {
                            backend.cleanupExpiredRoom(dbUrl, code, uid)
                        }
                        clearRoomSessionState()
                        val reason = "Room expired"
                        _statusNotice.value = ListenTogetherNotice.SessionExpired(reason)
                        emitEvent(ListenTogetherEvent.SessionExpired(reason))
                        break
                    }
                }
            }
    }

    /**
     * Disconnect from Firebase Realtime Database and clear active session state.
     */
    fun disconnect() {
        log(LogLevel.INFO, "Disconnecting from Realtime Database")
        teardownConnectionAndSession()
        emitEvent(ListenTogetherEvent.Disconnected)
    }

    /**
     * Immediately clean up when user authentication expires or user signs out.
     */
    fun onAuthenticationExpired(reason: String = "Authentication expired") {
        log(LogLevel.WARNING, "Listen Together authentication invalidated", reason)
        val wasActive =
            isInRoom ||
                sessionToken != null ||
                pendingAction != null ||
                _connectionState.value == ConnectionState.CONNECTED ||
                _connectionState.value == ConnectionState.CONNECTING ||
                _connectionState.value == ConnectionState.RECONNECTING
        teardownConnectionAndSession()
        if (wasActive) {
            _statusNotice.value = ListenTogetherNotice.SessionExpired(reason)
            emitEvent(ListenTogetherEvent.SessionExpired(reason))
        }
    }

    private fun teardownConnectionAndSession() {
        val prevRoomCode = storedRoomCode
        val prevDbUrl = activeDatabaseUrl
        val prevUid = _userId.value
        val prevIsHost = _role.value == RoomRole.HOST

        val handlesToClose = mutableListOf<BackendHandle>()
        synchronized(connectionLock) {
            cancelTimersLocked()
            activeConnectionToken = null
            connectionHandle?.let(handlesToClose::add)
            connectionHandle = null
            roomHandle?.let(handlesToClose::add)
            roomHandle = null
            pendingJoinHandle?.let(handlesToClose::add)
            pendingJoinHandle = null
            pendingAction = null
            reconnectAttempts = 0
        }

        handlesToClose.forEach { runCatching { it.close() } }

        if (prevRoomCode != null && prevDbUrl != null && prevUid != null) {
            scope.launch {
                runCatching { backend.cancelJoinRequest(prevDbUrl, prevRoomCode, prevUid) }
                if (prevIsHost || _roomState.value != null) {
                    runCatching { backend.leaveRoom(prevDbUrl, prevRoomCode, prevUid, prevIsHost) }
                }
            }
        }

        platformBridge.releaseWakeLock()
        serverClock.reset()
        lastPlaybackRevision.set(0L)
        outgoingRevision.set(0L)

        sessionToken = null
        storedRoomCode = null
        storedUsername = null
        wasHost = false
        sessionStartTime = 0L
        roomExpiresAtMs = 0L
        activeDatabaseUrl = null
        latestPlaybackSnapshot = null
        pendingBufferTrackId = null
        lastHandledBufferCompletedAt = 0L
        seenJoinRequestIds.clear()
        seenSuggestionIds.clear()
        seenGuestSuggestionResolution.clear()

        _roomState.value = null
        _role.value = RoomRole.NONE
        _userId.value = null
        _pendingJoinRequests.value = emptyList()
        _bufferingUsers.value = emptyList()
        _pendingSuggestions.value = emptyList()
        _reconnectProgress.value = null
        _connectionError.value = null

        _connectionState.value =
            if (resolveEndpoint() is EndpointValidation.NotConfigured) {
                ConnectionState.NOT_CONFIGURED
            } else {
                ConnectionState.DISCONNECTED
            }

        clearPersistedSession()
    }

    internal fun serverTimeNow(): Long? = serverClock.now()

    internal fun positionAtServerTime(
        position: Long,
        effectiveAtServerTime: Long?,
        isPlaying: Boolean,
    ): Long = serverClock.positionAt(position, effectiveAtServerTime, isPlaying)

    private fun handleDisconnect(reason: String) {
        serverClock.reset()
        _pendingJoinRequests.value = emptyList()
        _bufferingUsers.value = emptyList()

        val hasRecoverableWork = sessionToken != null || _roomState.value != null
        if (hasRecoverableWork) {
            log(LogLevel.INFO, "Connection lost, will attempt to reconnect")
            handleConnectionFailure(BackendFailure.NetworkError(reason))
        } else {
            cancelPendingActionTimeout()
            val hadPendingAction =
                synchronized(connectionLock) {
                    val had = pendingAction != null
                    pendingAction = null
                    had
                }
            _reconnectProgress.value = null
            if (hadPendingAction) {
                val msg = reason.ifBlank { "Connection closed" }
                _connectionState.value = ConnectionState.ERROR
                _connectionError.value = msg
                _statusNotice.value = ListenTogetherNotice.ConnectionFailed(msg)
                emitEvent(ListenTogetherEvent.ConnectionError(msg))
            } else {
                _connectionState.value = ConnectionState.DISCONNECTED
                emitEvent(ListenTogetherEvent.Disconnected)
            }
        }
        evaluateBackgroundDisconnectPolicy("rtdb_disconnected")
    }

    private fun handleConnectionFailure(t: Throwable) {
        synchronized(connectionLock) {
            connectTimeoutJob?.cancel()
            connectTimeoutJob = null
        }

        val errorMsg = t.message?.takeIf { it.isNotBlank() } ?: "Connection failed"
        val shouldReconnect = sessionToken != null || _roomState.value != null

        if (!isNetworkAvailable) {
            log(LogLevel.WARNING, "Connection failure, waiting for network", errorMsg)
            if (shouldReconnect) {
                _connectionState.value = ConnectionState.DISCONNECTED
                _connectionError.value = "No internet connection"
                if (pendingAction != null) {
                    cancelPendingActionTimeout()
                    pendingAction = null
                    _statusNotice.value = ListenTogetherNotice.ConnectionFailed("No internet connection")
                    emitEvent(ListenTogetherEvent.ConnectionError("No internet connection"))
                }
            } else {
                _connectionState.value = ConnectionState.ERROR
                _connectionError.value = "No internet connection"
                _statusNotice.value = ListenTogetherNotice.ConnectionFailed("No internet connection")
                emitEvent(ListenTogetherEvent.ConnectionError("No internet connection"))
            }
            evaluateBackgroundDisconnectPolicy("connection_failure_no_network")
            return
        }

        if (reconnectAttempts < maxReconnectAttempts && shouldReconnect && authProvider.isSignedIn()) {
            val attempt = ++reconnectAttempts
            _connectionState.value = ConnectionState.RECONNECTING
            _connectionError.value = errorMsg
            _reconnectProgress.value = attempt to maxReconnectAttempts

            val delayMs = calculateBackoffDelay(attempt)
            log(
                LogLevel.INFO,
                "Attempting reconnect",
                "Attempt $attempt/$maxReconnectAttempts, waiting ${delayMs}ms",
            )

            emitEvent(ListenTogetherEvent.Reconnecting(attempt, maxReconnectAttempts))
            synchronized(connectionLock) {
                reconnectJob?.cancel()
                reconnectJob =
                    scope.launch {
                        delay(delayMs)
                        val canRetry =
                            synchronized(connectionLock) {
                                _connectionState.value == ConnectionState.RECONNECTING ||
                                    _connectionState.value == ConnectionState.DISCONNECTED
                            }
                        if (canRetry) {
                            log(LogLevel.INFO, "Reconnecting after backoff")
                            connectInternal(fromReconnect = true)
                        }
                    }
            }
            evaluateBackgroundDisconnectPolicy("connection_failure_retrying")
        } else {
            cancelPendingActionTimeout()
            val exhaustedMessage =
                if (shouldReconnect && reconnectAttempts >= maxReconnectAttempts) {
                    "Connection failed after $maxReconnectAttempts attempts: $errorMsg"
                } else {
                    errorMsg
                }

            synchronized(connectionLock) {
                reconnectJob?.cancel()
                reconnectJob = null
                pendingAction = null
            }

            _connectionState.value = ConnectionState.ERROR
            _connectionError.value = exhaustedMessage
            _reconnectProgress.value = null
            _statusNotice.value = ListenTogetherNotice.ConnectionFailed(exhaustedMessage)

            if (sessionToken != null) {
                log(LogLevel.ERROR, "Reconnection failed", "Session preserved for manual retry")
            } else {
                sessionToken = null
                storedRoomCode = null
                storedUsername = null
                _roomState.value = null
                _role.value = RoomRole.NONE
                clearPersistedSession()
            }

            emitEvent(ListenTogetherEvent.ConnectionError(exhaustedMessage))
            evaluateBackgroundDisconnectPolicy("connection_failure_exhausted")
        }
    }

    private fun clearRoomSessionState() {
        roomHandle?.close()
        roomHandle = null
        pendingJoinHandle?.close()
        pendingJoinHandle = null
        expiryWatchdogJob?.cancel()
        expiryWatchdogJob = null
        bufferWaitTimeoutJob?.cancel()
        bufferWaitTimeoutJob = null
        platformBridge.releaseWakeLock()

        sessionToken = null
        storedRoomCode = null
        wasHost = false
        sessionStartTime = 0L
        roomExpiresAtMs = 0L
        latestPlaybackSnapshot = null
        pendingBufferTrackId = null
        lastHandledBufferCompletedAt = 0L
        seenJoinRequestIds.clear()
        seenSuggestionIds.clear()
        seenGuestSuggestionResolution.clear()

        _roomState.value = null
        _role.value = RoomRole.NONE
        _pendingJoinRequests.value = emptyList()
        _bufferingUsers.value = emptyList()
        _pendingSuggestions.value = emptyList()
        lastPlaybackRevision.set(0L)
        outgoingRevision.set(0L)
        clearPersistedSession()
        evaluateBackgroundDisconnectPolicy("room_cleared")
    }

    // Public API methods

    fun createRoom(username: String) {
        val cleanUsername = username.trim()
        if (cleanUsername.isEmpty()) {
            emitEvent(ListenTogetherEvent.ServerError("missing_username", "Username cannot be empty"))
            return
        }

        if (!ensureEndpointConfiguredForAction()) return
        val uid = requireSignedInUid() ?: return

        sessionApplyGeneration.incrementAndGet()
        lastPlaybackRevision.set(0L)
        outgoingRevision.set(0L)
        clearPersistedSession()
        sessionToken = null
        storedRoomCode = null
        wasHost = false
        storedUsername = cleanUsername
        _statusNotice.value = null
        _connectionError.value = null

        val dbUrl = activeDatabaseUrl ?: (resolveEndpoint() as? EndpointValidation.Valid)?.normalizedUrl
        if (_connectionState.value == ConnectionState.CONNECTED && dbUrl != null) {
            startPendingActionTimeout(actionTimeoutMs, "Creating room timed out")
            performCreateRoom(dbUrl, uid, cleanUsername)
        } else {
            log(LogLevel.INFO, "Not connected, queueing create room action")
            synchronized(connectionLock) {
                pendingAction = PendingAction.CreateRoom(cleanUsername)
            }
            evaluateBackgroundDisconnectPolicy("create_room_queued")
            startPendingActionTimeout(connectTimeoutMs + actionTimeoutMs, "Creating room timed out")
            val state = _connectionState.value
            if (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR) {
                connect()
            }
        }
    }

    fun joinRoom(
        roomCode: String,
        username: String,
    ) {
        val cleanUsername = username.trim()
        val cleanRoomCode = roomCode.trim().uppercase()
        if (cleanUsername.isEmpty()) {
            emitEvent(ListenTogetherEvent.ServerError("missing_username", "Username cannot be empty"))
            return
        }
        if (cleanRoomCode.length !in 4..10 || !cleanRoomCode.all { it.isLetterOrDigit() }) {
            emitEvent(ListenTogetherEvent.JoinRejected("Invalid room code"))
            return
        }

        if (!ensureEndpointConfiguredForAction()) return
        val uid = requireSignedInUid() ?: return

        sessionApplyGeneration.incrementAndGet()
        lastPlaybackRevision.set(0L)
        outgoingRevision.set(0L)
        clearPersistedSession()
        sessionToken = null
        storedRoomCode = null
        wasHost = false
        storedUsername = cleanUsername
        _statusNotice.value = null
        _connectionError.value = null

        val dbUrl = activeDatabaseUrl ?: (resolveEndpoint() as? EndpointValidation.Valid)?.normalizedUrl
        if (_connectionState.value == ConnectionState.CONNECTED && dbUrl != null) {
            startPendingActionTimeout(joinApprovalTimeoutMs, "Join request timed out waiting for approval")
            performJoinRoom(dbUrl, uid, cleanRoomCode, cleanUsername)
        } else {
            log(LogLevel.INFO, "Not connected, queueing join room action")
            synchronized(connectionLock) {
                pendingAction = PendingAction.JoinRoom(cleanRoomCode, cleanUsername)
            }
            evaluateBackgroundDisconnectPolicy("join_room_queued")
            startPendingActionTimeout(connectTimeoutMs + joinApprovalTimeoutMs, "Join request timed out")
            val state = _connectionState.value
            if (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR) {
                connect()
            }
        }
    }

    private fun ensureEndpointConfiguredForAction(): Boolean {
        if (cachedServerUrl == null) {
            return true
        }
        return when (val validation = resolveEndpoint()) {
            is EndpointValidation.Valid -> true
            is EndpointValidation.NotConfigured -> {
                _connectionState.value = ConnectionState.NOT_CONFIGURED
                _connectionError.value = RTDB_NOT_CONFIGURED_ERROR
                log(LogLevel.WARNING, "Listen Together is not configured", RTDB_NOT_CONFIGURED_ERROR)
                emitEvent(ListenTogetherEvent.NotConfigured)
                emitEvent(ListenTogetherEvent.ConnectionError(RTDB_NOT_CONFIGURED_ERROR))
                false
            }

            is EndpointValidation.Invalid -> {
                _connectionState.value = ConnectionState.ERROR
                _connectionError.value = validation.reason
                emitEvent(ListenTogetherEvent.ConnectionError(validation.reason))
                false
            }
        }
    }

    fun cancelPendingRoomAction() {
        cancelPendingActionTimeout()
        val code = storedRoomCode
        val dbUrl = activeDatabaseUrl
        val uid = authProvider.currentUserId.value
        pendingJoinHandle?.close()
        pendingJoinHandle = null
        synchronized(connectionLock) {
            pendingAction = null
        }
        if (code != null && dbUrl != null && uid != null && _roomState.value == null) {
            storedRoomCode = null
            scope.launch { backend.cancelJoinRequest(dbUrl, code, uid) }
        }
        if (_connectionState.value == ConnectionState.CONNECTING && _roomState.value == null) {
            disconnect()
        }
    }

    fun leaveRoom() {
        cancelPendingActionTimeout()
        val dbUrl = activeDatabaseUrl
        val code = storedRoomCode
        val uid = _userId.value
        val wasHostRole = _role.value == RoomRole.HOST

        synchronized(connectionLock) {
            pendingAction = null
        }

        clearRoomSessionState()

        if (dbUrl != null && code != null && uid != null) {
            scope.launch {
                backend.leaveRoom(dbUrl, code, uid, wasHostRole)
            }
        }
    }

    fun approveJoin(userId: String) {
        if (_role.value != RoomRole.HOST || !isInRoom) {
            log(LogLevel.ERROR, "Cannot approve join", "Not host")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val username = _pendingJoinRequests.value.firstOrNull { it.userId == userId }?.username ?: "Guest"
        platformBridge.cancelJoinRequestNotification(userId)
        _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.userId != userId }

        scope.launch {
            backend.approveJoin(dbUrl, code, userId, username)
                .onFailure { log(LogLevel.ERROR, "Failed to approve join", it.message) }
        }
    }

    fun rejectJoin(
        userId: String,
        reason: String? = null,
    ) {
        if (_role.value != RoomRole.HOST || !isInRoom) {
            log(LogLevel.ERROR, "Cannot reject join", "Not host")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.userId != userId }
        platformBridge.cancelJoinRequestNotification(userId)

        scope.launch {
            backend.rejectJoin(dbUrl, code, userId, reason ?: "Rejected by host")
                .onFailure { log(LogLevel.ERROR, "Failed to reject join", it.message) }
        }
    }

    fun kickUser(
        userId: String,
        reason: String? = null,
    ) {
        if (_role.value != RoomRole.HOST || !isInRoom) {
            log(LogLevel.ERROR, "Cannot kick user", "Not host")
            return
        }
        if (userId == _userId.value) {
            log(LogLevel.WARNING, "Cannot kick self")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val targetUsername = _roomState.value?.users?.firstOrNull { it.userId == userId }?.username
        val shouldBlock = targetUsername != null && isUserBlocked(targetUsername)

        scope.launch {
            backend.kickUser(dbUrl, code, userId, reason ?: "Removed by host", shouldBlock)
                .onFailure { log(LogLevel.ERROR, "Failed to kick user", it.message) }
        }
    }

    fun transferHost(newHostId: String) {
        if (_role.value != RoomRole.HOST || !isInRoom) {
            log(LogLevel.ERROR, "Cannot transfer host", "Not host")
            return
        }
        val room = _roomState.value ?: return
        if (room.users.none { it.userId == newHostId }) {
            log(LogLevel.ERROR, "Cannot transfer host", "Target user is not in room")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val currentHostId = _userId.value ?: return

        scope.launch {
            backend.transferHost(dbUrl, code, currentHostId, newHostId)
                .onFailure { log(LogLevel.ERROR, "Failed to transfer host", it.message) }
        }
    }

    fun sendPlaybackAction(
        action: String,
        trackId: String? = null,
        position: Long? = null,
        trackInfo: TrackInfo? = null,
        insertNext: Boolean? = null,
        queue: List<TrackInfo>? = null,
        queueTitle: String? = null,
        volume: Float? = null,
    ) {
        if (_role.value != RoomRole.HOST || !isInRoom || _connectionState.value != ConnectionState.CONNECTED) {
            log(LogLevel.ERROR, "Cannot control playback", "Not active host")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val uid = _userId.value ?: return
        val currentRoom = _roomState.value ?: return

        val nextRevision = outgoingRevision.incrementAndGet()
        lastPlaybackRevision.set(nextRevision)

        val previous = latestPlaybackSnapshot
        val updatedState =
            when (action) {
                PlaybackActions.PLAY ->
                    RtdbPlaybackState(
                        action = action,
                        trackId = trackId ?: previous?.trackId ?: currentRoom.currentTrack?.id,
                        trackInfo = currentRoom.currentTrack ?: previous?.trackInfo,
                        position = (position ?: currentRoom.position).coerceAtLeast(0L),
                        isPlaying = true,
                        queue = currentRoom.queue,
                        queueTitle = previous?.queueTitle,
                        volume = currentRoom.volume,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )

                PlaybackActions.PAUSE ->
                    RtdbPlaybackState(
                        action = action,
                        trackId = trackId ?: previous?.trackId ?: currentRoom.currentTrack?.id,
                        trackInfo = currentRoom.currentTrack ?: previous?.trackInfo,
                        position = (position ?: currentRoom.position).coerceAtLeast(0L),
                        isPlaying = false,
                        queue = currentRoom.queue,
                        queueTitle = previous?.queueTitle,
                        volume = currentRoom.volume,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )

                PlaybackActions.SEEK ->
                    RtdbPlaybackState(
                        action = action,
                        trackId = trackId ?: previous?.trackId ?: currentRoom.currentTrack?.id,
                        trackInfo = currentRoom.currentTrack ?: previous?.trackInfo,
                        position = (position ?: currentRoom.position).coerceAtLeast(0L),
                        isPlaying = currentRoom.isPlaying,
                        queue = currentRoom.queue,
                        queueTitle = previous?.queueTitle,
                        volume = currentRoom.volume,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )

                PlaybackActions.CHANGE_TRACK -> {
                    val newTrack = trackInfo ?: currentRoom.currentTrack
                    val newQueue = queue ?: currentRoom.queue
                    startHostBufferCoordination(dbUrl, code, uid, newTrack?.id)
                    RtdbPlaybackState(
                        action = action,
                        trackId = newTrack?.id,
                        trackInfo = newTrack,
                        position = 0L,
                        isPlaying = false,
                        queue = newQueue,
                        queueTitle = queueTitle ?: previous?.queueTitle,
                        volume = currentRoom.volume,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )
                }

                PlaybackActions.SYNC_QUEUE,
                PlaybackActions.QUEUE_ADD,
                PlaybackActions.QUEUE_REMOVE,
                PlaybackActions.QUEUE_CLEAR,
                -> {
                    val resolvedQueue =
                        when (action) {
                            PlaybackActions.QUEUE_CLEAR -> emptyList()
                            PlaybackActions.QUEUE_ADD -> {
                                if (queue != null) {
                                    queue
                                } else if (trackInfo != null) {
                                    if (insertNext == true) listOf(trackInfo) + currentRoom.queue else currentRoom.queue + trackInfo
                                } else {
                                    currentRoom.queue
                                }
                            }

                            PlaybackActions.QUEUE_REMOVE -> {
                                if (queue != null) {
                                    queue
                                } else if (!trackId.isNullOrBlank()) {
                                    currentRoom.queue.filter { it.id != trackId }
                                } else {
                                    currentRoom.queue
                                }
                            }

                            else -> queue ?: currentRoom.queue
                        }
                    RtdbPlaybackState(
                        action = action,
                        trackId = currentRoom.currentTrack?.id ?: previous?.trackId,
                        trackInfo = currentRoom.currentTrack ?: previous?.trackInfo,
                        position = currentRoom.position.coerceAtLeast(0L),
                        isPlaying = currentRoom.isPlaying,
                        queue = resolvedQueue,
                        queueTitle = queueTitle ?: previous?.queueTitle,
                        volume = currentRoom.volume,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )
                }

                PlaybackActions.SET_VOLUME -> {
                    val resolvedVol = volume?.takeIf { !it.isNaN() && !it.isInfinite() }?.coerceIn(0f, 1f) ?: currentRoom.volume
                    RtdbPlaybackState(
                        action = action,
                        trackId = currentRoom.currentTrack?.id ?: previous?.trackId,
                        trackInfo = currentRoom.currentTrack ?: previous?.trackInfo,
                        position = currentRoom.position.coerceAtLeast(0L),
                        isPlaying = currentRoom.isPlaying,
                        queue = currentRoom.queue,
                        queueTitle = previous?.queueTitle,
                        volume = resolvedVol,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )
                }

                else ->
                    RtdbPlaybackState(
                        action = action,
                        trackId = trackId ?: previous?.trackId,
                        trackInfo = trackInfo ?: currentRoom.currentTrack,
                        position = (position ?: currentRoom.position).coerceAtLeast(0L),
                        isPlaying = currentRoom.isPlaying,
                        queue = queue ?: currentRoom.queue,
                        queueTitle = queueTitle ?: previous?.queueTitle,
                        volume = volume ?: currentRoom.volume,
                        serverTime = serverTimeNow() ?: wallClockMs(),
                        revision = nextRevision,
                        updatedBy = uid,
                    )
            }

        latestPlaybackSnapshot = updatedState
        _roomState.value = updatedState.applyToRoomState(currentRoom)

        scope.launch {
            backend.writePlaybackState(dbUrl, code, updatedState)
                .onFailure { log(LogLevel.ERROR, "Failed to sync playback state", it.message) }
        }
    }

    private fun startHostBufferCoordination(
        dbUrl: String,
        roomCode: String,
        hostUid: String,
        trackId: String?,
    ) {
        bufferWaitTimeoutJob?.cancel()
        pendingBufferTrackId = trackId
        if (trackId.isNullOrBlank()) return

        val connectedGuests =
            _roomState.value
                ?.users
                ?.filter { it.isConnected && it.userId != hostUid }
                ?.map { it.userId }
                .orEmpty()

        scope.launch {
            backend.clearBuffering(dbUrl, roomCode)
            if (connectedGuests.isEmpty()) {
                completeBufferingAsHost(dbUrl, roomCode, trackId)
            } else {
                _bufferingUsers.value = connectedGuests
                emitEvent(ListenTogetherEvent.BufferWait(trackId, connectedGuests))
                bufferWaitTimeoutJob =
                    scope.launch {
                        delay(bufferWaitTimeoutMs)
                        completeBufferingAsHost(dbUrl, roomCode, trackId)
                    }
            }
        }
    }

    fun sendBufferReady(trackId: String) {
        if (!isInRoom || _connectionState.value != ConnectionState.CONNECTED) return
        val sanitizedTrackId = trackId.trim()
        if (sanitizedTrackId.isEmpty()) {
            log(LogLevel.WARNING, "Skipping buffer ready", "Track ID is blank")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val uid = _userId.value ?: return

        scope.launch {
            backend.writeBufferReady(dbUrl, code, uid, sanitizedTrackId)
                .onFailure { log(LogLevel.ERROR, "Failed to report buffer ready", it.message) }
        }
    }

    fun suggestTrack(trackInfo: TrackInfo) {
        if (!isInRoom) {
            log(LogLevel.ERROR, "Cannot suggest track", "Not in room")
            return
        }
        if (_role.value == RoomRole.HOST) {
            log(LogLevel.WARNING, "Host should not suggest tracks")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val uid = _userId.value ?: return
        val username = _roomState.value?.users?.firstOrNull { it.userId == uid }?.username ?: storedUsername ?: "Guest"

        val suggestion =
            RtdbSuggestion(
                suggestionId = UUID.randomUUID().toString(),
                fromUserId = uid,
                fromUsername = username,
                trackInfo = trackInfo,
                status = "pending",
                createdAt = serverTimeNow() ?: wallClockMs(),
            )
        scope.launch {
            backend.submitSuggestion(dbUrl, code, suggestion)
                .onSuccess { platformBridge.showSuggestionSentMessage() }
                .onFailure { log(LogLevel.ERROR, "Failed to suggest track", it.message) }
        }
    }

    fun approveSuggestion(suggestionId: String) {
        if (_role.value != RoomRole.HOST || !isInRoom) {
            log(LogLevel.ERROR, "Cannot approve suggestion", "Not host")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        val suggestion = _pendingSuggestions.value.firstOrNull { it.suggestionId == suggestionId }
        _pendingSuggestions.value = _pendingSuggestions.value.filter { it.suggestionId != suggestionId }
        platformBridge.cancelSuggestionNotification(suggestionId)

        scope.launch {
            backend.updateSuggestionStatus(dbUrl, code, suggestionId, "approved", null)
                .onSuccess {
                    if (suggestion != null) {
                        val enrichedTrack = suggestion.trackInfo.copy(suggestedBy = suggestion.fromUsername)
                        val updatedQueue = listOf(enrichedTrack) + (_roomState.value?.queue.orEmpty())
                        sendPlaybackAction(
                            action = PlaybackActions.QUEUE_ADD,
                            trackInfo = enrichedTrack,
                            insertNext = true,
                            queue = updatedQueue,
                        )
                        val latestRev = outgoingRevision.get()
                        emitEvent(
                            ListenTogetherEvent.PlaybackSync(
                                PlaybackActionPayload(
                                    action = PlaybackActions.QUEUE_ADD,
                                    trackInfo = enrichedTrack,
                                    insertNext = true,
                                    queue = updatedQueue,
                                    revision = latestRev,
                                ),
                            ),
                        )
                    }
                }.onFailure { log(LogLevel.ERROR, "Failed to approve suggestion", it.message) }
        }
    }

    fun rejectSuggestion(
        suggestionId: String,
        reason: String? = null,
    ) {
        if (_role.value != RoomRole.HOST || !isInRoom) {
            log(LogLevel.ERROR, "Cannot reject suggestion", "Not host")
            return
        }
        val dbUrl = activeDatabaseUrl ?: return
        val code = storedRoomCode ?: return
        _pendingSuggestions.value = _pendingSuggestions.value.filter { it.suggestionId != suggestionId }
        platformBridge.cancelSuggestionNotification(suggestionId)

        scope.launch {
            backend.updateSuggestionStatus(dbUrl, code, suggestionId, "rejected", reason ?: "Rejected by host")
                .onFailure { log(LogLevel.ERROR, "Failed to reject suggestion", it.message) }
        }
    }

    fun requestSync() {
        val currentRoom = _roomState.value
        if (currentRoom == null) {
            log(LogLevel.ERROR, "Cannot request sync", "Not in room")
            return
        }
        val dbUrl = activeDatabaseUrl
        val code = storedRoomCode
        if (dbUrl == null || code == null) return

        log(LogLevel.INFO, "Requesting sync state from Realtime Database")
        scope.launch {
            backend.fetchRoomSnapshot(dbUrl, code)
                .onSuccess { snapshot ->
                    val pb = snapshot.playback
                    val state = snapshot.toProtocolRoomState()
                    if (pb != null && pb.revision >= lastPlaybackRevision.get()) {
                        lastPlaybackRevision.set(pb.revision)
                        outgoingRevision.updateAndGet { maxOf(it, pb.revision) }
                        latestPlaybackSnapshot = pb
                    }
                    _roomState.value = state
                    emitEvent(
                        ListenTogetherEvent.SyncStateReceived(
                            SyncStatePayload(
                                currentTrack = state.currentTrack,
                                isPlaying = state.isPlaying,
                                position = state.position,
                                lastUpdate = state.lastUpdate,
                                queue = state.queue,
                                volume = state.volume,
                                revision = state.revision,
                            ),
                        ),
                    )
                }.onFailure { e ->
                    log(LogLevel.WARNING, "Failed to fetch sync state", e.message)
                }
        }
    }

    fun blockUser(username: String) {
        val updated = _blockedUsernames.value.toMutableSet()
        updated.add(username)
        _blockedUsernames.value = updated

        _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.username !in _blockedUsernames.value }
        _pendingSuggestions.value = _pendingSuggestions.value.filter { it.fromUsername !in _blockedUsernames.value }

        scope.launch {
            runCatching { sessionStore.saveBlockedUsernames(_blockedUsernames.value) }
                .onFailure { log(LogLevel.ERROR, "Failed to save blocked usernames", it.message) }
        }
        log(LogLevel.INFO, "Blocked user updated")
    }

    fun unblockUser(username: String) {
        val updated = _blockedUsernames.value.toMutableSet()
        updated.remove(username)
        _blockedUsernames.value = updated

        scope.launch {
            runCatching { sessionStore.saveBlockedUsernames(_blockedUsernames.value) }
                .onFailure { log(LogLevel.ERROR, "Failed to save blocked usernames", it.message) }
        }
        log(LogLevel.INFO, "Unblocked user updated")
    }

    fun isUserBlocked(username: String): Boolean = username in _blockedUsernames.value

    val isInRoom: Boolean
        get() = _roomState.value != null

    val isHost: Boolean
        get() = _role.value == RoomRole.HOST

    fun forceReconnect() {
        log(LogLevel.INFO, "Forcing reconnection to Firebase Realtime Database")
        val handlesToClose = mutableListOf<BackendHandle>()
        synchronized(connectionLock) {
            reconnectJob?.cancel()
            reconnectJob = null
            connectTimeoutJob?.cancel()
            connectTimeoutJob = null
            reconnectAttempts = 0
            activeConnectionToken = null
            connectionHandle?.let(handlesToClose::add)
            connectionHandle = null
        }
        handlesToClose.forEach { runCatching { it.close() } }

        _reconnectProgress.value = null
        _connectionError.value = null
        _statusNotice.value = null

        if (resolveEndpoint() is EndpointValidation.NotConfigured) {
            _connectionError.value = RTDB_NOT_CONFIGURED_ERROR
            _connectionState.value = ConnectionState.NOT_CONFIGURED
            log(LogLevel.WARNING, "Listen Together is not configured", RTDB_NOT_CONFIGURED_ERROR)
            emitEvent(ListenTogetherEvent.NotConfigured)
            emitEvent(ListenTogetherEvent.ConnectionError(RTDB_NOT_CONFIGURED_ERROR))
            return
        }

        _connectionState.value = ConnectionState.DISCONNECTED
        evaluateBackgroundDisconnectPolicy("force_reconnect")

        scope.launch {
            delay(200)
            connect()
        }
    }

    val hasPersistedSession: Boolean
        get() = sessionToken != null && storedRoomCode != null

    fun getPersistedRoomCode(): String? = storedRoomCode

    fun getSessionAge(): Long =
        if (sessionStartTime > 0) {
            wallClockMs() - sessionStartTime
        } else {
            0L
        }

    private fun RtdbRoomSnapshot.toProtocolRoomState(): RoomState =
        RoomState(
            roomCode = roomCode,
            hostId = meta.hostId,
            users =
                users.map {
                    UserInfo(
                        userId = it.userId,
                        username = it.username,
                        isHost = it.isHost,
                        isConnected = it.isConnected,
                    )
                },
            currentTrack = playback?.trackInfo,
            isPlaying = playback?.isPlaying ?: false,
            position = playback?.position ?: 0L,
            lastUpdate = playback?.serverTime ?: meta.lastActiveAt,
            volume = playback?.volume ?: 1f,
            queue = playback?.queue.orEmpty(),
            revision = playback?.revision ?: 0L,
        )

    private fun RtdbPlaybackState.applyToRoomState(current: RoomState): RoomState =
        current.copy(
            currentTrack = trackInfo ?: current.currentTrack,
            isPlaying = isPlaying,
            position = position,
            lastUpdate = if (serverTime > 0L) serverTime else current.lastUpdate,
            volume = volume,
            queue = queue,
            revision = maxOf(current.revision, revision),
        )
}
