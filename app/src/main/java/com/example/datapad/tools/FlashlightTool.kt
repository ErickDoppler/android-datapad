package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.datapad.flash.FlashMode
import com.example.datapad.flash.FlashPattern
import com.example.datapad.flash.Torch
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.TextFit
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.locks.LockSupport

/**
 * The flashlight. A tap lights the LED or darkens it; two quick taps start SOS. The mode (plain, an irritating
 * blink, strobe with its own pulse and pause, SOS, a camera buster, 50 Hz, 60 Hz) and the strobe's timing are
 * in the area's menu. It is an icon in a small area; a tap works on the icon without opening anything.
 *
 * The LED is driven through the camera service, which takes a few milliseconds a switch, so the fast modes
 * run as fast as this phone's LED goes and the tool shows the rate it actually reached.
 *
 * Publishes: on (0/1), mode, hz (switches a second reached, while blinking). Commands: "on", "off", "toggle".
 */
class FlashlightTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val torch = Torch(ctx.app) { main.post { lost() } }

    private var mode = FlashMode.PLAIN
    private var pulseMs = FlashPattern.DEFAULT_PULSE_MS
    private var pauseMs = FlashPattern.DEFAULT_PAUSE_MS

    @Volatile private var on = false
    @Volatile private var sosOverride = false
    @Volatile private var reached = 0
    @Volatile private var lit = false
    private var thread: Thread? = null
    private var lastTap = 0L
    private var note: String? = null
    private var noteUntil = 0L

    init {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        mode = FlashMode.of(o.optString("mode", null))
        pulseMs = o.optInt("pulse", pulseMs).coerceIn(5, 10_000)
        pauseMs = o.optInt("pause", pauseMs).coerceIn(5, 60_000)
    }

    private fun save() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("mode", mode.id); o.put("pulse", pulseMs); o.put("pause", pauseMs)
        ctx.saveConfig(o.toString())
    }

    private val shown: FlashMode get() = if (sosOverride) FlashMode.SOS else mode

    // ------------------------------------------------------------- lifecycle

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.HALTED) {
            stop()
            torch.close()
        } else if (old.run == Run.HALTED) {
            torch.watch()
        }
    }

    override fun keepsRunningInPanel() = on

    override fun onDestroy() {
        stop()
        torch.close()
    }

    private fun lost() {
        if (!on) return
        stop()
        say("THE CAMERA TOOK THE LED")
    }

    // --------------------------------------------------------------- driving

    private fun start() {
        if (!torch.available) { say("NO FLASH"); return }
        stop(keepSos = true)
        on = true
        ctx.publish("on", 1)
        ctx.publish("mode", shown.id)
        if (shown == FlashMode.PLAIN) {
            if (!torch.set(true)) { on = false; say("THE CAMERA IS BUSY"); return }
            lit = true
        } else {
            val pattern = FlashPattern(shown, pulseMs, pauseMs)
            val t = Thread({ blink(pattern) }, "datapad-flash")
            thread = t
            t.start()
        }
        ctx.redraw(0)
    }

    private fun stop(keepSos: Boolean = false) {
        val t = thread
        thread = null
        on = false
        if (!keepSos) sosOverride = false
        t?.interrupt()
        try { t?.join(300) } catch (_: InterruptedException) { }
        if (lit || t != null) torch.set(false)
        lit = false
        reached = 0
        ctx.publish("on", 0)
        ctx.redraw(0)
    }

    /** Runs on its own thread: each step lights or darkens the LED and then waits out its time. */
    private fun blink(pattern: FlashPattern) {
        var deadline = System.nanoTime()
        var windowStart = deadline
        var switches = 0
        while (!Thread.currentThread().isInterrupted && thread === Thread.currentThread()) {
            val step = pattern.next()
            if (!torch.set(step.on)) {
                main.post { lost() }
                return
            }
            lit = step.on
            switches++
            deadline += step.micros * 1000L
            val now = System.nanoTime()
            if (deadline < now) deadline = now // the LED cannot go that fast: do not queue up the lateness
            while (true) {
                val left = deadline - System.nanoTime()
                if (left <= 0 || Thread.currentThread().isInterrupted) break
                LockSupport.parkNanos(left)
            }
            if (System.nanoTime() - windowStart >= 1_000_000_000L) {
                reached = switches
                switches = 0
                windowStart = System.nanoTime()
                android.util.Log.i("datapad.flash", "mode ${shown.id}: $reached switches in the last second")
                ctx.publish("hz", reached)
                ctx.redraw(0)
            }
        }
    }

    private fun toggle() {
        if (on) stop() else start()
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        main.post {
            when (name) {
                "on" -> if (!on) start()
                "off" -> if (on) stop()
                "toggle" -> toggle()
            }
        }
    }

    // ----------------------------------------------------------------- touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        if (state.run == Run.HALTED) return true
        val now = SystemClock.uptimeMillis()
        if (now - lastTap < DOUBLE_MS) {
            lastTap = 0
            sosOverride = true
            start()
            say("SOS")
        } else {
            lastTap = now
            toggle()
        }
        return true
    }

    // ------------------------------------------------------------------ menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "toggle" to if (on) "TURN OFF" else "TURN ON",
        "mode" to "MODE: ${mode.label} > ${FlashMode.values()[(mode.ordinal + 1) % FlashMode.values().size].label}",
        "pulse" to "STROBE PULSE: ${secs(pulseMs)}",
        "pause" to "STROBE PAUSE: ${secs(pauseMs)}",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "toggle" -> { toggle(); return false }
            "mode" -> {
                mode = FlashMode.values()[(mode.ordinal + 1) % FlashMode.values().size]
                save()
                if (on && !sosOverride) start()
            }
            "pulse" -> { pulseMs = next(FlashPattern.PULSES, pulseMs); save(); if (on && shown == FlashMode.STROBE) start() }
            "pause" -> { pauseMs = next(FlashPattern.PAUSES, pauseMs); save(); if (on && shown == FlashMode.STROBE) start() }
        }
        ctx.redraw(0)
        return true
    }

    private fun next(steps: IntArray, v: Int): Int = steps.firstOrNull { it > v } ?: steps[0]

    private fun secs(ms: Int): String = String.format(Locale.US, "%.2f", ms / 1000f).trimEnd('0').trimEnd('.') + " S"

    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + 2500
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------ draw

    override fun iconLabel(): String? = if (!torch.available) "NO FLASH" else if (on) shown.label else "OFF"

    override fun drawAsIcon(c: Canvas, r: RectF, s: ToolStyle): Boolean {
        if (!on) return false
        // Lit: the standard icon with the beam filled, dimmed while the LED is dark in a blink.
        com.example.datapad.ui.ToolIcons.draw(c, com.example.datapad.tool.ToolIcon.FLASHLIGHT, r, s, iconLabel())
        val k = minOf(r.width(), r.height()) * 0.38f
        beam.set(s.fill)
        beam.style = Paint.Style.FILL
        beam.alpha = if (lit || shown == FlashMode.PLAIN) 200 else 60
        val cx = r.centerX()
        val cy = r.centerY() - k * 0.12f
        c.drawCircle(cx, cy - k * 0.72f, k * 0.28f, beam)
        return true
    }

    private val beam = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        val room = r.width() - 2 * pad
        var y = r.top + pad - s.dim.ascent()
        TextFit.draw(c, "FLASHLIGHT", x, y, room, s.dim)
        // The disc is the LED: filled while lit.
        val d = minOf(r.width() - 2 * pad, r.height() - 6 * s.text.fontSpacing).coerceAtLeast(0f)
        if (d > s.text.textSize * 2) {
            val cx = r.centerX()
            val cy = r.top + pad + s.dim.fontSpacing + (r.height() - 6 * s.text.fontSpacing - s.dim.fontSpacing) / 2 + s.text.fontSpacing * 0.5f
            ring.set(s.text); ring.style = Paint.Style.STROKE; ring.strokeWidth = maxOf(2f, s.text.textSize * 0.12f)
            c.drawCircle(cx, cy, d / 2.2f, ring)
            if (on) {
                beam.set(s.fill); beam.style = Paint.Style.FILL
                beam.alpha = if (lit || shown == FlashMode.PLAIN) 255 else 50
                c.drawCircle(cx, cy, d / 2.2f - ring.strokeWidth, beam)
            }
        }
        y = r.bottom - pad - s.text.fontSpacing * 3 - s.text.descent()
        val n = note?.takeIf { SystemClock.uptimeMillis() < noteUntil }
        TextFit.draw(c, n ?: if (!torch.available) "NO FLASH ON THIS DEVICE" else if (on) "ON  ${shown.label}" else "OFF  TAP TO LIGHT", x, y, room, s.text)
        y += s.text.fontSpacing
        val detail = when (shown) {
            FlashMode.STROBE -> "PULSE ${secs(pulseMs)}  PAUSE ${secs(pauseMs)}"
            FlashMode.HZ50, FlashMode.HZ60 -> if (on && reached > 0) "LED REACHES ${reached} OF ${if (shown == FlashMode.HZ50) 100 else 120} SWITCHES/S" else "MENU: MODE"
            FlashMode.IRRITATING, FlashMode.BUSTER -> if (on && reached > 0) "${reached} SWITCHES/S" else "MENU: MODE"
            else -> "TWO TAPS: SOS  MENU: MODE"
        }
        TextFit.draw(c, detail, x, y, room, s.dim)
        y += s.text.fontSpacing
        if (shown == FlashMode.IRRITATING || shown == FlashMode.STROBE || shown == FlashMode.BUSTER || shown.id.startsWith("hz")) {
            TextFit.draw(c, "FLASHING CAN TRIGGER SEIZURES", x, y, room, s.dim)
        }
    }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG)

    companion object {
        private const val DOUBLE_MS = 350L
    }
}
