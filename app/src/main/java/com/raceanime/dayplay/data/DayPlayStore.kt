package com.raceanime.dayplay.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.raceanime.dayplay.core.model.Playlist
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.repo.AvailableExtension
import com.raceanime.dayplay.core.repo.CustomScraperConfig
import com.raceanime.dayplay.core.repo.ExtensionRepo
import com.raceanime.dayplay.core.repo.InstalledExtension
import com.raceanime.dayplay.core.repo.RepoFetchDiagnostic
import com.raceanime.dayplay.core.repo.ServerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persistent app store for library, playlists, history, repos, available/installed extensions
 * (kept strictly separate), diagnostics, servers, scrapers, feeds, settings, and encrypted secrets.
 */
class DayPlayStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val dataDir = File(context.filesDir, "dayplay_store").apply { mkdirs() }
    private val prefs: SharedPreferences = context.getSharedPreferences("dayplay_prefs", Context.MODE_PRIVATE)
    private val secretPrefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "dayplay_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        context.getSharedPreferences("dayplay_secrets_fallback", Context.MODE_PRIVATE)
    }

    private val _likedTracks = MutableStateFlow(readList<Track>("liked.json"))
    val likedTracks: StateFlow<List<Track>> = _likedTracks.asStateFlow()

    private val _playlists = MutableStateFlow(readList<Playlist>("playlists.json"))
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    private val _history = MutableStateFlow(readList<Track>("history.json"))
    val history: StateFlow<List<Track>> = _history.asStateFlow()

    private val _repos = MutableStateFlow(readList<ExtensionRepo>("repos.json"))
    val repos: StateFlow<List<ExtensionRepo>> = _repos.asStateFlow()

    private val _availableExtensions = MutableStateFlow(readList<AvailableExtension>("available_extensions.json"))
    val availableExtensions: StateFlow<List<AvailableExtension>> = _availableExtensions.asStateFlow()

    private val _installedExtensions = MutableStateFlow(readList<InstalledExtension>("installed_extensions.json"))
    val installedExtensions: StateFlow<List<InstalledExtension>> = _installedExtensions.asStateFlow()

    private val _diagnostics = MutableStateFlow(readList<RepoFetchDiagnostic>("repo_diagnostics.json"))
    val diagnostics: StateFlow<List<RepoFetchDiagnostic>> = _diagnostics.asStateFlow()

    private val _servers = MutableStateFlow(readList<ServerConfig>("servers.json"))
    val servers: StateFlow<List<ServerConfig>> = _servers.asStateFlow()

    private val _scrapers = MutableStateFlow(readList<CustomScraperConfig>("scrapers.json"))
    val scrapers: StateFlow<List<CustomScraperConfig>> = _scrapers.asStateFlow()

    private val _radioFeeds = MutableStateFlow(readList<String>("radio_feeds.json"))
    val radioFeeds: StateFlow<List<String>> = _radioFeeds.asStateFlow()

    private val _podcastFeeds = MutableStateFlow(readList<String>("podcast_feeds.json"))
    val podcastFeeds: StateFlow<List<String>> = _podcastFeeds.asStateFlow()

    private val _settings = MutableStateFlow(loadSettingsMap())
    val settings: StateFlow<Map<String, String>> = _settings.asStateFlow()

    // --- Library ---
    fun toggleLike(track: Track) {
        val current = _likedTracks.value
        val next = if (current.any { it.id == track.id && it.providerId == track.providerId }) {
            current.filterNot { it.id == track.id && it.providerId == track.providerId }
        } else {
            listOf(track) + current
        }
        _likedTracks.value = next
        writeList("liked.json", next)
    }

    fun isLiked(track: Track): Boolean =
        _likedTracks.value.any { it.id == track.id && it.providerId == track.providerId }

    fun recordHistory(track: Track) {
        val next = (listOf(track) + _history.value.filterNot { it.id == track.id && it.providerId == track.providerId }).take(250)
        _history.value = next
        writeList("history.json", next)
    }

    fun savePlaylist(playlist: Playlist) {
        val next = _playlists.value.filterNot { it.id == playlist.id } + playlist
        _playlists.value = next
        writeList("playlists.json", next)
    }

    fun deletePlaylist(id: String) {
        val next = _playlists.value.filterNot { it.id == id }
        _playlists.value = next
        writeList("playlists.json", next)
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        val next = _playlists.value.map { pl ->
            if (pl.id == playlistId && pl.tracks.none { it.id == track.id && it.providerId == track.providerId }) {
                pl.copy(tracks = pl.tracks + track, trackCount = pl.tracks.size + 1)
            } else pl
        }
        _playlists.value = next
        writeList("playlists.json", next)
    }

    // --- Repos & Extensions (strict Available vs Installed separation) ---
    fun upsertRepo(repo: ExtensionRepo) {
        val next = _repos.value.filterNot { it.id == repo.id } + repo
        _repos.value = next
        writeList("repos.json", next)
    }

    fun removeRepo(repoId: String) {
        val nextRepos = _repos.value.filterNot { it.id == repoId }
        _repos.value = nextRepos
        writeList("repos.json", nextRepos)

        val nextAvail = _availableExtensions.value.filterNot { it.repoId == repoId }
        _availableExtensions.value = nextAvail
        writeList("available_extensions.json", nextAvail)
    }

    fun replaceAvailableForRepo(repoId: String, items: List<AvailableExtension>) {
        val next = _availableExtensions.value.filterNot { it.repoId == repoId } + items
        _availableExtensions.value = next
        writeList("available_extensions.json", next)
    }

    fun upsertInstalledExtension(ext: InstalledExtension) {
        val next = _installedExtensions.value.filterNot { it.id == ext.id && it.format == ext.format } + ext
        _installedExtensions.value = next
        writeList("installed_extensions.json", next)
    }

    fun removeInstalledExtension(id: String) {
        val next = _installedExtensions.value.filterNot { it.id == id }
        _installedExtensions.value = next
        writeList("installed_extensions.json", next)
    }

    fun appendDiagnostic(diag: RepoFetchDiagnostic) {
        val next = (listOf(diag) + _diagnostics.value).take(100)
        _diagnostics.value = next
        writeList("repo_diagnostics.json", next)
    }

    fun clearDiagnostics() {
        _diagnostics.value = emptyList()
        writeList("repo_diagnostics.json", emptyList<RepoFetchDiagnostic>())
    }

    // --- Servers / Scrapers / Feeds ---
    fun upsertServer(server: ServerConfig) {
        val next = _servers.value.filterNot { it.id == server.id } + server
        _servers.value = next
        writeList("servers.json", next)
    }

    fun removeServer(id: String) {
        val next = _servers.value.filterNot { it.id == id }
        _servers.value = next
        writeList("servers.json", next)
    }

    fun upsertScraper(scraper: CustomScraperConfig) {
        val next = _scrapers.value.filterNot { it.id == scraper.id } + scraper
        _scrapers.value = next
        writeList("scrapers.json", next)
    }

    fun removeScraper(id: String) {
        val next = _scrapers.value.filterNot { it.id == id }
        _scrapers.value = next
        writeList("scrapers.json", next)
    }

    fun addRadioFeed(url: String) {
        val clean = url.trim()
        if (clean.isBlank() || clean in _radioFeeds.value) return
        val next = _radioFeeds.value + clean
        _radioFeeds.value = next
        writeList("radio_feeds.json", next)
    }

    fun removeRadioFeed(url: String) {
        val next = _radioFeeds.value - url
        _radioFeeds.value = next
        writeList("radio_feeds.json", next)
    }

    fun addPodcastFeed(url: String) {
        val clean = url.trim()
        if (clean.isBlank() || clean in _podcastFeeds.value) return
        val next = _podcastFeeds.value + clean
        _podcastFeeds.value = next
        writeList("podcast_feeds.json", next)
    }

    fun removePodcastFeed(url: String) {
        val next = _podcastFeeds.value - url
        _podcastFeeds.value = next
        writeList("podcast_feeds.json", next)
    }

    // --- Settings & Encrypted Secrets ---
    fun getSetting(key: String, default: String = ""): String = _settings.value[key] ?: default
    fun getBool(key: String, default: Boolean = false): Boolean = getSetting(key, default.toString()).toBooleanStrictOrNull() ?: default
    fun getInt(key: String, default: Int = 0): Int = getSetting(key, default.toString()).toIntOrNull() ?: default
    fun getFloat(key: String, default: Float = 0f): Float = getSetting(key, default.toString()).toFloatOrNull() ?: default

    fun setSetting(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
        _settings.value = _settings.value + (key to value)
    }

    fun setSecret(key: String, value: String) {
        secretPrefs.edit().putString(key, value).apply()
    }

    fun getSecret(key: String): String = secretPrefs.getString(key, "").orEmpty()

    fun removeSecret(key: String) {
        secretPrefs.edit().remove(key).apply()
    }

    fun getSecretsWithPrefix(prefix: String): Map<String, String> =
        secretPrefs.all.entries
            .filter { it.key.startsWith(prefix) && it.value is String }
            .associate { it.key.removePrefix(prefix) to (it.value as String) }

    fun clearSecretsWithPrefix(prefix: String) {
        val editor = secretPrefs.edit()
        secretPrefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    // --- Bulk Restore ---
    fun replaceAll(
        liked: List<Track>,
        playlists: List<Playlist>,
        history: List<Track>,
        repos: List<ExtensionRepo>,
        servers: List<ServerConfig>,
        scrapers: List<CustomScraperConfig>,
        radioFeeds: List<String>,
        podcastFeeds: List<String>,
        settings: Map<String, String>,
    ) {
        _likedTracks.value = liked; writeList("liked.json", liked)
        _playlists.value = playlists; writeList("playlists.json", playlists)
        _history.value = history; writeList("history.json", history)
        _repos.value = repos; writeList("repos.json", repos)
        _servers.value = servers; writeList("servers.json", servers)
        _scrapers.value = scrapers; writeList("scrapers.json", scrapers)
        _radioFeeds.value = radioFeeds; writeList("radio_feeds.json", radioFeeds)
        _podcastFeeds.value = podcastFeeds; writeList("podcast_feeds.json", podcastFeeds)
        val editor = prefs.edit().clear()
        settings.forEach { (k, v) -> editor.putString(k, v) }
        editor.apply()
        _settings.value = settings
    }

    private fun loadSettingsMap(): Map<String, String> =
        prefs.all.mapNotNull { (k, v) -> if (v is String) k to v else null }.toMap()

    private inline fun <reified T> readList(fileName: String): List<T> {
        val f = File(dataDir, fileName)
        if (!f.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<T>>(f.readText()) }.getOrDefault(emptyList())
    }

    private inline fun <reified T> writeList(fileName: String, value: List<T>) {
        runCatching {
            val f = File(dataDir, fileName)
            val tmp = File(dataDir, "$fileName.tmp")
            tmp.writeText(json.encodeToString(value))
            tmp.renameTo(f)
        }
    }

    companion object {
        const val KEY_OLED_BLACK = "ui.oled_black"
        const val KEY_DYNAMIC_COLOR = "ui.dynamic_color"
        const val KEY_CROSSFADE_SEC = "audio.crossfade_sec"
        const val KEY_GAPLESS = "audio.gapless"
        const val KEY_EQ_ENABLED = "audio.eq_enabled"
        const val KEY_EQ_BANDS = "audio.eq_bands"
        const val KEY_BASS_BOOST = "audio.bass_boost"
        const val KEY_LYRICS_LRCLIB = "lyrics.lrclib"
        const val KEY_LYRICS_BETTER = "lyrics.betterlyrics"
        const val KEY_LYRICS_KUGOU = "lyrics.kugou"
        const val KEY_LYRICS_PAXSENIX = "lyrics.paxsenix"
        const val KEY_SPONSORBLOCK = "extras.sponsorblock"
        const val KEY_DEARROW = "extras.dearrow"
        const val KEY_CANVAS_ENDPOINT = "extras.canvas_endpoint"
        const val KEY_LASTFM_KEY = "extras.lastfm_api_key"
        const val KEY_LASTFM_SECRET = "extras.lastfm_secret"
        const val KEY_LASTFM_SESSION = "extras.lastfm_session"
        const val KEY_DOWNLOAD_CONCURRENCY = "downloads.concurrency"
        const val KEY_QOBUZ_TOKEN = "qobuz.token"
        const val KEY_QOBUZ_APP_ID = "qobuz.app_id"
        const val KEY_SHAZAM_ENDPOINT = "extras.shazam_endpoint"
        const val KEY_AUTOPLAY_RADIO = "player.autoplay_radio"
        const val KEY_LYRICS_ROMANIZE = "lyrics.romanize"
        const val KEY_LYRICS_TRANSLATE = "lyrics.translate"
        const val KEY_LYRICS_TRANSLATE_LANG = "lyrics.translate_lang"
        const val KEY_CROSS_SOURCE_FALLBACK = "extensions.cross_source_fallback"
    }
}
