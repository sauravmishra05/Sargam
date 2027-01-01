/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.startup

import android.content.Context
import com.metrolist.music.auth.SargamAuthRepository
import com.metrolist.music.auth.SessionIdentity
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.utils.RecoveryOutcome
import com.metrolist.music.utils.RestoreTransactionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

enum class StartupRecoveryOutcome {
    NONE,
    ROLLED_BACK,
    COMPLETED_COMMIT,
    ROLLBACK_FAILED,
}

internal fun RecoveryOutcome.toStartupOutcome(): StartupRecoveryOutcome =
    when (this) {
        RecoveryOutcome.NONE -> StartupRecoveryOutcome.NONE
        RecoveryOutcome.ROLLED_BACK -> StartupRecoveryOutcome.ROLLED_BACK
        RecoveryOutcome.COMPLETED_COMMIT -> StartupRecoveryOutcome.COMPLETED_COMMIT
        RecoveryOutcome.ROLLBACK_FAILED -> StartupRecoveryOutcome.ROLLBACK_FAILED
    }

/**
 * Explicit application startup state, kept strictly separate from authentication state.
 * Consumers must never treat [Initializing] as signed-out or authenticated.
 */
sealed interface StartupState {
    data object Initializing : StartupState

    data object RestoringSession : StartupState

    data class Ready(
        val recoveryOutcome: StartupRecoveryOutcome,
    ) : StartupState

    data class RestoreRecoveryFailed(
        val outcome: StartupRecoveryOutcome? = null,
        val errorMessage: String? = null,
        val cause: Throwable? = null,
    ) : StartupState

    data class SessionInitializationFailed(
        val recoveryOutcome: StartupRecoveryOutcome,
        val errorMessage: String? = null,
        val cause: Throwable? = null,
    ) : StartupState
}

/**
 * Unified 5-state startup authentication gate model derived from [StartupState]
 * and [SessionIdentity]. Never produces a guest or anonymous state.
 */
sealed interface StartupGateState {
    data object Initializing : StartupGateState

    data object RestoringSession : StartupGateState

    data object SignedOut : StartupGateState

    data class Authenticated(
        val uid: String,
    ) : StartupGateState

    data class RecoverableError(
        val message: String? = null,
    ) : StartupGateState
}

fun resolveStartupGateState(
    startupState: StartupState,
    sessionIdentity: SessionIdentity,
): StartupGateState =
    when (startupState) {
        StartupState.Initializing -> StartupGateState.Initializing
        StartupState.RestoringSession -> StartupGateState.RestoringSession
        is StartupState.RestoreRecoveryFailed ->
            StartupGateState.RecoverableError(startupState.errorMessage)
        is StartupState.SessionInitializationFailed ->
            StartupGateState.RecoverableError(startupState.errorMessage)
        is StartupState.Ready ->
            when (sessionIdentity) {
                is SessionIdentity.GoogleAuthenticated -> {
                    val uid = sessionIdentity.uid
                    if (uid.isNotBlank() &&
                        !uid.startsWith(UserSessionDataManager.LOCAL_GUEST_WORKSPACE_PREFIX) &&
                        uid != UserSessionDataManager.LOCAL_GUEST_DIR
                    ) {
                        StartupGateState.Authenticated(uid)
                    } else {
                        StartupGateState.SignedOut
                    }
                }
                SessionIdentity.SignedOut,
                is SessionIdentity.LocalGuest,
                -> StartupGateState.SignedOut
            }
    }

/**
 * Single-flight coordinator that enforces strict application startup ordering:
 * 1. Interrupted restore transaction recovery ([RestoreTransactionManager.recoverInterruptedRestoreIfNeeded]).
 * 2. Auth session restoration ([SargamAuthRepository.restoreSession]) — refreshes expired tokens
 *    and preserves valid offline sessions.
 * 3. Session workspace initialization ([UserSessionDataManager.initializeOnStartup]) only if recovery succeeded.
 * 4. Publish [StartupState.Ready].
 *
 * This coordinator never creates a guest or anonymous session and never swallows [CancellationException].
 * It does not auto-start in `init`; callers control when to invoke [start].
 */
