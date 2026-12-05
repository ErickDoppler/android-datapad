package com.example.datapad.weather

import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** What the sky is doing, for the icon. */
enum class Sky { CLEAR, PARTLY, CLOUDY, FOG, DRIZZLE, RAIN, SHOWERS, SNOW, STORM, UNKNOWN }

/** Now. Metric throughout; NaN where the source does not say. */
data class WeatherNow(
    val tempC: Double,
    val feelsC: Double,
    val humidity: Double,
    val pressureHpa: Double,
    val windKmh: Double,
    val windFromDeg: Double,
    val gustKmh: Double,
    val sky: Sky,
    val text: String,
)

/** One day: [date] is yyyy-MM-dd, local to the place. */
data class WeatherDay(val date: String, val minC: Double, val maxC: Double, val precipMm: Double, val sky: Sky)

data class WeatherReport(val now: WeatherNow, val days: List<WeatherDay>, val place: String? = null)

data class Place(val name: String, val lat: Double, val lon: Double)

/**
 * The Internet weather sources the WEATHER tool can use, none needing a key
 * or an account. Each builds its URL and parses its answer into a
 * [WeatherReport]. Pure: unit-tested with recorded answers.
 *
 * Coordinates are sent rounded to two decimals (about a kilometre): enough
 * for a forecast, and no more of the user's position than that.
 */
enum class WeatherSource(val id: String, val label: String) {

    /** open-meteo.com: free, no key, worldwide models. The default. */
    OPEN_METEO("openmeteo", "OPEN-METEO") {
        override fun url(p: Place?): String? {
            p ?: return null
            return "https://api.open-meteo.com/v1/forecast?latitude=${coord(p.lat)}&longitude=${coord(p.lon)}" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code," +
                "pressure_msl,wind_speed_10m,wind_direction_10m,wind_gusts_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum" +
                "&timezone=auto&forecast_days=5&wind_speed_unit=kmh"
        }

        override fun parse(body: String): WeatherReport {
            val o = JSONObject(body)
            val c = o.getJSONObject("current")
            val code = c.optInt("weather_code", -1)
            val now = WeatherNow(
                tempC = c.num("temperature_2m"),
                feelsC = c.num("apparent_temperature"),
                humidity = c.num("relative_humidity_2m"),
                pressureHpa = c.num("pressure_msl"),
                windKmh = c.num("wind_speed_10m"),
                windFromDeg = c.num("wind_direction_10m"),
                gustKmh = c.num("wind_gusts_10m"),
                sky = wmoSky(code),
                text = wmoText(code),
            )
            val d = o.getJSONObject("daily")
            val dates = d.getJSONArray("time")
            val days = (0 until dates.length()).map { i ->
                WeatherDay(
                    dates.getString(i),
                    d.getJSONArray("temperature_2m_min").numAt(i),
                    d.getJSONArray("temperature_2m_max").numAt(i),
                    d.getJSONArray("precipitation_sum").numAt(i),
                    wmoSky(d.getJSONArray("weather_code").optInt(i, -1)),
                )
            }
            return WeatherReport(now, days)
        }
    },

    /** api.met.no, the Norwegian Meteorological Institute: free, worldwide, asks for an identifying User-Agent. */
    MET_NORWAY("metno", "MET NORWAY") {
        override fun url(p: Place?): String? {
            p ?: return null
            return "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=${coord(p.lat)}&lon=${coord(p.lon)}"
        }

        override fun parse(body: String): WeatherReport = parseMet(body, TimeZone.getDefault())
    },

    /** wttr.in: free; with no position it finds the place from the network address. */
    WTTR("wttr", "WTTR.IN") {
        override fun url(p: Place?): String =
            "https://wttr.in/" + (p?.let { "${coord(it.lat)},${coord(it.lon)}" } ?: "") + "?format=j1"

        override fun parse(body: String): WeatherReport {
            val o = JSONObject(body)
            val c = o.getJSONArray("current_condition").getJSONObject(0)
            val code = c.optString("weatherCode").toIntOrNull() ?: -1
            val desc = c.optJSONArray("weatherDesc")?.optJSONObject(0)?.optString("value")
            val now = WeatherNow(
                tempC = c.str("temp_C"),
                feelsC = c.str("FeelsLikeC"),
                humidity = c.str("humidity"),
                pressureHpa = c.str("pressure"),
                windKmh = c.str("windspeedKmph"),
                windFromDeg = c.str("winddirDegree"),
                gustKmh = Double.NaN,
                sky = wwoSky(code),
                text = desc?.trim()?.uppercase(Locale.US)?.ifEmpty { null } ?: skyText(wwoSky(code)),
            )
            val w = o.getJSONArray("weather")
            val days = (0 until w.length()).map { i ->
                val d = w.getJSONObject(i)
                val hourly = d.optJSONArray("hourly")
                var precip = 0.0
                var noon = -1
                if (hourly != null) for (k in 0 until hourly.length()) {
                    val h = hourly.getJSONObject(k)
                    precip += h.str("precipMM").takeUnless { it.isNaN() } ?: 0.0
                    if (h.optString("time") == "1200") noon = h.optString("weatherCode").toIntOrNull() ?: -1
                }
                WeatherDay(d.optString("date"), d.str("mintempC"), d.str("maxtempC"), precip, wwoSky(noon))
            }
            val area = o.optJSONArray("nearest_area")?.optJSONObject(0)
                ?.optJSONArray("areaName")?.optJSONObject(0)?.optString("value")
            return WeatherReport(now, days, area?.uppercase(Locale.US))
        }
    };

