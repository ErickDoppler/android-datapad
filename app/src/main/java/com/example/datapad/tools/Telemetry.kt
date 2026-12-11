package com.example.datapad.tools

import android.hardware.Sensor
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** SENSORS' settings and the scale its bars and graphs are drawn against. Pure, unit-tested. */
object Telemetry {

    /** How one sensor is shown. OFF also means it is not listened to. */
    enum class Format(val label: String) { OFF("OFF"), NUMBERS("NUMBERS"), BARS("BARS"), GRAPH("GRAPH") }

    /** UPDATE choices: how often the readings are taken and the list redrawn. */
    val RATES_MS = longArrayOf(200, 500, 1000, 2000, 5000)
    const val DEFAULT_RATE_MS = 500L

    /** Samples a graph keeps: its width in readings. */
    const val HISTORY = 120

    /**
     * The area's settings. A sensor not in [formats] shows as NUMBERS, so a new
     * area looks as SENSORS always has.
     */
    data class Config(
        val rateMs: Long = DEFAULT_RATE_MS,
        val details: Boolean = true,
        val others: Boolean = true,
        val formats: Map<Int, Format> = emptyMap(),
        /** How a sensor is shown when the tool is opened whole as a panel, where it differs from the area. */
        val panelFormats: Map<Int, Format> = emptyMap(),
    ) {
        fun format(type: Int): Format = formats[type] ?: Format.NUMBERS

        /** How a sensor is drawn: the panel's own choice, if any, unless the area has it OFF. */
        fun shown(type: Int, inPanel: Boolean): Format {
            val f = format(type)
            return if (inPanel && f != Format.OFF) panelFormats[type] ?: f else f
        }

        fun toJson(): String {
            val f = JSONObject()
            for ((type, fmt) in formats) f.put(type.toString(), fmt.name)
            val pf = JSONObject()
            for ((type, fmt) in panelFormats) pf.put(type.toString(), fmt.name)
            return JSONObject()
                .put("rateMs", rateMs)
                .put("details", details)
                .put("others", others)
                .put("formats", f)
                .put("panelFormats", pf)
                .toString()
        }

        companion object {
            /** Reads what [toJson] wrote; anything missing or unknown falls back to the default. */
            fun parse(json: String): Config = try {
                val o = JSONObject(json)
                val rate = o.optLong("rateMs", DEFAULT_RATE_MS)
                fun read(name: String): Map<Int, Format> {
                    val out = HashMap<Int, Format>()
                    o.optJSONObject(name)?.let { f ->
                        val keys = f.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val type = k.toIntOrNull() ?: continue
                            val fmt = Format.values().firstOrNull { it.name == f.optString(k) } ?: continue
                            out[type] = fmt
                        }
                    }
                    return out
                }
                val formats = read("formats")
                Config(
                    rateMs = if (rate in RATES_MS) rate else DEFAULT_RATE_MS,
                    details = o.optBoolean("details", true),
                    others = o.optBoolean("others", true),
                    formats = formats,
                    panelFormats = read("panelFormats"),
                )
            } catch (_: Exception) {
                Config()
            }
        }
    }

    /** "0.2 S", "1 S". */
    fun rateLabel(ms: Long): String = if (ms % 1000 == 0L) "${ms / 1000} S" else "0.${ms / 100} S"

    /** How many of a reading's values are drawn: three for a vector, one for a scalar. */
    fun axes(type: Int, size: Int): Int = when (type) {
        Sensor.TYPE_LIGHT, Sensor.TYPE_PRESSURE, Sensor.TYPE_PROXIMITY, Sensor.TYPE_AMBIENT_TEMPERATURE,
        Sensor.TYPE_RELATIVE_HUMIDITY, Sensor.TYPE_STEP_COUNTER, Sensor.TYPE_HEART_RATE -> 1
        else -> min(size, 3)
    }.coerceAtLeast(0)

    /** How a sensor's bars and graph are scaled. */
    enum class Scale {
        /** A vector (acceleration, field, rotation): centred on zero, so each axis's sign shows. */
        SIGNED,
        /** A quantity that starts at nothing (light, distance): from zero up. */
        ZERO,
        /** A level that never nears zero (pressure, temperature): fitted to what was seen. */
        FIT,
    }

    fun scale(type: Int, axes: Int): Scale = when {
        axes > 1 -> Scale.SIGNED
        type == Sensor.TYPE_LIGHT || type == Sensor.TYPE_PROXIMITY || type == Sensor.TYPE_RELATIVE_HUMIDITY ||
            type == Sensor.TYPE_STEP_COUNTER || type == Sensor.TYPE_HEART_RATE -> Scale.ZERO
        else -> Scale.FIT
    }

    /**
     * The [lo, hi] a bar or graph spans, from the lowest and highest value seen,
     * per [Scale]. Never narrower than [floor], so sensor noise is not blown up
     * to fill the scale.
     */
    fun span(lo: Float, hi: Float, scale: Scale, floor: Float): FloatArray {
        if (lo.isNaN() || hi.isNaN() || lo > hi) {
            return if (scale == Scale.SIGNED) floatArrayOf(-max(floor, 1f) / 2, max(floor, 1f) / 2) else floatArrayOf(0f, max(floor, 1f))
        }
        return when (scale) {
            Scale.SIGNED -> {
                val m = max(max(-lo, hi), floor / 2)
                floatArrayOf(-m, m)
            }
            Scale.ZERO -> floatArrayOf(min(lo, 0f), max(max(hi, 0f), min(lo, 0f) + floor))
            Scale.FIT -> if (hi - lo >= floor) floatArrayOf(lo, hi) else {
                val mid = (lo + hi) / 2
                floatArrayOf(mid - floor / 2, mid + floor / 2)
            }
        }
    }

    /** [span] widened by [frac] of itself at each end, so a graph's lines clear its frame. */
    fun headroom(span: FloatArray, frac: Float): FloatArray {
        val w = (span[1] - span[0]) * frac
        // A zero-based span keeps its zero on the frame.
        return floatArrayOf(if (span[0] == 0f) 0f else span[0] - w, span[1] + w)
    }

    /** Where [v] falls in [span], 0..1, clamped. */
    fun fraction(v: Float, span: FloatArray): Float {
        val w = span[1] - span[0]
        if (w <= 0f || v.isNaN()) return 0f
        return ((v - span[0]) / w).coerceIn(0f, 1f)
    }
}
