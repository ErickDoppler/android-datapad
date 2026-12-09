package com.example.datapad.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.datapad.sketch.Sketch
import com.example.datapad.sketch.Stroke
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * A sketch pad: draw with a finger, pick a colour and a pen size, rub out, undo.
 * The picture is kept as a bitmap that is fitted into the area, so rotating the
 * screen or resizing the area does not stretch it. The work in progress is kept
 * between runs (it is the datapad's own file, wiped by ZZZ with the rest), and
 * SAVE PNG writes a copy to the Drawings folder, which the file browser shows.
 *
 * The colours and the pen are on a bar along the bottom; every one of them is in
 * the menu too, for an area too small for the bar. Taps and drags are the pen's,
 * so go / stop and halt are in the menu only.
 *
 * Accepts the commands "undo", "clear" and "save". Publishes: saved (the path).
 */
class DrawTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val sketch = Sketch()

    /** What retired strokes left behind; the picture is this plus the strokes that can still be undone. */
    private var base: Bitmap? = null
    private var bmp: Bitmap? = null
    private var cv: Canvas? = null
    private var baseCv: Canvas? = null

    private var bg = Color.BLACK
    private var colorIx = 6 // cyan
    private var sizeIx = 1
    private var eraser = false
    private var doc = ""

    private val fit = RectF()
    private val slots = ArrayList<Pair<String, RectF>>()
    private var current: Stroke? = null
    private var note: String? = null
    private var noteUntil = 0L
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barPaint = Paint()

    init {
        sketch.onRetire = { s -> baseCv?.let { paintStroke(it, s) } }
        try {
            val j = JSONObject(ctx.config)
            colorIx = j.optInt("color", colorIx).coerceIn(0, PALETTE.size - 1)
            sizeIx = j.optInt("size", sizeIx).coerceIn(0, WIDTHS.size - 1)
            bg = if (j.optString("bg") == "white") Color.WHITE else Color.BLACK
            doc = j.optString("doc")
        } catch (_: Exception) {
        }
    }

    private fun saveConfig() {
        if (doc.isEmpty()) doc = "d" + java.lang.Long.toString(System.nanoTime() and 0xFFFFFFFFL, 36)
        val j = JSONObject()
        j.put("color", colorIx)
        j.put("size", sizeIx)
        j.put("bg", if (bg == Color.WHITE) "white" else "black")
        j.put("doc", doc)
        ctx.saveConfig(j.toString())
    }

    private fun workFile() = File(ctx.app.filesDir, "draw-$doc.png")

    private fun drawingsDir() = File(ctx.app.getExternalFilesDir(null) ?: ctx.app.filesDir, "Drawings")

    // ------------------------------------------------------------ the picture

    private fun ensureSurface(w: Float, h: Float) {
        if (bmp != null) return
        if (doc.isEmpty()) saveConfig()
        var loaded: Bitmap? = null
        val f = workFile()
        if (f.isFile) {
            try {
                val o = BitmapFactory.Options().apply {
                    inMutable = true
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                loaded = BitmapFactory.decodeFile(f.path, o)
            } catch (e: Exception) {
                Log.w(TAG, "work file unreadable", e)
            }
        }
        val b = loaded ?: run {
            val a = if (h > 0) w / h else 1.6f
            val bw = if (a >= 1f) LONG_SIDE else (LONG_SIDE * a).toInt().coerceAtLeast(256)
            val bh = if (a >= 1f) (LONG_SIDE / a).toInt().coerceAtLeast(256) else LONG_SIDE
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { it.eraseColor(bg) }
        }
        bmp = b
        cv = Canvas(b)
        val copy = b.copy(Bitmap.Config.ARGB_8888, true)
        base = copy
        baseCv = Canvas(copy)
    }

    private fun scale(b: Bitmap) = b.width / LONG_SIDE.toFloat()

    private fun paintStroke(c: Canvas, s: Stroke) {
        pen.color = s.color
        pen.strokeWidth = s.width
        dot.color = s.color
        if (s.count == 1) {
            c.drawCircle(s.x(0), s.y(0), s.width / 2, dot)
            return
        }
        for (i in 1 until s.count) c.drawLine(s.x(i - 1), s.y(i - 1), s.x(i), s.y(i), pen)
    }

    private fun renderAll() {
        val c = cv ?: return
        val b = base ?: return
        c.drawBitmap(b, 0f, 0f, null)
        for (s in sketch.strokes) paintStroke(c, s)
    }

    private fun toPicture(x: Float, y: Float): Pair<Float, Float>? {
        val b = bmp ?: return null
        if (fit.width() <= 0f) return null
        return ((x - fit.left) / fit.width() * b.width).coerceIn(0f, b.width - 1f) to
            ((y - fit.top) / fit.height() * b.height).coerceIn(0f, b.height - 1f)
    }

    private fun penColor() = if (eraser) bg else PALETTE[colorIx]

    private fun penWidth(b: Bitmap) = WIDTHS[sizeIx] * scale(b) * (if (eraser) 2f else 1f)

    private fun startStroke(x: Float, y: Float) {
        val b = bmp ?: return
        val p = toPicture(x, y) ?: return
        val s = sketch.begin(penColor(), penWidth(b), p.first, p.second)
        cv?.let { paintStroke(it, s) }
        current = s
        ctx.redraw(0)
    }

    private fun extendStroke(x: Float, y: Float) {
        val s = current ?: return
        val p = toPicture(x, y) ?: return
        val n = s.count
        if (n > 0 && s.x(n - 1) == p.first && s.y(n - 1) == p.second) return
        s.add(p.first, p.second)
        cv?.let { c ->
            pen.color = s.color
            pen.strokeWidth = s.width
            c.drawLine(s.x(n - 1), s.y(n - 1), p.first, p.second, pen)
        }
        ctx.redraw(16)
    }

    private fun clear(to: Int) {
        bg = to
        sketch.clear()
        base?.eraseColor(bg)
        bmp?.eraseColor(bg)
        eraser = false
        saveConfig()
        keepSoon()
        ctx.redraw(0)
    }

    private fun undo() {
        if (sketch.undo()) {
            renderAll()
            keepSoon()
            ctx.redraw(0)
        } else {
            say("NOTHING TO UNDO")
        }
    }

    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + 3000
        ctx.redraw(0)
        main.postDelayed({ ctx.redraw(0) }, 3100)
    }

    private fun save() {
        val b = bmp ?: return say("NOTHING DRAWN")
        val copy = b.copy(Bitmap.Config.ARGB_8888, false)
        val name = "drawing-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".png"
        Thread({
            val result = try {
                val dir = drawingsDir()
                dir.mkdirs()
                val f = File(dir, name)
                FileOutputStream(f).use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
                f.path
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                null
            }
            main.post {
                if (result != null) {
                    ctx.publish("saved", result)
                    say("SAVED $name")
                } else {
                    say("COULD NOT SAVE")
                }
            }
        }, "draw-save").start()
    }

    private val autosave = Runnable {
        val b = bmp ?: return@Runnable
        val copy = b.copy(Bitmap.Config.ARGB_8888, false)
        val f = workFile()
        Thread({
            try {
                val tmp = File(f.path + ".tmp")
                FileOutputStream(tmp).use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
                tmp.renameTo(f)
            } catch (e: Exception) {
                Log.w(TAG, "autosave failed", e)
            }
        }, "draw-keep").start()
    }

    /** A moment after the last stroke, so a killed process does not lose the picture. */
    private fun keepSoon() {
        main.removeCallbacks(autosave)
        main.postDelayed(autosave, 1500)
    }

    /** Keeps the work in progress for next time. */
    private fun keep() {
        main.removeCallbacks(autosave)
        val b = bmp ?: return
        try {
            val f = workFile()
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "could not keep the drawing", e)
        }
    }

    // ------------------------------------------------------------ the tool

    override fun onState(old: ToolState, new: ToolState) {
        if (old.run == Run.RUNNING && new.run != Run.RUNNING) {
            current = null
            keep()
        }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (state.run != Run.RUNNING) return false
        when (kind) {
            TouchKind.TAP -> {
                val hit = slots.firstOrNull { it.second.contains(x, y) }
                if (hit != null) {
                    bar(hit.first)
                } else if (fit.contains(x, y)) {
                    startStroke(x, y)
                    current = null
                    keepSoon()
                }
            }
            TouchKind.DRAG_START -> {
                if (!fit.contains(x, y) || slots.any { it.second.contains(x, y) }) return false
                startStroke(x, y)
                return current != null
            }
            TouchKind.DRAG -> extendStroke(x, y)
            TouchKind.DRAG_END -> {
                extendStroke(x, y)
                current = null
                keepSoon()
            }
        }
        return false
    }

    private fun bar(id: String) {
        when {
            id.startsWith("c") -> { colorIx = id.substring(1).toInt(); eraser = false; saveConfig() }
            id == "erase" -> eraser = !eraser
            id == "size" -> { sizeIx = (sizeIx + 1) % WIDTHS.size; saveConfig() }
            id == "undo" -> undo()
        }
        ctx.redraw(0)
    }

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "color" to "COLOR: ${COLOR_NAMES[colorIx]}",
        "size" to "PEN: ${SIZE_NAMES[sizeIx]}",
        "erase" to "ERASER: ${if (eraser) "ON" else "OFF"}",
        "undo" to "UNDO",
        "save" to "SAVE PNG",
        "new_black" to "NEW: BLACK PAPER",
        "new_white" to "NEW: WHITE PAPER",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "color" -> { colorIx = (colorIx + 1) % PALETTE.size; eraser = false; saveConfig(); ctx.redraw(0); return true }
            "size" -> { bar("size"); return true }
            "erase" -> { eraser = !eraser; ctx.redraw(0); return true }
            "undo" -> undo()
            "save" -> save()
            "new_black" -> clear(Color.BLACK)
            "new_white" -> clear(Color.WHITE)
        }
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "undo" -> undo()
            "clear" -> clear(bg)
            "save" -> save()
        }
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val barH = s.text.fontSpacing * 1.7f
        val showBar = r.height() > barH * 3 && r.width() > barH * 8
        val area = RectF(r.left, r.top, r.right, if (showBar) r.bottom - barH else r.bottom)
        ensureSurface(area.width(), area.height())
        val b = bmp ?: return
        val k = min(area.width() / b.width, area.height() / b.height)
        val w = b.width * k
        val h = b.height * k
        fit.set(area.centerX() - w / 2, area.centerY() - h / 2, area.centerX() + w / 2, area.centerY() + h / 2)
        c.drawBitmap(b, null, fit, null)
        c.drawRect(fit, s.line)

        slots.clear()
        if (showBar) drawBar(c, RectF(r.left, r.bottom - barH, r.right, r.bottom), s)
        val n = note
        if (n != null && SystemClock.uptimeMillis() < noteUntil) {
            val pad = s.text.textSize * 0.4f
            val tw = s.text.measureText(n)
            barPaint.color = Color.BLACK
            barPaint.alpha = 190
            c.drawRect(r.left + pad, r.top + pad, r.left + pad * 3 + tw, r.top + pad * 3 + s.text.fontSpacing, barPaint)
            c.drawText(n, r.left + pad * 2, r.top + pad * 2 - s.text.ascent(), s.text)
        }
    }

    private fun drawBar(c: Canvas, bar: RectF, s: ToolStyle) {
        // Eight colours one unit wide, then ERASE, SIZE and UNDO two units each.
        val units = PALETTE.size + 6f
        val u = bar.width() / units
        val pad = max(2f, bar.height() * 0.12f)
        var x = bar.left
        for (i in PALETTE.indices) {
            val rect = RectF(x + pad, bar.top + pad, x + u - pad, bar.bottom - pad)
            dot.color = PALETTE[i]
            c.drawRect(rect, dot)
            val chosen = !eraser && i == colorIx
            val old = s.line.strokeWidth
            if (chosen) s.line.strokeWidth = old * 3
            c.drawRect(rect, s.line)
            s.line.strokeWidth = old
            slots.add("c$i" to rect)
            x += u
        }
        val labels = listOf("erase" to "ERASE", "size" to "", "undo" to "UNDO")
        for ((id, label) in labels) {
            val rect = RectF(x + pad, bar.top + pad, x + 2 * u - pad, bar.bottom - pad)
            if (id == "erase" && eraser) {
                dot.color = s.line.color
                dot.alpha = 90
                c.drawRect(rect, dot)
            }
            c.drawRect(rect, s.line)
            if (id == "size") {
                val rad = min(rect.height() * 0.4f, WIDTHS[sizeIx] * 0.45f + 2f)
                dot.color = s.text.color
                c.drawCircle(rect.centerX(), rect.centerY(), rad, dot)
            } else {
                val t = Paint(s.dim)
                while (t.measureText(label) > rect.width() * 0.9f && t.textSize > 6f) t.textSize -= 1f
                c.drawText(label, rect.centerX() - t.measureText(label) / 2, rect.centerY() - (t.ascent() + t.descent()) / 2, t)
            }
            slots.add(id to rect)
            x += 2 * u
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        keep()
        bmp?.recycle()
        base?.recycle()
        bmp = null
        base = null
    }

    companion object {
        private const val TAG = "DrawTool"
        private const val LONG_SIDE = 1280

        private val PALETTE = intArrayOf(
            Color.WHITE, Color.BLACK, 0xFFFF2D55.toInt(), 0xFFFF9F0A.toInt(),
            0xFFFFE600.toInt(), 0xFF30D158.toInt(), 0xFF00E5FF.toInt(), 0xFFFF40FF.toInt(),
        )
        private val COLOR_NAMES = arrayOf("WHITE", "BLACK", "RED", "ORANGE", "YELLOW", "GREEN", "CYAN", "MAGENTA")
        private val WIDTHS = floatArrayOf(3f, 8f, 20f)
        private val SIZE_NAMES = arrayOf("FINE", "MEDIUM", "BROAD")
    }
}
