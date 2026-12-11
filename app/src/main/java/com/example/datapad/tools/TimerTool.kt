package com.example.datapad.tools

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.util.Locale

/**
 * A countdown timer. The time left is the difference of two readings of the clock (so it is exact whatever the
 * redraws did, and it counts while the screen sleeps), and what is saved is when it ends, so it survives a
 * restart of the app. At zero it beeps and vibrates once a second for a minute, or until STOP.
 *
 * Set it with the arrows over hours, minutes and seconds, or add time with the chips. A device that sleeps
 * deeply may ring a little late: the beep starts the moment the app is running again.
 *
 * Publishes: left (seconds), running, done (1 while it is ringing).
 */
class TimerTool(ctx: ToolContext) : Tool(ctx) {

    private var setMs = 5 * 60_000L
    private var leftMs = setMs
    private var running = false
    private var endsAt = 0L
    private var done = false
    private var ringingUntil = 0L

    private val main = Handler(Looper.getMainLooper())
    private var scheduled = false
    private var tone: ToneGenerator? = null

    private val hits = ArrayList<Pair<RectF, String>>()
    private val big = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint()

    init {
        try {
            val o = JSONObject(ctx.config)
            setMs = o.optLong("set", setMs).coerceIn(0L, MAX_MS)
            leftMs = o.optLong("left", setMs).coerceIn(0L, MAX_MS)
            done = o.optBoolean("done", false)
            if (o.optBoolean("run", false)) {
                val remaining = o.optLong("end", 0L) - System.currentTimeMillis()
                running = true
                endsAt = SystemClock.elapsedRealtime() + remaining
            }
        } catch (_: Exception) {
        }
    }

    private fun remaining(): Long = when {
        running -> maxOf(0L, endsAt - SystemClock.elapsedRealtime())
        done -> 0L
        else -> leftMs
    }

    private fun save() {
        val o = JSONObject().put("set", setMs).put("left", leftMs).put("run", running).put("done", done)
        if (running) o.put("end", System.currentTimeMillis() + (endsAt - SystemClock.elapsedRealtime()))
        ctx.saveConfig(o.toString())
    }

    private fun publish() {
        ctx.publish("left", remaining() / 1000)
        ctx.publish("running", if (running) 1 else 0)
        ctx.publish("done", if (ringing()) 1 else 0)
    }

    private fun ringing() = done && SystemClock.elapsedRealtime() < ringingUntil

    // ------------------------------------------------------------- actions

    private fun start() {
        if (done) return
        if (leftMs <= 0L) leftMs = setMs
        if (leftMs <= 0L) return
        running = true
        endsAt = SystemClock.elapsedRealtime() + leftMs
        save()
        schedule()
        ctx.redraw(0)
    }

    private fun pause() {
        leftMs = remaining()
        running = false
        save()
        schedule()
        ctx.redraw(0)
    }

    private fun reset() {
        running = false
        done = false
        ringingUntil = 0L
        leftMs = setMs
        stopRinging()
        publish()
        save()
        schedule()
        ctx.redraw(0)
    }

    private fun add(delta: Long) {
        if (running || done) return
        setMs = (setMs + delta).coerceIn(0L, MAX_MS)
        leftMs = setMs
        save()
        ctx.redraw(0)
    }

    private fun finish() {
        running = false
        leftMs = 0L
        done = true
        ringingUntil = SystemClock.elapsedRealtime() + RING_MS
        save()
        beep()
    }

    // ---------------------------------------------------------------- ring

    private fun beep() {
        try {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_ALARM, 90)
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
        } catch (_: Exception) {
        }
        try {
            val v = ctx.app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (v?.hasVibrator() == true) v.vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun stopRinging() {
        try { tone?.stopTone() } catch (_: Exception) {}
        tone?.release()
        tone = null
    }

    // ------------------------------------------------------------- ticking

    private val tick = object : Runnable {
        override fun run() {
            scheduled = false
            if (running && SystemClock.elapsedRealtime() >= endsAt) finish()
            else if (ringing()) beep()
            publish()
            ctx.redraw(0)
            schedule()
        }
    }

    private fun schedule() {
        main.removeCallbacks(tick)
        scheduled = false
        if (state.run != Run.RUNNING || !(running || ringing())) return
        scheduled = true
        val rest = if (running) remaining() else 0L
        main.postDelayed(tick, if (running) (rest % 1000).let { if (it < 5) 1000L else it + 2 } else 1000L)
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run != Run.RUNNING) stopRinging()
        schedule()
        ctx.redraw(0)
    }

    override fun keepsRunningInPanel() = running || ringing()

    override fun onDestroy() {
        main.removeCallbacks(tick)
        stopRinging()
    }

    override fun iconLabel(): String? = when {
        done -> "TIME UP"
        running || leftMs != setMs -> TimeKit.clock(remaining())
        else -> TimeKit.clock(setMs)
    }

