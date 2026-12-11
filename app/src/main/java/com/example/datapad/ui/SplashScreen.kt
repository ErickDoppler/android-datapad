package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.example.datapad.desk.Theme
import kotlin.math.max
import kotlin.math.min

/**
 * The launch screen: the datapad's name and every action a finger or a button
 * can take, so nothing has to be discovered by accident. It covers the whole
 * desktop; a tap anywhere starts, except on SHOW AT LAUNCH, which toggles
 * whether it comes back next time. HELP in the menu brings it back any time.
 *
 * The text is sized to fit the screen in one, two or three columns, whichever
 * gives the biggest letters, so it reads in portrait and landscape alike.
 */
class SplashScreen(
    private val version: String,
    private val minText: Float,
    private val maxText: Float,
    private val pad: Float,
) {
    class Row(val key: String, val what: String)
    class Section(val title: String, val rows: List<Row>)

    enum class Hit { START, TOGGLE }

    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    private val key = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val dim = Paint(key)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint()

    private val toggle = RectF()

    fun hit(x: Float, y: Float): Hit = if (toggle.contains(x, y)) Hit.TOGGLE else Hit.START

    fun draw(c: Canvas, w: Float, h: Float, t: Theme, showAtLaunch: Boolean) {
        fill.color = t.background
        c.drawRect(0f, 0f, w, h, fill)
        title.color = t.main
        key.color = t.main
        dim.color = t.dim
        line.color = t.frameLine

        // Header and footer at a fixed size; the list gets what is left.
        val ts = min(maxText, max(minText, min(w, h) / 34f))
        key.textSize = ts
        dim.textSize = ts
        title.textSize = ts * 2.6f
        var y = pad - title.ascent()
        c.drawText("DATAPAD", pad, y, title)
        val tw = title.measureText("DATAPAD ")
        c.drawText("v$version", pad + tw, y, dim)
        y += title.descent() + ts * 0.4f
        c.drawText("WHAT YOUR FINGERS AND BUTTONS DO", pad, y - dim.ascent(), dim)
        y += dim.fontSpacing + ts * 0.6f
        c.drawLine(pad, y, w - pad, y, line)
        val listTop = y + ts * 0.8f

        val footH = ts * 2.6f
        val footTop = h - pad - footH
        c.drawLine(pad, footTop, w - pad, footTop, line)
        drawFooter(c, w, footTop + ts * 0.6f, footH - ts * 0.6f, ts, showAtLaunch)

        drawList(c, RectF(pad, listTop, w - pad, footTop - ts * 0.8f))
    }

    private fun drawFooter(c: Canvas, w: Float, top: Float, h: Float, ts: Float, on: Boolean) {
        val cy = top + h / 2
        val box = ts * 1.1f
        toggle.set(pad - ts * 0.5f, top - ts * 0.3f, pad + box + key.measureText("  SHOW AT LAUNCH") + ts * 0.5f, top + h + ts * 0.3f)
        val b = RectF(pad, cy - box / 2, pad + box, cy + box / 2)
        line.strokeWidth = max(2f, ts * 0.1f)
        line.color = key.color
        c.drawRect(b, line)
        if (on) {
            val i = box * 0.25f
            fill.color = key.color
            c.drawRect(b.left + i, b.top + i, b.right - i, b.bottom - i, fill)
        }
        val ty = cy - (key.ascent() + key.descent()) / 2
        c.drawText("  SHOW AT LAUNCH", b.right, ty, if (on) key else dim)
        val go = "TAP ANYWHERE TO START"
        c.drawText(go, w - pad - key.measureText(go), ty, key)
    }

    /** Lays the sections into columns at the largest text size that fits [r]. */
    private fun drawList(c: Canvas, r: RectF) {
        if (r.height() <= 0f) return
        val ref = 100f
        key.textSize = ref
        dim.textSize = ref
        var best = 0f
        var bestCols = 1
        for (cols in 1..3) {
            val split = columns(cols)
            val gap = ref * 2f
            val needW = split.sumOf { colWidth(it).toDouble() }.toFloat() + gap * (split.size - 1)
            val needH = split.maxOf { colHeight(it, ref) }
            val fit = min(ref * r.width() / needW, ref * r.height() / needH)
            if (fit > best * 1.05f) { best = fit; bestCols = cols }
        }
        val ts = min(maxText, best)
        key.textSize = ts
        dim.textSize = ts
        val split = columns(bestCols)
        val gap = ts * 2f
        // Spread spare width between the columns rather than leaving it on the right.
        val used = split.sumOf { colWidth(it).toDouble() }.toFloat()
        val spare = (r.width() - used - gap * (split.size - 1)).coerceAtLeast(0f)
        val extra = if (split.size > 1) spare / (split.size - 1) else 0f
        var x = r.left
        for (col in split) {
            var y = r.top
            val kw = col.flatMap { it.rows }.maxOf { key.measureText(it.key) } + ts * 1.2f
            for (s in col) {
                y += ts * 0.2f
                c.drawText(s.title, x, y - dim.ascent(), dim)
                y += dim.fontSpacing * 1.1f
                for (row in s.rows) {
                    c.drawText(row.key, x + ts, y - key.ascent(), key)
                    c.drawText(row.what, x + ts + kw, y - key.ascent(), dim)
                    y += key.fontSpacing * 1.15f
                }
                y += ts * 0.5f
            }
            x += colWidth(col) + gap + extra
        }
    }

    private fun colWidth(col: List<Section>): Float {
        val rows = col.flatMap { it.rows }
        val ts = key.textSize
        val kw = rows.maxOf { key.measureText(it.key) } + ts * 1.2f
        return max(col.maxOf { dim.measureText(it.title) }, ts + kw + rows.maxOf { dim.measureText(it.what) })
    }

    private fun colHeight(col: List<Section>, ts: Float): Float =
        col.sumOf { s -> (ts * 0.7f + dim.fontSpacing * 1.1f + s.rows.size * key.fontSpacing * 1.15f).toDouble() }.toFloat()

    /** Sections in order, cut into [n] runs of about equal height. */
    private fun columns(n: Int): List<List<Section>> {
        val weights = SECTIONS.map { it.rows.size + 2 }
        val target = weights.sum().toFloat() / n
        val out = ArrayList<List<Section>>()
        var cur = ArrayList<Section>()
        var acc = 0
        for ((i, s) in SECTIONS.withIndex()) {
            val left = SECTIONS.size - i
            val colsLeft = n - out.size
            if (cur.isNotEmpty() && colsLeft > 1 && (acc + weights[i] / 2f > target || left < colsLeft)) {
                out += cur
                cur = ArrayList()
                acc = 0
            }
            cur += s
            acc += weights[i]
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    companion object {
        val SECTIONS = listOf(
            Section("ON THE DESKTOP", listOf(
                Row("HOLD 2 S, SWIPE OUT", "open the area's menu"),
                Row("HOLD 2 S, LIFT", "cancel the menu"),
                Row("SWIPE LEFT TO RIGHT", "start at the left edge, cross the whole screen: the list of desktops"),
                Row("HOLD 2 S IN A PANEL", "swipe out: the area's menu, ROTATE 90 turns what the panel shows"),
                Row("DOUBLE TAP A SENSOR", "in its panel: numbers, bars or graph; panel and area each keep their own"),
                Row("GAUGE PANEL", "a graph over time; SPAN in the menu sets the step"),
                Row("A PANEL OPEN", "tools that are not graphing, logging or playing sleep until it closes"),
                Row("HELP ICON", "on the LAUNCHPAD: opens this guide"),
                Row("FLASHLIGHT", "tap: light or dark, even as an icon; two taps: SOS; hold, swipe out: mode and strobe timing"),
                Row("WORLD CLOCK", "menu > ZONES: letter strip, tap a place to add or remove it; HOURS and SECONDS in the menu"),
                Row("STOPWATCH / TIMER", "as an icon: tap for the buttons; timer: arrows or +1M chips to set, STOP silences the alarm"),
                Row("USB OTG", "tap a drive: open it in the file browser; a mounted drive shows the tool over the desktop"),
                Row("DOUBLE TAP", "recalibrate a gauge or compass, or set the level bubble to centre, and detect how it is held"),
                Row("TRIPLE TAP", "stop / go the area's tool"),
                Row("QUADRUPLE TAP", "halt / wake it (stops ZOODA)"),
                Row("RED X, TAP TWICE", "delete the area"),
                Row("TAP NOTEPAD / SERIAL", "type; BACK hides the keys"),
                Row("TAP IN PLAYLIST", "play it; tabs incl. MOD ARCHIVE"),
                Row("TAP SDR RADIO", "power; alone: the whole radio"),
                Row("DRAWING, CAMERA, SMS", "taps are theirs: menu has STOP"),
                Row("MENU: ROTATE 90", "turn any area's tool a quarter"),
                Row("DISTANCE", "tap or drag: move the crosshair"),
                Row("INSTRUMENTS", "menu: SET MOUNT = flat or upright"),
                Row("RADIO PANEL", "buttons: digit, value, volume, squelch"),
                Row("ADS-B MAP", "drag: pan; + - @: zoom, follow; tap a plane"),
                Row("GPS MAP", "this device on the map; drag, + - @"),
                Row("TONE / FREQ GENERATOR", "tap the icon: pick a sound, PLAY"),
                Row("SSH", "tap: keyboard; bar: ESC TAB CTRL ^C ARROWS"),
                Row("RED DOT", "record a voice note; again stops"),
                Row("SMALL AREA = ICON", "camera, gallery, players, maps, spectrum, sensors, weather, notepad, serial, ssh, sms, drawing, keypad: tap opens it full screen"),
                Row("CAMERA SHUTTER", "tap: photo; hold: series; PHOTO/VIDEO, GRID"),
                Row("GALLERY", "drag: scroll; tap: open; menu: PHOTO FRAME"),
                Row("PHOTO FRAME", "touch: < > flip, < BACK exits"),
                Row("KEYS, NOTES, SERIAL, MEDIA", "taps are theirs: STOP in the menu"),
            )),
            Section("IN FILES", listOf(
                Row("DOUBLE TAP", "open the file or folder"),
                Row("LONG PRESS, RIGHT CLICK", "select several"),
                Row("DRAG ACROSS", "copy to the other pane"),
                Row("LONG PRESS DELETE", "secure delete"),
                Row("LONG PRESS THE PATH", "type a path or \\\\server\\share"),
            )),
            Section("IN CODE", listOf(
                Row("HOLD 1 S, TEXT OR TAB", "open, save, close, clear..."),
                Row("+", "new file: pick the language"),
            )),
            Section("DRAW SPLIT", listOf(
                Row("TAP / DRAG CELLS", "draw the new area"),
                Row("PINCH", "brush size"),
                Row("HOLD 2 S", "apply"),
                Row("BACK", "cancel"),
            )),
            Section("BUTTONS", listOf(
                Row("VOLUME UP TWICE", "turn the screen a quarter"),
                Row("VOLUME UP", "volume, as usual"),
                Row("BACK", "close a menu or panel"),
                Row("QUIT", "in the notification: stop"),
                Row("MUSIC ON THE SAVER", "stop / play and volume buttons; on battery the screen goes black instead"),
            )),
            Section("IN THE MENU", listOf(
                Row("SELECT TOOL", "put a tool in the area"),
                Row("ZOOM + / -", "the area's text size"),
                Row("HOLD WHEN...", "when the tool sleeps itself"),
                Row("DESKTOPS", "fifteen layouts, five blank ones; or swipe across the screen"),
                Row("ADD COOLNESS", "tones, frames, scan lines, backdrop"),
                Row("SETTINGS", "colours, screensaver, lock, ZZZ"),
                Row("SAVE / LOAD DESKTOP", "named copies"),
                Row("HELP", "this screen again"),
                Row("LOCK NOW", "with a PIN or password set"),
                Row("SHADOW", "go dark; corners get you out"),
            )),
        )
    }
}
