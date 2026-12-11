package com.example.datapad.sdr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** What the spectrum views get, about 20 times a second. [db] is a copy: keep it. */
class SdrFrame(
    val centerHz: Long,
    val rateHz: Int,
    val tunedHz: Long,
    val bandwidthHz: Int,
    /** Bins from the lowest frequency of the band to the highest, in dB below a full-scale signal (0 at the top). */
    val db: FloatArray,
    val levelDb: Float,
    val open: Boolean,
    val simulated: Boolean,
)

/** Where the sound goes. */
interface AudioSink {
    fun write(pcm: ShortArray, count: Int)
    fun close()
}

/** The phone's speaker, 32 kHz mono. */
class TrackSink : AudioSink {
    private val track: AudioTrack
    init {
        val min = AudioTrack.getMinBufferSize(Channel.AUDIO_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Channel.AUDIO_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, Channel.AUDIO_RATE / 2 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
    }

    override fun write(pcm: ShortArray, count: Int) {
        track.write(pcm, 0, count)
    }

    override fun close() {
        try { track.stop() } catch (_: IllegalStateException) {}
        track.release()
    }
}

/**
 * Puts the speaker on a thread of its own. A phone's audio path takes sound in
 * bursts (a 2013 Note 3 let one write() wait a quarter of a second, every two
 * seconds), and the receiver thread that makes the spectrum frames must never
 * wait for it. A short queue absorbs the burst; if it ever backs up the oldest
 * sound is dropped, so the radio stays live instead of lagging behind.
 */
class ThreadedSink(private val inner: AudioSink, private val maxBlocks: Int = 24) : AudioSink {
    private class Block(val pcm: ShortArray, val count: Int)

