package io.github.fennec.recorder

import android.media.AudioManager.MODE_IN_CALL
import android.media.AudioManager.MODE_IN_COMMUNICATION
import android.media.AudioManager.MODE_NORMAL
import android.media.AudioManager.MODE_RINGTONE
import io.github.fennec.recorder.call.CallEvent
import io.github.fennec.recorder.call.CallTracker
import io.github.fennec.recorder.record.Recorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class CallTrackerTest {
    @Test
    fun `a phone call and an app's call both start and end`() {
        for (mode in listOf(MODE_IN_CALL, MODE_IN_COMMUNICATION)) {
            val t = CallTracker(endAfterMs = 2_000)
            assertNull("ringing is not a call yet", t.mode(MODE_RINGTONE, 0))
            assertEquals(CallEvent.STARTED, t.mode(mode, 1_000))
            assertNull("still in the call", t.mode(mode, 5_000))
            assertNull("just left call mode", t.mode(MODE_NORMAL, 10_000))
            assertTrue(t.inCall)
            assertEquals(CallEvent.ENDED, t.tick(12_000))
            assertFalse(t.inCall)
            assertNull(t.tick(20_000))
        }
    }

    @Test
    fun `a moment out of call mode does not end the call`() {
        val t = CallTracker(endAfterMs = 2_000)
        assertEquals(CallEvent.STARTED, t.mode(MODE_IN_COMMUNICATION, 0))
        assertNull(t.mode(MODE_NORMAL, 1_000))
        assertNull(t.tick(2_500))
        assertNull("back in the call: no second start", t.mode(MODE_IN_COMMUNICATION, 2_900))
        assertNull("the blip no longer counts", t.tick(10_000))
        // A phone call taking over from an app's call is the same call.
        assertNull(t.mode(MODE_IN_CALL, 11_000))
        assertNull(t.mode(MODE_NORMAL, 20_000))
        assertEquals("the polling also sees it end", CallEvent.ENDED, t.mode(MODE_NORMAL, 22_000))
    }

    @Test
    fun `nothing happens out of a call`() {
        val t = CallTracker()
        assertNull(t.mode(MODE_NORMAL, 0))
        assertNull(t.tick(100_000))
    }

    @Test
    fun `call recordings are titled as calls`() {
        val d = Calendar.getInstance().apply { clear(); set(2026, 10, 29, 14, 30) }.time
        assertEquals("Opkald 29. nov. 14:30", Recorder.defaultTitle(d, call = true))
        assertEquals("Optagelse 29. nov. 14:30", Recorder.defaultTitle(d))
    }
}
