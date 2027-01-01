package com.raceanime.dayplay.providers.stremio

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * Adapter for Stremio addons (`manifest.json` / `stremio://`) providing music, radio, or live audio catalogs.
 */
class StremioAudioProvider(
    override val id: String,
    override val name: String,
    manifestUrl: String,
    private val httpClient: OkHttpClient,
    override val description: String = "Stremio audio/music addon",
    override val iconUrl: String? = null,
) : HomeProvider, SearchProvider, TrackProvider {

    override val category = SourceCategory.ADDONS
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val baseUrl = manifestUrl
        .replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
        .substringBeforeLast("/manifest.json")
        .trimEnd('/')

    private val catalogType: String = "music"
    private val catalogId: String = "top"

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val manifest = getJson("$baseUrl/manifest.json")
        val firstCat = (manifest?.get("catalogs") as? JsonArray)?.firstOrNull()?.jsonObject
        val type = firstCat?.str("type") ?: catalogType
        val catId = firstCat?.str("id") ?: catalogId
        val metas = getJson("$baseUrl/catalog/$type/$catId.json")?.get("metas") as? JsonArray
            ?: return@withContext FeedPage(emptyList())
        val items = metas.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val mid = o.str("id") ?: return@mapNotNull null
            val title = o.str("name") ?: return@mapNotNull null
            val poster = o.str("poster")
            val desc = o.str("description").orEmpty()
            val t = Track(mid, id, title, name, artworkUrl = poster, extras = mapOf("stremioType" to type))
            FeedItem(mid, id, ItemKind.TRACK, title, desc, poster, t, badge = "Addon")
        }
        if (items.isEmpty()) FeedPage(emptyList()) else FeedPage(listOf(Shelf("${id}_cat", name, items, ShelfStyle.CARDS)))
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        val metas = getJson("$baseUrl/catalog/$catalogType/$catalogId/search=$q.json")?.get("metas") as? JsonArray
            ?: return@withContext FeedPage(emptyList())
        val items = metas.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val mid = o.str("id") ?: return@mapNotNull null
            val title = o.str("name") ?: return@mapNotNull null
            val poster = o.str("poster")
            val t = Track(mid, id, title, name, artworkUrl = poster, extras = mapOf("stremioType" to catalogType))
            FeedItem(mid, id, ItemKind.TRACK, title, o.str("description").orEmpty(), poster, t)
        }
        FeedPage(items)
    }

    override suspend fun resolveStream(track: Track): StreamInfo = withContext(Dispatchers.IO) {
        val type = track.extras["stremioType"] ?: catalogType
        val streams = getJson("$baseUrl/stream/$type/${track.id}.json")?.get("streams") as? JsonArray
            ?: error("No streams returned by Stremio addon $name")
        val first = streams.firstOrNull { (it as? JsonObject)?.str("url") != null }?.jsonObject
            ?: error("Addon $name returned no direct HTTP audio URL")
        val url = first.str("url")!!
        val headers = (first["behaviorHints"] as? JsonObject)?.get("proxyHeaders")?.jsonObject
            ?.get("request")?.jsonObject
            ?.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }
            ?.toMap().orEmpty()
        StreamInfo(
            url = url,
            headers = headers,
            qualityLabel = first.str("title") ?: "Addon Stream",
            sourceProviderId = id,
        )
    }

    private fun getJson(url: String): JsonObject? = runCatching {
        httpClient.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) null else json.parseToJsonElement(r.body.string()).jsonObject
        }
    }.getOrNull()

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
