package com.example.datapad.files

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.example.datapad.ui.Look
import kotlin.math.abs
import kotlin.math.hypot

/** One of the two panes. */
class Pane(val index: Int) {
    var path = Paths.PLACES
    /** As shown: ".." first, except in the places list. */
    var items: List<FileItem> = emptyList()
    /** In the places list, where each entry leads. */
    var targets: Map<String, String> = emptyMap()
    var cursor = 0
    val selected = LinkedHashSet<String>()
    var scroll = 0f
    var sort = SortKey.NAME
    var reverse = false
    var loading = false
    var error: String? = null
    var generation = 0

    val current: FileItem? get() = items.getOrNull(cursor)

    /** What an action works on: the selection, or else the entry under the cursor. */
    fun marked(): List<FileItem> {
        if (path == Paths.PLACES) return emptyList()
        if (selected.isNotEmpty()) return items.filter { it.name in selected }
        return listOfNotNull(current?.takeIf { it.name != UP })
    }

    companion object {
        const val UP = ".."
    }
}

enum class Button(val key: String, val label: String) {
    VIEW("F3", "VIEW"), EDIT("F4", "EDIT"), COPY("F5", "COPY"), MOVE("F6", "MOVE"),
    MKDIR("F7", "MKDIR"), RENAME("F2", "RENAME"), DELETE("F8", "DELETE"), EXIT("F10", "EXIT")
}

/**
 * The browser's face: two panes with their headers, the info line and the
 * action buttons, filling 90 % of the screen. It draws and recognises
 * gestures; [Host] decides what they mean.
 *
 * Gestures: tap picks, double tap opens, a right click or a long press selects,
 * a sideways drag carries files to the other pane (with a mouse, any drag),
 * an up-and-down drag scrolls.
 */
@SuppressLint("ViewConstructor")
class BrowserView(context: Context, private val look: Look, private val panes: List<Pane>, private val host: Host) : View(context) {

    interface Host {
        val active: Int
        fun activate(pane: Pane)
        fun pick(pane: Pane, row: Int)
        fun open(pane: Pane, row: Int)
        fun select(pane: Pane, row: Int)
        fun editPath(pane: Pane)
        fun sortBy(pane: Pane, key: SortKey)
        fun drop(from: Pane, items: List<FileItem>, to: String)
        fun press(button: Button)
        fun longPress(button: Button)
        /** A finger rested somewhere for [ms] (the ZZZ trigger counts these). */
        fun held(ms: Long)
        fun info(): Pair<String, Boolean>

        /** Where ".." leads from [path]. */
        fun up(path: String): String
    }

    private class PaneBox {
        val frame = RectF()
        val path = RectF()
        val sorts = Array(SortKey.values().size) { RectF() }
        val list = RectF()
    }

    private val box = RectF()
    private val boxes = listOf(PaneBox(), PaneBox())
    private val infoBox = RectF()
    private val buttonBoxes = Array(Button.values().size) { RectF() }

    private val text = Paint(look.textSmall)
    private val dim = Paint(look.textDim).apply { textSize = text.textSize }
    private val marked = Paint(text).apply { color = Color.rgb(0xFF, 0xD4, 0x00) }
    private val solid = Paint()

