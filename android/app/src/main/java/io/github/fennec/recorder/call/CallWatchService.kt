package io.github.fennec.recorder.call

import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import io.github.fennec.recorder.FennecApp
import io.github.fennec.recorder.R
import io.github.fennec.recorder.record.RecordRequest
import io.github.fennec.recorder.record.Recorder

/**
 * Notices calls (phone calls, and Signal, WhatsApp, Teams and the like) and
 * offers to record them, or records them if that is chosen in Settings.
 *
 * It is an accessibility service only because Android gives the microphone
 * to an accessibility service during a call; every other app gets silence.
 * It reads nothing on the screen and receives no events: it watches the
 * phone's audio mode, which any app may read. The microphone hears this
 * side of the call, and the other side only from the speaker.
 */
class CallWatchService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val tracker = CallTracker()
    private lateinit var audio: AudioManager
    private var listener: AudioManager.OnModeChangedListener? = null

    private val poll = object : Runnable {
        override fun run() {
            check(audio.mode)
            main.postDelayed(this, POLL_MS)
        }
    }

    override fun onServiceConnected() {
        audio = getSystemService(AudioManager::class.java)
        // No events wanted: the audio mode says all.
        serviceInfo = serviceInfo.apply { eventTypes = 0 }
        if (Build.VERSION.SDK_INT >= 31) {
            val l = AudioManager.OnModeChangedListener { check(it) }
            audio.addOnModeChangedListener(mainExecutor, l)
            listener = l
        }
        // Also polled: the listener does not see a call ending when the mode stays put
        // for the debounce, and older phones have no listener.
        main.post(poll)
        Log.i(TAG, "watching calls (mode ${audio.mode})")
    }

    private fun check(mode: Int) {
        val now = SystemClock.elapsedRealtime()
        when (tracker.mode(mode, now) ?: tracker.tick(now)) {
            CallEvent.STARTED -> started(mode)
            CallEvent.ENDED -> ended()
            null -> Unit
        }
    }

    private fun started(mode: Int) {
        Log.i(TAG, "call started (mode $mode)")
        // Already recording (a meeting, say): that recording goes on.
        if (Recorder.state.value is Recorder.Status.Recording) return
        val auto = FennecApp.graph(this).settings.settings.value.autoRecordCalls
        if (auto) startCallRecording(this) else ask()
    }

    private fun ended() {
        Log.i(TAG, "call ended")
        notifications().cancel(NOTIFICATION_ASK)
        val s = Recorder.state.value
        if (s is Recorder.Status.Recording && s.call) Recorder.stop(this)
    }

    /** A notification with Record: the call is not recorded unless asked. */
    private fun ask() {
        val record = PendingIntent.getForegroundService(
            this, 1, callIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, FennecApp.CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_logo_mark)
            .setContentTitle("Record this call?")
            .setContentText("Put it on speaker so the other side is heard too.")
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(true)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .addAction(0, "Record call", record)
            .build()
        notifications().notify(NOTIFICATION_ASK, n)
    }

    private fun notifications() = getSystemService(NotificationManager::class.java)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        main.removeCallbacks(poll)
        if (Build.VERSION.SDK_INT >= 31) listener?.let { audio.removeOnModeChangedListener(it) }
        listener = null
        Log.i(TAG, "stopped watching calls")
        return super.onUnbind(intent)
    }

    companion object {
        const val TAG = "FennecCall"
        private const val POLL_MS = 1_000L
        const val NOTIFICATION_ASK = 2

        fun callIntent(context: Context): Intent =
            Recorder.startIntent(context, RecordRequest(title = "", projectId = null, projectName = null, templateId = null, templateName = null, call = true))

        /** Starts recording the call now; false if Android refused. */
        fun startCallRecording(context: Context): Boolean = runCatching {
            context.startForegroundService(callIntent(context))
        }.onFailure { Log.w(TAG, "could not start the call recording", it) }.isSuccess

        /** Whether call recording is turned on in Android's accessibility settings. */
        fun enabled(context: Context): Boolean {
            val me = ComponentName(context, CallWatchService::class.java)
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
