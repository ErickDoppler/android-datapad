package com.example.datapad.files

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.datapad.ui.Field
import com.example.datapad.ui.Look
import com.example.datapad.ui.SoftKeys

/**
 * The browser's windows-on-top: questions, text fields, the editor and the
 * viewers. Plain framework views in the desktop's colours, stacked; the one on
 * top takes the touches, and Back asks it to leave.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility", "SetTextI18n")
class Dialogs(context: Context, private val look: Look, private val onActivity: () -> Unit) : FrameLayout(context) {

    private class Layer(val view: View, val onBack: () -> Unit, val onGone: () -> Unit)

    private val layers = ArrayList<Layer>()

    val open: Boolean get() = layers.isNotEmpty()

    private fun dp(v: Float) = look.dp(v).toInt()

    fun frame(color: Int = look.accent): GradientDrawable = GradientDrawable().apply {
        setColor(look.panel.color or (0xFF shl 24))
        setStroke(dp(1f).coerceAtLeast(1), color)
    }

    fun label(text: String, color: Int = look.text.color, size: Float = 14f): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        typeface = Typeface.MONOSPACE
    }

    fun button(text: String, danger: Boolean = false, action: () -> Unit): TextView {
        val color = if (danger) look.danger else look.accent
        return label(text, color).apply {
            gravity = Gravity.CENTER
            background = frame(color)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            setOnClickListener { action() }
        }
    }

    fun row(vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        for (v in views) addView(v, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8f) })
    }

    fun field(value: String, hint: String, password: Boolean = false, onDone: (() -> Unit)? = null): EditText =
        Field(context).apply {
            setText(value)
            this.hint = hint
            setTextColor(look.accent)
            setHintTextColor(look.textDim.color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.MONOSPACE
            background = frame(look.textDim.color)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or
                if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            // The full-screen "extract" keyboard of landscape would hide the dialog.
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            // DONE from the on-screen keyboard, Enter from a real one (which would otherwise move on to a button).
            setOnEditorActionListener { _, action, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER || event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (onDone == null || !(action == EditorInfo.IME_ACTION_DONE || enter)) return@setOnEditorActionListener false
                if (event == null || (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)) onDone()
                true
            }
            watch(this) {}
        }

    /** Calls [changed] on typing, which also counts as the user being there. */
    fun watch(field: EditText, changed: () -> Unit) {
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = onActivity()
            override fun afterTextChanged(s: Editable?) = changed()
        })
    }

    fun focus(field: EditText) {
        field.post {
            field.requestFocus()
            field.setSelection(field.text.length)
            SoftKeys.show(field)
        }
    }

    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    /** Shows [view] over everything; [full] makes it fill the panel, else it is a box near the top. */
    fun push(view: View, full: Boolean = false, onBack: (() -> Unit)? = null, onGone: () -> Unit = {}) {
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(0xB0000000.toInt())
            isClickable = true // nothing falls through
        }
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val params = if (full) {
            LayoutParams(-1, -1).apply { setMargins(w / 20, h / 20, w / 20, h / 20) }
        } else {
            LayoutParams(minOf(w * 8 / 10, dp(560f)), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = h / 40 }
        }
        // A box scrolls when the keyboard leaves it less room than it needs.
        scrim.addView(if (full) view else ScrollView(context).apply { addView(view) }, params)
        addView(scrim, LayoutParams(-1, -1))
        layers += Layer(scrim, onBack ?: { pop() }, onGone)
    }

    fun pop() {
        val l = layers.removeLastOrNullCompat() ?: return
        hideKeyboard()
        removeView(l.view)
        l.onGone()
    }

    fun clear() {
        while (open) pop()
    }

    fun back() {
        layers.lastOrNull()?.onBack?.invoke()
    }

    private fun <T> ArrayList<T>.removeLastOrNullCompat(): T? = if (isEmpty()) null else removeAt(lastIndex)

    /**
     * A box with fields. Its answers sit beside the title: in landscape the
     * keyboard covers the lower half of the screen.
     */
    fun form(title: String, ok: String, onOk: () -> Unit): LinearLayout {
        val box = box("")
        box.removeAllViews()
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(title, size = 16f), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(row(button(ok) { onOk() }, button("CANCEL") { pop() }))
        box.addView(head)
        return box
    }

    /**
     * A box of things to pick from. CANCEL sits beside the title, and
     * [pushChoices] lets a tap outside leave as well: the datapad hides
     * Android's Back button.
     */
    fun choices(title: String): LinearLayout {
        val box = box("")
        box.removeAllViews()
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(title, size = 16f), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(button("CANCEL") { pop() })
        box.addView(head)
        return box
    }

    fun pushChoices(box: LinearLayout) {
        box.isClickable = true // a tap between the buttons stays inside
        push(box)
        layers.last().view.setOnClickListener { pop() }
    }

    fun box(title: String, danger: Boolean = false): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = frame(if (danger) look.danger else look.accent)
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        addView(label(title, if (danger) look.danger else look.accent, 16f))
    }

    fun add(box: LinearLayout, view: View, top: Float = 8f) {
        box.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2).apply { topMargin = dp(top) })
    }

    class Choice(val label: String, val danger: Boolean = false, val run: () -> Unit = {})

    /** A question with its answers; CANCEL is added. Choosing closes it first. */
    fun ask(title: String, lines: List<String>, vararg choices: Choice, danger: Boolean = false) {
        val box = box(title, danger)
        for (line in lines) add(box, label(line, look.textDim.color), 6f)
        val buttons = choices.map { c -> button(c.label, c.danger) { pop(); c.run() } } + button("CANCEL") { pop() }
        add(box, row(*buttons.toTypedArray()), 14f)
        push(box)
    }
}

