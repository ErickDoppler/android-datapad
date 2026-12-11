package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.example.datapad.DatapadService
import com.example.datapad.sdr.DialView
import com.example.datapad.sdr.FftView
import com.example.datapad.sdr.FreqView
import com.example.datapad.sdr.Mode
import com.example.datapad.sdr.Opts
import com.example.datapad.sdr.ParamsView
import com.example.datapad.sdr.SdrReceiver
import com.example.datapad.sdr.SdrView
import com.example.datapad.sdr.WaterfallView
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale
import org.json.JSONObject

/** Display options kept in an area's own config, under [prefix]. */
private class JsonOpts(private val ctx: ToolContext, private val prefix: String) : Opts {
    private fun json() = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
    override fun int(key: String, default: Int) = json().optInt(prefix + key, default)
    override fun put(key: String, value: Int) {
        ctx.saveConfig(json().put(prefix + key, value).toString())
    }
}

/**
 * The radio itself: an on/off button that is also the receiver. Its other
 * four areas (spectrum, waterfall, frequency, settings) attach to the one
 * receiver the app has, so there is no wiring between areas to get wrong.
 *
 * With no other radio area on the desktop a tap opens a panel with the whole
 * radio in it; with them, a tap is the power switch.
 *
 * The receiver starts OFF and is switched off whenever this area stops. No
 * hardware, network or sound is touched until the user turns it on, and a
 * made-up band is captioned SIMULATED wherever it shows.
 *
 * Config: the receiver's settings (freq, mode, bw, gain, ppm, sql, vol, sim,
 * host, port) and the full radio's display options under "p." keys.
 * Publishes: role, on, freq, mode, level. Commands: power (on), tune (hz),
 * mode (name).
 */
class RadioTool(ctx: ToolContext) : Tool(ctx) {

    private val rx = ctx.sensors.sdr

    override fun keepsRunningInPanel() = rx.power
    private val main = Handler(Looper.getMainLooper())

    private val changes = rx.addChangeListener { main.post(::changed) }
    private val saveLater = Runnable { saveSettings() }

    // The full radio, built when its panel opens.
    private var views: List<SdrView>? = null
    private var viewBoxes = List(4) { RectF() }
    private var frames: AutoCloseable? = null
    private var grab = -1
    private val powerBox = RectF()
    private val sourceBox = RectF()
    private val addrBox = RectF()
    private val optionsBox = RectF()
    private var optionsOpen = false
    private val optionRows = ArrayList<Triple<RectF, Int, String>>()
    private var typing = false
    private val addr = StringBuilder()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    init {
        restore()
        ctx.publish("role", ROLE)
        publish()
    }

