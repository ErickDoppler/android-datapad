package com.example.datapad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.os.Build
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.example.datapad.desk.Area
import com.example.datapad.desk.Coolness
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.DesktopSaves
import com.example.datapad.desk.SavedDesktop
import com.example.datapad.desk.Layout
import com.example.datapad.desk.Power
import com.example.datapad.desk.Presets
import com.example.datapad.desk.Theme
import com.example.datapad.desk.Trigger
import com.example.datapad.tool.Run
import com.example.datapad.tool.Runtime
import com.example.datapad.tool.ToolRegistry
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.HelpPanel
import com.example.datapad.ui.ContextMenu
import com.example.datapad.ui.Look
import com.example.datapad.ui.SoftKeys
import com.example.datapad.ui.Panel
import com.example.datapad.ui.SettingsPanel
import com.example.datapad.ui.CoolPanel
import com.example.datapad.ui.SavesPanel
import com.example.datapad.ui.Looks
import com.example.datapad.ui.VideoSlot
import com.example.datapad.desk.Corners
import com.example.datapad.ui.SplashScreen
import com.example.datapad.ui.SplitEditor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * The desktop: a grid of symbol cells divided into areas, and the gestures that
 * edit it.
 *
 *  - Hold still for 2 s: a ring appears around the finger. Swipe out of it to
 *    open the menu; lift inside it to cancel. Nothing opens by accident.
 *  - Draw Split: tap or drag over cells to draw the new area (crossing a drawn
 *    cell clears it), pinch with two fingers to change the brush size, hold
 *    still for 2 s to apply, Back to cancel.
 *
 * Everything animated here runs on elapsed time, never on frame count.
 */
@SuppressLint("ViewConstructor")
class DesktopView(context: Context, app: DatapadApp) : View(context) {

    private enum class Mode { DESK, MENU, SPLIT, PANEL, SPLASH }

    private val desktop: Desktop = app.desktop
    private val runtime: Runtime = app.runtime
    private val look = Look(resources)
    private val looks = Looks(context, look)

    /** Picks up changes made elsewhere: a power cut stopping a tool, Load All. */
    private val desktopChanged: () -> Unit = {
        applyTheme()
        invalidate() // ADD COOLNESS may have changed what is drawn
        layout?.let { l ->
            // A theme change (60 a second while a colour slider moves) leaves the layout alone.
            if (desktop.layout !== shownSource) {
                shownSource = desktop.layout
                setLayout(desktop.layoutFor(l.cols, l.rows))
            }
            if (mode == Mode.MENU && layout?.area(menu.areaId) == null) leaveMode()
            if (mode == Mode.PANEL && panelArea >= 0 && runtime.tool(panelArea) == null) leaveMode()
            if (keyArea >= 0 && keyArea != PANEL_KEY && runtime.tool(keyArea) == null) dropKeyboard()
        }
    }

    /** Set by the activity: the layer that shows videos, told after each draw. */
    var videos: com.example.datapad.ui.VideoLayer? = null

    private var videoShown = ""

    private fun updateVideos(l: Layout) {
        val layer = videos ?: return
        val visible = mode == Mode.DESK
        val slots = if (!visible) emptyList() else l.areas.mapNotNull { a ->
            val tool = runtime.tool(a.id) ?: return@mapNotNull null
            if (tool.state.run != Run.RUNNING) return@mapNotNull null
            val box = tool.videoBox() ?: return@mapNotNull null
            val g = geometry[a.id] ?: return@mapNotNull null
            VideoSlot(a.id, tool, box, g.clip)
        }
        // Views may not be added or moved from inside a draw.
        val now = "$visible " + slots.joinToString { "${it.areaId} ${System.identityHashCode(it.tool)} ${it.box} ${System.identityHashCode(it.clip)}" }
        if (now == videoShown) return
        videoShown = now
        post { layer.show(slots, visible) }
    }

    /** Set by the activity: the system's picture picker, for ADD COOLNESS. */
    var choosePicture: (() -> Unit)? = null

    /** Set by the activity: PREVIEW in SETTINGS > SCREENSAVER. */
    var onPreviewSaver: ((com.example.datapad.saver.SaverConfig.Kind) -> Unit)? = null

    /**
     * Set by the activity: typing on the soft keyboard, which reaches this view
     * through its InputConnection and never passes the activity's dispatch, so
     * the screensaver would start under someone typing.
     */
    var onUserActivity: (() -> Unit)? = null

    /** Set by the activity: the lock and ZZZ, for SETTINGS > SECURITY and LOCK NOW. */
    var security: com.example.datapad.security.SecurityHost? = null

    /** Set by the activity: a hold of 2 s or more let go inside the ring, for the ZZZ trigger. */
    var onLongPress: ((Long) -> Unit)? = null

