package com.example.datapad.media.tracker

import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

// The four formats, each translated into a [Module]. Offsets follow the
// formats' published layouts.

private fun semitones(n: Double) = 2.0.pow(n / 12.0)

private fun sampleLoop(data: FloatArray, start: Int, end: Int, kind: Sample.Loop): Triple<Int, Int, Sample.Loop> {
    val e = end.coerceAtMost(data.size)
    val s = start.coerceIn(0, e)
    return if (kind == Sample.Loop.NONE || e - s < 2) Triple(0, 0, Sample.Loop.NONE) else Triple(s, e, kind)
}

// ------------------------------------------------------------------- MOD

/** Channels of a ProTracker signature, or 0 when it is none. */
internal fun modChannels(tag: String): Int = when {
    tag == "M.K." || tag == "M!K!" || tag == "FLT4" || tag == "M&K!" -> 4
    tag == "FLT8" || tag == "OCTA" || tag == "CD81" -> 8
    tag.length == 4 && tag.endsWith("CHN") && tag[0].isDigit() -> tag[0] - '0'
    tag.length == 4 && (tag.endsWith("CH") || tag.endsWith("CN")) && tag[0].isDigit() && tag[1].isDigit() -> tag.substring(0, 2).toInt()
    else -> 0
}

internal fun loadMod(r: Reader): Module {
    val channels = modChannels(r.text(1080, 4))
    val length = r.u8(950).coerceIn(1, 128)
    val orders = IntArray(length) { r.u8(952 + it) }
    val patternCount = (0 until 128).maxOf { r.u8(952 + it) } + 1
    val patterns = (0 until patternCount).map { p ->
        val pattern = Pattern(64, channels)
        for (i in 0 until 64 * channels) {
            val at = 1084 + p * 64 * channels * 4 + i * 4
            val a = r.u8(at)
            val b = r.u8(at + 1)
            val c = r.u8(at + 2)
            val d = r.u8(at + 3)
            val period = ((a and 0x0F) shl 8) or b
            // Period 428 is the middle C of these terms.
            val note = if (period == 0) Cell.NO_NOTE else (60 + 12 * log2(428.0 / period)).roundToInt().coerceIn(0, 119)
            val (fx, param) = modEffect(c and 0x0F, d, s3m = false)
            pattern.cells[i] = Cell(note, (a and 0xF0) or (c shr 4), -1, fx, param)
        }
        pattern
    }
    var data = 1084 + patternCount * 64 * channels * 4
    val samples = (0 until 31).map { i ->
        val at = 20 + i * 30
        val size = r.be16(at + 22) * 2
        val finetune = (r.u8(at + 24) and 0x0F).let { if (it > 7) it - 16 else it }
        val loopStart = r.be16(at + 26) * 2
        val loopLength = r.be16(at + 28) * 2
        val pcm = r.pcm(data, size, bits16 = false, signed = true)
        data += size
        val (s, e, kind) = sampleLoop(pcm, loopStart, loopStart + loopLength, if (loopLength > 2) Sample.Loop.FORWARD else Sample.Loop.NONE)
        Sample(pcm, s, e, kind, volume = r.u8(at + 25).coerceAtMost(64), rate = 8363.0 * semitones(finetune / 8.0))
    }
    // The Amiga's own panning (left, right, right, left), not quite as hard.
    val pan = IntArray(channels) { if ((it + 1) % 4 < 2) 48 else 208 }
    return Module(r.text(0, 20), Module.Format.MOD, channels, orders, patterns, samples, emptyList(), 6, 125, 128, false, pan)
}

