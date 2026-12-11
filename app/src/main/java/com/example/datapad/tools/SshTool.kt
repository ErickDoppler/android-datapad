package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.KeyEvent
import com.example.datapad.ssh.SshConnection
import com.example.datapad.ssh.SshException
import com.example.datapad.ssh.VtScreen
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.Form
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/**
 * A secure shell on a Raspberry Pi, a router or any other SSH server: a real
 * terminal (colours, cursor addressing, the alternate screen, so nano, vi, top
 * and htop work) over the app's own SSH client ([SshConnection], no library).
 *
 * HOST, PORT, USER and PASS are typed into the fields; CONNECT logs in with the
 * password. The password is never stored: it lives in the field until the
 * login succeeds and is then dropped. A server's host key is trusted on first
 * use and remembered (host and SHA-256 fingerprint); if it ever changes the
 * connection is refused and the menu offers FORGET HOST KEY.
 *
 * Once connected: tap to type; the bar under the screen has ESC, TAB, CTRL (for
 * the next key), ^C and the arrows, which a soft keyboard lacks. Drag scrolls
 * back. The session ends when the tool stops (the screen turning off stops it),
 * so run long jobs in tmux or screen.
 *
 * No commands: nothing outside this area can type into a shell.
 *
 * Publishes: connected, host.
 */
class SshTool(ctx: ToolContext) : Tool(ctx) {

    override fun keepsRunningInPanel() = true // an open session

    private enum class Phase { FORM, CONNECTING, ONLINE, ENDED }

    private val main = Handler(Looper.getMainLooper())
    private val tx = HandlerThread("ssh-tx").apply { start() }
    private val txh = Handler(tx.looper)
    private val form = Form()
    private val screen = VtScreen(80, 24)

    private var host = ""
    private var port = "22"
    private var user = ""
    private val pass = StringBuilder()
    private var focus = 0 // 0 host, 1 port, 2 user, 3 password
    private val hostKeys = JSONObject()

    @Volatile private var phase = Phase.FORM
    @Volatile private var status = ""
    @Volatile private var conn: SshConnection? = null
    @Volatile private var hostChanged = false
    @Volatile private var cancelled = false
    private var ctrlNext = false
    private var scrollBack = 0
    private var dragY = 0f
    private var dragBase = 0
    private var lineH = 1f
    private var charW = 1f
    private var formTop = 0f
    private var fitCols = 80
    private var fitRows = 24
    private val tp = Paint()
    private var tpSrc: Paint? = null
    private val bg = Paint()
    private val keys = ArrayList<Pair<String, RectF>>()

    init {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        host = o.optString("host", "")
        port = o.optInt("port", 22).takeIf { it in 1..65535 }?.toString() ?: "22"
        user = o.optString("user", "")
        o.optJSONObject("hostKeys")?.let { hk -> for (k in hk.keys()) hostKeys.put(k, hk.optString(k)) }
        screen.onReply = { b -> txh.post { try { conn?.send(b) } catch (_: IOException) {} } }
    }

    private fun save() {
        val o = JSONObject().put("host", host).put("port", port.toIntOrNull() ?: 22).put("user", user)
        synchronized(hostKeys) { o.put("hostKeys", JSONObject(hostKeys.toString())) }
        ctx.saveConfig(o.toString())
    }

