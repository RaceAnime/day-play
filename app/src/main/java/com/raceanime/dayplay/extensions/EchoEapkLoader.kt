package com.raceanime.dayplay.extensions

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.system.Os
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
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.ShelfStyle
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.AlbumProvider
import com.raceanime.dayplay.core.provider.ArtistProvider
import com.raceanime.dayplay.core.provider.AuthProvider
import com.raceanime.dayplay.core.provider.DownloadResolverProvider
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.LyricsProvider
import com.raceanime.dayplay.core.provider.PlaylistProvider
import com.raceanime.dayplay.core.provider.RadioProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.provider.TrackerProvider
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.InstalledExtension
import dalvik.system.DexClassLoader
import dev.brahmkshatriya.echo.common.clients.AlbumClient
import dev.brahmkshatriya.echo.common.clients.ArtistClient
import dev.brahmkshatriya.echo.common.clients.DownloadClient
import dev.brahmkshatriya.echo.common.clients.ExtensionClient
import dev.brahmkshatriya.echo.common.clients.HomeFeedClient
import dev.brahmkshatriya.echo.common.clients.LoginClient
import dev.brahmkshatriya.echo.common.clients.LyricsClient
import dev.brahmkshatriya.echo.common.clients.PlaylistClient
import dev.brahmkshatriya.echo.common.clients.RadioClient
import dev.brahmkshatriya.echo.common.clients.SearchFeedClient
import dev.brahmkshatriya.echo.common.clients.TrackClient
import dev.brahmkshatriya.echo.common.clients.TrackerClient
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.ImageHolder
import dev.brahmkshatriya.echo.common.models.Lyrics as LegacyLyrics
import dev.brahmkshatriya.echo.common.models.Shelf as LegacyShelf
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.TrackDetails
import dev.brahmkshatriya.echo.common.models.Album as LegacyAlbum
import dev.brahmkshatriya.echo.common.models.Artist as LegacyArtist
import dev.brahmkshatriya.echo.common.models.Playlist as LegacyPlaylist
import dev.brahmkshatriya.echo.common.models.Track as LegacyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

class EchoEapkLoader(private val context: Context) {

