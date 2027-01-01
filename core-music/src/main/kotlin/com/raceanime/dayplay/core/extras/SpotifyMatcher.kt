package com.raceanime.dayplay.core.extras

import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.SearchProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.abs

/**
 * Parses public Spotify playlist/album/track links (via embed/oEmbed JSON) and
 * matches tracks against any Day Play [SearchProvider] (e.g., YouTube Music).
 */
class SpotifyMatcher(
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class ImportedTrack(
        val title: String,
        val artist: String,
        val durationMs: Long = 0L,
    )

    data class ImportedPlaylist(
        val title: String,
        val tracks: List<ImportedTrack>,
    )

    suspend fun fetchPublicSpotifyPlaylist(urlOrId: String): Result<ImportedPlaylist> = withContext(Dispatchers.IO) {
        runCatching {
            val id = extractPlaylistId(urlOrId) ?: error("Invalid Spotify playlist URL or ID")
            val embedUrl = "https://open.spotify.com/embed/playlist/$id"
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .build()
            val html = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Spotify embed returned HTTP ${resp.code}")
                resp.body.string()
            }
            val nextData = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.getOrNull(1)
                ?: error("Could not locate embedded playlist JSON on Spotify page")
            val root = json.parseToJsonElement(nextData).jsonObject
            val entity = root["props"]?.jsonObject?.get("pageProps")?.jsonObject
                ?.get("state")?.jsonObject?.get("data")?.jsonObject?.get("entity")?.jsonObject
                ?: error("Spotify embed format changed (missing entity)")
            val name = entity["name"]?.jsonPrimitive?.contentOrNull ?: "Imported Spotify Playlist"
            val trackList = entity["trackList"]?.jsonArray?.mapNotNull { el ->
                val obj = el.jsonObject
                val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val artist = obj["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val durationMs = obj["duration"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                ImportedTrack(title = title, artist = artist, durationMs = durationMs)
            }.orEmpty()
            ImportedPlaylist(title = name, tracks = trackList)
        }
    }

    suspend fun matchTracks(
        imported: List<ImportedTrack>,
        targetProvider: SearchProvider,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Track> {
        val matched = mutableListOf<Track>()
        imported.forEachIndexed { idx, item ->
            val query = "${item.title} ${item.artist}".trim()
            val candidates = runCatching { targetProvider.search(query).items }.getOrDefault(emptyList())
            val best = pickBestMatch(item, candidates)
            if (best?.track != null) {
                matched += best.track
            }
            onProgress(idx + 1, imported.size)
        }
        return matched
    }

    fun pickBestMatch(target: ImportedTrack, candidates: List<FeedItem>): FeedItem? {
        val scored = candidates.filter { it.track != null }.map { item ->
            val track = item.track!!
            var score = tokenSimilarity(target.title, track.title) * 0.65
            score += tokenSimilarity(target.artist, track.artist) * 0.25
            if (target.durationMs > 0 && track.durationMs > 0) {
                val diffSec = abs(target.durationMs - track.durationMs) / 1000.0
                score += (1.0 - (diffSec / 30.0).coerceIn(0.0, 1.0)) * 0.10
            }
            // Prefer non-video/remix mismatch unless requested
            val lowerCand = track.title.lowercase(Locale.ROOT)
            val lowerTarget = target.title.lowercase(Locale.ROOT)
            if ("remix" in lowerCand && "remix" !in lowerTarget) score -= 0.15
            if ("slowed" in lowerCand && "slowed" !in lowerTarget) score -= 0.20
            item to score
        }
        return scored.maxByOrNull { it.second }?.takeIf { it.second >= 0.35 }?.first
    }

    fun tokenSimilarity(a: String, b: String): Double {
        val ta = normalizeTokens(a)
        val tb = normalizeTokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val overlap = ta.intersect(tb).size.toDouble()
        return (2.0 * overlap) / (ta.size + tb.size)
    }

    private fun normalizeTokens(input: String): Set<String> =
        input.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length > 1 }
            .toSet()

    fun extractPlaylistId(raw: String): String? {
        val trimmed = raw.trim()
        Regex("playlist[:/]([A-Za-z0-9]{15,30})").find(trimmed)?.let { return it.groupValues[1] }
        if (trimmed.matches(Regex("[A-Za-z0-9]{15,30}"))) return trimmed
        return null
    }
}
