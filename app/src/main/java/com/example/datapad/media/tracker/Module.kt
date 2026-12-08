package com.example.datapad.media.tracker

/**
 * A tracker module, whatever format it came in. The loaders translate notes,
 * effects and instruments into these terms, so one engine plays them all.
 * Pure, tested.
 */
class Module(
    val title: String,
    val format: Format,
    val channels: Int,
    /** Pattern numbers in playing order; [SKIP] is passed over and [END] stops. */
    val orders: IntArray,
    val patterns: List<Pattern>,
    val samples: List<Sample>,
    /** Empty when notes name samples directly. */
    val instruments: List<Instrument>,
    val speed: Int,
    val tempo: Int,
    /** 0..128. */
    val globalVolume: Int,
    /** Pitch slides in equal fractions of an octave, not in Amiga periods. */
    val linear: Boolean,
    /** Where each channel starts: 0 left .. 255 right. */
    val pan: IntArray,
    val channelVolume: IntArray = IntArray(channels) { 64 },
    val restart: Int = 0,
) {
    enum class Format { MOD, S3M, XM, IT }

    companion object {
        const val SKIP = 254
        const val END = 255

        /** Reads a module of any of the four kinds; throws [BadModule] for anything else. */
        fun load(bytes: ByteArray): Module {
            val r = Reader(bytes)
            return try {
                when {
                    r.text(0, 17) == "Extended Module: " -> loadXm(r)
                    r.text(0, 4) == "IMPM" -> loadIt(r)
                    r.text(44, 4) == "SCRM" -> loadS3m(r)
                    modChannels(r.text(1080, 4)) > 0 -> loadMod(r)
                    else -> throw BadModule("NOT A TRACKER MODULE")
                }
            } catch (e: BadModule) {
                throw e
            } catch (e: OutOfMemoryError) {
                throw BadModule("TOO BIG FOR MEMORY")
            } catch (e: RuntimeException) {
                throw BadModule("DAMAGED MODULE")
            }
        }

        val EXTENSIONS = setOf("mod", "s3m", "xm", "it")
    }
}

class BadModule(message: String) : java.io.IOException(message)

/** Rows x channels cells, flat. */
class Pattern(val rows: Int, channels: Int) {
    val cells: Array<Cell> = Array(rows * channels) { Cell.EMPTY }
}

/** One line of one channel. [fx2] holds what a volume column asks for beyond a plain volume. */
data class Cell(
    val note: Int = NO_NOTE,
    val instrument: Int = 0,
    val volume: Int = -1,
    val fx: Fx = Fx.NONE,
    val param: Int = 0,
    val fx2: Fx = Fx.NONE,
    val param2: Int = 0,
) {
    companion object {
        const val NO_NOTE = -1
        /** Notes are 0..119; 60 is middle C, which plays a sample at its own rate. */
        const val OFF = 253
        const val CUT = 254
        const val FADE = 255
        val EMPTY = Cell()
    }
}

/** The effects, one meaning each; sub-commands (E.., S..) have their own. */
enum class Fx {
    NONE, ARPEGGIO, PORTA_UP, PORTA_DOWN, TONE_PORTA, VIBRATO, TONE_VOLSLIDE, VIBRATO_VOLSLIDE, TREMOLO,
    SET_PAN, OFFSET, VOLUME_SLIDE, JUMP, SET_VOLUME, BREAK, SPEED, TEMPO, GLOBAL_VOLUME, GLOBAL_SLIDE,
    KEY_OFF, PAN_SLIDE, RETRIG, TREMOR, FINE_VIBRATO, CHANNEL_VOLUME, CHANNEL_SLIDE, ENVELOPE_POSITION,
    FINE_UP, FINE_DOWN, EXTRA_FINE_UP, EXTRA_FINE_DOWN, FINE_VOLUME_UP, FINE_VOLUME_DOWN,
    VIBRATO_WAVE, TREMOLO_WAVE, LOOP, CUT, DELAY, PATTERN_DELAY, HIGH_OFFSET,
}

