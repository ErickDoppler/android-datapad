package com.example.datapad.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.example.datapad.desk.Trigger
import com.example.datapad.sensors.SensorHub

/**
 * Watches the situations that hold tools asleep, and reports the power-cut
 * event. Main thread.
 *
 * Costs nothing it does not need: screen, battery and power are broadcasts the
 * system sends anyway, and the accelerometer for face-down runs (at 5 Hz) only
 * while some running tool has FACE_DOWN enabled — see [needFaceDown].
 */
class Conditions(
    private val context: Context,
    private val sensors: SensorHub,
    private val onChange: () -> Unit,
    private val onPowerCut: () -> Unit,
) {
    @Volatile
    var active: Set<Trigger> = emptySet()
        private set

    private var screenOff = false
    private var batteryLow = false
    private var faceDown = false
    private var plugged: Boolean? = null

    private val detector = FaceDownDetector()
    private var accel: AutoCloseable? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> screenOff = true
                Intent.ACTION_SCREEN_ON -> screenOff = false
                Intent.ACTION_BATTERY_CHANGED -> battery(i)
            }
            update()
        }
    }

    fun start() {
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        // BATTERY_CHANGED is sticky: registering hands back the current state at once.
        context.registerReceiver(receiver, f)?.let { battery(it) }
        screenOff = !(context.getSystemService(PowerManager::class.java)?.isInteractive ?: true)
        update()
    }

    private fun battery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plug = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (level >= 0) batteryLow = !plug && level * 100 / scale < LOW_PERCENT
        // Only a transition from plugged to unplugged is a cut, never the first reading.
        if (plugged == true && !plug) {
            Log.i(TAG, "external power cut")
            main.post(onPowerCut)
        }
        plugged = plug
    }

    /** Face-down detection runs only while a running tool would be held by it. */
    fun needFaceDown(need: Boolean) {
        if (need && accel == null) {
            accel = sensors.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_SLOW_US) { e ->
                if (detector.feed(SystemClock.uptimeMillis(), e.values[0], e.values[1], e.values[2])) {
                    val held = detector.held
                    main.post { faceDown = held; update() }
                }
            }
            if (accel == null) Log.i(TAG, "no accelerometer: FACE_DOWN never holds")
        } else if (!need && accel != null) {
            accel?.close()
            accel = null
            if (faceDown) {
                faceDown = false
                update()
            }
        }
    }

    private fun update() {
        val now = buildSet {
            if (screenOff) add(Trigger.SCREEN_OFF)
            if (batteryLow) add(Trigger.BATTERY_LOW)
            if (faceDown) add(Trigger.FACE_DOWN)
        }
        if (now != active) {
            active = now
            Log.i(TAG, "conditions: ${now.joinToString { it.id }.ifEmpty { "none" }}")
            onChange()
        }
    }

    private companion object {
        const val TAG = "Conditions"
        const val LOW_PERCENT = 25
    }
}
