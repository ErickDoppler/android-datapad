package com.example.datapad.tools

import android.Manifest
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.view.KeyEvent
import com.example.datapad.files.Paths
import com.example.datapad.ui.Form
import java.io.File
import com.example.datapad.media.MediaLibrary
import com.example.datapad.media.Track
import com.example.datapad.media.mediaTime
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject

/**
 * Two lists behind two tabs: MUSIC (what there is to listen to) and RECORDINGS
 * (the voice notes, newest first, under a RECORD button). A tap plays in a
 * MEDIA PLAYER area: the list goes over the bus as the player's queue, starting
 * at the tapped track. A tap on the track already playing pauses it. Drag
 * scrolls. With several players, the menu picks which one this list drives.
 *
 * Recording needs no player: the button is the dictaphone itself. EDIT on a
 * note opens a panel to rename or delete it.
 *
 * Publishes: tracks (how many are shown).
 */
class PlaylistTool(ctx: ToolContext) : Tool(ctx) {

    private enum class Tab(val label: String) { MUSIC("MUSIC"), RECORDINGS("RECORDINGS") }

    private class Pane {
        var tracks: List<Track> = emptyList()
        var scanned = false
        var scroll = 0
    }

    private val panes = mapOf(Tab.MUSIC to Pane(), Tab.RECORDINGS to Pane())
    private var tab = Tab.MUSIC
    private val pane get() = panes.getValue(tab)

    private var target = -1
    private var note: String? = null
    private var closed = false

    private var dragY = 0f
    private var dragScroll = 0
    private var rowH = 1f
    private var listTop = 0f
    private var listBottom = 0f
    private val tabBoxes = Array(Tab.values().size) { RectF() }
    private val recBox = RectF()
    private val mark = Paint()
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    private val form = Form()
    /** The voice note the panel is about, and what is being typed for it. */
    private var noteFile: File? = null
    private val draft = StringBuilder()
    private var typing = false
    private var armed = false
    private var said: String? = null
    private var editX = Float.MAX_VALUE
    private var editEnd = Float.MAX_VALUE

    private val recorder = ctx.sensors.recorder
    private var wasRecording = recorder.recording
    private val recChanged: () -> Unit = {
        // A finished recording belongs in the list at once.
        if (wasRecording && !recorder.recording) scan(Tab.RECORDINGS)
        wasRecording = recorder.recording
        ctx.redraw(0)
    }

    // Redraw when the player this list drives moves to another track.
    private val following = ctx.bus.subscribe(null, "track") { area, _, _ -> if (area == player()) ctx.redraw(0) }

    init {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        target = o.optInt("player", -1)
        if (o.optString("tab") == Tab.RECORDINGS.name) tab = Tab.RECORDINGS
        recorder.addListener(recChanged)
        scan(Tab.MUSIC)
        scan(Tab.RECORDINGS)
    }

    private fun scan(which: Tab) {
        val done: (List<Track>) -> Unit = { list ->
            if (!closed) {
                val p = panes.getValue(which)
                p.tracks = list
                p.scanned = true
                if (which == tab) ctx.publish("tracks", list.size)
                ctx.redraw(0)
            }
        }
        if (which == Tab.MUSIC) MediaLibrary.scan(ctx.app, done) else MediaLibrary.scanRecordings(ctx.app, done)
    }

    private fun save() {
        ctx.saveConfig(JSONObject().put("player", target).put("tab", tab.name).toString())
    }

    private fun show(which: Tab) {
        if (which == tab) return
        tab = which
        note = null
        ctx.publish("tracks", pane.tracks.size)
        scan(which)
        save()
        ctx.redraw(0)
    }

    /** The areas holding a media player. */
    private fun players(): List<Int> = ctx.bus.snapshot().entries
        .filter { it.key.endsWith(".role") && it.value == PlayerTool.ROLE }
        .mapNotNull { it.key.substringBefore('.').toIntOrNull() }
        .sorted()

    /** The player this list drives: the chosen one while it exists, else the first. */
    private fun player(): Int {
        val all = players()
        return if (target in all) target else all.firstOrNull() ?: -1
    }

    private fun pick(i: Int) {
        val p = player()
        val tracks = pane.tracks
        if (p < 0) {
            note = "NO PLAYER: PUT MEDIA PLAYER IN AN AREA"
        } else {
            note = null
            val playingIt = ctx.bus.value(p, "track") == tracks[i].uri && ctx.bus.value(p, "playing") == true
            if (playingIt) ctx.bus.command(p, "pause")
            else ctx.bus.command(p, "play", mapOf("tracks" to tracks, "index" to i))
        }
        ctx.redraw(0)
    }

