package com.example.datapad.tools

import android.Manifest
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Rect
import android.view.Surface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.example.datapad.media.Deck
import com.example.datapad.media.PlayHistory
import com.example.datapad.media.MediaLibrary
import com.example.datapad.media.PlayQueue
import com.example.datapad.media.Remote
import com.example.datapad.media.Repeat
import com.example.datapad.media.Track
import com.example.datapad.media.TrackOrder
import com.example.datapad.media.mediaTime
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.io.File

/**
 * The media player: one track at a time from its queue, with previous, play /
 * pause, next and a bar to seek on. A PLAYLIST area fills the queue; with no
 * playlist, PLAY takes everything the library has.
 *
 * The fourth button records a voice note ([com.example.datapad.media.Recorder]);
 * playing and recording stop each other.
 *
 * Music goes on with the screen off or the desktop closed. STOP pauses and
 * keeps the place, HALT also lets the file and the audio go.
 *
 * Commands: play { tracks, index } or { path }, pause, resume, toggle, next,
 * prev, record, stoprecord. Publishes: role, track (its URI), title, playing, position, duration.
 */
class PlayerTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val queue = PlayQueue()
    private val deck = Deck(ctx.app, ::onReady, ::onEnded, ::onFailed, ::onInterrupted)

    /** Headset and Bluetooth buttons. They do what the buttons here do. */
    private val remote = Remote(ctx.app, ::remotePlay, ::pause, ::skip)

    /** What the user asked for; the area's state decides whether it happens now. */
    private var wantPlaying = false
    private var resumeAtMs = 0L
    private var failures = 0
    private var note: String? = null
    private var closed = false

    private val bar = RectF()
    private var picture: Rect? = null
    private val black = Paint().apply { color = android.graphics.Color.BLACK }
    private val prevBox = RectF()
    private val playBox = RectF()
    private val nextBox = RectF()
    private val recBox = RectF()
    private val recorder = ctx.sensors.recorder
    private val recChanged: () -> Unit = { ctx.redraw(0) }
    private var dragging = false

    // The history list under the player when it is open as a panel.
    private var inPanel = false
    private val histBox = RectF()
    private var histScroll = 0
    private var histRow = 1f
    private var histDragY = 0f
    private var histDragFrom = 0
    private var histDrag = false
    private val histTint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onPanelShown(hosted: Boolean) {
        inPanel = hosted
        histScroll = 0
        ctx.redraw(0)
    }
    private var dragMs = 0L
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()

    private val saver = Runnable { saveNow() }

    private val tick = object : Runnable {
        override fun run() {
            publish()
            ctx.redraw(0)
            if (deck.playing) main.postDelayed(this, TICK_MS)
        }
    }

    init {
        val o = parse(ctx.config)
        queue.repeat = Repeat.of(o.optString("repeat"))
        queue.shuffle = o.optBoolean("shuffle")
        recorder.addListener(recChanged)
        val last = o.optString("track")
        if (last.isNotEmpty()) {
            // Come back to the last track, paused, where it was.
            val at = o.optLong("at")
            val scan = if ("/Recordings/" in last) MediaLibrary::scanRecordings else MediaLibrary::scan
            scan(ctx.app) { list ->
                val i = list.indexOfFirst { it.uri == last }
                if (!closed && i >= 0 && queue.current == null) {
                    queue.set(list, i)
                    resumeAtMs = at
                    publish()
                    ctx.redraw(0)
                }
            }
        }
        ctx.publish("role", ROLE)
        ctx.publish("playing", false)
    }

    private fun parse(json: String) = try { JSONObject(json) } catch (_: Exception) { JSONObject() }

    // --------------------------------------------------------------- playback

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run != Run.RUNNING) recorder.stopIfOwner(this)
        when (new.run) {
            Run.RUNNING -> apply()
            Run.STOPPED -> { deck.run(false); saveSoon() }
            Run.HALTED -> {
                if (deck.loaded) resumeAtMs = deck.positionMs
                deck.close()
                saveSoon()
            }
        }
        watch()
    }

    /** Brings the deck in line with the wish and the area's state. */
    private fun apply() {
        if (state.run != Run.RUNNING) return
        val t = queue.current ?: return
        if (tryVideo(t)) return
        if (wantPlaying && !deck.loaded) deck.open(t.uri, resumeAtMs)
        deck.run(wantPlaying)
        watch()
    }

    private fun watch() {
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun isVideo(t: Track) = MediaLibrary.isVideo(t)

    /**
     * A video plays in the full-screen video panel, over the queue's videos; the player steps aside.
     * True when it went there. Only while running and wanted: a halted player (the playlist's panel is up) tries again on starting.
     */
    private fun tryVideo(t: Track): Boolean {
        if (!wantPlaying || state.run != Run.RUNNING || !isVideo(t)) return false
        val videos = queue.tracks.filter { isVideo(it) }
        if (!ctx.openVideo(videos, videos.indexOfFirst { it.uri == t.uri }.coerceAtLeast(0))) return false
        PlayHistory.add(ctx.app, t)
        wantPlaying = false
        deck.close()
        saveSoon()
        watch()
        ctx.refreshStates()
        return true
    }

    private fun load(t: Track?) {
        if (t == null) return
        deck.close()
        resumeAtMs = 0
        note = null
        if (tryVideo(t)) return
        if (state.run == Run.RUNNING) {
            deck.open(t.uri, 0)
            deck.run(wantPlaying)
        }
        // What is played goes in the history, newest first; it is what the panel lists.
        if (wantPlaying) PlayHistory.add(ctx.app, t)
        saveSoon()
        watch()
    }

    /** A tap on a row of the history: play it from there, or pause it when it is what is playing. */
    private fun pickHistory(i: Int) {
        val list = PlayHistory.tracks(ctx.app)
        val t = list.getOrNull(i) ?: return
        if (queue.current?.uri == t.uri && wantPlaying) { pause(); ctx.redraw(0); return }
        queue.set(list, i)
        wantPlaying = true
        load(queue.current)
        ctx.refreshStates()
        ctx.redraw(0)
    }

    private fun onReady() {
        failures = 0
        watch()
    }

    private fun onEnded() {
        val t = queue.next(auto = true)
        if (t == null) {
            wantPlaying = false
            deck.run(false)
            deck.seek(0)
            resumeAtMs = 0
            watch()
        } else {
            load(t)
        }
    }

    private fun onFailed() {
        // Skip a file that will not play, but not round and round when none will.
        failures++
        val bad = queue.current?.title ?: "?"
        if (failures >= queue.tracks.size) {
            wantPlaying = false
            note = "CANNOT PLAY $bad"
        } else {
            load(queue.next(auto = false))
            note = "SKIPPED $bad"
        }
        watch()
    }

    private fun onInterrupted() {
        wantPlaying = false
        deck.run(false)
        saveSoon()
        watch()
    }

    private fun play() {
        recorder.stop()
        note = null
        failures = 0
        if (queue.current == null) {
            MediaLibrary.scan(ctx.app) { list ->
                if (closed) return@scan
                if (list.isEmpty()) {
                    note = "NO MUSIC FOUND"
                } else {
                    queue.set(list)
                    wantPlaying = true
                    load(queue.current)
                }
                ctx.redraw(0)
            }
            return
        }
        wantPlaying = true
        apply()
        ctx.redraw(0)
    }

    private fun pause() {
        wantPlaying = false
        deck.run(false)
        saveSoon()
        watch()
    }

    private fun toggle() = if (wantPlaying) pause() else play()

    // Also while it has been told to play: a track picked in a playlist panel starts at once, not when the panel closes.
    override fun keepsRunningInPanel() = deck.playing || recorder.recording || wantPlaying

    /** Playing now. For the screensaver's buttons. */
    val isPlaying: Boolean get() = deck.playing

    /** Play or pause, as the transport button does. */
    fun toggleFromSaver() = toggle()

    private fun toggleRecord() {
        note = null
        when {
            recorder.recording -> recorder.stop()
            !ctx.sensors.spectrum.permitted -> note =
                if (ctx.askPermissions(Manifest.permission.RECORD_AUDIO)) "ALLOW THE MIC, THEN PRESS RECORD"
                else "OPEN THE DESKTOP TO ALLOW THE MIC"
            state.run != Run.RUNNING -> note = "MENU: GO, THEN RECORD"
            else -> {
                pause()
                note = recorder.start(this)
            }
        }
        ctx.redraw(0)
    }

    private fun skip(forward: Boolean) {
        failures = 0
        // PREVIOUS a few seconds in goes back to the start of this track first.
        if (!forward && position() > RESTART_MS) seekTo(0)
        else load(if (forward) queue.next(auto = false) else queue.previous())
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "play" -> {
                val list = (args["tracks"] as? List<*>)?.filterIsInstance<Track>()
                val path = args["path"] as? String
                when {
                    !list.isNullOrEmpty() -> queue.set(list, (args["index"] as? Number)?.toInt() ?: 0)
                    path != null -> File(path).let { queue.set(listOf(Track(Uri.fromFile(it).toString(), it.nameWithoutExtension))) }
                    else -> { play(); return }
                }
                failures = 0
                recorder.stop()
                wantPlaying = true
                load(queue.current)
                ctx.refreshStates()
            }
            "pause" -> pause()
            "resume" -> play()
            "toggle" -> toggle()
            "next" -> skip(true)
            "prev" -> skip(false)
            "record" -> if (!recorder.recording) toggleRecord()
            "stoprecord" -> recorder.stop()
        }
    }

    // ------------------------------------------------------------------ state

    private fun remotePlay() {
        // A button on a headset cannot wake an area the user stopped.
        if (state.run == Run.RUNNING) play()
    }

    private fun publish() {
        val t = queue.current
        remote.update(if (state.run == Run.HALTED) null else t?.title, deck.playing, position(), length())
        ctx.publish("track", t?.uri ?: "")
        ctx.publish("title", t?.title ?: "")
        ctx.publish("playing", deck.playing)
        ctx.publish("position", (position() / 1000).toInt())
        ctx.publish("duration", (length() / 1000).toInt())
    }

    private fun length() = deck.durationMs.takeIf { it > 0 } ?: queue.current?.durationMs ?: 0L

    private fun position() = if (deck.loaded) deck.positionMs else resumeAtMs

    // Saved a moment later and cancelled on destroy: a tool being removed must
    // not write its settings over whatever takes its area.
    private fun saveSoon() {
        main.removeCallbacks(saver)
        main.post(saver)
    }

    private fun saveNow() {
        val old = parse(ctx.config)
        val o = JSONObject().put("repeat", queue.repeat.id).put("shuffle", queue.shuffle)
        val t = queue.current
        if (t != null) o.put("track", t.uri).put("at", position())
        // The last track is still being looked up: keep what was saved.
        else if (old.has("track")) o.put("track", old.optString("track")).put("at", old.optLong("at"))
        ctx.saveConfig(o.toString())
    }

    // ------------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = buildList {
        add("toggle" to if (wantPlaying) "PAUSE" else "PLAY")
        add("record" to if (recorder.recording) "STOP RECORDING" else "RECORD")
        add("repeat" to "REPEAT: " + queue.repeat.name)
        add("shuffle" to "SHUFFLE: " + if (queue.shuffle) "ON" else "OFF")
        if (!MediaLibrary.permitted(ctx.app)) add("allow" to "ALLOW MUSIC LIBRARY")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "toggle" -> toggle()
            "record" -> toggleRecord()
            "repeat" -> {
                queue.repeat = Repeat.values()[(queue.repeat.ordinal + 1) % Repeat.values().size]
                saveSoon()
                ctx.redraw(0)
                return true
            }
            "shuffle" -> {
                queue.shuffle = !queue.shuffle
                saveSoon()
                ctx.redraw(0)
                return true
            }
            "allow" -> ctx.askPermissions(*MediaLibrary.permissions)
        }
        return false
    }

    // ------------------------------------------------------------------ touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (inPanel && !histBox.isEmpty && histBox.contains(x, y) || histDrag) {
            val n = PlayHistory.tracks(ctx.app).size
            val fits = (histBox.height() / histRow).toInt().coerceAtLeast(1)
            when (kind) {
                TouchKind.TAP -> pickHistory(histScroll + ((y - histBox.top) / histRow).toInt())
                TouchKind.DRAG_START -> { histDrag = true; histDragY = y; histDragFrom = histScroll }
                TouchKind.DRAG -> {
                    histScroll = (histDragFrom - ((y - histDragY) / histRow).toInt()).coerceIn(0, maxOf(0, n - fits))
                    ctx.redraw(0)
                }
                TouchKind.DRAG_END -> histDrag = false
            }
            return true
        }
        when (kind) {
            TouchKind.TAP -> when {
                playBox.contains(x, y) -> toggle()
                prevBox.contains(x, y) -> skip(false)
                nextBox.contains(x, y) -> skip(true)
                recBox.contains(x, y) -> toggleRecord()
                onBar(x, y) -> seekTo(barMs(x))
            }
            TouchKind.DRAG_START -> {
                if (!onBar(x, y)) return false
                dragging = true
                dragMs = barMs(x)
            }
            TouchKind.DRAG -> if (dragging) { dragMs = barMs(x); ctx.redraw() }
            TouchKind.DRAG_END -> if (dragging) { dragging = false; seekTo(dragMs) }
        }
        return true
    }

    /** The bar is thin: a finger anywhere near its height counts. */
    private fun onBar(x: Float, y: Float) =
        length() > 0 && x >= bar.left - bar.height() && x <= bar.right + bar.height() &&
            y >= bar.top - bar.height() * 1.5f && y <= bar.bottom + bar.height() * 1.5f

    private fun barMs(x: Float) = (((x - bar.left) / bar.width()).coerceIn(0f, 1f) * length()).toLong()

    private fun seekTo(ms: Long) {
        resumeAtMs = ms
        deck.seek(ms)
        saveSoon()
        publish()
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------- draw

    override fun videoBox(): Rect? = picture

    override fun onSurface(surface: Surface?) = deck.setSurface(surface)

    /** The largest box of the picture's shape inside [room]. */
    private fun fitPicture(room: RectF): Rect? {
        if (deck.videoWidth <= 0 || deck.videoHeight <= 0 || room.width() < 16 || room.height() < 16) return null
        val scale = minOf(room.width() / deck.videoWidth, room.height() / deck.videoHeight)
        val w = deck.videoWidth * scale
        val h = deck.videoHeight * scale
        val x = room.centerX() - w / 2
        val y = room.centerY() - h / 2
        return Rect(x.toInt(), y.toInt(), (x + w).toInt(), (y + h).toInt())
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (!inPanel) { histBox.setEmpty(); drawPlayer(c, r, s); return }
        // Open as a panel: the player on top, the last thousand things played or recorded under it.
        val pad = s.text.textSize * 0.5f
        val top = RectF(r.left, r.top, r.right, r.top + maxOf(r.height() * 0.4f, minOf(r.height() * 0.6f, s.text.textSize * 11f)))
        drawPlayer(c, top, s)
        val list = PlayHistory.tracks(ctx.app)
        var y = top.bottom + pad * 0.3f
        c.drawLine(r.left + pad, y, r.right - pad, y, s.line)
        y += pad * 0.5f
        c.drawText(fit("HISTORY  ${list.size}", s.dim, r.width() - pad * 2), r.left + pad, y - s.dim.ascent(), s.dim)
        y += s.dim.fontSpacing + pad * 0.3f
        histRow = s.text.fontSpacing * 1.4f
        histBox.set(r.left + pad * 0.5f, y, r.right - pad, r.bottom - pad * 0.5f)
        if (list.isEmpty()) {
            c.drawText(fit("NOTHING PLAYED OR RECORDED YET", s.text, r.width() - pad * 2), r.left + pad, y - s.text.ascent(), s.text)
            return
        }
        val fits = (histBox.height() / histRow).toInt().coerceAtLeast(1)
        histScroll = histScroll.coerceIn(0, maxOf(0, list.size - fits))
        val current = queue.current?.uri
        for (i in histScroll until minOf(list.size, histScroll + fits)) {
            val t = list[i]
            val on = t.uri == current
            val base = y + histRow / 2 - (s.text.ascent() + s.text.descent()) / 2
            if (on) { histTint.color = s.fill.color; histTint.alpha = 50; c.drawRect(histBox.left, y, histBox.right, y + histRow, histTint) }
            val time = if (t.durationMs > 0) mediaTime(t.durationMs) else ""
            val tw = s.dim.measureText(time)
            c.drawText(time, histBox.right - pad - tw, base, s.dim)
            val kind = TrackOrder.kind(t)
            val paint = if (kind.color == null) s.text else histTint.also { it.set(s.text); it.color = kind.color }
            val name = (if (on) "> " else "") + t.title + if (t.artist.isNotEmpty()) " - ${t.artist}" else ""
            c.drawText(fit(name, paint, histBox.width() - tw - pad * 3), histBox.left + pad * 0.5f, base, paint)
            y += histRow
        }
        if (list.size > fits) {
            val h = histBox.height()
            val sx = r.right - pad * 0.4f
            c.drawLine(sx, histBox.top + h * histScroll / list.size, sx, histBox.top + h * (histScroll + fits) / list.size, s.text)
        }
    }

    private fun drawPlayer(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val room = r.width() - pad * 2
        val t = queue.current
        var y = r.top + pad - s.dim.ascent()
        var head = "PLAYER"
        if (t != null) head += "  ${queue.index + 1}/${queue.tracks.size}"
        head += "  REPEAT ${queue.repeat.name}" + if (queue.shuffle) "  SHUFFLE" else ""
        c.drawText(fit(head, s.dim, room), r.left + pad, y, s.dim)
        y += s.dim.descent() + pad * 0.5f

        // Buttons at the bottom, times and the seek bar above them.
        val btn = minOf(s.text.textSize * 3f, r.height() * 0.28f, (r.width() - pad * 5) / 4f)
        val btnTop = r.bottom - pad - btn
        val barH = s.text.textSize * 0.6f
        val timeY = btnTop - pad - s.dim.descent()
        val barTop = timeY + s.dim.ascent() - pad * 0.3f - barH
        bar.set(r.left + pad, barTop, r.right - pad, barTop + barH)

        // A video takes the room above the bar; its title is in the head line then.
        picture = if (note == null && !recorder.recording) fitPicture(RectF(r.left + pad, y, r.right - pad, barTop - pad * 0.5f)) else null
        picture?.let { c.drawRect(it, black) }

        // The title and what is wrong, in whatever room is left above the bar.
        if (picture == null && y + s.text.fontSpacing <= barTop) {
            c.drawText(fit(t?.title ?: "NOTHING QUEUED", s.text, room), r.left + pad, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing
        }
        val recording = if (recorder.recording) "RECORDING ${mediaTime(recorder.elapsedMs)}" else null
        val sub = recording ?: note ?: t?.artist?.takeIf { it.isNotEmpty() }
            ?: if (t == null) "PRESS PLAY OR USE A PLAYLIST" else null
        if (picture == null && sub != null && y + s.dim.fontSpacing <= barTop) {
            c.drawText(fit(sub, s.dim, room), r.left + pad, y - s.dim.ascent(), s.dim)
        }

        val total = length()
        val at = if (dragging) dragMs else position()
        if (bar.top > r.top) {
            c.drawRect(bar, s.line)
            if (total > 0) {
                val w = bar.width() * (at.toFloat() / total).coerceIn(0f, 1f)
                c.drawRect(bar.left, bar.top, bar.left + w, bar.bottom, s.fill)
            }
            c.drawText(mediaTime(at), bar.left, timeY, s.dim)
            val len = if (total > 0) mediaTime(total) else "--:--"
            c.drawText(len, bar.right - s.dim.measureText(len), timeY, s.dim)
        }

        val left = r.centerX() - btn * 2f - pad * 1.5f
        prevBox.set(left, btnTop, left + btn, btnTop + btn)
        playBox.set(prevBox.right + pad, btnTop, prevBox.right + pad + btn, btnTop + btn)
        nextBox.set(playBox.right + pad, btnTop, playBox.right + pad + btn, btnTop + btn)
        recBox.set(nextBox.right + pad, btnTop, nextBox.right + pad + btn, btnTop + btn)
        icon.color = s.fill.color
        c.drawRect(prevBox, s.line)
        c.drawRect(playBox, s.line)
        c.drawRect(nextBox, s.line)
        drawRecord(c, s, recBox, recorder.recording, icon)
        skipIcon(c, prevBox, forward = false)
        skipIcon(c, nextBox, forward = true)
        if (wantPlaying) {
            val u = btn / 10f
            val cx = playBox.centerX()
            val cy = playBox.centerY()
            c.drawRect(cx - u * 1.8f, cy - u * 2.2f, cx - u * 0.6f, cy + u * 2.2f, icon)
            c.drawRect(cx + u * 0.6f, cy - u * 2.2f, cx + u * 1.8f, cy + u * 2.2f, icon)
        } else {
            triangle(c, playBox.centerX() + btn * 0.04f, playBox.centerY(), btn * 0.24f, forward = true)
        }
    }

    private fun skipIcon(c: Canvas, b: RectF, forward: Boolean) {
        val h = b.height() * 0.17f
        val d = if (forward) 1f else -1f
        triangle(c, b.centerX() - d * h * 0.4f, b.centerY(), h, forward)
        val x = b.centerX() + d * h * 0.8f
        c.drawRect(x - h * 0.18f, b.centerY() - h, x + h * 0.18f, b.centerY() + h, icon)
    }

    private fun triangle(c: Canvas, cx: Float, cy: Float, h: Float, forward: Boolean) {
        val d = if (forward) h * 0.85f else -h * 0.85f
        shape.rewind()
        shape.moveTo(cx - d, cy - h)
        shape.lineTo(cx + d, cy)
        shape.lineTo(cx - d, cy + h)
        shape.close()
        c.drawPath(shape, icon)
    }

    override fun onDestroy() {
        closed = true
        recorder.stopIfOwner(this)
        recorder.removeListener(recChanged)
        main.removeCallbacksAndMessages(null)
        remote.release()
        deck.close()
    }

    companion object {
        /** Published as "role", so playlists can find players. */
        const val ROLE = "player"
        private const val TICK_MS = 500L
        private const val RESTART_MS = 3000L

        private const val RED = 0xFFFF2A6D.toInt()

        /** The record button: a red dot, or a red square to stop. Leaves [p] its colour. */
        fun drawRecord(c: Canvas, s: ToolStyle, b: RectF, recording: Boolean, p: Paint) {
            c.drawRect(b, s.line)
            val was = p.color
            p.color = RED
            val u = minOf(b.width(), b.height()) * 0.2f
            if (recording) c.drawRect(b.centerX() - u, b.centerY() - u, b.centerX() + u, b.centerY() + u, p)
            else c.drawCircle(b.centerX(), b.centerY(), u * 1.1f, p)
            p.color = was
        }

        /** [text] cut to [room] pixels. */
        fun fit(text: String, p: Paint, room: Float): String {
            val n = p.breakText(text, true, room.coerceAtLeast(0f), null)
            return if (n >= text.length) text else text.substring(0, n)
        }
    }
}
