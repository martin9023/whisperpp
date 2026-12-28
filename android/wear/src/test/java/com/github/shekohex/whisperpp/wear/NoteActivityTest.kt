package com.github.shekohex.whisperpp.wear

import android.Manifest
import android.app.Application
import android.app.job.JobScheduler
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.PowerManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAudioRecord
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class NoteActivityTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val files = NoteFiles.of(app)
    private var amplitude = 5_000

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val microphone by lazy { Microphone() }
        ShadowAudioRecord.setSourceProvider { microphone }
    }

    @After
    fun tearDown() {
        NoteRecorder.discard()
        waitFor(NoteRecorder.State.IDLE)
        ShadowAudioRecord.clearSource()
    }

    /** Falešný mikrofon ve skutečném čase. */
    private inner class Microphone : ShadowAudioRecord.AudioRecordSource {
        private val start = System.nanoTime()
        private var sent = 0L
        override fun readInShortArray(audioData: ShortArray, offset: Int, size: Int, isBlocking: Boolean): Int {
            val available = (System.nanoTime() - start) / 1_000_000 * 16 - sent
            val count = minOf(size.toLong(), available).toInt()
            for (i in 0 until count) audioData[offset + i] = (sin((sent + i) / 10.0) * amplitude).toInt().toShort()
            sent += count
            return count
        }
    }

    private fun waitFor(state: NoteRecorder.State) {
        val end = System.currentTimeMillis() + 5_000
        while (NoteRecorder.state != state && System.currentTimeMillis() < end) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(state, NoteRecorder.state)
    }

    private fun launch(): ActivityController<NoteActivity> =
        Robolectric.buildActivity(NoteActivity::class.java).setup().also { waitFor(NoteRecorder.State.RECORDING) }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun interactive(on: Boolean) =
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(on)

    private fun screenshot(controller: ActivityController<NoteActivity>, name: String) {
        val view = controller.get().window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `recording starts by itself and pressing the button saves it`() {
        val controller = launch()
        Thread.sleep(1_000)
        pass(300)
        screenshot(controller, "nahrava")

        controller.pause().stop()
        pass(500)
        waitFor(NoteRecorder.State.IDLE)

        val note = files.pending().single()
        assertTrue(note.file.length() > NoteFiles.MIN_BYTES)
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.isNotEmpty())
        pass(1_000)
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun `screen turning off keeps recording, second launch saves`() {
        val controller = launch()
        interactive(false)
        controller.pause().stop()
        pass(2_000)
        assertEquals(NoteRecorder.State.RECORDING, NoteRecorder.state)
        Thread.sleep(900)

        interactive(true)
        controller.newIntent(Intent()).start().resume()
        pass(10)
        waitFor(NoteRecorder.State.IDLE)

        screenshot(controller, "ulozeno")
        assertEquals(1, files.pending().size)
    }

    @Test
    fun `discard throws the note away`() {
        val controller = launch()
        Thread.sleep(900)
        NoteRecorder.discard()
        waitFor(NoteRecorder.State.IDLE)
        assertTrue(files.pending().isEmpty())
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun `muted microphone is reported instead of pretending success`() {
        amplitude = 0
        val controller = launch()
        Thread.sleep(900)
        NoteRecorder.stopAndSave()
        waitFor(NoteRecorder.State.IDLE)
        assertTrue(files.pending().isEmpty())
        screenshot(controller, "ztlumeno")
        assertFalse(controller.get().isFinishing)
    }

    @Test
    fun `waiting notes are announced on the next start`() {
        repeat(2) { i -> files.newPart(1_000L + i).apply { writeBytes(ByteArray(64_044)) }.let(files::commit) }
        app.getSharedPreferences("odesilani", 0).edit().putString("chyba", "otevři Whisper++ v telefonu").commit()
        val controller = launch()
        pass(300)
        screenshot(controller, "ceka")
    }

    @Test
    fun `without permission the app asks for it and stays open`() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(NoteActivity::class.java).setup()
        assertEquals(NoteRecorder.State.IDLE, NoteRecorder.state)
        controller.pause().stop()
        pass(1_000)
        assertFalse(controller.get().isFinishing)
    }
}
