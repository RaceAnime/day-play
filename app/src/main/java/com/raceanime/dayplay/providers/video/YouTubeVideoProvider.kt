package com.raceanime.dayplay.providers.video

import android.webkit.CookieManager
import com.raceanime.dayplay.core.model.CaptionCue
import com.raceanime.dayplay.core.model.ChannelDetail
import com.raceanime.dayplay.core.model.VideoAudioTrack
import com.raceanime.dayplay.core.model.VideoCaptionTrack
import com.raceanime.dayplay.core.model.VideoChapter
import com.raceanime.dayplay.core.model.VideoComment
import com.raceanime.dayplay.core.model.VideoItem
import com.raceanime.dayplay.core.model.VideoPlaybackInfo
import com.raceanime.dayplay.core.model.VideoQualityOption
import com.raceanime.dayplay.core.model.VideoStoryboard
import com.raceanime.dayplay.core.model.VideoSubscription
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
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.security.MessageDigest

/**
 * Full YouTube Video client powered by InnerTube JSON endpoints.
 * Works completely signed-out (with device-local subscriptions + NewPipe JSON import)
 * OR optionally signed in via Google cookies stored from WebView.
 */
class YouTubeVideoProvider(
    private val httpClient: OkHttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val webUa = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    private fun googleCookieHeader(): String? = runCatching {
        CookieManager.getInstance().getCookie("https://www.youtube.com")
    }.getOrNull()?.takeIf { it.contains("SAPISID=") || it.contains("__Secure-3PAPISID=") }

    private fun authHeaders(): Map<String, String> {
        val cookie = googleCookieHeader() ?: return emptyMap()
        val sapisid = cookie.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("SAPISID=") || it.startsWith("__Secure-3PAPISID=") }
            ?.substringAfter('=')
            ?: return mapOf("Cookie" to cookie)
        val ts = System.currentTimeMillis() / 1000L
        val hash = MessageDigest.getInstance("SHA-1")
            .digest("$ts $sapisid https://www.youtube.com".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return mapOf(
            "Cookie" to cookie,
            "Authorization" to "SAPISIDHASH ${ts}_$hash",
            "X-Origin" to "https://www.youtube.com",
        )
    }

    val isSignedIn: Boolean get() = googleCookieHeader() != null

    suspend fun loadHomeFeed(showShorts: Boolean): List<VideoItem> =
        loadHomeFeedResult(showShorts).getOrDefault(emptyList())

    suspend fun loadHomeFeedResult(showShorts: Boolean): Result<List<VideoItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val collected = mutableListOf<VideoItem>()
            // 1. Try personalized FEwhat_to_watch first (works great when signed in)
            val body = buildJsonObject {
                putWebContext()
                put("browseId", "FEwhat_to_watch")
            }
            val root = post("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            if (root != null) {
                collected += extractVideoRenderers(root)
            }
            // 2. Signed-out FEwhat_to_watch returns 0 videoRenderers on YouTube Web — fall back to real live queries
            if (collected.isEmpty()) {
                val fallbackQueries = listOf("popular music videos 2026", "trending videos today")
                for (q in fallbackQueries) {
                    val searchBody = buildJsonObject {
                        putWebContext()
                        put("query", q)
                    }
                    val sRoot = post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", searchBody)
                    if (sRoot != null) {
                        collected += extractVideoRenderers(sRoot)
                    }
                    if (collected.size >= 18) break
                }
            }
            val distinct = collected.distinctBy { it.id }
            val filtered = if (showShorts) distinct else distinct.filterNot { it.isShort }
            if (filtered.isEmpty()) {
                error("YouTube returned 0 video items (signed-out feed empty and fallback search returned no videoRenderers).")
            }
            filtered
        }
    }

    suspend fun searchVideos(query: String, showShorts: Boolean): List<VideoItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val body = buildJsonObject {
            putWebContext()
            put("query", query)
        }
        val root = post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body)
            ?: return@withContext emptyList()
        val videos = extractVideoRenderers(root)
        if (showShorts) videos else videos.filterNot { it.isShort }
    }

    suspend fun loadSubscriptionsFeed(localSubs: List<VideoSubscription>, showShorts: Boolean): List<VideoItem> =
        withContext(Dispatchers.IO) {
            if (isSignedIn) {
                val body = buildJsonObject {
                    putWebContext()
                    put("browseId", "FEsubscriptions")
                }
                val root = post("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
                if (root != null) {
                    val items = extractVideoRenderers(root)
                    if (items.isNotEmpty()) return@withContext if (showShorts) items else items.filterNot { it.isShort }
                }
            }
            // Device-local subscription feed via public YouTube channel RSS feeds (no login needed!)
            val out = mutableListOf<VideoItem>()
            for (sub in localSubs.take(15)) {
                val rssUrl = "https://www.youtube.com/feeds/videos.xml?channel_id=${sub.channelId}"
                val xml = runCatching {
                    httpClient.newCall(Request.Builder().url(rssUrl).build()).execute().use { r ->
                        if (r.isSuccessful) r.body.string() else ""
                    }
                }.getOrDefault("")
                if (xml.isBlank()) continue
                val doc = Jsoup.parse(xml, "", Parser.xmlParser())
                doc.select("entry").take(5).forEach { entry ->
                    val vid = entry.selectFirst("yt\\:videoId")?.text().orEmpty()
                    val title = entry.selectFirst("title")?.text().orEmpty()
                    val pub = entry.selectFirst("published")?.text().orEmpty().take(10)
                    if (vid.isNotBlank() && title.isNotBlank()) {
                        out += VideoItem(
                            id = vid,
                            title = title,
                            channelName = sub.channelName,
                            channelId = sub.channelId,
                            channelAvatarUrl = sub.avatarUrl,
                            thumbnailUrl = "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
                            publishedLabel = pub,
                        )
                    }
                }
            }
            out.sortedByDescending { it.publishedLabel }
        }

    suspend fun loadPlaybackInfo(item: VideoItem): VideoPlaybackInfo = withContext(Dispatchers.IO) {
        val clients = listOf(
            Triple("ANDROID", "20.10.35", "com.google.android.youtube/20.10.35 (Linux; U; Android 14)"),
            Triple("IOS", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_0 like Mac OS X)"),
            Triple("ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L)"),
        )
        var playerRoot: JsonObject? = null
        var chosenUa = webUa
        for ((name, ver, ua) in clients) {
            val payload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", name)
                        put("clientVersion", ver)
                        put("hl", "en")
                        put("gl", "US")
                    }
                }
                put("videoId", item.id)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            val resp = post("https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false", payload, userAgent = ua)
            if (resp?.get("streamingData") != null) {
                playerRoot = resp
                chosenUa = ua
                break
            }
        }

        val streaming = playerRoot?.get("streamingData")?.jsonObject
        val adaptive = (streaming?.get("adaptiveFormats") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

        // Video quality ladder up to 4K 2160p60 (deduped by height+fps, preferring highest bitrate)
        val qualities = adaptive
            .filter { it.str("mimeType")?.startsWith("video/") == true && it.str("url") != null }
            .mapNotNull { f ->
                val height = f.int("height") ?: return@mapNotNull null
                val fps = f.int("fps") ?: 30
                val url = f.str("url") ?: return@mapNotNull null
                val label = buildString {
                    append("${height}p")
                    if (fps >= 50) append(fps)
                    if (f.str("colorInfo")?.contains("BT2020") == true) append(" HDR")
                }
                VideoQualityOption(
                    id = "${height}_${fps}_${f.int("itag") ?: 0}",
                    label = label,
                    height = height,
                    fps = fps,
                    url = url,
                    mimeType = f.str("mimeType")?.substringBefore(';').orEmpty().ifBlank { "video/mp4" },
                    bitrateBps = f["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
            .sortedWith(compareByDescending<VideoQualityOption> { it.height }.thenByDescending { it.fps }.thenByDescending { it.bitrateBps })
            .distinctBy { "${it.height}_${it.fps}" }

        // Separate audio tracks (preserving original vs dubbed)
        val audioTracks = adaptive
            .filter { it.str("mimeType")?.startsWith("audio/") == true && it.str("url") != null }
            .mapNotNull { f ->
                val url = f.str("url") ?: return@mapNotNull null
                val at = f["audioTrack"]?.jsonObject
                val displayName = at?.str("displayName") ?: "Audio"
                val lang = at?.str("id")?.substringBefore('.') ?: "und"
                val isOrig = displayName.contains("original", true) || at?.get("audioIsDefault")?.jsonPrimitive?.contentOrNull == "true"
                val isDub = displayName.contains("dub", true) || (!isOrig && at != null)
                val kbps = ((f["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).toInt()
                VideoAudioTrack(
                    id = f.int("itag")?.toString() ?: url.hashCode().toString(),
                    label = "$displayName (${kbps} kbps)",
                    languageCode = lang,
                    isOriginal = isOrig,
                    isDubbed = isDub,
                    url = url,
                    mimeType = f.str("mimeType")?.substringBefore(';').orEmpty().ifBlank { "audio/mp4" },
                    bitrateBps = f["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
            .sortedWith(compareByDescending<VideoAudioTrack> { it.isOriginal }.thenByDescending { it.bitrateBps })

        // Captions (CC) that work signed out
        val captions = (playerRoot?.get("captions")?.jsonObject
            ?.get("playerCaptionsTracklistRenderer")?.jsonObject
            ?.get("captionTracks") as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val url = o.str("baseUrl") ?: return@mapNotNull null
            val lang = o.str("languageCode") ?: "en"
            val label = o["name"]?.runsText()?.ifBlank { lang } ?: lang
            VideoCaptionTrack(
                id = o.str("vssId") ?: lang,
                label = label,
                languageCode = lang,
                url = if (url.contains("fmt=")) url else "$url&fmt=json3",
                isAutoGenerated = o.str("kind") == "asr",
            )
        }

        // Storyboard spec
        val storyboard = playerRoot?.get("storyboards")?.jsonObject
            ?.get("playerStoryboardSpecRenderer")?.jsonObject?.str("spec")
            ?.let { parseStoryboardSpec(it) }

        val hls = streaming?.str("hlsManifestUrl")

        // Next endpoint for related videos, chapters & live chat continuation
        val nextBody = buildJsonObject {
            putWebContext()
            put("videoId", item.id)
        }
        val nextRoot = post("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", nextBody)
        val related = nextRoot?.let { extractVideoRenderers(it) }.orEmpty().filterNot { it.id == item.id }.take(20)
        val chapters = nextRoot?.let { extractChapters(it) }.orEmpty()
        val liveChatCont = nextRoot?.let {
            findObjects(it, "liveChatRenderer").firstOrNull()?.get("continuations")?.jsonArray
                ?.firstOrNull()?.jsonObject?.get("reloadContinuationData")?.jsonObject?.str("continuation")
        }

        VideoPlaybackInfo(
            item = item.copy(
                description = playerRoot?.get("videoDetails")?.jsonObject?.str("shortDescription") ?: item.description,
                durationSec = playerRoot?.get("videoDetails")?.jsonObject?.str("lengthSeconds")?.toLongOrNull() ?: item.durationSec,
            ),
            videoQualities = qualities,
            audioTracks = audioTracks,
            captionTracks = captions,
            chapters = chapters,
            storyboard = storyboard,
            hlsManifestUrl = hls,
            relatedVideos = related,
            headers = mapOf("User-Agent" to chosenUa),
            liveChatContinuation = liveChatCont,
        )
    }

    suspend fun fetchCaptions(track: VideoCaptionTrack): List<CaptionCue> = withContext(Dispatchers.IO) {
        val text = runCatching {
            httpClient.newCall(Request.Builder().url(track.url).header("User-Agent", webUa).build()).execute().use { r ->
                if (r.isSuccessful) r.body.string() else ""
            }
        }.getOrDefault("")
        if (text.isBlank()) return@withContext emptyList()
        runCatching {
            val events = json.parseToJsonElement(text).jsonObject["events"] as? JsonArray ?: return@runCatching emptyList()
            events.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val start = o["tStartMs"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val dur = o["dDurationMs"]?.jsonPrimitive?.longOrNull ?: 2500L
                val segs = (o["segs"] as? JsonArray)?.joinToString("") { it.jsonObject["utf8"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                    ?.trim().orEmpty()
                if (segs.isBlank()) null else CaptionCue(start, start + dur, segs)
            }
        }.getOrDefault(emptyList())
    }

    suspend fun loadComments(videoId: String): List<VideoComment> = withContext(Dispatchers.IO) {
        val nextBody = buildJsonObject {
            putWebContext()
            put("videoId", videoId)
        }
        val nextRoot = post("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", nextBody)
            ?: return@withContext emptyList()
        val commentToken = findObjects(nextRoot, "itemSectionRenderer")
            .firstOrNull { it.str("sectionIdentifier") == "comment-item-section" }
            ?.let { findObjects(it, "continuationCommand").firstOrNull()?.str("token") }
            ?: return@withContext emptyList()
        val cBody = buildJsonObject {
            putWebContext()
            put("continuation", commentToken)
        }
        val cRoot = post("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", cBody)
            ?: return@withContext emptyList()
        findObjects(cRoot, "commentRenderer").mapNotNull { r ->
            val cid = r.str("commentId") ?: return@mapNotNull null
            VideoComment(
                id = cid,
                author = r["authorText"]?.runsText().orEmpty().ifBlank { "User" },
                authorAvatarUrl = r["authorThumbnail"]?.bestThumb(),
                text = r["contentText"]?.runsText().orEmpty(),
                likeCountLabel = r["voteCount"]?.runsText().orEmpty(),
                publishedLabel = r["publishedTimeText"]?.runsText().orEmpty(),
            )
        }.take(40)
    }

    suspend fun loadChannel(channelId: String, showShorts: Boolean): ChannelDetail = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putWebContext()
            put("browseId", channelId)
        }
        val root = post("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            ?: return@withContext ChannelDetail(id = channelId, name = "Channel")
        val meta = root["metadata"]?.jsonObject?.get("channelMetadataRenderer")?.jsonObject
        val name = meta?.str("title") ?: "Channel"
        val videos = extractVideoRenderers(root)
        val filtered = if (showShorts) videos else videos.filterNot { it.isShort }
        val byTab = linkedMapOf<String, List<VideoItem>>(
            "Videos" to filtered.filterNot { it.isShort || it.isLive },
            "Shorts" to videos.filter { it.isShort },
            "Live" to filtered.filter { it.isLive },
            "Playlists" to emptyList(),
            "Posts" to emptyList(),
            "Releases" to emptyList(),
        )
        ChannelDetail(
            id = channelId,
            name = name,
            handle = meta?.str("vanityChannelUrl")?.substringAfterLast('/').orEmpty(),
            description = meta?.str("description").orEmpty(),
            avatarUrl = meta?.get("avatar")?.bestThumb(),
            tabs = listOf("Videos", "Shorts", "Live", "Playlists", "Posts", "Releases"),
            itemsByTab = byTab,
        )
    }

    /**
     * Parses NewPipe exported subscriptions JSON (`{ "subscriptions": [{ "url": ".../channel/UC...", "name": "..." }] }`).
     */
    fun parseNewPipeSubscriptions(rawJson: String): List<VideoSubscription> = runCatching {
        val arr = json.parseToJsonElement(rawJson).jsonObject["subscriptions"] as? JsonArray ?: return@runCatching emptyList()
        arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val url = o.str("url") ?: return@mapNotNull null
            val channelId = Regex("channel/(UC[A-Za-z0-9_-]{20,})").find(url)?.groupValues?.getOrNull(1)
                ?: return@mapNotNull null
            VideoSubscription(
                channelId = channelId,
                channelName = o.str("name") ?: channelId,
                addedAtMs = System.currentTimeMillis(),
            )
        }
    }.getOrDefault(emptyList())

    private fun parseStoryboardSpec(spec: String): VideoStoryboard? {
        val parts = spec.split('|')
        if (parts.size < 2) return null
        val base = parts[0]
        val lvl = parts.last().split('#')
        if (lvl.size < 6) return null
        val w = lvl[0].toIntOrNull() ?: return null
        val h = lvl[1].toIntOrNull() ?: return null
        val cols = lvl[3].toIntOrNull() ?: return null
        val rows = lvl[4].toIntOrNull() ?: return null
        val interval = lvl[5].toLongOrNull() ?: 5000L
        return VideoStoryboard(base, w, h, cols, rows, interval)
    }

    private fun extractChapters(root: JsonObject): List<VideoChapter> =
        findObjects(root, "chapterRenderer").mapNotNull { r ->
            val title = r["title"]?.runsText()?.ifBlank { return@mapNotNull null } ?: return@mapNotNull null
            val startMs = r["timeRangeStartMillis"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            VideoChapter(title, startMs, thumbnailUrl = r["thumbnail"]?.bestThumb())
        }

    private fun extractVideoRenderers(root: JsonObject): List<VideoItem> {
        val out = mutableListOf<VideoItem>()
        for (r in findObjects(root, "videoRenderer") + findObjects(root, "compactVideoRenderer")) {
            val vid = r.str("videoId") ?: continue
            val title = r["title"]?.runsText().orEmpty().ifBlank { continue }
            val channelRun = (r["ownerText"] ?: r["shortBylineText"] ?: r["longBylineText"])
            val chName = channelRun?.runsText().orEmpty()
            val chId = findObjects(channelRun ?: JsonObject(emptyMap()), "browseEndpoint").firstOrNull()?.str("browseId").orEmpty()
            val lengthText = r["lengthText"]?.runsText().orEmpty()
            val isLive = lengthText.isBlank() && r["badges"]?.toString()?.contains("LIVE", true) == true
            val durSec = parseDurationSec(lengthText)
            val isShort = title.contains("#shorts", true) || (durSec in 1..60 && r.toString().contains("/shorts/"))
            out += VideoItem(
                id = vid,
                title = title,
                channelName = chName,
                channelId = chId,
                channelAvatarUrl = r["channelThumbnailSupportedRenderers"]?.bestThumb(),
                thumbnailUrl = r["thumbnail"]?.bestThumb() ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
                durationSec = durSec,
                viewCountLabel = r["shortViewCountText"]?.runsText() ?: r["viewCountText"]?.runsText().orEmpty(),
                publishedLabel = r["publishedTimeText"]?.runsText().orEmpty(),
                isShort = isShort,
                isLive = isLive,
            )
        }
        return out.distinctBy { it.id }
    }

    private fun parseDurationSec(label: String): Long {
        val parts = label.trim().split(':').mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> 0L
        }
    }

    private fun post(url: String, body: JsonObject, userAgent: String = webUa): JsonObject? {
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Origin", "https://www.youtube.com")
            .post(body.toString().toRequestBody(jsonType))
        authHeaders().forEach { (k, v) -> b.header(k, v) }
        return runCatching {
            httpClient.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) null else json.parseToJsonElement(r.body.string()).jsonObject
            }
        }.getOrNull()
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putWebContext() {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB")
                put("clientVersion", "2.20261201.00.00")
                put("hl", "en")
                put("gl", "US")
            }
        }
    }

    private fun findObjects(el: JsonElement, key: String): List<JsonObject> {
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

    private fun JsonElement.runsText(): String = when (this) {
        is JsonObject -> this["simpleText"]?.jsonPrimitive?.contentOrNull
            ?: this["runs"]?.jsonArray?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?: ""
        else -> ""
    }

    private fun JsonElement.bestThumb(): String? =
        findObjects(this, "thumbnail").firstOrNull()?.get("thumbnails")?.let { it as? JsonArray }
            ?.lastOrNull()?.jsonObject?.str("url")
            ?: (this as? JsonObject)?.get("thumbnails")?.let { it as? JsonArray }?.lastOrNull()?.jsonObject?.str("url")

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(k: String): Int? = this[k]?.jsonPrimitive?.intOrNull
}
