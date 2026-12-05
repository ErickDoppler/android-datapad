package com.example.datapad.tools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.RectF
import android.os.BatteryManager
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import java.util.Locale

/**
 * Battery gauge (text). A timer tool that needs no timer: Android broadcasts
 * the battery state whenever it changes, so the tool sleeps between updates and
 * listens only while RUNNING.
 *
 * Publishes: level (%), charging (bool), plug ("ac"/"usb"/"wireless"/"none"),
 * tempC, volts.
 */
class BatteryTool(ctx: ToolContext) : Tool(ctx) {

    private class Reading(val level: Int, val plug: String, val charging: Boolean, val tempC: Float, val volts: Float)

    @Volatile
    private var reading: Reading? = null
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = take(i)
    }

    override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run && !registered) {
            registered = true
            ctx.app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { take(it) }
        } else if (!run && registered) {
            registered = false
            ctx.app.unregisterReceiver(receiver)
        }
    }

    private fun take(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plug = when (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            0 -> "none"
            else -> "other"
        }
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val r = Reading(
            level = if (level < 0) -1 else level * 100 / scale,
            plug = plug,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            tempC = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f,
            volts = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1000f,
        )
        reading = r
        ctx.publish("level", r.level)
        ctx.publish("charging", r.charging)
        ctx.publish("plug", r.plug)
        ctx.publish("tempC", r.tempC)
        ctx.publish("volts", r.volts)
        ctx.redraw(0)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        var y = r.top + pad - s.big.ascent()
        val b = reading
        if (b == null || b.level < 0) {
            c.drawText("BATTERY", x, y, s.dim)
            c.drawText("NO READING", x, y + s.text.textSize * 1.4f, s.dim)
            return
        }
        c.drawText(String.format(Locale.US, "%d%%", b.level), x, y, s.big)
        y += s.big.descent() - s.text.ascent()
        c.drawText(if (b.charging) "CHARGING ${b.plug.uppercase(Locale.US)}" else "ON BATTERY", x, y, s.text)
        y += s.text.textSize * 1.3f
        c.drawText(String.format(Locale.US, "%.1f°C  %.2fV", b.tempC, b.volts), x, y, s.dim)

        // A bar along the bottom of the area.
        val barH = s.text.textSize * 0.6f
        val top = r.bottom - pad - barH
        if (top > y + pad) {
            c.drawRect(r.left + pad, top, r.right - pad, top + barH, s.line)
            val w = (r.width() - 2 * pad) * b.level / 100f
            c.drawRect(r.left + pad, top, r.left + pad + w, top + barH, s.fill)
        }
    }

    override fun onDestroy() {
        if (registered) ctx.app.unregisterReceiver(receiver)
        registered = false
    }
}
