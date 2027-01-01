package com.raceanime.dayplay.core.extras

import com.raceanime.dayplay.core.model.SkipSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Optional SponsorBlock & DeArrow client for YouTube music/video tracks.
 */
class SponsorBlockClient(
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getSkipSegments(
        videoId: String,
        categories: List<String> = listOf("sponsor", "intro", "outro", "music_offtopic", "selfpromo"),
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val catParam = categories.joinToString(",") { "\"$it\"" }
        val url = "https://sponsor.ajay.app/api/skipSegments?videoID=$videoId&categories=[$catParam]"
        val req = Request.Builder().url(url).header("User-Agent", "DayPlay/1.0").build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val arr = json.parseToJsonElement(resp.body.string()).jsonArray
                arr.mapNotNull { el ->
                    val obj = el.jsonObject
                    val seg = obj["segment"]?.jsonArray ?: return@mapNotNull null
                    if (seg.size < 2) return@mapNotNull null
                    val startMs = ((seg[0].jsonPrimitive.doubleOrNull ?: 0.0) * 1000.0).toLong()
                    val endMs = ((seg[1].jsonPrimitive.doubleOrNull ?: 0.0) * 1000.0).toLong()
                    val category = obj["category"]?.jsonPrimitive?.contentOrNull ?: "skip"
                    SkipSegment(startMs, endMs, category)
                }.sortedBy { it.startMs }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun getDeArrowTitle(videoId: String): String? = withContext(Dispatchers.IO) {
        val url = "https://sponsor.ajay.app/api/branding?videoID=$videoId"
        val req = Request.Builder().url(url).header("User-Agent", "DayPlay/1.0").build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val obj = json.parseToJsonElement(resp.body.string()).jsonObject
                obj["titles"]?.jsonArray?.firstOrNull()?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }
}
