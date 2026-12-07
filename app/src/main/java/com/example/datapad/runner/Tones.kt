package com.example.datapad.runner

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin

/** Beeps and notes: one voice per area, made as it is asked for. Safe from any thread. */
class Tones {

    private val playing = HashMap<Int, AudioTrack>()
    private val noise = java.util.Random(1)

    @Synchronized
    fun play(area: Int, hz: Double, millis: Int, wave: String) {
        release(area)
        val count = (RATE.toLong() * millis.coerceIn(1, 60_000) / 1000).toInt().coerceAtLeast(64)
        val data = ShortArray(count)
        val step = hz / RATE
        var phase = 0.0
        var held = 0.0
        // A few milliseconds up and down, or every note would click.
        val edge = minOf(count / 2, RATE / 200).coerceAtLeast(1)
        for (i in 0 until count) {
            val v = when (wave) {
                "sine" -> sin(2 * PI * phase)
                "triangle" -> 4 * Math.abs(phase - 0.5) - 1
                "saw" -> 2 * phase - 1
                "noise" -> held
                else -> if (phase < 0.5) 0.6 else -0.6
            }
            val loud = minOf(1.0, i.toDouble() / edge, (count - i).toDouble() / edge)
            data[i] = (v * loud * 12_000).toInt().toShort()
            phase += step
            if (phase >= 1) {
                phase -= phase.toInt()
                held = noise.nextDouble() * 2 - 1
            }
        }
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(count * 2)
                .build()
            track.write(data, 0, count)
            track.play()
            playing[area] = track
        } catch (e: Exception) {
            Log.w("Runner", "no tone: $e")
        }
    }

    @Synchronized
    fun release(area: Int) {
        val track = playing.remove(area) ?: return
        try {
            track.pause()
            track.release()
        } catch (_: IllegalStateException) {
        }
    }

    private companion object {
        const val RATE = 22_050
    }
}