    private fun systemScreenTimeoutMs(): Int = try {
        android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, -1)
    } catch (e: Exception) {
        -1
    }

    private var shownSource: Layout? = null
    private var shownTheme: Theme? = null

    /** Recolours the chrome and every tool's paints after SETTINGS changed the theme. */
    private fun applyTheme() {
        val t = desktop.theme
        if (t == shownTheme) return
        shownTheme = t
        look.apply(t)
        panelSolid.color = t.panel
        styles.clear() // tools pick up new paints on their next draw
        setBackgroundColor(t.background)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        desktop.addListener(desktopChanged)
        applyTheme()
        runtime.onRedraw = { invalidate() }
        runtime.openPanel = { id ->
            post { openPanel(id) } // after the menu that asked has closed
            true
        }
        runtime.closePanel = { id -> post { if (mode == Mode.PANEL && panelArea == id) leaveMode() } }
        runtime.keyboard = { id, show -> setKeyboard(id, show) }
    }

    override fun onDetachedFromWindow() {
        desktop.removeListener(desktopChanged)
        runtime.onRedraw = null
        runtime.openPanel = null
        runtime.closePanel = null
        dropKeyboard()
        runtime.keyboard = null
        removeCallbacks(tapDecide)
        super.onDetachedFromWindow()
    }
    private val ringR = look.dp(44f)

    /**
     * How far a finger may drift and still count as holding still. The system
     * touch slop (~8 dp) is for telling taps from scrolls; a finger pressed for
     * two seconds creeps further than that, and the hold silently failed on a
     * real hand. Well inside the ring, so swiping out stays deliberate.
     */
    private val holdSlop = maxOf(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), look.dp(24f))

    // ------------------------------------------------------------------ grid

    private var layout: Layout? = null
    private var cellW = 1f
    private var cellH = 1f

    private fun x(col: Int) = col * width.toFloat() / layout!!.cols
    private fun y(row: Int) = row * height.toFloat() / layout!!.rows
    private fun colAt(px: Float) = (px / width * layout!!.cols).toInt().coerceIn(0, layout!!.cols - 1)
    private fun rowAt(py: Float) = (py / height * layout!!.rows).toInt().coerceIn(0, layout!!.rows - 1)
    private fun areaAt(px: Float, py: Float) = layout!!.ownerAt(colAt(px), rowAt(py))

    /** Borders between areas, as drawLines pairs. Rebuilt on every layout or size change. */
    private var frameLines = FloatArray(0)
    private var frameCorners: List<Corners.Corner> = emptyList()

    /** The areas with looks of their own, as the frames were last built; null when they must be rebuilt. */
    private var frameLookIds: Set<Int>? = null
    private class OwnFrames(val lines: FloatArray, val corners: List<Corners.Corner>)
    private var ownFrames: Map<Int, OwnFrames> = emptyMap()

    /** The borders: those between areas on the desktop's looks, and each own-look area's own. */
    private fun buildFrames(l: Layout, own: Set<Int>) {
        frameLookIds = own
        frameLines = borderLines { c, r -> l.ownerAt(c, r) } // the whole set first
        if (own.isEmpty()) {
            frameCorners = Corners.find(l.cols, l.rows) { c, r -> l.ownerAt(c, r) }
            ownFrames = emptyMap()
            return
        }
        // Between two areas, a border is the desktop's only when neither has a look of its own.
        frameLines = bordersWhere { a, b -> a !in own && b !in own }
        frameCorners = Corners.find(l.cols, l.rows) { c, r -> l.ownerAt(c, r) }
            .filter { k -> l.ownerAt(if (k.dx > 0) k.col else k.col - 1, if (k.dy > 0) k.row else k.row - 1) !in own }
        ownFrames = own.associateWith { id ->
            OwnFrames(
                bordersWhere { a, b -> a == id || b == id },
                Corners.find(l.cols, l.rows) { c, r -> if (l.ownerAt(c, r) == id) id else -1 }
                    .filter { k -> l.ownerAt(if (k.dx > 0) k.col else k.col - 1, if (k.dy > 0) k.row else k.row - 1) == id },
            )
        }
    }

    /** Lines along every cell edge between two different areas for which [keep] holds. */
    private inline fun bordersWhere(keep: (Int, Int) -> Boolean): FloatArray {
        val l = layout!!
        val out = FloatList()
        for (r in 0 until l.rows) for (c in 0 until l.cols) {
            val k = l.ownerAt(c, r)
            if (c < l.cols - 1) { val n = l.ownerAt(c + 1, r); if (n != k && keep(k, n)) out.line(x(c + 1), y(r), x(c + 1), y(r + 1)) }
            if (r < l.rows - 1) { val n = l.ownerAt(c, r + 1); if (n != k && keep(k, n)) out.line(x(c), y(r + 1), x(c + 1), y(r + 1)) }
        }
        return out.toArray()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        rebuildGrid()
    }

    /** The grid follows the global symbol size: one cell is one monospace character. */
    private fun rebuildGrid() {
        styles.clear() // the symbol size may have changed (Load All)
        layout = null // force geometry to rebuild for the new pixel size
        val p = Paint().apply {
            typeface = Typeface.MONOSPACE
            textSize = look.sp(desktop.symbolSp)
        }
        val fm = p.fontMetrics
        val cw = p.measureText("M")
        val ch = fm.descent - fm.ascent
        val cols = (width / cw).toInt().coerceAtLeast(1)
        val rows = (height / ch).toInt().coerceAtLeast(1)
        cellW = width.toFloat() / cols
        cellH = height.toFloat() / rows
        // Rotation is refused while editing, so this is a split-screen or
        // window resize. Leaving the mode is simpler than resampling it, but the
        // user is told rather than losing a drawing silently.
        if (mode != Mode.DESK && mode != Mode.SPLASH) {
            if (mode == Mode.SPLIT) flash("SCREEN RESIZED - SPLIT CANCELLED")
            leaveMode()
        }
        setLayout(desktop.layoutFor(cols, rows))
        Log.i(TAG, "grid ${cols}x$rows, cell ${"%.1f".format(Locale.US, cellW)}x" +
            "${"%.1f".format(Locale.US, cellH)} px, ${layout!!.areas.size} area(s)")
    }

    private fun setLayout(l: Layout) {
        val sameCells = layout?.let { it.cols == l.cols && it.rows == l.rows &&
            it.ownersCopy().contentEquals(l.ownersCopy()) } ?: false
        layout = l
        if (!sameCells) {
            frameLookIds = null // rebuilt on the next draw
            buildGeometry(l)
        }
        invalidate()
    }

    /** Where each area is: its bounding box (tools draw in it) and its shape (they are clipped to it). */
    private class AreaGeom(val box: RectF, val clip: Path) {
        /** Painted size of the cell runs added so far; equal to the box when the area is a plain rectangle. */
        var cellArea = 0f
        /** A plain rectangle clips with clipRect, which is free; a path clip is rasterised on the CPU every frame. */
        val isRect get() = abs(cellArea - box.width() * box.height()) <= box.width() * box.height() * 0.002f
    }

    private var geometry: Map<Int, AreaGeom> = emptyMap()

    /** An area whose tool has an icon and whose box is too small to use it shows the icon instead. */
    private fun tooSmall(id: Int, type: com.example.datapad.tool.ToolType?): Boolean {
        if (type?.icon == null) return false
        val b = geometry[id]?.box ?: return false
        return b.width() < look.dp(ICON_BELOW_W_DP) || b.height() < look.dp(ICON_BELOW_H_DP)
    }

    private fun isIcon(id: Int) = tooSmall(id, runtime.type(id))

    private fun refreshIcons(l: Layout) {
        runtime.setIconified(l.areas.filter { tooSmall(it.id, ToolRegistry.byId(it.tool)) }.map { it.id }.toSet())
    }

    private fun buildGeometry(l: Layout) {
        val out = HashMap<Int, AreaGeom>()
        for (r in 0 until l.rows) {
            var c = 0
            while (c < l.cols) {
                val id = l.ownerAt(c, r)
                val start = c
                while (c < l.cols && l.ownerAt(c, r) == id) c++
                val g = out.getOrPut(id) { AreaGeom(RectF(x(start), y(r), x(c), y(r + 1)), Path()) }
                g.box.union(x(start), y(r), x(c), y(r + 1))
                g.clip.addRect(x(start), y(r), x(c), y(r + 1), Path.Direction.CW)
                g.cellArea += (x(c) - x(start)) * (y(r + 1) - y(r))
            }
        }
        geometry = out
        refreshIcons(l)
    }

    /** Paints for each zoom in use: the global symbol size times the area's zoom. */
    private val styles = HashMap<Pair<Float, Theme?>, ToolStyle>()

    /** The paints for [zoom]; [own] is an area's own colours, or null for the desktop's. */
    private fun styleFor(zoom: Float, own: Theme? = null): ToolStyle = styles.getOrPut(zoom to own) {
        val size = look.sp(desktop.symbolSp) * zoom
        val accent = own?.main ?: look.accent
        val text = Paint(look.text).apply { textSize = size; if (own != null) color = own.ink }
        ToolStyle(
            text = text,
            big = Paint(text).apply { textSize = size * 2.2f },
            dim = Paint(look.textDim).apply { textSize = size; if (own != null) color = own.dim },
            line = Paint(look.frame).apply { color = accent; alpha = 110; isAntiAlias = true },
            fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent },
            needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ToolStyle.needleColor(accent) },
        )
    }

    /** Lines along every cell edge where [key] changes between neighbours. */
    private inline fun borderLines(key: (Int, Int) -> Int): FloatArray {
        val l = layout!!
        val out = FloatList()
        for (r in 0 until l.rows) for (c in 0 until l.cols) {
            val k = key(c, r)
            if (c < l.cols - 1 && key(c + 1, r) != k) out.line(x(c + 1), y(r), x(c + 1), y(r + 1))
            if (r < l.rows - 1 && key(c, r + 1) != k) out.line(x(c), y(r + 1), x(c + 1), y(r + 1))
        }
        return out.toArray()
    }

    /** The outline of one area, screen edges included. */
    private fun outlineOf(areaId: Int): FloatArray {
        val l = layout!!
        val out = FloatList()
        fun mine(c: Int, r: Int) = c in 0 until l.cols && r in 0 until l.rows && l.ownerAt(c, r) == areaId
        for (r in 0 until l.rows) for (c in 0 until l.cols) {
            if (!mine(c, r)) continue
            if (!mine(c - 1, r)) out.line(x(c), y(r), x(c), y(r + 1))
            if (!mine(c + 1, r)) out.line(x(c + 1), y(r), x(c + 1), y(r + 1))
            if (!mine(c, r - 1)) out.line(x(c), y(r), x(c + 1), y(r))
            if (!mine(c, r + 1)) out.line(x(c), y(r + 1), x(c + 1), y(r + 1))
        }
        return out.toArray()
    }

    /** Fills every cell matching [pred], one rectangle per horizontal run. */
    private inline fun fillCells(canvas: Canvas, paint: Paint, pred: (Int, Int) -> Boolean) {
        val l = layout!!
        for (r in 0 until l.rows) {
            var c = 0
            while (c < l.cols) {
                if (!pred(c, r)) { c++; continue }
                val start = c
                while (c < l.cols && pred(c, r)) c++
                canvas.drawRect(x(start), y(r), x(c), y(r + 1), paint)
            }
        }
    }

    // ----------------------------------------------------------------- state

    private var mode = Mode.DESK

    /** A menu or Draw Split is open. Rotation waits: it would re-grid the screen under the finger. */
    val isEditing: Boolean get() = mode != Mode.DESK && mode != Mode.SPLASH

    private val menu = ContextMenu(look)
    private var targetOutline = FloatArray(0)

    private var split: SplitEditor? = null
    private var splitBaseLines = FloatArray(0)
    private var splitBrushLines = FloatArray(0)

    /** A finger held down, counting towards the 2 s hold. */
    private class Hold(val x: Float, val y: Float, val t0: Long) {
        var armed = false
    }

    private var hold: Hold? = null
    private val holdDone = Runnable { onHoldComplete() }

    /** After a gesture has been consumed (menu dismissed, ...), ignore the rest of it. */
    private var ignoreUntilUp = false

    private var message: String? = null
    private var messageUntil = 0L

    // A small ring that pops at every touch, so a touch is visibly received
    // even though a short tap on an empty area does nothing yet.
    private var pulseX = 0f
    private var pulseY = 0f
    private var pulseT = -PULSE_MS

    private fun pulse(x: Float, y: Float) {
        pulseX = x
        pulseY = y
        pulseT = SystemClock.uptimeMillis()
        invalidate()
    }

    fun flash(text: String) {
        message = text
        messageUntil = SystemClock.uptimeMillis() + MESSAGE_MS
        Log.i(TAG, "message: $text")
        invalidate()
    }

    private fun startHold(x: Float, y: Float) {
        cancelHold()
        hold = Hold(x, y, SystemClock.uptimeMillis())
        postDelayed(holdDone, HOLD_MS)
        invalidate()
    }

    private fun cancelHold() {
        removeCallbacks(holdDone)
        if (hold != null) invalidate()
        hold = null
    }

    private fun onHoldComplete() {
        val h = hold ?: return
        when (mode) {
            Mode.DESK -> {
                h.armed = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            }
            Mode.SPLIT -> {
                hold = null
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                applySplit()
            }
            Mode.PANEL -> if (panel?.hosted == true) {
                h.armed = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            } else hold = null
            Mode.MENU, Mode.SPLASH -> hold = null
        }
    }

    // ----------------------------------------------------------------- touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (layout == null) return true
        if (ignoreUntilUp) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                ignoreUntilUp = false
            }
            return true
        }
        when (mode) {
            Mode.DESK -> touchDesk(e)
            Mode.MENU -> touchMenu(e)
            Mode.SPLIT -> touchSplit(e)
            Mode.PANEL -> touchPanel(e)
            Mode.SPLASH -> touchSplash(e)
        }
        return true
    }

    private fun touchDesk(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val a = areaAt(e.x, e.y)
                if (a >= 0 && claimsPress(a, e.x, e.y)) {
                    // A button the tool wants held: it gets the press and release, not a tap or the menu hold.
                    pressArea = a
                    pressTool(a, true, e.x, e.y)
                    return
                }
                pulse(e.x, e.y)
                startHold(e.x, e.y)
                sweepX = if (e.x < width * SWEEP_EDGE) e.x else -1f
                sweepY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (hold != null) Log.d(TAG, "hold cancelled: second finger")
                cancelHold()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressArea >= 0) return
                if (dragArea >= 0) {
                    touchTool(dragArea, TouchKind.DRAG, e.x, e.y)
                    return
                }
                if (sweepX >= 0f && hold?.armed != true) {
                    // Started at the left edge: a swipe right across the whole screen calls the desktops.
                    // Until it is one or the other, the finger belongs to no tool.
                    if (e.x - sweepX > width * SWEEP_REACH && abs(e.y - sweepY) < height * SWEEP_SLACK) {
                        sweepX = -1f
                        cancelHold()
                        ignoreUntilUp = true
                        openDesktops()
                        return
                    }
                    if (abs(e.y - sweepY) > height * SWEEP_SLACK || e.x < sweepX - holdSlop) sweepX = -1f
                    else {
                        if (hypot(e.x - sweepX, e.y - sweepY) > holdSlop) cancelHold()
                        return
                    }
                }
                val h = hold ?: return
                val d = hypot(e.x - h.x, e.y - h.y)
                if (!h.armed && d > holdSlop) {
                    Log.d(TAG, "hold cancelled: moved ${d.toInt()} px after " +
                        "${SystemClock.uptimeMillis() - h.t0} ms")
                    cancelHold() // a swipe, not a hold: it goes to the tool if the tool wants it
                    val a = areaAt(h.x, h.y)
                    val t = runtime.tool(a)
                    if (t != null && touchTool(a, TouchKind.DRAG_START, h.x, h.y)) {
                        dragArea = a
                        touchTool(a, TouchKind.DRAG, e.x, e.y)
                    }
                } else if (h.armed && d > ringR) {
                    hold = null
                    openMenu(areaAt(h.x, h.y), e.x, e.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pressArea >= 0) {
                    pressTool(pressArea, false, e.x, e.y)
                    pressArea = -1
                    return
                }
                if (dragArea >= 0) {
                    touchTool(dragArea, TouchKind.DRAG_END, e.x, e.y)
                    dragArea = -1
                    cancelHold()
                    return
                }
                hold?.let {
                    val held = SystemClock.uptimeMillis() - it.t0
                    if (e.actionMasked == MotionEvent.ACTION_UP && !it.armed && held < TAP_MS) {
                        onTap(areaAt(it.x, it.y), it.x, it.y)
                    } else {
                        Log.d(TAG, "hold released after $held ms" + if (it.armed) " inside the ring" else "")
                        if (it.armed) onLongPress?.invoke(held)
                    }
                }
                cancelHold()
            }
        }
    }

    // Double tap = recalibrate, triple tap = go / stop, quadruple tap = halt / wake, on an area with a tool.
    // A double has to wait out a possible third tap before it acts.
    private var tapArea = -1
    private var tapCount = 0
    private var tapLast = 0L
    /** The taps stopped coming: two recalibrate, three wake or sleep. Four are acted on at once. */
    private val tapDecide = Runnable {
        when (tapCount) {
            2 -> recalibrate(tapArea)
            3 -> toggleGo(tapArea)
        }
        tapCount = 0
    }

    private fun recalibrate(areaId: Int) {
        if (runtime.tool(areaId)?.recalibrate() == true) {
            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            invalidate()
        }
    }

    /** Where a swipe that began at the left edge began (x), or -1 when this touch is not one. */
    private var sweepX = -1f
    private var sweepY = 0f

    /** The list of desktops, called by the swipe across the screen: pick one, confirm, and it replaces the layout. */
    private fun openDesktops() {
        val l = layout ?: return
        dropKeyboard()
        val a = areaAt(width / 2f, height / 2f).takeIf { it >= 0 } ?: l.areas.firstOrNull()?.id ?: return
        menu.open(a, "DESKTOPS", presetItems(), false, width / 2f, height / 2f, width, height)
        targetOutline = FloatArray(0)
        mode = Mode.MENU
        menuOpenedByHold = false
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        invalidate()
    }

    /** The area a drag is being handed to, or -1. */
    private var dragArea = -1

    /** The area whose tool took a PRESS and is waiting for the RELEASE, or -1. */
    private var pressArea = -1

    private fun pressTool(areaId: Int, down: Boolean, x: Float, y: Float) {
        val t = runtime.tool(areaId) ?: return
        val turn = layout?.area(areaId)?.turn ?: 0
        val b = geometry[areaId]?.box
        if (turn == 0 || b == null) return t.onPress(down, x, y)
        com.example.datapad.desk.Turn.toTool(turn, x - b.centerX(), y - b.centerY(), turned)
        t.onPress(down, b.centerX() + turned[0], b.centerY() + turned[1])
    }

    private fun claimsPress(areaId: Int, x: Float, y: Float): Boolean {
        if (isIcon(areaId)) return false
        val t = runtime.tool(areaId) ?: return false
        val turn = layout?.area(areaId)?.turn ?: 0
        val b = geometry[areaId]?.box
        if (turn == 0 || b == null) return t.claimsPress(x, y)
        com.example.datapad.desk.Turn.toTool(turn, x - b.centerX(), y - b.centerY(), turned)
        return t.claimsPress(b.centerX() + turned[0], b.centerY() + turned[1])
    }

    private val turned = FloatArray(2)

    /** A touch for an area's tool, turned back to the tool's own upright frame when the area is turned. */
    private fun touchTool(areaId: Int, kind: TouchKind, x: Float, y: Float): Boolean {
        val t = runtime.tool(areaId) ?: return false
        val turn = layout?.area(areaId)?.turn ?: 0
        val b = geometry[areaId]?.box
        if (turn == 0 || b == null) return t.onTouch(kind, x, y)
        com.example.datapad.desk.Turn.toTool(turn, x - b.centerX(), y - b.centerY(), turned)
        return t.onTouch(kind, b.centerX() + turned[0], b.centerY() + turned[1])
    }

    private fun onTap(areaId: Int, x: Float, y: Float) {
        if (!helpBox.isEmpty && helpBox.contains(x, y)) { showHelp(); return }
        val type = runtime.type(areaId) ?: return
        if (type.id == "help") return showHelp()
        // The flashlight lights on a tap even as an icon: it is the tool, not a door to it.
        if (type.id == "flashlight") { touchTool(areaId, TouchKind.TAP, x, y); return }
        if (isIcon(areaId)) return openHosted(areaId)
        if (!type.desktopTaps) {
            touchTool(areaId, TouchKind.TAP, x, y)
            return
        }
        val now = SystemClock.uptimeMillis()
        if (areaId != tapArea || now - tapLast > TAP_GAP_MS) tapCount = 0
        tapArea = areaId
        tapLast = now
        tapCount++
        removeCallbacks(tapDecide)
        if (tapCount >= 4) {
            tapCount = 0
            toggleHalt(areaId)
        } else if (tapCount >= 2) {
            postDelayed(tapDecide, TAP_GAP_MS)
        }
    }

    private fun toggleGo(areaId: Int) {
        val a = layout?.area(areaId) ?: return
        val p = if (a.power == Power.RUN) Power.STOP else Power.RUN
        desktop.updateArea(a.copy(power = p))
        flash("AREA $areaId " + if (p == Power.RUN) "GO" else "STOPPED")
    }

    private fun toggleHalt(areaId: Int) {
        val a = layout?.area(areaId) ?: return
        val p = if (a.power == Power.HALT) Power.RUN else Power.HALT
        desktop.updateArea(a.copy(power = p))
        flash("AREA $areaId " + if (p == Power.HALT) "HALTED" else "WOKEN")
    }

    private fun touchMenu(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                menuOpenedByHold = false
                when {
                    menu.inDelete(e.x, e.y) -> {
                        if (menu.tapDelete()) deleteArea(menu.areaId) else invalidate()
                        ignoreUntilUp = true
                    }
                    menu.box.contains(e.x, e.y) -> {
                        menu.pressed = menu.itemAt(e.x, e.y)
                        invalidate()
                    }
                    else -> {
                        leaveMode()
                        ignoreUntilUp = true
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = menu.itemAt(e.x, e.y)
                if (i != menu.pressed) {
                    menu.pressed = i
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val i = menu.itemAt(e.x, e.y)
                menu.pressed = -1
                invalidate()
                if (menuOpenedByHold) menuOpenedByHold = false
                else if (i >= 0) choose(menu.item(i))
            }
            MotionEvent.ACTION_CANCEL -> {
                menuOpenedByHold = false
                menu.pressed = -1
                invalidate()
            }
        }
    }

    // Draw Split stroke state.
    private var strokeStart = -1L
    private var strokeStartCol = 0
    private var strokeStartRow = 0
    private var strokeLast = -1L
    private var strokeDownX = 0f
    private var strokeDownY = 0f
    private var strokeCol = 0
    private var strokeRow = 0
    private var strokeMoved = false
    private var pinching = false
    private var pinchDist0 = 0f
    private var pinchBrush0 = 1

    private fun touchSplit(e: MotionEvent) {
        val s = split ?: return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinching = false
                strokeDownX = e.x
                strokeDownY = e.y
                strokeStartCol = colAt(e.x)
                strokeStartRow = rowAt(e.y)
                strokeStart = s.brushKey(strokeStartCol, strokeStartRow)
                strokeLast = strokeStart
                strokeCol = strokeStartCol
                strokeRow = strokeStartRow
                strokeMoved = false
                // A cell is toggled only once we know this is not the 2 s apply hold.
                startHold(e.x, e.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelHold()
                if (e.pointerCount == 2) {
                    pinching = true
                    pinchDist0 = spacing(e).coerceAtLeast(1f)
                    pinchBrush0 = s.brush
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinching) {
                    if (e.pointerCount >= 2) {
                        val steps = (ln(spacing(e) / pinchDist0) / ln(PINCH_STEP)).roundToInt()
                        val b = (pinchBrush0 + steps).coerceIn(1, SplitEditor.MAX_BRUSH)
                        if (b != s.brush) {
                            s.brush = b
                            rebuildBrushLines()
                        }
                    }
                    return
                }
                // A fast finger moves several cells between events: replay the
                // batched points, then walk every cell between them, or the
                // stroke leaves holes.
                // Until the finger leaves the hold radius this may still be the
                // 2 s apply hold, so nothing is drawn. Once it does, the walk
                // starts from the first cell, so no cell is lost.
                if (!strokeMoved && hypot(e.x - strokeDownX, e.y - strokeDownY) <= holdSlop) return
                for (h in 0 until e.historySize) strokeTo(s, e.getHistoricalX(h), e.getHistoricalY(h))
                strokeTo(s, e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                val wasHolding = hold != null
                cancelHold()
                if (!pinching && !strokeMoved && wasHolding) {
                    s.toggle(strokeStartCol, strokeStartRow) // a tap
                    invalidate()
                }
                pinching = false
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelHold()
                pinching = false
            }
        }
    }

    /** Extends the stroke to (px, py), toggling each brush cell it enters exactly once. */
    private fun strokeTo(s: SplitEditor, px: Float, py: Float) {
        val col = colAt(px)
        val row = rowAt(py)
        val dc = col - strokeCol
        val dr = row - strokeRow
        val n = maxOf(abs(dc), abs(dr))
        if (n == 0) return
        for (i in 1..n) {
            val c = strokeCol + (dc * i.toFloat() / n).roundToInt()
            val r = strokeRow + (dr * i.toFloat() / n).roundToInt()
            val key = s.brushKey(c, r)
            if (key == strokeLast) continue
            if (!strokeMoved) {
                strokeMoved = true
                cancelHold()
                s.toggle(strokeStartCol, strokeStartRow)
            }
            s.toggle(c, r)
            strokeLast = key
        }
        strokeCol = col
        strokeRow = row
        invalidate()
    }

    private fun spacing(e: MotionEvent): Float = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    /** Back closes whatever is open. False when there was nothing to close. */
    fun onBack(): Boolean {
        if (mode == Mode.DESK && keyArea >= 0) {
            dropKeyboard()
            return true
        }
        if (mode == Mode.DESK) return false
        if (mode == Mode.SPLIT) flash("SPLIT CANCELLED")
        leaveMode()
        return true
    }

    // --------------------------------------------------------------- actions

    private fun openMenu(areaId: Int, x: Float, y: Float) {
        dropKeyboard()
        val l = layout!!
        if (l.area(areaId) == null) return
        menu.open(areaId, header(areaId), mainItems(areaId), l.areas.size > 1, x, y, width, height)
        targetOutline = outlineOf(areaId)
        mode = Mode.MENU
        // The finger that opened this menu is still down: its release must not choose what lies under it.
        menuOpenedByHold = true
        invalidate()
    }

    /** The menu was opened by holding a tool shown whole (a panel); closing it returns to that tool. */
    private var menuOverPanel = false

    /** True from opening the menu with a hold until that finger lifts. */
    private var menuOpenedByHold = false

    private fun header(areaId: Int): String {
        val a = layout!!.area(areaId)!!
        val type = ToolRegistry.byId(a.tool)
        // A tool that is not run and halted by the desktop has no such state to show.
        val state = runtime.tool(areaId)?.state?.takeIf { type?.desktopPower != false }?.let { st ->
            st.heldBy?.let { "HELD:${it.label}" } ?: st.run.name
        }
        return listOfNotNull("AREA $areaId", type?.label ?: "EMPTY", state,
            "${(a.zoom * 100).roundToInt()}%").joinToString("  ")
    }

    private fun mainItems(areaId: Int): List<ContextMenu.Item> {
        val l = layout!!
        val a = l.area(areaId)!!
        val tool = runtime.tool(areaId)
        val items = ArrayList<ContextMenu.Item>()
        items += ContextMenu.Item("zoom_in", "ZOOM +", a.zoom < Area.MAX_ZOOM)
        items += ContextMenu.Item("zoom_out", "ZOOM -", a.zoom > Area.MIN_ZOOM)
        if (l.canSplit(areaId)) items += ContextMenu.Item("split", "DRAW SPLIT")
        items += ContextMenu.Item("select", "SELECT TOOL")
        if (tool != null) items += ContextMenu.Item("rotate", "ROTATE 90")
        if (tool != null) {
            for ((id, label) in tool.menuItems()) items += ContextMenu.Item("tool:$id", label)
            if (runtime.type(areaId)?.desktopPower != false) {
                items += ContextMenu.Item("go", if (a.power == Power.RUN) "STOP" else "GO")
                items += ContextMenu.Item("halt", if (a.power == Power.HALT) "WAKE" else "HALT")
                items += ContextMenu.Item("triggers", "HOLD WHEN...")
            }
        }
        items += ContextMenu.Item("desks", "DESKTOPS")
        items += ContextMenu.Item("cool", "ADD COOLNESS")
        items += ContextMenu.Item("settings", "SETTINGS")
        items += ContextMenu.Item("saves", "SAVE / LOAD DESKTOP")
        items += ContextMenu.Item("help", "HELP")
        if (security?.store?.secret != null) items += ContextMenu.Item("lock", "LOCK NOW")
        if (security != null) items += ContextMenu.Item("shadow", "SHADOW")
        return items
    }

    /** The ready-made desktops (a saved one of the same name stands in for it) and the saved ones added from SAVE / LOAD DESKTOP. */
    private fun presetItems(): List<ContextMenu.Item> {
        val saves = desktop.saves
        val shown = HashSet<String>()
        val items = ArrayList<ContextMenu.Item>()
        for (p in Presets.all) {
            val over = saves.overriding(p.name)
            if (over != null) { shown += over.id; items += ContextMenu.Item("spick:${over.id}", p.name) }
            else items += ContextMenu.Item("dpick:${p.id}", p.name)
        }
        for (s in saves.inMenu()) if (s.id !in shown) items += ContextMenu.Item("spick:${s.id}", s.name.uppercase(java.util.Locale.US))
        return items + ContextMenu.Item("saves", "SAVE / LOAD DESKTOP...") + ContextMenu.Item("desksblank", "BLANK LAYOUTS...") + ContextMenu.Item("back", "< BACK")
    }

    /** A saved desktop replaces the open one, colours and all. */
    private fun loadSavedDesktop(s: SavedDesktop) {
        desktop.replaceWith(s.state)
        rebuildGrid() // the save may carry another symbol size
        flash("DESKTOP: ${s.name}")
    }

    private fun selectItems(areaId: Int): List<ContextMenu.Item> {
        val current = layout!!.area(areaId)!!.tool
        // The help first, in bright yellow, then A to Z by name.
        val items = ToolRegistry.types.sortedWith(compareBy({ it.id != "help" }, { it.label })).map {
            ContextMenu.Item("pick:${it.id}", (if (it.id == current) "> " else "  ") + it.label,
                color = if (it.id == "help") 0xFFFFEB00.toInt() else null)
        }
        return items + ContextMenu.Item("pick:", (if (current == null) "> " else "  ") + "EMPTY") +
            ContextMenu.Item("back", "< BACK")
    }

    private fun triggerItems(areaId: Int): List<ContextMenu.Item> {
        val a = layout!!.area(areaId)!!
        val on = runtime.triggersOf(a)
        val items = Trigger.values().map { t ->
            val what = if (t == Trigger.POWER_CUT) "STOP ON " else "HOLD: "
            ContextMenu.Item("trig:${t.id}", (if (t in on) "[X] " else "[ ] ") + what + t.label)
        }
        return items + ContextMenu.Item("trig:", "DEFAULTS", a.triggers != null) +
            ContextMenu.Item("back", "< BACK")
    }

    private fun choose(item: ContextMenu.Item) {
        val areaId = menu.areaId
        val a = layout?.area(areaId) ?: return leaveMode()
        when {
            item.id == "zoom_in" -> zoomArea(areaId, ZOOM_STEP)
            item.id == "zoom_out" -> zoomArea(areaId, 1f / ZOOM_STEP)
            item.id == "split" -> enterSplit(areaId)
            item.id == "rotate" -> rotateArea(areaId)
            item.id == ContextMenu.MORE -> { menu.nextPage(); invalidate() }
            item.id == "select" -> menu.reopen("AREA $areaId  SELECT TOOL", selectItems(areaId))
            item.id == "triggers" -> menu.reopen("AREA $areaId  HOLD WHEN", triggerItems(areaId))
            item.id == "back" -> menu.reopen(header(areaId), mainItems(areaId))
            item.id == "desks" -> menu.reopen("DESKTOPS", presetItems())
            item.id == "desksblank" -> menu.reopen("BLANK DESKTOPS", Presets.blanks.map { ContextMenu.Item("dpick:${it.id}", it.name) } +
                ContextMenu.Item("desks", "< BACK"))
            item.id.startsWith("spick:") -> {
                val s = desktop.saves.get(item.id.removePrefix("spick:")) ?: return
                menu.reopen("REPLACE THE DESKTOP WITH ${s.name}?", listOf(
                    ContextMenu.Item("syes:${s.id}", "YES, REPLACE (SAVE FIRST TO KEEP IT)"),
                    ContextMenu.Item("desks", "< BACK"),
                ))
            }
            item.id.startsWith("syes:") -> {
                val s = desktop.saves.get(item.id.removePrefix("syes:"))
                leaveMode()
                if (s != null) loadSavedDesktop(s)
            }
            item.id.startsWith("dpick:") -> {
                val p = Presets.byId(item.id.removePrefix("dpick:")) ?: return
                // It replaces what is on the screen: ask, and say how to keep the old one.
                menu.reopen("REPLACE THE DESKTOP WITH ${p.name}?", listOf(
                    ContextMenu.Item("dyes:${p.id}", "YES, REPLACE (SAVE FIRST TO KEEP IT)"),
                    ContextMenu.Item("desks", "< BACK"),
                ))
            }
            item.id.startsWith("dyes:") -> {
                val p = Presets.byId(item.id.removePrefix("dyes:"))
                leaveMode()
                val built = p?.let { Presets.build(it, layout!!.cols, layout!!.rows, (cellH / cellW).toDouble()) }
                if (built == null) flash("CANNOT FIT THAT DESKTOP") else {
                    desktop.commit(built, DesktopSaves.title(p.name))
                    flash("DESKTOP: ${p.name}")
                }
            }
            item.id.startsWith("pick:") -> {
                val id = item.id.removePrefix("pick:").ifEmpty { null }
                leaveMode()
                if (id != a.tool) {
                    // A new tool starts clean: its own config, triggers and power.
                    desktop.updateArea(a.copy(tool = id, config = "{}", triggers = null, power = Power.RUN))
                }
                flash("AREA $areaId: " + (ToolRegistry.byId(id)?.label ?: "EMPTY"))
            }
            item.id.startsWith("trig:") -> {
                val t = Trigger.of(item.id.removePrefix("trig:"))
                val next = if (t == null) null else {
                    val on = runtime.triggersOf(a)
                    if (t in on) on - t else on + t
                }
                desktop.updateArea(a.copy(triggers = next))
                menu.reopen("AREA $areaId  HOLD WHEN", triggerItems(areaId))
            }
            item.id.startsWith("tool:") -> {
                val keep = runtime.tool(areaId)?.onMenu(item.id.removePrefix("tool:")) == true
                if (keep && mode == Mode.MENU) menu.reopen(header(areaId), mainItems(areaId)) else leaveMode()
            }
            item.id == "go" -> {
                leaveMode()
                toggleGo(areaId)
            }
            item.id == "halt" -> {
                leaveMode()
                toggleHalt(areaId)
            }
            item.id == "settings" -> {
                leaveMode()
                showPanel(-1, SettingsPanel(desktop, { onPreviewSaver?.invoke(it) }, ::systemScreenTimeoutMs, security))
            }
            item.id == "shadow" -> {
                leaveMode()
                security?.shadowNow()
            }
            item.id == "lock" -> {
                leaveMode()
                security?.lockNow()
            }
            item.id == "help" -> {
                leaveMode()
                showHelp()
            }
            item.id == "cool" -> {
                leaveMode()
                showPanel(-1, CoolPanel(desktop, menu.areaId) { choosePicture?.invoke() })
            }
            item.id == "saves" -> {
                leaveMode()
                showPanel(-1, SavesPanel(desktop, object : SavesPanel.Host {
                    override fun loadPreset(p: Presets.Preset): Boolean {
                        val built = Presets.build(p, layout!!.cols, layout!!.rows, (cellH / cellW).toDouble()) ?: return false
                        desktop.commit(built, DesktopSaves.title(p.name))
                        flash("DESKTOP: ${p.name}")
                        return true
                    }
                    override fun loadSaved(s: SavedDesktop) = loadSavedDesktop(s)
                    override fun close() = leaveMode()
                    override fun redraw() = invalidate()
                }))
            }
        }
    }

    private fun rotateArea(areaId: Int) {
        val l = layout!!
        val a = l.area(areaId) ?: return
        val e = l.withArea(a.copy(turn = (a.turn + 1) % 4))
        leaveMode()
        if (e is Layout.Edit.Ok) {
            commit(e.layout)
            flash("AREA $areaId  TURNED ${((a.turn + 1) % 4) * 90}")
        }
    }

    private fun zoomArea(areaId: Int, factor: Float) {
        val l = layout!!
        val a = l.area(areaId) ?: return
        val z = (a.zoom * factor).coerceIn(Area.MIN_ZOOM, Area.MAX_ZOOM)
        val e = l.withArea(a.copy(zoom = z))
        leaveMode()
        if (e is Layout.Edit.Ok) {
            commit(e.layout)
            flash(String.format(Locale.US, "AREA %d  ZOOM %d%%", areaId, (z * 100).roundToInt()))
        }
    }

    private fun deleteArea(areaId: Int) {
        val e = layout!!.remove(areaId)
        leaveMode()
        when (e) {
            is Layout.Edit.Ok -> {
                commit(e.layout)
                flash("AREA $areaId DELETED")
            }
            is Layout.Edit.Refused -> flash(e.reason.uppercase(Locale.US))
        }
    }

    private fun enterSplit(areaId: Int) {
        dropKeyboard()
        val l = layout!!
        val s = SplitEditor(l, areaId)
        split = s
        mode = Mode.SPLIT
        targetOutline = outlineOf(areaId)
        // The base grid: every cell edge inside the area.
        val out = FloatList()
        for (r in 0 until l.rows) for (c in 0 until l.cols) {
            if (!s.inArea(c, r)) continue
            out.line(x(c + 1), y(r), x(c + 1), y(r + 1))
            out.line(x(c), y(r + 1), x(c + 1), y(r + 1))
        }
        splitBaseLines = out.toArray()
        rebuildBrushLines()
        invalidate()
    }

    /** Brush-cell edges inside the area: drawn brighter so the brush size is visible. */
    private fun rebuildBrushLines() {
        val s = split ?: return
        val l = layout!!
        splitBrushLines = if (s.brush == 1) FloatArray(0) else {
            val b = s.brush
            val out = FloatList()
            for (r in 0 until l.rows) for (c in 0 until l.cols) {
                if (!s.inArea(c, r)) continue
                if (c % b == 0) out.line(x(c), y(r), x(c), y(r + 1))
                if (r % b == 0) out.line(x(c), y(r), x(c + 1), y(r))
            }
            out.toArray()
        }
        invalidate()
    }

    private fun applySplit() {
        val s = split ?: return
        if (s.drawnCount == 0) {
            leaveMode()
            flash("NOTHING DRAWN - SPLIT CANCELLED")
            return
        }
        when (val e = layout!!.split(s.areaId, s.drawn)) {
            is Layout.Edit.Ok -> {
                leaveMode()
                commit(e.layout)
                flash("NEW AREA ${e.areaId}")
            }
            is Layout.Edit.Refused -> flash(e.reason.uppercase(Locale.US))
        }
    }

    private fun commit(l: Layout) {
        desktop.commit(l) // the listener brings it back through setLayout
    }

    private fun leaveMode() {
        cancelHold()
        if (mode == Mode.MENU && menuOverPanel && panel != null) {
            // The menu was held up over a tool shown whole: back to the tool.
            menuOverPanel = false
            targetOutline = FloatArray(0)
            mode = Mode.PANEL
            invalidate()
            return
        }
        menuOverPanel = false
        if (mode == Mode.PANEL) {
            panel?.onClosed()
            panel = null
            runtime.setPanelArea(-1)
            runtime.setPanelShowing(false)
        }
        mode = Mode.DESK
        split = null
        splitBaseLines = FloatArray(0)
        splitBrushLines = FloatArray(0)
        targetOutline = FloatArray(0)
        invalidate()
    }

    // ---------------------------------------------------------------- splash

    private val prefs = Prefs(context)
    private val appVersion: String = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    private val splash = SplashScreen(
        version = appVersion,
        minText = look.sp(9f),
        maxText = look.sp(22f),
        pad = look.dp(20f),
    )

    /** The launch screen: every action at a glance. A tap starts the desktop. */
    fun showSplash() {
        dropKeyboard()
        if (mode != Mode.DESK) leaveMode()
        mode = Mode.SPLASH
        invalidate()
    }

    /** Acts on the lift, so the finger that closes it never lands on the desktop. */
    private fun touchSplash(e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_UP) return
        when (splash.hit(e.x, e.y)) {
            SplashScreen.Hit.TOGGLE -> prefs.showSplash = !prefs.showSplash
            SplashScreen.Hit.START -> leaveMode()
        }
        invalidate()
    }

    // -------------------------------------------------------------- keyboard

    // One area at a time holds the keyboard. The soft keyboard's text and keys,
    // and a USB or Bluetooth keyboard's, are turned into Tool.onText / onKey.

    /** The area that has the keyboard, or -1. */
    private var keyArea = -1
    private val imm: InputMethodManager? = context.getSystemService(InputMethodManager::class.java)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        if (Build.VERSION.SDK_INT >= 30) {
            setOnApplyWindowInsetsListener { v, insets ->
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                runtime.keyboardTop = if (ime > 0) (v.height - ime).toFloat() else Float.MAX_VALUE
                if (keyArea >= 0) invalidate()
                insets
            }
        }
    }

    private fun setKeyboard(areaId: Int, show: Boolean): Boolean {
        if (show) {
            if (keyArea != areaId) {
                val old = keyArea
                keyArea = areaId
                if (old >= 0) runtime.tool(old)?.onKeyboardClosed()
                imm?.restartInput(this)
            }
            requestFocus()
            SoftKeys.show(this)
        } else if (keyArea == areaId) {
            dropKeyboard()
        }
        return isAttachedToWindow
    }

    /** The keyboard held by the open panel (rename), not by an area. */
    private fun panelKeyboard(show: Boolean) {
        if (show) { setKeyboard(PANEL_KEY, true) } else if (keyArea == PANEL_KEY) dropKeyboard()
    }

    /** Closes the soft keyboard and lets go of the typing area (the lock screen is going up). */
    fun releaseKeyboard() = dropKeyboard()

    private fun dropKeyboard() {
        if (keyArea < 0) return
        val old = keyArea
        keyArea = -1
        imm?.hideSoftInputFromWindow(windowToken, 0)
        imm?.restartInput(this)
        runtime.keyboardTop = Float.MAX_VALUE
        if (old == PANEL_KEY) panel?.onKeyboardClosed() else runtime.tool(old)?.onKeyboardClosed()
    }

    override fun onCheckIsTextEditor() = keyArea >= 0

    override fun onCreateInputConnection(out: EditorInfo): InputConnection? {
        if (keyArea < 0) return null
        // Visible-password text: no suggestions, no autocorrect, each key committed as typed.
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE
        return KeyConnection()
    }

    /** What the soft keyboard talks to. Composing text is typed at once and retyped as it changes. */
    private inner class KeyConnection : BaseInputConnection(this, false) {
        private var composing = 0

        private fun unCompose() {
            repeat(composing) { editKey(KeyEvent.KEYCODE_DEL, false) }
            composing = 0
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            unCompose()
            typeText(text)
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            unCompose()
            typeText(text)
            composing = text.length
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = 0
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength) { editKey(KeyEvent.KEYCODE_DEL, false) }
            repeat(afterLength) { editKey(KeyEvent.KEYCODE_FORWARD_DEL, false) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) keyDown(event)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            editKey(KeyEvent.KEYCODE_ENTER, false)
            return true
        }
    }

    private fun typeText(text: CharSequence) {
        onUserActivity?.invoke()
        if (keyArea == PANEL_KEY) { panel?.onText(text.filter { it >= ' ' }.toString()); return }
        val tool = runtime.tool(keyArea) ?: return
        val run = StringBuilder()
        for (ch in text) {
            if (ch == '\n') {
                if (run.isNotEmpty()) { tool.onText(run.toString()); run.setLength(0) }
                tool.onKey(KeyEvent.KEYCODE_ENTER, false)
            } else if (ch >= ' ') {
                run.append(ch)
            }
        }
        if (run.isNotEmpty()) tool.onText(run.toString())
    }

    private fun editKey(code: Int, ctrl: Boolean): Boolean {
        onUserActivity?.invoke()
        if (keyArea == PANEL_KEY) return panel?.onKey(code, ctrl) == true
        return runtime.tool(keyArea)?.onKey(code, ctrl) == true
    }

    /** A key from a hardware keyboard or the soft one. True if it went to the tool. */
    private fun keyDown(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (code in EDIT_KEYS) {
            editKey(if (code == KeyEvent.KEYCODE_NUMPAD_ENTER) KeyEvent.KEYCODE_ENTER else code, e.isCtrlPressed)
            return true
        }
        if (e.isCtrlPressed && editKey(code, true)) return true
        val uc = e.getUnicodeChar(e.metaState and KeyEvent.META_CTRL_MASK.inv())
        if (uc == 0 || (uc and KeyCharacterMap.COMBINING_ACCENT) != 0) return false
        val s = String(Character.toChars(uc))
        if (s == "\n") editKey(KeyEvent.KEYCODE_ENTER, false) else typeText(s)
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyArea >= 0 && mode != Mode.MENU && keyCode !in SYSTEM_KEYS && keyDown(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean {
        if (keyArea >= 0 && keyCode == KeyEvent.KEYCODE_UNKNOWN && event.characters != null) {
            typeText(event.characters)
            return true
        }
        return super.onKeyMultiple(keyCode, repeatCount, event)
    }

    // ----------------------------------------------------------------- panel

    // A panel (a tool's settings, or SETTINGS): most of the screen, over a shaded
    // desktop. The desktop owns its frame, title and close box; the panel draws inside.
    private var panel: Panel? = null

    /** The area whose tool owns the panel, or -1 for the desktop's own. */
    private var panelArea = -1
    private val panelBox = RectF()
    private val panelInner = RectF()
    private val panelClose = RectF()
    private var panelDownX = 0f
    private var panelDownY = 0f
    private var panelDown = false
    private var panelDrag = false
    private var panelPress = false
    private var panelScrolling = false
    private var panelScroll = 0f
    private var panelScrollFrom = 0f
    private val panelSolid = Paint(look.panel).apply { alpha = 255 } // nothing shows through a form

    /** Opens [areaId]'s tool panel. */
    private fun openPanel(areaId: Int) {
        if (layout?.area(areaId) == null || runtime.tool(areaId) == null) return
        val label = runtime.type(areaId)?.label ?: ""
        showPanel(areaId, object : Panel {
            override val title = "AREA $areaId  $label  SETTINGS"
            override val bare get() = runtime.tool(areaId)?.panelBare() == true
            override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
                runtime.tool(areaId)?.drawPanel(c, r, s)
            }
            override fun onTouch(kind: TouchKind, x: Float, y: Float) =
                runtime.tool(areaId)?.onPanelTouch(kind, x, y) == true
            override fun onClosed() {
                runtime.tool(areaId)?.onPanelClosed()
            }
        })
    }

    /** An area shown as an icon was tapped: its tool, whole, over the desktop. */
    private fun openHosted(areaId: Int) {
        val tool = runtime.tool(areaId) ?: return
        val label = runtime.type(areaId)?.label ?: ""
        showPanel(areaId, object : Panel {
            override val title = "AREA $areaId  $label"
            override val wide get() = true
            override val hosted get() = true
            // The tool follows its area's turn: ROTATE 90 in the panel's menu turns what is shown, not only the area.
            override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
                val turn = (layout?.area(areaId)?.turn ?: 0) and 3
                if (turn == 0) { tool.draw(c, r, s); return }
                val cx = r.centerX(); val cy = r.centerY()
                val tb = if (turn % 2 == 1) RectF(cx - r.height() / 2, cy - r.width() / 2, cx + r.height() / 2, cy + r.width() / 2) else r
                c.save()
                c.rotate(turn * 90f, cx, cy)
                tool.draw(c, tb, s)
                c.restore()
            }
            override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
                val p = hostedPoint(areaId, x, y)
                return tool.onTouch(kind, p[0], p[1])
            }
            override fun onClosed() { dropKeyboard() }
        })
    }

    private val hostedPt = FloatArray(2)

    /** A touch on a hosted panel as its tool sees it, undoing the area's turn about the panel's centre. */
    private fun hostedPoint(areaId: Int, x: Float, y: Float): FloatArray {
        val turn = (layout?.area(areaId)?.turn ?: 0) and 3
        val cx = panelInner.centerX(); val cy = panelInner.centerY()
        if (turn == 0) { hostedPt[0] = x; hostedPt[1] = y; return hostedPt }
        com.example.datapad.desk.Turn.toTool(turn, x - cx, y - cy, hostedPt)
        hostedPt[0] += cx; hostedPt[1] += cy
        return hostedPt
    }

    private fun showPanel(areaId: Int, p: Panel) {
        if (mode != Mode.DESK) leaveMode()
        panel = p
        panelArea = areaId
        p.attach { show -> panelKeyboard(show) }
        val m = if (p.bare) 0f else look.dp(24f)
        val w = if (p.wide || p.bare) width - 2 * m else minOf(width - 2 * m, look.dp(760f))
        val h = height - 2 * m
        panelBox.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        val bar = if (p.bare) 0f else look.text.fontSpacing * 1.8f
        panelClose.set(panelBox.right - bar, panelBox.top, panelBox.right, panelBox.top + bar)
        panelInner.set(panelBox.left, panelBox.top + bar, panelBox.right, panelBox.bottom)
        panelScroll = 0f
        mode = Mode.PANEL
        runtime.setPanelShowing(true)
        runtime.setPanelArea(areaId, p.hosted)
        invalidate()
    }

    /** Where the panel can be seen to: its foot, or the top of the keyboard. */
    private fun panelFoot() = minOf(panelInner.bottom, runtime.keyboardTop).coerceAtLeast(panelInner.top)

    /** Scrolled no further than brings the foot of the panel above the keyboard. */
    private fun panelScrolled(to: Float) = to.coerceIn(0f, panelInner.bottom - panelFoot())

    private fun touchPanel(e: MotionEvent) {
        val tool = panel ?: return leaveMode()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!panelBox.contains(e.x, e.y) || panelClose.contains(e.x, e.y)) {
                    leaveMode()
                    ignoreUntilUp = true
                    return
                }
                if (tool.hosted && panelArea >= 0 && hostedPoint(panelArea, e.x, e.y).let { runtime.tool(panelArea)?.claimsPress(it[0], it[1]) } == true) {
                    panelPress = true
                    hostedPoint(panelArea, e.x, e.y).let { runtime.tool(panelArea)?.onPress(true, it[0], it[1]) }
                    return
                }
                panelDownX = e.x
                panelDownY = e.y
                panelDown = true
                // A tool shown whole has the desktop's menu gesture: hold 2 s, then swipe out of the ring.
                if (tool.hosted && panelArea >= 0) startHold(e.x, e.y)
                panelScrolling = false
                panelScroll = panelScrolled(panelScroll)
                panelScrollFrom = panelScroll
                panelDrag = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (panelPress || !panelDown) return
                val h = hold
                if (h != null && tool.hosted) {
                    val d = hypot(e.x - h.x, e.y - h.y)
                    if (h.armed) {
                        if (d > ringR) {
                            hold = null
                            panelDown = false
                            panelDrag = false
                            val a = panelArea
                            openMenu(a, e.x, e.y)
                            menuOverPanel = true
                            targetOutline = FloatArray(0)
                        }
                        return
                    }
                    if (d > holdSlop) cancelHold()
                }
                if (panelScrolling) {
                    panelScroll = panelScrolled(panelScrollFrom + panelDownY - e.y)
                } else if (panelDrag) {
                    tool.onTouch(TouchKind.DRAG, e.x, e.y + panelScroll)
                } else if (hypot(e.x - panelDownX, e.y - panelDownY) > look.dp(8f)) {
                    panelDrag = tool.onTouch(TouchKind.DRAG_START, panelDownX, panelDownY + panelScroll)
                    when {
                        panelDrag -> tool.onTouch(TouchKind.DRAG, e.x, e.y + panelScroll)
                        panelFoot() < panelInner.bottom -> panelScrolling = true // the keyboard hides part of it
                        else -> panelDown = false
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (hold?.armed == true) { cancelHold(); panelDown = false; return } // let go inside the ring: nothing chosen
                cancelHold()
                if (panelPress) {
                    panelPress = false
                    hostedPoint(panelArea, e.x, e.y).let { runtime.tool(panelArea)?.onPress(false, it[0], it[1]) }
                    return
                }
                if (!panelDown) return
                if (panelDrag) tool.onTouch(TouchKind.DRAG_END, e.x, e.y + panelScroll)
                else if (!panelScrolling) tool.onTouch(TouchKind.TAP, panelDownX, panelDownY + panelScroll)
                panelDown = false
                panelDrag = false
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelHold()
                if (panelPress) {
                    panelPress = false
                    hostedPoint(panelArea, e.x, e.y).let { runtime.tool(panelArea)?.onPress(false, it[0], it[1]) }
                    return
                }
                if (panelDrag) tool.onTouch(TouchKind.DRAG_END, e.x, e.y + panelScroll)
                panelDown = false
                panelDrag = false
            }
        }
        invalidate()
    }

    private fun drawPanel(canvas: Canvas) {
        val p = panel ?: return
        if (p.bare) {
            canvas.save()
            canvas.clipRect(panelBox)
            try {
                p.draw(canvas, panelBox, styleFor(1f))
            } catch (e: Exception) {
                Log.e(TAG, "${p.title}: panel draw failed", e)
            }
            canvas.restore()
            return
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), look.outsideShade)
        canvas.drawRect(panelBox, panelSolid)
        canvas.drawRect(panelBox, look.panelLine)
        canvas.drawLine(panelBox.left, panelInner.top, panelBox.right, panelInner.top, look.panelLine)
        val title = p.title
        val ty = panelBox.top + (panelInner.top - panelBox.top) / 2 - (look.text.ascent() + look.text.descent()) / 2
        canvas.drawText(title, panelBox.left + look.dp(12f), ty, look.textDim)
        val inset = panelClose.height() * 0.3f
        canvas.drawLine(panelClose.left + inset, panelClose.top + inset, panelClose.right - inset, panelClose.bottom - inset, look.dangerX)
        canvas.drawLine(panelClose.right - inset, panelClose.top + inset, panelClose.left + inset, panelClose.bottom - inset, look.dangerX)
        canvas.save()
        panelScroll = panelScrolled(panelScroll)
        canvas.clipRect(panelInner.left, panelInner.top, panelInner.right, panelFoot())
        canvas.translate(0f, -panelScroll)
        try {
            p.draw(canvas, panelInner, styleFor(1f))
        } catch (e: Exception) {
            Log.e(TAG, "${p.title}: panel draw failed", e)
        }
        canvas.restore()
    }

    // ------------------------------------------------------------------ draw

    /**
     * Each tool draws inside its area's bounding box, clipped to the area's
     * shape. A tool that is not running is dimmed and labelled with why, so a
     * frozen reading never passes for a live one.
     */
    private fun drawTools(canvas: Canvas, l: Layout) {
        for (a in l.areas) {
            val tool = runtime.tool(a.id) ?: continue
            val g = geometry[a.id] ?: continue // no cells on this grid
            val s = styleFor(a.zoom, a.look?.theme)
            canvas.save()
            if (g.isRect) canvas.clipRect(g.box) else canvas.clipPath(g.clip)
            if (isIcon(a.id)) {
                try {
                    if (!tool.drawAsIcon(canvas, g.box, s)) {
                        com.example.datapad.ui.ToolIcons.draw(canvas, runtime.type(a.id)!!.icon!!, g.box, s, tool.iconLabel())
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "area ${a.id}: icon draw failed", e)
                }
                canvas.restore()
                continue
            }
            try {
                if (a.turn != 0) {
                    // Drawn upright on a box of the turned shape, then the canvas carries it round.
                    val b = g.box
                    val cx = b.centerX()
                    val cy = b.centerY()
                    canvas.save()
                    canvas.rotate(a.turn * 90f, cx, cy)
                    val tb = if (a.turn % 2 == 1) RectF(cx - b.height() / 2, cy - b.width() / 2, cx + b.height() / 2, cy + b.width() / 2) else b
                    tool.draw(canvas, tb, s)
                    canvas.restore()
                } else {
                    tool.draw(canvas, g.box, s)
                }
            } catch (e: Exception) {
                Log.e(TAG, "area ${a.id}: draw failed", e)
            }
            val st = tool.state
            if (st.run != Run.RUNNING) {
                canvas.drawRect(g.box, look.outsideShade)
                val label = st.heldBy?.let { "ZZ ${it.label}" }
                    ?: if (st.run == Run.STOPPED) "STOPPED" else "ZZ HALTED"
                val p = look.textSmall
                canvas.drawText(label, g.box.right - p.measureText(label) - look.dp(6f),
                    g.box.top + p.textSize + look.dp(4f), p)
            }
            canvas.restore()
        }
    }

    // ----------------------------------------------------------- the help button

    private val helpBox = RectF()

    /** A desktop with no tool anywhere is blank: it offers HELP, so a first-time user is not left staring at nothing. */
    private fun isBlank(l: Layout) = l.areas.none { it.tool != null }

    private fun drawHelpButton(c: Canvas, l: Layout) {
        helpBox.setEmpty()
        if (!isBlank(l)) return
        val p = look.text
        val label = "HELP"
        val note = "TAP FOR HELP.  HOLD 2 S ON THE SCREEN FOR THE MENU."
        val padX = look.dp(28f)
        val h = p.fontSpacing * 2.2f
        val w = maxOf(p.measureText(label), look.textSmall.measureText(note)) + padX * 2
        helpBox.set((width - w) / 2, height / 2f - h, (width + w) / 2, height / 2f + h)
        c.drawRect(helpBox, look.panelLine)
        c.drawText(label, helpBox.centerX() - p.measureText(label) / 2, helpBox.centerY() - p.fontSpacing * 0.2f, p)
        val n = look.textSmall
        c.drawText(note, helpBox.centerX() - n.measureText(note) / 2, helpBox.bottom - n.fontSpacing * 0.6f, n)
    }

    fun showHelp() {
        dropKeyboard()
        showPanel(-1, HelpPanel(appVersion))
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        val now = SystemClock.uptimeMillis()
        var animating = false

        val cool = desktop.cool
        val ownLooks = l.areas.filter { it.look != null && geometry[it.id] != null }
        val ownIds = ownLooks.map { it.id }.toSet()
        if (frameLookIds != ownIds) buildFrames(l, ownIds)
        looks.drawBackdrop(canvas, width, height, desktop.theme, cool)
        // An area with looks of its own has its own background and backdrop.
        for (a in ownLooks) {
            val g = geometry.getValue(a.id)
            canvas.save()
            if (g.isRect) canvas.clipRect(g.box) else canvas.clipPath(g.clip)
            looks.drawAreaBackdrop(canvas, a.id, g.box, a.look!!.theme, a.look.cool, desktop.cool.picture)
            canvas.restore()
        }
        looks.keepAreaBackdrops(ownIds)
        drawTools(canvas, l)
        val cw = width.toFloat() / l.cols
        val ch = height.toFloat() / l.rows
        looks.drawFrames(canvas, frameLines, frameCorners, cw, ch, desktop.theme, cool)
        for (a in ownLooks) {
            val f = ownFrames[a.id] ?: continue
            looks.drawFrames(canvas, f.lines, f.corners, cw, ch, a.look!!.theme, a.look.cool)
        }

        when (mode) {
            Mode.DESK -> drawHelpButton(canvas, l)
            Mode.MENU -> {
                val id = menu.areaId
                if (menuOverPanel) drawPanel(canvas) else {
                    fillCells(canvas, look.targetFill) { c, r -> l.ownerAt(c, r) == id }
                    canvas.drawLines(targetOutline, look.targetLine)
                }
                menu.draw(canvas)
            }
            Mode.PANEL -> drawPanel(canvas)
            Mode.SPLASH -> splash.draw(canvas, width.toFloat(), height.toFloat(), desktop.theme, prefs.showSplash)
            Mode.SPLIT -> {
                val s = split!!
                fillCells(canvas, look.outsideShade) { c, r -> !s.inArea(c, r) }
                canvas.drawLines(splitBaseLines, look.gridBase)
                canvas.drawLines(splitBrushLines, look.gridBrush)
                fillCells(canvas, look.drawnCell) { c, r -> s.drawn[r * l.cols + c] }
                canvas.drawLines(targetOutline, look.targetLine)
                drawSplitHint(canvas, s)
            }
        }

        val pulseAge = now - pulseT
        if (pulseAge < PULSE_MS) {
            val f = pulseAge.toFloat() / PULSE_MS
            val a = look.ringFaint.alpha
            look.ringFaint.alpha = ((1f - f) * 200).toInt()
            canvas.drawCircle(pulseX, pulseY, look.dp(8f) + look.dp(20f) * f, look.ringFaint)
            look.ringFaint.alpha = a
            animating = true
        }

        hold?.let { h ->
            val held = now - h.t0
            if (h.armed) {
                canvas.drawCircle(h.x, h.y, ringR, look.ring)
                drawCentred(canvas, "SWIPE OUT", h.x, h.y - ringR - look.dp(12f), look.textSmall)
            } else if (held > HOLD_SHOW_MS) {
                val f = ((held - HOLD_SHOW_MS).toFloat() / (HOLD_MS - HOLD_SHOW_MS)).coerceIn(0f, 1f)
                canvas.drawCircle(h.x, h.y, ringR, look.ringFaint)
                canvas.drawArc(h.x - ringR, h.y - ringR, h.x + ringR, h.y + ringR,
                    -90f, 360f * f, false, look.ring)
                animating = true
            } else {
                animating = true
            }
        }

        message?.let { m ->
            val left = messageUntil - now
            if (left <= 0) {
                message = null
            } else {
                val a = (left.toFloat() / MESSAGE_FADE_MS).coerceAtMost(1f)
                drawMessage(canvas, m, a)
                animating = true
            }
        }

        // Scan lines: the desktop's over every area on its looks, each own-look area's own over itself.
        if (cool.scan != Coolness.Scan.OFF) {
            canvas.save()
            for (a in ownLooks) {
                val g = geometry.getValue(a.id)
                if (g.isRect) canvas.clipOutRect(g.box) else canvas.clipOutPath(g.clip)
            }
            looks.drawScanLines(canvas, width, height, cool)
            canvas.restore()
        }
        for (a in ownLooks) {
            if (a.look!!.cool.scan == Coolness.Scan.OFF) continue
            val g = geometry.getValue(a.id)
            canvas.save()
            if (g.isRect) canvas.clipRect(g.box) else canvas.clipPath(g.clip)
            looks.drawScanLines(canvas, g.box, a.look.cool)
            canvas.restore()
        }
        updateVideos(l)

        if (animating) postInvalidateOnAnimation()
    }

    private fun drawSplitHint(canvas: Canvas, s: SplitEditor) {
        val lines = listOf(
            String.format(Locale.US, "DRAW SPLIT  AREA %d  BRUSH %dx%d  %d CELLS",
                s.areaId, s.brush, s.brush, s.drawnCount),
            "tap/drag: draw   pinch: brush",
            "hold 2s: apply   back: cancel",
        )
        val p = look.textSmall
        val pad = look.dp(10f)
        val lh = p.textSize * 1.35f
        val w = lines.maxOf { p.measureText(it) } + pad * 2
        val h = lh * lines.size + pad * 2
        // Out of the way of the finger: top unless the finger is up there.
        val fingerTop = hold?.let { it.y < height / 3f } ?: false
        val top = if (fingerTop) height - h - look.dp(16f) else look.dp(16f)
        val left = (width - w) / 2
        canvas.drawRect(left, top, left + w, top + h, look.panel)
        canvas.drawRect(left, top, left + w, top + h, look.panelLine)
        for ((i, t) in lines.withIndex()) {
            canvas.drawText(t, left + pad, top + pad + lh * i + p.textSize, p)
        }
    }

    private fun drawMessage(canvas: Canvas, text: String, alpha: Float) {
        val p = look.text
        val pad = look.dp(12f)
        val w = p.measureText(text) + pad * 2
        val h = p.textSize + pad * 2
        val left = (width - w) / 2
        val top = height - h - look.dp(48f)
        val a = (alpha * 255).toInt()
        val panelA = look.panel.alpha
        val lineA = look.panelLine.alpha
        look.panel.alpha = (panelA * alpha).toInt()
        look.panelLine.alpha = a
        p.alpha = a
        canvas.drawRect(left, top, left + w, top + h, look.panel)
        canvas.drawRect(left, top, left + w, top + h, look.panelLine)
        canvas.drawText(text, left + pad, top + pad + p.textSize * 0.85f, p)
        look.panel.alpha = panelA
        look.panelLine.alpha = lineA
        p.alpha = 255
    }

    private fun drawCentred(canvas: Canvas, text: String, cx: Float, baseline: Float, p: Paint) {
        canvas.drawText(text, cx - p.measureText(text) / 2, baseline, p)
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /** A growable float array for drawLines. */
    private class FloatList {
        private var a = FloatArray(256)
        private var n = 0
        fun line(x0: Float, y0: Float, x1: Float, y1: Float) {
            if (n + 4 > a.size) a = a.copyOf(a.size * 2)
            a[n++] = x0; a[n++] = y0; a[n++] = x1; a[n++] = y1
        }
        fun toArray(): FloatArray = a.copyOf(n)
    }

    private companion object {
        const val TAG = "DesktopView"
        /** The swipe that calls the desktops: starts in the left 6% of the width, reaches 70% of it, strays under 30% of the height. */
        const val SWEEP_EDGE = 0.06f
        const val SWEEP_REACH = 0.7f
        const val SWEEP_SLACK = 0.3f
        /** Keys that edit rather than type. */
        val EDIT_KEYS = setOf(
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ESCAPE,
        )
        /** Keys the system and the activity keep. */
        /** keyArea while the open panel, not an area, holds the keyboard. */
        const val PANEL_KEY = Int.MAX_VALUE - 1
        val SYSTEM_KEYS = setOf(
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_APP_SWITCH,
        )
        const val HOLD_MS = 2000L
        /** The progress arc stays hidden for ordinary short touches. */
        const val HOLD_SHOW_MS = 250L
        const val PULSE_MS = 350L
        /** A press shorter than this is a tap. */
        const val TAP_MS = 300L
        /** Taps closer together than this count as one double or triple. */
        const val TAP_GAP_MS = 350L
        /** An area narrower or shorter than this (in dp) shows its tool's icon instead. */
        const val ICON_BELOW_W_DP = 150f
        const val ICON_BELOW_H_DP = 100f
        const val MESSAGE_MS = 2500L
        const val MESSAGE_FADE_MS = 500f
        const val ZOOM_STEP = 1.25f
        /** Finger spread ratio per brush step. */
        const val PINCH_STEP = 1.35
    }
}
