package com.example.datapad.media.tracker

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Plays a [Module] into stereo 16-bit frames at [rate]. Pitch is kept as a
 * "period" so a slide is the same arithmetic in both kinds of module: with
 * linear slides it is 1/768 of an octave, otherwise an Amiga period in quarters.
 *
 * Not played: IT's resonant filters. Pure, tested, one thread.
 */
class Engine(private val m: Module, private val rate: Int = 44100) {

    private class Voice {
        var sample: Sample? = null
        var instrument: Instrument? = null
        var at = 0.0
        var backwards = false
        var period = 0.0
        /** The note's volume, 0..64. */
        var volume = 0
        var pan = 128
        var held = true
        var fading = false
        var fade = 1f
        var volumeTick = 0
        var panTick = 0
        var pitchTick = 0
        var vibratoPhase = 0
        var vibratoGrown = 0
        // What the mixer uses, set once a tick.
        var step = 0.0
        var left = 0f
        var right = 0f
        var nowLeft = 0f
        var nowRight = 0f

        fun playing() = sample != null
    }

    private class Channel {
        var voice = Voice()
        var instrument = 0
        var note = 60
        var volume = 64
        var pan = 128
        var cell = Cell.EMPTY
        var target = 0.0
        // Effect memories.
        var portaUp = 0
        var portaDown = 0
        var tonePorta = 0
        var volumeSlide = 0
        var offset = 0
        var highOffset = 0
        var panSlide = 0
        var channelSlide = 0
        var retrig = 0
        var tremor = 0
        var arpeggio = 0
        var vibratoSpeed = 0
        var vibratoDepth = 0
        var vibratoPhase = 0
        var vibratoWave = 0
        var tremoloSpeed = 0
        var tremoloDepth = 0
        var tremoloPhase = 0
        var tremoloWave = 0
        var tremorPhase = 0
        var retrigCount = 0
        var loopRow = 0
        var loopCount = 0
        // What this tick adds to the pitch and volume.
        var pitchOffset = 0.0
        var semitones = 0
        var volumeOffset = 0
        var muted = false
    }

    private val channels = Array(m.channels) { i ->
        Channel().apply {
            pan = m.pan[i]
            volume = m.channelVolume[i]
            voice.pan = pan
        }
    }
    private val background = ArrayList<Voice>()

    private val st3 = m.format == Module.Format.S3M || m.format == Module.Format.IT
    private var speed = m.speed
    private var tempo = m.tempo
    private var global = m.globalVolume
    private var globalSlide = 0

    var order = 0
        private set
    var row = 0
        private set
    private var tick = 0
    private var rowRepeats = 0
    private var jumpOrder = -1
    private var breakRow = -1
    private var loopTo = -1
    private val visited = HashSet<Int>()

    /** The song has come to its end, or round to where it has been. */
    var ended = false
        private set

    private var leftInTick = 0
    private var fraction = 0
    private val mix = FloatArray(CHUNK * 2)
    private val master = (0.9 / kotlin.math.sqrt(maxOf(4, m.channels).toDouble())).toFloat()

    init {
        while (order < m.orders.size && m.orders[order] == Module.SKIP) order++
        if (order >= m.orders.size || m.orders[order] == Module.END) ended = true
    }

    private fun pattern(): Pattern? = m.patterns.getOrNull(m.orders.getOrElse(order) { Module.END })

    // ------------------------------------------------------------ rendering

    /**
     * Fills [out] with up to [frames] stereo frames and returns how many there
     * were: fewer only at the song's end. With [out] null the song moves on
     * without being mixed, which is how a seek gets there.
     */
    fun render(out: ShortArray?, frames: Int): Int {
        var done = 0
        while (done < frames) {
            if (leftInTick == 0) {
                if (ended) break
                runTick()
                // 2.5 / tempo seconds, with the remainder carried so long songs keep time.
                val scaled = rate * 5 + fraction
                leftInTick = scaled / (tempo * 2)
                fraction = scaled % (tempo * 2)
                if (leftInTick == 0) continue
            }
            val n = minOf(frames - done, leftInTick, CHUNK)
            if (out == null) {
                forEachVoice { skip(it, n) }
            } else {
                mix.fill(0f, 0, n * 2)
                forEachVoice { add(it, n) }
                for (i in 0 until n * 2) out[done * 2 + i] = clip(mix[i] * master)
            }
            leftInTick -= n
            done += n
        }
        return done
    }