/** A ProTracker effect (shared by MOD and XM). */
private fun modEffect(code: Int, value: Int, s3m: Boolean): Pair<Fx, Int> = when (code) {
    0x0 -> if (value != 0) Fx.ARPEGGIO to value else Fx.NONE to 0
    0x1 -> Fx.PORTA_UP to value
    0x2 -> Fx.PORTA_DOWN to value
    0x3 -> Fx.TONE_PORTA to value
    0x4 -> Fx.VIBRATO to value
    0x5 -> Fx.TONE_VOLSLIDE to value
    0x6 -> Fx.VIBRATO_VOLSLIDE to value
    0x7 -> Fx.TREMOLO to value
    0x8 -> Fx.SET_PAN to value
    0x9 -> Fx.OFFSET to value
    0xA -> Fx.VOLUME_SLIDE to value
    0xB -> Fx.JUMP to value
    0xC -> Fx.SET_VOLUME to value.coerceAtMost(64)
    0xD -> Fx.BREAK to (value shr 4) * 10 + (value and 15)
    0xE -> modExtended(value shr 4, value and 15)
    0xF -> if (value < 32) Fx.SPEED to value else Fx.TEMPO to value
    else -> Fx.NONE to 0
}

private fun modExtended(sub: Int, x: Int): Pair<Fx, Int> = when (sub) {
    0x1 -> Fx.FINE_UP to x
    0x2 -> Fx.FINE_DOWN to x
    0x4 -> Fx.VIBRATO_WAVE to x
    0x6 -> Fx.LOOP to x
    0x7 -> Fx.TREMOLO_WAVE to x
    0x8 -> Fx.SET_PAN to x * 17
    0x9 -> Fx.RETRIG to x
    0xA -> Fx.FINE_VOLUME_UP to x
    0xB -> Fx.FINE_VOLUME_DOWN to x
    0xC -> Fx.CUT to x
    0xD -> Fx.DELAY to x
    0xE -> Fx.PATTERN_DELAY to x
    else -> Fx.NONE to 0
}

// -------------------------------------------------------- S3M and IT effects

/** The lettered effects of Scream Tracker and Impulse Tracker: 1 = A. */
private fun letterEffect(letter: Int, value: Int, it: Boolean): Pair<Fx, Int> = when ((letter + 64).toChar()) {
    'A' -> Fx.SPEED to value
    'B' -> Fx.JUMP to value
    // S3M writes the row in decimal digits, IT as a plain number.
    'C' -> Fx.BREAK to if (it) value else (value shr 4) * 10 + (value and 15)
    'D' -> Fx.VOLUME_SLIDE to value
    'E' -> Fx.PORTA_DOWN to value
    'F' -> Fx.PORTA_UP to value
    'G' -> Fx.TONE_PORTA to value
    'H' -> Fx.VIBRATO to value
    'I' -> Fx.TREMOR to value
    'J' -> Fx.ARPEGGIO to value
    'K' -> Fx.VIBRATO_VOLSLIDE to value
    'L' -> Fx.TONE_VOLSLIDE to value
    'M' -> Fx.CHANNEL_VOLUME to value
    'N' -> Fx.CHANNEL_SLIDE to value
    'O' -> Fx.OFFSET to value
    'P' -> Fx.PAN_SLIDE to value
    'Q' -> Fx.RETRIG to value
    'R' -> Fx.TREMOLO to value
    'S' -> letterSpecial(value shr 4, value and 15)
    'T' -> Fx.TEMPO to value
    'U' -> Fx.FINE_VIBRATO to value
    'V' -> Fx.GLOBAL_VOLUME to if (it) value else value * 2
    'W' -> Fx.GLOBAL_SLIDE to value
    'X' -> Fx.SET_PAN to if (it) value else if (value <= 0x80) (value * 2).coerceAtMost(255) else 128
    else -> Fx.NONE to 0
}

private fun letterSpecial(sub: Int, x: Int): Pair<Fx, Int> = when (sub) {
    0x3 -> Fx.VIBRATO_WAVE to x
    0x4 -> Fx.TREMOLO_WAVE to x
    0x8 -> Fx.SET_PAN to x * 17
    0xA -> Fx.HIGH_OFFSET to x
    0xB -> Fx.LOOP to x
    0xC -> Fx.CUT to x
    0xD -> Fx.DELAY to x
    0xE -> Fx.PATTERN_DELAY to x
    else -> Fx.NONE to 0
}

