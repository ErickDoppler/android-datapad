package com.example.datapad.media

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState

/**
 * The buttons on a headset, a Bluetooth speaker or a car: a media session for
 * one player. Android sends the buttons to whichever session played last. Main
 * thread.
 */
class Remote(
    context: Context,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onSkip: (forward: Boolean) -> Unit,
) {
    private val session = MediaSession(context, "datapad player")
    private var shownTitle: String? = null
    private var released = false

    init {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = this@Remote.onPlay()
            override fun onPause() = this@Remote.onPause()
            override fun onStop() = this@Remote.onPause()
            override fun onSkipToNext() = onSkip(true)
            override fun onSkipToPrevious() = onSkip(false)
        })
    }

    /** [title] null: nothing queued, the buttons are not ours. */
    fun update(title: String?, playing: Boolean, positionMs: Long, durationMs: Long) {
        if (released) return
        if (title == null) {
            session.isActive = false
            return
        }
        val key = "$title $durationMs"
        if (key != shownTitle) {
            shownTitle = key
            session.setMetadata(
                MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs).build(),
            )
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, positionMs, 1f)
                .build(),
        )
        session.isActive = true
    }

    fun release() {
        released = true
        session.release()
    }
}
