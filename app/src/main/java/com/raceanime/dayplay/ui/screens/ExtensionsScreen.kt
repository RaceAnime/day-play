package com.raceanime.dayplay.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raceanime.dayplay.DayPlayApp
import com.raceanime.dayplay.core.model.SettingItem
import com.raceanime.dayplay.core.model.SettingKind
import com.raceanime.dayplay.core.provider.SettingsProvider
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.InstalledExtension
import com.raceanime.dayplay.extensions.InstallFailureException
import com.raceanime.dayplay.ui.components.GlassCard
import com.raceanime.dayplay.ui.theme.DayPlayColors
import kotlinx.coroutines.launch

@Composable
fun ExtensionsScreen(app: DayPlayApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val repos by app.store.repos.collectAsState()
    val available by app.store.availableExtensions.collectAsState()
    val installed by app.store.installedExtensions.collectAsState()
    val diagnostics by app.store.diagnostics.collectAsState()
    val pendingPerm by app.registry.pendingPermissionExt.collectAsState()

    var tab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var langFilter by remember { mutableStateOf("all") }
    var showAddRepo by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var installErrorDetail by remember { mutableStateOf<InstallFailureException?>(null) }
    var settingsExt by remember { mutableStateOf<InstalledExtension?>(null) }

    val multiFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var ok = 0
            var fail = 0
            for (uri in uris) {
                val name = queryDisplayName(context, uri) ?: "extension_${System.currentTimeMillis()}"
                app.registry.importLocalUri(uri, name)
                    .onSuccess { ok++ }
                    .onFailure {
                        fail++
                        statusMessage = "Failed importing $name: ${it.message}"
                    }
            }
            if (fail == 0) statusMessage = "Imported $ok extension file(s)."
        }
    }

    val backupExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            scope.launch {
                app.backupManager.exportToUri(uri)
                    .onSuccess { bytes -> statusMessage = "Exported backup (${bytes / 1024} KB)." }
                    .onFailure { statusMessage = "Export failed: ${it.message}" }
            }
        }
    }

    val backupImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                app.backupManager.importFromUri(uri)
                    .onSuccess { b -> statusMessage = "Restored ${b.repos.size} repos, ${b.playlists.size} playlists." }
                    .onFailure { statusMessage = "Restore failed: ${it.message}" }
            }
        }
    }

    val languages = remember(available, installed) {
        (listOf("all") + available.map { it.language } + installed.map { it.language }).distinct()
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Extensions",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
            )
            Row {
                IconButton(onClick = { showDiagnostics = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.BugReport, contentDescription = "Repo Diagnostics", tint = MaterialTheme.colorScheme.onBackground)
                }
                IconButton(onClick = { multiFilePicker.launch(arrayOf("*/*")) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = "Import Local File", tint = MaterialTheme.colorScheme.onBackground)
                }
                IconButton(onClick = { showAddRepo = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add Repo", tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }

        if (statusMessage != null) {
            val isError = installErrorDetail != null || statusMessage.orEmpty().startsWith("Install failed") || statusMessage.orEmpty().startsWith("Failed")
            Text(
                text = statusMessage.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) DayPlayColors.Danger else DayPlayColors.Teal,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            placeholder = { Text("Filter extensions, repos, formats…", color = MaterialTheme.colorScheme.onSurfaceVariant) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(languages) { lang ->
                FilterChip(selected = langFilter == lang, onClick = { langFilter = lang }, label = { Text(lang.uppercase()) })
            }
        }

        val tabs = listOf("Manage", "Repos (${repos.size})", "Available (${available.size})", "Installed (${installed.size})", "Backup")
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 16.dp) {
            tabs.forEachIndexed { idx, label ->
                Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(label) })
            }
        }

        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 210.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                0 -> {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Supported Extension Runtimes", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    "• Echo 2027 .ewasm (NanoWasm/WASI + sandbox permissions)\n" +
                                        "• Echo Legacy .eapk (isolated DexClassLoader + .so extraction)\n" +
                                        "• ArchiveTune .arch (QuickJS + Web API polyfills)\n" +
                                        "• Generic JS plugins.json (QuickJS)\n" +
                                        "• Stremio audio addons (manifest.json / stremio://)\n" +
                                        "• Local .apk / .jar inspection + M3U radio + RSS podcasts",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { showAddRepo = true }) { Text("Add Repo") }
                                    OutlinedButton(onClick = { multiFilePicker.launch(arrayOf("*/*")) }) { Text("Import Files") }
                                    OutlinedButton(onClick = {
                                        val removed = app.registry.purgeBrokenInstalls()
                                        statusMessage = "Cleared $removed broken/stub install(s)."
                                    }) {
                                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Clean")
                                    }
                                }
                            }
                        }
                    }
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                StatPill("Repos", repos.size.toString())
                                StatPill("Available", available.size.toString())
                                StatPill("Installed", installed.size.toString())
                                StatPill("Logs", diagnostics.size.toString())
                            }
                        }
                    }
                }
                1 -> {
                    if (repos.isEmpty()) item { EmptyHint("No repositories added yet. Tap + to add a remote Echo, .arch, JS, Stremio, M3U, or RSS URL.") }
                    items(repos, key = { it.id }) { repo ->
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Row(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(repo.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                    Text(repo.resolvedUrl, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                    Text(
                                        repo.lastError ?: "${repo.extensionCount} extensions • ${repo.formatHint?.label ?: "Auto"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (repo.lastError != null) DayPlayColors.Danger else DayPlayColors.Teal,
                                    )
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        val d = app.registry.syncRepo(repo)
                                        statusMessage = d.error ?: "Synced ${d.parsedCount} extensions from ${repo.name}."
                                    }
                                }) { Icon(Icons.Rounded.Refresh, contentDescription = "Sync", tint = MaterialTheme.colorScheme.onSurface) }
                                IconButton(onClick = { app.store.removeRepo(repo.id) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Remove", tint = DayPlayColors.Danger)
                                }
                            }
                        }
                    }
                }
                2 -> {
                    val filtered = available.filter { item ->
                        (langFilter == "all" || item.language.equals(langFilter, true)) &&
                            (search.isBlank() || item.name.contains(search, true) || item.description.contains(search, true) || item.role.label.contains(search, true))
                    }
                    if (filtered.isEmpty()) item { EmptyHint("No available extensions match. Add or sync a repo in the Repos tab — check Diagnostics if a repo returned 0 items.") }
                    items(filtered, key = { "${it.repoId}_${it.id}" }) { item ->
                        val isInstalled = installed.any { it.id == item.id }
                        val badgeLabel = when (item.format) {
                            ExtensionFormat.ECHO_INDEX -> "Echo • ${item.role.label}"
                            else -> "${item.format.label} • ${item.role.label}"
                        }
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Row(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${item.name}  ${formatVersion(item.version)}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                    Text("$badgeLabel • ${item.repoName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    if (item.description.isNotBlank()) {
                                        Text(item.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                    }
                                    item.compatibilityNote?.let { note ->
                                        Text(
                                            note,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (item.compatibility == CompatibilityStatus.COMPATIBLE) MaterialTheme.colorScheme.onSurfaceVariant else DayPlayColors.Warning,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            statusMessage = "Resolving & downloading ${item.name}…"
                                            installErrorDetail = null
                                            app.registry.installAvailable(item)
                                                .onSuccess {
                                                    statusMessage = if (it.loadError == null) {
                                                        "Installed ${it.name} (${it.format.label} ${formatVersion(it.version)})"
                                                    } else {
                                                        "Downloaded ${it.name} (${it.format.label}), load error: ${it.loadError}"
                                                    }
                                                }
                                                .onFailure { err ->
                                                    val detail = err as? InstallFailureException
                                                        ?: InstallFailureException(url = item.downloadUrl, message = err.message ?: "Install failed")
                                                    installErrorDetail = detail
                                                    statusMessage = "Install failed: ${detail.message}"
                                                }
                                        }
                                    },
                                    enabled = !isInstalled && item.compatibility != CompatibilityStatus.UNSUPPORTED_ATTESTATION,
                                ) {
                                    Icon(
                                        Icons.Rounded.Download,
                                        contentDescription = "Install",
                                        tint = if (!isInstalled && item.compatibility != CompatibilityStatus.UNSUPPORTED_ATTESTATION) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    )
                                }
                            }
                        }
                    }
                }
                3 -> {
                    val filtered = installed.filter { ext ->
                        (langFilter == "all" || ext.language.equals(langFilter, true)) &&
                            (search.isBlank() || ext.name.contains(search, true) || ext.description.contains(search, true))
                    }
                    if (filtered.isEmpty()) item { EmptyHint("No verified installed extensions yet. Install from Available or import a local .ewasm / .eapk / .arch / .js file.") }
                    items(filtered, key = { "${it.format.name}_${it.id}" }) { ext ->
                        val statusColor = when {
                            ext.compatibility != CompatibilityStatus.COMPATIBLE -> DayPlayColors.Warning
                            ext.loadError != null -> DayPlayColors.Warning
                            else -> DayPlayColors.Teal
                        }
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${ext.name}  ${formatVersion(ext.version)}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                        Text("${ext.format.label} • ${ext.role.label} • ${ext.compatibility.label}", style = MaterialTheme.typography.labelSmall, color = statusColor)
                                        ext.loadError?.let { err ->
                                            Text("Load error: $err", style = MaterialTheme.typography.labelSmall, color = DayPlayColors.Danger)
                                        } ?: ext.compatibilityNote?.let { note ->
                                            Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Switch(
                                        checked = ext.enabled,
                                        onCheckedChange = { checked -> scope.launch { app.registry.toggleExtensionEnabled(ext, checked) } },
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (ext.requestedPermissions.isNotEmpty() && ext.compatibility == CompatibilityStatus.COMPATIBLE) {
                                        TextButton(onClick = { scope.launch { app.registry.approvePermissions(ext.id, ext.requestedPermissions.toSet()) } }) {
                                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.width(4.dp))
                                            Text("Approve All Perms")
                                        }
                                    }
                                    TextButton(onClick = { settingsExt = ext }) {
                                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Settings")
                                    }
                                    TextButton(onClick = { scope.launch { app.registry.uninstallExtension(ext) } }) {
                                        Text("Uninstall", color = DayPlayColors.Danger)
                                    }
                                }
                            }
                        }
                    }
                }
                4 -> {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Clone & Backup (*.dpbackup)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    "Exports your library, playlists, history, extension repo URLs, servers, scrapers, radio/podcast feeds, and settings into a portable ZIP.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { backupExport.launch("dayplay-backup.dpbackup") }) { Text("Export Backup") }
                                    OutlinedButton(onClick = { backupImport.launch(arrayOf("*/*")) }) { Text("Restore Backup") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Tappable install failure debug dialog
    installErrorDetail?.let { err ->
        AlertDialog(
            onDismissRequest = { installErrorDetail = null },
            title = { Text("Install Error Details") },
            text = {
                LazyColumn(modifier = Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { Text(err.message.orEmpty(), color = DayPlayColors.Danger, fontWeight = FontWeight.SemiBold) }
                    item { Text("HTTP Status: ${err.httpStatus ?: "N/A"}", style = MaterialTheme.typography.labelLarge) }
                    item { Text("Content-Type: ${err.contentType ?: "N/A"}", style = MaterialTheme.typography.labelSmall) }
                    item { Text("URL:\n${err.url}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (err.headersSummary.isNotBlank()) {
                        item { Text("Headers:\n${err.headersSummary}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    if (err.bodySnippet.isNotBlank()) {
                        item { Text("Response snippet:\n${err.bodySnippet}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { installErrorDetail = null }) { Text("Close") } },
        )
    }

    if (showAddRepo) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddRepo = false },
            title = { Text("Add Repo URL or Short Code") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Supports Echo index (echo_extensions.json), Echo .ewasm/.eapk store JSON, ArchiveTune .arch index JSON, plugins.json, Stremio manifest.json / stremio://, GitHub owner/repo, M3U, and RSS.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(value = input, onValueChange = { input = it }, label = { Text("URL, stremio://, or owner/repo") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val v = input.trim()
                    showAddRepo = false
                    if (v.isNotEmpty()) {
                        scope.launch {
                            statusMessage = "Fetching repository…"
                            val d = app.registry.addAndSyncRepo(v)
                            statusMessage = if (d.error != null) "Repo failed (HTTP ${d.httpStatus ?: "?"}): ${d.error}" else "Added ${d.parsedCount} item(s) (${d.detectedFormat?.label ?: "auto"})."
                        }
                    }
                }) { Text("Add & Sync") }
            },
            dismissButton = { TextButton(onClick = { showAddRepo = false }) { Text("Cancel") } },
        )
    }

    if (showDiagnostics) {
        AlertDialog(
            onDismissRequest = { showDiagnostics = false },
            title = { Text("Repository Diagnostics") },
            text = {
                LazyColumn(modifier = Modifier.height(340.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (diagnostics.isEmpty()) item { Text("No repo fetches recorded yet.") }
                    items(diagnostics) { d ->
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("HTTP ${d.httpStatus ?: "ERR"} • parsed=${d.parsedCount} • ${d.detectedFormat?.label ?: "unknown"}", style = MaterialTheme.typography.labelLarge, color = if (d.error != null) DayPlayColors.Danger else DayPlayColors.Teal)
                                Text(d.resolvedUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                d.error?.let { errText -> Text(errText, style = MaterialTheme.typography.bodyMedium, color = DayPlayColors.Danger) }
                                if (d.rawSnippet.isNotBlank()) {
                                    Text(d.rawSnippet.take(220), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val removed = app.registry.purgeBrokenInstalls()
                        statusMessage = "Cleared $removed broken/stub install(s)."
                        showDiagnostics = false
                    }) { Text("Clear Broken Installs") }
                    TextButton(onClick = { app.store.clearDiagnostics() }) { Text("Clear Logs") }
                }
            },
            dismissButton = { TextButton(onClick = { showDiagnostics = false }) { Text("Close") } },
        )
    }

    pendingPerm?.let { ext ->
        val checked = remember(ext.id) { mutableStateListOf<String>().apply { addAll(ext.requestedPermissions) } }
        AlertDialog(
            onDismissRequest = { app.registry.dismissPermissionPrompt() },
            title = { Text("Permissions for ${ext.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Approve which sandboxed capabilities this .ewasm extension can use:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ext.requestedPermissions.forEach { perm ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = perm in checked,
                                onCheckedChange = { if (it) checked.add(perm) else checked.remove(perm) },
                            )
                            Text(perm, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { scope.launch { app.registry.approvePermissions(ext.id, checked.toSet()) } }) {
                    Text("Save & Reload")
                }
            },
            dismissButton = { TextButton(onClick = { app.registry.dismissPermissionPrompt() }) { Text("Keep Restricted") } },
        )
    }

    settingsExt?.let { ext ->
        val provider = app.registry.providerForInstalled(ext) as? SettingsProvider
        var schema by remember(ext.id) { mutableStateOf<List<SettingItem>>(emptyList()) }
        LaunchedEffect(ext.id) {
            schema = runCatching { provider?.getSettingsSchema().orEmpty() }.getOrDefault(emptyList())
        }
        AlertDialog(
            onDismissRequest = { settingsExt = null },
            title = { Text("${ext.name} Settings") },
            text = {
                if (schema.isEmpty()) {
                    Text("This extension exposes no custom settings schema.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        schema.forEach { s ->
                            when (s.kind) {
                                SettingKind.SWITCH -> {
                                    var v by remember { mutableStateOf(s.value.toBooleanStrictOrNull() ?: false) }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(s.title, modifier = Modifier.weight(1f))
                                        Switch(checked = v, onCheckedChange = { nv -> v = nv; scope.launch { provider?.updateSetting(s.key, nv.toString()) } })
                                    }
                                }
                                SettingKind.TEXT, SettingKind.SECRET -> {
                                    var v by remember { mutableStateOf(s.value) }
                                    OutlinedTextField(value = v, onValueChange = { v = it }, label = { Text(s.title) }, singleLine = true)
                                    TextButton(onClick = { scope.launch { provider?.updateSetting(s.key, v) } }) { Text("Save ${s.title}") }
                                }
                                SettingKind.ACTION -> Button(onClick = { scope.launch { provider?.invokeAction(s.key) } }) { Text(s.title) }
                                else -> Text("${s.title}: ${s.description}", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { settingsExt = null }) { Text("Done") } },
        )
    }
}

@Composable
private fun StatPill(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
}

private fun formatVersion(version: String): String =
    "v" + version.trim().trimStart('v', 'V').ifBlank { "1.0.0" }

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