// ------------------------------------------------------------------- S3M

internal fun loadS3m(r: Reader): Module {
    val orderCount = r.u16(32).coerceAtMost(256)
    val sampleCount = r.u16(34).coerceAtMost(256)
    val patternCount = r.u16(36).coerceAtMost(256)
    val unsigned = r.u16(42) != 1
    val settings = IntArray(32) { r.u8(64 + it) }
    val channels = (0 until 32).lastOrNull { settings[it] < 128 }?.plus(1) ?: 4
    val orders = IntArray(orderCount) { r.u8(96 + it) }
    val sampleAt = IntArray(sampleCount) { r.u16(96 + orderCount + it * 2) * 16 }
    val patternAt = IntArray(patternCount) { r.u16(96 + orderCount + sampleCount * 2 + it * 2) * 16 }
    val panTable = 96 + orderCount + sampleCount * 2 + patternCount * 2

    val samples = sampleAt.map { at ->
        if (r.u8(at) != 1) return@map Sample(FloatArray(0))
        val data = ((r.u8(at + 13) shl 16) or r.u16(at + 14)) * 16
        val length = r.u32(at + 16)
        val flags = r.u8(at + 31)
        val pcm = r.pcm(data, length, bits16 = flags and 4 != 0, signed = !unsigned, channels = if (flags and 2 != 0) 2 else 1)
        val (s, e, kind) = sampleLoop(pcm, r.u32(at + 20), r.u32(at + 24), if (flags and 1 != 0) Sample.Loop.FORWARD else Sample.Loop.NONE)
        Sample(pcm, s, e, kind, volume = r.u8(at + 28).coerceAtMost(64), rate = r.u32(at + 32).takeIf { it > 0 }?.toDouble() ?: 8363.0)
    }

    val patterns = patternAt.map { start ->
        val pattern = Pattern(64, channels)
        if (start > 0) {
            var at = start + 2
            var row = 0
            while (row < 64 && at < r.size) {
                val what = r.u8(at++)
                if (what == 0) {
                    row++
                    continue
                }
                var cell = Cell()
                if (what and 32 != 0) {
                    val n = r.u8(at++)
                    val note = when {
                        n == 254 -> Cell.CUT
                        n == 255 -> Cell.NO_NOTE
                        else -> (((n shr 4) + 1) * 12 + (n and 15)).takeIf { it < 120 } ?: Cell.NO_NOTE
                    }
                    cell = cell.copy(note = note, instrument = r.u8(at++))
                }
                if (what and 64 != 0) cell = cell.copy(volume = r.u8(at++).coerceAtMost(64))
                if (what and 128 != 0) {
                    val (fx, param) = letterEffect(r.u8(at++), r.u8(at++), it = false)
                    cell = cell.copy(fx = fx, param = param)
                }
                val ch = what and 31
                if (ch < channels) pattern.cells[row * channels + ch] = cell
            }
        }
        pattern
    }

    val stereo = r.u8(51) and 128 != 0
    val pan = IntArray(channels) { ch ->
        val given = r.u8(panTable + ch)
        when {
            !stereo -> 128
            r.u8(53) == 252 && given and 32 != 0 -> (given and 15) * 17
            settings[ch] and 127 < 8 -> 64
            else -> 192
        }
    }
    return Module(
        r.text(0, 28), Module.Format.S3M, channels, orders, patterns, samples, emptyList(),
        r.u8(49).takeIf { it in 1..254 } ?: 6, r.u8(50).takeIf { it >= 32 } ?: 125, r.u8(48).coerceAtMost(64) * 2, false, pan,
    )
}

// ------------------------------------------------------------------- XM

