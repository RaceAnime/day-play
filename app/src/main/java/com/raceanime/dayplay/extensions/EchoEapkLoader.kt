package com.raceanime.dayplay.extensions

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.system.Os
import android.util.Log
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
import com.raceanime.dayplay.core.provider.DownloadResolverProvider
import com.raceanime.dayplay.core.provider.HomeProvider
import com.raceanime.dayplay.core.provider.LyricsProvider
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
import dev.brahmkshatriya.echo.common.clients.SettingsChangeListenerClient
import dev.brahmkshatriya.echo.common.clients.TrackClient
import dev.brahmkshatriya.echo.common.clients.TrackerClient
import dev.brahmkshatriya.echo.common.helpers.WebViewRequest
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.ImageHolder
import dev.brahmkshatriya.echo.common.models.Lyrics as LegacyLyrics
import dev.brahmkshatriya.echo.common.models.Shelf as LegacyShelf
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.TrackDetails
import dev.brahmkshatriya.echo.common.settings.Setting as EchoSetting
import dev.brahmkshatriya.echo.common.settings.SettingCategory
import dev.brahmkshatriya.echo.common.settings.SettingItem as EchoSettingItem
import dev.brahmkshatriya.echo.common.settings.SettingList
import dev.brahmkshatriya.echo.common.settings.SettingMultipleChoice
import dev.brahmkshatriya.echo.common.settings.SettingOnClick
import dev.brahmkshatriya.echo.common.settings.SettingSlider
import dev.brahmkshatriya.echo.common.settings.SettingSwitch
import dev.brahmkshatriya.echo.common.settings.SettingTextInput
import dev.brahmkshatriya.echo.common.settings.Settings as EchoSettings
import dev.brahmkshatriya.echo.common.models.Album as LegacyAlbum
import dev.brahmkshatriya.echo.common.models.Artist as LegacyArtist
import dev.brahmkshatriya.echo.common.models.Playlist as LegacyPlaylist
import dev.brahmkshatriya.echo.common.models.Track as LegacyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

