package com.raceanime.dayplay.providers.servers

import com.raceanime.dayplay.core.model.Album
import com.raceanime.dayplay.core.model.Artist
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.Playlist
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.ShelfStyle
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.AlbumProvider
import com.raceanime.dayplay.core.provider.ArtistProvider
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.PlaylistProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.repo.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/**
 * Unified connector for Subsonic, OpenSubsonic, Navidrome, and Ampache servers.
 */
class SubsonicProvider(
    private val config: ServerConfig,
    private val httpClient: OkHttpClient,
) : HomeProvider, SearchProvider, TrackProvider, AlbumProvider, ArtistProvider, PlaylistProvider {

    override val id = "server_${config.id}"
    override val name = config.name.ifBlank { config.kind.label }
    override val category = SourceCategory.SERVERS
    override val description = "${config.kind.label} • ${config.baseUrl}"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
        ProviderCapability.ALBUM,
        ProviderCapability.ARTIST,
        ProviderCapability.PLAYLIST,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val base = config.baseUrl.trimEnd('/')

    private fun authQuery(): String {
        val u = URLEncoder.encode(config.username, "UTF-8")
        return if (config.token.isNotBlank()) {
            "u=$u&p=${URLEncoder.encode(config.token, "UTF-8")}&v=1.16.1&c=DayPlay&f=json"
        } else {
            val salt = UUID.randomUUID().toString().take(8)
            val md5 = MessageDigest.getInstance("MD5").digest((config.secret + salt).toByteArray()).joinToString("") { "%02x".format(it) }
            "u=$u&t=$md5&s=$salt&v=1.16.1&c=DayPlay&f=json"
        }
    }

    private fun coverUrl(coverArtId: String?): String? =
        coverArtId?.takeIf { it.isNotBlank() }?.let { "$base/rest/getCoverArt.view?id=$it&${authQuery()}" }

    private fun streamUrl(songId: String): String {
        val maxBit = if (config.transcodeBitrateKbps > 0) "&maxBitRate=${config.transcodeBitrateKbps}" else ""
        return "$base/rest/stream.view?id=$songId$maxBit&${authQuery()}"
    }

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val shelves = mutableListOf<Shelf>()
        val recentAlbums = getJson("$base/rest/getAlbumList2.view?type=recent&size=20&${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("albumList2")?.jsonObject?.get("album") as? JsonArray
        val albumItems = recentAlbums.orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val aid = o.str("id") ?: return@mapNotNull null
            FeedItem(aid, id, ItemKind.ALBUM, o.str("name") ?: "Album", o.str("artist").orEmpty(), coverUrl(o.str("coverArt")))
        }
        if (albumItems.isNotEmpty()) shelves += Shelf("${id}_recent", "Recent Albums", albumItems, ShelfStyle.CARDS)

        val randomSongs = getJson("$base/rest/getRandomSongs.view?size=20&${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("randomSongs")?.jsonObject?.get("song") as? JsonArray
        val songItems = randomSongs.orEmpty().mapNotNull { (it as? JsonObject)?.toTrack()?.toFeedItem() }
        if (songItems.isNotEmpty()) shelves += Shelf("${id}_random", "Discover Tracks", songItems, ShelfStyle.LIST_ROWS)
        FeedPage(shelves)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        val res = getJson("$base/rest/search3.view?query=$q&songCount=30&albumCount=10&artistCount=10&${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("searchResult3")?.jsonObject
            ?: return@withContext FeedPage(emptyList())
        val items = mutableListOf<FeedItem>()
        (res["song"] as? JsonArray).orEmpty().forEach { (it as? JsonObject)?.toTrack()?.toFeedItem()?.let { fi -> items += fi } }
        (res["album"] as? JsonArray).orEmpty().forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val aid = o.str("id") ?: return@forEach
            items += FeedItem(aid, id, ItemKind.ALBUM, o.str("name") ?: "Album", o.str("artist").orEmpty(), coverUrl(o.str("coverArt")))
        }
        FeedPage(items)
    }

    override suspend fun resolveStream(track: Track): StreamInfo = StreamInfo(
        url = streamUrl(track.id),
        mimeType = track.mimeType,
        bitrateKbps = config.transcodeBitrateKbps.takeIf { it > 0 } ?: track.bitrateKbps,
        qualityLabel = if (config.transcodeBitrateKbps > 0) "${config.transcodeBitrateKbps} kbps" else "Direct",
        sourceProviderId = id,
    )

    override suspend fun loadAlbum(albumId: String): Album = withContext(Dispatchers.IO) {
        val alb = getJson("$base/rest/getAlbum.view?id=$albumId&${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("album")?.jsonObject
            ?: return@withContext Album(albumId, id, "Album")
        val tracks = (alb["song"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.toTrack() }
        Album(albumId, id, alb.str("name") ?: "Album", alb.str("artist").orEmpty(), artworkUrl = coverUrl(alb.str("coverArt")), tracks = tracks, trackCount = tracks.size)
    }

    override suspend fun loadArtist(artistId: String): Artist = withContext(Dispatchers.IO) {
        val art = getJson("$base/rest/getArtist.view?id=$artistId&${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("artist")?.jsonObject
            ?: return@withContext Artist(artistId, id, "Artist")
        val albums = (art["album"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val aid = o.str("id") ?: return@mapNotNull null
            FeedItem(aid, id, ItemKind.ALBUM, o.str("name") ?: "Album", art.str("name").orEmpty(), coverUrl(o.str("coverArt")))
        }
        Artist(artistId, id, art.str("name") ?: "Artist", artworkUrl = coverUrl(art.str("coverArt")), shelves = if (albums.isNotEmpty()) listOf(Shelf("albums", "Albums", albums)) else emptyList())
    }

    override suspend fun loadPlaylist(playlistId: String): Playlist = withContext(Dispatchers.IO) {
        val pl = getJson("$base/rest/getPlaylist.view?id=$playlistId&${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("playlist")?.jsonObject
            ?: return@withContext Playlist(playlistId, id, "Playlist")
        val tracks = (pl["entry"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.toTrack() }
        Playlist(playlistId, id, pl.str("name") ?: "Playlist", isRemote = true, tracks = tracks, trackCount = tracks.size)
    }

    override suspend fun userPlaylists(): List<Playlist> = withContext(Dispatchers.IO) {
        val arr = getJson("$base/rest/getPlaylists.view?${authQuery()}")
            ?.get("subsonic-response")?.jsonObject?.get("playlists")?.jsonObject?.get("playlist") as? JsonArray
            ?: return@withContext emptyList()
        arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val pid = o.str("id") ?: return@mapNotNull null
            Playlist(pid, id, o.str("name") ?: "Playlist", isRemote = true, trackCount = o.int("songCount"))
        }
    }

    private fun JsonObject.toTrack(): Track? {
        val tid = str("id") ?: return null
        return Track(
            id = tid,
            providerId = id,
            title = str("title") ?: "Track",
            artist = str("artist").orEmpty(),
            album = str("album").orEmpty(),
            albumId = str("albumId"),
            artistId = str("artistId"),
            durationMs = (int("duration") ?: 0) * 1000L,
            artworkUrl = coverUrl(str("coverArt")),
            mimeType = str("contentType"),
            bitrateKbps = int("bitRate"),
        )
    }

    private fun Track.toFeedItem() = FeedItem(id, providerId, ItemKind.TRACK, title, "$artist • $album", artworkUrl, this)

    private fun getJson(url: String): JsonObject? = runCatching {
        httpClient.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) null else json.parseToJsonElement(r.body.string()).jsonObject
        }
    }.getOrNull()

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(k: String): Int? = this[k]?.jsonPrimitive?.intOrNull
}
