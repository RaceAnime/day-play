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
 * Plex music server connector using X-Plex-Token authentication.
 */
class PlexProvider(
    private val config: ServerConfig,
    private val httpClient: OkHttpClient,
) : HomeProvider, SearchProvider, TrackProvider {

    override val id = "server_${config.id}"
    override val name = config.name.ifBlank { "Plex" }
    override val category = SourceCategory.SERVERS
    override val description = "Plex • ${config.baseUrl}"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val base = config.baseUrl.trimEnd('/')
    private val token = config.token.ifBlank { config.secret }

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val items = fetchMetadata("$base/library/recentlyAdded?type=10")
        if (items.isEmpty()) return@withContext FeedPage(emptyList())
        FeedPage(listOf(Shelf("${id}_recent", "Recently Added", items, ShelfStyle.LIST_ROWS)))
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        FeedPage(fetchMetadata("$base/search?query=$q&type=10"))
    }

    override suspend fun resolveStream(track: Track): StreamInfo {
        val partKey = track.extras["partKey"]
        val url = if (!partKey.isNullOrBlank()) {
            "$base$partKey?X-Plex-Token=$token"
        } else {
            "$base/library/metadata/${track.id}?X-Plex-Token=$token"
        }
        return StreamInfo(
            url = url,
            headers = mapOf("X-Plex-Token" to token),
            qualityLabel = "Direct",
            sourceProviderId = id,
        )
    }

    private fun fetchMetadata(url: String): List<FeedItem> {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Plex-Token", token)
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use emptyList()
                val arr = json.parseToJsonElement(r.body.string()).jsonObject["MediaContainer"]
                    ?.jsonObject?.get("Metadata") as? JsonArray ?: return@use emptyList()
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val tid = o.str("ratingKey") ?: return@mapNotNull null
                    val title = o.str("title") ?: return@mapNotNull null
                    val artist = o.str("grandparentTitle").orEmpty()
                    val album = o.str("parentTitle").orEmpty()
                    val durMs = o["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                    val thumb = o.str("thumb")?.let { "$base$it?X-Plex-Token=$token" }
                    val partKey = (o["Media"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("Part")
                        ?.jsonArray?.firstOrNull()?.jsonObject?.str("key")
                    val extras = if (!partKey.isNullOrBlank()) mapOf("partKey" to partKey) else emptyMap()
                    val track = Track(tid, id, title, artist, album, durationMs = durMs, artworkUrl = thumb, extras = extras)
                    FeedItem(tid, id, ItemKind.TRACK, title, "$artist • $album", thumb, track)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
