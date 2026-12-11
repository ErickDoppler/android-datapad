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
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.TextFit
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The time in several places at once, in digits: LOCAL and UTC to begin with, then any zones the user adds
 * (MENU > ZONES, a letter strip and a list). Each place shows its name, the time, the weekday and day of the
 * month, and "+1D" or "-1D" when its date differs from yours. It redraws on the minute, or the second with
 * SECONDS on, and reads the system clock and zone at every draw, so nothing drifts.
 *
 * Publishes: time (the first place, "HH:MM").
 */
class WorldClockTool(ctx: ToolContext) : Tool(ctx) {

    private val zones = ArrayList<String>()
    private var h12 = false
    private var seconds = false

    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private val big = Paint(Paint.ANTI_ALIAS_FLAG)

    // The chooser panel.
    private var letter = ""
    private var scroll = 0
    private var dragY = 0f
    private var dragFrom = 0
    private var rowH = 1f
    private val letterBoxes = ArrayList<Pair<RectF, String>>()
    private val listBox = RectF()
    private var listIds: List<String> = emptyList()
    private val resetBox = RectF()

    init {
        try {
            val o = JSONObject(ctx.config)
            h12 = o.optBoolean("h12", false)
            seconds = o.optBoolean("sec", false)
            o.optJSONArray("zones")?.let { a -> for (i in 0 until a.length()) zones += a.optString(i) }
        } catch (_: Exception) {
        }
        if (zones.isEmpty()) zones.addAll(DEFAULT)
    }

