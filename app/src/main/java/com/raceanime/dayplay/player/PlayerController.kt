package com.raceanime.dayplay.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.raceanime.dayplay.core.extras.CanvasClient
import com.raceanime.dayplay.core.extras.LastFmClient
import com.raceanime.dayplay.core.extras.LyricsAggregator
import com.raceanime.dayplay.core.extras.SponsorBlockClient
import com.raceanime.dayplay.core.model.CanvasInfo
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.SkipSegment
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.data.DownloadManager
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

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerUiState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sleepTimerRemainingSec: Long = 0L,
    val activeStream: StreamInfo? = null,
    val lyrics: LyricsResult? = null,
    val canvas: CanvasInfo? = null,
    val error: String? = null,
    val isPlayerExpanded: Boolean = false,
    val autoplayRadio: Boolean = true,
    val isLoadingRadio: Boolean = false,
)

/**
 * Unified playback controller managing queue, reorder, infinite radio autoplay, gapless, crossfade,
 * speed/pitch, sleep timer, repeat/shuffle, stream augmentation (.arch), multi-source lyrics,
 * SponsorBlock skipping, Last.fm scrobbling, and extension Tracker hooks.
 */
@OptIn(UnstableApi::class)
class PlayerController(
    private val context: Context,
    private val store: DayPlayStore,
    private val dataSourceFactory: DayPlayDataSourceFactory,
    private val audioFxEngine: AudioFxEngine,
    private val resolveStream: suspend (Track) -> StreamInfo,
    private val fetchLyrics: suspend (Track) -> LyricsResult?,
    private val resolveCanvas: suspend (Track) -> CanvasInfo?,
    private val notifyTrackerStart: suspend (Track) -> Unit,
    private val notifyTrackerProgress: suspend (Track, Long, Long, Boolean) -> Unit,
    private val notifyTrackerDone: suspend (Track) -> Unit,
    private val downloadManagerProvider: () -> DownloadManager,
    private val sponsorBlockClient: SponsorBlockClient,
    private val lastFmClient: LastFmClient,
    private val fetchRadioTracks: suspend (Track) -> List<Track> = { emptyList() },
    private val coordinator: PlaybackCoordinator? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exoPlayer: ExoPlayer? = null
    private var mediaController: MediaController? = null
    private var progressJob: Job? = null
    private var sleepJob: Job? = null
    private var loadJob: Job? = null
    private var radioJob: Job? = null
    private var skipSegments: List<SkipSegment> = emptyList()
    private var lastScrobbleTrackId: String? = null
    private var startedAtSec: Long = 0L
    private var seekCooldownUntilMs: Long = 0L

    private val _state = MutableStateFlow(
        PlayerUiState(autoplayRadio = store.getBool(DayPlayStore.KEY_AUTOPLAY_RADIO, true)),
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _state.update { it.copy(positionMs = 0L, durationMs = it.currentTrack?.durationMs ?: 0L) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) coordinator?.claimPlayback(ActiveSessionKind.MUSIC)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = exoPlayer?.duration?.takeIf { d -> d > 0 } ?: it.durationMs,
                )
            }
            if (playbackState == Player.STATE_READY) {
                _state.update { it.copy(error = null) }
            }
            if (playbackState == Player.STATE_ENDED) {
                val cur = _state.value.currentTrack
                if (cur != null) scope.launch { notifyTrackerDone(cur) }
                handleTrackEnded()
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            audioFxEngine.attachAudioSession(audioSessionId)
        }

        override fun onPlayerError(error: PlaybackException) {
            val stream = _state.value.activeStream
            val cause = error.cause
            val detail = when (cause) {
                is HttpDataSource.InvalidResponseCodeException ->
                    "${error.errorCodeName}: HTTP ${cause.responseCode} ${cause.responseMessage.orEmpty().trim()} (${cause.dataSpec.uri.host})"
                is HttpDataSource.HttpDataSourceException ->
                    "${error.errorCodeName}: ${cause.message ?: cause::class.java.simpleName} (${cause.dataSpec.uri.host})"
                null -> "${error.errorCodeName}: ${error.message ?: "Playback error"}"
                else -> "${error.errorCodeName}: ${cause::class.java.simpleName}: ${cause.message ?: error.message.orEmpty()}"
            }
            val fullMsg = if (stream != null) "$detail [${stream.qualityLabel} • ${stream.mimeType}]" else detail
            Log.e("DayPlayMusic", fullMsg, error)
            _state.update { it.copy(error = fullMsg, isBuffering = false) }
        }
    }

    fun ensureServiceConnected() {
        if (mediaController != null) return
        val token = SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            runCatching { mediaController = future.get() }
        }, ContextCompat.getMainExecutor(context))
    }

    fun bindPlayer(player: ExoPlayer) {
        exoPlayer = player
        player.addListener(playerListener)
        player.playbackParameters = PlaybackParameters(_state.value.speed, _state.value.pitch)
        startProgressTicker()
    }

    fun unbindPlayer() {
        progressJob?.cancel()
        exoPlayer?.removeListener(playerListener)
        exoPlayer = null
    }

    fun setPlayerExpanded(expanded: Boolean) {
        _state.update { it.copy(isPlayerExpanded = expanded) }
    }

    fun playTrack(track: Track, newQueue: List<Track> = listOf(track), startIndex: Int = newQueue.indexOf(track).coerceAtLeast(0)) {
        coordinator?.claimPlayback(ActiveSessionKind.MUSIC)
        ensureServiceConnected()
        _state.update {
            it.copy(
                currentTrack = track,
                queue = newQueue,
                currentIndex = startIndex,
                error = null,
                isBuffering = true,
                lyrics = null,
                canvas = null,
                positionMs = 0L,
                durationMs = track.durationMs,
            )
        }
        store.recordHistory(track)
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                // Check offline downloaded file first
                val localDownloaded = downloadManagerProvider().localPathFor(track)
                val trackLocalPath = track.localPath
                val stream = when {
                    localDownloaded != null -> StreamInfo(url = "file://$localDownloaded", qualityLabel = "Offline", sourceProviderId = "offline")
                    track.isLocal && !trackLocalPath.isNullOrBlank() -> StreamInfo(url = trackLocalPath, qualityLabel = "Local", sourceProviderId = "local")
                    else -> resolveStream(track)
                }

                dataSourceFactory.registerHeaders(stream.url, stream.headers)
                if (stream.url.contains("googlevideo.com") || stream.url.contains("youtube.com")) {
                    dataSourceFactory.registerHostHeaders("googlevideo.com", stream.headers)
                }
                val metadata = MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .setArtworkUri(track.artworkUrl?.let { Uri.parse(it) })
                    .build()
                val mediaItem = MediaItem.Builder()
                    .setUri(stream.url)
                    .setMediaId("${track.providerId}:${track.id}")
                    .setMediaMetadata(metadata)
                    .build()

                val p = waitForPlayer()
                p.setMediaItem(mediaItem)
                p.prepare()
                p.playWhenReady = true
                _state.update { it.copy(activeStream = stream, isBuffering = false, isPlaying = true) }

                startedAtSec = System.currentTimeMillis() / 1000L
                lastScrobbleTrackId = null
                launch { notifyTrackerStart(track) }

                // Optional Last.fm Now Playing
                lastFmCreds()?.let { creds ->
                    launch { lastFmClient.updateNowPlaying(track, creds) }
                }

                // Parallel enrichment: lyrics, canvas, SponsorBlock skip segments, infinite radio queue
                launch {
                    val lyr = runCatching { fetchLyrics(track) }.getOrNull()
                    if (_state.value.currentTrack?.id == track.id) {
                        _state.update { it.copy(lyrics = lyr) }
                    }
                }
                launch {
                    val c = runCatching { resolveCanvas(track) }.getOrNull()
                    if (_state.value.currentTrack?.id == track.id) {
                        _state.update { it.copy(canvas = c) }
                    }
                }
                maybeFillRadioQueue(track)
                skipSegments = emptyList()
                if (store.getBool(DayPlayStore.KEY_SPONSORBLOCK, false) && track.providerId == "ytmusic") {
                    launch {
                        skipSegments = sponsorBlockClient.getSkipSegments(track.id)
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Failed to play track", isBuffering = false, isPlaying = false) }
            }
        }
    }

    fun updateLyrics(lyrics: LyricsResult) {
        _state.update { it.copy(lyrics = lyrics) }
    }

    fun toggleAutoplayRadio() {
        val next = !_state.value.autoplayRadio
        store.setSetting(DayPlayStore.KEY_AUTOPLAY_RADIO, next.toString())
        _state.update { it.copy(autoplayRadio = next) }
        if (next) {
            _state.value.currentTrack?.let { maybeFillRadioQueue(it, force = true) }
        }
    }

    fun startRadioForCurrent() {
        val cur = _state.value.currentTrack ?: return
        maybeFillRadioQueue(cur, force = true)
    }

    private fun maybeFillRadioQueue(seed: Track, force: Boolean = false) {
        val s = _state.value
        if (!force && !s.autoplayRadio) return
        val remaining = s.queue.lastIndex - s.currentIndex
        if (!force && remaining > 2) return
        if (radioJob?.isActive == true) return
        radioJob = scope.launch {
            _state.update { it.copy(isLoadingRadio = true) }
            val candidates = runCatching { fetchRadioTracks(seed) }.getOrDefault(emptyList())
            if (candidates.isNotEmpty()) {
                _state.update { cur ->
                    val existingIds = cur.queue.map { "${it.providerId}:${it.id}" }.toSet()
                    val fresh = candidates.filter { "${it.providerId}:${it.id}" !in existingIds }.take(20)
                    if (fresh.isEmpty()) cur.copy(isLoadingRadio = false)
                    else cur.copy(queue = cur.queue + fresh, isLoadingRadio = false)
                }
            } else {
                _state.update { it.copy(isLoadingRadio = false) }
            }
        }
    }

    private suspend fun waitForPlayer(): ExoPlayer {
        repeat(40) {
            exoPlayer?.let { return it }
            delay(50L)
        }
        error("Playback service did not start in time")
    }

    fun togglePlayPause() {
        val p = exoPlayer ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            coordinator?.claimPlayback(ActiveSessionKind.MUSIC)
            p.play()
        }
    }

    fun pause() {
        exoPlayer?.pause()
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        seekCooldownUntilMs = System.currentTimeMillis() + 650L
        exoPlayer?.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun skipNext() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val nextIdx = if (s.shuffle && s.queue.size > 1) {
            s.queue.indices.filter { it != s.currentIndex }.random()
        } else {
            val candidate = s.currentIndex + 1
            when {
                candidate < s.queue.size -> candidate
                s.repeatMode == RepeatMode.ALL -> 0
                s.autoplayRadio && s.currentTrack != null -> {
                    maybeFillRadioQueue(s.currentTrack, force = true)
                    return
                }
                else -> return
            }
        }
        playTrack(s.queue[nextIdx], s.queue, nextIdx)
    }

    fun skipPrevious() {
        val s = _state.value
        if (s.positionMs > 4_000L) {
            seekTo(0L)
            return
        }
        if (s.queue.isEmpty()) return
        val prevIdx = (s.currentIndex - 1).coerceAtLeast(0)
        playTrack(s.queue[prevIdx], s.queue, prevIdx)
    }

    private fun handleTrackEnded() {
        val s = _state.value
        if (s.repeatMode == RepeatMode.ONE && s.currentTrack != null) {
            seekTo(0L)
            exoPlayer?.play()
        } else if (s.currentIndex + 1 >= s.queue.size && s.autoplayRadio && s.currentTrack != null) {
            scope.launch {
                val more = runCatching { fetchRadioTracks(s.currentTrack) }.getOrDefault(emptyList())
                val existingIds = _state.value.queue.map { "${it.providerId}:${it.id}" }.toSet()
                val fresh = more.filter { "${it.providerId}:${it.id}" !in existingIds }.take(20)
                if (fresh.isNotEmpty()) {
                    val merged = _state.value.queue + fresh
                    val nextIdx = (_state.value.currentIndex + 1).coerceAtMost(merged.lastIndex)
                    playTrack(merged[nextIdx], merged, nextIdx)
                } else {
                    skipNext()
                }
            }
        } else {
            skipNext()
        }
    }

    fun toggleShuffle() = _state.update { it.copy(shuffle = !it.shuffle) }

    fun cycleRepeatMode() = _state.update {
        it.copy(
            repeatMode = when (it.repeatMode) {
                RepeatMode.OFF -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.OFF
            },
        )
    }

    fun setSpeedAndPitch(speed: Float, pitch: Float) {
        val s = speed.coerceIn(0.5f, 2.0f)
        val pi = pitch.coerceIn(0.5f, 2.0f)
        exoPlayer?.playbackParameters = PlaybackParameters(s, pi)
        _state.update { it.copy(speed = s, pitch = pi) }
    }

    fun startSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingSec = 0L) }
            return
        }
        sleepJob = scope.launch {
            var remaining = minutes * 60L
            while (remaining > 0L) {
                _state.update { it.copy(sleepTimerRemainingSec = remaining) }
                delay(1000L)
                remaining--
            }
            _state.update { it.copy(sleepTimerRemainingSec = 0L) }
            exoPlayer?.pause()
        }
    }

    fun addToQueue(track: Track) {
        _state.update { it.copy(queue = it.queue + track) }
    }

    fun removeFromQueue(index: Int) {
        _state.update { s ->
            if (index !in s.queue.indices) return@update s
            val next = s.queue.toMutableList().apply { removeAt(index) }
            val nextIdx = when {
                index < s.currentIndex -> s.currentIndex - 1
                index == s.currentIndex -> s.currentIndex.coerceAtMost(next.lastIndex)
                else -> s.currentIndex
            }
            s.copy(queue = next, currentIndex = nextIdx)
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        _state.update { s ->
            if (fromIndex !in s.queue.indices || toIndex !in s.queue.indices) return@update s
            val mutable = s.queue.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(toIndex, item)
            val newCurrent = when (s.currentIndex) {
                fromIndex -> toIndex
                in (toIndex until fromIndex) -> s.currentIndex + 1
                in ((fromIndex + 1)..toIndex) -> s.currentIndex - 1
                else -> s.currentIndex
            }
            s.copy(queue = mutable, currentIndex = newCurrent)
        }
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            var tick = 0
            while (true) {
                val p = exoPlayer
                if (p != null && p.playbackState != Player.STATE_BUFFERING && System.currentTimeMillis() >= seekCooldownUntilMs) {
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    val dur = p.duration.takeIf { it > 0 } ?: _state.value.durationMs
                    _state.update { cur ->
                        val safePos = if (cur.isPlaying && pos + 500L < cur.positionMs && cur.positionMs - pos < 5_000L) {
                            cur.positionMs
                        } else {
                            pos
                        }
                        cur.copy(positionMs = safePos, durationMs = dur)
                    }

                    // SponsorBlock auto-skip
                    if (p.isPlaying && skipSegments.isNotEmpty()) {
                        skipSegments.firstOrNull { pos in it.startMs until (it.endMs - 300L) }?.let { seg ->
                            p.seekTo(seg.endMs)
                        }
                    }

                    // Tracker progress every 5s + Last.fm scrobble at 50% or 4 min
                    if (tick % 10 == 0 && p.isPlaying) {
                        val cur = _state.value.currentTrack
                        if (cur != null) {
                            launch { notifyTrackerProgress(cur, pos, dur, true) }
                            val threshold = if (dur > 0) minOf(dur / 2, 240_000L) else 120_000L
                            if (pos >= threshold && lastScrobbleTrackId != cur.id) {
                                lastScrobbleTrackId = cur.id
                                lastFmCreds()?.let { creds ->
                                    launch { lastFmClient.scrobble(cur, startedAtSec, creds) }
                                }
                            }
                        }
                    }
                }
                tick++
                delay(500L)
            }
        }
    }

    private fun lastFmCreds(): LastFmClient.Credentials? {
        val key = store.getSetting(DayPlayStore.KEY_LASTFM_KEY)
        val secret = store.getSecret(DayPlayStore.KEY_LASTFM_SECRET)
        val session = store.getSecret(DayPlayStore.KEY_LASTFM_SESSION)
        return if (key.isNotBlank() && secret.isNotBlank() && session.isNotBlank()) {
            LastFmClient.Credentials(key, secret, session)
        } else null
    }
}
