package com.raceanime.dayplay.providers.servers

import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.ShelfStyle
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.repo.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * Jellyfin & Emby music library connector.
 */
class JellyfinProvider(
    private val config: ServerConfig,
    private val httpClient: OkHttpClient,
) : HomeProvider, SearchProvider, TrackProvider {

    override val id = "server_${config.id}"
    override val name = config.name.ifBlank { config.kind.label }
    override val category = SourceCategory.SERVERS
    override val description = "${config.kind.label} • ${config.baseUrl}"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val base = config.baseUrl.trimEnd('/')
    private val token = config.token.ifBlank { config.secret }

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val items = fetchItems("$base/Items?IncludeItemTypes=Audio&Recursive=true&Limit=30&SortBy=DateCreated&SortOrder=Descending")
        if (items.isEmpty()) return@withContext FeedPage(emptyList())
        FeedPage(listOf(Shelf("${id}_recent", "Recently Added", items, ShelfStyle.LIST_ROWS)))
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        FeedPage(fetchItems("$base/Items?IncludeItemTypes=Audio&Recursive=true&SearchTerm=$q&Limit=30"))
    }

    override suspend fun resolveStream(track: Track): StreamInfo {
        val transcode = if (config.transcodeBitrateKbps > 0) {
            "&audioBitRate=${config.transcodeBitrateKbps * 1000}&transcodingContainer=mp3"
        } else "&static=true"
        val url = "$base/Audio/${track.id}/universal?api_key=$token$transcode"
        return StreamInfo(
            url = url,
            headers = mapOf("X-Emby-Token" to token),
            qualityLabel = if (config.transcodeBitrateKbps > 0) "${config.transcodeBitrateKbps} kbps" else "Direct",
            sourceProviderId = id,
        )
    }

    private fun fetchItems(url: String): List<FeedItem> {
        val req = Request.Builder().url(url).header("X-Emby-Token", token).build()
        return runCatching {
            httpClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use emptyList()
                val arr = json.parseToJsonElement(r.body.string()).jsonObject["Items"] as? JsonArray ?: return@use emptyList()
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val tid = o.str("Id") ?: return@mapNotNull null
                    val title = o.str("Name") ?: return@mapNotNull null
                    val artist = (o["Artists"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull
                        ?: o.str("AlbumArtist").orEmpty()
                    val album = o.str("Album").orEmpty()
                    val durMs = (o["RunTimeTicks"]?.jsonPrimitive?.longOrNull ?: 0L) / 10_000L
                    val art = "$base/Items/$tid/Images/Primary?api_key=$token"
                    val track = Track(tid, id, title, artist, album, durationMs = durMs, artworkUrl = art)
                    FeedItem(tid, id, ItemKind.TRACK, title, "$artist • $album", art, track)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
