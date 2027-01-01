/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.Song
import com.metrolist.music.utils.PlaylistMixer
import com.metrolist.music.utils.joinToArtistString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MixStep {
    SELECT_PLAYLISTS,
    REVIEW_TRACKS,
    NAME_PLAYLIST
}

@Composable
fun MixPlaylistsDialog(
    onDismiss: () -> Unit,
    onPlaylistCreated: ((String) -> Unit)? = null,
) {
    val database = LocalDatabase.current
    val coroutineScope = rememberCoroutineScope()

    val playlists by database.playlistsByNameAsc().collectAsState(initial = emptyList())

    var currentStep by remember { mutableStateOf(MixStep.SELECT_PLAYLISTS) }
    var selectedPlaylistIds by remember { mutableStateOf(setOf<String>()) }
    var combinedSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var newPlaylistName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SargamGlassSheetDefaults.containerColor(),
        shape = RoundedCornerShape(28.dp),
        tonalElevation = 0.dp,
        icon = {
            Icon(
                painter = painterResource(R.drawable.queue_music),
                contentDescription = null,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = when (currentStep) {
                    MixStep.SELECT_PLAYLISTS -> "Mix Your Playlists"
                    MixStep.REVIEW_TRACKS -> "Review Mixed Tracks (${combinedSongs.size})"
                    MixStep.NAME_PLAYLIST -> "Name Mixed Playlist"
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
                    MixStep.SELECT_PLAYLISTS -> {
                        Text(
                            text = "Select two or more playlists to combine into a new custom playlist.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        if (playlists.isEmpty()) {
                            Text(
                                text = "No local playlists available to mix.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(playlists, key = { it.id }) { playlistItem ->
                                    val isSelected = playlistItem.id in selectedPlaylistIds
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                selectedPlaylistIds = if (isSelected) {
                                                    selectedPlaylistIds - playlistItem.id
                                                } else {
                                                    selectedPlaylistIds + playlistItem.id
                                                }
                                            }
                                            .padding(vertical = 6.dp, horizontal = 4.dp)
                                    ) {
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { checked ->
                                                selectedPlaylistIds = if (checked) {
                                                    selectedPlaylistIds + playlistItem.id
                                                } else {
                                                    selectedPlaylistIds - playlistItem.id
                                                }
                                            }
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = playlistItem.playlist.name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${playlistItem.songCount} songs",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    MixStep.REVIEW_TRACKS -> {
                        Text(
                            text = "Deduplicated combined list. Remove or adjust tracks before saving.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        if (combinedSongs.isEmpty()) {
                            Text(
                                text = "No tracks in selected playlists.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                itemsIndexed(combinedSongs, key = { index, song -> "${song.id}_$index" }) { index, song ->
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

                                        // Shift Up
                                        if (index > 0) {
                                            IconButton(
                                                onClick = {
                                                    val mutable = combinedSongs.toMutableList()
                                                    val temp = mutable[index]
                                                    mutable[index] = mutable[index - 1]
                                                    mutable[index - 1] = temp
                                                    combinedSongs = mutable
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.arrow_upward),
                                                    contentDescription = "Move Up",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }

                                        // Shift Down
                                        if (index < combinedSongs.lastIndex) {
                                            IconButton(
                                                onClick = {
                                                    val mutable = combinedSongs.toMutableList()
                                                    val temp = mutable[index]
                                                    mutable[index] = mutable[index + 1]
                                                    mutable[index + 1] = temp
                                                    combinedSongs = mutable
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.arrow_downward),
                                                    contentDescription = "Move Down",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }

                                        // Remove track from combined list
                                        IconButton(
                                            onClick = {
                                                combinedSongs = combinedSongs.toMutableList().also { it.removeAt(index) }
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

                    MixStep.NAME_PLAYLIST -> {
                        OutlinedTextField(
                            value = newPlaylistName,
                            onValueChange = { newPlaylistName = it },
                            label = { Text("Playlist Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (currentStep) {
                MixStep.SELECT_PLAYLISTS -> {
                    Button(
                        enabled = selectedPlaylistIds.size >= 2,
                        onClick = {
                            coroutineScope.launch(Dispatchers.IO) {
                                val selectedPlaylists = playlists.filter { it.id in selectedPlaylistIds }
                                val playlistSongs = selectedPlaylists.map { playlist ->
                                    database.playlistSongsBlocking(playlist.id).map { it.song }
                                }
                                val combined = PlaylistMixer.combinePlaylists(playlistSongs)
                                val defaultName = "Mix: " + selectedPlaylists.joinToString(" + ") { it.playlist.name }

                                withContext(Dispatchers.Main) {
                                    combinedSongs = combined
                                    newPlaylistName = defaultName
                                    currentStep = MixStep.REVIEW_TRACKS
                                }
                            }
                        }
                    ) {
                        Text("Next: Review")
                    }
                }

                MixStep.REVIEW_TRACKS -> {
                    Button(
                        enabled = combinedSongs.isNotEmpty(),
                        onClick = { currentStep = MixStep.NAME_PLAYLIST }
                    ) {
                        Text("Next: Name")
                    }
                }

                MixStep.NAME_PLAYLIST -> {
                    Button(
                        enabled = newPlaylistName.isNotBlank(),
                        onClick = {
                            coroutineScope.launch(Dispatchers.IO) {
                                val newPlaylist = PlaylistEntity(
                                    name = newPlaylistName.trim(),
                                    isLocal = true,
                                    isEditable = true
                                )

                                database.query {
                                    insert(newPlaylist)
                                    combinedSongs.forEachIndexed { index, song ->
                                        insert(
                                            PlaylistSongMap(
                                                playlistId = newPlaylist.id,
                                                songId = song.id,
                                                position = index
                                            )
                                        )
                                    }
                                }

                                withContext(Dispatchers.Main) {
                                    onDismiss()
                                    onPlaylistCreated?.invoke(newPlaylist.id)
                                }
                            }
                        }
                    ) {
                        Text("Create Mixed Playlist")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (currentStep == MixStep.REVIEW_TRACKS) {
                        currentStep = MixStep.SELECT_PLAYLISTS
                    } else if (currentStep == MixStep.NAME_PLAYLIST) {
                        currentStep = MixStep.REVIEW_TRACKS
                    } else {
                        onDismiss()
                    }
                }
            ) {
                Text(if (currentStep == MixStep.SELECT_PLAYLISTS) "Cancel" else "Back")
            }
        }
    )
}
