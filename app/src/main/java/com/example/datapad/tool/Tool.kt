package com.example.datapad.tool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import com.example.datapad.bus.Bus
import com.example.datapad.desk.Trigger
import com.example.datapad.sensors.SensorHub

/** How a tool spends energy. Decides nothing by itself; it documents intent and default triggers. */
enum class PowerClass {
    /** Idle until the user acts or a program runs in it (notepad, BASIC editor). */
    SLEEPY,
    /** Wakes, reads, publishes, sleeps (battery gauge). */
    TIMER,
    /** Works continuously; the power-hungry kind (spectrum, media, SDR). */
    REALTIME,
}

/**
 * A kind of tool, as listed under SELECT TOOL. Adding one to [ToolRegistry]
 * is all it takes for it to appear there.
 *
 * @property defaultTriggers the hold triggers an area gets until the user
 *   changes them. Realtime tools take all of them; a tool that must keep going
 *   (dictaphone, Zooda) takes fewer or none.
 * @property desktopTaps false for tools that need rapid taps of their own
 *   (keypads): double and triple tap then go to the tool, and go/stop/halt are
 *   in the menu only.
 */
class ToolType(
    val id: String,
    val label: String,
    val powerClass: PowerClass,
    val defaultTriggers: Set<Trigger>,
    val desktopTaps: Boolean = true,
    /** False for a tool that runs and stops on its own terms: the menu has no GO, HALT or triggers. */
    val desktopPower: Boolean = true,
    /** The picture the area shows instead of the tool when it is too small to use; a tap opens the tool full screen. */
    val icon: ToolIcon? = null,
    /** Halts the tool while it is only an icon (nothing visible, so no camera, microphone or network), waking it when opened. */
    val haltAsIcon: Boolean = false,
    /** Listens to the SDR dongle: halted while an ADS-B panel has the dongle to itself. */
    val usesSdr: Boolean = false,
    val create: (ToolContext) -> Tool,
)

/** What a tool may use. One per tool instance. */
class ToolContext(
    val areaId: Int,
    val app: Context,
    val bus: Bus,
    val sensors: SensorHub,
    config: String,
    private val requestRedraw: () -> Unit,
    private val storeConfig: (String) -> Unit = {},
    private val permissionAsker: (Array<String>) -> Boolean = { false },
    private val panelOpener: () -> Boolean = { false },
    private val keyboardSetter: (Boolean) -> Boolean = { false },
    private val keyboardTopGetter: () -> Float = { Float.MAX_VALUE },
    private val filesOpener: () -> Boolean = { false },
    private val videoOpener: (List<com.example.datapad.media.Track>, Int) -> Boolean = { _, _ -> false },
    private val codeOpener: () -> Boolean = { false },
    private val windowOpener: (Any) -> Boolean = { false },
    private val panelCloser: () -> Unit = {},
    private val statesRefresher: () -> Unit = {},
) {
    private var lastRedraw = 0L

    /** The area's stored config, a JSON object string. */
    @Volatile
    var config: String = config
        private set

    /** Replaces the area's config and saves the desktop. Main thread. */
    fun saveConfig(json: String) {
        if (json == config) return
        config = json
        storeConfig(json)
    }

    /**
     * Asks the user for runtime permissions through the desktop window. False
     * when no window is open to ask from. The answer arrives as
     * [Tool.onPermissionsChanged].
     */
    fun askPermissions(vararg perms: String): Boolean = permissionAsker(arrayOf(*perms))

    /**
     * Shows this tool's settings panel over the desktop ([Tool.drawPanel]).
     * Call it from [Tool.onMenu]; the panel opens once the menu has closed.
     * False when no desktop window is open.
     */
    fun openPanel(): Boolean = panelOpener()

    /**
     * Asks the desktop to work out again which tools may run, now: a tool that has just been told to play, while a
     * panel had put it to sleep, asks for this together with [Tool.keepsRunningInPanel], so it wakes at once.
     */
    fun refreshStates() = statesRefresher()

    /** Closes this tool's panel, if it is showing. Main thread. */
    fun closePanel() = panelCloser()

    /** Opens the file browser over the desktop. False when no desktop window is open. */
    fun openFiles(): Boolean = filesOpener()

    /** Plays [tracks] from [index] in the full-screen video panel. False when no desktop window is open. */
    fun openVideo(tracks: List<com.example.datapad.media.Track>, index: Int): Boolean = videoOpener(tracks, index)

    /** Opens the code editor over the desktop. False when no desktop window is open. */
    fun openCode(): Boolean = codeOpener()

    /** Asks the desktop window to show something over itself for this tool. False when none is open. */
    fun openWindow(request: Any): Boolean = windowOpener(request)

    /**
     * Gives this tool the keyboard: the soft keyboard opens, and typing (soft or
     * a USB / Bluetooth keyboard) arrives as [Tool.onText] and [Tool.onKey]
     * until another area takes it, the menu opens, or [hideKeyboard]. Main
     * thread. False when no desktop window is open.
     */
    fun showKeyboard(): Boolean = keyboardSetter(true)

    /** Lets go of the keyboard, if this tool has it. Main thread. */
    fun hideKeyboard() {
        keyboardSetter(false)
    }

    /**
     * Where the soft keyboard begins, in screen pixels (the same frame as the
     * area's rectangle), or Float.MAX_VALUE when none is showing or it cannot
     * be told (Android 9 and 10). A text tool keeps its cursor above it.
     */
    val keyboardTop: Float get() = keyboardTopGetter()

    /** Publish a value under this area, for other areas and BASIC. */
    fun publish(name: String, value: Any) = bus.publish(areaId, name, value)

    /**
     * Ask for the desktop to redraw this tool. Safe from any thread, and
     * throttled to [minIntervalMs] so a 200 Hz sensor does not mean 200 Hz
     * drawing. True if the redraw was asked for, false if the throttle dropped it.
     *
     * A sensor tool should not call this on every reading: one that jitters below
     * what the screen shows would redraw 30 times a second for nothing, and each
     * frame is real work on an old phone. Redraw when a shown value has moved by a
     * displayed step, and remember what was drawn only when this returns true, so
     * a change the throttle dropped is drawn on the next reading.
     */
    fun redraw(minIntervalMs: Long = 33): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastRedraw < minIntervalMs) return false
        lastRedraw = now
        requestRedraw()
        return true
    }
}