    private inline fun forEachVoice(work: (Voice) -> Unit) {
        for (c in channels) if (c.voice.playing()) work(c.voice)
        for (v in background) if (v.playing()) work(v)
    }

    private fun clip(x: Float): Short {
        // Straight up to 0.8, then bending towards 1: loud songs do not crackle.
        val a = abs(x)
        val y = if (a <= 0.8f) a else 0.8f + 0.2f * (1f - 1f / (1f + (a - 0.8f) * 5f))
        return (if (x < 0) -y else y).times(32767f).toInt().toShort()
    }

    private fun add(v: Voice, n: Int) {
        val s = v.sample ?: return
        val data = s.data
        // Volume moves towards where it should be, so changes do not click.
        val dl = (v.left - v.nowLeft) / n
        val dr = (v.right - v.nowRight) / n
        var l = v.nowLeft
        var r = v.nowRight
        for (i in 0 until n) {
            val a = v.at.toInt()
            if (a < 0 || a >= data.size) {
                v.sample = null
                break
            }
            val f = (v.at - a).toFloat()
            val b = if (a + 1 < data.size) data[a + 1] else data[a]
            val x = data[a] + (b - data[a]) * f
            l += dl
            r += dr
            mix[i * 2] += x * l
            mix[i * 2 + 1] += x * r
            if (!advance(v, s, v.step)) break
        }
        v.nowLeft = v.left
        v.nowRight = v.right
    }

    private fun skip(v: Voice, n: Int) {
        val s = v.sample ?: return
        v.nowLeft = v.left
        v.nowRight = v.right
        advance(v, s, v.step * n)
    }

    /** Moves a voice [by] samples, around its loop. False once it has run out. */
    private fun advance(v: Voice, s: Sample, by: Double): Boolean {
        val sustaining = v.held && s.sustain != Sample.Loop.NONE
        val kind = if (sustaining) s.sustain else s.loop
        val start = if (sustaining) s.sustainStart else s.loopStart
        val end = if (sustaining) s.sustainEnd else s.loopEnd
        v.at += if (v.backwards) -by else by
        when (kind) {
            Sample.Loop.NONE -> if (v.at >= s.data.size || v.at < 0) {
                v.sample = null
                return false
            }
            Sample.Loop.FORWARD -> if (v.at >= end) v.at = start + (v.at - start) % (end - start)
            Sample.Loop.PINGPONG -> {
                val length = (end - start).toDouble()
                if (!v.backwards && v.at >= end) {
                    val over = (v.at - end) % (length * 2)
                    if (over < length) { v.at = end - 1 - over; v.backwards = true } else v.at = start + (over - length)
                } else if (v.backwards && v.at < start) {
                    val over = (start - v.at) % (length * 2)
                    if (over < length) { v.at = start + over; v.backwards = false } else v.at = end - 1 - (over - length)
                }
                v.at = v.at.coerceIn(0.0, (end - 1).toDouble().coerceAtLeast(0.0))
            }
        }
        return true
    }

    // ------------------------------------------------------------- the song

    private fun runTick() {
        if (tick == 0 && rowRepeats == 0) startRow()
        for (c in channels) {
            c.pitchOffset = 0.0
            c.semitones = 0
            c.volumeOffset = 0
            c.muted = false
            val cell = c.cell
            if (cell.fx == Fx.DELAY && tick == cell.param && tick > 0) trigger(c, cell)
            effect(c, cell.fx, cell.param)
            effect(c, cell.fx2, cell.param2)
        }
        if (globalSlide != 0 && tick > 0) global = (global + globalSlide).coerceIn(0, 128)
        for (c in channels) settle(c, c.voice)
        var i = background.size - 1
        while (i >= 0) {
            val v = background[i]
            settle(null, v)
            if (!v.playing() || (v.fading && v.fade <= 0f)) background.removeAt(i)
            i--
        }
        tick++
        if (tick >= speed) {
            tick = 0
            if (rowRepeats > 0) rowRepeats-- else nextRow()
        }
    }

    private fun startRow() {
        val p = pattern() ?: run { ended = true; return }
        if (row >= p.rows) row = 0
        visited += order * 2048 + row
        globalSlide = 0
        for ((i, c) in channels.withIndex()) {
            val cell = p.cells[row * m.channels + i]
            c.cell = cell
            if (cell.fx != Fx.DELAY || cell.param == 0) trigger(c, cell)
        }
    }

