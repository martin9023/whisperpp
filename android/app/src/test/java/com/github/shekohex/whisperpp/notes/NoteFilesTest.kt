package com.github.shekohex.whisperpp.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NoteFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `committed recordings are listed oldest first`() {
        val files = NoteFiles(temp.root)
        val newer = files.newPart(2_000).apply { writeText("b") }
        val older = files.newPart(1_000).apply { writeText("a") }

        assertTrue(files.pending().isEmpty())
        assertTrue(files.commit(newer))
        assertTrue(files.commit(older))

        assertEquals(listOf(1_000L, 2_000L), files.pending().map { it.recordedAtMs })
        assertEquals(36, files.pending().first().id.length)
    }

    @Test
    fun `interrupted recording is finished and queued, a useless one is dropped`() {
        val files = NoteFiles(temp.root)
        files.newPart(1_000).writeBytes(ByteArray(64_044))
        files.newPart(2_000).writeBytes(ByteArray(100))

        files.recoverInterrupted()

        val note = files.pending().single()
        assertEquals(1_000L, note.recordedAtMs)
        assertEquals("RIFF", String(note.file.readBytes().copyOf(4)))
        assertEquals(1, temp.root.listFiles()!!.size)
    }
}