    private fun toggleRecord() {
        note = null
        when {
            recorder.recording -> recorder.stop()
            !ctx.sensors.spectrum.permitted -> note =
                if (ctx.askPermissions(Manifest.permission.RECORD_AUDIO)) "ALLOW THE MIC, THEN PRESS RECORD"
                else "OPEN THE DESKTOP TO ALLOW THE MIC"
            state.run != Run.RUNNING -> note = "MENU: GO, THEN RECORD"
            else -> {
                // The music would end up on the recording.
                for (p in players()) ctx.bus.command(p, "pause")
                note = recorder.start(this)
            }
        }
        ctx.redraw(0)
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run != Run.RUNNING) recorder.stopIfOwner(this)
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                val t = tabBoxes.indexOfFirst { it.contains(x, y) }
                when {
                    t >= 0 -> show(Tab.values()[t])
                    recBox.contains(x, y) -> toggleRecord()
                    y >= listTop && y < listBottom -> {
                        val i = pane.scroll + ((y - listTop) / rowH).toInt()
                        if (i in pane.tracks.indices) {
                            if (tab == Tab.RECORDINGS && x >= editX && x < editEnd) editNote(i) else pick(i)
                        }
                    }
                }
            }
            TouchKind.DRAG_START -> { dragY = y; dragScroll = pane.scroll }
            TouchKind.DRAG -> { pane.scroll = (dragScroll - ((y - dragY) / rowH).toInt()).coerceAtLeast(0); ctx.redraw() }
            TouchKind.DRAG_END -> Unit
        }
        return true
    }

    // -------------------------------------------------------- one voice note

    private fun editNote(i: Int) {
        val path = Uri.parse(pane.tracks[i].uri).path ?: return
        noteFile = File(path)
        draft.setLength(0)
        draft.append(File(path).nameWithoutExtension)
        typing = false
        armed = false
        said = null
        ctx.openPanel()
    }

    private fun renameNote() {
        val file = noteFile ?: return
        val why = MediaLibrary.renameNote(file, draft.toString())
        said = why ?: "RENAMED"
        if (why == null) {
            noteFile = File(file.parentFile, "${draft.toString().trim()}.${file.extension}")
            typing = false
            ctx.hideKeyboard()
            scan(Tab.RECORDINGS)
        }
        ctx.redraw(0)
    }

    private fun deleteNote() {
        val file = noteFile ?: return
        if (!armed) {
            armed = true
        } else {
            said = if (file.delete()) "DELETED" else "CANNOT DELETE IT"
            if (!file.exists()) noteFile = null
            typing = false
            ctx.hideKeyboard()
            scan(Tab.RECORDINGS)
        }
        ctx.redraw(0)
    }

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        form.begin(r, s)
        val file = noteFile
        if (file == null) {
            form.text(c, said ?: "TAP EDIT ON A VOICE NOTE", s.text)
            return
        }
        form.text(c, "VOICE NOTE  ${Paths.fullSize(file.length())}", s.dim)
        form.field(c, s, "NAME", draft.toString(), typing, s.text.measureText("M") * 28) {
            typing = true
            armed = false
            ctx.showKeyboard()
            ctx.redraw(0)
        }
        form.wideButton(c, s, "RENAME", false) { renameNote() }
        form.wideButton(c, s, if (armed) "TAP AGAIN TO DELETE FOR GOOD" else "DELETE", armed) { deleteNote() }
        said?.let { form.text(c, it, s.text) }
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean = kind == TouchKind.TAP && form.tap(x, y)

    override fun onPanelClosed() {
        if (typing) ctx.hideKeyboard()
        typing = false
        armed = false
        noteFile = null
    }

    override fun onText(text: String) {
        if (!typing || draft.length >= 80) return
        draft.append(text)
        said = null
        ctx.redraw(0)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (!typing) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> if (draft.isNotEmpty()) draft.setLength(draft.length - 1)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { renameNote(); return true }
            else -> return false
        }
        said = null
        ctx.redraw(0)
        return true
    }

    override fun onKeyboardClosed() {
        typing = false
        ctx.redraw(0)
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        add("record" to if (recorder.recording) "STOP RECORDING" else "RECORD")
        if (players().size > 1) add("player" to "PLAYER: AREA ${player()}")
        add("rescan" to "RESCAN")
        if (!MediaLibrary.permitted(ctx.app)) add("allow" to "ALLOW MUSIC LIBRARY")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "record" -> { show(Tab.RECORDINGS); toggleRecord() }
            "player" -> {
                val all = players()
                if (all.isEmpty()) return false
                target = all[(all.indexOf(player()) + 1) % all.size]
                save()
                ctx.redraw(0)
                return true
            }
            "rescan" -> scan(tab)
            "allow" -> ctx.askPermissions(MediaLibrary.permission)
        }
        return false
    }

    /** Also called each time the desktop comes back, so new files show up. */
    override fun onPermissionsChanged() {
        scan(Tab.MUSIC)
        scan(Tab.RECORDINGS)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val room = r.width() - pad * 2
        val p = player()
        mark.color = s.fill.color
        mark.alpha = 50

        // The tabs, and on the right which player they drive.
        val tabH = s.text.fontSpacing * 1.4f
        var x = r.left + pad
        for ((i, t) in Tab.values().withIndex()) {
            val w = minOf(s.text.measureText(t.label) + pad * 2, (room - pad) / 2)
            val b = tabBoxes[i]
            b.set(x, r.top + pad * 0.6f, x + w, r.top + pad * 0.6f + tabH)
            if (t == tab) c.drawRect(b, mark)
            c.drawRect(b, s.line)
            val label = PlayerTool.fit(t.label, s.text, w - pad)
            c.drawText(label, b.centerX() - s.text.measureText(label) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2,
                if (t == tab) s.text else s.dim)
            x += w + pad * 0.5f
        }
        val status = "${pane.tracks.size}" + if (p >= 0) "  > AREA $p" else "  NO PLAYER"
        val sw = s.dim.measureText(status)
        if (x + sw + pad * 2 < r.right) {
            c.drawText(status, r.right - pad - sw, tabBoxes[0].centerY() - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
        }
        var y = tabBoxes[0].bottom + pad * 0.6f

        if (tab == Tab.RECORDINGS) {
            val h = s.text.fontSpacing * 1.6f
            recBox.set(r.left + pad, y, r.right - pad, y + h)
            c.drawRect(recBox, s.line)
            val label = if (recorder.recording) "STOP  ${mediaTime(recorder.elapsedMs)}" else "RECORD"
            val lw = s.text.measureText(label)
            val u = h * 0.22f
            val left = recBox.centerX() - (lw + u * 2 + pad) / 2
            dot.color = RED
            if (recorder.recording) c.drawRect(left, recBox.centerY() - u, left + u * 2, recBox.centerY() + u, dot)
            else c.drawCircle(left + u, recBox.centerY(), u, dot)
            c.drawText(label, left + u * 2 + pad, recBox.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
            y = recBox.bottom + pad * 0.6f
        } else {
            recBox.setEmpty()
        }

        note?.let {
            c.drawText(PlayerTool.fit(it, s.text, room), r.left + pad, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing
        }
        listTop = y
        listBottom = r.bottom - pad * 0.5f
        val tracks = pane.tracks
        if (tracks.isEmpty()) {
            val lines = when {
                !pane.scanned -> listOf("SCANNING...")
                tab == Tab.RECORDINGS -> listOf("NO RECORDINGS YET")
                MediaLibrary.permitted(ctx.app) -> listOf("NO MUSIC FOUND")
                else -> listOf("NO MUSIC YET", "MENU: ALLOW MUSIC LIBRARY", "OR COPY FILES INTO THE", "DATAPAD'S MUSIC FOLDER")
            }
            for (line in lines) {
                c.drawText(PlayerTool.fit(line, s.text, room), r.left + pad, y - s.text.ascent(), s.text)
                y += s.text.fontSpacing
            }
            return
        }
        rowH = s.text.fontSpacing * 1.4f
        val fits = ((listBottom - listTop) / rowH).toInt().coerceAtLeast(1)
        pane.scroll = pane.scroll.coerceIn(0, maxOf(0, tracks.size - fits))
        val scroll = pane.scroll
        val current = if (p >= 0) ctx.bus.value(p, "track") else null
        for (i in scroll until minOf(tracks.size, scroll + fits)) {
            val t = tracks[i]
            val on = t.uri == current
            val base = y + rowH / 2 - (s.text.ascent() + s.text.descent()) / 2
            if (on) c.drawRect(r.left + pad * 0.5f, y, r.right - pad, y + rowH, mark)
            val time = if (t.durationMs > 0) mediaTime(t.durationMs) else ""
            var tw = s.dim.measureText(time)
            c.drawText(time, r.right - pad * 1.5f - tw, base, s.dim)
            if (tab == Tab.RECORDINGS) {
                // EDIT sits left of the length: rename or delete this note.
                val ew = s.dim.measureText("EDIT")
                editEnd = r.right - pad * 1.5f - tw
                editX = editEnd - ew - pad * 2
                c.drawRect(editX + pad * 0.5f, y + rowH * 0.1f, editEnd - pad * 0.5f, y + rowH * 0.9f, s.line)
                c.drawText("EDIT", editX + pad, base, s.dim)
                tw += ew + pad * 2
            }
            val name = (if (on) "> " else "") + t.title + if (t.artist.isNotEmpty()) " - ${t.artist}" else ""
            c.drawText(PlayerTool.fit(name, s.text, room - tw - pad * 2), r.left + pad, base, s.text)
            y += rowH
        }
        if (tracks.size > fits) {
            val h = listBottom - listTop
            val sx = r.right - pad * 0.4f
            c.drawLine(sx, listTop + h * scroll / tracks.size, sx, listTop + h * (scroll + fits) / tracks.size, s.text)
        }
    }

    override fun onDestroy() {
        closed = true
        recorder.stopIfOwner(this)
        recorder.removeListener(recChanged)
        following.close()
    }

    private companion object {
        const val RED = 0xFFFF2A6D.toInt()
    }
}
