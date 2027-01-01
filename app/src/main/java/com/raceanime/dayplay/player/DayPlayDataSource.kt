package com.raceanime.dayplay.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/**
 * Header-aware Media3 DataSource factory that supports custom per-stream HTTP headers
 * (required by Echo extensions, ArchiveTune .arch modules, servers, and scrapers)
 * alongside local content:// and file:// URIs.
 */
@OptIn(UnstableApi::class)
class DayPlayDataSourceFactory(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
) : DataSource.Factory {

    private val headerRegistry = ConcurrentHashMap<String, Map<String, String>>()

    fun registerHeaders(url: String, headers: Map<String, String>) {
        if (headers.isNotEmpty()) {
            headerRegistry[url] = headers
        }
    }

    fun clearHeaders(url: String) {
        headerRegistry.remove(url)
    }

    override fun createDataSource(): DataSource {
        val httpFactory = OkHttpDataSource.Factory(okHttpClient)
        val defaultUpstream = DefaultDataSource.Factory(context, httpFactory)
        return HeaderInjectingDataSource(defaultUpstream.createDataSource(), httpFactory, headerRegistry)
    }

    private class HeaderInjectingDataSource(
        private val localFallback: DataSource,
        private val httpFactory: OkHttpDataSource.Factory,
        private val headerRegistry: ConcurrentHashMap<String, Map<String, String>>,
    ) : DataSource {
        private var delegate: DataSource = localFallback

        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            localFallback.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase().orEmpty()
            val url = dataSpec.uri.toString()
            delegate = if (scheme == "http" || scheme == "https") {
                val headers = headerRegistry[url].orEmpty()
                httpFactory.setDefaultRequestProperties(headers)
                httpFactory.createDataSource()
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
