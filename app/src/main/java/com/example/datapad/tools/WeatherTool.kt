package com.example.datapad.tools

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.location.Location
import android.location.LocationManager
import android.location.LocationListener
import android.os.Bundle
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.Form
import com.example.datapad.weather.Place
import com.example.datapad.weather.Sky
import com.example.datapad.weather.WeatherIcon
import com.example.datapad.weather.WeatherReport
import com.example.datapad.weather.WeatherSource
import com.example.datapad.nav.Nav
import com.example.datapad.nav.Units
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Weather from the Internet: now and the next days, from a free public
 * source chosen in WEATHER SETTINGS (Open-Meteo by default, MET Norway or
 * wttr.in). Nothing to do with FORECAST, which reads the barometer and needs
 * no network.
 *
 * The place is either typed (found with Open-Meteo's geocoder) or the
 * device's last known location; wttr.in alone can do without either and
 * locate by network address. The position goes out rounded to two decimals.
 *
 * Timer: fetches when started and then every REFRESH minutes, keeps the last
 * answer on disk so a restart offline still shows something (with its age).
 *
 * Publishes: tempC, feelsC, humidity, pressureHpa, windKmh, windFromDeg, sky, text.
 */
class WeatherTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val icon = WeatherIcon()
    private val form = Form()
    private val stroke = Paint()
    private var strokeSrc: Paint? = null
    private val cacheFile = File(File(ctx.app.filesDir, "weather"), "area${ctx.areaId}.json")

    // Settings, from the area's config.
    private var source = WeatherSource.OPEN_METEO
    private var imperial = false
    private var refreshMin = 30
    private var place: Place? = null // null: the device's location

    @Volatile private var report: WeatherReport? = null
    @Volatile private var fetchedAt = 0L
    @Volatile private var reportKey = ""
    @Volatile private var busy = false
    @Volatile private var status: String? = null

    // Typing a place in the panel.
    private var editing = false
    private val draft = StringBuilder()
    @Volatile private var geoStatus: String? = null

    private val tick = object : Runnable {
        override fun run() {
            fetch(force = false)
            main.postDelayed(this, 60_000L) // checks every minute whether it is due
        }
    }

    init {
        load()
        loadCache()
    }

    private fun load() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        source = WeatherSource.byId(o.optString("source"))
        imperial = o.optString("units") == "imperial"
        refreshMin = o.optInt("refreshMin", 30).takeIf { it in REFRESH } ?: 30
        place = if (o.has("lat") && o.has("lon")) {
            Place(o.optString("place", "?"), o.optDouble("lat"), o.optDouble("lon"))
        } else null
    }

    private fun save() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("source", source.id)
        o.put("units", if (imperial) "imperial" else "metric")
        o.put("refreshMin", refreshMin)
        val p = place
        if (p != null) { o.put("place", p.name); o.put("lat", p.lat); o.put("lon", p.lon) }
        else { o.remove("place"); o.remove("lat"); o.remove("lon") }
        ctx.saveConfig(o.toString())
    }

    // ---------------------------------------------------------------- fetching

    override fun onState(old: ToolState, new: ToolState) {
        main.removeCallbacks(tick)
        if (new.run == Run.RUNNING) main.post(tick) else stopLocating()
    }

    private fun permitted() =
        ctx.app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The freshest position any provider remembers. Asks for no fix: this tool never wakes the GPS. */
    private fun deviceLocation(): Location? {
        if (!permitted()) return null
        val lm = ctx.app.getSystemService(LocationManager::class.java) ?: return null
        return try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) {
            null
        }
    }

    // One fix, asked for only when the device remembers no position at all. The
    // network provider answers in seconds where there is one; otherwise this is
    // the GPS, which needs the sky. Given up after [LOCATE_MS].
    private var locating: String? = null
    private var lastLocateAt = 0L

    private val fixListener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            stopLocating()
            fetch(force = true)
        }
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private val giveUp = Runnable {
        stopLocating()
        status = "NO FIX: TYPE A PLACE OR USE WTTR.IN"
        ctx.redraw(0)
    }

    /** Starts a one-shot fix if none is running; returns the status line to show. */
    private fun locate(): String {
        locating?.let { return "LOCATING (" + it.uppercase(Locale.US) + ")" }
        // After a failed try, wait for the next refresh (or REFRESH NOW) before waking the GPS again.
        if (System.currentTimeMillis() - lastLocateAt < refreshMin * 60_000L) return "NO FIX: TYPE A PLACE OR USE WTTR.IN"
        val lm = ctx.app.getSystemService(LocationManager::class.java) ?: return "NO LOCATION"
        val enabled = try { lm.getProviders(true) } catch (_: Exception) { emptyList() }
        val provider = listOf(LocationManager.NETWORK_PROVIDER, "fused", LocationManager.GPS_PROVIDER)
            .firstOrNull { it in enabled } ?: return "LOCATION OFF"
        return try {
            lm.requestLocationUpdates(provider, 0L, 0f, fixListener, Looper.getMainLooper())
            locating = provider
            lastLocateAt = System.currentTimeMillis()
            main.postDelayed(giveUp, LOCATE_MS)
            "LOCATING (" + provider.uppercase(Locale.US) + ")"
        } catch (e: SecurityException) {
            "NO PERMISSION"
        }
    }

    private fun stopLocating() {
        if (locating == null) return
        locating = null
        main.removeCallbacks(giveUp)
        try { ctx.app.getSystemService(LocationManager::class.java)?.removeUpdates(fixListener) } catch (_: Exception) {}
    }

    private fun online(): Boolean {
        val cm = ctx.app.getSystemService(ConnectivityManager::class.java) ?: return true
        return cm.activeNetwork != null
    }

    /** Starts a fetch if one is due (or [force]d). Main thread. */
    private fun fetch(force: Boolean) {
        if (busy) return
        val p = place ?: deviceLocation()?.let { Place("HERE", it.latitude, it.longitude) }
        val key = "${source.id}:" + (p?.let { WeatherSource.coord(it.lat) + "," + WeatherSource.coord(it.lon) } ?: "ip")
        val age = System.currentTimeMillis() - fetchedAt
        if (!force && key == reportKey && age < refreshMin * 60_000L) return
        val url = source.url(p)
        if (url == null) {
            status = if (permitted()) locate() else "NO PLACE"
            ctx.redraw(0)
            return
        }
        if (!online()) {
            status = "OFFLINE"
            ctx.redraw(0)
            return
        }
        busy = true
        status = "FETCHING"
        ctx.redraw(0)
        val src = source
        Thread({
            try {
                val body = get(url)
                val r = src.parse(body)
                val now = System.currentTimeMillis()
                main.post {
                    if (source != src) return@post // changed while fetching
                    report = r
                    fetchedAt = now
                    reportKey = key
                    status = null
                    publish(r)
                    writeCache(src, key, now, body)
                }
            } catch (e: Exception) {
                Log.w(TAG, "${src.label}: ${e.message}")
                status = "FAILED: " + (e.message ?: e.javaClass.simpleName).uppercase(Locale.US).take(40)
            } finally {
                busy = false
                ctx.redraw(0)
            }
        }, "weather").start()
    }

    private fun publish(r: WeatherReport) {
        val n = r.now
        if (!n.tempC.isNaN()) ctx.publish("tempC", n.tempC)
        if (!n.feelsC.isNaN()) ctx.publish("feelsC", n.feelsC)
        if (!n.humidity.isNaN()) ctx.publish("humidity", n.humidity)
        if (!n.pressureHpa.isNaN()) ctx.publish("pressureHpa", n.pressureHpa)
        if (!n.windKmh.isNaN()) ctx.publish("windKmh", n.windKmh)
        if (!n.windFromDeg.isNaN()) ctx.publish("windFromDeg", n.windFromDeg)
        ctx.publish("sky", n.sky.name)
        ctx.publish("text", n.text)
    }

    private fun writeCache(src: WeatherSource, key: String, at: Long, body: String) {
        try {
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(JSONObject().put("source", src.id).put("key", key).put("at", at).put("body", body).toString())
        } catch (e: Exception) {
            Log.w(TAG, "cache write", e)
        }
    }

    private fun loadCache() {
        try {
            if (!cacheFile.exists()) return
            val o = JSONObject(cacheFile.readText())
            val src = WeatherSource.byId(o.optString("source"))
            if (src != source) return
            report = src.parse(o.getString("body"))
            fetchedAt = o.optLong("at")
            reportKey = o.optString("key")
            report?.let { publish(it) }
        } catch (e: Exception) {
            Log.w(TAG, "cache read", e)
        }
    }

    private fun geocode(name: String) {
        if (name.isBlank()) return
        geoStatus = "FINDING $name..."
        ctx.redraw(0)
        Thread({
            try {
                val p = WeatherSource.parseGeocode(get(WeatherSource.geocodeUrl(name)))
                main.post {
                    if (p == null) {
                        geoStatus = "NOT FOUND: $name"
                    } else {
                        geoStatus = null
                        place = p
                        stopLocating()
                        save()
                        fetch(force = true)
                    }
                    ctx.redraw(0)
                }
            } catch (e: Exception) {
                geoStatus = "CANNOT SEARCH: " + (e.message ?: "").uppercase(Locale.US).take(30)
                ctx.redraw(0)
            }
        }, "geocode").start()
    }

    // -------------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = buildList {
        add("settings" to "WEATHER SETTINGS")
        add("refresh" to "REFRESH NOW")
        if (place == null && !permitted()) add("allow" to "ALLOW LOCATION")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "settings" -> ctx.openPanel()
            "refresh" -> { lastLocateAt = 0L; fetch(force = true) }
            "allow" -> ctx.askPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return false
    }

    override fun onPermissionsChanged() {
        if (state.run == Run.RUNNING) fetch(force = false)
    }

    // ------------------------------------------------------------------- panel

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        form.begin(r, s)
        form.text(c, "WEATHER FROM THE INTERNET (NOT THE BAROMETER)", s.dim)
        form.y += s.text.textSize * 0.3f
        val sources = WeatherSource.values()
        form.choices(c, s, "SOURCE", sources.map { it.label }, source.ordinal) { i ->
            if (sources[i] != source) {
                source = sources[i]
                save()
                report = null
                fetch(force = true)
            }
        }
        val shown = when {
            editing -> draft.toString()
            place != null -> place!!.name
            else -> "DEVICE LOCATION"
        }
        form.field(c, s, "PLACE ", shown, editing, s.text.measureText("M") * 28) {
            editing = true
            draft.setLength(0)
            geoStatus = null
            ctx.showKeyboard()
        }
        val hint = geoStatus ?: if (editing) "TYPE A TOWN, THEN ENTER" else null
        if (hint != null) form.text(c, hint, s.dim)
        form.wideButton(c, s, "USE DEVICE LOCATION", place == null) {
            editing = false
            ctx.hideKeyboard()
            if (place != null) { place = null; save() }
            lastLocateAt = 0L
            if (!permitted()) {
                ctx.askPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            }
            fetch(force = true)
        }
        form.choices(c, s, "UNITS ", listOf("METRIC", "IMPERIAL"), if (imperial) 1 else 0) { i ->
            imperial = i == 1
            save()
        }
        form.choices(c, s, "WIND  ", Nav.SpeedUnit.values().map { it.label }, Units.speed.ordinal) { i -> Units.setSpeed(Nav.SpeedUnit.values()[i]) }
        form.choices(c, s, "REFRESH", REFRESH.map { if (it < 60) "$it MIN" else "${it / 60} H" }, REFRESH.indexOf(refreshMin)) { i ->
            refreshMin = REFRESH[i]
            save()
        }
        form.wideButton(c, s, if (busy) "FETCHING..." else "REFRESH NOW", false) { fetch(force = true) }
        form.text(c, "SENDS THE PLACE, ROUNDED TO ~1 KM, TO ${source.label}", s.dim)
        if (place == null && source != WeatherSource.WTTR) form.text(c, "WTTR.IN CAN WORK WITHOUT ANY LOCATION", s.dim)
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) {
            form.tap(x, y)
            ctx.redraw(0)
        }
        return false
    }

    override fun onPanelClosed() {
        if (editing) { editing = false; ctx.hideKeyboard() }
    }

    override fun onText(text: String) {
        if (!editing) return
        if (draft.length < 60) draft.append(text)
        ctx.redraw(0)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (!editing) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> if (draft.isNotEmpty()) draft.setLength(draft.length - 1)
            KeyEvent.KEYCODE_ENTER -> {
                editing = false
                ctx.hideKeyboard()
                geocode(draft.toString())
            }
            KeyEvent.KEYCODE_ESCAPE -> { editing = false; ctx.hideKeyboard() }
            else -> return false
        }
        ctx.redraw(0)
        return true
    }

    override fun onKeyboardClosed() {
        editing = false
        ctx.redraw(0)
    }

    // -------------------------------------------------------------------- draw

    private fun t(c: Double) = if (c.isNaN()) "--" else String.format(Locale.US, "%d°", Math.round(if (imperial) c * 9 / 5 + 32 else c)) // rounded first: no "-0"
    private fun wind(k: Double) = if (k.isNaN()) "--" else String.format(Locale.US, "%.0f %s", k / 3.6 * Units.speed.perMs, Units.speed.label)
    private fun press(h: Double) = if (h.isNaN()) "--" else if (imperial) String.format(Locale.US, "%.2f INHG", h * 0.02953) else String.format(Locale.US, "%.0f HPA", h)
    private fun rain(mm: Double) = if (mm.isNaN()) "" else if (imperial) String.format(Locale.US, "%.2fIN", mm / 25.4) else String.format(Locale.US, "%.1fMM", mm)

    /** The icon of a small area: today's sky, with the temperature under it. */
    override fun drawAsIcon(c: Canvas, r: RectF, s: ToolStyle): Boolean {
        val n = report?.now ?: return false
        if (strokeSrc !== s.text) {
            strokeSrc = s.text
            stroke.set(s.text)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = maxOf(2f, s.text.textSize * 0.08f)
            stroke.strokeCap = Paint.Cap.ROUND
        }
        val k = minOf(r.width(), r.height())
        val size = k * 0.85f
        icon.draw(c, n.sky, r.centerX(), r.centerY() - k * 0.1f, size, stroke)
        val label = t(n.tempC) + if (imperial) "F" else "C"
        com.example.datapad.ui.ToolIcons.fit(c, label, r.centerX(), r.centerY() + k * 0.34f, k * 0.9f, k * 0.26f, tempPaint.apply { set(s.text); style = Paint.Style.FILL })
        return true
    }

    private val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (strokeSrc !== s.text) {
            strokeSrc = s.text
            stroke.set(s.text)
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = maxOf(2f, s.text.textSize * 0.08f)
            stroke.strokeCap = Paint.Cap.ROUND
        }
        val pad = s.text.textSize * 0.5f
        val rep = report
        val name = place?.name ?: rep?.place ?: if (deviceLocation() != null) "HERE" else ""
        var y = r.top + pad - s.dim.ascent()
        c.drawText("WEATHER" + if (name.isNotEmpty()) "  $name" else "", r.left + pad, y, s.dim)
        val right = status ?: if (rep != null) "${source.label} ${GpsTool.age((System.currentTimeMillis() - fetchedAt) / 1000)}" else source.label
        val rw = s.dim.measureText(right)
        if (s.dim.measureText("WEATHER  $name") + rw + pad * 4 < r.width()) c.drawText(right, r.right - pad - rw, y, s.dim)

        if (rep == null) {
            y += s.text.fontSpacing * 1.4f
            val lines = when {
                status == "FETCHING" -> listOf("FETCHING ${source.label}...")
                status != null -> listOfNotNull(status, if (place == null && !permitted()) "MENU: ALLOW LOCATION, OR" else null, "WEATHER SETTINGS: TYPE A PLACE")
                state.run != Run.RUNNING -> listOf("NOT RUNNING")
                else -> listOf("WAITING")
            }
            for (l in lines) { c.drawText(l, r.left + pad, y, s.text); y += s.text.fontSpacing }
            return
        }
        val n = rep.now
        // Now: icon, temperature, what the sky does.
        val iconW = minOf(s.big.fontSpacing * 1.8f, r.height() * 0.4f)
        val top = y + s.dim.descent() + pad * 0.5f
        icon.draw(c, n.sky, r.left + pad + iconW / 2, top + iconW / 2, iconW, stroke)
        val tx = r.left + pad * 2 + iconW
        c.drawText(t(n.tempC) + if (imperial) "F" else "C", tx, top - s.big.ascent(), s.big)
        c.drawText(n.text, tx, top - s.big.ascent() + s.big.descent() - s.text.ascent(), s.text)
        y = maxOf(top + iconW, top + s.big.fontSpacing + s.text.fontSpacing) + pad * 0.5f - s.dim.ascent()

        val details = listOf(
            "FEELS ${t(n.feelsC)}  HUM ${if (n.humidity.isNaN()) "--" else String.format(Locale.US, "%.0f%%", n.humidity)}  ${press(n.pressureHpa)}",
            "WIND ${wind(n.windKmh)} ${point(n.windFromDeg)}" + if (!n.gustKmh.isNaN()) "  GUST ${wind(n.gustKmh)}" else "",
        )
        for (d in details) {
            if (y > r.bottom - pad) return
            c.drawText(d, r.left + pad, y, s.dim)
            y += s.dim.fontSpacing
        }
        // Days, one a line, as many as fit.
        y += pad * 0.5f
        val lineH = s.text.fontSpacing * 1.1f
        val small = lineH * 0.9f
        for ((i, d) in rep.days.withIndex()) {
            if (y + lineH > r.bottom) break
            val base = y - s.text.ascent()
            icon.draw(c, d.sky, r.left + pad + small / 2, y + lineH / 2, small, stroke)
            val label = if (i == 0) "TODAY" else dayName(d.date)
            c.drawText(
                String.format(Locale.US, "%-5s %4s/%-4s %s", label, t(d.maxC), t(d.minC), rain(d.precipMm)),
                r.left + pad * 2 + small, base, s.text,
            )
            y += lineH
        }
    }

    private fun dayName(date: String): String = try {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)!!
        SimpleDateFormat("EEE", Locale.US).format(d).uppercase(Locale.US)
    } catch (_: Exception) {
        date
    }

    private fun point(deg: Double): String {
        if (deg.isNaN()) return ""
        return POINTS[(((deg % 360) + 360) % 360 / 22.5 + 0.5).toInt() % 16]
    }

    override fun onDestroy() {
        stopLocating()
        main.removeCallbacks(tick)
        if (editing) ctx.hideKeyboard()
    }

    companion object {
        private const val TAG = "WeatherTool"
        private const val LOCATE_MS = 120_000L
        val REFRESH = listOf(15, 30, 60, 180)
        private val POINTS = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

        /** A GET with the app's User-Agent; the body as text, or an exception naming the HTTP status. */
        fun get(url: String): String {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", WeatherSource.USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                if (code !in 200..299) throw java.io.IOException("HTTP $code")
                return conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
    }
}
