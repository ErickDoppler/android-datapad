package com.example.datapad.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import com.example.datapad.DatapadService
import com.example.datapad.media.tracker.BadModule
import com.example.datapad.media.tracker.Module
import com.example.datapad.media.tracker.ModuleWave
import java.io.File
import java.util.Locale

/**
 * One MediaPlayer with its audio manners. The owner says what it wants
 * ([run]); the deck plays when it also holds audio focus, pauses for a call,
 * and reports what ends the wish to play: focus lost for good (another player)
 * and headphones pulled out ([onInterrupted]). While it makes sound it holds
 * the CPU and the mediaPlayback foreground type. Main thread.
 */
class Deck(
    private val app: Context,
    private val onReady: () -> Unit,
    private val onEnded: () -> Unit,
    private val onFailed: () -> Unit,
    private val onInterrupted: () -> Unit,
) {
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var prepared = false
    private var wanted = false
    private var hasFocus = false
    private var pausedByOthers = false
    private var startAt = 0L
    /** Goes up with every open and close, so a module read too late is dropped. */
    private var generation = 0

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> { pausedByOthers = false; apply() }
                AudioManager.AUDIOFOCUS_LOSS -> { hasFocus = false; onInterrupted() }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { pausedByOthers = true; apply() }
            }
        }, main)
        .build()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = onInterrupted()
    }

    private var surface: Surface? = null

    /** The size of the picture; 0 x 0 for sound alone, or before it is known. */
    var videoWidth = 0
        private set
    var videoHeight = 0
        private set

    /** Where the picture goes. Without one a video plays as sound alone. */
    fun setSurface(s: Surface?) {
        surface = s
        val p = player ?: return
        try {
            p.setSurface(s)
            // A paused picture draws nothing on a new surface until it is moved.
            if (s != null && prepared && !p.isPlaying) p.seekTo(p.currentPosition)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "surface refused: $e")
        }
    }

    /** True while a file is loaded or loading. */
    val loaded get() = player != null

    var playing = false
        private set

    val positionMs: Long get() = player?.takeIf { prepared }?.currentPosition?.toLong() ?: startAt

    val durationMs: Long get() = player?.takeIf { prepared }?.duration?.toLong()?.takeIf { it > 0 } ?: 0L

    fun open(uri: String, atMs: Long) {
        close()
        startAt = atMs
        val p = MediaPlayer()
        player = p
        val file = Uri.parse(uri).takeIf { it.scheme == "file" }?.path
        if (file != null && file.substringAfterLast('.').lowercase(Locale.US) in Module.EXTENSIONS) {
            openModule(p, uri, File(file))
        } else {
            prepare(p, uri) { p.setDataSource(app, Uri.parse(uri)) }
        }
    }

    /** A tracker module is read off the main thread, then played as the WAV it describes. */
    private fun openModule(p: MediaPlayer, uri: String, file: File) {
        val mine = generation
        Thread({
            val wave = try {
                if (file.length() > MOST_MODULE) throw BadModule("TOO BIG FOR A MODULE")
                ModuleWave(Module.load(file.readBytes()))
            } catch (e: Throwable) {
                Log.w(TAG, "cannot read the module ${file.name}: $e")
                null
            }
            main.post {
                if (mine != generation || player !== p) return@post
                if (wave == null) {
                    close()
                    onFailed()
                } else {
                    prepare(p, uri) { p.setDataSource(source(wave)) }
                }
            }
        }, "module-load").start()
    }

    private fun source(wave: ModuleWave) = object : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int) = wave.read(position, buffer, offset, size)
        override fun getSize() = wave.size
        override fun close() {}
    }

    private fun prepare(p: MediaPlayer, uri: String, setSource: () -> Unit) {
        try {
            p.setAudioAttributes(attributes)
            p.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
            setSource()
            surface?.let { p.setSurface(it) }
            p.setOnVideoSizeChangedListener { _, w, h ->
                videoWidth = w
                videoHeight = h
                onReady()
            }
            p.setOnPreparedListener {
                prepared = true
                if (startAt > 0 && startAt < p.duration - 1000) p.seekTo(startAt.toInt())
                apply()
                onReady()
            }
            p.setOnCompletionListener { sounding(false); onEnded() }
            p.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "error $what/$extra on $uri")
                close()
                onFailed()
                true
            }
            p.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "cannot open $uri: $e")
            close()
            main.post { onFailed() } // not from inside the caller's own call
        }
    }

    fun run(play: Boolean) {
        wanted = play
        if (!play) pausedByOthers = false
        apply()
    }

    fun seek(ms: Long) {
        startAt = ms.coerceAtLeast(0)
        player?.takeIf { prepared }?.seekTo(startAt.toInt())
    }

    private fun apply() {
        val p = player ?: return
        if (!prepared) return
        val go = wanted && !pausedByOthers
        if (go && !hasFocus) {
            hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) { onInterrupted(); return }
        }
        if (go) {
            if (!p.isPlaying) p.start()
        } else {
            if (p.isPlaying) p.pause()
            if (!wanted) dropFocus()
        }
        sounding(go)
    }

    private fun sounding(on: Boolean) {
        if (on == playing) return
        playing = on
        if (on) {
            ContextCompat.registerReceiver(
                app, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } else {
            try { app.unregisterReceiver(noisy) } catch (_: Exception) {}
        }
        DatapadService.useMedia(this, on)
    }

    private fun dropFocus() {
        if (hasFocus) audio.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
    }

    /** Lets go of the file, the focus and the CPU. [positionMs] keeps the place. */
    fun close() {
        startAt = positionMs
        generation++
        sounding(false)
        player?.release()
        player = null
        prepared = false
        videoWidth = 0
        videoHeight = 0
        pausedByOthers = false
        dropFocus()
    }

    private companion object {
        const val TAG = "Deck"
        const val MOST_MODULE = 64L * 1024 * 1024
    }
}
