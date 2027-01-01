package com.raceanime.dayplay.core.backup

import com.raceanime.dayplay.core.model.Playlist
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.repo.CustomScraperConfig
import com.raceanime.dayplay.core.repo.ExtensionRepo
import com.raceanime.dayplay.core.repo.ServerConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class DayPlayBackup(
    val schemaVersion: Int = 1,
    val appVersion: String = "1.0.0",
    val exportedAtMs: Long = System.currentTimeMillis(),
    val likedTracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val history: List<Track> = emptyList(),
    val repos: List<ExtensionRepo> = emptyList(),
    val servers: List<ServerConfig> = emptyList(),
    val scrapers: List<CustomScraperConfig> = emptyList(),
    val radioFeeds: List<String> = emptyList(),
    val podcastFeeds: List<String> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
)

/**
 * Encodes/decodes `*.dpbackup` files (ZIP containing `backup.json`, or plain JSON on import).
 */
object BackupCodec {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeZip(backup: DayPlayBackup): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("backup.json"))
            zos.write(json.encodeToString(backup).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Result<DayPlayBackup> = runCatching {
        val rawJson = if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            var found: String? = null
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.name.endsWith("backup.json")) {
                        found = zis.readBytes().toString(Charsets.UTF_8)
                        break
                    }
                }
            }
            found ?: error("No backup.json entry found inside .dpbackup ZIP")
        } else {
            bytes.toString(Charsets.UTF_8)
        }
        json.decodeFromString<DayPlayBackup>(rawJson)
    }
}
