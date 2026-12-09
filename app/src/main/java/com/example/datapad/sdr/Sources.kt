package com.example.datapad.sdr

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Where I/Q samples come from. Everything here may block; the receiver's thread calls it. */
interface IqSource {
    /** What to call it on screen. */
    val name: String

    /** True for a made-up signal: the screen says so wherever it shows the radio. */
    val simulated: Boolean

    @Throws(IOException::class)
    fun open()

    fun setCenter(hz: Long)

    /** [tenthsDb] is the tuner's gain in tenths of a dB when [auto] is false. */
    fun setGain(auto: Boolean, tenthsDb: Int)

    fun setPpm(ppm: Int)

    /** Fills [count] complex samples (interleaved, -1..1) at [SdrReceiver.RATE]. Blocks until they are there. */
    @Throws(IOException::class)
    fun read(out: FloatArray, count: Int)

    fun close()
}

/**
 * A made-up band, so the radio can be tried with no dongle: a few stations at
 * fixed frequencies (broadcast FM, airband AM, narrow FM and a single
 * sideband) over a floor of noise. It runs at the real sample rate. Gain and
 * correction do nothing. Whatever it shows is captioned SIMULATED.
 */
class SimSource(private val realTime: Boolean = true) : IqSource {

    class Station(val hz: Double, val mode: Mode, val toneHz: Double, val level: Float)

    override val name = "SIMULATED"
    override val simulated = true

    @Volatile private var center = 100_000_000.0
    private var startNs = 0L
    private var produced = 0L
    private var seed = 12345L
    private val phase = DoubleArray(STATIONS.size)
    private val tonePhase = DoubleArray(STATIONS.size)

    override fun open() {
        startNs = System.nanoTime()
        produced = 0
    }

    override fun setCenter(hz: Long) { center = hz.toDouble() }
    override fun setGain(auto: Boolean, tenthsDb: Int) = Unit
    override fun setPpm(ppm: Int) = Unit

    private fun noise(): Float {
        // A cheap generator is plenty for a noise floor; the sum of two is bell-shaped enough.
        seed = seed * 6364136223846793005L + 1442695040888963407L
        val a = ((seed ushr 33).toInt() and 0xFFFF) / 65535f - 0.5f
        seed = seed * 6364136223846793005L + 1442695040888963407L
        val b = ((seed ushr 33).toInt() and 0xFFFF) / 65535f - 0.5f
        return (a + b) * NOISE
    }

    override fun read(out: FloatArray, count: Int) {
        for (s in 0 until count) {
            out[2 * s] = noise()
            out[2 * s + 1] = noise()
        }
        val rate = SdrReceiver.RATE.toDouble()
        for ((n, st) in STATIONS.withIndex()) {
            val off = st.hz - center
            if (Math.abs(off) > rate / 2 - 20_000) continue
            var ph = phase[n]
            var tp = tonePhase[n]
            val tstep = 2 * PI * st.toneHz / rate
            val lvl = st.level
            when (st.mode) {
                Mode.WFM, Mode.NFM -> {
                    val dev = if (st.mode == Mode.WFM) 50_000.0 else 3_000.0
                    val pstep = 2 * PI * off / rate
                    val dstep = 2 * PI * dev / rate
                    for (s in 0 until count) {
                        ph += pstep + dstep * sinT(tp)
                        tp += tstep
                        out[2 * s] += lvl * cosT(ph)
                        out[2 * s + 1] += lvl * sinT(ph)
                    }
                }
                Mode.AM -> {
                    val w = 2 * PI * off / rate
                    for (s in 0 until count) {
                        ph += w
                        val env = lvl * (1f + 0.5f * sinT(tp))
                        tp += tstep
                        out[2 * s] += env * cosT(ph)
                        out[2 * s + 1] += env * sinT(ph)
                    }
                }
                Mode.USB, Mode.LSB -> {
                    // A single sideband tone is one carrier off the suppressed one.
                    val w = 2 * PI * (off + if (st.mode == Mode.USB) st.toneHz else -st.toneHz) / rate
                    for (s in 0 until count) {
                        ph += w
                        out[2 * s] += lvl * cosT(ph)
                        out[2 * s + 1] += lvl * sinT(ph)
                    }
                }
            }
            phase[n] = ph % (2 * PI)
            tonePhase[n] = tp % (2 * PI)
        }
        // Keep to real time, so the screen and the sound move at the right pace.
        produced += count
        val due = startNs + produced * 1_000_000_000L / SdrReceiver.RATE
        val wait = due - System.nanoTime()
        if (realTime && wait > 1_000_000L) {
            try { Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt()) } catch (e: InterruptedException) { throw IOException("STOPPED") }
        }
    }

    override fun close() = Unit

    /** Table sine and cosine: a 2013 phone cannot afford a double-precision sin() per sample per station. */
    private fun sinT(x: Double): Float = TABLE[((x * TABLE_SCALE).toLong().toInt()) and TABLE_MASK]
    private fun cosT(x: Double): Float = TABLE[((x * TABLE_SCALE).toLong().toInt() + TABLE_QUARTER) and TABLE_MASK]

    companion object {
        private const val TABLE_SIZE = 16384
        private const val TABLE_MASK = TABLE_SIZE - 1
        private const val TABLE_QUARTER = TABLE_SIZE / 4
        private const val TABLE_SCALE = TABLE_SIZE / (2 * PI)
        private val TABLE = FloatArray(TABLE_SIZE) { sin(2 * PI * it / TABLE_SIZE).toFloat() }
        const val NOISE = 0.004f
        val STATIONS = listOf(
            Station(88_000_000.0, Mode.WFM, 1000.0, 0.25f),
            Station(94_500_000.0, Mode.WFM, 700.0, 0.25f),
            Station(98_100_000.0, Mode.WFM, 440.0, 0.2f),
            Station(121_500_000.0, Mode.AM, 500.0, 0.2f),
            Station(127_000_000.0, Mode.AM, 800.0, 0.15f),
            Station(144_200_000.0, Mode.USB, 1000.0, 0.2f),
            Station(145_500_000.0, Mode.NFM, 1200.0, 0.2f),
            Station(162_400_000.0, Mode.NFM, 600.0, 0.2f),
        )
    }
}

