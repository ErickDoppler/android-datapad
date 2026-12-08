package com.example.datapad.security

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shadow mode: the datapad out of sight, as a black screen or as a device that
 * fails to start. Nothing on it answers; tapping the four corners clockwise
 * from the top left calls [onKnock]. A press of two seconds or more is still
 * reported to [onLongPress], for the ZZZ trigger.
 */
@SuppressLint("ViewConstructor")
class ShadowView(context: Context) : View(context) {

    var onKnock: (() -> Unit)? = null
    var onLongPress: ((Long) -> Unit)? = null

    private var look = SecurityConfig.Shadow.BLACK
    private val knock = CornerKnock()
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; color = 0xFFAAAAAA.toInt() }
    private var downX = 0f
    private var downY = 0f
    private var downT = 0L
    private var moved = false

    val showing: Boolean get() = visibility == VISIBLE

    init {
        visibility = GONE
        setBackgroundColor(Color.BLACK)
    }

    fun show(look: SecurityConfig.Shadow) {
        this.look = look
        visibility = VISIBLE
        invalidate()
    }

    fun hide() {
        visibility = GONE
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                downT = SystemClock.uptimeMillis()
                moved = false
            }
            MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > 24 * resources.displayMetrics.density) moved = true
            MotionEvent.ACTION_UP -> if (!moved) {
                val now = SystemClock.uptimeMillis()
                val held = now - downT
                if (held >= ZzzTrigger.PRESS_MS) onLongPress?.invoke(held)
                else if (knock.tap(e.x, e.y, width.toFloat(), height.toFloat(), now)) onKnock?.invoke()
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        if (look != SecurityConfig.Shadow.BRICKED) return
        text.textSize = min(width, height) * 0.027f
        var y = text.textSize * 2
        for (line in PANIC) {
            c.drawText(line, text.textSize, y, text)
            y += text.fontSpacing
        }
    }

    private companion object {
        val PANIC = listOf(
            "[    1.902114] mmc0: error -110 whilst initialising card",
            "[    2.114031] mmc0: error -110 whilst initialising card",
            "[    2.371802] VFS: Cannot open root device: error -6",
            "[    2.371889] Please append a correct \"root=\" boot option",
            "[    2.371940] Kernel panic - not syncing: VFS: Unable to mount root fs",
            "[    2.372008] CPU: 0 PID: 1 Comm: swapper/0 Not tainted",
            "[    2.372101] ---[ end Kernel panic - not syncing ]---",
        )
    }
}
