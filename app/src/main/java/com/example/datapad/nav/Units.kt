package com.example.datapad.nav

import android.content.Context

/**
 * The distance unit every tool shows. One choice covers long distances (a trip, a map) and short
 * ones (a height, a range, a GPS accuracy): metric is km and m, nautical is NM and ft (as the
 * aircraft instruments read), imperial is mi and ft. Vertical speed follows: m/s for metric, ft/min
 * for the others.
 */
enum class DistanceUnit(val label: String, val longLabel: String, val longM: Double, val shortLabel: String, val shortM: Double) {
    METRIC("KM / M", "KM", 1000.0, "M", 1.0),
    NAUTICAL("NM / FT", "NM", 1852.0, "FT", 0.3048),
    IMPERIAL("MI / FT", "MI", 1609.344, "FT", 0.3048);

    fun next() = values()[(ordinal + 1) % values().size]

    /** Metres as the unit for heights and short distances. */
    fun short(m: Double): Double = m / shortM

    /** Metres as the unit for long distances. */
    fun long(m: Double): Double = m / longM

    /** True when vertical speed reads in m/s, false for ft/min. */
    val metricVertical: Boolean get() = this == METRIC

    /** Metres per second as this unit's vertical speed: m/s, or ft/min. */
    fun vertical(ms: Double): Double = if (metricVertical) ms else ms / 0.3048 * 60.0

    val verticalLabel: String get() = if (metricVertical) "M/S" else "FT/MIN"

    companion object {
        fun of(name: String?) = values().firstOrNull { it.name == name } ?: METRIC
    }
}

/**
 * The speed and distance units, one for the whole app: change either in any tool's menu and every
 * tool that shows it follows. Kept in the app's preferences, not in the desktop, so loading a saved
 * desktop does not change how you read it. Main thread writes; any thread reads.
 */
/** How the device is held, for every gauge that needs to know which way is forward. */
enum class Held(val label: String) {
    AUTO("AUTO"), FLAT("FLAT"), UPRIGHT("UPRIGHT");

    fun next() = values()[(ordinal + 1) % values().size]
}

object Units {
    @Volatile var speed: Nav.SpeedUnit = Nav.SpeedUnit.KT
        private set

    @Volatile var distance: DistanceUnit = DistanceUnit.METRIC
        private set

    /** One switch for all gauges: lying flat (top edge is forward), held upright (the back is), or by the pose. */
    @Volatile var held: Held = Held.AUTO
        private set

    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences("units", Context.MODE_PRIVATE)
        prefs = p
        speed = Nav.SpeedUnit.values().firstOrNull { it.name == p.getString("speed", null) } ?: Nav.SpeedUnit.KT
        distance = DistanceUnit.of(p.getString("distance", null))
        held = Held.values().firstOrNull { it.name == p.getString("held", null) } ?: Held.AUTO
    }

    fun setSpeed(u: Nav.SpeedUnit) {
        speed = u
        prefs?.edit()?.putString("speed", u.name)?.apply()
    }

    fun setDistance(u: DistanceUnit) {
        distance = u
        prefs?.edit()?.putString("distance", u.name)?.apply()
    }

    fun setHeld(h: Held) {
        held = h
        prefs?.edit()?.putString("held", h.name)?.apply()
    }

    fun heldItem() = "HELD: ${held.label} > ${held.next().label}"

    /** The menu line for the speed unit: what it is and what one more tap makes it. */
    fun speedItem() = "SPEED UNIT: ${speed.label} > ${speed.next().label}"

    fun distanceItem() = "DISTANCE UNIT: ${distance.label} > ${distance.next().label}"
}
