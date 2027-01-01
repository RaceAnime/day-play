package com.raceanime.dayplay.extensions

import android.content.Context
import com.raceanime.dayplay.core.model.Album
import com.raceanime.dayplay.core.model.Artist
import com.raceanime.dayplay.core.model.AuthKind
import com.raceanime.dayplay.core.model.AuthMethodInfo
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.LyricLine
import com.raceanime.dayplay.core.model.LyricWord
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.Playlist
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SettingItem
import com.raceanime.dayplay.core.model.SettingKind
import com.raceanime.dayplay.core.model.SettingOption
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.ShelfStyle
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.AlbumProvider
import com.raceanime.dayplay.core.provider.ArtistProvider
import com.raceanime.dayplay.core.provider.AuthProvider
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.LyricsProvider
import com.raceanime.dayplay.core.provider.PlaylistEditProvider
import com.raceanime.dayplay.core.provider.PlaylistProvider
import com.raceanime.dayplay.core.provider.RadioProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.SettingsProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.provider.TrackerProvider
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.InstalledExtension
import com.raceanime.dayplay.data.DayPlayStore
import dev.brahmkshatriya.echo.host.EchoExtensionPermissionPolicy
import dev.brahmkshatriya.echo.host.EchoPackageReader
import dev.brahmkshatriya.echo.host.EchoPatternPermissionPolicy
import dev.brahmkshatriya.echo.host.EchoSettingsStore
import dev.brahmkshatriya.echo.host.EchoWasmHostConfig
import dev.brahmkshatriya.echo.host.EchoWebViewRunner
import dev.brahmkshatriya.echo.host.LoadedWasmEchoExtension
import dev.brahmkshatriya.echo.host.WasmExtensionManager
import dev.brahmkshatriya.echo.manifest.EchoExtensionPermissions
import dev.brahmkshatriya.echo.models.AuthResult
import dev.brahmkshatriya.echo.models.Capability
import dev.brahmkshatriya.echo.models.ImageSource
import dev.brahmkshatriya.echo.models.NetworkState
import dev.brahmkshatriya.echo.models.SettingSchemaItem
import dev.brahmkshatriya.echo.models.StreamMedia
import dev.brahmkshatriya.echo.models.Tab
import dev.brahmkshatriya.echo.models.TrackPlaybackDetails
import dev.brahmkshatriya.echo.models.WebViewResult
import dev.brahmkshatriya.echo.models.WebViewTask
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websockets.WebSockets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import dev.brahmkshatriya.echo.models.Album as EchoAlbum
import dev.brahmkshatriya.echo.models.Artist as EchoArtist
import dev.brahmkshatriya.echo.models.FeedItem as EchoFeedItem
import dev.brahmkshatriya.echo.models.Lyrics as EchoLyrics
import dev.brahmkshatriya.echo.models.Playlist as EchoPlaylist
import dev.brahmkshatriya.echo.models.Track as EchoTrack

/**
 * Full Echo 2027 `.ewasm` host wrapping `dev.brahmkshatriya.echo:host:1.1.1`.
 * Provides persistent settings storage, sandboxed permission policies (user-approved),
 * WebView auth runner bridge, and adapts every supported Echo capability into Day Play's
 * unified MusicProvider interfaces.
 */
