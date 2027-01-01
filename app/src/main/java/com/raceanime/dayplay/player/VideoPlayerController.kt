package com.raceanime.dayplay.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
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
)

/**
 * Dedicated Media3 ExoPlayer controller for Video mode supporting:
 *  - MergingMediaSource for up to 4K60 video + separate original/dubbed audio tracks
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var exoPlayer: ExoPlayer? = null
        private set
    private var progressJob: Job? = null
    private var loadJob: Job? = null

    private val _state = MutableStateFlow(VideoPlayerState())
    val state: StateFlow<VideoPlayerState> = _state.asStateFlow()

    fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val p = ExoPlayer.Builder(context)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _state.update { it.copy(isPlaying = isPlaying) }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        _state.update {
                            it.copy(
                                isBuffering = playbackState == Player.STATE_BUFFERING,
                                durationMs = duration.takeIf { d -> d > 0 } ?: it.durationMs,
                            )
                        }
                        if (playbackState == Player.STATE_ENDED) {
                            val s = _state.value
                            if (s.loopEnabled) {
                                seekTo(0L); play()
                            } else if (s.autoplayNext && !s.playbackInfo?.relatedVideos.isNullOrEmpty()) {
                                openVideo(s.playbackInfo!!.relatedVideos.first())
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        _state.update { it.copy(error = error.message ?: "Video playback error", isBuffering = false) }
                    }
                })
            }
        exoPlayer = p
        startProgressTicker()
        return p
    }

    fun openVideo(item: VideoItem) {
        _state.update {
            it.copy(
                currentVideo = item,
                displayTitle = item.title,
                isPlayerOpen = true,
                isBuffering = true,
                error = null,
                captionCues = emptyList(),
                comments = emptyList(),
                skipSegments = emptyList(),
                positionMs = 0L,
            )
        }
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val info = videoProvider.loadPlaybackInfo(item)
                val q = info.videoQualities.firstOrNull { it.height <= 1080 } ?: info.videoQualities.firstOrNull()
                val a = info.audioTracks.firstOrNull { it.isOriginal } ?: info.audioTracks.firstOrNull()
                _state.update {
                    it.copy(
                        currentVideo = info.item,
                        playbackInfo = info,
                        selectedQuality = q,
                        selectedAudio = a,
                        durationMs = info.item.durationSec * 1000L,
                    )
                }
                loadMergedStreams(info, q, a, startPosMs = 0L)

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
                // Comments
                launch {
                    val comments = runCatching { videoProvider.loadComments(item.id) }.getOrDefault(emptyList())
                    if (_state.value.currentVideo?.id == item.id) {
                        _state.update { it.copy(comments = comments) }
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Failed to load video", isBuffering = false) }
            }
        }
    }

    fun selectQuality(q: VideoQualityOption) {
        val info = _state.value.playbackInfo ?: return
        val pos = exoPlayer?.currentPosition ?: 0L
        _state.update { it.copy(selectedQuality = q) }
        // Captions survive quality switches automatically because cues live in VideoPlayerState!
        loadMergedStreams(info, q, _state.value.selectedAudio, startPosMs = pos)
    }

    fun selectAudio(a: VideoAudioTrack) {
        val info = _state.value.playbackInfo ?: return
        val pos = exoPlayer?.currentPosition ?: 0L
        _state.update { it.copy(selectedAudio = a) }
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

    private fun loadMergedStreams(
        info: VideoPlaybackInfo,
        quality: VideoQualityOption?,
        audio: VideoAudioTrack?,
        startPosMs: Long,
    ) {
        val p = ensurePlayer()
        val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory)
        val hlsUrl = info.hlsManifestUrl
        if (quality != null && audio != null) {
            dataSourceFactory.registerHeaders(quality.url, info.headers)
            dataSourceFactory.registerHeaders(audio.url, info.headers)
            val videoSrc = progressiveFactory.createMediaSource(MediaItem.fromUri(quality.url))
            val audioSrc = progressiveFactory.createMediaSource(MediaItem.fromUri(audio.url))
            p.setMediaSource(MergingMediaSource(videoSrc, audioSrc), startPosMs)
        } else if (quality != null) {
            dataSourceFactory.registerHeaders(quality.url, info.headers)
            val videoSrc = progressiveFactory.createMediaSource(MediaItem.fromUri(quality.url))
            p.setMediaSource(videoSrc, startPosMs)
        } else if (hlsUrl != null) {
            dataSourceFactory.registerHeaders(hlsUrl, info.headers)
            p.setMediaItem(MediaItem.fromUri(hlsUrl), startPosMs)
        } else {
            _state.update { it.copy(error = "No playable video/audio formats returned", isBuffering = false) }
            return
        }
        p.playbackParameters = PlaybackParameters(_state.value.speed, _state.value.pitch)
        p.prepare()
        p.playWhenReady = true
    }

    fun togglePlayPause() {
        val p = exoPlayer ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    fun seekTo(ms: Long) {
        exoPlayer?.seekTo(ms.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = ms.coerceAtLeast(0L)) }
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

    fun closePlayer() {
        exoPlayer?.pause()
        _state.update { it.copy(isPlayerOpen = false, isFullscreen = false) }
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
        _state.update { it.copy(isPlayerOpen = false, isFullscreen = false) }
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
                if (p != null && _state.value.isPlayerOpen) {
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    val dur = p.duration.takeIf { it > 0 } ?: _state.value.durationMs
                    _state.update { it.copy(positionMs = pos, durationMs = dur) }
                    if (p.isPlaying && store.getBool(DayPlayStore.KEY_SPONSORBLOCK, true)) {
                        _state.value.skipSegments.firstOrNull { pos in it.startMs until (it.endMs - 300L) }?.let { seg ->
                            p.seekTo(seg.endMs)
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
