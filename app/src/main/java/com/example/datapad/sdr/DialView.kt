package com.example.datapad.sdr

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The radio as an old tuning dial: a ruler of frequencies slides under a fixed needle, a big
 * readout above, a signal meter and the few controls that matter below. Drag the ruler to tune,
 * tap it to jump. The menu holds the rest of the setup (preset, mode, step, bandwidth, gain,
 * squelch), so this one area can be the whole radio's face.
 */
class DialView(rx: SdrReceiver, opts: Opts) : SdrView(rx, opts) {

    override val title = "RADIO DIAL"

    private val scale = RectF()
    private val buttons = ArrayList<Pair<RectF, () -> Unit>>()
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private var stepIndex = opts.int("step", -1)
    private var preset = opts.int("preset", 0).coerceIn(0, FreqView.PRESETS.size - 1)
    private var drag = false
    private var dragFrom = 0L
    private var dragX = 0f
    private var pxPerStep = 8f

    /** The tuning step in Hz: the user's choice, else what the mode's channels sit on. */
    private fun step(): Long {
        if (stepIndex in STEPS.indices) return STEPS[stepIndex]
        return when (rx.settings.mode) { Mode.WFM -> 100_000L; Mode.NFM -> 12_500L; Mode.AM -> 5_000L; else -> 1_000L }
    }

    private fun fit(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint, align: Paint.Align, size: Float = from.textSize) {
        if (maxW < 2f || text.isEmpty()) return
        tp.set(from)
        tp.textSize = size
        tp.textAlign = align
        val w = tp.measureText(text)
        if (w > maxW) tp.textSize = size * maxW / w
        c.drawText(text, x, base, tp)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val st = rx.settings
        val top = header(c, r, s, "${st.mode.label}")
        val pad = s.text.textSize * 0.5f
        val w = r.width() - pad * 2
        val h = r.bottom - pad - top
        if (h < s.text.textSize * 4 || w < s.text.textSize * 4) return
        val on = rx.status == SdrReceiver.Status.ON
        buttons.clear()

        // Four bands of the area, by height: the readout, the ruler, the meter, the buttons.
        val readH = h * 0.34f; val rulerH = h * 0.30f; val meterH = h * 0.14f
        val read = RectF(r.left + pad, top, r.right - pad, top + readH)
        scale.set(r.left + pad, read.bottom, r.right - pad, read.bottom + rulerH)
        val meter = RectF(r.left + pad, scale.bottom + pad * 0.3f, r.right - pad, scale.bottom + meterH)
        val row = RectF(r.left + pad, meter.bottom + pad * 0.3f, r.right - pad, r.bottom - pad)

        // The readout: MHz, big, then the bandwidth and the step small beside it.
        val mhzText = String.format(Locale.US, if (st.freqHz % 1000L == 0L) "%.3f" else "%.4f", st.freqHz / 1e6)
        val big = Paint(s.big)
        val subH = s.dim.fontSpacing * 1.15f
        val avail = read.height() - subH
        big.textSize = min(avail * 0.9f, s.big.textSize * 1.6f)
        fit(c, "$mhzText MHz", read.centerX(), read.top + avail / 2 - (big.ascent() + big.descent()) / 2, read.width(), big, Paint.Align.CENTER)
        val sub = "${st.mode.label} ${bw(st.bandwidthHz)}   STEP ${stepText(step())}"
        fit(c, sub, read.centerX(), read.bottom - s.dim.descent(), read.width(), s.dim, Paint.Align.CENTER)

        drawRuler(c, s, st.freqHz)
        drawMeter(c, s, st, meter, on)
        drawButtons(c, s, row, st)
    }

    private fun stepText(hz: Long) = if (hz >= 1000) String.format(Locale.US, "%.1fk", hz / 1000f).replace(".0k", "k") else "${hz}"

    private fun bw(hz: Int) = if (hz >= 1000) String.format(Locale.US, "%.1fk", hz / 1000f).replace(".0k", "k") else "$hz"

