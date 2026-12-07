package com.example.datapad.files

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
import com.example.datapad.media.Deck
import com.example.datapad.media.mediaTime
import com.example.datapad.ui.Look
import java.io.File

/** What a double tap on a media file opens: the picture, video and sound viewers. */
@SuppressLint("SetTextI18n")
class Viewers(private val activity: Activity, private val look: Look, private val dialogs: Dialogs) {

    private val main = Handler(Looper.getMainLooper())

    var watching = false
        private set

    private fun window(title: String, vararg buttons: TextView): LinearLayout {
        val box = dialogs.box("")
        box.removeAllViews()
        val head = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(dialogs.label(title, size = 16f).apply { isSingleLine = true }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(dialogs.row(*buttons))
        box.addView(head)
        return box
    }

    private fun body(box: LinearLayout, view: View) {
        box.addView(view, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = look.dp(10f).toInt() })
    }


    fun show(kind: FileKind, path: String) {
        when (kind) {
            FileKind.IMAGE -> image(path)
            FileKind.VIDEO -> video(path)
            FileKind.AUDIO -> sound(path)
            else -> Unit
        }
    }

    private fun image(path: String) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val screen = maxOf(activity.resources.displayMetrics.widthPixels, activity.resources.displayMetrics.heightPixels)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= screen) sample *= 2
        val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        val box = window(File(path).name, dialogs.button("CLOSE") { dialogs.pop() })
        body(box, if (bitmap == null) dialogs.label("CANNOT SHOW THIS PICTURE", look.danger) else ImageView(activity).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
        })
        dialogs.push(box, full = true)
    }

    private fun video(path: String) {
        val box = window(File(path).name, dialogs.button("CLOSE") { dialogs.pop() })
        val state = dialogs.label("TAP THE PICTURE TO PAUSE", look.textDim.color)
        box.addView(state)
        val video = VideoView(activity)
        val holder = FrameLayout(activity).apply {
            addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            setOnClickListener { if (video.isPlaying) video.pause() else video.start() }
        }
        body(box, holder)
        video.setOnErrorListener { _, _, _ -> state.text = "CANNOT PLAY THIS VIDEO"; watching = false; true }
        video.setOnCompletionListener { watching = false }
        video.setOnPreparedListener { watching = true; video.start() }
        video.setVideoURI(Uri.fromFile(File(path)))
        dialogs.push(box, full = true, onGone = { watching = false; video.stopPlayback() })
    }

    private fun sound(path: String) {
        val state = dialogs.label("LOADING...", look.textDim.color, 22f)
        var wanted = true
        lateinit var deck: Deck
        deck = Deck(
            activity.applicationContext,
            onReady = {},
            onEnded = { wanted = false; deck.seek(0); deck.run(false) },
            onFailed = { wanted = false; state.text = "CANNOT PLAY THIS FILE" },
            onInterrupted = { wanted = false; deck.run(false) },
        )
        val toggle = dialogs.button("PLAY / PAUSE") {
            wanted = !wanted
            deck.run(wanted)
        }
        val box = window(File(path).name, toggle, dialogs.button("CLOSE") { dialogs.pop() })
        dialogs.add(box, state, 14f)
        val tick = object : Runnable {
            override fun run() {
                if (deck.loaded && deck.durationMs > 0) {
                    state.text = "${if (deck.playing) "> " else "|| "}${mediaTime(deck.positionMs)} / ${mediaTime(deck.durationMs)}"
                }
                main.postDelayed(this, 250)
            }
        }
        dialogs.push(box, onGone = { main.removeCallbacks(tick); deck.close() })
        deck.open(Uri.fromFile(File(path)).toString(), 0)
        deck.run(true)
        main.post(tick)
    }
}
