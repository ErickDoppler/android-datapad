package com.example.datapad.adsb

import android.os.SystemClock
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** Where the aircraft come from. */
enum class AdsbSource(val label: String, val defaultPort: Int) {
    SIM("SIMULATED", 0),
    /** The adsb.lol public API (api.adsb.lol/v2/point): aircraft around the map's centre, polled over the internet. */
    ONLINE("ADSB.LOL", 0),
    /** The dongle when this area has it (opened whole) or it is free, otherwise [ONLINE]. Resolved before the receiver starts. */
    AUTO("AUTO", 0),
    /** The dongle's raw samples from an rtl_tcp server, demodulated here. */
    RTL("RTL-TCP 1090", 1234),
    /** dump1090's raw output: one "*8D...;" line per frame. */
    RAW("DUMP1090 RAW", 30002),
    /** dump1090's BaseStation output: comma-separated MSG lines. */
    SBS("DUMP1090 SBS", 30003);

    companion object {
        fun of(name: String?) = values().firstOrNull { it.name == name } ?: SIM
    }
}

/**
 * Runs one source on its own thread and fills [table]. Nothing is opened until [start]; [stop]
 * closes the socket, which ends the thread. A simulated feed is flagged by [source], so whatever
 * shows it can say SIMULATED.
 */
class AdsbReceiver(val table: AdsbTable = AdsbTable(), private val onChange: () -> Unit = {}) {

    enum class Status(val label: String) { OFF("OFF"), CONNECTING("CONNECTING"), ON("ON"), ERROR("ERROR") }

    @Volatile var status = Status.OFF; private set
    @Volatile var problem = ""; private set
    @Volatile var source = AdsbSource.SIM; private set
    /** Frames or lines decoded since start. */
    @Volatile var frames = 0L; private set

    private var thread: Thread? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var generation = 0

    @Synchronized
    fun start(source: AdsbSource, host: String, port: Int, refLat: Double, refLon: Double, centre: (() -> DoubleArray)? = null) {
        stop()
        this.source = source
        frames = 0
        table.clear()
        status = Status.CONNECTING
        problem = ""
        val g = ++generation
        thread = Thread({ run(g, source, host, port, refLat, refLon, centre) }, "adsb").also { it.isDaemon = true; it.start() }
        onChange()
    }

    @Synchronized
    fun stop() {
        generation++
        try { socket?.close() } catch (_: IOException) {}
        socket = null
        thread?.interrupt()
        thread = null
        if (status != Status.OFF) { status = Status.OFF; onChange() }
    }

    private fun live(g: Int) = g == generation

    private fun fail(g: Int, why: String) {
        if (!live(g)) return
        problem = why
        status = Status.ERROR
        onChange()
    }

    private fun run(g: Int, src: AdsbSource, host: String, port: Int, refLat: Double, refLon: Double, centre: (() -> DoubleArray)?) {
        try {
            when (src) {
                AdsbSource.SIM -> simulate(g, refLat, refLon)
                AdsbSource.ONLINE, AdsbSource.AUTO -> online(g, centre ?: { doubleArrayOf(refLat, refLon) })
                AdsbSource.RTL -> rtl(g, host, port)
                AdsbSource.RAW -> lines(g, host, port) { line ->
                    ModeS.fromHex(line)?.let { ModeS.decode(it) }?.let { table.add(it, SystemClock.elapsedRealtime()); frames++ }
                }
                AdsbSource.SBS -> lines(g, host, port) { line -> if (sbs(line)) frames++ }
            }
        } catch (e: InterruptedException) {
            // stopped
        } catch (e: IOException) {
            fail(g, if (live(g)) (e.message ?: "CONNECTION LOST").uppercase(Locale.US).take(60) else "")
        } catch (e: RuntimeException) {
            fail(g, "ERROR: ${e.javaClass.simpleName}")
        }
    }

    private fun connect(g: Int, host: String, port: Int): Socket {
        val s = Socket()
        socket = s
        s.connect(InetSocketAddress(host, port), 4_000)
        s.soTimeout = 6_000
        s.tcpNoDelay = true
        if (!live(g)) { s.close(); throw InterruptedException() }
        return s
    }

    private fun on(g: Int) {
        if (live(g)) { status = Status.ON; onChange() }
    }

    // ---------------------------------------------------------------- adsb.lol

    /**
     * Asks the adsb.lol API for the aircraft within [RADIUS_NM] of the map's centre every [POLL_MS]; the
     * rate limit is dynamic, so a refusal is shown and retried later rather than hammered.
     */
    private fun online(g: Int, centre: () -> DoubleArray) {
        while (live(g)) {
            val c = centre()
            try {
                val url = java.net.URL(String.format(Locale.US, "https://api.adsb.lol/v2/point/%.4f/%.4f/%d", c[0], c[1], RADIUS_NM))
                val con = url.openConnection() as java.net.HttpURLConnection
                con.connectTimeout = 8_000
                con.readTimeout = 10_000
                con.setRequestProperty("User-Agent", "Datapad-Android")
                con.setRequestProperty("Accept", "application/json")
                val body = try {
                    if (con.responseCode != 200) throw IOException("HTTP ${con.responseCode}")
                    con.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                } finally { con.disconnect() }
                if (!live(g)) return
                val n = ingest(body)
                frames += n
                problem = ""
                status = Status.ON
                onChange()
                Thread.sleep(POLL_MS)
            } catch (e: IOException) {
                if (!live(g)) return
                problem = (e.message ?: "NO CONNECTION").uppercase(Locale.US).take(60)
                status = Status.ERROR
                onChange()
                Thread.sleep(RETRY_MS)
            }
        }
    }

