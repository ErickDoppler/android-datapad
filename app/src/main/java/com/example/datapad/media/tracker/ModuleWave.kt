package com.example.datapad.media.tracker

/**
 * A module seen as a WAV file that is made while it is read, so Android's own
 * player can play, seek and time it like any other. Frames are mixed in order;
 * the last few blocks are kept for a reader that steps back a little, and a
 * jump further back starts the song again and runs it forward without mixing.
 * Pure, tested.
 */
class ModuleWave(private val module: Module, private val rate: Int = 44100) {

    /** The song's length, found by running it through without making sound. */
    val frames: Int = Engine(module, rate).let { e ->
        var total = 0
        val most = rate * MOST_SECONDS
        while (!e.ended && total < most) total += e.render(null, rate).also { if (it == 0) return@let total }
        minOf(total, most)
    }

    val durationMs: Long get() = frames * 1000L / rate

    val size: Long get() = HEADER + frames * 4L

    private var engine = Engine(module, rate)
    private var mixed = 0

    private class Block(var first: Int = -1, val data: ByteArray = ByteArray(BLOCK * 4))

    private val blocks = Array(KEPT) { Block() }
    private val shorts = ShortArray(BLOCK * 2)

    private val header: ByteArray = ByteArray(HEADER).also { h ->
        fun text(at: Int, s: String) = s.forEachIndexed { i, ch -> h[at + i] = ch.code.toByte() }
        fun int(at: Int, v: Int, n: Int = 4) = repeat(n) { h[at + it] = (v shr (8 * it)).toByte() }
        text(0, "RIFF")
        int(4, HEADER - 8 + frames * 4)
        text(8, "WAVEfmt ")
        int(16, 16)
        int(20, 1, 2) // PCM
        int(22, 2, 2) // stereo
        int(24, rate)
        int(28, rate * 4)
        int(32, 4, 2)
        int(34, 16, 2)
        text(36, "data")
        int(40, frames * 4)
    }

    private fun block(index: Int): ByteArray {
        val first = index * BLOCK
        val slot = blocks[index % KEPT]
        if (slot.first == first) return slot.data
        if (first < mixed) {
            engine = Engine(module, rate)
            mixed = 0
        }
        while (mixed < first) {
            val n = engine.render(null, minOf(BLOCK, first - mixed))
            if (n == 0) break
            mixed += n
        }
        val got = engine.render(shorts, BLOCK)
        mixed = first + BLOCK
        for (i in 0 until BLOCK * 2) {
            val v = if (i < got * 2) shorts[i].toInt() else 0
            slot.data[i * 2] = v.toByte()
            slot.data[i * 2 + 1] = (v shr 8).toByte()
        }
        slot.first = first
        return slot.data
    }

    /** Up to [length] bytes from [at] into [into]; -1 past the end. */
    @Synchronized
    fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (at >= size) return -1
        var done = 0
        val want = minOf(length.toLong(), size - at).toInt()
        while (done < want) {
            val pos = at + done
            if (pos < HEADER) {
                val n = minOf(want - done, (HEADER - pos).toInt())
                System.arraycopy(header, pos.toInt(), into, offset + done, n)
                done += n
            } else {
                val body = pos - HEADER
                val index = (body / (BLOCK * 4)).toInt()
                val inside = (body % (BLOCK * 4)).toInt()
                val n = minOf(want - done, BLOCK * 4 - inside)
                System.arraycopy(block(index), inside, into, offset + done, n)
                done += n
            }
        }
        return done
    }

    private companion object {
        const val HEADER = 44
        const val BLOCK = 4096
        const val KEPT = 64
        /** A song that never ends is cut off here. */
        const val MOST_SECONDS = 20 * 60
    }
}
