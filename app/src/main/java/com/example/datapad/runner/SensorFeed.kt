package com.example.datapad.runner

import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.BatteryManager
import com.example.datapad.DatapadApp
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.sensors.ScreenAxes
import com.example.datapad.sensors.SensorHub
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * SENSOR("name") for programs. A sensor is switched on when a program first
 * asks and off when that program stops. Directions are in the screen's frame:
 * x to the right, y up, z out of the glass.
 */
class SensorFeed(private val app: DatapadApp) {

    private class Latest {
        @Volatile
        var values = FloatArray(3)

        @Volatile
        var heard = false
    }

    private val latest = ConcurrentHashMap<Int, Latest>()
    private val leases = HashMap<Int, HashMap<Int, AutoCloseable?>>()

    private fun values(area: Int, type: Int): FloatArray {
        val box = latest.getOrPut(type) { Latest() }
        synchronized(this) {
            val mine = leases.getOrPut(area) { HashMap() }
            if (type !in mine) {
                mine[type] = app.sensors.acquire(type, SensorHub.RATE_UI_US) { e ->
                    box.values = e.values.copyOf(maxOf(3, minOf(e.values.size, 5)))
                    box.heard = true
                }
            }
        }
        // The first reading takes a moment: wait for it rather than answer nothing.
        var tries = 0
        while (!box.heard && tries++ < 25 && app.sensors.has(type)) {
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
                break
            }
        }
        return box.values
    }

    private fun screen(area: Int, type: Int): FloatArray {
        val v = values(area, type)
        return ScreenAxes.toScreen(DisplayRotation.rotation, v[0], v[1], v[2], FloatArray(3))
    }

    fun read(area: Int, name: String): Double {
        val axis = when (name.lastOrNull()) {
            'x' -> 0
            'y' -> 1
            else -> 2
        }
        return when (name) {
            "ax", "ay", "az" -> screen(area, Sensor.TYPE_ACCELEROMETER)[axis].toDouble()
            "gx", "gy", "gz" -> screen(area, Sensor.TYPE_GYROSCOPE)[axis].toDouble()
            "mx", "my", "mz" -> screen(area, Sensor.TYPE_MAGNETIC_FIELD)[axis].toDouble()
            // As an instrument held upright before you: nose up (its top coming towards you) and
            // right wing down are positive.
            "pitch" -> screen(area, Sensor.TYPE_ACCELEROMETER).let { (x, y, z) ->
                Math.toDegrees(atan2(-z.toDouble(), sqrt((x * x + y * y).toDouble())))
            }
            "roll" -> screen(area, Sensor.TYPE_ACCELEROMETER).let { (x, y, _) ->
                // Lying nearly flat there is nothing to tell a roll by, only noise.
                if (x * x + y * y < FLAT * FLAT) 0.0 else Math.toDegrees(atan2(-x.toDouble(), y.toDouble()))
            }
            "heading" -> heading(area)
            "light" -> values(area, Sensor.TYPE_LIGHT)[0].toDouble()
            "pressure" -> values(area, Sensor.TYPE_PRESSURE)[0].toDouble()
            "proximity" -> values(area, Sensor.TYPE_PROXIMITY)[0].toDouble()
            "humidity" -> values(area, Sensor.TYPE_RELATIVE_HUMIDITY)[0].toDouble()
            "temperature" -> values(area, Sensor.TYPE_AMBIENT_TEMPERATURE)[0].toDouble()
            "battery" -> battery()
            else -> 0.0
        }
    }

    /** Degrees from north of where the top of the screen points, held flat. */
    private fun heading(area: Int): Double {
        val gravity = values(area, Sensor.TYPE_ACCELEROMETER)
        val field = values(area, Sensor.TYPE_MAGNETIC_FIELD)
        val r = FloatArray(9)
        if (!SensorManager.getRotationMatrix(r, null, gravity, field)) return 0.0
        val top = ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, FloatArray(3))
        val east = r[0] * top[0] + r[1] * top[1]
        val north = r[3] * top[0] + r[4] * top[1]
        return (Math.toDegrees(atan2(east.toDouble(), north.toDouble())) + 360) % 360
    }

    private fun battery(): Double {
        val i = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 0.0
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (scale > 0) level * 100.0 / scale else 0.0
    }

    @Synchronized
    fun release(area: Int) {
        leases.remove(area)?.values?.forEach { it?.close() }
        // A value nobody is watching any more would be stale next time.
        val used = leases.values.flatMap { it.keys }.toSet()
        latest.keys.removeIf { it !in used }
    }

    private companion object {
        /** m/s2 of gravity across the screen, below which it counts as flat. */
        const val FLAT = 1.5f
    }
}
