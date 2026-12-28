package com.github.shekohex.whisperpp.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import java.io.File

/**
 * Stav nahrávání. Žije mimo obrazovku, takže nahrávka pokračuje, i když displej zhasne.
 * Volat z hlavního vlákna.
 */
object NoteRecorder {

    enum class State { IDLE, STARTING, RECORDING, SAVING }

    enum class Outcome { SAVED, TOO_SHORT, DISCARDED, MIC_FAILED, MIC_SILENT }

    interface Listener {
        fun onStateChanged(state: State)
        fun onLevel(level: Float)
        fun onFinished(outcome: Outcome)
    }

    private const val TAG = "WatchNote"
    private const val WAKE_LOCK_MS = 11 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    var listener: Listener? = null

    var state = State.IDLE
        private set(value) {
            field = value
            listener?.onStateChanged(value)
        }

    /** Kdy začal téct zvuk (elapsedRealtime). */
    var startedAt = 0L
        private set

    /** Za jak dlouho po spuštění appky mikrofon naposledy naběhl; posílá se serveru kvůli ladění. */
    @Volatile
    var lastStartMs: Long? = null
        private set

    /** Právě vznikající soubor, aby ho obnova přerušených nahrávek nechala být. */
    @Volatile
    var activePart: File? = null
        private set

    private var capture: WavCapture? = null
    private var discard = false

    @SuppressLint("StaticFieldLeak") // drží jen aplikační kontext
    private var wakeLock: PowerManager.WakeLock? = null

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** [launchedAt] = kdy se appka začala spouštět (elapsedRealtime). Vrací false, když to nejde. */
    fun start(context: Context, launchedAt: Long): Boolean {
        val app = context.applicationContext
        if (state != State.IDLE || !hasPermission(app)) return false
        discard = false
        val files = NoteFiles.of(app)
        val part = files.newPart(System.currentTimeMillis())
        activePart = part
        // Mikrofon první, všechno ostatní až po něm.
        capture = WavCapture(part, callback(app, files, part, launchedAt)).also { it.start() }
        state = State.STARTING
        wakeLock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "whisperpp:poznamka")
            .apply { acquire(WAKE_LOCK_MS) }
        NoteService.start(app)
        return true
    }

    fun stopAndSave() = stop(discardNote = false)

    fun discard() = stop(discardNote = true)

    private fun stop(discardNote: Boolean) {
        if (state != State.STARTING && state != State.RECORDING) return
        discard = discardNote
        state = State.SAVING
        capture?.finish()
    }

    private fun callback(app: Context, files: NoteFiles, part: File, launchedAt: Long) = object : WavCapture.Callback {
        override fun onStarted() {
            val now = SystemClock.elapsedRealtime()
            lastStartMs = now - launchedAt
            buzz(app, VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            main.post {
                startedAt = now
                if (state == State.STARTING) state = State.RECORDING
            }
        }

        override fun onLevel(level: Float) {
            main.post { listener?.onLevel(level) }
        }

        override fun onShouldStop() {
            main.post { stopAndSave() }
        }

        override fun onFinished(peak: Int, error: Exception?) {
            main.post { finished(app, files, part, peak, error) }
        }
    }

    private fun finished(app: Context, files: NoteFiles, part: File, peak: Int, error: Exception?) {
        if (error != null) Log.e(TAG, "Nahrávání selhalo", error)
        val outcome = when {
            discard -> Outcome.DISCARDED
            // I po chybě uložit, co se stihlo nahrát.
            part.length() < NoteFiles.MIN_BYTES -> if (error != null) Outcome.MIC_FAILED else Outcome.TOO_SHORT
            peak == 0 -> Outcome.MIC_SILENT
            else -> runCatching { files.commit(part) }.fold(
                onSuccess = { Outcome.SAVED },
                onFailure = {
                    // Soubor .part zůstává, obnoví se před příštím odesláním.
                    Log.e(TAG, "Uložení poznámky selhalo", it)
                    Outcome.MIC_FAILED
                },
            )
        }
        if (outcome != Outcome.SAVED && outcome != Outcome.MIC_FAILED) part.delete()
        capture = null
        activePart = null
        state = State.IDLE
        when (outcome) {
            Outcome.SAVED -> buzz(app, VibrationEffect.createWaveform(longArrayOf(0, 60, 110, 60), -1))
            Outcome.MIC_FAILED, Outcome.MIC_SILENT ->
                buzz(app, VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
            Outcome.TOO_SHORT, Outcome.DISCARDED -> Unit
        }
        listener?.onFinished(outcome)
        if (outcome == Outcome.SAVED) NoteUploader.uploadNow(app)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        NoteService.stopIfIdle()
    }

    private fun buzz(app: Context, effect: VibrationEffect) {
        // Musí projít i se zhasnutým displejem, jinak by nebylo jasné, že se nahrává.
        val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY)
        runCatching {
            app.getSystemService(VibratorManager::class.java).defaultVibrator.vibrate(effect, attributes)
        }.onFailure { Log.w(TAG, "Vibrace nejde", it) }
    }
}