    private val queue = java.util.concurrent.ArrayBlockingQueue<Block>(maxBlocks)
    @Volatile private var running = true
    private val thread = Thread({
        try {
            while (running) {
                val b = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                inner.write(b.pcm, b.count)
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        }
    }, "sdr-audio").apply { isDaemon = true; start() }

    override fun write(pcm: ShortArray, count: Int) {
        val block = Block(pcm.copyOf(count), count)
        while (!queue.offer(block)) queue.poll()
    }

    override fun close() {
        running = false
        thread.interrupt()
        try { thread.join(500) } catch (_: InterruptedException) {}
        inner.close()
    }
}

/**
 * The receiver: one per app, owned by the main RADIO area. It reads I/Q from a
 * source on a thread of its own, hands the band to the spectrum views and the
 * tuned channel to the speaker. Everything else about the radio is a setting.
 *
 * Settings are one immutable [Settings] value, replaced whole, so the thread
 * sees either the old or the new and never half of a change. Listeners are
 * called on the receiver's thread (frames) or whichever thread changed
 * something (settings, status): they hand off, never block.
 */
class SdrReceiver(
    private val sinkFactory: () -> AudioSink = { ThreadedSink(TrackSink()) },
    private val sourceFactory: (Settings) -> IqSource = { s ->
        if (s.simulated) SimSource() else RtlTcpSource(s.host, s.port)
    },
) {

    enum class Status(val label: String) { OFF("OFF"), CONNECTING("CONNECTING"), ON("ON"), ERROR("ERROR") }

    data class Settings(
        /** The frequency being listened to. */
        val freqHz: Long = 98_100_000L,
        /** What the hardware is tuned to; the channel sits [freqHz] - [centerHz] away from it, off the dongle's DC spike. */
        val centerHz: Long = 98_100_000L - OFFSET_HZ,
        val mode: Mode = Mode.WFM,
        val bandwidthHz: Int = Mode.WFM.defaultWidth,
        val gainAuto: Boolean = true,
        /** Tuner gain in dB when [gainAuto] is off. */
        val gainDb: Int = 30,
        val ppm: Int = 0,
        val squelchOn: Boolean = false,
        val squelchDb: Int = -40,
        /** 0..100. */
        val volume: Int = 70,
        val simulated: Boolean = true,
        val host: String = "127.0.0.1",
        val port: Int = 1234,
    )

    @Volatile var settings = Settings(); private set
    @Volatile var status = Status.OFF; private set
    /** Why the status is ERROR. */
    @Volatile var problem = ""; private set
    @Volatile var sourceName = ""; private set
    @Volatile var simulatedNow = false; private set

    /** The latest frame, for a view that was not there when it came. */
    @Volatile var lastFrame: SdrFrame? = null; private set

    val power: Boolean get() = status == Status.CONNECTING || status == Status.ON

    /** The area (an ADS-B panel) that has the dongle to itself: every other radio area is halted meanwhile. -1 for none. */
    @Volatile var dongleOwner = -1; private set

    fun claimDongle(areaId: Int) {
        if (dongleOwner == areaId) return
        dongleOwner = areaId
        changed()
    }

    fun releaseDongle(areaId: Int) {
        if (dongleOwner != areaId) return
        dongleOwner = -1
        changed()
    }

    /** A real dongle is configured (not the simulation) and the radio is working with it. */
    val busy: Boolean get() = power && !settings.simulated

    private val frameListeners = CopyOnWriteArrayList<(SdrFrame) -> Unit>()
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    private var worker: Thread? = null
    @Volatile private var current: IqSource? = null
    private var generation = 0

    fun addFrameListener(l: (SdrFrame) -> Unit): AutoCloseable {
        frameListeners += l
        return AutoCloseable { frameListeners -= l }
    }

    /** Settings or status changed. */
    fun addChangeListener(l: () -> Unit): AutoCloseable {
        changeListeners += l
        return AutoCloseable { changeListeners -= l }
    }

    private fun changed() {
        for (l in changeListeners) l()
    }

    @Synchronized
    fun update(f: (Settings) -> Settings) {
        val n = f(settings)
        if (n == settings) return
        settings = n
        changed()
    }

    /**
     * Listens to [hz]. Near the hardware's centre only the channel moves; too
     * far, the hardware retunes too, to a frequency [OFFSET_HZ] below.
     */
    fun tune(hz: Long) {
        val f = hz.coerceIn(MIN_HZ, MAX_HZ)
        update {
            val inBand = Math.abs(f - it.centerHz) < RATE * 0.35
            it.copy(freqHz = f, centerHz = if (inBand) it.centerHz else f - OFFSET_HZ)
        }
    }

    /** Picks a mode and its usual width. */
    fun setMode(m: Mode) = update { it.copy(mode = m, bandwidthHz = m.defaultWidth) }

    /** The next width up (+1) or down (-1) in the mode's list. */
    fun stepWidth(dir: Int) = update {
        val w = it.mode.widths
        val i = (w.indexOf(it.mode.nearest(it.bandwidthHz)) + dir).coerceIn(0, w.size - 1)
        it.copy(bandwidthHz = w[i])
    }

    @Synchronized
    fun setPower(on: Boolean) {
        if (on == power) return
        generation++
        if (on) {
            status = Status.CONNECTING
            problem = ""
            val g = generation
            worker = Thread({ run(g) }, "sdr-receiver").also { it.start() }
        } else {
            status = Status.OFF
            worker?.interrupt()
            worker = null
            // A socket read does not feel an interrupt; closing the source ends it at once.
            current?.close()
        }
        changed()
    }

    private fun warn(m: String) {
        try { Log.w(TAG, m) } catch (_: Throwable) { /* a plain JVM has no log */ }
    }

    private fun run(gen: Int) {
        var source: IqSource? = null
        var sink: AudioSink? = null
        try {
            val first = settings
            source = sourceFactory(first)
            current = source
            source.open()
            sink = sinkFactory()
            synchronized(this) {
                if (generation != gen) return
                status = Status.ON
                sourceName = source.name
                simulatedNow = source.simulated
            }
            changed()

            val channel = Channel()
            val spectrum = IqSpectrum(FFT_SIZE)
            val iq = FloatArray(2 * BLOCK)
            var pcm = ShortArray(BLOCK)
            var applied: Settings? = null
            var blocks = 0
            while (generation == gen) {
                val s = settings
                if (s !== applied) {
                    val a = applied
                    if (a == null || a.centerHz != s.centerHz) source.setCenter(s.centerHz)
                    if (a == null || a.gainAuto != s.gainAuto || a.gainDb != s.gainDb) source.setGain(s.gainAuto, s.gainDb * 10)
                    if (a == null || a.ppm != s.ppm) source.setPpm(s.ppm)
                    channel.configure(s.mode, s.bandwidthHz, (s.freqHz - s.centerHz).toInt(), s.squelchOn, s.squelchDb.toFloat())
                    applied = s
                }
                source.read(iq, BLOCK)
                if (++blocks % FRAME_EVERY == 0) {
                    val db = FloatArray(FFT_SIZE)
                    spectrum.compute(iq, db)
                    val f = SdrFrame(s.centerHz, RATE, s.freqHz, s.bandwidthHz, db, channel.levelDb, channel.open, source.simulated)
                    lastFrame = f
                    for (l in frameListeners) l(f)
                }
                val n = channel.process(iq, BLOCK)
                if (pcm.size < n) pcm = ShortArray(n)
                val gain = s.volume / 100f * 32767f
                val out = channel.audio
                for (k in 0 until n) pcm[k] = (out[k] * gain).toInt().coerceIn(-32768, 32767).toShort()
                if (n > 0) sink.write(pcm, n)
            }
        } catch (e: IOException) {
            warn("receiver: $e")
            synchronized(this) {
                if (generation == gen) {
                    status = Status.ERROR
                    problem = (e.message ?: "NO CONNECTION").uppercase()
                    generation++
                }
            }
        } catch (e: Exception) {
            warn("receiver failed: $e")
            synchronized(this) {
                if (generation == gen) {
                    status = Status.ERROR
                    problem = "RECEIVER FAILED"
                    generation++
                }
            }
        } finally {
            try { source?.close() } catch (_: Exception) {}
            try { sink?.close() } catch (_: Exception) {}
            synchronized(this) { if (generation == gen && status != Status.ERROR) status = Status.OFF }
            lastFrame = null
            changed()
        }
    }

    companion object {
        private const val TAG = "SdrReceiver"

        /** 1.024 mega-samples a second: 4 and 32 divide it into the channel rates the demodulators use. */
        const val RATE = 1_024_000
        const val FFT_SIZE = 1024
        /** 16384 samples: 16 ms of band per block. */
        const val BLOCK = 16_384
        /** A frame of spectrum every this many blocks: about 20 a second. */
        const val FRAME_EVERY = 3
        /** The hardware sits this far below the channel when it retunes, away from the dongle's own spike at its centre. */
        const val OFFSET_HZ = 200_000L
        const val MIN_HZ = 24_000L
        const val MAX_HZ = 1_766_000_000L
    }
}
