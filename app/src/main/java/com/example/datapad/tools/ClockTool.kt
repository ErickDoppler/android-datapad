package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A clock with several faces, chosen with FACE in the menu:
 *
 *  - DIGITAL: the time as large as the area allows, the date under it.
 *  - ANALOG: a dial with hour, minute and second hands.
 *  - BINARY: each digit as a column of bits (binary-coded decimal).
 *  - WORDS: "IT IS TWENTY FIVE PAST TEN", to the nearest five minutes.
 *  - UTC: local time with UTC, the day of the year and the ISO week.
 *
 * 12H / 24H and SECONDS apply to every face that shows them. The clock ticks
 * on the second boundary while running; it reads the system clock and zone at
 * every draw, so a zone change shows at once.
 *
 * Publishes: time ("HH:MM:SS", 24 h).
 */
class ClockTool(ctx: ToolContext) : Tool(ctx) {

    enum class Face(val id: String, val label: String) {
        DIGITAL("digital", "DIGITAL"), ANALOG("analog", "ANALOG"), BINARY("binary", "BINARY"),
        WORDS("words", "WORDS"), UTC("utc", "UTC");

        companion object {
            fun of(id: String?) = values().firstOrNull { it.id == id } ?: DIGITAL
        }
    }

    private var face = Face.DIGITAL
    private var h12 = false
    private var seconds = true

    private val main = Handler(Looper.getMainLooper())
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val cal = Calendar.getInstance()
            ctx.publish("time", String.format(Locale.US, "%02d:%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND)))
            ctx.redraw(0)
            // Next whole second, so the display changes with the real second.
            main.postDelayed(this, 1000 - now % 1000 + 5)
        }
    }

    init {
        try {
            val o = JSONObject(ctx.config)
            face = Face.of(o.optString("face"))
            h12 = o.optBoolean("h12", false)
            seconds = o.optBoolean("sec", true)
        } catch (_: Exception) {
        }
    }

