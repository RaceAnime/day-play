package com.raceanime.dayplay.extensions

import android.content.Context
import android.net.Uri
import android.util.Log
import com.raceanime.dayplay.BuildConfig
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
import com.raceanime.dayplay.core.repo.ExtensionRole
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID

/**
 * Formats any Throwable with its class name, message, and root cause so errors are never
 * swallowed into a generic `"Load failed"` string.
 */
fun formatThrowable(err: Throwable): String {
    val chain = generateSequence(err) { it.cause }.take(6).toList()
    val primary = "${err::class.java.simpleName}: ${err.message?.takeIf { it.isNotBlank() } ?: err.toString()}"
    val root = chain.lastOrNull()
    return if (root != null && root !== err) {
        "$primary | Cause: ${root::class.java.simpleName}: ${root.message?.takeIf { it.isNotBlank() } ?: root.toString()}"
    } else {
        primary
    }
}

/**
 * Rich install failure carrying exact URL, HTTP status, headers, and body snippet
 * for the tappable error/debug dialog in ExtensionsScreen.
 */
class InstallFailureException(
    val url: String,
    val httpStatus: Int? = null,
    val contentType: String? = null,
    val headersSummary: String = "",
    val bodySnippet: String = "",
    message: String,
) : Exception(message)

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
    googleAuth: com.raceanime.dayplay.auth.GoogleAuthManager? = null,
    newPipeBridge: com.raceanime.dayplay.providers.video.NewPipeBridge? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val extDir = File(context.filesDir, "extensions").apply { mkdirs() }
    private val noRedirectClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val localAudio = LocalAudioProvider(context)
    val youtubeMusic = YouTubeMusicProvider(httpClient, googleAuth, newPipeBridge)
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
        purgeBrokenInstalls()
        rebuildProviderList()
        for (ext in store.installedExtensions.value) {
            if (ext.enabled) {
                val file = File(ext.filePath)
                if (ext.format in setOf(ExtensionFormat.EAPK, ExtensionFormat.JAR_APK) && file.exists() && file.canWrite()) {
                    EchoEapkLoader.ensureReadOnlyDex(file)
                }
                val err = runCatching { activateExtension(ext) }.getOrElse { t ->
                    Log.e("DayPlayExt", "Exception activating ${ext.name} (${ext.format.label})", t)
                    formatThrowable(t)
                }
                val updated = applyActivationResult(ext, err)
                if (updated != ext) {
                    store.upsertInstalledExtension(updated)
                }
            }
        }
        rebuildProviderList()
    }

    /**
     * Removes any stale/stubbed/HTML installs saved by earlier buggy builds (e.g. website HTML
     * saved as `.js` plugins) so Installed only contains real, verified packages.
     */
    fun purgeBrokenInstalls(): Int {
        var removed = 0
        val current = store.installedExtensions.value.toList()
        for (ext in current) {
            if (ext.format in setOf(ExtensionFormat.STREMIO, ExtensionFormat.RADIO_M3U, ExtensionFormat.PODCAST_RSS)) {
                continue
            }
            val file = File(ext.filePath)
            val isBroken = !file.exists() ||
                file.length() == 0L ||
                (ext.format in setOf(ExtensionFormat.EWASM, ExtensionFormat.EAPK, ExtensionFormat.ARCH, ExtensionFormat.JAR_APK) && !hasZipMagic(file)) ||
                (ext.format == ExtensionFormat.JS_PLUGIN && looksLikeHtml(file))
            if (isBroken) {
                EchoEapkLoader.deleteSafely(file)
                store.removeInstalledExtension(ext.id)
                removed++
            }
        }
        if (removed > 0) rebuildProviderList()
        return removed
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

    fun providerForInstalled(ext: InstalledExtension): MusicProvider? {
        val prefix = when (ext.format) {
            ExtensionFormat.EWASM -> "ewasm_"
            ExtensionFormat.EAPK -> "eapk_"
            ExtensionFormat.JS_PLUGIN -> "js_"
            ExtensionFormat.STREMIO -> "stremio_"
            ExtensionFormat.ARCH -> "arch_"
            else -> ""
        }
        return getProvider("$prefix${ext.id}")
            ?: augmenters.firstOrNull { it.id == "arch_${ext.id}" }
    }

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
                .header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)")
                .header("Accept", "application/json, text/plain, */*")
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
                when (result.format) {
                    ExtensionFormat.RADIO_M3U -> store.addRadioFeed(result.diagnostic.resolvedUrl)
                    ExtensionFormat.PODCAST_RSS -> store.addPodcastFeed(result.diagnostic.resolvedUrl)
                    else -> Unit
                }
                return@withContext result.diagnostic
            }
        }
        lastDiag ?: RepoFetchDiagnostic(
            timestampMs = System.currentTimeMillis(),
            input = rawInput,
            resolvedUrl = normalized,
            error = "Could not resolve any extensions from input",
        )
    }

    suspend fun syncRepo(repo: ExtensionRepo): RepoFetchDiagnostic = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(repo.resolvedUrl)
            .header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)")
            .header("Accept", "application/json, text/plain, */*")
            .build()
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
                    formatHint = parsed.format ?: repo.formatHint,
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

    private data class ResolvedAsset(
        val url: String,
        val fileName: String,
        val format: ExtensionFormat,
        val version: String,
    )

    /**
     * Resolves an Echo / GitHub Releases endpoint to a direct downloadable `.ewasm`, `.eapk`,
     * `.arch`, or `.js` asset URL WITHOUT hitting rate-limited `api.github.com` first:
     *   1. Follows redirect on `https://github.com/<owner>/<repo>/releases/latest` -> `<tag>`
     *   2. Scrapes `https://github.com/<owner>/<repo>/releases/expanded_assets/<tag>`
     *   3. Falls back to `api.github.com/repos/<owner>/<repo>/releases/latest` only if needed.
     */
    private fun resolveGitHubReleaseAsset(rawUrl: String): ResolvedAsset {
        val slugMatch = Regex("""(?:api\.github\.com/repos/|github\.com/)([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)""")
            .find(rawUrl)
            ?: throw InstallFailureException(
                url = rawUrl,
                message = "Could not extract GitHub repository slug from '$rawUrl'",
            )
        val slug = slugMatch.groupValues[1].removeSuffix(".git")
        val latestUrl = "https://github.com/$slug/releases/latest"

        // Step 1: Resolve latest tag via redirect (no API rate limit!)
        val tagLocation = runCatching {
            noRedirectClient.newCall(
                Request.Builder().url(latestUrl).header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)").build(),
            ).execute().use { resp -> resp.header("Location").orEmpty() }
        }.getOrDefault("")

        if (tagLocation.contains("/releases/tag/")) {
            val tag = tagLocation.substringAfter("/releases/tag/").substringBefore('?').substringBefore('/')
            val expandedUrl = "https://github.com/$slug/releases/expanded_assets/$tag"
            val html = runCatching {
                httpClient.newCall(
                    Request.Builder().url(expandedUrl).header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)").build(),
                ).execute().use { r -> if (r.isSuccessful) r.body.string() else "" }
            }.getOrDefault("")

            val hrefs = Regex("""href="(/[^"\s]+/releases/download/[^"\s]+)"""").findAll(html)
                .map { "https://github.com" + it.groupValues[1] }
                .toList()
            pickBestAsset(hrefs, tag)?.let { return it }
        }

        // Step 2: Fallback to api.github.com JSON
        val apiUrl = "https://api.github.com/repos/$slug/releases/latest"
        httpClient.newCall(
            Request.Builder()
                .url(apiUrl)
                .header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)")
                .header("Accept", "application/vnd.github+json")
                .build(),
        ).execute().use { resp ->
            val headers = resp.headers.names().joinToString("\n") { "$it: ${resp.header(it)}" }.take(400)
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw InstallFailureException(
                    url = if (tagLocation.isBlank()) apiUrl else latestUrl,
                    httpStatus = resp.code,
                    contentType = resp.header("Content-Type"),
                    headersSummary = headers,
                    bodySnippet = body.take(200),
                    message = if (resp.code == 404) {
                        "No GitHub release published for $slug yet."
                    } else {
                        "GitHub returned HTTP ${resp.code} while resolving $slug"
                    },
                )
            }
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            val tag = obj?.get("tag_name")?.jsonPrimitive?.contentOrNull ?: "1.0.0"
            val urls = (obj?.get("assets") as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonObject)?.get("browser_download_url")?.jsonPrimitive?.contentOrNull
            }
            pickBestAsset(urls, tag)?.let { return it }
            throw InstallFailureException(
                url = latestUrl,
                httpStatus = resp.code,
                contentType = resp.header("Content-Type"),
                headersSummary = headers,
                bodySnippet = "Release $tag has ${urls.size} assets: ${urls.map { it.substringAfterLast('/') }}".take(200),
                message = "Release $tag for $slug has no .ewasm, .eapk, .arch, or .js asset.",
            )
        }
    }

    private fun pickBestAsset(urls: List<String>, tag: String): ResolvedAsset? {
        // Prefer Echo 2027 .ewasm > Legacy .eapk > ArchiveTune .arch > JS plugin
        val priority = listOf(".ewasm" to ExtensionFormat.EWASM, ".eapk" to ExtensionFormat.EAPK, ".arch" to ExtensionFormat.ARCH, ".js" to ExtensionFormat.JS_PLUGIN)
        for ((suffix, fmt) in priority) {
            val match = urls.firstOrNull { it.substringBefore('?').lowercase().endsWith(suffix) }
            if (match != null) {
                return ResolvedAsset(
                    url = match,
                    fileName = match.substringAfterLast('/').substringBefore('?'),
                    format = fmt,
                    version = tag.trim().trimStart('v', 'V').ifBlank { "1.0.0" },
                )
            }
        }
        return null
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
                    role = item.role,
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
                val inst = InstalledExtension(item.id, item.packageId, item.name, item.version, 1, ExtensionFormat.RADIO_M3U, ExtensionRole.MUSIC, item.downloadUrl, item.downloadUrl, item.repoId, item.description)
                store.upsertInstalledExtension(inst)
                return@runCatching inst
            }
            if (item.format == ExtensionFormat.PODCAST_RSS) {
                store.addPodcastFeed(item.downloadUrl)
                val inst = InstalledExtension(item.id, item.packageId, item.name, item.version, 1, ExtensionFormat.PODCAST_RSS, ExtensionRole.MUSIC, item.downloadUrl, item.downloadUrl, item.repoId, item.description)
                store.upsertInstalledExtension(inst)
                return@runCatching inst
            }

            // Resolve actual downloadable package URL (convert blob->raw, resolve Echo GitHub releases without rate limits!)
            val normalizedUrl = RepoParser.normalizeInputUrl(item.downloadUrl)
            val resolved: ResolvedAsset = when {
                item.format == ExtensionFormat.ECHO_INDEX ||
                    normalizedUrl.contains("api.github.com/repos/") ||
                    (normalizedUrl.contains("github.com/") && !normalizedUrl.contains("/releases/download/") && RepoParser.detectFormatFromUrl(normalizedUrl) == null) -> {
                    resolveGitHubReleaseAsset(item.updateUrl ?: normalizedUrl)
                }
                else -> {
                    val fmt = RepoParser.detectFormatFromUrl(normalizedUrl) ?: item.format
                    ResolvedAsset(
                        url = normalizedUrl,
                        fileName = normalizedUrl.substringAfterLast('/').substringBefore('?').ifBlank { "${item.id}.${fmt.fileExtension}" },
                        format = fmt,
                        version = item.version.trim().trimStart('v', 'V').ifBlank { "1.0.0" },
                    )
                }
            }

            // Download binary to a temp file first — never commit to Installed until verified!
            val tempFile = File(extDir, "tmp_${UUID.randomUUID()}.${resolved.format.fileExtension.ifBlank { "bin" }}")
            try {
                val req = Request.Builder()
                    .url(resolved.url)
                    .header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)")
                    .header("Accept", "*/*")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val contentType = resp.header("Content-Type").orEmpty()
                    val headersSummary = resp.headers.names().take(8).joinToString("\n") { "$it: ${resp.header(it)}" }
                    val finalUrl = resp.request.url.toString()

                    if (!resp.isSuccessful) {
                        val errBody = runCatching { resp.body.string().take(200) }.getOrDefault("")
                        store.appendDiagnostic(
                            RepoFetchDiagnostic(System.currentTimeMillis(), item.downloadUrl, finalUrl, resp.code, contentType, errBody, 0, resolved.format, "Install failed: HTTP ${resp.code}"),
                        )
                        throw InstallFailureException(
                            url = finalUrl,
                            httpStatus = resp.code,
                            contentType = contentType,
                            headersSummary = headersSummary,
                            bodySnippet = errBody,
                            message = "HTTP ${resp.code} downloading ${resolved.fileName}",
                        )
                    }

                    val bytes = resp.body.bytes()
                    val isHtml = contentType.contains("text/html", true) || looksLikeHtml(bytes)
                    if (isHtml) {
                        val snippet = bytes.toString(Charsets.UTF_8).trim().take(200)
                        store.appendDiagnostic(
                            RepoFetchDiagnostic(System.currentTimeMillis(), item.downloadUrl, finalUrl, resp.code, contentType, snippet, 0, resolved.format, "URL returned HTML webpage instead of extension binary"),
                        )
                        throw InstallFailureException(
                            url = finalUrl,
                            httpStatus = resp.code,
                            contentType = contentType,
                            headersSummary = headersSummary,
                            bodySnippet = snippet,
                            message = "Server returned an HTML webpage instead of a downloadable extension file (${resolved.format.label}).",
                        )
                    }
                    tempFile.outputStream().use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                }

                // Verify magic bytes for ZIP-based packages (.ewasm, .eapk, .arch, .apk, .jar)
                if (resolved.format in setOf(ExtensionFormat.EWASM, ExtensionFormat.EAPK, ExtensionFormat.ARCH, ExtensionFormat.JAR_APK) && !hasZipMagic(tempFile)) {
                    val snippet = runCatching { tempFile.readBytes().take(120).toByteArray().toString(Charsets.UTF_8) }.getOrDefault("")
                    throw InstallFailureException(
                        url = resolved.url,
                        bodySnippet = snippet,
                        message = "Downloaded file is not a valid ZIP/APK/WASM archive (missing PK\\x03\\x04 header).",
                    )
                }

                val finalFile = File(extDir, "${item.id}_${resolved.version.replace(Regex("[^A-Za-z0-9._-]"), "_")}.${resolved.format.fileExtension}")
                // Mark temp read-only and delete any existing read-only file before replacing (Android 14+ DEX rule).
                if (resolved.format in setOf(ExtensionFormat.EAPK, ExtensionFormat.JAR_APK)) {
                    EchoEapkLoader.replaceWithReadOnlyFile(tempFile, finalFile)
                } else {
                    if (finalFile.exists()) EchoEapkLoader.deleteSafely(finalFile)
                    if (!tempFile.renameTo(finalFile)) {
                        tempFile.copyTo(finalFile, overwrite = true)
                        EchoEapkLoader.deleteSafely(tempFile)
                    }
                }

                val installed = importLocalFile(
                    file = finalFile,
                    sourceUrl = resolved.url,
                    repoId = item.repoId,
                    fallbackRole = item.role,
                    fallbackIcon = item.iconUrl,
                    fallbackVersion = resolved.version,
                ).getOrElse { err ->
                    EchoEapkLoader.deleteSafely(finalFile)
                    throw InstallFailureException(
                        url = resolved.url,
                        message = "Downloaded ${resolved.fileName}, but validation failed: ${err.message}",
                    )
                }
                installed
            } finally {
                if (tempFile.exists()) EchoEapkLoader.deleteSafely(tempFile)
            }
        }
    }

    suspend fun importLocalUri(uri: Uri, displayName: String): Result<InstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val tempFile = File(extDir, "tmp_${UUID.randomUUID()}_$safeName")
            val target = File(extDir, safeName)
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output)
                        output.flush()
                    }
                } ?: error("Could not read selected file")

                val lower = safeName.lowercase()
                if (lower.endsWith(".eapk") || lower.endsWith(".apk") || lower.endsWith(".jar")) {
                    EchoEapkLoader.replaceWithReadOnlyFile(tempFile, target)
                } else {
                    if (target.exists()) EchoEapkLoader.deleteSafely(target)
                    if (!tempFile.renameTo(target)) {
                        tempFile.copyTo(target, overwrite = true)
                        EchoEapkLoader.deleteSafely(tempFile)
                    }
                }
                importLocalFile(target).getOrElse { err ->
                    EchoEapkLoader.deleteSafely(target)
                    throw err
                }
            } finally {
                if (tempFile.exists()) EchoEapkLoader.deleteSafely(tempFile)
            }
        }
    }

    suspend fun importLocalFile(
        file: File,
        sourceUrl: String? = null,
        repoId: String? = null,
        fallbackRole: ExtensionRole = ExtensionRole.MUSIC,
        fallbackIcon: String? = null,
        fallbackVersion: String? = null,
    ): Result<InstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            val lower = file.name.lowercase()
            if (lower.endsWith(".eapk") || lower.endsWith(".apk") || lower.endsWith(".jar")) {
                EchoEapkLoader.ensureReadOnlyDex(file)
            }
            val installed = when {
                lower.endsWith(".ewasm") -> echoWasmHost.inspectPackage(file)
                lower.endsWith(".eapk") -> echoEapkLoader.parseManifest(file)
                lower.endsWith(".arch") -> archLoader.inspect(file).copy(role = ExtensionRole.AUGMENTER)
                lower.endsWith(".js") -> {
                    if (looksLikeHtml(file)) error("File is an HTML page, not a valid JavaScript plugin.")
                    InstalledExtension(
                        id = file.nameWithoutExtension,
                        packageId = file.nameWithoutExtension,
                        name = file.nameWithoutExtension,
                        version = (fallbackVersion ?: "1.0.0").trim().trimStart('v', 'V').ifBlank { "1.0.0" },
                        format = ExtensionFormat.JS_PLUGIN,
                        role = fallbackRole,
                        filePath = file.absolutePath,
                        description = "QuickJS music plugin",
                        installedAtMs = System.currentTimeMillis(),
                    )
                }
                lower.endsWith(".m3u") || lower.endsWith(".m3u8") -> {
                    store.addRadioFeed("file://${file.absolutePath}")
                    InstalledExtension(file.nameWithoutExtension, file.nameWithoutExtension, file.nameWithoutExtension, "1.0.0", 1, ExtensionFormat.RADIO_M3U, ExtensionRole.MUSIC, file.absolutePath)
                }
                lower.endsWith(".apk") || lower.endsWith(".jar") -> LocalApkJarInspector.inspect(context, file).extension
                else -> error("Unsupported extension file type: ${file.name}")
            }.let { base ->
                base.copy(
                    version = base.version.trim().trimStart('v', 'V').ifBlank { "1.0.0" },
                    sourceUrl = sourceUrl,
                    repoId = repoId,
                    iconUrl = base.iconUrl ?: fallbackIcon,
                    role = if (base.role == ExtensionRole.MUSIC && fallbackRole != ExtensionRole.MUSIC) fallbackRole else base.role,
                )
            }

            // Activate & verify before storing permanently if it's a runtime extension
            val activateError = activateExtension(installed)
            val finalExt = applyActivationResult(installed, activateError)
            store.upsertInstalledExtension(finalExt)

            if (finalExt.format == ExtensionFormat.EWASM &&
                finalExt.compatibility == CompatibilityStatus.COMPATIBLE &&
                finalExt.requestedPermissions.isNotEmpty() &&
                finalExt.approvedPermissions.isEmpty()
            ) {
                _pendingPermissionExt.value = finalExt
            }
            rebuildProviderList()
            finalExt
        }
    }

    suspend fun approvePermissions(extId: String, approved: Set<String>) {
        val ext = store.installedExtensions.value.firstOrNull { it.id == extId } ?: return
        val updated = ext.copy(approvedPermissions = approved)
        store.upsertInstalledExtension(updated)
        _pendingPermissionExt.value = null
        echoWasmHost.unload(extId)
        val err = activateExtension(updated)
        store.upsertInstalledExtension(applyActivationResult(updated, err))
        rebuildProviderList()
    }

    fun dismissPermissionPrompt() {
        _pendingPermissionExt.value = null
    }

    suspend fun toggleExtensionEnabled(ext: InstalledExtension, enabled: Boolean) {
        val updated = ext.copy(enabled = enabled)
        store.upsertInstalledExtension(updated)
        if (enabled) {
            val err = activateExtension(updated)
            store.upsertInstalledExtension(applyActivationResult(updated, err))
        } else {
            deactivateExtension(updated)
        }
        rebuildProviderList()
    }

    suspend fun uninstallExtension(ext: InstalledExtension) {
        deactivateExtension(ext)
        store.removeInstalledExtension(ext.id)
        if (ext.format !in setOf(ExtensionFormat.STREMIO, ExtensionFormat.RADIO_M3U, ExtensionFormat.PODCAST_RSS)) {
            EchoEapkLoader.deleteSafely(File(ext.filePath))
        }
        rebuildProviderList()
    }

    private fun applyActivationResult(ext: InstalledExtension, error: String?): InstalledExtension {
        if (error == null) {
            val restoredCompat = if (
                ext.compatibility == CompatibilityStatus.INCOMPATIBLE_API &&
                ext.compatibilityNote?.contains("protocol v", ignoreCase = true) == true
            ) {
                CompatibilityStatus.COMPATIBLE
            } else ext.compatibility
            return ext.copy(loadError = null, compatibility = restoredCompat)
        }
        val protoMatch = Regex("""protocol v(\d+)""", RegexOption.IGNORE_CASE).find(error)
        if (ext.format == ExtensionFormat.EWASM && protoMatch != null) {
            val protoVer = protoMatch.groupValues[1]
            return ext.copy(
                enabled = false,
                compatibility = CompatibilityStatus.INCOMPATIBLE_API,
                compatibilityNote = "Incompatible API (protocol v$protoVer; host requires v2). Update or rebuild extension for Echo SDK 1.1+.",
                loadError = error,
            )
        }
        return ext.copy(loadError = error)
    }

    private suspend fun activateExtension(ext: InstalledExtension): String? {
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
        return res.fold(
            onSuccess = { provider ->
                if (provider != null) {
                    if (provider is StreamAugmenterProvider) {
                        augmenters.removeAll { it.id == provider.id }
                        augmenters += provider
                    } else {
                        dynamicProviders[provider.id] = provider
                    }
                }
                null
            },
            onFailure = { err ->
                Log.e("DayPlayExt", "Failed activating '${ext.name}' (${ext.format.label}): ${formatThrowable(err)}", err)
                formatThrowable(err)
            },
        )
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
        for (aug in augmenters) {
            val match = runCatching { aug.findMatchingStream(track) }.getOrNull()
            if (match != null) return match
        }
        val direct = track.streamUrl
        if (!direct.isNullOrBlank()) {
            return StreamInfo(direct, headers = track.headers, mimeType = track.mimeType, sourceProviderId = track.providerId)
        }
        val provider = getProvider(track.providerId) as? TrackProvider
            ?: return crossSourceFallbackOrError(
                track,
                IllegalStateException("Provider '${track.providerId}' is not active or does not support audio playback."),
            )
        return try {
            provider.resolveStream(track)
        } catch (e: Exception) {
            crossSourceFallbackOrError(track, e)
        }
    }

    private suspend fun crossSourceFallbackOrError(track: Track, originalError: Throwable): StreamInfo {
        val allowFallback = store.getBool(DayPlayStore.KEY_CROSS_SOURCE_FALLBACK, true)
        if (!allowFallback || track.providerId == youtubeMusic.id || track.title.isBlank()) {
            throw originalError
        }
        val query = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        val matched = runCatching {
            youtubeMusic.search(query).items.firstOrNull { it.track != null }?.track
        }.getOrNull() ?: throw originalError
        val stream = runCatching { youtubeMusic.resolveStream(matched) }.getOrNull() ?: throw originalError
        return stream.copy(
            qualityLabel = "Matched • ${stream.qualityLabel.ifBlank { "YT Music" }}",
        )
    }

    suspend fun getRadioTracks(seedTrack: Track): List<Track> {
        // 1. Try seed track's own provider if it implements RadioProvider
        (getProvider(seedTrack.providerId) as? com.raceanime.dayplay.core.provider.RadioProvider)?.let { rp ->
            val tracks = runCatching { rp.getRadioTracks(seedTrack) }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) return tracks
        }
        // 2. Fallback to YouTube Music Radio (works for any song across JioSaavn, Local, Extensions, etc.)
        if (seedTrack.providerId == youtubeMusic.id) {
            val yt = runCatching { youtubeMusic.getRadioTracks(seedTrack) }.getOrDefault(emptyList())
            if (yt.isNotEmpty()) return yt
        }
        val query = listOf(seedTrack.title, seedTrack.artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return emptyList()
        val matched = runCatching {
            youtubeMusic.search(query).items.firstOrNull { it.track != null }?.track
        }.getOrNull() ?: return emptyList()
        return runCatching { youtubeMusic.getRadioTracks(matched) }.getOrDefault(emptyList())
    }

    suspend fun fetchLyrics(track: Track): LyricsResult? {
        fun hasText(r: LyricsResult?): Boolean = r != null && (r.synced.isNotEmpty() || r.plain.isNotBlank())
        (getProvider(track.providerId) as? LyricsProvider)?.let { lp ->
            val res = runCatching {
                kotlinx.coroutines.withTimeoutOrNull(4_000L) { lp.getLyrics(track) }
            }.getOrNull()
            if (hasText(res)) return res
        }
        // Check installed lyrics extensions too (bounded timeout & skip empty results)
        _providers.value.filterIsInstance<LyricsProvider>().filter { it.id != track.providerId }.forEach { lp ->
            val res = runCatching {
                kotlinx.coroutines.withTimeoutOrNull(4_000L) { lp.getLyrics(track) }
            }.getOrNull()
            if (hasText(res)) return res
        }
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

    private fun hasZipMagic(file: File): Boolean = runCatching {
        file.inputStream().use { ins ->
            val header = ByteArray(4)
            ins.read(header) == 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        }
    }.getOrDefault(false)

    private fun looksLikeHtml(file: File): Boolean = runCatching {
        file.inputStream().use { ins ->
            val buf = ByteArray(128)
            val n = ins.read(buf)
            if (n <= 0) false else looksLikeHtml(buf.copyOf(n))
        }
    }.getOrDefault(false)

    private fun looksLikeHtml(bytes: ByteArray): Boolean {
        val head = bytes.take(128).toByteArray().toString(Charsets.UTF_8).trimStart().lowercase()
        return head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("<?xml")
    }
}
