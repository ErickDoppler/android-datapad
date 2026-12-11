package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.KeyEvent
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.DesktopSaves
import com.example.datapad.desk.Presets
import com.example.datapad.desk.SavedDesktop
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind

/**
 * SAVE / LOAD DESKTOP: the ready-made desktops and the ones the user saved, in one list. Tap
 * a row to select it; the buttons at the foot say what can be done with it.
 *
 *  - SAVE keeps the desktop as it is now, named like Launchpad-11-12-26. Always on.
 *  - LOAD-REPLACE replaces the open desktop with the selected one (asks twice).
 *  - LOAD-NEW puts a saved desktop in the DESKTOPS selector as an element of its own. A save
 *    named like a ready-made desktop takes that one's place there.
 *  - RENAME and DELETE are for saves. Deleting a save that stood in for a ready-made desktop
 *    brings the ready-made one back.
 *  - RESTORE is for ready-made desktops: it removes what stands in for it in the selector.
 *
 * A drag scrolls the list. Main thread.
 */
class SavesPanel(
    private val desktop: Desktop,
    private val host: Host,
) : Panel {

    interface Host {
        /** Replaces the open desktop with the ready-made [p]; false when it does not fit. */
        fun loadPreset(p: Presets.Preset): Boolean
        fun loadSaved(s: SavedDesktop)
        fun close()
        fun redraw()
    }

    override val title = "SAVE / LOAD DESKTOP"
    override val wide get() = true

    private val saves: DesktopSaves get() = desktop.saves
    private val form = Form()

    /** "d:<preset id>" or "s:<save id>". */
    private var selected: String? = null
    private var armed: String? = null
    private var note: String? = null
    private var scroll = 0f
    private var overflow = 0f
    private var dragY = 0f
    private var dragScroll = 0f

    private var renaming: String? = null
    private val draft = StringBuilder()
    private var keyboard: ((Boolean) -> Unit)? = null

    private class Row(val key: String, val name: String, val tag: String, val header: Boolean = false)

    private val rows = ArrayList<Row>()
    private val rowBoxes = ArrayList<Pair<RectF, Row>>()
    private val buttons = ArrayList<Pair<RectF, String>>()

    override fun attach(keyboard: (Boolean) -> Unit) { this.keyboard = keyboard }

    private fun save(): SavedDesktop? = selected?.takeIf { it.startsWith("s:") }?.let { saves.get(it.substring(2)) }
    private fun preset(): Presets.Preset? = selected?.takeIf { it.startsWith("d:") }?.let { Presets.byId(it.substring(2)) }

    private fun buildRows() {
        rows.clear()
        rows += Row("", "READY-MADE", "", header = true)
        for (p in Presets.all) {
            val over = saves.overriding(p.name)
            rows += Row("d:${p.id}", DesktopSaves.title(p.name), if (over != null) "REPLACED BY ${over.name}" else "DEFAULT")
        }
        rows += Row("", "MY SAVES", "", header = true)
        val mine = saves.list()
        if (mine.isEmpty()) rows += Row("", "NOTHING SAVED YET: TAP SAVE", "", header = true)
        for (s in mine) rows += Row("s:${s.id}", s.name, if (s.inMenu) "IN MENU" else "")
        if (selected != null && rows.none { it.key == selected }) selected = null
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        buildRows()
        rowBoxes.clear()
        buttons.clear()
        form.begin(r, s)
        val pad = s.text.textSize * 0.5f
        val h = s.text.fontSpacing * 1.5f

        if (renaming != null) {
            drawRename(c, r, s, pad, h)
            return
        }

        // The buttons, at the foot: six in a row when they fit, else in as many rows as it takes.
        val labels = listOf("SAVE", "LOAD-REPLACE", "LOAD-NEW", "RENAME", "DELETE", "RESTORE")
        val bw = labels.maxOf { s.text.measureText(it) } + pad * 3
        val perRow = (((r.width() - pad) / (bw + pad)).toInt()).coerceIn(1, labels.size)
        val lines = (labels.size + perRow - 1) / perRow
        val footTop = r.bottom - pad - lines * (h + pad)
        val sv = save()
        val pr = preset()
        val on = mapOf(
            "SAVE" to true,
            "LOAD-REPLACE" to (sv != null || pr != null),
            "LOAD-NEW" to (sv != null),
            "RENAME" to (sv != null),
            "DELETE" to (sv != null),
            "RESTORE" to (pr != null),
        )
        for ((i, l) in labels.withIndex()) {
            val col = i % perRow
            val line = i / perRow
            val b = RectF(r.left + pad + col * (bw + pad), footTop + pad + line * (h + pad), r.left + pad + col * (bw + pad) + bw, footTop + pad + line * (h + pad) + h)
            val label = when {
                l == "LOAD-REPLACE" && armed == "replace" -> "SURE?"
                l == "DELETE" && armed == "delete" -> "SURE?"
                l == "LOAD-NEW" && sv?.inMenu == true -> "UNLOAD"
                else -> l
            }
            drawButton(c, s, b, label, on.getValue(l), armed != null && label == "SURE?")
            if (on.getValue(l)) buttons += b to l
        }

        // A line of what happened, above the buttons.
        val say = note ?: hint(sv, pr)
        val noteY = footTop - pad * 0.3f
        c.drawText(PlayerText.fit(say, s.dim, r.width() - pad * 2), r.left + pad, noteY - s.dim.descent(), s.dim)

        // The list.
        val top = r.top + pad * 0.5f
        val bottom = noteY - s.dim.fontSpacing - pad * 0.3f
        val rowH = h
        val total = rows.size * rowH
        overflow = (total - (bottom - top)).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, overflow)
        c.save()
        c.clipRect(r.left, top, r.right, bottom)
        var y = top - scroll
        for (row in rows) {
            if (y + rowH >= top && y <= bottom) {
                val box = RectF(r.left + pad * 0.5f, y, r.right - pad * 0.5f, y + rowH)
                if (row.header) {
                    c.drawText(row.name, r.left + pad, box.centerY() - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
                } else {
                    if (row.key == selected) { c.drawRect(box, s.fill.let { fillFaint(it) }) ; c.drawRect(box, s.line) }
                    val ty = box.centerY() - (s.text.ascent() + s.text.descent()) / 2
                    val tagW = if (row.tag.isEmpty()) 0f else s.dim.measureText(row.tag) + pad * 2
                    c.drawText(PlayerText.fit(row.name, s.text, box.width() - tagW - pad * 2), box.left + pad, ty, s.text)
                    if (row.tag.isNotEmpty()) c.drawText(row.tag, box.right - pad - s.dim.measureText(row.tag), box.centerY() - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
                    rowBoxes += box to row
                }
            }
            y += rowH
        }
        c.restore()
    }

    private val faint = Paint()
    private fun fillFaint(p: Paint): Paint { faint.set(p); faint.alpha = 60; return faint }

    private fun drawButton(c: Canvas, s: ToolStyle, b: RectF, label: String, enabled: Boolean, hot: Boolean) {
        if (hot) c.drawRect(b, fillFaint(s.fill))
        val line = if (enabled) s.line else dimLine(s)
        c.drawRect(b, line)
        val p = if (enabled) s.text else s.dim
        c.drawText(label, b.centerX() - p.measureText(label) / 2, b.centerY() - (p.ascent() + p.descent()) / 2, p)
    }

    private val dimPaint = Paint()
    private fun dimLine(s: ToolStyle): Paint { dimPaint.set(s.line); dimPaint.alpha = 70; return dimPaint }

    private fun hint(sv: SavedDesktop?, pr: Presets.Preset?): String = when {
        sv != null -> "${sv.name}: LOAD-REPLACE, LOAD-NEW, RENAME OR DELETE"
        pr != null -> "${DesktopSaves.title(pr.name)}: LOAD-REPLACE OR RESTORE"
        else -> "SAVE KEEPS THE DESKTOP AS IT IS. TAP A ROW FOR MORE."
    }

    private fun drawRename(c: Canvas, r: RectF, s: ToolStyle, pad: Float, h: Float) {
        form.text(c, "RENAME ${saves.get(renaming!!)?.name.orEmpty()}", s.dim)
        form.field(c, s, "NAME".padEnd(6), draft.toString(), true, r.width()) {}
        val y = form.y
        val ok = RectF(r.left + pad, y, r.left + pad + s.text.measureText("CANCEL") + pad * 3, y + h)
        val cancel = RectF(ok.right + pad, y, ok.right + pad + ok.width(), y + h)
        form.button(c, s, ok, "OK", false) { commitRename() }
        form.button(c, s, cancel, "CANCEL", false) { stopRename() }
        note?.let { c.drawText(it, r.left + pad, y + h + pad + s.dim.fontSpacing, s.dim) }
    }

    // ------------------------------------------------------------------ touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (renaming != null) {
            if (kind == TouchKind.TAP) form.tap(x, y)
            return false
        }
        when (kind) {
            TouchKind.DRAG_START -> { dragY = y; dragScroll = scroll; return overflow > 0f }
            TouchKind.DRAG -> { scroll = (dragScroll - (y - dragY)).coerceIn(0f, overflow); host.redraw() }
            TouchKind.DRAG_END -> Unit
            TouchKind.TAP -> {
                val b = buttons.firstOrNull { it.first.contains(x, y) }
                if (b != null) { press(b.second); host.redraw(); return true }
                val row = rowBoxes.firstOrNull { it.first.contains(x, y) }?.second
                if (row != null) {
                    selected = row.key
                    armed = null
                    note = null
                    host.redraw()
                }
            }
        }
        return true
    }

    private fun press(button: String) {
        val sv = save()
        val pr = preset()
        when (button) {
            "SAVE" -> {
                armed = null
                val name = saves.nameFor(desktop.name.ifEmpty { "Desktop" })
                val made = saves.add(name, desktop.current)
                if (made == null) note = "CANNOT SAVE"
                else { selected = "s:${made.id}"; note = "SAVED AS ${made.name}" }
            }
            "LOAD-REPLACE" -> {
                if (armed != "replace") { armed = "replace"; note = "TAP AGAIN: THE OPEN DESKTOP IS REPLACED"; return }
                armed = null
                when {
                    sv != null -> { host.loadSaved(sv); host.close() }
                    pr != null -> {
                        val over = saves.overriding(pr.name)
                        if (over != null) { host.loadSaved(over); host.close() }
                        else if (host.loadPreset(pr)) host.close() else note = "THAT DESKTOP DOES NOT FIT THIS SCREEN"
                    }
                }
            }
            "LOAD-NEW" -> {
                armed = null
                if (sv == null) return
                if (sv.inMenu) {
                    saves.setInMenu(sv.id, false)
                    note = "TAKEN OUT OF THE DESKTOPS MENU"
                } else {
                    saves.setInMenu(sv.id, true)
                    val over = Presets.all.firstOrNull { it.name.equals(sv.name, true) }
                    note = if (over != null) "IN THE DESKTOPS MENU, IN PLACE OF ${DesktopSaves.title(over.name)}" else "ADDED TO THE DESKTOPS MENU"
                }
            }
            "RENAME" -> {
                armed = null
                if (sv == null) return
                renaming = sv.id
                draft.setLength(0)
                draft.append(sv.name)
                note = null
                keyboard?.invoke(true)
            }
            "DELETE" -> {
                if (sv == null) return
                if (armed != "delete") { armed = "delete"; note = "TAP AGAIN: ${sv.name} IS DELETED"; return }
                armed = null
                val over = sv.inMenu && Presets.all.any { it.name.equals(sv.name, true) }
                if (saves.delete(sv.id)) {
                    selected = null
                    note = if (over) "DELETED; THE READY-MADE DESKTOP IS BACK" else "DELETED"
                } else note = "CANNOT DELETE"
            }
            "RESTORE" -> {
                armed = null
                if (pr == null) return
                val over = saves.overriding(pr.name)
                if (over != null) {
                    saves.setInMenu(over.id, false)
                    note = "${DesktopSaves.title(pr.name)} RESTORED; ${over.name} IS OUT OF THE MENU"
                } else note = "${DesktopSaves.title(pr.name)} IS ALREADY ORIGINAL"
            }
        }
    }

    // ----------------------------------------------------------------- rename

    private fun commitRename() {
        val id = renaming ?: return
        val why = saves.rename(id, draft.toString())
        if (why != null) { note = why; host.redraw(); return }
        stopRename()
        note = "RENAMED"
        host.redraw()
    }

    private fun stopRename() {
        renaming = null
        keyboard?.invoke(false)
        host.redraw()
    }

    override fun onText(t: String) {
        if (renaming == null) return
        for (ch in t) if (draft.length < DesktopSaves.MAX_NAME) draft.append(ch)
        note = null
        host.redraw()
    }

    override fun onKey(code: Int, ctrl: Boolean): Boolean {
        if (renaming == null) return false
        when (code) {
            KeyEvent.KEYCODE_DEL -> if (draft.isNotEmpty()) draft.setLength(draft.length - 1)
            KeyEvent.KEYCODE_ENTER -> { commitRename(); return true }
            else -> return false
        }
        note = null
        host.redraw()
        return true
    }

    override fun onKeyboardClosed() {
        // The keyboard went away under a rename: keep the field, the buttons still work.
        host.redraw()
    }

    override fun onClosed() {
        keyboard?.invoke(false)
    }

    private object PlayerText {
        fun fit(text: String, p: Paint, room: Float): String {
            if (p.measureText(text) <= room) return text
            var t = text
            while (t.length > 1 && p.measureText("$t...") > room) t = t.dropLast(1)
            return "$t..."
        }
    }
}
