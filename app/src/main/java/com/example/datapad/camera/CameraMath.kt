package com.example.datapad.camera

import java.nio.ByteBuffer

/** The arithmetic behind the camera tool, kept free of Android so it is tested on the desktop. */
object CameraMath {

    /**
     * Turns a camera's YUV_420_888 picture into ARGB pixels (full-range BT.601, as
     * cameras produce). The planes may be padded (row stride) and the chroma
     * planes may be interleaved (pixel stride 2), so both strides are taken as given.
     * Writes [w] x [h] pixels into [out].
     */
    fun yuvToArgb(
        y: ByteBuffer, yRow: Int,
        u: ByteBuffer, v: ByteBuffer, uvRow: Int, uvPixel: Int,
        w: Int, h: Int, out: IntArray,
    ) {
        var o = 0
        for (j in 0 until h) {
            val yBase = j * yRow
            val cBase = (j shr 1) * uvRow
            for (i in 0 until w) {
                val yy = y.get(yBase + i).toInt() and 0xFF
                val ci = cBase + (i shr 1) * uvPixel
                val uu = (u.get(ci).toInt() and 0xFF) - 128
                val vv = (v.get(ci).toInt() and 0xFF) - 128
                // 1.402, 0.344136, 0.714136 and 1.772 in 16-bit fixed point.
                val r = yy + ((91881 * vv) shr 16)
                val g = yy - ((22554 * uu + 46802 * vv) shr 16)
                val b = yy + ((116130 * uu) shr 16)
                out[o++] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
            }
        }
    }

    private fun clamp(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v

    /**
     * How far, clockwise, a frame from a sensor turned [sensorOrientation] degrees must be
     * turned to stand upright on a display turned [displayDegrees]. Front cameras
     * run the other way round. This is also the JPEG orientation of a still.
     */
    fun rotationFor(sensorOrientation: Int, displayDegrees: Int, front: Boolean): Int =
        if (front) (sensorOrientation + displayDegrees) % 360
        else (sensorOrientation - displayDegrees + 360) % 360

    /** `Surface.ROTATION_0..3` as degrees. */
    fun degrees(surfaceRotation: Int): Int = (surfaceRotation and 3) * 90

    /** Of the [sizes] given as (width, height), the one with the most pixels no wider than [maxWidth]. */
    fun pickPreview(sizes: List<Pair<Int, Int>>, maxWidth: Int, wantAspect: Float): Pair<Int, Int>? {
        val ok = sizes.filter { it.first <= maxWidth }
        if (ok.isEmpty()) return sizes.minByOrNull { it.first * it.second }
        // Prefer sizes of the wanted shape (4:3 against 16:9 matters little for a preview), then the biggest.
        val close = ok.filter { Math.abs(it.first.toFloat() / it.second - wantAspect) < 0.05f }
        return (close.ifEmpty { ok }).maxByOrNull { it.first * it.second }
    }

    /** The biggest still of the same shape as the preview, or the biggest of all if none is. */
    fun pickStill(sizes: List<Pair<Int, Int>>, aspect: Float, maxPixels: Int): Pair<Int, Int>? {
        val within = sizes.filter { it.first.toLong() * it.second <= maxPixels }.ifEmpty { sizes }
        val same = within.filter { Math.abs(it.first.toFloat() / it.second - aspect) < 0.02f }
        return (same.ifEmpty { within }).maxByOrNull { it.first.toLong() * it.second }
    }
}
