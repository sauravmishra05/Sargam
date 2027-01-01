/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.di

import android.content.Context
import com.metrolist.music.auth.FirebaseAuthTokenStore
import com.metrolist.music.auth.PlatformAuthGatewayFactory
import com.metrolist.music.auth.SargamAuthGateway
import com.metrolist.music.auth.SargamAuthRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AuthModule {
    @Provides
    @Singleton
    fun provideFirebaseAuthTokenStore(
        @ApplicationContext context: Context,
    ): FirebaseAuthTokenStore =
        FirebaseAuthTokenStore(
            dataStore = FirebaseAuthTokenStore.createDataStore(context),
        )

    @Provides
    @Singleton
    fun provideSargamAuthGateway(
        tokenStore: FirebaseAuthTokenStore,
    ): SargamAuthGateway = PlatformAuthGatewayFactory.createSargamGateway(tokenStore)

    @Provides
    @Singleton
    fun provideSargamAuthRepository(
        gateway: SargamAuthGateway,
    ): SargamAuthRepository = SargamAuthRepository(gateway)
}