    private fun nextRow() {
        val p = pattern() ?: run { ended = true; return }
        if (loopTo >= 0) {
            row = loopTo
            loopTo = -1
            return
        }
        var newOrder = order
        var newRow = row + 1
        val jumped = jumpOrder >= 0 || breakRow >= 0
        if (jumped) {
            newOrder = if (jumpOrder >= 0) jumpOrder else order + 1
            newRow = breakRow.coerceAtLeast(0)
        } else if (newRow >= p.rows) {
            newOrder = order + 1
            newRow = 0
        }
        jumpOrder = -1
        breakRow = -1
        if (newOrder != order) {
            while (newOrder < m.orders.size && m.orders[newOrder] == Module.SKIP) newOrder++
            if (newOrder >= m.orders.size || m.orders[newOrder] == Module.END) {
                ended = true
                return
            }
            for (c in channels) {
                c.loopRow = 0
                c.loopCount = 0
            }
        }
        order = newOrder
        val rows = pattern()?.rows ?: 0
        row = if (newRow < rows) newRow else 0
        // Going where the song has already been is its end.
        if (order * 2048 + row in visited) ended = true
    }

    // ---------------------------------------------------------------- notes

    private fun periodOf(note: Int, sample: Sample): Double {
        val f = sample.rate * 2.0.pow((note - 60) / 12.0)
        return if (m.linear) -768.0 * ln(f) / LN2 else AMIGA / f
    }

    private fun frequency(period: Double): Double =
        if (m.linear) 2.0.pow(-period / 768.0) else AMIGA / period.coerceAtLeast(16.0)

    /** A note, an instrument or a volume on this row. */
    private fun trigger(c: Channel, cell: Cell) {
        if (cell.instrument > 0) c.instrument = cell.instrument
        val porta = cell.fx == Fx.TONE_PORTA || cell.fx == Fx.TONE_VOLSLIDE || cell.fx2 == Fx.TONE_PORTA
        val v = c.voice
        when (cell.note) {
            Cell.CUT -> v.sample = null
            Cell.OFF -> release(v)
            Cell.FADE -> v.fading = true
            Cell.NO_NOTE -> {
                // An instrument alone gives the note back its volume and starts the envelopes again.
                if (cell.instrument > 0) v.sample?.let {
                    v.volume = it.volume
                    restart(v)
                }
            }
            in 0..119 -> {
                val ins = if (m.instruments.isEmpty()) null else m.instruments.getOrNull(c.instrument - 1)
                if (m.instruments.isNotEmpty() && ins == null) {
                    v.sample = null
                } else {
                    val index = ins?.sampleOf?.get(cell.note) ?: (c.instrument - 1)
                    val sample = m.samples.getOrNull(index)
                    val note = ins?.noteOf?.get(cell.note) ?: cell.note
                    if (sample == null || sample.data.isEmpty()) {
                        v.sample = null
                    } else if (porta && v.playing()) {
                        c.target = periodOf(note, v.sample!!)
                        c.note = note
                        if (cell.instrument > 0) {
                            v.volume = v.sample!!.volume
                            restart(v)
                        }
                    } else {
                        start(c, ins, sample, note, cell.instrument > 0)
                    }
                }
            }
        }
        if (cell.volume >= 0) c.voice.volume = cell.volume
    }

    private fun start(c: Channel, ins: Instrument?, sample: Sample, note: Int, named: Boolean) {
        val old = c.voice
        val v = Voice()
        if (old.playing()) {
            val action = old.instrument?.newNote ?: Instrument.NewNote.CUT
            if (action != Instrument.NewNote.CUT && background.size < BACKGROUND) {
                if (action == Instrument.NewNote.OFF) release(old)
                if (action == Instrument.NewNote.FADE) old.fading = true
                background += old
            } else {
                // Cut: carry the old loudness over, so the join does not click.
                v.nowLeft = old.nowLeft
                v.nowRight = old.nowRight
            }
        }
        v.sample = sample
        v.instrument = ins
        v.period = periodOf(note, sample)
        v.volume = if (named) sample.volume else if (old.sample != null || old.volume > 0) old.volume else sample.volume
        if (ins?.volume?.carry == true) v.volumeTick = old.volumeTick
        if (ins?.panning?.carry == true) v.panTick = old.panTick
        if (ins?.pitch?.carry == true) v.pitchTick = old.pitchTick
        if (sample.pan >= 0) c.pan = sample.pan
        if (ins != null && ins.pan >= 0) c.pan = ins.pan
        v.pan = c.pan
        c.voice = v
        c.note = note
        c.target = v.period
        if (c.vibratoWave < 4) c.vibratoPhase = 0
        if (c.tremoloWave < 4) c.tremoloPhase = 0
        c.retrigCount = 0
        c.tremorPhase = 0
    }

