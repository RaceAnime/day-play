package com.raceanime.dayplay.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ActiveSessionKind {
    NONE,
    MUSIC,
    VIDEO,
    SHORTS,
}

/**
 * Central single-owner playback coordinator guaranteeing zero concurrent audio leaks
 * across Music, Video, and Shorts players, and serving as the single source of truth
 * for which mini-player session is active across mode switches.
 */
class PlaybackCoordinator {
    private val _activeKind = MutableStateFlow(ActiveSessionKind.NONE)
    val activeKind: StateFlow<ActiveSessionKind> = _activeKind.asStateFlow()

    var pauseMusic: (() -> Unit)? = null
    var pauseVideo: (() -> Unit)? = null
    var stopShorts: (() -> Unit)? = null

    fun claimPlayback(kind: ActiveSessionKind) {
        if (kind != ActiveSessionKind.MUSIC) pauseMusic?.invoke()
        if (kind != ActiveSessionKind.VIDEO) pauseVideo?.invoke()
        if (kind != ActiveSessionKind.SHORTS) stopShorts?.invoke()
        _activeKind.value = kind
    }

    fun releaseIfOwner(kind: ActiveSessionKind) {
        if (_activeKind.value == kind) {
            _activeKind.value = ActiveSessionKind.NONE
        }
    }

    fun stopAll() {
        pauseMusic?.invoke()
        pauseVideo?.invoke()
        stopShorts?.invoke()
        _activeKind.value = ActiveSessionKind.NONE
    }
}