/** What a finger did on a tool's area. */
enum class TouchKind { TAP, DRAG_START, DRAG, DRAG_END }

/** Paints and sizes a tool draws with: the global symbol size times the area's zoom. */
class ToolStyle(
    val text: Paint,
    val big: Paint,
    val dim: Paint,
    val line: Paint,
    val fill: Paint,
    /**
     * Pointers and needles: the theme colour pulled toward amber, so a needle reads apart from
     * the text and borders drawn in the theme colour itself.
     */
    val needle: Paint = fill,
) {
    private val shared = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [stroke]'s width and style in the needle colour. One paint is reused: use it before the next call. */
    fun needleLike(stroke: Paint): Paint {
        shared.set(stroke)
        shared.color = needle.color
        shared.alpha = 255
        return shared
    }

    companion object {
        /** [accent] blended 40% toward amber. */
        fun needleColor(accent: Int): Int {
            val amber = 0xFFFFB000.toInt()
            fun mix(a: Int, b: Int) = Math.round(a * 0.6f + b * 0.4f)
            return android.graphics.Color.rgb(
                mix(android.graphics.Color.red(accent), android.graphics.Color.red(amber)),
                mix(android.graphics.Color.green(accent), android.graphics.Color.green(amber)),
                mix(android.graphics.Color.blue(accent), android.graphics.Color.blue(amber)),
            )
        }
    }
}

/**
 * A tool living in one area.
 *
 * Lifecycle: created when placed (or at start-up), then [onState] whenever its
 * effective state changes, starting from HALTED, so a tool acquires resources
 * only when told it is RUNNING and must release them on HALTED. [onDestroy]
 * when removed. All callbacks run on the main thread; sensor callbacks run on
 * the sensor thread, so share data through @Volatile fields or immutable
 * snapshots and ask for [ToolContext.redraw].
 */
abstract class Tool(protected val ctx: ToolContext) {

    @Volatile
    var state: ToolState = ToolState.HALTED
        internal set

    open fun onState(old: ToolState, new: ToolState) {}

    /** Draw inside [r] (already clipped to the area's shape). Main thread, keep it quick. */
    abstract fun draw(c: Canvas, r: RectF, s: ToolStyle)

