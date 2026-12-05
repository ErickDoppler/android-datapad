package com.example.datapad.tools

import com.example.datapad.text.TermBuffer
import com.example.datapad.text.TextBuffer
import com.example.datapad.usb.UsbSerial
import com.example.datapad.weather.Sky
import com.example.datapad.weather.WeatherSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SimpleToolsTest {

    // ------------------------------------------------------------ TextBuffer

    @Test
    fun textWrapsAtSpacesAndHardBreaksLongWords() {
        val b = TextBuffer("hello world abcdefghij\nx")
        val lines = b.wrap(8).map { b.text.substring(it.start, it.end) }
        assertEquals(listOf("hello ", "world ", "abcdefgh", "ij", "x"), lines)
    }

    @Test
    fun emptyTextIsOneLine() {
        val b = TextBuffer("")
        assertEquals(1, b.wrap(10).size)
        assertEquals(0 to 0, b.cursorRowCol(b.wrap(10)))
    }

    @Test
    fun cursorMovesBetweenWrappedLines() {
        val b = TextBuffer("abcdef ghijkl\nmn")
        b.moveTo(2) // "ab|cdef"
        b.vertical(7, 1)
        assertEquals(9, b.cursor) // "gh|ijkl"
        b.vertical(7, 1)
        assertEquals(16, b.cursor) // "mn|", clamped to the line
        b.vertical(7, -2)
        assertEquals(2, b.cursor)
    }

    @Test
    fun editing() {
        val b = TextBuffer("")
        b.insert("abc")
        b.left()
        b.backspace()
        assertEquals("ac", b.text)
        b.delete()
        assertEquals("a", b.text)
        b.insert("\n")
        assertEquals(1 to 0, b.cursorRowCol(b.wrap(10)))
        b.home(10); assertEquals(2, b.cursor)
    }

    // ------------------------------------------------------------ TermBuffer

    private fun TermBuffer.feedS(s: String) = feed(s.toByteArray(Charsets.ISO_8859_1))

    @Test
    fun terminalLineEndingsAndControls() {
        val t = TermBuffer()
        t.feedS("one\r\ntwo\nthree\r3\n\nab\u0008c\tx\u001B[32mgreen\u001B[0m\u0001")
        assertEquals(listOf("one", "two", "3hree", "", "ac      xgreen·"), t.lines())
    }

    @Test
    fun terminalHexAndLimit() {
        val t = TermBuffer(maxLines = 3)
        t.hex = true
        t.feed(ByteArray(20) { it.toByte() })
        assertEquals("00 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D 0E 0F", t.lines()[0])
        assertEquals("10 11 12 13", t.lines()[1])
        t.hex = false
        t.feedS("a\nb\nc\nd")
        assertEquals(3, t.lineCount)
        assertEquals("d", t.lines().last())
    }

    @Test
    fun repeatedNoteShowsOnce() {
        val t = TermBuffer()
        t.feedS("x")
        repeat(3) { t.noteOnce("-- N --") }
        t.feedS("y")
        t.noteOnce("-- N --")
        assertEquals(listOf("x", "-- N --", "y", "-- N --", ""), t.lines())
    }

    // ------------------------------------------------------------- Telemetry

    @Test
    fun telemetryConfigRoundTripsAndDefaults() {
        val c = Telemetry.Config(rateMs = 2000, details = false, others = false,
            formats = mapOf(1 to Telemetry.Format.GRAPH, 5 to Telemetry.Format.OFF))
        assertEquals(c, Telemetry.Config.parse(c.toJson()))
        assertEquals(Telemetry.Format.NUMBERS, c.format(4)) // not chosen: as SENSORS always was
        assertEquals(Telemetry.Config(), Telemetry.Config.parse("{}"))
        assertEquals(Telemetry.Config(), Telemetry.Config.parse("not json"))
        // An unknown rate or format falls back instead of failing.
        val odd = Telemetry.Config.parse("""{"rateMs":123,"formats":{"1":"PIE","x":"BARS","2":"BARS"}}""")
        assertEquals(Telemetry.DEFAULT_RATE_MS, odd.rateMs)
        assertEquals(mapOf(2 to Telemetry.Format.BARS), odd.formats)
        assertEquals("0.2 S", Telemetry.rateLabel(200))
        assertEquals("5 S", Telemetry.rateLabel(5000))
    }

    @Test
    fun telemetrySpans() {
        val signed = Telemetry.Scale.SIGNED
        val zero = Telemetry.Scale.ZERO
        val fit = Telemetry.Scale.FIT
        fun span(lo: Float, hi: Float, scale: Telemetry.Scale, floor: Float) = Telemetry.span(lo, hi, scale, floor).toList()
        assertEquals(listOf(-9.8f, 9.8f), span(-2f, 9.8f, signed, 0.1f)) // a vector: centred on zero
        assertEquals(listOf(-31f, 31f), span(-31f, -7f, signed, 0.1f)) // all axes negative: still about zero
        assertEquals(listOf(-0.5f, 0.5f), span(0.01f, 0.02f, signed, 1f)) // noise is not blown up
        assertEquals(listOf(0f, 300f), span(120f, 300f, zero, 1f)) // light: from zero
        assertEquals(listOf(0f, 1f), span(0f, 0f, zero, 1f))
        assertEquals(listOf(990f, 1010f), span(990f, 1010f, fit, 1f)) // pressure: what was seen
        assertEquals(listOf(999.5f, 1000.5f), span(1000f, 1000f, fit, 1f)) // never narrower than the floor
        assertEquals(Telemetry.Scale.SIGNED, Telemetry.scale(android.hardware.Sensor.TYPE_ACCELEROMETER, 3))
        assertEquals(Telemetry.Scale.ZERO, Telemetry.scale(android.hardware.Sensor.TYPE_LIGHT, 1))
        assertEquals(Telemetry.Scale.FIT, Telemetry.scale(android.hardware.Sensor.TYPE_PRESSURE, 1))
        assertEquals(listOf(-11f, 11f), Telemetry.headroom(floatArrayOf(-10f, 10f), 0.05f).toList())
        assertEquals(listOf(0f, 110f), Telemetry.headroom(floatArrayOf(0f, 100f), 0.1f).toList())
        assertEquals(0.5f, Telemetry.fraction(0f, floatArrayOf(-1f, 1f)), 1e-6f)
        assertEquals(1f, Telemetry.fraction(5f, floatArrayOf(-1f, 1f)), 1e-6f)
    }

    // ------------------------------------------------------------- RadioMath

    @Test
    fun wifiChannelsAndSecurity() {
        assertEquals(1, RadioMath.channel(2412))
        assertEquals(13, RadioMath.channel(2472))
        assertEquals(14, RadioMath.channel(2484))
        assertEquals(36, RadioMath.channel(5180))
        assertEquals(165, RadioMath.channel(5825))
        assertEquals(1, RadioMath.channel(5955))
        assertEquals("WPA2", RadioMath.security("[WPA2-PSK-CCMP][ESS]"))
        assertEquals("WPA3", RadioMath.security("[RSN-SAE-CCMP][ESS]"))
        assertEquals("WPA2-E", RadioMath.security("[WPA2-EAP-CCMP][ESS]"))
        assertEquals("OPEN", RadioMath.security("[ESS]"))
        assertEquals(4, RadioMath.bars(-50))
        assertEquals(0, RadioMath.bars(-95))
    }

    // ------------------------------------------------------------ USB serial

    @Test
    fun ftdiDivisorsMatchTheDatasheetValues() {
        assertEquals(0x4138 to 0, UsbSerial.ftdiDivisor(9600))
        assertEquals(0x001A to 0, UsbSerial.ftdiDivisor(115200))
        assertEquals(0x0000 to 0, UsbSerial.ftdiDivisor(3_000_000))
    }

    @Test
    fun ch34xDivisors() {
        assertEquals(0xB282 to 0x0C, UsbSerial.ch34xDivisor(9600))
        assertEquals(0xF387 to 0x00, UsbSerial.ch34xDivisor(921600))
        // Every offered speed has a divisor.
        for (b in SerialTool.SPEEDS) UsbSerial.ch34xDivisor(b)
    }

    @Test
    fun lineCodingIsLittleEndian8N1() {
        assertArrayEquals(byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0, 0, 8), UsbSerial.lineCoding(115200))
    }

    // ----------------------------------------------------------------- DTMF

    @Test
    fun dtmfFrequencies() {
        assertEquals(697 to 1209, KeypadTool.freqs('1'))
        assertEquals(941 to 1336, KeypadTool.freqs('0'))
        assertEquals(941 to 1633, KeypadTool.freqs('D'))
        assertNull(KeypadTool.freqs('E'))
    }

    // -------------------------------------------------------------- weather

    @Test
    fun openMeteo() {
        val body = """{"current":{"time":"2026-12-05T12:00","temperature_2m":4.2,"relative_humidity_2m":81,
            "apparent_temperature":1.0,"weather_code":61,"pressure_msl":1012.3,"wind_speed_10m":14.0,
            "wind_direction_10m":225,"wind_gusts_10m":30.2},
            "daily":{"time":["2026-12-05","2026-12-06"],"weather_code":[61,3],"temperature_2m_max":[6.1,7.0],
            "temperature_2m_min":[1.2,null],"precipitation_sum":[3.4,0.0]}}"""
        val r = WeatherSource.OPEN_METEO.parse(body)
        assertEquals(4.2, r.now.tempC, 1e-9)
        assertEquals(Sky.RAIN, r.now.sky)
        assertEquals("LIGHT RAIN", r.now.text)
        assertEquals(2, r.days.size)
        assertEquals(Sky.CLOUDY, r.days[1].sky)
        assertTrue(r.days[1].minC.isNaN())
        assertTrue(WeatherSource.OPEN_METEO.url(null) == null)
        assertTrue(WeatherSource.OPEN_METEO.url(com.example.datapad.weather.Place("X", 52.52437, 13.41053))!!.contains("latitude=52.52&longitude=13.41"))
    }

    @Test
    fun metNorway() {
        val body = """{"properties":{"timeseries":[
            {"time":"2026-12-05T11:00:00Z","data":{"instant":{"details":{"air_pressure_at_sea_level":1010.0,
              "air_temperature":3.0,"relative_humidity":90.0,"wind_from_direction":270.0,"wind_speed":5.0}},
              "next_1_hours":{"summary":{"symbol_code":"lightrainshowers_day"},"details":{"precipitation_amount":0.5}}}},
            {"time":"2026-12-05T12:00:00Z","data":{"instant":{"details":{"air_temperature":5.0}},
              "next_1_hours":{"summary":{"symbol_code":"cloudy"},"details":{"precipitation_amount":0.2}}}},
            {"time":"2026-12-06T12:00:00Z","data":{"instant":{"details":{"air_temperature":-1.0}},
              "next_6_hours":{"summary":{"symbol_code":"heavysnow"},"details":{"precipitation_amount":4.0}}}},
            {"time":"2026-12-06T18:00:00Z","data":{"instant":{"details":{"air_temperature":-2.0}},
              "next_12_hours":{"summary":{"symbol_code":"snow"}}}},
            {"time":"2026-12-07T06:00:00Z","data":{"instant":{"details":{"air_temperature":0.0}}}}]}}"""
        val r = WeatherSource.parseMet(body, TimeZone.getTimeZone("UTC"))
        assertEquals(3.0, r.now.tempC, 1e-9)
        assertEquals(18.0, r.now.windKmh, 1e-9)
        assertEquals(Sky.SHOWERS, r.now.sky)
        assertEquals(2, r.days.size)
        assertEquals(3.0, r.days[0].minC, 1e-9)
        assertEquals(5.0, r.days[0].maxC, 1e-9)
        assertEquals(0.7, r.days[0].precipMm, 1e-9)
        assertEquals(Sky.CLOUDY, r.days[0].sky) // the step nearest noon
        assertEquals(Sky.SNOW, r.days[1].sky)
        assertEquals(-2.0, r.days[1].minC, 1e-9) // a next_12_hours step still counts
        // and the lone 2026-12-07 instant that ends the series is no day: the size stays 2
    }

    @Test
    fun wttr() {
        val body = """{"current_condition":[{"temp_C":"7","FeelsLikeC":"5","humidity":"70","pressure":"1020",
            "windspeedKmph":"11","winddirDegree":"90","weatherCode":"116","weatherDesc":[{"value":"Partly cloudy"}]}],
            "nearest_area":[{"areaName":[{"value":"Tallinn"}]}],
            "weather":[{"date":"2026-12-05","maxtempC":"8","mintempC":"2","hourly":[
              {"time":"0","weatherCode":"113","precipMM":"0.0"},{"time":"1200","weatherCode":"296","precipMM":"1.5"}]}]}"""
        val r = WeatherSource.WTTR.parse(body)
        assertEquals(7.0, r.now.tempC, 1e-9)
        assertEquals("PARTLY CLOUDY", r.now.text)
        assertEquals("TALLINN", r.place)
        assertEquals(Sky.RAIN, r.days[0].sky)
        assertEquals(1.5, r.days[0].precipMm, 1e-9)
        assertEquals("https://wttr.in/?format=j1", WeatherSource.WTTR.url(null))
    }

    @Test
    fun geocode() {
        val p = WeatherSource.parseGeocode("""{"results":[{"name":"Tallinn","latitude":59.437,"longitude":24.7535,"country_code":"EE"}]}""")!!
        assertEquals("TALLINN, EE", p.name)
        assertEquals(59.437, p.lat, 1e-9)
        assertNull(WeatherSource.parseGeocode("""{"generationtime_ms":0.5}"""))
        assertTrue(WeatherSource.geocodeUrl("New York").endsWith("name=New+York"))
    }
}