class EchoWasmHost(
    private val context: Context,
    private val store: DayPlayStore,
) {
    private val ktorClient = HttpClient(OkHttp) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000L
            socketTimeoutMillis = 20_000L
            requestTimeoutMillis = 30_000L
        }
        install(WebSockets)
    }

    var webViewAuthHandler: (suspend (WebViewTask) -> WebViewResult)? = null

    private val settingsStore = object : EchoSettingsStore {
        override suspend fun getAll(extensionId: String): Map<String, String> =
            store.getSecretsWithPrefix("ewasm_set_${extensionId}_")

        override suspend fun set(extensionId: String, key: String, encodedValue: String) {
            store.setSecret("ewasm_set_${extensionId}_$key", encodedValue)
        }

        override suspend fun remove(extensionId: String, key: String) {
            store.removeSecret("ewasm_set_${extensionId}_$key")
        }
    }

    private val manager = WasmExtensionManager(
        EchoWasmHostConfig(
            echoVersion = "1.1.1",
            httpClient = ktorClient,
            settingsStore = settingsStore,
            webViewRunner = EchoWebViewRunner { task ->
                webViewAuthHandler?.invoke(task)
                    ?: error("WebView authentication UI is not currently attached")
            },
            networkStateProvider = { NetworkState.Unmetered },
            enforceHttpPermissions = true,
            enforceWebViewPermissions = true,
            enforceWebSocketPermissions = true,
            enforceSocketPermissions = true,
        ),
    )

    fun inspectPackage(file: File): InstalledExtension {
        val bytes = file.readBytes()
        val archive = EchoPackageReader.read(bytes, verifyChecksums = true, extractDrivers = true)
        val manifest = archive.manifest
        val first = manifest.extensions.firstOrNull()
        val requested = first?.permissions?.toReadableList().orEmpty()
        return InstalledExtension(
            id = first?.id ?: manifest.packageId,
            packageId = manifest.packageId,
            name = first?.name ?: manifest.packageId,
            version = manifest.version,
            versionCode = manifest.versionCode,
            format = ExtensionFormat.EWASM,
            filePath = file.absolutePath,
            description = first?.description.orEmpty(),
            author = manifest.authors.joinToString(", ") { it.name },
            installedAtMs = System.currentTimeMillis(),
            requestedPermissions = requested,
            compatibility = CompatibilityStatus.COMPATIBLE,
        )
    }

    suspend fun loadExtension(installed: InstalledExtension): Result<EchoWasmProviderAdapter> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = File(installed.filePath).readBytes()
                val archive = EchoPackageReader.read(bytes, verifyChecksums = true, extractDrivers = true)
                val policy = buildPolicy(installed)
                val loaded = manager.loadPackage(
                    archive = archive,
                    enabledIds = setOf(installed.id),
                    startImmediately = true,
                    permissionPolicies = mapOf(installed.id to policy),
                ).firstOrNull() ?: error("No matching extension '${installed.id}' in package")
                EchoWasmProviderAdapter(installed, loaded)
            }
        }

    suspend fun unload(id: String) {
        runCatching { manager.unload(id) }
    }

    suspend fun shutdown() {
        runCatching { manager.closeAsync() }
        runCatching { ktorClient.close() }
    }

    private fun buildPolicy(ext: InstalledExtension): EchoExtensionPermissionPolicy {
        val approved = ext.approvedPermissions
        if (approved.isEmpty() && ext.requestedPermissions.isNotEmpty()) {
            // Deny sensitive capabilities until user explicitly approves them in the permission prompt
            return EchoExtensionPermissionPolicy(
                http = EchoPatternPermissionPolicy(enabled = true),
                webView = EchoPatternPermissionPolicy(enabled = false),
                webSocket = EchoPatternPermissionPolicy(enabled = false),
                tcp = EchoPatternPermissionPolicy(enabled = false),
                udp = EchoPatternPermissionPolicy(enabled = false),
                nativeDriver = false,
                files = false,
            )
        }
        return EchoExtensionPermissionPolicy(
            http = EchoPatternPermissionPolicy(enabled = approved.isEmpty() || approved.any { it.startsWith("http") }),
            webView = EchoPatternPermissionPolicy(enabled = approved.any { it.startsWith("webView") }),
            webSocket = EchoPatternPermissionPolicy(enabled = approved.any { it.startsWith("webSocket") }),
            tcp = EchoPatternPermissionPolicy(enabled = approved.any { it.startsWith("tcp") }),
            udp = EchoPatternPermissionPolicy(enabled = approved.any { it.startsWith("udp") }),
            nativeDriver = approved.any { it == "nativeDriver" },
            files = approved.any { it == "files" },
        )
    }

    private fun EchoExtensionPermissions.toReadableList(): List<String> = buildList {
        if (http.isNotEmpty()) add("http:${http.joinToString(",")}")
        if (webView.isNotEmpty()) add("webView:${webView.joinToString(",")}")
        if (webSocket.isNotEmpty()) add("webSocket:${webSocket.joinToString(",")}")
        if (tcp.isNotEmpty()) add("tcp:${tcp.joinToString(",")}")
        if (udp.isNotEmpty()) add("udp:${udp.joinToString(",")}")
        if (extensions.enabled) add("extensions:${extensions.ids.ifEmpty { listOf("*") }.joinToString(",")}")
        if (nativeDriver) add("nativeDriver")
        if (files) add("files")
    }
}

/**
 * Full capability adapter mapping Echo 2027 [LoadedWasmEchoExtension] into Day Play's unified contracts.
 */
