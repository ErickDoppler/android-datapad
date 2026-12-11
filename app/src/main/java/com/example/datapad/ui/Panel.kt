package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind

/**
 * A form shown over the desktop: a tool's settings or the desktop's own. The
 * desktop draws the frame, the title bar and the close box, and hands the
 * rest of the box to the panel. Taps always arrive; a drag only if
 * DRAG_START returns true. Main thread.
 */
interface Panel {
    val title: String

    /** True for a panel that takes the whole screen, such as HELP. */
    val wide: Boolean get() = false

    /** True for a panel that is the whole screen with no frame, title or close box; it closes itself. */
    val bare: Boolean get() = false

    /** True for a panel that is a tool shown whole (an area too small for it showed an icon); its presses reach the tool. */
    val hosted: Boolean get() = false
    fun draw(c: Canvas, r: RectF, s: ToolStyle)
    fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean
    fun onClosed() {}

    /** Given by the desktop when the panel opens: shows or hides the soft keyboard for it. */
    fun attach(keyboard: (Boolean) -> Unit) {}

    /** Typing, while the panel holds the keyboard. */
    fun onText(t: String) {}
    fun onKey(code: Int, ctrl: Boolean): Boolean = false
    fun onKeyboardClosed() {}
}
