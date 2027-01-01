package com.raceanime.dayplay.extensions

import android.util.Base64
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import com.raceanime.dayplay.core.model.CanvasInfo
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.StreamAugmenterProvider
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.InstalledExtension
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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.zip.ZipFile

/**
 * ArchiveTune `.arch` QuickJS module loader.
 * Parses `manifest.json` + `provider.js` + optional `icon.png` from a `.arch` ZIP,
 * checks & flags `appAttestation@1` honestly, and executes inside `quickjs-kt-android`
 * with clean Web API polyfills (`fetch`, `Headers`, `URL`, `URLSearchParams`,
 * `TextEncoder`/`TextDecoder`, `atob`/`btoa`, `AbortController`, `setTimeout`).
 */
class ArchiveTuneArchLoader(
    private val httpClient: OkHttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class ArchPackage(
        val manifest: JsonObject,
        val script: String,
        val iconBytes: ByteArray?,
    )

    fun readPackage(file: File): ArchPackage {
        var manifestText: String? = null
        var scriptText: String? = null
        var icon: ByteArray? = null
        ZipFile(file).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                when (entry.name) {
                    "manifest.json" -> manifestText = zip.getInputStream(entry).readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF")
                    "provider.js" -> scriptText = zip.getInputStream(entry).readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF")
                    "icon.png" -> icon = zip.getInputStream(entry).readBytes()
                }
            }
        }
        val mText = manifestText ?: error(".arch package missing root manifest.json")
        val sText = scriptText ?: error(".arch package missing root provider.js")
        val mObj = json.parseToJsonElement(mText).jsonObject
        return ArchPackage(mObj, sText, icon)
    }

    fun inspect(file: File): InstalledExtension {
        val pkg = readPackage(file)
        val m = pkg.manifest
        val features = (m["features"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val needsAttestation = features.any { it.contains("appAttestation", ignoreCase = true) }
        return InstalledExtension(
            id = m.str("id") ?: file.nameWithoutExtension,
            packageId = m.str("id") ?: file.nameWithoutExtension,
            name = m.str("name") ?: file.nameWithoutExtension,
            version = m.str("version") ?: "1.0.0",
            format = ExtensionFormat.ARCH,
            filePath = file.absolutePath,
            description = m.str("description").orEmpty(),
            author = m.str("author").orEmpty(),
            installedAtMs = System.currentTimeMillis(),
            compatibility = if (needsAttestation) CompatibilityStatus.UNSUPPORTED_ATTESTATION else CompatibilityStatus.COMPATIBLE,
            compatibilityNote = if (needsAttestation) {
                "Requires appAttestation@1 hardware attestation bound to ArchiveTune; skipped safely in Day Play."
            } else null,
        )
    }

    suspend fun load(installed: InstalledExtension): Result<ArchStreamAugmenter> = withContext(Dispatchers.IO) {
        runCatching {
            require(installed.compatibility != CompatibilityStatus.UNSUPPORTED_ATTESTATION) {
                "Skipped: ${installed.name} requires appAttestation@1"
            }
            val pkg = readPackage(File(installed.filePath))
            ArchStreamAugmenter(installed, pkg.script, httpClient)
        }
    }

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}

class ArchStreamAugmenter(
    private val installed: InstalledExtension,
    private val script: String,
    private val httpClient: OkHttpClient,
) : StreamAugmenterProvider {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    override val id = "arch_${installed.id}"
    override val name = installed.name
    override val category = SourceCategory.EXTENSIONS
    override val description = installed.description
    override val version = installed.version
    override val capabilities = setOf(ProviderCapability.STREAM_RESOLVER, ProviderCapability.LYRICS, ProviderCapability.CANVAS)

    override suspend fun findMatchingStream(track: Track): StreamInfo? = withContext(Dispatchers.IO) {
        runCatching {
            withQuickJs { qjs ->
                val songJson = buildJsonObject {
                    put("id", track.id)
                    put("title", track.title)
                    put("artist", track.artist)
                    put("album", track.album)
                    put("durationMs", track.durationMs)
                }.toString()
                val query = "${track.title} ${track.artist}".trim()
                val raw = qjs.evaluate<String>(
                    """
                    (async () => {
                        const res = await module.exports.searchTracks(${query.jsQuote()}, 5, { song: $songJson, settings: {} });
                        const list = Array.isArray(res) ? res : (res && res.tracks ? res.tracks : []);
                        if (!list.length) return "";
                        const st = await module.exports.getTrackStreamUrl(list[0], { song: $songJson, settings: {} });
                        return JSON.stringify(st || {});
                    })()
                    """.trimIndent(),
                )
                if (raw.isBlank()) return@withQuickJs null
                val obj = json.parseToJsonElement(raw).jsonObject
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@withQuickJs null
                val headers = (obj["headers"] as? JsonObject)?.mapNotNull { (k, v) ->
                    v.jsonPrimitive.contentOrNull?.let { k to it }
                }?.toMap().orEmpty()
                StreamInfo(
                    url = url,
                    headers = headers,
                    mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull,
                    qualityLabel = obj["quality"]?.jsonPrimitive?.contentOrNull ?: "${name} (.arch)",
                    isLossless = obj["lossless"]?.jsonPrimitive?.contentOrNull == "true" ||
                        obj["mimeType"]?.jsonPrimitive?.contentOrNull?.contains("flac", true) == true,
                    sourceProviderId = id,
                )
            }
        }.getOrNull()
    }

    override suspend fun findMatchingLyrics(track: Track): LyricsResult? = null
    override suspend fun findMatchingCanvas(track: Track): CanvasInfo? = null

    private suspend fun <T> withQuickJs(block: suspend (QuickJs) -> T): T {
        val qjs = QuickJs.create(Dispatchers.IO)
        try {
            qjs.asyncFunction("__dp_fetch") { args ->
                val url = args.getOrNull(0)?.toString().orEmpty()
                val method = args.getOrNull(1)?.toString()?.ifBlank { "GET" } ?: "GET"
                val headersJson = args.getOrNull(2)?.toString().orEmpty()
                val body = args.getOrNull(3)?.toString()
                val reqBuilder = Request.Builder().url(url)
                if (headersJson.startsWith("{")) {
                    runCatching { json.parseToJsonElement(headersJson).jsonObject }.getOrNull()?.forEach { (k, v) ->
                        v.jsonPrimitive.contentOrNull?.let { reqBuilder.header(k, it) }
                    }
                }
                val reqBody = if (body != null && method.uppercase() !in setOf("GET", "HEAD")) {
                    body.toRequestBody("application/json".toMediaTypeOrNull())
                } else null
                reqBuilder.method(method.uppercase(), reqBody)
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val respHeaders = buildJsonObject {
                        resp.headers.names().forEach { n -> put(n.lowercase(), resp.header(n).orEmpty()) }
                    }
                    buildJsonObject {
                        put("ok", resp.isSuccessful)
                        put("status", resp.code)
                        put("url", resp.request.url.toString())
                        put("headers", respHeaders)
                        put("body", resp.body.string().take(8 * 1024 * 1024))
                    }.toString()
                }
            }
            qjs.function("__dp_btoa") { args ->
                Base64.encodeToString(args[0].toString().toByteArray(Charsets.ISO_8859_1), Base64.NO_WRAP)
            }
            qjs.function("__dp_atob") { args ->
                String(Base64.decode(args[0].toString(), Base64.DEFAULT), Charsets.ISO_8859_1)
            }
            qjs.evaluate<Unit>(POLYFILL_JS)
            qjs.evaluate<Unit>("var module = { exports: {} }; var exports = module.exports;\n$script")
            return block(qjs)
        } finally {
            qjs.close()
        }
    }

    private fun String.jsQuote(): String = "\"" + this.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    companion object {
        const val POLYFILL_JS = """
            globalThis.console = { log(){}, info(){}, warn(){}, error(){}, debug(){} };
            globalThis.btoa = (s) => __dp_btoa(String(s));
            globalThis.atob = (s) => __dp_atob(String(s));
            globalThis.TextEncoder = class { encode(str) { const s = unescape(encodeURIComponent(String(str))); const a = new Uint8Array(s.length); for (let i=0;i<s.length;i++) a[i]=s.charCodeAt(i); return a; } };
            globalThis.TextDecoder = class { decode(arr) { let s=''; const u=arr instanceof Uint8Array?arr:new Uint8Array(arr); for (let i=0;i<u.length;i++) s+=String.fromCharCode(u[i]); return decodeURIComponent(escape(s)); } };
            globalThis.Headers = class Headers {
              constructor(init) { this._m = {}; if (init) Object.keys(init).forEach(k => this._m[k.toLowerCase()] = String(init[k])); }
              get(k) { return this._m[String(k).toLowerCase()] ?? null; }
              set(k, v) { this._m[String(k).toLowerCase()] = String(v); }
              append(k, v) { const lk=String(k).toLowerCase(); this._m[lk] = this._m[lk] ? this._m[lk]+', '+v : String(v); }
              has(k) { return String(k).toLowerCase() in this._m; }
              delete(k) { delete this._m[String(k).toLowerCase()]; }
              entries() { return Object.entries(this._m); }
              keys() { return Object.keys(this._m); }
              forEach(fn) { Object.entries(this._m).forEach(([k,v]) => fn(v, k, this)); }
            };
            globalThis.URLSearchParams = class URLSearchParams {
              constructor(init) {
                this._p = [];
                if (typeof init === 'string') init.replace(/^\?/, '').split('&').filter(Boolean).forEach(kv => { const [k,...r]=kv.split('='); this._p.push([decodeURIComponent(k||''), decodeURIComponent(r.join('=')||'')]); });
                else if (init && typeof init === 'object') Object.entries(init).forEach(([k,v]) => this._p.push([k, String(v)]));
              }
              get(k) { const f=this._p.find(e=>e[0]===k); return f?f[1]:null; }
              set(k,v) { this._p=this._p.filter(e=>e[0]!==k); this._p.push([k,String(v)]); }
              append(k,v) { this._p.push([k,String(v)]); }
              toString() { return this._p.map(([k,v])=>encodeURIComponent(k)+'='+encodeURIComponent(v)).join('&'); }
            };
            globalThis.URL = class URL {
              constructor(u, base) {
                const raw = base && !/^https?:/i.test(u) ? (String(base).replace(/\/[^/]*$/, '/') + u) : String(u);
                this.href = raw;
                const m = raw.match(/^(https?:)\/\/([^/?#]+)([^?#]*)(\?[^#]*)?(#.*)?$/i);
                this.protocol = m ? m[1] : 'https:'; this.host = m ? m[2] : ''; this.pathname = m ? m[3] : ''; this.search = m ? (m[4]||'') : ''; this.hash = m ? (m[5]||'') : '';
                this.searchParams = new URLSearchParams(this.search);
              }
              toString() { return this.href; }
            };
            globalThis.AbortController = class { constructor() { this.signal = { aborted: false }; } abort() { this.signal.aborted = true; } };
            globalThis.setTimeout = (fn) => { try { fn(); } catch(_){} return 0; };
            globalThis.clearTimeout = () => {};
            globalThis.fetch = async (url, opts) => {
              const o = opts || {};
              const hdrs = o.headers instanceof Headers ? Object.fromEntries(o.headers.entries()) : (o.headers || {});
              const raw = await __dp_fetch(String(url), o.method || 'GET', JSON.stringify(hdrs), o.body != null ? String(o.body) : '');
              const parsed = JSON.parse(raw);
              const makeResp = () => ({
                ok: parsed.ok, status: parsed.status, url: parsed.url,
                headers: new Headers(parsed.headers || {}),
                text: async () => parsed.body,
                json: async () => JSON.parse(parsed.body),
                arrayBuffer: async () => new TextEncoder().encode(parsed.body).buffer,
                clone: () => makeResp(),
              });
              return makeResp();
            };
        """
    }
}
