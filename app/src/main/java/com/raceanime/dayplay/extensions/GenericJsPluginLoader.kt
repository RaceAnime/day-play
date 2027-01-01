package com.raceanime.dayplay.extensions

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.core.repo.InstalledExtension
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Isolated QuickJS adapter for generic `plugins.json` JavaScript music/lyrics providers
 * exporting `search(query)` and `resolveStream(trackId)`.
 */
class GenericJsPluginProvider(
    private val installed: InstalledExtension,
    private val httpClient: OkHttpClient,
) : SearchProvider, TrackProvider {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    override val id = "js_${installed.id}"
    override val name = installed.name
    override val category = SourceCategory.EXTENSIONS
    override val description = installed.description
    override val version = installed.version
    override val capabilities = setOf(ProviderCapability.SEARCH, ProviderCapability.TRACK)

    private fun readScript(): String = File(installed.filePath).readText(Charsets.UTF_8)

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        val raw = runJs(readScript()) { qjs ->
            val q = query.replace("\\", "\\\\").replace("\"", "\\\"")
            qjs.evaluate<String>("(async () => JSON.stringify(await (module.exports.search || globalThis.search)(\"$q\")))()")
        } ?: return@withContext FeedPage(emptyList())
        val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return@withContext FeedPage(emptyList())
        val items = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val tid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val artist = o["artist"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val art = o["artwork"]?.jsonPrimitive?.contentOrNull ?: o["artworkUrl"]?.jsonPrimitive?.contentOrNull
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: o["streamUrl"]?.jsonPrimitive?.contentOrNull
            val t = Track(tid, id, title, artist, artworkUrl = art, streamUrl = url)
            FeedItem(tid, id, ItemKind.TRACK, title, artist, art, t)
        }
        FeedPage(items)
    }

    override suspend fun resolveStream(track: Track): StreamInfo = withContext(Dispatchers.IO) {
        val preResolved = track.streamUrl
        if (!preResolved.isNullOrBlank()) {
            return@withContext StreamInfo(url = preResolved, qualityLabel = name, sourceProviderId = id)
        }
        val raw = runJs(readScript()) { qjs ->
            val tid = track.id.replace("\\", "\\\\").replace("\"", "\\\"")
            qjs.evaluate<String>("(async () => JSON.stringify(await (module.exports.resolveStream || globalThis.resolveStream)(\"$tid\")))()")
        } ?: error("JS plugin $name did not return a stream URL")
        val obj = json.parseToJsonElement(raw).jsonObject
        val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: error("Missing stream 'url' from $name")
        StreamInfo(url = url, qualityLabel = obj["quality"]?.jsonPrimitive?.contentOrNull ?: name, sourceProviderId = id)
    }

    private suspend fun runJs(script: String, block: suspend (QuickJs) -> String): String? {
        val qjs = QuickJs.create(Dispatchers.IO)
        return try {
            qjs.asyncFunction("__dp_fetch") { args ->
                val url = args.getOrNull(0)?.toString().orEmpty()
                httpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    buildJsonObject {
                        put("ok", resp.isSuccessful)
                        put("status", resp.code)
                        put("url", resp.request.url.toString())
                        put("headers", buildJsonObject {})
                        put("body", resp.body.string().take(4 * 1024 * 1024))
                    }.toString()
                }
            }
            qjs.function("__dp_btoa") { Base64.encodeToString(it[0].toString().toByteArray(Charsets.ISO_8859_1), Base64.NO_WRAP) }
            qjs.function("__dp_atob") { String(Base64.decode(it[0].toString(), Base64.DEFAULT), Charsets.ISO_8859_1) }
            qjs.evaluate<Unit>(ArchStreamAugmenter.POLYFILL_JS)
            qjs.evaluate<Unit>("var module = { exports: {} }; var exports = module.exports;\n$script")
            block(qjs)
        } catch (_: Exception) {
            null
        } finally {
            qjs.close()
        }
    }
}
