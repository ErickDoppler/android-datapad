package com.example.datapad.adsb

/**
 * Finds Mode S frames in the magnitude of a 2 mega-sample-a-second signal: a preamble of four
 * half-microsecond pulses, then 112 bits as pulse position (a pulse in the first half of the
 * microsecond is a 1). Only frames whose checksum is good come out, which also rejects noise.
 *
 * [feed] takes unsigned 8-bit I/Q as rtl_tcp sends it. State is kept between calls, so a frame
 * split across two reads is still found.
 */
class Demod(private val onFrame: (ByteArray) -> Unit) {

    private var mag = ShortArray(0)
    private var carry = 0
    private val frame = ByteArray(14)

    /** [count] I/Q pairs in [iq] (2 bytes each). */
    fun feed(iq: ByteArray, count: Int) {
        val need = carry + count
        if (mag.size < need) mag = mag.copyOf(need + 1024)
        val m = mag
        for (k in 0 until count) {
            val i = (iq[2 * k].toInt() and 0xFF) - 128
            val q = (iq[2 * k + 1].toInt() and 0xFF) - 128
            m[carry + k] = LUT[(i + 128) * 256 + q + 128]
        }
        scan(m, need)
    }

    /** Scans [m]'s first [n] samples, keeping the tail a frame may start in. */
    internal fun scan(m: ShortArray, n: Int) {
        val last = n - SPAN
        var j = 0
        while (j < last) {
            if (preamble(m, j) && bits(m, j + 16)) {
                val sq = ModeS.crc24(frame) == 0
                if (sq) {
                    onFrame(frame.copyOf())
                    j += SPAN
                    continue
                }
            }
            j++
        }
        val keep = if (last > 0) n - j else n
        if (keep > 0 && keep <= n) System.arraycopy(m, n - keep, m, 0, keep)
        carry = keep.coerceAtLeast(0)
    }

    private fun preamble(m: ShortArray, j: Int): Boolean {
        val a = m[j].toInt(); val c = m[j + 2].toInt(); val h = m[j + 7].toInt(); val k = m[j + 9].toInt()
        // The four pulses stand above the samples between them.
        if (!(a > m[j + 1] && c > m[j + 1] && c > m[j + 3] && h > m[j + 6] && h > m[j + 8] && k > m[j + 8] && k > m[j + 10])) return false
        val high = (a + c + h + k) / 4
        if (high < MIN_LEVEL) return false
        val low = high / 2
        // The gaps are quiet, and so is the stretch before the data.
        for (i in intArrayOf(3, 4, 5, 6, 11, 12, 13, 14, 15)) if (m[j + i] >= low) return false
        return true
    }

    /** Reads 112 bits starting at [p] into [frame]; false when a bit is unreadable. */
    private fun bits(m: ShortArray, p: Int): Boolean {
        java.util.Arrays.fill(frame, 0)
        for (i in 0 until 112) {
            val x = m[p + 2 * i].toInt()
            val y = m[p + 2 * i + 1].toInt()
            if (x == y) return false
            if (x > y) frame[i shr 3] = (frame[i shr 3].toInt() or (0x80 shr (i and 7))).toByte()
        }
        return true
    }

    companion object {
        /** Preamble (16 samples) plus 112 bits of two samples. */
        const val SPAN = 16 + 224 + 4
        private const val MIN_LEVEL = 12

        /** sqrt(i*i + q*q) for centred 8-bit samples, scaled to about 0..181. */
        private val LUT = ShortArray(256 * 256).also { t ->
            for (i in 0 until 256) for (q in 0 until 256) {
                val x = (i - 128).toDouble(); val y = (q - 128).toDouble()
                t[i * 256 + q] = Math.sqrt(x * x + y * y).toInt().toShort()
            }
        }

        /** The signal a transmitter makes for [d]: sample magnitudes at 2 MS/s, [lead] quiet samples first. For tests and the simulator. */
        fun modulate(d: ByteArray, amp: Int, lead: Int): ShortArray {
            val out = ShortArray(lead + SPAN + 8)
            val p = lead
            for (i in intArrayOf(0, 2, 7, 9)) out[p + i] = amp.toShort()
            for (i in 0 until 112) {
                val one = (d[i shr 3].toInt() shr (7 - (i and 7))) and 1 == 1
                out[p + 16 + 2 * i + (if (one) 0 else 1)] = amp.toShort()
            }
            return out
        }
    }
}