    companion object {
        private const val MODE_READ_ONLY = 0b100_100_100 // 0444
        private const val MODE_READ_EXEC = 0b101_101_101 // 0555

        /**
         * Android 14+ (API 34+) rejects dynamic code loading (`DexClassLoader` / `PathClassLoader`)
         * on writable files. Enforce read-only via both `File.setReadOnly()` and POSIX `chmod 0444`.
         */
        fun ensureReadOnlyDex(file: File) {
            if (!file.exists()) return
            runCatching { file.setReadOnly() }
            runCatching { Os.chmod(file.absolutePath, MODE_READ_ONLY) }
        }

        /**
         * Deletes an existing file safely even if it was previously marked read-only.
         */
        fun deleteSafely(file: File): Boolean {
            if (!file.exists()) return true
            runCatching { file.setWritable(true) }
            return runCatching { file.delete() }.getOrDefault(false)
        }

        /**
         * Atomically replaces `target` with `tempFile`, ensuring `tempFile` is read-only before
         * moving and removing any prior read-only `target` first.
         */
        fun replaceWithReadOnlyFile(tempFile: File, target: File) {
            ensureReadOnlyDex(tempFile)
            if (target.exists()) deleteSafely(target)
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
                deleteSafely(tempFile)
            }
            ensureReadOnlyDex(target)
        }
    }

    fun parseManifest(file: File): InstalledExtension {
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: error("Unable to read package info from ${file.name}")
        val meta = info.applicationInfo?.metaData
            ?: error("Missing manifest meta-data in ${file.name}")
        val className = meta.getString("class")?.takeIf { it.isNotBlank() }
            ?: error("Missing 'class' meta-data in ${file.name}")
        return InstalledExtension(
            id = meta.getString("id")?.takeIf { it.isNotBlank() } ?: info.packageName,
            packageId = info.packageName,
            name = meta.getString("name") ?: info.packageName,
            version = (meta.getString("version") ?: info.versionName ?: "1.0.0").trim().trimStart('v', 'V').ifBlank { "1.0.0" },
            format = ExtensionFormat.EAPK,
            filePath = file.absolutePath,
            description = meta.getString("description").orEmpty(),
            author = meta.getString("author").orEmpty(),
            iconUrl = meta.getString("icon_url"),
            installedAtMs = System.currentTimeMillis(),
            compatibility = CompatibilityStatus.COMPATIBLE,
            compatibilityNote = "Entry class: $className",
        )
    }

    suspend fun loadExtension(installed: InstalledExtension): Result<EchoEapkProviderAdapter> =
        withContext(Dispatchers.IO) {
            runCatching {
                val apkFile = File(installed.filePath)
                if (!apkFile.exists()) error("Extension archive not found: ${apkFile.name}")
                // Always enforce read-only before DexClassLoader so existing files on disk
                // (e.g. downloaded under earlier builds) load cleanly on Android 14+ (API 34+).
                if (apkFile.canWrite()) {
                    ensureReadOnlyDex(apkFile)
                } else {
                    runCatching { Os.chmod(apkFile.absolutePath, MODE_READ_ONLY) }
                }
                @Suppress("DEPRECATION")
                val info = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_META_DATA)
                    ?: error("Failed to parse ${apkFile.name}")
                val meta = info.applicationInfo?.metaData ?: error("Missing meta-data")
                val className = meta.getString("class")?.takeIf { it.isNotBlank() }
                    ?: error("Missing 'class' meta-data")
                val libDir = extractNativeLibs(apkFile, installed.id)
                val optDir = File(context.codeCacheDir, "eapk_opt_${installed.id}").apply { mkdirs() }
                // Ensure any extracted secondary .dex/.jar files in libDir/ext dir are read-only too.
                libDir.listFiles()?.forEach { child ->
                    when {
                        child.name.endsWith(".dex", true) || child.name.endsWith(".jar", true) -> ensureReadOnlyDex(child)
                        child.name.endsWith(".so", true) -> runCatching { Os.chmod(child.absolutePath, MODE_READ_EXEC) }
                    }
                }
                val loader = DexClassLoader(
                    apkFile.absolutePath,
                    optDir.absolutePath,
                    libDir.absolutePath,
                    context.classLoader,
                )
                val clazz = loader.loadClass(className)
                val instance = clazz.getDeclaredConstructor().newInstance() as? ExtensionClient
                    ?: error("$className does not implement Echo ExtensionClient")
                EchoEapkProviderAdapter(installed, instance)
            }
        }

    private fun extractNativeLibs(apkFile: File, extId: String): File {
        val outDir = File(context.filesDir, "eapk_libs/$extId").apply { mkdirs() }
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        runCatching {
            ZipFile(apkFile).use { zip ->
                zip.entries().asSequence()
                    .filter {
                        (it.name.startsWith("lib/$abi/") && it.name.endsWith(".so")) ||
                            it.name.endsWith(".jar")
                    }
                    .forEach { entry ->
                        val target = File(outDir, entry.name.substringAfterLast('/'))
                        if (target.exists()) deleteSafely(target)
                        zip.getInputStream(entry).use { input ->
                            FileOutputStream(target).use { output -> input.copyTo(output) }
                        }
                        if (target.name.endsWith(".jar", true)) {
                            ensureReadOnlyDex(target)
                        } else {
                            runCatching { Os.chmod(target.absolutePath, MODE_READ_EXEC) }
                        }
                    }
            }
        }
        return outDir
    }
}

