package com.example.datapad.security

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.example.datapad.desk.Theme
import java.util.Calendar
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.min

/**
 * The lock screen, and the same screen for setting or checking the secret
 * from SETTINGS > SECURITY. A layer over the desktop like the screensaver;
 * DesktopActivity decides what an entry means.
 *
 * A PIN is typed on a keypad drawn here (or a keyboard's digits); a password
 * in a masked field with the soft keyboard (or a hardware one). What is typed
 * is kept in a char array that is blanked once handed over, never in a String.
 *
 * A press of two seconds or more anywhere off the keys is reported to
 * [onLongPress], for the ZZZ trigger, which works here without unlocking.
 */
@SuppressLint("ViewConstructor")
class LockView(context: Context) : View(context) {

    var onSubmit: ((CharArray) -> Unit)? = null
    var onCancel: (() -> Unit)? = null
    var onLongPress: ((Long) -> Unit)? = null

    private var kind = SecretHash.Kind.PIN
    private var title = "LOCKED"
    private var cancellable = false
    private var masked = true
    private var note: String? = null
    private var noteIsError = false
    private var waitUntil = 0L // wall clock

    private val entry = CharArray(SecretHash.PASSWORD_MAX)
    private var len = 0

    val showing: Boolean get() = visibility == VISIBLE

    /**
     * True while what was submitted is being hashed off the main thread
     * (about a second on a 2013 tablet): the keys take nothing meanwhile.
     */
    var busy = false
        set(v) {
            field = v
            if (v) say("CHECKING...") else if (note == "CHECKING...") say(null)
        }

