package com.example.datapad.sdr

import java.net.ServerSocket
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SdrTest {

    /** Runs the simulated band through a channel tuned to [hz]; about [seconds] of audio (the first 0.3 s dropped). */
    private fun listen(hz: Long, mode: Mode, bw: Int = mode.defaultWidth, sql: Boolean = false, sqlDb: Float = -40f, seconds: Double = 1.0): FloatArray {
        val center = hz - SdrReceiver.OFFSET_HZ
        val src = SimSource(realTime = false)
        src.open()
        src.setCenter(center)
        val ch = Channel()
        ch.configure(mode, bw, SdrReceiver.OFFSET_HZ.toInt(), sql, sqlDb)
        val iq = FloatArray(2 * SdrReceiver.BLOCK)
        val out = ArrayList<Float>()
        val blocks = (seconds * SdrReceiver.RATE / SdrReceiver.BLOCK).toInt() + 20
        for (b in 0 until blocks) {
            src.read(iq, SdrReceiver.BLOCK)
            val n = ch.process(iq, SdrReceiver.BLOCK)
            for (k in 0 until n) out.add(ch.audio[k])
        }
        return out.drop((0.3 * Channel.AUDIO_RATE).toInt()).toFloatArray()
    }

    /** The amplitude of the [hz] component of [x] sampled at the audio rate. */
    private fun tone(x: FloatArray, hz: Double): Double {
        var re = 0.0
        var im = 0.0
        for (k in x.indices) {
            val w = 2 * PI * hz * k / Channel.AUDIO_RATE
            re += x[k] * cos(w)
            im += x[k] * sin(w)
        }
        return 2 * sqrt(re * re + im * im) / x.size
    }

    private fun rms(x: FloatArray) = sqrt(x.fold(0.0) { a, v -> a + v * v } / x.size)

    @Test
    fun wideFmGivesBackItsTone() {
        val a = listen(98_100_000, Mode.WFM)
        assertTrue("440 Hz ${tone(a, 440.0)}", tone(a, 440.0) in 0.4..0.9)
        // Nothing else in the passband is anywhere near it.
        assertTrue(tone(a, 1000.0) < tone(a, 440.0) / 10)
        assertTrue(tone(a, 2300.0) < tone(a, 440.0) / 10)
    }

    @Test
    fun theNeighbouringStationIsNotHeard() {
        // 94.5 MHz carries 700 Hz; tuned to 98.1 MHz, none of it should come through.
        val a = listen(98_100_000, Mode.WFM)
        assertTrue(tone(a, 700.0) < 0.02)
    }

    @Test
    fun amGivesBackItsTone() {
        val a = listen(121_500_000, Mode.AM)
        assertTrue("500 Hz ${tone(a, 500.0)}", tone(a, 500.0) > 0.15)
        assertTrue(tone(a, 1500.0) < tone(a, 500.0) / 10)
    }

    @Test
    fun narrowFmGivesBackItsTone() {
        val a = listen(145_500_000, Mode.NFM)
        assertTrue("1200 Hz ${tone(a, 1200.0)}", tone(a, 1200.0) in 0.35..0.8)
        assertTrue(tone(a, 2400.0) < tone(a, 1200.0) / 5)
    }

    @Test
    fun upperSidebandHearsUsbAndNotLsb() {
        // The gain follows the loudest thing in the channel, so judge by the channel's power ahead of it.
        fun level(m: Mode): Float {
            val src = SimSource(realTime = false)
            src.open(); src.setCenter(144_200_000L - SdrReceiver.OFFSET_HZ)
            val ch = Channel()
            ch.configure(m, m.defaultWidth, SdrReceiver.OFFSET_HZ.toInt(), false, -40f)
            val iq = FloatArray(2 * SdrReceiver.BLOCK)
            repeat(30) { src.read(iq, SdrReceiver.BLOCK); ch.process(iq, SdrReceiver.BLOCK) }
            return ch.levelDb
        }
        val usb = level(Mode.USB)
        val lsb = level(Mode.LSB)
        assertTrue("USB $usb", usb > -20f)
        assertTrue("USB $usb vs LSB $lsb", usb - lsb > 30f)
        // And what it hears is the tone.
        assertTrue(tone(listen(144_200_000, Mode.USB), 1000.0) > 0.1)
    }

    @Test
    fun squelchMutesAnEmptyChannelAndLetsAStationThrough() {
        // 110 MHz has nothing on it.
        val quiet = listen(110_000_000, Mode.WFM, sql = true, sqlDb = -40f)
        assertTrue("quiet ${rms(quiet)}", rms(quiet) < 0.01)
        val open = listen(98_100_000, Mode.WFM, sql = true, sqlDb = -40f)
        assertTrue("open ${rms(open)}", rms(open) > 0.2)
        // With the squelch off the empty channel hisses.
        val hiss = listen(110_000_000, Mode.WFM)
        assertTrue("hiss ${rms(hiss)}", rms(hiss) > 0.02)
    }

    @Test
    fun theLevelReadsLowOnNoiseAndHighOnAStation() {
        fun level(hz: Long): Float {
            val src = SimSource(realTime = false)
            src.open(); src.setCenter(hz - SdrReceiver.OFFSET_HZ)
            val ch = Channel()
            ch.configure(Mode.WFM, 180_000, SdrReceiver.OFFSET_HZ.toInt(), false, -40f)
            val iq = FloatArray(2 * SdrReceiver.BLOCK)
            repeat(20) { src.read(iq, SdrReceiver.BLOCK); ch.process(iq, SdrReceiver.BLOCK) }
            return ch.levelDb
        }
        assertTrue(level(98_100_000) > -20f)
        assertTrue(level(110_000_000) < -50f)
    }

    @Test
    fun aToneShowsAtItsFrequencyInTheSpectrum() {
        val n = 1024
        val iq = FloatArray(2 * n)
        val off = 100_000.0
        for (i in 0 until n) {
            val w = 2 * PI * off * i / SdrReceiver.RATE
            iq[2 * i] = (0.5 * cos(w)).toFloat()
            iq[2 * i + 1] = (0.5 * sin(w)).toFloat()
        }
        val db = FloatArray(n)
        IqSpectrum(n).compute(iq, db)
        val peak = db.indices.maxByOrNull { db[it] }!!
        // Bin n/2 is the centre; 100 kHz of 1.024 MHz is 100 bins up.
        assertEquals(n / 2 + 100, peak)
        // Half of full scale is -6 dB.
        assertEquals(-6f, db[peak], 1.5f)
        // Far from the tone the floor is far down.
        assertTrue(db[100] < db[peak] - 60f)
    }

    @Test
    fun tuningNearTheCentreMovesOnlyTheChannel() {
        val r = SdrReceiver()
        r.tune(98_100_000)
        val center = r.settings.centerHz
        assertEquals(98_100_000L - SdrReceiver.OFFSET_HZ, center)
        r.tune(98_200_000)
        assertEquals(98_200_000L, r.settings.freqHz)
        assertEquals(center, r.settings.centerHz)
        r.tune(101_000_000)
        assertEquals(101_000_000L - SdrReceiver.OFFSET_HZ, r.settings.centerHz)
        r.tune(5)
        assertEquals(SdrReceiver.MIN_HZ, r.settings.freqHz)
    }

    @Test
    fun bandwidthStepsStayInTheModesList() {
        val r = SdrReceiver()
        r.setMode(Mode.AM)
        assertEquals(9_000, r.settings.bandwidthHz)
        r.stepWidth(1)
        assertEquals(12_000, r.settings.bandwidthHz)
        r.stepWidth(1)
        assertEquals(12_000, r.settings.bandwidthHz)
        repeat(10) { r.stepWidth(-1) }
        assertEquals(3_000, r.settings.bandwidthHz)
    }

    @Test
    fun rtlTcpSpeaksTheProtocol() {
        val server = ServerSocket(0)
        val got = ArrayList<List<Int>>()
        val t = Thread {
            server.accept().use { s ->
                s.getOutputStream().write(byteArrayOf('R'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte(), '0'.code.toByte(), 0, 0, 0, 5, 0, 0, 0, 29))
                val inp = s.getInputStream()
                repeat(2) { got.add(ByteArray(5).also { b -> var o = 0; while (o < 5) o += inp.read(b, o, 5 - o) }.map { it.toInt() and 0xFF }) }
                // Four samples: the extremes and the middle.
                s.getOutputStream().write(byteArrayOf(0, 255.toByte(), 127, 128.toByte(), 0, 0, 0, 0))
                s.getOutputStream().flush()
                Thread.sleep(300)
            }
        }
        t.start()
        val src = RtlTcpSource("127.0.0.1", server.localPort)
        src.open()
        assertEquals(5, src.tuner)
        src.setCenter(98_000_000L)
        val out = FloatArray(8)
        src.read(out, 4)
        src.close()
        t.join(2000)
        server.close()
        // The sample rate first, then the frequency, each in five bytes: what, then four big-endian.
        assertEquals(0x02, got[0][0])
        assertEquals(1_024_000, (got[0][1] shl 24) or (got[0][2] shl 16) or (got[0][3] shl 8) or got[0][4])
        assertEquals(0x01, got[1][0])
        assertEquals(98_000_000, (got[1][1] shl 24) or (got[1][2] shl 16) or (got[1][3] shl 8) or got[1][4])
        assertEquals(-1f, out[0], 0.01f)
        assertEquals(1f, out[1], 0.01f)
        assertEquals(0f, out[2], 0.01f)
        assertEquals(0f, out[3], 0.01f)
    }

    @Test
    fun rtlTcpRefusesAnythingElse() {
        val server = ServerSocket(0)
        val t = Thread { server.accept().use { it.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); Thread.sleep(200) } }
        t.start()
        val src = RtlTcpSource("127.0.0.1", server.localPort)
        try {
            src.open()
            org.junit.Assert.fail("should have refused")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!, e.message!!.contains("NOT AN RTL-TCP"))
        }
        server.close()
    }

    @Test
    fun theReceiverRunsAndStops() {
        val heard = java.util.concurrent.atomic.AtomicInteger()
        val sink = object : AudioSink {
            override fun write(pcm: ShortArray, count: Int) { heard.addAndGet(count) }
            override fun close() {}
        }
        val r = SdrReceiver({ sink }, { SimSource(realTime = false) })
        val frames = java.util.concurrent.atomic.AtomicInteger()
        var last: SdrFrame? = null
        r.addFrameListener { frames.incrementAndGet(); last = it }
        r.setPower(true)
        val end = System.currentTimeMillis() + 5000
        while (frames.get() < 5 && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(SdrReceiver.Status.ON, r.status)
        assertTrue(frames.get() >= 5)
        assertTrue(heard.get() > 0)
        assertEquals(SdrReceiver.FFT_SIZE, last!!.db.size)
        assertTrue(last!!.simulated)
        r.setPower(false)
        val end2 = System.currentTimeMillis() + 5000
        while (r.status != SdrReceiver.Status.OFF && System.currentTimeMillis() < end2) Thread.sleep(10)
        assertEquals(SdrReceiver.Status.OFF, r.status)
    }

    @Test
    fun aDeadServerIsAnErrorNotACrash() {
        val port = ServerSocket(0).use { it.localPort } // closed again at once: nobody listens
        val r = SdrReceiver({ object : AudioSink { override fun write(pcm: ShortArray, count: Int) {}; override fun close() {} } })
        r.update { it.copy(simulated = false, host = "127.0.0.1", port = port) }
        r.setPower(true)
        val end = System.currentTimeMillis() + 8000
        while (r.status == SdrReceiver.Status.CONNECTING && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals(SdrReceiver.Status.ERROR, r.status)
        assertTrue(r.problem.isNotEmpty())
    }
}