internal fun loadXm(r: Reader): Module {
    val headerSize = r.u32(60)
    val length = r.u16(64).coerceIn(1, 256)
    val restart = r.u16(66)
    val channels = r.u16(68).coerceIn(1, 64)
    val patternCount = r.u16(70).coerceAtMost(256)
    val instrumentCount = r.u16(72).coerceAtMost(255)
    val linear = r.u16(74) and 1 != 0
    val speed = r.u16(76).coerceIn(1, 31)
    val tempo = r.u16(78).coerceIn(32, 255)
    val orders = IntArray(length) { r.u8(80 + it) }

    var at = 60 + headerSize
    val patterns = ArrayList<Pattern>()
    repeat(patternCount) {
        val head = r.u32(at)
        val rows = r.u16(at + 5).coerceIn(1, 256)
        val packed = r.u16(at + 7)
        var p = at + head
        val end = p + packed
        val pattern = Pattern(rows, channels)
        var i = 0
        while (p < end && i < rows * channels) {
            var b = r.u8(p)
            var note = 0
            var ins = 0
            var vol = 0
            var code = 0
            var value = 0
            if (b and 0x80 != 0) {
                p++
            } else {
                b = 0x1F
            }
            if (b and 1 != 0) note = r.u8(p++)
            if (b and 2 != 0) ins = r.u8(p++)
            if (b and 4 != 0) vol = r.u8(p++)
            if (b and 8 != 0) code = r.u8(p++)
            if (b and 16 != 0) value = r.u8(p++)
            pattern.cells[i++] = xmCell(note, ins, vol, code, value)
        }
        patterns += pattern
        at = end
    }
    // An order may name a pattern the file does not hold: it plays empty.
    while (patterns.size <= (orders.maxOrNull() ?: 0)) patterns += Pattern(64, channels)

    val samples = ArrayList<Sample>()
    val instruments = ArrayList<Instrument>()
    repeat(instrumentCount) {
        val size = r.u32(at).coerceAtLeast(29)
        val count = r.u16(at + 27).coerceAtMost(128)
        if (count == 0) {
            instruments += Instrument(IntArray(120) { -1 })
            at += size
            return@repeat
        }
        val sampleHeader = r.u32(at + 29).coerceAtLeast(40)
        val first = samples.size
        // The map runs over XM's own 96 notes, which start an octave up in these terms.
        val map = IntArray(120) { n -> first + r.u8(at + 33 + (n - 12).coerceIn(0, 95)).coerceAtMost(count - 1) }
        fun envelope(pointsAt: Int, points: Int, sustain: Int, loopStart: Int, loopEnd: Int, flags: Int): Envelope? {
            val n = points.coerceAtMost(12)
            if (flags and 1 == 0 || n == 0) return null
            val ticks = IntArray(n) { r.u16(pointsAt + it * 4) }
            val values = IntArray(n) { r.u16(pointsAt + it * 4 + 2).coerceAtMost(64) }
            val hold = if (flags and 2 != 0 && sustain < n) sustain else -1
            val loops = flags and 4 != 0 && loopStart <= loopEnd && loopEnd < n
            return Envelope(ticks, values, if (loops) loopStart else -1, if (loops) loopEnd else -1, hold, hold)
        }
        val volume = envelope(at + 129, r.u8(at + 225), r.u8(at + 227), r.u8(at + 228), r.u8(at + 229), r.u8(at + 233))
        val panning = envelope(at + 177, r.u8(at + 226), r.u8(at + 230), r.u8(at + 231), r.u8(at + 232), r.u8(at + 234))
        val vibratoType = r.u8(at + 235)
        val vibratoSweep = r.u8(at + 236)
        val vibratoDepth = r.u8(at + 237)
        val vibratoRate = r.u8(at + 238)
        val fade = r.u16(at + 239) / 32768f
        at += size

        class Head(val length: Int, val loopStart: Int, val loopLength: Int, val volume: Int, val finetune: Int, val type: Int, val pan: Int, val relative: Int)
        val heads = (0 until count).map { s ->
            val h = at + s * sampleHeader
            Head(r.u32(h), r.u32(h + 4), r.u32(h + 8), r.u8(h + 12), r.u8(h + 13).toByte().toInt(), r.u8(h + 14), r.u8(h + 15), r.u8(h + 16).toByte().toInt())
        }
        at += count * sampleHeader
        for (h in heads) {
            val bits16 = h.type and 16 != 0
            val width = if (bits16) 2 else 1
            val pcm = r.pcm(at, h.length / width, bits16, signed = true, delta = true)
            at += h.length
            val kind = when (h.type and 3) {
                1 -> Sample.Loop.FORWARD
                2 -> Sample.Loop.PINGPONG
                else -> Sample.Loop.NONE
            }
            val (s, e, loop) = sampleLoop(pcm, h.loopStart / width, (h.loopStart + h.loopLength) / width, kind)
            samples += Sample(
                pcm, s, e, loop, volume = h.volume.coerceAtMost(64), pan = h.pan,
                rate = 8363.0 * semitones(h.relative + h.finetune / 128.0),
                vibratoType = vibratoType, vibratoSweep = vibratoSweep, vibratoDepth = vibratoDepth, vibratoRate = vibratoRate,
            )
        }
        instruments += Instrument(map, volume = volume, panning = panning, fade = fade)
    }

    return Module(
        r.text(17, 20), Module.Format.XM, channels, orders, patterns, samples, instruments,
        speed, tempo, 128, linear, IntArray(channels) { 128 }, restart = restart,
    )
}

