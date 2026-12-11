package com.example.datapad.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.example.datapad.media.Deck
import com.example.datapad.media.Track
import com.example.datapad.media.mediaTime
import java.io.File
import java.util.Locale

/**
 * The one video panel: every video, from the file browser, the media player or the
 * playlist, plays here, full screen. The controls show for a second when it starts,
 * come back on a short tap and fade again after three idle seconds. They are the
 * timeline, previous, play / pause, next and a red X at the top right. PREVIOUS and NEXT
 * walk the [list] it was opened with (the playlist, the folder or the last played).
 * Main thread.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class VideoScreen(context: Context, private val look: Look) : FrameLayout(context) {

    var onClosed: (() -> Unit)? = null
    var onActivity: (() -> Unit)? = null

    val showing: Boolean get() = visibility == View.VISIBLE

    private val main = Handler(Looper.getMainLooper())
    private val texture = TextureView(context)
    private var list: List<Track> = emptyList()
    private var index = 0
    private var wantPlay = true
    private var failed: String? = null

    private val deck: Deck = Deck(
        context.applicationContext,
        onReady = { requestLayout(); invalidate() },
        onEnded = { ended() },
        onFailed = { failed = "CANNOT PLAY THIS VIDEO"; reveal(HOLD_MS); invalidate() },
        onInterrupted = { wantPlay = false; deck.run(false); reveal(HOLD_MS) },
    )

    private var surface: Surface? = null

    init {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
        isClickable = true
        keepScreenOn = true
        setWillNotDraw(false)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, width: Int, height: Int) {
                val s = Surface(t)
                surface = s
                deck.setSurface(s)
            }

            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                deck.setSurface(null)
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
        }
        addView(texture, LayoutParams(-1, -1))
    }

    // ------------------------------------------------------------------ life

    /** Plays [tracks] from [start], the picture filling the screen. */
    fun open(tracks: List<Track>, start: Int) {
        if (tracks.isEmpty()) return
        list = tracks
        index = start.coerceIn(0, tracks.size - 1)
        visibility = View.VISIBLE
        bringToFront()
        play(index)
    }

    private fun play(i: Int) {
        index = i
        failed = null
        wantPlay = true
        deck.open(list[i].uri, 0)
        deck.run(true)
        reveal(FIRST_MS)
        invalidate()
    }

    fun close() {
        if (!showing) return
        main.removeCallbacks(tick)
        deck.close()
        visibility = View.GONE
        onClosed?.invoke()
    }

    private fun ended() {
        if (index < list.size - 1) {
            play(index + 1)
        } else {
            wantPlay = false
            deck.run(false)
            deck.seek(0)
            reveal(HOLD_MS)
            invalidate()
        }
    }

    private fun step(d: Int) {
        val n = index + d
        if (n in list.indices) play(n)
        else reveal(HOLD_MS)
    }

    private fun toggle() {
        wantPlay = !wantPlay
        deck.run(wantPlay)
        reveal(HOLD_MS)
    }

    // -------------------------------------------------------------- controls

    private var shownUntil = 0L
    private var scrubbing = false
    private var scrubAt = 0f

    private fun reveal(ms: Long) {
        shownUntil = SystemClock.uptimeMillis() + ms
        main.removeCallbacks(tick)
        main.post(tick)
        invalidate()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!showing) return
            invalidate()
            if (SystemClock.uptimeMillis() < shownUntil + FADE_MS || scrubbing) main.postDelayed(this, 50)
        }
    }

    private fun alpha(): Float {
        if (scrubbing) return 1f
        val left = shownUntil - SystemClock.uptimeMillis()
        return when {
            left <= 0 -> 0f
            left >= FADE_MS -> 1f
            else -> left / FADE_MS.toFloat()
        }
    }

    private fun controlsUp() = scrubbing || SystemClock.uptimeMillis() < shownUntil

    // ---------------------------------------------------------------- layout

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val w = r - l
        val h = b - t
        val vw = deck.videoWidth
        val vh = deck.videoHeight
        if (vw <= 0 || vh <= 0) return
        val scale = minOf(w / vw.toFloat(), h / vh.toFloat())
        val fw = (vw * scale).toInt()
        val fh = (vh * scale).toInt()
        texture.layout((w - fw) / 2, (h - fh) / 2, (w + fw) / 2, (h + fh) / 2)
    }

    private val closeBox = RectF()
    private val prevBox = RectF()
    private val playBox = RectF()
    private val nextBox = RectF()
    private val barBox = RectF()

    private fun place() {
        val w = width.toFloat()
        val h = height.toFloat()
        val b = look.dp(56f)
        closeBox.set(w - b - look.dp(8f), look.dp(8f), w - look.dp(8f), look.dp(8f) + b)
        val cy = h - look.dp(16f) - b / 2
        val gap = look.dp(28f)
        playBox.set(w / 2 - b / 2, cy - b / 2, w / 2 + b / 2, cy + b / 2)
        prevBox.set(playBox.left - gap - b, playBox.top, playBox.left - gap, playBox.bottom)
        nextBox.set(playBox.right + gap, playBox.top, playBox.right + gap + b, playBox.bottom)
        val side = look.dp(72f)
        val by = playBox.top - look.dp(26f)
        barBox.set(side, by - look.dp(20f), w - side, by + look.dp(20f))
    }

    // ------------------------------------------------------------------ draw

    private val scrim = Paint()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = look.text.typeface }
    private val path = Path()

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c) // the picture first: the controls go over it
        val a = alpha()
        failed?.let {
            label.color = look.danger
            label.alpha = 255
            label.textSize = look.sp(18f)
            label.textAlign = Paint.Align.CENTER
            c.drawText(it, width / 2f, height / 2f, label)
        }
        if (a <= 0f) return
        place()
        val w = width.toFloat()
        val h = height.toFloat()
        val al = (a * 255).toInt()
        scrim.color = Color.argb((a * 150).toInt(), 0, 0, 0)
        c.drawRect(0f, 0f, w, look.dp(72f), scrim)
        c.drawRect(0f, playBox.top - look.dp(64f), w, h, scrim)

        label.textAlign = Paint.Align.LEFT
        label.textSize = look.sp(15f)
        label.color = look.accent
        label.alpha = al
        val title = list.getOrNull(index)?.title.orEmpty()
        val room = closeBox.left - look.dp(24f)
        var shown = title
        while (shown.length > 1 && label.measureText(shown) > room) shown = shown.dropLast(1)
        c.drawText(shown, look.dp(16f), look.dp(34f), label)
        if (list.size > 1) {
            label.textSize = look.sp(11f)
            label.alpha = (al * 0.7f).toInt()
            c.drawText(String.format(Locale.US, "%d / %d", index + 1, list.size), look.dp(16f), look.dp(54f), label)
        }

        // The red X.
        ink.color = look.danger
        ink.alpha = al
        line.color = look.danger
        line.alpha = al
        line.strokeWidth = look.dp(2f)
        c.drawRect(closeBox, line)
        val m = closeBox.width() * 0.3f
        line.strokeWidth = look.dp(3f)
        c.drawLine(closeBox.left + m, closeBox.top + m, closeBox.right - m, closeBox.bottom - m, line)
        c.drawLine(closeBox.right - m, closeBox.top + m, closeBox.left + m, closeBox.bottom - m, line)

        // The timeline.
        val dur = deck.durationMs
        val pos = if (scrubbing && dur > 0) (dur * scrubAt).toLong() else deck.positionMs
        val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
        val ty = barBox.centerY()
        line.color = look.accent
        line.alpha = (al * 0.4f).toInt()
        line.strokeWidth = look.dp(3f)
        c.drawLine(barBox.left, ty, barBox.right, ty, line)
        line.alpha = al
        c.drawLine(barBox.left, ty, barBox.left + barBox.width() * frac, ty, line)
        ink.color = look.accent
        ink.alpha = al
        c.drawCircle(barBox.left + barBox.width() * frac, ty, look.dp(7f), ink)
        label.textSize = look.sp(12f)
        label.color = look.accent
        label.alpha = al
        label.textAlign = Paint.Align.RIGHT
        c.drawText(mediaTime(pos), barBox.left - look.dp(10f), ty + look.dp(4f), label)
        label.textAlign = Paint.Align.LEFT
        c.drawText(if (dur > 0) mediaTime(dur) else "--:--", barBox.right + look.dp(10f), ty + look.dp(4f), label)

        // Previous, play / pause, next.
        ink.color = look.accent
        ink.alpha = al
        line.strokeWidth = look.dp(2f)
        for (box in listOf(prevBox, playBox, nextBox)) c.drawRect(box, line)
        glyphPrev(c, prevBox, index > 0)
        glyphNext(c, nextBox, index < list.size - 1)
        if (wantPlay && !failedOrIdle()) glyphPause(c, playBox) else glyphPlay(c, playBox)
        ink.alpha = 255
    }

    private fun failedOrIdle() = failed != null

    private fun glyphPlay(c: Canvas, b: RectF) {
        val s = b.width() * 0.26f
        path.reset()
        path.moveTo(b.centerX() - s * 0.7f, b.centerY() - s)
        path.lineTo(b.centerX() + s, b.centerY())
        path.lineTo(b.centerX() - s * 0.7f, b.centerY() + s)
        path.close()
        c.drawPath(path, ink)
    }

    private fun glyphPause(c: Canvas, b: RectF) {
        val s = b.width() * 0.24f
        val bar = s * 0.55f
        c.drawRect(b.centerX() - s, b.centerY() - s, b.centerX() - s + bar, b.centerY() + s, ink)
        c.drawRect(b.centerX() + s - bar, b.centerY() - s, b.centerX() + s, b.centerY() + s, ink)
    }

    private fun glyphPrev(c: Canvas, b: RectF, enabled: Boolean) {
        val s = b.width() * 0.2f
        val was = ink.alpha
        if (!enabled) ink.alpha = was / 3
        c.drawRect(b.centerX() - s * 1.2f, b.centerY() - s, b.centerX() - s * 0.8f, b.centerY() + s, ink)
        path.reset()
        path.moveTo(b.centerX() + s * 1.2f, b.centerY() - s)
        path.lineTo(b.centerX() - s * 0.6f, b.centerY())
        path.lineTo(b.centerX() + s * 1.2f, b.centerY() + s)
        path.close()
        c.drawPath(path, ink)
        ink.alpha = was
    }

    private fun glyphNext(c: Canvas, b: RectF, enabled: Boolean) {
        val s = b.width() * 0.2f
        val was = ink.alpha
        if (!enabled) ink.alpha = was / 3
        c.drawRect(b.centerX() + s * 0.8f, b.centerY() - s, b.centerX() + s * 1.2f, b.centerY() + s, ink)
        path.reset()
        path.moveTo(b.centerX() - s * 1.2f, b.centerY() - s)
        path.lineTo(b.centerX() + s * 0.6f, b.centerY())
        path.lineTo(b.centerX() - s * 1.2f, b.centerY() + s)
        path.close()
        c.drawPath(path, ink)
        ink.alpha = was
    }

    // ----------------------------------------------------------------- touch

    private var downX = 0f
    private var downY = 0f
    private var downUp = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private fun seekAt(x: Float) {
        scrubAt = ((x - barBox.left) / barBox.width()).coerceIn(0f, 1f)
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        onActivity?.invoke()
        place()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                downUp = controlsUp()
                if (downUp && e.y in (barBox.top - look.dp(8f))..(barBox.bottom + look.dp(8f)) && e.x in (barBox.left - look.dp(12f))..(barBox.right + look.dp(12f))) {
                    scrubbing = true
                    seekAt(e.x)
                    main.removeCallbacks(tick)
                    main.post(tick)
                }
            }
            MotionEvent.ACTION_MOVE -> if (scrubbing) seekAt(e.x)
            MotionEvent.ACTION_UP -> {
                if (scrubbing) {
                    scrubbing = false
                    val dur = deck.durationMs
                    if (dur > 0) deck.seek((dur * scrubAt).toLong())
                    reveal(HOLD_MS)
                } else if (Math.abs(e.x - downX) < slop && Math.abs(e.y - downY) < slop) tapped(e.x, e.y)
            }
            MotionEvent.ACTION_CANCEL -> if (scrubbing) { scrubbing = false; reveal(HOLD_MS) }
        }
        return true
    }

    private fun tapped(x: Float, y: Float) {
        if (!downUp) return reveal(HOLD_MS)
        when {
            closeBox.contains(x, y) -> close()
            playBox.contains(x, y) -> toggle()
            prevBox.contains(x, y) -> step(-1)
            nextBox.contains(x, y) -> step(1)
            else -> reveal(HOLD_MS)
        }
    }

    companion object {
        const val FIRST_MS = 1000L
        const val HOLD_MS = 3000L
        const val FADE_MS = 300L

        fun track(path: String) = Track(Uri.fromFile(File(path)).toString(), File(path).nameWithoutExtension, file = path)
    }
}
