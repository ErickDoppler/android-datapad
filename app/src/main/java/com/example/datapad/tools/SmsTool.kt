package com.example.datapad.tools

import android.Manifest
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.example.datapad.sms.Conversation
import com.example.datapad.sms.Msg
import com.example.datapad.sms.SmsBox
import com.example.datapad.sms.SmsModel
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * A text-message client: the conversations on the phone, a thread to read and a
 * line to answer on. SEND is the only thing that ever sends, and only what is
 * typed in front of it; BASIC and other areas can read what arrived but cannot
 * send, so no program can run up a bill. Messages are the phone's SMS store;
 * what the datapad sends is also kept in its own outbox, because Android lets
 * only the default messaging app write to the store.
 *
 * Needs the SMS permissions, asked from the menu only (ALLOW SMS), and a device
 * with a telephone; without either it says so and shows nothing.
 *
 * Publishes: from, text (the newest message received), count (conversations).
 */
class SmsTool(ctx: ToolContext) : Tool(ctx) {

    private enum class Mode { LIST, THREAD, NEW }
    private enum class Focus { TO, BODY }

    private val main = Handler(Looper.getMainLooper())
    private val box = SmsBox(ctx.app) { reload() }
    private var mode = Mode.LIST
    private var focus = Focus.BODY
    private var openKey: String? = null
    private var convs: List<Conversation> = emptyList()
    private var loading = false

    @Volatile private var problem: String? = null
    private val to = StringBuilder()
    private val draft = StringBuilder()
    private var scroll = 0f // pixels from the top in the list, from the newest end in a thread
    private var lastDragY = 0f
    private var note: String? = null
    private var noteUntil = 0L
    private var lastFrom: String? = null

    private val rows = ArrayList<Pair<String, RectF>>()
    private var back: RectF? = null
    private var newBtn: RectF? = null
    private var sendBtn: RectF? = null
    private var toBox: RectF? = null
    private var bodyBox: RectF? = null
    private var viewport = RectF()
    private var contentHeight = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clock = SimpleDateFormat("dd MMM HH:mm", Locale.US)

    init {
        problem = check()
    }

    private fun check(): String? = when {
        !box.hasTelephony() -> "NO SMS ON THIS DEVICE"
        !box.canRead() || !box.canSend() -> "NO PERMISSION - MENU: ALLOW SMS"
        else -> null
    }

