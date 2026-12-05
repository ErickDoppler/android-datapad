package com.example.datapad.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log

/**
 * Plays whatever [render] makes, on its own thread, through the alarm stream:
 * a warning must sound with media muted, and on the loudspeaker. Mono float
 * at 48 kHz in 10 ms blocks so a stop is heard within a few blocks; the last
 * block is faded so stopping does not click.
 */
class ToneEngine {

    @Volatile
    private var running = false
    private var thread: Thread? = null

    val isPlaying: Boolean get() = running

    /** Starts playing; false if the system refused an output. Main thread. */
    fun start(render: (FloatArray, Int) -> Unit): Boolean {
        stop()
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (min <= 0) return false
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(min, BLOCK * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "no output: $e")
            return false
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return false
        }
        running = true
        val t = Thread({ run(track, render) }, "datapad-tone")
        thread = t
        t.start()
        return true
    }

    private fun run(track: AudioTrack, render: (FloatArray, Int) -> Unit) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = FloatArray(BLOCK)
        try {
            track.play()
            while (running) {
                render(buf, BLOCK)
                track.write(buf, 0, BLOCK, AudioTrack.WRITE_BLOCKING)
            }
            // One more block, faded to silence.
            render(buf, BLOCK)
            for (i in 0 until BLOCK) buf[i] *= 1f - i.toFloat() / BLOCK
            track.write(buf, 0, BLOCK, AudioTrack.WRITE_BLOCKING)
            track.stop()
        } catch (e: Exception) {
            Log.w(TAG, "playback ended: $e")
        } finally {
            track.release()
        }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    companion object {
        private const val TAG = "ToneEngine"
        const val RATE = 48_000
        const val BLOCK = 480 // 10 ms
    }
}
