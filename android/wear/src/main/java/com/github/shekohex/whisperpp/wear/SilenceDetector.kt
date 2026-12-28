package com.github.shekohex.whisperpp.wear

import kotlin.math.max
import kotlin.math.min

/**
 * Pojistka proti zapomenutému nahrávání: pozná dlouhé ticho po domluvení. Řídí se hlukem okolí;
 * v rušném prostředí radši neskončí nikdy, než aby uťala řeč.
 */
class SilenceDetector(private val chunkMs: Int) {
    private var elapsedMs = 0L
    private var windowSum = 0.0
    private var windowMs = 0
    private var floor = Double.MAX_VALUE
    private var quietMs = 0L
    private var heardSpeech = false

    /** Přidá hlasitost jednoho úseku; true = je čas skončit. */
    fun add(rms: Double): Boolean {
        elapsedMs += chunkMs
        // Mikrofon se po zapnutí chvíli ustaluje a vibrace ruší.
        if (elapsedMs <= WARMUP_MS) return false
        windowSum += rms * chunkMs
        windowMs += chunkMs
        if (windowMs < WINDOW_MS) return false

        val level = windowSum / windowMs
        windowSum = 0.0
        windowMs = 0
        floor = min(floor, level)
        if (level > max(floor * SPEECH_RATIO, MIN_SPEECH)) heardSpeech = true
        if (level > max(floor * QUIET_RATIO, MIN_QUIET)) quietMs = 0 else quietMs += WINDOW_MS
        return quietMs >= if (heardSpeech) AFTER_SPEECH_MS else NO_SPEECH_MS
    }

    companion object {
        const val AFTER_SPEECH_MS = 15_000L
        const val NO_SPEECH_MS = 30_000L
        private const val WARMUP_MS = 500L
        private const val WINDOW_MS = 500
        private const val SPEECH_RATIO = 3.0
        private const val QUIET_RATIO = 1.8
        private const val MIN_SPEECH = 200.0
        private const val MIN_QUIET = 60.0
    }
}
