package com.example.datapad.tools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.example.datapad.DatapadApp
import com.example.datapad.files.Encoding
import com.example.datapad.files.Paths
import com.example.datapad.runner.Env
import com.example.datapad.runner.Machine
import com.example.datapad.runner.RunState
import com.example.datapad.runner.RunnerRequest
import com.example.datapad.runner.Sandbox
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject

/**
 * The program runner: one area, one program. The area is the program's screen
 * (640 by 480, fitted into it); its menu opens, runs and stops it. Where the
 * area is not a rectangle, what falls outside its shape is simply not seen.
 */
class RunnerTool(ctx: ToolContext) : Tool(ctx) {

    /** A program runs on in the background: nobody knows what it is for. */
    override fun keepsRunningInPanel() = true

    private val hub = (ctx.app as DatapadApp).runner
    private val main = Handler(Looper.getMainLooper())
    private var sandbox: Sandbox? = null

    /** The program last opened here, kept with the desktop; it is not run by itself. */
    private var program = ""
    private var table = Encoding.UTF8

    private val bitmap = Bitmap.createBitmap(Machine.WIDTH, Machine.HEIGHT, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(Machine.PAGE)
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val all = Rect(0, 0, Machine.WIDTH, Machine.HEIGHT)

    /** Where the screen was last drawn, to find the program's point under a finger. */
    private val screen = RectF()
    private var drawnVersion = 0
    private var drawnMachine: Machine? = null
    private var ticking = false
    private var full = false

    private val lift = Runnable { sandbox?.env?.let { it.touch(lastX, lastY, false) } }
    private var lastX = 0
    private var lastY = 0

    /** About thirty looks a second at the program's screen while it runs. */
    private val tick = object : Runnable {
        override fun run() {
            val s = sandbox
            if (s == null || s.state != RunState.RUNNING) {
                ticking = false
                return
            }
            if (s.machine.version != drawnVersion || s.machine !== drawnMachine) ctx.redraw(0)
            main.postDelayed(this, FRAME_MS)
        }
    }

    init {
        try {
            val o = JSONObject(ctx.config)
            program = o.optString("program")
            table = Encoding.values().firstOrNull { it.name == o.optString("table") } ?: Encoding.UTF8
        } catch (_: Exception) {
        }
        if (program.isNotEmpty()) sandbox()?.load(program)
    }

    private fun sandbox(): Sandbox? {
        sandbox?.let { return it }
        val made = hub.sandbox(ctx.areaId)
        full = made == null
        made?.let {
            it.table = table
            it.onChange = ::changed
            sandbox = it
        }
        return made
    }

    private fun changed() {
        val s = sandbox ?: return
        ctx.publish("state", s.state.name.lowercase())
        ctx.publish("program", s.path?.let { Paths.name(it) } ?: "")
        if (s.state == RunState.RUNNING && !ticking) {
            ticking = true
            main.post(tick)
        }
        ctx.redraw(0)
    }

    private fun save() {
        ctx.saveConfig(JSONObject().put("program", program).put("table", table.name).toString())
    }

    private fun openAndRun(path: String) {
        val s = sandbox() ?: return
        program = path
        save()
        s.load(path)
        s.run()
    }

    private fun choose() {
        ctx.openWindow(RunnerRequest.Open(::openAndRun))
    }

    // ------------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> {
        val items = arrayListOf("open" to "OPEN AND RUN")
        val s = sandbox
        if (s?.path != null) {
            if (s.state != RunState.RUNNING) items += "run" to "RUN"
            if (s.state == RunState.RUNNING) items += "pause" to "PAUSE"
            if (s.running) items += "stop" to "STOP"
            items += "edit" to "EDIT"
            items += "keys" to "KEYBOARD"
            items += "drive" to "BROWSE DRIVE"
            items += "dump" to "DUMP RAM"
            items += "clear" to "CLEAR RAM"
        }
        items += "font" to "FONT: ${table.label}"
        return items
    }

    override fun onMenu(id: String): Boolean {
        val s = sandbox
        when (id) {
            "open" -> choose()
            "run" -> s?.run()
            "pause" -> s?.pause()
            "stop" -> s?.stop()
            "edit" -> s?.path?.let { ctx.openWindow(RunnerRequest.Edit(it)) }
            // After the menu has closed: opening it takes the keyboard away.
            "keys" -> main.post { ctx.showKeyboard() }
            "drive" -> s?.let { ctx.openWindow(RunnerRequest.Browse(it.drive)) }
            "dump" -> s?.let { ctx.openWindow(RunnerRequest.Dump(it)) }
            "clear" -> s?.clearRam()
            "font" -> {
                table = TABLES[(TABLES.indexOf(table) + 1) % TABLES.size]
                s?.table = table
                save()
                return true
            }
        }
        return false
    }

