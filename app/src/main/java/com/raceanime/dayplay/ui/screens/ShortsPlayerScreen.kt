package com.raceanime.dayplay.ui.screens

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.model.VideoItem
import com.raceanime.dayplay.ui.theme.DayPlayColors

/**
 * Horizontal 9:16 portrait shelf for YouTube Shorts on Home / Subscriptions.
 */
@Composable
fun ShortsShelfSection(
    shorts: List<VideoItem>,
    onOpenShort: (Int) -> Unit,
) {
    if (shorts.isEmpty()) return
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE11D48).copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Whatshot, contentDescription = null, tint = Color(0xFFFB7185), modifier = Modifier.size(17.dp))
            }
            Text(
                "Shorts",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                "${shorts.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(shorts, key = { idx, item -> "short_${item.id}_$idx" }) { idx, item ->
                Box(
                    modifier = Modifier
                        .width(142.dp)
                        .aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(DayPlayColors.SurfaceHigh)
                        .clickable { onOpenShort(idx) },
                ) {
                    if (!item.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = item.thumbnailUrl,
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                                ),
                            ),
                    )
                    Column(
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                    ) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.viewCountLabel.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                item.viewCountLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.78f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Full-screen vertical-swipe Shorts player (VerticalPager) with looping autoplay,
 * mute toggle, play/pause tap, open full player, and Play as Music handoff.
 */
