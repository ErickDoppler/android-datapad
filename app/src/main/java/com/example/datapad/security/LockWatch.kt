package com.example.datapad.security

import android.hardware.Sensor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.datapad.power.FaceDownDetector
import com.example.datapad.sensors.SensorHub
import kotlin.math.sqrt

/**
 * Watches the chosen conditions while the datapad is on screen and unlocked,
 * and calls [fire] on the main thread when one happens. Only what is chosen is
 * switched on: the accelerometer, the GPS, the microphone. Main thread.
 */
class LockWatch(private val sensors: SensorHub, private val fire: (String) -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val open = ArrayList<AutoCloseable>()
    private var watching: SecurityConfig? = null
    private var generation = 0

    // Kept while the place stays the same, so leaving is seen even after a lock or a pause.
    private var fence: PlaceFence? = null
    private var fenceFor: List<Any>? = null

    /** Watches what [config] asks for; null stops. */
    fun watch(config: SecurityConfig?) {
        if (config == watching) return
        generation++
        open.forEach { it.close() }
        open.clear()
        watching = config
        if (config == null) return
        val gen = generation
        fun report(why: String) {
            main.post { if (gen == generation) fire(why) }
        }

        if (config.faceDown || config.shock != SecurityConfig.Shock.OFF) {
            val face = FaceDownDetector()
            val shock = ShockDetector(config.shock)
            sensors.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
                val x = e.values[0]
                val y = e.values[1]
                val z = e.values[2]
                val t = e.timestamp / 1_000_000
                if (config.faceDown && face.feed(t, x, y, z) && face.held) report("FACE DOWN")
                if (shock.feed(t, sqrt(x * x + y * y + z * z) / FaceDownDetector.G)) report("SHOCK")
            }?.let { open += it }
        }

        if (config.place != SecurityConfig.Place.OFF && config.placeSet) {
            val key = listOf(config.place, config.placeLat, config.placeLon, config.placeRadiusM)
            if (key != fenceFor) {
                fenceFor = key
                fence = PlaceFence(config.placeLat, config.placeLon, config.placeRadiusM, config.place == SecurityConfig.Place.LEAVING)
            }
            val f = fence!!
            open += sensors.gps.acquire(GPS_PERIOD_US) { fix ->
                val l = fix.location ?: return@acquire
                if (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos > FRESH_NS || !l.hasAccuracy()) return@acquire
                if (f.feed(l.latitude, l.longitude, l.accuracy)) report("PLACE")
            }
        }

        if (config.clap) {
            val claps = ClapDetector()
            sensors.spectrum.listen { buf, count, rate -> if (claps.feed(buf, count, rate)) report("CLAPS") }
                ?.let { open += it }
        }
    }

    /** A permission may have been given: start again so what was refused is tried again. */
    fun restart() {
        val config = watching
        watch(null)
        watch(config)
    }

    /** Waits for a good fix of where the device is now; [done] gets null after a minute without one. */
    fun here(done: (Pair<Double, Double>?) -> Unit) {
        var lease: AutoCloseable? = null
        var over = false
        fun finish(at: Pair<Double, Double>?) {
            if (over) return
            over = true
            lease?.close()
            done(at)
        }
        lease = sensors.gps.acquire(1_000_000) { fix ->
            val l = fix.location ?: return@acquire
            if (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos > FRESH_NS) return@acquire
            if (!l.hasAccuracy() || l.accuracy > 100f) return@acquire
            val at = l.latitude to l.longitude
            main.post { finish(at) }
        }
        main.postDelayed({ finish(null) }, 60_000)
    }

    private companion object {
        const val GPS_PERIOD_US = 5_000_000
        const val FRESH_NS = 15_000_000_000L
    }
}
