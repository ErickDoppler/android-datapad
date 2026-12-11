package com.example.datapad.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.io.File
import java.util.concurrent.Executors

/**
 * The pictures and videos the CAMERA tool made (its Camera folder): a grid of thumbnails, drag to
 * scroll, tap one to see it full screen with flip buttons. The menu's PHOTO FRAME shows the pictures
 * as a slideshow over the whole screen: a touch brings up left and right buttons and a BACK button
 * at the top. A video shows its first frame; PLAY opens the file browser, whose viewer plays it.
 * Shows nothing it does not have: an empty folder says so.
 */
class GalleryTool(ctx: ToolContext) : Tool(ctx) {

    private class Item(val file: File) {
        val video = file.extension.equals("mp4", true)
    }

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private var items: List<Item> = emptyList()
    private var loaded = false
    private val thumbs = object : LruCache<String, Bitmap>(96) {}
    private val asked = HashSet<String>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var scroll = 0f
    private var dragY = 0f
    private var scrollFrom = 0f
    private var cell = 0f
    private var cols = 1
    private var cellsTop = 0f
    private var viewH = 0f
    private var lastBox = RectF()

    // The full-screen viewer (a panel with no frame).
    private var index = 0
    private var frame = false // slideshow: pictures only, advancing by itself
    private var controls = true
    private var big: Bitmap? = null
    private var bigIndex = -1
    private var bigAsked = -1
    private var panelW = 0
    private var panelH = 0
    private var back = RectF()
    private var prev = RectF()
    private var next = RectF()
    private var play = RectF()
    private var open = false