    init {
        visibility = GONE
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    // ------------------------------------------------------------------ paints

    private val mono = Typeface.MONOSPACE
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(mono, Typeface.BOLD) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono }
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono }
    private val error = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; color = 0xFFFF2A6D.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hot = Paint(Paint.ANTI_ALIAS_FLAG)

    fun applyTheme(t: Theme) {
        setBackgroundColor(t.background)
        big.color = t.main
        text.color = t.main
        dim.color = t.dim
        line.color = t.frameLine
        fill.color = t.main
        hot.color = Theme.withAlpha(t.main, 60)
        invalidate()
    }

    // ------------------------------------------------------------------ state

    /**
     * Shows the screen asking for [kind] under [title]. [cancellable] adds a ✕
     * (settings, not the lock). Only something that is not a secret shows what
     * is typed ([masked] false).
     */
    fun ask(kind: SecretHash.Kind, title: String, cancellable: Boolean, masked: Boolean = true) {
        this.masked = masked
        this.kind = kind
        this.title = title
        this.cancellable = cancellable
        clearEntry()
        busy = false
        note = null
        visibility = VISIBLE
        requestFocus()
        if (kind == SecretHash.Kind.PASSWORD) post { showKeyboard() }
        invalidate()
    }

    fun hide() {
        removeCallbacks(tick)
        hideKeyboard()
        clearEntry()
        busy = false
        visibility = GONE
    }

    fun say(text: String?, isError: Boolean = false) {
        note = text
        noteIsError = isError
        invalidate()
    }

    /** No entry is accepted before [until] (wall clock); a countdown shows meanwhile. */
    fun refuseUntil(until: Long) {
        waitUntil = until
        invalidate()
    }

    private fun clearEntry() {
        entry.fill(' ')
        len = 0
    }

    private fun waiting(): Long = (waitUntil - System.currentTimeMillis()).coerceAtLeast(0)

    private fun type(c: Char) {
        if (busy || waiting() > 0) return
        if (kind == SecretHash.Kind.PIN && (c !in '0'..'9' || len >= SecretHash.PIN_MAX)) return
        if (len >= entry.size) return
        entry[len++] = c
        if (note != null && noteIsError) note = null
        invalidate()
    }

    private fun backspace() {
        if (busy) return
        if (len > 0) entry[--len] = ' '
        invalidate()
    }

    private fun submit() {
        if (busy || waiting() > 0 || len == 0) return
        val out = entry.copyOf(len)
        clearEntry()
        invalidate()
        onSubmit?.invoke(out)
    }

    // ------------------------------------------------------------------ keys

    /** A key from the activity while this screen shows. True if used. */
    fun key(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        when (e.keyCode) {
            KeyEvent.KEYCODE_DEL -> backspace()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> submit()
            KeyEvent.KEYCODE_ESCAPE -> if (cancellable) onCancel?.invoke()
            else -> {
                val uc = e.unicodeChar
                if (uc in 0x20..0x7E || (kind == SecretHash.Kind.PASSWORD && uc > 0x7E)) type(uc.toChar()) else return false
            }
        }
        return true
    }

    override fun onCheckIsTextEditor() = showing && kind == SecretHash.Kind.PASSWORD

    override fun onCreateInputConnection(out: EditorInfo): InputConnection? {
        if (!onCheckIsTextEditor()) return null
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_DONE or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return object : BaseInputConnection(this, false) {
            override fun commitText(t: CharSequence, newCursorPosition: Int): Boolean {
                for (c in t) if (c == '\n') submit() else type(c)
                return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength) { backspace() }
                return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean { key(event); return true }
            override fun performEditorAction(actionCode: Int): Boolean { submit(); return true }
        }
    }

    private fun showKeyboard() {
        if (!showing) return
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    private fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    // ------------------------------------------------------------------ touch

    private class Key(val label: String, val box: RectF, val act: () -> Unit)

    private val keys = ArrayList<Key>()
    private val cancelBox = RectF()
    private val fieldBox = RectF()
    private var pressed: Key? = null
    private var downX = 0f
    private var downY = 0f
    private var downT = 0L
    private var offKeys = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downT = SystemClock.uptimeMillis()
                pressed = keys.firstOrNull { it.box.contains(e.x, e.y) }
                offKeys = pressed == null && !cancelBox.contains(e.x, e.y) && !fieldBox.contains(e.x, e.y)
                pressed?.let { it.act(); performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY) }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (offKeys && hypot(e.x - downX, e.y - downY) > dp(24f)) offKeys = false
            MotionEvent.ACTION_UP -> {
                if (cancellable && cancelBox.contains(e.x, e.y) && cancelBox.contains(downX, downY)) onCancel?.invoke()
                else if (fieldBox.contains(e.x, e.y) && kind == SecretHash.Kind.PASSWORD) showKeyboard()
                else if (offKeys) {
                    val held = SystemClock.uptimeMillis() - downT
                    if (held >= ZzzTrigger.PRESS_MS) onLongPress?.invoke(held)
                }
                pressed = null
                offKeys = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pressed = null; offKeys = false; invalidate() }
        }
        return true
    }

    // ------------------------------------------------------------------ drawing

    private val cal = Calendar.getInstance()
    private val tick = Runnable { invalidate() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val unit = min(w, h)
        val landscape = w > h * 1.2f
        val pad = unit * 0.04f
        big.textSize = unit * 0.14f
        text.textSize = unit * 0.045f
        dim.textSize = unit * 0.035f
        error.textSize = dim.textSize

        // The info column: time, title, entry, note.
        val infoW = if (landscape && kind == SecretHash.Kind.PIN) w * 0.5f else w
        cal.timeInMillis = System.currentTimeMillis()
        val time = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        var y = pad - big.ascent()
        center(c, time, infoW / 2, y, big)
        y += big.descent() + pad - text.ascent()
        center(c, title, infoW / 2, y, text)
        y += text.descent() + pad

        val fieldH = text.fontSpacing * 1.6f
        val fieldW = min(infoW - 2 * pad, unit * 0.9f)
        fieldBox.set(infoW / 2 - fieldW / 2, y, infoW / 2 + fieldW / 2, y + fieldH)
        c.drawRect(fieldBox, line)
        val shown = if (len == 0) (if (kind == SecretHash.Kind.PIN) "" else "TAP TO TYPE") else if (masked) "*".repeat(len) else String(entry, 0, len).uppercase(Locale.US)
        center(c, shown, fieldBox.centerX(), fieldBox.centerY() - (text.ascent() + text.descent()) / 2, if (len == 0) dim else text)
        y = fieldBox.bottom + pad - dim.ascent()

        val wait = waiting()
        val msg = if (wait > 0) "TOO MANY TRIES - WAIT ${(wait + 999) / 1000} S" else note
        if (msg != null) {
            val p = if (wait > 0 || noteIsError) error else dim
            for (l in wrap(msg, infoW - 2 * pad, p)) { center(c, l, infoW / 2, y, p); y += p.fontSpacing }
        }
        // A countdown ticks each half second; otherwise only the clock needs a redraw.
        removeCallbacks(tick)
        postDelayed(tick, if (wait > 0) 500L else 20_000L)

        // ✕ for the settings flows.
        if (cancellable) {
            val s = text.textSize * 1.6f
            cancelBox.set(w - pad - s, pad, w - pad, pad + s)
            val i = s * 0.25f
            c.drawLine(cancelBox.left + i, cancelBox.top + i, cancelBox.right - i, cancelBox.bottom - i, error.apply { strokeWidth = 4f })
            c.drawLine(cancelBox.right - i, cancelBox.top + i, cancelBox.left + i, cancelBox.bottom - i, error)
        } else {
            cancelBox.setEmpty()
        }

        keys.clear()
        if (kind == SecretHash.Kind.PIN) {
            // The keypad: beside the info in landscape, under it in portrait.
            val left: Float
            val top: Float
            val room: Float
            if (landscape) {
                room = min(w * 0.45f, h - 2 * pad)
                left = w * 0.5f + (w * 0.5f - room * 0.75f) / 2
                top = (h - room) / 2
            } else {
                room = min(w - 2 * pad, h - y - 2 * pad)
                left = (w - room * 0.75f) / 2
                top = y + pad
            }
            val cell = room / 4
            val labels = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "<", "0", "OK")
            for ((k, l) in labels.withIndex()) {
                val col = k % 3
                val row = k / 3
                val b = RectF(left + col * cell + cell * 0.06f, top + row * cell + cell * 0.06f,
                    left + (col + 1) * cell - cell * 0.06f, top + (row + 1) * cell - cell * 0.06f)
                val act: () -> Unit = when (l) {
                    "<" -> ::backspace
                    "OK" -> ::submit
                    else -> { { type(l[0]) } }
                }
                val key = Key(l, b, act)
                keys += key
                if (pressed?.label == l) c.drawRect(b, hot)
                c.drawRect(b, line)
                center(c, l, b.centerX(), b.centerY() - (text.ascent() + text.descent()) / 2, if (wait > 0) dim else text)
            }
        } else {
            val hint = "ENTER WHEN DONE"
            center(c, hint, w / 2, h - pad, dim)
        }
    }

    /** [s] broken at spaces into lines no wider than [max]. */
    private fun wrap(s: String, max: Float, p: Paint): List<String> {
        val out = ArrayList<String>()
        var line = ""
        for (word in s.split(' ')) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && p.measureText(next) > max) { out += line; line = word } else line = next
        }
        if (line.isNotEmpty()) out += line
        return out
    }

    private fun center(c: Canvas, s: String, x: Float, y: Float, p: Paint) {
        c.drawText(s, x - p.measureText(s) / 2, y, p)
    }
}
