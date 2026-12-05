package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorManager
import com.example.datapad.sensors.SensorHub
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale

/**
 * Sensor telemetry: every sensor the device declares, with its maker, power
 * draw and fastest rate, and live readings for the main sensor of each type
 * while RUNNING (5 Hz, through the shared [SensorHub], so an area already
 * holding a sensor costs nothing extra). Drag scrolls.
 *
 * One-shot sensors (significant motion) cannot be listened to and only show
 * their details; sensors behind a permission (steps, heart rate) show "-".
 *
 * Publishes: count.
 */
class SensorsTool(ctx: ToolContext) : Tool(ctx) {

    private val sm = ctx.app.getSystemService(SensorManager::class.java)
    private val sensors: List<Sensor> =
        sm?.getSensorList(Sensor.TYPE_ALL).orEmpty().sortedWith(compareBy({ it.type }, { it.name }))

    /** The default sensor of each type: the one the hub listens to, and whose reading is shown. */
    private val defaults: Set<Sensor> = sensors.filter { sm?.getDefaultSensor(it.type) == it }.toSet()
    private val leases = ArrayList<AutoCloseable>()

    /** Latest values by sensor type (the default sensor of that type). Written on the sensor thread. */
    private val values = java.util.concurrent.ConcurrentHashMap<Int, FloatArray>()

    private var scroll = 0
    private var dragY = 0f
    private var dragScroll = 0
    private var rowH = 1f
    private val small = Paint()
    private var smallSrc: Paint? = null

    init {
        ctx.publish("count", sensors.size)
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING && leases.isEmpty()) {
            for (type in sensors.map { it.type }.distinct()) {
                if (ctx.sensors.reportingMode(type) == Sensor.REPORTING_MODE_ONE_SHOT) continue
                ctx.sensors.acquire(type, SensorHub.RATE_SLOW_US) { e ->
                    values[type] = e.values.copyOf(minOf(e.values.size, 4))
                    ctx.redraw(200)
                }?.let { leases += it }
            }
        } else if (new.run != Run.RUNNING) {
            leases.forEach { it.close() }
            leases.clear()
        }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.DRAG_START -> { dragY = y; dragScroll = scroll }
            TouchKind.DRAG -> scroll = (dragScroll - ((y - dragY) / rowH).toInt()).coerceAtLeast(0)
            else -> Unit
        }
        ctx.redraw()
        return true
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (smallSrc !== s.dim) {
            smallSrc = s.dim
            small.set(s.dim)
            small.textSize = s.dim.textSize * 0.85f
        }
        val pad = s.text.textSize * 0.5f
        var y = r.top + pad - s.dim.ascent()
        c.drawText("SENSORS  ${sensors.size}", r.left + pad, y, s.dim)
        y += s.dim.descent() + pad * 0.5f
        if (sensors.isEmpty()) {
            c.drawText("NO SENSORS", r.left + pad, y - s.text.ascent(), s.text)
            return
        }
        val twoLines = r.height() > s.text.fontSpacing * 7
        rowH = s.text.fontSpacing + (if (twoLines) small.fontSpacing else 0f) + pad * 0.3f
        val fit = ((r.bottom - y) / rowH).toInt().coerceAtLeast(1)
        scroll = scroll.coerceIn(0, maxOf(0, sensors.size - fit))
        val running = state.run == Run.RUNNING
        for (i in scroll until minOf(sensors.size, scroll + fit)) {
            val sn = sensors[i]
            val isMain = sn in defaults
            val base = y - s.text.ascent()
            val name = typeName(sn)
            val v = if (isMain && running) values[sn.type] else null
            val reading = when {
                sn.reportingMode == Sensor.REPORTING_MODE_ONE_SHOT -> "ONE-SHOT"
                !isMain -> "ALT"
                !running -> ""
                v == null -> "-"
                else -> format(sn.type, v)
            }
            val rw = s.text.measureText(reading)
            var shown = name
            while (shown.length > 1 && s.text.measureText(shown) > r.width() - 3 * pad - rw) shown = shown.dropLast(1)
            c.drawText(shown, r.left + pad, base, if (isMain) s.text else s.dim)
            c.drawText(reading, r.right - pad - rw, base, s.text)
            if (twoLines) {
                var sub = String.format(
                    Locale.US, "%s  %s  %.2f MA%s", sn.name, sn.vendor, sn.power,
                    if (sn.minDelay > 0) String.format(Locale.US, "  %d HZ", 1_000_000 / sn.minDelay) else "",
                ).uppercase(Locale.US)
                while (sub.length > 1 && small.measureText(sub) > r.width() - 2 * pad) sub = sub.dropLast(1)
                c.drawText(sub, r.left + pad, base + s.text.descent() - small.ascent(), small)
            }
            y += rowH
        }
        if (sensors.size > fit) {
            val top = r.top + pad + s.dim.fontSpacing
            val h = r.bottom - pad - top
            val x = r.right - pad * 0.4f
            c.drawLine(x, top + h * scroll / sensors.size, x, top + h * minOf(sensors.size, scroll + fit) / sensors.size, s.text)
        }
    }

    override fun onDestroy() {
        leases.forEach { it.close() }
        leases.clear()
    }

    companion object {
        /** "android.sensor.linear_acceleration" -> "LINEAR ACCELERATION"; vendor types keep their own name. */
        fun typeName(sn: Sensor): String {
            val t = sn.stringType
            return if (t.startsWith("android.sensor.")) t.removePrefix("android.sensor.").replace('_', ' ').uppercase(Locale.US)
            else sn.name.uppercase(Locale.US)
        }

        /** A reading with its unit, as many axes as the type has. */
        fun format(type: Int, v: FloatArray): String {
            fun n(k: Int, f: String) = String.format(Locale.US, f, v.getOrElse(k) { Float.NaN })
            return when (type) {
                Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION ->
                    "${n(0, "%.2f")} ${n(1, "%.2f")} ${n(2, "%.2f")} M/S²"
                Sensor.TYPE_GYROSCOPE -> "${n(0, "%.2f")} ${n(1, "%.2f")} ${n(2, "%.2f")} RAD/S"
                Sensor.TYPE_MAGNETIC_FIELD -> "${n(0, "%.0f")} ${n(1, "%.0f")} ${n(2, "%.0f")} µT"
                Sensor.TYPE_LIGHT -> "${n(0, "%.0f")} LX"
                Sensor.TYPE_PRESSURE -> "${n(0, "%.1f")} HPA"
                Sensor.TYPE_PROXIMITY -> "${n(0, "%.1f")} CM"
                Sensor.TYPE_AMBIENT_TEMPERATURE -> "${n(0, "%.1f")} °C"
                Sensor.TYPE_RELATIVE_HUMIDITY -> "${n(0, "%.0f")} %"
                Sensor.TYPE_STEP_COUNTER -> "${n(0, "%.0f")} STEPS"
                Sensor.TYPE_HEART_RATE -> "${n(0, "%.0f")} BPM"
                Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR ->
                    "${n(0, "%.2f")} ${n(1, "%.2f")} ${n(2, "%.2f")}"
                else -> v.take(3).joinToString(" ") { String.format(Locale.US, "%.2f", it) }
            }
        }
    }
}
