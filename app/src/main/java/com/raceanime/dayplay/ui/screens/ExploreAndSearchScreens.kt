package com.raceanime.dayplay.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SearchGroup
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.MusicProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.ui.components.GlassCard
import com.raceanime.dayplay.ui.components.TrackRow
import com.raceanime.dayplay.ui.theme.DayPlayColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun ExploreSourcesScreen(
    app: DayPlayApp,
    onOpenSource: (MusicProvider) -> Unit,
) {
    val providers by app.registry.providers.collectAsState()
    val playable = remember(providers) {
        providers.filter { p ->
            ProviderCapability.HOME in p.capabilities ||
                ProviderCapability.SEARCH in p.capabilities ||
                ProviderCapability.TRACK in p.capabilities
        }
    }
    val utilities = remember(providers, playable) {
        providers.filter { it !in playable }
    }
    val grouped = remember(playable) { playable.groupBy { it.category } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 170.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "Browse Sources",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Tap any playable source or installed extension to search and browse its catalog.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        grouped.forEach { (category, list) ->
            item {
                Text(category.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            items(list, key = { it.id }) { p ->
                SourceRowCard(p, isUtility = false, onClick = { onOpenSource(p) })
            }
        }
        if (utilities.isNotEmpty()) {
            item {
                Spacer(Modifier.height(6.dp))
                Text("Utility Extensions (Lyrics / Trackers / Addons)", style = MaterialTheme.typography.titleMedium, color = DayPlayColors.Teal)
            }
            items(utilities, key = { "util_${it.id}" }) { p ->
                SourceRowCard(p, isUtility = true, onClick = {})
            }
        }
    }
}

@Composable
private fun SourceRowCard(
    p: MusicProvider,
    isUtility: Boolean,
    onClick: () -> Unit,
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth().clickable(enabled = !isUtility) { onClick() },
        shape = RoundedCornerShape(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isUtility) Icons.Rounded.Extension else Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = if (isUtility) DayPlayColors.Teal else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    p.description.ifBlank { p.capabilities.joinToString(" • ") { it.name.lowercase() } },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            if (!isUtility) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun SearchScreen(
    app: DayPlayApp,
    initialProviderId: String? = null,
    onItemClick: (FeedItem) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val allProviders by app.registry.providers.collectAsState()
    val searchProviders = remember(allProviders) { allProviders.filterIsInstance<SearchProvider>() }

    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<SourceCategory?>(null) }
    var selectedProviderId by remember { mutableStateOf(initialProviderId) }
    var groups by remember { mutableStateOf<List<SearchGroup>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(initialProviderId) {
        if (initialProviderId != null) selectedProviderId = initialProviderId
    }

    fun triggerSearch() {
        val q = query.trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchJob = scope.launch {
            searching = true
            groups = app.registry.globalSearch(q, selectedCategory, selectedProviderId)
            searching = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 170.dp),
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    "Search",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                    placeholder = { Text("Search songs, artists, albums, radio…", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { searchJob?.cancel(); query = ""; groups = emptyList(); searching = false }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
                )
            }
        }

        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedCategory == null && selectedProviderId == null,
                        onClick = { selectedCategory = null; selectedProviderId = null },
                        label = { Text("All Sources") },
                    )
                }
                items(SourceCategory.entries) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat && selectedProviderId == null,
                        onClick = { selectedCategory = cat; selectedProviderId = null },
                        label = { Text(cat.label) },
                    )
                }
            }
        }

        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(searchProviders, key = { it.id }) { p ->
                    FilterChip(
                        selected = selectedProviderId == p.id,
                        onClick = { selectedProviderId = if (selectedProviderId == p.id) null else p.id },
                        label = { Text(p.name) },
                    )
                }
            }
        }

        if (searching) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        groups.forEach { group ->
            if (group.items.isNotEmpty() || group.error != null) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(group.providerName, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text(
                            group.error ?: "${group.items.size} • ${group.durationMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (group.error != null) DayPlayColors.Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val groupTracks = group.items.mapNotNull { it.track }
                items(group.items.take(15), key = { "${group.providerId}_${it.id}" }) { item ->
                    val t = item.track ?: Track(item.id, item.providerId, item.title, item.subtitle, artworkUrl = item.artworkUrl)
                    TrackRow(
                        track = t,
                        onClick = {
                            if (item.track != null && groupTracks.size > 1) {
                                app.playerController.playTrack(item.track!!, groupTracks, groupTracks.indexOf(item.track).coerceAtLeast(0))
                            } else {
                                onItemClick(item)
                            }
                        },
                    )
                }
            }
        }
    }
}