@Singleton
class StartupCoordinator internal constructor(
    private val applicationScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val recoverRestore: suspend () -> StartupRecoveryOutcome,
    private val initializeSession: suspend () -> Unit,
    private val restoreAuthSession: suspend () -> Unit = {},
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope applicationScope: CoroutineScope,
        sargamAuthRepository: SargamAuthRepository,
        userSessionDataManager: UserSessionDataManager,
    ) : this(
        applicationScope = applicationScope,
        ioDispatcher = Dispatchers.IO,
        recoverRestore = {
            RestoreTransactionManager
                .recoverInterruptedRestoreIfNeeded(context)
                .toStartupOutcome()
        },
        initializeSession = {
            userSessionDataManager.initializeOnStartup()
        },
        restoreAuthSession = {
            sargamAuthRepository.restoreSession()
        },
    )

    private val _startupState = MutableStateFlow<StartupState>(StartupState.Initializing)
    val startupState: StateFlow<StartupState> = _startupState.asStateFlow()

    private val startLock = Any()
    private val executionMutex = Mutex()
    private var startupJob: Job? = null

    /**
     * Starts startup initialization once per process on [applicationScope].
     * Subsequent calls return the existing [Job] without re-running initialization.
     */
    fun start(): Job =
        synchronized(startLock) {
            startupJob?.let { return it }
            val job =
                applicationScope.launch(ioDispatcher) {
                    runStartupSequence()
                }
            startupJob = job
            job
        }

    /**
     * Retries startup initialization after a recoverable failure without clearing any stored session.
     * No-op if startup is already running or already [StartupState.Ready].
     */
    fun retry(): Job =
        synchronized(startLock) {
            val current = _startupState.value
            if (current is StartupState.Ready) {
                return startupJob ?: applicationScope.launch(ioDispatcher) {}
            }
            val existing = startupJob
            if (existing != null && existing.isActive) {
                return existing
            }
            _startupState.value = StartupState.Initializing
            val job =
                applicationScope.launch(ioDispatcher) {
                    runStartupSequence()
                }
            startupJob = job
            job
        }

    /**
     * Suspends until startup reaches a terminal state ([StartupState.Ready],
     * [StartupState.RestoreRecoveryFailed], or [StartupState.SessionInitializationFailed]).
     * Never returns [StartupState.Initializing] or [StartupState.RestoringSession].
     *
     * Cancelling the caller of [awaitReady] does not cancel application startup.
     */
    suspend fun awaitReady(): StartupState =
        startupState.first {
            it !is StartupState.Initializing && it !is StartupState.RestoringSession
        }

    internal suspend fun runStartupSequence() =
        executionMutex.withLock {
            if (_startupState.value !is StartupState.Initializing) {
                return@withLock
            }

            val recoveryOutcome =
                try {
                    recoverRestore()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Startup restore recovery threw an exception")
                    _startupState.value =
                        StartupState.RestoreRecoveryFailed(
                            outcome = null,
                            errorMessage = e.message ?: e::class.simpleName,
                            cause = e,
                        )
                    return@withLock
                }

            when (recoveryOutcome) {
                StartupRecoveryOutcome.NONE,
                StartupRecoveryOutcome.ROLLED_BACK,
                StartupRecoveryOutcome.COMPLETED_COMMIT,
                -> Unit

                StartupRecoveryOutcome.ROLLBACK_FAILED -> {
                    Timber.tag(TAG).e("Startup restore recovery returned ROLLBACK_FAILED; aborting session init")
                    _startupState.value =
                        StartupState.RestoreRecoveryFailed(
                            outcome = recoveryOutcome,
                            errorMessage = "Interrupted restore rollback failed",
                        )
                    return@withLock
                }
            }

            try {
                _startupState.value = StartupState.RestoringSession
                restoreAuthSession()
                initializeSession()
            } catch (e: CancellationException) {
                _startupState.value = StartupState.Initializing
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Startup session initialization failed")
                _startupState.value =
                    StartupState.SessionInitializationFailed(
                        recoveryOutcome = recoveryOutcome,
                        errorMessage = e.message ?: e::class.simpleName,
                        cause = e,
                    )
                return@withLock
            }

            _startupState.value = StartupState.Ready(recoveryOutcome = recoveryOutcome)
        }

    private companion object {
        const val TAG = "StartupCoordinator"
    }
}
