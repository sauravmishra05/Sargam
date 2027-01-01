/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherAutoApprovalKey
import com.metrolist.music.constants.ListenTogetherAutoApproveSuggestionsKey
import com.metrolist.music.constants.ListenTogetherBlockedUsersKey
import com.metrolist.music.constants.ListenTogetherIsHostKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.constants.ListenTogetherSessionTimestampKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSuspend
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.utils.setSensitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import timber.log.Timber
import java.util.concurrent.TimeUnit

internal interface WebSocketConnection {
    fun send(bytes: ByteArray): Boolean

    fun close(
        code: Int,
        reason: String?,
    ): Boolean
}

internal interface WebSocketTransportListener {
    fun onOpen(connection: WebSocketConnection)

    fun onMessage(
        connection: WebSocketConnection,
        bytes: ByteArray,
    )

    fun onClosing(
        connection: WebSocketConnection,
        code: Int,
        reason: String,
    )

    fun onClosed(
        connection: WebSocketConnection,
        code: Int,
        reason: String,
    )

    fun onFailure(
        connection: WebSocketConnection,
        error: Throwable,
    )
}

internal fun interface WebSocketFactory {
    fun connect(
        url: String,
        userAgent: String,
        listener: WebSocketTransportListener,
    ): WebSocketConnection
}

internal class OkHttpWebSocketFactory(
    connectTimeoutMs: Long = 15_000L,
) : WebSocketFactory {
    private val client =
        OkHttpClient
            .Builder()
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(60, TimeUnit.SECONDS)
            .build()

    override fun connect(
        url: String,
        userAgent: String,
        listener: WebSocketTransportListener,
    ): WebSocketConnection {
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .build()

        lateinit var wrapper: OkHttpConnectionWrapper
        val ws =
            client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        listener.onOpen(wrapper)
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        bytes: ByteString,
                    ) {
                        listener.onMessage(wrapper, bytes.toByteArray())
                    }

                    override fun onClosing(
                        webSocket: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        listener.onClosing(wrapper, code, reason)
                    }

                    override fun onClosed(
                        webSocket: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        listener.onClosed(wrapper, code, reason)
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        listener.onFailure(wrapper, t)
                    }
                },
            )
        wrapper = OkHttpConnectionWrapper(ws)
        return wrapper
    }

    private class OkHttpConnectionWrapper(
        private val delegate: WebSocket,
    ) : WebSocketConnection {
        override fun send(bytes: ByteArray): Boolean = delegate.send(ByteString.of(*bytes))

        override fun close(
            code: Int,
            reason: String?,
        ): Boolean = delegate.close(code, reason)
    }
}

internal data class PersistedListenTogetherSession(
    val token: String,
    val roomCode: String,
    val userId: String,
    val isHost: Boolean,
    val timestampMs: Long,
)

internal interface ListenTogetherSessionStore {
    suspend fun getServerUrl(): String

    suspend fun setServerUrl(url: String)

    fun observeServerUrl(): Flow<String>

    suspend fun loadSession(): PersistedListenTogetherSession?

    suspend fun saveSession(session: PersistedListenTogetherSession)

    suspend fun clearSession()

    suspend fun getBlockedUsernames(): Set<String>

    suspend fun saveBlockedUsernames(usernames: Set<String>)

    suspend fun isAutoApproveJoins(): Boolean

    suspend fun isAutoApproveSuggestions(): Boolean
}

