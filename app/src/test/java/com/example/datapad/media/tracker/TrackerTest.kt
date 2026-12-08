package com.example.datapad.media.tracker

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Each format is built here byte by byte, with one square wave playing middle C. */
class TrackerTest {

    private class Bytes(size: Int) {
        val b = ByteArray(size)
        fun u8(at: Int, v: Int) = apply { b[at] = v.toByte() }
        fun u16(at: Int, v: Int) = apply { u8(at, v); u8(at + 1, v shr 8) }
        fun u32(at: Int, v: Int) = apply { u16(at, v); u16(at + 2, v shr 16) }
        fun be16(at: Int, v: Int) = apply { u8(at, v shr 8); u8(at + 1, v) }
        fun text(at: Int, s: String) = apply { s.forEachIndexed { i, c -> u8(at + i, c.code) } }
    }

    /** 32 samples a cycle: at 8363 Hz that is 261 Hz, middle C. */
    private fun square(i: Int) = if (i % 32 < 16) 100 else -100

    private fun mod(): ByteArray {
        val o = Bytes(1084 + 1024 + 64)
        o.text(0, "test")
        o.be16(20 + 22, 32) // 64 bytes of sample
        o.u8(20 + 25, 64)
        o.be16(20 + 28, 32) // looped whole
        o.u8(950, 1)
        o.text(1080, "M.K.")
        // Row 0, channel 0: period 428, sample 1.
        o.u8(1084, 1)
        o.u8(1085, 0xAC)
        o.u8(1086, 0x10)
        for (i in 0 until 64) o.u8(1084 + 1024 + i, square(i))
        return o.b
    }

    private fun s3m(): ByteArray {
        val o = Bytes(1024)
        o.text(0, "test")
        o.u8(28, 0x1A)
        o.u8(29, 16)
        o.u16(32, 2) // orders
        o.u16(34, 1) // instruments
        o.u16(36, 1) // patterns
        o.u16(42, 2) // unsigned samples
        o.text(44, "SCRM")
        o.u8(48, 64)
        o.u8(49, 6)
        o.u8(50, 125)
        o.u8(51, 0xB0)
        for (i in 0 until 32) o.u8(64 + i, if (i == 0) 0 else 255)
        o.u8(96, 0)
        o.u8(97, 255)
        o.u16(98, 0x10) // instrument at 0x100
        o.u16(100, 0x20) // pattern at 0x200
        o.u8(0x100, 1)
        o.u16(0x100 + 14, 0x30) // data at 0x300
        o.u32(0x100 + 16, 64)
        o.u32(0x100 + 24, 64)
        o.u8(0x100 + 28, 64)
        o.u8(0x100 + 31, 1)
        o.u32(0x100 + 32, 8363)
        var at = 0x202
        o.u8(at++, 32) // note and instrument, channel 0
        o.u8(at++, 0x40) // C-4
        o.u8(at++, 1)
        for (row in 0 until 64) o.u8(at++, 0)
        for (i in 0 until 64) o.u8(0x300 + i, square(i) + 128)
        return o.b
    }

    private fun xm(): ByteArray {
        val patternAt = 60 + 276
        val packed = 5 + 63
        val instrumentAt = patternAt + 9 + packed
        val o = Bytes(instrumentAt + 263 + 40 + 64)
        o.text(0, "Extended Module: test")
        o.u8(37, 0x1A)
        o.u32(60, 276)
        o.u16(64, 1) // length
        o.u16(68, 2) // channels
        o.u16(70, 1) // patterns
        o.u16(72, 1) // instruments
        o.u16(74, 1) // linear
        o.u16(76, 6)
        o.u16(78, 125)
        o.u32(patternAt, 9)
        o.u16(patternAt + 5, 32) // rows
        o.u16(patternAt + 7, packed)
        var at = patternAt + 9
        o.u8(at++, 0x83) // note and instrument
        o.u8(at++, 49)
        o.u8(at++, 1)
        o.u8(at++, 0x80)
        o.u8(at++, 0x80)
        for (i in 0 until 63) o.u8(at++, 0x80)
        o.u32(instrumentAt, 263)
        o.u16(instrumentAt + 27, 1)
        o.u32(instrumentAt + 29, 40)
        val sample = instrumentAt + 263
        o.u32(sample, 64)
        o.u32(sample + 8, 64)
        o.u8(sample + 12, 64)
        o.u8(sample + 14, 1)
        o.u8(sample + 15, 128)
        var was = 0
        for (i in 0 until 64) {
            o.u8(sample + 40 + i, square(i) - was) // stored as differences
            was = square(i)
        }
        return o.b
    }

    private fun it(compressed: Boolean): ByteArray {
        val o = Bytes(2048)
        o.text(0, "IMPM")
        o.text(4, "test")
        o.u16(32, 2) // orders
        o.u16(36, 1) // samples
        o.u16(38, 1) // patterns
        o.u16(40, 0x214)
        o.u16(42, 0x214)
        o.u16(44, 1 or 8) // stereo, linear, no instruments
        o.u8(48, 128)
        o.u8(49, 48)
        o.u8(50, 6)
        o.u8(51, 125)
        for (i in 0 until 64) {
            o.u8(64 + i, 32)
            o.u8(128 + i, 64)
        }
        o.u8(192, 0)
        o.u8(193, 255)
        o.u32(194, 0x100) // sample header
        o.u32(198, 0x200) // pattern
        o.text(0x100, "IMPS")
        o.u8(0x100 + 17, 64)
        o.u8(0x100 + 18, 1 or 16 or if (compressed) 8 else 0)
        o.u8(0x100 + 19, 64)
        o.u8(0x100 + 46, 1) // signed
        o.u32(0x100 + 48, 64)
        o.u32(0x100 + 56, 64)
        o.u32(0x100 + 60, 8363)
        o.u32(0x100 + 72, 0x400)
        o.u16(0x200 + 2, 32) // rows
        var at = 0x208
        o.u8(at++, 0x81) // channel 1, with a mask
        o.u8(at++, 3)
        o.u8(at++, 60)
        o.u8(at++, 1)
        for (row in 0 until 32) o.u8(at++, 0)
        o.u16(0x200, at - 0x208)
        if (compressed) {
            // Every difference at the full width of nine bits.
            var was = 0
            var bit = 0
            for (i in 0 until 64) {
                val delta = (square(i) - was) and 0xFF
                was = square(i)
                for (k in 0 until 9) {
                    if (delta shr k and 1 != 0) {
                        val byte = 0x402 + bit / 8
                        o.b[byte] = (o.b[byte].toInt() or (1 shl (bit % 8))).toByte()
                    }
                    bit++
                }
            }
            o.u16(0x400, (bit + 7) / 8)
        } else {
            for (i in 0 until 64) o.u8(0x400 + i, square(i))
        }
        return o.b
    }

