package com.github.shekohex.whisperpp.wear

import android.content.Context
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class NoteUploaderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val files = NoteFiles.of(context)
    private val server = MockWebServer()

    @Before
    fun setUp() {
        server.start()
        ServerConfig.store(context, ServerConfig(server.url("/v1/audio/transcriptions").toString(), "dkt_test"))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun note(at: Long) = files.newPart(at).apply { writeBytes(ByteArray(64_044) { 7 }) }.let(files::commit)

    private fun respond(vararg codes: Int) =
        codes.forEach { server.enqueue(MockResponse().setResponseCode(it).setBody("text")) }

    @Test
    fun `note is sent like the phone does and deleted after the server confirms`() {
        note(1_700_000_000_000)
        val id = files.pending().single().id
        respond(200)

        assertTrue(NoteUploader.drain(context, null))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/audio/transcriptions", request.requestUrl!!.encodedPath)
        assertEquals(id, request.requestUrl!!.queryParameter("poznamka"))
        assertEquals("1700000000000", request.requestUrl!!.queryParameter("cas"))
        assertEquals("Bearer dkt_test", request.getHeader("Authorization"))
        val body = request.body.readByteArray()
        val text = String(body, Charsets.ISO_8859_1)
        assertEquals(request.getHeader("Content-Length"), body.size.toString())
        assertTrue(text.contains("name=\"file\"; filename=\"poznamka.wav\"\r\nContent-Type: audio/wav\r\n\r\nRIFF"))
        assertTrue(text.contains("name=\"response_format\"\r\n\r\ntext\r\n"))
        assertTrue(files.pending().isEmpty())
        assertNull(NoteUploader.lastError(context))
    }

    @Test
    fun `rejected note stays and does not block the next one`() {
        note(1_000)
        note(2_000)
        respond(502, 200)

        assertFalse(NoteUploader.drain(context, null))

        assertEquals(listOf(1_000L), files.pending().map { it.recordedAtMs })
        assertEquals("chyba serveru 502", NoteUploader.lastError(context))
        respond(200)
        assertTrue(NoteUploader.drain(context, null))
        assertNull(NoteUploader.lastError(context))
    }

    @Test
    fun `without connection everything waits`() {
        note(1_000)
        note(2_000)
        server.shutdown()

        assertFalse(NoteUploader.drain(context, null))

        assertEquals(2, files.pending().size)
        assertEquals("čekám na síť", NoteUploader.lastError(context))
    }

    @Test
    fun `phone settings are accepted only complete and over https`() {
        assertEquals(
            ServerConfig("https://d.cz/v1/audio/transcriptions", "t"),
            ServerConfig.parse("""{"url":"https://d.cz/v1/audio/transcriptions","token":"t"}""".toByteArray()),
        )
        assertNull(ServerConfig.parse("""{"url":"http://d.cz","token":"t"}""".toByteArray()))
        assertNull(ServerConfig.parse("""{"url":"https://d.cz"}""".toByteArray()))
        assertNull(ServerConfig.parse(ByteArray(0)))
    }
}
