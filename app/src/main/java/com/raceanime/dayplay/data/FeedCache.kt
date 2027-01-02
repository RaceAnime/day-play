package com.raceanime.dayplay.data

import com.raceanime.dayplay.core.model.Shelf
import com.raceanime.dayplay.core.model.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-scoped in-memory feed cache so toggling between Music and Video modes
 * renders cached shelves/videos instantly with zero full-screen spinner flashes.
 */
class FeedCache(
    private val ttlMs: Long = 5 * 60 * 1000L,
) {
    data class MusicEntry(val shelves: List<Shelf>, val fetchedAtMs: Long)
    data class VideoEntry(val videos: List<VideoItem>, val showShorts: Boolean, val fetchedAtMs: Long)

    private val _musicFeeds = MutableStateFlow<Map<String, MusicEntry>>(emptyMap())
    val musicFeeds: StateFlow<Map<String, MusicEntry>> = _musicFeeds.asStateFlow()

    private val _videoHome = MutableStateFlow<VideoEntry?>(null)
    val videoHome: StateFlow<VideoEntry?> = _videoHome.asStateFlow()

    private val _videoSubs = MutableStateFlow<VideoEntry?>(null)
    val videoSubs: StateFlow<VideoEntry?> = _videoSubs.asStateFlow()

    fun getValidMusic(providerId: String): List<Shelf>? {
        val entry = _musicFeeds.value[providerId] ?: return null
        return if (System.currentTimeMillis() - entry.fetchedAtMs < ttlMs) entry.shelves else null
    }

    fun putMusic(providerId: String, shelves: List<Shelf>) {
        _musicFeeds.update { it + (providerId to MusicEntry(shelves, System.currentTimeMillis())) }
    }

    fun getValidVideoHome(showShorts: Boolean): List<VideoItem>? {
        val entry = _videoHome.value ?: return null
        if (entry.showShorts != showShorts) return null
        return if (System.currentTimeMillis() - entry.fetchedAtMs < ttlMs) entry.videos else null
    }

    fun putVideoHome(videos: List<VideoItem>, showShorts: Boolean) {
        _videoHome.value = VideoEntry(videos, showShorts, System.currentTimeMillis())
    }

    fun getValidVideoSubs(showShorts: Boolean): List<VideoItem>? {
        val entry = _videoSubs.value ?: return null
        if (entry.showShorts != showShorts) return null
        return if (System.currentTimeMillis() - entry.fetchedAtMs < ttlMs) entry.videos else null
    }

    fun putVideoSubs(videos: List<VideoItem>, showShorts: Boolean) {
        _videoSubs.value = VideoEntry(videos, showShorts, System.currentTimeMillis())
    }
}
