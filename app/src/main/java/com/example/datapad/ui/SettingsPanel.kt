package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.Theme
import com.example.datapad.saver.SaverConfig
import com.example.datapad.security.SecretHash
import com.example.datapad.security.FolderWipe
import com.example.datapad.security.SecurityConfig
import com.example.datapad.security.SecurityHost
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * SETTINGS, in tabs.
 *
 * COLOURS: main colour, background colour and frame colour each have a row of
 * quick picks and hue / saturation / brightness sliders; frame brightness has
 * one slider. Changes show at once while a slider moves and are saved when it
 * is let go. Each colour is edited as HSV held here, not re-derived from the
 * stored RGB on every move, so dragging saturation to 0 and back does not lose
 * the hue.
 *
 * SCREENSAVER: which one, after how long, the clock over it, whether the
 * screen is held on so it gets to start, and PREVIEW.
 *
 * SECURITY: the lock (PIN or password, when it locks) and ZZZ (its triggers,
 * and RUN ZZZ NOW). The secret itself is entered on the lock screen, never here.
 */
class SettingsPanel(
    private val desktop: Desktop,
    /** Shows a screensaver now (PREVIEW). */
    private val preview: (SaverConfig.Kind) -> Unit,
    /** The system's screen-off timeout in ms, or a negative number when unknown. */
    private val systemTimeoutMs: () -> Int,
    /** The lock and ZZZ; null leaves the SECURITY tab empty. */
    private val security: SecurityHost?,
) : Panel {

    override val title = "SETTINGS"

    private class ColourBlock(val label: String, val get: (Theme) -> Int, val with: (Theme, Int) -> Theme) {
        var hsv = FloatArray(3)
    }

    private val blocks = listOf(
        ColourBlock("MAIN COLOUR", { it.main }, { t, c -> t.copy(main = c) }),
        ColourBlock("BACKGROUND", { it.background }, { t, c -> t.copy(background = c) }),
        ColourBlock("FRAME COLOUR", { it.frame }, { t, c -> t.copy(frame = c) }),
    )

    init {
        reload()
    }

    // ------------------------------------------------------------------ tabs

    private val tabBoxes = Array(TABS.size) { RectF() }
    private val form = Form()

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.8f
        val h = s.text.fontSpacing * 1.6f
        var x = r.left + pad
        for ((i, name) in TABS.withIndex()) {
            val w = s.text.measureText(name) + pad * 2
            val b = tabBoxes[i]
            b.set(x, r.top + pad * 0.6f, x + w, r.top + pad * 0.6f + h)
            if (i == tab) c.drawRect(b, s.fill.let { tabFill.apply { set(it); alpha = 60 } })
            c.drawRect(b, s.line)
            c.drawText(name, b.centerX() - s.text.measureText(name) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2,
                if (i == tab) s.text else s.dim)
            x += w + pad * 0.5f
        }
        val bottom = tabBoxes[0].bottom
        c.drawLine(r.left, bottom, r.right, bottom, s.line)
        content.set(r.left, bottom, r.right, r.bottom)
        if (tab != drawnTab) {
            drawnTab = tab
            scroll = 0f
        }
        c.save()
        c.clipRect(content)
        when (tab) {
            0 -> drawColours(c, content, s)
            1 -> drawSaver(c, content, s)
            else -> drawSecurity(c, content, s)
        }
        c.restore()
    }

    private var scroll = 0f
    private var overflow = 0f
    private var dragY = 0f
    private var drawnTab = -1

    private val tabFill = Paint()
    private val content = RectF()

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) {
            val hit = tabBoxes.indexOfFirst { it.contains(x, y) }
            if (hit >= 0) {
                tab = hit
                dragging = null
                return true
            }
        }
        if (!content.contains(x, y) && kind != TouchKind.DRAG && kind != TouchKind.DRAG_END) return false
        if (tab == 0) return touchColours(kind, x, y)
        // The other tabs scroll by a drag when their rows do not fit.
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

    /** Starts a tab's form, moved up by how far it is scrolled. */
    private fun beginForm(r: RectF, s: ToolStyle) {
        val edge = s.text.textSize * 0.3f
        form.begin(RectF(r.left + edge, r.top + edge - scroll, r.right - edge, r.bottom), s)
    }

    private fun endForm(r: RectF, s: ToolStyle) {
        overflow = (form.y + scroll + s.text.textSize - r.bottom).coerceAtLeast(0f)
        scroll = scroll.coerceAtMost(overflow)
    }

    // ----------------------------------------------------------- screensaver

    private fun drawSaver(c: Canvas, r: RectF, s: ToolStyle) {
        val cfg = desktop.saver
        beginForm(r, s)
        val labels = listOf("SCREENSAVER", "START AFTER", "CLOCK", "KEEP SCREEN ON")
        val w = labels.maxOf { it.length }
        fun l(i: Int) = labels[i].padEnd(w)
        val kinds = SaverConfig.Kind.values()
        form.choices(c, s, l(0), kinds.map { it.label }, cfg.kind.ordinal) { desktop.setSaver(cfg.copy(kind = kinds[it])) }
        form.choices(c, s, l(1), SaverConfig.WAITS.map { "$it MIN" }, SaverConfig.WAITS.indexOf(cfg.waitMin)) {
            desktop.setSaver(cfg.copy(waitMin = SaverConfig.WAITS[it]))
        }
        form.choices(c, s, l(2), listOf("HIDE", "SHOW"), if (cfg.clock) 1 else 0) { desktop.setSaver(cfg.copy(clock = it == 1)) }
        val keeps = SaverConfig.KeepOn.values()
        form.choices(c, s, l(3), keeps.map { it.label }, cfg.keepOn.ordinal) { desktop.setSaver(cfg.copy(keepOn = keeps[it])) }
        if (cfg.kind != SaverConfig.Kind.OFF) {
            // This screensaver's own look: its colour is never the desktop's.
            val look = cfg.look(cfg.kind)
            val ll = listOf("COLOUR", "SPEED", "DENSITY", "QUALITY", "CLOCK PLATE", "LOCK ON START")
            val lw = ll.maxOf { it.length }
            fun m(i: Int) = ll[i].padEnd(lw)
            val cols = SaverConfig.COLORS
            val ci = cols.indexOfFirst { it.second == look.color }
            form.choices(c, s, m(0), cols.map { it.first } + (if (ci < 0) listOf("CUSTOM") else emptyList()), if (ci < 0) cols.size else ci) {
                if (it < cols.size) desktop.setSaver(cfg.withLook(cfg.kind, look.copy(color = cols[it].second)))
            }
            val sp = SaverConfig.SPEEDS
            form.choices(c, s, m(1), sp.map { fmtX(it) }, sp.indexOfFirst { it == look.speed }.coerceAtLeast(2)) {
                desktop.setSaver(cfg.withLook(cfg.kind, look.copy(speed = sp[it])))
            }
            val de = SaverConfig.DENSITIES
            form.choices(c, s, m(2), de.map { fmtX(it) }, de.indexOfFirst { it == look.density }.coerceAtLeast(2)) {
                desktop.setSaver(cfg.withLook(cfg.kind, look.copy(density = de[it])))
            }
            form.choices(c, s, m(3), SaverConfig.QUALITIES.toList(), look.quality) {
                desktop.setSaver(cfg.withLook(cfg.kind, look.copy(quality = it)))
            }
            if (cfg.clock) {
                val pl = SaverConfig.PLATES
                form.choices(c, s, m(4), pl.map { if (it == 0) "CLEAR" else if (it == 100) "SOLID" else "$it%" }, pl.indexOf(cfg.plate).coerceAtLeast(0)) {
                    desktop.setSaver(cfg.copy(plate = pl[it]))
                }
            }
            if (security?.store?.secret != null) {
                form.choices(c, s, m(5), listOf("NO", "YES"), if (cfg.lock) 1 else 0) { desktop.setSaver(cfg.copy(lock = it == 1)) }
            }
            form.wideButton(c, s, "PREVIEW ${cfg.kind.label}", false) { preview(cfg.kind) }
        }
        form.y += s.text.textSize * 0.4f
        for (note in notes(cfg)) form.text(c, note, s.dim)
        endForm(r, s)
    }

    private fun fmtX(v: Float) = (if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()) + "X"

    // -------------------------------------------------------------- security

    private fun drawSecurity(c: Canvas, r: RectF, s: ToolStyle) {
        val host = security ?: return
        val store = host.store
        val cfg = store.config
        val secret = store.secret
        beginForm(r, s)
        val labels = listOf("LOCK", "LOCK WHEN LEAVING", "LOCK AFTER IDLE", "ZZZ", "VOLUME UP+DOWN", "2-SECOND PRESSES", "KEYBOARD", "KEYS HELD", "ERASE FOLDER",
            "SHADOW LOOKS", "CONDITIONS", "FACE DOWN", "SHOCK", "DOUBLE CLAP", "PLACE", "PLACE RADIUS", "THE PLACE")
        val w = labels.maxOf { it.length }
        fun l(i: Int) = labels[i].padEnd(w)
        fun set(c2: SecurityConfig) { store.config = c2 }

        // The lock: what is set, and the ways to change it. The secret is typed on the lock screen.
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions += (if (secret?.kind == SecretHash.Kind.PIN) "CHANGE PIN" else "SET PIN") to { host.setSecret(SecretHash.Kind.PIN) }
        actions += (if (secret?.kind == SecretHash.Kind.PASSWORD) "CHANGE PASSWORD" else "SET PASSWORD") to { host.setSecret(SecretHash.Kind.PASSWORD) }
        if (secret != null) actions += "REMOVE" to { host.removeSecret() }
        val status = if (secret == null) "OFF" else "${secret.kind.label} SET"
        form.choices(c, s, l(0), listOf(status) + actions.map { it.first }, 0) { i -> if (i > 0) actions[i - 1].second() }
        if (secret != null) {
            form.choices(c, s, l(1), listOf("NO", "YES"), if (cfg.lockOnLeave) 1 else 0) { set(cfg.copy(lockOnLeave = it == 1)) }
            val idle = SecurityConfig.IDLE_MINUTES
            form.choices(c, s, l(2), idle.map { if (it == 0) "NEVER" else "$it MIN" }, idle.indexOf(cfg.idleLockMin)) {
                set(cfg.copy(idleLockMin = idle[it]))
            }
        }

        form.y += s.text.textSize * 0.3f
        val looks = SecurityConfig.Shadow.values()
        form.choices(c, s, l(9), looks.map { it.label } + "SHADOW NOW", cfg.shadow.ordinal) {
            if (it < looks.size) set(cfg.copy(shadow = looks[it])) else host.shadowNow()
        }

        form.y += s.text.textSize * 0.3f
        form.choices(c, s, l(10), listOf("LOCK", "SHADOW"), if (cfg.conditionShadows) 1 else 0) { set(cfg.copy(conditionShadows = it == 1)) }
        form.choices(c, s, l(11), listOf("NO", "YES"), if (cfg.faceDown) 1 else 0) { set(cfg.copy(faceDown = it == 1)) }
        val shocks = SecurityConfig.Shock.values()
        form.choices(c, s, l(12), shocks.map { it.label }, cfg.shock.ordinal) { set(cfg.copy(shock = shocks[it])) }
        form.choices(c, s, l(13), listOf("NO", "YES"), if (cfg.clap) 1 else 0) {
            set(cfg.copy(clap = it == 1))
            if (it == 1) host.askFor(android.Manifest.permission.RECORD_AUDIO)
        }
        val places = SecurityConfig.Place.values()
        form.choices(c, s, l(14), places.map { it.label }, cfg.place.ordinal) {
            set(cfg.copy(place = places[it]))
            if (places[it] != SecurityConfig.Place.OFF) host.askFor(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (cfg.place != SecurityConfig.Place.OFF) {
            val radii = SecurityConfig.RADII_M
            form.choices(c, s, l(15), radii.map { if (it < 1000) "$it M" else "${it / 1000} KM" }, radii.indexOf(cfg.placeRadiusM)) {
                set(cfg.copy(placeRadiusM = radii[it]))
            }
            form.choices(c, s, l(16), listOf(if (cfg.placeSet) "SET" else "NOT SET", "TAKE WHERE I AM"), 0) { if (it == 1) host.setPlaceHere() }
        }

        form.y += s.text.textSize * 0.3f
        form.choices(c, s, l(3), listOf("OFF", "ON"), if (cfg.zzz) 1 else 0) { set(cfg.copy(zzz = it == 1)) }
        if (cfg.zzz) {
            val pairs = SecurityConfig.VOLUME_PAIRS
            form.choices(c, s, l(4), pairs.map { if (it == 0) "OFF" else "$it TIMES" }, pairs.indexOf(cfg.zzzVolumePairs)) {
                set(cfg.copy(zzzVolumePairs = pairs[it]))
            }
            val presses = SecurityConfig.LONG_PRESSES
            form.choices(c, s, l(5), presses.map { if (it == 0) "OFF" else "$it TIMES" }, presses.indexOf(cfg.zzzLongPresses)) {
                set(cfg.copy(zzzLongPresses = presses[it]))
            }
            val own = cfg.zzzKeys.takeIf { it.isNotEmpty() && it != SecurityConfig.PRESET_SHORT && it != SecurityConfig.PRESET_LONG }
            val sequences = listOf("", SecurityConfig.PRESET_SHORT, SecurityConfig.PRESET_LONG)
            val names = listOf("OFF", SecurityConfig.PRESET_SHORT, SecurityConfig.PRESET_LONG, own?.let { "OWN: $it" } ?: "OWN...")
            form.choices(c, s, l(6), names, if (own != null) 3 else sequences.indexOf(cfg.zzzKeys)) {
                if (it < sequences.size) set(cfg.copy(zzzKeys = sequences[it])) else host.setZzzKeys()
            }
            if (cfg.zzzKeys.isNotEmpty()) {
                val mods = SecurityConfig.Mods.values()
                form.choices(c, s, l(7), mods.map { it.label }, cfg.zzzMods.ordinal) { set(cfg.copy(zzzMods = mods[it])) }
            }
            if (cfg.zzzFolder.isEmpty()) {
                form.choices(c, s, l(8), listOf("NONE", "CHOOSE..."), 0) { if (it == 1) host.chooseZzzFolder() }
            } else {
                val name = FolderWipe.name(cfg.zzzFolder).takeLast(24)
                form.choices(c, s, l(8), listOf(name, "CHANGE...", "REMOVE"), 0) {
                    if (it == 1) host.chooseZzzFolder() else if (it == 2) host.removeZzzFolder()
                }
            }
            form.wideButton(c, s, "RUN ZZZ NOW", false) { host.runZzz() }
        }
        form.y += s.text.textSize * 0.3f
        for (note in securityNotes(cfg, secret != null)) form.text(c, note, s.dim)
        endForm(r, s)
    }

    private fun securityNotes(cfg: SecurityConfig, locked: Boolean): List<String> {
        val out = ArrayList<String>()
        if (locked) out += "LOCKS AT START" + (if (cfg.lockOnLeave) ", WHEN THE SCREEN GOES OFF OR YOU LEAVE" else "") +
            (if (cfg.idleLockMin > 0) ", AFTER ${cfg.idleLockMin} MIN IDLE" else "") + ", AND WITH LOCK NOW."
        out += "LEAVE SHADOW BY TAPPING THE CORNERS: TOP LEFT, TOP RIGHT, BOTTOM RIGHT, BOTTOM LEFT."
        if (cfg.watches) {
            out += "CONDITIONS ARE WATCHED ONLY WHILE THE DATAPAD IS ON SCREEN."
            if (!locked && !cfg.conditionShadows) out += "NO PIN OR PASSWORD SET: THE CONDITIONS DO NOTHING UNLESS THEY SHADOW."
        }
        if (!cfg.zzz) {
            out += "ZZZ WIPES EVERYTHING THE DATAPAD KEEPS. OFF: NOTHING TRIGGERS IT."
            return out
        }
        out += "ZZZ WIPES LAYOUT, DOCUMENTS, SETTINGS AND THE LOCK: OVERWRITTEN, THEN DELETED."
        if (cfg.zzzFolder.isNotEmpty()) {
            out += "IT ALSO ERASES EVERY FILE IN ${FolderWipe.name(cfg.zzzFolder)}; THE EMPTY FOLDER STAYS."
            out += if (security?.documentsThere() == true) "NEW PROGRAMS AND VOICE NOTES ARE SAVED IN ITS DOCS FOLDER."
            else "TO SAVE DOCUMENTS THERE THE DATAPAD NEEDS STORAGE ACCESS: ALLOW IT IN THE FILE BROWSER."
        }
        out += if (cfg.zzzArmed) "A TRIGGER WORKS ON THE DESKTOP AND THE LOCK SCREEN, THEN A 3 S HOLD CONFIRMS."
        else "NO TRIGGER CHOSEN: ONLY RUN ZZZ NOW STARTS IT."
        if (cfg.zzzKeys.isNotEmpty()) out += "KEYBOARD: HOLD ${cfg.zzzMods.label} AND TYPE ${cfg.zzzKeys.toList().joinToString(" ")}."
        if (cfg.zzzVolumePairs > 0 || cfg.zzzKeys.isNotEmpty()) out += "KEYS REACH THE DATAPAD ONLY WHILE IT IS ON SCREEN."
        if (cfg.zzzLongPresses > 0) out += "ON THE DESKTOP A 2-SECOND PRESS IS A HOLD LET GO INSIDE THE RING."
        return out
    }

    /** What the choices mean together, in plain words. */
    private fun notes(cfg: SaverConfig): List<String> {
        if (cfg.kind == SaverConfig.Kind.OFF) return listOf("NO SCREENSAVER: THE SCREEN SLEEPS WHEN THE SYSTEM SAYS.")
        val out = ArrayList<String>()
        out += "STARTS AFTER ${cfg.waitMin} MIN WITHOUT A TOUCH OR A KEY."
        out += "ANY TOUCH OR KEY CLOSES IT. THE TOOLS KEEP RUNNING."
        out += "NOT WHILE THE RADIO, A MAP OR AN INSTRUMENT IS RUNNING. ON BATTERY THE SCREEN GOES BLANK INSTEAD."
        out += "WHILE MUSIC PLAYS IT HAS STOP AND VOLUME BUTTONS."
        val sys = systemTimeoutMs()
        val sysText = when {
            sys < 0 -> null
            sys < 60_000 -> "${sys / 1000} S"
            else -> "${sys / 60_000} MIN"
        }
        if (sysText != null && sys < cfg.waitMs) {
            when (cfg.keepOn) {
                SaverConfig.KeepOn.NO -> out += "THE SYSTEM SWITCHES THE SCREEN OFF AFTER $sysText: SOONER."
                SaverConfig.KeepOn.CHARGING -> out += "ON BATTERY THE SYSTEM SWITCHES THE SCREEN OFF FIRST ($sysText)."
                SaverConfig.KeepOn.ALWAYS -> {}
            }
        }
        if (cfg.keepOn != SaverConfig.KeepOn.NO) out += "THE SCREEN STAYS ON WHILE THE DATAPAD IS IN FRONT" +
            (if (cfg.keepOn == SaverConfig.KeepOn.CHARGING) " AND CHARGING." else ".")
        return out
    }

    private fun reload() {
        for (b in blocks) b.hsv = Theme.toHsv(b.get(desktop.theme))
    }

    /** A slider: which block and channel (0 h, 1 s, 2 v), or block -1 for frame brightness. */
    private class Slider(val block: Int, val channel: Int, val label: String, val row: RectF, val track: RectF)

    private class Swatch(val block: Int, val colour: Int, val box: RectF)

    private val sliders = ArrayList<Slider>()
    private val swatches = ArrayList<Swatch>()
    private val defaults = RectF()
    private var dragging: Slider? = null

    // ---------------------------------------------------------------- editing

    private fun value(sl: Slider): Float =
        if (sl.block < 0) desktop.theme.frameBrightness
        else blocks[sl.block].hsv[sl.channel] / (if (sl.channel == 0) 360f else 1f)

    private fun set(sl: Slider, pos: Float, save: Boolean) {
        val p = pos.coerceIn(0f, 1f)
        if (sl.block < 0) {
            desktop.setTheme(desktop.theme.copy(frameBrightness = p), save)
            return
        }
        val b = blocks[sl.block]
        b.hsv[sl.channel] = if (sl.channel == 0) p * 360f else p
        desktop.setTheme(b.with(desktop.theme, Theme.hsv(b.hsv[0], b.hsv[1], b.hsv[2])), save)
    }

    private fun touchColours(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                swatches.firstOrNull { it.box.contains(x, y) }?.let { sw ->
                    val b = blocks[sw.block]
                    b.hsv = Theme.toHsv(sw.colour)
                    desktop.setTheme(b.with(desktop.theme, sw.colour))
                    return true
                }
                if (defaults.contains(x, y)) {
                    desktop.setTheme(Theme())
                    reload()
                    return true
                }
                sliders.firstOrNull { it.row.contains(x, y) && x >= it.track.left - it.track.height() }
                    ?.let { set(it, pos(it, x), save = true) }
            }
            TouchKind.DRAG_START -> {
                dragging = sliders.firstOrNull { it.row.contains(x, y) } ?: return false
            }
            TouchKind.DRAG -> dragging?.let { set(it, pos(it, x), save = false) }
            TouchKind.DRAG_END -> {
                dragging?.let { set(it, pos(it, x), save = true) }
                dragging = null
            }
        }
        return true
    }

    private fun pos(sl: Slider, x: Float) = (x - sl.track.left) / sl.track.width()

    override fun onClosed() {
        dragging = null
    }

    // ---------------------------------------------------------------- drawing

    private val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thick = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawColours(c: Canvas, r: RectF, s: ToolStyle) {
        thick.set(s.fill)
        thick.style = Paint.Style.STROKE
        thick.strokeWidth = max(3f, s.text.textSize * 0.18f)
        thick.strokeCap = Paint.Cap.ROUND

        sliders.clear()
        swatches.clear()
        val pad = s.text.textSize * 0.8f
        val line = s.text.fontSpacing
        val btnH = line * 1.6f
        val bottom = r.bottom - pad - btnH - pad
        val cols = if (r.width() > s.text.measureText("X") * 70) 2 else 1
        val colW = (r.width() - pad * (cols + 1)) / cols
        val rowH = line * 1.45f

        // Each colour block: heading + swatch, quick picks, three sliders. Then frame brightness.
        var col = 0
        var y = r.top + pad
        val blockH = rowH * 5.2f
        for ((i, b) in blocks.withIndex()) {
            if (y + blockH > bottom && col < cols - 1) { col++; y = r.top + pad }
            val left = r.left + pad + col * (colW + pad)
            y = drawBlock(c, s, i, b, left, y, colW, rowH) + rowH * 0.4f
        }
        if (y + rowH * 2 > bottom && col < cols - 1) { col++; y = r.top + pad }
        val left = r.left + pad + col * (colW + pad)
        c.drawText("FRAME BRIGHTNESS", left, y - s.dim.ascent(), s.dim)
        y += rowH
        slider(c, s, Slider(-1, 0, "", RectF(left, y, left + colW, y + rowH), RectF()), String.format(Locale.US, "%d %%", Math.round(desktop.theme.frameBrightness * 100)))

        // A preview of the frame on the background, at the chosen brightness.
        y += rowH * 1.3f
        if (y + rowH * 2 < bottom) {
            val t = desktop.theme
            val box = RectF(left, y, left + colW, min(bottom, y + rowH * 3))
            swatchPaint.style = Paint.Style.FILL
            swatchPaint.color = t.background
            c.drawRect(box, swatchPaint)
            swatchPaint.style = Paint.Style.STROKE
            swatchPaint.strokeWidth = 2f
            swatchPaint.color = t.frameLine
            c.drawRect(box, swatchPaint)
            c.drawLine(box.centerX(), box.top, box.centerX(), box.bottom, swatchPaint)
            swatchPaint.style = Paint.Style.FILL
            swatchPaint.color = t.main
            swatchPaint.textSize = s.text.textSize
            swatchPaint.typeface = s.text.typeface
            c.drawText("12:00", box.left + pad, box.centerY() + s.text.textSize / 3, swatchPaint)
            swatchPaint.color = t.dim
            c.drawText("PREVIEW", box.centerX() + pad, box.centerY() + s.text.textSize / 3, swatchPaint)
        }

        // DEFAULTS at the bottom.
        defaults.set(r.left + pad, r.bottom - pad - btnH, r.right - pad, r.bottom - pad)
        c.drawRect(defaults, s.line)
        val label = "DEFAULTS"
        c.drawText(label, defaults.centerX() - s.text.measureText(label) / 2,
            defaults.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
    }

    private fun drawBlock(c: Canvas, s: ToolStyle, i: Int, b: ColourBlock, left: Float, top: Float, w: Float, rowH: Float): Float {
        var y = top
        val colour = b.get(desktop.theme)
        // Heading with the colour itself and its code.
        c.drawText(b.label, left, y - s.dim.ascent(), s.dim)
        val code = Theme.hex(colour)
        c.drawText(code, left + w - s.text.measureText(code), y - s.dim.ascent(), s.text)
        val sw = RectF(left + s.dim.measureText(b.label + "  "), y, 0f, y + s.dim.fontSpacing * 0.9f)
        sw.right = sw.left + sw.height() * 2.5f
        swatchPaint.style = Paint.Style.FILL
        swatchPaint.color = colour
        c.drawRect(sw, swatchPaint)
        c.drawRect(sw, s.line)
        y += rowH

        // Quick picks.
        val n = Theme.PRESETS.size
        val gap = rowH * 0.15f
        val side = min(rowH * 0.85f, (w - gap * (n - 1)) / n)
        for ((k, p) in Theme.PRESETS.withIndex()) {
            val box = RectF(left + k * (side + gap), y, left + k * (side + gap) + side, y + side)
            swatchPaint.color = p
            c.drawRect(box, swatchPaint)
            c.drawRect(box, if (p == colour) thick else s.line)
            swatches += Swatch(i, p, box)
        }
        y += rowH

        val names = arrayOf("HUE", "SATURATION", "BRIGHTNESS")
        for (ch in 0 until 3) {
            val v = b.hsv[ch]
            val text = if (ch == 0) "${v.toInt()}°" else "${Math.round(v * 100)} %"
            slider(c, s, Slider(i, ch, names[ch], RectF(left, y, left + w, y + rowH), RectF()), text)
            y += rowH
        }
        return y
    }

    /** Draws a slider row and registers it for touch. */
    private fun slider(c: Canvas, s: ToolStyle, proto: Slider, text: String) {
        val row = proto.row
        val labelW = s.dim.measureText("BRIGHTNESS  ")
        val valueW = s.text.measureText(" 100 %")
        val track = RectF(row.left + labelW, row.top + row.height() * 0.3f, row.right - valueW, row.top + row.height() * 0.7f)
        val sl = Slider(proto.block, proto.channel, proto.label, row, track)
        sliders += sl
        val ty = row.centerY() - (s.text.ascent() + s.text.descent()) / 2
        c.drawText(sl.label, row.left, ty, s.dim)
        c.drawText(text, row.right - s.text.measureText(text), ty, s.text)
        val cy = track.centerY()
        if (sl.block >= 0 && sl.channel == 0) {
            // The hue track shows the hues themselves.
            val b = blocks[sl.block]
            val steps = 36
            swatchPaint.style = Paint.Style.STROKE
            swatchPaint.strokeWidth = thick.strokeWidth
            for (k in 0 until steps) {
                swatchPaint.color = Theme.hsv(k * 10f, max(0.6f, b.hsv[1]), max(0.6f, b.hsv[2]))
                val x0 = track.left + track.width() * k / steps
                c.drawLine(x0, cy, x0 + track.width() / steps, cy, swatchPaint)
            }
            swatchPaint.style = Paint.Style.FILL
        } else {
            c.drawLine(track.left, cy, track.right, cy, s.line)
        }
        val x = track.left + track.width() * value(sl).coerceIn(0f, 1f)
        if (!(sl.block >= 0 && sl.channel == 0)) c.drawLine(track.left, cy, x, cy, thick)
        c.drawCircle(x, cy, track.height() * 0.45f, s.fill)
    }

    /** The open tab; the panel reopens on the one last used. */
    private var tab: Int
        get() = lastTab
        set(v) { lastTab = v }

    private companion object {
        val TABS = arrayOf("COLOURS", "SCREENSAVER", "SECURITY")
        var lastTab = 0
    }
}
