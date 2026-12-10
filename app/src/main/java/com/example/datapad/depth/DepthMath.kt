package com.example.datapad.depth

import java.util.Locale

/**
 * Arithmetic for DEPTH16 frames (a time-of-flight camera): 13 bits of millimetres, 3 bits of
 * confidence in each 16-bit sample. Ported from android-depth-cam's colouriser. Pure, unit-tested.
 */
object DepthMath {

    fun mm(raw: Int): Int = raw and 0x1FFF

    /** 0..7 as the sensor reports it: 0 is full confidence, 1 none, then 2..7 are one seventh up to six sevenths... */
    fun confidenceCode(raw: Int): Int = (raw shr 13) and 7

    /** Whether a sample is a reading worth trusting: full confidence, or at least about half. */
    fun trusted(raw: Int): Boolean {
        val c = confidenceCode(raw)
        return mm(raw) > 0 && (c == 0 || c >= 5)
    }

    /**
     * The median distance, in millimetres, of the trusted samples in the square of side 2*[half]+1 about
     * ([cx], [cy]) in a frame [w] by [h] whose rows are [stride] shorts apart. 0 when under a quarter of
     * the window holds a reading (a mirror, a black or distant surface, the sun).
     */
    fun median(data: ShortArray, w: Int, h: Int, stride: Int, cx: Int, cy: Int, half: Int): Int {
        val vals = IntArray((2 * half + 1) * (2 * half + 1))
        var n = 0
        for (y in (cy - half).coerceAtLeast(0)..(cy + half).coerceAtMost(h - 1)) {
            for (x in (cx - half).coerceAtLeast(0)..(cx + half).coerceAtMost(w - 1)) {
                val raw = data[y * stride + x].toInt() and 0xFFFF
                if (trusted(raw)) vals[n++] = mm(raw)
            }
        }
        if (n * 4 < vals.size) return 0
        java.util.Arrays.sort(vals, 0, n)
        return vals[n / 2]
    }

    /**
     * Where a point of the displayed image ([u], [v] in 0..1 from its top left) lies in the raw frame, when the
     * display shows the frame turned [turn] degrees clockwise: returns (x, y) in 0..1 of the raw frame.
     */
    fun toRaw(turn: Int, u: Float, v: Float): Pair<Float, Float> = when (((turn % 360) + 360) % 360) {
        90 -> v to 1f - u
        180 -> 1f - u to 1f - v
        270 -> 1f - v to u
        else -> u to v
    }

    /** "1.23 M" under ten metres, "12.3 M" above; feet likewise. 0 or less is "---". */
    fun format(mm: Float, feet: Boolean): String {
        if (mm <= 0f) return "---"
        val v = if (feet) mm / 304.8f else mm / 1000f
        val unit = if (feet) "FT" else "M"
        return String.format(Locale.US, if (v < 10f) "%.2f %s" else "%.1f %s", v, unit)
    }
}
