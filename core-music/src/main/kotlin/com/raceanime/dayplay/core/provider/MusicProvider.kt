package com.raceanime.dayplay.core.provider

import com.raceanime.dayplay.core.model.Album
import com.raceanime.dayplay.core.model.Artist
import com.raceanime.dayplay.core.model.AuthMethodInfo
import com.raceanime.dayplay.core.model.CanvasInfo
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.Playlist
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SettingItem
import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track

/**
 * Unified provider contract for every built-in source, extension runtime (.ewasm, .eapk,
 * .arch, JS plugins), Stremio addon, self-hosted server, radio playlist, podcast feed,
 * and custom scraper in Day Play.
 */
interface MusicProvider {
    val id: String
    val name: String
    val category: SourceCategory
    val iconUrl: String? get() = null
    val description: String get() = ""
    val version: String get() = "1.0.0"
    val languages: List<String> get() = listOf("all")
    val capabilities: Set<ProviderCapability>

    suspend fun start() {}
    suspend fun stop() {}
}

interface HomeProvider : MusicProvider {
    suspend fun homeTabs(): List<FeedTab> = emptyList()
    suspend fun loadHome(tab: FeedTab? = null, cursor: String? = null): FeedPage<Shelf>
}

interface SearchProvider : MusicProvider {
    suspend fun search(query: String, tab: FeedTab? = null, cursor: String? = null): FeedPage<FeedItem>
    suspend fun quickSearch(query: String): List<String> = emptyList()
}

interface TrackProvider : MusicProvider {
    suspend fun loadTrack(track: Track): Track = track
    suspend fun resolveStream(track: Track): StreamInfo
}

interface AlbumProvider : MusicProvider {
    suspend fun loadAlbum(albumId: String): Album
}

interface ArtistProvider : MusicProvider {
    suspend fun loadArtist(artistId: String): Artist
}

interface PlaylistProvider : MusicProvider {
    suspend fun loadPlaylist(playlistId: String): Playlist
    suspend fun userPlaylists(): List<Playlist> = emptyList()
}

interface PlaylistEditProvider : PlaylistProvider {
    suspend fun createPlaylist(title: String, description: String = ""): Playlist
    suspend fun renamePlaylist(playlistId: String, title: String, description: String = "")
    suspend fun deletePlaylist(playlistId: String)
    suspend fun addTracksToPlaylist(playlistId: String, tracks: List<Track>)
    suspend fun removeTracksFromPlaylist(playlistId: String, indices: List<Int>)
}

interface LyricsProvider : MusicProvider {
    suspend fun getLyrics(track: Track): LyricsResult?
    suspend fun searchLyrics(query: String): List<LyricsResult> = emptyList()
}

interface CanvasProvider : MusicProvider {
    suspend fun getCanvas(track: Track): CanvasInfo?
}

interface RadioProvider : MusicProvider {
    suspend fun getRadioTracks(seedTrack: Track): List<Track>
}

interface AuthProvider : MusicProvider {
    val authMethods: List<AuthMethodInfo>
    val isSignedIn: Boolean
    val accountLabel: String?
    suspend fun submitCredentials(methodId: String, values: Map<String, String>): Result<String>
    suspend fun completeWebLogin(methodId: String, cookies: Map<String, String>, finalUrl: String): Result<String>
    suspend fun signOut()
}

interface TrackerProvider : MusicProvider {
    suspend fun onTrackStarted(track: Track)
    suspend fun onPlaybackProgress(track: Track, positionMs: Long, durationMs: Long, isPlaying: Boolean)
    suspend fun onTrackCompleted(track: Track)
}

interface DownloadResolverProvider : MusicProvider {
    suspend fun resolveDownloadStream(track: Track): StreamInfo?
}

interface SettingsProvider : MusicProvider {
    suspend fun getSettingsSchema(): List<SettingItem>
    suspend fun updateSetting(key: String, value: String)
    suspend fun invokeAction(key: String) {}
}

/**
 * Augmentation-only provider (e.g., ArchiveTune .arch modules) that enriches tracks
 * returned by other providers with alternate/lossless streams, lyrics, or canvas.
 */
interface StreamAugmenterProvider : MusicProvider {
    suspend fun findMatchingStream(track: Track): StreamInfo?
    suspend fun findMatchingLyrics(track: Track): LyricsResult? = null
    suspend fun findMatchingCanvas(track: Track): CanvasInfo? = null
}