    /** Other areas may drive it: "run", "pause", "stop". */
    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "run" -> sandbox?.run()
            "pause" -> sandbox?.pause()
            "stop" -> sandbox?.stop()
        }
    }

    // ------------------------------------------------------------------ input

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        val s = sandbox
        if (s?.path == null) {
            if (kind == TouchKind.TAP) choose()
            return false
        }
        if (screen.width() <= 0) return false
        lastX = ((x - screen.left) * Machine.WIDTH / screen.width()).toInt()
        lastY = ((y - screen.top) * Machine.HEIGHT / screen.height()).toInt()
        main.removeCallbacks(lift)
        when (kind) {
            TouchKind.TAP -> {
                s.env.touch(lastX, lastY, true)
                main.postDelayed(lift, TAP_MS)
                // A program that reads touches and no keys is not covered by a keyboard.
                if (!s.env.wantsTouch || s.env.wantsKeys) ctx.showKeyboard()
            }
            TouchKind.DRAG_START, TouchKind.DRAG -> s.env.touch(lastX, lastY, true)
            TouchKind.DRAG_END -> s.env.touch(lastX, lastY, false)
        }
        return true
    }

    override fun onText(text: String) {
        sandbox?.env?.type(text)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        val s = sandbox ?: return false
        if (ctrl) {
            if (keyCode != KeyEvent.KEYCODE_C) return false
            s.stop()
            return true
        }
        val code = when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> Env.ENTER
            KeyEvent.KEYCODE_DEL -> Env.BACKSPACE
            KeyEvent.KEYCODE_DPAD_UP -> Env.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> Env.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> Env.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> Env.RIGHT
            KeyEvent.KEYCODE_ESCAPE -> Env.ESCAPE
            KeyEvent.KEYCODE_TAB -> 9
            else -> return false
        }
        s.env.type(code.toChar().toString())
        return true
    }

    // ------------------------------------------------------------------- draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val box = sandbox
        if (box?.path == null) {
            val lines = if (full) listOf("RUNNER", "10 PROGRAMS ARE LOADED") else listOf("RUNNER", "TAP TO OPEN A PROGRAM")
            var y = r.centerY() - s.text.fontSpacing * (lines.size - 1) / 2
            for (line in lines) {
                val paint = if (y < r.centerY()) s.text else s.dim
                com.example.datapad.ui.TextFit.centred(c, line, r.centerX(), y, r.width() - s.text.textSize, paint)
                y += paint.fontSpacing
            }
            return
        }
        val status = when (box.state) {
            RunState.RUNNING -> null
            else -> listOfNotNull(box.path?.let { Paths.name(it) }, box.dialect?.label, STATUS[box.state]).joinToString("  ")
        }
        val bottom = minOf(r.bottom, ctx.keyboardTop).coerceAtLeast(r.top + r.height() / 4)
        val foot = if (status == null) 0f else s.dim.fontSpacing
        val gap = 3f
        val w = r.width() - gap * 2
        val h = bottom - r.top - gap * 2 - foot
        if (w <= 8 || h <= 8) return
        val scale = minOf(w / Machine.WIDTH, h / Machine.HEIGHT)
        val sw = Machine.WIDTH * scale
        val sh = Machine.HEIGHT * scale
        val left = r.centerX() - sw / 2
        val top = r.top + gap + (h - sh) / 2
        screen.set(left, top, left + sw, top + sh)

        val machine = box.machine
        val version = machine.version
        if (version != drawnVersion || machine !== drawnMachine) {
            machine.picture(pixels)
            bitmap.setPixels(pixels, 0, Machine.WIDTH, 0, 0, Machine.WIDTH, Machine.HEIGHT)
            drawnVersion = version
            drawnMachine = machine
        }
        c.drawBitmap(bitmap, all, screen, smooth)
        c.drawRect(screen.left - 1, screen.top - 1, screen.right + 1, screen.bottom + 1, s.line)
        if (status != null) {
            val fits = s.dim.breakText(status, true, w, null)
            c.drawText(status.take(fits), left, screen.bottom + s.dim.fontSpacing * 0.9f, s.dim)
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        main.removeCallbacks(lift)
        sandbox?.onChange = {}
        sandbox = null
        hub.drop(ctx.areaId)
    }

    private companion object {
        const val FRAME_MS = 33L
        const val TAP_MS = 180L
        val TABLES = listOf(Encoding.UTF8, Encoding.CP866, Encoding.CP1251)
        val STATUS = mapOf(
            RunState.STOPPED to "STOPPED", RunState.PAUSED to "PAUSED", RunState.ENDED to "ENDED", RunState.FAILED to "ERROR",
        )
    }
}
