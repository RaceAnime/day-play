package com.raceanime.dayplay.player

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import com.raceanime.dayplay.data.DayPlayStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class EqBandUi(
    val index: Short,
    val centerFreqHz: Int,
    val levelMb: Short,
)

data class AudioFxState(
    val enabled: Boolean = false,
    val bands: List<EqBandUi> = emptyList(),
    val minLevelMb: Short = -1500,
    val maxLevelMb: Short = 1500,
    val bassStrength: Int = 0,
)

/**
 * Media3/ExoPlayer audio effects engine (Equalizer + BassBoost + LoudnessEnhancer).
 */
class AudioFxEngine(private val store: DayPlayStore) {
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudness: LoudnessEnhancer? = null
    private var currentSessionId: Int = 0

    private val _state = MutableStateFlow(AudioFxState(enabled = store.getBool(DayPlayStore.KEY_EQ_ENABLED, false)))
    val state: StateFlow<AudioFxState> = _state.asStateFlow()

    fun attachAudioSession(sessionId: Int) {
        if (sessionId == 0 || sessionId == currentSessionId) return
        release()
        currentSessionId = sessionId
        runCatching {
            val eq = Equalizer(0, sessionId)
            val savedLevels = store.getSetting(DayPlayStore.KEY_EQ_BANDS)
                .split(',')
                .mapNotNull { it.toShortOrNull() }
            val min = eq.bandLevelRange[0]
            val max = eq.bandLevelRange[1]
            val bands = (0 until eq.numberOfBands).map { i ->
                val idx = i.toShort()
                val lvl = savedLevels.getOrNull(i)?.coerceIn(min, max) ?: 0
                eq.setBandLevel(idx, lvl)
                EqBandUi(idx, eq.getCenterFreq(idx) / 1000, lvl)
            }
            val enabled = store.getBool(DayPlayStore.KEY_EQ_ENABLED, false)
            eq.enabled = enabled
            equalizer = eq

            val bb = BassBoost(0, sessionId)
            val strength = store.getInt(DayPlayStore.KEY_BASS_BOOST, 0).coerceIn(0, 1000)
            bb.setStrength(strength.toShort())
            bb.enabled = enabled && strength > 0
            bassBoost = bb

            loudness = runCatching { LoudnessEnhancer(sessionId).apply { this.enabled = false } }.getOrNull()

            _state.value = AudioFxState(
                enabled = enabled,
                bands = bands,
                minLevelMb = min,
                maxLevelMb = max,
                bassStrength = strength,
            )
        }
    }

    fun setEnabled(enabled: Boolean) {
        store.setSetting(DayPlayStore.KEY_EQ_ENABLED, enabled.toString())
        equalizer?.enabled = enabled
        bassBoost?.enabled = enabled && _state.value.bassStrength > 0
        _state.value = _state.value.copy(enabled = enabled)
    }

    fun setBandLevel(index: Short, levelMb: Short) {
        val eq = equalizer ?: return
        val clamped = levelMb.coerceIn(_state.value.minLevelMb, _state.value.maxLevelMb)
        runCatching { eq.setBandLevel(index, clamped) }
        val updated = _state.value.bands.map { if (it.index == index) it.copy(levelMb = clamped) else it }
        store.setSetting(DayPlayStore.KEY_EQ_BANDS, updated.joinToString(",") { it.levelMb.toString() })
        _state.value = _state.value.copy(bands = updated)
    }

    fun setBassBoost(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        store.setSetting(DayPlayStore.KEY_BASS_BOOST, clamped.toString())
        runCatching {
            bassBoost?.setStrength(clamped.toShort())
            bassBoost?.enabled = _state.value.enabled && clamped > 0
        }
        _state.value = _state.value.copy(bassStrength = clamped)
    }

    fun applyPreset(name: String) {
        val s = _state.value
        val n = s.bands.size
        if (n == 0) return
        val curve = when (name) {
            "Bass Boost" -> listOf(700, 500, 200, 0, 0)
            "Vocal" -> listOf(-200, 0, 450, 350, -100)
            "Bright" -> listOf(-100, 0, 150, 450, 650)
            "Rock" -> listOf(500, 250, -100, 300, 550)
            else -> List(n) { 0 }
        }
        val updated = s.bands.mapIndexed { idx, band ->
            val v = (curve.getOrElse(idx) { 0 }).coerceIn(s.minLevelMb.toInt(), s.maxLevelMb.toInt()).toShort()
            runCatching { equalizer?.setBandLevel(band.index, v) }
            band.copy(levelMb = v)
        }
        store.setSetting(DayPlayStore.KEY_EQ_BANDS, updated.joinToString(",") { it.levelMb.toString() })
        _state.value = s.copy(bands = updated)
    }

    fun release() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { loudness?.release() }
        equalizer = null
        bassBoost = null
        loudness = null
        currentSessionId = 0
    }
}
