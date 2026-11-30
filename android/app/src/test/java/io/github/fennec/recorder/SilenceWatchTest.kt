package io.github.fennec.recorder

import io.github.fennec.recorder.record.SilenceWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceWatchTest {
    /** Feeds [peaks], one every 100 ms; returns the changes it reported. */
    private fun SilenceWatch.feed(vararg peaks: Int, muted: Boolean = false): Int = peaks.count { heard(it, muted, 100) }

    @Test
    fun `a quiet room is not silence`() {
        val w = SilenceWatch()
        assertEquals(0, w.feed(*IntArray(100) { 16 + it % 5 }))
        assertFalse(w.silent)
        assertEquals(0, w.silentMs)
    }

    @Test
    fun `two seconds of nothing is silence, and sound ends it`() {
        val w = SilenceWatch(zerosFor = 2_000, soundFor = 500)
        w.feed(*IntArray(19))
        assertFalse("not yet two seconds", w.silent)
        assertEquals(1, w.feed(0))
        assertTrue(w.silent)
        w.feed(*IntArray(10))
        assertEquals("sound for half a second", 1, w.feed(240, 250, 260, 240, 250))
        assertFalse(w.silent)
        assertEquals(1_500, w.silentMs)
    }

    @Test
    fun `stray samples do not end the silence`() {
        val w = SilenceWatch()
        w.feed(*IntArray(20))
        assertTrue(w.silent)
        assertEquals(0, w.feed(0, 2, 0, 1, 0, 0, 30, 0, 0, 2, 0))
        assertTrue(w.silent)
    }

    @Test
    fun `a moment of zeros is not silence`() {
        val w = SilenceWatch()
        repeat(10) { w.feed(*IntArray(15), 20, 20, 20, 20, 20) }
        assertFalse(w.silent)
    }

    @Test
    fun `Android saying it mutes is silence at once`() {
        val w = SilenceWatch()
        assertEquals(1, w.feed(0, muted = true))
        assertTrue(w.silent)
        assertEquals(1, w.feed(300, muted = false))
        assertFalse(w.silent)
    }
}
