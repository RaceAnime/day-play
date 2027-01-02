package com.raceanime.dayplay.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.AppMode
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.model.VideoItem
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.player.ActiveSessionKind
import com.raceanime.dayplay.ui.components.AmbientBackdrop
import com.raceanime.dayplay.ui.components.DayPlayTab
import com.raceanime.dayplay.ui.components.FloatingBottomNav
import com.raceanime.dayplay.ui.components.MiniPlayerBar
import com.raceanime.dayplay.ui.components.VideoMiniPlayerBar
import com.raceanime.dayplay.ui.screens.ChannelDetailScreen
import com.raceanime.dayplay.ui.screens.CollectionDetailScreen
import com.raceanime.dayplay.ui.screens.ExploreSourcesScreen
import com.raceanime.dayplay.ui.screens.ExtensionsScreen
import com.raceanime.dayplay.ui.screens.HomeScreen
import com.raceanime.dayplay.ui.screens.LibraryScreen
import com.raceanime.dayplay.ui.screens.PlayerScreen
import com.raceanime.dayplay.ui.screens.SearchScreen
import com.raceanime.dayplay.ui.screens.SettingsScreen
import com.raceanime.dayplay.ui.screens.ShortsPagerScreen
import com.raceanime.dayplay.ui.screens.VideoHomeScreen
import com.raceanime.dayplay.ui.screens.VideoPlayerScreen
import com.raceanime.dayplay.ui.screens.VideoSearchScreen
import com.raceanime.dayplay.ui.screens.VideoSubscriptionsScreen
import com.raceanime.dayplay.ui.theme.DayPlayTheme