@OptIn(UnstableApi::class)
@Composable
fun ShortsPagerScreen(
    app: DayPlayApp,
    initialItems: List<VideoItem>,
    startIndex: Int,
    onClose: () -> Unit,
    onOpenFullPlayer: (VideoItem) -> Unit,
    onOpenChannel: (String) -> Unit,
) {
    val context = LocalContext.current
    var items by remember { mutableStateOf(initialItems) }
    var muted by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var loadingStream by remember { mutableStateOf(true) }
    var streamError by remember { mutableStateOf<String?>(null) }

    val pagerState = rememberPagerState(
        initialPage = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
        pageCount = { items.size },
    )

    // Pause background Music/Video while Shorts pager is open.
    DisposableEffect(Unit) {
        app.playerController.pause()
        app.videoPlayerController.closePlayer()
        onDispose {}
    }

    val shortsPlayer = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(app.dataSourceFactory))
            .build()
            .apply { repeatMode = Player.REPEAT_MODE_ONE }
    }

    DisposableEffect(shortsPlayer) {
        onDispose { shortsPlayer.release() }
    }

    LaunchedEffect(muted) {
        shortsPlayer.volume = if (muted) 0f else 1f
    }

    // Load more Shorts when nearing the end
    LaunchedEffect(pagerState.currentPage, items.size) {
        if (pagerState.currentPage >= items.size - 2) {
            val extra = runCatching { app.videoProvider.fetchShortsFeed("#shorts viral") }.getOrDefault(emptyList())
            val merged = (items + extra).distinctBy { it.id }
            if (merged.size > items.size) items = merged
        }
    }

    // Resolve and start playback for the active page
    val activeItem = items.getOrNull(pagerState.currentPage)
    LaunchedEffect(activeItem?.id) {
        val current = activeItem ?: return@LaunchedEffect
        loadingStream = true
        streamError = null
        paused = false
        shortsPlayer.stop()
        shortsPlayer.clearMediaItems()
        runCatching {
            val info = app.videoProvider.loadPlaybackInfo(current)
            app.dataSourceFactory.registerHostHeaders("googlevideo.com", info.headers)
            val progressive = ProgressiveMediaSource.Factory(app.dataSourceFactory)
            val muxed = info.videoQualities.firstOrNull { it.id.startsWith("muxed_") }
            val adaptiveVideo = info.videoQualities.firstOrNull { !it.id.startsWith("muxed_") && it.height <= 1080 }
                ?: info.videoQualities.firstOrNull { !it.id.startsWith("muxed_") }
            val audio = info.audioTracks.firstOrNull { it.isOriginal } ?: info.audioTracks.firstOrNull()
            when {
                !info.dashMpdUrl.isNullOrBlank() -> {
                    app.dataSourceFactory.registerHeaders(info.dashMpdUrl!!, info.headers)
                    shortsPlayer.setMediaSource(DashMediaSource.Factory(app.dataSourceFactory).createMediaSource(MediaItem.fromUri(info.dashMpdUrl!!)))
                }
                !info.hlsManifestUrl.isNullOrBlank() -> {
                    app.dataSourceFactory.registerHeaders(info.hlsManifestUrl!!, info.headers)
                    shortsPlayer.setMediaSource(HlsMediaSource.Factory(app.dataSourceFactory).createMediaSource(MediaItem.fromUri(info.hlsManifestUrl!!)))
                }
                muxed != null -> {
                    app.dataSourceFactory.registerHeaders(muxed.url, info.headers)
                    shortsPlayer.setMediaSource(progressive.createMediaSource(MediaItem.fromUri(muxed.url)))
                }
                adaptiveVideo != null && audio != null -> {
                    app.dataSourceFactory.registerHeaders(adaptiveVideo.url, info.headers)
                    app.dataSourceFactory.registerHeaders(audio.url, info.headers)
                    shortsPlayer.setMediaSource(
                        MergingMediaSource(
                            true,
                            true,
                            progressive.createMediaSource(MediaItem.fromUri(adaptiveVideo.url)),
                            progressive.createMediaSource(MediaItem.fromUri(audio.url)),
                        ),
                    )
                }
                else -> error("No playable stream found for Short")
            }
            shortsPlayer.prepare()
            shortsPlayer.playWhenReady = true
            shortsPlayer.volume = if (muted) 0f else 1f
        }.onFailure { e ->
            streamError = e.message ?: "Failed to play Short"
        }
        loadingStream = false
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            val isCurrent = page == pagerState.currentPage
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable {
                        if (isCurrent) {
                            paused = !paused
                            shortsPlayer.playWhenReady = !paused
                        }
                    },
            ) {
                if (!item.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = item.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (isCurrent) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                player = shortsPlayer
                            }
                        },
                        update = { view ->
                            if (view.player !== shortsPlayer) view.player = shortsPlayer
                        },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.45f),
                                    Color.Transparent,
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.80f),
                                ),
                            ),
                        ),
                )

                if (isCurrent && loadingStream) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else if (isCurrent && streamError != null) {
                    Text(
                        streamError.orEmpty(),
                        color = DayPlayColors.Danger,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 32.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(12.dp),
                    )
                } else if (isCurrent && paused) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "Paused",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.4f))
                            .padding(12.dp),
                    )
                }

                // Right-side floating controls
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 12.dp, bottom = 92.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconButton(
                        onClick = { muted = !muted },
                        modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
                    ) {
                        Icon(if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Mute", tint = Color.White)
                    }
                    IconButton(
                        onClick = { onOpenFullPlayer(item) },
                        modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
                    ) {
                        Icon(Icons.Rounded.OpenInFull, "Full player", tint = Color.White)
                    }
                    IconButton(
                        onClick = {
                            onClose()
                            app.playerController.playTrack(
                                Track(
                                    id = item.id,
                                    providerId = "ytmusic",
                                    title = item.title,
                                    artist = item.channelName,
                                    artworkUrl = item.thumbnailUrl,
                                    isVideo = true,
                                ),
                            )
                            app.playerController.setPlayerExpanded(true)
                        },
                        modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
                    ) {
                        Icon(Icons.Rounded.Headphones, "Play as Music", tint = Color.White)
                    }
                }

                // Bottom-left metadata overlay
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .padding(start = 16.dp, end = 78.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.clickable {
                            if (item.channelId.isNotBlank()) {
                                onClose()
                                onOpenChannel(item.channelId)
                            }
                        },
                    ) {
                        Box(
                            modifier = Modifier.size(30.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                item.channelName.firstOrNull()?.uppercase() ?: "S",
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        Text(
                            item.channelName.ifBlank { "Creator" },
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    Text(
                        item.title,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.viewCountLabel.isNotBlank()) {
                        Text(
                            item.viewCountLabel,
                            color = Color.White.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }

        // Top overlay bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)),
            ) {
                Icon(Icons.Rounded.ArrowBack, "Back", tint = Color.White)
            }
            Spacer(Modifier.width(10.dp))
            Text("Shorts", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}
