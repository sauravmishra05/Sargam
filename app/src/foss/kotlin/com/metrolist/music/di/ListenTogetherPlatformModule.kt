/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.di

import com.metrolist.music.listentogether.ListenTogetherDatabaseUrlProvider
import com.metrolist.music.listentogether.UnavailableListenTogetherDatabaseUrlProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ListenTogetherPlatformModule {
    @Binds
    @Singleton
    abstract fun bindListenTogetherDatabaseUrlProvider(
        impl: UnavailableListenTogetherDatabaseUrlProvider,
    ): ListenTogetherDatabaseUrlProvider
}