class EchoEapkProviderAdapter(
    private val installed: InstalledExtension,
    private val client: ExtensionClient,
) : HomeProvider, SearchProvider, TrackProvider, AlbumProvider, ArtistProvider,
    PlaylistProvider, LyricsProvider, RadioProvider, AuthProvider, TrackerProvider, DownloadResolverProvider {

    override val id = "eapk_${installed.id}"
    override val name = installed.name
    override val category = SourceCategory.EXTENSIONS
    override val description = installed.description
    override val version = installed.version
    override val iconUrl = installed.iconUrl

    override val capabilities: Set<ProviderCapability> = buildSet {
        if (client is HomeFeedClient) add(ProviderCapability.HOME)
        if (client is SearchFeedClient) add(ProviderCapability.SEARCH)
        if (client is TrackClient) add(ProviderCapability.TRACK)
        if (client is AlbumClient) add(ProviderCapability.ALBUM)
        if (client is ArtistClient) add(ProviderCapability.ARTIST)
        if (client is PlaylistClient) add(ProviderCapability.PLAYLIST)
        if (client is LyricsClient) add(ProviderCapability.LYRICS)
        if (client is RadioClient) add(ProviderCapability.RADIO)
        if (client is LoginClient) add(ProviderCapability.AUTH)
        if (client is TrackerClient) add(ProviderCapability.TRACKER)
        if (client is DownloadClient) add(ProviderCapability.DOWNLOAD)
    }

    override val authMethods: List<AuthMethodInfo>
        get() = if (client is LoginClient.WebView) {
            listOf(AuthMethodInfo("webview", "Web Sign-In", AuthKind.WEBVIEW))
        } else emptyList()

    override var isSignedIn: Boolean = false
        private set
    override var accountLabel: String? = null
        private set

    override suspend fun loadHome(tab: FeedTab?, cursor: String?): FeedPage<Shelf> {
        val c = client as? HomeFeedClient ?: return FeedPage(emptyList())
        val feed = c.loadHomeFeed()
        val selectedTab = tab?.let { t -> feed.tabs.firstOrNull { it.id == t.id } }
        val page = feed.getPagedData(selectedTab).pagedData.loadPage(cursor)
        val shelves = page.data.mapNotNull { it.toDayPlayShelf() }
        return FeedPage(shelves, page.continuation, feed.tabs.map { FeedTab(it.id, it.title) })
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> {
        val c = client as? SearchFeedClient ?: return FeedPage(emptyList())
        val feed = c.loadSearchFeed(query)
        val selectedTab = tab?.let { t -> feed.tabs.firstOrNull { it.id == t.id } }
        val page = feed.getPagedData(selectedTab).pagedData.loadPage(cursor)
        val items = page.data.flatMap { it.toDayPlayShelf()?.items.orEmpty() }
        return FeedPage(items, page.continuation, feed.tabs.map { FeedTab(it.id, it.title) })
    }

    override suspend fun resolveStream(track: Track): StreamInfo {
        val c = client as? TrackClient ?: error("$name does not support TrackClient")
        val loaded = c.loadTrack(track.toLegacyTrack(), isDownload = false)
        val server = loaded.streamables.filter { it.type == Streamable.MediaType.Server }.maxByOrNull { it.quality }
            ?: error("No playable streamable returned by $name")
        val media = c.loadStreamableMedia(server, isDownload = false)
        return extractStreamInfo(media, server.title ?: "Echo .eapk")
    }

    override suspend fun resolveDownloadStream(track: Track): StreamInfo? {
        val c = client as? TrackClient ?: return null
        val loaded = runCatching { c.loadTrack(track.toLegacyTrack(), isDownload = true) }.getOrNull() ?: return null
        val server = loaded.streamables.filter { it.type == Streamable.MediaType.Server }.maxByOrNull { it.quality } ?: return null
        val media = runCatching { c.loadStreamableMedia(server, isDownload = true) }.getOrNull() ?: return null
        return runCatching { extractStreamInfo(media, "Download") }.getOrNull()
    }

    override suspend fun loadAlbum(albumId: String): Album {
        val c = client as? AlbumClient ?: return Album(albumId, id, "Album")
        val alb = c.loadAlbum(LegacyAlbum(albumId, ""))
        val tracks = c.loadTracks(alb)?.getPagedData(null)?.pagedData?.loadPage(null)?.data?.map { it.toDayPlayTrack() }.orEmpty()
        return Album(alb.id, id, alb.title, alb.artists.joinToString(", ") { it.name }, artworkUrl = alb.cover.toUrl(), tracks = tracks, trackCount = tracks.size)
    }

    override suspend fun loadArtist(artistId: String): Artist {
        val c = client as? ArtistClient ?: return Artist(artistId, id, "Artist")
        val art = c.loadArtist(LegacyArtist(artistId, ""))
        val shelves = runCatching { c.loadFeed(art).getPagedData(null).pagedData.loadPage(null).data.mapNotNull { it.toDayPlayShelf() } }.getOrDefault(emptyList())
        return Artist(art.id, id, art.name, artworkUrl = art.cover.toUrl(), bio = art.bio.orEmpty(), shelves = shelves)
    }

    override suspend fun loadPlaylist(playlistId: String): Playlist {
        val c = client as? PlaylistClient ?: return Playlist(playlistId, id, "Playlist")
        val pl = c.loadPlaylist(LegacyPlaylist(playlistId, "", isEditable = false))
        val tracks = c.loadTracks(pl).getPagedData(null).pagedData.loadPage(null).data.map { it.toDayPlayTrack() }
        return Playlist(pl.id, id, pl.title, pl.description.orEmpty(), isRemote = true, artworkUrl = pl.cover.toUrl(), tracks = tracks, trackCount = tracks.size)
    }

    override suspend fun getLyrics(track: Track): LyricsResult? {
        val c = client as? LyricsClient ?: return null
        val first = c.searchTrackLyrics(id, track.toLegacyTrack()).getPagedData(null).pagedData.loadPage(null).data.firstOrNull() ?: return null
        val loaded = c.loadLyrics(first)
        return when (val l = loaded.lyrics) {
            is LegacyLyrics.Timed -> LyricsResult(
                source = name,
                title = loaded.title,
                synced = l.list.map { LyricLine(it.startTime, it.endTime, it.text) },
                plain = l.list.joinToString("\n") { it.text },
            )
            is LegacyLyrics.WordByWord -> LyricsResult(
                source = name,
                title = loaded.title,
                synced = l.list.mapNotNull { words ->
                    val firstW = words.firstOrNull() ?: return@mapNotNull null
                    LyricLine(
                        startMs = firstW.startTime,
                        endMs = words.lastOrNull()?.endTime,
                        text = words.joinToString(" ") { it.text },
                        words = words.map { w -> LyricWord(w.startTime, w.endTime, w.text) },
                    )
                },
                hasWordSync = true,
            )
            is LegacyLyrics.Simple -> LyricsResult(source = name, title = loaded.title, plain = l.text)
            null -> null
        }
    }

    override suspend fun getRadioTracks(seedTrack: Track): List<Track> {
        val c = client as? RadioClient ?: return emptyList()
        val r = c.radio(seedTrack.toLegacyTrack(), null)
        return c.loadTracks(r).getPagedData(null).pagedData.loadPage(null).data.map { it.toDayPlayTrack() }
    }

    override suspend fun submitCredentials(methodId: String, values: Map<String, String>): Result<String> = runCatching {
        val c = client as? LoginClient.CustomInput ?: error("$name does not accept custom credentials")
        val user = c.onLogin(methodId, values).firstOrNull() ?: error("No user returned")
        c.setLoginUser(user)
        isSignedIn = true
        accountLabel = user.name
        user.name
    }

    override suspend fun completeWebLogin(methodId: String, cookies: Map<String, String>, finalUrl: String): Result<String> =
        Result.failure(UnsupportedOperationException("Use dedicated WebView login sheet for legacy Echo .eapk"))

    override suspend fun signOut() {
        if (client is LoginClient) client.setLoginUser(null)
        isSignedIn = false
        accountLabel = null
    }

    override suspend fun onTrackStarted(track: Track) {
        val tracker = client as? TrackerClient ?: return
        runCatching { tracker.onTrackChanged(TrackDetails(id, track.toLegacyTrack(), null, 0L, track.durationMs.takeIf { it > 0 })) }
    }

    override suspend fun onPlaybackProgress(track: Track, positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        val tracker = client as? TrackerClient ?: return
        runCatching { tracker.onPlayingStateChanged(TrackDetails(id, track.toLegacyTrack(), null, positionMs, durationMs.takeIf { it > 0 }), isPlaying) }
    }

    override suspend fun onTrackCompleted(track: Track) {
        val tracker = client as? TrackerClient ?: return
        runCatching { tracker.onTrackChanged(null) }
    }

    private fun extractStreamInfo(media: Streamable.Media, label: String): StreamInfo = when (media) {
        is Streamable.Media.Server -> {
            val src = media.sources.firstOrNull { it is Streamable.Source.Http } as? Streamable.Source.Http
                ?: error("Legacy .eapk returned no HTTP stream source")
            StreamInfo(
                url = src.request.url,
                headers = src.request.headers,
                qualityLabel = src.title ?: label,
                isLive = src.isLive,
                sourceProviderId = id,
            )
        }
        else -> error("Unsupported Streamable.Media type from $name")
    }

    private fun LegacyShelf.toDayPlayShelf(): Shelf? = when (this) {
        is LegacyShelf.Lists.Items -> Shelf(id, title, list.mapNotNull { it.toDayPlayFeedItem() }, ShelfStyle.CARDS)
        is LegacyShelf.Lists.Tracks -> Shelf(id, title, list.map { it.toDayPlayTrack().toFeedItem() }, ShelfStyle.LIST_ROWS)
        is LegacyShelf.Item -> media.toDayPlayFeedItem()?.let { Shelf(id, title, listOf(it), ShelfStyle.LARGE_HERO) }
        else -> null
    }

    private fun EchoMediaItem.toDayPlayFeedItem(): FeedItem? = when (this) {
        is LegacyTrack -> toDayPlayTrack().toFeedItem()
        is LegacyAlbum -> FeedItem(id, this@EchoEapkProviderAdapter.id, ItemKind.ALBUM, title, artists.joinToString(", ") { it.name }, cover.toUrl())
        is LegacyArtist -> FeedItem(id, this@EchoEapkProviderAdapter.id, ItemKind.ARTIST, name, "", cover.toUrl())
        is LegacyPlaylist -> FeedItem(id, this@EchoEapkProviderAdapter.id, ItemKind.PLAYLIST, title, description.orEmpty(), cover.toUrl())
        else -> null
    }

    private fun LegacyTrack.toDayPlayTrack() = Track(
        id = id,
        providerId = this@EchoEapkProviderAdapter.id,
        title = title,
        artist = artists.joinToString(", ") { it.name },
        album = album?.title.orEmpty(),
        durationMs = duration ?: 0L,
        artworkUrl = cover.toUrl(),
        isExplicit = isExplicit,
    )

    private fun Track.toFeedItem() = FeedItem(id, providerId, ItemKind.TRACK, title, artist, artworkUrl, this)

    private fun Track.toLegacyTrack() = LegacyTrack(
        id = id,
        title = title,
        artists = if (artist.isBlank()) emptyList() else listOf(LegacyArtist(artist, artist)),
    )

    private fun ImageHolder?.toUrl(): String? = when (this) {
        is ImageHolder.NetworkRequestImageHolder -> request.url
        else -> null
    }
}
