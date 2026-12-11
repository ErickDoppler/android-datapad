package com.example.datapad.flash

import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/** What the flashlight does. [id] is stored in the config; [label] is shown. */
enum class FlashMode(val id: String, val label: String) {
    PLAIN("plain", "PLAIN"),
    IRRITATING("irritating", "IRRITATING BLINK"),
    STROBE("strobe", "STROBE"),
    SOS("sos", "SOS"),
    BUSTER("buster", "CAMERA BUSTER"),
    HZ50("hz50", "50 HZ"),
    HZ60("hz60", "60 HZ");

    companion object {
        fun of(id: String?): FlashMode = values().firstOrNull { it.id == id } ?: PLAIN
    }
}

/** One stretch of light or dark. */
class FlashStep(val on: Boolean, val micros: Long)

/**
 * The timing of every blinking mode, as a stream of steps alternating on and off. Pure: the thread that
 * drives the LED asks for the next step, so the timings are unit-tested without a phone.
 */
class FlashPattern(
    private val mode: FlashMode,
    private val pulseMs: Int = DEFAULT_PULSE_MS,
    private val pauseMs: Int = DEFAULT_PAUSE_MS,
    private val random: Random = Random(),
) {
    private var on = false
    private var sos = 0
    private var elapsedUs = 0L

    /** The next step. The first is always light. */
    fun next(): FlashStep {
        on = !on
        val us = when (mode) {
            FlashMode.PLAIN -> 1_000_000L
            FlashMode.STROBE -> (if (on) pulseMs else pauseMs) * 1000L
            FlashMode.HZ50 -> 10_000L
            FlashMode.HZ60 -> 8_333L
            FlashMode.IRRITATING -> irritating()
            FlashMode.BUSTER -> buster()
            FlashMode.SOS -> sosStep()
        }
        elapsedUs += us
        return FlashStep(on, us)
    }

    private var period = 0L
    private var onUs = 0L

    /** About 8 to 14 blinks a second, the rate and the duty wandering so the eye cannot settle. */
    private fun irritating(): Long {
        if (on) {
            period = 70_000L + random.nextInt(55_000)
            onUs = (period * (0.4 + random.nextDouble() * 0.2)).toLong()
            return onUs
        }
        return (period - onUs).coerceAtLeast(1)
    }

    /**
     * Pulses at a rate that slides between 24 and 60 a second and back every few seconds, which is where
     * camera shutters live (1/30 to 1/60 s), with a random duty. A shutter never stays in step with it, so the
     * exposure keeps jumping and the camera cannot settle on one brightness.
     */
    private fun buster(): Long {
        if (on) {
            val hz = 42.0 + 18.0 * sin(2 * PI * elapsedUs / 4_000_000.0)
            period = (1_000_000.0 / hz).toLong()
            onUs = (period * (0.3 + random.nextDouble() * 0.4)).toLong()
            return onUs
        }
        return (period - onUs).coerceAtLeast(1)
    }

    /** International Morse S O S: dot = 1 unit, dash = 3, a unit of dark between marks, 3 between letters, 7 between words. */
    private fun sosStep(): Long {
        if (on) {
            val letter = sos / 3 // 0 = S, 1 = O, 2 = S
            return (if (letter == 1) 3 else 1) * UNIT_US
        }
        sos = (sos + 1) % 9
        return when {
            sos == 0 -> 7 * UNIT_US     // after the second S: the word gap
            sos % 3 == 0 -> 3 * UNIT_US // after a letter
            else -> UNIT_US
        }
    }

    companion object {
        const val DEFAULT_PULSE_MS = 100
        const val DEFAULT_PAUSE_MS = 2000
        const val UNIT_US = 200_000L

        /** The settings the menu steps through, in milliseconds. */
        val PULSES = intArrayOf(20, 50, 100, 200, 500, 1000)
        val PAUSES = intArrayOf(100, 200, 500, 1000, 2000, 3000, 5000, 10000)
    }
}
