package com.example.datapad.tools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.example.datapad.DatapadApp
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.TextFit
import com.example.datapad.usb.OtgDevice
import com.example.datapad.usb.OtgDrive
import com.example.datapad.usb.OtgKind
import com.example.datapad.usb.OtgScan

/**
 * What is plugged into the USB port: flash drives and SD cards (with the space left on them), and anything else,
 * a web camera among it. A tap on a drive opens the file browser on it. A camera the system offers (an external
 * camera) is opened from the camera tool's list after SCAN CAMERAS; one it does not offer is listed as having no
 * driver, because Android gives an app no way to read a raw USB camera without a driver of its own.
 * When a drive is mounted while the desktop is open the tool shows itself over it, as a pop-up.
 *
 * Reads only, and asks for no permission. Publishes: drives, devices.
 */
class OtgTool(ctx: ToolContext) : Tool(ctx) {

    private var drives: List<OtgDrive> = emptyList()
    private var devices: List<OtgDevice> = emptyList()
    private var externalCamera = false
    private var registered = false
    private var note: String? = null
    private var noteUntil = 0L
    private val rows = ArrayList<Pair<RectF, OtgDrive>>()
    private var known = HashSet<String>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val before = known
            scan()
            val fresh = drives.filter { it.path !in before }
            if (fresh.isNotEmpty() && before.isNotEmpty() || (before.isEmpty() && fresh.isNotEmpty() && intent.action == Intent.ACTION_MEDIA_MOUNTED)) {
                say("MOUNTED: ${fresh.first().label}")
                ctx.openPanel() // the pop-up, when a desktop is open
            }
            ctx.redraw(0)
        }
    }

    private fun scan() {
        drives = OtgScan.drives(ctx.app)
        devices = OtgScan.devices(ctx.app)
        externalCamera = devices.any { it.kind == OtgKind.VIDEO } && OtgScan.systemSeesExternalCamera(ctx.app)
        known = drives.map { it.path }.toHashSet()
        ctx.publish("drives", drives.size)
        ctx.publish("devices", devices.size)
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.HALTED) {
            if (registered) ctx.app.unregisterReceiver(receiver)
            registered = false
        } else if (!registered) {
            scan()
            val f = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            val m = IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_EJECT)
                addAction(Intent.ACTION_MEDIA_REMOVED)
                addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
                addDataScheme("file")
            }
            ctx.app.registerReceiver(receiver, f)
            ctx.app.registerReceiver(receiver, m)
            registered = true
            ctx.redraw(0)
        }
    }

    override fun onDestroy() {
        if (registered) ctx.app.unregisterReceiver(receiver)
        registered = false
    }

    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + 3000
    }

    // ---------------------------------------------------------------- touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean = tap(kind, x, y)
    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean = tap(kind, x, y)

    private fun tap(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        val d = rows.firstOrNull { it.first.contains(x, y) }?.second
        if (d != null) {
            (ctx.app.applicationContext as DatapadApp).files.goTo = d.path
            ctx.closePanel()
            ctx.openFiles()
        } else {
            scan()
            ctx.redraw(0)
        }
        return true
    }

    override fun menuItems(): List<Pair<String, String>> = listOf("scan" to "RESCAN")
    override fun onMenu(id: String): Boolean {
        if (id == "scan") { scan(); say(if (drives.isEmpty() && devices.isEmpty()) "NOTHING ATTACHED" else "SCANNED"); ctx.redraw(0) }
        return false
    }

    // ----------------------------------------------------------------- draw

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) = draw(c, r, s)

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        rows.clear()
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        val room = r.width() - 2 * pad
        var y = r.top + pad - s.dim.ascent()
        TextFit.draw(c, "USB OTG  ${drives.size} DRIVE" + if (drives.size == 1) "" else "S", x, y, room, s.dim)
        y += s.dim.descent() + pad * 0.5f
        val n = note?.takeIf { SystemClock.uptimeMillis() < noteUntil }
        if (n != null) {
            y -= s.text.ascent()
            TextFit.draw(c, n, x, y, room, s.text)
            y += s.text.descent() + pad * 0.3f
        }
        if (drives.isEmpty() && devices.isEmpty()) {
            y -= s.text.ascent()
            TextFit.draw(c, "NOTHING PLUGGED IN", x, y, room, s.text)
            y += s.text.descent()
            y -= s.dim.ascent()
            TextFit.draw(c, "A FLASH DRIVE, AN SD CARD OR A CAMERA, WITH AN OTG ADAPTER", x, y, room, s.dim)
            return
        }
        for (d in drives) {
            if (y > r.bottom) return
            val top = y
            y -= s.text.ascent()
            TextFit.draw(c, d.label, x, y, room, s.text)
            y += s.text.descent() - s.dim.ascent()
            TextFit.draw(c, "${OtgScan.size(d.freeBytes)} FREE OF ${OtgScan.size(d.totalBytes)}  TAP: FILES", x, y, room, s.dim)
            y += s.dim.descent() + pad * 0.5f
            rows += RectF(r.left, top, r.right, y) to d
        }
        for (d in devices) {
            if (y > r.bottom) return
            val note = when {
                d.kind == OtgKind.STORAGE && drives.isNotEmpty() -> "STORAGE"
                d.kind == OtgKind.STORAGE -> "STORAGE, NOT MOUNTED"
                d.kind == OtgKind.VIDEO && externalCamera -> "CAMERA: CAMERA TOOL, SCAN CAMERAS"
                d.kind == OtgKind.VIDEO -> "CAMERA: NO DRIVER"
                else -> d.kind.label
            }
            y -= s.dim.ascent()
            TextFit.draw(c, "${d.name}  $note", x, y, room, s.dim)
            y += s.dim.descent() + pad * 0.3f
        }
    }
}
