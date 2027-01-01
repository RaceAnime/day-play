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
import androidx.compose.material.icons.rounded.Settings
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
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.provider.HomeProvider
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
    onItemClick: (FeedItem) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val allProviders by app.registry.providers.collectAsState()
    val homeProviders = remember(allProviders) { allProviders.filterIsInstance<HomeProvider>() }
    var selectedProviderId by remember { mutableStateOf(homeProviders.firstOrNull()?.id ?: "ytmusic") }
    var shelves by remember { mutableStateOf<List<Shelf>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun loadSelected(forceRefresh: Boolean = false) {
        val provider = homeProviders.firstOrNull { it.id == selectedProviderId } ?: homeProviders.firstOrNull() ?: return
        selectedProviderId = provider.id
        loading = true
        error = null
        runCatching { provider.loadHome(cursor = if (forceRefresh) "refresh" else null) }
            .onSuccess { shelves = it.items }
            .onFailure { error = it.message ?: "Failed to load home feed" }
        loading = false
    }

    LaunchedEffect(selectedProviderId, homeProviders.size) {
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
                    fontWeight = FontWeight.Bold,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ModeTogglePill(mode = mode, onModeChange = onModeChange)
                    IconButton(onClick = { scope.launch { loadSelected(true) } }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                }
            }
        }

        item {
            SourceSwitcherBar(
                providers = homeProviders,
                selectedId = selectedProviderId,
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
                Column(modifier = Modifier.padding(24.dp)) {
                    Text("Could not load feed", style = MaterialTheme.typography.titleMedium, color = DayPlayColors.Danger)
                    Spacer(Modifier.height(4.dp))
                    Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = DayPlayColors.TextSecondary)
                }
            }
        } else if (shelves.isEmpty()) {
            item {
                Column(modifier = Modifier.padding(24.dp)) {
                    Text("No items yet", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Try switching sources above, scanning Local Audio, or adding extensions / servers in the Extensions tab.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DayPlayColors.TextSecondary,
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
