/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.metrolist.music.sync.CloudSyncAuthProvider
import com.metrolist.music.sync.CloudSyncScheduler
import com.metrolist.music.sync.FirebaseCloudSyncAuthProvider
import com.metrolist.music.sync.JobSchedulerCloudSyncScheduler
import com.metrolist.music.utils.dataStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class CloudSyncDataStore

@Module
@InstallIn(SingletonComponent::class)
abstract class CloudSyncBindingsModule {
    @Binds
    @Singleton
    abstract fun bindCloudSyncAuthProvider(
        impl: FirebaseCloudSyncAuthProvider,
    ): CloudSyncAuthProvider

    @Binds
    @Singleton
    abstract fun bindCloudSyncScheduler(
        impl: JobSchedulerCloudSyncScheduler,
    ): CloudSyncScheduler
}

@Module
@InstallIn(SingletonComponent::class)
object CloudSyncProvidesModule {
    @Provides
    @Singleton
    @CloudSyncDataStore
    fun provideCloudSyncDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = context.dataStore
}
