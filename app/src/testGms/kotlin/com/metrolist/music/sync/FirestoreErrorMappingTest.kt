/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import android.app.Application
import com.google.firebase.firestore.FirebaseFirestoreException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FirestoreErrorMappingTest {
    private val dataSource = FirestoreCloudSyncRemoteDataSource()

    @Test
    fun `UNAVAILABLE maps to NETWORK_OFFLINE and preserves Firestore detail`() {
        val error = FirebaseFirestoreException(
            "Failed to get document because the client is offline.",
            FirebaseFirestoreException.Code.UNAVAILABLE,
        )

        val mapped = dataSource.mapException(error)
        assertEquals(CloudSyncFailureType.NETWORK_OFFLINE, mapped.failureType)
        assertTrue(mapped.message.contains("client is offline"))
        assertEquals(
            "Cloud server unreachable (Firestore offline). Will retry automatically.",
            formatCloudSyncFailureMessage(mapped.failureType, mapped.message),
        )
    }

    @Test
    fun `DEADLINE_EXCEEDED maps to retryable TRANSIENT_SERVER timeout message`() {
        val error = FirebaseFirestoreException(
            "Deadline exceeded",
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
        )

        val mapped = dataSource.mapException(error)
        assertEquals(CloudSyncFailureType.TRANSIENT_SERVER, mapped.failureType)
        assertTrue(mapped.failureType.isRetryable)
        assertEquals(
            "Cloud sync timed out. Will retry automatically.",
            formatCloudSyncFailureMessage(mapped.failureType, mapped.message),
        )
    }

    @Test
    fun `DNS UnknownHostException surfaces DNS failure instead of generic offline text`() {
        val mapped = dataSource.mapException(UnknownHostException("Unable to resolve host firestore.googleapis.com"))
        assertEquals(CloudSyncFailureType.NETWORK_OFFLINE, mapped.failureType)
        assertEquals(
            "Cannot reach cloud server (DNS failed). Will retry automatically.",
            formatCloudSyncFailureMessage(mapped.failureType, mapped.message),
        )
    }

    @Test
    fun `generic IOException keeps standard offline message`() {
        val mapped = dataSource.mapException(IOException("Network unavailable"))
        assertEquals(CloudSyncFailureType.NETWORK_OFFLINE, mapped.failureType)
        assertEquals(
            "No internet connection. Will retry automatically.",
            formatCloudSyncFailureMessage(mapped.failureType, mapped.message),
        )
    }

    @Test
    fun `PERMISSION_DENIED and UNAUTHENTICATED preserve non-retryable categories`() {
        val denied = dataSource.mapException(
            FirebaseFirestoreException("Missing permissions", FirebaseFirestoreException.Code.PERMISSION_DENIED),
        )
        assertEquals(CloudSyncFailureType.PERMISSION_DENIED, denied.failureType)
        assertEquals(false, denied.failureType.isRetryable)
        assertEquals(
            "Permission denied by server security rules.",
            formatCloudSyncFailureMessage(denied.failureType, denied.message),
        )

        val serviceDenied = dataSource.mapException(
            FirebaseFirestoreException(
                "Permission denied on the service.",
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
            ),
        )
        assertEquals(CloudSyncFailureType.PERMISSION_DENIED, serviceDenied.failureType)
        assertEquals(
            "Cloud Firestore API is disabled or restricted in Firebase/GCP console.",
            formatCloudSyncFailureMessage(serviceDenied.failureType, serviceDenied.message),
        )

        val unauth = dataSource.mapException(
            FirebaseFirestoreException("Invalid auth token", FirebaseFirestoreException.Code.UNAUTHENTICATED),
        )
        assertEquals(CloudSyncFailureType.AUTH_EXPIRED, unauth.failureType)
        assertEquals(false, unauth.failureType.isRetryable)
    }
}