internal class DataStoreListenTogetherSessionStore(
    private val context: Context,
) : ListenTogetherSessionStore {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun getServerUrl(): String =
        runCatching {
            context.dataStore.data.first()[ListenTogetherServerUrlKey] ?: ListenTogetherServers.defaultServerUrl
        }.getOrDefault(ListenTogetherServers.defaultServerUrl)

    override suspend fun setServerUrl(url: String) {
        context.safeDataStoreEdit { prefs ->
            prefs[ListenTogetherServerUrlKey] = url
        }
    }

    override fun observeServerUrl(): Flow<String> =
        context.dataStore.data
            .map { it[ListenTogetherServerUrlKey] ?: ListenTogetherServers.defaultServerUrl }
            .distinctUntilChanged()

    override suspend fun loadSession(): PersistedListenTogetherSession? =
        runCatching {
            val prefs = context.dataStore.data.first()
            val token = prefs.getSensitive(ListenTogetherSessionTokenKey).orEmpty()
            val roomCode = prefs.getSensitive(ListenTogetherRoomCodeKey).orEmpty()
            if (token.isEmpty()) return@runCatching null
            PersistedListenTogetherSession(
                token = token,
                roomCode = roomCode,
                userId = prefs.getSensitive(ListenTogetherUserIdKey).orEmpty(),
                isHost = prefs[ListenTogetherIsHostKey] ?: false,
                timestampMs = prefs[ListenTogetherSessionTimestampKey] ?: 0L,
            )
        }.getOrNull()

    override suspend fun saveSession(session: PersistedListenTogetherSession) {
        context.safeDataStoreEdit { preferences ->
            preferences.setSensitive(ListenTogetherSessionTokenKey, session.token)
            preferences.setSensitive(ListenTogetherRoomCodeKey, session.roomCode)
            preferences.setSensitive(ListenTogetherUserIdKey, session.userId)
            preferences[ListenTogetherIsHostKey] = session.isHost
            preferences[ListenTogetherSessionTimestampKey] = session.timestampMs
        }
    }

    override suspend fun clearSession() {
        context.safeDataStoreEdit { preferences ->
            preferences.remove(ListenTogetherSessionTokenKey)
            preferences.remove(ListenTogetherRoomCodeKey)
            preferences.remove(ListenTogetherUserIdKey)
            preferences.remove(ListenTogetherIsHostKey)
            preferences.remove(ListenTogetherSessionTimestampKey)
        }
    }

    override suspend fun getBlockedUsernames(): Set<String> =
        runCatching {
            val blockedJson = context.dataStore.getSuspend(ListenTogetherBlockedUsersKey, "")
            if (blockedJson.isNotEmpty()) {
                json.decodeFromString<List<String>>(blockedJson).toSet()
            } else {
                emptySet()
            }
        }.getOrDefault(emptySet())

    override suspend fun saveBlockedUsernames(usernames: Set<String>) {
        context.safeDataStoreEdit { preferences ->
            preferences[ListenTogetherBlockedUsersKey] = json.encodeToString(usernames.toList())
        }
    }

    override suspend fun isAutoApproveJoins(): Boolean =
        runCatching {
            context.dataStore.data.first()[ListenTogetherAutoApprovalKey] ?: false
        }.getOrDefault(false)

    override suspend fun isAutoApproveSuggestions(): Boolean =
        runCatching {
            context.dataStore.data.first()[ListenTogetherAutoApproveSuggestionsKey] ?: false
        }.getOrDefault(false)
}

internal interface ListenTogetherPlatformBridge {
    val userAgent: String
    val networkStatus: Flow<Boolean>

    fun isNetworkCurrentlyConnected(): Boolean

    fun isAppInForeground(): Boolean

    fun registerLifecycleObserver(onForegroundChanged: (Boolean) -> Unit)

    fun ensureNotificationChannel()

    fun acquireWakeLock()

    fun releaseWakeLock()

    fun showJoinRequestNotification(payload: JoinRequestPayload)

    fun cancelJoinRequestNotification(userId: String)

    fun showSuggestionNotification(payload: SuggestionReceivedPayload)

    fun cancelSuggestionNotification(suggestionId: String)

    fun showRoomCreatedMessage(roomCode: String)

    fun showSuggestionSentMessage()
}