class EchoEapkLoader(
    private val context: Context,
    private val store: DayPlayStore,
) {

    companion object {
        private const val TAG = "DayPlayExt"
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
                    ?: error("Failed to parse package archive ${apkFile.name}")
                val meta = info.applicationInfo?.metaData ?: error("Missing manifest meta-data in ${apkFile.name}")
                val className = meta.getString("class")?.takeIf { it.isNotBlank() }
                    ?: error("Missing 'class' meta-data in ${apkFile.name}")
                val libDir = extractNativeLibs(apkFile, installed.id)
                val optDir = File(context.codeCacheDir, "eapk_opt_${installed.id}").apply { mkdirs() }
                // Ensure any extracted secondary .dex/.jar files in libDir are read-only too.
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

                val settingsBridge = StoreBackedEchoSettings(store, "eapk_set_${installed.id}_")
                runCatching { instance.setSettings(settingsBridge) }
                    .onFailure { Log.w(TAG, "${installed.name}: setSettings failed", it) }
                runCatching { instance.onInitialize() }
                    .onFailure { Log.w(TAG, "${installed.name}: onInitialize failed", it) }
                runCatching { instance.onExtensionSelected() }
                    .onFailure { Log.w(TAG, "${installed.name}: onExtensionSelected failed", it) }

                EchoEapkProviderAdapter(installed, instance, settingsBridge)
            }.onFailure { err ->
                Log.e(TAG, "Failed loading .eapk '${installed.name}' (${installed.filePath})", err)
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

/**
 * Persistent Echo legacy `Settings` implementation backed by DayPlayStore encrypted prefs.
 */
class StoreBackedEchoSettings(
    private val store: DayPlayStore,
    private val prefix: String,
) : EchoSettings {
    override fun getString(key: String): String? =
        store.getSecret("$prefix$key").takeIf { it.isNotEmpty() }

    override fun putString(key: String, value: String?) {
        if (value == null) store.removeSecret("$prefix$key") else store.setSecret("$prefix$key", value)
    }

    override fun getStringSet(key: String): Set<String>? {
        val raw = store.getSecret("$prefix$key")
        return if (raw.isEmpty()) null else raw.split('\u001F').toSet()
    }

    override fun putStringSet(key: String, value: Set<String>?) {
        if (value == null) store.removeSecret("$prefix$key") else store.setSecret("$prefix$key", value.joinToString("\u001F"))
    }

    override fun getInt(key: String): Int? =
        store.getSecret("$prefix$key").toIntOrNull()

    override fun putInt(key: String, value: Int?) {
        if (value == null) store.removeSecret("$prefix$key") else store.setSecret("$prefix$key", value.toString())
    }

    override fun getBoolean(key: String): Boolean? =
        store.getSecret("$prefix$key").toBooleanStrictOrNull()

    override fun putBoolean(key: String, value: Boolean?) {
        if (value == null) store.removeSecret("$prefix$key") else store.setSecret("$prefix$key", value.toString())
    }
}

class EchoEapkProviderAdapter(
    private val installed: InstalledExtension,
    private val client: ExtensionClient,
    private val settingsBridge: StoreBackedEchoSettings,
) : HomeProvider, SearchProvider, TrackProvider, AlbumProvider, ArtistProvider,
    PlaylistProvider, LyricsProvider, RadioProvider, AuthProvider, TrackerProvider,
    DownloadResolverProvider, SettingsProvider {

    private val onClickHandlers = mutableMapOf<String, suspend () -> Unit>()

    override val id = "eapk_${installed.id}"
    override val name = installed.name
    override val category = SourceCategory.EXTENSIONS
    override val description = installed.description
    override val version = installed.version
    override val iconUrl = installed.iconUrl

    val webViewLoginUrl: String?
        get() = (client as? LoginClient.WebView)?.let {
            runCatching { it.webViewRequest.initialUrl.url }.getOrNull()
        }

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
        add(ProviderCapability.SETTINGS)
    }

    override suspend fun getSettingsSchema(): List<SettingItem> {
        onClickHandlers.clear()
        val raw = runCatching { client.getSettingItems() }
            .onFailure { Log.w("DayPlayExt", "${installed.name}: getSettingItems() failed", it) }
            .getOrThrow()
        val out = mutableListOf<SettingItem>()
        fun flatten(items: List<EchoSetting>) {
            for (s in items) {
                when (s) {
                    is SettingCategory -> {
                        out += SettingItem(key = s.key, title = s.title, kind = SettingKind.CATEGORY)
                        flatten(s.items)
                    }
                    is SettingSwitch -> {
                        val cur = settingsBridge.getBoolean(s.key) ?: s.defaultValue
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = s.summary.orEmpty(),
                            kind = SettingKind.SWITCH,
                            defaultValue = s.defaultValue.toString(),
                            value = cur.toString(),
                        )
                    }
                    is SettingList -> {
                        val options = s.entryTitles.mapIndexed { idx, label ->
                            SettingOption(label = label, value = s.entryValues.getOrElse(idx) { label })
                        }
                        val defaultVal = s.defaultEntryIndex?.let { s.entryValues.getOrNull(it) }.orEmpty()
                        val cur = settingsBridge.getString(s.key) ?: defaultVal
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = s.summary.orEmpty(),
                            kind = SettingKind.SELECT,
                            defaultValue = defaultVal,
                            options = options,
                            value = cur,
                        )
                    }
                    is SettingSlider -> {
                        val defaultVal = (s.defaultValue ?: s.from).toString()
                        val cur = (settingsBridge.getInt(s.key) ?: s.defaultValue ?: s.from).toString()
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = s.summary.orEmpty(),
                            kind = SettingKind.SLIDER,
                            defaultValue = defaultVal,
                            value = cur,
                            min = s.from.toFloat(),
                            max = s.to.toFloat().coerceAtLeast(s.from.toFloat() + 1f),
                            steps = s.steps ?: 0,
                        )
                    }
                    is SettingTextInput -> {
                        val def = s.defaultValue.orEmpty()
                        val cur = settingsBridge.getString(s.key) ?: def
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = s.summary.orEmpty(),
                            kind = SettingKind.TEXT,
                            defaultValue = def,
                            value = cur,
                        )
                    }
                    is SettingOnClick -> {
                        onClickHandlers[s.key] = s.onClick
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = s.summary.orEmpty(),
                            kind = SettingKind.ACTION,
                        )
                    }
                    is SettingMultipleChoice -> {
                        val cur = settingsBridge.getStringSet(s.key)?.joinToString(", ")
                            ?: s.defaultEntryIndices?.mapNotNull { s.entryTitles.getOrNull(it) }?.joinToString(", ").orEmpty()
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = listOfNotNull(s.summary, cur.takeIf { it.isNotBlank() }?.let { "Selected: $it" }).joinToString("\n"),
                            kind = SettingKind.INFO,
                        )
                    }
                    is EchoSettingItem -> {
                        val kind = if (client is SettingsChangeListenerClient) SettingKind.ACTION else SettingKind.INFO
                        out += SettingItem(
                            key = s.key,
                            title = s.title,
                            description = s.summary.orEmpty(),
                            kind = kind,
                        )
                    }
                }
            }
        }
        flatten(raw)
        return out
    }

    override suspend fun updateSetting(key: String, value: String) {
        val rawItem = runCatching { findSetting(client.getSettingItems(), key) }.getOrNull()
        when (rawItem) {
            is SettingSwitch -> settingsBridge.putBoolean(key, value.toBooleanStrictOrNull() ?: false)
            is SettingSlider -> settingsBridge.putInt(key, value.toFloatOrNull()?.toInt() ?: value.toIntOrNull())
            else -> settingsBridge.putString(key, value)
        }
        val listener = client as? SettingsChangeListenerClient
        if (listener != null) {
            runCatching { listener.onSettingsChanged(settingsBridge, key) }
                .onFailure { Log.w("DayPlayExt", "${installed.name}: onSettingsChanged($key) failed", it) }
        }
    }

    override suspend fun invokeAction(key: String) {
        onClickHandlers[key]?.let { handler ->
            runCatching { handler() }
                .onFailure { Log.w("DayPlayExt", "${installed.name}: SettingOnClick($key) failed", it) }
            return
        }
        val listener = client as? SettingsChangeListenerClient
        if (listener != null) {
            runCatching { listener.onSettingsChanged(settingsBridge, key) }
                .onFailure { Log.w("DayPlayExt", "${installed.name}: onSettingsChanged($key) failed", it) }
        }
    }

    private fun findSetting(items: List<EchoSetting>, key: String): EchoSetting? {
        for (item in items) {
            if (item.key == key) return item
            if (item is SettingCategory) {
                findSetting(item.items, key)?.let { return it }
            }
        }
        return null
    }

    override val authMethods: List<AuthMethodInfo>
        get() = buildList {
            if (client is LoginClient.WebView) {
                add(AuthMethodInfo("webview", "Web Sign-In", AuthKind.WEBVIEW))
            }
            if (client is LoginClient.CustomInput) {
                runCatching { client.forms }.getOrDefault(emptyList()).forEach { f ->
                    add(AuthMethodInfo(f.key, f.label, AuthKind.TOKEN))
                }
            }
        }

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

    private val legacyTrackCache = java.util.concurrent.ConcurrentHashMap<String, LegacyTrack>()

    override suspend fun resolveStream(track: Track): StreamInfo {
        val c = client as? TrackClient ?: error("$name does not support TrackClient")
        val legacyInput = track.toLegacyTrack()
        val loaded = c.loadTrack(legacyInput, isDownload = false)
        legacyTrackCache[track.id] = loaded
        val candidates = loaded.streamables.ifEmpty { legacyInput.streamables }
        val server = candidates.filter { it.type == Streamable.MediaType.Server }.maxByOrNull { it.quality }
            ?: candidates.maxByOrNull { it.quality }
            ?: error(
                "No playable streamable returned by $name for '${track.title}' " +
                    "(streamables=${candidates.size}: ${candidates.joinToString { "${it.type}" }})",
            )
        val media = c.loadStreamableMedia(server, isDownload = false)
        return extractStreamInfo(media, server.title ?: "Echo .eapk")
    }

    override suspend fun resolveDownloadStream(track: Track): StreamInfo? {
        val c = client as? TrackClient ?: return null
        val loaded = runCatching { c.loadTrack(track.toLegacyTrack(), isDownload = true) }.getOrNull() ?: return null
        val server = loaded.streamables.filter { it.type == Streamable.MediaType.Server }.maxByOrNull { it.quality }
            ?: loaded.streamables.maxByOrNull { it.quality }
            ?: return null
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

    override suspend fun completeWebLogin(methodId: String, cookies: Map<String, String>, finalUrl: String): Result<String> = runCatching {
        val c = client as? LoginClient.WebView ?: error("$name does not use WebView login")
        val req = c.webViewRequest as? WebViewRequest.Cookie
            ?: error("$name requires an unsupported WebViewRequest type (${c.webViewRequest::class.java.simpleName})")
        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val users = req.onStop(req.initialUrl.copy(url = finalUrl), cookieHeader).orEmpty()
        val user = users.firstOrNull() ?: error("WebView login completed but returned no account.")
        c.setLoginUser(user)
        isSignedIn = true
        accountLabel = user.name
        user.name
    }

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
                ?: error("Legacy .eapk returned no HTTP stream source (sources=${media.sources.map { it::class.java.simpleName }})")
            StreamInfo(
                url = src.request.url,
                headers = src.request.headers,
                qualityLabel = src.title ?: label,
                isLive = src.isLive,
                sourceProviderId = id,
            )
        }
        else -> error("Unsupported Streamable.Media type '${media::class.java.simpleName}' from $name")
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

    private fun LegacyTrack.toDayPlayTrack(): Track {
        legacyTrackCache[id] = this
        return Track(
            id = id,
            providerId = this@EchoEapkProviderAdapter.id,
            title = title,
            artist = artists.joinToString(", ") { it.name },
            album = album?.title.orEmpty(),
            albumId = album?.id,
            artistId = artists.firstOrNull()?.id,
            durationMs = duration ?: 0L,
            artworkUrl = cover.toUrl(),
            isExplicit = isExplicit,
        )
    }

    private fun Track.toFeedItem() = FeedItem(id, providerId, ItemKind.TRACK, title, artist, artworkUrl, this)

    private fun Track.toLegacyTrack(): LegacyTrack =
        legacyTrackCache[id] ?: LegacyTrack(
            id = id,
            title = title,
            artists = if (artist.isBlank()) emptyList() else listOf(LegacyArtist(artistId ?: artist, artist)),
        )

    private fun ImageHolder?.toUrl(): String? = when (this) {
        is ImageHolder.NetworkRequestImageHolder -> request.url
        else -> null
    }
}
