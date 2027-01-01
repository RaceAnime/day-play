package com.raceanime.dayplay.core.extras

import com.raceanime.dayplay.core.model.CanvasInfo
import com.raceanime.dayplay.core.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest

/**
 * Last.fm scrobbling client (uses user-supplied API key / secret / session key).
 */
class LastFmClient(
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    data class Credentials(
        val apiKey: String,
        val apiSecret: String,
        val sessionKey: String,
    )

    suspend fun updateNowPlaying(track: Track, creds: Credentials): Boolean = withContext(Dispatchers.IO) {
        if (creds.apiKey.isBlank() || creds.sessionKey.isBlank()) return@withContext false
        val params = sortedMapOf(
            "method" to "track.updateNowPlaying",
            "api_key" to creds.apiKey,
            "sk" to creds.sessionKey,
            "artist" to track.artist,
            "track" to track.title,
        )
        if (track.album.isNotBlank()) params["album"] = track.album
        if (track.durationMs > 0L) params["duration"] = (track.durationMs / 1000L).toString()
        postSigned(params, creds.apiSecret)
    }

    suspend fun scrobble(track: Track, timestampSec: Long, creds: Credentials): Boolean = withContext(Dispatchers.IO) {
        if (creds.apiKey.isBlank() || creds.sessionKey.isBlank()) return@withContext false
        val params = sortedMapOf(
            "method" to "track.scrobble",
            "api_key" to creds.apiKey,
            "sk" to creds.sessionKey,
            "artist" to track.artist,
            "track" to track.title,
            "timestamp" to timestampSec.toString(),
        )
        if (track.album.isNotBlank()) params["album"] = track.album
        postSigned(params, creds.apiSecret)
    }

    private fun postSigned(params: Map<String, String>, secret: String): Boolean {
        val sigBase = params.entries.sortedBy { it.key }.joinToString("") { "${it.key}${it.value}" } + secret
        val sig = md5(sigBase)
        val bodyBuilder = FormBody.Builder()
        params.forEach { (k, v) -> bodyBuilder.add(k, v) }
        bodyBuilder.add("api_sig", sig)
        bodyBuilder.add("format", "json")
        val req = Request.Builder()
            .url("https://ws.audioscrobbler.com/2.0/")
            .post(bodyBuilder.build())
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Optional animated Canvas artwork resolver (queries user-configured or community canvas endpoint).
 */
class CanvasClient(
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun resolve(track: Track, endpointTemplate: String): CanvasInfo? = withContext(Dispatchers.IO) {
        if (endpointTemplate.isBlank()) return@withContext null
        val url = endpointTemplate
            .replace("{title}", java.net.URLEncoder.encode(track.title, "UTF-8"))
            .replace("{artist}", java.net.URLEncoder.encode(track.artist, "UTF-8"))
            .replace("{id}", java.net.URLEncoder.encode(track.id, "UTF-8"))
        runCatching {
            httpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val obj = json.parseToJsonElement(resp.body.string()).jsonObject
                val videoUrl = obj["canvasUrl"]?.jsonPrimitive?.contentOrNull
                    ?: obj["videoUrl"]?.jsonPrimitive?.contentOrNull
                    ?: return@withContext null
                CanvasInfo(videoUrl = videoUrl, source = "Canvas")
            }
        }.getOrNull()
    }
}

/**
 * Song recognition hook (`Shazam` / acoustic fingerprint service).
 * Day Play does not bundle proprietary Shazam keys; users can supply an API endpoint in Settings.
 */
data class RecognizedSong(
    val title: String,
    val artist: String,
    val album: String = "",
    val artworkUrl: String? = null,
)

interface SongRecognizer {
    val isConfigured: Boolean
    suspend fun recognizeSample(pcmBytes: ByteArray, sampleRateHz: Int): Result<RecognizedSong>
}

class UnconfiguredSongRecognizer : SongRecognizer {
    override val isConfigured: Boolean = false
    override suspend fun recognizeSample(pcmBytes: ByteArray, sampleRateHz: Int): Result<RecognizedSong> =
        Result.failure(IllegalStateException("Configure a song recognition endpoint/API key in Settings → Extras → Song Recognition."))
}
