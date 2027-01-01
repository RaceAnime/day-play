package com.raceanime.dayplay.providers

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.raceanime.dayplay.core.extras.LyricsAggregator
import com.raceanime.dayplay.core.model.Album
import com.raceanime.dayplay.core.model.Artist
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.ShelfStyle
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.AlbumProvider
import com.raceanime.dayplay.core.provider.ArtistProvider
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.LyricsProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Built-in Local Audio provider reading Android MediaStore with embedded metadata,
 * album art URIs, and sidecar `.lrc` lyrics discovery.
 */
class LocalAudioProvider(
    private val context: Context,
) : HomeProvider, SearchProvider, TrackProvider, AlbumProvider, ArtistProvider, LyricsProvider {

    override val id = "local"
    override val name = "Local Audio"
    override val category = SourceCategory.LOCAL
    override val description = "On-device songs via MediaStore with .lrc sidecar lyrics"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
        ProviderCapability.ALBUM,
        ProviderCapability.ARTIST,
        ProviderCapability.LYRICS,
    )

    private var cache: List<Track> = emptyList()
    private val filePathsById = mutableMapOf<String, String>()

    suspend fun scanTracks(force: Boolean = false): List<Track> = withContext(Dispatchers.IO) {
        if (!force && cache.isNotEmpty()) return@withContext cache
        val out = mutableListOf<Track>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.MIME_TYPE,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val artistIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST_ID)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)

                while (c.moveToNext()) {
                    val mediaId = c.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                    val albumId = c.getLong(albumIdCol)
                    val artUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId)
                    val rawPath = c.getString(dataCol).orEmpty()
                    val trackId = mediaId.toString()
                    if (rawPath.isNotBlank()) filePathsById[trackId] = rawPath
                    out += Track(
                        id = trackId,
                        providerId = id,
                        title = c.getString(titleCol).orEmpty().ifBlank { "Untitled" },
                        artist = c.getString(artistCol).orEmpty().ifBlank { "Unknown Artist" },
                        album = c.getString(albumCol).orEmpty(),
                        albumId = albumId.toString(),
                        artistId = c.getLong(artistIdCol).toString(),
                        durationMs = c.getLong(durCol),
                        artworkUrl = artUri.toString(),
                        mimeType = c.getString(mimeCol),
                        isLocal = true,
                        localPath = contentUri.toString(),
                        year = c.getInt(yearCol).takeIf { it > 0 },
                    )
                }
            }
        }
        cache = out
        out
    }

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> {
        val tracks = scanTracks(force = cursor == "refresh")
        if (tracks.isEmpty()) return FeedPage(emptyList())
        val shelves = mutableListOf<Shelf>()
        shelves += Shelf(
            id = "local_recent",
            title = "On Your Device (${tracks.size})",
            style = ShelfStyle.LIST_ROWS,
            items = tracks.take(20).map { it.toFeedItem() },
        )
        val albums = tracks.groupBy { it.album.ifBlank { "Unknown Album" } }
            .entries.take(15)
            .map { (alb, list) ->
                val first = list.first()
                FeedItem(
                    id = first.albumId ?: alb,
                    providerId = id,
                    kind = ItemKind.ALBUM,
                    title = alb,
                    subtitle = first.artist,
                    artworkUrl = first.artworkUrl,
                )
            }
        if (albums.isNotEmpty()) {
            shelves += Shelf(id = "local_albums", title = "Albums", items = albums)
        }
        val artists = tracks.groupBy { it.artist }.entries.take(15).map { (art, list) ->
            val first = list.first()
            FeedItem(
                id = first.artistId ?: art,
                providerId = id,
                kind = ItemKind.ARTIST,
                title = art,
                subtitle = "${list.size} tracks",
                artworkUrl = first.artworkUrl,
            )
        }
        if (artists.isNotEmpty()) {
            shelves += Shelf(id = "local_artists", title = "Artists", items = artists)
        }
        return FeedPage(shelves)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> {
        val q = query.trim().lowercase()
        if (q.isBlank()) return FeedPage(emptyList())
        val matches = scanTracks().filter {
            it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album.lowercase().contains(q)
        }
        return FeedPage(matches.map { it.toFeedItem() })
    }

    override suspend fun resolveStream(track: Track): StreamInfo =
        StreamInfo(
            url = track.localPath ?: ContentUris.withAppendedId(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                track.id.toLongOrNull() ?: 0L,
            ).toString(),
            mimeType = track.mimeType,
            qualityLabel = "Local",
            isLossless = track.mimeType?.contains("flac", true) == true || track.mimeType?.contains("wav", true) == true,
            sourceProviderId = id,
        )

    override suspend fun loadAlbum(albumId: String): Album {
        val tracks = scanTracks().filter { it.albumId == albumId || it.album == albumId }
        val first = tracks.firstOrNull()
        return Album(
            id = albumId,
            providerId = id,
            title = first?.album ?: "Album",
            artist = first?.artist.orEmpty(),
            artworkUrl = first?.artworkUrl,
            year = first?.year,
            trackCount = tracks.size,
            tracks = tracks,
        )
    }

    override suspend fun loadArtist(artistId: String): Artist {
        val tracks = scanTracks().filter { it.artistId == artistId || it.artist == artistId }
        val first = tracks.firstOrNull()
        return Artist(
            id = artistId,
            providerId = id,
            name = first?.artist ?: "Artist",
            artworkUrl = first?.artworkUrl,
            topTracks = tracks,
        )
    }

    override suspend fun getLyrics(track: Track): LyricsResult? = withContext(Dispatchers.IO) {
        val path = filePathsById[track.id] ?: return@withContext null
        val file = File(path)
        val lrcFile = File(file.parentFile, file.nameWithoutExtension + ".lrc")
        if (!lrcFile.exists()) return@withContext null
        val raw = runCatching { lrcFile.readText() }.getOrNull() ?: return@withContext null
        val lines = LyricsAggregator.parseLrc(raw)
        LyricsResult(
            source = "Local .lrc",
            title = track.title,
            synced = lines,
            plain = if (lines.isNotEmpty()) lines.joinToString("\n") { it.text } else raw,
            hasWordSync = lines.any { it.words.isNotEmpty() },
        )
    }

    private fun Track.toFeedItem() = FeedItem(
        id = id,
        providerId = id,
        kind = ItemKind.TRACK,
        title = title,
        subtitle = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" • "),
        artworkUrl = artworkUrl,
        track = this,
    )
}