    private fun restore() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { return }
        if (!o.has("freq")) return
        val d = SdrReceiver.Settings()
        val mode = Mode.of(o.optString("mode"))
        val freq = o.optLong("freq", d.freqHz).coerceIn(SdrReceiver.MIN_HZ, SdrReceiver.MAX_HZ)
        rx.update {
            it.copy(
                freqHz = freq, centerHz = freq - SdrReceiver.OFFSET_HZ, mode = mode,
                bandwidthHz = mode.nearest(o.optInt("bw", mode.defaultWidth)),
                gainAuto = o.optBoolean("gainAuto", true), gainDb = o.optInt("gain", d.gainDb).coerceIn(0, 50),
                ppm = o.optInt("ppm", 0).coerceIn(-100, 100),
                squelchOn = o.optBoolean("sqlOn", false), squelchDb = o.optInt("sql", d.squelchDb).coerceIn(-100, 0),
                volume = o.optInt("vol", d.volume).coerceIn(0, 100),
                simulated = o.optBoolean("sim", true),
                host = o.optString("host", d.host).ifEmpty { d.host }, port = o.optInt("port", d.port).coerceIn(1, 65535),
            )
        }
    }

    private fun saveSettings() {
        val s = rx.settings
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("freq", s.freqHz).put("mode", s.mode.name).put("bw", s.bandwidthHz)
            .put("gainAuto", s.gainAuto).put("gain", s.gainDb).put("ppm", s.ppm)
            .put("sqlOn", s.squelchOn).put("sql", s.squelchDb).put("vol", s.volume)
            .put("sim", s.simulated).put("host", s.host).put("port", s.port)
        ctx.saveConfig(o.toString())
    }

    /** Receiver changed (any thread, handed here). */
    private fun changed() {
        publish()
        main.removeCallbacks(saveLater)
        main.postDelayed(saveLater, 700)
        // Sound with the desktop closed needs the service to say so.
        DatapadService.useMedia(this, rx.power)
        ctx.redraw(0)
    }

    private fun publish() {
        val s = rx.settings
        ctx.publish("on", rx.status == SdrReceiver.Status.ON)
        ctx.publish("freq", s.freqHz)
        ctx.publish("mode", s.mode.label)
        ctx.publish("level", rx.lastFrame?.levelDb?.toInt() ?: -120)
    }

    private fun others(): Int = ctx.bus.snapshot().count { it.key.endsWith(".role") && it.value == VIEW_ROLE }

    private fun toggle() {
        if (rx.power) {
            rx.setPower(false)
        } else if (state.run != Run.RUNNING) {
            note = "MENU: GO, THEN POWER"
        } else {
            note = null
            rx.setPower(true)
        }
        ctx.redraw(0)
    }

    private var note: String? = null

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run != Run.RUNNING) rx.setPower(false)
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "power" -> if (state.run == Run.RUNNING) rx.setPower(args["on"] != false)
            "tune" -> (args["hz"] as? Number)?.let { rx.tune(it.toLong()) }
            "mode" -> rx.setMode(Mode.of(args["name"]?.toString()?.uppercase(Locale.US)))
        }
    }

    // ------------------------------------------------------------- the area

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) {
            if (others() == 0) ctx.openPanel() else toggle()
        }
        return false
    }

    override fun menuItems() = listOf(
        "power" to if (rx.power) "POWER OFF" else "POWER ON",
        "full" to "FULL RADIO",
        "source" to "SOURCE: ${if (rx.settings.simulated) "SIMULATED" else "RTL-TCP"}",
        "address" to "SERVER: ${rx.settings.host}:${rx.settings.port}",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "power" -> toggle()
            "full" -> ctx.openPanel()
            "source" -> { switchSource(); return true }
            "address" -> ctx.openPanel()
        }
        return false
    }

    private fun switchSource() {
        val was = rx.power
        if (was) rx.setPower(false)
        rx.update { it.copy(simulated = !it.simulated) }
        if (was) rx.setPower(true)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val st = rx.settings
        val on = rx.status == SdrReceiver.Status.ON
        c.drawText("RADIO", r.left + pad, r.top + pad - s.dim.ascent(), s.dim)
        if (on && rx.simulatedNow) {
            val t = "SIMULATED"
            c.drawText(t, r.right - pad - s.dim.measureText(t), r.top + pad - s.dim.ascent(), s.text)
        }
        val labelH = s.text.fontSpacing + s.dim.fontSpacing + pad * 1.5f
        val area = RectF(r.left, r.top + pad + s.dim.fontSpacing, r.right, r.bottom - labelH)
        val rad = minOf(area.width(), area.height()) * 0.36f
        if (rad > 6f) power(c, area.centerX(), area.centerY(), rad, s)
        val line1 = when (rx.status) {
            SdrReceiver.Status.OFF -> "RADIO OFF"
            SdrReceiver.Status.CONNECTING -> "CONNECTING..."
            SdrReceiver.Status.ERROR -> rx.problem
            SdrReceiver.Status.ON -> String.format(Locale.US, "%.3f MHz %s", st.freqHz / 1e6, st.mode.label)
        }
        val hint = if (others() == 0) "TAP: FULL RADIO" else "TAP: POWER"
        val hintBase = r.bottom - pad - s.dim.descent()
        c.drawText(PlayerTool.fit(hint, s.dim, r.width() - pad * 2), r.left + pad, hintBase, s.dim)
        c.drawText(PlayerTool.fit(note ?: line1, s.text, r.width() - pad * 2), r.left + pad, hintBase - s.dim.fontSpacing - s.text.descent(), s.text)
    }

    /** The power symbol: a ring open at the top with a bar through the gap. */
    private fun power(c: Canvas, cx: Float, cy: Float, rad: Float, s: ToolStyle) {
        val on = rx.status == SdrReceiver.Status.ON
        val err = rx.status == SdrReceiver.Status.ERROR
        stroke.strokeWidth = maxOf(3f, rad * 0.14f)
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.color = when {
            err -> RED
            on || rx.status == SdrReceiver.Status.CONNECTING -> s.fill.color
            else -> s.dim.color
        }
        c.drawArc(RectF(cx - rad, cy - rad, cx + rad, cy + rad), 310f, 280f, false, stroke)
        c.drawLine(cx, cy - rad * 1.1f, cx, cy - rad * 0.1f, stroke)
    }

    // --------------------------------------------------------- full radio

    private fun build(): List<SdrView> = views ?: listOf<SdrView>(
        FftView(rx, JsonOpts(ctx, "p.fft.")),
        WaterfallView(rx, JsonOpts(ctx, "p.wf.")),
        FreqView(rx, JsonOpts(ctx, "p.freq.")),
        ParamsView(rx, JsonOpts(ctx, "p.par.")),
    ).also { list ->
        views = list
        frames = rx.addFrameListener { f ->
            for (v in list) v.frame(f)
            ctx.redraw(40)
        }
    }

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        val list = build()
        val pad = s.text.textSize * 0.5f
        val hh = s.text.fontSpacing * 2f
        var x = r.left + pad
        val y = r.top + pad
        powerBox.set(x, y, x + s.text.measureText("POWER OFF") + pad * 3, y + hh)
        button(c, s, powerBox, if (rx.power) "POWER OFF" else "POWER ON", rx.power)
        x = powerBox.right + pad
        val srcLabel = if (rx.settings.simulated) "SOURCE: SIMULATED" else "SOURCE: RTL-TCP"
        sourceBox.set(x, y, x + s.text.measureText("SOURCE: SIMULATED") + pad * 3, y + hh)
        button(c, s, sourceBox, srcLabel, false)
        x = sourceBox.right + pad
        optionsBox.set(r.right - pad - s.text.measureText("OPTIONS") - pad * 3, y, r.right - pad, y + hh)
        button(c, s, optionsBox, "OPTIONS", optionsOpen)
        // The server, only when it matters.
        addrBox.setEmpty()
        if (!rx.settings.simulated) {
            addrBox.set(x, y, optionsBox.left - pad, y + hh)
            val text = if (typing) addr.toString() + "_" else "${rx.settings.host}:${rx.settings.port}"
            c.drawRect(addrBox, s.line)
            c.drawText(PlayerTool.fit(text, s.text, addrBox.width() - pad * 2), addrBox.left + pad, centered(s.text, addrBox.centerY()), s.text)
        } else {
            val t = when (rx.status) {
                SdrReceiver.Status.OFF -> "OFF"
                SdrReceiver.Status.CONNECTING -> "CONNECTING..."
                SdrReceiver.Status.ERROR -> rx.problem
                SdrReceiver.Status.ON -> "SIMULATED"
            }
            c.drawText(PlayerTool.fit(t, s.text, optionsBox.left - x - pad), x, centered(s.text, y + hh / 2), s.text)
        }

        val top = y + hh + pad
        val avail = r.bottom - pad - top
        if (r.width() > r.height() * 1.2f) {
            // Wide: the picture on the left (spectrum over waterfall), the controls on the right.
            val split = r.left + r.width() * 0.58f
            val bottom = top + avail
            viewBoxes[0].set(r.left, top, split, top + avail * 0.45f)
            viewBoxes[1].set(r.left, top + avail * 0.45f, split, bottom)
            viewBoxes[2].set(split, top, r.right, top + avail * 0.42f)
            viewBoxes[3].set(split, top + avail * 0.42f, r.right, bottom)
        } else {
            val share = floatArrayOf(0.27f, 0.30f, 0.19f, 0.24f)
            var yy = top
            for (i in 0 until 4) {
                viewBoxes[i].set(r.left, yy, r.right, yy + avail * share[i])
                yy += avail * share[i]
            }
        }
        for ((i, v) in list.withIndex()) {
            c.save()
            c.clipRect(viewBoxes[i])
            v.draw(c, viewBoxes[i], s)
            c.restore()
            c.drawRect(viewBoxes[i], s.line)
        }
        if (optionsOpen) drawOptions(c, r, s, list)
    }

    private fun button(c: Canvas, s: ToolStyle, b: RectF, label: String, hot: Boolean) {
        if (hot) {
            val p = Paint(s.fill).apply { alpha = 60 }
            c.drawRect(b, p)
        }
        c.drawRect(b, s.line)
        c.drawText(label, b.centerX() - s.text.measureText(label) / 2, centered(s.text, b.centerY()), s.text)
    }

    private fun centered(p: Paint, cy: Float) = cy - (p.ascent() + p.descent()) / 2

    /** Every view's display options in one list, over the radio. */
    private fun drawOptions(c: Canvas, r: RectF, s: ToolStyle, list: List<SdrView>) {
        val pad = s.text.textSize * 0.5f
        val rowH = s.text.fontSpacing * 1.5f
        val items = ArrayList<Triple<Int, String, String>>()
        for ((i, v) in list.withIndex()) for ((id, label) in v.menu()) items.add(Triple(i, id, "${v.title}  $label"))
        val cols = if (items.size * rowH > r.height() * 0.7f) 2 else 1
        val per = (items.size + cols - 1) / cols
        val widest = items.maxOfOrNull { s.text.measureText(it.third) } ?: 0f
        val w = minOf(r.width() - pad * 4, (widest + pad * 3) * cols)
        val box = RectF(r.right - pad - w, optionsBox.bottom + pad, r.right - pad, optionsBox.bottom + pad * 2 + per * rowH)
        val bg = Paint().apply { color = 0xF2000000.toInt() }
        c.drawRect(box, bg)
        c.drawRect(box, s.line)
        optionRows.clear()
        for ((k, it) in items.withIndex()) {
            val col = k / per
            val row = k % per
            val cw = (box.width() - pad) / cols
            val rr = RectF(box.left + pad * 0.5f + col * cw, box.top + pad * 0.5f + row * rowH, box.left + pad * 0.5f + (col + 1) * cw, box.top + pad * 0.5f + (row + 1) * rowH)
            c.drawText(PlayerTool.fit(it.third, s.text, rr.width() - pad), rr.left + pad * 0.5f, centered(s.text, rr.centerY()), s.text)
            optionRows.add(Triple(rr, it.first, it.second))
        }
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        val list = views ?: return false
        if (optionsOpen) {
            if (kind == TouchKind.TAP) {
                val hit = optionRows.firstOrNull { it.first.contains(x, y) }
                if (hit != null) list[hit.second].onMenu(hit.third) else optionsOpen = false
                ctx.redraw(0)
            }
            return false
        }
        when (kind) {
            TouchKind.TAP -> {
                when {
                    powerBox.contains(x, y) -> toggle()
                    sourceBox.contains(x, y) -> switchSource()
                    optionsBox.contains(x, y) -> optionsOpen = true
                    !addrBox.isEmpty && addrBox.contains(x, y) -> startTyping()
                    else -> list.indices.firstOrNull { viewBoxes[it].contains(x, y) }?.let { list[it].touch(kind, x, y) }
                }
                ctx.redraw(0)
            }
            TouchKind.DRAG_START -> {
                grab = list.indices.firstOrNull { viewBoxes[it].contains(x, y) } ?: -1
                if (grab >= 0 && !list[grab].touch(kind, x, y)) grab = -1
                return grab >= 0
            }
            TouchKind.DRAG -> if (grab >= 0) { list[grab].touch(kind, x, y); ctx.redraw(0) }
            TouchKind.DRAG_END -> { if (grab >= 0) list[grab].touch(kind, x, y); grab = -1 }
        }
        return false
    }

    override fun onPanelClosed() {
        if (typing) commitAddress()
        frames?.close()
        frames = null
        views?.forEach { it.close() }
        views = null
        optionsOpen = false
        grab = -1
    }

    // ------------------------------------------------------- the server box

    private fun startTyping() {
        addr.setLength(0)
        addr.append(rx.settings.host).append(':').append(rx.settings.port)
        typing = true
        ctx.showKeyboard()
    }

    private fun commitAddress() {
        typing = false
        ctx.hideKeyboard()
        val t = addr.toString().trim()
        val host = t.substringBeforeLast(':', t).trim()
        val port = t.substringAfterLast(':', "").trim().toIntOrNull()
        if (host.isNotEmpty()) rx.update { it.copy(host = host, port = (port ?: it.port).coerceIn(1, 65535)) }
        ctx.redraw(0)
    }

    override fun onText(text: String) {
        if (!typing || addr.length > 60) return
        addr.append(text)
        ctx.redraw(0)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (!typing) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> if (addr.isNotEmpty()) addr.setLength(addr.length - 1)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { commitAddress(); return true }
            else -> return false
        }
        ctx.redraw(0)
        return true
    }

    override fun onKeyboardClosed() {
        if (typing) commitAddress()
    }

    override fun onDestroy() {
        main.removeCallbacks(saveLater)
        changes.close()
        onPanelClosed()
        rx.setPower(false)
        DatapadService.useMedia(this, false)
    }

    companion object {
        const val ROLE = "sdr"
        const val VIEW_ROLE = "sdrview"
        private const val RED = 0xFFFF2A6D.toInt()
    }
}