    private val advance = object : Runnable {
        override fun run() {
            if (!open || !frame) return
            if (!controls) step(1)
            main.postDelayed(this, FRAME_MS)
        }
    }
    private val hideControls = Runnable { if (frame) { controls = false; ctx.redraw(0) } }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) reload()
    }

    private fun dir() = File(ctx.app.getExternalFilesDir(null) ?: ctx.app.filesDir, "Camera")

    private fun reload() {
        work.execute {
            val list = dir().listFiles { f -> f.isFile && f.extension.lowercase() in EXT }
                ?.sortedByDescending { it.lastModified() }?.map { Item(it) }.orEmpty()
            main.post {
                items = list
                loaded = true
                asked.clear()
                scroll = scroll.coerceAtLeast(0f)
                ctx.redraw(0)
            }
        }
    }

    // ------------------------------------------------------------ pictures

    private fun turned(f: File, b: Bitmap): Bitmap {
        val deg = try {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) { 0 }
        if (deg == 0) return b
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    /** [f] decoded no bigger than about [box] pixels on its long side. */
    private fun decode(it: Item, box: Int): Bitmap? {
        val f = it.file
        return try {
            if (it.video) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(f.path)
                    r.getFrameAtTime(0)
                } finally { r.release() }
            } else {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                var s = 1
                while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= box) s *= 2
                val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
                b?.let { turned(f, it) }
            }
        } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
    }

    private fun thumb(i: Item, px: Int): Bitmap? {
        val key = i.file.path
        thumbs.get(key)?.let { return it }
        if (asked.add(key)) {
            work.execute {
                val b = decode(i, px)
                if (b != null) main.post { thumbs.put(key, b); ctx.redraw(0) }
            }
        }
        return null
    }

    // ------------------------------------------------------------ the area

    private fun layout(r: RectF) {
        lastBox.set(r)
        cell = (minOf(r.width(), r.height()) / 3f).coerceAtLeast(40f)
        cols = (r.width() / cell).toInt().coerceAtLeast(1)
        cell = r.width() / cols
        cellsTop = r.top
        viewH = r.height()
    }

    private fun maxScroll() = (((items.size + cols - 1) / cols) * cell - viewH).coerceAtLeast(0f)

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        layout(r)
        val pad = s.text.textSize * 0.5f
        if (items.isEmpty()) {
            val msg = if (loaded) "NO PICTURES OR VIDEOS YET" else "..."
            c.drawText(msg, r.centerX() - s.text.measureText(msg) / 2, r.centerY(), s.dim)
            if (loaded) {
                val m2 = "TAKE SOME WITH THE CAMERA"
                c.drawText(m2, r.centerX() - s.dim.measureText(m2) / 2, r.centerY() + s.text.fontSpacing, s.dim)
            }
            return
        }
        scroll = scroll.coerceIn(0f, maxScroll())
        c.save()
        c.clipRect(r)
        val first = (scroll / cell).toInt()
        val last = ((scroll + viewH) / cell).toInt()
        for (row in first..last) for (col in 0 until cols) {
            val n = row * cols + col
            if (n >= items.size) break
            val x = r.left + col * cell
            val y = r.top + row * cell - scroll
            val box = RectF(x + 2, y + 2, x + cell - 2, y + cell - 2)
            val it = items[n]
            val b = thumb(it, cell.toInt())
            if (b != null) {
                val k = maxOf(box.width() / b.width, box.height() / b.height)
                val sw = box.width() / k
                val sh = box.height() / k
                val src = android.graphics.Rect(((b.width - sw) / 2).toInt(), ((b.height - sh) / 2).toInt(), ((b.width + sw) / 2).toInt(), ((b.height + sh) / 2).toInt())
                c.drawBitmap(b, src, box, null)
            } else {
                c.drawRect(box, s.line)
            }
            if (it.video) {
                paint.color = Color.BLACK
                paint.alpha = 140
                val cx = box.centerX()
                val cy = box.centerY()
                val q = cell * 0.16f
                c.drawCircle(cx, cy, q * 1.4f, paint)
                paint.color = Color.WHITE
                paint.alpha = 255
                val p = android.graphics.Path().apply { moveTo(cx - q * 0.5f, cy - q * 0.7f); lineTo(cx + q * 0.8f, cy); lineTo(cx - q * 0.5f, cy + q * 0.7f); close() }
                c.drawPath(p, paint)
            }
        }
        c.restore()
        val cnt = "${items.size}"
        c.drawText(cnt, r.right - pad - s.dim.measureText(cnt), r.top + pad - s.dim.ascent(), s.dim)
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.DRAG_START -> { dragY = y; scrollFrom = scroll; return true }
            TouchKind.DRAG -> { scroll = (scrollFrom + dragY - y).coerceIn(0f, maxScroll()); ctx.redraw(0) }
            TouchKind.TAP -> {
                if (items.isEmpty() || !lastBox.contains(x, y)) return false
                val col = ((x - lastBox.left) / cell).toInt().coerceIn(0, cols - 1)
                val row = ((y - lastBox.top + scroll) / cell).toInt()
                val n = row * cols + col
                if (n in items.indices) show(n, slideshow = false)
            }
            else -> Unit
        }
        return false
    }

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "frame" to "PHOTO FRAME",
        "refresh" to "REFRESH",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "frame" -> {
                val pics = items.indexOfFirst { !it.video }
                show(pics, slideshow = true)
            }
            "refresh" -> reload()
        }
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        if (name == "refresh") reload()
    }

    // ------------------------------------------------------------ the viewer

    private fun show(i: Int, slideshow: Boolean) {
        frame = slideshow
        index = i
        controls = !slideshow
        big = null
        bigIndex = -1
        bigAsked = -1
        open = true
        ctx.openPanel()
        if (slideshow) main.postDelayed(advance, FRAME_MS)
    }

    /** Moves [d] pictures on (in a slideshow, videos are skipped). */
    private fun step(d: Int) {
        if (items.isEmpty()) return
        var n = index
        for (k in items.indices) {
            n = (n + d + items.size) % items.size
            if (!frame || !items[n].video) break
        }
        index = n
        ctx.redraw(0)
    }

    override fun panelBare() = true

    override fun onPanelClosed() {
        open = false
        main.removeCallbacks(advance)
        main.removeCallbacks(hideControls)
        big = null
        bigIndex = -1
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        if (!controls) {
            controls = true
            if (frame) { main.removeCallbacks(hideControls); main.postDelayed(hideControls, CONTROLS_MS) }
        } else when {
            back.contains(x, y) -> ctx.closePanel()
            prev.contains(x, y) -> step(-1)
            next.contains(x, y) -> step(1)
            !frame && index in items.indices && items[index].video && play.contains(x, y) -> ctx.openFiles()
            frame -> { main.removeCallbacks(hideControls); controls = false }
            else -> Unit
        }
        if (frame && controls) { main.removeCallbacks(hideControls); main.postDelayed(hideControls, CONTROLS_MS) }
        ctx.redraw(0)
        return false
    }

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        panelW = r.width().toInt()
        panelH = r.height().toInt()
        c.drawRect(r, paint.apply { color = Color.BLACK; alpha = 255; style = Paint.Style.FILL })
        if (index !in items.indices) {
            val m = "NO PHOTOS TO SHOW"
            c.drawText(m, r.centerX() - s.text.measureText(m) / 2, r.centerY(), s.text)
        } else {
            val it = items[index]
            if (bigIndex != index) {
                if (bigAsked != index) {
                    bigAsked = index
                    val want = index
                    work.execute {
                        val b = decode(it, maxOf(panelW, panelH))
                        main.post { if (open && want == index) { big = b; bigIndex = want; ctx.redraw(0) } }
                    }
                }
            }
            val b = if (bigIndex == index) big else null
            if (b != null) {
                val k = minOf(r.width() / b.width, r.height() / b.height)
                val w = b.width * k
                val h = b.height * k
                c.drawBitmap(b, null, RectF(r.centerX() - w / 2, r.centerY() - h / 2, r.centerX() + w / 2, r.centerY() + h / 2), null)
            } else {
                val m = "..."
                c.drawText(m, r.centerX() - s.text.measureText(m) / 2, r.centerY(), s.dim)
            }
        }
        back.setEmpty(); prev.setEmpty(); next.setEmpty(); play.setEmpty()
        if (!controls) return
        val pad = s.text.textSize * 0.6f
        val bh = s.text.fontSpacing * 2f
        val bw = bh * 1.6f
        // BACK across the top, the flip buttons at the middle of each side.
        back = RectF(r.left + pad, r.top + pad, r.left + pad + s.text.measureText("< BACK") + pad * 3, r.top + pad + bh)
        prev = RectF(r.left + pad, r.centerY() - bh, r.left + pad + bw, r.centerY() + bh)
        next = RectF(r.right - pad - bw, r.centerY() - bh, r.right - pad, r.centerY() + bh)
        button(c, s, back, "< BACK")
        button(c, s, prev, "<")
        button(c, s, next, ">")
        if (index in items.indices) {
            val it = items[index]
            val t = "${index + 1} / ${items.size}   ${it.file.name}"
            c.drawText(t, r.right - pad - s.dim.measureText(t), back.centerY() - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
            if (it.video && !frame) {
                val pw = s.text.measureText("PLAY IN FILES") + pad * 3
                play = RectF(r.centerX() - pw / 2, r.bottom - pad - bh, r.centerX() + pw / 2, r.bottom - pad)
                button(c, s, play, "PLAY IN FILES")
            }
        }
    }

    private fun button(c: Canvas, s: ToolStyle, b: RectF, label: String) {
        paint.color = Color.BLACK
        paint.alpha = 170
        paint.style = Paint.Style.FILL
        c.drawRect(b, paint)
        paint.alpha = 255
        c.drawRect(b, s.line)
        c.drawText(label, b.centerX() - s.text.measureText(label) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
    }

    override fun onDestroy() {
        main.removeCallbacks(advance)
        main.removeCallbacks(hideControls)
        work.shutdownNow()
        thumbs.evictAll()
    }

    private companion object {
        val EXT = setOf("jpg", "jpeg", "png", "mp4")
        const val FRAME_MS = 5000L
        const val CONTROLS_MS = 3500L
    }
}
