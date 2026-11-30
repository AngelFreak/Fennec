package io.github.fennec.callsim

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * Does what a calling app does during a call: the phone in communication
 * mode, the microphone taken with VOICE_COMMUNICATION (which Android keeps
 * from other apps), and "the other person" played as voice-call audio on the
 * speaker: a 1 kHz tone, half a second on and half off.
 *
 *   adb shell am start -n io.github.fennec.callsim/.CallActivity --es cmd start [--ei vol 30]
 *   adb shell am start -n io.github.fennec.callsim/.CallActivity --es cmd stop
 */
class CallActivity : Activity() {
    private lateinit var audio: AudioManager
    private var running = false
    private var mic: AudioRecord? = null
    private var track: AudioTrack? = null
    private lateinit var label: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audio = getSystemService(AudioManager::class.java)
        label = TextView(this).apply { textSize = 22f; setPadding(48, 160, 48, 48) }
        setContentView(label)
        handle(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: android.content.Intent) {
        when (i.getStringExtra("cmd")) {
            "start" -> start(i.getIntExtra("vol", 30))
            "stop" -> stop()
        }
        label.text = if (running) "In a call (stand-in)" else "No call"
    }

    /** [volume]: the voice-call volume in percent of the most (kept low: the tone plays out loud). */
    private fun start(volume: Int) {
        if (running) return
        running = true
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { audio.setCommunicationDevice(it) }
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = true
        }
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, (max * volume.coerceIn(0, 100) / 100).coerceAtLeast(1), 0)
        val rate = 16_000
        val r = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2,
        )
        mic = r
        r.startRecording()
        thread(name = "callsim-mic") {
            val buf = ShortArray(1600)
            while (running) r.read(buf, 0, buf.size)
        }
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        t.play()
        thread(name = "callsim-far-end") {
            // One second: 1 kHz for half of it, then quiet.
            val second = ShortArray(rate) { i -> if (i < rate / 2) (sin(2 * PI * 1000 * i / rate) * 8_000).toInt().toShort() else 0 }
            while (running) t.write(second, 0, second.size)
        }
        Log.i(TAG, "call started (mode ${audio.mode})")
    }

    private fun stop() {
        if (!running) return
        running = false
        Thread.sleep(200)
        mic?.run { stop(); release() }
        track?.run { stop(); release() }
        mic = null
        track = null
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
        audio.mode = AudioManager.MODE_NORMAL
        Log.i(TAG, "call ended")
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    companion object {
        const val TAG = "FennecCallSim"
    }
}
