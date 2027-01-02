package com.raceanime.dayplay.ui.screens

import android.app.Activity
import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.media.AudioManager
import android.os.Build
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Comment
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import kotlinx.coroutines.delay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.AppMode
import com.raceanime.dayplay.core.model.ChannelDetail
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.model.VideoAdjustments
import com.raceanime.dayplay.core.model.VideoItem
import com.raceanime.dayplay.core.model.VideoSubscription
import com.raceanime.dayplay.ui.components.AccountAvatarButton
import com.raceanime.dayplay.ui.components.GlassCard
import com.raceanime.dayplay.ui.components.GoogleAccountDialog
import com.raceanime.dayplay.ui.components.ModeTogglePill
import com.raceanime.dayplay.ui.theme.DayPlayColors
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val videoJson = Json { ignoreUnknownKeys = true }

@Composable
fun VideoHomeScreen(
    app: DayPlayApp,
    mode: AppMode,
    onModeChange: (AppMode) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChannel: (String) -> Unit,
    onOpenShorts: (List<VideoItem>, Int) -> Unit,
    onOpenSubscriptions: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val settings by app.store.settings.collectAsState()
    val account by app.googleAuth.state.collectAsState()
    val showShorts = (settings["video.show_shorts"] ?: "false").toBooleanStrictOrNull() ?: false
    var videos by remember { mutableStateOf(app.feedCache.getValidVideoHome(showShorts).orEmpty()) }
    var loading by remember { mutableStateOf(videos.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAccountDialog by remember { mutableStateOf(false) }

    suspend fun load(forceRefresh: Boolean = false) {
        if (!forceRefresh) {
            app.feedCache.getValidVideoHome(showShorts)?.let { cached ->
                videos = cached
                error = null
                loading = false
                return
            }
        }
        loading = true
        error = null
        app.videoProvider.loadHomeFeedResult(showShorts)
            .onSuccess {
                videos = it
                app.feedCache.putVideoHome(it, showShorts)
            }
            .onFailure {
                videos = emptyList()
                error = it.message ?: "Failed to load YouTube video feed"
            }
        loading = false
    }

    LaunchedEffect(mode, showShorts, account.isSignedIn) { load(false) }

    val shortVideos = remember(videos) { videos.filter { it.isShort } }
    val regularVideos = remember(videos) { videos.filterNot { it.isShort } }

    Column(modifier = Modifier.fillMaxSize()) {
        // Anchored opaque top header so scrolling never clips or leaves pills floating over thumbnails
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .padding(bottom = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Day Play",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                    if (account.isSignedIn && account.name.isNotBlank()) {
                        Text(
                            account.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = onOpenSubscriptions, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.Subscriptions, contentDescription = "Subscriptions", tint = MaterialTheme.colorScheme.onBackground)
                    }
                    IconButton(onClick = { scope.launch { load(true) } }, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = MaterialTheme.colorScheme.onBackground)
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = MaterialTheme.colorScheme.onBackground)
                    }
                    AccountAvatarButton(app = app, onClick = { showAccountDialog = true })
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModeTogglePill(mode = mode, onModeChange = onModeChange)
                FilterChip(
                    selected = showShorts,
                    onClick = { app.store.setSetting("video.show_shorts", (!showShorts).toString()) },
                    label = { Text(if (showShorts) "Shorts: On" else "Shorts: Off", maxLines = 1, softWrap = false) },
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().weight(1f).clipToBounds(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 220.dp),
        ) {
            if (loading) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Text("Loading YouTube feed…", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else if (error != null) {
                item {
                    Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Could not load Video Feed", style = MaterialTheme.typography.titleMedium, color = DayPlayColors.Danger)
                        Text(error.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { scope.launch { load(true) } }) { Text("Retry") }
                    }
                }
            } else if (videos.isEmpty()) {
                item {
                    Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("No videos returned.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { scope.launch { load(true) } }) { Text("Retry") }
                    }
                }
            } else {
                if (showShorts && shortVideos.isNotEmpty()) {
                    item(key = "shorts_shelf") {
                        ShortsShelfSection(
                            shorts = shortVideos,
                            onOpenShort = { idx -> onOpenShorts(shortVideos, idx) },
                        )
                    }
                }
                items(regularVideos, key = { it.id }) { v ->
                    VideoCard(
                        item = v,
                        onClick = { app.videoPlayerController.openVideo(v) },
                        onChannelClick = { if (v.channelId.isNotBlank()) onOpenChannel(v.channelId) },
                    )
                }
            }
        }
    }

    if (showAccountDialog) {
        GoogleAccountDialog(
            app = app,
            onDismiss = { showAccountDialog = false },
            onSignedInChanged = { scope.launch { load(true) } },
        )
    }
}

