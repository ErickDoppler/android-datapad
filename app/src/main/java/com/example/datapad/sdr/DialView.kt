package com.example.datapad.sdr

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * The radio as a panel set, after an aircraft COM radio: a lit LCD with the frequency (one digit
 * underlined), and round buttons. Top row: ◄ ► pick the digit, ▲ ▼ change it. Under the screen:
 * volume up and down, squelch up and down. The power button sits at the top left. The menu has the
 * mode (NFM, AM and the rest), the channel width, a preset and the gain.
 *
 * The LCD is lit only while the radio is on; off, it is the dark glass with the frequency faint.
 */
class DialView(rx: SdrReceiver, opts: Opts) : SdrView(rx, opts) {

    override val title = "RADIO"

    private class Key(val box: RectF, val action: () -> Unit)

    private val keys = ArrayList<Key>()
    private val cells = Array(DIGITS) { RectF() }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var digit = opts.int("digit", 4).coerceIn(0, DIGITS - 1)
    private var preset = opts.int("preset", 0).coerceIn(0, FreqView.PRESETS.size - 1)
    private val actBox = RectF()
    /** The standby frequency: what the digit keys edit, and what SWAP makes active. */
    private var standby = opts.int("sby", 0).toLong().takeIf { it in SdrReceiver.MIN_HZ..SdrReceiver.MAX_HZ } ?: 0L

    private fun fit(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint, align: Paint.Align) {
        if (maxW < 2f || text.isEmpty()) return
        tp.set(from)
        tp.textAlign = align
        val w = tp.measureText(text)
        if (w > maxW) tp.textSize = from.textSize * maxW / w
        c.drawText(text, x, base, tp)
    }

    /** One digit's place in Hz: index 3 is the units of MHz, 4 the hundreds of kHz. */
    private fun place(i: Int): Long {
        var v = 1000L
        repeat(6 - i) { v *= 10 }
        return v
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val st = rx.settings
        val top = header(c, r, s)
        val pad = s.text.textSize * 0.5f
        val w = r.width() - pad * 2
        val h = r.bottom - pad - top
        if (h < s.text.textSize * 4 || w < s.text.textSize * 6) return
        val on = rx.status == SdrReceiver.Status.ON
        keys.clear()

        // A small, squarish area (a quarter of the screen's height) cannot hold ten finger-sized keys:
        // it keeps the five that tune, and volume, squelch and the swap move to the menu.
        if (w < s.text.textSize * 13f) {
            val rowH = min(h * 0.26f, w / 5f)
            val rowTop = RectF(r.left + pad, top, r.right - pad, top + rowH)
            drawLcd(c, s, RectF(r.left + pad, rowTop.bottom + pad * 0.4f, r.right - pad, r.bottom - pad), st, on)
            val rad = rowH * 0.46f
            val cy = rowTop.centerY()
            val five = listOf(
                GLYPH_POWER to { rx.setPower(!rx.power) },
                GLYPH_LEFT to { moveDigit(-1) }, GLYPH_RIGHT to { moveDigit(+1) },
                GLYPH_UP to { nudge(+1) }, GLYPH_DOWN to { nudge(-1) },
            )
            for ((k, g) in five.withIndex()) {
                val x = rowTop.left + w * (k + 0.5f) / 5f
                roundKey(c, s, RectF(x - rad, cy - rad, x + rad, cy + rad), g.first == GLYPH_POWER && on, g.first, g.second)
            }
            return
        }

        // Three bands by height: the top buttons, the screen, the lower buttons.
        val rowH = h * 0.21f
        val rowTop = RectF(r.left + pad, top, r.right - pad, top + rowH)
        val lcd = RectF(r.left + pad, rowTop.bottom + pad * 0.4f, r.right - pad, r.bottom - pad - rowH - pad * 0.4f)
        val rowBot = RectF(r.left + pad, lcd.bottom + pad * 0.4f, r.right - pad, r.bottom - pad)

        drawLcd(c, s, lcd, st, on)

        // Top row: power at the left, then digit left / right, value up / down, and the swap.
        val rad = min(rowH * 0.42f, w / 14f)
        val cy = rowTop.centerY()
        roundKey(c, s, RectF(rowTop.left, cy - rad, rowTop.left + rad * 2, cy + rad), on, GLYPH_POWER) { rx.setPower(!rx.power) }
        val top5 = listOf(
            GLYPH_LEFT to { moveDigit(-1) }, GLYPH_RIGHT to { moveDigit(+1) },
            GLYPH_UP to { nudge(+1) }, GLYPH_DOWN to { nudge(-1) },
            GLYPH_SWAP to { swap() },
        )
        val span = w - rad * 2.6f
        for ((k, g) in top5.withIndex()) {
            val x = rowTop.left + rad * 2.6f + span * (k + 0.5f) / 5f
            roundKey(c, s, RectF(x - rad, cy - rad, x + rad, cy + rad), false, g.first, g.second)
        }

        // Lower row: volume then squelch, each pair named underneath.
        val by = rowBot.top + rowBot.height() * 0.42f
        val low = listOf(GLYPH_UP to { vol(+10) }, GLYPH_DOWN to { vol(-10) }, GLYPH_UP to { sql(+5) }, GLYPH_DOWN to { sql(-5) })
        val bslot = w / 4f
        for ((k, g) in low.withIndex()) {
            val x = rowBot.left + bslot * (k + 0.5f)
            roundKey(c, s, RectF(x - rad, by - rad, x + rad, by + rad), false, g.first, g.second)
        }
        val lbl = rowBot.bottom - s.dim.descent()
        fit(c, "VOL", rowBot.left + bslot, lbl, bslot * 1.6f, s.dim, Paint.Align.CENTER)
        fit(c, "SQL", rowBot.left + bslot * 3, lbl, bslot * 1.6f, s.dim, Paint.Align.CENTER)
    }