/** The progress bar of a running job: slanted blocks filling up, a light running through them. */
@SuppressLint("ViewConstructor")
class ProgressView(context: Context, private val look: Look, private val job: Job) : View(context) {

    private val text = Paint(look.textSmall)
    private val dim = Paint(look.textDim).apply { textSize = text.textSize }
    private val big = Paint(look.text).apply { textSize = look.sp(28f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slant = android.graphics.Path()
    private val bar = RectF()
    private val started = SystemClock.uptimeMillis()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (big.textSize + text.textSize * 8).toInt())
    }

    override fun onDraw(c: Canvas) {
        val p = job.progress
        val scanning = p.phase == "SCANNING"
        val part = when {
            scanning -> 0f
            p.totalBytes > 0 -> p.doneBytes.toFloat() / p.totalBytes
            p.totalFiles > 0 -> p.doneFiles.toFloat() / p.totalFiles
            else -> 0f
        }.coerceIn(0f, 1f)
        val t = SystemClock.uptimeMillis() - started
        var y = big.textSize
        c.drawText(if (scanning) "--%" else "${(part * 100).toInt()}%", 0f, y, big)
        val phase = if (p.cancelled) "STOPPING" else p.phase
        c.drawText(phase + ".".repeat((t / 300 % 4).toInt()), big.measureText("100% "), y, text)

        bar.set(0f, y + text.textSize * 0.8f, width.toFloat(), y + text.textSize * 3f)
        val n = 32
        val w = bar.width() / n
        val lean = bar.height() * 0.35f
        val sweep = (t % 1400) / 1400f * (n + 8) - 4
        for (i in 0 until n) {
            val x = bar.left + i * w
            slant.rewind()
            slant.moveTo(x + lean, bar.top)
            slant.lineTo(x + w * 0.78f + lean, bar.top)
            slant.lineTo(x + w * 0.78f, bar.bottom)
            slant.lineTo(x, bar.bottom)
            slant.close()
            val lit = if (scanning) false else i < part * n
            val glow = (1f - kotlin.math.abs(i - sweep) / 4f).coerceAtLeast(0f)
            fill.color = look.accent
            fill.alpha = if (lit) (170 + 85 * glow).toInt() else (30 + 110 * glow).toInt()
            c.drawPath(slant, fill)
        }

        y = bar.bottom + text.textSize * 1.6f
        val files = "${p.doneFiles} / ${p.totalFiles} FILES"
        val bytes = if (p.totalBytes > 0) {
            val perSecond = if (t > 500) p.doneBytes * 1000 / t else 0
            "   ${Paths.shortSize(p.doneBytes)} / ${Paths.shortSize(p.totalBytes)}   ${Paths.shortSize(perSecond)}/s"
        } else ""
        c.drawText(files + bytes, 0f, y, text)
        y += text.textSize * 1.6f
        val name = p.current
        val fits = dim.breakText(name, true, width.toFloat(), null)
        c.drawText(name.take(fits), 0f, y, dim)
        if (job.outcome == null) postInvalidateDelayed(40)
    }
}