    private fun restart(v: Voice) {
        v.held = true
        v.fading = false
        v.fade = 1f
        v.volumeTick = 0
        v.panTick = 0
        v.pitchTick = 0
    }

    /** The key is let go. */
    private fun release(v: Voice) {
        v.held = false
        val env = v.instrument?.volume
        when {
            // FastTracker falls silent with no envelope to shape the end.
            env == null && m.format == Module.Format.XM -> v.volume = 0
            env == null || env.loopStart >= 0 || m.format == Module.Format.XM -> v.fading = true
        }
    }

    // -------------------------------------------------------------- effects

    private fun effect(c: Channel, fx: Fx, param: Int) {
        val v = c.voice
        val first = tick == 0
        val x = param shr 4
        val y = param and 15
        when (fx) {
            Fx.NONE, Fx.DELAY -> {}
            Fx.ARPEGGIO -> {
                if (param != 0) c.arpeggio = param
                c.semitones = when (tick % 3) {
                    1 -> c.arpeggio shr 4
                    2 -> c.arpeggio and 15
                    else -> 0
                }
            }
            Fx.PORTA_UP -> {
                if (param != 0) {
                    c.portaUp = param
                    if (st3) c.portaDown = param
                }
                porta(c, c.portaUp, -1)
            }
            Fx.PORTA_DOWN -> {
                if (param != 0) {
                    c.portaDown = param
                    if (st3) c.portaUp = param
                }
                porta(c, c.portaDown, 1)
            }
            Fx.TONE_PORTA -> {
                if (param != 0) c.tonePorta = param
                glide(c)
            }
            Fx.TONE_VOLSLIDE -> {
                glide(c)
                volumeSlide(c, param)
            }
            Fx.VIBRATO, Fx.FINE_VIBRATO -> {
                if (x != 0) c.vibratoSpeed = x
                if (y != 0) c.vibratoDepth = y
                vibrato(c, fx == Fx.FINE_VIBRATO)
            }
            Fx.VIBRATO_VOLSLIDE -> {
                vibrato(c, false)
                volumeSlide(c, param)
            }
            Fx.TREMOLO -> {
                if (x != 0) c.tremoloSpeed = x
                if (y != 0) c.tremoloDepth = y
                c.volumeOffset += (wave(c.tremoloWave, c.tremoloPhase) * c.tremoloDepth * 4).toInt()
                if (!first) c.tremoloPhase = (c.tremoloPhase + c.tremoloSpeed) and 63
            }
            Fx.SET_PAN -> if (first) {
                c.pan = param.coerceIn(0, 255)
                v.pan = c.pan
            }
            Fx.OFFSET -> if (first && c.cell.note in 0..119) {
                if (param != 0) c.offset = param
                val at = (c.highOffset shl 16) or (c.offset shl 8)
                v.sample?.let { s -> v.at = if (at < s.data.size) at.toDouble() else (s.data.size - 1).toDouble() }
            }
            Fx.HIGH_OFFSET -> if (first) c.highOffset = param
            Fx.VOLUME_SLIDE -> volumeSlide(c, param)
            Fx.JUMP -> if (first) jumpOrder = param
            Fx.SET_VOLUME -> if (first) v.volume = param
            Fx.BREAK -> if (first) breakRow = param
            Fx.SPEED -> if (first && param > 0) speed = param
            Fx.TEMPO -> when {
                param >= 32 -> if (first) tempo = param
                !first && x == 0 -> tempo = (tempo - y).coerceAtLeast(32)
                !first && x == 1 -> tempo = (tempo + y).coerceAtMost(255)
            }
            Fx.GLOBAL_VOLUME -> if (first) global = param.coerceAtMost(128)
            Fx.GLOBAL_SLIDE -> {
                if (param != 0) c.channelSlide = param
                val p = c.channelSlide
                val up = p shr 4
                val down = p and 15
                if (first) {
                    if (down == 15 && up > 0) global = (global + up * 2).coerceAtMost(128)
                    else if (up == 15 && down > 0) global = (global - down * 2).coerceAtLeast(0)
                    else globalSlide = if (up > 0) up * 2 else -down * 2
                }
            }
            Fx.KEY_OFF -> if (tick == param) release(v)
            Fx.ENVELOPE_POSITION -> if (first) {
                v.volumeTick = param
                v.panTick = param
            }
            Fx.PAN_SLIDE -> {
                if (param != 0) c.panSlide = param
                val p = c.panSlide
                // IT slides left with the high digit, FastTracker right.
                val sign = if (m.format == Module.Format.IT) -1 else 1
                if (!first) {
                    c.pan = (c.pan + sign * ((p shr 4) - (p and 15)) * 4).coerceIn(0, 255)
                    v.pan = c.pan
                }
            }
            Fx.CHANNEL_VOLUME -> if (first) c.volume = param.coerceAtMost(64)
            Fx.CHANNEL_SLIDE -> {
                if (param != 0) c.channelSlide = param
                c.volume = slid(c.volume, c.channelSlide, true)
            }
            Fx.RETRIG -> {
                if (param != 0) c.retrig = param
                val every = c.retrig and 15
                val change = if (m.format == Module.Format.MOD) 0 else c.retrig shr 4
                if (every > 0) {
                    if (++c.retrigCount > every) {
                        c.retrigCount = 1
                        v.at = 0.0
                        v.backwards = false
                        v.volume = retrigVolume(v.volume, change)
                    }
                }
            }
            Fx.TREMOR -> {
                if (param != 0) c.tremor = param
                val on = (c.tremor shr 4) + 1
                val off = (c.tremor and 15) + 1
                c.muted = c.tremorPhase % (on + off) >= on
                c.tremorPhase++
            }
            Fx.FINE_UP -> if (first) v.period -= param * 4.0
            Fx.FINE_DOWN -> if (first) v.period += param * 4.0
            Fx.EXTRA_FINE_UP -> if (first) v.period -= param.toDouble()
            Fx.EXTRA_FINE_DOWN -> if (first) v.period += param.toDouble()
            Fx.FINE_VOLUME_UP -> if (first) v.volume = (v.volume + param).coerceAtMost(64)
            Fx.FINE_VOLUME_DOWN -> if (first) v.volume = (v.volume - param).coerceAtLeast(0)
            Fx.VIBRATO_WAVE -> if (first) c.vibratoWave = param
            Fx.TREMOLO_WAVE -> if (first) c.tremoloWave = param
            Fx.LOOP -> if (first) {
                if (param == 0) {
                    c.loopRow = row
                } else if (c.loopCount == 0) {
                    c.loopCount = param
                    loopTo = c.loopRow
                } else if (--c.loopCount > 0) {
                    loopTo = c.loopRow
                } else {
                    c.loopRow = row + 1
                }
                // The rows about to come round again are not the song's end.
                if (loopTo >= 0) for (r in loopTo..row) visited -= order * 2048 + r
            }
            Fx.CUT -> if (tick == param) v.volume = 0
            Fx.PATTERN_DELAY -> if (first && rowRepeats == 0 && !repeated) {
                rowRepeats = param
                repeated = param > 0
            }
        }
        if (fx != Fx.PATTERN_DELAY && rowRepeats == 0) repeated = false
    }