    // ---------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "toggle" to if (running) "PAUSE" else "START",
        "reset" to "RESET",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "toggle" -> if (running) pause() else start()
            "reset" -> reset()
        }
        return false
    }

    // --------------------------------------------------------------- touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return kind != TouchKind.DRAG_START
        val id = hits.firstOrNull { it.first.contains(x, y) }?.second ?: return false
        when {
            id == "toggle" -> if (ringing() || done) reset() else if (running) pause() else start()
            id == "reset" -> reset()
            id.startsWith("+") -> add(id.drop(1).toLong())
            id.startsWith("-") -> add(-id.drop(1).toLong())
            id == "clear" -> { if (!running && !done) { setMs = 0L; leftMs = 0L; save(); ctx.redraw(0) } }
        }
        return true
    }

    // ---------------------------------------------------------------- draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if ((running || ringing()) && !scheduled) schedule()
        hits.clear()
        val pad = s.text.textSize * 0.5f
        val room = r.width() - 2 * pad
        var y = r.top + pad - s.dim.ascent()
        c.drawText("TIMER", r.left + pad, y, s.dim)
        val st = when {
            ringing() -> "TIME UP"
            done -> "FINISHED"
            running -> "RUNNING"
            leftMs != setMs -> "PAUSED"
            else -> "SET"
        }
        c.drawText(st, r.right - pad - s.dim.measureText(st), y, s.dim)
        y += s.dim.descent() + pad * 0.5f

        val bh = s.text.fontSpacing * 1.9f
        val setting = !running && !done && leftMs == setMs
        val withChips = setting && r.height() > bh * 6
        val bottom = r.bottom - pad - bh // the main buttons' top
        val chipsTop = if (withChips) bottom - pad - bh else bottom

        // The time, as big as the room between the header and the buttons allows.
        val avail = chipsTop - pad - y
        val bigH = minOf(avail * 0.6f, r.height() * 0.3f, s.big.textSize * 2.2f)
        val arrowRoom = if (setting) bigH * 0.45f else 0f
        val bp = TimeKit.bigFor(s, "00:00:00", room, bigH, big)
        val ms = remaining()
        val h = ms / 3_600_000
        val m = ms / 60_000 % 60
        val sec = ms / 1000 % 60
        val txt = String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
        val tw = bp.measureText(txt)
        val x0 = r.centerX() - tw / 2
        val top = y + arrowRoom
        val base = top - bp.ascent()
        c.drawText(txt, x0, base, bp)
        val bottomOfText = base + bp.descent()
        if (setting) {
            val two = bp.measureText("00")
            val colon = bp.measureText(":")
            val k = maxOf(4f, bigH * 0.12f)
            val groups = listOf(3_600_000L, 60_000L, 1000L)
            for ((i, step) in groups.withIndex()) {
                val gx = x0 + i * (two + colon)
                TimeKit.arrow(c, gx + two / 2, top - arrowRoom * 0.45f, k, up = true, s = s)
                TimeKit.arrow(c, gx + two / 2, bottomOfText + arrowRoom * 0.45f, k, up = false, s = s)
                hits += RectF(gx, y - pad, gx + two, base) to "+$step"
                hits += RectF(gx, base, gx + two, bottomOfText + arrowRoom + pad) to "-$step"
            }
        }
        // A thin bar of what is left.
        val frac = if (setMs > 0) (ms.toFloat() / setMs).coerceIn(0f, 1f) else 0f
        val barTop = bottomOfText + arrowRoom + pad * 0.6f
        if (barTop + pad * 0.7f < chipsTop && !setting) {
            val b = RectF(r.left + pad, barTop, r.right - pad, barTop + pad * 0.6f)
            c.drawRect(b, s.line)
            bar.set(s.fill)
            c.drawRect(b.left, b.top, b.left + b.width() * frac, b.bottom, bar)
        }

        if (r.bottom - y < bh * 1.5f) { // too small for buttons: the time is the button
            hits += RectF(r) to "toggle"
            return
        }
        if (withChips) {
            val chips = listOf("+10000" to "+10S", "+60000" to "+1M", "+300000" to "+5M", "+600000" to "+10M", "clear" to "CLEAR")
            val w = (room - pad * (chips.size - 1)) / chips.size
            for ((i, p) in chips.withIndex()) {
                val b = RectF(r.left + pad + i * (w + pad), chipsTop, r.left + pad + i * (w + pad) + w, chipsTop + bh)
                TimeKit.button(c, b, p.second, s)
                hits += b to p.first
            }
        }
        val bw = (room - pad) / 2
        val go = RectF(r.left + pad, bottom, r.left + pad + bw, bottom + bh)
        val rs = RectF(go.right + pad, bottom, r.right - pad, bottom + bh)
        TimeKit.button(c, go, if (done) "STOP" else if (running) "PAUSE" else "START", s, lit = running || ringing())
        TimeKit.button(c, rs, "RESET", s)
        hits += go to "toggle"
        hits += rs to "reset"
    }

    private companion object {
        const val MAX_MS = 99 * 3_600_000L + 59 * 60_000L + 59_000L
        const val RING_MS = 60_000L
    }
}