    private fun drawLcd(c: Canvas, s: ToolStyle, lcd: RectF, st: SdrReceiver.Settings, on: Boolean) {
        val accent = s.fill.color
        // The bezel round the glass.
        p.style = Paint.Style.FILL; p.color = 0xFF080808.toInt()
        val bezel = RectF(lcd.left - 6f, lcd.top - 6f, lcd.right + 6f, lcd.bottom + 6f)
        c.drawRoundRect(bezel, 14f, 14f, p)
        // Lit glass: a pale tint of the theme with dark characters. Off: dark glass, faint characters.
        val ink = if (on) 0xFF0B2233.toInt() else (accent and 0x00FFFFFF) or 0x66000000
        p.style = Paint.Style.FILL
        p.color = if (on) blend(accent, Color.WHITE, 0.62f) else (accent and 0x00FFFFFF) or 0x22000000
        c.drawRoundRect(lcd, 8f, 8f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = s.line.color
        c.drawRoundRect(lcd, 8f, 8f, p)

        val pad = s.text.textSize * 0.6f
        val inner = RectF(lcd.left + pad, lcd.top + pad * 0.5f, lcd.right - pad, lcd.bottom - pad * 0.5f)
        val narrow = lcd.width() < s.text.textSize * 13f
        val lineH = inner.height() * (if (narrow) 0.31f else 0.36f)
        val big = Paint(s.big)
        val small = Paint(s.text)
        small.color = ink
        small.textSize = min(small.textSize, (inner.height() - lineH * 2) * 0.55f)

        val sby = standbyHz()
        val receiving = on && rx.lastFrame?.open == true
        // Lines 1 and 2: the active and the standby frequency, a tag and eight cells each. The digit being
        // edited is underlined, on the standby line.
        val tagW = inner.width() * 0.2f
        drawFrequency(c, RectF(inner.left, inner.top, inner.right, inner.top + lineH), if (receiving) "ACT RX" else "ACT", st.freqHz, -1, small, big, ink, tagW, actBox, null)
        drawFrequency(c, RectF(inner.left, inner.top + lineH, inner.right, inner.top + lineH * 2), "SBY", sby, digit, small, big, ink, tagW, null, cells)

        // Line 3: volume, squelch and the mode on the left; on the right the RX bar, the signal strength.
        val y3top = inner.top + lineH * 2
        val y3 = y3top + (inner.bottom - y3top) * 0.5f - (small.ascent() + small.descent()) / 2
        val note = if (narrow) "${st.mode.label} ${bw(st.bandwidthHz)}"
            else "VOL ${st.volume / 10}  ${if (st.squelchOn) "SQL ${st.squelchDb}" else "SQL OFF"}  ${st.mode.label} ${bw(st.bandwidthHz)}"
        fit(c, note, inner.left, y3, inner.width() * 0.6f, small, Paint.Align.LEFT)
        val level = (rx.lastFrame?.levelDb ?: -120f).takeIf { on } ?: -120f
        val barL = inner.right - inner.width() * 0.3f
        fit(c, "RX", barL - small.textSize * 0.3f, y3, inner.width() * 0.08f, small, Paint.Align.RIGHT)
        val bar = RectF(barL, y3top + (inner.bottom - y3top) * 0.15f, inner.right, inner.bottom - (inner.bottom - y3top) * 0.15f)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = ink
        c.drawRect(bar, p)
        val a0 = Color.alpha(ink)
        val frac = ((level + 100f) / 100f).coerceIn(0f, 1f)
        p.style = Paint.Style.FILL
        // In segments so it reads like a bar graph; the squelch level is a tick.
        val segs = 16
        val lit = (frac * segs).toInt()
        val sw = (bar.width() - 4f) / segs
        for (k in 0 until segs) {
            p.alpha = if (k < lit) a0 else a0 / 6
            c.drawRect(bar.left + 2f + k * sw + 1f, bar.top + 3f, bar.left + 2f + (k + 1) * sw - 1f, bar.bottom - 3f, p)
        }
        p.alpha = a0
        val sqx = bar.left + bar.width() * ((st.squelchDb + 100f) / 100f).coerceIn(0f, 1f)
        if (st.squelchOn) { p.style = Paint.Style.STROKE; p.strokeWidth = 3f; c.drawLine(sqx, bar.top - 3f, sqx, bar.bottom + 3f, p) }
    }

    /** One line of the screen: [tag] on the left, [hz] in eight cells (MHz, point, kHz); [mark] is the digit underlined. */
    private fun drawFrequency(c: Canvas, line: RectF, tag: String, hz: Long, mark: Int, small: Paint, bigFrom: Paint, ink: Int, tagW: Float, box: RectF?, out: Array<RectF>?) {
        val big = Paint(bigFrom)
        big.color = ink
        fit(c, tag, line.left, line.centerY() - (small.ascent() + small.descent()) / 2, tagW, small, Paint.Align.LEFT)
        val area = RectF(line.left + tagW, line.top, line.right, line.bottom)
        box?.set(area)
        val cw = min(area.width() / 8f, line.height() * 0.62f)
        val x0 = area.right - cw * 8
        val kHz = hz / 1000
        val text = String.format(Locale.US, "%4d.%03d", kHz / 1000, kHz % 1000)
        big.textSize = line.height() * 0.7f
        tp.set(big)
        val gw = tp.measureText("8")
        if (gw > cw * 0.92f) big.textSize *= cw * 0.92f / gw
        big.textAlign = Paint.Align.CENTER
        val base = area.top + (area.height() - (big.ascent() + big.descent())) / 2
        var di = 0
        for (k in 0 until 8) {
            val cell = RectF(x0 + k * cw, area.top, x0 + (k + 1) * cw, area.bottom)
            val ch = text[k]
            if (k == 4) { c.drawText(".", cell.centerX(), base, big); continue }
            out?.get(di)?.set(cell)
            // Leading zeros of the MHz part are blank, as on the real thing.
            if (ch != ' ') c.drawText(ch.toString(), cell.centerX(), base, big)
            if (di == mark) {
                p.style = Paint.Style.STROKE; p.strokeWidth = max(3f, line.height() * 0.07f); p.color = ink
                val uy = base + big.descent() + p.strokeWidth
                c.drawLine(cell.left + cw * 0.08f, uy, cell.right - cw * 0.08f, uy, p)
            }
            di++
        }
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun m(x: Int, y: Int) = Math.round(x * (1 - t) + y * t)
        return Color.rgb(m(Color.red(a), Color.red(b)), m(Color.green(a), Color.green(b)), m(Color.blue(a), Color.blue(b)))
    }

    private fun bw(hz: Int) = if (hz >= 1000) String.format(Locale.US, "%.1fk", hz / 1000f).replace(".0k", "k") else "$hz"

    /** A round black button with a glyph; [lit] shows the power button as on. */
    private fun roundKey(c: Canvas, s: ToolStyle, b: RectF, lit: Boolean, glyph: Int, action: () -> Unit) {
        val cx = b.centerX(); val cy = b.centerY(); val r = b.width() / 2
        p.style = Paint.Style.FILL
        p.color = if (lit) blend(0xFF000000.toInt(), s.fill.color, 0.3f) else 0xFF050505.toInt()
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = max(2f, r * 0.08f); p.color = s.line.color
        c.drawCircle(cx, cy, r, p)
        p.strokeWidth = max(2.5f, r * 0.12f); p.strokeCap = Paint.Cap.ROUND
        val g = r * 0.42f
        if (glyph == GLYPH_POWER) {
            p.color = if (lit) s.fill.color else s.dim.color
            c.drawArc(RectF(cx - g, cy - g, cx + g, cy + g), 310f, 280f, false, p)
            c.drawLine(cx, cy - g * 1.15f, cx, cy - g * 0.1f, p)
        } else if (glyph == GLYPH_SWAP) {
            // Two arrows, one each way: active and standby change places.
            p.color = s.text.color
            p.style = Paint.Style.STROKE
            c.drawLine(cx - g, cy - g * 0.45f, cx + g, cy - g * 0.45f, p)
            c.drawLine(cx + g, cy - g * 0.45f, cx + g * 0.45f, cy - g * 0.95f, p)
            c.drawLine(cx + g, cy - g * 0.45f, cx + g * 0.45f, cy + g * 0.05f, p)
            c.drawLine(cx + g, cy + g * 0.45f, cx - g, cy + g * 0.45f, p)
            c.drawLine(cx - g, cy + g * 0.45f, cx - g * 0.45f, cy - g * 0.05f, p)
            c.drawLine(cx - g, cy + g * 0.45f, cx - g * 0.45f, cy + g * 0.95f, p)
        } else {
            p.style = Paint.Style.FILL
            p.color = s.text.color
            path.reset()
            when (glyph) {
                GLYPH_LEFT -> { path.moveTo(cx - g, cy); path.lineTo(cx + g * 0.8f, cy - g); path.lineTo(cx + g * 0.8f, cy + g) }
                GLYPH_RIGHT -> { path.moveTo(cx + g, cy); path.lineTo(cx - g * 0.8f, cy - g); path.lineTo(cx - g * 0.8f, cy + g) }
                GLYPH_UP -> { path.moveTo(cx, cy - g); path.lineTo(cx - g, cy + g * 0.8f); path.lineTo(cx + g, cy + g * 0.8f) }
                else -> { path.moveTo(cx, cy + g); path.lineTo(cx - g, cy - g * 0.8f); path.lineTo(cx + g, cy - g * 0.8f) }
            }
            path.close()
            c.drawPath(path, p)
        }
        keys += Key(RectF(b.left - r * 0.3f, b.top - r * 0.3f, b.right + r * 0.3f, b.bottom + r * 0.3f), action)
    }

    // ---------------------------------------------------------------- the keys

    private fun moveDigit(d: Int) {
        digit = (digit + d + DIGITS) % DIGITS
        opts.put("digit", digit)
    }

    /** The standby frequency; until one is set, the airband emergency channel (or 118.000 when that is what is tuned). */
    private fun standbyHz(): Long {
        if (standby != 0L) return standby
        return if (rx.settings.freqHz == 121_500_000L) 118_000_000L else 121_500_000L
    }

    private fun setStandby(hz: Long) {
        standby = hz.coerceIn(SdrReceiver.MIN_HZ, SdrReceiver.MAX_HZ)
        opts.put("sby", standby.toInt())
    }

    /** The digit keys edit the standby frequency, as on the real set. */
    private fun nudge(dir: Int) = setStandby(standbyHz() + dir * place(digit))

    /** Makes the standby frequency the one listened to, and the one listened to the standby. */
    private fun swap() {
        val was = rx.settings.freqHz
        val next = standbyHz()
        setStandby(was)
        rx.tune(next)
    }

    private fun vol(by: Int) = rx.update { it.copy(volume = (it.volume + by).coerceIn(0, 100)) }

    /** Up turns the squelch on and raises it; down lowers it, and past the bottom turns it off. */
    private fun sql(by: Int) = rx.update {
        when {
            by > 0 -> it.copy(squelchOn = true, squelchDb = min(0, it.squelchDb + by))
            !it.squelchOn -> it
            it.squelchDb + by < -100 -> it.copy(squelchOn = false)
            else -> it.copy(squelchDb = it.squelchDb + by)
        }
    }

    override fun touch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        keys.firstOrNull { it.box.contains(x, y) }?.let { it.action(); return true }
        // A tap on the active frequency makes the standby one active. On the standby frequency, a tap on
        // another digit selects it; on the selected digit it changes the value, up from the top half.
        if (actBox.contains(x, y)) { swap(); return true }
        for (i in cells.indices) {
            val cell = cells[i]
            if (!cell.contains(x, y)) continue
            if (i != digit) { digit = i; opts.put("digit", i) }
            else nudge(if (y < cell.centerY()) 1 else -1)
            return true
        }
        return true
    }

