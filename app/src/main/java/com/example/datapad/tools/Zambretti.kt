package com.example.datapad.tools

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The Zambretti forecaster (Negretti & Zambra, 1915): a forecast for the
 * next 12 hours or so from sea-level pressure and whether it is falling,
 * steady or rising over three hours. Good for temperate latitudes; a guide,
 * not a weather service. Wind direction and season, which the original
 * also used, are left out: a phone knows neither.
 *
 * Pure, unit-tested.
 */
object Zambretti {

    enum class Trend { FALLING, STEADY, RISING }

    /** Roughly what the sky will do, for the icon. */
    enum class Sky { FINE, FAIR, CHANGEABLE, RAIN, STORM }

    class Forecast(val z: Int, val trend: Trend, val text: String, val sky: Sky)

    /** Change over three hours that counts as falling or rising, hPa. */
    const val TREND_HPA = 1.6f

    fun trendOf(hPaPer3h: Float): Trend = when {
        hPaPer3h <= -TREND_HPA -> Trend.FALLING
        hPaPer3h >= TREND_HPA -> Trend.RISING
        else -> Trend.STEADY
    }

    /** Station pressure to sea level, in the standard atmosphere. */
    fun seaLevel(stationHPa: Float, altitudeM: Float): Float =
        (stationHPa / (1.0 - altitudeM / 44330.0).pow(5.255)).toFloat()

    fun forecast(seaLevelHPa: Float, hPaPer3h: Float): Forecast {
        val p = seaLevelHPa
        val t = trendOf(hPaPer3h)
        val z = when (t) {
            Trend.FALLING -> (127 - 0.12f * p).roundToInt().coerceIn(1, 9)
            Trend.STEADY -> (144 - 0.13f * p).roundToInt().coerceIn(10, 19)
            Trend.RISING -> (185 - 0.16f * p).roundToInt().coerceIn(20, 32)
        }
        val (text, sky) = TABLE[z - 1]
        return Forecast(z, t, text, sky)
    }

    private val TABLE = listOf(
        // Falling
        "SETTLED FINE" to Sky.FINE,
        "FINE WEATHER" to Sky.FINE,
        "FINE, BECOMING LESS SETTLED" to Sky.FAIR,
        "FAIRLY FINE, SHOWERY LATER" to Sky.CHANGEABLE,
        "SHOWERY, BECOMING MORE UNSETTLED" to Sky.RAIN,
        "UNSETTLED, RAIN LATER" to Sky.RAIN,
        "RAIN AT TIMES, WORSE LATER" to Sky.RAIN,
        "RAIN AT TIMES, BECOMING VERY UNSETTLED" to Sky.STORM,
        "VERY UNSETTLED, RAIN" to Sky.STORM,
        // Steady
        "SETTLED FINE" to Sky.FINE,
        "FINE WEATHER" to Sky.FINE,
        "FINE, POSSIBLY SHOWERS" to Sky.FAIR,
        "FAIRLY FINE, SHOWERS LIKELY" to Sky.CHANGEABLE,
        "SHOWERY, BRIGHT INTERVALS" to Sky.CHANGEABLE,
        "CHANGEABLE, SOME RAIN" to Sky.RAIN,
        "UNSETTLED, RAIN AT TIMES" to Sky.RAIN,
        "RAIN AT FREQUENT INTERVALS" to Sky.RAIN,
        "VERY UNSETTLED, RAIN" to Sky.STORM,
        "STORMY, MUCH RAIN" to Sky.STORM,
        // Rising
        "SETTLED FINE" to Sky.FINE,
        "FINE WEATHER" to Sky.FINE,
        "BECOMING FINE" to Sky.FINE,
        "FAIRLY FINE, IMPROVING" to Sky.FAIR,
        "FAIRLY FINE, POSSIBLY SHOWERS EARLY" to Sky.FAIR,
        "SHOWERY EARLY, IMPROVING" to Sky.CHANGEABLE,
        "CHANGEABLE, MENDING" to Sky.CHANGEABLE,
        "RATHER UNSETTLED, CLEARING LATER" to Sky.CHANGEABLE,
        "UNSETTLED, PROBABLY IMPROVING" to Sky.RAIN,
        "UNSETTLED, SHORT FINE INTERVALS" to Sky.RAIN,
        "VERY UNSETTLED, FINER AT TIMES" to Sky.STORM,
        "STORMY, POSSIBLY IMPROVING" to Sky.STORM,
        "STORMY, MUCH RAIN" to Sky.STORM,
    )
}
