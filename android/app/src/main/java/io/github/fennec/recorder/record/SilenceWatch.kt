package io.github.fennec.recorder.record

/**
 * Tells when a recording hears nothing at all: Android says it is muting it (another
 * app's call has the microphone), or the phone gives digital silence without saying
 * so. A Samsung A06 does that to any recording during a call, and so does a
 * microphone switched off in Android's quick settings. A working microphone is never
 * that quiet for long: on the A06 a quiet room still peaks at about 16 (of 32767),
 * the silence of a call at 0, with a stray 1 or 2.
 */
class SilenceWatch(
    private val zerosFor: Long = 2_000,
    /** Sound must last this long to end the silence, so a stray sample does not. */
    private val soundFor: Long = 500,
) {
    /** Hearing nothing now. */
    var silent = false
        private set

    /** How long this recording has heard nothing, all told. */
    var silentMs = 0L
        private set

    private var zeros = 0L
    private var sound = 0L

    /**
     * [peak]: the loudest sample in the last [ms] (MediaRecorder.getMaxAmplitude);
     * [muted]: Android says it is muting the recording. True when [silent] changed.
     */
    fun heard(peak: Int, muted: Boolean, ms: Long): Boolean {
        if (peak <= NOTHING) {
            zeros += ms
            sound = 0
        } else {
            sound += ms
            if (sound >= soundFor) zeros = 0
        }
        val now = muted || zeros >= zerosFor
        if (now) silentMs += ms
        if (now == silent) return false
        silent = now
        return true
    }

    companion object {
        /** A peak this low is no sound (-78 dBFS). */
        const val NOTHING = 4
    }
}