internal class AndroidListenTogetherPlatformBridge(
    private val context: Context,
    private val uiScope: CoroutineScope,
) : ListenTogetherPlatformBridge {
    companion object {
        private const val TAG = "ListenTogether"
        private const val NOTIFICATION_CHANNEL_ID = "listen_together_channel"
    }

    override val userAgent: String = context.packageName

    private val connectivityObserver: NetworkConnectivityObserver? by lazy {
        try {
            NetworkConnectivityObserver(context)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to create NetworkConnectivityObserver")
            null
        }
    }

    override val networkStatus: Flow<Boolean>
        get() = connectivityObserver?.networkStatus ?: flowOf(true)

    private var wakeLock: PowerManager.WakeLock? = null
    private val joinRequestNotifications = mutableMapOf<String, Int>()
    private val suggestionNotifications = mutableMapOf<String, Int>()

    override fun isNetworkCurrentlyConnected(): Boolean =
        try {
            connectivityObserver?.isCurrentlyConnected() ?: true
        } catch (_: Exception) {
            true
        }

    override fun isAppInForeground(): Boolean =
        try {
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        } catch (_: Exception) {
            true
        }

    override fun registerLifecycleObserver(onForegroundChanged: (Boolean) -> Unit) {
        uiScope.launch(Dispatchers.Main.immediate) {
            runCatching {
                ProcessLifecycleOwner.get().lifecycle.addObserver(
                    object : DefaultLifecycleObserver {
                        override fun onStart(owner: LifecycleOwner) {
                            onForegroundChanged(true)
                        }

                        override fun onStop(owner: LifecycleOwner) {
                            onForegroundChanged(false)
                        }
                    },
                )
            }
        }
    }

    override fun ensureNotificationChannel() {
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            val existing = nm?.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
            if (existing == null) {
                val channel =
                    NotificationChannel(
                        NOTIFICATION_CHANNEL_ID,
                        context.getString(R.string.listen_together_notification_channel_name),
                        NotificationManager.IMPORTANCE_HIGH,
                    )
                channel.description = context.getString(R.string.listen_together_notification_channel_desc)
                nm?.createNotificationChannel(channel)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to create notification channel")
        }
    }

    @Suppress("DEPRECATION")
    override fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val powerManager = context.getSystemService<PowerManager>()
                wakeLock =
                    powerManager?.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "Sargam:ListenTogether",
                    )
            }
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            wakeLock?.acquire(10 * 60 * 1000L)
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to acquire wake lock")
        }
    }

    override fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to release wake lock")
        }
    }

    override fun showJoinRequestNotification(payload: JoinRequestPayload) {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        joinRequestNotifications[payload.userId] = notifId

        val approveIntent =
            Intent(context, ListenTogetherActionReceiver::class.java).apply {
                action = ListenTogetherClient.ACTION_APPROVE_JOIN
                putExtra(ListenTogetherClient.EXTRA_USER_ID, payload.userId)
                putExtra(ListenTogetherClient.EXTRA_NOTIFICATION_ID, notifId)
            }
        val rejectIntent =
            Intent(context, ListenTogetherActionReceiver::class.java).apply {
                action = ListenTogetherClient.ACTION_REJECT_JOIN
                putExtra(ListenTogetherClient.EXTRA_USER_ID, payload.userId)
                putExtra(ListenTogetherClient.EXTRA_NOTIFICATION_ID, notifId)
            }

        val approvePI =
            PendingIntent.getBroadcast(
                context,
                payload.userId.hashCode(),
                approveIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val rejectPI =
            PendingIntent.getBroadcast(
                context,
                payload.userId.hashCode().inv(),
                rejectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val content = context.getString(R.string.listen_together_join_request_notification, payload.username)
        val builder =
            NotificationCompat
                .Builder(context, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.share)
                .setContentTitle(context.getString(R.string.listen_together))
                .setContentText(content)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .addAction(0, context.getString(R.string.approve), approvePI)
                .addAction(0, context.getString(R.string.reject), rejectPI)

        NotificationManagerCompat.from(context).notify(notifId, builder.build())
    }

    override fun cancelJoinRequestNotification(userId: String) {
        joinRequestNotifications.remove(userId)?.let { notifId ->
            NotificationManagerCompat.from(context).cancel(notifId)
        }
    }

    override fun showSuggestionNotification(payload: SuggestionReceivedPayload) {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        suggestionNotifications[payload.suggestionId] = notifId

        val approveIntent =
            Intent(context, ListenTogetherActionReceiver::class.java).apply {
                action = ListenTogetherClient.ACTION_APPROVE_SUGGESTION
                putExtra(ListenTogetherClient.EXTRA_SUGGESTION_ID, payload.suggestionId)
                putExtra(ListenTogetherClient.EXTRA_NOTIFICATION_ID, notifId)
            }
        val rejectIntent =
            Intent(context, ListenTogetherActionReceiver::class.java).apply {
                action = ListenTogetherClient.ACTION_REJECT_SUGGESTION
                putExtra(ListenTogetherClient.EXTRA_SUGGESTION_ID, payload.suggestionId)
                putExtra(ListenTogetherClient.EXTRA_NOTIFICATION_ID, notifId)
            }

        val approvePI =
            PendingIntent.getBroadcast(
                context,
                payload.suggestionId.hashCode(),
                approveIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val rejectPI =
            PendingIntent.getBroadcast(
                context,
                payload.suggestionId.hashCode().inv(),
                rejectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val content = context.getString(R.string.listen_together_suggestion_received, payload.fromUsername, payload.trackInfo.title)
        val builder =
            NotificationCompat
                .Builder(context, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.share)
                .setContentTitle(context.getString(R.string.listen_together))
                .setContentText(content)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .addAction(0, context.getString(R.string.approve), approvePI)
                .addAction(0, context.getString(R.string.reject), rejectPI)

        NotificationManagerCompat.from(context).notify(notifId, builder.build())
    }

    override fun cancelSuggestionNotification(suggestionId: String) {
        suggestionNotifications.remove(suggestionId)?.let { notifId ->
            NotificationManagerCompat.from(context).cancel(notifId)
        }
    }

    override fun showRoomCreatedMessage(roomCode: String) {
        uiScope.launch(Dispatchers.Main) {
            Toast
                .makeText(
                    context,
                    context.getString(R.string.listen_together_room_created, roomCode),
                    Toast.LENGTH_LONG,
                ).show()
        }
    }

    override fun showSuggestionSentMessage() {
        uiScope.launch(Dispatchers.Main) {
            Toast
                .makeText(
                    context,
                    context.getString(R.string.listen_together_suggestion_sent),
                    Toast.LENGTH_SHORT,
                ).show()
        }
    }
}