    private var repeated = false

    private fun porta(c: Channel, p: Int, sign: Int) {
        val v = c.voice
        when {
            st3 && p >= 0xF0 -> if (tick == 0) v.period += sign * (p and 15) * 4.0
            st3 && p >= 0xE0 -> if (tick == 0) v.period += sign * (p and 15).toDouble()
            tick > 0 -> v.period += sign * p * 4.0
        }
        if (!m.linear) v.period = v.period.coerceIn(16.0, 65535.0)
    }

    private fun glide(c: Channel) {
        if (tick == 0) return
        val v = c.voice
        val step = c.tonePorta * 4.0
        if (v.period < c.target) v.period = minOf(v.period + step, c.target)
        else if (v.period > c.target) v.period = maxOf(v.period - step, c.target)
    }

    private fun vibrato(c: Channel, fine: Boolean) {
        val depth = wave(c.vibratoWave, c.vibratoPhase) * c.vibratoDepth * (if (fine) 2.0 else 8.0)
        c.pitchOffset += depth
        if (tick > 0) c.vibratoPhase = (c.vibratoPhase + c.vibratoSpeed) and 63
    }

    /** -1..1 at [phase] of 64: sine, ramp down, square, or noise. */
    private fun wave(kind: Int, phase: Int): Double = when (kind and 3) {
        1 -> 1.0 - (phase and 63) / 32.0
        2 -> if (phase and 63 < 32) 1.0 else -1.0
        3 -> ((phase * 0x343FD + 0x269EC3) shr 8 and 255) / 127.5 - 1.0
        else -> sin((phase and 63) * Math.PI / 32)
    }

