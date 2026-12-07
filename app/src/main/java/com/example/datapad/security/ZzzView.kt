package com.example.datapad.security

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * The last step before ZZZ: a red screen that asks for a three-second hold on
 * its button. Any other touch, any key, or ten seconds without the hold,
 * cancels. Topmost layer, over the lock screen and the screensaver alike.
 */
@SuppressLint("ViewConstructor")
class ZzzView(context: Context) : View(context) {

    var onConfirm: (() -> Unit)? = null
    var onCancel: (() -> Unit)? = null

    val showing: Boolean get() = visibility == VISIBLE

    private var shownAt = 0L
    private var holdFrom = 0L // 0 = not holding
    private val button = RectF()
    private var folder: String? = null

    /** The wipe is under way: nothing cancels it now. */
    var wiping = false
        private set

    private val red = 0xFFFF2A6D.toInt()
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); color = red }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; color = red }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = red; strokeWidth = 4f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (red and 0xFFFFFF) or (0x90 shl 24) }

    private val frame = Runnable { tick() }

    init {
        visibility = GONE
        setBackgroundColor(0xFF000000.toInt())
    }

    /** [folder] names the chosen folder that will be erased too, if there is one. */
    fun show(folder: String? = null) {
        if (wiping) return
        this.folder = folder
        shownAt = SystemClock.uptimeMillis()
        holdFrom = 0
        visibility = VISIBLE
        post(frame)
    }

    fun hide() {
        removeCallbacks(frame)
        holdFrom = 0
        visibility = GONE
    }

    private fun tick() {
        if (!showing) return
        val now = SystemClock.uptimeMillis()
        when {
            holdFrom > 0 && now - holdFrom >= HOLD_MS -> {
                removeCallbacks(frame)
                wiping = true
                invalidate()
                onConfirm?.invoke()
                return
            }
            holdFrom == 0L && now - shownAt >= TIMEOUT_MS -> { hide(); onCancel?.invoke(); return }
        }
        invalidate()
        postDelayed(frame, 50)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (wiping) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (button.contains(e.x, e.y)) holdFrom = SystemClock.uptimeMillis()
                else { hide(); onCancel?.invoke() }
            }
            MotionEvent.ACTION_MOVE -> if (holdFrom > 0 && !button.contains(e.x, e.y)) { hide(); onCancel?.invoke() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (holdFrom > 0) {
                // Let go too early: that is a no.
                hide(); onCancel?.invoke()
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val unit = min(w, h)
        big.textSize = unit * 0.11f
        text.textSize = unit * 0.04f
        var y = unit * 0.06f - big.ascent()
        center(c, "ZZZ", w / 2, y, big)
        y += big.descent() - text.ascent() + unit * 0.02f
        center(c, "WIPE EVERYTHING THE DATAPAD KEEPS:", w / 2, y, text)
        y += text.fontSpacing
        center(c, "LAYOUT, DOCUMENTS, SETTINGS, LOCK.", w / 2, y, text)
        folder?.let {
            y += text.fontSpacing
            center(c, "AND EVERY FILE IN: " + it.takeLast(40), w / 2, y, text)
        }
        y += text.fontSpacing
        center(c, "IT CANNOT BE UNDONE.", w / 2, y, text)
        y += text.fontSpacing * 1.2f

        val bw = min(w * 0.6f, unit * 0.9f)
        val bh = unit * 0.18f
        button.set(w / 2 - bw / 2, y, w / 2 + bw / 2, y + bh)
        val now = SystemClock.uptimeMillis()
        if (holdFrom > 0) {
            val p = ((now - holdFrom).toFloat() / HOLD_MS).coerceIn(0f, 1f)
            c.drawRect(button.left, button.top, button.left + button.width() * p, button.bottom, fill)
        }
        c.drawRect(button, line)
        center(c, "HOLD 3 S TO WIPE", button.centerX(), button.centerY() - (text.ascent() + text.descent()) / 2, text)
        y = button.bottom + text.fontSpacing * 1.2f
        if (wiping) {
            center(c, "WIPING...", w / 2, y, text)
            return
        }
        val left = if (holdFrom > 0) "" else "TOUCH ANYWHERE ELSE TO CANCEL  (${((TIMEOUT_MS - (now - shownAt)) / 1000 + 1).coerceAtLeast(0)} S)"
        center(c, left, w / 2, y, text)
    }

    private fun center(c: Canvas, s: String, x: Float, y: Float, p: Paint) {
        c.drawText(s, x - p.measureText(s) / 2, y, p)
    }

    private companion object {
        const val HOLD_MS = 3_000L
        const val TIMEOUT_MS = 10_000L
    }
}
