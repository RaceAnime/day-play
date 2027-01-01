package com.raceanime.dayplay.providers.scraper

import android.webkit.CookieManager
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.repo.CustomScraperConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * Configurable Universal Custom Scraper supporting URL templates, JSON dotted paths,
 * regex extraction, custom headers, and isolated WebView cookie sessions.
 */
class CustomScraperProvider(
    private val config: CustomScraperConfig,
    private val httpClient: OkHttpClient,
) : SearchProvider, TrackProvider {

    override val id = "scraper_${config.id}"
    override val name = config.name.ifBlank { "Custom Scraper" }
    override val category = SourceCategory.SCRAPERS
    override val description = config.searchUrlTemplate
    override val capabilities = setOf(ProviderCapability.SEARCH, ProviderCapability.TRACK)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val url = config.searchUrlTemplate.replace("{query}", URLEncoder.encode(query, "UTF-8"))
        val reqBuilder = Request.Builder().url(url)
        config.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (config.requiresWebViewCookies && config.cookieDomain.isNotBlank()) {
            runCatching { CookieManager.getInstance().getCookie(config.cookieDomain) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Cookie", it) }
        }
        val body = runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { r ->
                if (r.isSuccessful) r.body.string() else ""
            }
        }.getOrDefault("")
        if (body.isBlank()) return@withContext FeedPage(emptyList())

        val items = mutableListOf<FeedItem>()
        if (config.regexPattern.isNotBlank()) {
            val regex = runCatching { Regex(config.regexPattern) }.getOrNull()
            regex?.findAll(body)?.forEachIndexed { idx, m ->
                val stream = m.groupValues.getOrNull(1) ?: return@forEachIndexed
                val title = m.groupValues.getOrNull(2)?.ifBlank { "Match ${idx + 1}" } ?: "Match ${idx + 1}"
                val t = Track("${id}_$idx", id, title, name, streamUrl = stream)
                items += FeedItem(t.id, id, ItemKind.TRACK, title, name, null, t)
            }
        } else {
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            val arr = root?.let { resolvePath(it, config.itemsJsonPath) } as? JsonArray
            arr?.forEachIndexed { idx, el ->
                val tid = resolvePath(el, config.idJsonPath)?.asString() ?: "${id}_$idx"
                val title = resolvePath(el, config.titleJsonPath)?.asString() ?: return@forEachIndexed
                val artist = resolvePath(el, config.artistJsonPath)?.asString().orEmpty()
                val art = resolvePath(el, config.artworkJsonPath)?.asString()
                val stream = resolvePath(el, config.streamUrlJsonPath)?.asString()
                val t = Track(tid, id, title, artist, artworkUrl = art, streamUrl = stream)
                items += FeedItem(tid, id, ItemKind.TRACK, title, artist, art, t)
            }
        }
        FeedPage(items)
    }

    override suspend fun resolveStream(track: Track): StreamInfo {
        val url = track.streamUrl ?: error("Scraper $name item missing stream URL")
        return StreamInfo(
            url = url,
            headers = config.headers,
            qualityLabel = "Scraper",
            sourceProviderId = id,
        )
    }

    private fun resolvePath(element: JsonElement, path: String): JsonElement? {
        if (path.isBlank()) return element
        var cur: JsonElement? = element
        for (part in path.split('.')) {
            cur = when (cur) {
                is JsonObject -> cur[part]
                is JsonArray -> part.toIntOrNull()?.let { cur.getOrNull(it) }
                else -> null
            } ?: return null
        }
        return cur
    }

    private fun JsonElement.asString(): String? = runCatching { jsonPrimitive.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }
}
