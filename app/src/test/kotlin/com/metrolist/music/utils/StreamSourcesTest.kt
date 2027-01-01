package com.metrolist.music.utils

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.metrolist.innertube.strategy.ContentAwareFallbackStrategy
import com.metrolist.innertube.strategy.ContentHints
import com.metrolist.music.constants.StreamSourceAndroidVRKey
import com.metrolist.music.constants.StreamSourceTVHTML5Key
import com.metrolist.music.constants.StreamSourceVisionOSKey
import com.metrolist.music.constants.StreamSourceWebCreatorKey
import com.metrolist.music.constants.StreamSourceWebRemixKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StreamSourcesTest {

    @After
    fun tearDown() {
        YTPlayerUtils.disabledStreamClients = emptySet()
    }

    @Test
    fun preferencesPersistence_mapsDisabledStreamClientsCorrectly() = runBlocking {
        val tempDir = kotlin.io.path.createTempDirectory("stream_sources_test").toFile()
        val tempFile = File(tempDir, "settings.preferences_pb")
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = this) { tempFile }

            // Default: nothing disabled
            val initialDisabled = YTPlayerUtils.disabledClientsFromPreferences(dataStore.data.first())
            assertTrue(initialDisabled.isEmpty())

            // Persist disabling WEB_REMIX and TVHTML5
            dataStore.edit { prefs ->
                prefs[StreamSourceWebRemixKey] = false
                prefs[StreamSourceTVHTML5Key] = false
                prefs[StreamSourceAndroidVRKey] = true
                prefs[StreamSourceVisionOSKey] = true
                prefs[StreamSourceWebCreatorKey] = false
            }

            val updatedDisabled = YTPlayerUtils.disabledClientsFromPreferences(dataStore.data.first())
            assertEquals(setOf("WEB_REMIX", "TVHTML5", "WEB_CREATOR"), updatedDisabled)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun filterEnabledClients_preservesPriorityAndMapsTvhtml5Simply() {
        val strategy = ContentAwareFallbackStrategy()
        val defaultClients = strategy.resolveClients(ContentHints())

        // Disabling TVHTML5 must exclude both TVHTML5 and TVHTML5_SIMPLY while keeping priority order
        val disabledTvAndWebRemix = YTPlayerUtils.disabledClientsFromFlags(
            webRemixEnabled = false,
            tvhtml5Enabled = false,
            androidVREnabled = true,
            visionOSEnabled = true,
            webCreatorEnabled = true,
        )
        val filteredDefault = YTPlayerUtils.filterEnabledClients(defaultClients, disabledTvAndWebRemix)
        assertEquals(
            listOf("VISIONOS", "ANDROID_VR", "ANDROID_VR"),
            filteredDefault.map { it.clientName },
        )

        // Uploaded track priority respects disabled TVHTML5 & WEB_REMIX and falls back to WEB_CREATOR
        val uploadedClients = strategy.resolveClients(ContentHints(isUploaded = true))
        val filteredUploaded = YTPlayerUtils.filterEnabledClients(uploadedClients, disabledTvAndWebRemix)
        assertEquals(listOf("WEB_CREATOR"), filteredUploaded.map { it.clientName })
    }

    @Test
    fun filterEnabledClients_whenAllDisabled_returnsEmptyListForClearError() {
        val strategy = ContentAwareFallbackStrategy()
        val allDisabled = YTPlayerUtils.disabledClientsFromFlags(
            webRemixEnabled = false,
            tvhtml5Enabled = false,
            androidVREnabled = false,
            visionOSEnabled = false,
            webCreatorEnabled = false,
        )

        for (hints in listOf(
            ContentHints(),
            ContentHints(isUploaded = true),
            ContentHints(isLive = true),
            ContentHints(isKidsContent = true),
            ContentHints(isExplicit = true),
        )) {
            val candidates = strategy.resolveClients(hints)
            val remaining = YTPlayerUtils.filterEnabledClients(candidates, allDisabled)
            assertTrue("Expected no enabled candidates when all sources are disabled", remaining.isEmpty())
        }
        assertTrue(YTPlayerUtils.ALL_STREAM_SOURCES_DISABLED_MESSAGE.contains("Stream sources"))
    }
}
