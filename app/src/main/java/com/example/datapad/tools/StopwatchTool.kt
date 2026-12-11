package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.TextFit
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * A stopwatch with laps. The time is the difference of two readings of the clock, never a count of ticks, so
 * it is right however late a redraw is, and it keeps counting while the area sleeps. It survives a restart of
 * the app: what is saved is when it started. Redraws come ten times a second while it is on show and once a
 * second as an icon.
 *
 * Publishes: ms (elapsed), running.
 */
class StopwatchTool(ctx: ToolContext) : Tool(ctx) {

    private var banked = 0L
    private var startedAt = 0L
    private var running = false
    private val laps = ArrayList<Long>()

    private val main = Handler(Looper.getMainLooper())
    private var lastFullDraw = 0L
    private var live = false

    private val hits = ArrayList<Pair<RectF, String>>()
    private val big = Paint(Paint.ANTI_ALIAS_FLAG)
    private var scroll = 0
    private var dragY = 0f
    private var dragFrom = 0
    private var rowH = 1f
    private val listBox = RectF()

    init {
        try {
            val o = JSONObject(ctx.config)
            banked = o.optLong("acc", 0L)
            running = o.optBoolean("run", false)
            if (running) startedAt = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - o.optLong("since", System.currentTimeMillis())).coerceAtLeast(0L)
            o.optJSONArray("laps")?.let { a -> for (i in 0 until a.length()) laps += a.optLong(i) }
        } catch (_: Exception) {
        }
    }

    private fun elapsed() = banked + if (running) SystemClock.elapsedRealtime() - startedAt else 0L

    private fun save() {
        val o = JSONObject().put("acc", banked).put("run", running)
        if (running) o.put("since", System.currentTimeMillis() - (SystemClock.elapsedRealtime() - startedAt))
        o.put("laps", JSONArray(laps.takeLast(200)))
        ctx.saveConfig(o.toString())
    }

    private fun toggle() {
        if (running) {
            banked += SystemClock.elapsedRealtime() - startedAt
            running = false
        } else {
            startedAt = SystemClock.elapsedRealtime()
            running = true
        }
        ctx.publish("running", if (running) 1 else 0)
        save()
        schedule()
        ctx.redraw(0)
    }

    private fun lap() {
        if (!running) return
        laps += elapsed()
        scroll = 0
        save()
        ctx.redraw(0)
    }

    private fun reset() {
        running = false
        banked = 0L
        laps.clear()
        scroll = 0
        ctx.publish("running", 0)
        save()
        schedule()
        ctx.redraw(0)
    }

    // ------------------------------------------------------------- ticking

    private var scheduled = false

    private val tick = object : Runnable {
        override fun run() {
            scheduled = false
            ctx.publish("ms", elapsed())
            ctx.redraw(0)
            schedule()
        }
    }

    private fun schedule() {
        main.removeCallbacks(tick)
        scheduled = false
        if (!running || state.run != Run.RUNNING) return
        scheduled = true
        val full = SystemClock.uptimeMillis() - lastFullDraw < 1500
        val ms = elapsed()
        main.postDelayed(tick, if (full) 100L - ms % 100 + 2 else 1000L - ms % 1000 + 2)
    }

    override fun onState(old: ToolState, new: ToolState) {
        schedule()
        ctx.redraw(0)
    }

    override fun keepsRunningInPanel() = running

    override fun onDestroy() {
        main.removeCallbacks(tick)
    }

    override fun iconLabel(): String? = TimeKit.clock(elapsed()).takeIf { running || banked > 0 } ?: "STOPWATCH"

    // ---------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "toggle" to if (running) "STOP" else "START",
        "lap" to "LAP",
        "reset" to "RESET",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "toggle" -> toggle()
            "lap" -> lap()
            "reset" -> reset()
        }
        return false
    }

    // --------------------------------------------------------------- touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                val id = hits.firstOrNull { it.first.contains(x, y) }?.second ?: return false
                when (id) {
                    "toggle" -> toggle()
                    "lap" -> lap()
                    "reset" -> reset()
                }
            }
            TouchKind.DRAG_START -> {
                if (!listBox.contains(x, y)) return false
                dragY = y
                dragFrom = scroll
            }
            TouchKind.DRAG -> {
                scroll = (dragFrom + ((y - dragY) / rowH).toInt() * -1).coerceIn(0, maxOf(0, laps.size - 1))
                ctx.redraw(0)
            }
            TouchKind.DRAG_END -> {}
        }
        return true
    }

    // ---------------------------------------------------------------- draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        lastFullDraw = SystemClock.uptimeMillis()
        if (running && !scheduled) schedule()
        hits.clear()
        listBox.setEmpty()
        val pad = s.text.textSize * 0.5f
        val room = r.width() - 2 * pad
        var y = r.top + pad - s.dim.ascent()
        c.drawText("STOPWATCH", r.left + pad, y, s.dim)
        val st = if (running) "RUNNING" else if (banked > 0) "STOPPED" else "READY"
        c.drawText(st, r.right - pad - s.dim.measureText(st), y, s.dim)
        y += s.dim.descent() + pad * 0.5f

        val ms = elapsed()
        val txt = TimeKit.clock(ms, tenths = true)
        val bigH = minOf(r.height() * 0.24f, s.big.textSize * 1.8f)
        val bp = TimeKit.bigFor(s, "0:00:00.0", room, bigH, big)
        c.drawText(txt, r.centerX() - bp.measureText(txt) / 2, y - bp.ascent(), bp)
        y += bp.descent() - bp.ascent() + pad * 0.4f

        // The buttons sit at the bottom when the area is tall enough, else the time itself is the button.
        val bh = s.text.fontSpacing * 1.9f
        if (r.bottom - y < bh * 1.5f) {
            hits += RectF(r) to "toggle"
            return
        }
        val by = r.bottom - pad - bh
        val bw = (room - pad * 2) / 3
        val labels = listOf("toggle" to if (running) "STOP" else "START", "lap" to "LAP", "reset" to "RESET")
        for ((i, p) in labels.withIndex()) {
            val b = RectF(r.left + pad + i * (bw + pad), by, r.left + pad + i * (bw + pad) + bw, by + bh)
            TimeKit.button(c, b, p.second, s, lit = p.first == "toggle" && running)
            hits += b to p.first
        }

        // Laps, newest first: the lap's own time, then the time at its end.
        rowH = s.text.fontSpacing * 1.25f
        listBox.set(r.left + pad, y, r.right - pad, by - pad)
        val fits = (listBox.height() / rowH).toInt()
        if (fits < 1 || laps.isEmpty()) return
        scroll = scroll.coerceIn(0, maxOf(0, laps.size - fits))
        var row = y
        for (k in 0 until fits) {
            val i = laps.size - 1 - scroll - k
            if (i < 0) break
            val total = laps[i]
            val split = total - (laps.getOrNull(i - 1) ?: 0L)
            val base = row - s.text.ascent()
            c.drawText(String.format(Locale.US, "LAP %d", i + 1), listBox.left, base, s.dim)
            val a = TimeKit.clock(split, true)
            val b = TimeKit.clock(total, true)
            c.drawText(b, listBox.right - s.text.measureText(b), base, s.text)
            TextFit.draw(c, a, listBox.left + room * 0.3f, base, room * 0.3f, s.text)
            row += rowH
        }
    }
}
