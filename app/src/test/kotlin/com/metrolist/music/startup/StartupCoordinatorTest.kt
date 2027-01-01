/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.startup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class StartupCoordinatorTest {
    private fun newAppScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun `restore recovery completes strictly before session initialization`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val events = CopyOnWriteArrayList<String>()
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = {
                            events += "recover_start"
                            events += "recover_end"
                            StartupRecoveryOutcome.ROLLED_BACK
                        },
                        initializeSession = {
                            events += "session_init"
                        },
                    )

                coordinator.start().join()

                assertEquals(listOf("recover_start", "recover_end", "session_init"), events)
                assertEquals(
                    StartupState.Ready(StartupRecoveryOutcome.ROLLED_BACK),
                    coordinator.startupState.value,
                )
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `recovery outcome NONE permits session initialization and publishes Ready`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val sessionCalls = AtomicInteger(0)
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.NONE },
                        initializeSession = { sessionCalls.incrementAndGet() },
                    )

                coordinator.start().join()

                assertEquals(1, sessionCalls.get())
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), coordinator.startupState.value)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `COMPLETED_COMMIT recovery outcome permits session initialization and publishes Ready`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val sessionCalls = AtomicInteger(0)
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.COMPLETED_COMMIT },
                        initializeSession = { sessionCalls.incrementAndGet() },
                    )

                coordinator.start().join()

                assertEquals(1, sessionCalls.get())
                assertEquals(
                    StartupState.Ready(StartupRecoveryOutcome.COMPLETED_COMMIT),
                    coordinator.startupState.value,
                )
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `ROLLBACK_FAILED prevents session initialization and publishes RestoreRecoveryFailed`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val sessionCalls = AtomicInteger(0)
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.ROLLBACK_FAILED },
                        initializeSession = { sessionCalls.incrementAndGet() },
                    )

                val state = withTimeout(5_000L) {
                    coordinator.start()
                    coordinator.awaitReady()
                }

                assertEquals(0, sessionCalls.get())
                assertTrue(state is StartupState.RestoreRecoveryFailed)
                assertEquals(
                    StartupRecoveryOutcome.ROLLBACK_FAILED,
                    (state as StartupState.RestoreRecoveryFailed).outcome,
                )
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `restore recovery exception prevents session initialization and publishes RestoreRecoveryFailed`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val sessionCalls = AtomicInteger(0)
                val boom = IllegalStateException("corrupt restore journal")
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { throw boom },
                        initializeSession = { sessionCalls.incrementAndGet() },
                    )

                coordinator.start().join()

                assertEquals(0, sessionCalls.get())
                val state = coordinator.startupState.value as StartupState.RestoreRecoveryFailed
                assertEquals("corrupt restore journal", state.errorMessage)
                assertSame(boom, state.cause)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `session initialization exception publishes SessionInitializationFailed and never Ready`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val boom = RuntimeException("db reopen failed")
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.NONE },
                        initializeSession = { throw boom },
                    )

                coordinator.start().join()

                val state = coordinator.startupState.value as StartupState.SessionInitializationFailed
                assertEquals(StartupRecoveryOutcome.NONE, state.recoveryOutcome)
                assertEquals("db reopen failed", state.errorMessage)
                assertSame(boom, state.cause)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `multiple start calls share one job and never execute initialization twice`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val recoverCalls = AtomicInteger(0)
                val sessionCalls = AtomicInteger(0)
                val gate = CompletableDeferred<Unit>()
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = {
                            recoverCalls.incrementAndGet()
                            gate.await()
                            StartupRecoveryOutcome.NONE
                        },
                        initializeSession = {
                            sessionCalls.incrementAndGet()
                        },
                    )

                val job1 = coordinator.start()
                val job2 = coordinator.start()
                assertSame(job1, job2)

                gate.complete(Unit)
                job1.join()

                val job3 = coordinator.start()
                assertSame(job1, job3)

                assertEquals(1, recoverCalls.get())
                assertEquals(1, sessionCalls.get())
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), coordinator.startupState.value)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `awaitReady waits for terminal state and never returns Initializing`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val gate = CompletableDeferred<Unit>()
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = {
                            gate.await()
                            StartupRecoveryOutcome.NONE
                        },
                        initializeSession = {},
                    )

                assertEquals(StartupState.Initializing, coordinator.startupState.value)
                coordinator.start()

                val waiter = async { coordinator.awaitReady() }
                assertTrue(waiter.isActive)
                assertEquals(StartupState.Initializing, coordinator.startupState.value)

                gate.complete(Unit)
                val result = withTimeout(5_000L) { waiter.await() }
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), result)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `cancelling an awaiting caller does not cancel application startup`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val recoverStarted = CompletableDeferred<Unit>()
                val gate = CompletableDeferred<Unit>()
                val sessionCompleted = AtomicBoolean(false)
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = {
                            recoverStarted.complete(Unit)
                            gate.await()
                            StartupRecoveryOutcome.NONE
                        },
                        initializeSession = {
                            sessionCompleted.set(true)
                        },
                    )

                val startupJob = coordinator.start()
                val cancelledWaiter = launch { coordinator.awaitReady() }

                recoverStarted.await()
                cancelledWaiter.cancel()
                cancelledWaiter.join()

                assertTrue(startupJob.isActive)
                gate.complete(Unit)
                val finalState = withTimeout(5_000L) { coordinator.awaitReady() }

                assertTrue(sessionCompleted.get())
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), finalState)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `CancellationException from recoverRestore or initializeSession is propagated and not converted to failure`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val sessionCalled = AtomicBoolean(false)
                val recoverCancelCoordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { throw CancellationException("cancelled recovery") },
                        initializeSession = { sessionCalled.set(true) },
                    )

                var caughtFromRecover = false
                try {
                    recoverCancelCoordinator.runStartupSequence()
                } catch (_: CancellationException) {
                    caughtFromRecover = true
                }
                assertTrue(caughtFromRecover)
                assertTrue(!sessionCalled.get())
                assertEquals(StartupState.Initializing, recoverCancelCoordinator.startupState.value)

                val sessionCancelCoordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.NONE },
                        initializeSession = { throw CancellationException("cancelled session") },
                    )

                var caughtFromSession = false
                try {
                    sessionCancelCoordinator.runStartupSequence()
                } catch (_: CancellationException) {
                    caughtFromSession = true
                }
                assertTrue(caughtFromSession)
                assertEquals(StartupState.Initializing, sessionCancelCoordinator.startupState.value)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `StartupCoordinator Ready state never fabricates guest or authenticated identity`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.NONE },
                        initializeSession = {},
                    )

                val state = withTimeout(5_000L) {
                    coordinator.start()
                    coordinator.awaitReady()
                }

                // Ready carries only the recovery outcome; authentication state stays strictly separate.
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), state)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `restoreAuthSession runs after recovery and before workspace initialization`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val events = CopyOnWriteArrayList<String>()
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = {
                            events += "recover"
                            StartupRecoveryOutcome.NONE
                        },
                        restoreAuthSession = {
                            events += "restore_auth"
                        },
                        initializeSession = {
                            events += "init_workspace"
                        },
                    )

                coordinator.start().join()

                assertEquals(listOf("recover", "restore_auth", "init_workspace"), events)
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), coordinator.startupState.value)
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `retry recovers from SessionInitializationFailed cleanly`() =
        runBlocking {
            val appScope = newAppScope()
            try {
                val shouldFail = AtomicBoolean(true)
                val restoreCalls = AtomicInteger(0)
                val coordinator =
                    StartupCoordinator(
                        applicationScope = appScope,
                        ioDispatcher = Dispatchers.Default,
                        recoverRestore = { StartupRecoveryOutcome.NONE },
                        restoreAuthSession = { restoreCalls.incrementAndGet() },
                        initializeSession = {
                            if (shouldFail.get()) throw IllegalStateException("transient error")
                        },
                    )

                coordinator.start().join()
                assertTrue(coordinator.startupState.value is StartupState.SessionInitializationFailed)

                shouldFail.set(false)
                coordinator.retry().join()
                assertEquals(StartupState.Ready(StartupRecoveryOutcome.NONE), coordinator.startupState.value)
                assertEquals(2, restoreCalls.get())
            } finally {
                appScope.cancel()
            }
        }

    @Test
    fun `resolveStartupGateState enforces 5-state machine and rejects guest or blank UIDs`() {
        assertEquals(
            StartupGateState.Initializing,
            resolveStartupGateState(StartupState.Initializing, com.metrolist.music.auth.SessionIdentity.SignedOut),
        )
        assertEquals(
            StartupGateState.RestoringSession,
            resolveStartupGateState(StartupState.RestoringSession, com.metrolist.music.auth.SessionIdentity.SignedOut),
        )
        assertTrue(
            resolveStartupGateState(
                StartupState.RestoreRecoveryFailed(errorMessage = "boom"),
                com.metrolist.music.auth.SessionIdentity.SignedOut,
            ) is StartupGateState.RecoverableError,
        )
        assertEquals(
            StartupGateState.SignedOut,
            resolveStartupGateState(
                StartupState.Ready(StartupRecoveryOutcome.NONE),
                com.metrolist.music.auth.SessionIdentity.SignedOut,
            ),
        )
        assertEquals(
            StartupGateState.SignedOut,
            resolveStartupGateState(
                StartupState.Ready(StartupRecoveryOutcome.NONE),
                com.metrolist.music.auth.SessionIdentity.LocalGuest("guest-1"),
            ),
        )
        assertEquals(
            StartupGateState.SignedOut,
            resolveStartupGateState(
                StartupState.Ready(StartupRecoveryOutcome.NONE),
                com.metrolist.music.auth.SessionIdentity.GoogleAuthenticated("   "),
            ),
        )
        assertEquals(
            StartupGateState.SignedOut,
            resolveStartupGateState(
                StartupState.Ready(StartupRecoveryOutcome.NONE),
                com.metrolist.music.auth.SessionIdentity.GoogleAuthenticated("local_guest:spoof"),
            ),
        )
        assertEquals(
            StartupGateState.Authenticated("real-uid-123"),
            resolveStartupGateState(
                StartupState.Ready(StartupRecoveryOutcome.NONE),
                com.metrolist.music.auth.SessionIdentity.GoogleAuthenticated("real-uid-123"),
            ),
        )
    }
}
