package com.raceanime.dayplay.providers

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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Built-in JioSaavn provider using JioSaavn's public web API and DES media URL decoding.
 */
class JioSaavnProvider(
    private val httpClient: OkHttpClient,
) : HomeProvider, SearchProvider, TrackProvider {

    override val id = "jiosaavn"
    override val name = "JioSaavn"
    override val category = SourceCategory.BUILT_IN
    override val description = "Search and stream up to 320 kbps AAC from JioSaavn"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val url = "https://www.jiosaavn.com/api.php?__call=webapi.getLaunchData&api_version=4&_format=json&_marker=0&ctx=web6dot0"
        val root = getJson(url) ?: return@withContext FeedPage(emptyList())
        val trending = (root["new_trending"] as? JsonArray).orEmpty().mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            parseSongOrItem(obj)
        }
        val shelves = if (trending.isNotEmpty()) {
            listOf(Shelf("js_trending", "Trending", trending, ShelfStyle.CARDS))
        } else emptyList()
        FeedPage(shelves)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext FeedPage(emptyList())
        val q = URLEncoder.encode(query, "UTF-8")
        val url = "https://www.jiosaavn.com/api.php?p=1&q=$q&_format=json&_marker=0&api_version=4&ctx=web6dot0&n=25&__call=search.getResults"
        val root = getJson(url) ?: return@withContext FeedPage(emptyList())
        val results = (root["results"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { parseSongOrItem(it) }
        }
        FeedPage(results)
    }

    override suspend fun resolveStream(track: Track): StreamInfo = withContext(Dispatchers.IO) {
        val encUrl = track.extras["encrypted_media_url"] ?: run {
            val detail = getJson("https://www.jiosaavn.com/api.php?__call=song.getDetails&pids=${track.id}&_format=json&_marker=0")
            detail?.get(track.id)?.jsonObject?.get("more_info")?.jsonObject?.str("encrypted_media_url")
                ?: detail?.get(track.id)?.jsonObject?.str("encrypted_media_url")
        } ?: error("Missing JioSaavn encrypted media URL for ${track.id}")

        val decoded = decodeDesUrl(encUrl)
        val highUrl = decoded.replace("_96.mp4", "_320.mp4").replace("_160.mp4", "_320.mp4")
        StreamInfo(
            url = highUrl,
            mimeType = "audio/mp4",
            bitrateKbps = 320,
            codec = "AAC",
            qualityLabel = "320 kbps AAC",
            sourceProviderId = id,
        )
    }

    private fun parseSongOrItem(obj: JsonObject): FeedItem? {
        val songId = obj.str("id") ?: return null
        val title = unescape(obj.str("title") ?: obj.str("song") ?: return null)
        val more = obj["more_info"] as? JsonObject
        val artist = unescape(
            more?.get("artistMap")?.jsonObject?.get("primary_artists")?.jsonArray
                ?.mapNotNull { it.jsonObject.str("name") }?.joinToString(", ")
                ?: obj.str("subtitle").orEmpty(),
        )
        val album = unescape(more?.str("album") ?: obj.str("album").orEmpty())
        val img = obj.str("image")?.replace("150x150", "500x500")?.replace("50x50", "500x500")
        val dur = (more?.str("duration") ?: obj.str("duration"))?.toLongOrNull()?.times(1000L) ?: 0L
        val enc = more?.str("encrypted_media_url") ?: obj.str("encrypted_media_url")
        val extras = if (!enc.isNullOrBlank()) mapOf("encrypted_media_url" to enc) else emptyMap()
        val track = Track(
            id = songId,
            providerId = id,
            title = title,
            artist = artist,
            album = album,
            durationMs = dur,
            artworkUrl = img,
            extras = extras,
        )
        return FeedItem(
            id = songId,
            providerId = id,
            kind = ItemKind.TRACK,
            title = title,
            subtitle = artist.ifBlank { album },
            artworkUrl = img,
            track = track,
        )
    }

    private fun decodeDesUrl(encryptedBase64: String): String {
        val keySpec = SecretKeySpec("38346591".toByteArray(Charsets.UTF_8), "DES")
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec)
        val bytes = Base64.getDecoder().decode(encryptedBase64)
        return String(cipher.doFinal(bytes), Charsets.UTF_8)
    }

    private fun getJson(url: String): JsonObject? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) Chrome/126.0")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body.string()).jsonObject
            }
        }.getOrNull()
    }

    private fun unescape(s: String): String = s
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .replace("&#039;", "'")

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
