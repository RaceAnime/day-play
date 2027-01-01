package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.AppMode
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.SearchProvider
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
    // Include ALL enabled playable media providers (built-ins + installed extensions + servers), excluding utility-only plugins
    val playableProviders = remember(allProviders) {
        allProviders.filter { p ->
            (p is HomeProvider && ProviderCapability.HOME in p.capabilities) ||
                (p is SearchProvider && ProviderCapability.TRACK in p.capabilities)
        }
    }
    var selectedProviderId by remember { mutableStateOf(playableProviders.firstOrNull()?.id ?: "ytmusic") }
    var shelves by remember { mutableStateOf<List<Shelf>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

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
        loading = true
        error = null
        runCatching { provider.loadHome(cursor = if (forceRefresh) "refresh" else null) }
            .onSuccess { shelves = it.items }
            .onFailure { error = it.message ?: "Failed to load home feed" }
        loading = false
    }

    LaunchedEffect(selectedProviderId, playableProviders.size) {
        loadSelected(false)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 170.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Day Play",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ModeTogglePill(mode = mode, onModeChange = onModeChange)
                    IconButton(onClick = { scope.launch { loadSelected(true) } }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = MaterialTheme.colorScheme.onBackground)
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
        }

        item {
            SourceSwitcherBar(
                providers = playableProviders,
                selectedId = selectedProvider?.id ?: selectedProviderId,
                onSelect = { selectedProviderId = it },
            )
            Spacer(Modifier.height(10.dp))
        }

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
                        "Try switching sources above, scanning Local Audio, or installing verified extensions.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(shelves, key = { it.id }) { shelf ->
                ShelfSection(shelf = shelf, onItemClick = onItemClick)
            }
        }
    }
}
