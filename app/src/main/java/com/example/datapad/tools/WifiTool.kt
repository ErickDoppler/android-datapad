package com.example.datapad.tools

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.RectF
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale

/**
 * Wi-Fi monitor: the networks around, strongest first, with signal, channel,
 * band and security, and the one the device is on. Drag scrolls.
 *
 * Android only hands out scan results with the location permission granted
 * and location turned on (a Wi-Fi list is a location), and lets an app start
 * four scans in two minutes, so it scans every [SCAN_MS] and also takes any
 * scan another app asked for. Asks for location only from its menu.
 *
 * Publishes: networks, bestDbm, ssid, rssi (the connected network).
 */
class WifiTool(ctx: ToolContext) : Tool(ctx) {

    private val wm = ctx.app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager?
    private val main = Handler(Looper.getMainLooper())
    private val list = ScanList()
    private var registered = false

    @Volatile private var results: List<ScanResult> = emptyList()
    private var lastScan = 0L
    private var sort = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = take()
    }

    private val tick = object : Runnable {
        override fun run() {
            scan()
            main.postDelayed(this, SCAN_MS)
        }
    }

    private val permitted
        get() = ctx.app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private val locationOn: Boolean
        get() {
            val lm = ctx.app.getSystemService(LocationManager::class.java) ?: return false
            return lm.isLocationEnabled
        }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) start() else stop()
    }

    private fun start() {
        if (wm == null || registered) return
        ContextCompat.registerReceiver(
            ctx.app, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registered = true
        take()
        main.post(tick)
    }

    private fun stop() {
        main.removeCallbacks(tick)
        if (registered) {
            try { ctx.app.unregisterReceiver(receiver) } catch (_: Exception) {}
            registered = false
        }
    }

    @Suppress("DEPRECATION") // startScan is deprecated with no replacement; it still scans, throttled.
    private fun scan() {
        val w = wm ?: return
        if (!w.isWifiEnabled || !permitted) { ctx.redraw(0); return }
        if (w.startScan()) lastScan = SystemClock.elapsedRealtime()
    }

    private fun take() {
        val w = wm ?: return
        results = try {
            if (permitted) w.scanResults.orEmpty() else emptyList()
        } catch (e: SecurityException) {
            Log.w(TAG, "scan results refused", e)
            emptyList()
        }
        ctx.publish("networks", results.size)
        results.maxOfOrNull { it.level }?.let { ctx.publish("bestDbm", it) }
        connected()?.let { (ssid, rssi) -> ctx.publish("ssid", ssid); ctx.publish("rssi", rssi) }
        ctx.redraw(0)
    }

    /** The network the device is on, (ssid, rssi), or null. */
    @Suppress("DEPRECATION") // connectionInfo: the replacement needs a network callback for one line of text.
    private fun connected(): Pair<String, Int>? {
        val info = wm?.connectionInfo ?: return null
        if (info.networkId == -1 && info.bssid == null) return null
        val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it != WifiManager.UNKNOWN_SSID && it.isNotEmpty() } ?: return null
        return ssid to info.rssi
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (!permitted) add("allow" to "ALLOW LOCATION")
        add("sort" to "SORT: " + SORTS[sort])
        add("scan" to "SCAN NOW")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> ctx.askPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            "sort" -> { sort = (sort + 1) % SORTS.size; ctx.redraw(0); return true }
            "scan" -> scan()
        }
        return false
    }

    override fun onPermissionsChanged() {
        if (state.run == Run.RUNNING) { take(); scan() }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        val r = list.touch(kind, y)
        ctx.redraw()
        return r
    }

    @Suppress("DEPRECATION") // ScanResult.SSID: wifiSsid is API 33.
    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val w = wm
        val conn = connected()
        val status = when {
            w == null -> null
            state.run != Run.RUNNING -> null
            else -> "${results.size} NETS"
        }
        val empty = when {
            w == null -> listOf("NO WI-FI")
            !w.isWifiEnabled -> listOf("WI-FI OFF")
            !permitted -> listOf("NO PERMISSION", "MENU: ALLOW LOCATION")
            !locationOn -> listOf("LOCATION OFF", "ANDROID HIDES WI-FI SCANS", "WITHOUT IT")
            state.run != Run.RUNNING -> listOf("NOT SCANNING")
            else -> listOf("SCANNING...")
        }
        val sorted = when (sort) {
            1 -> results.sortedBy { it.SSID.lowercase(Locale.US) }
            2 -> results.sortedWith(compareBy({ RadioMath.channel(it.frequency) }, { -it.level }))
            else -> results.sortedByDescending { it.level }
        }
        val rows = sorted.map { sr ->
            val name = sr.SSID.ifEmpty { "<HIDDEN>" }
            val on = conn != null && conn.first == sr.SSID
            ScanList.Row(
                RadioMath.bars(sr.level),
                (if (on) "> " else "") + name,
                String.format(Locale.US, "%d", sr.level),
                String.format(
                    Locale.US, "CH %d  %s GHZ  %s  %s", RadioMath.channel(sr.frequency),
                    RadioMath.band(sr.frequency), RadioMath.security(sr.capabilities), sr.BSSID.uppercase(Locale.US),
                ),
                dim = sr.SSID.isEmpty(),
            )
        }
        val title = "WI-FI" + (conn?.let { " ${it.first} ${it.second} DBM" } ?: "")
        list.draw(c, r, s, title, status, rows, empty)
    }

    override fun onDestroy() = stop()

    private companion object {
        const val TAG = "WifiTool"
        const val SCAN_MS = 35_000L // four scans in two minutes is Android's limit
        val SORTS = listOf("SIGNAL", "NAME", "CHANNEL")
    }
}
