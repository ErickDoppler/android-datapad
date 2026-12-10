package com.example.datapad.adsb

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * What one extended squitter (Mode S downlink format 17 or 18, 112 bits) says.
 * Exactly one group of fields is set, according to the type code.
 */
class Squitter(
    val icao: Int,
    val typeCode: Int,
    val callsign: String? = null,
    val altitudeFt: Int? = null,
    /** CPR position fields (17 bits each) and which frame of the pair this is. */
    val cprOdd: Boolean = false,
    val cprLat: Int = -1,
    val cprLon: Int = -1,
    val speedKt: Float = Float.NaN,
    val trackDeg: Float = Float.NaN,
    val vrateFpm: Int? = null,
) {
    val hasPosition get() = cprLat >= 0
    val icaoHex: String get() = String.format("%06X", icao)
}

/** Mode S frames: the checksum, and the fields of an ADS-B message. Pure, no Android. */
object ModeS {

    private const val POLY = 0xFFF409

    /** The 24-bit CRC remainder over the first [bits] bits of [d]; zero for a good DF17 message (the parity field is included). */
    fun crc24(d: ByteArray, bits: Int = 112): Int {
        var r = 0
        for (i in 0 until bits) {
            val bit = (d[i shr 3].toInt() shr (7 - (i and 7))) and 1
            val top = (r shr 23) and 1
            r = (r shl 1) and 0xFFFFFF
            if ((top xor bit) == 1) r = r xor POLY
        }
        return r
    }

    /** "8D4840D6..." (an optional leading "*" and trailing ";" are fine) as bytes, or null if it is not 28 hex digits. */
    fun fromHex(text: String): ByteArray? {
        val t = text.trim().removePrefix("*").removeSuffix(";")
        if (t.length != 28) return null
        val out = ByteArray(14)
        for (i in 0 until 14) {
            val hi = Character.digit(t[i * 2], 16)
            val lo = Character.digit(t[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private const val CHARSET = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ#####_###############0123456789######"

    /** The fields of a 14-byte frame, or null when it is not a DF17/18 message with a good checksum. */
    fun decode(d: ByteArray): Squitter? {
        if (d.size < 14) return null
        val df = (d[0].toInt() and 0xFF) shr 3
        if (df != 17 && df != 18) return null
        if (crc24(d) != 0) return null
        val icao = ((d[1].toInt() and 0xFF) shl 16) or ((d[2].toInt() and 0xFF) shl 8) or (d[3].toInt() and 0xFF)
        val tc = (d[4].toInt() and 0xFF) shr 3
        fun b(i: Int) = d[i].toInt() and 0xFF
        return when (tc) {
            in 1..4 -> {
                val sb = StringBuilder(8)
                // Eight characters of six bits, from ME bit 8.
                var acc = 0L
                for (i in 5..10) acc = (acc shl 8) or b(i).toLong()
                for (k in 0 until 8) sb.append(CHARSET[((acc shr (42 - 6 * k)) and 0x3F).toInt()])
                Squitter(icao, tc, callsign = sb.toString().replace('#', ' ').trim().trimEnd('_').trim())
            }
            in 9..18, in 20..22 -> {
                val code = ((b(5) shl 4) or (b(6) shr 4)) and 0xFFF
                val alt = if (tc <= 18) altitude(code) else null
                Squitter(
                    icao, tc, altitudeFt = alt,
                    cprOdd = (b(6) shr 2) and 1 == 1,
                    cprLat = ((b(6) and 3) shl 15) or (b(7) shl 7) or (b(8) shr 1),
                    cprLon = ((b(8) and 1) shl 16) or (b(9) shl 8) or b(10),
                )
            }
            19 -> {
                val st = b(4) and 7
                if (st != 1 && st != 2) return Squitter(icao, tc)
                val ewSign = (b(5) shr 2) and 1
                val ew = ((b(5) and 3) shl 8) or b(6)
                val nsSign = (b(7) shr 7) and 1
                val ns = ((b(7) and 0x7F) shl 3) or (b(8) shr 5)
                if (ew == 0 || ns == 0) return Squitter(icao, tc)
                val k = if (st == 2) 4f else 1f
                val vx = (if (ewSign == 1) -(ew - 1) else ew - 1) * k
                val vy = (if (nsSign == 1) -(ns - 1) else ns - 1) * k
                var trk = Math.toDegrees(atan2(vx.toDouble(), vy.toDouble())).toFloat()
                if (trk < 0) trk += 360f
                val vrSign = (b(8) shr 3) and 1
                val vr = ((b(8) and 7) shl 6) or (b(9) shr 2)
                val vrate = if (vr == 0) null else (vr - 1) * 64 * (if (vrSign == 1) -1 else 1)
                Squitter(icao, tc, speedKt = hypot(vx, vy), trackDeg = trk, vrateFpm = vrate)
            }
            else -> Squitter(icao, tc)
        }
    }

    /** Feet from the 12-bit altitude field when the Q bit says 25 ft steps; null for the old Gillham code. */
    fun altitude(code: Int): Int? {
        if (code == 0 || (code and 0x10) == 0) return null
        val n = ((code and 0xFE0) shr 1) or (code and 0xF)
        return n * 25 - 1000
    }

    // ------------------------------------------------------------ CPR

    /** Number of longitude zones at [lat] degrees. */
    fun nl(lat: Double): Int {
        val a = abs(lat)
        if (a < 1e-9) return 59
        if (abs(a - 87.0) < 1e-9) return 2
        if (a > 87.0) return 1
        val t = 1 - (1 - cos(PI / 30.0)) / (cos(PI / 180.0 * a) * cos(PI / 180.0 * a))
        return floor(2 * PI / acos(t)).toInt()
    }

    private fun mod(a: Int, b: Int) = ((a % b) + b) % b

    /**
     * The position from an even and an odd frame (17-bit fields); [newestOdd] says which came last.
     * Null when the two straddle a latitude zone boundary.
     */
    fun cprGlobal(latE: Int, lonE: Int, latO: Int, lonO: Int, newestOdd: Boolean): Pair<Double, Double>? {
        val lat0 = latE / 131072.0
        val lat1 = latO / 131072.0
        val j = floor(59 * lat0 - 60 * lat1 + 0.5).toInt()
        var rE = 6.0 * (mod(j, 60) + lat0)
        var rO = (360.0 / 59) * (mod(j, 59) + lat1)
        if (rE >= 270) rE -= 360
        if (rO >= 270) rO -= 360
        if (nl(rE) != nl(rO)) return null
        val lat = if (newestOdd) rO else rE
        val nl = nl(lat)
        val lon0 = lonE / 131072.0
        val lon1 = lonO / 131072.0
        val m = floor(lon0 * (nl - 1) - lon1 * nl + 0.5).toInt()
        val ni = if (newestOdd) maxOf(nl - 1, 1) else maxOf(nl, 1)
        var lon = (360.0 / ni) * (mod(m, ni) + (if (newestOdd) lon1 else lon0))
        if (lon >= 180) lon -= 360
        return lat to lon
    }
}
