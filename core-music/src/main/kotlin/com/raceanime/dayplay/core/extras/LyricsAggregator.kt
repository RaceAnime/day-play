package com.raceanime.dayplay.core.extras

import com.raceanime.dayplay.core.model.LyricLine
import com.raceanime.dayplay.core.model.LyricWord
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.Track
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
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Multi-source synced & word-by-word lyrics aggregator supporting:
 *  - LRCLIB
 *  - KuGou
 *  - BetterLyrics
 *  - Paxsenix
 */
class LyricsAggregator(
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    enum class Source(val id: String, val label: String) {
        LRCLIB("lrclib", "LRCLIB"),
        BETTERLYRICS("betterlyrics", "BetterLyrics"),
        KUGOU("kugou", "KuGou"),
        PAXSENIX("paxsenix", "Paxsenix"),
    }

    suspend fun fetchBest(
        track: Track,
        enabledSources: List<Source> = Source.entries,
    ): LyricsResult? = withContext(Dispatchers.IO) {
        var fallback: LyricsResult? = null
        for (source in enabledSources) {
            val result = runCatching {
                when (source) {
                    Source.LRCLIB -> fetchLrclib(track)
                    Source.BETTERLYRICS -> fetchBetterLyrics(track)
                    Source.KUGOU -> fetchKugou(track)
                    Source.PAXSENIX -> fetchPaxsenix(track)
                }
            }.getOrNull() ?: continue

            if (result.hasWordSync) return@withContext result
            if (result.synced.isNotEmpty() && (fallback == null || fallback.synced.isEmpty())) {
                fallback = result
            } else if (fallback == null && result.plain.isNotBlank()) {
                fallback = result
            }
        }
        fallback
    }

    private fun fetchLrclib(track: Track): LyricsResult? {
        val cleanTitle = cleanQuery(track.title)
        val cleanArtist = cleanArtist(track.artist)
        val durationSec = (track.durationMs / 1000L).takeIf { it > 0 }
        val exactUrl = buildString {
            append("https://lrclib.net/api/get?track_name=").append(enc(cleanTitle))
            if (cleanArtist.isNotBlank()) append("&artist_name=").append(enc(cleanArtist))
            if (track.album.isNotBlank()) append("&album_name=").append(enc(track.album))
            if (durationSec != null) append("&duration=").append(durationSec)
        }
        val exactObj = getText(exactUrl)?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        parseLrclibObject(exactObj, track)?.let { return it }

        val searchQueries = listOf(
            listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" "),
            cleanTitle,
        ).filter { it.isNotBlank() }.distinct()

        for (q in searchQueries) {
            val searchBody = getText("https://lrclib.net/api/search?q=${enc(q)}") ?: continue
            val arr = runCatching { json.parseToJsonElement(searchBody) as? JsonArray }.getOrNull() ?: continue
            val candidates = arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                parseLrclibObject(obj, track)
            }
            candidates.firstOrNull { it.synced.isNotEmpty() }?.let { return it }
            candidates.firstOrNull { it.plain.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun parseLrclibObject(obj: JsonObject?, track: Track): LyricsResult? {
        if (obj == null) return null
        val syncedRaw = obj.str("syncedLyrics").orEmpty()
        val plain = obj.str("plainLyrics").orEmpty()
        val lines = parseLrc(syncedRaw)
        if (lines.isEmpty() && plain.isBlank()) return null
        return LyricsResult(
            source = "LRCLIB",
            title = obj.str("trackName") ?: track.title,
            synced = lines,
            plain = plain.ifBlank { lines.joinToString("\n") { it.text } },
            hasWordSync = lines.any { it.words.isNotEmpty() },
        )
    }

    private fun cleanQuery(raw: String): String = raw
        .replace(Regex("""\s*[\(\[](?:official|lyric|lyrics|audio|video|mv|hd|4k|visualizer|remaster|remastered|feat\.?|ft\.?)[^)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+(?:feat\.?|ft\.?)\s+.*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+[-|•].*$"""), "")
        .trim()
        .ifBlank { raw.trim() }

    private fun cleanArtist(raw: String): String = raw
        .split(Regex("""[,&•/]|(?:\s+(?:feat\.?|ft\.?|x)\s+)""", RegexOption.IGNORE_CASE))
        .firstOrNull()
        ?.trim()
        .orEmpty()

    private fun fetchBetterLyrics(track: Track): LyricsResult? {
        val dur = (track.durationMs / 1000L).coerceAtLeast(0L)
        val url = "https://lyrics-api.boidu.dev/getLyrics?s=${enc(track.title)}&a=${enc(track.artist)}&d=$dur"
        val body = getText(url) ?: return null
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val ttml = obj.str("ttml").orEmpty()
        val lines = if (ttml.isNotBlank()) parseTtml(ttml) else parseLrc(obj.str("lyrics").orEmpty())
        if (lines.isEmpty()) return null
        return LyricsResult(
            source = "BetterLyrics",
            title = track.title,
            synced = lines,
            plain = lines.joinToString("\n") { it.text },
            hasWordSync = lines.any { it.words.isNotEmpty() },
        )
    }

    private fun fetchKugou(track: Track): LyricsResult? {
        val kw = enc("${track.artist} - ${track.title}")
        val searchUrl = "https://mobileservice.kugou.com/api/v3/search/song?format=json&keyword=$kw&page=1&pagesize=5"
        val searchBody = getText(searchUrl) ?: return null
        val hash = runCatching {
            json.parseToJsonElement(searchBody).jsonObject["data"]?.jsonObject?.get("info")?.jsonArray
                ?.firstOrNull()?.jsonObject?.get("hash")?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: return null

        val lrcSearchUrl = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=$kw&duration=${track.durationMs}&hash=$hash"
        val lrcSearchBody = getText(lrcSearchUrl) ?: return null
        val cand = runCatching {
            json.parseToJsonElement(lrcSearchBody).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        }.getOrNull() ?: return null
        val id = cand.str("id") ?: return null
        val key = cand.str("accesskey") ?: return null

        val dlUrl = "https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$key&fmt=lrc&charset=utf8"
        val dlBody = getText(dlUrl) ?: return null
        val b64 = runCatching { json.parseToJsonElement(dlBody).jsonObject.str("content") }.getOrNull() ?: return null
        val raw = runCatching { String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8) }.getOrNull() ?: return null
        val lines = parseLrc(raw)
        if (lines.isEmpty()) return null
        return LyricsResult(
            source = "KuGou",
            title = track.title,
            synced = lines,
            plain = lines.joinToString("\n") { it.text },
            hasWordSync = lines.any { it.words.isNotEmpty() },
        )
    }

    private fun fetchPaxsenix(track: Track): LyricsResult? {
        val url = "https://lyrics.paxsenix.org/apple-music/lyrics?q=${enc("${track.title} ${track.artist}")}"
        val body = getText(url) ?: return null
        val el = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return null
        val lines = when (el) {
            is JsonArray -> el.mapNotNull { lineEl ->
                val obj = lineEl as? JsonObject ?: return@mapNotNull null
                val startMs = obj.str("timestamp")?.toLongOrNull() ?: return@mapNotNull null
                val endMs = obj.str("endtime")?.toLongOrNull()
                val text = obj.str("text") ?: return@mapNotNull null
                val wordArr = obj["syllabus"] as? JsonArray
                val words = wordArr?.mapNotNull { w ->
                    val wo = w as? JsonObject ?: return@mapNotNull null
                    val ws = wo.str("time")?.toLongOrNull() ?: return@mapNotNull null
                    val we = wo.str("endtime")?.toLongOrNull() ?: (ws + 200L)
                    val wt = wo.str("text") ?: return@mapNotNull null
                    LyricWord(ws, we, wt)
                }.orEmpty()
                LyricLine(startMs = startMs, endMs = endMs, text = text, words = words)
            }
            is JsonObject -> parseLrc(el.str("lrc") ?: el.str("lyrics").orEmpty())
            else -> emptyList()
        }
        if (lines.isEmpty()) return null
        return LyricsResult(
            source = "Paxsenix",
            title = track.title,
            synced = lines,
            plain = lines.joinToString("\n") { it.text },
            hasWordSync = lines.any { it.words.isNotEmpty() },
        )
    }

    private fun getText(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "DayPlay/1.0 (https://github.com/RaceAnime/day-play)")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body.string()
            }
        }.getOrNull()
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun JsonObject.str(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    companion object {
        private val LINE_TIME_REGEX = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]")
        private val WORD_TIME_REGEX = Regex("<(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?>([^<]*)")
        private val TTML_P_REGEX = Regex("<p\\b[^>]*begin=\"([^\"]+)\"[^>]*end=\"([^\"]+)\"[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val TTML_SPAN_REGEX = Regex("<span\\b[^>]*begin=\"([^\"]+)\"[^>]*end=\"([^\"]+)\"[^>]*>(.*?)</span>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        fun parseLrc(raw: String): List<LyricLine> {
            val out = mutableListOf<LyricLine>()
            for (line in raw.lineSequence()) {
                val matches = LINE_TIME_REGEX.findAll(line).toList()
                if (matches.isEmpty()) continue
                val after = line.substring(matches.last().range.last + 1).trim()
                if (after.isEmpty()) continue

                val wordMatches = WORD_TIME_REGEX.findAll(after).toList()
                val words = if (wordMatches.isNotEmpty()) {
                    wordMatches.mapIndexed { idx, wm ->
                        val start = parseTimestamp(wm.groupValues[1], wm.groupValues[2], wm.groupValues[3])
                        val end = if (idx + 1 < wordMatches.size) {
                            val nm = wordMatches[idx + 1]
                            parseTimestamp(nm.groupValues[1], nm.groupValues[2], nm.groupValues[3])
                        } else {
                            start + 400L
                        }
                        LyricWord(startMs = start, endMs = end, text = wm.groupValues[4])
                    }
                } else {
                    emptyList()
                }
                val cleanText = if (words.isNotEmpty()) {
                    words.joinToString("") { it.text }.trim()
                } else {
                    after
                }
                for (m in matches) {
                    val startMs = parseTimestamp(m.groupValues[1], m.groupValues[2], m.groupValues[3])
                    out += LyricLine(startMs = startMs, text = cleanText, words = words)
                }
            }
            return out.sortedBy { it.startMs }
        }

        fun parseTtml(raw: String): List<LyricLine> {
            val out = mutableListOf<LyricLine>()
            for (m in TTML_P_REGEX.findAll(raw)) {
                val start = parseClock(m.groupValues[1])
                val end = parseClock(m.groupValues[2])
                val inner = m.groupValues[3]
                val words = TTML_SPAN_REGEX.findAll(inner).map { sm ->
                    LyricWord(
                        startMs = parseClock(sm.groupValues[1]),
                        endMs = parseClock(sm.groupValues[2]),
                        text = sm.groupValues[3].replace(Regex("<[^>]+>"), ""),
                    )
                }.toList()
                val plain = inner.replace(Regex("<[^>]+>"), "").trim()
                if (plain.isNotEmpty()) {
                    out += LyricLine(startMs = start, endMs = end, text = plain, words = words)
                }
            }
            return out.sortedBy { it.startMs }
        }

        private fun parseTimestamp(min: String, sec: String, frac: String): Long {
            val m = min.toLongOrNull() ?: 0L
            val s = sec.toLongOrNull() ?: 0L
            val ms = when (frac.length) {
                0 -> 0L
                1 -> (frac.toLongOrNull() ?: 0L) * 100L
                2 -> (frac.toLongOrNull() ?: 0L) * 10L
                else -> frac.take(3).toLongOrNull() ?: 0L
            }
            return m * 60_000L + s * 1_000L + ms
        }

        private fun parseClock(clock: String): Long {
            val clean = clock.trim()
            val parts = clean.split(':')
            return when (parts.size) {
                3 -> {
                    val h = parts[0].toLongOrNull() ?: 0L
                    val m = parts[1].toLongOrNull() ?: 0L
                    val s = parts[2].toDoubleOrNull() ?: 0.0
                    h * 3_600_000L + m * 60_000L + (s * 1000.0).toLong()
                }
                2 -> {
                    val m = parts[0].toLongOrNull() ?: 0L
                    val s = parts[1].toDoubleOrNull() ?: 0.0
                    m * 60_000L + (s * 1000.0).toLong()
                }
                else -> ((clean.removeSuffix("s").toDoubleOrNull() ?: 0.0) * 1000.0).toLong()
            }
        }
    }
}
