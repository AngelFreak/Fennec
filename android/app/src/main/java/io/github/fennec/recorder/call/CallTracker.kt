package io.github.fennec.recorder.call

import android.media.AudioManager

/** A call started or ended, as the phone's audio mode tells it. */
enum class CallEvent { STARTED, ENDED }

/**
 * Follows the phone's audio mode and says when a call starts and ends.
 * A phone call puts the phone in MODE_IN_CALL; Signal, WhatsApp, Teams and
 * other calling apps put it in MODE_IN_COMMUNICATION. Calling apps drop out
 * of call mode for a moment now and then (switching to the speaker, say),
 * so a call ends only once the mode has stayed out of a call for [endAfterMs].
 */
class CallTracker(private val endAfterMs: Long = 2_500) {
    var inCall = false
        private set

    /** When the mode left a call, while that may still be a blip. */
    private var leftAt: Long? = null

    /** The mode is now [mode]; null when nothing changed. */
    fun mode(mode: Int, now: Long): CallEvent? {
        if (isCall(mode)) {
            leftAt = null
            if (inCall) return null
            inCall = true
            return CallEvent.STARTED
        }
        if (!inCall) return null
        val since = leftAt ?: now.also { leftAt = it }
        return if (now - since >= endAfterMs) end() else null
    }

    /** Time passed with no change: a call that left call mode long enough ago has ended. */
    fun tick(now: Long): CallEvent? {
        val since = leftAt ?: return null
        return if (inCall && now - since >= endAfterMs) end() else null
    }

    private fun end(): CallEvent {
        inCall = false
        leftAt = null
        return CallEvent.ENDED
    }

    companion object {
        /** In a phone call, or another app's call. Screening (an assistant answers) and calls
         *  moved to another device (redirect) are not conversations this phone hears. */
        fun isCall(mode: Int) = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }
}
