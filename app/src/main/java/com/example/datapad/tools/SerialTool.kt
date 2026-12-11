package com.example.datapad.tools

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.example.datapad.text.TermBuffer
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.Form
import com.example.datapad.usb.UsbSerial
import org.json.JSONObject
import java.util.Locale

/**
 * A serial terminal on a USB-to-TTL adapter plugged in over OTG (CH340,
 * CP210x, FTDI, PL2303 or any CDC-ACM device; see [UsbSerial]). Port, speed,
 * what Enter sends, local echo and a hex view are in SERIAL SETTINGS.
 *
 * Tap to type: each key goes out as it is pressed, Enter as the chosen line
 * ending, Ctrl+letter as its control code, arrows as ANSI sequences. Drag
 * scrolls back. The port is open while the tool RUNS and closed when it
 * stops, halts or the adapter is pulled; plugging it back in reopens it.
 *
 * Android asks the user once per adapter before an app may use it.
 * Accepts the command "send" with args { text }.
 *
 * Publishes: connected, rxBytes, txBytes, line (the last complete line received).
 */
class SerialTool(ctx: ToolContext) : Tool(ctx) {

    override fun keepsRunningInPanel() = true // an open connection

    private val usb = ctx.app.getSystemService(Context.USB_SERVICE) as UsbManager?
    private val main = Handler(Looper.getMainLooper())
    private val tx = HandlerThread("serial-tx").apply { start() }
    private val txh = Handler(tx.looper)
    private val term = TermBuffer(MAX_LINES)
    private val form = Form()

    // Settings.
    private var vid = -1
    private var pid = -1
    private var baud = 115200
    private var ending = 2 // index into ENDINGS
    private var echo = false

