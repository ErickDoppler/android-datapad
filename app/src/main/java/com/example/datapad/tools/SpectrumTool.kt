package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.datapad.audio.SpectrumAnalyzer
import com.example.datapad.audio.SpectrumFrame
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.max

/**
 * Live spectrum of the microphone, 20 Hz to 22 kHz on a log axis, in dBFS.
 * The curve falls back slowly and a thin line holds each band's peak for a
 * moment; both move by time, not by frame, so a slow phone shows the same
 * motion at fewer steps.
 *
 * Config: "floor" — the bottom of the dB axis (top is always 0 dBFS).
 */
class SpectrumTool(ctx: ToolContext) : MicTool(ctx) {

    private val lock = Any()
    private var level = FloatArray(0)
    private var peak = FloatArray(0)
    private var peakAt = FloatArray(0) // stream time (s) each peak was set
    private var clock = 0f
    private var shown = FloatArray(0)
    private var shownPeak = FloatArray(0)

    private var floorIdx = FLOORS.indexOf(config().optInt("floor", -100)).coerceAtLeast(0)
    private val floorDb get() = FLOORS[floorIdx].toFloat()

    override fun onFrame(f: SpectrumFrame) {
        synchronized(lock) {
            val n = f.db.size
            if (level.size != n) {
                level = FloatArray(n) { SpectrumAnalyzer.FLOOR_DB }
                peak = FloatArray(n) { SpectrumAnalyzer.FLOOR_DB }
                peakAt = FloatArray(n)
            }
            val dt = 1f / f.frameRate
            clock += dt
            for (i in 0 until n) {
                val v = f.db[i]
                level[i] = max(v, level[i] - FALL_DB_S * dt)
                if (v >= peak[i]) {
                    peak[i] = v
                    peakAt[i] = clock
                } else if (clock - peakAt[i] > HOLD_S) {
                    peak[i] = max(v, peak[i] - PEAK_FALL_DB_S * dt)
                }
            }
        }
        super.onFrame(f)
    }

    override fun extraMenuItems() = listOf("floor" to "RANGE: 0 TO ${FLOORS[floorIdx]} dB")

    override fun onExtraMenu(id: String): Boolean {
        if (id != "floor") return false
        floorIdx = (floorIdx + 1) % FLOORS.size
        saveConfig { put("floor", FLOORS[floorIdx]) }
        return true
    }

    private val path = Path()
    private val grid = Paint()
    private val curve = Paint()
    private val area = Paint()
    private val hold = Paint()
    private var styleSrc: Paint? = null

    private fun paints(s: ToolStyle) {
        if (styleSrc === s.fill) return
        styleSrc = s.fill
        grid.set(s.line); grid.alpha = 70
        curve.set(s.fill)
        curve.style = Paint.Style.STROKE
        curve.strokeWidth = max(1.5f, s.text.textSize * 0.08f)
        curve.strokeJoin = Paint.Join.BEVEL // round joins cost a conic per point
        area.set(s.fill); area.style = Paint.Style.FILL; area.alpha = 60
        hold.set(s.text); hold.style = Paint.Style.STROKE; hold.strokeWidth = 1f; hold.alpha = 150
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        paints(s)
        val pad = pad(s)
        val top = drawHeader(c, r, s, "SPECTRUM")
        val f = frame
        val labelW = s.dim.measureText("-100") + pad * 0.5f
        val plot = RectF(r.left + pad + labelW, top + pad * 0.5f, r.right - pad, r.bottom - pad - s.dim.textSize * 1.2f)
        if (plot.width() < 16f || plot.height() < 16f) return
        c.drawRect(plot, s.line)

        // dB grid every 20 dB.
        val lo = floorDb
        fun yOf(db: Float) = plot.bottom - plot.height() * ((db - lo) / -lo).coerceIn(0f, 1f)
        // Every 20 dB when the labels have room, else every 40 or 60: crowded numbers read as one smear.
        val step = listOf(20, 40, 60, 80, 100).firstOrNull { plot.height() * it / -lo >= s.dim.fontSpacing * 1.1f } ?: 100
        var d = 0
        while (d >= lo) {
            val y = yOf(d.toFloat())
            if (d != 0 && d.toFloat() != lo) c.drawLine(plot.left, y, plot.right, y, grid)
            val label = d.toString()
            val ty = (y - (s.dim.ascent() + s.dim.descent()) / 2).coerceIn(plot.top - s.dim.ascent(), plot.bottom)
            c.drawText(label, plot.left - pad * 0.5f - s.dim.measureText(label), ty, s.dim)
            d -= step
        }
        if (f == null) return
        drawFreqAxis(c, plot, s, f)

        synchronized(lock) {
            if (shown.size != level.size) {
                shown = FloatArray(level.size)
                shownPeak = FloatArray(level.size)
            }
            System.arraycopy(level, 0, shown, 0, level.size)
            System.arraycopy(peak, 0, shownPeak, 0, peak.size)
        }
        val n = shown.size
        if (n < 2) return

        c.save()
        c.clipRect(plot)
        // Fewer points than columns where the plot is narrow: each takes the loudest it covers.
        val pts = minOf(n, max(2, plot.width().toInt() / 2))
        path.reset()
        for (p in 0 until pts) {
            val v = bandMax(shown, p, pts)
            val x = plot.left + plot.width() * (p + 0.5f) / pts
            if (p == 0) path.moveTo(plot.left, yOf(v)) else path.lineTo(x, yOf(v))
        }
        path.lineTo(plot.right, yOf(bandMax(shown, pts - 1, pts)))
        c.drawPath(path, curve)
        path.lineTo(plot.right, plot.bottom)
        path.lineTo(plot.left, plot.bottom)
        path.close()
        c.drawPath(path, area)

        path.reset()
        for (p in 0 until pts) {
            val x = plot.left + plot.width() * (p + 0.5f) / pts
            val y = yOf(bandMax(shownPeak, p, pts))
            if (p == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        c.drawPath(path, hold)

        // Mark the strongest frequency when it stands out of the floor.
        if (f.peakDb > lo + 10f) {
            val x = xOf(f.peakHz, f, plot)
            c.drawLine(x, plot.top, x, plot.bottom, grid)
            val label = String.format(Locale.US, "%s", hz(f.peakHz))
            val w = s.dim.measureText(label)
            val tx = if (x + pad * 0.3f + w < plot.right) x + pad * 0.3f else x - pad * 0.3f - w
            c.drawText(label, tx, plot.top - s.dim.ascent() + pad * 0.2f, s.dim)
        }
        c.restore()
    }

    private fun bandMax(a: FloatArray, p: Int, pts: Int): Float {
        val n = a.size
        val i0 = p * n / pts
        val i1 = max(i0 + 1, (p + 1) * n / pts)
        var m = SpectrumAnalyzer.FLOOR_DB
        for (i in i0 until minOf(i1, n)) m = max(m, a[i])
        return m
    }

    private companion object {
        val FLOORS = intArrayOf(-120, -100, -80, -60)
        const val FALL_DB_S = 60f
        const val HOLD_S = 1.5f
        const val PEAK_FALL_DB_S = 20f
    }
}
