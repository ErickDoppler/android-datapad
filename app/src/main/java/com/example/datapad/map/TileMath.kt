package com.example.datapad.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** Web Mercator: the slippy-map tiles every raster map server speaks. Pure maths. */
object TileMath {

    const val MAX_LAT = 85.05112878

    /** Width of the whole world in pixels at integer [zoom] when a tile is [tilePx] wide. */
    fun world(zoom: Int, tilePx: Float): Double = tilePx.toDouble() * (1L shl zoom)

    /** World x of [lon], in pixels. */
    fun x(lon: Double, zoom: Int, tilePx: Float): Double = (lon + 180.0) / 360.0 * world(zoom, tilePx)

    /** World y of [lat], in pixels (0 at the top of the map). */
    fun y(lat: Double, zoom: Int, tilePx: Float): Double {
        val l = lat.coerceIn(-MAX_LAT, MAX_LAT)
        val r = Math.toRadians(l)
        return (1 - ln(tan(r) + 1 / Math.cos(r)) / PI) / 2 * world(zoom, tilePx)
    }

    fun lon(x: Double, zoom: Int, tilePx: Float): Double = x / world(zoom, tilePx) * 360.0 - 180.0

    fun lat(y: Double, zoom: Int, tilePx: Float): Double {
        val n = PI - 2 * PI * y / world(zoom, tilePx)
        return Math.toDegrees(atan(sinh(n)))
    }

    /** The tile column holding world pixel [x]. */
    fun tile(px: Double, tilePx: Float): Int = floor(px / tilePx).toInt()

    /** Great-circle distance in nautical miles. */
    fun distanceNm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dp / 2).let { it * it } + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2).let { it * it }
        return 2 * 6371.0088 * Math.asin(Math.sqrt(a)) / 1.852
    }
}
