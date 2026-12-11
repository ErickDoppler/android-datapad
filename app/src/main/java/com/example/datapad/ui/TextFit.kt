package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint

/**
 * Text that has to fit a width: drawn at the paint's own size when it does, smaller when it does not,
 * never past [maxW]. Main thread (one scratch paint).
 */
object TextFit {
    private val tmp = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [text] with its left edge at [x]. */
    fun draw(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint) {
        if (maxW < 2f || text.isEmpty()) return
        val w = from.measureText(text)
        if (w <= maxW) return c.drawText(text, x, base, from)
        tmp.set(from)
        tmp.textSize = from.textSize * maxW / w
        c.drawText(text, x, base, tmp)
    }

    /** [text] centred on [cx]. */
    fun centred(c: Canvas, text: String, cx: Float, base: Float, maxW: Float, from: Paint) {
        val w = minOf(from.measureText(text), maxW)
        draw(c, text, cx - w / 2, base, maxW, from)
    }
}