    /** A volume after one tick of slide [p]: x0 up, 0y down; with [fineForms], xF and Fy once a row. */
    private fun slid(volume: Int, p: Int, fineForms: Boolean): Int {
        val up = p shr 4
        val down = p and 15
        val v = when {
            fineForms && st3 && down == 15 && up > 0 -> if (tick == 0) volume + up else volume
            fineForms && st3 && up == 15 && down > 0 -> if (tick == 0) volume - down else volume
            tick == 0 -> volume
            up > 0 -> volume + up
            else -> volume - down
        }
        return v.coerceIn(0, 64)
    }

    private fun volumeSlide(c: Channel, param: Int) {
        if (param != 0) c.volumeSlide = param
        // ProTracker has no memory for this one.
        val p = if (m.format == Module.Format.MOD) param else c.volumeSlide
        c.voice.volume = slid(c.voice.volume, p, true)
    }

    private fun retrigVolume(v: Int, change: Int): Int = when (change) {
        1 -> v - 1
        2 -> v - 2
        3 -> v - 4
        4 -> v - 8
        5 -> v - 16
        6 -> v * 2 / 3
        7 -> v / 2
        9 -> v + 1
        10 -> v + 2
        11 -> v + 4
        12 -> v + 8
        13 -> v + 16
        14 -> v * 3 / 2
        15 -> v * 2
        else -> v
    }.coerceIn(0, 64)

    // --------------------------------------------------------------- a tick

    /** Envelopes, fade and the tick's offsets, turned into what the mixer uses. [c] null: a background voice. */
    private fun settle(c: Channel?, v: Voice) {
        val s = v.sample ?: return
        val ins = v.instrument
        var level = 1f
        var pan = v.pan
        var bend = c?.pitchOffset ?: 0.0

        ins?.volume?.let { env ->
            level *= env.at(v.volumeTick) / 64f
            if (env.ended(v.volumeTick, v.held)) {
                // The envelope is over: silence ends the note, anything else starts the fade.
                if (env.values.last() == 0) v.sample = null else if (m.format == Module.Format.IT) v.fading = true
            }
            v.volumeTick = env.next(v.volumeTick, v.held)
        }
        ins?.panning?.let { env ->
            val offset = env.at(v.panTick) - 32
            pan = (pan + offset * (128 - abs(pan - 128)) / 32f).toInt().coerceIn(0, 255)
            v.panTick = env.next(v.panTick, v.held)
        }
        ins?.pitch?.let { env ->
            // Half semitones, 32 of them each way.
            val half = env.at(v.pitchTick)
            bend -= if (m.linear) half * 32.0 else v.period * (1.0 - 2.0.pow(-half / 24.0))
            v.pitchTick = env.next(v.pitchTick, v.held)
        }
        if (s.vibratoDepth > 0 && s.vibratoRate > 0) {
            val sweep = if (s.vibratoSweep == 0) 1.0 else {
                v.vibratoGrown++
                if (m.format == Module.Format.XM) minOf(1.0, v.vibratoGrown.toDouble() / s.vibratoSweep)
                else minOf(1.0, v.vibratoGrown * s.vibratoSweep / (256.0 * maxOf(1, s.vibratoDepth)))
            }
            bend += wave(s.vibratoType, v.vibratoPhase shr 2) * s.vibratoDepth * 4 * sweep
            v.vibratoPhase = (v.vibratoPhase + s.vibratoRate) and 255
        }
        if (v.fading && ins != null) {
            v.fade = (v.fade - ins.fade).coerceAtLeast(0f)
        }
        if (v.sample == null) return

        var volume = (v.volume + (c?.volumeOffset ?: 0)).coerceIn(0, 64) / 64f
        if (c?.muted == true) volume = 0f
        val channel = (c?.volume ?: 64) / 64f
        val all = volume * channel * level * v.fade * (s.gain / 64f) * ((ins?.gain ?: 128) / 128f) * (global / 128f)
        v.left = all * minOf(1f, (255 - pan) / 127.5f)
        v.right = all * minOf(1f, pan / 127.5f)
        var f = frequency(v.period + bend)
        if (c != null && c.semitones != 0) f *= 2.0.pow(c.semitones / 12.0)
        v.step = (f / rate).coerceIn(0.0, 64.0)
    }

    private companion object {
        const val CHUNK = 512
        const val BACKGROUND = 48
        const val AMIGA = 14317056.0
        val LN2 = ln(2.0)
    }
}