    // ------------------------------------------------------------ data

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) {
            problem = check()
            if (problem == null) {
                box.start()
                reload()
            }
        } else {
            box.stop()
            ctx.hideKeyboard()
        }
        ctx.redraw(0)
    }

    private fun reload() {
        if (problem != null || loading) return
        loading = true
        Thread({
            val msgs = box.read()
            val list = SmsModel.conversations(msgs)
            main.post {
                loading = false
                convs = list
                publish()
                if (openKey != null && list.none { it.key == openKey }) {
                    // Nothing yet in a thread just started: keep it open.
                    if (mode == Mode.THREAD && to.isEmpty()) mode = Mode.LIST
                }
                ctx.redraw(0)
            }
        }, "sms-read").start()
    }

    private fun publish() {
        ctx.publish("count", convs.size)
        val newest = convs.mapNotNull { c -> c.messages.lastOrNull { it.incoming }?.let { c to it } }.maxByOrNull { it.second.date }
        if (newest != null) {
            val key = "${newest.second.address}|${newest.second.date}"
            if (key != lastFrom) {
                lastFrom = key
                ctx.publish("from", newest.second.address)
                ctx.publish("text", newest.second.body)
            }
        }
    }

    private fun current(): Conversation? = convs.firstOrNull { it.key == openKey }

    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + 3000
        ctx.redraw(0)
        main.postDelayed({ ctx.redraw(0) }, 3100)
    }

    private fun send() {
        val address = if (mode == Mode.THREAD) current()?.address ?: return else to.toString()
        val number = SmsModel.cleanNumber(address) ?: return say("NOT A NUMBER TO SEND TO")
        val body = draft.toString().trim()
        if (body.isEmpty()) return say("NOTHING TO SEND")
        if (!box.send(number, body)) return say("COULD NOT SEND")
        draft.setLength(0)
        if (mode == Mode.NEW) {
            openKey = SmsModel.keyOf(number)
            mode = Mode.THREAD
            to.setLength(0)
        }
        scroll = 0f
        say("SENDING...")
        // The outbox has it now; read it back.
        reload()
    }

    // ------------------------------------------------------------ input

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (problem != null) return false
        when (kind) {
            TouchKind.TAP -> tap(x, y)
            TouchKind.DRAG_START -> {
                lastDragY = y
                return viewport.contains(x, y)
            }
            TouchKind.DRAG -> {
                val dy = y - lastDragY
                lastDragY = y
                // The list scrolls with the finger; a thread is read from the bottom, so the other way.
                scroll = (scroll + if (mode == Mode.LIST) -dy else dy).coerceIn(0f, max(0f, contentHeight - viewport.height()))
                ctx.redraw(16)
            }
            TouchKind.DRAG_END -> Unit
        }
        return false
    }

    private fun tap(x: Float, y: Float) {
        if (back?.contains(x, y) == true) {
            mode = Mode.LIST
            to.setLength(0)
            draft.setLength(0)
            scroll = 0f
            ctx.hideKeyboard()
        } else if (newBtn?.contains(x, y) == true) {
            mode = Mode.NEW
            focus = Focus.TO
            ctx.showKeyboard()
        } else if (sendBtn?.contains(x, y) == true) {
            send()
        } else if (toBox?.contains(x, y) == true) {
            focus = Focus.TO
            ctx.showKeyboard()
        } else if (bodyBox?.contains(x, y) == true) {
            focus = Focus.BODY
            ctx.showKeyboard()
        } else if (mode == Mode.LIST) {
            rows.firstOrNull { it.second.contains(x, y) }?.let {
                openKey = it.first
                mode = Mode.THREAD
                focus = Focus.BODY
                scroll = 0f
            }
        }
        ctx.redraw(0)
    }

    private fun field() = if (mode == Mode.NEW && focus == Focus.TO) to else draft

    override fun onText(text: String) {
        val f = field()
        if (f === to) {
            for (ch in text) if (ch.isDigit() || ch == '+' || ch == ' ' || ch == '-') if (f.length < 20) f.append(ch)
        } else if (mode != Mode.LIST) {
            if (f.length + text.length <= MAX_BODY) f.append(text)
        }
        ctx.redraw(0)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (mode == Mode.LIST) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                val f = field()
                if (f.isNotEmpty()) f.setLength(f.length - 1)
            }
            KeyEvent.KEYCODE_ENTER -> if (mode == Mode.NEW && focus == Focus.TO) focus = Focus.BODY else send()
            else -> return false
        }
        ctx.redraw(0)
        return true
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (box.hasTelephony() && (!box.canRead() || !box.canSend())) add("allow" to "ALLOW SMS")
        if (problem == null) {
            add("new" to "NEW MESSAGE")
            if (mode != Mode.LIST) add("list" to "ALL CONVERSATIONS")
            add("refresh" to "REFRESH")
        }
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> if (!ctx.askPermissions(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)) say("OPEN THE DESKTOP TO ALLOW")
            "new" -> { mode = Mode.NEW; focus = Focus.TO; to.setLength(0); draft.setLength(0); ctx.showKeyboard() }
            "list" -> { mode = Mode.LIST; scroll = 0f; ctx.hideKeyboard() }
            "refresh" -> reload()
        }
        ctx.redraw(0)
        return false
    }

    override fun onPermissionsChanged() {
        problem = check()
        if (problem == null && state.run == Run.RUNNING) {
            box.start()
            reload()
        }
        ctx.redraw(0)
    }

    override fun onKeyboardClosed() {
        ctx.redraw(0)
    }

    // ------------------------------------------------------------ drawing

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        rows.clear()
        back = null; newBtn = null; sendBtn = null; toBox = null; bodyBox = null
        val pad = s.text.textSize * 0.5f
        val lh = s.text.fontSpacing
        val title = when (mode) {
            Mode.LIST -> "SMS"
            Mode.THREAD -> current()?.address ?: "SMS"
            Mode.NEW -> "NEW MESSAGE"
        }
        val why = problem
        var y = r.top + pad - s.dim.ascent()
        if (mode == Mode.LIST) {
            c.drawText(title, r.left + pad, y, s.dim)
        } else {
            val b = RectF(r.left + pad, r.top + pad * 0.5f, r.left + pad * 3 + s.text.measureText("<"), r.top + pad * 1.5f + lh)
            button(c, b, "<", s)
            back = b
            var t = title
            val room = r.width() - b.width() - pad * 3
            while (t.length > 3 && s.dim.measureText(t) > room) t = t.dropLast(1)
            c.drawText(t, b.right + pad, y, s.dim)
        }
        if (why != null) {
            val tw = s.dim.measureText(why)
            c.drawText(why, r.centerX() - tw / 2, r.centerY(), s.dim)
            return
        }
        val headBottom = r.top + pad * 1.5f + lh
        if (mode == Mode.LIST) {
            val label = "NEW"
            val b = RectF(r.right - pad * 3 - s.text.measureText(label), r.top + pad * 0.5f, r.right - pad, headBottom)
            button(c, b, label, s)
            newBtn = b
        }
        val kb = ctx.keyboardTop
        val bottom = if (kb < r.bottom) max(r.top + lh * 6, kb - pad) else r.bottom
        var viewBottom = bottom - pad
        if (mode != Mode.LIST) viewBottom = drawComposer(c, RectF(r.left, headBottom, r.right, bottom), s, pad, lh)
        viewport = RectF(r.left + pad, headBottom + pad, r.right - pad, viewBottom)
        if (viewport.height() < lh) return
        c.save()
        c.clipRect(viewport)
        when (mode) {
            Mode.LIST -> drawList(c, s, pad, lh)
            Mode.THREAD -> drawThread(c, s, pad, lh)
            Mode.NEW -> if (focus == Focus.TO || draft.isEmpty()) hint(c, s, "TYPE THE NUMBER, THEN THE MESSAGE")
        }
        c.restore()
        val n = note
        if (n != null && SystemClock.uptimeMillis() < noteUntil) {
            val tw = s.text.measureText(n)
            paint.color = Color.BLACK
            paint.alpha = 200
            c.drawRect(r.left + pad, headBottom + pad, r.left + pad * 3 + tw, headBottom + pad * 3 + lh, paint)
            paint.alpha = 255
            c.drawText(n, r.left + pad * 2, headBottom + pad * 2 - s.text.ascent(), s.text)
        }
    }

    private fun hint(c: Canvas, s: ToolStyle, text: String) {
        c.drawText(text, viewport.left, viewport.top - s.dim.ascent(), s.dim)
    }

    private fun button(c: Canvas, b: RectF, label: String, s: ToolStyle) {
        c.drawRect(b, s.line)
        c.drawText(label, b.centerX() - s.text.measureText(label) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
    }

    private fun drawList(c: Canvas, s: ToolStyle, pad: Float, lh: Float) {
        if (convs.isEmpty()) {
            hint(c, s, if (loading) "READING..." else "NO MESSAGES")
            contentHeight = 0f
            return
        }
        val rowH = lh * 2.4f
        contentHeight = rowH * convs.size
        scroll = scroll.coerceIn(0f, max(0f, contentHeight - viewport.height()))
        var y = viewport.top - scroll
        for (cv in convs) {
            if (y + rowH >= viewport.top && y <= viewport.bottom) {
                val rect = RectF(viewport.left, y, viewport.right, y + rowH)
                rows.add(cv.key to rect)
                val m = cv.last
                val time = clock.format(Date(m.date))
                val tw = s.dim.measureText(time)
                c.drawText(fit(cv.address, viewport.width() - tw - pad, s.text), rect.left, y + pad * 0.3f - s.text.ascent(), s.text)
                c.drawText(time, rect.right - tw, y + pad * 0.3f - s.dim.ascent(), s.dim)
                val prefix = if (m.incoming) "" else "> "
                c.drawText(fit(prefix + m.body.replace('\n', ' '), viewport.width(), s.dim), rect.left, y + pad * 0.3f + lh - s.dim.ascent(), s.dim)
                c.drawLine(rect.left, rect.bottom - 1, rect.right, rect.bottom - 1, s.line)
            }
            y += rowH
        }
    }

    private fun fit(text: String, width: Float, p: Paint): String {
        if (p.measureText(text) <= width) return text
        var t = text
        while (t.length > 1 && p.measureText("$t...") > width) t = t.dropLast(1)
        return "$t..."
    }

    private class Line(val text: String, val right: Boolean, val dim: Boolean)

    private fun drawThread(c: Canvas, s: ToolStyle, pad: Float, lh: Float) {
        val cv = current()
        if (cv == null) {
            hint(c, s, "NO MESSAGES YET")
            contentHeight = 0f
            return
        }
        val lines = ArrayList<Line>()
        for (m in cv.messages.takeLast(80)) {
            lines.add(Line(stamp(m), !m.incoming, true))
            for (t in SmsModel.wrap(m.body, viewport.width() * 0.9f) { s.text.measureText(it) }) lines.add(Line(t, !m.incoming, false))
            lines.add(Line("", false, true))
        }
        contentHeight = lines.size * lh
        scroll = scroll.coerceIn(0f, max(0f, contentHeight - viewport.height()))
        // The newest at the bottom; scroll moves back in time.
        var y = if (contentHeight <= viewport.height()) viewport.top else viewport.bottom + scroll - contentHeight
        for (l in lines) {
            if (y + lh >= viewport.top && y <= viewport.bottom && l.text.isNotEmpty()) {
                val p = if (l.dim) s.dim else s.text
                val x = if (l.right) viewport.right - p.measureText(l.text) else viewport.left
                c.drawText(l.text, x, y - p.ascent(), p)
            }
            y += lh
        }
    }

    private fun stamp(m: Msg): String {
        val state = when {
            m.incoming -> ""
            m.type == SmsBox.TYPE_QUEUED || m.type == 4 -> " SENDING"
            m.type == SmsBox.TYPE_FAILED -> " FAILED"
            else -> ""
        }
        return clock.format(Date(m.date)) + state
    }

    /** The line to type on, and SEND; returns where the messages may reach down to. */
    private fun drawComposer(c: Canvas, area: RectF, s: ToolStyle, pad: Float, lh: Float): Float {
        val h = lh * 1.7f
        val sendW = s.text.measureText("SEND") + pad * 3
        var top = area.bottom - pad - h
        val body = RectF(area.left + pad, top, area.right - pad * 2 - sendW, top + h)
        val send = RectF(body.right + pad, top, area.right - pad, top + h)
        bodyBox = body
        sendBtn = send
        button(c, send, "SEND", s)
        val info = if (draft.isNotEmpty()) "${draft.length}  ${SmsModel.partsFor(draft.length)}x" else ""
        val reserve = if (info.isEmpty()) 0f else s.dim.measureText(info) + pad
        field(c, body, draft.toString(), focus == Focus.BODY || mode == Mode.THREAD, s, pad, lh, if (draft.isEmpty()) "MESSAGE" else null, reserve)
        if (info.isNotEmpty()) c.drawText(info, body.right - pad - s.dim.measureText(info), body.centerY() - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
        if (mode == Mode.NEW) {
            top -= pad + h
            val t = RectF(area.left + pad, top, area.right - pad, top + h)
            toBox = t
            field(c, t, to.toString(), focus == Focus.TO, s, pad, lh, if (to.isEmpty()) "TO: NUMBER" else null)
        }
        return top - pad
    }

    private fun field(c: Canvas, b: RectF, text: String, active: Boolean, s: ToolStyle, pad: Float, lh: Float, placeholder: String?, reserve: Float = 0f) {
        c.drawRect(b, s.line)
        if (active) {
            val old = s.line.strokeWidth
            s.line.strokeWidth = old * 2
            c.drawRect(b, s.line)
            s.line.strokeWidth = old
        }
        val p = if (placeholder != null) s.dim else s.text
        var shown = placeholder ?: (text + if (active) "_" else "")
        // A long line shows its end, where the typing is.
        while (shown.length > 1 && p.measureText(shown) > b.width() - pad * 2 - reserve) shown = shown.substring(1)
        c.drawText(shown, b.left + pad, b.centerY() - (p.ascent() + p.descent()) / 2, p)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        box.stop()
    }

    companion object {
        private const val MAX_BODY = 1000
    }
}