private fun xmCell(note: Int, instrument: Int, vol: Int, code: Int, value: Int): Cell {
    val n = when (note) {
        0 -> Cell.NO_NOTE
        97 -> Cell.OFF
        in 1..96 -> note + 11
        else -> Cell.NO_NOTE
    }
    val (fx, param) = when (code) {
        in 0..15 -> modEffect(code, value, s3m = false)
        16 -> Fx.GLOBAL_VOLUME to value.coerceAtMost(64) * 2
        17 -> Fx.GLOBAL_SLIDE to value
        20 -> Fx.KEY_OFF to value
        21 -> Fx.ENVELOPE_POSITION to value
        25 -> Fx.PAN_SLIDE to value
        27 -> Fx.RETRIG to value
        29 -> Fx.TREMOR to value
        33 -> when (value shr 4) {
            1 -> Fx.EXTRA_FINE_UP to (value and 15)
            2 -> Fx.EXTRA_FINE_DOWN to (value and 15)
            else -> Fx.NONE to 0
        }
        else -> Fx.NONE to 0
    }
    var volume = -1
    var fx2 = Fx.NONE
    var param2 = 0
    val x = vol and 15
    when (vol shr 4) {
        1, 2, 3, 4 -> volume = vol - 0x10
        5 -> if (vol == 0x50) volume = 64
        6 -> { fx2 = Fx.VOLUME_SLIDE; param2 = x }
        7 -> { fx2 = Fx.VOLUME_SLIDE; param2 = x shl 4 }
        8 -> { fx2 = Fx.FINE_VOLUME_DOWN; param2 = x }
        9 -> { fx2 = Fx.FINE_VOLUME_UP; param2 = x }
        10 -> { fx2 = Fx.VIBRATO; param2 = x shl 4 }
        11 -> { fx2 = Fx.VIBRATO; param2 = x }
        12 -> { fx2 = Fx.SET_PAN; param2 = x * 17 }
        13 -> { fx2 = Fx.PAN_SLIDE; param2 = x }
        14 -> { fx2 = Fx.PAN_SLIDE; param2 = x shl 4 }
        15 -> { fx2 = Fx.TONE_PORTA; param2 = x shl 4 }
    }
    return Cell(n, instrument, volume, fx, param, fx2, param2)
}

