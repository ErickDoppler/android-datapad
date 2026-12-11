package com.example.datapad.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.example.datapad.audio.SpectrumSource
import com.example.datapad.media.Recorder

/**
 * One [SharedSource] per Android sensor type, all delivering on a single
 * background thread. Tools never register with SensorManager themselves: going
 * through here is what makes two areas cost one sensor.
 *
 * The [SensorEvent] handed to clients is reused by Android after the callback
 * returns: copy the values you keep.
 */
class SensorHub(context: Context) {

    private val app = context.applicationContext

    private val sm = context.applicationContext.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("datapad-sensors").apply { start() }
    private val handler = Handler(thread.looper)
    private val sources = HashMap<Int, Source>()

    /** The one GPS listener (location + satellites), on the same thread. */
    val gps: GpsSource by lazy { GpsSource(app, thread.looper) }

    /** The one microphone and its spectrum analysis, on a thread of its own. */
    val spectrum: SpectrumSource by lazy { SpectrumSource(app) }

    /** The radio: one receiver for the whole app, driven by the RADIO area and watched by the others. */
    val sdr: com.example.datapad.sdr.SdrReceiver by lazy { com.example.datapad.sdr.SdrReceiver() }

    /** The dictaphone, fed by the same microphone. */
    val recorder: Recorder by lazy { Recorder(app, spectrum) }

    fun has(type: Int): Boolean = sm?.getDefaultSensor(type) != null

    /** Sensor.REPORTING_MODE_* of the default sensor for [type], or -1 if there is none. */
    fun reportingMode(type: Int): Int = sm?.getDefaultSensor(type)?.reportingMode ?: -1

    /**
     * Starts receiving [type] at [periodUs] (or faster, if another client
     * asked). Returns null when the device has no such sensor: tools show
     * "no sensor" then, never a made-up value.
     */
    @Synchronized
    fun acquire(type: Int, periodUs: Int, fn: (SensorEvent) -> Unit): AutoCloseable? {
        if (!has(type)) return null
        return sources.getOrPut(type) { Source(type) }.acquire(periodUs, fn)
    }

    private inner class Source(private val type: Int) : SharedSource<SensorEvent>(), SensorEventListener {
        override fun open(periodUs: Int): Boolean {
            val s = sm.getDefaultSensor(type) ?: return false
            val ok = sm.registerListener(this, s, periodUs, handler)
            // Debug level: timer gauges open and close their sensor every few seconds.
            Log.d(TAG, "${s.name}: open at ${periodUs / 1000} ms -> $ok")
            return ok
        }

        override fun close() {
            sm.unregisterListener(this)
            Log.d(TAG, "sensor $type: closed")
        }

        override fun onSensorChanged(event: SensorEvent) = emit(event)
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    companion object {
        private const val TAG = "SensorHub"
        const val RATE_UI_US = 50_000 // 20 Hz: the desktop draws at most 10 fps (30 in a panel)
        const val RATE_SLOW_US = 200_000 // 5 Hz: background detection
    }
}
