package com.example.datapad.tool

import com.example.datapad.desk.Trigger
import com.example.datapad.tools.BatteryTool
import com.example.datapad.tools.GForceTool

/** Every tool SELECT TOOL offers. Add a [ToolType] here and it appears there. */
object ToolRegistry {

    private val ALL_TRIGGERS = Trigger.values().toSet()

    val types: List<ToolType> = listOf(
        ToolType(
            "battery", "BATTERY", PowerClass.TIMER,
            // Woken by the system's own battery broadcast: costs nothing to keep.
            defaultTriggers = emptySet(),
        ) { BatteryTool(it) },
        ToolType(
            "gforce", "G-FORCE", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { GForceTool(it) },
    )

    fun byId(id: String?): ToolType? = types.firstOrNull { it.id == id }
}
