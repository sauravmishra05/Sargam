/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import com.metrolist.music.auth.UserSessionDataManager
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

interface CloudSyncAuthProvider {
    val currentUid: Flow<String?>
    val currentUidValue: String?
}

@Singleton
class FirebaseCloudSyncAuthProvider @Inject constructor(
    private val userSessionDataManager: UserSessionDataManager,
) : CloudSyncAuthProvider {
    override val currentUid: Flow<String?> = userSessionDataManager.isolatedUid

    override val currentUidValue: String?
        get() = userSessionDataManager.isolatedUidValue
}