    private fun drawRuler(c: Canvas, s: ToolStyle, f: Long) {
        val step = step()
        val visible = 56
        pxPerStep = scale.width() / visible
        val cx = scale.centerX()
        c.save()
        c.clipRect(scale)
        // The ticks: every step small, every fifth taller, every tenth labelled.
        val base = scale.bottom - s.dim.fontSpacing * 1.1f
        val first = Math.floorDiv(f - (visible / 2 + 2) * step, step) * step
        var k = 0
        var hz = first
        while (k < visible + 6) {
            val x = cx + (hz - f).toFloat() / step * pxPerStep
            val n = Math.floorMod(hz / step, 10L)
            val len = when (n) { 0L -> 0.55f; 5L -> 0.38f; else -> 0.22f }
            val tickH = (base - scale.top) * len
            p.style = Paint.Style.STROKE
            p.strokeWidth = if (n == 0L) 3f else 2f
            p.color = s.line.color; p.alpha = if (n == 0L) 220 else 130
            c.drawLine(x, base, x, base - tickH, p)
            if (n == 0L && x > scale.left + pxPerStep * 2 && x < scale.right - pxPerStep * 2) {
                val label = String.format(Locale.US, if (step >= 100_000L) "%.1f" else if (step >= 1000L) "%.3f" else "%.4f", hz / 1e6)
                fit(c, label, x, scale.bottom - s.dim.descent(), pxPerStep * 9f, s.dim, Paint.Align.CENTER)
            }
            hz += step
            k++
        }
        p.alpha = 255
        // The preset stations the band has, as small marks along the ruler.
        for (pr in FreqView.PRESETS) {
            val x = cx + (pr.hz - f).toFloat() / step * pxPerStep
            if (x < scale.left || x > scale.right) continue
            p.style = Paint.Style.FILL; p.color = s.fill.color; p.alpha = 160
            path.reset()
            path.moveTo(x - 5f, base + 2f); path.lineTo(x + 5f, base + 2f); path.lineTo(x, base - 7f); path.close()
            c.drawPath(path, p)
        }
        // The needle: fixed in the middle, in the needle colour so it stands apart from the ruler.
        p.alpha = 255
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(3f, s.text.textSize * 0.14f)
        p.color = s.needle.color
        p.strokeCap = Paint.Cap.ROUND
        c.drawLine(cx, scale.top + s.text.textSize * 0.5f, cx, base, p)
        p.style = Paint.Style.FILL
        path.reset()
        val a = s.text.textSize * 0.45f
        path.moveTo(cx - a, scale.top); path.lineTo(cx + a, scale.top); path.lineTo(cx, scale.top + a * 1.4f); path.close()
        c.drawPath(path, p)
        c.restore()
        c.drawRect(scale, s.line)
    }

    private fun drawMeter(c: Canvas, s: ToolStyle, st: SdrReceiver.Settings, box: RectF, on: Boolean) {
        val level = (rx.lastFrame?.levelDb ?: -120f).takeIf { on } ?: -120f
        val bar = RectF(box.left, box.top + box.height() * 0.45f, box.right, box.bottom - box.height() * 0.1f)
        val labelBase = box.top + box.height() * 0.34f
        fit(c, if (on) "${level.roundToInt()} dB" else "OFF", box.left, labelBase, box.width() * 0.4f, s.dim, Paint.Align.LEFT)
        c.drawRect(bar, s.line)
        p.style = Paint.Style.FILL; p.color = s.fill.color; p.alpha = if (rx.lastFrame?.open != false) 255 else 90
        val x = bar.left + bar.width() * ((level + 100f) / 100f).coerceIn(0f, 1f)
        c.drawRect(bar.left, bar.top, x, bar.bottom, p)
        p.alpha = 255
        // A pointer at the level, and the squelch as a plain tick.
        p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = s.needle.color
        c.drawLine(x, bar.top - 3f, x, bar.bottom + 3f, p)
        val sx = bar.left + bar.width() * ((st.squelchDb + 100f) / 100f).coerceIn(0f, 1f)
        p.strokeWidth = 2f; p.color = s.text.color; p.alpha = if (st.squelchOn) 255 else 110
        c.drawLine(sx, bar.top, sx, bar.bottom, p)
        p.alpha = 255
        fit(c, "SQL ${if (st.squelchOn) "${st.squelchDb} dB" else "OFF"}   VOL ${st.volume}", box.right, labelBase, box.width() * 0.55f, s.dim, Paint.Align.RIGHT)
    }

