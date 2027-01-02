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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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
    private val googleAuth: com.raceanime.dayplay.auth.GoogleAuthManager? = null,
    private val newPipeBridge: NewPipeBridge? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val webUa = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    private fun googleCookieHeader(): String? = googleAuth?.activeCookieHeader("https://www.youtube.com") ?: runCatching {
        CookieManager.getInstance().getCookie("https://www.youtube.com")
    }.getOrNull()?.takeIf { it.contains("SAPISID=") || it.contains("__Secure-3PAPISID=") }

    private fun authHeaders(): Map<String, String> {
        googleAuth?.authHeaders("https://www.youtube.com")?.takeIf { it.isNotEmpty() }?.let { return it }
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

    val isSignedIn: Boolean get() = googleAuth?.isSignedIn ?: (googleCookieHeader() != null)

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
            // 2. Check AFTER Shorts filtering — modern signed-in feeds may only yield Shorts if regular renderers change,
            //    so fall back to live queries whenever regular video count is too low.
            val regularCount = collected.count { !it.isShort }
            if (regularCount < 4) {
                val fallbackQueries = listOf("trending videos today", "popular music videos 2026", "tech gaming highlights")
                for (q in fallbackQueries) {
                    val searchBody = buildJsonObject {
                        putWebContext()
                        put("query", q)
                    }
                    val sRoot = post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", searchBody)
                    if (sRoot != null) {
                        collected += extractVideoRenderers(sRoot)
                    }
                    if (collected.count { !it.isShort } >= 16) break
                }
            }
            // 3. When Shorts: On is toggled, make sure real Shorts populate the dedicated 9:16 Shorts shelf
            if (showShorts && collected.count { it.isShort } < 6) {
                val shortsBody = buildJsonObject {
                    putWebContext()
                    put("query", "#shorts trending")
                }
                val shRoot = post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", shortsBody)
                if (shRoot != null) {
                    val shorts = extractVideoRenderers(shRoot).filter { it.isShort }.take(12)
                    collected += shorts
                }
            }
            val distinct = collected.distinctBy { it.id }
            val filtered = if (showShorts) distinct else distinct.filterNot { it.isShort }
            if (filtered.isEmpty()) {
                error("YouTube returned 0 video items (browse feed and fallback search returned no matching renderers).")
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

    suspend fun fetchShortsFeed(seedQuery: String = "#shorts trending"): List<VideoItem> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putWebContext()
            put("query", seedQuery)
        }
        val root = post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body)
            ?: return@withContext emptyList()
        extractVideoRenderers(root).filter { it.isShort }.distinctBy { it.id }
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
        playbackCache[item.id]?.let { return@withContext it }
        // 1. Primary: Battle-tested NewPipeExtractor v0.27.3 (+ Piped fallback) with JS signature/n-param deciphering
        newPipeBridge?.resolveVideoPlayback(item)?.getOrNull()?.let {
            playbackCache[item.id] = it
            return@withContext it
        }

        data class ClientSpec(
            val name: String,
            val version: String,
            val ua: String,
            val deviceMake: String? = null,
            val deviceModel: String? = null,
            val osName: String? = null,
            val osVersion: String? = null,
            val androidSdk: Int? = null,
        )
        val clients = listOf(
            ClientSpec(
                name = "ANDROID_VR",
                version = "1.61.48",
                ua = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                androidSdk = 32,
            ),
            ClientSpec(
                name = "ANDROID",
                version = "20.10.35",
                ua = "com.google.android.youtube/20.10.35 (Linux; U; Android 14) gzip",
                osName = "Android",
                osVersion = "14",
                androidSdk = 34,
            ),
            ClientSpec(
                name = "IOS",
                version = "20.10.4",
                ua = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_0 like Mac OS X;)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.0.0.22A3354",
            ),
        )
        var playerRoot: JsonObject? = null
        var chosenUa = webUa
        var chosenClientName = ""
        var lastPlayabilityReason: String? = null
        for (spec in clients) {
            val payload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", spec.name)
                        put("clientVersion", spec.version)
                        put("hl", "en")
                        put("gl", "IN")
                        spec.deviceMake?.let { put("deviceMake", it) }
                        spec.deviceModel?.let { put("deviceModel", it) }
                        spec.osName?.let { put("osName", it) }
                        spec.osVersion?.let { put("osVersion", it) }
                        spec.androidSdk?.let { put("androidSdkVersion", it) }
                    }
                }
                put("videoId", item.id)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            val resp = post("https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false", payload, userAgent = spec.ua)
            val ps = resp?.get("playabilityStatus").asObj()
            val status = ps?.str("status")
            val reason = ps?.str("reason")
                ?: ps?.get("messages")?.asArr()?.firstOrNull()?.runsText()?.takeIf { it.isNotBlank() }
                ?: ps?.get("errorScreen")?.asObj()?.get("playerErrorMessageRenderer")?.asObj()?.get("reason")?.runsText()?.takeIf { it.isNotBlank() }
            if (!status.isNullOrBlank() && status != "OK") {
                lastPlayabilityReason = "[${spec.name}] ${listOfNotNull(status, reason).joinToString(": ")}"
            }
            val sd = resp?.get("streamingData").asObj()
            val hasDirectUrl = sd != null && (
                sd["adaptiveFormats"].asArr().orEmpty().any { it.asObj()?.str("url") != null } ||
                    sd["formats"].asArr().orEmpty().any { it.asObj()?.str("url") != null } ||
                    !sd.str("hlsManifestUrl").isNullOrBlank()
                )
            if (hasDirectUrl) {
                playerRoot = resp
                chosenUa = spec.ua
                chosenClientName = spec.name
                break
            } else if (sd != null && lastPlayabilityReason == null) {
                lastPlayabilityReason = "[${spec.name}] streamingData returned cipher-only formats (signatureCipher requires JS decipherer)"
            }
        }

        val streaming = playerRoot?.get("streamingData").asObj()
            ?: error(
                "No playable streamingData returned for video '${item.id}'" +
                    (lastPlayabilityReason?.let { " ($it)" } ?: " — video may be restricted or unavailable."),
            )
        val playabilityReasonSuffix = playerRoot?.get("playabilityStatus").asObj()?.let { ps ->
            val st = ps.str("status")
            val rsn = ps.str("reason")
            val clientTag = if (chosenClientName.isNotBlank()) " client=$chosenClientName" else ""
            if (!st.isNullOrBlank() && st != "OK") " [playabilityStatus: $st${rsn?.let { ": $it" }.orEmpty()}$clientTag]" else " [$clientTag]".trimEnd()
        }.orEmpty()

        val adaptive = runCatching {
            streaming["adaptiveFormats"].asArr().orEmpty().mapNotNull { it.asObj() }
        }.getOrElse { e ->
            error("Failed reading streamingData.adaptiveFormats: ${e.message}$playabilityReasonSuffix")
        }
        val muxedFormats = runCatching {
            streaming["formats"].asArr().orEmpty().mapNotNull { it.asObj() }
        }.getOrDefault(emptyList())

        // Video quality ladder up to 4K 2160p60. Keep H.264 (avc1) prioritized per resolution for smooth HW decode,
        // AND keep progressive muxed formats (itag 18/22) at the end as ultra-reliable fallbacks!
        val qualities = runCatching {
            val adaptiveQuals = adaptive.mapIndexedNotNull { idx, f ->
                val mimeFull = f.str("mimeType") ?: return@mapIndexedNotNull null
                if (!mimeFull.startsWith("video/")) return@mapIndexedNotNull null
                val height = f.int("height") ?: return@mapIndexedNotNull null
                val fps = f.int("fps") ?: 30
                val url = f.str("url") ?: return@mapIndexedNotNull null
                val colorInfoText = f["colorInfo"]?.let { el ->
                    when (el) {
                        is JsonObject -> el.values.mapNotNull { it.asPrim()?.contentOrNull }.joinToString(" ")
                        is JsonPrimitive -> el.contentOrNull.orEmpty()
                        else -> ""
                    }
                }.orEmpty()
                val isAvc = mimeFull.contains("avc1", ignoreCase = true)
                val label = buildString {
                    append("${height}p")
                    if (fps >= 50) append(fps)
                    if (colorInfoText.contains("BT2020", ignoreCase = true)) append(" HDR")
                    if (!isAvc && mimeFull.contains("vp9", ignoreCase = true)) append(" VP9")
                    if (!isAvc && mimeFull.contains("av01", ignoreCase = true)) append(" AV1")
                }
                val bitrate = runCatching { f.long("bitrate") ?: 0L }.getOrDefault(0L)
                Triple(
                    isAvc,
                    VideoQualityOption(
                        id = "${height}_${fps}_${f.int("itag") ?: idx}",
                        label = label,
                        height = height,
                        fps = fps,
                        url = url,
                        mimeType = mimeFull.substringBefore(';').ifBlank { "video/mp4" },
                        bitrateBps = bitrate,
                    ),
                    f.int("itag") ?: idx,
                )
            }
                .sortedWith(
                    compareByDescending<Triple<Boolean, VideoQualityOption, Int>> { it.first }
                        .thenByDescending { it.second.height }
                        .thenByDescending { it.second.fps }
                        .thenByDescending { it.second.bitrateBps },
                )
                .map { it.second }
                .distinctBy { "${it.height}_${it.fps}_${it.mimeType}" }

            val muxedQuals = muxedFormats.mapIndexedNotNull { idx, f ->
                val mimeFull = f.str("mimeType") ?: return@mapIndexedNotNull null
                val height = f.int("height") ?: 360
                val fps = f.int("fps") ?: 30
                val url = f.str("url") ?: return@mapIndexedNotNull null
                val bitrate = runCatching { f.long("bitrate") ?: 0L }.getOrDefault(0L)
                VideoQualityOption(
                    id = "muxed_${height}_${f.int("itag") ?: idx}",
                    label = "${height}p (Muxed)",
                    height = height,
                    fps = fps,
                    url = url,
                    mimeType = mimeFull.substringBefore(';').ifBlank { "video/mp4" },
                    bitrateBps = bitrate,
                )
            }.sortedByDescending { it.height }

            adaptiveQuals + muxedQuals
        }.getOrElse { e ->
            error("Failed parsing streamingData formats (video qualities): ${e.message}$playabilityReasonSuffix")
        }

        // Separate audio tracks (preserving original vs dubbed; prefer mp4a/AAC first for widest Media3 compat)
        val audioTracks = runCatching {
            adaptive.mapNotNull { f ->
                val mimeFull = f.str("mimeType") ?: return@mapNotNull null
                if (!mimeFull.startsWith("audio/")) return@mapNotNull null
                val url = f.str("url") ?: return@mapNotNull null
                val at = f["audioTrack"].asObj()
                val displayName = at?.str("displayName") ?: "Audio"
                val lang = at?.str("id")?.substringBefore('.') ?: "und"
                val isOrig = displayName.contains("original", true) || at?.bool("audioIsDefault") == true
                val isDub = displayName.contains("dub", true) || (!isOrig && at != null)
                val isMp4a = mimeFull.contains("mp4a", ignoreCase = true)
                val bitrate = f.long("bitrate") ?: 0L
                val kbps = (bitrate / 1000L).toInt()
                VideoAudioTrack(
                    id = f.int("itag")?.toString() ?: url.hashCode().toString(),
                    label = "$displayName (${kbps} kbps${if (isMp4a) " AAC" else " Opus"})",
                    languageCode = lang,
                    isOriginal = isOrig,
                    isDubbed = isDub,
                    url = url,
                    mimeType = mimeFull.substringBefore(';').ifBlank { "audio/mp4" },
                    bitrateBps = bitrate,
                )
            }
                .sortedWith(
                    compareByDescending<VideoAudioTrack> { it.isOriginal }
                        .thenByDescending { it.mimeType.startsWith("audio/mp4") }
                        .thenByDescending { it.bitrateBps },
                )
        }.getOrElse { e ->
            error("Failed parsing streamingData.adaptiveFormats (audio tracks): ${e.message}$playabilityReasonSuffix")
        }

        val hls = streaming.str("hlsManifestUrl")

        // Ensure we have at least one playable source before optional metadata parsing
        if (qualities.isEmpty() && hls.isNullOrBlank()) {
            error("No playable video formats or HLS manifest returned$playabilityReasonSuffix")
        }

        // Optional fields isolated in runCatching so a schema change NEVER aborts playback!
        val captions = runCatching {
            playerRoot?.get("captions").asObj()
                ?.get("playerCaptionsTracklistRenderer").asObj()
                ?.get("captionTracks").asArr().orEmpty().mapNotNull { el ->
                    val o = el.asObj() ?: return@mapNotNull null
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
        }.getOrDefault(emptyList())

        val storyboard = runCatching {
            playerRoot?.get("storyboards").asObj()
                ?.get("playerStoryboardSpecRenderer").asObj()?.str("spec")
                ?.let { parseStoryboardSpec(it) }
        }.getOrNull()

        // Next endpoint for related videos, chapters & live chat continuation (all optional!)
        val nextRoot = runCatching {
            val nextBody = buildJsonObject {
                putWebContext()
                put("videoId", item.id)
            }
            post("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", nextBody)
        }.getOrNull()

        val related = runCatching {
            nextRoot?.let { extractVideoRenderers(it) }.orEmpty().filterNot { it.id == item.id }.take(20)
        }.getOrDefault(emptyList())
        val chapters = runCatching {
            nextRoot?.let { extractChapters(it) }.orEmpty()
        }.getOrDefault(emptyList())
        val liveChatCont = runCatching {
            nextRoot?.let {
                findObjects(it, "liveChatRenderer").firstOrNull()?.get("continuations").asArr()
                    ?.firstOrNull().asObj()?.get("reloadContinuationData").asObj()?.str("continuation")
            }
        }.getOrNull()

        val details = playerRoot?.get("videoDetails").asObj()
        val updatedDescription = runCatching { details?.str("shortDescription") }.getOrNull() ?: item.description
        val updatedDurationSec = runCatching { details?.str("lengthSeconds")?.toLongOrNull() ?: details?.long("lengthSeconds") }.getOrNull() ?: item.durationSec

        VideoPlaybackInfo(
            item = item.copy(
                description = updatedDescription,
                durationSec = updatedDurationSec,
            ),
            videoQualities = qualities,
            audioTracks = audioTracks,
            captionTracks = captions,
            chapters = chapters,
            storyboard = storyboard,
            hlsManifestUrl = hls,
            relatedVideos = related,
            headers = mapOf(
                "User-Agent" to chosenUa,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/",
                "Accept" to "*/*",
            ),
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
            val events = json.parseToJsonElement(text).asObj()?.get("events").asArr() ?: return@runCatching emptyList()
            events.mapNotNull { el ->
                val o = el.asObj() ?: return@mapNotNull null
                val start = o.long("tStartMs") ?: return@mapNotNull null
                val dur = o.long("dDurationMs") ?: 2500L
                val segs = o["segs"].asArr()?.joinToString("") { seg ->
                    seg.asObj()?.str("utf8").orEmpty()
                }?.trim().orEmpty()
                if (segs.isBlank()) null else CaptionCue(start, start + dur, segs)
            }
        }.getOrDefault(emptyList())
    }

    private val playbackCache = java.util.concurrent.ConcurrentHashMap<String, VideoPlaybackInfo>()

    suspend fun preloadPlaybackInfo(item: VideoItem) {
        if (playbackCache.containsKey(item.id)) return
        runCatching { loadPlaybackInfo(item) }.getOrNull()?.let { playbackCache[item.id] = it }
    }

    fun getCachedPlaybackInfo(videoId: String): VideoPlaybackInfo? = playbackCache[videoId]

    suspend fun loadCommentsWithCount(videoId: String): Pair<List<VideoComment>, Long?> = withContext(Dispatchers.IO) {
        val npResult = newPipeBridge?.loadCommentsWithCount(videoId)
        if (npResult != null && npResult.first.isNotEmpty()) return@withContext npResult
        loadComments(videoId) to null
    }

    suspend fun loadComments(videoId: String): List<VideoComment> = withContext(Dispatchers.IO) {
        val npComments = newPipeBridge?.loadComments(videoId).orEmpty()
        if (npComments.isNotEmpty()) return@withContext npComments
        runCatching {
            val nextBody = buildJsonObject {
                putWebContext()
                put("videoId", videoId)
            }
            val nextRoot = post("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", nextBody)
                ?: return@runCatching emptyList()
            val commentToken = findObjects(nextRoot, "itemSectionRenderer")
                .firstOrNull { it.str("sectionIdentifier") == "comment-item-section" }
                ?.let { findObjects(it, "continuationCommand").firstOrNull()?.str("token") }
                ?: return@runCatching emptyList()
            val cBody = buildJsonObject {
                putWebContext()
                put("continuation", commentToken)
            }
            val cRoot = post("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", cBody)
                ?: return@runCatching emptyList()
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
        }.getOrDefault(emptyList())
    }

    suspend fun loadChannel(channelId: String, showShorts: Boolean): ChannelDetail = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putWebContext()
            put("browseId", channelId)
        }
        val root = post("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", body)
            ?: return@withContext ChannelDetail(id = channelId, name = "Channel")
        val meta = root["metadata"].asObj()?.get("channelMetadataRenderer").asObj()
        val name = meta?.str("title") ?: "Channel"
        val videos = runCatching { extractVideoRenderers(root) }.getOrDefault(emptyList())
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
        val arr = json.parseToJsonElement(rawJson).asObj()?.get("subscriptions").asArr() ?: return@runCatching emptyList()
        arr.mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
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
            val startMs = r.long("timeRangeStartMillis") ?: return@mapNotNull null
            VideoChapter(title, startMs, thumbnailUrl = r["thumbnail"]?.bestThumb())
        }

    private fun extractVideoRenderers(root: JsonObject): List<VideoItem> {
        val out = mutableListOf<VideoItem>()
        val standard = findObjects(root, "videoRenderer") +
            findObjects(root, "compactVideoRenderer") +
            findObjects(root, "gridVideoRenderer")
        for (r in standard) {
            val vid = r.str("videoId") ?: continue
            val title = r["title"]?.runsText().orEmpty().ifBlank { continue }
            val channelRun = (r["ownerText"] ?: r["shortBylineText"] ?: r["longBylineText"])
            val chName = channelRun?.runsText().orEmpty()
            val chId = findObjects(channelRun ?: JsonObject(emptyMap()), "browseEndpoint").firstOrNull()?.str("browseId").orEmpty()
            val lengthText = r["lengthText"]?.runsText().orEmpty()
            val isLive = lengthText.isBlank() && r["badges"]?.toString()?.contains("LIVE", true) == true
            val durSec = parseDurationSec(lengthText)
            val isShort = title.contains("#shorts", true) || r.toString().contains("/shorts/") || r.toString().contains("reelWatchEndpoint")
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
        // Modern YouTube mobile/home renderer (`videoWithContextRenderer`)
        for (r in findObjects(root, "videoWithContextRenderer")) {
            val vid = r.str("videoId") ?: continue
            val title = r["headline"]?.runsText().orEmpty()
                .ifBlank { r["title"]?.runsText().orEmpty() }
                .ifBlank { continue }
            val byline = r["shortBylineText"] ?: r["longBylineText"]
            val chName = byline?.runsText().orEmpty()
            val chId = findObjects(byline ?: JsonObject(emptyMap()), "browseEndpoint").firstOrNull()?.str("browseId").orEmpty()
            val lengthText = r["lengthText"]?.runsText().orEmpty()
            val isLive = lengthText.isBlank() && r["badges"]?.toString()?.contains("LIVE", true) == true
            val durSec = parseDurationSec(lengthText)
            val isShort = title.contains("#shorts", true) || r.toString().contains("/shorts/") || r.toString().contains("reelWatchEndpoint")
            out += VideoItem(
                id = vid,
                title = title,
                channelName = chName,
                channelId = chId,
                channelAvatarUrl = r["channelThumbnail"]?.bestThumb(),
                thumbnailUrl = r["thumbnail"]?.bestThumb() ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
                durationSec = durSec,
                viewCountLabel = r["shortViewCountText"]?.runsText().orEmpty(),
                publishedLabel = r["publishedTimeText"]?.runsText().orEmpty(),
                isShort = isShort,
                isLive = isLive,
            )
        }
        // Modern YouTube 2026+ ViewModel renderer (`lockupViewModel`)
        for (r in findObjects(root, "lockupViewModel")) {
            val contentType = r.str("contentType").orEmpty()
            if (contentType.contains("PLAYLIST", true) || contentType.contains("PODCAST", true)) continue
            val vid = r["rendererContext"].asObj()?.get("commandContext").asObj()?.get("onTap").asObj()
                ?.get("innertubeCommand").asObj()?.get("watchEndpoint").asObj()?.str("videoId")
                ?: r.str("contentId")?.takeIf { it.length == 11 }
                ?: continue
            val metaVm = r["metadata"].asObj()?.get("lockupMetadataViewModel").asObj()
            val title = metaVm?.get("title").asObj()?.str("content").orEmpty()
                .ifBlank { r["rendererContext"].asObj()?.get("accessibilityContext").asObj()?.str("label").orEmpty() }
            if (title.isBlank()) continue
            val rows = metaVm?.get("metadata").asObj()?.get("contentMetadataViewModel").asObj()?.get("metadataRows").asArr()
            val firstRowParts = rows?.firstOrNull().asObj()?.get("metadataParts").asArr()
            val secondRowParts = rows?.getOrNull(1).asObj()?.get("metadataParts").asArr()
            val chName = firstRowParts?.firstOrNull().asObj()?.get("text").asObj()?.str("content").orEmpty()
            val viewLabel = secondRowParts?.getOrNull(0).asObj()?.get("text").asObj()?.str("content").orEmpty()
            val pubLabel = secondRowParts?.getOrNull(1).asObj()?.get("text").asObj()?.str("content").orEmpty()
            val chAvatar = metaVm?.get("image").asObj()?.get("decoratedAvatarViewModel").asObj()
                ?.get("avatar").asObj()?.get("avatarViewModel").asObj()?.get("image").asObj()
                ?.get("sources").asArr()?.lastOrNull().asObj()?.str("url")
            val thumb = r["contentImage"].asObj()?.get("thumbnailViewModel").asObj()
                ?.get("image").asObj()?.get("sources").asArr()?.lastOrNull().asObj()?.str("url")
                ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
            val overlayText = findObjects(r, "thumbnailBadgeViewModel").firstOrNull()?.str("text").orEmpty()
            val isLive = overlayText.contains("LIVE", true)
            val isShort = title.contains("#shorts", true) || overlayText.contains("SHORTS", true) || r.toString().contains("/shorts/")
            out += VideoItem(
                id = vid,
                title = title,
                channelName = chName,
                channelAvatarUrl = chAvatar,
                thumbnailUrl = thumb,
                durationSec = parseDurationSec(overlayText),
                viewCountLabel = viewLabel,
                publishedLabel = pubLabel,
                isShort = isShort,
                isLive = isLive,
            )
        }
        // Classic Shorts renderer (`reelItemRenderer`)
        for (r in findObjects(root, "reelItemRenderer")) {
            val vid = r.str("videoId")
                ?: r["navigationEndpoint"].asObj()?.get("reelWatchEndpoint").asObj()?.str("videoId")
                ?: continue
            val title = r["headline"]?.runsText().orEmpty().ifBlank { r["accessibility"].asObj()?.get("accessibilityData").asObj()?.str("label").orEmpty() }
            if (title.isBlank()) continue
            out += VideoItem(
                id = vid,
                title = title,
                channelName = "Short",
                thumbnailUrl = r["thumbnail"]?.bestThumb() ?: "https://i.ytimg.com/vi/$vid/oar2.jpg",
                viewCountLabel = r["viewCountText"]?.runsText().orEmpty(),
                isShort = true,
            )
        }
        // Modern YouTube Shorts renderer (`shortsLockupViewModel`)
        for (r in findObjects(root, "shortsLockupViewModel")) {
            val vid = r["onTap"].asObj()?.get("innertubeCommand").asObj()?.get("reelWatchEndpoint").asObj()?.str("videoId")
                ?: r.str("entityId")?.removePrefix("shorts-shelf-item-")
                ?: continue
            val overlay = r["overlayMetadata"].asObj()
            val title = overlay?.get("primaryText").asObj()?.str("content")
                ?: r["accessibilityText"]?.asPrim()?.contentOrNull.orEmpty()
            if (title.isBlank()) continue
            val views = overlay?.get("secondaryText").asObj()?.str("content").orEmpty()
            val thumb = r["thumbnail"].asObj()?.get("sources").asArr()?.lastOrNull().asObj()?.str("url")
                ?: "https://i.ytimg.com/vi/$vid/oar2.jpg"
            out += VideoItem(
                id = vid,
                title = title,
                channelName = "Short",
                thumbnailUrl = thumb,
                viewCountLabel = views,
                isShort = true,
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
                if (!r.isSuccessful) null else json.parseToJsonElement(r.body.string()).asObj()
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

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
    private fun JsonElement?.asPrim(): JsonPrimitive? = this as? JsonPrimitive

    private fun JsonElement.runsText(): String = when (this) {
        is JsonPrimitive -> contentOrNull.orEmpty()
        is JsonObject -> this["simpleText"]?.asPrim()?.contentOrNull
            ?: this["runs"]?.asArr()?.joinToString("") { it.asObj()?.get("text")?.asPrim()?.contentOrNull.orEmpty() }
            ?: ""
        else -> ""
    }

    private fun JsonElement.bestThumb(): String? =
        findObjects(this, "thumbnail").firstOrNull()?.get("thumbnails").asArr()
            ?.lastOrNull().asObj()?.str("url")
            ?: this.asObj()?.get("thumbnails").asArr()?.lastOrNull().asObj()?.str("url")

    private fun JsonObject.str(k: String): String? = this[k]?.asPrim()?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(k: String): Int? = this[k]?.asPrim()?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    private fun JsonObject.long(k: String): Long? = this[k]?.asPrim()?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
    private fun JsonObject.bool(k: String): Boolean? = this[k]?.asPrim()?.contentOrNull?.lowercase()?.toBooleanStrictOrNull()
}
