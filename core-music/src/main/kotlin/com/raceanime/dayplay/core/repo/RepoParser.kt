package com.raceanime.dayplay.core.repo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

/**
 * Universal repository/manifest parser with full diagnostics.
 * Supports:
 *  - Echo index JSON (`echo_extensions.json`: `id`, `type`, `name`, `subtitle`, `iconUrl`, `url` [homepage], `updateUrl` [releases/latest])
 *  - Echo 2027 `.ewasm` store JSON (`{ "extensions": [...] }`)
 *  - Echo legacy `.eapk` store JSON / GitHub releases JSON arrays
 *  - ArchiveTune `.arch` module index JSON (flags `appAttestation@1` honestly)
 *  - Generic QuickJS `plugins.json` repositories
 *  - Stremio addon `manifest.json` (`stremio://` or `https://`)
 *  - M3U / M3U8 radio playlists
 *  - RSS / Atom podcast feeds
 */
object RepoParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun normalizeInputUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("stremio://", ignoreCase = true) ->
                "https://" + trimmed.removePrefix("stremio://").removePrefix("STREMIO://")
            trimmed.startsWith("github:", ignoreCase = true) -> {
                val spec = trimmed.removePrefix("github:").trim()
                "https://raw.githubusercontent.com/$spec"
            }
            trimmed.contains("github.com/") && trimmed.contains("/blob/") ->
                trimmed.replace("github.com/", "raw.githubusercontent.com/").replace("/blob/", "/")
            else -> trimmed
        }
    }

    fun parse(
        input: String,
        resolvedUrl: String,
        repoId: String,
        body: String,
        httpStatus: Int?,
        contentType: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): RepoParseResult {
        val snippet = body.trim().take(600)
        val trimmed = body.trim()

        if (httpStatus != null && httpStatus >= 400) {
            return RepoParseResult(
                repoName = null,
                format = null,
                extensions = emptyList(),
                diagnostic = RepoFetchDiagnostic(
                    timestampMs = nowMs,
                    input = input,
                    resolvedUrl = resolvedUrl,
                    httpStatus = httpStatus,
                    contentType = contentType,
                    rawSnippet = snippet,
                    parsedCount = 0,
                    error = "HTTP $httpStatus returned by server",
                ),
            )
        }

        if (trimmed.isEmpty()) {
            return errorResult(input, resolvedUrl, httpStatus, contentType, "", "Empty response body", nowMs)
        }

        // M3U / M3U8 radio playlist
        if (trimmed.startsWith("#EXTM3U", ignoreCase = true) ||
            resolvedUrl.substringBefore('?').endsWith(".m3u", true) ||
            resolvedUrl.substringBefore('?').endsWith(".m3u8", true)
        ) {
            val item = AvailableExtension(
                id = "m3u_$repoId",
                packageId = "m3u.$repoId",
                name = inferTitleFromUrl(resolvedUrl).ifBlank { "Radio Playlist" },
                version = "1.0.0",
                format = ExtensionFormat.RADIO_M3U,
                role = ExtensionRole.MUSIC,
                repoId = repoId,
                repoName = "Radio Playlist",
                downloadUrl = resolvedUrl,
                description = "M3U/M3U8 radio playlist",
            )
            return ok(item.repoName, ExtensionFormat.RADIO_M3U, listOf(item), input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
        }

        // RSS / Atom podcast feed
        if (trimmed.startsWith("<?xml", ignoreCase = true) ||
            trimmed.contains("<rss", ignoreCase = true) ||
            trimmed.contains("<feed", ignoreCase = true)
        ) {
            val title = Regex("<title>(?:<!\\[CDATA\\[)?([^<\\]]+)", RegexOption.IGNORE_CASE)
                .find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotBlank() } ?: inferTitleFromUrl(resolvedUrl)
            val item = AvailableExtension(
                id = "rss_$repoId",
                packageId = "rss.$repoId",
                name = title.ifBlank { "Podcast Feed" },
                version = "1.0.0",
                format = ExtensionFormat.PODCAST_RSS,
                role = ExtensionRole.MUSIC,
                repoId = repoId,
                repoName = title.ifBlank { "Podcast Feed" },
                downloadUrl = resolvedUrl,
                description = "RSS/Atom podcast feed",
            )
            return ok(item.repoName, ExtensionFormat.PODCAST_RSS, listOf(item), input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
        }

        val element = try {
            json.parseToJsonElement(trimmed)
        } catch (e: Exception) {
            return errorResult(input, resolvedUrl, httpStatus, contentType, snippet, "JSON parse error: ${e.message}", nowMs)
        }

        return try {
            when (element) {
                is JsonArray -> parseArray(element, repoId, input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
                is JsonObject -> parseObject(element, repoId, input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
                else -> errorResult(input, resolvedUrl, httpStatus, contentType, snippet, "Unsupported JSON root type", nowMs)
            }
        } catch (e: Exception) {
            errorResult(input, resolvedUrl, httpStatus, contentType, snippet, "Schema parse error: ${e.message}", nowMs)
        }
    }

    private fun parseObject(
        obj: JsonObject,
        repoId: String,
        input: String,
        resolvedUrl: String,
        httpStatus: Int?,
        contentType: String?,
        snippet: String,
        nowMs: Long,
    ): RepoParseResult {
        val repoName = obj.str("name") ?: obj.str("title") ?: inferTitleFromUrl(resolvedUrl)

        // 1. Stremio addon manifest
        if ("catalogs" in obj && "resources" in obj && "id" in obj) {
            val id = obj.str("id") ?: repoId
            val ext = AvailableExtension(
                id = "stremio_$id",
                packageId = id,
                name = obj.str("name") ?: id,
                version = obj.str("version") ?: "1.0.0",
                format = ExtensionFormat.STREMIO,
                role = ExtensionRole.MUSIC,
                repoId = repoId,
                repoName = repoName,
                downloadUrl = resolvedUrl,
                description = obj.str("description").orEmpty(),
                iconUrl = obj.str("logo"),
                tags = listOf("stremio", "audio"),
            )
            return ok(ext.name, ExtensionFormat.STREMIO, listOf(ext), input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
        }

        // 2. Echo store JSON (`extensions`), ArchiveTune module index (`modules`), or generic (`plugins`)
        val listKey = listOf("extensions", "modules", "plugins", "items").firstOrNull { obj[it] is JsonArray }
        if (listKey != null) {
            val arr = obj[listKey]!!.jsonArray
            val list = arr.mapNotNull { el ->
                (el as? JsonObject)?.let { parseEntry(it, repoId, repoName, resolvedUrl, listKey) }
            }
            val detected = list.firstOrNull()?.format
            if (list.isEmpty()) {
                return errorResult(
                    input, resolvedUrl, httpStatus, contentType, snippet,
                    "Found '$listKey' array with ${arr.size} entries, but none had a usable id/download URL",
                    nowMs,
                )
            }
            return ok(repoName, detected, list, input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
        }

        // 3. Single extension manifest object
        if ("id" in obj && ("version" in obj || "updateUrl" in obj || "downloadUrl" in obj || "url" in obj || "entry" in obj)) {
            val single = parseEntry(obj, repoId, repoName, resolvedUrl, "single")
                ?: return errorResult(input, resolvedUrl, httpStatus, contentType, snippet, "Missing download URL in single extension manifest", nowMs)
            return ok(repoName, single.format, listOf(single), input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
        }

        return errorResult(
            input, resolvedUrl, httpStatus, contentType, snippet,
            "Unrecognized JSON repo format. Keys: ${obj.keys.take(12).joinToString(", ")}",
            nowMs,
        )
    }

    private fun parseArray(
        arr: JsonArray,
        repoId: String,
        input: String,
        resolvedUrl: String,
        httpStatus: Int?,
        contentType: String?,
        snippet: String,
        nowMs: Long,
    ): RepoParseResult {
        val repoName = inferTitleFromUrl(resolvedUrl)
        val parsed = mutableListOf<AvailableExtension>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val assets = obj["assets"] as? JsonArray
            if (assets != null) {
                val tag = obj.str("tag_name") ?: "1.0.0"
                for (assetEl in assets) {
                    val asset = assetEl as? JsonObject ?: continue
                    val fileName = asset.str("name").orEmpty()
                    val dl = asset.str("browser_download_url").orEmpty()
                    val fmt = detectFormatFromUrl(fileName) ?: continue
                    val id = fileName.substringBeforeLast('.')
                    parsed += AvailableExtension(
                        id = id,
                        packageId = id,
                        name = id,
                        version = tag.removePrefix("v"),
                        format = fmt,
                        role = ExtensionRole.MUSIC,
                        repoId = repoId,
                        repoName = repoName,
                        downloadUrl = dl,
                        description = obj.str("name").orEmpty(),
                    )
                }
            } else {
                parseEntry(obj, repoId, repoName, resolvedUrl, "array")?.let { parsed += it }
            }
        }
        if (parsed.isEmpty()) {
            return errorResult(
                input, resolvedUrl, httpStatus, contentType, snippet,
                "JSON array had ${arr.size} entries, but none matched Echo index, .ewasm, .eapk, .arch, or JS plugin formats",
                nowMs,
            )
        }
        return ok(repoName, parsed.first().format, parsed, input, resolvedUrl, httpStatus, contentType, snippet, nowMs)
    }

    private fun parseEntry(
        obj: JsonObject,
        repoId: String,
        repoName: String,
        baseUrl: String,
        listKey: String,
    ): AvailableExtension? {
        // Explicit Echo index detection (e.g., itsmechinmoy/echo-extensions/echo_extensions.json):
        // `url` is a website/repo homepage; `updateUrl` is the actual GitHub releases endpoint!
        val explicitUpdateUrl = obj.str("updateUrl") ?: obj.str("update_url")
        val explicitDownloadUrl = obj.str("downloadUrl")
            ?: obj.str("download_url")
            ?: obj.str("wasmUrl")
            ?: obj.str("apkUrl")
            ?: obj.str("archUrl")
            ?: obj.str("file")
            ?: obj.str("entry")
            ?: obj.nestedUrl("download")
        val rawUrlField = obj.str("url")
        val echoType = obj.str("type")?.lowercase()

        val isEchoIndexEntry = explicitDownloadUrl == null &&
            explicitUpdateUrl != null &&
            (echoType in setOf("music", "lyrics", "tracker", "misc", "downloader") ||
                explicitUpdateUrl.contains("github.com/repos/") ||
                explicitUpdateUrl.contains("github.com/"))

        val rawTarget = explicitDownloadUrl
            ?: if (isEchoIndexEntry) explicitUpdateUrl
            else rawUrlField ?: explicitUpdateUrl
            ?: return null

        val downloadUrl = normalizeInputUrl(resolveRelative(baseUrl, rawTarget))
        val homepageUrl = rawUrlField?.takeIf { it != downloadUrl }
        val id = obj.str("id") ?: obj.str("packageId") ?: obj.str("internalName")
            ?: downloadUrl.substringAfterLast('/').substringBefore('?').substringBeforeLast('.')
        val pkgId = obj.str("packageId") ?: obj.str("package") ?: id
        val name = obj.str("name") ?: obj.str("title") ?: id
        val rawVersion = obj.str("version") ?: obj.str("ver")
        val version = rawVersion ?: if (isEchoIndexEntry) "latest" else "1.0.0"
        val versionCode = obj.int("versionCode") ?: obj.int("version_code") ?: 1
        val description = obj.str("description") ?: obj.str("subtitle").orEmpty()

        val role = when (echoType) {
            "lyrics" -> ExtensionRole.LYRICS
            "tracker" -> ExtensionRole.TRACKER
            "downloader" -> ExtensionRole.DOWNLOADER
            "misc" -> ExtensionRole.MISC
            else -> if (listKey == "modules" || downloadUrl.lowercase().contains(".arch")) ExtensionRole.AUGMENTER else ExtensionRole.MUSIC
        }

        val runtimeHint = obj.str("runtime")?.lowercase().orEmpty()
        val lowerDl = downloadUrl.substringBefore('?').lowercase()
        val format = when {
            runtimeHint == "wasm" || lowerDl.endsWith(".ewasm") -> ExtensionFormat.EWASM
            lowerDl.endsWith(".eapk") -> ExtensionFormat.EAPK
            lowerDl.endsWith(".arch") || listKey == "modules" -> ExtensionFormat.ARCH
            isEchoIndexEntry -> ExtensionFormat.ECHO_INDEX
            lowerDl.endsWith(".js") || listKey == "plugins" -> ExtensionFormat.JS_PLUGIN
            lowerDl.endsWith(".apk") || lowerDl.endsWith(".jar") -> ExtensionFormat.JAR_APK
            downloadUrl.contains("api.github.com/repos/") || downloadUrl.contains("/releases") -> ExtensionFormat.ECHO_INDEX
            else -> detectFormatFromUrl(downloadUrl) ?: ExtensionFormat.ECHO_INDEX
        }

        // If `url` is a plain website homepage with NO updateUrl and NO file extension, flag honestly instead of pretending it's a JS plugin!
        val isWebsiteOnly = format == ExtensionFormat.ECHO_INDEX &&
            explicitUpdateUrl == null &&
            explicitDownloadUrl == null &&
            !downloadUrl.contains("github.com")

        val features = (obj["features"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val requiresAttestation = features.any { it.contains("appAttestation", ignoreCase = true) }
        val perms = extractPermissions(obj["permissions"])

        val compat = when {
            requiresAttestation -> CompatibilityStatus.UNSUPPORTED_ATTESTATION
            isWebsiteOnly -> CompatibilityStatus.INCOMPATIBLE_API
            else -> CompatibilityStatus.COMPATIBLE
        }
        val compatNote = when {
            requiresAttestation -> "Requires appAttestation@1 hardware proof bound to the original host app; cannot be verified in Day Play."
            isWebsiteOnly -> "Entry points to a website homepage ($downloadUrl) with no downloadable release URL."
            isEchoIndexEntry -> "Resolves latest .ewasm / .eapk asset from GitHub Releases on install."
            else -> null
        }

        val tags = (obj["tags"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val author = obj.str("author")
            ?: (obj["authors"] as? JsonArray)?.mapNotNull {
                (it as? JsonObject)?.str("name") ?: (it as? JsonPrimitive)?.contentOrNull
            }?.joinToString(", ").orEmpty()
        val adultStr = obj.str("adultContent")?.lowercase().orEmpty()
        val isAdult = adultStr == "yes" || adultStr == "true" || obj.bool("nsfw") == true

        return AvailableExtension(
            id = id,
            packageId = pkgId,
            name = name,
            version = version,
            versionCode = versionCode,
            format = format,
            role = role,
            repoId = repoId,
            repoName = repoName,
            downloadUrl = downloadUrl,
            homepageUrl = homepageUrl,
            updateUrl = explicitUpdateUrl,
            description = description,
            author = author,
            iconUrl = obj.str("icon")?.let { resolveRelative(baseUrl, it) }
                ?: obj.str("iconUrl")?.let { resolveRelative(baseUrl, it) },
            language = obj.str("lang") ?: obj.str("language") ?: "all",
            tags = tags,
            isAdult = isAdult,
            requestedPermissions = perms,
            compatibility = compat,
            compatibilityNote = compatNote,
        )
    }

    private fun extractPermissions(el: JsonElement?): List<String> = when (el) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonObject -> buildList {
            el.forEach { (k, v) ->
                when (v) {
                    is JsonArray -> {
                        val items = v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        if (items.isNotEmpty()) add("$k:${items.joinToString(",")}")
                    }
                    is JsonPrimitive -> if (v.booleanOrNull == true) add(k)
                    else -> Unit
                }
            }
        }
        else -> emptyList()
    }

    fun detectFormatFromUrl(url: String): ExtensionFormat? {
        val lower = url.substringBefore('?').lowercase()
        return when {
            lower.endsWith(".ewasm") -> ExtensionFormat.EWASM
            lower.endsWith(".eapk") -> ExtensionFormat.EAPK
            lower.endsWith(".arch") -> ExtensionFormat.ARCH
            lower.endsWith(".js") -> ExtensionFormat.JS_PLUGIN
            lower.endsWith(".m3u") || lower.endsWith(".m3u8") -> ExtensionFormat.RADIO_M3U
            lower.endsWith(".xml") || lower.endsWith(".rss") -> ExtensionFormat.PODCAST_RSS
            lower.endsWith(".apk") || lower.endsWith(".jar") -> ExtensionFormat.JAR_APK
            else -> null
        }
    }

    private fun resolveRelative(baseUrl: String, target: String): String {
        if (target.startsWith("http://") || target.startsWith("https://")) return target
        return runCatching { URI(baseUrl).resolve(target).toString() }.getOrDefault(target)
    }

    private fun inferTitleFromUrl(url: String): String = runCatching {
        val uri = URI(url)
        val seg = uri.path.trim('/').split('/').filter { it.isNotBlank() && it != "raw" && it != "main" && it != "master" }
        seg.lastOrNull()?.substringBeforeLast('.') ?: uri.host ?: "Repository"
    }.getOrDefault("Repository")

    private fun ok(
        repoName: String?,
        format: ExtensionFormat?,
        extensions: List<AvailableExtension>,
        input: String,
        resolvedUrl: String,
        httpStatus: Int?,
        contentType: String?,
        snippet: String,
        nowMs: Long,
    ) = RepoParseResult(
        repoName = repoName,
        format = format,
        extensions = extensions,
        diagnostic = RepoFetchDiagnostic(
            timestampMs = nowMs,
            input = input,
            resolvedUrl = resolvedUrl,
            httpStatus = httpStatus,
            contentType = contentType,
            rawSnippet = snippet,
            parsedCount = extensions.size,
            detectedFormat = format,
        ),
    )

    private fun errorResult(
        input: String,
        resolvedUrl: String,
        httpStatus: Int?,
        contentType: String?,
        snippet: String,
        error: String,
        nowMs: Long,
    ) = RepoParseResult(
        repoName = null,
        format = null,
        extensions = emptyList(),
        diagnostic = RepoFetchDiagnostic(
            timestampMs = nowMs,
            input = input,
            resolvedUrl = resolvedUrl,
            httpStatus = httpStatus,
            contentType = contentType,
            rawSnippet = snippet,
            parsedCount = 0,
            error = error,
        ),
    )

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.nestedUrl(key: String): String? = (this[key] as? JsonObject)?.str("url")
}
