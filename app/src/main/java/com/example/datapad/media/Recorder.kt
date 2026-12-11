package com.example.datapad.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.example.datapad.audio.SpectrumSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

/**
 * The dictaphone: one recording at a time, taken from the shared microphone
 * and written as AAC in an .m4a file in the datapad's Recordings folder. The
 * file carries ".part" until it is complete, so no list shows half of one.
 *
 * Whoever started it ([owner], a tool) is responsible for it: the tool stops
 * it when its area stops, halts or goes away. Encoding runs on its own
 * thread; everything else here is main thread.
 */
class Recorder(context: Context, private val mic: SpectrumSource) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    private val wake = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "datapad:record").apply { setReferenceCounted(false) }

    private class Session(val file: File, val part: File) {
        val queue = LinkedBlockingQueue<ShortArray>()
        @Volatile var rate = 0
        @Volatile var failed = false
        var samples = 0L
        var lease: AutoCloseable? = null
        var thread: Thread? = null
    }

    private var session: Session? = null

    var owner: Any? = null
        private set

    val recording: Boolean get() = session != null

    private var startedAt = 0L

    val elapsedMs: Long get() = if (recording) SystemClock.elapsedRealtime() - startedAt else 0

    private val tick = object : Runnable {
        override fun run() {
            if (session?.failed == true) stop() else changed()
            if (recording) main.postDelayed(this, TICK_MS)
        }
    }

    /** Starts recording for [who]. Returns why it could not, or null. */
    fun start(who: Any): String? {
        if (recording) return null
        val folder = MediaLibrary.recordings(app)
        val name = "REC-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var file = File(folder, "$name.m4a")
        var n = 2
        while (file.exists()) file = File(folder, "$name-${n++}.m4a")
        val s = Session(file, File(file.path + ".part"))
        val gain = VoiceGain()
        s.lease = mic.listen { buf, count, rate ->
            s.rate = rate
            val out = ShortArray(count)
            gain.apply(buf, count, out)
            s.queue.put(out)
        } ?: return mic.failure ?: "MIC UNAVAILABLE"
        s.thread = Thread({ encode(s) }, "datapad-record").also { it.start() }
        session = s
        owner = who
        startedAt = SystemClock.elapsedRealtime()
        wake.acquire(MAX_MS)
        main.postDelayed(tick, TICK_MS)
        changed()
        return null
    }

    /** Finishes the recording and returns its file, or null if nothing was kept. */
    fun stop(): File? {
        val s = session ?: return null
        session = null
        owner = null
        main.removeCallbacks(tick)
        s.lease?.close()
        s.queue.put(END)
        s.thread?.join(5000)
        if (wake.isHeld) wake.release()
        val kept = !s.failed && s.samples > 0 && s.part.renameTo(s.file)
        if (!kept) s.part.delete()
        Log.i(TAG, if (kept) "saved ${s.file.name}, ${s.samples} samples" else "nothing saved")
        if (kept) {
            val ms = if (s.rate > 0) s.samples * 1000L / s.rate else 0L
            PlayHistory.add(app, Track(android.net.Uri.fromFile(s.file).toString(), s.file.nameWithoutExtension, durationMs = ms))
        }
        changed()
        return s.file.takeIf { kept }
    }

    fun stopIfOwner(who: Any) {
        if (owner === who) stop()
    }

    /** Told on start, stop and twice a second while recording. */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    // ---------------------------------------------------------------- encoder

    private fun encode(s: Session) {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxing = false
        var track = -1
        try {
            var chunk = s.queue.take()
            if (chunk === END) return
            val rate = s.rate
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = c
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            val m = MediaMuxer(s.part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            val info = MediaCodec.BufferInfo()

            /** Writes what the encoder has ready; true once it has written the last of it. */
            fun drain(waitUs: Long): Boolean {
                while (true) {
                    val i = c.dequeueOutputBuffer(info, waitUs)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = m.addTrack(c.outputFormat)
                        m.start()
                        muxing = true
                    } else if (i >= 0) {
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && info.size > 0 && muxing) m.writeSampleData(track, c.getOutputBuffer(i)!!, info)
                        c.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                    } else {
                        return false
                    }
                }
            }

            var fed = 0L
            var at = 0
            while (chunk !== END) {
                val i = c.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = c.getInputBuffer(i)!!
                    buf.clear()
                    val shorts = buf.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                    val n = minOf(shorts.remaining(), chunk.size - at)
                    shorts.put(chunk, at, n)
                    c.queueInputBuffer(i, 0, n * 2, fed * 1_000_000 / rate, 0)
                    fed += n
                    at += n
                    if (at == chunk.size) {
                        chunk = s.queue.take()
                        at = 0
                    }
                }
                drain(0)
            }
            var i = c.dequeueInputBuffer(10_000)
            while (i < 0) { drain(0); i = c.dequeueInputBuffer(10_000) }
            c.queueInputBuffer(i, 0, 0, fed * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            var tries = 0
            while (!drain(10_000) && tries++ < 200) Unit
            s.samples = fed
        } catch (e: Exception) {
            Log.e(TAG, "recording failed", e)
            s.failed = true
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            try {
                if (muxing) muxer?.stop()
            } catch (e: Exception) {
                Log.e(TAG, "cannot finish the file", e)
                s.failed = true
            }
            muxer?.release()
        }
    }

    private companion object {
        const val TAG = "Recorder"
        const val BIT_RATE = 96_000
        const val TICK_MS = 500L
        /** The wake lock's safety net: no recording holds the CPU longer than this. */
        const val MAX_MS = 6 * 60 * 60_000L
        val END = ShortArray(0)
    }
}
