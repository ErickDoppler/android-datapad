package com.example.datapad.saver

/**
 * What the idle timer does when the wait is up. Pure: unit-tested.
 *
 * A busy datapad is left alone: the radio listening, a map or an instrument
 * showing is what the screen is for. On battery the screensaver is replaced by
 * a black screen at the lowest brightness: a moving picture costs power and
 * the wait was set to save it.
 */
object SaverGate {

    enum class Decision {
        /** Nothing to do yet: ask again shortly. */
        LATER,
        /** A black screen, no animation. */
        BLANK,
        /** The chosen screensaver. */
        SHOW,
    }

    /** Tools that put the desktop in use while they run: the GPS and ADS-B maps. */
    val MAPS = setOf("map", "adsb")

    /** The aviation and marine instruments. */
    val INSTRUMENTS = setOf("horizon", "speedo", "altimeter", "turn", "vsi", "heel", "drift", "trip", "compass")

    fun decide(plugged: Boolean, radioOn: Boolean, mapRunning: Boolean, instrumentRunning: Boolean): Decision = when {
        radioOn || mapRunning || instrumentRunning -> Decision.LATER
        !plugged -> Decision.BLANK
        else -> Decision.SHOW
    }

    /** How long to wait before asking again after [Decision.LATER]. */
    const val RECHECK_MS = 10_000L
}
