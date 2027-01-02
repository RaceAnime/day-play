package com.raceanime.dayplay.providers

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
import com.raceanime.dayplay.core.provider.RadioProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Built-in YouTube Music provider powered by InnerTube JSON endpoints.
 */
class YouTubeMusicProvider(
    private val httpClient: OkHttpClient,
    private val googleAuth: com.raceanime.dayplay.auth.GoogleAuthManager? = null,
    private val newPipeBridge: com.raceanime.dayplay.providers.video.NewPipeBridge? = null,
) : HomeProvider, SearchProvider, TrackProvider, AlbumProvider, ArtistProvider, PlaylistProvider, RadioProvider {

    override val id = "ytmusic"
    override val name = "YouTube Music"
    override val category = SourceCategory.BUILT_IN
    override val description = "Browse, search, and stream audio via NewPipeExtractor + InnerTube"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
        ProviderCapability.ALBUM,
        ProviderCapability.ARTIST,
        ProviderCapability.PLAYLIST,
        ProviderCapability.RADIO,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putContext("WEB_REMIX", "1.20261201.01.00")
            put("browseId", "FEmusic_home")
        }
        val root = post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            ?: return@withContext FeedPage(emptyList())
        val shelves = mutableListOf<Shelf>()
        val sections = findAllArraysByKey(root, "musicCarouselShelfRenderer")
        for ((idx, shelfObj) in sections.withIndex()) {
            val title = shelfObj["header"]?.jsonObject?.get("musicCarouselShelfBasicHeaderRenderer")
                ?.jsonObject?.get("title")?.runsText().orEmpty().ifBlank { "Recommended" }
            val contents = shelfObj["contents"]?.jsonArray ?: continue
            val items = contents.mapNotNull { parseCarouselItem(it.jsonObject) }
            if (items.isNotEmpty()) {
                shelves += Shelf(id = "yt_shelf_$idx", title = title, items = items, style = ShelfStyle.CARDS)
            }
        }
        FeedPage(shelves)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext FeedPage(emptyList())
        val body = buildJsonObject {
            putContext("WEB_REMIX", "1.20261201.01.00")
            put("query", query)
            put("params", "EgWKAQIIAWoMEAMQBBAJEAoQBRAV") // Songs filter
        }
        val root = post("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", body)
            ?: return@withContext FeedPage(emptyList())
        val items = findAllObjectsByKey(root, "musicResponsiveListItemRenderer")
            .mapNotNull { parseListItem(it) }
        FeedPage(items)
    }

    override suspend fun resolveStream(track: Track): StreamInfo = withContext(Dispatchers.IO) {
        // 1. Primary: Battle-tested NewPipeExtractor v0.27.3 (+ Piped fallback) with JS signature/n-param deciphering
        newPipeBridge?.resolveAudioStream(track.id)?.getOrNull()?.let { return@withContext it }

        // 2. Secondary fallback: direct InnerTube player clients with full headers
        val clients = listOf(
            Triple("ANDROID_VR", "1.61.48", "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"),
            Triple("ANDROID_MUSIC", "7.21.50", "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14)"),
            Triple("ANDROID", "20.10.35", "com.google.android.youtube/20.10.35 (Linux; U; Android 14) gzip"),
            Triple("IOS", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_0 like Mac OS X;)"),
        )
        var lastError: String? = null
        for ((clientName, version, ua) in clients) {
            val payload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", clientName)
                        put("clientVersion", version)
                        put("hl", "en")
                        put("gl", "IN")
                    }
                }
                put("videoId", track.id)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            val resp = post("https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false", payload, userAgent = ua)
                ?: continue
            val ps = resp["playabilityStatus"] as? JsonObject
            val status = ps?.get("status")?.jsonPrimitive?.contentOrNull
            if (!status.isNullOrBlank() && status != "OK") {
                val reason = ps?.get("reason")?.jsonPrimitive?.contentOrNull.orEmpty()
                lastError = "[$clientName] $status: $reason"
            }
            val streamingData = resp["streamingData"] as? JsonObject ?: continue
            val adaptive = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
                .filter { it.str("mimeType")?.startsWith("audio/") == true && it.str("url") != null }
                .sortedWith(
                    compareByDescending<JsonObject> { it.str("mimeType")?.startsWith("audio/mp4") == true }
                        .thenByDescending { it.int("bitrate") ?: 0 },
                )
            val best = adaptive.firstOrNull() ?: continue
            val url = best.str("url") ?: continue
            val mime = best.str("mimeType")?.substringBefore(';').orEmpty()
            val bitrateKbps = (best.int("bitrate") ?: 0) / 1000
            return@withContext StreamInfo(
                url = url,
                headers = mapOf(
                    "User-Agent" to ua,
                    "Origin" to "https://www.youtube.com",
                    "Referer" to "https://www.youtube.com/",
                    "Accept" to "*/*",
                ),
                mimeType = mime.ifBlank { "audio/mp4" },
                bitrateKbps = bitrateKbps.takeIf { it > 0 },
                codec = best.str("mimeType")?.substringAfter("codecs=\"", "")?.substringBefore('"'),
                qualityLabel = if (bitrateKbps > 0) "${bitrateKbps} kbps" else "Audio",
                sourceProviderId = id,
            )
        }
        error("Could not resolve playable YouTube Music stream for ${track.id}${lastError?.let { " ($it)" }.orEmpty()}.")
    }

    override suspend fun loadAlbum(albumId: String): Album = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putContext("WEB_REMIX", "1.20261201.01.00")
            put("browseId", albumId)
        }
        val root = post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            ?: return@withContext Album(albumId, id, "Album")
        val tracks = findAllObjectsByKey(root, "musicResponsiveListItemRenderer")
            .mapNotNull { parseListItem(it)?.track }
        val header = findAllObjectsByKey(root, "musicResponsiveHeaderRenderer").firstOrNull()
        Album(
            id = albumId,
            providerId = id,
            title = header?.get("title")?.runsText() ?: "Album",
            artist = header?.get("straplineTextOne")?.runsText().orEmpty(),
            artworkUrl = header?.get("thumbnail")?.bestThumb(),
            tracks = tracks,
            trackCount = tracks.size,
        )
    }

    override suspend fun loadArtist(artistId: String): Artist = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putContext("WEB_REMIX", "1.20261201.01.00")
            put("browseId", artistId)
        }
        val root = post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            ?: return@withContext Artist(artistId, id, "Artist")
        val tracks = findAllObjectsByKey(root, "musicResponsiveListItemRenderer")
            .mapNotNull { parseListItem(it)?.track }
        val header = findAllObjectsByKey(root, "musicImmersiveHeaderRenderer").firstOrNull()
        Artist(
            id = artistId,
            providerId = id,
            name = header?.get("title")?.runsText() ?: "Artist",
            bio = header?.get("description")?.runsText().orEmpty(),
            artworkUrl = header?.get("thumbnail")?.bestThumb(),
            topTracks = tracks,
        )
    }

    override suspend fun loadPlaylist(playlistId: String): Playlist = withContext(Dispatchers.IO) {
        val normalized = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val body = buildJsonObject {
            putContext("WEB_REMIX", "1.20261201.01.00")
            put("browseId", normalized)
        }
        val root = post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            ?: return@withContext Playlist(playlistId, id, "Playlist")
        val tracks = findAllObjectsByKey(root, "musicResponsiveListItemRenderer")
            .mapNotNull { parseListItem(it)?.track }
        Playlist(
            id = playlistId,
            providerId = id,
            title = "Playlist",
            tracks = tracks,
            trackCount = tracks.size,
            isRemote = true,
        )
    }

    override suspend fun getRadioTracks(seedTrack: Track): List<Track> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putContext("WEB_REMIX", "1.20261201.01.00")
            put("videoId", seedTrack.id)
            put("playlistId", "RDAMVM${seedTrack.id}")
        }
        val root = post("https://music.youtube.com/youtubei/v1/next?prettyPrint=false", body)
            ?: return@withContext emptyList()
        findAllObjectsByKey(root, "playlistPanelVideoRenderer").mapNotNull { r ->
            val vid = r.str("videoId") ?: return@mapNotNull null
            if (vid == seedTrack.id) return@mapNotNull null
            Track(
                id = vid,
                providerId = id,
                title = r["title"]?.runsText().orEmpty().ifBlank { return@mapNotNull null },
                artist = r["shortBylineText"]?.runsText().orEmpty(),
                artworkUrl = r["thumbnail"]?.bestThumb(),
            )
        }
    }

    private fun parseCarouselItem(obj: JsonObject): FeedItem? {
        val r = obj["musicTwoRowItemRenderer"]?.jsonObject
            ?: obj["musicResponsiveListItemRenderer"]?.jsonObject?.let { return parseListItem(it) }
            ?: return null
        val title = r["title"]?.runsText() ?: return null
        val subtitle = r["subtitle"]?.runsText().orEmpty()
        val thumb = r["thumbnailRenderer"]?.bestThumb()
        val nav = r["navigationEndpoint"]?.jsonObject
        val watchVid = nav?.get("watchEndpoint")?.jsonObject?.str("videoId")
        val browseId = nav?.get("browseEndpoint")?.jsonObject?.str("browseId")
        return when {
            watchVid != null -> FeedItem(
                id = watchVid,
                providerId = id,
                kind = ItemKind.TRACK,
                title = title,
                subtitle = subtitle,
                artworkUrl = thumb,
                track = Track(watchVid, id, title, subtitle.substringBefore(" • ").trim(), artworkUrl = thumb),
            )
            browseId != null -> FeedItem(
                id = browseId,
                providerId = id,
                kind = when {
                    browseId.startsWith("MPRE") -> ItemKind.ALBUM
                    browseId.startsWith("UC") -> ItemKind.ARTIST
                    else -> ItemKind.PLAYLIST
                },
                title = title,
                subtitle = subtitle,
                artworkUrl = thumb,
            )
            else -> null
        }
    }

    private fun parseListItem(r: JsonObject): FeedItem? {
        val flex = r["flexColumns"]?.jsonArray ?: return null
        val title = flex.getOrNull(0)?.jsonObject?.get("musicResponsiveListItemFlexColumnRenderer")
            ?.jsonObject?.get("text")?.runsText() ?: return null
        val subtitle = flex.getOrNull(1)?.jsonObject?.get("musicResponsiveListItemFlexColumnRenderer")
            ?.jsonObject?.get("text")?.runsText().orEmpty()
        val vid = r["playlistItemData"]?.jsonObject?.str("videoId")
            ?: r["overlay"]?.jsonObject?.get("musicItemThumbnailOverlayRenderer")
                ?.jsonObject?.get("content")?.jsonObject?.get("musicPlayButtonRenderer")
                ?.jsonObject?.get("playNavigationEndpoint")?.jsonObject?.get("watchEndpoint")
                ?.jsonObject?.str("videoId")
        val browseId = r["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject?.str("browseId")
        val thumb = r["thumbnail"]?.bestThumb()
        val artist = subtitle.substringBefore(" • ").trim()
        return when {
            vid != null -> FeedItem(
                id = vid,
                providerId = id,
                kind = ItemKind.TRACK,
                title = title,
                subtitle = subtitle,
                artworkUrl = thumb,
                track = Track(vid, id, title, artist, artworkUrl = thumb),
            )
            browseId != null -> FeedItem(
                id = browseId,
                providerId = id,
                kind = ItemKind.ALBUM,
                title = title,
                subtitle = subtitle,
                artworkUrl = thumb,
            )
            else -> null
        }
    }

    private fun post(url: String, body: JsonObject, userAgent: String = "Mozilla/5.0 (Linux; Android 14) Chrome/126.0"): JsonObject? {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Origin", "https://music.youtube.com")
            .post(body.toString().toRequestBody(jsonType))
        googleAuth?.authHeaders("https://music.youtube.com")?.forEach { (k, v) -> builder.header(k, v) }
        return runCatching {
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body.string()).jsonObject
            }
        }.getOrNull()
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putContext(clientName: String, version: String) {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", clientName)
                put("clientVersion", version)
                put("hl", "en")
                put("gl", "IN")
            }
        }
    }

    private fun findAllArraysByKey(el: JsonElement, key: String): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) ->
                    if (k == key && v is JsonObject) out += v else walk(v)
                }
                is JsonArray -> e.forEach { walk(it) }
                else -> Unit
            }
        }
        walk(el)
        return out
    }

    private fun findAllObjectsByKey(el: JsonElement, key: String): List<JsonObject> = findAllArraysByKey(el, key)

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull

    private fun JsonElement.runsText(): String =
        (this as? JsonObject)?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            .orEmpty()

    private fun JsonElement.bestThumb(): String? =
        (findAllObjectsByKey(this, "thumbnails").firstOrNull()
            ?: (this as? JsonObject))?.let { obj ->
            val arr = (obj["musicThumbnailRenderer"]?.jsonObject?.get("thumbnail")?.jsonObject?.get("thumbnails")
                ?: obj["thumbnail"]?.jsonObject?.get("thumbnails")
                ?: obj["thumbnails"]) as? JsonArray
            arr?.lastOrNull()?.jsonObject?.str("url")
        }
}
