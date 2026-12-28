package com.github.shekohex.whisperpp.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import javax.sound.sampled.AudioSystem

@RunWith(RobolectricTestRunner::class)
class NoteFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `committed note is a valid wav and waits in order`() {
        val files = NoteFiles(temp.root)
        val newer = files.newPart(2_000).apply { writeBytes(ByteArray(NoteFiles.HEADER_BYTES + 32_000)) }
        val older = files.newPart(1_000).apply { writeBytes(ByteArray(NoteFiles.HEADER_BYTES + 32_000)) }
        assertTrue(files.pending().isEmpty())

        files.commit(newer)
        files.commit(older)

        val pending = files.pending()
        assertEquals(listOf(1_000L, 2_000L), pending.map { it.recordedAtMs })
        assertEquals(36, pending.first().id.length)
        val audio = AudioSystem.getAudioInputStream(ByteArrayInputStream(pending.first().file.readBytes()))
        assertEquals(16_000f, audio.format.sampleRate)
        assertEquals(1, audio.format.channels)
        assertEquals(16_000L, audio.frameLength)
    }

    @Test
    fun `recovery keeps the running recording, saves the interrupted one and drops a tap`() {
        val files = NoteFiles(temp.root)
        val active = files.newPart(3_000).apply { writeBytes(ByteArray(64_044)) }
        files.newPart(1_000).writeBytes(ByteArray(64_044))
        files.newPart(2_000).writeBytes(ByteArray(100))

        files.recoverInterrupted(active)

        assertEquals(listOf(1_000L), files.pending().map { it.recordedAtMs })
        assertTrue(active.exists())
        assertEquals(2, temp.root.listFiles()!!.size)
    }
}