    /** Commands from other areas or BASIC. */
    open fun onCommand(name: String, args: Map<String, Any?>) {}

    /** Extra items for the area's menu: (id, label). */
    open fun menuItems(): List<Pair<String, String>> = emptyList()

    /**
     * A finger on the area, in screen pixels. Taps arrive only for tools with
     * `desktopTaps = false`. A drag starts once the finger has moved past the
     * hold slop (so a still finger still opens the menu); return true from
     * DRAG_START to receive the rest of it. Main thread.
     */
    open fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean = false

    /**
     * Three quick taps on the area: forget this tool's calibration and detect again (a zero, a gyro
     * bias, a mount, how the device is held). True when the tool has any, which takes the gesture
     * from the desktop's own triple tap (halt/wake). Main thread.
     */
    open fun recalibrate(): Boolean = false

    /** A menu item of this tool was chosen. Return true to keep the menu open (a setting that cycles). */
    open fun onMenu(id: String): Boolean = false

    /**
     * The tool's settings panel, drawn inside [r] over the desktop (the desktop
     * draws its frame, title and close box). Opened with [ToolContext.openPanel].
     */
    open fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {}

    /**
     * True for a tool whose panel takes the whole screen with no frame, title or close box (a photo
     * frame): the tool then draws everything and closes it with [ToolContext.closePanel]. Back still closes it.
     */
    open fun panelBare(): Boolean = false

    /**
     * Whether a finger going down at ([x], [y]) is the tool's own, from the first instant: a shutter button
     * that is held for a burst. The tool then gets [onPress] (down, then up) and no TAP or drag, and the
     * desktop's 2 second hold for the menu does not start. Main thread.
     */
    open fun claimsPress(x: Float, y: Float): Boolean = false

    /** The finger of a claimed press went [down] or came up (or the touch was cancelled). Main thread. */
    open fun onPress(down: Boolean, x: Float, y: Float) {}

    /** A finger in the panel; same rules as [onTouch], taps always arrive. */
    open fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean = false

    /** The panel was closed (close box, Back, a touch outside it). */
    open fun onPanelClosed() {}

    /**
     * Text typed while this tool holds the keyboard ([ToolContext.showKeyboard]):
     * printable characters only, never a newline. Main thread.
     */
    open fun onText(text: String) {}

    /**
     * An editing key while this tool holds the keyboard: KeyEvent.KEYCODE_ENTER,
     * DEL (backspace), FORWARD_DEL, DPAD_LEFT / RIGHT / UP / DOWN, MOVE_HOME /
     * END, PAGE_UP / DOWN, TAB, ESCAPE, or any key with [ctrl] held (Ctrl+C).
     * Return true if used; an unused Ctrl key then arrives as text. Main thread.
     */
    open fun onKey(keyCode: Int, ctrl: Boolean): Boolean = false

    /** The keyboard was taken away: another area, the menu, Back. Main thread. */
    open fun onKeyboardClosed() {}

    /** The user answered a permission request; re-check and re-acquire. Main thread. */
    open fun onPermissionsChanged() {}

    /** Where the tool's moving picture goes on screen, as of its last [draw]; null when it shows none. */
    open fun videoBox(): android.graphics.Rect? = null

    /** The surface for that picture, or null when it is gone (the desktop closed). Main thread. */
    open fun onSurface(surface: android.view.Surface?) {}

    /**
     * The icon of an area too small for the tool, when the tool wants to draw it itself (a weather icon with
     * today's temperature); false lets the standard icon of its [ToolType.icon] be drawn. Main thread.
     */
    open fun drawAsIcon(c: Canvas, r: RectF, s: ToolStyle): Boolean = false

    /** A short live text the standard icon carries under its picture (1013 HPA), or null. */
    open fun iconLabel(): String? = null

    /** The area's tool is being shown whole over the desktop ([hosted] true) or that ended. Main thread. */
    open fun onPanelShown(hosted: Boolean) {}

    /**
     * True when this tool must go on while a panel is open: it is drawing a graph or logging, playing
     * or recording something, making a sound, or holding a connection. Every other tool is halted
     * for as long as a panel shows and wakes with it, unless the user had stopped it. Main thread.
     */
    open fun keepsRunningInPanel(): Boolean = false

    open fun onDestroy() {}
}
