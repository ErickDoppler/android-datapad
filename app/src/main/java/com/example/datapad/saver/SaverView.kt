package com.example.datapad.saver

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.View
import com.example.datapad.desk.Theme
import java.util.Calendar
import java.util.Locale
import kotlin.math.sin

/** One screensaver. Draws a whole frame from the time since it started; main thread. */
interface Saver {
    fun draw(c: Canvas, w: Int, h: Int, tMs: Long)

    /** Time between frames. Slow scenes need few: every frame costs the main thread and the RenderThread alike. */
    val frameMs: Long get() = 50L

    fun release() {}
}

/**
 * The screensaver layer over the desktop. Gone until [start]; then it draws
 * its saver at [Saver.frameMs] intervals, everything from elapsed time, never from
 * frame count. DesktopActivity starts and stops it and takes the touch that
 * ends it, so nothing here handles input.
 */
@SuppressLint("ViewConstructor")
class SaverView(context: Context) : View(context) {

    private var saver: Saver? = null
    private var clock = true
    private var theme = Theme()
    private var t0 = 0L

    val showing: Boolean get() = saver != null || blank

    /** A black screen with nothing drawn and nothing animated: the saver for a datapad on battery. */
    private var blank = false

    /** What the buttons over the saver do. Set by the activity; null shows none. */
    interface Controls {
        fun toggle()
        fun volume(up: Boolean)
        fun playing(): Boolean
    }

    var controls: Controls? = null
    private var showControls = false
    private val btn = Array(3) { RectF() } // stop / play, volume down, volume up
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillInk = Paint(Paint.ANTI_ALIAS_FLAG)

    /** True when a touch at ([x], [y]) landed on a button, which it has then pressed. */
    fun pressControl(x: Float, y: Float): Boolean {
        if (!showControls) return false
        val c = controls ?: return false
        for ((i, b) in btn.withIndex()) {
            if (!b.contains(x, y)) continue
            when (i) { 0 -> c.toggle(); 1 -> c.volume(false); else -> c.volume(true) }
            invalidate()
            return true
        }
        return false
    }

    fun startBlank() {
        stop()
        blank = true
        setBackgroundColor(0xFF000000.toInt())
        visibility = VISIBLE
        invalidate()
    }

    private val next = Runnable { invalidate() }

    init {
        visibility = GONE
    }

    /** The saver draws in its own colour on black: never the desktop's [Theme]. */
    fun start(kind: SaverConfig.Kind, cfg: SaverConfig) {
        stop()
        val d = resources.displayMetrics.density
        val look = cfg.look(kind)
        val theme = Theme(main = look.color, background = 0xFF000000.toInt())
        val clock = cfg.clock
        saver = when (kind) {
            SaverConfig.Kind.OFF -> return
            SaverConfig.Kind.MATRIX -> MatrixSaver(theme, d, look)
            SaverConfig.Kind.WALL -> WallSaver(theme, look)
            SaverConfig.Kind.HOLE -> HoleSaver(theme, look)
        }
        this.theme = theme
        this.clock = clock
        showControls = controls?.playing() == true
        setBackgroundColor(theme.background)
        clockBig.color = theme.main
        clockSmall.color = theme.dim
        clockBack.color = Theme.withAlpha(theme.background, 255 * cfg.plate / 100)
        t0 = SystemClock.uptimeMillis()
        lastClockSecond = -1
        visibility = VISIBLE
        invalidate()
    }

    fun stop() {
        removeCallbacks(next)
        saver?.release()
        saver = null
        blank = false
        showControls = false
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val s = saver ?: return
        val now = SystemClock.uptimeMillis()
        val t = now - t0
        try {
            s.draw(canvas, width, height, t)
        } catch (e: Exception) {
            Log.e(TAG, "saver draw failed", e)
        }
        if (clock) drawClock(canvas, t)
        if (showControls) drawControls(canvas)
        // The next frame frameMs after this one began, however long this one took.
        val spent = SystemClock.uptimeMillis() - now
        postDelayed(next, (s.frameMs - spent).coerceAtLeast(1))
    }

