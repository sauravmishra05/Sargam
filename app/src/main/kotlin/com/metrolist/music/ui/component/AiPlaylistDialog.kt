/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.OpenRouterBaseUrlKey
import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import com.metrolist.music.constants.OpenRouterDefaultModel
import com.metrolist.music.constants.OpenRouterModelKey
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.Song
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.utils.AiPlaylistGenerator
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AiDialogStep {
    PROMPT,
    REVIEW,
    NAME
}

@Composable
fun AiPlaylistDialog(
    onDismiss: () -> Unit,
    onPlaylistCreated: ((String) -> Unit)? = null,
) {
    val database = LocalDatabase.current
    val coroutineScope = rememberCoroutineScope()

    var currentStep by remember { mutableStateOf(AiDialogStep.PROMPT) }
    var promptText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var generatedSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var playlistName by remember { mutableStateOf("") }

    val quickPrompts = listOf(
        "Bhojpuri Party Hits",
        "Hindi Romantic Melodies",
        "Haryanvi Workout Gym Mix",
        "Punjabi Energetic Beats",
        "Hindi Lo-Fi Study Lounge",
        "Evening Relaxing Songs"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SargamGlassSheetDefaults.containerColor(),
        shape = RoundedCornerShape(28.dp),
        tonalElevation = 0.dp,
        icon = {
            Icon(
                painter = painterResource(R.drawable.queue_music),
                contentDescription = null,
                tint = SargamEmeraldAccent,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = when (currentStep) {
                    AiDialogStep.PROMPT -> "AI Playlist Creator"
                    AiDialogStep.REVIEW -> "Review AI Playlist (${generatedSongs.size} tracks)"
                    AiDialogStep.NAME -> "Name AI Playlist"
                },
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
            ) {
                when (currentStep) {
                    AiDialogStep.PROMPT -> {
                        Text(
                            text = "Describe the playlist you want to generate using natural language:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        OutlinedTextField(
                            value = promptText,
                            onValueChange = { promptText = it },
                            placeholder = { Text("e.g. Create a Bhojpuri party playlist") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "Quick Ideas:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        LazyRow(modifier = Modifier.fillMaxWidth()) {
                            items(quickPrompts) { quick ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .padding(end = 6.dp)
                                        .clickable { promptText = quick }
                                ) {
                                    Text(
                                        text = quick,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }

                        if (errorMessage != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = errorMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        if (isLoading) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                Spacer(modifier = Modifier.width(12.dp))
                                Text("Generating AI Playlist...", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    AiDialogStep.REVIEW -> {
                        Text(
                            text = "Review recommended tracks matching your prompt. Remove any unwanted tracks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        if (generatedSongs.isEmpty()) {
                            Text(
                                text = "No matching songs found in library for this prompt.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                itemsIndexed(generatedSongs, key = { idx, song -> "${song.id}_$idx" }) { index, song ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = song.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = song.artists.joinToString(", ") { it.name },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        IconButton(
                                            onClick = {
                                                generatedSongs = generatedSongs.toMutableList().also { it.removeAt(index) }
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.close),
                                                contentDescription = "Remove Track",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AiDialogStep.NAME -> {
                        OutlinedTextField(
                            value = playlistName,
                            onValueChange = { playlistName = it },
                            label = { Text("Playlist Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            val openRouterApiKey by rememberPreference(OpenRouterApiKey, "")
            val openRouterBaseUrl by rememberPreference(OpenRouterBaseUrlKey, OpenRouterDefaultBaseUrl)
            val openRouterModel by rememberPreference(OpenRouterModelKey, OpenRouterDefaultModel)

            when (currentStep) {
                AiDialogStep.PROMPT -> {
                    Button(
                        enabled = promptText.isNotBlank() && !isLoading,
                        onClick = {
                            isLoading = true
                            errorMessage = null
                            coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    val (suggestedName, songs) = AiPlaylistGenerator.generatePlaylistFromPrompt(
                                        prompt = promptText,
                                        database = database,
                                        openRouterApiKey = openRouterApiKey.ifBlank { null },
                                        openRouterBaseUrl = openRouterBaseUrl,
                                        openRouterModel = openRouterModel
                                    )
                                    withContext(Dispatchers.Main) {
                                        generatedSongs = songs
                                        playlistName = suggestedName
                                        currentStep = AiDialogStep.REVIEW
                                    }
                                } catch (e: Exception) {
                                    withContext(Dispatchers.Main) {
                                        errorMessage = e.message ?: "Failed to generate playlist. Please try again."
                                    }
                                } finally {
                                    withContext(Dispatchers.Main) {
                                        isLoading = false
                                    }
                                }
                            }
                        }
                    ) {
                        Text("Generate")
                    }
                }

                AiDialogStep.REVIEW -> {
                    Button(
                        enabled = generatedSongs.isNotEmpty(),
                        onClick = { currentStep = AiDialogStep.NAME }
                    ) {
                        Text("Next: Save")
                    }
                }

                AiDialogStep.NAME -> {
                    Button(
                        enabled = playlistName.isNotBlank() && !isSaving,
                        onClick = {
                            if (isSaving) return@Button
                            isSaving = true
                            coroutineScope.launch(Dispatchers.IO) {
                                var completedSuccessfully = false
                                try {
                                    var createdPlaylistId: String? = null
                                    database.withTransaction {
                                        val newPlaylist = PlaylistEntity(
                                            name = playlistName.trim(),
                                            isLocal = true,
                                            isEditable = true
                                        )
                                        insert(newPlaylist)
                                        generatedSongs.forEachIndexed { index, song ->
                                            insert(
                                                PlaylistSongMap(
                                                    playlistId = newPlaylist.id,
                                                    songId = song.id,
                                                    position = index
                                                )
                                            )
                                        }
                                        createdPlaylistId = newPlaylist.id
                                    }

                                    val finalPlaylistId = createdPlaylistId
                                    if (finalPlaylistId != null) {
                                        withContext(NonCancellable + Dispatchers.Main) {
                                            completedSuccessfully = true
                                            onDismiss()
                                            onPlaylistCreated?.invoke(finalPlaylistId)
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    withContext(Dispatchers.Main) {
                                        errorMessage = e.message ?: "Failed to save playlist to database. Please try again."
                                    }
                                } finally {
                                    if (!completedSuccessfully) {
                                        withContext(NonCancellable + Dispatchers.Main) {
                                            isSaving = false
                                        }
                                    }
                                }
                            }
                        }
                    ) {
                        Text(if (isSaving) "Saving..." else "Save Playlist")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (currentStep == AiDialogStep.REVIEW) {
                        currentStep = AiDialogStep.PROMPT
                    } else if (currentStep == AiDialogStep.NAME) {
                        currentStep = AiDialogStep.REVIEW
                    } else {
                        onDismiss()
                    }
                }
            ) {
                Text(if (currentStep == AiDialogStep.PROMPT) "Cancel" else "Back")
            }
        }
    )
}
