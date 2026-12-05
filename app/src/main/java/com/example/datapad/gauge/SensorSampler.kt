package com.example.datapad.gauge

import android.hardware.Sensor
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.datapad.sensors.SensorHub

/**
 * The "timer" way to read a slow sensor: every [everyMs] open it, take a
 * reading (the first event dropped, the next three averaged; ~0.8 s), close
 * it. Between readings the sensor is off, which is what a
 * barometer or hygrometer shown as a number every few seconds should cost.
 *
 * Goes through [SensorHub], so if another area holds the sensor open the
 * reading just rides along. Main thread; [onSample] runs on main.
 */
class SensorSampler(
    private val hub: SensorHub,
    val type: Int,
    private val everyMs: Long,
    /** Called once when the sensor exists but says nothing: ~1 min on change, or 3 empty openings. */
    private val onSilent: () -> Unit = {},
    private val onSample: (FloatArray) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var lease: AutoCloseable? = null
    private var running = false
    private var generation = 0

    /** Consecutive openings that produced nothing within [TAKE_TIMEOUT_MS]. */
    var misses = 0
        private set

    val present: Boolean get() = hub.has(type)

    /**
     * An on-change sensor (humidity, ambient temperature on most phones) may say
     * nothing for minutes after it is switched on, and costs nothing while the
     * value holds still, so it stays registered and each tick hands over the
     * latest value instead.
     */
    private val onChange = hub.reportingMode(type) == Sensor.REPORTING_MODE_ON_CHANGE

    @Volatile
    private var latest: FloatArray? = null

    fun start() {
        if (running) return
        running = true
        if (onChange) {
            lease = hub.acquire(type, SensorHub.RATE_SLOW_US) { e ->
                val first = latest == null
                val v = e.values.copyOf()
                latest = v
                if (first) main.post {
                    main.removeCallbacks(silent)
                    if (running) onSample(v)
                }
            }
        }
        main.post(tick)
        if (onChange) main.postDelayed(silent, SILENT_MS)
    }

    private val silent = Runnable { if (running && latest == null) onSilent() }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        main.removeCallbacks(silent)
        release()
        latest = null
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (onChange) latest?.let(onSample) else take()
            main.postDelayed(this, everyMs)
        }
    }

    private val giveUp = Runnable {
        release()
        missed()
    }

    private fun missed() {
        if (++misses == 3 && running) onSilent()
    }

    private fun take() {
        if (lease != null) return
        val g = ++generation
        val got = ArrayList<FloatArray>() // filled on the sensor thread, guarded by itself
        lease = hub.acquire(type, SensorHub.RATE_SLOW_US) { e ->
            val n = synchronized(got) {
                got += e.values.copyOf()
                got.size
            }
            if (n == SKIP + AVERAGE) {
                main.post { finish(g, got) }
            } else if (n == 1) {
                // On-change sensors may send just one event: settle for what came.
                main.postDelayed({ finish(g, got) }, SETTLE_MS)
            }
        }
        if (lease == null) missed() else main.postDelayed(giveUp, TAKE_TIMEOUT_MS)
    }

    /** Average what came after the first [SKIP] events (a freshly woken sensor reports stale or unsettled values). */
    private fun finish(g: Int, got: List<FloatArray>) {
        if (g != generation || lease == null) return
        val v = synchronized(got) {
            val use = if (got.size > SKIP) got.subList(SKIP, got.size) else got.takeLast(1)
            FloatArray(use[0].size) { i -> use.sumOf { it[i].toDouble() }.toFloat() / use.size }
        }
        Log.d(TAG, "sensor $type: ${v[0]} from ${got.size} event(s)")
        release()
        misses = 0
        if (running) onSample(v)
    }

    private fun release() {
        main.removeCallbacks(giveUp)
        lease?.close()
        lease = null
        generation++
    }

    private companion object {
        const val TAG = "SensorSampler"
        const val TAKE_TIMEOUT_MS = 3_000L
        const val SETTLE_MS = 1_500L
        const val SILENT_MS = 60_000L
        const val SKIP = 1
        const val AVERAGE = 3
    }
}
