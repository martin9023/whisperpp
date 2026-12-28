package com.github.shekohex.whisperpp.wear

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Jedno nahrávání 16 kHz mono do souboru, na vlastním vlákně. Data jdou na disk průběžně,
 * takže o ně nepřijdeme ani při pádu. [callback] se volá z nahrávacího vlákna.
 */
class WavCapture(private val file: File, private val callback: Callback) : Thread("NoteCapture") {

    interface Callback {
        /** Mikrofon opravdu dodává zvuk - teprve teď má smysl mluvit. */
        fun onStarted()
        fun onLevel(level: Float)
        /** Dlouhé ticho nebo časový limit; nahrávání ještě běží, ukončí ho [finish]. */
        fun onShouldStop()
        /** Konec. [peak] = nejhlasitější vzorek (0 = systém mikrofon ztlumil). */
        fun onFinished(peak: Int, error: Exception?)
    }

    @Volatile private var stopRequested = false

    fun finish() {
        stopRequested = true
    }

    override fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var peak = 0
        val error = try {
            FileOutputStream(file).use { out ->
                out.write(ByteArray(NoteFiles.HEADER_BYTES))
                peak = capture(out)
            }
            null
        } catch (e: Exception) {
            e
        }
        callback.onFinished(peak, error)
    }

    @SuppressLint("MissingPermission") // hlídá NoteRecorder.start()
    private fun capture(out: FileOutputStream): Int {
        val minBuffer = AudioRecord.getMinBufferSize(NoteFiles.SAMPLE_RATE, CHANNEL, ENCODING)
        check(minBuffer > 0) { "Nepodporovaný formát nahrávání" }
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, NoteFiles.SAMPLE_RATE, CHANNEL, ENCODING,
            maxOf(minBuffer * 4, NoteFiles.SAMPLE_RATE * 2),
        )
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Mikrofon se nepodařilo otevřít" }
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Mikrofon používá jiná appka" }
            return loop(record, out)
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    private fun loop(record: AudioRecord, out: FileOutputStream): Int {
        val samples = ShortArray(NoteFiles.SAMPLE_RATE * CHUNK_MS / 1000)
        val bytes = ByteArray(samples.size * 2)
        val silence = SilenceDetector(CHUNK_MS)
        var filled = 0
        var totalMs = 0L
        var peak = 0
        var started = false
        var reported = false
        while (true) {
            // Neblokující čtení: blokující read() se na Samsungu po stop() umí zaseknout.
            val read = record.read(samples, filled, samples.size - filled, AudioRecord.READ_NON_BLOCKING)
            check(read >= 0) { "Čtení z mikrofonu selhalo ($read)" }
            if (read > 0 && !started) {
                started = true
                callback.onStarted()
            }
            filled += read
            // Při ukončení dopsat i neúplný úsek, ať se neutne poslední slabika.
            val last = stopRequested && read == 0
            if (filled == samples.size || (last && filled > 0)) {
                var sum = 0.0
                for (i in 0 until filled) {
                    val sample = samples[i].toInt()
                    bytes[2 * i] = sample.toByte()
                    bytes[2 * i + 1] = (sample shr 8).toByte()
                    sum += (sample * sample).toDouble()
                    peak = maxOf(peak, abs(sample))
                }
                out.write(bytes, 0, filled * 2)
                val rms = sqrt(sum / filled)
                totalMs += CHUNK_MS
                filled = 0
                callback.onLevel((rms / LOUD_RMS).toFloat().coerceIn(0f, 1f))
                if ((silence.add(rms) || totalMs >= MAX_MS) && !reported) {
                    reported = true
                    callback.onShouldStop()
                }
            }
            if (last) return peak
            if (read == 0) sleep(IDLE_MS)
        }
    }

    private companion object {
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val CHUNK_MS = 50
        const val IDLE_MS = 5L
        const val LOUD_RMS = 4_000.0
        /** Server bere nejvýš 25 MB, tj. cca 13 minut. */
        const val MAX_MS = 10 * 60_000L
    }
}
