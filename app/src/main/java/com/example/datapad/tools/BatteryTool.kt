package com.example.datapad.tools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.BatteryManager
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale

/**
 * Battery gauge. A timer tool that needs no timer: Android broadcasts the
 * battery state whenever it changes, so the tool sleeps between updates and
 * listens only while RUNNING. The graph is kept continuous by repeating the
 * last level once a minute.
 *
 * Publishes: level (%), charging (bool), plug ("ac"/"usb"/"wireless"/"none"),
 * tempC, volts.
 */
class BatteryTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "BATTERY"
    override val unit = "%"
    override val sampleMs = 60_000L
    override val graphMin = 0f
    override val graphMax = 100f
    override val repeatLast = true

    @Volatile
    private var level = -1
    @Volatile
    private var charging = false
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = take(i)
    }

    override fun onRun(run: Boolean) {
        if (run && !registered) {
            registered = true
            ctx.app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { take(it) }
        } else if (!run && registered) {
            registered = false
            ctx.app.unregisterReceiver(receiver)
        }
    }

    private fun take(i: Intent) {
        val raw = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (raw < 0) {
            showStatus("NO READING")
            return
        }
        val plug = when (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            0 -> "none"
            else -> "other"
        }
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val lvl = raw * 100 / scale
        val chg = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val tempC = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val volts = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1000f
        level = lvl
        charging = chg

        ctx.publish("level", lvl)
        ctx.publish("charging", chg)
        ctx.publish("plug", plug)
        ctx.publish("tempC", tempC)
        ctx.publish("volts", volts)
        report(
            lvl.toFloat(), lvl.toString(),
            listOf(
                if (chg) "CHARGING ${plug.uppercase(Locale.US)}" else "ON BATTERY",
                String.format(Locale.US, "%.1f°C  %.2fV", tempC, volts),
            ),
        )
    }

    private val bolt = Path()
    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // A battery lying on its side, filled to the level, a bolt when charging.
        val w = box.width()
        val body = RectF(box.left + w * 0.04f, box.top + w * 0.25f, box.right - w * 0.12f, box.bottom - w * 0.25f)
        c.drawRect(body, stroke)
        c.drawRect(body.right, body.centerY() - w * 0.09f, box.right - w * 0.04f, body.centerY() + w * 0.09f, s.fill)
        val lvl = level
        if (lvl < 0 || status != null) return
        val inset = stroke.strokeWidth * 2
        val inner = RectF(body.left + inset, body.top + inset, body.right - inset, body.bottom - inset)
        c.drawRect(inner.left, inner.top, inner.left + inner.width() * lvl / 100f, inner.bottom, s.fill)
        if (charging) {
            val cx = body.centerX()
            val cy = body.centerY()
            val h = body.height() * 0.38f
            bolt.reset()
            bolt.moveTo(cx + h * 0.25f, cy - h)
            bolt.lineTo(cx - h * 0.35f, cy + h * 0.1f)
            bolt.lineTo(cx + h * 0.05f, cy + h * 0.1f)
            bolt.lineTo(cx - h * 0.25f, cy + h)
            bolt.lineTo(cx + h * 0.35f, cy - h * 0.1f)
            bolt.lineTo(cx - h * 0.05f, cy - h * 0.1f)
            bolt.close()
            c.drawPath(bolt, black)
            c.drawPath(bolt, stroke)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (registered) ctx.app.unregisterReceiver(receiver)
        registered = false
    }
}
