package com.github.shekohex.whisperpp.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SilenceDetectorTest {
    private val detector = SilenceDetector(CHUNK)
    private var time = 0L

    /** Vrátí čas, kdy detektor chtěl skončit, jinak null. */
    private fun play(ms: Long, rms: (Long) -> Double): Long? {
        val end = time + ms
        while (time < end) {
            time += CHUNK
            if (detector.add(rms(time))) return time
        }
        return null
    }

    @Test
    fun `stops fifteen seconds after speech ends`() {
        assertNull(play(1_000) { 80.0 })
        assertNull(play(10_000) { if (it % 1_000 < 700) 1_500.0 else 80.0 })
        assertEquals(26_000.0, play(60_000) { 80.0 }!!.toDouble(), 600.0)
    }

    @Test
    fun `thinking pauses do not end the note`() {
        repeat(5) {
            assertNull(play(4_000) { 1_200.0 })
            assertNull(play(12_000) { 90.0 })
        }
    }

    @Test
    fun `quiet speech over room noise keeps recording`() {
        assertNull(play(1_000) { 100.0 })
        assertNull(play(120_000) { if (it % 4_000 < 2_500) 350.0 else 100.0 })
    }

    @Test
    fun `accidental start without speech ends after half a minute`() {
        assertEquals(30_500.0, play(60_000) { 50.0 }!!.toDouble(), 600.0)
    }

    @Test
    fun `noise that rises later never cuts the note`() {
        assertNull(play(5_000) { 100.0 })
        assertNull(play(120_000) { 900.0 })
    }

    private companion object {
        const val CHUNK = 50
    }
}
