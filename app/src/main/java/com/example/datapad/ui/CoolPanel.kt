package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.RectF
import com.example.datapad.desk.AreaLook
import com.example.datapad.desk.Coolness
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.Theme
import com.example.datapad.desk.Tone
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind

/**
 * ADD COOLNESS: colour tones, text and background colours, scan lines, frame
 * styles and backdrops, and RESET. Every choice shows at once and is saved.
 * A drag scrolls when the rows do not fit.
 */
class CoolPanel(
    private val desktop: Desktop,
    /** The area the panel was opened from: its choices are for that area alone. -1 for the whole desktop. */
    private val areaId: Int = -1,
    /** Asks the system for a picture to put behind the tools. */
    private val choosePicture: () -> Unit,
) : Panel {

    override val title = if (areaId >= 0) "ADD COOLNESS  AREA $areaId" else "ADD COOLNESS"

    /** True while the choices go to the area's own look; false when they go to the whole desktop. */
    private var forArea = areaId >= 0

    private fun area() = if (areaId >= 0) desktop.layout?.area(areaId) else null
    private val theme: Theme get() = if (forArea) area()?.look?.theme ?: desktop.theme else desktop.theme
    private val cool: Coolness get() = if (forArea) area()?.look?.cool ?: desktop.cool else desktop.cool

    private fun setTheme(t: Theme) {
        val a = area()
        if (forArea && a != null) desktop.updateArea(a.copy(look = AreaLook(t, cool))) else setTheme(t)
    }

    private fun setCool(c: Coolness) {
        val a = area()
        if (forArea && a != null) desktop.updateArea(a.copy(look = AreaLook(theme, c))) else setCool(c)
    }

    private val form = Form()
    private var scroll = 0f
    private var overflow = 0f
    private var dragY = 0f

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val cool = cool
        val theme = theme
        c.save()
        c.clipRect(r)
        form.begin(RectF(r.left, r.top - scroll, r.right, r.bottom), s)
        val top = form.y
        val w = LABELS.maxOf { it.length }
        fun l(i: Int) = LABELS[i].padEnd(w)
        if (areaId >= 0) {
            form.choices(c, s, "APPLIES TO".padEnd(w), listOf("THIS AREA", "WHOLE DESKTOP"), if (forArea) 0 else 1) { forArea = it == 0 }
        }

        val tones = Tone.values()
        form.choices(c, s, l(0), tones.map { it.label }, tones.indexOfFirst { it.theme == theme }) {
            setTheme(tones[it].theme)
        }
        form.choices(c, s, l(1), TEXT_COLOURS.map { it.first }, TEXT_COLOURS.indexOfFirst { it.second == theme.text }) {
            setTheme(theme.copy(text = TEXT_COLOURS[it].second))
        }
        form.choices(c, s, l(2), BACKGROUNDS.map { it.first }, BACKGROUNDS.indexOfFirst { it.second == theme.background }) {
            setTheme(theme.copy(background = BACKGROUNDS[it].second))
        }
        val scans = Coolness.Scan.values()
        form.choices(c, s, l(3), scans.map { it.label }, cool.scan.ordinal) { setCool(cool.copy(scan = scans[it])) }
        val frames = Coolness.Frames.values()
        form.choices(c, s, l(4), frames.map { it.label }, cool.frames.ordinal) { setCool(cool.copy(frames = frames[it])) }
        val backs = Coolness.Backdrop.values()
        form.choices(c, s, l(5), backs.map { it.label }, cool.backdrop.ordinal) {
            setCool(cool.copy(backdrop = backs[it]))
            // The first time there is no picture yet: ask for one.
            if (backs[it] == Coolness.Backdrop.PICTURE && desktop.cool.picture == 0) choosePicture()
        }
        if (cool.backdrop != Coolness.Backdrop.NONE) {
            val st = Coolness.STRENGTHS
            form.choices(c, s, l(6), st.map { "$it %" }, st.indexOf(cool.strength)) { setCool(cool.copy(strength = st[it])) }
        }
        if (cool.backdrop == Coolness.Backdrop.PICTURE) {
            form.wideButton(c, s, if (desktop.cool.picture == 0) "CHOOSE PICTURE" else "CHANGE PICTURE", false) { choosePicture() }
        }
        form.wideButton(c, s, if (forArea) "RESET: USE THE DESKTOP'S LOOK" else "RESET", false) {
            val a = area()
            if (forArea && a != null) {
                desktop.updateArea(a.copy(look = null))
            } else {
                desktop.setTheme(Theme())
                desktop.setCool(Coolness(picture = cool.picture))
            }
        }
        form.text(c, "ANY OTHER COLOUR: SETTINGS > COLOURS.", s.dim)
        overflow = (form.y - top + s.text.textSize - r.height()).coerceAtLeast(0f)
        scroll = scroll.coerceAtMost(overflow)
        c.restore()
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> return form.tap(x, y)
            TouchKind.DRAG_START -> {
                if (overflow <= 0f) return false
                dragY = y
            }
            TouchKind.DRAG, TouchKind.DRAG_END -> {
                scroll = (scroll + dragY - y).coerceIn(0f, overflow)
                dragY = y
            }
        }
        return true
    }

    private companion object {
        val LABELS = listOf("COLOUR TONE", "TEXT COLOUR", "BACKGROUND", "SCAN LINES", "FRAMES", "BACKDROP", "STRENGTH")

        val TEXT_COLOURS: List<Pair<String, Int?>> = listOf(
            "AS MAIN" to null,
            "WHITE" to Theme.opaque(0xFFFFFF),
            "GREY" to Theme.opaque(0xA0A0A0),
            "GREEN" to Theme.opaque(0x39FF14),
            "AMBER" to Theme.opaque(0xFFB000),
            "CYAN" to Theme.opaque(0x00E5FF),
            "PINK" to Theme.opaque(0xFF2A6D),
        )

        val BACKGROUNDS = listOf(
            "BLACK" to Theme.opaque(0x000000),
            "NIGHT" to Theme.opaque(0x06121A),
            "MOSS" to Theme.opaque(0x04120A),
            "WINE" to Theme.opaque(0x170408),
            "DUSK" to Theme.opaque(0x0D0221),
            "SLATE" to Theme.opaque(0x1B1F24),
        )
    }
}
