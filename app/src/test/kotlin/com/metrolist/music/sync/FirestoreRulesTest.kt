package com.metrolist.music.sync

import com.metrolist.music.utils.BackupPreferencesSanitizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FirestoreRulesTest {
    private fun resolveProjectFile(name: String): File {
        val candidates = listOf(
            File(name),
            File("../$name"),
            File("C:/Users/mishr/Downloads/Sargam/Sargam/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $name from working dir ${File(".").absolutePath}")
    }

    private fun loadFirestoreRules(): String = resolveProjectFile("firestore.rules").readText()

    @Test
    fun `firestore rules match CloudSyncManager paths, enforce owner auth, and deny everything else`() {
        val rules = loadFirestoreRules()

        assertTrue(rules.contains("rules_version = '2';"))
        assertTrue(rules.contains("service cloud.firestore"))
        assertTrue(rules.contains("request.auth != null"))
        assertTrue(rules.contains("request.auth.uid == uid"))
        assertTrue(rules.contains("uid.size() <= 128"))

        // Exact CloudSyncRemoteDataSource paths
        assertTrue(rules.contains("match /users/{uid}"))
        assertTrue(rules.contains("match /liked_songs/{songId}"))
        assertTrue(rules.contains("match /playlists/{playlistId}"))
        assertTrue(rules.contains("match /chunks/{chunkId}"))
        assertTrue(rules.contains("match /preferences/{docId}"))
        assertTrue(rules.contains("match /listen_history/{eventId}"))
        assertTrue(rules.contains("match /play_counts/{entryId}"))
        assertTrue(rules.contains("match /downloads_metadata/{songId}"))
        assertTrue(rules.contains("docId == 'app_settings'"))

        // Root user doc and fallback wildcard must be denied
        assertTrue(rules.contains("allow read, write: if false;"))
        assertTrue(rules.contains("match /{document=**}"))

        // Never permit unauthenticated or global wildcard access
        assertFalse(rules.contains("if true"))

        // Balanced braces and parens sanity check
        assertTrue(rules.count { it == '{' } == rules.count { it == '}' })
        assertTrue(rules.count { it == '(' } == rules.count { it == ')' })
    }

    @Test
    fun `firestore rules enforce schema bounds, duration -1 compatibility, and chunk parent checks`() {
        val rules = loadFirestoreRules()

        assertTrue(rules.contains("data.duration >= -1"))
        assertTrue(rules.contains("data.artists.size() <= 100"))
        assertTrue(rules.contains("data.songChunkCount <= 500"))
        assertTrue(rules.contains("data.songs.size() <= 1200"))
        assertTrue(rules.contains("data.chunkIndex < 500"))
        assertTrue(rules.contains("data.songs.size() <= 1000"))
        assertTrue(rules.contains("existsAfter(/databases/\$(database)/documents/users/\$(uid)/playlists/\$(playlistId))"))
        assertTrue(rules.contains("data.entries.size() <= 150"))
        assertTrue(rules.contains("(!data.deleted || (data.songs.size() == 0 && data.songChunkCount == 0))"))
        assertTrue(rules.contains("(data.songChunkCount == 0 || data.songs.size() == 0)"))
        assertTrue(rules.contains("isValidListenHistoryEvent(request.resource.data, eventId)"))
        assertTrue(rules.contains("isValidPlayCount(request.resource.data, entryId)"))
        assertTrue(rules.contains("isValidDownloadMetadata(request.resource.data, songId)"))
        assertTrue(rules.contains("data.year >= 1970 &&"))
        assertTrue(rules.contains("data.month >= 1 &&"))
    }

    @Test
    fun `firestore rules block all sensitive preference keys from CloudSyncPreferencesCodec`() {
        val rules = loadFirestoreRules()
        BackupPreferencesSanitizer.SENSITIVE_CREDENTIAL_KEY_NAMES.forEach { keyName ->
            assertTrue(
                "firestore.rules must explicitly reject sensitive key '$keyName' in preferences/app_settings",
                rules.contains("'$keyName'"),
            )
        }
    }

    @Test
    fun `firebase json configures firestore rules path`() {
        val firebaseJson = Json.parseToJsonElement(resolveProjectFile("firebase.json").readText()).jsonObject
        val firestoreConfig = firebaseJson["firestore"]?.jsonObject
        assertNotNull(firestoreConfig)
        assertEquals("firestore.rules", firestoreConfig!!["rules"]?.jsonPrimitive?.content)
    }
}
