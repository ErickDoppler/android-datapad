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
import java.util.Locale
import com.example.datapad.media.Kind
import com.example.datapad.media.MediaLibrary
import com.example.datapad.media.ModArchive
import com.example.datapad.media.SortBy
import com.example.datapad.media.TrackOrder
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
 * Three lists behind three tabs: MY TRACKS (what there is to listen to), MOD ARCHIVE
 * (the newest tracker modules on modarchive.org: a tap saves one into the Music
 * folder and plays it) and RECORDINGS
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

    private enum class Tab(val label: String) { MUSIC("MY TRACKS"), VIDEOS("VIDEO"), ARCHIVE("MOD ARCHIVE"), RECORDINGS("RECORDINGS") }

    private class Pane {
        /** Everything the scan found; [tracks] is what the quick filter lets through, in order. */
        var source: List<Track> = emptyList()
        /** The file type shown (an extension, lower case), or null for all. */
        var filter: String? = null
        var tracks: List<Track> = emptyList()
        var scanned = false
        var scroll = 0
    }

    private val panes = Tab.values().associateWith { Pane() }

    /** The MOD ARCHIVE list; it is fetched when its tab is first shown, never before. */
    private var entries: List<ModArchive.Entry> = emptyList()
    private var archiveWhy: String? = null
    private var loading = false
    private var fetching = -1L
    private fun count() = if (tab == Tab.ARCHIVE) entries.size else pane.tracks.size
    private var tab = Tab.MUSIC
    private val pane get() = panes.getValue(tab)

    private var target = -1
    private var note: String? = null
    private var closed = false
    private var sortBy = SortBy.NAME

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
        tab = Tab.values().firstOrNull { it.name == o.optString("tab") && it != Tab.ARCHIVE } ?: Tab.MUSIC
        sortBy = SortBy.of(o.optString("sort"))
        recorder.addListener(recChanged)
        scan(Tab.MUSIC)
        scan(Tab.RECORDINGS)
        if (tab == Tab.VIDEOS) scan(Tab.VIDEOS)
    }

    private fun scan(which: Tab) {
        val done: (List<Track>) -> Unit = { list ->
            if (!closed) {
                val p = panes.getValue(which)
                // The recordings keep their order, newest first; the music is ordered as chosen.
                p.source = if (which == Tab.MUSIC) list.filter { !MediaLibrary.isVideo(it) } else list
                if (p.filter != null && types(p).none { it == p.filter }) p.filter = null
                arrange(which, p)
                p.scanned = true
                if (which == tab) ctx.publish("tracks", p.tracks.size)
                ctx.redraw(0)
            }
        }
        when (which) {
            Tab.MUSIC -> MediaLibrary.scan(ctx.app, done)
            Tab.VIDEOS -> MediaLibrary.scanVideos(ctx.app, done)
            else -> MediaLibrary.scanRecordings(ctx.app, done)
        }
    }

    /** The extension of a track's file, lower case; empty when it has none. */
    private fun ext(t: Track): String {
        val e = t.path.ifEmpty { t.uri }.substringAfterLast('.', "").lowercase(Locale.US)
        return if (e.length in 1..5 && e.all { it.isLetterOrDigit() }) e else ""
    }

    /** The file types in a pane, for the quick filter. */
    private fun types(p: Pane): List<String> = p.source.map { ext(it) }.filter { it.isNotEmpty() }.distinct().sorted()

    /** What a pane shows: the source through the filter; the music in the chosen order, the recordings newest first. */
    private fun arrange(which: Tab, p: Pane) {
        val kept = p.filter?.let { f -> p.source.filter { ext(it) == f } } ?: p.source
        p.tracks = if (which == Tab.MUSIC || which == Tab.VIDEOS) TrackOrder.sorted(kept, sortBy) else kept
    }

    private fun save() {
        ctx.saveConfig(JSONObject().put("player", target).put("tab", tab.name).put("sort", sortBy.id).toString())
    }

    private fun show(which: Tab) {
        if (which == tab) return
        tab = which
        note = null
        ctx.publish("tracks", count())
        if (which == Tab.ARCHIVE) { if (entries.isEmpty()) loadArchive(false) } else scan(which)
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

    private fun loadArchive(force: Boolean) {
        if (loading) return
        loading = true
        archiveWhy = null
        ModArchive.list(ctx.app, force) { list, why ->
            loading = false
            if (!closed) {
                if (list != null) entries = list
                archiveWhy = why
                if (tab == Tab.ARCHIVE) ctx.publish("tracks", count())
                ctx.redraw(0)
            }
        }
        ctx.redraw(0)
    }

    /** A tap on a module: pause it if it is the one playing, else save it (once) and play it. */
    private fun pickEntry(i: Int) {
        val p = player()
        val e = entries[i]
        if (p < 0) {
            note = "NO PLAYER: PUT MEDIA PLAYER IN AN AREA"
            ctx.redraw(0)
            return
        }
        val uri = ModArchive.track(ctx.app, e).uri
        if (ctx.bus.value(p, "track") == uri && ctx.bus.value(p, "playing") == true) {
            ctx.bus.command(p, "pause")
            ctx.redraw(0)
            return
        }
        if (fetching >= 0) return
        note = null
        fetching = e.id
        ctx.redraw(0)
        ModArchive.save(ctx.app, e) { _, why ->
            fetching = -1
            if (!closed) {
                if (why != null) {
                    note = why
                } else {
                    // Everything already saved goes in the queue, so next and previous work.
                    val saved = entries.filter { ModArchive.saved(ctx.app, it) }
                    val tracks = saved.map { ModArchive.track(ctx.app, it) }
                    ctx.bus.command(player(), "play", mapOf("tracks" to tracks, "index" to saved.indexOfFirst { it.id == e.id }))
                    scan(Tab.MUSIC)
                }
                ctx.redraw(0)
            }
        }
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
                        if (i in 0 until count()) {
                            when {
                                tab == Tab.ARCHIVE -> pickEntry(i)
                                tab == Tab.RECORDINGS && x >= editX && x < editEnd -> editNote(i)
                                else -> pick(i)
                            }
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
        if (tab != Tab.ARCHIVE) {
            add("shuffle" to "SHUFFLE")
            add("sort" to "SORT: ${sortBy.label} > ${sortBy.next().label}")
            val all = types(pane)
            if (all.size > 1 || pane.filter != null) {
                val next = if (pane.filter == null) all.firstOrNull() else all.getOrNull(all.indexOf(pane.filter) + 1)
                add("filter" to "TYPE: ${pane.filter?.uppercase(Locale.US) ?: "ALL"} > ${next?.uppercase(Locale.US) ?: "ALL"}")
            }
        }
        add("rescan" to if (tab == Tab.ARCHIVE) "REFRESH ARCHIVE" else "RESCAN")
        if (!MediaLibrary.permitted(ctx.app) || !MediaLibrary.videoPermitted(ctx.app)) add("allow" to "ALLOW MUSIC LIBRARY")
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
            "shuffle" -> {
                val p = pane
                p.tracks = TrackOrder.shuffled(p.tracks)
                p.scroll = 0
                note = "SHUFFLED"
                ctx.redraw(0)
                return false
            }
            "sort" -> {
                sortBy = sortBy.next()
                save()
                for (t in listOf(Tab.MUSIC, Tab.VIDEOS, Tab.RECORDINGS)) {
                    val p = panes.getValue(t)
                    p.tracks = TrackOrder.sorted(p.tracks, sortBy)
                    p.scroll = 0
                }
                note = "SORTED BY ${sortBy.label}"
                ctx.redraw(0)
                return true
            }
            "filter" -> {
                val p = pane
                val all = types(p)
                val next = if (p.filter == null) all.firstOrNull() else all.getOrNull(all.indexOf(p.filter) + 1)
                p.filter = next
                arrange(tab, p)
                p.scroll = 0
                note = if (next == null) "SHOWING ALL FILE TYPES" else "SHOWING ${next.uppercase(Locale.US)} ONLY"
                ctx.publish("tracks", p.tracks.size)
                ctx.redraw(0)
                return true
            }
            "rescan" -> if (tab == Tab.ARCHIVE) loadArchive(true) else scan(tab)
            "allow" -> ctx.askPermissions(*MediaLibrary.permissions)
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
            val w = minOf(s.text.measureText(t.label) + pad * 2, (room - pad) / Tab.values().size)
            val b = tabBoxes[i]
            b.set(x, r.top + pad * 0.6f, x + w, r.top + pad * 0.6f + tabH)
            if (t == tab) c.drawRect(b, mark)
            c.drawRect(b, s.line)
            val label = PlayerTool.fit(t.label, s.text, w - pad)
            c.drawText(label, b.centerX() - s.text.measureText(label) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2,
                if (t == tab) s.text else s.dim)
            x += w + pad * 0.5f
        }
        val status = "${count()}" + if (p >= 0) "  > AREA $p" else "  NO PLAYER"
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
        if (tab == Tab.ARCHIVE) {
            drawArchive(c, r, s, pad, room, y, p)
            return
        }
        val tracks = pane.tracks
        if (tracks.isEmpty()) {
            val lines = when {
                !pane.scanned -> listOf("SCANNING...")
                tab == Tab.RECORDINGS -> listOf("NO RECORDINGS YET")
                tab == Tab.VIDEOS && MediaLibrary.videoPermitted(ctx.app) -> listOf("NO VIDEOS FOUND")
                tab == Tab.VIDEOS -> listOf("NO VIDEOS YET", "MENU: ALLOW MUSIC LIBRARY", "OR COPY FILES INTO THE", "DATAPAD'S MUSIC FOLDER")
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
            c.drawText(PlayerTool.fit(name, s.text, room - tw - pad * 2), r.left + pad, base, kindPaint(s, TrackOrder.kind(t)))
            y += rowH
        }
        if (tracks.size > fits) {
            val h = listBottom - listTop
            val sx = r.right - pad * 0.4f
            c.drawLine(sx, listTop + h * scroll / tracks.size, sx, listTop + h * (scroll + fits) / tracks.size, s.text)
        }
    }

    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The text paint in the colour of a file type; the theme's own for plain audio. */
    private fun kindPaint(s: ToolStyle, kind: Kind): Paint {
        val color = kind.color ?: return s.text
        tint.set(s.text)
        tint.color = color
        return tint
    }

    /** The MOD ARCHIVE rows: title and uploader, then SAVED or the size. */
    private fun drawArchive(c: Canvas, r: RectF, s: ToolStyle, pad: Float, room: Float, top: Float, p: Int) {
        var y = top
        if (entries.isEmpty()) {
            val lines = when {
                loading -> listOf("LOADING FROM MODARCHIVE.ORG...")
                archiveWhy != null -> listOf(archiveWhy!!, "MENU: REFRESH ARCHIVE")
                else -> listOf("NOTHING LOADED", "MENU: REFRESH ARCHIVE")
            }
            for (line in lines) {
                c.drawText(PlayerTool.fit(line, s.text, room), r.left + pad, y - s.text.ascent(), s.text)
                y += s.text.fontSpacing
            }
            return
        }
        rowH = s.text.fontSpacing * 1.4f
        val fits = ((listBottom - listTop) / rowH).toInt().coerceAtLeast(1)
        pane.scroll = pane.scroll.coerceIn(0, maxOf(0, entries.size - fits))
        val scroll = pane.scroll
        val current = if (p >= 0) ctx.bus.value(p, "track") else null
        for (i in scroll until minOf(entries.size, scroll + fits)) {
            val e = entries[i]
            val on = current != null && ModArchive.track(ctx.app, e).uri == current
            val base = y + rowH / 2 - (s.text.ascent() + s.text.descent()) / 2
            if (on) c.drawRect(r.left + pad * 0.5f, y, r.right - pad, y + rowH, mark)
            val right = when {
                fetching == e.id -> "SAVING..."
                ModArchive.saved(ctx.app, e) -> "SAVED"
                else -> "${e.size} ${e.format}".trim()
            }
            val tw = s.dim.measureText(right)
            c.drawText(right, r.right - pad * 1.5f - tw, base, s.dim)
            val name = (if (on) "> " else "") + e.title + if (e.artist.isNotEmpty()) " - ${e.artist}" else ""
            c.drawText(PlayerTool.fit(name, s.text, room - tw - pad * 2), r.left + pad, base, s.text)
            y += rowH
        }
        if (entries.size > fits) {
            val h = listBottom - listTop
            val sx = r.right - pad * 0.4f
            c.drawLine(sx, listTop + h * scroll / entries.size, sx, listTop + h * (scroll + fits) / entries.size, s.text)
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