class Sample(
    /** Mono, -1..1. */
    val data: FloatArray,
    val loopStart: Int = 0,
    val loopEnd: Int = 0,
    val loop: Loop = Loop.NONE,
    /** IT's loop that holds only while the key does. */
    val sustainStart: Int = 0,
    val sustainEnd: Int = 0,
    val sustain: Loop = Loop.NONE,
    /** 0..64. */
    val volume: Int = 64,
    val gain: Int = 64,
    /** 0..255, or -1 to leave the channel's. */
    val pan: Int = -1,
    /** The rate that sounds middle C. */
    val rate: Double = 8363.0,
    val vibratoType: Int = 0,
    val vibratoSweep: Int = 0,
    val vibratoDepth: Int = 0,
    val vibratoRate: Int = 0,
) {
    enum class Loop { NONE, FORWARD, PINGPONG }
}

/** Points of (tick, value), straight lines between. */
class Envelope(
    val ticks: IntArray,
    val values: IntArray,
    val loopStart: Int = -1,
    val loopEnd: Int = -1,
    val sustainStart: Int = -1,
    val sustainEnd: Int = -1,
    /** IT can carry the position on to the next note. */
    val carry: Boolean = false,
) {
    fun at(tick: Int): Float {
        if (ticks.isEmpty()) return 0f
        if (tick >= ticks.last()) return values.last().toFloat()
        var i = 0
        while (i + 1 < ticks.size && ticks[i + 1] <= tick) i++
        val span = ticks[i + 1] - ticks[i]
        return if (span <= 0) values[i].toFloat()
        else values[i] + (values[i + 1] - values[i]) * (tick - ticks[i]).toFloat() / span
    }

    /** The position after [tick], going round the sustain loop while [held] and the loop at any time. */
    fun next(tick: Int, held: Boolean): Int {
        if (held && sustainStart in ticks.indices && sustainEnd in ticks.indices) {
            if (tick >= ticks[sustainEnd]) return ticks[sustainStart]
        } else if (loopStart in ticks.indices && loopEnd in ticks.indices) {
            if (tick >= ticks[loopEnd]) return ticks[loopStart]
        }
        return if (tick >= ticks.last()) tick else tick + 1
    }

    /** Run out: the last point passed with no loop to keep it going. */
    fun ended(tick: Int, held: Boolean): Boolean =
        loopStart < 0 && !(held && sustainStart >= 0) && tick >= (ticks.lastOrNull() ?: 0)
}

class Instrument(
    /** For each note: which sample (0-based, -1 none) and which note it is played at. */
    val sampleOf: IntArray,
    val noteOf: IntArray = IntArray(120) { it },
    val volume: Envelope? = null,
    val panning: Envelope? = null,
    val pitch: Envelope? = null,
    /** What the fade loses each tick once begun, of 1. */
    val fade: Float = 0f,
    val gain: Int = 128,
    val pan: Int = -1,
    /** What happens to a note still sounding when the next one starts. */
    val newNote: NewNote = NewNote.CUT,
) {
    enum class NewNote { CUT, CONTINUE, OFF, FADE }
}

/** Reads numbers from anywhere in the file; past the end is silence, not a crash. */
class Reader(val bytes: ByteArray) {
    val size get() = bytes.size
    fun u8(at: Int): Int = if (at >= 0 && at < bytes.size) bytes[at].toInt() and 0xFF else 0
    fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)
    fun be16(at: Int) = (u8(at) shl 8) or u8(at + 1)

    fun text(at: Int, length: Int): String {
        val sb = StringBuilder()
        for (i in 0 until length) {
            val c = u8(at + i)
            if (c == 0) break
            sb.append(if (c < 32) ' ' else c.toChar())
        }
        return sb.toString()
    }

    /** [frames] of PCM at [at], as floats. [channels] 2 averages the two blocks. */
    fun pcm(at: Int, frames: Int, bits16: Boolean, signed: Boolean, channels: Int = 1, delta: Boolean = false): FloatArray {
        val width = if (bits16) 2 else 1
        val have = ((size - at) / width).coerceAtLeast(0)
        val n = frames.coerceIn(0, minOf(have, MOST_FRAMES))
        val out = FloatArray(n)
        for (ch in 0 until channels) {
            val from = at + ch * frames * width
            var running = 0
            for (i in 0 until n) {
                var v = if (bits16) u16(from + i * 2) else u8(from + i)
                if (delta) {
                    running = (running + v) and if (bits16) 0xFFFF else 0xFF
                    v = running
                }
                if (!signed) v = v xor if (bits16) 0x8000 else 0x80
                val s = if (bits16) v.toShort() / 32768f else v.toByte() / 128f
                out[i] += s / channels
            }
        }
        return out
    }

    companion object {
        const val MOST_FRAMES = 16 * 1024 * 1024
    }
}
