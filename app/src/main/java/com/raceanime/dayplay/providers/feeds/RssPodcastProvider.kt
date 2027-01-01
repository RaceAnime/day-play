package com.raceanime.dayplay.providers.feeds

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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * RSS / Atom podcast feed provider with episode parsing and direct enclosure streaming.
 */
class RssPodcastProvider(
    private val feedUrlsProvider: () -> List<String>,
    private val httpClient: OkHttpClient,
) : HomeProvider, SearchProvider, TrackProvider {

    override val id = "podcasts"
    override val name = "Podcasts (RSS)"
    override val category = SourceCategory.PODCASTS
    override val description = "Subscribe to RSS / Atom podcast feeds"
    override val capabilities = setOf(
        ProviderCapability.HOME,
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
    )

    private var cachedEpisodes: List<Track> = emptyList()

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> = withContext(Dispatchers.IO) {
        val shelves = mutableListOf<Shelf>()
        val all = mutableListOf<Track>()
        for (url in feedUrlsProvider()) {
            val xml = runCatching {
                httpClient.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) r.body.string() else ""
                }
            }.getOrDefault("")
            if (xml.isBlank()) continue
            val (feedTitle, episodes) = parseFeed(xml)
            if (episodes.isNotEmpty()) {
                all += episodes
                shelves += Shelf(
                    id = "pod_${url.hashCode()}",
                    title = feedTitle,
                    style = ShelfStyle.LIST_ROWS,
                    items = episodes.take(20).map { it.toFeedItem() },
                )
            }
        }
        cachedEpisodes = all
        FeedPage(shelves)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> {
        val q = query.trim().lowercase()
        val matches = cachedEpisodes.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }
        return FeedPage(matches.map { it.toFeedItem() })
    }

    override suspend fun resolveStream(track: Track): StreamInfo = StreamInfo(
        url = track.streamUrl ?: error("Podcast episode missing enclosure URL"),
        mimeType = track.mimeType ?: "audio/mpeg",
        qualityLabel = "Podcast",
        sourceProviderId = id,
    )

    private fun parseFeed(xml: String): Pair<String, List<Track>> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val feedTitle = doc.selectFirst("channel > title, feed > title")?.text()?.trim().orEmpty().ifBlank { "Podcast" }
        val feedArt = doc.selectFirst("itunes\\:image")?.attr("href")
            ?: doc.selectFirst("channel > image > url")?.text()?.trim()
        val episodes = doc.select("item, entry").mapNotNull { el ->
            val title = el.selectFirst("title")?.text()?.trim() ?: return@mapNotNull null
            val enclosure = el.selectFirst("enclosure[url]")?.attr("url")
                ?: el.selectFirst("link[type^=audio]")?.attr("href")
                ?: return@mapNotNull null
            val mime = el.selectFirst("enclosure[type]")?.attr("type")?.ifBlank { "audio/mpeg" }
            val epArt = el.selectFirst("itunes\\:image")?.attr("href") ?: feedArt
            Track(
                id = "ep_${enclosure.hashCode()}",
                providerId = id,
                title = title,
                artist = feedTitle,
                artworkUrl = epArt,
                streamUrl = enclosure,
                mimeType = mime,
                formatLabel = "POD",
            )
        }
        return feedTitle to episodes
    }

    private fun Track.toFeedItem() = FeedItem(id, providerId, ItemKind.EPISODE, title, artist, artworkUrl, this, badge = "POD")
}