@Composable
fun VideoSearchScreen(
    app: DayPlayApp,
    onOpenChannel: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val settings by app.store.settings.collectAsState()
    val showShorts = (settings["video.show_shorts"] ?: "false").toBooleanStrictOrNull() ?: false
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    fun dismissKeyboard() {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    fun doSearch() {
        if (query.isBlank()) return
        dismissKeyboard()
        scope.launch {
            loading = true
            results = app.videoProvider.searchVideos(query.trim(), showShorts)
            loading = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 170.dp),
    ) {
        item {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Search Videos", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                    placeholder = { Text("Search YouTube videos, channels, live…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = ""; results = emptyList() }) {
                            Icon(Icons.Rounded.Close, "Clear")
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { doSearch() }),
                )
            }
        }
        if (loading) item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        items(results, key = { it.id }) { v ->
            VideoCard(
                item = v,
                onClick = {
                    dismissKeyboard()
                    app.videoPlayerController.openVideo(v)
                },
                onChannelClick = {
                    if (v.channelId.isNotBlank()) {
                        dismissKeyboard()
                        onOpenChannel(v.channelId)
                    }
                },
            )
        }
    }
}

@Composable
fun VideoSubscriptionsScreen(
    app: DayPlayApp,
    onOpenChannel: (String) -> Unit,
    onOpenShorts: (List<VideoItem>, Int) -> Unit,
    onClose: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.store.settings.collectAsState()
    val showShorts = (settings["video.show_shorts"] ?: "false").toBooleanStrictOrNull() ?: false
    var subs by remember {
        mutableStateOf(
            runCatching {
                videoJson.decodeFromString<List<VideoSubscription>>(app.store.getSetting("video.subs", "[]"))
            }.getOrDefault(emptyList()),
        )
    }
    var feed by remember { mutableStateOf(app.feedCache.getValidVideoSubs(showShorts).orEmpty()) }
    var loading by remember { mutableStateOf(feed.isEmpty()) }
    var showSignIn by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    val newPipePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                val imported = app.videoProvider.parseNewPipeSubscriptions(raw)
                val merged = (subs + imported).distinctBy { it.channelId }
                subs = merged
                app.store.setSetting("video.subs", videoJson.encodeToString(merged))
                status = "Imported ${imported.size} channel(s) from NewPipe JSON."
            }
        }
    }

    var reloadKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(subs.size, showShorts, reloadKey) {
        if (reloadKey == 0) {
            app.feedCache.getValidVideoSubs(showShorts)?.let { cached ->
                feed = cached
                loading = false
                return@LaunchedEffect
            }
        }
        loading = true
        val fetched = app.videoProvider.loadSubscriptionsFeed(subs, showShorts)
        feed = fetched
        app.feedCache.putVideoSubs(fetched, showShorts)
        loading = false
    }

    val shortVideos = remember(feed) { feed.filter { it.isShort } }
    val regularVideos = remember(feed) { feed.filterNot { it.isShort } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 220.dp),
    ) {
        item {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onClose != null) {
                        IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
                        }
                    }
                    Text("Subscriptions", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
                Text(
                    if (app.videoProvider.isSignedIn) "Signed in to Google — syncing personal feed" else "Signed-out mode • ${subs.size} local channel(s)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DayPlayColors.TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { newPipePicker.launch(arrayOf("application/json", "*/*")) }) {
                        Text("Import NewPipe JSON")
                    }
                    Button(onClick = { showSignIn = true }) {
                        Text(if (app.videoProvider.isSignedIn) "Manage Login" else "Google Sign-In")
                    }
                }
                if (status != null) Text(status.orEmpty(), color = DayPlayColors.Teal, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (loading) {
            item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        } else if (feed.isEmpty()) {
            item {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (app.videoProvider.isSignedIn) {
                            "No subscription videos found for this Google account yet. Subscribe to channels on YouTube, or import a NewPipe subscriptions JSON."
                        } else {
                            "No local subscriptions yet. Sign in with Google or import a NewPipe subscriptions JSON."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = { reloadKey++ }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Refresh")
                    }
                }
            }
        } else {
            if (showShorts && shortVideos.isNotEmpty()) {
                item(key = "subs_shorts_shelf") {
                    ShortsShelfSection(
                        shorts = shortVideos,
                        onOpenShort = { idx -> onOpenShorts(shortVideos, idx) },
                    )
                }
            }
            items(regularVideos, key = { it.id }) { v ->
                VideoCard(
                    item = v,
                    onClick = { app.videoPlayerController.openVideo(v) },
                    onChannelClick = { if (v.channelId.isNotBlank()) onOpenChannel(v.channelId) },
                )
            }
        }
    }

    if (showSignIn) {
        GoogleAccountDialog(
            app = app,
            onDismiss = { showSignIn = false },
        )
    }
}

@Composable
fun ChannelDetailScreen(
    app: DayPlayApp,
    channelId: String,
    onClose: () -> Unit,
) {
    val showShorts = app.store.getBool("video.show_shorts", false)
    var detail by remember { mutableStateOf<ChannelDetail?>(null) }
    var tabIdx by remember { mutableIntStateOf(0) }

    LaunchedEffect(channelId) {
        detail = app.videoProvider.loadChannel(channelId, showShorts)
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Back") }
            Text(detail?.name ?: "Channel", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val ch = detail ?: return@TextButton
                val cur = runCatching {
                    videoJson.decodeFromString<List<VideoSubscription>>(app.store.getSetting("video.subs", "[]"))
                }.getOrDefault(emptyList())
                val next = (cur + VideoSubscription(ch.id, ch.name, ch.avatarUrl, System.currentTimeMillis())).distinctBy { it.channelId }
                app.store.setSetting("video.subs", videoJson.encodeToString(next))
            }) { Text("Follow") }
        }
        val ch = detail
        if (ch == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            ScrollableTabRow(selectedTabIndex = tabIdx, edgePadding = 16.dp) {
                ch.tabs.forEachIndexed { idx, t -> Tab(selected = tabIdx == idx, onClick = { tabIdx = idx }, text = { Text(t) }) }
            }
            val list = ch.itemsByTab[ch.tabs[tabIdx]].orEmpty()
            LazyColumn(contentPadding = PaddingValues(bottom = 120.dp)) {
                items(list, key = { it.id }) { v ->
                    VideoCard(item = v, onClick = { app.videoPlayerController.openVideo(v) }, onChannelClick = {})
                }
            }
        }
    }
}

@Composable
fun VideoCard(
    item: VideoItem,
    onClick: () -> Unit,
    onChannelClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .background(DayPlayColors.SurfaceHigh),
        ) {
            if (!item.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = item.thumbnailUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            val badge = when {
                item.isLive -> "LIVE"
                item.isShort -> "SHORT"
                item.durationSec > 0 -> "%d:%02d".format(item.durationSec / 60, item.durationSec % 60)
                else -> null
            }
            if (badge != null) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (item.isLive) Color(0xCCDC2626) else Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onChannelClick() },
                contentAlignment = Alignment.Center,
            ) {
                if (!item.channelAvatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = item.channelAvatarUrl,
                        contentDescription = item.channelName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = item.channelName.firstOrNull()?.uppercase() ?: "Y",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    listOf(item.channelName, item.viewCountLabel, item.publishedLabel).filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { onChannelClick() },
                )
            }
        }
    }
}

@Composable
fun VideoPlayerScreen(
    app: DayPlayApp,
    onEnterPip: () -> Unit,
    onOpenChannel: (String) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val haptics = LocalHapticFeedback.current
    val state by app.videoPlayerController.state.collectAsState()
    val video = state.currentVideo ?: return

    LaunchedEffect(video.id) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    var showQualitySheet by remember { mutableStateOf(false) }
    var showCaptionSheet by remember { mutableStateOf(false) }
    var showChaptersSheet by remember { mutableStateOf(false) }
    var showCommentsSheet by remember { mutableStateOf(false) }
    var showAdjustSheet by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var controlTick by remember { mutableIntStateOf(0) }
    var speedOverlay by remember { mutableStateOf<String?>(null) }

    // Auto-hide controls 3s after playback starts, tap, or seek
    LaunchedEffect(showControls, state.isPlaying, controlTick, state.isBuffering) {
        if (showControls && state.isPlaying && !state.isBuffering && !state.isLocked) {
            delay(3_000L)
            showControls = false
        }
    }
    LaunchedEffect(state.isPlaying) {
        if (state.isPlaying) controlTick++
    }

    val activeCue = state.captionCues.firstOrNull { state.positionMs in it.startMs..it.endMs }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Video surface with full touch gestures
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (state.isFullscreen) Modifier.weight(1f) else Modifier.aspectRatio(16f / 9f))
                .background(Color.Black)
                .pointerInput(state.isLocked) {
                    detectTapGestures(
                        onTap = {
                            showControls = !showControls
                            if (showControls) controlTick++
                        },
                        onDoubleTap = { offset ->
                            if (!state.isLocked) {
                                val delta = if (offset.x < size.width / 2f) -10_000L else 10_000L
                                app.videoPlayerController.seekTo(state.positionMs + delta)
                                controlTick++
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onLongPress = {
                            if (!state.isLocked) {
                                app.videoPlayerController.setSpeedAndPitch(2.0f)
                                speedOverlay = "2x Speed"
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                    )
                }
                .pointerInput(state.isLocked) {
                    detectVerticalDragGestures { change, dragAmount ->
                        if (state.isLocked) return@detectVerticalDragGestures
                        val x = change.position.x
                        if (x < size.width * 0.25f) {
                            // Left edge brightness
                            val activity = context as? Activity ?: return@detectVerticalDragGestures
                            val lp = activity.window.attributes
                            val cur = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                            lp.screenBrightness = (cur - dragAmount / 600f).coerceIn(0.05f, 1.0f)
                            activity.window.attributes = lp
                        } else if (x > size.width * 0.75f) {
                            // Right edge volume
                            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            val dir = if (dragAmount < 0) 1 else -1
                            if (kotlin.math.abs(dragAmount) > 18f) {
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (cur + dir).coerceIn(0, max), 0)
                            }
                        } else if (dragAmount > 50f) {
                            app.videoPlayerController.minimizePlayer()
                        } else if (dragAmount < -50f && !state.isFullscreen) {
                            app.videoPlayerController.toggleFullscreen()
                        }
                    }
                },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        player = app.videoPlayerController.ensurePlayer()
                    }
                },
                update = { view ->
                    view.player = app.videoPlayerController.exoPlayer
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val adj = state.adjustments
                        val cm = ColorMatrix().apply { setSaturation(adj.saturation) }
                        val c = adj.contrast
                        val b = adj.brightness * 255f
                        val cb = ColorMatrix(
                            floatArrayOf(
                                c, 0f, 0f, 0f, b,
                                0f, c, 0f, 0f, b,
                                0f, 0f, c, 0f, b,
                                0f, 0f, 0f, 1f, 0f,
                            ),
                        )
                        cm.postConcat(cb)
                        view.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)))
                    }
                },
            )

            // Surviving overlay CC captions
            if (activeCue != null) {
                Text(
                    text = activeCue.text,
                    fontSize = state.captionStyle.fontSizeSp.sp,
                    color = Color(state.captionStyle.textColorHex),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 24.dp, vertical = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = state.captionStyle.backgroundAlpha))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }

            if (speedOverlay != null) {
                Text(
                    speedOverlay.orEmpty(),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clickable { app.videoPlayerController.setSpeedAndPitch(1f); speedOverlay = null },
                )
            }

            if (!video.thumbnailUrl.isNullOrBlank() && !state.firstFrameRendered) {
                AsyncImage(
                    model = video.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (state.isBuffering && !state.firstFrameRendered) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = Color.White)
            } else if (state.isBuffering) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = Color.White)
            }

            if (showControls) {
                Row(
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = { app.videoPlayerController.minimizePlayer() }) {
                        Icon(Icons.Rounded.KeyboardArrowDown, "Minimize", tint = Color.White)
                    }
                    Row {
                        IconButton(onClick = { app.videoPlayerController.toggleLock(); controlTick++ }) {
                            Icon(if (state.isLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen, "Lock", tint = Color.White)
                        }
                        if (!state.isLocked) {
                            IconButton(onClick = onEnterPip) {
                                Icon(Icons.Rounded.PictureInPictureAlt, "PiP", tint = Color.White)
                            }
                            IconButton(onClick = { showCaptionSheet = true; controlTick++ }) {
                                Icon(Icons.Rounded.ClosedCaption, "CC", tint = if (state.selectedCaption != null) DayPlayColors.Accent else Color.White)
                            }
                            IconButton(onClick = { showQualitySheet = true; controlTick++ }) {
                                Icon(Icons.Rounded.HighQuality, "Quality", tint = Color.White)
                            }
                        }
                    }
                }
                if (!state.isLocked) {
                    // Mutually exclusive: never stack pause icon over loading spinner!
                    if (!state.isBuffering) {
                        IconButton(
                            onClick = {
                                app.videoPlayerController.togglePlayPause()
                                controlTick++
                            },
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f)),
                        ) {
                            Icon(
                                if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                "Play/Pause",
                                tint = Color.White,
                                modifier = Modifier.size(44.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val dur = state.durationMs.coerceAtLeast(1L)
                        Text(
                            formatVideoMs(state.positionMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
                        Slider(
                            value = (state.positionMs.toFloat() / dur).coerceIn(0f, 1f),
                            onValueChange = {
                                app.videoPlayerController.seekTo((it * dur).toLong())
                                controlTick++
                            },
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                        )
                        Text(
                            formatVideoMs(state.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                        IconButton(onClick = { app.videoPlayerController.toggleFullscreen(); controlTick++ }) {
                            Icon(Icons.Rounded.Fullscreen, "Fullscreen", tint = Color.White)
                        }
                    }
                }
            }
        }

        if (!state.isFullscreen) {
            val qualityBadge = state.activeFormatLabel ?: state.selectedQuality?.label ?: "Auto"
            val commentBadge = when {
                state.totalCommentCount != null -> formatCount(state.totalCommentCount!!)
                state.comments.size >= 20 -> "${state.comments.size}+"
                else -> state.comments.size.toString()
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.background),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(state.displayTitle.ifBlank { video.title }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        listOf(video.channelName, video.viewCountLabel, qualityBadge)
                            .filter { it.isNotBlank() }
                            .joinToString(" • "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = DayPlayColors.TextSecondary,
                        modifier = Modifier.clickable { if (video.channelId.isNotBlank()) onOpenChannel(video.channelId) },
                    )
                    if (state.error != null) {
                        GlassCard(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), shape = RoundedCornerShape(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    state.error.orEmpty(),
                                    color = DayPlayColors.Danger,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { app.videoPlayerController.openVideo(video) }) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }
                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { app.videoPlayerController.playAsMusic() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Headphones, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play as Music", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(onClick = {
                            val t = Track(video.id, "ytmusic", video.title, video.channelName, artworkUrl = video.thumbnailUrl, streamUrl = state.selectedAudio?.url)
                            app.downloadManager.enqueue(t)
                        }) {
                            Icon(Icons.Rounded.Download, "Download Audio")
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(selected = false, onClick = { showChaptersSheet = true }, label = { Text("Chapters (${state.playbackInfo?.chapters?.size ?: 0})", maxLines = 1, softWrap = false) })
                        FilterChip(selected = false, onClick = { showCommentsSheet = true }, label = { Text("Comments ($commentBadge)", maxLines = 1, softWrap = false) }, leadingIcon = { Icon(Icons.Rounded.Comment, null, Modifier.size(16.dp)) })
                        FilterChip(selected = false, onClick = { showAdjustSheet = true }, label = { Text("Video FX", maxLines = 1, softWrap = false) }, leadingIcon = { Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp)) })
                    }
                }
                val filteredRelated = state.playbackInfo?.relatedVideos.orEmpty().filterNot { it.id == video.id }
                items(filteredRelated, key = { it.id }) { rel ->
                    VideoCard(item = rel, onClick = { app.videoPlayerController.openVideo(rel) }, onChannelClick = { if (rel.channelId.isNotBlank()) onOpenChannel(rel.channelId) })
                }
            }
        }
    }

    if (showQualitySheet) {
        val info = state.playbackInfo
        AlertDialog(
            onDismissRequest = { showQualitySheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Quality, Audio & Speed") },
            text = {
                LazyColumn(modifier = Modifier.height(340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { Text("Video Quality (up to 4K60)", style = MaterialTheme.typography.titleMedium) }
                    items(info?.videoQualities.orEmpty()) { q ->
                        FilterChip(selected = state.selectedQuality?.id == q.id, onClick = { app.videoPlayerController.selectQuality(q); showQualitySheet = false }, label = { Text(q.label, maxLines = 1, softWrap = false) })
                    }
                    item { Text("Audio Track (Original / Dubbed)", style = MaterialTheme.typography.titleMedium) }
                    items(info?.audioTracks.orEmpty()) { a ->
                        FilterChip(selected = state.selectedAudio?.id == a.id, onClick = { app.videoPlayerController.selectAudio(a); showQualitySheet = false }, label = { Text(a.label, maxLines = 1, softWrap = false) })
                    }
                    item { Text("Speed", style = MaterialTheme.typography.titleMedium) }
                    item {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(1f, 1.5f, 2f, 3f, 4f).forEach { sp ->
                                FilterChip(selected = state.speed == sp, onClick = { app.videoPlayerController.setSpeedAndPitch(sp) }, label = { Text("${sp}x", maxLines = 1, softWrap = false) })
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQualitySheet = false }) { Text("Done") } },
        )
    }

    if (showCaptionSheet) {
        AlertDialog(
            onDismissRequest = { showCaptionSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Captions (CC) & Style") },
            text = {
                LazyColumn(modifier = Modifier.height(300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(selected = state.selectedCaption == null, onClick = { app.videoPlayerController.selectCaption(null) }, label = { Text("Off", maxLines = 1, softWrap = false) })
                    }
                    items(state.playbackInfo?.captionTracks.orEmpty()) { c ->
                        FilterChip(
                            selected = state.selectedCaption?.id == c.id,
                            onClick = { app.videoPlayerController.selectCaption(c) },
                            label = { Text(c.label + if (c.isAutoGenerated) " (auto)" else "", maxLines = 1, softWrap = false) },
                        )
                    }
                    item {
                        Text("Font Size: ${state.captionStyle.fontSizeSp.toInt()}sp")
                        Slider(value = state.captionStyle.fontSizeSp, onValueChange = { app.videoPlayerController.updateCaptionStyle(state.captionStyle.copy(fontSizeSp = it)) }, valueRange = 12f..28f)
                        Text("Background Opacity")
                        Slider(value = state.captionStyle.backgroundAlpha, onValueChange = { app.videoPlayerController.updateCaptionStyle(state.captionStyle.copy(backgroundAlpha = it)) }, valueRange = 0f..1f)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showCaptionSheet = false }) { Text("Done") } },
        )
    }

    if (showChaptersSheet) {
        AlertDialog(
            onDismissRequest = { showChaptersSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Chapters") },
            text = {
                val chs = state.playbackInfo?.chapters.orEmpty()
                if (chs.isEmpty()) Text("No chapters provided for this video.")
                else LazyColumn(modifier = Modifier.height(260.dp)) {
                    items(chs) { ch ->
                        TextButton(onClick = { app.videoPlayerController.seekTo(ch.startMs); showChaptersSheet = false }) {
                            Text("${formatVideoMs(ch.startMs)} — ${ch.title}")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showChaptersSheet = false }) { Text("Close") } },
        )
    }

    if (showCommentsSheet) {
        val commentTitle = when {
            state.totalCommentCount != null -> "Comments (${formatCount(state.totalCommentCount!!)})"
            state.comments.size >= 20 -> "Comments (${state.comments.size}+)"
            else -> "Comments (${state.comments.size})"
        }
        AlertDialog(
            onDismissRequest = { showCommentsSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text(commentTitle) },
            text = {
                if (state.comments.isEmpty()) {
                    Text("No comments loaded for this video.")
                } else {
                    LazyColumn(modifier = Modifier.height(340.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.comments, key = { it.id }) { c ->
                            Column {
                                Text("${c.author} • ${c.publishedLabel}", style = MaterialTheme.typography.labelSmall, color = DayPlayColors.Accent)
                                Text(c.text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showCommentsSheet = false }) { Text("Close") } },
        )
    }

    if (showAdjustSheet) {
        val adj = state.adjustments
        AlertDialog(
            onDismissRequest = { showAdjustSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Video Adjustments (GPU)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Brightness")
                    Slider(value = adj.brightness, onValueChange = { app.videoPlayerController.updateAdjustments(adj.copy(brightness = it)) }, valueRange = -0.4f..0.4f)
                    Text("Contrast")
                    Slider(value = adj.contrast, onValueChange = { app.videoPlayerController.updateAdjustments(adj.copy(contrast = it)) }, valueRange = 0.5f..1.8f)
                    Text("Saturation")
                    Slider(value = adj.saturation, onValueChange = { app.videoPlayerController.updateAdjustments(adj.copy(saturation = it)) }, valueRange = 0f..2f)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "Natural" to VideoAdjustments(0f, 1f, 1f, "Natural"),
                            "Crisp" to VideoAdjustments(0.03f, 1.15f, 1.12f, "Crisp"),
                            "Cinema" to VideoAdjustments(-0.04f, 1.2f, 0.92f, "Cinema"),
                            "Vivid" to VideoAdjustments(0.02f, 1.1f, 1.4f, "Vivid"),
                        ).forEach { (label, preset) ->
                            FilterChip(selected = adj.sharpenPreset == label, onClick = { app.videoPlayerController.updateAdjustments(preset) }, label = { Text(label, maxLines = 1, softWrap = false) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Loop")
                        Switch(checked = state.loopEnabled, onCheckedChange = { app.videoPlayerController.toggleLoop() })
                    }
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Autoplay Next")
                        Switch(checked = state.autoplayNext, onCheckedChange = { app.videoPlayerController.toggleAutoplay() })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAdjustSheet = false }) { Text("Done") } },
        )
    }
}

private fun formatVideoMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun formatCount(n: Long): String = when {
    n >= 1_000_000L -> "%.1fM".format(n / 1_000_000.0).removeSuffix(".0")
    n >= 1_000L -> "%.1fK".format(n / 1_000.0).removeSuffix(".0")
    else -> n.toString()
}