    override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run == running) return
        running = run
        main.removeCallbacks(tick)
        if (run) main.post(tick)
    }

    override fun menuItems() = listOf(
        "face" to "FACE: ${face.label}",
        "h12" to if (h12) "12H CLOCK" else "24H CLOCK",
        "sec" to if (seconds) "SECONDS: ON" else "SECONDS: OFF",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "face" -> face = Face.values()[(face.ordinal + 1) % Face.values().size]
            "h12" -> h12 = !h12
            "sec" -> seconds = !seconds
            else -> return false
        }
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("face", face.id); o.put("h12", h12); o.put("sec", seconds)
        ctx.saveConfig(o.toString())
        ctx.redraw(0)
        return true
    }

    // ---------------------------------------------------------------- drawing

    private val fit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fitDim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val cal = Calendar.getInstance()
        stroke.color = s.fill.color
        fit.set(s.text)
        when (face) {
            Face.DIGITAL -> digital(c, r, s, cal)
            Face.ANALOG -> analog(c, r, s, cal)
            Face.BINARY -> binary(c, r, s, cal)
            Face.WORDS -> words(c, r, s, cal)
            Face.UTC -> utc(c, r, s, cal)
        }
    }

    private fun hm(cal: Calendar): String {
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return String.format(Locale.US, if (h12) "%d:%02d" else "%02d:%02d",
            if (h12) ClockFaces.twelve(h) else h, cal.get(Calendar.MINUTE))
    }

    private fun ampm(cal: Calendar) = if (cal.get(Calendar.HOUR_OF_DAY) < 12) "AM" else "PM"

    private fun date(cal: Calendar): String = String.format(Locale.US, "%s %02d %s %d",
        DAYS[cal.get(Calendar.DAY_OF_WEEK) - 1], cal.get(Calendar.DAY_OF_MONTH),
        MONTHS[cal.get(Calendar.MONTH)], cal.get(Calendar.YEAR))

    /** Sets [fit]'s size so [text] fills [w] x [h] at most, never smaller than the area's text. */
    private fun fitText(text: String, w: Float, h: Float, s: ToolStyle) {
        fit.textSize = 100f
        val tw = fit.measureText(text)
        val size = min(100f * w / max(tw, 1f), h / 1.15f)
        fit.textSize = max(size, s.text.textSize)
    }

    private fun drawCentred(c: Canvas, text: String, cx: Float, baseline: Float, p: Paint) =
        c.drawText(text, cx - p.measureText(text) / 2, baseline, p)

    private fun digital(c: Canvas, r: RectF, s: ToolStyle, cal: Calendar) {
        val pad = s.text.textSize * 0.5f
        val main = hm(cal)
        val small = buildString {
            if (seconds) append(String.format(Locale.US, ":%02d", cal.get(Calendar.SECOND)))
            if (h12) append(" " + ampm(cal))
        }
        val dateLine = date(cal)
        val dateH = s.text.fontSpacing
        // The big digits take what is left after the date; the suffix is a third of their size.
        val w = r.width() - 2 * pad
        val h = r.height() - 2 * pad - dateH * 1.4f
        fit.textSize = 100f
        val unit = fit.measureText(main) + fit.measureText(small) / 3f
        val size = max(min(100f * w / max(unit, 1f), h / 1.15f), s.text.textSize)
        fit.textSize = size
        val mainW = fit.measureText(main)
        val sub = fitDim.also { it.set(fit); it.textSize = size / 3f }
        val total = mainW + sub.measureText(small)
        val blockH = -fit.ascent() + dateH * 1.4f
        val top = r.top + (r.height() - blockH) / 2
        val base = top - fit.ascent()
        val x = r.centerX() - total / 2
        c.drawText(main, x, base, fit)
        if (small.isNotEmpty()) c.drawText(small, x + mainW, base, sub)
        drawCentred(c, dateLine, r.centerX(), base + fit.descent() + dateH, s.dim)
    }

    private fun analog(c: Canvas, r: RectF, s: ToolStyle, cal: Calendar) {
        val pad = s.text.textSize * 0.5f
        val dateRoom = s.text.fontSpacing * 1.3f
        val showDate = r.height() > r.width() * 0.9f + dateRoom
        val side = min(r.width(), r.height() - (if (showDate) dateRoom else 0f)) - 2 * pad
        if (side < s.text.textSize * 3) return digital(c, r, s, cal)
        val cx = r.centerX()
        val cy = r.top + pad + side / 2 + (r.height() - 2 * pad - side - (if (showDate) dateRoom else 0f)).coerceAtLeast(0f) / 2
        val rad = side / 2
        val w = max(2f, rad * 0.025f)
        stroke.strokeWidth = w
        c.drawCircle(cx, cy, rad, s.line)
        for (k in 0 until 60) {
            val a = Math.toRadians(k * 6.0 - 90)
            val len = if (k % 15 == 0) 0.14f else if (k % 5 == 0) 0.08f else 0.03f
            val ux = cos(a).toFloat()
            val uy = sin(a).toFloat()
            c.drawLine(cx + ux * rad * (1 - len), cy + uy * rad * (1 - len), cx + ux * rad * 0.98f, cy + uy * rad * 0.98f,
                if (k % 5 == 0) stroke else s.line)
        }
        fit.textSize = max(s.dim.textSize, rad * 0.16f)
        for (k in 1..12) {
            val a = Math.toRadians(k * 30.0 - 90)
            val n = k.toString()
            val lr = rad * 0.74f
            val tx = cx + cos(a).toFloat() * lr
            val ty = cy + sin(a).toFloat() * lr
            val p = if (k % 3 == 0) fit else fitDim.also { it.set(s.dim); it.textSize = fit.textSize * 0.8f }
            c.drawText(n, tx - p.measureText(n) / 2, ty - (p.ascent() + p.descent()) / 2, p)
        }
        val sec = cal.get(Calendar.SECOND)
        val min = cal.get(Calendar.MINUTE) + sec / 60f
        val hr = cal.get(Calendar.HOUR) + min / 60f
        stroke.color = s.needle.color // the hands read apart from the dial
        hand(c, cx, cy, hr * 30f, rad * 0.5f, w * 2.6f)
        hand(c, cx, cy, min * 6f, rad * 0.78f, w * 1.7f)
        if (seconds) {
            stroke.strokeWidth = w * 0.8f
            val a = Math.toRadians(sec * 6.0 - 90)
            c.drawLine(cx - cos(a).toFloat() * rad * 0.15f, cy - sin(a).toFloat() * rad * 0.15f,
                cx + cos(a).toFloat() * rad * 0.9f, cy + sin(a).toFloat() * rad * 0.9f, stroke)
        }
        stroke.color = s.fill.color
        c.drawCircle(cx, cy, w * 2.2f, s.needle)
        if (showDate) drawCentred(c, date(cal), cx, cy + rad + pad - s.dim.ascent(), s.dim)
    }

    private fun hand(c: Canvas, cx: Float, cy: Float, deg: Float, len: Float, width: Float) {
        stroke.strokeWidth = width
        val a = Math.toRadians(deg - 90.0)
        c.drawLine(cx, cy, cx + cos(a).toFloat() * len, cy + sin(a).toFloat() * len, stroke)
    }

    /** Binary-coded decimal: a column per digit, the bits 8 4 2 1 from the top. */
    private fun binary(c: Canvas, r: RectF, s: ToolStyle, cal: Calendar) {
        val pad = s.text.textSize * 0.5f
        val h = cal.get(Calendar.HOUR_OF_DAY).let { if (h12) ClockFaces.twelve(it) else it }
        val digits = ClockFaces.bcd(h, cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND))
        val cols = if (seconds) 6 else 4
        val labelH = s.text.fontSpacing * 2.4f
        val cell = min((r.width() - 2 * pad) / (cols + (cols / 2 - 1) * 0.5f), (r.height() - 2 * pad - labelH) / 4f)
        if (cell < s.text.textSize) return digital(c, r, s, cal)
        val gridW = cell * (cols + (cols / 2 - 1) * 0.5f)
        val left = r.centerX() - gridW / 2
        val top = r.top + (r.height() - cell * 4 - labelH) / 2
        val dot = cell * 0.36f
        stroke.strokeWidth = max(2f, cell * 0.05f)
        for (k in 0 until cols) {
            val x = left + cell * (k + (k / 2) * 0.5f) + cell / 2
            // Bits a digit can never use (the tens of hours past 2, ...) are not drawn.
            val maxBits = when (k) { 0 -> 2; 2, 4 -> 3; else -> 4 }
            for (b in 0 until 4) {
                val bit = 3 - b
                if (bit >= maxBits) continue
                val y = top + cell * b + cell / 2
                if ((digits[k] shr bit) and 1 == 1) c.drawCircle(x, y, dot, s.fill)
                else c.drawCircle(x, y, dot, s.line)
            }
            drawCentred(c, digits[k].toString(), x, top + cell * 4 + pad - s.text.ascent(), s.text)
        }
        val time = hm(cal) + (if (seconds) String.format(Locale.US, ":%02d", cal.get(Calendar.SECOND)) else "") +
            (if (h12) " " + ampm(cal) else "")
        drawCentred(c, time, r.centerX(), top + cell * 4 + pad + s.text.fontSpacing * 1.2f - s.dim.ascent(), s.dim)
    }

    private fun words(c: Canvas, r: RectF, s: ToolStyle, cal: Calendar) {
        val pad = s.text.textSize
        val lines = ClockFaces.words(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        val longest = lines.maxByOrNull { it.length } ?: return
        fitText(longest, r.width() - 2 * pad, (r.height() - 2 * pad) / (lines.size * 1.25f), s)
        val lineH = fit.fontSpacing * 1.05f
        var base = r.top + (r.height() - lineH * lines.size) / 2 - fit.ascent()
        for ((i, line) in lines.withIndex()) {
            // "IT IS" quietly, the time itself in full.
            val p = if (i == 0) fitDim.also { it.set(fit); it.color = s.dim.color } else fit
            drawCentred(c, line, r.centerX(), base, p)
            base += lineH
        }
    }

    private fun utc(c: Canvas, r: RectF, s: ToolStyle, cal: Calendar) {
        val pad = s.text.textSize * 0.5f
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val zone = TimeZone.getDefault()
        val offMin = zone.getOffset(cal.timeInMillis) / 60_000
        val off = String.format(Locale.US, "UTC%s%02d:%02d", if (offMin < 0) "-" else "+", Math.abs(offMin) / 60, Math.abs(offMin) % 60)
        val iso = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
        }
        val sec = if (seconds) String.format(Locale.US, ":%02d", cal.get(Calendar.SECOND)) else ""
        val lines = listOf(
            "LOCAL" to hm(cal) + sec + (if (h12) " " + ampm(cal) else ""),
            "UTC" to String.format(Locale.US, "%02d:%02d", u.get(Calendar.HOUR_OF_DAY), u.get(Calendar.MINUTE)) + sec,
        )
        val x = r.left + pad * 2
        var y = r.top + pad
        val labelW = s.dim.measureText("LOCAL  ")
        fitText("88:88:88 PM", r.width() - 4 * pad - labelW, (r.height() - 2 * pad) / 3.6f, s)
        for ((label, t) in lines) {
            y -= fit.ascent()
            c.drawText(label, x, y, s.dim)
            c.drawText(t, x + labelW, y, fit)
            y += fit.descent() + pad
        }
        y -= s.text.ascent()
        val extra = listOf(
            date(cal),
            String.format(Locale.US, "DAY %03d  WEEK %02d", cal.get(Calendar.DAY_OF_YEAR), iso.get(Calendar.WEEK_OF_YEAR)),
            off + "  " + zone.id.uppercase(Locale.US),
        )
        for (line in extra) {
            if (y > r.bottom) break
            c.drawText(line, x, y, s.text)
            y += s.text.fontSpacing
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
    }

    private companion object {
        val DAYS = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        val MONTHS = arrayOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    }
}