    @Volatile private var port: UsbSerial? = null
    @Volatile private var reader: Thread? = null
    @Volatile private var status = "CLOSED"
    @Volatile private var rxBytes = 0L
    @Volatile private var txBytes = 0L
    private var registered = false
    private var asked = false
    private var typing = false
    private var scrollBack = 0
    private var dragY = 0f
    private var dragBack = 0
    private var lineH = 1f
    private val lineBuf = StringBuilder()
    private val small = Paint()
    private var smallSrc: Paint? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                ACTION_PERMISSION -> {
                    asked = false
                    if (state.run == Run.RUNNING) connect()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (state.run == Run.RUNNING && port == null) connect()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val d = device(i)
                    if (d != null && d == port?.device) {
                        disconnect("ADAPTER UNPLUGGED")
                    }
                    ctx.redraw(0)
                }
            }
        }
    }

    init {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        vid = o.optInt("vid", -1)
        pid = o.optInt("pid", -1)
        baud = o.optInt("baud", 115200).takeIf { it in SPEEDS } ?: 115200
        ending = o.optInt("ending", 2).coerceIn(0, ENDINGS.size - 1)
        echo = o.optBoolean("echo", false)
        term.hex = o.optBoolean("hex", false)
    }

    private fun save() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("vid", vid).put("pid", pid).put("baud", baud).put("ending", ending).put("echo", echo).put("hex", term.hex)
        ctx.saveConfig(o.toString())
    }

    @Suppress("DEPRECATION")
    private fun device(i: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else i.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    /** Every attached adapter we have a driver for. */
    private fun adapters(): List<UsbSerial> = usb?.deviceList?.values?.mapNotNull { UsbSerial.probe(it) }.orEmpty()
        .sortedBy { it.device.deviceName }

    private fun chosen(list: List<UsbSerial>): UsbSerial? =
        list.firstOrNull { it.device.vendorId == vid && it.device.productId == pid } ?: list.firstOrNull()

    // ---------------------------------------------------------------- the port

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) {
            if (!registered) {
                val f = IntentFilter().apply {
                    addAction(ACTION_PERMISSION)
                    addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                    addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                }
                ContextCompat.registerReceiver(ctx.app, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
                registered = true
            }
            connect()
        } else {
            disconnect("CLOSED")
            if (registered) {
                try { ctx.app.unregisterReceiver(receiver) } catch (_: Exception) {}
                registered = false
            }
        }
    }

    private fun connect() {
        if (port != null) return
        val m = usb ?: run { status = "NO USB HOST"; return }
        val p = chosen(adapters())
        if (p == null) {
            status = "NO ADAPTER"
            ctx.redraw(0)
            return
        }
        if (!m.hasPermission(p.device)) {
            status = "WAITING FOR PERMISSION"
            if (!asked) {
                asked = true
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(ctx.app, ctx.areaId, Intent(ACTION_PERMISSION).setPackage(ctx.app.packageName), flags)
                m.requestPermission(p.device, pi)
            }
            ctx.redraw(0)
            return
        }
        val c = m.openDevice(p.device)
        if (c == null) {
            status = "CANNOT OPEN"
            ctx.redraw(0)
            return
        }
        try {
            p.open(c, baud)
        } catch (e: Exception) {
            Log.w(TAG, "open ${p.kind}", e)
            p.close()
            status = "OPEN FAILED: " + (e.message ?: "").uppercase(Locale.US)
            ctx.redraw(0)
            return
        }
        port = p
        status = "CONNECTED"
        synchronized(term) { term.note("-- ${p.kind} ${String.format(Locale.US, "%04X:%04X", p.device.vendorId, p.device.productId)} AT $baud 8N1 --") }
        ctx.publish("connected", true)
        val t = Thread({ readLoop(p) }, "serial-rx")
        reader = t
        t.start()
        ctx.redraw(0)
    }

    private fun disconnect(why: String) {
        val p = port ?: run { if (status != "NO ADAPTER") status = why; return }
        port = null
        reader?.interrupt()
        reader = null
        txh.post { p.close() } // after any write in flight
        status = why
        synchronized(term) { term.note("-- $why --") }
        ctx.publish("connected", false)
        ctx.redraw(0)
    }

    private fun readLoop(p: UsbSerial) {
        val buf = ByteArray(4096)
        while (port === p && !Thread.currentThread().isInterrupted) {
            val n = try { p.read(buf, 200) } catch (e: Exception) { -1 }
            if (n < 0) break
            if (n == 0) continue
            rxBytes += n
            synchronized(term) {
                term.feed(buf, 0, n)
                for (i in 0 until n) {
                    val b = buf[i].toInt() and 0xFF
                    if (b == 0x0A || b == 0x0D) {
                        if (lineBuf.isNotEmpty()) { ctx.publish("line", lineBuf.toString()); lineBuf.setLength(0) }
                    } else if (b in 0x20..0x7E && lineBuf.length < 512) lineBuf.append(b.toChar())
                }
            }
            ctx.publish("rxBytes", rxBytes)
            ctx.redraw(50)
        }
        // A failed read (not a timeout) means the adapter is gone or broken.
        if (port === p) main.post { if (port === p) disconnect("READ FAILED") }
    }

    private fun send(bytes: ByteArray) {
        val p = port
        if (p == null) {
            synchronized(term) { term.noteOnce("-- NOT CONNECTED --") }
            ctx.redraw(0)
            return
        }
        if (echo) synchronized(term) { term.feed(bytes) }
        scrollBack = 0
        txh.post {
            try {
                p.write(bytes)
                txBytes += bytes.size
                ctx.publish("txBytes", txBytes)
            } catch (e: Exception) {
                main.post { disconnect("WRITE FAILED") }
            }
        }
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------- input

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> { typing = ctx.showKeyboard(); scrollBack = 0 }
            TouchKind.DRAG_START -> { dragY = y; dragBack = scrollBack; return true }
            TouchKind.DRAG -> scrollBack = (dragBack + ((y - dragY) / lineH).toInt()).coerceAtLeast(0)
            TouchKind.DRAG_END -> Unit
        }
        ctx.redraw(0)
        return true
    }

    override fun onText(text: String) = send(text.toByteArray(Charsets.ISO_8859_1))

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (ctrl && keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            send(byteArrayOf((keyCode - KeyEvent.KEYCODE_A + 1).toByte())) // Ctrl+A = 1 ... Ctrl+Z = 26
            return true
        }
        val seq: ByteArray = when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> ENDINGS[ending].second
            KeyEvent.KEYCODE_DEL -> byteArrayOf(0x08)
            KeyEvent.KEYCODE_FORWARD_DEL -> byteArrayOf(0x7F)
            KeyEvent.KEYCODE_TAB -> byteArrayOf(0x09)
            KeyEvent.KEYCODE_ESCAPE -> byteArrayOf(0x1B)
            KeyEvent.KEYCODE_DPAD_UP -> "\u001B[A".toByteArray()
            KeyEvent.KEYCODE_DPAD_DOWN -> "\u001B[B".toByteArray()
            KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001B[C".toByteArray()
            KeyEvent.KEYCODE_DPAD_LEFT -> "\u001B[D".toByteArray()
            else -> return false
        }
        send(seq)
        return true
    }

    override fun onKeyboardClosed() {
        typing = false
        ctx.redraw(0)
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        if (name == "send") send((args["text"]?.toString() ?: "").toByteArray(Charsets.ISO_8859_1))
    }

    // -------------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "settings" to "SERIAL SETTINGS",
        "type" to "TYPE",
        "clear" to "CLEAR SCREEN",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "settings" -> ctx.openPanel()
            "type" -> typing = ctx.showKeyboard()
            "clear" -> synchronized(term) { term.clear() }
        }
        ctx.redraw(0)
        return false
    }

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        form.begin(r, s)
        val list = adapters()
        val cur = chosen(list)
        if (list.isEmpty()) {
            form.text(c, "PORT    NO ADAPTER: PLUG ONE IN OVER OTG", s.text)
            form.y += s.text.textSize * 0.5f
        } else {
            val labels = list.map { String.format(Locale.US, "%s %04X:%04X", it.kind, it.device.vendorId, it.device.productId) }
            form.choices(c, s, "PORT   ", labels, list.indexOf(cur)) { i ->
                val d = list[i].device
                if (d.vendorId != vid || d.productId != pid) {
                    vid = d.vendorId; pid = d.productId
                    save()
                    reopen()
                }
            }
        }
        form.choices(c, s, "SPEED  ", SPEEDS.map { it.toString() }, SPEEDS.indexOf(baud)) { i ->
            baud = SPEEDS[i]
            save()
            reopen()
        }
        form.choices(c, s, "ENTER  ", ENDINGS.map { it.first }, ending) { i -> ending = i; save() }
        form.choices(c, s, "ECHO   ", listOf("OFF", "ON"), if (echo) 1 else 0) { i -> echo = i == 1; save() }
        form.choices(c, s, "VIEW   ", listOf("TEXT", "HEX"), if (term.hex) 1 else 0) { i ->
            synchronized(term) { term.hex = i == 1 }
            save()
        }
        form.text(c, "8 DATA BITS, NO PARITY, 1 STOP, NO FLOW CONTROL; DTR + RTS ON", s.dim)
        form.text(c, "STATUS: $status", s.dim)
    }

    private fun reopen() {
        if (state.run != Run.RUNNING) return
        disconnect("RECONNECTING")
        main.postDelayed({ if (state.run == Run.RUNNING) connect() }, 300)
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) {
            form.tap(x, y)
            ctx.redraw(0)
        }
        return false
    }

    // -------------------------------------------------------------------- draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (smallSrc !== s.text) {
            smallSrc = s.text
            small.set(s.text)
            small.textSize = s.text.textSize * 0.85f
        }
        val pad = s.text.textSize * 0.5f
        val p = port
        val head = "SERIAL " + if (p != null) "${p.kind} $baud" else "$baud"
        var y = r.top + pad - s.dim.ascent()
        c.drawText(head, r.left + pad, y, s.dim)
        val st = if (status == "CONNECTED") "RX $rxBytes TX $txBytes" else status
        val sw = s.dim.measureText(st)
        if (s.dim.measureText(head) + sw + pad * 4 < r.width()) c.drawText(st, r.right - pad - sw, y, if (status == "CONNECTED") s.dim else s.text)
        y += s.dim.descent() + pad * 0.3f

        val charW = small.measureText("M")
        lineH = small.fontSpacing
        val cols = ((r.width() - 2 * pad) / charW).toInt().coerceAtLeast(1)
        val bottom = minOf(r.bottom, ctx.keyboardTop) - pad
        val rows = ((bottom - y) / lineH).toInt().coerceAtLeast(1)

        // Wrap the stored lines to the width; show the newest that fit, or older when scrolled back.
        val visual = ArrayList<String>()
        val lines = synchronized(term) { term.lines() }
        for (l in lines) {
            if (l.isEmpty()) { visual += ""; continue }
            var i = 0
            while (i < l.length) { visual += l.substring(i, minOf(l.length, i + cols)); i += cols }
        }
        // The last line is the one being written: keep it even when empty, as the cursor's line.
        scrollBack = scrollBack.coerceIn(0, maxOf(0, visual.size - rows))
        val end = visual.size - scrollBack
        val start = maxOf(0, end - rows)
        var ty = y - small.ascent()
        for (i in start until end) {
            c.drawText(visual[i], r.left + pad, ty, small)
            ty += lineH
        }
        if (typing && scrollBack == 0 && end > start) {
            val last = visual[end - 1]
            val cx = r.left + pad + last.length * charW
            val cy = ty - lineH
            c.drawRect(cx, cy + small.descent() - maxOf(2f, lineH * 0.1f), cx + charW, cy + small.descent(), s.fill)
        }
        if (scrollBack > 0) {
            val t = "BACK $scrollBack"
            c.drawText(t, r.right - pad - s.dim.measureText(t), bottom - s.dim.descent(), s.dim)
        }
        if (lines.size == 1 && lines[0].isEmpty() && p == null) {
            c.drawText(if (status == "NO ADAPTER") "PLUG IN A USB-TTL ADAPTER" else status, r.left + pad, y - s.text.ascent(), s.text)
        }
    }

    override fun onDestroy() {
        disconnect("CLOSED")
        if (registered) {
            try { ctx.app.unregisterReceiver(receiver) } catch (_: Exception) {}
            registered = false
        }
        if (typing) ctx.hideKeyboard()
        tx.quitSafely()
    }

    companion object {
        private const val TAG = "SerialTool"
        private const val MAX_LINES = 2000
        private const val ACTION_PERMISSION = "com.example.datapad.USB_PERMISSION"
        val SPEEDS = listOf(300, 1200, 2400, 4800, 9600, 19200, 38400, 57600, 115200, 230400, 460800, 921600)
        val ENDINGS = listOf(
            "CR" to byteArrayOf(0x0D),
            "LF" to byteArrayOf(0x0A),
            "CR+LF" to byteArrayOf(0x0D, 0x0A),
        )
    }
}
