package com.example.datapad.tools

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale

/**
 * Bluetooth monitor: the Bluetooth LE devices advertising nearby, strongest
 * first, with name (when they send one), maker (from the advertised company
 * id), address, signal and how long ago each was heard. Drag scrolls.
 *
 * Scans in bursts of [SCAN_ON_MS] every [SCAN_ON_MS] + [SCAN_OFF_MS]: Android
 * refuses an app more than five scan starts in thirty seconds and quietly
 * downgrades one that never stops. A device not heard for [FORGET_MS] drops
 * off the list. Never turns the radio on by itself.
 *
 * Permissions: on Android 12+ "nearby devices" (scan, and connect for the
 * names of paired devices); before that, location. Asked only from the menu.
 *
 * Publishes: devices, bestDbm.
 */
@SuppressLint("MissingPermission") // every scan call is behind permitted()
class BluetoothTool(ctx: ToolContext) : Tool(ctx) {

    private val adapter: BluetoothAdapter? =
        ctx.app.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val list = ScanList()

    private class Seen(
        val address: String,
        var name: String?,
        var maker: String?,
        var rssi: Int,
        var at: Long,
        var connectable: Boolean,
    )

    private val seen = HashMap<String, Seen>()
    private var scanning = false
    private var running = false
    private var error: String? = null

    private val perms: Array<String> = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun permitted(): Boolean {
        val need = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
        return ctx.app.checkSelfPermission(need) == PackageManager.PERMISSION_GRANTED
    }

    private fun mayConnect() = Build.VERSION.SDK_INT < 31 ||
        ctx.app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = take(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { take(it) }
        override fun onScanFailed(errorCode: Int) {
            error = "SCAN FAILED ($errorCode)"
            scanning = false
            ctx.redraw(0)
        }
    }

    private val cycle = object : Runnable {
        override fun run() {
            if (scanning) {
                stopScan()
                main.postDelayed(this, SCAN_OFF_MS)
            } else {
                startScan()
                main.postDelayed(this, SCAN_ON_MS)
            }
            forget()
            ctx.redraw(0) // the ages move on through the pause too
        }
    }

    override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run == running) return
        running = run
        main.removeCallbacks(cycle)
        if (run) main.post(cycle) else stopScan()
    }

    private fun startScan() {
        val a = adapter ?: return
        if (!a.isEnabled || !permitted()) { ctx.redraw(0); return }
        val scanner = a.bluetoothLeScanner ?: return
        try {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
            scanner.startScan(null, settings, callback)
            scanning = true
            error = null
        } catch (e: Exception) {
            Log.w(TAG, "startScan", e)
            error = "SCAN REFUSED"
        }
        ctx.redraw(0)
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            if (adapter?.isEnabled == true) adapter.bluetoothLeScanner?.stopScan(callback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan", e)
        }
        ctx.redraw(0)
    }

    /** Scanner thread (the main one, for BLE callbacks). */
    private fun take(r: ScanResult) {
        val addr = r.device.address
        val rec = r.scanRecord
        val name = rec?.deviceName ?: if (mayConnect()) try { r.device.name } catch (_: SecurityException) { null } else null
        var maker: String? = null
        rec?.manufacturerSpecificData?.let { m -> if (m.size() > 0) maker = RadioMath.company(m.keyAt(0)) ?: String.format(Locale.US, "ID %04X", m.keyAt(0)) }
        val now = SystemClock.elapsedRealtime()
        val s = seen.getOrPut(addr) { Seen(addr, name, maker, r.rssi, now, r.isConnectable) }
        if (name != null) s.name = name
        if (maker != null) s.maker = maker
        s.rssi = r.rssi
        s.at = now
        s.connectable = r.isConnectable
        ctx.publish("devices", seen.size)
        // Once a second: devices advertise many times a second, and the list
        // shows signal and age only to the dB and the second.
        ctx.redraw(1000)
    }

    private fun forget() {
        val now = SystemClock.elapsedRealtime()
        seen.values.removeAll { now - it.at > FORGET_MS }
        ctx.publish("devices", seen.size)
        seen.values.maxOfOrNull { it.rssi }?.let { ctx.publish("bestDbm", it) }
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (adapter != null && !permitted()) add("allow" to "ALLOW BLUETOOTH SCAN")
        if (adapter != null && !adapter.isEnabled && mayConnect()) add("on" to "TURN BLUETOOTH ON")
        if (seen.isNotEmpty()) add("clear" to "CLEAR LIST")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> ctx.askPermissions(*perms)
            "on" -> try {
                // The system asks the user; the datapad never switches the radio itself.
                ctx.app.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                Log.w(TAG, "cannot ask to enable", e)
            }
            "clear" -> seen.clear()
        }
        ctx.redraw(0)
        return false
    }

    override fun onPermissionsChanged() {
        if (running && !scanning) { main.removeCallbacks(cycle); main.post(cycle) }
        ctx.redraw(0)
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        val r = list.touch(kind, y)
        ctx.redraw()
        return r
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val a = adapter
        val empty = when {
            a == null -> listOf("NO BLUETOOTH")
            !a.isEnabled -> listOf("BLUETOOTH OFF")
            !permitted() -> listOf("NO PERMISSION", "MENU: ALLOW BLUETOOTH SCAN")
            error != null -> listOf(error!!)
            !running -> listOf("NOT SCANNING")
            else -> listOf("LISTENING...")
        }
        val now = SystemClock.elapsedRealtime()
        val rows = seen.values.sortedByDescending { it.rssi }.map { d ->
            val ageS = (now - d.at) / 1000
            ScanList.Row(
                RadioMath.bars(d.rssi + 10), // BLE beacons run ~10 dB below Wi-Fi at the same distance
                d.name ?: d.maker ?: "-",
                String.format(Locale.US, "%d", d.rssi),
                buildString {
                    append(d.address)
                    if (d.name != null && d.maker != null) append("  ").append(d.maker)
                    if (d.connectable) append("  CONN")
                    if (ageS >= 2) append("  ").append(ageS).append("S AGO")
                },
                dim = d.name == null,
            )
        }
        val status = if (a?.isEnabled == true && running) "${seen.size} DEV" + if (scanning) " *" else "" else null
        list.draw(c, r, s, "BLUETOOTH LE", status, rows, empty)
    }

    override fun onDestroy() {
        main.removeCallbacks(cycle)
        stopScan()
    }

    private companion object {
        const val TAG = "BluetoothTool"
        const val SCAN_ON_MS = 10_000L
        const val SCAN_OFF_MS = 5_000L
        const val FORGET_MS = 60_000L
    }
}