    private val all get() = mapOf(
        Module.Format.MOD to mod(), Module.Format.S3M to s3m(), Module.Format.XM to xm(), Module.Format.IT to it(false),
    )

    /** How many times a second the left side goes up through zero. */
    private fun pitch(pcm: ShortArray, rate: Int): Double {
        var ups = 0
        for (i in 1 until pcm.size / 2) if (pcm[(i - 1) * 2] <= 0 && pcm[i * 2] > 0) ups++
        return ups * rate / (pcm.size / 2.0)
    }

    @Test fun everyFormatSoundsMiddleC() {
        for ((format, bytes) in all) {
            val m = Module.load(bytes)
            assertEquals(format, m.format)
            assertEquals("test", m.title)
            val out = ShortArray(44100 * 2)
            assertEquals(44100, Engine(m).render(out, 44100))
            assertTrue("$format is silent", out.any { abs(it.toInt()) > 3000 })
            assertEquals("$format pitch", 261.6, pitch(out, 44100), 4.0)
        }
    }

    @Test fun songsEndAndHaveTheRightLength() {
        // At speed 6 and tempo 125 a row is 0.12 s.
        val seconds = mapOf(Module.Format.MOD to 7.68, Module.Format.S3M to 7.68, Module.Format.XM to 3.84, Module.Format.IT to 3.84)
        for ((format, bytes) in all) {
            val wave = ModuleWave(Module.load(bytes))
            assertEquals("$format", seconds.getValue(format), wave.frames / 44100.0, 0.02)
        }
    }

    @Test fun packedItSamplesAreTheSameAsPlain() {
        val plain = Module.load(it(false)).samples[0].data
        assertArrayEquals(plain, Module.load(it(true)).samples[0].data, 0.0001f)
    }

    @Test fun waveReadsTheSameInAnyOrder() {
        val m = Module.load(xm())
        val whole = ByteArray(ModuleWave(m).size.toInt())
        var at = 0
        val first = ModuleWave(m)
        while (at < whole.size) at += first.read(at.toLong(), whole, at, 5000)
        assertEquals("RIFF", String(whole, 0, 4))
        assertEquals(-1, first.read(first.size, ByteArray(8), 0, 8))
        val jumpy = ModuleWave(m)
        for (from in intArrayOf(400_000, 10, 650_000, 0, 123_456)) {
            val piece = ByteArray(3000)
            val n = jumpy.read(from.toLong(), piece, 0, piece.size)
            assertArrayEquals("at $from", whole.copyOfRange(from, from + n), piece.copyOf(n))
        }
    }

    @Test fun rubbishIsRefused() {
        assertThrows(BadModule::class.java) { Module.load(ByteArray(2000) { 7 }) }
        assertThrows(BadModule::class.java) { Module.load(ByteArray(3)) }
    }

    /** Cut short or full of noise, a file may be refused but must never crash the player. */
    @Test fun damagedFilesDoNoHarm() {
        val random = kotlin.random.Random(7)
        for ((_, good) in all) {
            repeat(150) {
                val bytes = good.copyOf(if (it % 3 == 0) random.nextInt(good.size) else good.size)
                repeat(random.nextInt(1, 40)) { if (bytes.isNotEmpty()) bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
                try {
                    val e = Engine(Module.load(bytes))
                    val out = ShortArray(4096)
                    repeat(40) { e.render(out, 2048) }
                } catch (_: BadModule) {
                }
            }
        }
    }

    /** Every effect on every channel, with parameters of all kinds: nothing may throw. */
    @Test fun everyEffectRuns() {
        val random = kotlin.random.Random(11)
        val base = Module.load(xm())
        for (format in Module.Format.values()) {
            val pattern = Pattern(64, 4)
            for (i in pattern.cells.indices) {
                pattern.cells[i] = Cell(
                    note = if (random.nextInt(3) == 0) random.nextInt(24, 96) else if (random.nextInt(20) == 0) Cell.OFF else Cell.NO_NOTE,
                    instrument = random.nextInt(0, 3),
                    fx = Fx.values()[random.nextInt(Fx.values().size)],
                    param = random.nextInt(256),
                    fx2 = Fx.values()[random.nextInt(Fx.values().size)],
                    param2 = random.nextInt(256),
                )
            }
            val m = Module("x", format, 4, intArrayOf(0, 0), listOf(pattern), base.samples, base.instruments, 6, 125, 128,
                random.nextBoolean(), intArrayOf(0, 85, 170, 255))
            val e = Engine(m)
            val out = ShortArray(4096)
            var rounds = 0
            while (e.render(out, 2048) > 0 && rounds < 2000) rounds++
        }
    }
}