    // ------------------------------------------------------------ the session

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run != Run.RUNNING) {
            if (phase == Phase.CONNECTING || phase == Phase.ONLINE) {
                cancelled = true
                conn?.let { c -> txh.post { c.close() } }
                if (phase == Phase.CONNECTING) { phase = Phase.FORM; status = "STOPPED" }
            }
            pass.setLength(0)
            ctx.hideKeyboard()
        }
        ctx.redraw(0)
    }

    private fun connect() {
        if (phase == Phase.CONNECTING || phase == Phase.ONLINE) return
        val h = host.trim()
        val u = user.trim()
        val p = port.toIntOrNull()
        when {
            h.isEmpty() -> { status = "TYPE THE HOST: A NAME OR AN IP ADDRESS"; focus = 0 }
            p == null || p !in 1..65535 -> { status = "PORT MUST BE 1 - 65535"; focus = 1 }
            u.isEmpty() -> { status = "TYPE THE USER NAME"; focus = 2 }
            pass.isEmpty() -> { status = "TYPE THE PASSWORD"; focus = 3 }
            else -> {
                host = h; user = u
                save()
                start(h, p, u, pass.toString())
                return
            }
        }
        ctx.redraw(0)
    }

    private fun start(h: String, p: Int, u: String, password: String) {
        phase = Phase.CONNECTING
        status = "CONNECTING TO $h:$p..."
        hostChanged = false
        cancelled = false
        synchronized(screen) { screen.reset() }
        scrollBack = 0
        ctx.redraw(0)
        val cols = fitCols
        val rows = fitRows
        Thread({
            val c = SshConnection(
                h, p, u,
                onHostKey = { type, fp -> trust(h, p, type, fp) },
                onBanner = { b -> synchronized(screen) { screen.feed((b.replace("\n", "\r\n") + "\r\n").toByteArray(Charsets.UTF_8)) } },
            )
            conn = c
            try {
                c.connect(password)
                if (cancelled) throw SshException("CANCELLED")
                c.openShell(cols, rows)
            } catch (e: SshException) {
                c.close()
                main.post {
                    if (conn === c) conn = null
                    phase = Phase.FORM
                    status = when {
                        cancelled -> "CANCELLED"
                        hostChanged -> "HOST KEY CHANGED: SOMEONE MAY BE IMPERSONATING $h. IF YOU TRUST THE CHANGE, MENU: FORGET HOST KEY"
                        else -> e.message ?: "CONNECTION FAILED"
                    }
                    ctx.redraw(0)
                }
                return@Thread
            }
            main.post {
                pass.setLength(0)
                phase = Phase.ONLINE
                status = "CONNECTED"
                ctx.publish("connected", true)
                ctx.publish("host", h)
                ctx.showKeyboard()
                ctx.redraw(0)
            }
            val why = c.run(object : SshConnection.Listener {
                override fun onData(b: ByteArray, off: Int, len: Int) {
                    synchronized(screen) { screen.feed(b, off, len) }
                    ctx.redraw(40)
                }
            })
            main.post {
                if (conn === c) {
                    conn = null
                    phase = Phase.ENDED
                    status = why
                    synchronized(screen) { screen.feed("\r\n[${why.lowercase(Locale.US)}]\r\n".toByteArray()) }
                    ctx.publish("connected", false)
                    ctx.hideKeyboard()
                    ctx.redraw(0)
                }
            }
        }, "ssh-session").start()
    }

    /** Trust on first use: a new server is remembered, a known one must match. Runs on the connection thread. */
    private fun trust(h: String, p: Int, type: String, fp: String): Boolean {
        val k = "$h:$p"
        val known = synchronized(hostKeys) { hostKeys.optString(k, "") }
        if (known.isEmpty()) {
            main.post { synchronized(hostKeys) { hostKeys.put(k, fp) }; save() }
            synchronized(screen) { screen.feed("[new host key, remembered: $type $fp]\r\n".toByteArray()) }
            return true
        }
        if (known == fp) return true
        hostChanged = true
        return false
    }

    private fun disconnect() {
        val c = conn ?: return
        cancelled = true
        txh.post { c.close() }
    }

    private fun send(b: ByteArray) {
        val c = conn
        if (c == null || phase != Phase.ONLINE) return
        scrollBack = 0
        txh.post { try { c.send(b) } catch (_: IOException) {} }
        ctx.redraw(0)
    }

    // ------------------------------------------------------------ input

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> tap(x, y)
            TouchKind.DRAG_START -> { dragY = y; dragBase = scrollBack; return phase != Phase.FORM }
            TouchKind.DRAG -> if (phase != Phase.FORM && !screen.alternate) {
                scrollBack = (dragBase + ((y - dragY) / lineH).toInt()).coerceIn(0, screen.scrollbackLines)
                ctx.redraw(16)
            }
            TouchKind.DRAG_END -> Unit
        }
        return phase != Phase.FORM
    }

    private fun tap(x: Float, y: Float) {
        when (phase) {
            Phase.FORM -> if (y < formTop || !form.tap(x, y)) ctx.showKeyboard()
            Phase.ONLINE -> {
                val k = keys.firstOrNull { it.second.contains(x, y) }
                if (k != null) press(k.first) else { scrollBack = 0; ctx.showKeyboard() }
            }
            Phase.ENDED -> { phase = Phase.FORM; scrollBack = 0 }
            Phase.CONNECTING -> Unit
        }
        ctx.redraw(0)
    }

    private fun press(label: String) {
        when (label) {
            "ESC" -> send(byteArrayOf(0x1B))
            "TAB" -> send(byteArrayOf(9))
            "CTRL" -> ctrlNext = !ctrlNext
            "^C" -> send(byteArrayOf(3))
            "LEFT" -> send(arrow('D'))
            "DOWN" -> send(arrow('B'))
            "UP" -> send(arrow('A'))
            "RIGHT" -> send(arrow('C'))
        }
    }

    private fun arrow(letter: Char) = (if (screen.appCursorKeys) "\u001BO$letter" else "\u001B[$letter").toByteArray()

    override fun onText(text: String) {
        if (phase == Phase.ONLINE) {
            var b = text.toByteArray(Charsets.UTF_8)
            if (ctrlNext && text.length == 1) {
                val ch = text[0]
                val code = when (ch) {
                    in 'a'..'z' -> ch - 'a' + 1
                    in 'A'..'Z' -> ch - 'A' + 1
                    '@', ' ' -> 0
                    '[' -> 27
                    '\\' -> 28
                    ']' -> 29
                    '^' -> 30
                    '_' -> 31
                    else -> -1
                }
                if (code >= 0) b = byteArrayOf(code.toByte())
            }
            ctrlNext = false
            send(b)
        } else if (phase == Phase.FORM) {
            for (ch in text) when (focus) {
                0 -> if (!ch.isWhitespace() && host.length < 100) host += ch
                1 -> if (ch.isDigit() && port.length < 5) port += ch
                2 -> if (!ch.isWhitespace() && user.length < 64) user += ch
                else -> if (pass.length < 128) pass.append(ch)
            }
            ctx.redraw(0)
        }
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (phase == Phase.FORM) {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> when (focus) {
                    0 -> host = host.dropLast(1)
                    1 -> port = port.dropLast(1)
                    2 -> user = user.dropLast(1)
                    else -> if (pass.isNotEmpty()) pass.setLength(pass.length - 1)
                }
                KeyEvent.KEYCODE_TAB -> focus = (focus + 1) % 4
                KeyEvent.KEYCODE_ENTER -> if (focus < 3) focus++ else connect()
                else -> return false
            }
            ctx.redraw(0)
            return true
        }
        if (phase != Phase.ONLINE) return false
        if (ctrl && keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            send(byteArrayOf((keyCode - KeyEvent.KEYCODE_A + 1).toByte()))
            return true
        }
        val seq: ByteArray = when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> byteArrayOf(0x0D)
            KeyEvent.KEYCODE_DEL -> byteArrayOf(0x7F)
            KeyEvent.KEYCODE_FORWARD_DEL -> "\u001B[3~".toByteArray()
            KeyEvent.KEYCODE_TAB -> byteArrayOf(9)
            KeyEvent.KEYCODE_ESCAPE -> byteArrayOf(0x1B)
            KeyEvent.KEYCODE_DPAD_UP -> arrow('A')
            KeyEvent.KEYCODE_DPAD_DOWN -> arrow('B')
            KeyEvent.KEYCODE_DPAD_RIGHT -> arrow('C')
            KeyEvent.KEYCODE_DPAD_LEFT -> arrow('D')
            KeyEvent.KEYCODE_MOVE_HOME -> "\u001B[H".toByteArray()
            KeyEvent.KEYCODE_MOVE_END -> "\u001B[F".toByteArray()
            KeyEvent.KEYCODE_PAGE_UP -> "\u001B[5~".toByteArray()
            KeyEvent.KEYCODE_PAGE_DOWN -> "\u001B[6~".toByteArray()
            KeyEvent.KEYCODE_INSERT -> "\u001B[2~".toByteArray()
            else -> return false
        }
        send(seq)
        return true
    }

    override fun onKeyboardClosed() {
        ctx.redraw(0)
    }

    // ------------------------------------------------------------ menu

    private fun knownKey(): Boolean {
        val k = "${host.trim()}:${port.toIntOrNull() ?: 22}"
        return synchronized(hostKeys) { hostKeys.has(k) }
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        when (phase) {
            Phase.FORM -> add("connect" to "CONNECT")
            Phase.CONNECTING -> add("disconnect" to "CANCEL")
            Phase.ONLINE -> { add("type" to "TYPE"); add("disconnect" to "DISCONNECT") }
            Phase.ENDED -> add("again" to "NEW SESSION")
        }
        if (phase != Phase.ONLINE && phase != Phase.CONNECTING && knownKey()) add("forget" to "FORGET HOST KEY")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "connect" -> connect()
            "disconnect" -> disconnect()
            "type" -> ctx.showKeyboard()
            "again" -> { phase = Phase.FORM; scrollBack = 0 }
            "forget" -> {
                val k = "${host.trim()}:${port.toIntOrNull() ?: 22}"
                synchronized(hostKeys) { hostKeys.remove(k) }
                save()
                status = "FORGOT THE HOST KEY OF $k: THE NEXT CONNECTION TRUSTS WHAT IT FINDS"
            }
        }
        ctx.redraw(0)
        return false
    }

    // ------------------------------------------------------------ draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (tpSrc !== s.text) {
            tpSrc = s.text
            tp.set(s.text)
            tp.textSize = s.text.textSize * 0.85f
        }
        val pad = s.text.textSize * 0.5f
        charW = tp.measureText("M")
        lineH = tp.fontSpacing
        fitCols = ((r.width() - 2 * pad) / charW).toInt().coerceAtLeast(10)
        keys.clear()
        if (phase == Phase.FORM) drawForm(c, r, s, pad) else drawTerminal(c, r, s, pad)
    }

    private fun drawForm(c: Canvas, r: RectF, s: ToolStyle, pad: Float) {
        // A header with the status stays put; the fields scroll so the one being typed in clears the keyboard.
        var head = if (status.isEmpty()) "SSH" else "SSH  $status"
        while (head.length > 3 && s.text.measureText(head) > r.width() - 2 * pad) head = head.dropLast(1)
        c.drawText(head, r.left + pad, r.top + pad - s.dim.ascent(), if (status.isEmpty()) s.dim else s.text)
        val bodyTop = r.top + s.dim.fontSpacing + pad * 1.5f
        val visBottom = minOf(r.bottom, ctx.keyboardTop)
        val rowH = s.text.fontSpacing * 1.5f + pad
        val shift = maxOf(0f, bodyTop + pad + (focus + 1) * rowH - (visBottom - pad))
        formTop = bodyTop
        c.save()
        c.clipRect(r.left, bodyTop, r.right, visBottom)
        form.begin(RectF(r.left, bodyTop - shift, r.right, r.bottom), s)
        val w = r.width() * 0.7f
        fitRows = ((visBottom - r.top - 2 * pad) / lineH).toInt().coerceAtLeast(4)
        form.field(c, s, "HOST  ", host, focus == 0, w) { focus = 0; ctx.showKeyboard() }
        form.field(c, s, "PORT  ", port, focus == 1, w) { focus = 1; ctx.showKeyboard() }
        form.field(c, s, "USER  ", user, focus == 2, w) { focus = 2; ctx.showKeyboard() }
        form.field(c, s, "PASS  ", "*".repeat(pass.length), focus == 3, w) { focus = 3; ctx.showKeyboard() }
        form.wideButton(c, s, "CONNECT", true) { connect() }
        if (status.isNotEmpty()) wrapNote(c, s, status, s.text, pad, r)
        wrapNote(c, s, "THE PASSWORD IS NOT SAVED. A NEW SERVER'S HOST KEY IS REMEMBERED; A CHANGED ONE IS REFUSED.", s.dim, pad, r)
        c.restore()
    }

    private fun wrapNote(c: Canvas, s: ToolStyle, text: String, p: Paint, pad: Float, r: RectF) {
        val room = r.width() - 2 * pad
        val words = text.split(' ')
        var line = ""
        for (w in words) {
            val t = if (line.isEmpty()) w else "$line $w"
            if (p.measureText(t) > room && line.isNotEmpty()) {
                form.text(c, line, p)
                line = w
            } else line = t
        }
        if (line.isNotEmpty()) form.text(c, line, p)
    }

    private fun drawTerminal(c: Canvas, r: RectF, s: ToolStyle, pad: Float) {
        val head = "SSH $user@$host" + if (port != "22") ":$port" else ""
        var y = r.top + pad - s.dim.ascent()
        c.drawText(head, r.left + pad, y, s.dim)
        val st = when (phase) { Phase.ONLINE -> if (ctrlNext) "CTRL..." else ""; else -> status }
        if (st.isNotEmpty()) {
            val sw = s.dim.measureText(st)
            if (s.dim.measureText(head) + sw + pad * 4 < r.width()) c.drawText(st, r.right - pad - sw, y, s.dim)
        }
        y += s.dim.descent() + pad * 0.3f

        val barH = s.text.fontSpacing * 1.5f
        val bottom = minOf(r.bottom, ctx.keyboardTop) - pad
        val online = phase == Phase.ONLINE
        val termBottom = if (online) bottom - barH - pad * 0.5f else bottom
        fitRows = ((termBottom - y) / lineH).toInt().coerceAtLeast(2)
        val liveCols = fitCols
        if (liveCols != screen.cols || fitRows != screen.rows) {
            synchronized(screen) { screen.resize(liveCols, fitRows) }
            if (online) conn?.let { cc -> txh.post { cc.resize(liveCols, fitRows) } }
        }

        synchronized(screen) {
            scrollBack = if (screen.alternate) 0 else scrollBack.coerceIn(0, screen.scrollbackLines)
            val first = (screen.totalLines - screen.rows - scrollBack).coerceAtLeast(0)
            val left = r.left + pad
            for (vr in 0 until screen.rows) {
                val line = screen.line(first + vr)
                val n = minOf(screen.cols, line.ch.size)
                val rowTop = y + vr * lineH
                drawRow(c, line, n, left, rowTop, s)
            }
            if (online && scrollBack == 0 && screen.cursorVisible) {
                val cxp = left + screen.cx * charW
                val cyp = y + screen.cy * lineH
                bg.color = s.text.color
                bg.alpha = 140
                c.drawRect(cxp, cyp, cxp + charW, cyp + lineH, bg)
            }
        }
        if (scrollBack > 0) {
            val t = "BACK $scrollBack"
            c.drawText(t, r.right - pad - s.dim.measureText(t), termBottom - s.dim.descent(), s.dim)
        }
        if (online) drawKeys(c, r, s, pad, bottom - barH, barH)
    }

    private fun drawRow(c: Canvas, line: VtScreen.Line, n: Int, left: Float, rowTop: Float, s: ToolStyle) {
        var col = 0
        while (col < n) {
            val a = line.at[col]
            var e = col + 1
            val ascii = line.ch[col].code in 0x20..0x7E
            if (ascii) while (e < n && line.at[e] == a && line.ch[e].code in 0x20..0x7E) e++
            val rev = a and VtScreen.REVERSE != 0
            var f = VtScreen.fg(a)
            var b = VtScreen.bg(a)
            if (a and VtScreen.BOLD != 0 && f < 8) f += 8
            var fcol = if (f == VtScreen.DEFAULT_COLOR) s.text.color else VtScreen.rgb(f)
            var bcol = if (b == VtScreen.DEFAULT_COLOR) 0 else VtScreen.rgb(b)
            if (rev) {
                val tmp = if (b == VtScreen.DEFAULT_COLOR) 0xFF000000.toInt() else bcol
                bcol = if (f == VtScreen.DEFAULT_COLOR) s.text.color else fcol
                fcol = tmp
            }
            val x = left + col * charW
            if (bcol != 0) {
                bg.color = bcol
                bg.alpha = 255
                c.drawRect(x, rowTop, left + e * charW, rowTop + lineH, bg)
            }
            val ch = line.ch[col]
            if (ch != ' ' || e - col > 1) {
                tp.color = fcol
                if (a and VtScreen.DIM != 0) tp.alpha = 150
                tp.isFakeBoldText = a and VtScreen.BOLD != 0
                tp.isUnderlineText = a and VtScreen.UNDERLINE != 0
                c.drawText(line.ch, col, e - col, x, rowTop - tp.ascent(), tp)
            }
            col = e
        }
        tp.isFakeBoldText = false
        tp.isUnderlineText = false
    }

    private fun drawKeys(c: Canvas, r: RectF, s: ToolStyle, pad: Float, top: Float, h: Float) {
        val labels = listOf("ESC", "TAB", "CTRL", "^C", "LEFT", "DOWN", "UP", "RIGHT")
        val w = (r.width() - 2 * pad) / labels.size
        for ((i, l) in labels.withIndex()) {
            val b = RectF(r.left + pad + i * w + 1, top, r.left + pad + (i + 1) * w - 1, top + h)
            if (l == "CTRL" && ctrlNext) {
                bg.color = s.text.color
                bg.alpha = 90
                c.drawRect(b, bg)
            }
            c.drawRect(b, s.line)
            val p = if (s.text.measureText(l) + pad < b.width()) s.text else tp
            c.drawText(l, b.centerX() - p.measureText(l) / 2, b.centerY() - (p.ascent() + p.descent()) / 2, p)
            keys += l to b
        }
    }

    override fun onDestroy() {
        cancelled = true
        conn?.let { c -> txh.post { c.close() } }
        pass.setLength(0)
        main.removeCallbacksAndMessages(null)
        ctx.hideKeyboard()
        tx.quitSafely()
    }
}
