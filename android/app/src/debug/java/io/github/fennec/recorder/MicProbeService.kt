package io.github.fennec.recorder

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.log10

/**
 * Debug builds only: records the microphone with AudioRecord for a while, to find
 * out what a phone gives Fennec Recorder during a call.
 *
 *   adb shell am start-foreground-service -n io.github.fennec.recorder/.MicProbeService \
 *     --es name test --ei source 6 --ei rate 48000 --es device bottom --ei seconds 10
 *
 * device: "default", a built-in microphone's address ("bottom", "back", ...), or "type:<AudioDeviceInfo type>".
 * Writes files/probe/<name>.raw (16-bit mono PCM) and logs the level twice a second.
 */
class MicProbeService : Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = NotificationCompat.Builder(this, FennecApp.CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_logo_mark).setContentTitle("Microphone probe").setSilent(true).build()
        ServiceCompat.startForeground(this, 7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (running || intent == null) return START_NOT_STICKY
        running = true
        val name = intent.getStringExtra("name") ?: "probe"
        val source = intent.getIntExtra("source", 6)
        val rate = intent.getIntExtra("rate", 48_000)
        val device = intent.getStringExtra("device") ?: "default"
        val seconds = intent.getIntExtra("seconds", 10)
        thread(name = "mic-probe") {
            try {
                probe(name, source, rate, device, seconds)
            } catch (e: Exception) {
                Log.w(TAG, "$name failed", e)
            }
            running = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("MissingPermission")
    private fun probe(name: String, source: Int, rate: Int, device: String, seconds: Int) {
        val audio = getSystemService(AudioManager::class.java)
        val inputs = audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
        Log.i(TAG, "inputs: " + inputs.joinToString { "${it.type}/${it.address}" })
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(min * 4)
            .build()
        if (device != "default") {
            val d = if (device.startsWith("type:")) inputs.firstOrNull { it.type == device.removePrefix("type:").toInt() }
            else inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC && it.address == device }
            Log.i(TAG, "$name prefers ${d?.let { "${it.type}/${it.address}" } ?: "nothing: no $device"} -> ${d?.let { r.setPreferredDevice(it) }}")
        }
        val dir = File(filesDir, "probe").apply { mkdirs() }
        val out = File(dir, "$name.raw").outputStream().buffered()
        r.startRecording()
        Log.i(TAG, "$name started: source $source, rate $rate, device $device")
        val half = ShortArray(rate / 2)
        val bytes = ByteArray(half.size * 2)
        repeat(seconds * 2) { i ->
            var got = 0
            while (got < half.size) {
                val k = r.read(half, got, half.size - got)
                if (k <= 0) break
                got += k
            }
            var peak = 0
            var sum = 0.0
            for (j in 0 until got) {
                val v = half[j].toInt()
                peak = maxOf(peak, abs(v))
                sum += v.toDouble() * v
                bytes[2 * j] = (v and 0xff).toByte()
                bytes[2 * j + 1] = (v shr 8 and 0xff).toByte()
            }
            out.write(bytes, 0, got * 2)
            val db = 10 * log10(sum / maxOf(got, 1) / (32768.0 * 32768.0) + 1e-12)
            val conf = r.activeRecordingConfiguration
            Log.i(
                TAG,
                "$name ${i / 2.0}s peak $peak rms ${"%.0f".format(db)} dB silenced ${conf?.isClientSilenced} " +
                    "routed ${r.routedDevice?.let { "${it.type}/${it.address}" }} mode ${audio.mode}",
            )
        }
        r.stop()
        r.release()
        out.close()
        Log.i(TAG, "$name done")
    }

    companion object {
        const val TAG = "FennecProbe"
    }
}
