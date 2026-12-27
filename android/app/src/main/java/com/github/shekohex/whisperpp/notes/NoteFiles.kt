package com.github.shekohex.whisperpp.notes

import android.util.Log
import com.github.shekohex.whisperpp.core.audio.RiffWaveHelper
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Nahrávky poznámek čekající na odeslání. Během nahrávání mají příponu .part, hotové .wav;
 * v názvu je čas nahrání a id, podle kterého server pozná opakované odeslání.
 */
internal class NoteFiles(private val dir: File) {

    data class Note(val file: File, val id: String, val recordedAtMs: Long)

    fun newPart(nowMs: Long): File {
        dir.mkdirs()
        return File(dir, "$nowMs$SEPARATOR${UUID.randomUUID()}$PART")
    }

    /** Hotovou nahrávku zařadí do fronty. */
    fun commit(part: File): Boolean = part.renameTo(File(dir, part.name.removeSuffix(PART) + WAV))

    fun pending(): List<Note> = dir.listFiles().orEmpty()
        .filter { it.name.endsWith(WAV) }
        .mapNotNull(::parse)
        .sortedBy { it.recordedAtMs }

    /** Nahrávky přerušené pádem appky: doplní hlavičku a zařadí je. Volat, jen když se nenahrává. */
    fun recoverInterrupted() {
        dir.listFiles().orEmpty().filter { it.name.endsWith(PART) }.forEach { part ->
            if (part.length() < MIN_USEFUL_BYTES) {
                part.delete()
                return@forEach
            }
            runCatching {
                RandomAccessFile(part, "rw").use {
                    it.seek(0)
                    it.write(RiffWaveHelper.headerBytes(part.length().toInt()))
                }
                commit(part)
            }.onFailure { Log.w(TAG, "Přerušenou nahrávku nešlo obnovit", it) }
        }
    }

    private fun parse(file: File): Note? {
        val parts = file.name.removeSuffix(WAV).split(SEPARATOR, limit = 2)
        val recordedAt = parts.firstOrNull()?.toLongOrNull() ?: return null
        val id = parts.getOrNull(1) ?: return null
        return Note(file, id, recordedAt)
    }

    private companion object {
        const val TAG = "WhisperNote"
        const val SEPARATOR = "_"
        const val PART = ".part"
        const val WAV = ".wav"
        /** 1 s zvuku (16 kHz, 16 bitů) + hlavička. */
        const val MIN_USEFUL_BYTES = 32_044L
    }
}