    private val rowH = text.textSize * 1.9f
    private val pad = text.textSize * 0.5f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 1.5f

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun recolour() {
        text.color = look.accent
        dim.color = look.textDim.color
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutBoxes()

    private fun layoutBoxes() {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f)
        val buttonH = text.textSize * 3.2f
        val infoH = text.textSize * 2f
        val buttonTop = box.bottom - buttonH
        infoBox.set(box.left, buttonTop - infoH, box.right, buttonTop)
        val n = buttonBoxes.size
        for (i in 0 until n) buttonBoxes[i].set(box.left + box.width() * i / n, buttonTop, box.left + box.width() * (i + 1) / n, box.bottom)

        val half = box.width() / 2
        val sortW = SortKey.values().maxOf { text.measureText(it.label) } + pad * 2
        val lineH = text.textSize * 2.2f
        for ((i, b) in boxes.withIndex()) {
            b.frame.set(box.left + half * i, box.top, box.left + half * (i + 1), infoBox.top)
            val sortsW = sortW * b.sorts.size
            // Sorting beside the path when there is room, else under it.
            val oneLine = half > sortsW * 2.2f
            val sortTop = if (oneLine) b.frame.top else b.frame.top + lineH
            for (k in b.sorts.indices) {
                b.sorts[k].set(b.frame.left + sortW * k, sortTop, b.frame.left + sortW * (k + 1), sortTop + lineH)
            }
            b.path.set(if (oneLine) b.frame.left + sortsW else b.frame.left, b.frame.top, b.frame.right, b.frame.top + lineH)
            b.list.set(b.frame.left, sortTop + lineH, b.frame.right, b.frame.bottom)
        }
    }

    // ----------------------------------------------------------------- drawing

    private fun baseline(p: Paint, centre: Float) = centre - (p.ascent() + p.descent()) / 2