class EchoWasmProviderAdapter(
    private val installed: InstalledExtension,
    private val loaded: LoadedWasmEchoExtension,
) : HomeProvider, SearchProvider, TrackProvider, AlbumProvider, ArtistProvider,
    PlaylistProvider, PlaylistEditProvider, LyricsProvider, RadioProvider,
    AuthProvider, TrackerProvider, SettingsProvider {

    private val client = loaded.content
    override val id = "ewasm_${installed.id}"
    override val name = loaded.entry.name.ifBlank { installed.name }
    override val category = SourceCategory.EXTENSIONS
    override val description = loaded.entry.description.ifBlank { installed.description }
    override val version = loaded.manifest.version
    override val iconUrl: String? = installed.iconUrl

    override val capabilities: Set<ProviderCapability> = buildSet {
        val caps = client.capabilities
        if (Capability.Home in caps) add(ProviderCapability.HOME)
        if (Capability.Search in caps) add(ProviderCapability.SEARCH)
        if (Capability.Tracks in caps) add(ProviderCapability.TRACK)
        if (Capability.Albums in caps) add(ProviderCapability.ALBUM)
        if (Capability.Artists in caps) add(ProviderCapability.ARTIST)
        if (Capability.Playlists in caps) add(ProviderCapability.PLAYLIST)
        if (Capability.PlaylistEdit in caps) add(ProviderCapability.PLAYLIST_EDIT)
        if (Capability.Lyrics in caps) add(ProviderCapability.LYRICS)
        if (Capability.Radio in caps) add(ProviderCapability.RADIO)
        if (Capability.Auth in caps || client.authMethods.isNotEmpty()) add(ProviderCapability.AUTH)
        if (Capability.Tracker in caps) add(ProviderCapability.TRACKER)
        if (client.settingsSchema.isNotEmpty()) add(ProviderCapability.SETTINGS)
    }

    override val authMethods: List<AuthMethodInfo>
        get() = client.authMethods.map { m ->
            AuthMethodInfo(
                id = m.id,
                label = m.label,
                kind = AuthKind.WEBVIEW,
            )
        }

    override var isSignedIn: Boolean = false
        private set
    override var accountLabel: String? = null
        private set

    override suspend fun homeTabs(): List<FeedTab> =
        runCatching { client.homeTabs().map { FeedTab(it.id, it.title) } }.getOrDefault(emptyList())

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> {
        val page = client.homePage(tab?.let { Tab(it.id, it.title) }, cursor)
        val items = page.items.mapNotNull { it.toDayPlayFeedItem() }
        val shelves = if (items.isNotEmpty()) listOf(Shelf("${id}_home", tab?.title ?: name, items, ShelfStyle.CARDS)) else emptyList()
        return FeedPage(shelves, page.nextCursor, page.tabs?.map { FeedTab(it.id, it.title) }.orEmpty())
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> {
        val page = client.searchResults(query, tab?.let { Tab(it.id, it.title) }, cursor)
        return FeedPage(
            items = page.items.mapNotNull { it.toDayPlayFeedItem() },
            nextCursor = page.nextCursor,
            tabs = page.tabs?.map { FeedTab(it.id, it.title) }.orEmpty(),
        )
    }

    override suspend fun loadTrack(track: Track): Track {
        val loadedTrack = client.loadTrack(track.toEchoTrack())
        return loadedTrack.toDayPlayTrack()
    }

    override suspend fun resolveStream(track: Track): StreamInfo {
        val echoTrack = client.loadTrack(track.toEchoTrack())
        val streamable = echoTrack.streamables.maxByOrNull { it.quality }
            ?: error("No playable audio stream returned by $name for '${track.title}'")
        return when (val media = client.resolveStream(echoTrack, streamable)) {
            is StreamMedia.Http -> StreamInfo(
                url = media.proxyUrl ?: media.url,
                headers = media.headers,
                mimeType = media.mimeType,
                bitrateKbps = streamable.bitrate,
                qualityLabel = streamable.label ?: "Echo .ewasm",
                isLive = media.isLive,
                sourceProviderId = id,
            )
            is StreamMedia.LocalFile -> StreamInfo(
                url = media.uri,
                mimeType = media.mimeType,
                qualityLabel = "Local",
                sourceProviderId = id,
            )
            is StreamMedia.Raw -> error("Raw byte-stream media requires local proxy playback (not yet bridged in Day Play)")
        }
    }

    override suspend fun loadAlbum(albumId: String): Album {
        val alb = client.loadAlbum(EchoAlbum(id = albumId, title = ""))
        val tracks = client.loadAlbumTracks(alb).items.map { it.toDayPlayTrack() }
        return Album(alb.id, id, alb.title, alb.artists.joinToString(", ") { it.name }, artworkUrl = alb.cover.toUrl(), tracks = tracks, trackCount = tracks.size)
    }

    override suspend fun loadArtist(artistId: String): Artist {
        val art = client.loadArtist(EchoArtist(id = artistId, name = ""))
        val page = runCatching { client.loadArtistFeed(art) }.getOrNull()
        val items = page?.items?.mapNotNull { it.toDayPlayFeedItem() }.orEmpty()
        return Artist(
            id = art.id,
            providerId = id,
            name = art.name,
            artworkUrl = art.cover.toUrl(),
            bio = art.bio.orEmpty(),
            shelves = if (items.isNotEmpty()) listOf(Shelf("${id}_artist", "Releases", items)) else emptyList(),
        )
    }

    override suspend fun loadPlaylist(playlistId: String): Playlist {
        val pl = client.loadPlaylist(EchoPlaylist(id = playlistId, title = "", authors = emptyList()))
        val tracks = client.loadPlaylistTracks(pl).items.map { it.toDayPlayTrack() }
        return Playlist(pl.id, id, pl.title, pl.description.orEmpty(), isEditable = pl.isEditable, isRemote = true, artworkUrl = pl.cover.toUrl(), tracks = tracks, trackCount = tracks.size)
    }

    override suspend fun createPlaylist(title: String, description: String): Playlist {
        val pl = client.createPlaylist(title, description.ifBlank { null })
        return Playlist(pl.id, id, pl.title, description, isEditable = true, isRemote = true)
    }

    override suspend fun renamePlaylist(playlistId: String, title: String, description: String) {
        client.editPlaylistMetadata(EchoPlaylist(id = playlistId, title = title, authors = emptyList()), title, description.ifBlank { null })
    }

    override suspend fun deletePlaylist(playlistId: String) {
        client.deletePlaylist(EchoPlaylist(id = playlistId, title = "", authors = emptyList()))
    }

    override suspend fun addTracksToPlaylist(playlistId: String, tracks: List<Track>) {
        val pl = EchoPlaylist(id = playlistId, title = "", authors = emptyList())
        client.addPlaylistTracks(pl, emptyList(), 0, tracks.map { it.toEchoTrack() })
    }

    override suspend fun removeTracksFromPlaylist(playlistId: String, indices: List<Int>) {
        val pl = EchoPlaylist(id = playlistId, title = "", authors = emptyList())
        client.removePlaylistTracks(pl, emptyList(), indices)
    }

    override suspend fun getLyrics(track: Track): LyricsResult? {
        val page = client.lyricsForTrack(track.toEchoTrack())
        val first = page.items.firstOrNull() ?: return null
        val loadedLyrics = runCatching { client.loadLyrics(first) }.getOrDefault(first)
        return loadedLyrics.toDayPlayLyrics(name)
    }

    override suspend fun getRadioTracks(seedTrack: Track): List<Track> {
        val radio = client.radioFrom(seedTrack.toEchoTrack(), null)
        return client.loadRadioTracks(radio).items.map { it.toDayPlayTrack() }
    }

    override suspend fun submitCredentials(methodId: String, values: Map<String, String>): Result<String> = runCatching {
        when (val res = client.submitFormLogin(methodId, values)) {
            is AuthResult.Success -> {
                isSignedIn = true
                accountLabel = res.account.name
                res.account.name
            }
            else -> error("Authentication did not succeed")
        }
    }

    override suspend fun completeWebLogin(methodId: String, cookies: Map<String, String>, finalUrl: String): Result<String> = runCatching {
        val res = client.completeWebLogin(methodId, WebViewResult(url = finalUrl, cookies = cookies))
        when (res) {
            is AuthResult.Success -> {
                isSignedIn = true
                accountLabel = res.account.name
                res.account.name
            }
            else -> error("Web login did not complete")
        }
    }

    override suspend fun signOut() {
        runCatching { client.notifyAccountChanged(null) }
        isSignedIn = false
        accountLabel = null
    }

    override suspend fun onTrackStarted(track: Track) {
        runCatching { client.trackChanged(TrackPlaybackDetails(track.toEchoTrack(), 0L, track.durationMs)) }
    }

    override suspend fun onPlaybackProgress(track: Track, positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        runCatching { client.trackerProgress(TrackPlaybackDetails(track.toEchoTrack(), positionMs, durationMs)) }
    }

    override suspend fun onTrackCompleted(track: Track) {
        runCatching { client.trackChanged(null) }
    }

    override suspend fun getSettingsSchema(): List<SettingItem> =
        client.settingsSchema.map { item ->
            when (item) {
                is SettingSchemaItem.Toggle -> SettingItem(item.key, item.title, item.description.orEmpty(), SettingKind.SWITCH, item.defaultValue.toString())
                is SettingSchemaItem.Text -> SettingItem(item.key, item.title, item.description.orEmpty(), SettingKind.TEXT, item.defaultValue)
                is SettingSchemaItem.Choice -> SettingItem(
                    item.key, item.title, item.description.orEmpty(), SettingKind.SELECT, item.defaultValue,
                    options = item.options.map { SettingOption(it.label, it.value) },
                )
                is SettingSchemaItem.Action -> SettingItem(item.key, item.title, item.description.orEmpty(), SettingKind.ACTION)
                else -> SettingItem(item.key, item.title, item.description.orEmpty(), SettingKind.INFO)
            }
        }

    override suspend fun updateSetting(key: String, value: String) {
        runCatching { client.updateSetting(key, value) }
    }

    override suspend fun invokeAction(key: String) {
        runCatching { client.invokeSettingAction(key) }
    }

    private fun EchoFeedItem.toDayPlayFeedItem(): FeedItem? {
        val m = this.item
        return when (m) {
            is EchoTrack -> FeedItem(m.id, id, ItemKind.TRACK, m.title, m.artists.joinToString(", ") { it.name }, m.cover.toUrl(), m.toDayPlayTrack())
            is EchoAlbum -> FeedItem(m.id, id, ItemKind.ALBUM, m.title, m.artists.joinToString(", ") { it.name }, m.cover.toUrl())
            is EchoArtist -> FeedItem(m.id, id, ItemKind.ARTIST, m.name, "", m.cover.toUrl())
            is EchoPlaylist -> FeedItem(m.id, id, ItemKind.PLAYLIST, m.title, m.description.orEmpty(), m.cover.toUrl())
            else -> null
        }
    }

    private fun EchoTrack.toDayPlayTrack(): Track = Track(
        id = id,
        providerId = this@EchoWasmProviderAdapter.id,
        title = title,
        artist = artists.joinToString(", ") { it.name },
        album = album?.title.orEmpty(),
        albumId = album?.id,
        artistId = artists.firstOrNull()?.id,
        durationMs = durationMs ?: 0L,
        artworkUrl = cover.toUrl(),
        isExplicit = isExplicit,
    )

    private fun Track.toEchoTrack(): EchoTrack = EchoTrack(
        id = id,
        title = title,
        artists = if (artist.isBlank()) emptyList() else listOf(EchoArtist(id = artistId ?: artist, name = artist)),
        album = if (album.isBlank()) null else EchoAlbum(id = albumId ?: album, title = album),
        durationMs = durationMs.takeIf { it > 0 },
    )

    private fun EchoLyrics.toDayPlayLyrics(fallbackSource: String): LyricsResult = when (val c = content) {
        is EchoLyrics.Word -> LyricsResult(
            source = source ?: fallbackSource,
            title = title,
            synced = c.lines.map { l ->
                LyricLine(
                    startMs = l.startMs,
                    endMs = l.endMs,
                    text = l.tokens.joinToString("") { it.text + it.trailingSpace.orEmpty() },
                    words = l.tokens.map { t -> LyricWord(t.startMs, t.endMs, t.text + t.trailingSpace.orEmpty()) },
                )
            },
            hasWordSync = true,
        )
        is EchoLyrics.Line -> LyricsResult(
            source = source ?: fallbackSource,
            title = title,
            synced = c.lines.map { l -> LyricLine(l.startMs, l.endMs, l.text) },
            plain = c.lines.joinToString("\n") { it.text },
        )
        is EchoLyrics.Simple -> LyricsResult(source = source ?: fallbackSource, title = title, plain = c.text)
        null -> LyricsResult(source = source ?: fallbackSource, title = title, plain = "")
    }

    private fun ImageSource?.toUrl(): String? = when (this) {
        is ImageSource.Url -> url
        else -> null
    }
}
