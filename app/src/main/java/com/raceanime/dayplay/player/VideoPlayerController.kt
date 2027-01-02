package com.raceanime.dayplay.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.raceanime.dayplay.core.extras.SponsorBlockClient
import com.raceanime.dayplay.core.model.CaptionCue
import com.raceanime.dayplay.core.model.CaptionStyle
import com.raceanime.dayplay.core.model.SkipSegment
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.model.VideoAdjustments
import com.raceanime.dayplay.core.model.VideoAudioTrack
import com.raceanime.dayplay.core.model.VideoCaptionTrack
import com.raceanime.dayplay.core.model.VideoComment
import com.raceanime.dayplay.core.model.VideoItem
import com.raceanime.dayplay.core.model.VideoPlaybackInfo
import com.raceanime.dayplay.core.model.VideoQualityOption
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.providers.video.YouTubeVideoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VideoPlayerState(
    val currentVideo: VideoItem? = null,
    val displayTitle: String = "",
    val playbackInfo: VideoPlaybackInfo? = null,
    val selectedQuality: VideoQualityOption? = null,
    val selectedAudio: VideoAudioTrack? = null,
    val selectedCaption: VideoCaptionTrack? = null,
    val captionCues: List<CaptionCue> = emptyList(),
    val captionStyle: CaptionStyle = CaptionStyle(),
    val adjustments: VideoAdjustments = VideoAdjustments(),
    val comments: List<VideoComment> = emptyList(),
    val skipSegments: List<SkipSegment> = emptyList(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val activeFormatLabel: String? = null,
    val totalCommentCount: Long? = null,
    val isFullscreen: Boolean = false,
    val isLocked: Boolean = false,
    val loopEnabled: Boolean = false,
    val autoplayNext: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val error: String? = null,
    val isPlayerOpen: Boolean = false,
    val isMinimized: Boolean = false,
)

/**
 * Dedicated Media3 ExoPlayer controller for Video mode supporting:
 *  - Synced DASH/HLS playback, muxed single-file MP4, and MergingMediaSource(true, true)
 *  - Single-owner coordination via PlaybackCoordinator (zero audio leaks across Music/Video/Shorts)
 *  - First-frame tracking, synchronous transition resets, and monotonic progress ticker
 *  - Automatic fallback across DASH -> HLS -> muxed progressive -> adaptive qualities
 *  - Detailed PlaybackException diagnostics (errorCodeName, HTTP status, host, MIME type)
 *  - Surviving CC caption overlay cues across quality switches
 *  - SponsorBlock segment skipping & DeArrow clean titles
 *  - Speed/pitch, loop, autoplay, GPU ColorMatrix adjustment presets
 *  - One-tap handoff to Music mode (`playAsMusic`)
 */
@OptIn(UnstableApi::class)
class VideoPlayerController(
    private val context: Context,
    private val store: DayPlayStore,
    private val dataSourceFactory: DayPlayDataSourceFactory,
    private val videoProvider: YouTubeVideoProvider,
    private val sponsorBlockClient: SponsorBlockClient,
    private val musicPlayer: PlayerController,
    private val coordinator: PlaybackCoordinator? = null,
) {
    private companion object {
        const val TAG = "DayPlayVideo"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var exoPlayer: ExoPlayer? = null
        private set
    private var progressJob: Job? = null
    private var loadJob: Job? = null
    private var seekCooldownUntilMs: Long = 0L
    private val attemptedFallbackKeys = mutableSetOf<String>()

    private val _state = MutableStateFlow(VideoPlayerState())
    val state: StateFlow<VideoPlayerState> = _state.asStateFlow()

    fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 50_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000,
            )
            .build()
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        _state.update { it.copy(positionMs = 0L, durationMs = it.currentVideo?.durationSec?.times(1000L) ?: 0L, firstFrameRendered = false) }
                    }

                    override fun onRenderedFirstFrame() {
                        _state.update { it.copy(firstFrameRendered = true, isBuffering = false) }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _state.update { it.copy(isPlaying = isPlaying) }
                        if (isPlaying) coordinator?.claimPlayback(ActiveSessionKind.VIDEO)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        _state.update {
                            it.copy(
                                isBuffering = playbackState == Player.STATE_BUFFERING,
                                durationMs = duration.takeIf { d -> d > 0 } ?: it.durationMs,
                            )
                        }
                        if (playbackState == Player.STATE_READY) {
                            _state.update { it.copy(error = null) }
                        }
                        if (playbackState == Player.STATE_ENDED) {
                            val s = _state.value
                            if (s.loopEnabled) {
                                seekTo(0L); play()
                            } else if (s.autoplayNext) {
                                val nextRel = s.playbackInfo?.relatedVideos
                                    ?.firstOrNull { it.id != s.currentVideo?.id }
                                if (nextRel != null) openVideo(nextRel)
                            }
                        }
                    }

                    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                        if (videoSize.height > 0) {
                            val fmt = videoFormat
                            val fps = fmt?.frameRate?.takeIf { it > 1f }?.toInt()
                            val label = formatQualityOnce(videoSize.height, fps)
                            _state.update { it.copy(activeFormatLabel = label) }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val detail = describePlaybackError(error)
                        Log.e(TAG, "Playback error: $detail", error)
                        if (tryNextFallback()) {
                            return
                        }
                        _state.update { it.copy(error = detail, isBuffering = false) }
                    }
                })
            }
        exoPlayer = p
        startProgressTicker()
        return p
    }

    private fun formatQualityOnce(height: Int, fps: Int?): String {
        val base = "${height}p"
        return if (fps != null && fps >= 50) "${base}${fps}" else base
    }

    private fun describePlaybackError(error: PlaybackException): String {
        val s = _state.value
        val q = s.selectedQuality
        val a = s.selectedAudio
        val cause = error.cause
        val httpDetail = when (cause) {
            is HttpDataSource.InvalidResponseCodeException -> {
                val host = runCatching { cause.dataSpec.uri.host }.getOrNull().orEmpty()
                "HTTP ${cause.responseCode} ${cause.responseMessage.orEmpty().trim()} ($host)"
            }
            is HttpDataSource.HttpDataSourceException -> {
                val host = runCatching { cause.dataSpec.uri.host }.getOrNull().orEmpty()
                "${cause::class.java.simpleName}: ${cause.message ?: "network error"} ($host)"
            }
            null -> ""
            else -> "${cause::class.java.simpleName}: ${cause.message.orEmpty()}"
        }
        return buildString {
            append("${error.errorCodeName}")
            if (httpDetail.isNotBlank()) append(" — $httpDetail")
            else if (!error.message.isNullOrBlank()) append(" — ${error.message}")
            if (q != null) append("\nStream: ${q.label} (${q.mimeType})")
            if (a != null && q?.id?.startsWith("muxed_") != true) append(" + Audio: ${a.label} (${a.mimeType})")
        }
    }

    private fun tryNextFallback(): Boolean {
        val s = _state.value
        val info = s.playbackInfo ?: return false
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: s.positionMs

        // 1. Try DASH MPD manifest (synced adaptive)
        val dash = info.dashMpdUrl
        if (!dash.isNullOrBlank() && "dash" !in attemptedFallbackKeys) {
            Log.w(TAG, "Falling back to DASH MPD manifest")
            attemptedFallbackKeys += "dash"
            _state.update { it.copy(selectedQuality = null, isBuffering = true) }
            loadDash(info, dash, pos)
            return true
        }

        // 2. Try HLS manifest (synced adaptive)
        val hls = info.hlsManifestUrl
        if (!hls.isNullOrBlank() && "hls" !in attemptedFallbackKeys) {
            Log.w(TAG, "Falling back to HLS manifest")
            attemptedFallbackKeys += "hls"
            _state.update { it.copy(selectedQuality = null, isBuffering = true) }
            loadMergedStreams(info, null, null, pos)
            return true
        }

        // 3. Try progressive muxed format (single video+audio URL, guaranteed A/V sync)
        val nextMuxed = info.videoQualities.firstOrNull { q ->
            q.id.startsWith("muxed_") && q.id !in attemptedFallbackKeys
        }
        if (nextMuxed != null) {
            Log.w(TAG, "Falling back to muxed progressive stream: ${nextMuxed.label}")
            _state.update { it.copy(selectedQuality = nextMuxed, isBuffering = true) }
            loadMergedStreams(info, nextMuxed, null, pos)
            return true
        }

        // 4. Try another adaptive quality (preferring H.264 / lower resolution)
        val nextAdaptive = info.videoQualities.firstOrNull { q ->
            !q.id.startsWith("muxed_") && q.id !in attemptedFallbackKeys
        }
        if (nextAdaptive != null) {
            Log.w(TAG, "Falling back to adaptive stream: ${nextAdaptive.label} (${nextAdaptive.mimeType})")
            _state.update { it.copy(selectedQuality = nextAdaptive, isBuffering = true) }
            loadMergedStreams(info, nextAdaptive, s.selectedAudio, pos)
            return true
        }

        return false
    }

    fun openVideo(item: VideoItem) {
        coordinator?.claimPlayback(ActiveSessionKind.VIDEO)
        musicPlayer.pause()
        attemptedFallbackKeys.clear()
        _state.update {
            it.copy(
                currentVideo = item,
                displayTitle = item.title,
                isPlayerOpen = true,
                isMinimized = false,
                isBuffering = true,
                firstFrameRendered = false,
                activeFormatLabel = null,
                totalCommentCount = null,
                error = null,
                captionCues = emptyList(),
                comments = emptyList(),
                skipSegments = emptyList(),
                positionMs = 0L,
                durationMs = item.durationSec * 1000L,
            )
        }
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val rawInfo = videoProvider.loadPlaybackInfo(item)
                val info = rawInfo.copy(
                    relatedVideos = rawInfo.relatedVideos.filterNot { it.id == item.id },
                )
                _state.update { it.copy(totalCommentCount = info.commentCount) }
                val preferredMuxed = info.videoQualities.firstOrNull { it.id.startsWith("muxed_") && it.height >= 720 }
                    ?: info.videoQualities.firstOrNull { it.id.startsWith("muxed_") }
                val preferredAdaptive = info.videoQualities.firstOrNull { !it.id.startsWith("muxed_") && it.height <= 720 }
                    ?: info.videoQualities.firstOrNull { !it.id.startsWith("muxed_") && it.height <= 1080 }
                    ?: info.videoQualities.firstOrNull()
                val a = info.audioTracks.firstOrNull { it.isOriginal } ?: info.audioTracks.firstOrNull()
                // Prefer DASH/HLS for guaranteed A/V sync; else muxed 720p+ if present; else adaptive <=720p (less throttling!)
                when {
                    !info.dashMpdUrl.isNullOrBlank() -> {
                        _state.update {
                            it.copy(
                                currentVideo = info.item,
                                playbackInfo = info,
                                selectedQuality = preferredAdaptive ?: preferredMuxed,
                                selectedAudio = a,
                                durationMs = info.item.durationSec * 1000L,
                            )
                        }
                        loadDash(info, info.dashMpdUrl!!, 0L)
                    }
                    !info.hlsManifestUrl.isNullOrBlank() -> {
                        _state.update {
                            it.copy(
                                currentVideo = info.item,
                                playbackInfo = info,
                                selectedQuality = preferredAdaptive ?: preferredMuxed,
                                selectedAudio = a,
                                durationMs = info.item.durationSec * 1000L,
                            )
                        }
                        loadMergedStreams(info, null, null, 0L)
                    }
                    preferredMuxed != null -> {
                        _state.update {
                            it.copy(
                                currentVideo = info.item,
                                playbackInfo = info,
                                selectedQuality = preferredMuxed,
                                selectedAudio = a,
                                durationMs = info.item.durationSec * 1000L,
                            )
                        }
                        loadMergedStreams(info, preferredMuxed, null, 0L)
                    }
                    else -> {
                        _state.update {
                            it.copy(
                                currentVideo = info.item,
                                playbackInfo = info,
                                selectedQuality = preferredAdaptive,
                                selectedAudio = a,
                                durationMs = info.item.durationSec * 1000L,
                            )
                        }
                        loadMergedStreams(info, preferredAdaptive, a, 0L)
                    }
                }

                // DeArrow clean title
                if (store.getBool(DayPlayStore.KEY_DEARROW, false)) {
                    launch {
                        runCatching { sponsorBlockClient.getDeArrowTitle(item.id) }.getOrNull()?.let { clean ->
                            if (_state.value.currentVideo?.id == item.id) {
                                _state.update { it.copy(displayTitle = clean) }
                            }
                        }
                    }
                }
                // SponsorBlock segments
                if (store.getBool(DayPlayStore.KEY_SPONSORBLOCK, true)) {
                    launch {
                        val segs = runCatching { sponsorBlockClient.getSkipSegments(item.id) }.getOrDefault(emptyList())
                        if (_state.value.currentVideo?.id == item.id) {
                            _state.update { it.copy(skipSegments = segs) }
                        }
                    }
                }
                // Comments (+ server total count)
                launch {
                    val (comments, totalCount) = runCatching { videoProvider.loadCommentsWithCount(item.id) }
                        .getOrDefault(emptyList<VideoComment>() to null)
                    if (_state.value.currentVideo?.id == item.id) {
                        _state.update {
                            it.copy(
                                comments = comments,
                                totalCommentCount = totalCount ?: it.totalCommentCount,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed loading video playback info for ${item.id}", e)
                _state.update { it.copy(error = e.message ?: e::class.java.simpleName, isBuffering = false) }
            }
        }
    }

    fun selectQuality(q: VideoQualityOption) {
        val info = _state.value.playbackInfo ?: return
        val pos = exoPlayer?.currentPosition ?: 0L
        attemptedFallbackKeys.clear()
        _state.update { it.copy(selectedQuality = q, error = null) }
        // Captions survive quality switches automatically because cues live in VideoPlayerState!
        loadMergedStreams(info, q, if (q.id.startsWith("muxed_")) null else _state.value.selectedAudio, startPosMs = pos)
    }

    fun selectAudio(a: VideoAudioTrack) {
        val info = _state.value.playbackInfo ?: return
        val pos = exoPlayer?.currentPosition ?: 0L
        _state.update { it.copy(selectedAudio = a, error = null) }
        loadMergedStreams(info, _state.value.selectedQuality, a, startPosMs = pos)
    }

    fun selectCaption(track: VideoCaptionTrack?) {
        _state.update { it.copy(selectedCaption = track, captionCues = emptyList()) }
        if (track == null) return
        scope.launch {
            val cues = runCatching { videoProvider.fetchCaptions(track) }.getOrDefault(emptyList())
            if (_state.value.selectedCaption?.id == track.id) {
                _state.update { it.copy(captionCues = cues) }
            }
        }
    }

    fun updateCaptionStyle(style: CaptionStyle) {
        _state.update { it.copy(captionStyle = style) }
    }

    fun updateAdjustments(adj: VideoAdjustments) {
        _state.update { it.copy(adjustments = adj) }
    }

    private fun loadDash(
        info: VideoPlaybackInfo,
        dashUrl: String,
        startPosMs: Long,
    ) {
        val p = ensurePlayer()
        attemptedFallbackKeys += "dash"
        dataSourceFactory.registerHostHeaders("googlevideo.com", info.headers)
        dataSourceFactory.registerHostHeaders("youtube.com", info.headers)
        dataSourceFactory.registerHeaders(dashUrl, info.headers)
        val dashSrc = DashMediaSource.Factory(dataSourceFactory).createMediaSource(MediaItem.fromUri(dashUrl))
        p.setMediaSource(dashSrc, startPosMs)
        p.playbackParameters = PlaybackParameters(_state.value.speed, _state.value.pitch)
        p.prepare()
        p.playWhenReady = true
    }

    private fun loadMergedStreams(
        info: VideoPlaybackInfo,
        quality: VideoQualityOption?,
        audio: VideoAudioTrack?,
        startPosMs: Long,
    ) {
        val p = ensurePlayer()
        // Register host-level headers so CDN 302 redirects & HLS segments always keep matching headers.
        dataSourceFactory.registerHostHeaders("googlevideo.com", info.headers)
        dataSourceFactory.registerHostHeaders("youtube.com", info.headers)

        val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory)
        val hlsUrl = info.hlsManifestUrl
        when {
            quality != null && !quality.id.startsWith("muxed_") && audio != null -> {
                attemptedFallbackKeys += quality.id
                dataSourceFactory.registerHeaders(quality.url, info.headers)
                dataSourceFactory.registerHeaders(audio.url, info.headers)
                val videoSrc = progressiveFactory.createMediaSource(MediaItem.fromUri(quality.url))
                val audioSrc = progressiveFactory.createMediaSource(MediaItem.fromUri(audio.url))
                // adjustPeriodTimeOffsets=true & clipDurations=true keep separate adaptive tracks aligned!
                p.setMediaSource(MergingMediaSource(true, true, videoSrc, audioSrc), startPosMs)
            }
            quality != null -> {
                attemptedFallbackKeys += quality.id
                dataSourceFactory.registerHeaders(quality.url, info.headers)
                val videoSrc = progressiveFactory.createMediaSource(MediaItem.fromUri(quality.url))
                p.setMediaSource(videoSrc, startPosMs)
            }
            !hlsUrl.isNullOrBlank() -> {
                attemptedFallbackKeys += "hls"
                dataSourceFactory.registerHeaders(hlsUrl, info.headers)
                val hlsSrc = HlsMediaSource.Factory(dataSourceFactory).createMediaSource(MediaItem.fromUri(hlsUrl))
                p.setMediaSource(hlsSrc, startPosMs)
            }
            else -> {
                _state.update { it.copy(error = "No playable video/audio formats returned", isBuffering = false) }
                return
            }
        }
        p.playbackParameters = PlaybackParameters(_state.value.speed, _state.value.pitch)
        p.prepare()
        p.playWhenReady = true
    }

    fun togglePlayPause() {
        val p = exoPlayer ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            coordinator?.claimPlayback(ActiveSessionKind.VIDEO)
            p.play()
        }
    }

    fun pauseOnly() {
        exoPlayer?.pause()
    }

    fun seekTo(ms: Long) {
        val clamped = ms.coerceAtLeast(0L)
        seekCooldownUntilMs = System.currentTimeMillis() + 650L
        exoPlayer?.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun setSpeedAndPitch(speed: Float, pitch: Float = _state.value.pitch) {
        val s = speed.coerceIn(0.25f, 4.0f)
        val pi = pitch.coerceIn(0.5f, 2.0f)
        exoPlayer?.playbackParameters = PlaybackParameters(s, pi)
        _state.update { it.copy(speed = s, pitch = pi) }
    }

    fun toggleFullscreen() = _state.update { it.copy(isFullscreen = !it.isFullscreen) }
    fun toggleLock() = _state.update { it.copy(isLocked = !it.isLocked) }
    fun toggleLoop() = _state.update { it.copy(loopEnabled = !it.loopEnabled) }
    fun toggleAutoplay() = _state.update { it.copy(autoplayNext = !it.autoplayNext) }

    fun minimizePlayer() {
        // Keep exoPlayer playing smoothly inside the floating mini-player bar!
        _state.update { it.copy(isPlayerOpen = false, isMinimized = true, isFullscreen = false) }
    }

    fun expandPlayer() {
        if (_state.value.currentVideo != null) {
            _state.update { it.copy(isPlayerOpen = true, isMinimized = false) }
        }
    }

    fun closePlayer() {
        loadJob?.cancel()
        exoPlayer?.pause()
        exoPlayer?.clearMediaItems()
        coordinator?.releaseIfOwner(ActiveSessionKind.VIDEO)
        _state.update {
            it.copy(
                isPlayerOpen = false,
                isMinimized = false,
                isFullscreen = false,
                currentVideo = null,
                isPlaying = false,
                firstFrameRendered = false,
                positionMs = 0L,
                durationMs = 0L,
            )
        }
    }

    /**
     * One-tap handoff to continue the current video in Day Play's background Music player.
     */
    fun playAsMusic() {
        val v = _state.value.currentVideo ?: return
        val audio = _state.value.selectedAudio
        val fallbackUrl = audio?.url ?: _state.value.playbackInfo?.hlsManifestUrl
        val pos = exoPlayer?.currentPosition ?: 0L
        exoPlayer?.pause()
        _state.update { it.copy(isPlayerOpen = false, isMinimized = false, isFullscreen = false) }
        val track = Track(
            id = v.id,
            providerId = "ytmusic",
            title = _state.value.displayTitle.ifBlank { v.title },
            artist = v.channelName,
            durationMs = v.durationSec * 1000L,
            artworkUrl = v.thumbnailUrl,
            streamUrl = fallbackUrl,
            isVideo = true,
        )
        musicPlayer.playTrack(track)
        if (pos > 0L) musicPlayer.seekTo(pos)
        musicPlayer.setPlayerExpanded(true)
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (true) {
                val p = exoPlayer
                val st = _state.value
                if (p != null && (st.isPlayerOpen || st.isMinimized) &&
                    p.playbackState != Player.STATE_BUFFERING &&
                    System.currentTimeMillis() >= seekCooldownUntilMs
                ) {
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    val dur = p.duration.takeIf { it > 0 } ?: st.durationMs
                    _state.update { cur ->
                        val safePos = if (cur.isPlaying && pos + 500L < cur.positionMs && cur.positionMs - pos < 5_000L) {
                            cur.positionMs
                        } else {
                            pos
                        }
                        cur.copy(positionMs = safePos, durationMs = dur)
                    }
                    if (p.isPlaying && store.getBool(DayPlayStore.KEY_SPONSORBLOCK, true)) {
                        _state.value.skipSegments.firstOrNull { pos in it.startMs until (it.endMs - 300L) }?.let { seg ->
                            seekTo(seg.endMs)
                        }
                    }
                }
                delay(400L)
            }
        }
    }

    fun release() {
        progressJob?.cancel()
        exoPlayer?.release()
        exoPlayer = null
    }
}
