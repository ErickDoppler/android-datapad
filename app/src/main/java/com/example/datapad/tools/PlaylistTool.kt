package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.media.MediaLibrary
import com.example.datapad.media.Track
import com.example.datapad.media.mediaTime
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject

/**
 * The music there is, and a tap plays it in a MEDIA PLAYER area: the list goes
 * over the bus as the player's queue, starting at the tapped track. A tap on
 * the track already playing pauses it. Drag scrolls. With several players, the
 * menu picks which one this list drives.
 *
 * Publishes: tracks (how many).
 */
class PlaylistTool(ctx: ToolContext) : Tool(ctx) {

    private var tracks: List<Track> = emptyList()
    private var scanned = false
    private var target = -1
    private var note: String? = null
    private var closed = false

    private var scroll = 0
    private var dragY = 0f
    private var dragScroll = 0
    private var rowH = 1f
    private var listTop = 0f
    private var listBottom = 0f
    private val mark = Paint()

    // Redraw when the player this list drives moves to another track.
    private val following = ctx.bus.subscribe(null, "track") { area, _, _ -> if (area == player()) ctx.redraw(0) }

    init {
        target = try { JSONObject(ctx.config).optInt("player", -1) } catch (_: Exception) { -1 }
        scan()
    }

    private fun scan() {
        MediaLibrary.scan(ctx.app) { list ->
            if (closed) return@scan
            tracks = list
            scanned = true
            ctx.publish("tracks", list.size)
            ctx.redraw(0)
        }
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

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> if (y >= listTop && y < listBottom) {
                val i = scroll + ((y - listTop) / rowH).toInt()
                if (i in tracks.indices) pick(i)
            }
            TouchKind.DRAG_START -> { dragY = y; dragScroll = scroll }
            TouchKind.DRAG -> { scroll = (dragScroll - ((y - dragY) / rowH).toInt()).coerceAtLeast(0); ctx.redraw() }
            TouchKind.DRAG_END -> Unit
        }
        return true
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (players().size > 1) add("player" to "PLAYER: AREA ${player()}")
        add("rescan" to "RESCAN")
        if (!MediaLibrary.permitted(ctx.app)) add("allow" to "ALLOW MUSIC LIBRARY")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "player" -> {
                val all = players()
                if (all.isEmpty()) return false
                target = all[(all.indexOf(player()) + 1) % all.size]
                ctx.saveConfig(JSONObject().put("player", target).toString())
                ctx.redraw(0)
                return true
            }
            "rescan" -> scan()
            "allow" -> ctx.askPermissions(MediaLibrary.permission)
        }
        return false
    }

    /** Also called each time the desktop comes back, so new files show up. */
    override fun onPermissionsChanged() = scan()

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val room = r.width() - pad * 2
        val p = player()
        var y = r.top + pad - s.dim.ascent()
        val head = "PLAYLIST  ${tracks.size}" + if (p >= 0) "  > AREA $p" else "  NO PLAYER"
        c.drawText(PlayerTool.fit(head, s.dim, room), r.left + pad, y, s.dim)
        y += s.dim.descent() + pad * 0.5f
        note?.let {
            c.drawText(PlayerTool.fit(it, s.text, room), r.left + pad, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing
        }
        listTop = y
        listBottom = r.bottom - pad * 0.5f
        if (tracks.isEmpty()) {
            val lines = when {
                !scanned -> listOf("SCANNING...")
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
        scroll = scroll.coerceIn(0, maxOf(0, tracks.size - fits))
        val current = if (p >= 0) ctx.bus.value(p, "track") else null
        mark.color = s.fill.color
        mark.alpha = 50
        for (i in scroll until minOf(tracks.size, scroll + fits)) {
            val t = tracks[i]
            val on = t.uri == current
            val base = y + rowH / 2 - (s.text.ascent() + s.text.descent()) / 2
            if (on) c.drawRect(r.left + pad * 0.5f, y, r.right - pad, y + rowH, mark)
            val time = if (t.durationMs > 0) mediaTime(t.durationMs) else ""
            val tw = s.dim.measureText(time)
            c.drawText(time, r.right - pad * 1.5f - tw, base, s.dim)
            val name = (if (on) "> " else "") + t.title + if (t.artist.isNotEmpty()) " - ${t.artist}" else ""
            c.drawText(PlayerTool.fit(name, s.text, room - tw - pad * 2), r.left + pad, base, s.text)
            y += rowH
        }
        if (tracks.size > fits) {
            val h = listBottom - listTop
            val x = r.right - pad * 0.4f
            c.drawLine(x, listTop + h * scroll / tracks.size, x, listTop + h * (scroll + fits) / tracks.size, s.text)
        }
    }

    override fun onDestroy() {
        closed = true
        following.close()
    }
}