    /** Puts the aircraft of an adsb.lol / readsb JSON reply into the table; returns how many. */
    fun ingest(json: String, now: Long = SystemClock.elapsedRealtime()): Int {
        val list = try { org.json.JSONObject(json).optJSONArray("ac") } catch (e: org.json.JSONException) { throw IOException("BAD REPLY") } ?: return 0
        var n = 0
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val icao = o.optString("hex").removePrefix("~").toIntOrNull(16) ?: continue
            val alt = o.opt("alt_baro")
            val track = if (o.has("track")) o.optDouble("track") else o.optDouble("true_heading", Double.NaN)
            table.put(
                icao, now,
                callsign = o.optString("flight").trim().ifEmpty { null },
                lat = o.optDouble("lat", Double.NaN), lon = o.optDouble("lon", Double.NaN),
                altitudeFt = (alt as? Number)?.toInt() ?: if (alt == "ground") 0 else null,
                speedKt = o.optDouble("gs", Double.NaN).toFloat(),
                trackDeg = track.toFloat(),
                vrateFpm = if (o.has("baro_rate")) o.optInt("baro_rate") else if (o.has("geom_rate")) o.optInt("geom_rate") else null,
            )
            n++
        }
        return n
    }

    // ---------------------------------------------------------------- rtl_tcp

    private fun rtl(g: Int, host: String, port: Int) {
        val s = connect(g, host, port)
        val input = DataInputStream(s.getInputStream())
        val out = s.getOutputStream()
        val head = ByteArray(12)
        input.readFully(head)
        if (String(head, 0, 4, Charsets.US_ASCII) != "RTL0") throw IOException("NOT AN RTL-TCP SERVER")
        fun cmd(what: Int, v: Int) {
            out.write(byteArrayOf(what.toByte(), (v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
            out.flush()
        }
        cmd(0x02, RATE)
        cmd(0x01, 1_090_000_000)
        cmd(0x03, 1) // manual gain: the automatic loop pumps noise into the pulses
        cmd(0x04, 496) // 49.6 dB, the tuner's top step
        on(g)
        val demod = Demod { f ->
            ModeS.decode(f)?.let { table.add(it, SystemClock.elapsedRealtime()); frames++ }
        }
        val buf = ByteArray(2 * CHUNK)
        while (live(g)) {
            input.readFully(buf)
            demod.feed(buf, CHUNK)
            if (frames % 8L == 0L) onChange()
        }
    }

    // ---------------------------------------------------------------- text feeds

    private fun lines(g: Int, host: String, port: Int, each: (String) -> Unit) {
        val s = connect(g, host, port)
        on(g)
        val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
        var n = 0
        while (live(g)) {
            val line = r.readLine() ?: throw IOException("CONNECTION CLOSED")
            each(line)
            if (++n % 4 == 0) onChange()
        }
    }

    /** One BaseStation line; true when it told something. */
    internal fun sbs(line: String): Boolean {
        val f = line.split(',')
        if (f.size < 17 || f[0] != "MSG") return false
        val icao = f[4].trim().toIntOrNull(16) ?: return false
        fun num(i: Int) = f.getOrNull(i)?.trim()?.toDoubleOrNull()
        val lat = num(14); val lon = num(15)
        table.put(
            icao, SystemClock.elapsedRealtime(),
            callsign = f[10].trim().ifEmpty { null },
            lat = lat ?: Double.NaN, lon = lon ?: Double.NaN,
            altitudeFt = num(11)?.toInt(),
            speedKt = num(12)?.toFloat() ?: Float.NaN,
            trackDeg = num(13)?.toFloat() ?: Float.NaN,
            vrateFpm = num(16)?.toInt(),
        )
        return true
    }

    // ---------------------------------------------------------------- simulation

    /** Six aircraft on loops of different sizes round [lat], [lon]; plain geometry, nothing from the air. */
    private fun simulate(g: Int, lat: Double, lon: Double) {
        on(g)
        val names = arrayOf("SIM101", "SIM202", "SIM303", "SIM404", "SIM505", "SIM606")
        val t0 = SystemClock.elapsedRealtime()
        while (live(g)) {
            val now = SystemClock.elapsedRealtime()
            val t = (now - t0) / 1000.0
            for (k in names.indices) {
                val radiusDeg = 0.25 + 0.18 * k
                val kt = 250f + 40f * k
                // Degrees of arc per second at that speed (1 degree of latitude is 60 nm).
                val w = (kt / 3600.0 / 60.0) / radiusDeg * (if (k % 2 == 0) 1 else -1)
                val a = t * w + k * 1.1
                val la = lat + radiusDeg * sin(a)
                val lo = lon + radiusDeg * cos(a) / cos(Math.toRadians(lat))
                // North is the change of latitude, east the change of longitude, and the loop turns the other way for odd k.
                val dir = if (k % 2 == 0) 1 else -1
                var trk = Math.toDegrees(Math.atan2(-sin(a) * dir, cos(a) * dir))
                if (trk < 0) trk += 360.0
                table.put(0xABC000 + k, now, callsign = names[k], lat = la, lon = lo,
                    altitudeFt = 8000 + 4500 * k, speedKt = kt, trackDeg = trk.toFloat(), vrateFpm = (k - 2) * 300)
            }
            frames += names.size
            onChange()
            Thread.sleep(1000)
        }
    }

    companion object {
        const val RADIUS_NM = 100
        const val POLL_MS = 5_000L
        const val RETRY_MS = 15_000L
        /** 2 mega-samples a second: a bit is 1 microsecond, two samples. */
        const val RATE = 2_000_000
        const val CHUNK = 65_536
    }
}