    // --------------------------------------------------------------- buttons

    /** Stop (or play), volume down, volume up: round buttons low on the screen, away from the drifting clock. */
    private fun drawControls(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = minOf(w, h) * 0.07f
        val gap = r * 0.7f
        val cx = w / 2
        val cy = h - r * 1.8f
        val xs = floatArrayOf(cx, cx - 2 * r - gap, cx + 2 * r + gap)
        ink.color = theme.main
        ink.strokeWidth = r * 0.12f
        fillInk.color = theme.main
        val playing = controls?.playing() == true
        for (i in 0..2) {
            val x = xs[i]
            btn[i].set(x - r, cy - r, x + r, cy + r)
            c.drawCircle(x, cy, r, ink)
            val k = r * 0.38f
            when (i) {
                0 -> if (playing) c.drawRect(x - k, cy - k, x + k, cy + k, fillInk) else {
                    val p = android.graphics.Path()
                    p.moveTo(x - k * 0.7f, cy - k); p.lineTo(x + k * 1.1f, cy); p.lineTo(x - k * 0.7f, cy + k); p.close()
                    c.drawPath(p, fillInk)
                }
                1 -> c.drawLine(x - k, cy, x + k, cy, ink)
                else -> {
                    c.drawLine(x - k, cy, x + k, cy, ink)
                    c.drawLine(x, cy - k, x, cy + k, ink)
                }
            }
        }
    }

    // ------------------------------------------------------------------ clock

    private val clockBig = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    private val clockSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val clockBack = Paint()
    private val clockBox = RectF()
    private val cal = Calendar.getInstance()
    private var lastClockSecond = -1L
    private var timeText = ""
    private var dateText = ""

    /**
     * The time, large, over a dark plate, wandering slowly across the screen
     * (two incommensurate periods of minutes) so no pixel holds it for long.
     */
    private fun drawClock(c: Canvas, t: Long) {
        val sec = System.currentTimeMillis() / 1000
        if (sec != lastClockSecond) {
            lastClockSecond = sec
            cal.timeInMillis = sec * 1000
            timeText = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
            dateText = String.format(Locale.US, "%s %02d %s", DAYS[cal.get(Calendar.DAY_OF_WEEK) - 1],
                cal.get(Calendar.DAY_OF_MONTH), MONTHS[cal.get(Calendar.MONTH)])
        }
        val h = height.toFloat()
        val w = width.toFloat()
        clockBig.textSize = minOf(h, w) * 0.2f
        clockSmall.textSize = clockBig.textSize * 0.22f
        val tw = clockBig.measureText(timeText)
        val bh = clockBig.textSize * 1.05f + clockSmall.fontSpacing
        val pad = clockSmall.textSize
        val roomX = (w - tw - 4 * pad).coerceAtLeast(0f)
        val roomY = (h - bh - 4 * pad).coerceAtLeast(0f)
        val ts = t / 1000.0
        val x = 2 * pad + roomX * (0.5f + 0.5f * sin(ts * 2 * Math.PI / 173.0).toFloat())
        val y = 2 * pad + roomY * (0.5f + 0.5f * sin(ts * 2 * Math.PI / 131.0 + 1.0).toFloat())
        clockBox.set(x - pad, y - pad, x + tw + pad, y + bh + pad)
        c.drawRect(clockBox, clockBack)
        val base = y - clockBig.ascent() * 0.86f
        c.drawText(timeText, x, base, clockBig)
        c.drawText(dateText, x + (tw - clockSmall.measureText(dateText)) / 2, base + clockBig.descent() + clockSmall.textSize, clockSmall)
    }

    companion object {
        private const val TAG = "SaverView"


        private val DAYS = arrayOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        private val MONTHS = arrayOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    }
}
