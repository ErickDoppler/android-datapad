package com.example.datapad.tools

import android.Manifest
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.datapad.audio.SpectrumFrame
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import org.json.JSONObject
import java.util.Locale
import kotlin.math.ln

/**
 * What the spectrum and the waterfall share: the one microphone stream, the
 * permission, the reasons it may not run, and a log frequency axis.
 *
 * Realtime: listening while RUNNING, the microphone released the moment it
 * is not. [onFrame] runs on the microphone thread.
 *
 * Publishes: peakHz, peakDb, rmsDb (at most 5 times a second).
 */
abstract class MicTool(ctx: ToolContext) : Tool(ctx) {

    protected val mic = ctx.sensors.spectrum

    override fun keepsRunningInPanel() = true // a spectrum or waterfall is a graph being drawn
    private var lease: AutoCloseable? = null
    private val main = Handler(Looper.getMainLooper())

    /** Shown instead of a picture; null while frames arrive. */
    @Volatile
    protected var status: String? = "WAITING"

    @Volatile
    protected var frame: SpectrumFrame? = null

    private var lastPublish = 0L

    init {
        check()
    }

    private fun check(): Boolean = when {
        !mic.present -> {
            status = "NO MIC"
            false
        }
        !mic.permitted -> {
            status = "NO PERMISSION - MENU: ALLOW MIC"
            false
        }
        else -> true
    }

    final override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) start() else stop()
    }

    private fun start() {
        main.removeCallbacks(retry)
        if (lease != null || !check()) return
        status = "LISTENING"
        lease = mic.acquire(0) { onFrame(it) }
        if (!mic.isOpen) {
            // Busy (another app records) or refused: say so and try again later.
            status = mic.failure ?: "MIC UNAVAILABLE"
            lease?.close()
            lease = null
            main.postDelayed(retry, RETRY_MS)
        }
        ctx.redraw(0)
    }

    private val retry = Runnable { if (state.run == Run.RUNNING) start() }

    private fun stop() {
        main.removeCallbacks(retry)
        lease?.close()
        lease = null
        frame = null
        if (status == null) status = "WAITING"
    }

    /** Microphone thread. Subclasses call super first. */
    protected open fun onFrame(f: SpectrumFrame) {
        frame = f
        status = null
        val now = SystemClock.uptimeMillis()
        if (now - lastPublish >= 200) {
            lastPublish = now
            ctx.publish("peakHz", f.peakHz)
            ctx.publish("peakDb", f.peakDb)
            ctx.publish("rmsDb", f.rmsDb)
        }
        ctx.redraw(33)
    }

    override fun onPermissionsChanged() {
        if (lease != null && !mic.permitted) stop()
        if (lease == null && check()) {
            if (state.run == Run.RUNNING) start() else if (status?.startsWith("NO PERMISSION") == true) status = "WAITING"
        }
        ctx.redraw(0)
    }

    override fun menuItems(): List<Pair<String, String>> {
        val items = ArrayList<Pair<String, String>>()
        if (mic.present && !mic.permitted) items += "allow" to "ALLOW MIC"
        return items + extraMenuItems()
    }

    protected open fun extraMenuItems(): List<Pair<String, String>> = emptyList()

    protected open fun onExtraMenu(id: String): Boolean = false

    override fun onMenu(id: String): Boolean {
        if (id == "allow") {
            if (!ctx.askPermissions(Manifest.permission.RECORD_AUDIO)) status = "OPEN THE DESKTOP TO ALLOW"
            return false
        }
        return onExtraMenu(id)
    }

    override fun onDestroy() {
        stop()
    }

    // --------------------------------------------------------------- config

    protected fun config(): JSONObject = try {
        JSONObject(ctx.config)
    } catch (_: Exception) {
        JSONObject()
    }

    protected fun saveConfig(edit: JSONObject.() -> Unit) {
        val o = config()
        o.edit()
        ctx.saveConfig(o.toString())
        ctx.redraw(0)
    }

    // -------------------------------------------------------------- drawing

    protected fun pad(s: ToolStyle) = s.text.textSize * 0.5f

    /**
     * The title, then the peak readout or why there is none: beside the title
     * when it fits, on a line of its own when the area is narrow. Returns the
     * y below the header.
     */
    protected fun drawHeader(c: Canvas, r: RectF, s: ToolStyle, title: String): Float {
        val pad = pad(s)
        var y = r.top + pad - s.dim.ascent()
        c.drawText(title, r.left + pad, y, s.dim)
        val f = frame
        val st = status
        val right = if (st != null || f == null) st ?: "" else String.format(
            Locale.US, "PEAK %s %.0f dB  RMS %.0f", hz(f.peakHz), f.peakDb, f.rmsDb,
        )
        var x = r.left + pad + s.dim.measureText("$title  ")
        if (x + s.text.measureText(right) > r.right - pad) {
            x = r.left + pad
            y += s.text.fontSpacing
        }
        c.drawText(right, x, y, s.text)
        return y + s.text.descent() + pad * 0.5f
    }

    /** x of [hz] across [plot] on the frame's log axis. */
    protected fun xOf(hz: Float, f: SpectrumFrame, plot: RectF): Float =
        plot.left + plot.width() * (ln(hz / f.fMin) / ln(f.fMax / f.fMin))

    /** Frequency labels under [plot], skipping any that would collide. */
    protected fun drawFreqAxis(c: Canvas, plot: RectF, s: ToolStyle, f: SpectrumFrame) {
        val y = plot.bottom - s.dim.ascent() + 2f
        var lastRight = Float.NEGATIVE_INFINITY
        for (hz in FREQ_TICKS) {
            if (hz < f.fMin || hz > f.fMax) continue
            val x = xOf(hz, f, plot)
            c.drawLine(x, plot.bottom - s.text.textSize * 0.3f, x, plot.bottom, s.line)
            val label = tick(hz)
            val w = s.dim.measureText(label)
            val left = (x - w / 2).coerceIn(plot.left, plot.right - w)
            if (left > lastRight + s.dim.textSize * 0.5f) {
                c.drawText(label, left, y, s.dim)
                lastRight = left + w
            }
        }
    }

    companion object {
        const val RETRY_MS = 5_000L
        val FREQ_TICKS = floatArrayOf(20f, 50f, 100f, 200f, 500f, 1_000f, 2_000f, 5_000f, 10_000f, 20_000f)

        /** Axis labels: 50, 500, 5k, 20k. */
        fun tick(v: Float): String = if (v >= 1_000f) "${(v / 1000f).toInt()}k" else v.toInt().toString()

        fun hz(v: Float): String = when {
            v >= 10_000f -> String.format(Locale.US, "%.1fk", v / 1000f)
            v >= 1_000f -> String.format(Locale.US, "%.2fk", v / 1000f)
            else -> String.format(Locale.US, "%.0f Hz", v)
        }
    }
}
