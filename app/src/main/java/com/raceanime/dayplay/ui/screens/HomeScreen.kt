package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.AppMode
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.ui.components.AccountAvatarButton
import com.raceanime.dayplay.ui.components.GlassCard
import com.raceanime.dayplay.ui.components.GoogleAccountDialog
import com.raceanime.dayplay.ui.components.ModeTogglePill
import com.raceanime.dayplay.ui.components.ShelfSection
import com.raceanime.dayplay.ui.components.SourceSwitcherBar
import com.raceanime.dayplay.ui.theme.DayPlayColors
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    app: DayPlayApp,
    mode: AppMode,
    onModeChange: (AppMode) -> Unit,
    onOpenSettings: () -> Unit,
    onSearchInProvider: (String) -> Unit,
    onItemClick: (FeedItem) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val allProviders by app.registry.providers.collectAsState()
    val account by app.googleAuth.state.collectAsState()
    val playableProviders = remember(allProviders) {
        allProviders.filter { p ->
            (p is HomeProvider && ProviderCapability.HOME in p.capabilities) ||
                (p is SearchProvider && ProviderCapability.TRACK in p.capabilities)
        }
    }
    var selectedProviderId by remember { mutableStateOf(playableProviders.firstOrNull()?.id ?: "ytmusic") }
    var shelves by remember { mutableStateOf(app.feedCache.getValidMusic(selectedProviderId).orEmpty()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAccountDialog by remember { mutableStateOf(false) }

    val selectedProvider = playableProviders.firstOrNull { it.id == selectedProviderId } ?: playableProviders.firstOrNull()

    suspend fun loadSelected(forceRefresh: Boolean = false) {
        val provider = selectedProvider ?: return
        selectedProviderId = provider.id
        if (provider !is HomeProvider || ProviderCapability.HOME !in provider.capabilities) {
            shelves = emptyList()
            error = null
            loading = false
            return
        }
        if (!forceRefresh) {
            app.feedCache.getValidMusic(provider.id)?.let { cached ->
                shelves = cached
                error = null
                loading = false
                return
            }
        }
        loading = true
        error = null
        runCatching { provider.loadHome(cursor = if (forceRefresh) "refresh" else null) }
            .onSuccess {
                shelves = it.items
                app.feedCache.putMusic(provider.id, it.items)
            }
            .onFailure { error = it.message ?: it::class.java.simpleName }
        loading = false
    }

    LaunchedEffect(selectedProviderId, playableProviders.size, account.isSignedIn) {
        loadSelected(false)
    }

    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(modifier = Modifier.fillMaxSize()) {
        // Anchored opaque top header so scrolling never slices "Day Play" or floats pills over art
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
                    IconButton(onClick = { scope.launch { loadSelected(true) } }, modifier = Modifier.size(44.dp)) {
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
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModeTogglePill(mode = mode, onModeChange = onModeChange)
            }
            Spacer(Modifier.height(6.dp))
            SourceSwitcherBar(
                providers = playableProviders,
                selectedId = selectedProvider?.id ?: selectedProviderId,
                onSelect = { selectedProviderId = it },
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
                .clip(RoundedCornerShape(0.dp)),
            contentPadding = PaddingValues(top = 6.dp, bottom = 220.dp + navBottom),
        ) {

        if (loading) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
        } else if (error != null) {
            item {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Could not load feed", style = MaterialTheme.typography.titleMedium, color = DayPlayColors.Danger)
                    Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { scope.launch { loadSelected(true) } }) { Text("Retry") }
                }
            }
        } else if (shelves.isEmpty() && selectedProvider != null && selectedProvider !is HomeProvider) {
            item {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(selectedProvider.name, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        "This source doesn't publish a Home feed, or requires a search query.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { onSearchInProvider(selectedProvider.id) }) {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Text("  Search in ${selectedProvider.name}")
                    }
                }
            }
        } else if (shelves.isEmpty()) {
            item {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No items yet", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        "Try switching sources above, signing in with Google, scanning Local Audio, or enabling verified extensions.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            val heroItem = shelves.firstOrNull()?.items?.firstOrNull()
            if (heroItem != null) {
                item(key = "hero_pick") {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clickable { onItemClick(heroItem) },
                        shape = RoundedCornerShape(24.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            ) {
                                if (!heroItem.artworkUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = heroItem.artworkUrl,
                                        contentDescription = heroItem.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "QUICK PICK",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    heroItem.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (heroItem.subtitle.isNotBlank()) {
                                    Text(
                                        heroItem.subtitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            FilledIconButton(
                                onClick = { onItemClick(heroItem) },
                                shape = CircleShape,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play")
                            }
                        }
                    }
                }
            }
            items(shelves, key = { it.id }) { shelf ->
                ShelfSection(
                    shelf = shelf,
                    onItemClick = onItemClick,
                    onItemWithQueue = { item, queue ->
                        val t = item.track
                        if (t != null) {
                            app.playerController.playTrack(t, queue, queue.indexOf(t).coerceAtLeast(0))
                        } else {
                            onItemClick(item)
                        }
                    },
                )
            }
        }
        }
    }

    if (showAccountDialog) {
        GoogleAccountDialog(
            app = app,
            onDismiss = { showAccountDialog = false },
            onSignedInChanged = { scope.launch { loadSelected(true) } },
        )
    }
}
