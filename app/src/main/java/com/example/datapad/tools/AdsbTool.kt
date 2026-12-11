package com.example.datapad.tools

import com.example.datapad.nav.Nav
import com.example.datapad.nav.Units
import android.Manifest
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.example.datapad.adsb.Aircraft
import com.example.datapad.adsb.AdsbReceiver
import com.example.datapad.adsb.AdsbSource
import com.example.datapad.map.TileCache
import com.example.datapad.map.TileMath
import com.example.datapad.map.TileStyle
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * ADS-B: the aircraft round you, on a map. A source (menu) feeds a table of aircraft; the map is
 * raster tiles fetched while the tool runs (and cached), drawn under the aircraft.
 *
 * Sources: a simulation (default, always captioned SIMULATED), the adsb.lol public API (the aircraft
 * within 100 nm of the map's centre, polled over the internet), the dongle's samples from an
 * rtl_tcp server demodulated here, or dump1090's raw / BaseStation feeds from another machine.
 * Nothing is opened until the area runs, and a real source says so when it cannot connect.
 *
 * Touch: drag pans, a tap on an aircraft selects it, the buttons zoom and recentre.
 * Config: lat, lon, zoom, style, src, host, port, follow, trails. Publishes: count.
 */
open class AdsbTool(ctx: ToolContext, private val mapOnly: Boolean = false) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val hub get() = ctx.sensors
    private var cfg = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }

    private val rx = AdsbReceiver { ctx.redraw(250) }
    private val tiles = TileCache(ctx.app) { ctx.redraw(60) }

    private var lat = cfg.optDouble("lat", DEFAULT_LAT)
    private var lon = cfg.optDouble("lon", DEFAULT_LON)
    private var zoom = cfg.optInt("zoom", if (mapOnly) 15 else 7).coerceIn(MIN_ZOOM, MAX_ZOOM)
    private val style get() = TileStyle.of(cfg.optInt("style", 0))
    private val src get() = AdsbSource.of(cfg.optString("src", AdsbSource.SIM.name))
    private val follow get() = cfg.optBoolean("follow", mapOnly)
    private val trails get() = cfg.optBoolean("trails", true)

    // Where this device is, when the location is allowed.
    @Volatile private var me: Location? = null
    private var gpsLease: AutoCloseable? = null

    private var selected = -1
    private var drag = false
    private var dragX = 0f
    private var dragY = 0f
    private var tilePx = 384f

    private val plus = RectF(); private val minus = RectF(); private val home = RectF()
    private val hits = ArrayList<Pair<Int, RectF>>()
    private var note: String? = null
    private var noteUntil = 0L

    private var typing = false
    private val addr = StringBuilder()

    private val bg = Paint().apply { color = 0xFF0B0D10.toInt() }
    private val bmp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val night = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        // Inverted, then drained of most colour and dimmed: a dark map from the plain tiles.
        val m = ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        m.postConcat(ColorMatrix().apply { setSaturation(0.35f) })
        m.postConcat(ColorMatrix(floatArrayOf(0.85f, 0f, 0f, 0f, 0f, 0f, 0.92f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        colorFilter = ColorMatrixColorFilter(m)
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plate = Paint().apply { color = 0xB0000000.toInt() }
    private val path = Path()

    private val host: String get() = cfg.optString("host", "").ifEmpty { hub.sdr.settings.host }
    private val port: Int get() = cfg.optInt("port", 0).let { if (it > 0) it else if (src == AdsbSource.AUTO) hub.sdr.settings.port else src.defaultPort }

    init {
        ctx.publish("count", 0)
    }

    private fun save(key: String, v: Any?) {
        if (v == null) cfg.remove(key) else cfg.put(key, v)
        ctx.saveConfig(cfg.toString())
    }

    private fun saveView() {
        cfg.put("lat", lat).put("lon", lon).put("zoom", zoom)
        ctx.saveConfig(cfg.toString())
    }

    // ------------------------------------------------------------------ run

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) {
            if (!mapOnly && rx.status == AdsbReceiver.Status.OFF) startSource()
            openGps()
        } else {
            main.removeCallbacks(go)
            rx.stop()
            hub.sdr.releaseDongle(ctx.areaId)
            started = null
            gpsLease?.close(); gpsLease = null
        }
    }

    override fun onPermissionsChanged() {
        if (state.run == Run.RUNNING) { gpsLease?.close(); gpsLease = null; openGps() }
        ctx.redraw(0)
    }

    private fun openGps() {
        if (gpsLease != null || !hub.gps.present || !hub.gps.permitted) return
        gpsLease = hub.gps.acquire(2_000_000) { f ->
            val l = f.location ?: return@acquire
            me = l
            if (follow) { lat = l.latitude; lon = l.longitude }
            ctx.redraw(500)
        }
    }

    // ------------------------------------------------------------------ the dongle

    /** This area is shown whole over the desktop (opened from its icon). */
    private var hosted = false

    /** True while the source is the internet only because the dongle is busy with the radio. */
    private var onlineOnly = false
    private var started: AdsbSource? = null
    private val sdrWatch: AutoCloseable? = if (mapOnly) null else hub.sdr.addChangeListener { main.post { reevaluate() } }
    private val warn = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Which source to run. AUTO and RTL-TCP want the dongle: opened whole, this area takes it (the radio areas
     * are halted); otherwise a radio that is working has it, and this area falls back to the internet and says so.
     */
    private fun plan(): AdsbSource {
        onlineOnly = false
        val s = src
        if (s != AdsbSource.AUTO && s != AdsbSource.RTL) return s
        if (hub.sdr.settings.simulated) return if (s == AdsbSource.AUTO) AdsbSource.ONLINE else s
        if (hosted) return AdsbSource.RTL
        val taken = hub.sdr.busy || (hub.sdr.dongleOwner >= 0 && hub.sdr.dongleOwner != ctx.areaId)
        if (taken) { onlineOnly = true; return AdsbSource.ONLINE }
        return AdsbSource.RTL
    }

    private val go = Runnable { rx.start(started ?: return@Runnable, host, port, lat, lon) { doubleArrayOf(lat, lon) } }

    private fun startSource() {
        main.removeCallbacks(go)
        rx.stop()
        val eff = plan()
        started = eff
        val takes = hosted && eff == AdsbSource.RTL
        if (takes) hub.sdr.claimDongle(ctx.areaId) else hub.sdr.releaseDongle(ctx.areaId)
        // The radio areas let go of the dongle first; it serves one client at a time.
        if (takes && hub.sdr.power) main.postDelayed(go, 900) else go.run()
        ctx.redraw(0)
    }

    private fun reevaluate() {
        if (mapOnly || state.run != Run.RUNNING) return
        val eff = plan()
        val takes = hosted && eff == AdsbSource.RTL
        if (!takes) hub.sdr.releaseDongle(ctx.areaId)
        if (eff != started) startSource() else ctx.redraw(0)
    }

    override fun onPanelShown(hosted: Boolean) {
        this.hosted = hosted
        reevaluate()
    }

    // ------------------------------------------------------------------ geometry

    private fun px(la: Double, lo: Double, r: RectF): Pair<Float, Float> {
        val cx = TileMath.x(lon, zoom, tilePx); val cy = TileMath.y(lat, zoom, tilePx)
        return (r.centerX() + (TileMath.x(lo, zoom, tilePx) - cx)).toFloat() to (r.centerY() + (TileMath.y(la, zoom, tilePx) - cy)).toFloat()
    }

    private fun say(t: String) {
        note = t
        noteUntil = SystemClock.uptimeMillis() + 3000
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------ draw

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        c.save()
        c.clipRect(r)
        c.drawRect(r, bg)
        tilePx = 384f
        drawTiles(c, r)
        val now = SystemClock.elapsedRealtime()
        val list = if (mapOnly) emptyList() else rx.table.snapshot(now).sortedBy { it.altitudeFt ?: 0 }
        if (!mapOnly) ctx.publish("count", list.size)
        drawAircraft(c, r, s, list)
        drawChrome(c, r, s, list.size)
        c.restore()
    }

    private fun drawTiles(c: Canvas, r: RectF) {
        val cx = TileMath.x(lon, zoom, tilePx); val cy = TileMath.y(lat, zoom, tilePx)
        val left = cx - r.width() / 2; val top = cy - r.height() / 2
        val x0 = TileMath.tile(left, tilePx); val x1 = TileMath.tile(left + r.width(), tilePx)
        val y0 = TileMath.tile(top, tilePx); val y1 = TileMath.tile(top + r.height(), tilePx)
        if ((x1 - x0 + 1) * (y1 - y0 + 1) > 80) return // a view this wide should have been zoomed
        for (ty in y0..y1) for (tx in x0..x1) {
            val b = tiles.get(zoom, tx, ty) ?: continue
            val dx = (r.left + tx * tilePx - left).toFloat()
            val dy = (r.top + ty * tilePx - top).toFloat()
            c.drawBitmap(b, null, RectF(dx, dy, dx + tilePx, dy + tilePx), if (style.dark) night else bmp)
        }
    }

    private fun altColour(ft: Int?): Int {
        if (ft == null) return Color.LTGRAY
        // Low is warm, high is cool: 0 ft red, 40 000 ft blue.
        val h = (ft / 40000f).coerceIn(0f, 1f) * 240f
        return Color.HSVToColor(floatArrayOf(h, 0.85f, 1f))
    }

    private fun drawAircraft(c: Canvas, r: RectF, s: ToolStyle, list: List<Aircraft>) {
        hits.clear()
        val t = s.text.textSize
        // This device.
        me?.let { l ->
            val (x, y) = px(l.latitude, l.longitude, r)
            p.style = Paint.Style.STROKE; p.strokeWidth = max(2f, t * 0.12f); p.color = Color.WHITE
            c.drawCircle(x, y, t * 0.45f, p)
            p.style = Paint.Style.FILL; p.color = s.needle.color
            c.drawCircle(x, y, t * 0.18f, p)
        }
        for (a in list) {
            if (!a.hasPosition) continue
            if (trails && a.trail.size >= 4) {
                path.reset()
                for (i in 0 until a.trail.size step 2) {
                    val (x, y) = px(a.trail[i], a.trail[i + 1], r)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                p.style = Paint.Style.STROKE; p.strokeWidth = max(2f, t * 0.1f)
                p.color = altColour(a.altitudeFt); p.alpha = 150
                c.drawPath(path, p)
                p.alpha = 255
            }
        }
        for ((i, a) in list.withIndex()) {
            if (!a.hasPosition) continue
            val (x, y) = px(a.lat, a.lon, r)
            if (x < r.left - t * 4 || x > r.right + t * 4 || y < r.top - t * 4 || y > r.bottom + t * 4) continue
            val sel = a.icao == selected
            val size = t * (if (sel) 1.1f else 0.85f)
            val col = altColour(a.altitudeFt)
            // A dart pointing along the track: a dot when the heading is not known yet.
            if (a.trackDeg.isNaN()) {
                p.style = Paint.Style.FILL; p.color = col
                c.drawCircle(x, y, size * 0.4f, p)
            } else {
                val th = Math.toRadians(a.trackDeg.toDouble())
                val ux = sin(th).toFloat(); val uy = -cos(th).toFloat()
                path.reset()
                path.moveTo(x + ux * size, y + uy * size)
                path.lineTo(x - ux * size * 0.7f - uy * size * 0.6f, y - uy * size * 0.7f + ux * size * 0.6f)
                path.lineTo(x - ux * size * 0.3f, y - uy * size * 0.3f)
                path.lineTo(x - ux * size * 0.7f + uy * size * 0.6f, y - uy * size * 0.7f - ux * size * 0.6f)
                path.close()
                p.style = Paint.Style.FILL; p.color = col
                c.drawPath(path, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = max(1.5f, t * 0.07f); p.color = Color.BLACK
                c.drawPath(path, p)
            }
            if (sel) {
                p.style = Paint.Style.STROKE; p.strokeWidth = max(2f, t * 0.1f); p.color = Color.WHITE
                c.drawCircle(x, y, size * 1.5f, p)
            }
            // The label, on a plate so it reads over any map.
            val small = Paint(s.dim).apply { textSize = t * 0.8f }
            val l1 = a.label
            val l2 = a.altitudeFt?.let { String.format(Locale.US, "FL%03d", it / 100) } ?: ""
            val w = max(small.measureText(l1), small.measureText(l2))
            val bx = x + size * 1.2f; val by = y - small.textSize * 0.6f
            c.drawRect(bx - 3f, by - small.textSize, bx + w + 3f, by + small.textSize * (if (l2.isEmpty()) 0.3f else 1.3f), plate)
            small.color = Color.WHITE
            c.drawText(l1, bx, by, small)
            if (l2.isNotEmpty()) c.drawText(l2, bx, by + small.textSize * 1.05f, small)
            hits += a.icao to RectF(x - size * 1.5f, y - size * 1.5f, x + size * 1.5f + w, y + size * 1.5f)
        }
    }

    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Under the header plate, so an aircraft label drawn beneath it does not show through. */
    private val solid = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }

    /** Text shrunk to [maxW] and drawn with its left edge at [x]. */
    private fun fitText(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint, align: Paint.Align = Paint.Align.LEFT) {
        if (maxW < 2f || text.isEmpty()) return
        tp.set(from)
        tp.textAlign = align
        val w = tp.measureText(text)
        if (w > maxW) tp.textSize = from.textSize * maxW / w
        c.drawText(text, x, base, tp)
    }

    private fun drawChrome(c: Canvas, r: RectF, s: ToolStyle, count: Int) {
        val t = s.text.textSize
        val pad = t * 0.5f
        // The top plate: title, count, and what the data is.
        val head = RectF(r.left, r.top, r.right, r.top + pad * 2 + t)
        c.drawRect(head, solid)
        c.drawRect(head, plate)
        val y = r.top + pad - s.dim.ascent()
        val st = if (mapOnly) mapStatus() else when (rx.status) {
            AdsbReceiver.Status.OFF -> "OFF"
            AdsbReceiver.Status.CONNECTING -> "CONNECTING..."
            AdsbReceiver.Status.ERROR -> rx.problem
            AdsbReceiver.Status.ON -> if (rx.source == AdsbSource.SIM) "SIMULATED" else rx.source.label
        }
        val n = note?.takeIf { SystemClock.uptimeMillis() < noteUntil }
        val title = if (mapOnly) "MAP" else "ADS-B  $count"
        val inner = r.width() - pad * 2
        val tw = min(s.dim.measureText(title), inner * 0.5f)
        fitText(c, title, r.left + pad, y, tw, s.dim)
        val simulated = !mapOnly && rx.status == AdsbReceiver.Status.ON && rx.source == AdsbSource.SIM
        val tag = Paint(if (simulated || rx.status == AdsbReceiver.Status.ERROR) s.text else s.dim)
        fitText(c, n ?: st, r.right - pad, y, inner - tw - pad, tag, Paint.Align.RIGHT)
        if (onlineOnly && !mapOnly) {
            warn.set(s.dim)
            warn.color = 0xFFFF3030.toInt()
            warn.textSize = s.dim.textSize * 0.7f
            warn.textAlign = Paint.Align.RIGHT
            c.drawText("ONLY ONLINE SOURCE AVAILABLE", r.right - pad, head.bottom + pad * 0.4f - warn.ascent(), warn)
        }

        // Buttons down the right edge.
        val b = t * 2.2f
        val gap = t * 0.4f
        val x1 = r.right - pad; val x0 = x1 - b
        var by = head.bottom + gap
        for ((box, label) in listOf(plus to "+", minus to "-", home to "@")) {
            box.set(x0, by, x1, by + b)
            c.drawRect(box, plate)
            c.drawRect(box, s.line)
            val lp = Paint(s.text); lp.textAlign = Paint.Align.CENTER
            if (label == "@" && follow) lp.color = s.needle.color
            c.drawText(label, box.centerX(), box.centerY() - (lp.ascent() + lp.descent()) / 2, lp)
            by += b + gap
        }

        // The bottom plate: the selected aircraft, else the credit.
        val sel = rx.table.snapshot(SystemClock.elapsedRealtime()).firstOrNull { it.icao == selected }
        val foot = RectF(r.left, r.bottom - (pad * 2 + t), r.right, r.bottom)
        c.drawRect(foot, plate)
        val base = foot.bottom - pad - s.dim.descent()
        if (typing) {
            fitText(c, "SERVER " + addr + "_", r.left + pad, base, inner, s.text)
        } else if (sel != null) {
            val alt = sel.altitudeFt?.let { "FL%03d".format(Locale.US, it / 100) } ?: "FL---"
            val su = Units.speed
            val spd = if (sel.speedKt.isNaN()) "--- ${su.label}" else "%.0f %s".format(Locale.US, sel.speedKt / Nav.MS_TO_KT * su.perMs, su.label)
            val trk = if (sel.trackDeg.isNaN()) "TRK ---" else "TRK %03.0f".format(Locale.US, sel.trackDeg)
            val du = Units.distance
            val vr = sel.vrateFpm?.let {
                if (du.metricVertical) "%+.1f M/S".format(Locale.US, it * 0.3048 / 60.0) else "%+d FT/MIN".format(Locale.US, it)
            } ?: ""
            fitText(c, "${sel.label}  ${sel.hex}  $alt  $spd  $trk  $vr", r.left + pad, base, inner, s.text)
        } else if (!mapOnly && rx.status == AdsbReceiver.Status.ON && count == 0) {
            fitText(c, "NO AIRCRAFT YET", r.left + pad, base, inner, s.text)
        } else {
            val offline = tiles.failures > 0
            fitText(c, (if (offline) "MAP OFFLINE  " else "") + style.credit, r.right - pad, base, inner, s.dim, Paint.Align.RIGHT)
        }
    }

    /** What the MAP's top plate says: where this device is, or why it does not know. */
    private fun mapStatus(): String {
        val l = me
        return when {
            l != null -> String.format(Locale.US, "%.5f %.5f", l.latitude, l.longitude)
            !hub.gps.present -> "NO GPS"
            !hub.gps.permitted -> "MENU: ALLOW LOCATION"
            state.run != Run.RUNNING -> "OFF"
            else -> "WAITING FOR A FIX"
        }
    }

    // ------------------------------------------------------------------ touch

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> tap(x, y)
            TouchKind.DRAG_START -> {
                if (plus.contains(x, y) || minus.contains(x, y) || home.contains(x, y)) return false
                drag = true; dragX = x; dragY = y
                if (follow) save("follow", false)
                return true
            }
            TouchKind.DRAG -> if (drag) {
                val cx = TileMath.x(lon, zoom, tilePx) - (x - dragX)
                val cy = TileMath.y(lat, zoom, tilePx) - (y - dragY)
                lon = wrap(TileMath.lon(cx, zoom, tilePx))
                lat = TileMath.lat(cy, zoom, tilePx).coerceIn(-TileMath.MAX_LAT, TileMath.MAX_LAT)
                dragX = x; dragY = y
                ctx.redraw(33)
            }
            TouchKind.DRAG_END -> if (drag) { drag = false; saveView() }
        }
        return true
    }

    private fun wrap(l: Double) = ((l + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    private fun tap(x: Float, y: Float) {
        when {
            plus.contains(x, y) -> setZoom(zoom + 1)
            minus.contains(x, y) -> setZoom(zoom - 1)
            home.contains(x, y) -> centreOnMe()
            else -> {
                val hit = hits.lastOrNull { it.second.contains(x, y) }
                selected = hit?.first ?: -1
            }
        }
        ctx.redraw(0)
    }

    private fun setZoom(z: Int) {
        zoom = z.coerceIn(MIN_ZOOM, MAX_ZOOM)
        saveView()
    }

    private fun centreOnMe() {
        val l = me
        if (l == null) {
            if (hub.gps.present && !hub.gps.permitted) say("MENU: ALLOW LOCATION") else say(if (hub.gps.present) "WAITING FOR A FIX" else "NO GPS")
            return
        }
        lat = l.latitude; lon = l.longitude
        save("follow", !follow)
        saveView()
        say(if (follow) "FOLLOWING THIS DEVICE" else "NOT FOLLOWING")
    }

    // ------------------------------------------------------------------ menu

    override fun menuItems(): List<Pair<String, String>> {
        val items = ArrayList<Pair<String, String>>()
        if (mapOnly) {
            items += "style" to "MAP: ${style.label} > ${TileStyle.of(style.ordinal + 1).let { if (it == style) TileStyle.DARK else it }.label}"
            items += "zin" to "ZOOM IN"
            items += "zout" to "ZOOM OUT"
            items += "me" to (if (follow) "FOLLOW: ON > OFF" else "FOLLOW: OFF > ON")
            if (hub.gps.present && !hub.gps.permitted) items += "allow" to "ALLOW LOCATION"
            return items
        }
        items += "src" to "SOURCE: ${src.label} > ${AdsbSource.values()[(src.ordinal + 1) % AdsbSource.values().size].label}"
        if (src == AdsbSource.RTL || src == AdsbSource.RAW || src == AdsbSource.SBS) items += "server" to "SERVER: $host:$port"
        items += "style" to "MAP: ${style.label} > ${TileStyle.of(style.ordinal + 1).let { if (it == style) TileStyle.DARK else it }.label}"
        items += "trails" to (if (trails) "TRAILS: ON > OFF" else "TRAILS: OFF > ON")
        items += "uspeed" to Units.speedItem()
        items += "udist" to Units.distanceItem()
        items += "zin" to "ZOOM IN"
        items += "zout" to "ZOOM OUT"
        items += "me" to "CENTRE ON THIS DEVICE"
        if (hub.gps.present && !hub.gps.permitted) items += "allow" to "ALLOW LOCATION"
        items += "clear" to "CLEAR AIRCRAFT"
        return items
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "src" -> if (!mapOnly) {
                val all = AdsbSource.values()
                save("src", all[(src.ordinal + 1) % all.size].name)
                save("port", null)
                if (state.run == Run.RUNNING) startSource()
                return true
            }
            "server" -> { startTyping(); return false }
            "style" -> { save("style", (style.ordinal + 1) % TileStyle.values().size); return true }
            "trails" -> { save("trails", !trails); return true }
            "uspeed" -> { Units.setSpeed(Units.speed.next()); return true }
            "udist" -> { Units.setDistance(Units.distance.next()); return true }
            "zin" -> { setZoom(zoom + 1); return true }
            "zout" -> { setZoom(zoom - 1); return true }
            "me" -> centreOnMe()
            "allow" -> if (!ctx.askPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) say("OPEN THE DESKTOP TO ALLOW")
            "clear" -> { rx.table.clear(); selected = -1 }
        }
        ctx.redraw(0)
        return false
    }

    // ------------------------------------------------------------------ typing the server

    private fun startTyping() {
        addr.setLength(0)
        addr.append(host).append(':').append(port)
        typing = true
        ctx.showKeyboard()
        ctx.redraw(0)
    }

    private fun commitAddress() {
        typing = false
        ctx.hideKeyboard()
        val t = addr.toString().trim()
        val h = t.substringBeforeLast(':', t).trim()
        val pt = t.substringAfterLast(':', "").trim().toIntOrNull()
        if (h.isNotEmpty()) {
            save("host", h)
            save("port", (pt ?: port).coerceIn(1, 65535))
            if (state.run == Run.RUNNING) startSource()
        }
        ctx.redraw(0)
    }

    override fun onText(text: String) {
        if (!typing || addr.length > 60) return
        addr.append(text)
        ctx.redraw(0)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (!typing) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> if (addr.isNotEmpty()) addr.setLength(addr.length - 1)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { commitAddress(); return true }
            else -> return false
        }
        ctx.redraw(0)
        return true
    }

    override fun onKeyboardClosed() {
        if (typing) commitAddress()
    }

    override fun onDestroy() {
        sdrWatch?.close()
        hub.sdr.releaseDongle(ctx.areaId)
        rx.stop()
        gpsLease?.close()
        tiles.close()
        main.removeCallbacksAndMessages(null)
    }

    private companion object {
        const val DEFAULT_LAT = 50.45
        const val DEFAULT_LON = 30.52
        const val MIN_ZOOM = 2
        const val MAX_ZOOM = 19
    }
}

/** GPS MAP: the map of [AdsbTool] with no aircraft: this device on the tiles, following it by default. */
class MapTool(ctx: ToolContext) : AdsbTool(ctx, mapOnly = true)
