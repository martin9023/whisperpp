package com.github.shekohex.whisperpp.notes

import com.github.shekohex.whisperpp.data.ModelConfig
import com.github.shekohex.whisperpp.data.ProviderType
import com.github.shekohex.whisperpp.data.ServiceProvider
import com.github.shekohex.whisperpp.notes.NoteUploader.forNote
import com.github.shekohex.whisperpp.providers.baseUrlOrThrow
import com.github.shekohex.whisperpp.providers.withPathSuffix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class NoteUploaderTest {
    private val note = NoteFiles.Note(File("x.wav"), "11111111-2222-3333-4444-555555555555", 1_000)

    private fun provider(endpoint: String) = ServiceProvider(
        name = "diktafon",
        type = ProviderType.CUSTOM,
        endpoint = endpoint,
        models = emptyList<ModelConfig>(),
    )

    @Test
    fun `note goes to the dictation address with its id and time`() {
        val url = provider("https://example.com/v1/audio/transcriptions").forNote(note)
            .baseUrlOrThrow().withPathSuffix("audio", "transcriptions")

        assertEquals(
            "https://example.com/v1/audio/transcriptions?poznamka=${note.id}&cas=1000",
            url.toString(),
        )
    }

    @Test
    fun `other providers are refused so a note is never lost`() {
        assertThrows(IllegalStateException::class.java) {
            provider("https://api.example.com/other").forNote(note)
        }
    }
}