    private fun fit(s: String, p: Paint, room: Float, keepEnd: Boolean = false): String {
        if (p.measureText(s) <= room) return s
        var n = p.breakText(s, !keepEnd, (room - p.measureText("~")).coerceAtLeast(0f), null)
        if (n < 0) n = 0
        return if (keepEnd) "~" + s.takeLast(n) else s.take(n) + "~"
    }

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), look.outsideShade)
        solid.color = look.background
        c.drawRect(box, solid)
        for ((i, p) in panes.withIndex()) drawPane(c, p, boxes[i], i == host.active)
        val (info, alert) = host.info()
        c.drawRect(infoBox, look.panelLine)
        c.drawText(fit(info, text, infoBox.width() - pad * 2), infoBox.left + pad, baseline(text, infoBox.centerY()),
            if (alert) marked else text)
        for ((i, b) in Button.values().withIndex()) {
            val r = buttonBoxes[i]
            c.drawRect(r, if (b == Button.EXIT) look.dangerLine else look.panelLine)
            val full = "${b.key} ${b.label}"
            val label = if (text.measureText(full) < r.width() - pad) full else fit(b.label, text, r.width() - 4f)
            c.drawText(label, r.centerX() - text.measureText(label) / 2, baseline(text, r.centerY()), text)
        }
        c.drawRect(box, look.panelLine)
        drawDrag(c)
        if (!scroller.isFinished && scroller.computeScrollOffset()) {
            flung?.let { it.scroll = scroller.currY.toFloat() }
            postInvalidateOnAnimation()
        }
    }

    private fun maxScroll(p: Pane, b: PaneBox) = (p.items.size * rowH - b.list.height()).coerceAtLeast(0f)

    private fun drawPane(c: Canvas, p: Pane, b: PaneBox, active: Boolean) {
        val line = if (active) look.panelLine else look.frame
        if (active) c.drawRect(b.path, look.targetFill)
        val path = fit(Paths.label(p.path), text, b.path.width() - pad * 2, keepEnd = true)
        c.drawText(path, b.path.left + pad, baseline(text, b.path.centerY()), if (active) text else dim)
        for ((k, key) in SortKey.values().withIndex()) {
            val r = b.sorts[k]
            val on = p.sort == key
            if (on) c.drawRect(r, look.targetFill)
            c.drawRect(r, look.frame)
            val label = key.label + if (on && p.reverse) "^" else ""
            c.drawText(label, r.centerX() - text.measureText(label) / 2, baseline(text, r.centerY()), if (on) text else dim)
        }

        c.save()
        c.clipRect(b.list)
        p.scroll = p.scroll.coerceIn(0f, maxScroll(p, b))
        var i = (p.scroll / rowH).toInt()
        var y = b.list.top + i * rowH - p.scroll
        while (i < p.items.size && y < b.list.bottom) {
            val item = p.items[i]
            val selected = item.name in p.selected
            if (i == p.cursor) {
                if (active) c.drawRect(b.list.left, y, b.list.right, y + rowH, look.pressed)
                else c.drawRect(b.list.left + 1, y, b.list.right - 1, y + rowH, look.frame)
            }
            val size = when {
                p.path == Paths.PLACES -> ""
                item.name == Pane.UP -> "<UP>"
                item.isDir -> "<DIR>"
                else -> Paths.shortSize(item.size)
            }
            val paint = if (selected) marked else text
            val sizeW = text.measureText(size)
            val name = (if (selected) "* " else "") + item.name + if (item.isDir && p.path != Paths.PLACES && item.name != Pane.UP) "/" else ""
            c.drawText(fit(name, paint, b.list.width() - sizeW - pad * 3), b.list.left + pad, baseline(paint, y + rowH / 2), paint)
            c.drawText(size, b.list.right - pad - sizeW, baseline(text, y + rowH / 2), if (selected) marked else dim)
            y += rowH
            i++
        }
        val note = p.error ?: if (p.loading) "READING..." else null
        if (note != null) c.drawText(fit(note, marked, b.list.width() - pad * 2), b.list.left + pad, baseline(marked, y + rowH / 2), marked)
        else if (p.items.size <= 1 && p.path != Paths.PLACES) c.drawText("EMPTY", b.list.left + pad, baseline(dim, y + rowH / 2), dim)
        c.restore()
        c.drawRect(b.frame, line)
        c.drawLine(b.list.left, b.list.top, b.list.right, b.list.top, line)
    }

    private fun drawDrag(c: Canvas) {
        if (gesture != Gesture.CARRY) return
        val to = dropTarget(lastX, lastY)
        val label = "COPY " + if (carried.size == 1) carried[0].name else "${carried.size} ITEMS"
        if (to != null) c.drawRect(to.second, look.drawnCell)
        val w = text.measureText(label) + pad * 2
        val x = (lastX - w / 2).coerceIn(0f, width - w)
        val y = (lastY - rowH * 2).coerceAtLeast(0f)
        c.drawRect(x, y, x + w, y + rowH, look.panel)
        c.drawRect(x, y, x + w, y + rowH, look.panelLine)
        c.drawText(label, x + pad, baseline(text, y + rowH / 2), text)
    }

    // ---------------------------------------------------------------- gestures

    private enum class Gesture { NONE, PRESS, HELD, SCROLL, CARRY, DONE }

    private class Hit(val pane: Int = -1, val row: Int = -1, val sort: SortKey? = null, val path: Boolean = false, val button: Button? = null)

    private var gesture = Gesture.NONE
    private var hit = Hit()
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downAt = 0L
    private var mouse = false
    private var startScroll = 0f
    private var carried: List<FileItem> = emptyList()

    private var tapPane = -1
    private var tapName: String? = null
    private var tapAt = 0L

    private var velocity: VelocityTracker? = null
    private val scroller = OverScroller(context)
    private var flung: Pane? = null

    private fun rowAt(i: Int, y: Float): Int {
        val row = ((y - boxes[i].list.top + panes[i].scroll) / rowH).toInt()
        return if (row in panes[i].items.indices) row else -1
    }

    private fun hitTest(x: Float, y: Float): Hit {
        buttonBoxes.indexOfFirst { it.contains(x, y) }.let { if (it >= 0) return Hit(button = Button.values()[it]) }
        for ((i, b) in boxes.withIndex()) {
            if (!b.frame.contains(x, y)) continue
            b.sorts.indexOfFirst { it.contains(x, y) }.let { if (it >= 0) return Hit(i, sort = SortKey.values()[it]) }
            if (b.path.contains(x, y)) return Hit(i, path = true)
            return Hit(i, row = if (b.list.contains(x, y)) rowAt(i, y) else -1)
        }
        return Hit()
    }

    /** Where carried files would go if let go here: the folder, and what to light up. */
    private fun dropTarget(x: Float, y: Float): Pair<String, RectF>? {
        val from = panes[hit.pane]
        val i = boxes.indexOfFirst { it.frame.contains(x, y) }
        if (i < 0) return null
        val p = panes[i]
        val b = boxes[i]
        val row = if (b.list.contains(x, y)) rowAt(i, y) else -1
        val item = p.items.getOrNull(row)
        if (item != null && item.isDir && !(p === from && item in carried)) {
            val to = when {
                p.path == Paths.PLACES -> p.targets[item.name]
                item.name == Pane.UP -> host.up(p.path).takeIf { it != Paths.PLACES }
                else -> Paths.child(p.path, item.name)
            }
            if (to != null) {
                val top = b.list.top + row * rowH - p.scroll
                return to to RectF(b.list.left, top, b.list.right, top + rowH)
            }
        }
        return if (p !== from && p.path != Paths.PLACES) p.path to RectF(b.list) else null
    }

    private val longPress = Runnable {
        if (gesture != Gesture.PRESS) return@Runnable
        gesture = Gesture.HELD
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val h = hit
        when {
            h.button != null -> host.longPress(h.button)
            h.path -> host.editPath(panes[h.pane])
            h.row >= 0 -> host.select(panes[h.pane], h.row)
        }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        lastX = e.x
        lastY = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                scroller.forceFinished(true)
                downX = e.x
                downY = e.y
                downAt = SystemClock.uptimeMillis()
                mouse = e.isFromSource(InputDevice.SOURCE_MOUSE)
                hit = hitTest(e.x, e.y)
                if (hit.pane >= 0) {
                    host.activate(panes[hit.pane])
                    startScroll = panes[hit.pane].scroll
                }
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                if (mouse && e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                    gesture = Gesture.DONE
                    if (hit.row >= 0) host.select(panes[hit.pane], hit.row)
                } else {
                    gesture = Gesture.PRESS
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong() + 100)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                val dx = e.x - downX
                val dy = e.y - downY
                if ((gesture == Gesture.PRESS || gesture == Gesture.HELD) && hypot(dx, dy) > slop) {
                    removeCallbacks(longPress)
                    val p = panes.getOrNull(hit.pane)
                    val item = p?.items?.getOrNull(hit.row)
                    val carry = p != null && item != null && item.name != Pane.UP && p.path != Paths.PLACES &&
                        (mouse || gesture == Gesture.HELD || abs(dx) > abs(dy))
                    gesture = when {
                        carry -> {
                            carried = if (item!!.name in p!!.selected) p.marked() else listOf(item)
                            Gesture.CARRY
                        }
                        gesture == Gesture.PRESS && p != null && !hit.path && hit.sort == null -> Gesture.SCROLL
                        else -> Gesture.DONE
                    }
                }
                if (gesture == Gesture.SCROLL) panes[hit.pane].scroll = (startScroll - dy).coerceIn(0f, maxScroll(panes[hit.pane], boxes[hit.pane]))
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val ms = SystemClock.uptimeMillis() - downAt
                if (gesture == Gesture.PRESS || gesture == Gesture.HELD) host.held(ms)
                when (gesture) {
                    Gesture.PRESS -> tap()
                    Gesture.CARRY -> dropTarget(e.x, e.y)?.let { host.drop(panes[hit.pane], carried, it.first) }
                    Gesture.SCROLL -> fling(e)
                    else -> Unit
                }
                end()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                end()
            }
        }
        invalidate()
        return true
    }

    private fun end() {
        gesture = Gesture.NONE
        velocity?.recycle()
        velocity = null
    }

    private fun tap() {
        val h = hit
        val p = panes.getOrNull(h.pane)
        when {
            h.button != null -> host.press(h.button)
            p == null -> Unit
            h.sort != null -> host.sortBy(p, h.sort)
            h.row >= 0 -> {
                val name = p.items[h.row].name
                val now = SystemClock.uptimeMillis()
                if (tapPane == h.pane && tapName == name && now - tapAt < DOUBLE_MS) {
                    tapName = null
                    host.open(p, h.row)
                } else {
                    tapPane = h.pane
                    tapName = name
                    tapAt = now
                    host.pick(p, h.row)
                }
            }
        }
    }

    private fun fling(e: MotionEvent) {
        val v = velocity ?: return
        v.addMovement(e)
        v.computeCurrentVelocity(1000)
        val p = panes[hit.pane]
        flung = p
        scroller.fling(0, p.scroll.toInt(), 0, -v.yVelocity.toInt(), 0, 0, 0, maxScroll(p, boxes[hit.pane]).toInt())
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val i = boxes.indexOfFirst { it.frame.contains(event.x, event.y) }
            if (i >= 0) {
                val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                panes[i].scroll = (panes[i].scroll - v * rowH * 3).coerceIn(0f, maxScroll(panes[i], boxes[i]))
                invalidate()
            }
            return true
        }
        // Take the right button's own events, so nothing turns it into Back.
        return event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE
    }

    // ---------------------------------------------------------------- keyboard

    /** Brings the cursor into view after a key moved it. */
    fun reveal(p: Pane) {
        val b = boxes[p.index]
        val top = p.cursor * rowH
        if (top < p.scroll) p.scroll = top
        else if (top + rowH > p.scroll + b.list.height()) p.scroll = top + rowH - b.list.height()
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val p = panes[host.active]
        fun move(to: Int) {
            if (p.items.isEmpty()) return
            host.pick(p, to.coerceIn(0, p.items.size - 1))
            reveal(p)
        }
        val page = (boxes[p.index].list.height() / rowH).toInt()
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> move(p.cursor - 1)
            KeyEvent.KEYCODE_DPAD_DOWN -> move(p.cursor + 1)
            KeyEvent.KEYCODE_PAGE_UP -> move(p.cursor - page)
            KeyEvent.KEYCODE_PAGE_DOWN -> move(p.cursor + page)
            KeyEvent.KEYCODE_MOVE_HOME -> move(0)
            KeyEvent.KEYCODE_MOVE_END -> move(p.items.size - 1)
            KeyEvent.KEYCODE_TAB -> host.activate(panes[1 - host.active])
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (p.current != null) host.open(p, p.cursor)
            KeyEvent.KEYCODE_DEL -> p.items.indexOfFirst { it.name == Pane.UP }.let { if (it >= 0) host.open(p, it) }
            KeyEvent.KEYCODE_INSERT, KeyEvent.KEYCODE_SPACE -> { host.select(p, p.cursor); move(p.cursor + 1) }
            KeyEvent.KEYCODE_F3 -> host.press(Button.VIEW)
            KeyEvent.KEYCODE_F4 -> host.press(Button.EDIT)
            KeyEvent.KEYCODE_F5 -> host.press(Button.COPY)
            KeyEvent.KEYCODE_F2 -> host.press(Button.RENAME)
            KeyEvent.KEYCODE_F6 -> if (event.isShiftPressed) host.press(Button.RENAME) else host.press(Button.MOVE)
            KeyEvent.KEYCODE_F7 -> host.press(Button.MKDIR)
            KeyEvent.KEYCODE_F8, KeyEvent.KEYCODE_FORWARD_DEL ->
                if (event.isShiftPressed) host.longPress(Button.DELETE) else host.press(Button.DELETE)
            KeyEvent.KEYCODE_F10, KeyEvent.KEYCODE_ESCAPE -> host.press(Button.EXIT)
            else -> return super.onKeyDown(keyCode, event)
        }
        invalidate()
        return true
    }

    private companion object {
        const val DOUBLE_MS = 400L
    }
}