// ------------------------------------------------------------------- IT

private val IT_PORTA = intArrayOf(0, 1, 4, 8, 16, 32, 64, 96, 128, 255)

internal fun loadIt(r: Reader): Module {
    val orderCount = r.u16(32).coerceAtMost(256)
    val instrumentCount = r.u16(34).coerceAtMost(255)
    val sampleCount = r.u16(36).coerceAtMost(4000)
    val patternCount = r.u16(38).coerceAtMost(240)
    val version = r.u16(42)
    val flags = r.u16(44)
    val useInstruments = flags and 4 != 0
    val linear = flags and 8 != 0
    val orders = IntArray(orderCount) { r.u8(192 + it) }
    val instrumentAt = IntArray(instrumentCount) { r.u32(192 + orderCount + it * 4) }
    val sampleAt = IntArray(sampleCount) { r.u32(192 + orderCount + instrumentCount * 4 + it * 4) }
    val patternAt = IntArray(patternCount) { r.u32(192 + orderCount + (instrumentCount + sampleCount) * 4 + it * 4) }

    var frames = 0L
    val samples = sampleAt.map { at ->
        val flag = r.u8(at + 18)
        val length = r.u32(at + 48)
        if (flag and 1 == 0 || length <= 0) return@map Sample(FloatArray(0))
        frames += length
        if (frames > MOST_TOTAL) throw BadModule("TOO BIG FOR MEMORY")
        val bits16 = flag and 2 != 0
        val stereo = flag and 4 != 0
        val convert = r.u8(at + 46)
        val data = r.u32(at + 72)
        val pcm = if (flag and 8 != 0) {
            itDecompress(r, data, length, bits16, it215 = convert and 4 != 0)
        } else {
            r.pcm(data, length, bits16, signed = convert and 1 != 0, channels = if (stereo) 2 else 1)
        }
        val loopKind = when {
            flag and 16 == 0 -> Sample.Loop.NONE
            flag and 64 != 0 -> Sample.Loop.PINGPONG
            else -> Sample.Loop.FORWARD
        }
        val (s, e, loop) = sampleLoop(pcm, r.u32(at + 52), r.u32(at + 56), loopKind)
        val susKind = when {
            flag and 32 == 0 -> Sample.Loop.NONE
            flag and 128 != 0 -> Sample.Loop.PINGPONG
            else -> Sample.Loop.FORWARD
        }
        val (ss, se, sustain) = sampleLoop(pcm, r.u32(at + 64), r.u32(at + 68), susKind)
        val defaultPan = r.u8(at + 47)
        Sample(
            pcm, s, e, loop, ss, se, sustain,
            volume = r.u8(at + 19).coerceAtMost(64), gain = r.u8(at + 17).coerceAtMost(64),
            pan = if (defaultPan and 128 != 0) ((defaultPan and 127) * 4).coerceAtMost(255) else -1,
            rate = r.u32(at + 60).takeIf { it > 0 }?.toDouble() ?: 8363.0,
            vibratoRate = r.u8(at + 76), vibratoDepth = r.u8(at + 77), vibratoSweep = r.u8(at + 78),
            vibratoType = r.u8(at + 79).let { if (it == 2) 1 else if (it == 1) 2 else it },
        )
    }

    fun envelope(at: Int, offset: Int): Envelope? {
        val flag = r.u8(at)
        val n = r.u8(at + 1).coerceAtMost(25)
        if (flag and 1 == 0 || n == 0) return null
        val values = IntArray(n) { r.u8(at + 6 + it * 3).toByte().toInt() + offset }
        val ticks = IntArray(n) { r.u16(at + 7 + it * 3) }
        val loops = flag and 2 != 0
        val holds = flag and 4 != 0
        return Envelope(
            ticks, values,
            if (loops) r.u8(at + 2) else -1, if (loops) r.u8(at + 3) else -1,
            if (holds) r.u8(at + 4) else -1, if (holds) r.u8(at + 5) else -1,
            carry = flag and 8 != 0,
        )
    }

    val instruments = if (!useInstruments) emptyList() else instrumentAt.map { at ->
        val noteOf = IntArray(120) { r.u8(at + 64 + it * 2).coerceAtMost(119) }
        val sampleOf = IntArray(120) { r.u8(at + 65 + it * 2) - 1 }
        if (r.u16(at + 28) < 0x200 && version < 0x200) {
            // The old kind of instrument: only what it plays.
            Instrument(sampleOf, noteOf, fade = r.u16(at + 24) / 512f)
        } else {
            val pan = r.u8(at + 25)
            // A filter envelope shares the pitch envelope's place; filters are not played.
            val pitchFlags = r.u8(at + 468)
            Instrument(
                sampleOf, noteOf,
                volume = envelope(at + 304, 0),
                panning = envelope(at + 386, 32),
                pitch = if (pitchFlags and 128 != 0) null else envelope(at + 468, 0),
                fade = r.u16(at + 20) / 1024f,
                gain = r.u8(at + 24).coerceAtMost(128),
                pan = if (pan and 128 == 0) (pan * 4).coerceAtMost(255) else -1,
                newNote = Instrument.NewNote.values()[r.u8(at + 17).coerceIn(0, 3)],
            )
        }
    }

    var channels = 4
    class Raw(val rows: Int, val cells: List<Triple<Int, Int, Cell>>)
    val raw = patternAt.map { at ->
        if (at == 0) return@map Raw(64, emptyList())
        val length = r.u16(at)
        val rows = r.u16(at + 2).coerceIn(1, 1024)
        var p = at + 8
        val end = p + length
        val mask = IntArray(64)
        val note = IntArray(64)
        val ins = IntArray(64)
        val vol = IntArray(64)
        val cmd = IntArray(64)
        val value = IntArray(64)
        val cells = ArrayList<Triple<Int, Int, Cell>>()
        var row = 0
        while (row < rows && p < end) {
            val head = r.u8(p++)
            if (head == 0) {
                row++
                continue
            }
            val ch = (head - 1) and 63
            if (head and 128 != 0) mask[ch] = r.u8(p++)
            val m = mask[ch]
            if (m and 1 != 0) note[ch] = r.u8(p++)
            if (m and 2 != 0) ins[ch] = r.u8(p++)
            if (m and 4 != 0) vol[ch] = r.u8(p++)
            if (m and 8 != 0) {
                cmd[ch] = r.u8(p++)
                value[ch] = r.u8(p++)
            }
            val hasNote = m and 0x11 != 0
            val n = if (!hasNote) Cell.NO_NOTE else when (val v = note[ch]) {
                255 -> Cell.OFF
                254 -> Cell.CUT
                else -> if (v < 120) v else Cell.FADE
            }
            val effect = if (m and 0x88 != 0) letterEffect(cmd[ch], value[ch], it = true) else Fx.NONE to 0
            val cell = itCell(n, if (m and 0x22 != 0) ins[ch] else 0, if (m and 0x44 != 0) vol[ch] else -1, effect.first, effect.second)
            if (cell != Cell.EMPTY) {
                channels = maxOf(channels, ch + 1)
                cells += Triple(row, ch, cell)
            }
        }
        Raw(rows, cells)
    }
    val patterns = raw.map { p ->
        val pattern = Pattern(p.rows, channels)
        for ((row, ch, cell) in p.cells) pattern.cells[row * channels + ch] = cell
        pattern
    }.toMutableList()
    while (patterns.size <= (orders.filter { it < Module.SKIP }.maxOrNull() ?: 0)) patterns += Pattern(64, channels)

    val pan = IntArray(channels) {
        val v = r.u8(64 + it) and 127
        if (v <= 64) (v * 4).coerceAtMost(255) else 128
    }
    val volume = IntArray(channels) { r.u8(128 + it).coerceAtMost(64) }
    return Module(
        r.text(4, 26), Module.Format.IT, channels, orders, patterns, samples, instruments,
        r.u8(50).coerceAtLeast(1), r.u8(51).coerceAtLeast(32), r.u8(48).coerceAtMost(128), linear, pan, volume,
    )
}