    /** The request URL for [p], or null when this source needs a position and has none. */
    abstract fun url(p: Place?): String?

    abstract fun parse(body: String): WeatherReport

    companion object {
        /** Identifies the app to services that ask for it (met.no requires one). */
        const val USER_AGENT = "AndroidDatapad/0.1 (+https://github.com/ErickDoppler/android-datapad)"

        fun byId(id: String?) = values().firstOrNull { it.id == id } ?: OPEN_METEO

        fun coord(v: Double) = String.format(Locale.US, "%.2f", v)

        /** Open-Meteo's geocoder, for a place typed by name. Used whatever the weather source. */
        fun geocodeUrl(name: String) =
            "https://geocoding-api.open-meteo.com/v1/search?count=1&language=en&format=json&name=" +
                URLEncoder.encode(name.trim(), "UTF-8")

        fun parseGeocode(body: String): Place? {
            val r = JSONObject(body).optJSONArray("results") ?: return null
            if (r.length() == 0) return null
            val o = r.getJSONObject(0)
            val name = buildString {
                append(o.optString("name"))
                o.optString("country_code").takeIf { it.isNotEmpty() }?.let { append(", ").append(it) }
            }.uppercase(Locale.US)
            return Place(name, o.getDouble("latitude"), o.getDouble("longitude"))
        }

        /** MET Norway's answer, days grouped in [tz] (the device's zone: the place's is not in the answer). */
        fun parseMet(body: String, tz: TimeZone): WeatherReport {
            val series = JSONObject(body).getJSONObject("properties").getJSONArray("timeseries")
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
            val hour = SimpleDateFormat("H", Locale.US).apply { timeZone = tz }

            class Acc(var min: Double, var max: Double, var precip: Double, var sky: Sky, var skyDist: Int, var samples: Int = 0)
            val acc = LinkedHashMap<String, Acc>()
            var now: WeatherNow? = null
            for (i in 0 until series.length()) {
                val e = series.getJSONObject(i)
                val t = iso.parse(e.getString("time")) ?: continue
                val data = e.getJSONObject("data")
                val det = data.getJSONObject("instant").getJSONObject("details")
                val n1 = data.optJSONObject("next_1_hours")
                val n6 = data.optJSONObject("next_6_hours")
                val n12 = data.optJSONObject("next_12_hours")
                val symbol = (n1 ?: n6 ?: n12)?.optJSONObject("summary")?.optString("symbol_code")
                val sky = metSky(symbol)
                val temp = det.num("air_temperature")
                if (now == null) {
                    now = WeatherNow(
                        tempC = temp,
                        feelsC = Double.NaN,
                        humidity = det.num("relative_humidity"),
                        pressureHpa = det.num("air_pressure_at_sea_level"),
                        windKmh = det.num("wind_speed") * 3.6,
                        windFromDeg = det.num("wind_from_direction"),
                        gustKmh = det.num("wind_speed_of_gust") * 3.6,
                        sky = sky,
                        text = skyText(sky),
                    )
                }
                // Hourly steps carry next_1_hours; the six-hourly tail only next_6_hours.
                val rain = n1?.optJSONObject("details")?.num("precipitation_amount")
                    ?: n6?.optJSONObject("details")?.num("precipitation_amount") ?: Double.NaN
                val key = day.format(t)
                val a = acc.getOrPut(key) { Acc(temp, temp, 0.0, sky, 99) }
                if (temp < a.min) a.min = temp
                if (temp > a.max) a.max = temp
                if (!rain.isNaN()) a.precip += rain
                a.samples++
                val dist = kotlin.math.abs(hour.format(t).toInt() - 12)
                if (dist < a.skyDist && sky != Sky.UNKNOWN) { a.sky = sky; a.skyDist = dist }
            }
            // The series ends on a lone instant past the last forecast: one sample is not a day.
            val days = acc.entries.filterIndexed { i, e -> i == 0 || e.value.samples > 1 }
                .map { (k, a) -> WeatherDay(k, a.min, a.max, a.precip, a.sky) }
            return WeatherReport(now ?: throw IllegalArgumentException("empty timeseries"), days)
        }

        /** WMO weather interpretation codes (Open-Meteo). */
        fun wmoSky(code: Int): Sky = when (code) {
            0 -> Sky.CLEAR
            1, 2 -> Sky.PARTLY
            3 -> Sky.CLOUDY
            45, 48 -> Sky.FOG
            51, 53, 55, 56, 57 -> Sky.DRIZZLE
            61, 63, 65, 66, 67 -> Sky.RAIN
            71, 73, 75, 77, 85, 86 -> Sky.SNOW
            80, 81, 82 -> Sky.SHOWERS
            95, 96, 99 -> Sky.STORM
            else -> Sky.UNKNOWN
        }

        fun wmoText(code: Int): String = when (code) {
            0 -> "CLEAR"
            1 -> "MAINLY CLEAR"
            2 -> "PARTLY CLOUDY"
            3 -> "OVERCAST"
            45 -> "FOG"
            48 -> "RIME FOG"
            51 -> "LIGHT DRIZZLE"
            53 -> "DRIZZLE"
            55 -> "DENSE DRIZZLE"
            56, 57 -> "FREEZING DRIZZLE"
            61 -> "LIGHT RAIN"
            63 -> "RAIN"
            65 -> "HEAVY RAIN"
            66, 67 -> "FREEZING RAIN"
            71 -> "LIGHT SNOW"
            73 -> "SNOW"
            75 -> "HEAVY SNOW"
            77 -> "SNOW GRAINS"
            80 -> "LIGHT SHOWERS"
            81 -> "SHOWERS"
            82 -> "VIOLENT SHOWERS"
            85, 86 -> "SNOW SHOWERS"
            95 -> "THUNDERSTORM"
            96, 99 -> "THUNDERSTORM, HAIL"
            else -> "-"
        }

        /** World Weather Online condition codes (wttr.in). */
        fun wwoSky(code: Int): Sky = when (code) {
            113 -> Sky.CLEAR
            116 -> Sky.PARTLY
            119, 122 -> Sky.CLOUDY
            143, 248, 260 -> Sky.FOG
            263, 266, 281, 284 -> Sky.DRIZZLE
            293, 296, 299, 302, 305, 308, 311, 314 -> Sky.RAIN
            176, 353, 356, 359 -> Sky.SHOWERS
            179, 182, 185, 227, 230, 317, 320, 323, 326, 329, 332, 335, 338, 350, 362, 365, 368, 371, 374, 377 -> Sky.SNOW
            200, 386, 389, 392, 395 -> Sky.STORM
            else -> Sky.UNKNOWN
        }

        /** MET Norway symbol codes: "partlycloudy_day", "lightrainshowers_night", "heavysnowandthunder"... */
        fun metSky(symbol: String?): Sky {
            val s = symbol?.substringBefore('_') ?: return Sky.UNKNOWN
            return when {
                "thunder" in s -> Sky.STORM
                "snow" in s || "sleet" in s -> Sky.SNOW
                "showers" in s -> Sky.SHOWERS
                "rain" in s -> if (s.startsWith("light")) Sky.DRIZZLE else Sky.RAIN
                s == "fog" -> Sky.FOG
                s == "cloudy" -> Sky.CLOUDY
                s == "partlycloudy" || s == "fair" -> Sky.PARTLY
                s == "clearsky" -> Sky.CLEAR
                else -> Sky.UNKNOWN
            }
        }

        fun skyText(s: Sky): String = when (s) {
            Sky.CLEAR -> "CLEAR"
            Sky.PARTLY -> "PARTLY CLOUDY"
            Sky.CLOUDY -> "CLOUDY"
            Sky.FOG -> "FOG"
            Sky.DRIZZLE -> "LIGHT RAIN"
            Sky.RAIN -> "RAIN"
            Sky.SHOWERS -> "SHOWERS"
            Sky.SNOW -> "SNOW"
            Sky.STORM -> "THUNDERSTORM"
            Sky.UNKNOWN -> "-"
        }

        private fun JSONObject.num(k: String): Double = if (has(k) && !isNull(k)) optDouble(k, Double.NaN) else Double.NaN
        private fun JSONObject.str(k: String): Double = optString(k).trim().toDoubleOrNull() ?: Double.NaN
        private fun org.json.JSONArray.numAt(i: Int): Double = if (isNull(i)) Double.NaN else optDouble(i, Double.NaN)
    }
}
