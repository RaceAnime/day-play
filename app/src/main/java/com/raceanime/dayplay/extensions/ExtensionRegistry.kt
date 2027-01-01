package com.raceanime.dayplay.extensions

import android.content.Context
import android.net.Uri
import com.raceanime.dayplay.core.extras.LyricsAggregator
import com.raceanime.dayplay.core.model.CanvasInfo
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.SearchGroup
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.LyricsProvider
import com.raceanime.dayplay.core.provider.MusicProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.StreamAugmenterProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.provider.TrackerProvider
import com.raceanime.dayplay.core.repo.AvailableExtension
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.ExtensionRepo
import com.raceanime.dayplay.core.repo.InstalledExtension
import com.raceanime.dayplay.core.repo.RepoFetchDiagnostic
import com.raceanime.dayplay.core.repo.RepoParser
import com.raceanime.dayplay.core.repo.ServerKind
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.providers.JioSaavnProvider
import com.raceanime.dayplay.providers.LocalAudioProvider
import com.raceanime.dayplay.providers.QobuzProvider
import com.raceanime.dayplay.providers.YouTubeMusicProvider
import com.raceanime.dayplay.providers.feeds.M3uRadioProvider
import com.raceanime.dayplay.providers.feeds.RssPodcastProvider
import com.raceanime.dayplay.providers.scraper.CustomScraperProvider
import com.raceanime.dayplay.providers.servers.JellyfinProvider
import com.raceanime.dayplay.providers.servers.PlexProvider
import com.raceanime.dayplay.providers.servers.SubsonicProvider
import com.raceanime.dayplay.providers.stremio.StremioAudioProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID

/**
 * Central orchestrator unifying built-in sources, servers, Stremio addons, radio, podcasts,
 * custom scrapers, Echo 2027 `.ewasm`, Echo legacy `.eapk`, ArchiveTune `.arch`, and JS plugins.
 */