/**
 * An RTL-SDR reached through rtl_tcp, the small server that hands a dongle's
 * 8-bit I/Q out over TCP. On the phone itself, an app such as "RTL-SDR
 * driver" runs it on 127.0.0.1 with the dongle on the USB OTG port; on a
 * network it can be any machine with a dongle and rtl_tcp running.
 *
 * The protocol: the server opens with 12 bytes ("RTL0", the tuner type, the
 * number of gains), then streams unsigned bytes, I then Q. To the server go
 * commands of five bytes: one for what, four (big endian) for the value.
 */
class RtlTcpSource(private val host: String, private val port: Int) : IqSource {

    override val name = "RTL-TCP $host:$port"
    override val simulated = false

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private var bytes = ByteArray(0)

    /** The tuner the server reported: 5 is an R820T. */
    var tuner = 0; private set

    override fun open() {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), 4_000)
            s.soTimeout = 4_000
            s.tcpNoDelay = true
            val i = DataInputStream(s.getInputStream())
            val head = ByteArray(12)
            i.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "RTL0") throw IOException("NOT AN RTL-TCP SERVER")
            tuner = head[7].toInt()
            socket = s
            input = i
            output = s.getOutputStream()
            command(CMD_RATE, SdrReceiver.RATE)
        } catch (e: IOException) {
            try { s.close() } catch (_: IOException) {}
            throw e
        }
    }

    @Synchronized
    private fun command(what: Int, value: Int) {
        val o = output ?: return
        try {
            o.write(byteArrayOf(
                what.toByte(),
                (value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte(),
            ))
            o.flush()
        } catch (_: IOException) {
            // The read fails on a dead link, and says so.
        }
    }

    override fun setCenter(hz: Long) = command(CMD_FREQ, hz.toInt())

    override fun setGain(auto: Boolean, tenthsDb: Int) {
        command(CMD_GAIN_MODE, if (auto) 0 else 1)
        if (!auto) command(CMD_GAIN, tenthsDb)
    }

    override fun setPpm(ppm: Int) = command(CMD_PPM, ppm)

    override fun read(out: FloatArray, count: Int) {
        val i = input ?: throw IOException("NOT OPEN")
        if (bytes.size < 2 * count) bytes = ByteArray(2 * count)
        i.readFully(bytes, 0, 2 * count)
        for (k in 0 until 2 * count) out[k] = ((bytes[k].toInt() and 0xFF) - 127.5f) / 127.5f
    }

    override fun close() {
        try { socket?.close() } catch (_: IOException) {}
        socket = null
        input = null
        output = null
    }

    companion object {
        const val CMD_FREQ = 0x01
        const val CMD_RATE = 0x02
        const val CMD_GAIN_MODE = 0x03
        const val CMD_GAIN = 0x04
        const val CMD_PPM = 0x05
    }
}
