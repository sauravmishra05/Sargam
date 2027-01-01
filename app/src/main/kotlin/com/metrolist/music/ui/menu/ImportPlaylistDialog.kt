/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.menu

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.ui.component.TextFieldDialog
import com.metrolist.music.utils.reportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface ImportPlaylistResult {
    data class Success(val playlistId: String, val songCount: Int) : ImportPlaylistResult

    data object Empty : ImportPlaylistResult

    data class Failure(val throwable: Throwable) : ImportPlaylistResult
}

internal suspend fun importPlaylistSongs(
    database: MusicDatabase,
    playlistName: String,
    onGetSong: suspend () -> List<String>?,
    onInsertPlaylist: suspend (PlaylistEntity, List<String>) -> Int = { entity, songIds ->
        var insertedCount = 0
        database.withTransaction {
            val existingSongIds = songIds.filter { id -> getSongByIdBlocking(id) != null }
            if (existingSongIds.isEmpty()) return@withTransaction
            insert(entity)
            val playlist = Playlist(playlist = entity, songCount = 0, songThumbnails = emptyList())
            addSongsToPlaylist(playlist, existingSongIds.map { it to null })
            insertedCount = existingSongIds.size
        }
        insertedCount
    },
): ImportPlaylistResult {
    val normalizedName = playlistName.trim()
    if (normalizedName.isEmpty()) return ImportPlaylistResult.Empty

    return try {
        val fetchedIds =
            withContext(Dispatchers.IO) {
                onGetSong()
            }
        val validSongIds =
            fetchedIds
                ?.filter { it.isNotBlank() }
                .orEmpty()
        if (validSongIds.isEmpty()) {
            return ImportPlaylistResult.Empty
        }

        val newPlaylist = PlaylistEntity(name = normalizedName)
        val insertedCount =
            withContext(Dispatchers.IO) {
                onInsertPlaylist(newPlaylist, validSongIds)
            }
        if (insertedCount <= 0) {
            ImportPlaylistResult.Empty
        } else {
            ImportPlaylistResult.Success(playlistId = newPlaylist.id, songCount = insertedCount)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        reportException(e)
        ImportPlaylistResult.Failure(e)
    }
}

internal class PlaylistImportSubmissionController(
    private val onDismiss: () -> Unit,
) {
    var isImporting: Boolean = false
        private set
    private var hasDismissed: Boolean = false

    fun reset() {
        isImporting = false
        hasDismissed = false
    }

    fun tryBeginSubmission(): Boolean {
        if (isImporting) return false
        isImporting = true
        return true
    }

    fun finishSubmission() {
        isImporting = false
    }

    fun dismissOnce(): Boolean {
        if (hasDismissed) return false
        hasDismissed = true
        onDismiss()
        return true
    }
}

@Composable
fun ImportPlaylistDialog(
    isVisible: Boolean,
    onGetSong: suspend () -> List<String>, // list of song ids. Songs should be inserted to database in this function.
    playlistTitle: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val coroutineScope = rememberCoroutineScope()

    val textFieldValue by remember { mutableStateOf(TextFieldValue(text = playlistTitle)) }
    var isImporting by remember { mutableStateOf(false) }
    var importJob by remember { mutableStateOf<Job?>(null) }
    val controller = remember(onDismiss) { PlaylistImportSubmissionController(onDismiss) }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            importJob?.cancel()
            importJob = null
            controller.reset()
            isImporting = false
        }
    }

    if (isVisible) {
        TextFieldDialog(
            icon = { Icon(painter = painterResource(R.drawable.add), contentDescription = null) },
            title = { Text(text = stringResource(R.string.import_playlist)) },
            initialTextFieldValue = textFieldValue,
            autoFocus = false,
            autoDismiss = false,
            isInputValid = { !isImporting && it.isNotBlank() },
            extraContent = {
                if (isImporting) {
                    LinearProgressIndicator(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                    )
                }
            },
            onDismiss = {
                importJob?.cancel()
                importJob = null
                controller.finishSubmission()
                isImporting = false
                controller.dismissOnce()
            },
            onDone = { finalName ->
                if (!controller.tryBeginSubmission()) return@TextFieldDialog
                isImporting = true
                importJob =
                    coroutineScope.launch {
                        try {
                            when (
                                val result =
                                    importPlaylistSongs(
                                        database = database,
                                        playlistName = finalName,
                                        onGetSong = onGetSong,
                                    )
                            ) {
                                is ImportPlaylistResult.Success -> Unit
                                ImportPlaylistResult.Empty -> {
                                    Toast
                                        .makeText(
                                            context,
                                            "No valid songs found to import.",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                }
                                is ImportPlaylistResult.Failure -> {
                                    Toast
                                        .makeText(
                                            context,
                                            result.throwable.localizedMessage?.takeIf { it.isNotBlank() }
                                                ?: "Failed to import playlist.",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } finally {
                            withContext(NonCancellable + Dispatchers.Main.immediate) {
                                controller.finishSubmission()
                                isImporting = false
                                importJob = null
                                controller.dismissOnce()
                            }
                        }
                    }
            },
        )
    }
}
