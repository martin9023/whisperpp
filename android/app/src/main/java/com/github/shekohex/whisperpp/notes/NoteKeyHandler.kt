package com.github.shekohex.whisperpp.notes

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.github.shekohex.whisperpp.bubble.BubbleService
import com.github.shekohex.whisperpp.core.audio.AudioRecorder

/**
 * Podržená hlasitost dolů = nahrává poznámku, puštění = uloží a odešle. Krátký stisk dál
 * ztlumí o stupeň. Android sem tlačítka posílá jen při rozsvíceném displeji.
 */
internal class NoteKeyHandler(
    private val context: Context,
    private val foregroundPackage: () -> String?,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    /** Stisk jsme systému nepředali, takže za něj zodpovídáme až do puštění. */
    private var captured = false
    private var pending = false
    private var recording = false
    private val onHold = Runnable {
        pending = false
        recording = NoteRecorder.start(context)
    }

    fun onKey(event: KeyEvent): Boolean = when (event.action) {
        KeyEvent.ACTION_DOWN -> {
            if (event.repeatCount == 0) {
                release()
                captured = mayCapture()
                if (captured) {
                    pending = true
                    handler.postDelayed(onHold, HOLD_MS)
                }
            }
            captured
        }
        KeyEvent.ACTION_UP -> {
            val handled = captured
            if (pending) lowerVolume()
            release()
            handled
        }
        else -> captured
    }

    /** Ukončí rozdělaný stisk; běžící poznámku uloží. */
    fun release() {
        handler.removeCallbacks(onHold)
        pending = false
        captured = false
        if (recording) NoteRecorder.stopAndSave(context)
        recording = false
    }

    private fun lowerVolume() = audio.adjustSuggestedStreamVolume(
        AudioManager.ADJUST_LOWER,
        AudioManager.USE_DEFAULT_STREAM_TYPE,
        AudioManager.FLAG_SHOW_UI,
    )

    /** Při hovoru, vyzvánění, budíku a ve fotoaparátu má tlačítko vlastní význam. */
    private fun mayCapture(): Boolean =
        audio.mode == AudioManager.MODE_NORMAL &&
            !NoteRecorder.isActive &&
            !BubbleService.isRecording &&
            AudioRecorder.hasPermission(context) &&
            !alarmPlaying() &&
            foregroundPackage()?.contains("camera", ignoreCase = true) != true

    private fun alarmPlaying(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    private companion object {
        const val HOLD_MS = 450L
    }
}