class ExtensionRegistry(
    private val context: Context,
    private val store: DayPlayStore,
    private val httpClient: OkHttpClient,
    val echoWasmHost: EchoWasmHost,
    private val echoEapkLoader: EchoEapkLoader,
    private val archLoader: ArchiveTuneArchLoader,
    private val lyricsAggregator: LyricsAggregator,
) {
    private val extDir = File(context.filesDir, "extensions").apply { mkdirs() }

    val localAudio = LocalAudioProvider(context)
    val youtubeMusic = YouTubeMusicProvider(httpClient)
    val jioSaavn = JioSaavnProvider(httpClient)
    val qobuz = QobuzProvider(store, httpClient)
    val radio = M3uRadioProvider({ store.radioFeeds.value }, httpClient)
    val podcasts = RssPodcastProvider({ store.podcastFeeds.value }, httpClient)

    private val dynamicProviders = mutableMapOf<String, MusicProvider>()
    private val augmenters = mutableListOf<StreamAugmenterProvider>()

    private val _providers = MutableStateFlow<List<MusicProvider>>(emptyList())
    val providers: StateFlow<List<MusicProvider>> = _providers.asStateFlow()

    private val _pendingPermissionExt = MutableStateFlow<InstalledExtension?>(null)
    val pendingPermissionExt: StateFlow<InstalledExtension?> = _pendingPermissionExt.asStateFlow()

    suspend fun initialize() {
        rebuildProviderList()
        // Reload all enabled installed extensions
        for (ext in store.installedExtensions.value) {
            if (ext.enabled) {
                runCatching { activateExtension(ext) }
            }
        }
        rebuildProviderList()
    }

    fun rebuildProviderList() {
        val list = mutableListOf<MusicProvider>(
            youtubeMusic,
            jioSaavn,
            localAudio,
            qobuz,
            radio,
            podcasts,
        )
        store.servers.value.filter { it.enabled }.forEach { s ->
            list += when (s.kind) {
                ServerKind.SUBSONIC, ServerKind.NAVIDROME, ServerKind.AMPACHE -> SubsonicProvider(s, httpClient)
                ServerKind.JELLYFIN, ServerKind.EMBY -> JellyfinProvider(s, httpClient)
                ServerKind.PLEX -> PlexProvider(s, httpClient)
            }
        }
        store.scrapers.value.filter { it.enabled }.forEach { sc ->
            list += CustomScraperProvider(sc, httpClient)
        }
        list += dynamicProviders.values
        _providers.value = list
    }

    fun getProvider(id: String): MusicProvider? = _providers.value.firstOrNull { it.id == id }

    fun providersByCategory(cat: SourceCategory): List<MusicProvider> =
        _providers.value.filter { it.category == cat }

    suspend fun addAndSyncRepo(rawInput: String): RepoFetchDiagnostic = withContext(Dispatchers.IO) {
        val normalized = RepoParser.normalizeInputUrl(rawInput)
        val candidates = ShortCodeResolver.resolveCandidates(normalized)
        val repoId = "repo_${UUID.randomUUID().toString().take(8)}"
        var lastDiag: RepoFetchDiagnostic? = null

        for (candidate in candidates) {
            val req = Request.Builder()
                .url(candidate)
                .header("User-Agent", "DayPlay/1.0 (https://github.com/RaceAnime/day-play)")
                .build()
            val result = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body.string()
                    RepoParser.parse(
                        input = rawInput,
                        resolvedUrl = resp.request.url.toString(),
                        repoId = repoId,
                        body = body,
                        httpStatus = resp.code,
                        contentType = resp.header("Content-Type"),
                    )
                }
            }.getOrElse { err ->
                val diag = RepoFetchDiagnostic(
                    timestampMs = System.currentTimeMillis(),
                    input = rawInput,
                    resolvedUrl = candidate,
                    error = err.message ?: "Network error",
                )
                store.appendDiagnostic(diag)
                lastDiag = diag
                continue
            }

            store.appendDiagnostic(result.diagnostic)
            lastDiag = result.diagnostic
            if (result.extensions.isNotEmpty()) {
                val repo = ExtensionRepo(
                    id = repoId,
                    name = result.repoName ?: candidate.substringAfterLast('/'),
                    inputUrl = rawInput,
                    resolvedUrl = result.diagnostic.resolvedUrl,
                    formatHint = result.format,
                    lastSyncedMs = System.currentTimeMillis(),
                    extensionCount = result.extensions.size,
                )
                store.upsertRepo(repo)
                store.replaceAvailableForRepo(repoId, result.extensions)
                // If radio/podcast feed was added, also register URL
                when (result.format) {
                    ExtensionFormat.RADIO_M3U -> store.addRadioFeed(result.diagnostic.resolvedUrl)
                    ExtensionFormat.PODCAST_RSS -> store.addPodcastFeed(result.diagnostic.resolvedUrl)
                    else -> Unit
                }
                return@withContext result.diagnostic
            }
        }
        val finalDiag = lastDiag ?: RepoFetchDiagnostic(
            timestampMs = System.currentTimeMillis(),
            input = rawInput,
            resolvedUrl = normalized,
            error = "Could not resolve any extensions from input",
        )
        finalDiag
    }

    suspend fun syncRepo(repo: ExtensionRepo): RepoFetchDiagnostic = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(repo.resolvedUrl).header("User-Agent", "DayPlay/1.0").build()
        val parsed = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                RepoParser.parse(
                    input = repo.inputUrl,
                    resolvedUrl = resp.request.url.toString(),
                    repoId = repo.id,
                    body = resp.body.string(),
                    httpStatus = resp.code,
                    contentType = resp.header("Content-Type"),
                )
            }
        }.getOrElse { err ->
            val d = RepoFetchDiagnostic(System.currentTimeMillis(), repo.inputUrl, repo.resolvedUrl, error = err.message)
            store.upsertRepo(repo.copy(lastError = err.message, lastSyncedMs = System.currentTimeMillis()))
            store.appendDiagnostic(d)
            return@withContext d
        }
        store.appendDiagnostic(parsed.diagnostic)
        if (parsed.extensions.isNotEmpty()) {
            store.replaceAvailableForRepo(repo.id, parsed.extensions)
            store.upsertRepo(
                repo.copy(
                    name = parsed.repoName ?: repo.name,
                    extensionCount = parsed.extensions.size,
                    lastSyncedMs = System.currentTimeMillis(),
                    lastError = null,
                ),
            )
        } else {
            store.upsertRepo(repo.copy(lastSyncedMs = System.currentTimeMillis(), lastError = parsed.diagnostic.error))
        }
        parsed.diagnostic
    }

    suspend fun installAvailable(item: AvailableExtension): Result<InstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            if (item.format == ExtensionFormat.STREMIO) {
                val installed = InstalledExtension(
                    id = item.id,
                    packageId = item.packageId,
                    name = item.name,
                    version = item.version,
                    format = ExtensionFormat.STREMIO,
                    filePath = item.downloadUrl,
                    sourceUrl = item.downloadUrl,
                    repoId = item.repoId,
                    description = item.description,
                    iconUrl = item.iconUrl,
                    language = item.language,
                    installedAtMs = System.currentTimeMillis(),
                )
                store.upsertInstalledExtension(installed)
                activateExtension(installed)
                rebuildProviderList()
                return@runCatching installed
            }

            if (item.format == ExtensionFormat.RADIO_M3U) {
                store.addRadioFeed(item.downloadUrl)
                val inst = InstalledExtension(item.id, item.packageId, item.name, item.version, 1, ExtensionFormat.RADIO_M3U, item.downloadUrl, item.downloadUrl, item.repoId, item.description)
                store.upsertInstalledExtension(inst)
                return@runCatching inst
            }
            if (item.format == ExtensionFormat.PODCAST_RSS) {
                store.addPodcastFeed(item.downloadUrl)
                val inst = InstalledExtension(item.id, item.packageId, item.name, item.version, 1, ExtensionFormat.PODCAST_RSS, item.downloadUrl, item.downloadUrl, item.repoId, item.description)
                store.upsertInstalledExtension(inst)
                return@runCatching inst
            }

            val ext = item.format.fileExtension.ifBlank { "bin" }
            val target = File(extDir, "${item.id}_${item.versionCode}.$ext")
            val req = Request.Builder().url(item.downloadUrl).header("User-Agent", "DayPlay/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed: HTTP ${resp.code}")
                target.writeBytes(resp.body.bytes())
            }
            importLocalFile(target, sourceUrl = item.downloadUrl, repoId = item.repoId).getOrThrow()
        }
    }

    suspend fun importLocalUri(uri: Uri, displayName: String): Result<InstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(extDir, safeName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: error("Could not read selected file")
            importLocalFile(target).getOrThrow()
        }
    }

    suspend fun importLocalFile(file: File, sourceUrl: String? = null, repoId: String? = null): Result<InstalledExtension> =
        withContext(Dispatchers.IO) {
            runCatching {
                val lower = file.name.lowercase()
                val installed = when {
                    lower.endsWith(".ewasm") -> echoWasmHost.inspectPackage(file)
                    lower.endsWith(".eapk") -> echoEapkLoader.parseManifest(file)
                    lower.endsWith(".arch") -> archLoader.inspect(file)
                    lower.endsWith(".js") -> InstalledExtension(
                        id = file.nameWithoutExtension,
                        packageId = file.nameWithoutExtension,
                        name = file.nameWithoutExtension,
                        version = "1.0.0",
                        format = ExtensionFormat.JS_PLUGIN,
                        filePath = file.absolutePath,
                        description = "Generic QuickJS music plugin",
                        installedAtMs = System.currentTimeMillis(),
                    )
                    lower.endsWith(".m3u") || lower.endsWith(".m3u8") -> {
                        store.addRadioFeed("file://${file.absolutePath}")
                        InstalledExtension(file.nameWithoutExtension, file.nameWithoutExtension, file.nameWithoutExtension, "1.0.0", 1, ExtensionFormat.RADIO_M3U, file.absolutePath)
                    }
                    lower.endsWith(".apk") || lower.endsWith(".jar") -> LocalApkJarInspector.inspect(context, file).extension
                    else -> error("Unsupported extension file type: ${file.name}")
                }.copy(sourceUrl = sourceUrl, repoId = repoId)

                store.upsertInstalledExtension(installed)
                // Show permission approval dialog for .ewasm extensions declaring sensitive capabilities
                if (installed.format == ExtensionFormat.EWASM && installed.requestedPermissions.isNotEmpty() && installed.approvedPermissions.isEmpty()) {
                    _pendingPermissionExt.value = installed
                }
                activateExtension(installed)
                rebuildProviderList()
                installed
            }
        }

    suspend fun approvePermissions(extId: String, approved: Set<String>) {
        val ext = store.installedExtensions.value.firstOrNull { it.id == extId } ?: return
        val updated = ext.copy(approvedPermissions = approved)
        store.upsertInstalledExtension(updated)
        _pendingPermissionExt.value = null
        echoWasmHost.unload(extId)
        activateExtension(updated)
        rebuildProviderList()
    }

    fun dismissPermissionPrompt() {
        _pendingPermissionExt.value = null
    }

    suspend fun toggleExtensionEnabled(ext: InstalledExtension, enabled: Boolean) {
        val updated = ext.copy(enabled = enabled)
        store.upsertInstalledExtension(updated)
        if (enabled) {
            activateExtension(updated)
        } else {
            deactivateExtension(updated)
        }
        rebuildProviderList()
    }

    suspend fun uninstallExtension(ext: InstalledExtension) {
        deactivateExtension(ext)
        store.removeInstalledExtension(ext.id)
        if (ext.format !in setOf(ExtensionFormat.STREMIO, ExtensionFormat.RADIO_M3U, ExtensionFormat.PODCAST_RSS)) {
            runCatching { File(ext.filePath).delete() }
        }
        rebuildProviderList()
    }

    private suspend fun activateExtension(ext: InstalledExtension) {
        val res: Result<MusicProvider?> = when (ext.format) {
            ExtensionFormat.EWASM -> echoWasmHost.loadExtension(ext)
            ExtensionFormat.EAPK -> echoEapkLoader.loadExtension(ext)
            ExtensionFormat.ARCH -> archLoader.load(ext)
            ExtensionFormat.JS_PLUGIN -> Result.success(GenericJsPluginProvider(ext, httpClient))
            ExtensionFormat.STREMIO -> Result.success(
                StremioAudioProvider("stremio_${ext.id}", ext.name, ext.sourceUrl ?: ext.filePath, httpClient, ext.description, ext.iconUrl),
            )
            else -> Result.success(null)
        }
        res.onSuccess { provider ->
            if (provider != null) {
                if (provider is StreamAugmenterProvider) {
                    augmenters.removeAll { it.id == provider.id }
                    augmenters += provider
                } else {
                    dynamicProviders[provider.id] = provider
                }
                store.upsertInstalledExtension(ext.copy(loadError = null))
            }
        }.onFailure { err ->
            store.upsertInstalledExtension(ext.copy(loadError = err.message ?: "Load failed"))
        }
    }

    private suspend fun deactivateExtension(ext: InstalledExtension) {
        when (ext.format) {
            ExtensionFormat.EWASM -> {
                echoWasmHost.unload(ext.id)
                dynamicProviders.remove("ewasm_${ext.id}")
            }
            ExtensionFormat.EAPK -> dynamicProviders.remove("eapk_${ext.id}")
            ExtensionFormat.ARCH -> augmenters.removeAll { it.id == "arch_${ext.id}" }
            ExtensionFormat.JS_PLUGIN -> dynamicProviders.remove("js_${ext.id}")
            ExtensionFormat.STREMIO -> dynamicProviders.remove("stremio_${ext.id}")
            else -> Unit
        }
    }

    suspend fun resolveStream(track: Track): StreamInfo {
        // 1. Try installed .arch stream augmenters first (e.g., lossless upgrades)
        for (aug in augmenters) {
            val match = runCatching { aug.findMatchingStream(track) }.getOrNull()
            if (match != null) return match
        }
        // 2. Direct stream URL if already embedded (e.g. radio/podcast/scraper)
        val direct = track.streamUrl
        if (!direct.isNullOrBlank()) {
            return StreamInfo(direct, headers = track.headers, mimeType = track.mimeType, sourceProviderId = track.providerId)
        }
        // 3. Originating provider
        val provider = getProvider(track.providerId) as? TrackProvider
            ?: error("Provider '${track.providerId}' is not active or does not support audio playback.")
        return provider.resolveStream(track)
    }

    suspend fun fetchLyrics(track: Track): LyricsResult? {
        // 1. Originating provider (local .lrc or extension LyricsClient)
        (getProvider(track.providerId) as? LyricsProvider)?.let { lp ->
            runCatching { lp.getLyrics(track) }.getOrNull()?.let { return it }
        }
        // 2. Enabled multi-source lyrics aggregators
        val sources = buildList {
            if (store.getBool(DayPlayStore.KEY_LYRICS_BETTER, true)) add(LyricsAggregator.Source.BETTERLYRICS)
            if (store.getBool(DayPlayStore.KEY_LYRICS_PAXSENIX, true)) add(LyricsAggregator.Source.PAXSENIX)
            if (store.getBool(DayPlayStore.KEY_LYRICS_LRCLIB, true)) add(LyricsAggregator.Source.LRCLIB)
            if (store.getBool(DayPlayStore.KEY_LYRICS_KUGOU, true)) add(LyricsAggregator.Source.KUGOU)
        }
        if (sources.isEmpty()) return null
        return lyricsAggregator.fetchBest(track, sources)
    }

    suspend fun resolveCanvas(track: Track): CanvasInfo? {
        for (aug in augmenters) {
            runCatching { aug.findMatchingCanvas(track) }.getOrNull()?.let { return it }
        }
        return null
    }

    suspend fun notifyTrackerStart(track: Track) {
        _providers.value.filterIsInstance<TrackerProvider>().forEach { runCatching { it.onTrackStarted(track) } }
    }

    suspend fun notifyTrackerProgress(track: Track, posMs: Long, durMs: Long, isPlaying: Boolean) {
        _providers.value.filterIsInstance<TrackerProvider>().forEach { runCatching { it.onPlaybackProgress(track, posMs, durMs, isPlaying) } }
    }

    suspend fun notifyTrackerDone(track: Track) {
        _providers.value.filterIsInstance<TrackerProvider>().forEach { runCatching { it.onTrackCompleted(track) } }
    }

    suspend fun globalSearch(
        query: String,
        categoryFilter: SourceCategory? = null,
        singleProviderId: String? = null,
    ): List<SearchGroup> = coroutineScope {
        val targets = _providers.value.filterIsInstance<SearchProvider>().filter { p ->
            when {
                singleProviderId != null -> p.id == singleProviderId
                categoryFilter != null -> p.category == categoryFilter
                else -> true
            }
        }
        targets.map { p ->
            async(Dispatchers.IO) {
                val start = System.currentTimeMillis()
                try {
                    val page = p.search(query)
                    SearchGroup(p.id, p.name, p.category, page.items, durationMs = System.currentTimeMillis() - start)
                } catch (e: Exception) {
                    SearchGroup(p.id, p.name, p.category, emptyList(), error = e.message, durationMs = System.currentTimeMillis() - start)
                }
            }
        }.awaitAll()
    }
}
