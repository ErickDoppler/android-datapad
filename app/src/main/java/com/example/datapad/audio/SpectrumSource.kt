package com.example.datapad.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import com.example.datapad.DatapadService
import com.example.datapad.sensors.SharedSource

/**
 * The one microphone: a single AudioRecord and a single [SpectrumAnalyzer]
 * on their own thread, shared by every spectrum and waterfall area and the
 * recorder. The
 * first client opens it, the last one closes it.
 *
 * Asks for the least-processed input the device has (UNPROCESSED, else
 * VOICE_RECOGNITION, which has no AGC or noise suppression), mono float at
 * 48 kHz (44.1 kHz where 48 is refused).
 */
class SpectrumSource(context: Context) : SharedSource<SpectrumFrame>() {

    private val app = context.applicationContext

    /** Raw samples (-1..1), called on the mic thread with a buffer that is reused. */
    fun interface PcmSink {
        fun onPcm(buf: FloatArray, count: Int, rate: Int)
    }

    private val sinks = java.util.concurrent.CopyOnWriteArrayList<PcmSink>()

    /** Opens the mic (or joins it) and hands [sink] its samples. Null when it cannot be opened. */
    fun listen(sink: PcmSink): AutoCloseable? {
        sinks += sink
        val lease = acquire(0) {}
        if (!isOpen) {
            sinks -= sink
            lease.close()
            return null
        }
        return AutoCloseable {
            sinks -= sink
            lease.close()
        }
    }

    @Volatile
    private var thread: Thread? = null
    @Volatile
    private var record: AudioRecord? = null

    /** Why the last open failed, for the tool to show; null when it did not. */
    @Volatile
    var failure: String? = null
        private set

    val present: Boolean
        get() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    val permitted: Boolean
        get() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // checked in [permitted]
    override fun open(periodUs: Int): Boolean {
        failure = null
        if (!present) return fail("NO MIC")
        if (!permitted) return fail("NO PERMISSION")
        // Without the microphone foreground type a backgrounded app records silence (Android 11+).
        if (!DatapadService.useMicrophone(true)) Log.w(TAG, "no microphone foreground type: silent while the desktop is closed")
        val am = app.getSystemService(AudioManager::class.java)
        val source = if (am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
            MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION

        for (rate in intArrayOf(48_000, 44_100)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            if (min <= 0) continue
            val r = try {
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, 8192 * 4))
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord at $rate refused: $e")
                continue
            }
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                r.release()
                continue
            }
            try {
                r.startRecording()
            } catch (e: Exception) {
                r.release()
                return fail("MIC BUSY")
            }
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                r.release()
                return fail("MIC BUSY") // another app holds it (Android 9 allows one)
            }
            record = r
            val t = Thread({ run(r, rate) }, "datapad-mic")
            thread = t
            t.start()
            Log.i(TAG, "open: ${rate} Hz, source $source")
            return true
        }
        return fail("MIC UNAVAILABLE")
    }

    private fun fail(why: String): Boolean {
        failure = why
        DatapadService.useMicrophone(false)
        Log.w(TAG, "cannot open: $why")
        return false
    }

    private fun run(r: AudioRecord, rate: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val analyzer = SpectrumAnalyzer(rate)
        val buf = FloatArray(1024)
        while (record === r) {
            val got = r.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
            if (got < 0) {
                Log.w(TAG, "read error $got")
                break
            }
            for (s in sinks) s.onPcm(buf, got, rate)
            analyzer.feed(buf, got) { emit(it) }
        }
    }

    override fun close() {
        val r = record ?: return
        record = null // the thread's loop ends on its next block
        try {
            r.stop()
        } catch (_: Exception) {
        }
        thread?.join(500)
        thread = null
        r.release()
        Log.i(TAG, "closed")
        DatapadService.useMicrophone(false)
    }

    private companion object {
        const val TAG = "SpectrumSource"
    }
}
