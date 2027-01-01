package com.raceanime.dayplay.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/**
 * Header-aware Media3 DataSource factory that supports custom per-stream HTTP headers
 * (required by YouTube CDN, Echo extensions, ArchiveTune .arch modules, servers, and scrapers)
 * alongside local content:// and file:// URIs.
 *
 * Stores headers both by exact URL and by host suffix so HTTP 302 redirects (e.g. YouTube
 * `rr*.googlevideo.com`) and HLS chunk URLs never lose `User-Agent`, `Origin`, or `Referer`.
 */
@OptIn(UnstableApi::class)
class DayPlayDataSourceFactory(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
) : DataSource.Factory {

    private val exactHeaderRegistry = ConcurrentHashMap<String, Map<String, String>>()
    private val hostHeaderRegistry = ConcurrentHashMap<String, Map<String, String>>()

    fun registerHeaders(url: String, headers: Map<String, String>) {
        if (headers.isEmpty()) return
        exactHeaderRegistry[url] = headers
        runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()?.let { host ->
            hostHeaderRegistry[host] = headers
            val parts = host.split('.')
            if (parts.size >= 2) {
                hostHeaderRegistry[parts.takeLast(2).joinToString(".")] = headers
            }
        }
    }

    fun registerHostHeaders(hostSuffix: String, headers: Map<String, String>) {
        if (headers.isNotEmpty()) {
            hostHeaderRegistry[hostSuffix.lowercase().trimStart('.')] = headers
        }
    }

    fun clearHeaders(url: String) {
        exactHeaderRegistry.remove(url)
    }

    override fun createDataSource(): DataSource {
        val baseHttpFactory = OkHttpDataSource.Factory(okHttpClient)
        val localFallback = DefaultDataSource.Factory(context, baseHttpFactory).createDataSource()
        return HeaderInjectingDataSource(
            localFallback = localFallback,
            okHttpClient = okHttpClient,
            exactHeaderRegistry = exactHeaderRegistry,
            hostHeaderRegistry = hostHeaderRegistry,
        )
    }

    private class HeaderInjectingDataSource(
        private val localFallback: DataSource,
        private val okHttpClient: OkHttpClient,
        private val exactHeaderRegistry: ConcurrentHashMap<String, Map<String, String>>,
        private val hostHeaderRegistry: ConcurrentHashMap<String, Map<String, String>>,
    ) : DataSource {
        private var delegate: DataSource = localFallback
        private val transferListeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners += transferListener
            localFallback.addTransferListener(transferListener)
        }

        private fun lookupHeaders(uri: Uri, url: String): Map<String, String> {
            exactHeaderRegistry[url]?.let { return it }
            val host = uri.host?.lowercase() ?: return emptyMap()
            hostHeaderRegistry[host]?.let { return it }
            val parts = host.split('.')
            for (i in 1 until parts.size - 1) {
                val suffix = parts.drop(i).joinToString(".")
                hostHeaderRegistry[suffix]?.let { return it }
            }
            return emptyMap()
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase().orEmpty()
            val url = dataSpec.uri.toString()
            delegate = if (scheme == "http" || scheme == "https") {
                val headers = lookupHeaders(dataSpec.uri, url)
                // Build a dedicated OkHttpDataSource per open() so concurrent video/audio tracks
                // in MergingMediaSource never overwrite each other's headers.
                val factory = OkHttpDataSource.Factory(okHttpClient)
                val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                if (!ua.isNullOrBlank()) {
                    factory.setUserAgent(ua)
                }
                val otherHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
                if (otherHeaders.isNotEmpty()) {
                    factory.setDefaultRequestProperties(otherHeaders)
                }
                factory.createDataSource().also { ds ->
                    transferListeners.forEach { ds.addTransferListener(it) }
                }
            } else {
                localFallback
            }
            return delegate.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            delegate.read(buffer, offset, length)

        override fun getUri(): Uri? = delegate.uri

        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

        override fun close() = delegate.close()
    }
}