/**
 * An area that shows one part of the radio. It attaches to the app's one
 * receiver, so it needs no link to the RADIO area; with none on the desktop it
 * says so. Frames reach it only while it runs, so a halted area costs nothing.
 */
abstract class SdrViewTool(ctx: ToolContext, make: (SdrReceiver, Opts) -> SdrView) : Tool(ctx) {

    protected val rx = ctx.sensors.sdr

    override fun keepsRunningInPanel() = rx.power
    private val view = make(rx, JsonOpts(ctx, ""))
    private var frames: AutoCloseable? = null
    private val changes = rx.addChangeListener { ctx.redraw(0) }

    init {
        ctx.publish("role", RadioTool.VIEW_ROLE)
    }

    override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run && frames == null) {
            frames = rx.addFrameListener { f ->
                view.frame(f)
                ctx.redraw(40)
            }
        } else if (!run) {
            frames?.close()
            frames = null
        }
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        view.draw(c, r, s)
        if (ctx.bus.snapshot().none { it.key.endsWith(".role") && it.value == RadioTool.ROLE }) {
            val t = "NO RADIO AREA"
            val pad = s.text.textSize * 0.5f
            c.drawText(t, r.left + pad, r.bottom - pad - s.text.descent(), s.text)
        }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean = view.touch(kind, x, y)

    override fun menuItems() = view.menu()

    override fun onMenu(id: String): Boolean {
        val keep = view.onMenu(id)
        ctx.redraw(0)
        return keep
    }

    override fun onDestroy() {
        frames?.close()
        changes.close()
        view.close()
    }
}

class SdrFftTool(ctx: ToolContext) : SdrViewTool(ctx, ::FftView)
class SdrWaterfallTool(ctx: ToolContext) : SdrViewTool(ctx, ::WaterfallView)
class SdrFreqTool(ctx: ToolContext) : SdrViewTool(ctx, ::FreqView)
class SdrParamsTool(ctx: ToolContext) : SdrViewTool(ctx, ::ParamsView)
class SdrDialTool(ctx: ToolContext) : SdrViewTool(ctx, ::DialView)