    private fun drawButtons(c: Canvas, s: ToolStyle, row: RectF, st: SdrReceiver.Settings) {
        if (row.height() < s.text.textSize * 1.2f) return
        val labels = listOf(
            (if (rx.power) "OFF" else "ON") to { rx.setPower(!rx.power) },
            "MODE" to { cycleMode() },
            "STEP" to { cycleStep() },
            "VOL-" to { rx.update { it.copy(volume = (it.volume - 10).coerceAtLeast(0)) } },
            "VOL+" to { rx.update { it.copy(volume = (it.volume + 10).coerceAtMost(100)) } },
        )
        val gap = s.text.textSize * 0.3f
        val bw = (row.width() - gap * (labels.size - 1)) / labels.size
        for ((i, pair) in labels.withIndex()) {
            val b = RectF(row.left + i * (bw + gap), row.top, row.left + i * (bw + gap) + bw, row.bottom)
            if (i == 0 && rx.power) {
                p.style = Paint.Style.FILL; p.color = s.fill.color; p.alpha = 60
                c.drawRect(b, p)
                p.alpha = 255
            }
            c.drawRect(b, s.line)
            fit(c, pair.first, b.centerX(), centered(s.text, b.centerY()), b.width() - gap * 2, s.text, Paint.Align.CENTER)
            buttons += b to pair.second
        }
    }

    private fun cycleMode() {
        val all = Mode.values()
        rx.setMode(all[(rx.settings.mode.ordinal + 1) % all.size])
    }

    private fun cycleStep() {
        stepIndex = if (stepIndex < 0) 0 else if (stepIndex + 1 >= STEPS.size) -1 else stepIndex + 1
        opts.put("step", stepIndex)
    }

    // ---------------------------------------------------------------- touch

    override fun touch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                val b = buttons.firstOrNull { it.first.contains(x, y) }
                if (b != null) b.second()
                else if (scale.contains(x, y)) tuneTo(x)
            }
            TouchKind.DRAG_START -> {
                drag = scale.contains(x, y)
                dragFrom = rx.settings.freqHz
                dragX = x
                return drag
            }
            TouchKind.DRAG -> if (drag) {
                val steps = (dragX - x) / pxPerStep
                val step = step()
                rx.tune(Math.round((dragFrom + steps * step) / step.toDouble()) * step)
            }
            TouchKind.DRAG_END -> drag = false
        }
        return true
    }

    private fun tuneTo(x: Float) {
        val step = step()
        val hz = rx.settings.freqHz + ((x - scale.centerX()) / pxPerStep * step).toLong()
        rx.tune(Math.round(hz / step.toDouble()) * step)
    }

    // ---------------------------------------------------------------- setup

    override fun menu(): List<Pair<String, String>> {
        val st = rx.settings
        return listOf(
            "preset" to "PRESET: ${FreqView.PRESETS[preset].name}",
            "mode" to "MODE: ${st.mode.label}",
            "step" to "STEP: ${if (stepIndex < 0) "AUTO " else ""}${stepText(step())}",
            "bwup" to "BANDWIDTH +  (${bw(st.bandwidthHz)})",
            "bwdown" to "BANDWIDTH -",
            "gain" to "GAIN: ${if (st.gainAuto) "AUTO" else "${st.gainDb} dB"} > NEXT",
            "sql" to "SQUELCH: ${if (st.squelchOn) "ON ${st.squelchDb} dB" else "OFF"} > ${if (st.squelchOn) "OFF" else "ON"}",
            "sqlup" to "SQUELCH LEVEL +5",
            "sqldown" to "SQUELCH LEVEL -5",
        )
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "preset" -> {
                preset = (preset + 1) % FreqView.PRESETS.size
                opts.put("preset", preset)
                val p = FreqView.PRESETS[preset]
                rx.setMode(p.mode)
                rx.tune(p.hz)
            }
            "mode" -> cycleMode()
            "step" -> cycleStep()
            "bwup" -> rx.stepWidth(+1)
            "bwdown" -> rx.stepWidth(-1)
            "gain" -> rx.update {
                // AUTO, then 10..50 dB in 10 dB steps, then AUTO again.
                if (it.gainAuto) it.copy(gainAuto = false, gainDb = 10)
                else if (it.gainDb >= 50) it.copy(gainAuto = true)
                else it.copy(gainDb = it.gainDb + 10)
            }
            "sql" -> rx.update { it.copy(squelchOn = !it.squelchOn) }
            "sqlup" -> rx.update { it.copy(squelchDb = min(0, it.squelchDb + 5)) }
            "sqldown" -> rx.update { it.copy(squelchDb = max(-100, it.squelchDb - 5)) }
        }
        return true
    }

    companion object {
        val STEPS = longArrayOf(100_000L, 50_000L, 25_000L, 12_500L, 10_000L, 5_000L, 1_000L, 500L, 100L)
    }
}