private const val MOST_TOTAL = 48L * 1024 * 1024

private fun itCell(note: Int, instrument: Int, vol: Int, fx: Fx, param: Int): Cell {
    var volume = -1
    var fx2 = Fx.NONE
    var param2 = 0
    when (vol) {
        in 0..64 -> volume = vol
        in 65..74 -> { fx2 = Fx.FINE_VOLUME_UP; param2 = vol - 65 }
        in 75..84 -> { fx2 = Fx.FINE_VOLUME_DOWN; param2 = vol - 75 }
        in 85..94 -> { fx2 = Fx.VOLUME_SLIDE; param2 = (vol - 85) shl 4 }
        in 95..104 -> { fx2 = Fx.VOLUME_SLIDE; param2 = vol - 95 }
        in 105..114 -> { fx2 = Fx.PORTA_DOWN; param2 = (vol - 105) * 4 }
        in 115..124 -> { fx2 = Fx.PORTA_UP; param2 = (vol - 115) * 4 }
        in 128..192 -> { fx2 = Fx.SET_PAN; param2 = ((vol - 128) * 4).coerceAtMost(255) }
        in 193..202 -> { fx2 = Fx.TONE_PORTA; param2 = IT_PORTA[vol - 193] }
        in 203..212 -> { fx2 = Fx.VIBRATO; param2 = vol - 203 }
    }
    return Cell(note, instrument, volume, fx, param, fx2, param2)
}

