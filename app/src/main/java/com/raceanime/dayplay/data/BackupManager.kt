package com.raceanime.dayplay.data

import android.content.Context
import android.net.Uri
import com.raceanime.dayplay.BuildConfig
import com.raceanime.dayplay.core.backup.BackupCodec
import com.raceanime.dayplay.core.backup.DayPlayBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BackupManager(
    private val context: Context,
    private val store: DayPlayStore,
) {
    fun buildSnapshot(): DayPlayBackup = DayPlayBackup(
        appVersion = BuildConfig.VERSION_NAME,
        exportedAtMs = System.currentTimeMillis(),
        likedTracks = store.likedTracks.value,
        playlists = store.playlists.value,
        history = store.history.value,
        repos = store.repos.value,
        servers = store.servers.value,
        scrapers = store.scrapers.value,
        radioFeeds = store.radioFeeds.value,
        podcastFeeds = store.podcastFeeds.value,
        settings = store.settings.value,
    )

    suspend fun exportToUri(uri: Uri): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = BackupCodec.encodeZip(buildSnapshot())
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("Could not open output stream")
            bytes.size.toLong()
        }
    }

    suspend fun importFromUri(uri: Uri): Result<DayPlayBackup> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Could not open backup file")
            val backup = BackupCodec.decode(bytes).getOrThrow()
            store.replaceAll(
                liked = backup.likedTracks,
                playlists = backup.playlists,
                history = backup.history,
                repos = backup.repos,
                servers = backup.servers,
                scrapers = backup.scrapers,
                radioFeeds = backup.radioFeeds,
                podcastFeeds = backup.podcastFeeds,
                settings = backup.settings,
            )
            backup
        }
    }
}