    private fun save() {
        ctx.saveConfig(JSONObject().put("zones", JSONArray(zones)).put("h12", h12).put("sec", seconds).toString())
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            ctx.publish("time", hhmm(zones.firstOrNull() ?: LOCAL, now))
            ctx.redraw(0)
            main.postDelayed(this, (if (seconds) 1000L else 60_000L) - now % (if (seconds) 1000L else 60_000L) + 20)
        }
    }

    override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run == running) return
        running = run
        main.removeCallbacks(tick)
        if (run) main.post(tick)
        ctx.redraw(0)
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
    }

    private fun zone(id: String): TimeZone = if (id == LOCAL) TimeZone.getDefault() else TimeZone.getTimeZone(id)

    private fun hhmm(id: String, now: Long): String {
        val cal = Calendar.getInstance(zone(id)).apply { timeInMillis = now }
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    private fun timeText(id: String, now: Long): String {
        val cal = Calendar.getInstance(zone(id)).apply { timeInMillis = now }
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        val hh = if (h12) (if (h % 12 == 0) 12 else h % 12) else h
        var t = if (h12) String.format(Locale.US, "%d:%02d", hh, m) else String.format(Locale.US, "%02d:%02d", hh, m)
        if (seconds) t += String.format(Locale.US, ":%02d", sec)
        if (h12) t += if (h < 12) "A" else "P"
        return t
    }

    private fun dayText(id: String, now: Long): String {
        val tz = zone(id)
        val cal = Calendar.getInstance(tz).apply { timeInMillis = now }
        val delta = Math.floorDiv(now + tz.getOffset(now), DAY) - Math.floorDiv(now + TimeZone.getDefault().getOffset(now), DAY)
        val d = String.format(Locale.US, "%s %d", DAYS[cal.get(Calendar.DAY_OF_WEEK) - 1], cal.get(Calendar.DAY_OF_MONTH))
        return if (delta == 0L) d else String.format(Locale.US, "%s %+dD", d, delta)
    }

    private fun offsetText(id: String, now: Long): String {
        val min = zone(id).getOffset(now) / 60_000
        val a = Math.abs(min)
        return String.format(Locale.US, "UTC%s%d", if (min < 0) "-" else "+", a / 60) + if (a % 60 != 0) String.format(Locale.US, ":%02d", a % 60) else ""
    }

    private fun name(id: String): String = when (id) {
        LOCAL -> zone(id).id.substringAfterLast('/').replace('_', ' ').uppercase(Locale.US) + " (LOCAL)"
        "UTC" -> "UTC"
        else -> id.substringAfterLast('/').replace('_', ' ').uppercase(Locale.US)
    }

    override fun iconLabel(): String? = zones.firstOrNull()?.let { hhmm(it, System.currentTimeMillis()) }

    // ---------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "zones" to "ZONES...",
        "h12" to "HOURS: " + if (h12) "12" else "24",
        "sec" to "SECONDS: " + if (seconds) "ON" else "OFF",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "zones" -> { letter = ""; scroll = 0; ctx.openPanel(); return false }
            "h12" -> { h12 = !h12; save(); ctx.redraw(0); return true }
            "sec" -> { seconds = !seconds; save(); main.removeCallbacks(tick); if (running) main.post(tick); ctx.redraw(0); return true }
        }
        return false
    }

    // ---------------------------------------------------------------- draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val now = System.currentTimeMillis()
        var y = r.top + pad - s.dim.ascent()
        c.drawText("WORLD CLOCK", r.left + pad, y, s.dim)
        y += s.dim.descent() + pad * 0.5f
        val n = zones.size
        if (n == 0) return
        val area = RectF(r.left + pad, y, r.right - pad, r.bottom - pad)
        // As few columns as keep each place tall enough to read.
        val minH = s.text.fontSpacing * 2.6f
        var cols = 1
        while (cols < 4 && cols < n && area.height() / Math.ceil(n.toDouble() / cols).toFloat() < minH) cols++
        val rows = Math.ceil(n.toDouble() / cols).toInt()
        val cw = area.width() / cols
        val ch = area.height() / rows
        for ((i, id) in zones.withIndex()) {
            val col = i / rows
            val row = i % rows
            val x = area.left + col * cw
            val top = area.top + row * ch
            val room = cw - pad
            val nm = name(id)
            var by = top - s.dim.ascent() + pad * 0.2f
            TextFit.draw(c, nm, x, by, room * 0.6f, s.text)
            val side = dayText(id, now)
            val sw = minOf(s.dim.measureText(side), room * 0.4f)
            TextFit.draw(c, side, x + room - sw, by, room * 0.4f, s.dim)
            by += s.text.descent() + pad * 0.2f
            // The time, as large as the rest of the cell allows.
            val lineBelow = if (ch > s.text.fontSpacing * 3.4f) s.dim.fontSpacing else 0f
            val bigH = (top + ch - by - lineBelow - pad * 1.0f).coerceAtLeast(s.text.textSize)
            val sample = if (seconds) "00:00:00" else "00:00"
            val bp = TimeKit.bigFor(s, sample + if (h12) "A" else "", room, minOf(bigH, s.big.textSize * 2.2f), big)
            val t = timeText(id, now)
            c.drawText(t, x, by - bp.ascent(), bp)
            if (lineBelow > 0f) {
                val off = offsetText(id, now)
                c.drawText(off, x, by - bp.ascent() + bp.descent() - s.dim.ascent(), s.dim)
            }
            if (row < rows - 1 || col < cols - 1) c.drawLine(x, top + ch, x + room, top + ch, s.line)
        }
    }

    // ---------------------------------------------------------- the chooser

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        letterBoxes.clear()
        val now = System.currentTimeMillis()
        var y = r.top + pad
        // A strip of letters: the cities beginning with one.
        val labels = listOf("ALL") + ('A'..'Z').map { it.toString() }
        val lw = (r.width() - pad * 2) / labels.size
        val lh = s.text.fontSpacing * 1.4f
        for ((i, l) in labels.withIndex()) {
            val b = RectF(r.left + pad + i * lw, y, r.left + pad + (i + 1) * lw, y + lh)
            val on = (l == "ALL" && letter.isEmpty()) || l == letter
            if (on) TimeKit.button(c, b, l, s, lit = true) else {
                c.drawRect(b, s.line)
                TextFit.centred(c, l, b.centerX(), b.centerY() - (s.dim.ascent() + s.dim.descent()) / 2, b.width() * 0.9f, s.dim)
            }
            letterBoxes += b to (if (l == "ALL") "" else l)
        }
        y += lh + pad
        val note = "TAP A PLACE TO ADD IT OR TAKE IT OFF   ${zones.size} CHOSEN"
        TextFit.draw(c, note, r.left + pad, y - s.dim.ascent(), r.width() - pad * 2 - s.text.measureText("RESET") - pad * 3, s.dim)
        val rb = s.text.measureText("RESET") + pad * 2
        resetBox.set(r.right - pad - rb, y - pad * 0.3f, r.right - pad, y + s.dim.fontSpacing + pad * 0.3f)
        c.drawRect(resetBox, s.line)
        c.drawText("RESET", resetBox.left + pad, y - s.text.ascent(), s.text)
        y += s.dim.fontSpacing + pad
        rowH = s.text.fontSpacing * 1.4f
        listBox.set(r.left + pad, y, r.right - pad, r.bottom - pad)
        listIds = allZones().filter { letter.isEmpty() || cityOf(it).startsWith(letter) }
        val fits = (listBox.height() / rowH).toInt().coerceAtLeast(1)
        scroll = scroll.coerceIn(0, maxOf(0, listIds.size - fits))
        var row = listBox.top
        for (k in scroll until minOf(listIds.size, scroll + fits)) {
            val id = listIds[k]
            val chosen = id in zones
            val base = row + rowH / 2 - (s.text.ascent() + s.text.descent()) / 2
            if (chosen) {
                big.set(s.fill); big.style = Paint.Style.FILL; big.alpha = 50
                c.drawRect(listBox.left, row, listBox.right, row + rowH, big)
            }
            val off = offsetText(id, now)
            c.drawText(off, listBox.right - s.dim.measureText(off) - pad, base, s.dim)
            val tm = hhmm(id, now)
            c.drawText(tm, listBox.right - s.dim.measureText(off) - pad * 2 - s.text.measureText(tm), base, s.text)
            val label = (if (chosen) "> " else "  ") + cityOf(id).uppercase(Locale.US) + "  " + id.substringBefore('/').uppercase(Locale.US)
            TextFit.draw(c, label, listBox.left + pad * 0.5f, base, listBox.width() - s.text.measureText("00:00") - s.dim.measureText(off) - pad * 5, s.text)
            row += rowH
        }
        if (listIds.isEmpty()) c.drawText("NO PLACES", listBox.left, listBox.top - s.text.ascent(), s.dim)
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                letterBoxes.firstOrNull { it.first.contains(x, y) }?.let { letter = it.second; scroll = 0; ctx.redraw(0); return true }
                if (resetBox.contains(x, y)) { zones.clear(); zones.addAll(DEFAULT); save(); ctx.redraw(0); return true }
                if (listBox.contains(x, y)) {
                    val id = listIds.getOrNull(scroll + ((y - listBox.top) / rowH).toInt()) ?: return true
                    if (id in zones) zones.remove(id) else if (zones.size < MAX_ZONES) zones += id
                    save()
                    ctx.redraw(0)
                }
            }
            TouchKind.DRAG_START -> { if (!listBox.contains(x, y)) return false; dragY = y; dragFrom = scroll }
            TouchKind.DRAG -> { scroll = (dragFrom - ((y - dragY) / rowH).toInt()).coerceIn(0, maxOf(0, listIds.size - 1)); ctx.redraw(0) }
            TouchKind.DRAG_END -> {}
        }
        return true
    }

    private companion object {
        const val LOCAL = "local"
        const val MAX_ZONES = 12
        const val DAY = 86_400_000L
        val DEFAULT = listOf(LOCAL, "UTC")
        val DAYS = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        val REGIONS = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")

        fun cityOf(id: String) = id.substringAfterLast('/').replace('_', ' ')

        private var cached: List<String>? = null

        /** Every "Region/City" the system knows, by city. */
        fun allZones(): List<String> = cached ?: TimeZone.getAvailableIDs().filter { it.substringBefore('/') in REGIONS && '/' in it }
            .sortedBy { cityOf(it).lowercase(Locale.US) }.also { cached = it }
    }
}
