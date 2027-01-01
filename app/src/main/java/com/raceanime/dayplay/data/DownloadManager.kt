package com.raceanime.dayplay.data

import android.content.Context
import com.raceanime.dayplay.core.model.LyricsResult
import com.raceanime.dayplay.core.model.StreamInfo
import com.raceanime.dayplay.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile

@Serializable
enum class DownloadState {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Serializable
data class DownloadTask(
    val id: String,
    val track: Track,
    val state: DownloadState = DownloadState.QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val outputPath: String = "",
    val error: String? = null,
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

/**
 * Built-in offline download manager with queue management (pause/resume/cancel/retry),
 * parallel download limits, HTTP Range resume, cover art sidecar, and .lrc lyrics saving.
 */
class DownloadManager(
    context: Context,
    private val store: DayPlayStore,
    private val httpClient: OkHttpClient,
    private val resolveStream: suspend (Track) -> StreamInfo,
    private val fetchLyrics: suspend (Track) -> LyricsResult?,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadDir = File(context.getExternalFilesDir("downloads") ?: File(context.filesDir, "downloads"), "tracks").apply { mkdirs() }
    private val indexFile = File(downloadDir, "index.json")

    private val jobs = mutableMapOf<String, Job>()
    private val _tasks = MutableStateFlow(loadIndex())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private fun currentSemaphore(): Semaphore {
        val max = store.getInt(DayPlayStore.KEY_DOWNLOAD_CONCURRENCY, 3).coerceIn(1, 6)
        return Semaphore(max)
    }

    private val semaphore = currentSemaphore()

    fun enqueue(track: Track) {
        val id = "${track.providerId}_${track.id}".replace(Regex("[^A-Za-z0-9._-]"), "_")
        val existing = _tasks.value.firstOrNull { it.id == id }
        if (existing != null && existing.state in setOf(DownloadState.DOWNLOADING, DownloadState.QUEUED)) return
        val outFile = File(downloadDir, "$id.audio")
        val task = DownloadTask(
            id = id,
            track = track,
            state = DownloadState.QUEUED,
            downloadedBytes = if (outFile.exists()) outFile.length() else 0L,
            outputPath = outFile.absolutePath,
        )
        upsert(task)
        startJob(task)
    }

    fun enqueueAll(tracks: List<Track>) {
        tracks.forEach { enqueue(it) }
    }

    fun pause(id: String) {
        jobs.remove(id)?.cancel()
        updateState(id, DownloadState.PAUSED)
    }

    fun resume(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        val next = task.copy(state = DownloadState.QUEUED, error = null)
        upsert(next)
        startJob(next)
    }

    fun retry(id: String) = resume(id)

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        val task = _tasks.value.firstOrNull { it.id == id }
        if (task != null && task.outputPath.isNotBlank()) {
            File(task.outputPath).delete()
            File(task.outputPath + ".lrc").delete()
            File(task.outputPath + ".jpg").delete()
        }
        _tasks.update { list -> list.filterNot { it.id == id } }
        saveIndex()
    }

    fun localPathFor(track: Track): String? {
        val id = "${track.providerId}_${track.id}".replace(Regex("[^A-Za-z0-9._-]"), "_")
        val task = _tasks.value.firstOrNull { it.id == id && it.state == DownloadState.COMPLETED }
        return task?.outputPath?.takeIf { File(it).exists() }
    }

    private fun startJob(initial: DownloadTask) {
        jobs.remove(initial.id)?.cancel()
        jobs[initial.id] = scope.launch {
            semaphore.withPermit {
                try {
                    updateState(initial.id, DownloadState.DOWNLOADING)
                    val stream = resolveStream(initial.track)
                    val outFile = File(initial.outputPath)
                    val startByte = if (outFile.exists()) outFile.length() else 0L

                    val reqBuilder = Request.Builder().url(stream.url)
                    stream.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                    if (startByte > 0L) reqBuilder.header("Range", "bytes=$startByte-")

                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful && resp.code != 206) {
                            error("HTTP ${resp.code}")
                        }
                        val append = resp.code == 206 && startByte > 0L
                        val bodyLen = resp.body.contentLength()
                        val total = if (append && bodyLen > 0L) startByte + bodyLen else bodyLen
                        var written = if (append) startByte else 0L
                        if (!append && outFile.exists()) outFile.delete()

                        RandomAccessFile(outFile, "rw").use { raf ->
                            if (append) raf.seek(startByte)
                            val buffer = ByteArray(16 * 1024)
                            resp.body.byteStream().use { input ->
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    raf.write(buffer, 0, read)
                                    written += read
                                    updateProgress(initial.id, written, total)
                                }
                            }
                        }
                    }

                    // Sidecar cover art
                    initial.track.artworkUrl?.takeIf { it.startsWith("http") }?.let { artUrl ->
                        runCatching {
                            httpClient.newCall(Request.Builder().url(artUrl).build()).execute().use { r ->
                                if (r.isSuccessful) File(initial.outputPath + ".jpg").writeBytes(r.body.bytes())
                            }
                        }
                    }

                    // Sidecar .lrc lyrics
                    runCatching {
                        val lyr = fetchLyrics(initial.track)
                        if (lyr != null && lyr.synced.isNotEmpty()) {
                            val lrcText = lyr.synced.joinToString("\n") { line ->
                                val min = line.startMs / 60_000L
                                val sec = (line.startMs % 60_000L) / 1000L
                                val cs = (line.startMs % 1000L) / 10L
                                "[%02d:%02d.%02d]%s".format(min, sec, cs, line.text)
                            }
                            File(initial.outputPath + ".lrc").writeText(lrcText)
                        }
                    }

                    updateState(initial.id, DownloadState.COMPLETED)
                } catch (_: CancellationException) {
                    // paused/cancelled cleanly
                } catch (e: Exception) {
                    updateState(initial.id, DownloadState.FAILED, e.message ?: "Download failed")
                }
            }
        }
    }

    private fun upsert(task: DownloadTask) {
        _tasks.update { list -> list.filterNot { it.id == task.id } + task }
        saveIndex()
    }

    private fun updateState(id: String, state: DownloadState, error: String? = null) {
        _tasks.update { list ->
            list.map { if (it.id == id) it.copy(state = state, error = error) else it }
        }
        saveIndex()
    }

    private fun updateProgress(id: String, bytes: Long, total: Long) {
        _tasks.update { list ->
            list.map { if (it.id == id) it.copy(downloadedBytes = bytes, totalBytes = total) else it }
        }
    }

    private fun loadIndex(): List<DownloadTask> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DownloadTask>>(indexFile.readText()).map {
                if (it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED) {
                    it.copy(state = DownloadState.PAUSED)
                } else it
            }
        }.getOrDefault(emptyList())
    }

    private fun saveIndex() {
        runCatching { indexFile.writeText(json.encodeToString(_tasks.value)) }
    }
}
