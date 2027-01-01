package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.Playlist
import com.raceanime.dayplay.data.DownloadState
import com.raceanime.dayplay.ui.components.GlassCard
import com.raceanime.dayplay.ui.components.TrackRow
import com.raceanime.dayplay.ui.theme.DayPlayColors
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun LibraryScreen(app: DayPlayApp) {
    val scope = rememberCoroutineScope()
    val liked by app.store.likedTracks.collectAsState()
    val playlists by app.store.playlists.collectAsState()
    val history by app.store.history.collectAsState()
    val downloads by app.downloadManager.tasks.collectAsState()

    var tab by remember { mutableIntStateOf(0) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showSpotifyImport by remember { mutableStateOf(false) }
    var importStatus by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Library", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Row {
                TextButton(onClick = { showSpotifyImport = true }) {
                    Text("Import Playlist")
                }
                IconButton(onClick = { showCreatePlaylist = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = "New Playlist")
                }
            }
        }

        if (importStatus != null) {
            Text(
                importStatus.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = DayPlayColors.Teal,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        val tabs = listOf("Liked (${liked.size})", "Playlists (${playlists.size})", "Downloads (${downloads.size})", "History")
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 16.dp) {
            tabs.forEachIndexed { idx, label ->
                Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(label) })
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 170.dp),
        ) {
            when (tab) {
                0 -> {
                    if (liked.isEmpty()) item { EmptyLibraryNote("Tap the heart icon on any track to save it here.") }
                    items(liked, key = { "${it.providerId}_${it.id}" }) { track ->
                        TrackRow(
                            track = track,
                            onClick = { app.playerController.playTrack(track, liked) },
                            trailing = {
                                IconButton(onClick = { app.store.toggleLike(track) }) {
                                    Icon(Icons.Rounded.Favorite, contentDescription = "Unlike", tint = DayPlayColors.Danger)
                                }
                            },
                        )
                    }
                }
                1 -> {
                    if (playlists.isEmpty()) item { EmptyLibraryNote("Create a playlist or import a public Spotify playlist link.") }
                    items(playlists, key = { it.id }) { pl ->
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .clickable {
                                    pl.tracks.firstOrNull()?.let { app.playerController.playTrack(it, pl.tracks) }
                                },
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.QueueMusic, contentDescription = null, tint = DayPlayColors.Accent)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pl.title, style = MaterialTheme.typography.titleMedium)
                                    Text("${pl.tracks.size} tracks", style = MaterialTheme.typography.bodyMedium, color = DayPlayColors.TextSecondary)
                                }
                                IconButton(onClick = { app.downloadManager.enqueueAll(pl.tracks) }) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Download all")
                                }
                                IconButton(onClick = { app.store.deletePlaylist(pl.id) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = DayPlayColors.Danger)
                                }
                            }
                        }
                    }
                }
                2 -> {
                    if (downloads.isEmpty()) item { EmptyLibraryNote("Downloaded tracks appear here for offline playback.") }
                    items(downloads, key = { it.id }) { task ->
                        GlassCard(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(task.track.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                        Text(
                                            "${task.track.artist} • ${task.state.name}${task.error?.let { " ($it)" }.orEmpty()}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (task.state == DownloadState.FAILED) DayPlayColors.Danger else DayPlayColors.TextSecondary,
                                        )
                                    }
                                    when (task.state) {
                                        DownloadState.DOWNLOADING, DownloadState.QUEUED -> IconButton(onClick = { app.downloadManager.pause(task.id) }) {
                                            Icon(Icons.Rounded.Pause, contentDescription = "Pause")
                                        }
                                        DownloadState.PAUSED, DownloadState.FAILED -> IconButton(onClick = { app.downloadManager.retry(task.id) }) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = "Resume/Retry")
                                        }
                                        DownloadState.COMPLETED -> IconButton(onClick = { app.playerController.playTrack(task.track) }) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Play offline")
                                        }
                                        else -> Unit
                                    }
                                    IconButton(onClick = { app.downloadManager.cancel(task.id) }) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Remove")
                                    }
                                }
                                if (task.state == DownloadState.DOWNLOADING) {
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(progress = { task.progress }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
                3 -> {
                    if (history.isEmpty()) item { EmptyLibraryNote("Your recently played tracks will show up here.") }
                    items(history, key = { "h_${it.providerId}_${it.id}" }) { track ->
                        TrackRow(track = track, onClick = { app.playerController.playTrack(track, history) })
                    }
                }
            }
        }
    }

    if (showCreatePlaylist) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("New Playlist") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Playlist name") }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    if (name.isNotBlank()) {
                        app.store.savePlaylist(Playlist("pl_${UUID.randomUUID().toString().take(8)}", "local", name.trim()))
                    }
                    showCreatePlaylist = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Cancel") } },
        )
    }

    if (showSpotifyImport) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSpotifyImport = false },
            title = { Text("Import Spotify Playlist") },
            text = {
                Column {
                    Text("Matches tracks from a public Spotify playlist URL onto YouTube Music for playback.", style = MaterialTheme.typography.bodyMedium, color = DayPlayColors.TextSecondary)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Spotify playlist URL or ID") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val target = url.trim()
                    showSpotifyImport = false
                    if (target.isNotEmpty()) {
                        scope.launch {
                            importStatus = "Fetching Spotify playlist…"
                            app.spotifyMatcher.fetchPublicSpotifyPlaylist(target)
                                .onSuccess { pl ->
                                    importStatus = "Matching ${pl.tracks.size} tracks on YouTube Music…"
                                    val matched = app.spotifyMatcher.matchTracks(pl.tracks, app.registry.youtubeMusic) { d, t ->
                                        importStatus = "Matching $d / $t…"
                                    }
                                    app.store.savePlaylist(
                                        Playlist(
                                            id = "sp_${UUID.randomUUID().toString().take(8)}",
                                            providerId = "ytmusic",
                                            title = pl.title,
                                            tracks = matched,
                                            trackCount = matched.size,
                                        ),
                                    )
                                    importStatus = "Imported '${pl.title}': ${matched.size}/${pl.tracks.size} matched."
                                }
                                .onFailure { err ->
                                    importStatus = "Import failed: ${err.message}"
                                }
                        }
                    }
                }) { Text("Import & Match") }
            },
            dismissButton = { TextButton(onClick = { showSpotifyImport = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptyLibraryNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = DayPlayColors.TextSecondary, modifier = Modifier.padding(24.dp))
}
