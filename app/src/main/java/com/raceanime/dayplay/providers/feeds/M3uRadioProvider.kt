package com.raceanime.dayplay.providers.feeds

import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.RadioStation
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * M3U/M3U8 radio playlist provider + optional Radio-Browser directory search.
 */
class M3uRadioProvider(
    private val playlistUrlsProvider: () -> List<String>,
    private val httpClient: OkHttpClient,
) : HomeProvider, SearchProvider, TrackProvider {

    override val id = "radio"
    override val name = "Radio (M3U)"
    override val category = SourceCategory.RADIO
    override val description = "Imported M3U/M3U8 radio playlists + Radio-Browser search"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var cachedStations: List<RadioStation> = emptyList()

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val urls = playlistUrlsProvider()
        val all = mutableListOf<RadioStation>()
        for (url in urls) {
            val text = runCatching {
                httpClient.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) r.body.string() else ""
                }
            }.getOrDefault("")
            all += parseM3u(text)
        }
        cachedStations = all
        val shelves = if (all.isNotEmpty()) {
            all.groupBy { it.group.ifBlank { "Live Radio" } }.entries.map { (group, stations) ->
                Shelf("radio_$group", group, stations.map { it.toFeedItem() }, ShelfStyle.LIST_ROWS)
            }
        } else {
            // Show top live stations from Radio-Browser directory
            val top = searchRadioBrowser("", limit = 20)
            if (top.isNotEmpty()) listOf(Shelf("radio_top", "Top Live Stations", top.map { it.toFeedItem() }, ShelfStyle.LIST_ROWS))
            else emptyList()
        }
        FeedPage(shelves)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase()
        val local = cachedStations.filter {
            it.name.lowercase().contains(q) || it.group.lowercase().contains(q)
        }
        val remote = searchRadioBrowser(query, limit = 20)
        FeedPage((local + remote).distinctBy { it.streamUrl }.map { it.toFeedItem() })
    }

    override suspend fun resolveStream(track: Track): StreamInfo =
        StreamInfo(
            url = track.streamUrl ?: track.id,
            isLive = true,
            bitrateKbps = track.bitrateKbps,
            qualityLabel = track.bitrateKbps?.let { "${it} kbps Live" } ?: "Live Radio",
            sourceProviderId = id,
        )

    private fun searchRadioBrowser(query: String, limit: Int): List<RadioStation> {
        val url = if (query.isBlank()) {
            "https://de1.api.radio-browser.info/json/stations/topclick/$limit"
        } else {
            "https://de1.api.radio-browser.info/json/stations/search?name=${URLEncoder.encode(query, "UTF-8")}&limit=$limit&hidebroken=true"
        }
        val req = Request.Builder().url(url).header("User-Agent", "DayPlay/1.0").build()
        return runCatching {
            httpClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use emptyList()
                val arr = json.parseToJsonElement(r.body.string()).jsonArray
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val stream = o.str("url_resolved") ?: o.str("url") ?: return@mapNotNull null
                    val name = o.str("name") ?: return@mapNotNull null
                    RadioStation(
                        id = o.str("stationuuid") ?: stream,
                        name = name,
                        streamUrl = stream,
                        logoUrl = o.str("favicon"),
                        group = o.str("country").orEmpty(),
                        country = o.str("countrycode").orEmpty(),
                        bitrateKbps = o["bitrate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun RadioStation.toFeedItem(): FeedItem {
        val t = Track(
            id = id,
            providerId = this@M3uRadioProvider.id,
            title = name,
            artist = group.ifBlank { "Live Radio" },
            artworkUrl = logoUrl,
            streamUrl = streamUrl,
            bitrateKbps = bitrateKbps,
            formatLabel = "LIVE",
        )
        return FeedItem(id, this@M3uRadioProvider.id, ItemKind.RADIO, name, group.ifBlank { "Radio" }, logoUrl, t, badge = "LIVE")
    }

    companion object {
        fun parseM3u(content: String): List<RadioStation> {
            val out = mutableListOf<RadioStation>()
            var pendingName = ""
            var pendingLogo: String? = null
            var pendingGroup = ""
            for (raw in content.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#EXTINF", ignoreCase = true)) {
                    pendingName = line.substringAfterLast(',').trim()
                    pendingLogo = Regex("""tvg-logo="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    pendingGroup = Regex("""group-title="([^"]+)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                } else if (!line.startsWith("#")) {
                    out += RadioStation(
                        id = "st_${line.hashCode()}",
                        name = pendingName.ifBlank { line.substringAfterLast('/') },
                        streamUrl = line,
                        logoUrl = pendingLogo,
                        group = pendingGroup,
                    )
                    pendingName = ""
                    pendingLogo = null
                    pendingGroup = ""
                }
            }
            return out
        }
    }

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