/** Impulse Tracker's packed samples (IT 2.14 and 2.15): blocks of differences in a changing bit width. */
internal fun itDecompress(r: Reader, start: Int, length: Int, bits16: Boolean, it215: Boolean): FloatArray {
    val out = FloatArray(length.coerceIn(0, Reader.MOST_FRAMES))
    val full = if (bits16) 17 else 9
    val perBlock = if (bits16) 0x4000 else 0x8000
    var at = start
    var done = 0
    while (done < out.size && at < r.size) {
        var byte = at + 2
        val blockEnd = byte + r.u16(at)
        at = blockEnd
        var buffer = 0
        var held = 0
        fun bits(n: Int): Int {
            while (held < n) {
                buffer = buffer or ((if (byte < blockEnd) r.u8(byte) else 0) shl held)
                byte++
                held += 8
            }
            val v = buffer and ((1 shl n) - 1)
            buffer = buffer ushr n
            held -= n
            return v
        }
        var width = full
        var d1 = 0
        var d2 = 0
        var n = 0
        val count = minOf(perBlock, out.size - done)
        while (n < count) {
            if (width > full || width < 1) return out
            var v = bits(width)
            if (width < 7) {
                if (v == 1 shl (width - 1)) {
                    val w = bits(if (bits16) 4 else 3) + 1
                    width = if (w < width) w else w + 1
                    continue
                }
            } else if (width < full) {
                val border = if (bits16) (0xFFFF shr (17 - width)) - 8 else (0xFF shr (9 - width)) - 4
                if (v > border && v <= border + if (bits16) 16 else 8) {
                    val w = v - border
                    width = if (w < width) w else w + 1
                    continue
                }
            } else {
                val top = 1 shl (full - 1)
                if (v and top != 0) {
                    width = (v + 1) and 0xFF
                    continue
                }
            }
            val sample = full - 1
            if (width < sample) v = (v shl (32 - width)) shr (32 - width)
            d1 += v
            d2 += d1
            val result = if (it215) d2 else d1
            out[done + n] = if (bits16) result.toShort() / 32768f else result.toByte() / 128f
            n++
        }
        done += count
    }
    return out
}
