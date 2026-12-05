package com.example.datapad.tools

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale

/**
 * A phone keypad that sounds DTMF: the sixteen dual tones (0-9, *, #, A-D)
 * from the speaker, as a phone line hears them. Taps go to the keys, so go /
 * stop and halt are in the menu only.
 *
 * DIAL hands the digits to the phone's own dialer, which asks before it calls:
 * the datapad itself never places a call and needs no phone permission.
 * Accepts the command "play" with args { digits } from other areas or BASIC.
 *
 * Publishes: digits, last.
 */
class KeypadTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private var gen: ToneGenerator? = null
    private val digits = StringBuilder()
    private var last: Char? = null
    private var lastAt = 0L
    private val keys = HashMap<Char, RectF>()
    private val hot = Paint()
    private var hotSrc: Paint? = null

    private fun tone(ch: Char) {
        val t = toneOf(ch) ?: return
        val g = gen ?: try {
            ToneGenerator(AudioManager.STREAM_DTMF, VOLUME).also { gen = it }
        } catch (e: RuntimeException) {
            Log.e(TAG, "no tone generator", e)
            null
        } ?: return
        g.startTone(t, TONE_MS)
        last = ch
        lastAt = SystemClock.uptimeMillis()
        ctx.publish("last", ch.toString())
        ctx.redraw(0)
        main.postDelayed({ ctx.redraw(0) }, TONE_MS.toLong() + 20)
    }

    private fun press(ch: Char) {
        tone(ch)
        if (digits.length >= MAX_DIGITS) digits.deleteCharAt(0)
        digits.append(ch)
        ctx.publish("digits", digits.toString())
    }

    /** Plays [seq] like an autodialer: tone, gap, tone. */
    private fun play(seq: String) {
        main.removeCallbacksAndMessages(null)
        var t = 0L
        for (ch in seq.uppercase(Locale.US)) {
            if (toneOf(ch) == null) { if (ch == ',') t += 500; continue } // a comma pauses, as on a phone
            main.postDelayed({ press(ch) }, t)
            t += (TONE_MS + GAP_MS).toLong()
        }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) keys.entries.firstOrNull { it.value.contains(x, y) }?.let { press(it.key) }
        return false
    }

    override fun onText(text: String) {
        for (ch in text.uppercase(Locale.US)) if (toneOf(ch) != null) press(ch)
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (digits.isNotEmpty()) {
            add("dial" to "DIAL ${digits.takeLast(16)}")
            add("replay" to "REPLAY")
            add("back" to "DELETE LAST")
            add("clear" to "CLEAR")
        }
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "dial" -> try {
                ctx.app.startActivity(
                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(digits.toString())))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (e: Exception) {
                Log.w(TAG, "no dialer", e)
            }
            "replay" -> { val s = digits.toString(); digits.setLength(0); play(s) }
            "back" -> if (digits.isNotEmpty()) digits.setLength(digits.length - 1)
            "clear" -> digits.setLength(0)
        }
        ctx.publish("digits", digits.toString())
        ctx.redraw(0)
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "play" -> play(args["digits"]?.toString() ?: "")
            "clear" -> onMenu("clear")
        }
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (hotSrc !== s.fill) {
            hotSrc = s.fill
            hot.set(s.fill)
            hot.alpha = 90
        }
        val pad = s.text.textSize * 0.5f
        var y = r.top + pad - s.dim.ascent()
        c.drawText("DTMF", r.left + pad, y, s.dim)
        val l = last
        val sounding = l != null && SystemClock.uptimeMillis() - lastAt < TONE_MS + 20
        if (l != null) {
            val f = freqs(l)!!
            val t = String.format(Locale.US, "%d + %d Hz", f.first, f.second)
            val tw = s.dim.measureText(t)
            if (s.dim.measureText("DTMF  ") + tw < r.width() - 2 * pad) {
                c.drawText(t, r.right - pad - tw, y, if (sounding) s.text else s.dim)
            }
        }
        // The number so far, its end if it is long.
        y += s.dim.descent() - s.big.ascent()
        var shown = digits.toString()
        while (shown.isNotEmpty() && s.big.measureText(shown) > r.width() - 2 * pad) shown = shown.substring(1)
        c.drawText(if (shown.isEmpty()) "_" else shown, r.left + pad, y, s.big)

        // The keys fill what is left; the letter column only if it fits.
        val top = y + s.big.descent() + pad
        val gridH = r.bottom - pad - top
        val withLetters = r.width() > gridH * 0.9f
        val cols = if (withLetters) 4 else 3
        val kw = (r.width() - pad * (cols + 1)) / cols
        val kh = (gridH - pad * 3) / 4
        keys.clear()
        if (kh < s.text.fontSpacing) return
        val p = if (s.big.fontSpacing < kh * 0.8f && s.big.measureText("0") < kw * 0.6f) s.big else s.text
        for (row in 0 until 4) for (col in 0 until cols) {
            val ch = LAYOUT[row][col]
            val left = r.left + pad + col * (kw + pad)
            val tp = top + row * (kh + pad)
            val b = RectF(left, tp, left + kw, tp + kh)
            keys[ch] = b
            if (sounding && ch == l) c.drawRect(b, hot)
            c.drawRect(b, s.line)
            val label = ch.toString()
            c.drawText(label, b.centerX() - p.measureText(label) / 2, b.centerY() - (p.ascent() + p.descent()) / 2, p)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        gen?.release()
        gen = null
    }

    companion object {
        private const val TAG = "Keypad"
        private const val VOLUME = 80
        const val TONE_MS = 150
        const val GAP_MS = 90
        private const val MAX_DIGITS = 64

        private val LAYOUT = arrayOf("123A", "456B", "789C", "*0#D")
        private val ROW_HZ = intArrayOf(697, 770, 852, 941)
        private val COL_HZ = intArrayOf(1209, 1336, 1477, 1633)

        /** The (low, high) frequencies of a DTMF key, or null if [ch] is not one. */
        fun freqs(ch: Char): Pair<Int, Int>? {
            for ((r, row) in LAYOUT.withIndex()) {
                val c = row.indexOf(ch)
                if (c >= 0) return ROW_HZ[r] to COL_HZ[c]
            }
            return null
        }

        private fun toneOf(ch: Char): Int? = when (ch) {
            in '0'..'9' -> ToneGenerator.TONE_DTMF_0 + (ch - '0')
            '*' -> ToneGenerator.TONE_DTMF_S
            '#' -> ToneGenerator.TONE_DTMF_P
            'A' -> ToneGenerator.TONE_DTMF_A
            'B' -> ToneGenerator.TONE_DTMF_B
            'C' -> ToneGenerator.TONE_DTMF_C
            'D' -> ToneGenerator.TONE_DTMF_D
            else -> null
        }
    }
}