@Composable
fun DayPlayRoot(
    app: DayPlayApp,
    onEnterPip: () -> Unit,
) {
    val settings by app.store.settings.collectAsState()
    val oledBlack = (settings[DayPlayStore.KEY_OLED_BLACK] ?: "false").toBooleanStrictOrNull() ?: false
    val dynamicColor = (settings[DayPlayStore.KEY_DYNAMIC_COLOR] ?: "true").toBooleanStrictOrNull() ?: true
    val mode = if (settings["app.mode"] == AppMode.VIDEO.name) AppMode.VIDEO else AppMode.MUSIC

    val playerState by app.playerController.state.collectAsState()
    val videoState by app.videoPlayerController.state.collectAsState()
    val activeKind by app.playbackCoordinator.activeKind.collectAsState()

    var selectedTab by remember { mutableStateOf(DayPlayTab.HOME) }
    var searchProviderId by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showSubscriptions by remember { mutableStateOf(false) }
    var openChannelId by remember { mutableStateOf<String?>(null) }
    var openCollection by remember { mutableStateOf<FeedItem?>(null) }
    var shortsItems by remember { mutableStateOf<List<VideoItem>?>(null) }
    var shortsStartIndex by remember { mutableIntStateOf(0) }

    val onOpenShorts: (List<VideoItem>, Int) -> Unit = { list, idx ->
        shortsStartIndex = idx
        shortsItems = list
    }

    val onMusicItemClick: (FeedItem) -> Unit = { item ->
        when (item.kind) {
            ItemKind.ALBUM, ItemKind.ARTIST, ItemKind.PLAYLIST -> openCollection = item
            else -> {
                val track = item.track ?: Track(item.id, item.providerId, item.title, item.subtitle, artworkUrl = item.artworkUrl)
                app.playerController.playTrack(track)
            }
        }
    }

    val hasActiveOverlay = (videoState.isPlayerOpen && videoState.currentVideo != null) ||
        shortsItems != null ||
        (playerState.isPlayerExpanded && playerState.currentTrack != null) ||
        openCollection != null ||
        openChannelId != null ||
        showSubscriptions ||
        showSettings ||
        selectedTab != DayPlayTab.HOME

    BackHandler(enabled = hasActiveOverlay) {
        when {
            videoState.isPlayerOpen && videoState.isFullscreen -> app.videoPlayerController.toggleFullscreen()
            videoState.isPlayerOpen && videoState.currentVideo != null -> app.videoPlayerController.minimizePlayer()
            shortsItems != null -> shortsItems = null
            playerState.isPlayerExpanded && playerState.currentTrack != null -> app.playerController.setPlayerExpanded(false)
            openCollection != null -> openCollection = null
            openChannelId != null -> openChannelId = null
            showSubscriptions -> showSubscriptions = false
            showSettings -> showSettings = false
            selectedTab != DayPlayTab.HOME -> selectedTab = DayPlayTab.HOME
        }
    }

    DayPlayTheme(oledBlack = oledBlack, dynamicColor = dynamicColor) {
        AmbientBackdrop(artworkUrl = playerState.currentTrack?.artworkUrl, oledBlack = oledBlack) {
            Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
                when {
                    showSettings -> SettingsScreen(app = app, onClose = { showSettings = false })
                    showSubscriptions -> VideoSubscriptionsScreen(
                        app = app,
                        onOpenChannel = { openChannelId = it; showSubscriptions = false },
                        onOpenShorts = onOpenShorts,
                        onClose = { showSubscriptions = false },
                    )
                    openCollection != null -> CollectionDetailScreen(
                        app = app,
                        item = openCollection!!,
                        onClose = { openCollection = null },
                        onOpenNested = { nested ->
                            if (nested.kind == ItemKind.ALBUM || nested.kind == ItemKind.ARTIST || nested.kind == ItemKind.PLAYLIST) {
                                openCollection = nested
                            } else {
                                onMusicItemClick(nested)
                            }
                        },
                    )
                    openChannelId != null -> ChannelDetailScreen(
                        app = app,
                        channelId = openChannelId!!,
                        onClose = { openChannelId = null },
                    )
                    else -> {
                        when (selectedTab) {
                            DayPlayTab.HOME -> {
                                if (mode == AppMode.MUSIC) {
                                    HomeScreen(
                                        app = app,
                                        mode = mode,
                                        onModeChange = { app.store.setSetting("app.mode", it.name) },
                                        onOpenSettings = { showSettings = true },
                                        onSearchInProvider = { pid ->
                                            searchProviderId = pid
                                            selectedTab = DayPlayTab.SEARCH
                                        },
                                        onItemClick = onMusicItemClick,
                                    )
                                } else {
                                    VideoHomeScreen(
                                        app = app,
                                        mode = mode,
                                        onModeChange = { app.store.setSetting("app.mode", it.name) },
                                        onOpenSettings = { showSettings = true },
                                        onOpenChannel = { openChannelId = it },
                                        onOpenShorts = onOpenShorts,
                                        onOpenSubscriptions = { showSubscriptions = true },
                                    )
                                }
                            }
                            DayPlayTab.EXPLORE -> {
                                if (mode == AppMode.MUSIC) {
                                    ExploreSourcesScreen(
                                        app = app,
                                        onOpenSource = { p ->
                                            searchProviderId = p.id
                                            selectedTab = DayPlayTab.SEARCH
                                        },
                                    )
                                } else {
                                    // Video mode replaces Subs tab with direct Shorts launcher!
                                    VideoHomeScreen(
                                        app = app,
                                        mode = mode,
                                        onModeChange = { app.store.setSetting("app.mode", it.name) },
                                        onOpenSettings = { showSettings = true },
                                        onOpenChannel = { openChannelId = it },
                                        onOpenShorts = onOpenShorts,
                                        onOpenSubscriptions = { showSubscriptions = true },
                                    )
                                }
                            }
                            DayPlayTab.SEARCH -> {
                                if (mode == AppMode.MUSIC) {
                                    SearchScreen(
                                        app = app,
                                        initialProviderId = searchProviderId,
                                        onItemClick = onMusicItemClick,
                                    )
                                } else {
                                    VideoSearchScreen(app = app, onOpenChannel = { openChannelId = it })
                                }
                            }
                            DayPlayTab.LIBRARY -> LibraryScreen(app = app)
                            DayPlayTab.EXTENSIONS -> ExtensionsScreen(app = app)
                        }
                    }
                }

                // Bottom floating dock driven by single source-of-truth PlaybackCoordinator state!
                if (!showSettings && openChannelId == null && shortsItems == null) {
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    ) {
                        val showVideoMini = !videoState.isPlayerOpen &&
                            !playerState.isPlayerExpanded &&
                            videoState.currentVideo != null &&
                            activeKind == ActiveSessionKind.VIDEO
                        val showMusicMini = !showVideoMini &&
                            !videoState.isPlayerOpen &&
                            !playerState.isPlayerExpanded &&
                            playerState.currentTrack != null &&
                            (activeKind == ActiveSessionKind.MUSIC || activeKind == ActiveSessionKind.NONE)
                        if (showVideoMini) {
                            VideoMiniPlayerBar(
                                state = videoState,
                                onTogglePlay = { app.videoPlayerController.togglePlayPause() },
                                onExpand = { app.videoPlayerController.expandPlayer() },
                                onClose = { app.videoPlayerController.closePlayer() },
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        } else if (showMusicMini) {
                            MiniPlayerBar(
                                state = playerState,
                                onTogglePlay = { app.playerController.togglePlayPause() },
                                onNext = { app.playerController.skipNext() },
                                onExpand = { app.playerController.setPlayerExpanded(true) },
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                        if (openCollection == null && !showSubscriptions) {
                            FloatingBottomNav(
                                selected = selectedTab,
                                mode = mode,
                                onSelect = { tab ->
                                    if (mode == AppMode.VIDEO && tab == DayPlayTab.EXPLORE) {
                                        // Direct Shorts player launch!
                                        val cachedShorts = app.feedCache
                                            .getValidVideoHome(true)
                                            ?.filter { it.isShort }
                                            .orEmpty()
                                        shortsStartIndex = 0
                                        shortsItems = cachedShorts
                                    } else {
                                        selectedTab = tab
                                    }
                                },
                            )
                        }
                    }
                }

                // Full-screen Music Player overlay (clipped cleanly during animation)
                AnimatedVisibility(
                    visible = playerState.isPlayerExpanded && playerState.currentTrack != null,
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                ) {
                    PlayerScreen(
                        app = app,
                        oledBlack = oledBlack,
                        onCollapse = { app.playerController.setPlayerExpanded(false) },
                    )
                }

                // Full-screen Video Player overlay (clipped cleanly during animation)
                AnimatedVisibility(
                    visible = videoState.isPlayerOpen && videoState.currentVideo != null,
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                ) {
                    VideoPlayerScreen(
                        app = app,
                        onEnterPip = onEnterPip,
                        onOpenChannel = {
                            openChannelId = it
                            app.videoPlayerController.minimizePlayer()
                        },
                    )
                }

                // Full-screen VerticalPager Shorts Player overlay
                val activeShorts = shortsItems
                if (activeShorts != null) {
                    ShortsPagerScreen(
                        app = app,
                        initialItems = activeShorts,
                        startIndex = shortsStartIndex,
                        onClose = { shortsItems = null },
                        onOpenFullPlayer = { item ->
                            shortsItems = null
                            app.videoPlayerController.openVideo(item)
                        },
                        onOpenChannel = { cid ->
                            shortsItems = null
                            openChannelId = cid
                        },
                    )
                }
            }
        }
    }
}
