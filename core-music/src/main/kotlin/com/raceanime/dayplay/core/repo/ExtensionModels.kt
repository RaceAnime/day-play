package com.raceanime.dayplay.core.repo

import kotlinx.serialization.Serializable

@Serializable
enum class ExtensionFormat(val label: String, val fileExtension: String) {
    ECHO_INDEX("Echo (.eapk/.ewasm)", ""),
    EWASM("Echo .ewasm", "ewasm"),
    EAPK("Echo .eapk", "eapk"),
    ARCH("ArchiveTune .arch", "arch"),
    JS_PLUGIN("JS Plugin", "js"),
    STREMIO("Stremio Addon", "json"),
    JAR_APK("Local APK/JAR", "apk"),
    SERVER("Media Server", ""),
    RADIO_M3U("M3U Radio", "m3u"),
    PODCAST_RSS("RSS Podcast", "xml"),
    CUSTOM_SCRAPER("Custom Scraper", "json"),
}

@Serializable
enum class ExtensionRole(val label: String) {
    MUSIC("Music"),
    LYRICS("Lyrics"),
    TRACKER("Tracker"),
    DOWNLOADER("Downloader"),
    AUGMENTER("Audio/Lyrics Addon"),
    MISC("Utility"),
}

@Serializable
enum class CompatibilityStatus(val label: String) {
    COMPATIBLE("Compatible"),
    PARTIAL("Partial"),
    UNSUPPORTED_ATTESTATION("Needs appAttestation@1"),
    NEEDS_CREDENTIALS("Needs Auth"),
    INCOMPATIBLE_API("Incompatible API"),
}

@Serializable
data class ExtensionRepo(
    val id: String,
    val name: String,
    val inputUrl: String,
    val resolvedUrl: String,
    val formatHint: ExtensionFormat? = null,
    val enabled: Boolean = true,
    val lastSyncedMs: Long = 0L,
    val extensionCount: Int = 0,
    val lastError: String? = null,
)

@Serializable
data class AvailableExtension(
    val id: String,
    val packageId: String,
    val name: String,
    val version: String,
    val versionCode: Int = 1,
    val format: ExtensionFormat,
    val role: ExtensionRole = ExtensionRole.MUSIC,
    val repoId: String,
    val repoName: String,
    val downloadUrl: String,
    val homepageUrl: String? = null,
    val updateUrl: String? = null,
    val description: String = "",
    val author: String = "",
    val iconUrl: String? = null,
    val language: String = "all",
    val tags: List<String> = emptyList(),
    val isAdult: Boolean = false,
    val requestedPermissions: List<String> = emptyList(),
    val compatibility: CompatibilityStatus = CompatibilityStatus.COMPATIBLE,
    val compatibilityNote: String? = null,
)

@Serializable
data class InstalledExtension(
    val id: String,
    val packageId: String,
    val name: String,
    val version: String,
    val versionCode: Int = 1,
    val format: ExtensionFormat,
    val role: ExtensionRole = ExtensionRole.MUSIC,
    val filePath: String,
    val sourceUrl: String? = null,
    val repoId: String? = null,
    val description: String = "",
    val author: String = "",
    val iconUrl: String? = null,
    val language: String = "all",
    val enabled: Boolean = true,
    val installedAtMs: Long = 0L,
    val requestedPermissions: List<String> = emptyList(),
    val approvedPermissions: Set<String> = emptySet(),
    val compatibility: CompatibilityStatus = CompatibilityStatus.COMPATIBLE,
    val compatibilityNote: String? = null,
    val loadError: String? = null,
)

@Serializable
data class RepoFetchDiagnostic(
    val timestampMs: Long,
    val input: String,
    val resolvedUrl: String,
    val httpStatus: Int? = null,
    val contentType: String? = null,
    val rawSnippet: String = "",
    val parsedCount: Int = 0,
    val detectedFormat: ExtensionFormat? = null,
    val error: String? = null,
)

@Serializable
data class RepoParseResult(
    val repoName: String?,
    val format: ExtensionFormat?,
    val extensions: List<AvailableExtension>,
    val diagnostic: RepoFetchDiagnostic,
)

@Serializable
data class ServerConfig(
    val id: String,
    val kind: ServerKind,
    val name: String,
    val baseUrl: String,
    val username: String = "",
    val secret: String = "",
    val token: String = "",
    val transcodeBitrateKbps: Int = 0,
    val enabled: Boolean = true,
)

@Serializable
enum class ServerKind(val label: String) {
    SUBSONIC("Subsonic / OpenSubsonic"),
    NAVIDROME("Navidrome"),
    AMPACHE("Ampache"),
    JELLYFIN("Jellyfin"),
    EMBY("Emby"),
    PLEX("Plex"),
}

@Serializable
data class CustomScraperConfig(
    val id: String,
    val name: String,
    val searchUrlTemplate: String,
    val streamUrlJsonPath: String,
    val titleJsonPath: String = "title",
    val artistJsonPath: String = "artist",
    val idJsonPath: String = "id",
    val artworkJsonPath: String = "artwork",
    val itemsJsonPath: String = "items",
    val regexPattern: String = "",
    val headers: Map<String, String> = emptyMap(),
    val requiresWebViewCookies: Boolean = false,
    val cookieDomain: String = "",
    val enabled: Boolean = true,
)
