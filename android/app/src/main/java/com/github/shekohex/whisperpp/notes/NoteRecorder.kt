package com.github.shekohex.whisperpp.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.content.ContextCompat
import com.github.shekohex.whisperpp.R
import com.github.shekohex.whisperpp.bubble.BubbleRecordingService
import com.github.shekohex.whisperpp.bubble.BubbleService
import com.github.shekohex.whisperpp.core.audio.AmplitudeMeter
import com.github.shekohex.whisperpp.core.audio.AudioRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Rychlá hlasová poznámka: nahraje, uloží do telefonu a pošle na server. Žije mimo obrazovku
 * i službu bubliny, takže nahrávku dokončí, i když displej mezitím zhasne.
 * Volat z hlavního vlákna.
 */
object NoteRecorder {

    enum class State { IDLE, RECORDING, SAVING }

    private const val TAG = "WhisperNote"
    private const val MIN_NOTE_MS = 700L
    /** Pojistka proti zapomenutému nahrávání; server bere nejvýš 25 MB (cca 13 minut). */
    private const val MAX_NOTE_MS = 10 * 60_000L
    private const val UPLOAD_FOREGROUND_MS = 90_000L
    private const val FOREGROUND_STOP_DELAY_MS = 700L
    private const val BUZZ_START_MS = 60L
    private val BUZZ_SAVED = longArrayOf(0, 40, 90, 40)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()
    val isActive: Boolean get() = _state.value != State.IDLE

    @SuppressLint("StaticFieldLeak") // drží jen applicationContext
    private var recorder: AudioRecorder? = null
    private val meter = AmplitudeMeter()
    val level: StateFlow<Float> get() = meter.level

    private var startJob: Job? = null
    private var limitJob: Job? = null
    private var uploadJob: Job? = null
    private var part: File? = null

    /** Vrací false, když nahrávat nejde (běží jiná poznámka nebo chybí mikrofon). */
    fun start(context: Context): Boolean {
        val app = context.applicationContext
        if (isActive || BubbleService.isRecording) return false
        if (!AudioRecorder.hasPermission(app)) {
            NoteNotifier.problem(app, app.getString(R.string.note_no_microphone))
            return false
        }
        _state.value = State.RECORDING
        // Předchozí odesílání by na konci vypnulo službu, která teď drží mikrofon.
        uploadJob?.cancel()
        startForeground(app)
        val rec = recorder ?: AudioRecorder(app, scope, meter).also { recorder = it }
        val file = NoteUploader.files(app).newPart(System.currentTimeMillis())
        part = file
        startJob = scope.launch {
            rec.start(file)
                .onSuccess { buzz(app, longArrayOf(0, BUZZ_START_MS)) }
                .onFailure {
                    if (part !== file) return@onFailure // mezitím zrušeno uživatelem
                    Log.e(TAG, "Nahrávání poznámky nešlo spustit", it)
                    limitJob?.cancel()
                    part = null
                    stopForeground(app)
                    _state.value = State.IDLE
                    NoteNotifier.problem(app, it.message.orEmpty())
                }
        }
        limitJob = scope.launch {
            delay(MAX_NOTE_MS)
            stopAndSave(app)
        }
        return true
    }

    fun stopAndSave(context: Context) {
        val app = context.applicationContext
        if (_state.value != State.RECORDING) return
        _state.value = State.SAVING
        scope.launch {
            // Rychlé puštění tlačítka: nejdřív nechat nahrávání doběhnout do startu.
            startJob?.join()
            val file = part ?: return@launch
            part = null
            val stopped = recorder?.stopDetailed()
            val saved = stopped?.fold(
                onSuccess = { it.durationMs >= MIN_NOTE_MS && NoteUploader.files(app).commit(file) },
                onFailure = {
                    // Soubor .part zůstává, příště se zkusí obnovit.
                    Log.e(TAG, "Uložení poznámky selhalo", it)
                    NoteNotifier.problem(app, it.message.orEmpty())
                    false
                },
            ) ?: false
            if (!saved && stopped?.isSuccess == true) file.delete()
            limitJob?.cancel()
            _state.value = State.IDLE
            if (saved) {
                buzz(app, BUZZ_SAVED)
                upload(app)
            } else {
                stopForeground(app)
            }
        }
    }

    fun cancel(context: Context) {
        if (_state.value != State.RECORDING) return
        limitJob?.cancel()
        recorder?.cancel()
        part?.delete()
        part = null
        stopForeground(context.applicationContext)
        _state.value = State.IDLE
    }

    /** Zkusí odeslat, co čeká. Když to nevyjde, převezme to [NoteUploadWorker]. */
    private fun upload(app: Context) {
        NoteUploadWorker.schedule(app)
        uploadJob = scope.launch {
            val done = withTimeoutOrNull(UPLOAD_FOREGROUND_MS) { NoteUploader.drain(app) }
            if (done == true) NoteUploadWorker.cancel(app)
            if (!isActive) stopForeground(app)
        }
    }

    private fun startForeground(app: Context) {
        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, BubbleRecordingService::class.java))
        }.onFailure { Log.w(TAG, "Foreground služba pro mikrofon nešla spustit", it) }
    }

    private fun stopForeground(app: Context) {
        // Zastavit službu dřív, než stihne naběhnout, by appku shodilo - proto odstup.
        scope.launch {
            delay(FOREGROUND_STOP_DELAY_MS)
            if (isActive || BubbleService.isRecording) return@launch
            runCatching { app.stopService(Intent(app, BubbleRecordingService::class.java)) }
        }
    }

    @Suppress("DEPRECATION")
    private fun buzz(app: Context, pattern: LongArray) {
        val vibrator = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        // Běžnou vibraci Android appce na pozadí potlačí, zpětnou vazbu přístupnosti ne.
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1), attributes)
            } else {
                vibrator.vibrate(pattern, -1, attributes)
            }
        }
    }
}
