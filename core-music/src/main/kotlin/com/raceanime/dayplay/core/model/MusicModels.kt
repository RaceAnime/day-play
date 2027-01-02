package com.raceanime.dayplay.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class SourceCategory(val label: String) {
    BUILT_IN("Built-in"),
    LOCAL("Local"),
    EXTENSIONS("Extensions"),
    SERVERS("Servers"),
    RADIO("Radio"),
    PODCASTS("Podcasts"),
    ADDONS("Addons"),
    SCRAPERS("Scrapers"),
}

@Serializable
enum class ItemKind {
    TRACK,
    ALBUM,
    ARTIST,
    PLAYLIST,
    RADIO,
    PODCAST,
    EPISODE,
    VIDEO,
}

@Serializable
data class Track(
    val id: String,
    val providerId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumId: String? = null,
    val artistId: String? = null,
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val streamUrl: String? = null,
    val mimeType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val isExplicit: Boolean = false,
    val isVideo: Boolean = false,
    val isLocal: Boolean = false,
    val localPath: String? = null,
    val year: Int? = null,
    val bitrateKbps: Int? = null,
    val formatLabel: String? = null,
    val extras: Map<String, String> = emptyMap(),
)

@Serializable
data class Album(
    val id: String,
    val providerId: String,
    val title: String,
    val artist: String = "",
    val artistId: String? = null,
    val artworkUrl: String? = null,
    val year: Int? = null,
    val description: String = "",
    val trackCount: Int? = null,
    val tracks: List<Track> = emptyList(),
)

@Serializable
data class Artist(
    val id: String,
    val providerId: String,
    val name: String,
    val artworkUrl: String? = null,
    val bio: String = "",
    val followersLabel: String? = null,
    val topTracks: List<Track> = emptyList(),
    val shelves: List<Shelf> = emptyList(),
)

@Serializable
data class Playlist(
    val id: String,
    val providerId: String,
    val title: String,
    val description: String = "",
    val owner: String = "",
    val artworkUrl: String? = null,
    val isEditable: Boolean = false,
    val isPrivate: Boolean = false,
    val isRemote: Boolean = false,
    val trackCount: Int? = null,
    val tracks: List<Track> = emptyList(),
)

@Serializable
data class FeedItem(
    val id: String,
    val providerId: String,
    val kind: ItemKind,
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String? = null,
    val track: Track? = null,
    val badge: String? = null,
)

@Serializable
data class FeedTab(
    val id: String,
    val title: String,
)

@Serializable
data class Shelf(
    val id: String,
    val title: String,
    val items: List<FeedItem>,
    val style: ShelfStyle = ShelfStyle.CARDS,
)

@Serializable
enum class ShelfStyle {
    CARDS,
    LIST_ROWS,
    LARGE_HERO,
    CHIPS,
}

@Serializable
data class FeedPage<T>(
    val items: List<T>,
    val nextCursor: String? = null,
    val tabs: List<FeedTab> = emptyList(),
)

@Serializable
data class StreamInfo(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val bitrateKbps: Int? = null,
    val codec: String? = null,
    val qualityLabel: String = "",
    val isLossless: Boolean = false,
    val isLive: Boolean = false,
    val expiresAtMs: Long? = null,
    val sourceProviderId: String = "",
)

@Serializable
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

@Serializable
data class LyricLine(
    val startMs: Long,
    val endMs: Long? = null,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val translation: String? = null,
    val romanized: String? = null,
)

@Serializable
data class LyricsResult(
    val source: String,
    val title: String = "",
    val synced: List<LyricLine> = emptyList(),
    val plain: String = "",
    val hasWordSync: Boolean = false,
    val isRomanized: Boolean = false,
    val isTranslated: Boolean = false,
    val translationLang: String? = null,
)

@Serializable
data class CanvasInfo(
    val videoUrl: String,
    val source: String,
    val thumbnailUrl: String? = null,
)

@Serializable
data class RadioStation(
    val id: String,
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val group: String = "",
    val country: String = "",
    val tags: List<String> = emptyList(),
    val bitrateKbps: Int? = null,
)

@Serializable
data class PodcastFeed(
    val id: String,
    val title: String,
    val feedUrl: String,
    val author: String = "",
    val artworkUrl: String? = null,
    val description: String = "",
    val episodes: List<Track> = emptyList(),
)

@Serializable
data class SearchGroup(
    val providerId: String,
    val providerName: String,
    val category: SourceCategory,
    val items: List<FeedItem>,
    val error: String? = null,
    val durationMs: Long = 0L,
)

@Serializable
enum class ProviderCapability {
    HOME,
    SEARCH,
    TRACK,
    ALBUM,
    ARTIST,
    PLAYLIST,
    PLAYLIST_EDIT,
    LYRICS,
    RADIO,
    AUTH,
    TRACKER,
    DOWNLOAD,
    SETTINGS,
    CANVAS,
    STREAM_RESOLVER,
}

@Serializable
data class SettingItem(
    val key: String,
    val title: String,
    val description: String = "",
    val kind: SettingKind,
    val defaultValue: String = "",
    val options: List<SettingOption> = emptyList(),
    val value: String = defaultValue,
    val min: Float = 0f,
    val max: Float = 100f,
    val steps: Int = 0,
)

@Serializable
enum class SettingKind {
    SWITCH,
    TEXT,
    SECRET,
    SELECT,
    NUMBER,
    SLIDER,
    CATEGORY,
    ACTION,
    INFO,
}

@Serializable
data class SettingOption(
    val label: String,
    val value: String,
)

@Serializable
data class AuthMethodInfo(
    val id: String,
    val label: String,
    val kind: AuthKind,
    val startUrl: String? = null,
    val fields: List<SettingItem> = emptyList(),
)

@Serializable
enum class AuthKind {
    WEBVIEW,
    COOKIE,
    CREDENTIALS,
    TOKEN,
}

@Serializable
data class SkipSegment(
    val startMs: Long,
    val endMs: Long,
    val category: String,
)
