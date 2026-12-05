package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.example.datapad.text.TextBuffer
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A plain-text notepad. Tap to type (the soft keyboard, or a USB / Bluetooth
 * one); the tap also puts the cursor where the finger was. Drag scrolls.
 *
 * Each notepad keeps its own file in the datapad's DOCS folder, named when the
 * tool is placed and remembered in the area's config, so a new notepad in a
 * reused area never opens someone else's page. Saved a moment after typing
 * stops, and whenever the keyboard goes away.
 *
 * Publishes: chars, lines.
 */
class NotepadTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val buf = TextBuffer()
    private val file: File
    private var dirty = false
    private var typing = false
    private var confirmClear = false

    /** First wrapped line shown. */
    private var scroll = 0
    private var followCursor = true

    // Layout from the last draw, for taps and keys.
    private var cols = 40
    private var rows = 10
    private val textBox = RectF()
    private var charW = 1f
    private var lineH = 1f
    private var dragY = 0f
    private var dragScroll = 0

    private val saver = Runnable { save() }

    init {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        var name = o.optString("file")
        if (name.isEmpty()) {
            name = "NOTE-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".TXT"
            o.put("file", name)
            main.post { ctx.saveConfig(o.toString()) } // not from inside the constructor's sync
        }
        file = File(docsDir(ctx), name)
        try {
            if (file.exists()) buf.set(file.readText())
        } catch (e: Exception) {
            Log.e(TAG, "cannot read $file", e)
        }
        buf.moveTo(buf.length)
        publish()
    }

    // ------------------------------------------------------------------ input

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                typing = ctx.showKeyboard()
                if (textBox.contains(x, y)) {
                    val lines = buf.wrap(cols)
                    val row = scroll + ((y - textBox.top) / lineH).toInt()
                    val col = ((x - textBox.left) / charW + 0.5f).toInt()
                    buf.moveTo(buf.indexAt(lines, row, col))
                }
                followCursor = true
                ctx.redraw(0)
            }
            TouchKind.DRAG_START -> {
                dragY = y
                dragScroll = scroll
                followCursor = false
                return true
            }
            TouchKind.DRAG -> {
                scroll = (dragScroll - ((y - dragY) / lineH).toInt()).coerceAtLeast(0)
                ctx.redraw()
            }
            TouchKind.DRAG_END -> Unit
        }
        return true
    }

    override fun onText(text: String) {
        buf.insert(text)
        changed()
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> buf.insert("\n")
            KeyEvent.KEYCODE_DEL -> buf.backspace()
            KeyEvent.KEYCODE_FORWARD_DEL -> buf.delete()
            KeyEvent.KEYCODE_TAB -> buf.insert("    ")
            KeyEvent.KEYCODE_DPAD_LEFT -> buf.left()
            KeyEvent.KEYCODE_DPAD_RIGHT -> buf.right()
            KeyEvent.KEYCODE_DPAD_UP -> buf.vertical(cols, -1)
            KeyEvent.KEYCODE_DPAD_DOWN -> buf.vertical(cols, 1)
            KeyEvent.KEYCODE_PAGE_UP -> buf.vertical(cols, -rows)
            KeyEvent.KEYCODE_PAGE_DOWN -> buf.vertical(cols, rows)
            KeyEvent.KEYCODE_MOVE_HOME -> if (ctrl) buf.moveTo(0) else buf.home(cols)
            KeyEvent.KEYCODE_MOVE_END -> if (ctrl) buf.moveTo(buf.length) else buf.end(cols)
            KeyEvent.KEYCODE_ESCAPE -> { ctx.hideKeyboard(); return true }
            else -> return false
        }
        val edit = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_DEL ||
            keyCode == KeyEvent.KEYCODE_FORWARD_DEL || keyCode == KeyEvent.KEYCODE_TAB
        if (edit) changed() else { followCursor = true; ctx.redraw(0) }
        return true
    }

    override fun onKeyboardClosed() {
        typing = false
        save()
        ctx.redraw(0)
    }

    private fun changed() {
        dirty = true
        followCursor = true
        confirmClear = false
        main.removeCallbacks(saver)
        main.postDelayed(saver, SAVE_DELAY_MS)
        publish()
        ctx.redraw(0)
    }

    private fun publish() {
        ctx.publish("chars", buf.length)
        ctx.publish("lines", buf.text.count { it == '\n' } + 1)
    }

    private fun save() {
        main.removeCallbacks(saver)
        if (!dirty) return
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(buf.text)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            dirty = false
        } catch (e: Exception) {
            Log.e(TAG, "cannot save $file", e)
        }
    }

    // ------------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "type" to "TYPE",
        "clear" to if (confirmClear) "CLEAR: TAP AGAIN" else "CLEAR PAGE",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "type" -> { typing = ctx.showKeyboard(); followCursor = true }
            "clear" -> {
                if (!confirmClear) {
                    confirmClear = true
                    return true // keep the menu open for the second tap
                }
                confirmClear = false
                buf.set("")
                scroll = 0
                changed()
            }
        }
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "append" -> { buf.moveTo(buf.length); buf.insert(args["text"]?.toString() ?: ""); changed() }
            "clear" -> { buf.set(""); changed() }
        }
    }

    // ------------------------------------------------------------------- draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val p = s.text
        charW = p.measureText("M")
        lineH = p.fontSpacing
        val head = "NOTEPAD  ${file.name}" + if (dirty) " *" else ""
        c.drawText(head, r.left + pad, r.top + pad - s.dim.ascent(), s.dim)
        val info = "${buf.length} CH"
        val iw = s.dim.measureText(info)
        if (s.dim.measureText(head) + iw + pad * 4 < r.width()) {
            c.drawText(info, r.right - pad - iw, r.top + pad - s.dim.ascent(), s.dim)
        }
        val top = r.top + pad + s.dim.fontSpacing + pad * 0.5f
        val bottom = minOf(r.bottom, ctx.keyboardTop) - pad
        textBox.set(r.left + pad, top, r.right - pad, maxOf(top + lineH, bottom))
        cols = (textBox.width() / charW).toInt().coerceAtLeast(1)
        rows = (textBox.height() / lineH).toInt().coerceAtLeast(1)

        val lines = buf.wrap(cols)
        val (cr, cc) = buf.cursorRowCol(lines)
        if (followCursor) {
            if (cr < scroll) scroll = cr
            if (cr >= scroll + rows) scroll = cr - rows + 1
        }
        scroll = scroll.coerceIn(0, maxOf(0, lines.size - 1))

        val t = buf.text
        var y = textBox.top - p.ascent()
        for (i in scroll until minOf(lines.size, scroll + rows)) {
            val l = lines[i]
            c.drawText(t, l.start, l.end, textBox.left, y, p)
            y += lineH
        }
        if (buf.length == 0 && !typing) {
            c.drawText("TAP TO TYPE", textBox.left, textBox.top - p.ascent(), s.dim)
        }
        if (typing && cr in scroll until scroll + rows) {
            val x = textBox.left + cc * charW
            val yTop = textBox.top + (cr - scroll) * lineH
            c.drawRect(x, yTop + lineH * 0.1f, x + maxOf(2f, charW * 0.12f), yTop + lineH * 0.95f, s.fill)
        }
        // Scroll position, when there is more than fits.
        if (lines.size > rows) {
            val h = textBox.height()
            val y0 = textBox.top + h * scroll / lines.size
            val y1 = textBox.top + h * minOf(lines.size, scroll + rows) / lines.size
            c.drawLine(r.right - pad * 0.5f, y0, r.right - pad * 0.5f, y1, s.text)
        }
    }

    override fun onDestroy() {
        if (typing) ctx.hideKeyboard()
        save()
    }

    companion object {
        private const val TAG = "Notepad"
        private const val SAVE_DELAY_MS = 1500L

        /** The datapad's documents: the DOCS folder ZZZ will wipe. */
        fun docsDir(ctx: ToolContext) = File(ctx.app.filesDir, "DOCS")
    }
}
