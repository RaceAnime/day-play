package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.player.RepeatMode
import com.raceanime.dayplay.ui.components.AmbientBackdrop
import com.raceanime.dayplay.ui.theme.DayPlayColors
import kotlinx.coroutines.launch

@Composable
fun PlayerScreen(
    app: DayPlayApp,
    oledBlack: Boolean,
    onCollapse: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state by app.playerController.state.collectAsState()
    val fx by app.audioFxEngine.state.collectAsState()
    val liked by app.store.likedTracks.collectAsState()
    val settings by app.store.settings.collectAsState()
    val track = state.currentTrack ?: return

    var viewMode by remember { mutableIntStateOf(0) } // 0=Art, 1=Lyrics, 2=Queue
    var showEqDialog by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showLangDialog by remember { mutableStateOf(false) }
    var translating by remember { mutableStateOf(false) }
    var lyricsActionError by remember { mutableStateOf<String?>(null) }

    val romanizeEnabled = (settings[DayPlayStore.KEY_LYRICS_ROMANIZE] ?: "false").toBooleanStrictOrNull() ?: false
    val translateEnabled = (settings[DayPlayStore.KEY_LYRICS_TRANSLATE] ?: "false").toBooleanStrictOrNull() ?: false
    val translateLang = settings[DayPlayStore.KEY_LYRICS_TRANSLATE_LANG]?.takeIf { it.isNotBlank() } ?: "en"
    val isLiked = liked.any { it.id == track.id && it.providerId == track.providerId }

    // Reset spinner and auto-apply romanisation / translation whenever lyrics load
    LaunchedEffect(track.id, state.lyrics?.title, state.lyrics?.source, romanizeEnabled, translateEnabled, translateLang) {
        val initial = state.lyrics
        if (initial == null || (initial.synced.isEmpty() && initial.plain.isBlank())) {
            translating = false
            lyricsActionError = null
            return@LaunchedEffect
        }
        var cur: com.raceanime.dayplay.core.model.LyricsResult = initial
        if (romanizeEnabled && !cur.isRomanized && app.lyricsTranslator.hasNonLatinScript(cur)) {
            translating = true
            lyricsActionError = null
            app.lyricsTranslator.romanize(cur)
                .onSuccess {
                    cur = it
                    app.playerController.updateLyrics(it)
                }
                .onFailure { lyricsActionError = "Romanise failed: ${it.message}" }
            translating = false
        }
        if (translateEnabled && (!cur.isTranslated || cur.translationLang != translateLang)) {
            translating = true
            lyricsActionError = null
            app.lyricsTranslator.translate(cur, translateLang)
                .onSuccess {
                    cur = it
                    app.playerController.updateLyrics(it)
                }
                .onFailure { lyricsActionError = "Translate failed: ${it.message}" }
            translating = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .clipToBounds(),
    ) {
    AmbientBackdrop(artworkUrl = track.artworkUrl, oledBlack = oledBlack) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 2.dp, bottom = 6.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Collapse")
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(
                        state.activeStream?.qualityLabel?.ifBlank { "Now Playing" } ?: "Now Playing",
                        style = MaterialTheme.typography.labelLarge,
                        color = DayPlayColors.Teal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row {
                    IconButton(onClick = { showSleepDialog = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Timer, contentDescription = "Sleep Timer")
                    }
                    IconButton(onClick = { showEqDialog = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = "Equalizer")
                    }
                }
            }

            // Main center area: Artwork / Synced Lyrics (+ Romanise & Translate) / Infinite Radio Queue
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (viewMode) {
                    0 -> {
                        if (!track.artworkUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = track.artworkUrl,
                                contentDescription = track.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth(0.92f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(30.dp)),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.92f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(30.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    1 -> {
                        val lyr = state.lyrics
                        val hasLyrics = lyr != null && (lyr.synced.isNotEmpty() || lyr.plain.isNotBlank())
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilterChip(
                                    selected = romanizeEnabled && hasLyrics,
                                    enabled = hasLyrics,
                                    onClick = {
                                        val next = !romanizeEnabled
                                        app.store.setSetting(DayPlayStore.KEY_LYRICS_ROMANIZE, next.toString())
                                        if (next && lyr != null && hasLyrics && !lyr.isRomanized) {
                                            scope.launch {
                                                translating = true
                                                lyricsActionError = null
                                                app.lyricsTranslator.romanize(lyr)
                                                    .onSuccess { app.playerController.updateLyrics(it) }
                                                    .onFailure { lyricsActionError = "Romanise failed: ${it.message}" }
                                                translating = false
                                            }
                                        }
                                    },
                                    label = { Text("Aa Romanise", maxLines = 1, softWrap = false) },
                                )
                                FilterChip(
                                    selected = translateEnabled && hasLyrics,
                                    enabled = hasLyrics,
                                    onClick = {
                                        val next = !translateEnabled
                                        app.store.setSetting(DayPlayStore.KEY_LYRICS_TRANSLATE, next.toString())
                                        if (next && lyr != null && hasLyrics) {
                                            scope.launch {
                                                translating = true
                                                lyricsActionError = null
                                                app.lyricsTranslator.translate(lyr, translateLang)
                                                    .onSuccess { app.playerController.updateLyrics(it) }
                                                    .onFailure { lyricsActionError = "Translate failed: ${it.message}" }
                                                translating = false
                                            }
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Rounded.Translate, null, Modifier.size(16.dp)) },
                                    label = { Text(translateLang.uppercase(), maxLines = 1, softWrap = false) },
                                )
                                TextButton(onClick = { showLangDialog = true }, enabled = hasLyrics) {
                                    Text("Lang", style = MaterialTheme.typography.labelLarge)
                                }
                                if (translating && hasLyrics) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                }
                            }
                            if (lyricsActionError != null) {
                                Text(
                                    lyricsActionError.orEmpty(),
                                    color = DayPlayColors.Danger,
                                    style = MaterialTheme.typography.labelSmall,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                )
                            }
                            if (lyr == null || (lyr.synced.isEmpty() && lyr.plain.isBlank())) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("No lyrics found for this track.", color = DayPlayColors.TextSecondary)
                                }
                            } else if (lyr.synced.isNotEmpty()) {
                                val activeIdx = lyr.synced.indexOfLast { state.positionMs >= it.startMs }.coerceAtLeast(0)
                                val listState = rememberLazyListState()
                                LaunchedEffect(activeIdx) {
                                    runCatching {
                                        listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0))
                                    }
                                }
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    itemsIndexed(lyr.synced) { idx, line ->
                                        val isCurrent = idx == activeIdx
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else androidx.compose.ui.graphics.Color.Transparent)
                                                .clickable { app.playerController.seekTo(line.startMs) }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = line.text,
                                                style = if (isCurrent) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isCurrent) MaterialTheme.colorScheme.onBackground else DayPlayColors.TextSecondary,
                                                textAlign = TextAlign.Center,
                                            )
                                            if (romanizeEnabled && !line.romanized.isNullOrBlank()) {
                                                Text(
                                                    text = line.romanized.orEmpty(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontStyle = FontStyle.Italic,
                                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                                    textAlign = TextAlign.Center,
                                                )
                                            }
                                            if (translateEnabled && !line.translation.isNullOrBlank()) {
                                                Text(
                                                    text = line.translation.orEmpty(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = if (isCurrent) DayPlayColors.Teal else DayPlayColors.Teal.copy(alpha = 0.55f),
                                                    textAlign = TextAlign.Center,
                                                )
                                            }
                                        }
                                    }
                                    item {
                                        Text(
                                            "Source: ${lyr.source}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    item {
                                        Text(
                                            lyr.plain,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = DayPlayColors.TextPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    2 -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                FilterChip(
                                    selected = state.autoplayRadio,
                                    onClick = { app.playerController.toggleAutoplayRadio() },
                                    leadingIcon = { Icon(Icons.Rounded.AllInclusive, null, Modifier.size(16.dp)) },
                                    label = { Text(if (state.autoplayRadio) "Infinite Queue: On" else "Infinite Queue: Off") },
                                )
                                OutlinedButton(
                                    onClick = { app.playerController.startRadioForCurrent() },
                                    enabled = !state.isLoadingRadio,
                                ) {
                                    if (state.isLoadingRadio) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Rounded.Radio, null, Modifier.size(16.dp))
                                    }
                                    Spacer(Modifier.size(4.dp))
                                    Text("Fill Radio", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                itemsIndexed(state.queue) { idx, qTrack ->
                                    val isCurrent = idx == state.currentIndex
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
                                            .clickable { app.playerController.playTrack(qTrack, state.queue, idx) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(DayPlayColors.SurfaceHigh),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (!qTrack.artworkUrl.isNullOrBlank()) {
                                                AsyncImage(
                                                    model = qTrack.artworkUrl,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Icon(Icons.Rounded.MusicNote, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                            }
                                        }
                                        Spacer(Modifier.size(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                qTrack.title,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isCurrent) MaterialTheme.colorScheme.primary else DayPlayColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                qTrack.artist,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = DayPlayColors.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (idx > 0) {
                                            IconButton(onClick = { app.playerController.moveQueueItem(idx, idx - 1) }, modifier = Modifier.size(36.dp)) {
                                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                                            }
                                        }
                                        if (idx < state.queue.lastIndex) {
                                            IconButton(onClick = { app.playerController.moveQueueItem(idx, idx + 1) }, modifier = Modifier.size(36.dp)) {
                                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(18.dp))
                                            }
                                        }
                                        IconButton(onClick = { app.playerController.removeFromQueue(idx) }, modifier = Modifier.size(36.dp)) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, style = MaterialTheme.typography.bodyLarge, color = DayPlayColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { app.downloadManager.enqueue(track) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Download, contentDescription = "Download")
                }
                IconButton(onClick = { app.store.toggleLike(track) }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "Like",
                        tint = if (isLiked) DayPlayColors.Danger else DayPlayColors.TextPrimary,
                    )
                }
            }

            if (state.error != null) {
                Text(state.error.orEmpty(), color = DayPlayColors.Danger, style = MaterialTheme.typography.labelSmall)
            }

            val dur = state.durationMs.coerceAtLeast(1L)
            Slider(
                value = (state.positionMs.toFloat() / dur).coerceIn(0f, 1f),
                onValueChange = { frac -> app.playerController.seekTo((frac * dur).toLong()) },
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatMs(state.positionMs), style = MaterialTheme.typography.labelSmall, color = DayPlayColors.TextSecondary)
                if (state.sleepTimerRemainingSec > 0L) {
                    Text("Sleep ${state.sleepTimerRemainingSec}s", style = MaterialTheme.typography.labelSmall, color = DayPlayColors.Teal)
                }
                Text(formatMs(state.durationMs), style = MaterialTheme.typography.labelSmall, color = DayPlayColors.TextSecondary)
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { app.playerController.toggleShuffle() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Shuffle, contentDescription = "Shuffle", tint = if (state.shuffle) MaterialTheme.colorScheme.primary else DayPlayColors.TextSecondary)
                }
                IconButton(onClick = { app.playerController.skipPrevious() }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(34.dp))
                }
                FilledIconButton(
                    onClick = { app.playerController.togglePlayPause() },
                    modifier = Modifier.size(68.dp),
                    shape = CircleShape,
                ) {
                    Icon(
                        if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Play/Pause",
                        modifier = Modifier.size(36.dp),
                    )
                }
                IconButton(onClick = { app.playerController.skipNext() }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", modifier = Modifier.size(34.dp))
                }
                IconButton(onClick = { app.playerController.cycleRepeatMode() }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        contentDescription = "Repeat",
                        tint = if (state.repeatMode != RepeatMode.OFF) MaterialTheme.colorScheme.primary else DayPlayColors.TextSecondary,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                FilterChip(selected = viewMode == 0, onClick = { viewMode = 0 }, label = { Text("Cover") })
                FilterChip(selected = viewMode == 1, onClick = { viewMode = 1 }, label = { Text("Lyrics") }, leadingIcon = { Icon(Icons.Rounded.Lyrics, null, Modifier.size(16.dp)) })
                FilterChip(selected = viewMode == 2, onClick = { viewMode = 2 }, label = { Text("Queue (${state.queue.size})") }, leadingIcon = { Icon(Icons.Rounded.QueueMusic, null, Modifier.size(16.dp)) })
            }
        }
    }
    }

    if (showEqDialog) {
        AlertDialog(
            onDismissRequest = { showEqDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Audio Effects & Playback") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Equalizer Enabled", style = MaterialTheme.typography.titleMedium)
                            Text("Applies to presets & bass boost", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = fx.enabled, onCheckedChange = { app.audioFxEngine.setEnabled(it) })
                    }
                    Column(
                        modifier = Modifier.alpha(if (fx.enabled) 1f else 0.45f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf("Flat", "Bass Boost", "Vocal", "Bright", "Rock").forEach { preset ->
                                FilterChip(
                                    selected = false,
                                    enabled = fx.enabled,
                                    onClick = { app.audioFxEngine.applyPreset(preset) },
                                    label = { Text(preset, maxLines = 1, softWrap = false) },
                                )
                            }
                        }
                        Text("Bass Boost: ${fx.bassStrength / 10}%")
                        Slider(
                            value = fx.bassStrength.toFloat(),
                            enabled = fx.enabled,
                            onValueChange = { app.audioFxEngine.setBassBoost(it.toInt()) },
                            valueRange = 0f..1000f,
                        )
                    }
                    HorizontalDivider()
                    Text("Playback (Always Active)", style = MaterialTheme.typography.titleMedium)
                    Text("Speed: ${"%.2f".format(state.speed)}x")
                    Slider(value = state.speed, onValueChange = { app.playerController.setSpeedAndPitch(it, state.pitch) }, valueRange = 0.5f..2.0f)
                    Text("Pitch: ${"%.2f".format(state.pitch)}x")
                    Slider(value = state.pitch, onValueChange = { app.playerController.setSpeedAndPitch(state.speed, it) }, valueRange = 0.5f..2.0f)
                }
            },
            confirmButton = { TextButton(onClick = { showEqDialog = false }) { Text("Done") } },
        )
    }

    if (showSleepDialog) {
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Sleep Timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Off", 10 to "10 min", 20 to "20 min", 30 to "30 min", 60 to "60 min").forEach { (min, label) ->
                        Button(onClick = { app.playerController.startSleepTimer(min); showSleepDialog = false }, modifier = Modifier.fillMaxWidth()) {
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSleepDialog = false }) { Text("Close") } },
        )
    }

    if (showLangDialog) {
        AlertDialog(
            onDismissRequest = { showLangDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Translate Lyrics To") },
            text = {
                LazyColumn(modifier = Modifier.height(320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(app.lyricsTranslator.supportedLanguages) { _, lang ->
                        val selected = lang.code == translateLang
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable {
                                    app.store.setSetting(DayPlayStore.KEY_LYRICS_TRANSLATE_LANG, lang.code)
                                    app.store.setSetting(DayPlayStore.KEY_LYRICS_TRANSLATE, "true")
                                    showLangDialog = false
                                    state.lyrics?.let { cur ->
                                        scope.launch {
                                            translating = true
                                            lyricsActionError = null
                                            app.lyricsTranslator.translate(cur, lang.code)
                                                .onSuccess { app.playerController.updateLyrics(it) }
                                                .onFailure { lyricsActionError = "Translate failed: ${it.message}" }
                                            translating = false
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(lang.label, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            Text(lang.code.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLangDialog = false }) { Text("Close") } },
        )
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(totalSec / 60L, totalSec % 60L)
}
