package com.github.shekohex.whisperpp.wear

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Nahrávky čekající v hodinkách na odeslání. Během nahrávání mají příponu .part, hotové .wav;
 * v názvu je čas nahrání a id, podle kterého server pozná opakované odeslání.
 */
class NoteFiles(private val dir: File) {

    data class Note(val file: File, val id: String, val recordedAtMs: Long)

    fun newPart(nowMs: Long): File {
        dir.mkdirs()
        return File(dir, "$nowMs$SEPARATOR${UUID.randomUUID()}$PART")
    }

    /** Doplní hlavičku a nahrávku zařadí do fronty. */
    fun commit(part: File) {
        RandomAccessFile(part, "rw").use {
            it.seek(0)
            it.write(wavHeader(part.length().toInt()))
        }
        check(part.renameTo(File(dir, part.name.removeSuffix(PART) + WAV))) { "Nahrávku nešlo přejmenovat" }
    }

    fun pending(): List<Note> = dir.listFiles().orEmpty()
        .filter { it.name.endsWith(WAV) }
        .mapNotNull(::parse)
        .sortedBy { it.recordedAtMs }

    /** Nahrávky přerušené pádem nebo vybitím. Právě vznikající ([active]) nechá být. */
    fun recoverInterrupted(active: File?) {
        dir.listFiles().orEmpty()
            .filter { it.name.endsWith(PART) && it != active }
            .forEach { part ->
                if (part.length() < MIN_BYTES) part.delete()
                else runCatching { commit(part) }.onFailure { Log.w(TAG, "Nahrávku nešlo obnovit", it) }
            }
    }

    private fun parse(file: File): Note? {
        val parts = file.name.removeSuffix(WAV).split(SEPARATOR, limit = 2)
        val recordedAt = parts.firstOrNull()?.toLongOrNull() ?: return null
        val id = parts.getOrNull(1) ?: return null
        return Note(file, id, recordedAt)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val HEADER_BYTES = 44
        /** 0,7 s zvuku; kratší je omylem zmáčknuté tlačítko. */
        const val MIN_BYTES = HEADER_BYTES + SAMPLE_RATE * 2 * 7L / 10
        private const val TAG = "WatchNote"
        private const val SEPARATOR = "_"
        private const val PART = ".part"
        private const val WAV = ".wav"

        fun of(context: Context) = NoteFiles(File(context.filesDir, "poznamky"))

        /** Hlavička WAV: 16 kHz, mono, 16 bitů. */
        fun wavHeader(totalBytes: Int): ByteArray = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(totalBytes - 8).put("WAVE".toByteArray())
            .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(totalBytes - HEADER_BYTES)
            .array()
    }
}