    // ---------------------------------------------------------------- setup

    override fun menu(): List<Pair<String, String>> {
        val st = rx.settings
        return listOf(
            "mode" to "MODE: ${st.mode.label} > ${next(st.mode).label}",
            "bwup" to "CHANNEL WIDTH +  (${bw(st.bandwidthHz)})",
            "bwdown" to "CHANNEL WIDTH -",
            "preset" to "PRESET: ${FreqView.PRESETS[preset].name}",
            "gain" to "GAIN: ${if (st.gainAuto) "AUTO" else "${st.gainDb} dB"} > NEXT",
            "swap" to "SWAP ACTIVE AND STANDBY",
            "volup" to "VOLUME +  (${st.volume / 10})",
            "voldown" to "VOLUME -",
            "sqlup" to "SQUELCH +  (${if (st.squelchOn) "${st.squelchDb}" else "OFF"})",
            "sqldown" to "SQUELCH -",
        )
    }

    private fun next(m: Mode): Mode = ORDER[(ORDER.indexOf(m) + 1) % ORDER.size]

    override fun onMenu(id: String): Boolean {
        when (id) {
            "mode" -> rx.setMode(next(rx.settings.mode))
            "swap" -> swap()
            "volup" -> vol(+10)
            "voldown" -> vol(-10)
            "sqlup" -> sql(+5)
            "sqldown" -> sql(-5)
            "bwup" -> rx.stepWidth(+1)
            "bwdown" -> rx.stepWidth(-1)
            "preset" -> {
                preset = (preset + 1) % FreqView.PRESETS.size
                opts.put("preset", preset)
                val pr = FreqView.PRESETS[preset]
                rx.setMode(pr.mode)
                rx.tune(pr.hz)
            }
            "gain" -> rx.update {
                // AUTO, then 10..50 dB in 10 dB steps, then AUTO again.
                if (it.gainAuto) it.copy(gainAuto = false, gainDb = 10)
                else if (it.gainDb >= 50) it.copy(gainAuto = true)
                else it.copy(gainDb = it.gainDb + 10)
            }
        }
        return true
    }

    companion object {
        const val DIGITS = 7
        private const val GLYPH_POWER = 0
        private const val GLYPH_LEFT = 1
        private const val GLYPH_RIGHT = 2
        private const val GLYPH_UP = 3
        private const val GLYPH_DOWN = 4
        private const val GLYPH_SWAP = 5
        /** NFM and AM first, as an aircraft radio has them. */
        private val ORDER = listOf(Mode.NFM, Mode.AM, Mode.WFM, Mode.USB, Mode.LSB)
    }
}
