package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.BuildConfig
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.repo.CustomScraperConfig
import com.raceanime.dayplay.core.repo.ServerConfig
import com.raceanime.dayplay.core.repo.ServerKind
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.ui.components.GlassCard
import com.raceanime.dayplay.ui.components.GoogleAccountDialog
import com.raceanime.dayplay.ui.theme.DayPlayColors
import java.util.UUID

@Composable
fun SettingsScreen(
    app: DayPlayApp,
    onClose: () -> Unit,
) {
    val settings by app.store.settings.collectAsState()
    val googleAccount by app.googleAuth.state.collectAsState()
    val servers by app.store.servers.collectAsState()
    val scrapers by app.store.scrapers.collectAsState()
    val radioFeeds by app.store.radioFeeds.collectAsState()
    val podcastFeeds by app.store.podcastFeeds.collectAsState()

    var showGoogleDialog by remember { mutableStateOf(false) }
    var showAddServer by remember { mutableStateOf(false) }
    var showAddRadio by remember { mutableStateOf(false) }
    var showAddPodcast by remember { mutableStateOf(false) }
    var showAddScraper by remember { mutableStateOf(false) }

    fun b(key: String, default: Boolean = false) = (settings[key] ?: default.toString()).toBooleanStrictOrNull() ?: default

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.ArrowBack, "Back", tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(
                "Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionCard("Google Account (YouTube & Music)") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (googleAccount.isSignedIn) googleAccount.name.ifBlank { "Google Account" } else "Not signed in",
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                if (googleAccount.isSignedIn) {
                                    googleAccount.handle.ifBlank { "Syncing feeds, subscriptions & playlists" }
                                } else {
                                    "Sign in to personalize YouTube & YT Music"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(onClick = { showGoogleDialog = true }) {
                            Text(if (googleAccount.isSignedIn) "Manage" else "Sign In")
                        }
                    }
                }
            }
            item {
                SectionCard("Appearance") {
                    ToggleRow("OLED Pure Black", b(DayPlayStore.KEY_OLED_BLACK, false)) {
                        app.store.setSetting(DayPlayStore.KEY_OLED_BLACK, it.toString())
                    }
                    ToggleRow("Dynamic Color (Android 12+)", b(DayPlayStore.KEY_DYNAMIC_COLOR, true)) {
                        app.store.setSetting(DayPlayStore.KEY_DYNAMIC_COLOR, it.toString())
                    }
                }
            }
            item {
                SectionCard("Lyrics Providers (Word-by-Word)") {
                    ToggleRow("BetterLyrics (TTML word sync)", b(DayPlayStore.KEY_LYRICS_BETTER, true)) { app.store.setSetting(DayPlayStore.KEY_LYRICS_BETTER, it.toString()) }
                    ToggleRow("Paxsenix", b(DayPlayStore.KEY_LYRICS_PAXSENIX, true)) { app.store.setSetting(DayPlayStore.KEY_LYRICS_PAXSENIX, it.toString()) }
                    ToggleRow("LRCLIB", b(DayPlayStore.KEY_LYRICS_LRCLIB, true)) { app.store.setSetting(DayPlayStore.KEY_LYRICS_LRCLIB, it.toString()) }
                    ToggleRow("KuGou", b(DayPlayStore.KEY_LYRICS_KUGOU, true)) { app.store.setSetting(DayPlayStore.KEY_LYRICS_KUGOU, it.toString()) }
                    ToggleRow("Auto-Romanise non-Latin lyrics", b(DayPlayStore.KEY_LYRICS_ROMANIZE, false)) { app.store.setSetting(DayPlayStore.KEY_LYRICS_ROMANIZE, it.toString()) }
                    ToggleRow("Auto-Translate lyrics", b(DayPlayStore.KEY_LYRICS_TRANSLATE, false)) { app.store.setSetting(DayPlayStore.KEY_LYRICS_TRANSLATE, it.toString()) }
                }
            }
            item {
                SectionCard("Playback, Queue & Extensions") {
                    ToggleRow("Infinite Queue (Radio Autoplay)", b(DayPlayStore.KEY_AUTOPLAY_RADIO, true)) {
                        app.store.setSetting(DayPlayStore.KEY_AUTOPLAY_RADIO, it.toString())
                    }
                    ToggleRow("Cross-source fallback for broken extensions", b(DayPlayStore.KEY_CROSS_SOURCE_FALLBACK, true)) {
                        app.store.setSetting(DayPlayStore.KEY_CROSS_SOURCE_FALLBACK, it.toString())
                    }
                }
            }
            item {
                SectionCard("YouTube & Extras") {
                    ToggleRow("SponsorBlock auto-skip (Music & Video)", b(DayPlayStore.KEY_SPONSORBLOCK, true)) { app.store.setSetting(DayPlayStore.KEY_SPONSORBLOCK, it.toString()) }
                    ToggleRow("DeArrow clean titles", b(DayPlayStore.KEY_DEARROW, false)) { app.store.setSetting(DayPlayStore.KEY_DEARROW, it.toString()) }
                    ToggleRow("Show Shorts in Video Mode", b("video.show_shorts", false)) { app.store.setSetting("video.show_shorts", it.toString()) }
                    var canvasUrl by remember { mutableStateOf(app.store.getSetting(DayPlayStore.KEY_CANVAS_ENDPOINT)) }
                    OutlinedTextField(value = canvasUrl, onValueChange = { canvasUrl = it; app.store.setSetting(DayPlayStore.KEY_CANVAS_ENDPOINT, it) }, label = { Text("Canvas Endpoint Template (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    var lfmKey by remember { mutableStateOf(app.store.getSetting(DayPlayStore.KEY_LASTFM_KEY)) }
                    OutlinedTextField(value = lfmKey, onValueChange = { lfmKey = it; app.store.setSetting(DayPlayStore.KEY_LASTFM_KEY, it) }, label = { Text("Last.fm API Key (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    var lfmSecret by remember { mutableStateOf(app.store.getSecret(DayPlayStore.KEY_LASTFM_SECRET)) }
                    OutlinedTextField(value = lfmSecret, onValueChange = { lfmSecret = it; app.store.setSecret(DayPlayStore.KEY_LASTFM_SECRET, it) }, label = { Text("Last.fm Secret (encrypted)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    var lfmSess by remember { mutableStateOf(app.store.getSecret(DayPlayStore.KEY_LASTFM_SESSION)) }
                    OutlinedTextField(value = lfmSess, onValueChange = { lfmSess = it; app.store.setSecret(DayPlayStore.KEY_LASTFM_SESSION, it) }, label = { Text("Last.fm Session Key (encrypted)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    var shazamUrl by remember { mutableStateOf(app.store.getSetting(DayPlayStore.KEY_SHAZAM_ENDPOINT)) }
                    OutlinedTextField(value = shazamUrl, onValueChange = { shazamUrl = it; app.store.setSetting(DayPlayStore.KEY_SHAZAM_ENDPOINT, it) }, label = { Text("Song Recognition Endpoint (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
            item {
                SectionCard("Qobuz Credentials (Optional)") {
                    var appId by remember { mutableStateOf(app.store.getSecret(DayPlayStore.KEY_QOBUZ_APP_ID)) }
                    var token by remember { mutableStateOf(app.store.getSecret(DayPlayStore.KEY_QOBUZ_TOKEN)) }
                    OutlinedTextField(value = appId, onValueChange = { appId = it; app.store.setSecret(DayPlayStore.KEY_QOBUZ_APP_ID, it) }, label = { Text("Qobuz App ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = token, onValueChange = { token = it; app.store.setSecret(DayPlayStore.KEY_QOBUZ_TOKEN, it) }, label = { Text("Qobuz User Auth Token") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
            item {
                SectionCard("Self-Hosted Music Servers (${servers.size})", trailing = {
                    IconButton(onClick = { showAddServer = true }) { Icon(Icons.Rounded.Add, "Add Server", tint = MaterialTheme.colorScheme.onSurface) }
                }) {
                    if (servers.isEmpty()) Text("Subsonic, OpenSubsonic, Navidrome, Jellyfin, Emby, Plex, Ampache", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    servers.forEach { s ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(s.name, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text("${s.kind.label} • ${s.baseUrl}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { app.store.removeServer(s.id); app.registry.rebuildProviderList() }) {
                                Icon(Icons.Rounded.Delete, "Remove", tint = DayPlayColors.Danger)
                            }
                        }
                    }
                }
            }
            item {
                SectionCard("Radio M3U Playlists (${radioFeeds.size})", trailing = {
                    IconButton(onClick = { showAddRadio = true }) { Icon(Icons.Rounded.Add, "Add Radio M3U", tint = MaterialTheme.colorScheme.onSurface) }
                }) {
                    radioFeeds.forEach { u ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(u, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                            IconButton(onClick = { app.store.removeRadioFeed(u) }) { Icon(Icons.Rounded.Delete, "Remove", tint = DayPlayColors.Danger) }
                        }
                    }
                }
            }
            item {
                SectionCard("Podcast RSS Feeds (${podcastFeeds.size})", trailing = {
                    IconButton(onClick = { showAddPodcast = true }) { Icon(Icons.Rounded.Add, "Add RSS", tint = MaterialTheme.colorScheme.onSurface) }
                }) {
                    podcastFeeds.forEach { u ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(u, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                            IconButton(onClick = { app.store.removePodcastFeed(u) }) { Icon(Icons.Rounded.Delete, "Remove", tint = DayPlayColors.Danger) }
                        }
                    }
                }
            }
            item {
                SectionCard("Custom Scrapers (${scrapers.size})", trailing = {
                    IconButton(onClick = { showAddScraper = true }) { Icon(Icons.Rounded.Add, "Add Scraper", tint = MaterialTheme.colorScheme.onSurface) }
                }) {
                    scrapers.forEach { sc ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sc.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            IconButton(onClick = { app.store.removeScraper(sc.id); app.registry.rebuildProviderList() }) {
                                Icon(Icons.Rounded.Delete, "Remove", tint = DayPlayColors.Danger)
                            }
                        }
                    }
                }
            }
            item {
                SectionCard("About & Open-Source Licenses") {
                    Text("Day Play v${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA.take(7)})", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        "Package: com.raceanime.dayplay\nLicense: GPL-3.0\nEcho Host SDK: ${BuildConfig.ECHO_HOST_VERSION} • Legacy SDK: ${BuildConfig.ECHO_COMMON_VERSION}\nSee CREDITS.md in repository for upstream attributions.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showGoogleDialog) {
        GoogleAccountDialog(
            app = app,
            onDismiss = { showGoogleDialog = false },
        )
    }

    if (showAddServer) {
        var kind by remember { mutableStateOf(ServerKind.NAVIDROME) }
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var user by remember { mutableStateOf("") }
        var secret by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddServer = false },
            title = { Text("Add Music Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(ServerKind.NAVIDROME, ServerKind.SUBSONIC, ServerKind.JELLYFIN, ServerKind.PLEX).forEach { k ->
                            FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.name) })
                        }
                    }
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Base URL (https://...)") }, singleLine = true)
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Username (Subsonic/Navidrome)") }, singleLine = true)
                    OutlinedTextField(value = secret, onValueChange = { secret = it }, label = { Text("Password or API Token") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (url.isNotBlank()) {
                        app.store.upsertServer(ServerConfig(UUID.randomUUID().toString().take(8), kind, name.ifBlank { kind.label }, url.trim(), user.trim(), secret.trim(), if (kind in setOf(ServerKind.JELLYFIN, ServerKind.EMBY, ServerKind.PLEX)) secret.trim() else ""))
                        app.registry.rebuildProviderList()
                    }
                    showAddServer = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showAddServer = false }) { Text("Cancel") } },
        )
    }

    if (showAddRadio) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddRadio = false },
            title = { Text("Add M3U / M3U8 Radio URL") },
            text = { OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Playlist URL") }, singleLine = true) },
            confirmButton = { Button(onClick = { app.store.addRadioFeed(url); showAddRadio = false }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { showAddRadio = false }) { Text("Cancel") } },
        )
    }

    if (showAddPodcast) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddPodcast = false },
            title = { Text("Add RSS / Atom Podcast Feed") },
            text = { OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Feed URL") }, singleLine = true) },
            confirmButton = { Button(onClick = { app.store.addPodcastFeed(url); showAddPodcast = false }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { showAddPodcast = false }) { Text("Cancel") } },
        )
    }

    if (showAddScraper) {
        var name by remember { mutableStateOf("") }
        var searchUrl by remember { mutableStateOf("") }
        var itemsPath by remember { mutableStateOf("items") }
        var streamPath by remember { mutableStateOf("url") }
        AlertDialog(
            onDismissRequest = { showAddScraper = false },
            title = { Text("Add Custom Scraper") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(value = searchUrl, onValueChange = { searchUrl = it }, label = { Text("Search URL ({query})") }, singleLine = true)
                    OutlinedTextField(value = itemsPath, onValueChange = { itemsPath = it }, label = { Text("Items JSON path") }, singleLine = true)
                    OutlinedTextField(value = streamPath, onValueChange = { streamPath = it }, label = { Text("Stream URL JSON path") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (searchUrl.isNotBlank()) {
                        app.store.upsertScraper(CustomScraperConfig(UUID.randomUUID().toString().take(8), name.ifBlank { "Scraper" }, searchUrl.trim(), streamPath.trim(), itemsJsonPath = itemsPath.trim()))
                        app.registry.rebuildProviderList()
                    }
                    showAddScraper = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showAddScraper = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
