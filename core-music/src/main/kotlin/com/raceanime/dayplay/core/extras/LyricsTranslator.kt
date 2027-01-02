package com.raceanime.dayplay.core.extras

import com.raceanime.dayplay.core.model.LyricsResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Provides lyrics Translation and Romanisation (transliteration) for synced and plain lyrics
 * across Devanagari (Hindi/Marathi/Sanskrit), Japanese, Korean, Chinese, Arabic, Cyrillic,
 * Tamil, Telugu, Bengali, Punjabi, Greek, Thai, and more.
 */
class LyricsTranslator(
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val romanCache = ConcurrentHashMap<String, List<String>>()
    private val translateCache = ConcurrentHashMap<String, List<String>>()

    data class LanguageOption(val code: String, val label: String)

    val supportedLanguages: List<LanguageOption> = listOf(
        LanguageOption("en", "English"),
        LanguageOption("hi", "Hindi"),
        LanguageOption("es", "Spanish"),
        LanguageOption("fr", "French"),
        LanguageOption("de", "German"),
        LanguageOption("ja", "Japanese"),
        LanguageOption("ko", "Korean"),
        LanguageOption("zh-CN", "Chinese"),
        LanguageOption("ar", "Arabic"),
        LanguageOption("pt", "Portuguese"),
        LanguageOption("ru", "Russian"),
        LanguageOption("it", "Italian"),
        LanguageOption("tr", "Turkish"),
        LanguageOption("id", "Indonesian"),
        LanguageOption("ta", "Tamil"),
        LanguageOption("te", "Telugu"),
        LanguageOption("bn", "Bengali"),
    )

    fun hasNonLatinScript(lyrics: LyricsResult): Boolean {
        val sample = if (lyrics.synced.isNotEmpty()) {
            lyrics.synced.joinToString("\n") { it.text }
        } else {
            lyrics.plain
        }
        return sample.any { ch ->
            ch.code > 0x024F && !ch.isWhitespace() && Character.isLetter(ch)
        }
    }

    suspend fun romanize(lyrics: LyricsResult): Result<LyricsResult> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceLines = if (lyrics.synced.isNotEmpty()) {
                lyrics.synced.map { it.text }
            } else {
                lyrics.plain.lines()
            }
            if (sourceLines.isEmpty()) return@runCatching lyrics

            val cacheKey = "rm:${sourceLines.hashCode()}:${sourceLines.size}"
            val romanizedLines = romanCache[cacheKey] ?: run {
                val out = fetchRomanizedBatch(sourceLines)
                romanCache[cacheKey] = out
                out
            }

            if (lyrics.synced.isNotEmpty()) {
                val updated = lyrics.synced.mapIndexed { idx, line ->
                    val r = romanizedLines.getOrNull(idx)?.trim()
                    line.copy(
                        romanized = if (!r.isNullOrBlank() && !r.equals(line.text.trim(), ignoreCase = true)) r else null,
                    )
                }
                lyrics.copy(synced = updated, isRomanized = true)
            } else {
                lyrics.copy(
                    plain = sourceLines.mapIndexed { idx, orig ->
                        val r = romanizedLines.getOrNull(idx)?.trim()
                        if (!r.isNullOrBlank() && !r.equals(orig.trim(), ignoreCase = true)) "$orig\n$r" else orig
                    }.joinToString("\n"),
                    isRomanized = true,
                )
            }
        }
    }

    suspend fun translate(lyrics: LyricsResult, targetLang: String): Result<LyricsResult> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceLines = if (lyrics.synced.isNotEmpty()) {
                lyrics.synced.map { it.text }
            } else {
                lyrics.plain.lines()
            }
            if (sourceLines.isEmpty()) return@runCatching lyrics

            val cacheKey = "tr:$targetLang:${sourceLines.hashCode()}:${sourceLines.size}"
            val translatedLines = translateCache[cacheKey] ?: run {
                val out = fetchTranslatedBatch(sourceLines, targetLang)
                translateCache[cacheKey] = out
                out
            }

            if (lyrics.synced.isNotEmpty()) {
                val updated = lyrics.synced.mapIndexed { idx, line ->
                    val t = translatedLines.getOrNull(idx)?.trim()
                    line.copy(
                        translation = if (!t.isNullOrBlank() && !t.equals(line.text.trim(), ignoreCase = true)) t else null,
                    )
                }
                lyrics.copy(synced = updated, isTranslated = true, translationLang = targetLang)
            } else {
                lyrics.copy(
                    plain = sourceLines.mapIndexed { idx, orig ->
                        val t = translatedLines.getOrNull(idx)?.trim()
                        if (!t.isNullOrBlank() && !t.equals(orig.trim(), ignoreCase = true)) "$orig\n$t" else orig
                    }.joinToString("\n"),
                    isTranslated = true,
                    translationLang = targetLang,
                )
            }
        }
    }

    private fun fetchRomanizedBatch(lines: List<String>): List<String> {
        val result = MutableList(lines.size) { "" }
        // Chunk by 12 lines so URL stays well within safe limits and line alignment stays exact.
        val chunkSize = 12
        var offset = 0
        while (offset < lines.size) {
            val slice = lines.subList(offset, minOf(offset + chunkSize, lines.size))
            val nonEmpty = slice.withIndex().filter { it.value.isNotBlank() }
            if (nonEmpty.isNotEmpty()) {
                // Use a line-break separator Google Translate preserves cleanly.
                val payload = nonEmpty.joinToString("\n") { it.value.replace("\n", " ") }
                val romanized = requestRomanization(payload)
                val split = romanized.split("\n")
                if (split.size == nonEmpty.size) {
                    nonEmpty.forEachIndexed { i, entry ->
                        result[offset + entry.index] = split[i].trim()
                    }
                } else {
                    // Fallback line-by-line for this small chunk to guarantee 1:1 alignment.
                    nonEmpty.forEach { entry ->
                        result[offset + entry.index] = runCatching { requestRomanization(entry.value) }.getOrDefault("").trim()
                    }
                }
            }
            offset += chunkSize
        }
        return result
    }

    private fun fetchTranslatedBatch(lines: List<String>, targetLang: String): List<String> {
        val result = MutableList(lines.size) { "" }
        val chunkSize = 16
        var offset = 0
        while (offset < lines.size) {
            val slice = lines.subList(offset, minOf(offset + chunkSize, lines.size))
            val nonEmpty = slice.withIndex().filter { it.value.isNotBlank() }
            if (nonEmpty.isNotEmpty()) {
                val payload = nonEmpty.joinToString("\n") { it.value.replace("\n", " ") }
                val translated = requestTranslation(payload, targetLang)
                val split = translated.split("\n")
                if (split.size == nonEmpty.size) {
                    nonEmpty.forEachIndexed { i, entry ->
                        result[offset + entry.index] = split[i].trim()
                    }
                } else {
                    nonEmpty.forEach { entry ->
                        result[offset + entry.index] = runCatching { requestTranslation(entry.value, targetLang) }.getOrDefault("").trim()
                    }
                }
            }
            offset += chunkSize
        }
        return result
    }

    private fun requestRomanization(text: String): String {
        val encoded = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=rm&q=$encoded"
        val body = httpGet(url)
        val root = json.parseToJsonElement(body) as? JsonArray ?: error("Unexpected transliteration JSON")
        val sentences = root.getOrNull(0) as? JsonArray ?: return ""
        val sb = StringBuilder()
        for (el in sentences) {
            val arr = el as? JsonArray ?: continue
            // dt=rm places source transliteration at index 3 (for sl=auto) or index 2.
            val rm = (arr.getOrNull(3) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (arr.getOrNull(2) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: continue
            sb.append(rm)
        }
        return sb.toString()
    }

    private fun requestTranslation(text: String, targetLang: String): String {
        val encoded = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
        val lang = URLEncoder.encode(targetLang, StandardCharsets.UTF_8.name())
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$lang&dt=t&q=$encoded"
        val body = httpGet(url)
        val root = json.parseToJsonElement(body) as? JsonArray ?: error("Unexpected translation JSON")
        val sentences = root.getOrNull(0) as? JsonArray ?: return ""
        val sb = StringBuilder()
        for (el in sentences) {
            val arr = el as? JsonArray ?: continue
            val t = (arr.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: continue
            sb.append(t)
        }
        return sb.toString()
    }

    private fun httpGet(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Android 15; Mobile) DayPlay/1.2.0")
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Translate HTTP ${resp.code}")
            return resp.body.string()
        }
    }
}
