package com.raceanime.dayplay.providers

import com.raceanime.dayplay.core.model.AuthKind
import com.raceanime.dayplay.core.model.AuthMethodInfo
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.FeedPage
import com.raceanime.dayplay.core.model.FeedTab
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.ProviderCapability
import com.raceanime.dayplay.core.model.SettingItem
import com.raceanime.dayplay.core.model.SettingKind
import com.raceanime.dayplay.core.model.SourceCategory
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.provider.AuthProvider
import com.raceanime.dayplay.core.provider.SearchProvider
import com.raceanime.dayplay.core.provider.TrackProvider
import com.raceanime.dayplay.data.DayPlayStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * Qobuz connector — requires the user's own Qobuz App ID and Auth Token (no bundled keys).
 */
class QobuzProvider(
    private val store: DayPlayStore,
    private val httpClient: OkHttpClient,
) : SearchProvider, TrackProvider, AuthProvider {

    override val id = "qobuz"
    override val name = "Qobuz"
    override val category = SourceCategory.BUILT_IN
    override val description = "Hi-Res FLAC streaming (bring your own Qobuz app_id & user_auth_token)"
    override val capabilities = setOf(
        ProviderCapability.SEARCH,
        ProviderCapability.TRACK,
        ProviderCapability.AUTH,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override val authMethods = listOf(
        AuthMethodInfo(
            id = "qobuz_token",
            label = "Qobuz App ID & Auth Token",
            kind = AuthKind.TOKEN,
            fields = listOf(
                SettingItem("app_id", "App ID", kind = SettingKind.TEXT),
                SettingItem("user_auth_token", "User Auth Token", kind = SettingKind.SECRET),
            ),
        ),
    )

    override val isSignedIn: Boolean
        get() = store.getSecret(DayPlayStore.KEY_QOBUZ_TOKEN).isNotBlank() &&
            store.getSecret(DayPlayStore.KEY_QOBUZ_APP_ID).isNotBlank()

    override val accountLabel: String?
        get() = if (isSignedIn) "Qobuz token configured" else null

    override suspend fun submitCredentials(methodId: String, values: Map<String, String>): Result<String> = runCatching {
        val appId = values["app_id"]?.trim().orEmpty()
        val token = values["user_auth_token"]?.trim().orEmpty()
        require(appId.isNotBlank() && token.isNotBlank()) { "Both app_id and user_auth_token are required" }
        store.setSecret(DayPlayStore.KEY_QOBUZ_APP_ID, appId)
        store.setSecret(DayPlayStore.KEY_QOBUZ_TOKEN, token)
        "Connected"
    }

    override suspend fun completeWebLogin(methodId: String, cookies: Map<String, String>, finalUrl: String): Result<String> =
        Result.failure(UnsupportedOperationException("Use Qobuz App ID & Auth Token"))

    override suspend fun signOut() {
        store.removeSecret(DayPlayStore.KEY_QOBUZ_APP_ID)
        store.removeSecret(DayPlayStore.KEY_QOBUZ_TOKEN)
    }

    override suspend fun search(query: String, tab: FeedTab?, cursor: String?): FeedPage<FeedItem> = withContext(Dispatchers.IO) {
        if (!isSignedIn || query.isBlank()) return@withContext FeedPage(emptyList())
        val appId = store.getSecret(DayPlayStore.KEY_QOBUZ_APP_ID)
        val token = store.getSecret(DayPlayStore.KEY_QOBUZ_TOKEN)
        val url = "https://www.qobuz.com/api.json/0.2/track/search?query=${URLEncoder.encode(query, "UTF-8")}&limit=25&app_id=$appId"
        val req = Request.Builder().url(url).header("X-User-Auth-Token", token).build()
        val items = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val root = json.parseToJsonElement(resp.body.string()).jsonObject
                (root["tracks"]?.jsonObject?.get("items") as? JsonArray).orEmpty().mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val tid = obj.str("id") ?: return@mapNotNull null
                    val title = obj.str("title") ?: return@mapNotNull null
                    val artist = obj["performer"]?.jsonObject?.str("name").orEmpty()
                    val album = obj["album"]?.jsonObject?.str("title").orEmpty()
                    val img = obj["album"]?.jsonObject?.get("image")?.jsonObject?.str("large")
                    val durMs = (obj.str("duration")?.toLongOrNull() ?: 0L) * 1000L
                    val track = Track(tid, id, title, artist, album, durationMs = durMs, artworkUrl = img, formatLabel = "FLAC")
                    FeedItem(tid, id, ItemKind.TRACK, title, "$artist • $album", img, track, badge = "Hi-Res")
                }
            }
        }.getOrDefault(emptyList())
        FeedPage(items)
    }

    override suspend fun resolveStream(track: Track): StreamInfo = withContext(Dispatchers.IO) {
        require(isSignedIn) { "Sign in to Qobuz in Settings/Sources first." }
        val appId = store.getSecret(DayPlayStore.KEY_QOBUZ_APP_ID)
        val token = store.getSecret(DayPlayStore.KEY_QOBUZ_TOKEN)
        val url = "https://www.qobuz.com/api.json/0.2/track/getFileUrl?track_id=${track.id}&format_id=7&app_id=$appId"
        val req = Request.Builder().url(url).header("X-User-Auth-Token", token).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Qobuz returned HTTP ${resp.code}")
            val obj = json.parseToJsonElement(resp.body.string()).jsonObject
            val streamUrl = obj.str("url") ?: error("Qobuz did not return a stream URL (check token/signature).")
            StreamInfo(
                url = streamUrl,
                mimeType = obj.str("mime_type") ?: "audio/flac",
                qualityLabel = "FLAC Lossless",
                isLossless = true,
                sourceProviderId = id,
            )
        }
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
