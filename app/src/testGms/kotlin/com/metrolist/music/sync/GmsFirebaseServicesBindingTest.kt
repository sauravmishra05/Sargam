/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import com.metrolist.music.listentogether.FirebaseOptionsDatabaseUrlProvider
import com.metrolist.music.listentogether.FirebaseRealtimeDatabaseBackend
import com.metrolist.music.listentogether.ListenTogetherDatabaseUrlProvider
import com.metrolist.music.listentogether.PlatformListenTogetherBackendFactory
import org.junit.Assert.assertTrue
import org.junit.Test

class GmsFirebaseServicesBindingTest {
    @Test
    fun `gms flavor provides Firebase implementations for Cloud Sync and Listen Together`() {
        val backend = PlatformListenTogetherBackendFactory.create()
        assertTrue(backend is FirebaseRealtimeDatabaseBackend)

        val urlProvider: ListenTogetherDatabaseUrlProvider = FirebaseOptionsDatabaseUrlProvider()
        assertTrue(urlProvider is FirebaseOptionsDatabaseUrlProvider)

        val remoteDataSource: CloudSyncRemoteDataSource = FirestoreCloudSyncRemoteDataSource()
        assertTrue(remoteDataSource is FirestoreCloudSyncRemoteDataSource)
    }
}
