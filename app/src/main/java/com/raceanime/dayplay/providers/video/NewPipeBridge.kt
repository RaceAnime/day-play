package com.raceanime.dayplay.providers.video

import android.util.Log
import com.raceanime.dayplay.auth.GoogleAuthManager
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.VideoAudioTrack
import com.raceanime.dayplay.core.model.VideoCaptionTrack
import com.raceanime.dayplay.core.model.VideoChapter
import com.raceanime.dayplay.core.model.VideoComment
import com.raceanime.dayplay.core.model.VideoItem
import com.raceanime.dayplay.core.model.VideoPlaybackInfo
import com.raceanime.dayplay.core.model.VideoQualityOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo as NpStreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import java.io.IOException

/**
 * Battle-tested YouTube / YouTube Music extraction engine backed by `NewPipeExtractor v0.27.3`
 * (handles JS signature deciphering, n-parameter throttling decode, client rotation, chapters,
 * captions, and comments) with an automatic LibreTube-style Piped API fallback.
 */
class NewPipeBridge(
    private val httpClient: OkHttpClient,
    private val authManager: GoogleAuthManager,
) {
    companion object {
        private const val TAG = "DayPlayNP"
        private const val DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private val PIPED_INSTANCES = listOf(
            "https://api.piped.private.coffee",
            "https://pipedapi.kavin.rocks",
            "https://pipedapi.syncpundit.io",
        )

        @Volatile
        private var initialized = false
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(NewPipeBridge::class.java) {
            if (initialized) return
            val downloader = OkHttpNewPipeDownloader(httpClient, authManager)
            NewPipe.init(downloader, Localization.DEFAULT, ContentCountry("IN"))
            initialized = true
        }
    }

    suspend fun resolveAudioStream(videoId: String): Result<StreamInfo> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            val npInfo = NpStreamInfo.getInfo(ServiceList.YouTube, watchUrl)
            val audio = npInfo.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .sortedWith(
                    compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                        it.audioTrackType == AudioTrackType.ORIGINAL
                    }.thenByDescending {
                        it.format?.mimeType?.startsWith("audio/mp4") == true
                    }.thenByDescending {
                        it.averageBitrate.takeIf { b -> b > 0 } ?: it.bitrate
                    },
                )
                .firstOrNull()
            if (audio != null) {
                val kbps = (audio.averageBitrate.takeIf { it > 0 } ?: (audio.bitrate / 1000)).coerceAtLeast(0)
                val mime = audio.format?.mimeType?.takeIf { it.isNotBlank() } ?: "audio/mp4"
                Log.d(TAG, "Resolved audio via NewPipeExtractor for $videoId (${kbps} kbps)")
                return@runCatching StreamInfo(
                    url = audio.content,
                    headers = streamHeaders(),
                    mimeType = mime,
                    bitrateKbps = kbps.takeIf { it > 0 },
                    codec = audio.codec,
                    qualityLabel = if (kbps > 0) "$kbps kbps" else "Audio",
                    sourceProviderId = "ytmusic",
                )
            }
            val muxed = npInfo.videoStreams.firstOrNull { !it.content.isNullOrBlank() }
            if (muxed != null) {
                return@runCatching StreamInfo(
                    url = muxed.content,
                    headers = streamHeaders(),
                    mimeType = muxed.format?.mimeType ?: "video/mp4",
                    qualityLabel = "${muxed.resolution} Audio",
                    sourceProviderId = "ytmusic",
                )
            }
            val hls = npInfo.hlsUrl
            if (!hls.isNullOrBlank()) {
                Log.d(TAG, "Resolved HLS audio via NewPipeExtractor for $videoId")
                return@runCatching StreamInfo(
                    url = hls,
                    headers = streamHeaders(),
                    mimeType = "application/x-mpegURL",
                    qualityLabel = "HLS Audio",
                    sourceProviderId = "ytmusic",
                )
            }
            error("NewPipeExtractor returned 0 audio streams for $videoId")
        }.recoverCatching { npErr ->
            Log.w(TAG, "NewPipe audio extraction failed for $videoId, trying Piped fallback", npErr)
            fetchPipedAudio(videoId) ?: throw npErr
        }
    }

    suspend fun resolveVideoPlayback(item: VideoItem): Result<VideoPlaybackInfo> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()
            val watchUrl = "https://www.youtube.com/watch?v=${item.id}"
            val npInfo = NpStreamInfo.getInfo(ServiceList.YouTube, watchUrl)

            val videoOnly = npInfo.videoOnlyStreams
                .filter { !it.content.isNullOrBlank() }
                .mapIndexed { idx, v ->
                    val mime = v.format?.mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4"
                    val isAvc = v.codec?.startsWith("avc", ignoreCase = true) == true
                    val baseRes = v.resolution.ifBlank { "${v.height}p" }
                    val hasFpsInRes = Regex("""\d+p\d+""").containsMatchIn(baseRes) || baseRes.contains("fps", ignoreCase = true)
                    val label = buildString {
                        append(baseRes)
                        if (v.fps >= 50 && !hasFpsInRes) append(" ${v.fps}fps")
                        if (!isAvc && v.codec?.contains("vp9", true) == true) append(" VP9")
                        if (!isAvc && v.codec?.contains("av01", true) == true) append(" AV1")
                    }
                    Triple(
                        isAvc,
                        VideoQualityOption(
                            id = "np_${v.height}_${v.fps}_${v.itag}_$idx",
                            label = label,
                            height = v.height,
                            fps = v.fps.coerceAtLeast(30),
                            url = v.content,
                            mimeType = mime,
                            bitrateBps = v.bitrate.toLong().coerceAtLeast(0L),
                        ),
                        v.itag,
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

            val muxed = npInfo.videoStreams
                .filter { !it.content.isNullOrBlank() }
                .mapIndexed { idx, v ->
                    val mime = v.format?.mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4"
                    VideoQualityOption(
                        id = "muxed_${v.height}_${v.itag}_$idx",
                        label = "${v.resolution.ifBlank { "${v.height}p" }} (Muxed)",
                        height = v.height,
                        fps = v.fps.coerceAtLeast(30),
                        url = v.content,
                        mimeType = mime,
                        bitrateBps = v.bitrate.toLong().coerceAtLeast(0L),
                    )
                }
                .sortedByDescending { it.height }

            val qualities = videoOnly + muxed

            val audios = npInfo.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .mapIndexed { idx, a ->
                    val mime = a.format?.mimeType?.takeIf { it.isNotBlank() } ?: "audio/mp4"
                    val kbps = (a.averageBitrate.takeIf { it > 0 } ?: (a.bitrate / 1000)).coerceAtLeast(0)
                    val isOrig = a.audioTrackType == AudioTrackType.ORIGINAL || a.audioTrackType == null
                    val isDub = a.audioTrackType == AudioTrackType.DUBBED
                    val name = a.audioTrackName?.takeIf { it.isNotBlank() } ?: if (isOrig) "Original" else "Audio"
                    val lang = a.audioLocale?.language?.takeIf { it.isNotBlank() } ?: "und"
                    VideoAudioTrack(
                        id = "np_a_${a.itag}_$idx",
                        label = "$name (${kbps} kbps${if (mime.startsWith("audio/mp4")) " AAC" else " Opus"})",
                        languageCode = lang,
                        isOriginal = isOrig,
                        isDubbed = isDub,
                        url = a.content,
                        mimeType = mime,
                        bitrateBps = a.bitrate.toLong().coerceAtLeast(0L),
                    )
                }
                .sortedWith(
                    compareByDescending<VideoAudioTrack> { it.isOriginal }
                        .thenByDescending { it.mimeType.startsWith("audio/mp4") }
                        .thenByDescending { it.bitrateBps },
                )

            val captions = runCatching {
                npInfo.subtitles.mapNotNull { sub ->
                    val url = sub.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val lang = sub.languageTag.ifBlank { "en" }
                    VideoCaptionTrack(
                        id = "${lang}_${sub.isAutoGenerated}",
                        label = sub.displayLanguageName.ifBlank { lang },
                        languageCode = lang,
                        url = if (url.contains("fmt=")) url else "$url&fmt=json3",
                        isAutoGenerated = sub.isAutoGenerated,
                    )
                }
            }.getOrDefault(emptyList())

            val chapters = runCatching {
                npInfo.streamSegments.map { seg ->
                    VideoChapter(
                        title = seg.title,
                        startMs = seg.startTimeSeconds * 1000L,
                        thumbnailUrl = seg.previewUrl,
                    )
                }
            }.getOrDefault(emptyList())

            val related = runCatching {
                npInfo.relatedItems.filterIsInstance<StreamInfoItem>().take(25).mapNotNull { r ->
                    val rid = extractVideoId(r.url) ?: return@mapNotNull null
                    if (rid == item.id) return@mapNotNull null
                    VideoItem(
                        id = rid,
                        title = r.name,
                        channelName = r.uploaderName.orEmpty(),
                        channelId = r.uploaderUrl?.substringAfterLast('/').orEmpty(),
                        channelAvatarUrl = r.uploaderAvatars.lastOrNull()?.url,
                        thumbnailUrl = r.thumbnails.lastOrNull()?.url ?: "https://i.ytimg.com/vi/$rid/hqdefault.jpg",
                        durationSec = r.duration.coerceAtLeast(0L),
                    )
                }.take(20)
            }.getOrDefault(emptyList())

            val hls = npInfo.hlsUrl?.takeIf { it.isNotBlank() }
            val dash = npInfo.dashMpdUrl?.takeIf { it.isNotBlank() }
            if (qualities.isEmpty() && hls == null && dash == null) {
                error("NewPipeExtractor returned 0 video streams and no HLS/DASH manifest for ${item.id}")
            }

            VideoPlaybackInfo(
                item = item.copy(
                    title = npInfo.name.ifBlank { item.title },
                    description = runCatching { npInfo.description?.content }.getOrNull().orEmpty().ifBlank { item.description },
                    durationSec = npInfo.duration.takeIf { it > 0 } ?: item.durationSec,
                    channelName = npInfo.uploaderName.ifBlank { item.channelName },
                    channelId = npInfo.uploaderUrl?.substringAfterLast('/').orEmpty().ifBlank { item.channelId },
                    channelAvatarUrl = npInfo.uploaderAvatars.lastOrNull()?.url ?: item.channelAvatarUrl,
                ),
                videoQualities = qualities,
                audioTracks = audios,
                captionTracks = captions,
                chapters = chapters,
                hlsManifestUrl = hls,
                dashMpdUrl = dash,
                relatedVideos = related,
                headers = streamHeaders(),
            )
        }.recoverCatching { npErr ->
            Log.w(TAG, "NewPipe video extraction failed for ${item.id}, trying Piped fallback", npErr)
            fetchPipedVideo(item) ?: throw npErr
        }
    }

    suspend fun loadComments(videoId: String): List<VideoComment> =
        loadCommentsWithCount(videoId).first

    suspend fun loadCommentsWithCount(videoId: String): Pair<List<VideoComment>, Long?> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()
            val cInfo = CommentsInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val total = runCatching { cInfo.commentsCount.takeIf { it >= 0 }?.toLong() }.getOrNull()
            val list = cInfo.relatedItems.filterIsInstance<CommentsInfoItem>().take(40).map { c ->
                VideoComment(
                    id = c.commentId.ifBlank { "${c.uploaderName}_${c.hashCode()}" },
                    author = c.uploaderName.ifBlank { "User" },
                    authorAvatarUrl = c.uploaderAvatars.lastOrNull()?.url,
                    text = c.commentText?.content.orEmpty(),
                    likeCountLabel = if (c.likeCount > 0) c.likeCount.toString() else "",
                    publishedLabel = c.textualUploadDate.orEmpty(),
                )
            }
            list to total
        }.getOrDefault(emptyList<VideoComment>() to null)
    }

    private fun fetchPipedAudio(videoId: String): StreamInfo? {
        for (base in PIPED_INSTANCES) {
            val root = getJson("$base/streams/$videoId") ?: continue
            val audioArr = root["audioStreams"].asArr().orEmpty().mapNotNull { it.asObj() }
            val best = audioArr.filter { !it.str("url").isNullOrBlank() }
                .sortedWith(
                    compareByDescending<JsonObject> { it.str("mimeType")?.startsWith("audio/mp4") == true }
                        .thenByDescending { it.long("bitrate") ?: 0L },
                )
                .firstOrNull() ?: continue
            val url = best.str("url") ?: continue
            val kbps = ((best.long("bitrate") ?: 0L) / 1000L).toInt()
            Log.d(TAG, "Resolved audio via Piped fallback for $videoId (${kbps} kbps)")
            return StreamInfo(
                url = url,
                headers = streamHeaders(),
                mimeType = best.str("mimeType")?.substringBefore(';').orEmpty().ifBlank { "audio/mp4" },
                bitrateKbps = kbps.takeIf { it > 0 },
                qualityLabel = if (kbps > 0) "$kbps kbps" else "Audio",
                sourceProviderId = "ytmusic",
            )
        }
        return null
    }

    private fun fetchPipedVideo(item: VideoItem): VideoPlaybackInfo? {
        for (base in PIPED_INSTANCES) {
            val root = getJson("$base/streams/${item.id}") ?: continue
            val vArr = root["videoStreams"].asArr().orEmpty().mapNotNull { it.asObj() }
            val aArr = root["audioStreams"].asArr().orEmpty().mapNotNull { it.asObj() }
            val qualities = vArr.mapIndexedNotNull { idx, v ->
                val url = v.str("url") ?: return@mapIndexedNotNull null
                val height = v.int("height") ?: Regex("""(\d+)p""").find(v.str("quality").orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 360
                val videoOnly = v["videoOnly"]?.asPrim()?.contentOrNull?.toBooleanStrictOrNull() ?: true
                val fps = v.int("fps") ?: 30
                VideoQualityOption(
                    id = "${if (videoOnly) "piped" else "muxed"}_${height}_${fps}_$idx",
                    label = "${height}p${if (videoOnly) "" else " (Muxed)"}",
                    height = height,
                    fps = fps,
                    url = url,
                    mimeType = v.str("mimeType")?.substringBefore(';').orEmpty().ifBlank { "video/mp4" },
                    bitrateBps = v.long("bitrate") ?: 0L,
                )
            }.sortedWith(compareByDescending<VideoQualityOption> { !it.id.startsWith("muxed_") }.thenByDescending { it.height })

            val audios = aArr.mapIndexedNotNull { idx, a ->
                val url = a.str("url") ?: return@mapIndexedNotNull null
                val kbps = ((a.long("bitrate") ?: 0L) / 1000L).toInt()
                VideoAudioTrack(
                    id = "piped_a_$idx",
                    label = "Audio (${kbps} kbps)",
                    languageCode = "und",
                    isOriginal = true,
                    isDubbed = false,
                    url = url,
                    mimeType = a.str("mimeType")?.substringBefore(';').orEmpty().ifBlank { "audio/mp4" },
                    bitrateBps = a.long("bitrate") ?: 0L,
                )
            }.sortedByDescending { it.bitrateBps }

            val hls = root.str("hls")
            if (qualities.isEmpty() && hls.isNullOrBlank()) continue

            val chapters = root["chapters"].asArr().orEmpty().mapNotNull { ch ->
                val o = ch.asObj() ?: return@mapNotNull null
                val title = o.str("title") ?: return@mapNotNull null
                val startSec = o.long("start") ?: return@mapNotNull null
                VideoChapter(title, startSec * 1000L, thumbnailUrl = o.str("image"))
            }

            return VideoPlaybackInfo(
                item = item.copy(
                    title = root.str("title") ?: item.title,
                    description = root.str("description") ?: item.description,
                    durationSec = root.long("duration") ?: item.durationSec,
                ),
                videoQualities = qualities,
                audioTracks = audios,
                chapters = chapters,
                hlsManifestUrl = hls,
                headers = streamHeaders(),
            )
        }
        return null
    }

    private fun getJson(url: String): JsonObject? = runCatching {
        httpClient.newCall(Request.Builder().url(url).header("User-Agent", DEFAULT_UA).build()).execute().use { r ->
            if (!r.isSuccessful) null else json.parseToJsonElement(r.body.string()) as? JsonObject
        }
    }.getOrNull()

    private fun streamHeaders(): Map<String, String> = buildMap {
        put("User-Agent", DEFAULT_UA)
        put("Origin", "https://www.youtube.com")
        put("Referer", "https://www.youtube.com/")
        put("Accept", "*/*")
    }

    private fun extractVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return Regex("""(?:v=|/shorts/|youtu\.be/)([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.getOrNull(1)
    }

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
    private fun JsonElement?.asPrim(): JsonPrimitive? = this as? JsonPrimitive
    private fun JsonObject.str(k: String): String? = this[k]?.asPrim()?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(k: String): Int? = this[k]?.asPrim()?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    private fun JsonObject.long(k: String): Long? = this[k]?.asPrim()?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
}

private class OkHttpNewPipeDownloader(
    private val client: OkHttpClient,
    private val authManager: GoogleAuthManager,
) : Downloader() {
    @Throws(IOException::class)
    override fun execute(request: NpRequest): Response {
        val builder = Request.Builder().url(request.url())
        val bodyBytes = request.dataToSend()
        when (request.httpMethod().uppercase()) {
            "POST" -> builder.post((bodyBytes ?: ByteArray(0)).toRequestBody(null))
            "HEAD" -> builder.head()
            else -> builder.get()
        }
        builder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0")
        request.headers().forEach { (k, values) ->
            builder.removeHeader(k)
            values.forEach { v -> builder.addHeader(k, v) }
        }
        val url = request.url()
        if (url.contains("youtube.com") || url.contains("youtubei.googleapis.com")) {
            authManager.activeCookieHeader()?.let { cookie ->
                if (request.headers().keys.none { it.equals("Cookie", ignoreCase = true) }) {
                    builder.header("Cookie", cookie)
                }
            }
        }
        client.newCall(builder.build()).execute().use { resp ->
            val headersMap = resp.headers.toMultimap()
            val bodyStr = resp.body.string()
            return Response(
                resp.code,
                resp.message,
                headersMap,
                bodyStr,
                resp.request.url.toString(),
            )
        }
    }
}
