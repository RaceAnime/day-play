package com.raceanime.dayplay.auth

import android.webkit.CookieManager
import com.raceanime.dayplay.data.DayPlayStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest

data class GoogleAccountState(
    val isSignedIn: Boolean = false,
    val name: String = "",
    val handle: String = "",
    val avatarUrl: String? = null,
    val isRefreshing: Boolean = false,
    val statusMessage: String? = null,
)

/**
 * Unified Google / YouTube account manager shared across Music mode, Video mode,
 * and NewPipeExtractor. Stores cookies in CookieManager + encrypted DayPlayStore backup
 * and computes SAPISIDHASH headers for authenticated InnerTube calls.
 */
class GoogleAuthManager(
    private val store: DayPlayStore,
    private val httpClient: OkHttpClient,
) {
    companion object {
        private const val KEY_COOKIE_YT = "auth.google.cookie.yt"
        private const val KEY_NAME = "auth.google.name"
        private const val KEY_HANDLE = "auth.google.handle"
        private const val KEY_AVATAR = "auth.google.avatar"
        private const val YT_ORIGIN = "https://www.youtube.com"
        private const val YTM_ORIGIN = "https://music.youtube.com"
        private const val WEB_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val _state = MutableStateFlow(GoogleAccountState())
    val state: StateFlow<GoogleAccountState> = _state.asStateFlow()

    val isSignedIn: Boolean get() = activeCookieHeader() != null

    fun restoreSession() {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        val savedCookie = store.getSecret(KEY_COOKIE_YT)
        val liveCookie = runCatching { cm.getCookie(YT_ORIGIN) }.getOrNull().orEmpty()
        if (savedCookie.isNotBlank() && !hasAuthCookie(liveCookie)) {
            savedCookie.split(';').forEach { pair ->
                val trimmed = pair.trim()
                if (trimmed.contains('=')) {
                    runCatching {
                        cm.setCookie(YT_ORIGIN, "$trimmed; Path=/; Secure")
                        cm.setCookie(YTM_ORIGIN, "$trimmed; Path=/; Secure")
                    }
                }
            }
            runCatching { cm.flush() }
        }
        val active = activeCookieHeader()
        if (active != null) {
            _state.value = GoogleAccountState(
                isSignedIn = true,
                name = store.getSecret(KEY_NAME).ifBlank { "Google Account" },
                handle = store.getSecret(KEY_HANDLE),
                avatarUrl = store.getSecret(KEY_AVATAR).takeIf { it.isNotBlank() },
            )
        }
    }

    fun activeCookieHeader(origin: String = YT_ORIGIN): String? {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        val live = runCatching { cm?.getCookie(origin) }.getOrNull().orEmpty()
        if (hasAuthCookie(live)) return live
        val fallbackLive = runCatching { cm?.getCookie(YT_ORIGIN) }.getOrNull().orEmpty()
        if (hasAuthCookie(fallbackLive)) return fallbackLive
        val saved = store.getSecret(KEY_COOKIE_YT)
        return saved.takeIf { hasAuthCookie(it) }
    }

    fun authHeaders(origin: String = YT_ORIGIN): Map<String, String> {
        val cookie = activeCookieHeader(origin) ?: return emptyMap()
        val sapisid = cookie.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("SAPISID=") || it.startsWith("__Secure-3PAPISID=") }
            ?.substringAfter('=')
            ?: return mapOf("Cookie" to cookie)
        val ts = System.currentTimeMillis() / 1000L
        val hash = MessageDigest.getInstance("SHA-1")
            .digest("$ts $sapisid $origin".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return mapOf(
            "Cookie" to cookie,
            "Authorization" to "SAPISIDHASH ${ts}_$hash",
            "X-Origin" to origin,
            "Origin" to origin,
            "X-Goog-AuthUser" to "0",
        )
    }

    suspend fun captureAndSyncSession(): Result<GoogleAccountState> = withContext(Dispatchers.IO) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.flush()
            val ytCookie = cm.getCookie(YT_ORIGIN).orEmpty()
            val ytmCookie = cm.getCookie(YTM_ORIGIN).orEmpty()
            val combined = when {
                hasAuthCookie(ytCookie) -> ytCookie
                hasAuthCookie(ytmCookie) -> ytmCookie
                else -> error("No Google/YouTube login cookies found yet. Finish signing in first.")
            }
            store.setSecret(KEY_COOKIE_YT, combined)
            _state.value = _state.value.copy(isSignedIn = true, isRefreshing = true, statusMessage = null)

            val profile = fetchAccountProfile(combined)
            val finalState = GoogleAccountState(
                isSignedIn = true,
                name = profile.first.ifBlank { "Google Account" },
                handle = profile.second,
                avatarUrl = profile.third,
                isRefreshing = false,
                statusMessage = "Signed in as ${profile.first.ifBlank { "Google Account" }}",
            )
            store.setSecret(KEY_NAME, finalState.name)
            store.setSecret(KEY_HANDLE, finalState.handle)
            finalState.avatarUrl?.let { store.setSecret(KEY_AVATAR, it) }
            _state.value = finalState
            finalState
        }.onFailure { err ->
            _state.value = _state.value.copy(
                isRefreshing = false,
                statusMessage = err.message ?: "Failed syncing Google account",
            )
        }
    }

    suspend fun refreshProfileIfSignedIn() {
        val cookie = activeCookieHeader() ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                val (name, handle, avatar) = fetchAccountProfile(cookie)
                if (name.isNotBlank()) {
                    store.setSecret(KEY_NAME, name)
                    store.setSecret(KEY_HANDLE, handle)
                    if (!avatar.isNullOrBlank()) store.setSecret(KEY_AVATAR, avatar)
                    _state.value = GoogleAccountState(
                        isSignedIn = true,
                        name = name,
                        handle = handle,
                        avatarUrl = avatar ?: _state.value.avatarUrl,
                    )
                }
            }
        }
    }

    fun signOut() {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        store.removeSecret(KEY_COOKIE_YT)
        store.removeSecret(KEY_NAME)
        store.removeSecret(KEY_HANDLE)
        store.removeSecret(KEY_AVATAR)
        _state.value = GoogleAccountState(isSignedIn = false, statusMessage = "Signed out.")
    }

    private fun fetchAccountProfile(cookie: String): Triple<String, String, String?> {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20261201.00.00")
                    put("hl", "en")
                    put("gl", "IN")
                }
            }
        }
        val reqBuilder = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/account/account_menu?prettyPrint=false")
            .header("User-Agent", WEB_UA)
            .post(payload.toString().toRequestBody(jsonType))
        authHeaders(YT_ORIGIN).forEach { (k, v) -> reqBuilder.header(k, v) }
        if (reqBuilder.build().header("Cookie").isNullOrBlank()) {
            reqBuilder.header("Cookie", cookie)
        }
        return httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return Triple("Google Account", "", null)
            val root = runCatching { json.parseToJsonElement(resp.body.string()) as? JsonObject }.getOrNull()
                ?: return Triple("Google Account", "", null)
            val header = findFirstObject(root, "activeAccountHeaderRenderer")
                ?: return Triple("Google Account", "", null)
            val name = header["accountName"].runsText().ifBlank { "Google Account" }
            val handle = header["channelHandle"].runsText().ifBlank { header["email"].runsText() }
            val avatar = header["accountPhoto"]?.asObj()?.get("thumbnails").asArr()?.lastOrNull().asObj()?.get("url")?.asPrim()?.contentOrNull
            Triple(name, handle, avatar)
        }
    }

    private fun hasAuthCookie(cookie: String): Boolean =
        cookie.contains("SAPISID=") || cookie.contains("__Secure-3PAPISID=")

    private fun findFirstObject(el: JsonElement, key: String): JsonObject? {
        when (el) {
            is JsonObject -> {
                el.forEach { (k, v) ->
                    if (k == key && v is JsonObject) return v
                    findFirstObject(v, key)?.let { return it }
                }
            }
            is JsonArray -> el.forEach { findFirstObject(it, key)?.let { found -> return found } }
            else -> Unit
        }
        return null
    }

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
    private fun JsonElement?.asPrim(): JsonPrimitive? = this as? JsonPrimitive
    private fun JsonElement?.runsText(): String = when (this) {
        is JsonPrimitive -> contentOrNull.orEmpty()
        is JsonObject -> this["simpleText"]?.asPrim()?.contentOrNull
            ?: this["runs"]?.asArr()?.joinToString("") { it.asObj()?.get("text")?.asPrim()?.contentOrNull.orEmpty() }
            ?: ""
        else -> ""
    }
}
