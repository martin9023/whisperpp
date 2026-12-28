package com.github.shekohex.whisperpp.notes

import android.content.Context
import android.util.Log
import com.github.shekohex.whisperpp.data.ServiceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File

/** Odešle čekající poznámky na server. Nahrávka se maže až po potvrzení serverem. */
internal object NoteUploader {
    private const val TAG = "WhisperNote"
    private const val DIR = "poznamky"
    private const val MIN_TIMEOUT_MS = 120_000
    internal const val PATH_SUFFIX = "/v1/audio/transcriptions"
    private val mutex = Mutex()

    fun files(context: Context) = NoteFiles(File(context.applicationContext.filesDir, DIR))

    /** Vrací true, když ve frontě nic nezbylo. */
    suspend fun drain(context: Context): Boolean = mutex.withLock {
        val files = files(context)
        // Na hlavním vlákně, aby se mezi kontrolou a obnovou nemohlo spustit nové nahrávání.
        withContext(Dispatchers.Main.immediate) {
            if (!NoteRecorder.isActive) files.recoverInterrupted()
        }
        for (note in files.pending()) {
            val text = try {
                transcribeWithSettings(context, note.file, targetPackage = null) { it.forNote(note) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Poznámku se nepodařilo odeslat", e)
                NoteNotifier.failed(context, e.message)
                return@withLock false
            }
            note.file.delete()
            NoteNotifier.saved(context, text)
        }
        true
    }

    /** Stejný server jako diktování, jen s příznakem, že se má text uložit jako poznámka. */
    internal fun ServiceProvider.forNote(note: NoteFiles.Note): ServiceProvider {
        val base = endpoint.trim().toHttpUrl()
        check(base.encodedPath.trimEnd('/').endsWith(PATH_SUFFIX)) {
            "poznámky umí jen vlastní diktafon (adresa musí končit $PATH_SUFFIX)"
        }
        val url = base.newBuilder()
            .setQueryParameter("poznamka", note.id)
            .setQueryParameter("cas", note.recordedAtMs.toString())
            .build()
        return copy(
            endpoint = url.toString(),
            timeout = maxOf(timeout, MIN_TIMEOUT_MS),
            models = models.map { it.copy(timeoutMs = null) },
        )
    }
}
