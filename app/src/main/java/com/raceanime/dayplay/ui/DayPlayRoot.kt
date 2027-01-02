package com.raceanime.dayplay.ui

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.AppMode
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.ui.components.AmbientBackdrop
import com.raceanime.dayplay.ui.components.DayPlayTab
import com.raceanime.dayplay.ui.components.FloatingBottomNav
import com.raceanime.dayplay.ui.components.MiniPlayerBar
import com.raceanime.dayplay.ui.screens.ChannelDetailScreen
import com.raceanime.dayplay.ui.screens.ExploreSourcesScreen
import com.raceanime.dayplay.ui.screens.ExtensionsScreen
import com.raceanime.dayplay.ui.screens.HomeScreen
import com.raceanime.dayplay.ui.screens.LibraryScreen
import com.raceanime.dayplay.ui.screens.PlayerScreen
import com.raceanime.dayplay.ui.screens.SearchScreen
import com.raceanime.dayplay.ui.screens.SettingsScreen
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

    var selectedTab by remember { mutableStateOf(DayPlayTab.HOME) }
    var searchProviderId by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var openChannelId by remember { mutableStateOf<String?>(null) }

    val onMusicItemClick: (FeedItem) -> Unit = { item ->
        val track = item.track ?: Track(item.id, item.providerId, item.title, item.subtitle, artworkUrl = item.artworkUrl)
        app.playerController.playTrack(track)
    }

    DayPlayTheme(oledBlack = oledBlack, dynamicColor = dynamicColor) {
        AmbientBackdrop(artworkUrl = playerState.currentTrack?.artworkUrl, oledBlack = oledBlack) {
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    showSettings -> SettingsScreen(app = app, onClose = { showSettings = false })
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
                                    VideoSubscriptionsScreen(
                                        app = app,
                                        onOpenChannel = { openChannelId = it },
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

                        Column(
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        ) {
                            val showMini = playerState.currentTrack != null &&
                                !videoState.isPlayerOpen &&
                                (mode == AppMode.MUSIC || playerState.isPlaying)
                            if (showMini) {
                                MiniPlayerBar(
                                    state = playerState,
                                    onTogglePlay = { app.playerController.togglePlayPause() },
                                    onNext = { app.playerController.skipNext() },
                                    onExpand = { app.playerController.setPlayerExpanded(true) },
                                    modifier = Modifier.padding(bottom = 4.dp),
                                )
                            }
                            FloatingBottomNav(
                                selected = selectedTab,
                                mode = mode,
                                onSelect = { selectedTab = it },
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = playerState.isPlayerExpanded && playerState.currentTrack != null,
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    PlayerScreen(
                        app = app,
                        oledBlack = oledBlack,
                        onCollapse = { app.playerController.setPlayerExpanded(false) },
                    )
                }

                AnimatedVisibility(
                    visible = videoState.isPlayerOpen && videoState.currentVideo != null,
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    VideoPlayerScreen(
                        app = app,
                        onEnterPip = onEnterPip,
                        onOpenChannel = { openChannelId = it; app.videoPlayerController.closePlayer() },
                    )
                }
            }
        }
    }
}
