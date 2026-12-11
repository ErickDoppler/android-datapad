package com.example.datapad.tool

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.datapad.bus.Bus
import com.example.datapad.desk.Area
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.Power
import com.example.datapad.desk.Trigger
import com.example.datapad.power.Conditions
import com.example.datapad.sensors.SensorHub

/**
 * Keeps one live [Tool] per area that has a tool, and drives every tool's
 * state from the area's power, its triggers and the current [Conditions].
 * Lives in the process (DatapadApp), started by the service, so tools keep
 * running with the desktop closed. Main thread only.
 */
class Runtime(
    private val app: Context,
    private val desktop: Desktop,
    private val bus: Bus,
    private val sensors: SensorHub,
) {
    private class Instance(var area: Area, val type: ToolType, val tool: Tool, val commands: AutoCloseable)

    private val instances = HashMap<Int, Instance>()
    private val main = Handler(Looper.getMainLooper())
    private val conditions = Conditions(app, sensors, ::applyStates, ::onPowerCut)
    private var started = false

    /** The desktop view, when there is one, redraws through this. */
    var onRedraw: (() -> Unit)? = null

    /** The desktop window, while open, asks the user for permissions through this. */
    var askPermissions: ((Array<String>) -> Boolean)? = null

    /** Set by the desktop view while it is shown: opens an area's tool panel. */
    var openPanel: ((Int) -> Boolean)? = null

    /** Closes the panel of the given area when it is the one showing. */
    var closePanel: ((Int) -> Unit)? = null

    /** Set by the desktop window while open: shows the file browser. */
    var openFiles: (() -> Boolean)? = null

    /** Set by the desktop window while open: the full-screen video panel. */
    var openVideo: ((List<com.example.datapad.media.Track>, Int) -> Boolean)? = null

    /** Set by the desktop window while open: shows the code editor. */
    var openCode: (() -> Boolean)? = null

    /** Set by the desktop window while open: shows what a tool asks for ([ToolContext.openWindow]). */
    var openWindow: ((Any) -> Boolean)? = null

    /** Set by the desktop view while it is shown: gives an area the keyboard (true) or takes it back. */
    var keyboard: ((Int, Boolean) -> Boolean)? = null

    /** Top of the soft keyboard in view pixels, Float.MAX_VALUE when hidden or unknown. */
    @Volatile
    var keyboardTop = Float.MAX_VALUE

    /** Areas shown as an icon because they are too small for their tool. Set by the desktop view. */
    private var iconified: Set<Int> = emptySet()

    /** The area whose panel is open (a tool opened full screen from its icon, or its settings), or -1. */
    private var panelArea = -1

    /** False until the desktop view has measured the areas once; until then no tool that is halted as an icon is started. */
    private var iconsKnown = false

    fun setIconified(ids: Set<Int>) {
        if (ids == iconified && iconsKnown) return
        iconified = ids
        iconsKnown = true
        applyStates()
    }

    private var panelHosted = false

    /** Any panel is open. Set by the desktop view. */
    private var panelShowing = false

    fun setPanelShowing(on: Boolean) {
        if (on == panelShowing) return
        panelShowing = on
        applyStates()
    }

    fun setPanelArea(id: Int, hosted: Boolean = false) {
        if (id == panelArea && hosted == panelHosted) return
        val old = panelArea
        val oldHosted = panelHosted
        panelArea = id
        panelHosted = hosted
        applyStates()
        if (oldHosted && old != id) instances[old]?.tool?.onPanelShown(false)
        if (hosted) instances[id]?.tool?.onPanelShown(true)
    }

    fun isIconified(areaId: Int) = areaId in iconified

    /** The user answered a permission request: every tool re-checks. */
    fun permissionsChanged() {
        for (inst in instances.values.toList()) {
            try {
                inst.tool.onPermissionsChanged()
            } catch (e: Exception) {
                Log.e(TAG, "area ${inst.area.id}: onPermissionsChanged failed", e)
            }
        }
        requestRedraw()
    }

    private fun storeConfig(areaId: Int, json: String) {
        val a = desktop.layout?.area(areaId) ?: return
        if (a.config != json) desktop.updateArea(a.copy(config = json))
    }

    private var redrawPosted = false
    private var lastFrame = 0L
    private val redrawNow = Runnable {
        redrawPosted = false
        lastFrame = SystemClock.uptimeMillis()
        onRedraw?.invoke()
    }

    fun start() {
        if (started) return
        started = true
        desktop.addListener(::sync)
        conditions.start()
        sensors.sdr.addChangeListener { main.post { applyStates() } }
        sync()
        Log.i(TAG, "started, ${instances.size} tool(s)")
    }

    /** Destroys every tool (ZZZ, before the wipe): each saves and lets go of its files and sensors first. */
    fun shutdown() {
        for ((id, inst) in instances.entries.toList()) destroy(id, inst)
    }

    fun tool(areaId: Int): Tool? = instances[areaId]?.tool

    /** True when a tool of one of these types is running: not halted, stopped or held. Main thread. */
    fun anyRunning(typeIds: Set<String>): Boolean =
        instances.values.any { it.type.id in typeIds && it.tool.state.run == Run.RUNNING }

    /** The media player that is playing now, if any. Main thread. */
    fun playingPlayer(): com.example.datapad.tools.PlayerTool? =
        instances.values.map { it.tool }.filterIsInstance<com.example.datapad.tools.PlayerTool>()
            .firstOrNull { it.state.run == Run.RUNNING && it.isPlaying }

    fun type(areaId: Int): ToolType? = instances[areaId]?.type

    /** The triggers in force for an area: its own choice, or its tool's defaults. */
    fun triggersOf(area: Area): Set<Trigger> =
        area.triggers ?: ToolRegistry.byId(area.tool)?.defaultTriggers ?: emptySet()

    /** Brings the instances in line with the desktop's areas. */
    private fun sync() {
        val areas = desktop.layout?.areas.orEmpty()
        val wanted = areas.filter { it.tool != null }.associateBy { it.id }

        // Removed, emptied or given another tool type.
        for ((id, inst) in instances.entries.toList()) {
            val a = wanted[id]
            if (a == null || a.tool != inst.type.id) {
                destroy(id, inst)
            }
        }
        for ((id, a) in wanted) {
            val inst = instances[id]
            if (inst != null) {
                inst.area = a
                continue
            }
            val type = ToolRegistry.byId(a.tool) ?: continue // a tool from a newer version
            val ctx = ToolContext(
                id, app, bus, sensors, a.config, ::requestRedraw,
                storeConfig = { json -> storeConfig(id, json) },
                permissionAsker = { perms -> askPermissions?.invoke(perms) ?: false },
                panelOpener = { openPanel?.invoke(id) ?: false },
                keyboardSetter = { show -> keyboard?.invoke(id, show) ?: false },
                keyboardTopGetter = { keyboardTop },
                filesOpener = { openFiles?.invoke() ?: false },
                videoOpener = { list, i -> openVideo?.invoke(list, i) ?: false },
                codeOpener = { openCode?.invoke() ?: false },
                windowOpener = { openWindow?.invoke(it) ?: false },
                panelCloser = { closePanel?.invoke(id) },
                statesRefresher = { android.os.Handler(android.os.Looper.getMainLooper()).post { applyStates() } },
            )
            val tool = try {
                type.create(ctx)
            } catch (e: Exception) {
                Log.e(TAG, "cannot create ${type.id} in area $id", e)
                continue
            }
            val cmd = bus.handle(id) { name, args -> tool.onCommand(name, args) }
            instances[id] = Instance(a, type, tool, cmd)
            Log.i(TAG, "area $id: ${type.id} created")
        }
        applyStates()
    }

    private fun destroy(id: Int, inst: Instance) {
        setState(inst, ToolState.HALTED)
        inst.commands.close()
        try {
            inst.tool.onDestroy()
        } catch (e: Exception) {
            Log.e(TAG, "area $id: ${inst.type.id} onDestroy failed", e)
        }
        bus.clearArea(id)
        instances.remove(id)
        Log.i(TAG, "area $id: ${inst.type.id} destroyed")
        requestRedraw()
    }

    private fun applyStates() {
        val active = conditions.active
        var faceDownNeeded = false
        for (inst in instances.values) {
            val trig = triggersOf(inst.area)
            var st = PowerPolicy.effective(inst.area.power, trig, active)
            // Only an icon on the desktop: nothing to see, so the camera, microphone and network are let go.
            if (st.run == Run.RUNNING && inst.type.haltAsIcon && (!iconsKnown || inst.area.id in iconified) && inst.area.id != panelArea) st = ToolState.HALTED
            // An ADS-B panel has the dongle: nothing else may listen to it.
            if (st.run == Run.RUNNING && inst.type.usesSdr && sensors.sdr.dongleOwner >= 0) st = ToolState.HALTED
            // A panel has the user's attention: whatever is not logging, playing or holding a connection sleeps.
            if (st.run == Run.RUNNING && panelShowing && inst.area.id != panelArea && !inst.tool.keepsRunningInPanel()) st = ToolState.HALTED
            setState(inst, st)
            // Keep watching while a FACE_DOWN hold is in force, or nothing would wake it.
            if (inst.area.power == Power.RUN && Trigger.FACE_DOWN in trig) faceDownNeeded = true
        }
        conditions.needFaceDown(faceDownNeeded)
    }

    private fun setState(inst: Instance, new: ToolState) {
        val old = inst.tool.state
        if (old == new) return
        inst.tool.state = new
        Log.i(TAG, "area ${inst.area.id}: ${inst.type.id} ${old.run}->${new.run}" +
            (new.heldBy?.let { " (held: ${it.id})" } ?: ""))
        try {
            inst.tool.onState(old, new)
        } catch (e: Exception) {
            Log.e(TAG, "area ${inst.area.id}: onState failed", e)
        }
        requestRedraw()
    }

    /** A power cut STOPs every running tool that has POWER_CUT enabled. */
    private fun onPowerCut() {
        for (inst in instances.values.toList()) {
            if (inst.area.power == Power.RUN && Trigger.POWER_CUT in triggersOf(inst.area)) {
                desktop.updateArea(inst.area.copy(power = Power.STOP))
            }
        }
    }

    /** Coalesces redraw requests from any thread into one per main-loop turn. */
    private fun requestRedraw() {
        if (onRedraw == null) return
        synchronized(this) {
            if (redrawPosted) return
            redrawPosted = true
        }
        // The whole desktop is one View, so every redraw repaints every area. Cap the
        // rate (10 fps across the desktop, 30 fps with one tool full-screen in a panel)
        // and let the last change through on a trailing post, so nothing is lost.
        val gap = if (panelShowing) PANEL_FRAME_MS else DESKTOP_FRAME_MS
        val wait = lastFrame + gap - SystemClock.uptimeMillis()
        if (wait > 0) main.postDelayed(redrawNow, wait) else main.post(redrawNow)
    }

    private companion object {
        const val TAG = "Runtime"
        const val DESKTOP_FRAME_MS = 100L
        const val PANEL_FRAME_MS = 33L
    }
}
