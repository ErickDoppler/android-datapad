package com.example.datapad.code

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import com.example.datapad.desk.Theme
import com.example.datapad.ui.Field
import com.example.datapad.ui.Look
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The text of one tab: an ordinary text field that does not wrap, coloured by
 * its dialect, with line numbers down the side. Holding it for a second asks
 * for the menu; a double tap still picks a word.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView", "ClickableViewAccessibility")
class CodeField(
    context: Context,
    private val look: Look,
    first: String,
    dialect: Dialect,
    private val onHold: () -> Unit,
    private val onEdit: () -> Unit,
    onCursor: () -> Unit,
) : Field(context) {

    var dialect = dialect
        set(value) {
            if (value == field) return
            field = value
            gutterFor(lineCountSeen)
            scan()
        }

    private class Ink(color: Int) : ForegroundColorSpan(color)

    private var spans = Spans()
    private val inks = ArrayList<Ink>()
    private var colours = IntArray(Token.entries.size)
    private val numbers = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.RIGHT }
    private val gutterFill = Paint()
    private val pad = look.dp(8f).toInt()
    private var gutter = 0
    private var lineCountSeen = 1

    private var quiet = false // an undo, or our own change: no help with typing
    private var enterAt = -1
    private var braceAt = -1

    // Nullable on purpose: see onSelectionChanged.
    private var cursorListener: (() -> Unit)? = null

    private var edits = 0 // a scan begun before the latest edit is thrown away

    private val rescan = Runnable {
        scan()
        onEdit()
    }

    init {
        cursorListener = onCursor
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setHorizontallyScrolling(true)
        isHorizontalScrollBarEnabled = true
        isVerticalScrollBarEnabled = true
        isSaveEnabled = false
        background = null
        recolourTheme()
        setText(first)
        lineCountSeen = first.count { it == '\n' } + 1
        gutterFor(lineCountSeen)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (quiet || count - before != 1 || count < 1) return
                val last = start + count - 1
                if (s[last] == '\n') enterAt = last
                if (s[last] == '}') braceAt = last
            }

            override fun afterTextChanged(s: Editable) {
                val d = this@CodeField.dialect
                val fix = when {
                    enterAt >= 0 -> Typing.afterEnter(s, enterAt, d)
                    braceAt >= 0 -> Typing.afterBrace(s, braceAt, d)
                    else -> null
                }
                enterAt = -1
                braceAt = -1
                if (fix != null) {
                    quiet = true
                    s.replace(fix.from, fix.to, fix.put)
                    quiet = false
                }
                unmark()
                edits++
                removeCallbacks(rescan)
                // A long program is not read again on every key.
                postDelayed(rescan, if (s.length > BIG) 400L else 90L)
            }
        })
        scan()
    }

    /** Colours that read on the desktop's background, light or dark. */
    private fun recolourTheme() {
        val dark = Theme.withAlpha(look.background, 255).let { Color.red(it) * 3 + Color.green(it) * 6 + Color.blue(it) } < 1280
        val plain = if (dark) 0xFFDCE3E6.toInt() else 0xFF111111.toInt()
        for (t in Token.entries) {
            colours[t.ordinal] = if (dark) {
                when (t) {
                    Token.KEYWORD -> look.accent
                    Token.FUNCTION -> 0xFF8FA8FF.toInt()
                    Token.TYPE -> 0xFFC792EA.toInt()
                    Token.STRING -> 0xFF8CE66E.toInt()
                    Token.NUMBER -> 0xFFFFB454.toInt()
                    Token.COMMENT -> 0xFF6E7F85.toInt()
                    Token.LINE -> 0xFFE6D95C.toInt()
                    Token.DIRECTIVE -> 0xFFFF6FA8.toInt()
                }
            } else {
                when (t) {
                    Token.KEYWORD -> 0xFF0047AB.toInt()
                    Token.FUNCTION -> 0xFF4527A0.toInt()
                    Token.TYPE -> 0xFF6A1B9A.toInt()
                    Token.STRING -> 0xFF1B6E1B.toInt()
                    Token.NUMBER -> 0xFF9A4D00.toInt()
                    Token.COMMENT -> 0xFF66737A.toInt()
                    Token.LINE -> 0xFF7A6200.toInt()
                    Token.DIRECTIVE -> 0xFFB0004E.toInt()
                }
            }
        }
        setTextColor(plain)
        highlightColor = Theme.withAlpha(look.accent, 90)
        numbers.color = look.textDim.color
        numbers.textSize = textSize * 0.85f
        gutterFill.color = look.panel.color or (0xFF shl 24)
    }

    private fun gutterFor(lines: Int) {
        val digits = maxOf(2, lines.toString().length)
        gutter = if (dialect.gutter) (numbers.measureText("0".repeat(digits)) + pad * 1.5f).toInt() else 0
        setPadding(gutter + pad, pad / 2, pad, pad / 2)
    }

    /** Reads the text for what is to be coloured; a long one is coloured when the reading is done. */
    private fun scan() {
        val s = text ?: return
        val d = dialect
        if (s.length <= BIG) {
            spans = Highlighter.scan(s, d)
            recolour()
            return
        }
        val copy = s.toString()
        val at = ++edits
        scanner.execute {
            val found = Highlighter.scan(copy, d)
            post {
                if (at != edits) return@post
                spans = found
                recolour()
            }
        }
    }

    /** Colours the lines in sight and some beyond; the rest wait until scrolled to. */
    private fun recolour() {
        val s = text ?: return
        for (ink in inks) s.removeSpan(ink)
        inks.clear()
        val l = layout
        val from: Int
        val to: Int
        if (l == null || height == 0) {
            from = 0
            to = minOf(s.length, 4000)
        } else {
            val visible = height / lineHeight + 1
            val top = l.getLineForVertical(scrollY)
            from = l.getLineStart((top - visible).coerceAtLeast(0))
            to = l.getLineEnd((top + visible * 2).coerceAtMost(l.lineCount - 1))
        }
        colouredFrom = from
        colouredTo = to
        var i = spans.firstAfter(from)
        while (i < spans.count && spans.start(i) < to) {
            val a = spans.start(i)
            val b = minOf(spans.end(i), s.length)
            if (a < b) {
                val ink = Ink(colours[spans.token(i).ordinal])
                s.setSpan(ink, a, b, Editable.SPAN_EXCLUSIVE_EXCLUSIVE)
                inks.add(ink)
            }
            i++
        }
    }

    private var colouredFrom = 0
    private var colouredTo = 0

    override fun onScrollChanged(horiz: Int, vert: Int, oldHoriz: Int, oldVert: Int) {
        super.onScrollChanged(horiz, vert, oldHoriz, oldVert)
        val l = layout ?: return
        val top = l.getLineStart(l.getLineForVertical(vert))
        val bottom = l.getLineEnd(l.getLineForVertical(vert + height))
        if (top < colouredFrom || bottom > colouredTo) post { recolour() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The keyboard came up: the cursor stays in sight.
        if (h < oldh && isFocused) post { bringPointIntoView(selectionStart.coerceAtLeast(0)) }
        post { recolour() }
    }

    private var measuredWidth = -1

    // Left to itself, a text field that does not wrap lays the whole text out
    // again every time it is measured: seconds for a long program, whenever the
    // keyboard comes or goes. At the same width the old layout is still right.
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val exact = MeasureSpec.getMode(w) == MeasureSpec.EXACTLY && MeasureSpec.getMode(h) == MeasureSpec.EXACTLY
        if (exact && width == measuredWidth && layout != null) {
            setMeasuredDimension(width, MeasureSpec.getSize(h))
            return
        }
        super.onMeasure(w, h)
        measuredWidth = width
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val l = layout ?: return
        if (lineCount != lineCountSeen) {
            lineCountSeen = lineCount
            val was = gutter
            val digits = maxOf(2, lineCount.toString().length)
            if (dialect.gutter && was != (numbers.measureText("0".repeat(digits)) + pad * 1.5f).toInt()) post { gutterFor(lineCountSeen) }
        }
        if (gutter == 0) return
        // Over the text scrolled sideways, so the numbers stay put.
        val left = scrollX.toFloat()
        c.drawRect(left, scrollY.toFloat(), left + gutter, (scrollY + height).toFloat(), gutterFill)
        var line = l.getLineForVertical(scrollY)
        while (line < l.lineCount && l.getLineTop(line) < scrollY + height) {
            c.drawText((line + 1).toString(), left + gutter - pad / 2, (l.getLineBaseline(line) + totalPaddingTop).toFloat(), numbers)
            line++
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // Also called from the superclass constructor, before our fields exist.
        cursorListener?.invoke()
    }

    private var mark: BackgroundColorSpan? = null

    /** Lights up what was found: a field without the keyboard does not show its selection. */
    fun mark(from: Int, to: Int) {
        unmark()
        mark = BackgroundColorSpan(Theme.withAlpha(look.accent, 110)).also {
            text.setSpan(it, from, to, Editable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun unmark() {
        mark?.let { text.removeSpan(it) }
        mark = null
    }

    /** Puts [s] where the cursor or the selection is. */
    fun type(s: String) {
        val a = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val b = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)
        text.replace(a, b, s)
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        quiet = true
        try {
            // Plain, or the colours of what was copied would stick to it.
            return super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)
        } finally {
            quiet = false
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_TAB && !event.isCtrlPressed && !event.isAltPressed) {
            type(TAB)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ------------------------------------------------------------------- hold

    private var downX = 0f
    private var downY = 0f
    private var held = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private val hold = Runnable {
        held = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.onTouchEvent(cancel)
        cancel.recycle()
        onHold()
    }

    // The system's own long press would start a selection long before our second is up.
    override fun performLongClick(): Boolean = true
    override fun performLongClick(x: Float, y: Float): Boolean = true

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = false
                downX = e.x
                downY = e.y
                if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                    held = true
                    onHold()
                    return true
                }
                postDelayed(hold, HOLD_MS)
            }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) removeCallbacks(hold)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
        }
        return if (held) true else super.onTouchEvent(e)
    }


    override fun onDetachedFromWindow() {
        removeCallbacks(hold)
        super.onDetachedFromWindow()
    }

    companion object {
        const val TAB = "    "
        const val HOLD_MS = 1000L

        /** From this length a program is read for colours away from the screen's thread. */
        private const val BIG = 40_000
        private val scanner = Executors.newSingleThreadExecutor { Thread(it, "highlight").apply { isDaemon = true } }
    }
}
