package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.AlbumProvider
import com.raceanime.dayplay.core.provider.ArtistProvider
import com.raceanime.dayplay.core.provider.PlaylistProvider
import com.raceanime.dayplay.ui.components.ShelfSection
import com.raceanime.dayplay.ui.components.TrackRow
import com.raceanime.dayplay.ui.theme.DayPlayColors

/**
 * Detail screen for Albums, Artists, and Playlists so tapping a non-track card on Home/Search
 * loads its tracks cleanly instead of wrongly calling resolveStream(collectionId).
 */
@Composable
fun CollectionDetailScreen(
    app: DayPlayApp,
    item: FeedItem,
    onClose: () -> Unit,
    onOpenNested: (FeedItem) -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf(item.title) }
    var subtitle by remember { mutableStateOf(item.subtitle) }
    var artwork by remember { mutableStateOf(item.artworkUrl) }
    var description by remember { mutableStateOf("") }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var shelves by remember { mutableStateOf<List<Shelf>>(emptyList()) }

    LaunchedEffect(item.providerId, item.id, item.kind) {
        loading = true
        error = null
        val provider = app.registry.getProvider(item.providerId)
        runCatching {
            when (item.kind) {
                ItemKind.ALBUM -> {
                    val ap = provider as? AlbumProvider ?: error("Provider does not support album details.")
                    val alb = ap.loadAlbum(item.id)
                    title = alb.title.ifBlank { item.title }
                    subtitle = alb.artist.ifBlank { item.subtitle }
                    artwork = alb.artworkUrl ?: item.artworkUrl
                    description = alb.description
                    tracks = alb.tracks
                }
                ItemKind.ARTIST -> {
                    val ap = provider as? ArtistProvider ?: error("Provider does not support artist details.")
                    val art = ap.loadArtist(item.id)
                    title = art.name.ifBlank { item.title }
                    artwork = art.artworkUrl ?: item.artworkUrl
                    description = art.bio
                    tracks = art.topTracks
                    shelves = art.shelves
                }
                ItemKind.PLAYLIST -> {
                    val pp = provider as? PlaylistProvider ?: error("Provider does not support playlist details.")
                    val pl = pp.loadPlaylist(item.id)
                    title = pl.title.ifBlank { item.title }
                    subtitle = pl.owner.ifBlank { item.subtitle }
                    artwork = pl.artworkUrl ?: item.artworkUrl
                    description = pl.description
                    tracks = pl.tracks
                }
                else -> error("Unsupported collection type: ${item.kind}")
            }
        }.onFailure { e ->
            error = e.message ?: "Failed to load ${item.kind.name.lowercase()}"
        }
        loading = false
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 180.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
                }
                Text(
                    item.kind.name.lowercase().replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(DayPlayColors.SurfaceHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!artwork.isNullOrBlank()) {
                        AsyncImage(
                            model = artwork,
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (description.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (tracks.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { app.playerController.playTrack(tracks.first(), tracks, 0) }) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play All")
                        }
                        OutlinedButton(onClick = {
                            val shuffled = tracks.shuffled()
                            app.playerController.playTrack(shuffled.first(), shuffled, 0)
                        }) {
                            Icon(Icons.Rounded.Shuffle, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle")
                        }
                    }
                }
            }
        }
        if (loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
        } else if (error != null) {
            item {
                Text(
                    error.orEmpty(),
                    color = DayPlayColors.Danger,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(20.dp),
                )
            }
        } else if (tracks.isEmpty() && shelves.isEmpty()) {
            item {
                Text(
                    "This ${item.kind.name.lowercase()} returned no tracks.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(20.dp),
                )
            }
        } else {
            itemsIndexed(tracks, key = { idx, t -> "${t.providerId}_${t.id}_$idx" }) { idx, track ->
                TrackRow(
                    track = track,
                    onClick = { app.playerController.playTrack(track, tracks, idx) },
                )
            }
            shelves.forEach { shelf ->
                item(key = "shelf_${shelf.id}") {
                    ShelfSection(
                        shelf = shelf,
                        onItemClick = { nested -> onOpenNested(nested) },
                        onItemWithQueue = { nested, queue ->
                            nested.track?.let { t ->
                                app.playerController.playTrack(t, queue, queue.indexOf(t).coerceAtLeast(0))
                            }
                        },
                    )
                }
            }
        }
    }
}
