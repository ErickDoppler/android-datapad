package com.example.datapad.runner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.util.concurrent.ConcurrentHashMap

/**
 * The runner's letters, 8 by 16: drawn once each from the system's monospaced
 * font and kept. Lines and blocks are built by hand, so that frames meet.
 */
class FontGlyphs : Glyphs {

    private val kept = ConcurrentHashMap<Char, ByteArray>()
    private val bitmap = Bitmap.createBitmap(W * SCALE, H * SCALE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val pixels = IntArray(W * SCALE * H * SCALE)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.MONOSPACE
        textSize = 13.4f * SCALE
        textAlign = Paint.Align.CENTER
    }

    override fun glyph(c: Char): ByteArray = kept[c] ?: (built(c) ?: drawn(c)).also { kept[c] = it }

    @Synchronized
    private fun drawn(c: Char): ByteArray {
        bitmap.eraseColor(Color.BLACK)
        if (!c.isSurrogate()) {
            val text = c.toString()
            val wide = paint.measureText(text)
            paint.textScaleX = if (wide > W * SCALE) W * SCALE / wide else 1f
            canvas.drawText(text, W * SCALE / 2f, 12.4f * SCALE, paint)
            paint.textScaleX = 1f
        }
        bitmap.getPixels(pixels, 0, W * SCALE, 0, 0, W * SCALE, H * SCALE)
        return ByteArray(H) { y ->
            var bits = 0
            for (x in 0 until W) {
                var sum = 0
                for (dy in 0 until SCALE) for (dx in 0 until SCALE) sum += Color.red(pixels[(y * SCALE + dy) * W * SCALE + x * SCALE + dx])
                if (sum >= THRESHOLD * SCALE * SCALE) bits = bits or (0x80 shr x)
            }
            bits.toByte()
        }
    }

    /** Box drawing and block characters, as the old character generators had them. */
    private fun built(c: Char): ByteArray? {
        fun rows(f: (Int) -> Int) = ByteArray(H) { f(it).toByte() }
        when (c) {
            ' ', ' ' -> return ByteArray(H)
            '▀' -> return rows { if (it < 8) 0xFF else 0 }
            '▄' -> return rows { if (it >= 8) 0xFF else 0 }
            '█' -> return rows { 0xFF }
            '▌' -> return rows { 0xF0 }
            '▐' -> return rows { 0x0F }
            '░' -> return rows { if (it % 2 == 0) 0x88 else 0x22 }
            '▒' -> return rows { if (it % 2 == 0) 0xAA else 0x55 }
            '▓' -> return rows { if (it % 2 == 0) 0x77 else 0xDD }
        }
        // Which arms a line character has: left, right, up, down.
        val single = "─│┌┐└┘├┤┬┴┼"
        val double = "═║╔╗╚╝╠╣╦╩╬"
        val arms = arrayOf("LR", "UD", "RD", "LD", "RU", "LU", "UDR", "UDL", "LRD", "LRU", "LRUD")
        var i = single.indexOf(c)
        var thick = false
        if (i < 0) {
            i = double.indexOf(c)
            thick = true
        }
        if (i < 0) return null
        val a = arms[i]
        val across = if (thick) intArrayOf(6, 9) else intArrayOf(7)
        val down = if (thick) 0x24 else 0x10
        val left = if (thick) 0xFC else 0xF0
        val right = if (thick) 0x3F else 0x1F
        return rows { y ->
            var bits = 0
            if (y <= across.last() && 'U' in a || y >= across.first() && 'D' in a) bits = down
            if (y in across) {
                if ('L' in a) bits = bits or left
                if ('R' in a) bits = bits or right
            }
            bits
        }
    }

    private companion object {
        const val W = Machine.CELL_W
        const val H = Machine.CELL_H
        const val SCALE = 4
        const val THRESHOLD = 105
    }
}
