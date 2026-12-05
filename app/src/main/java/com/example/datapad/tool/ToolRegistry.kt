package com.example.datapad.tool

import com.example.datapad.desk.Trigger
import com.example.datapad.tools.BatteryTool
import com.example.datapad.tools.ClockTool
import com.example.datapad.tools.CompassTool
import com.example.datapad.tools.ForecastTool
import com.example.datapad.tools.LevelTool
import com.example.datapad.tools.MagnetTool
import com.example.datapad.tools.SystemTool
import com.example.datapad.tools.GForceTool
import com.example.datapad.tools.GpsTool
import com.example.datapad.tools.HumidityTool
import com.example.datapad.tools.LightTool
import com.example.datapad.tools.PressureTool
import com.example.datapad.tools.SpectrumTool
import com.example.datapad.tools.WaterfallTool
import com.example.datapad.tools.ZoodaTool

/** Every tool SELECT TOOL offers. Add a [ToolType] here and it appears there. */
object ToolRegistry {

    private val ALL_TRIGGERS = Trigger.values().toSet()

    val types: List<ToolType> = listOf(
        ToolType(
            "clock", "CLOCK", PowerClass.TIMER,
            // One redraw a second: nothing worth sleeping for.
            defaultTriggers = emptySet(),
        ) { ClockTool(it) },
        ToolType(
            "battery", "BATTERY", PowerClass.TIMER,
            // Woken by the system's own battery broadcast: costs nothing to keep.
            defaultTriggers = emptySet(),
        ) { BatteryTool(it) },
        ToolType(
            "pressure", "BAROMETER", PowerClass.TIMER,
            // The 3-hour trend needs an unbroken history; a 10 s sample costs next to nothing.
            defaultTriggers = emptySet(),
        ) { PressureTool(it) },
        ToolType(
            "humidity", "HUMIDITY", PowerClass.TIMER,
            defaultTriggers = emptySet(),
        ) { HumidityTool(it) },
        ToolType(
            "light", "LIGHT", PowerClass.TIMER,
            defaultTriggers = emptySet(),
        ) { LightTool(it) },
        ToolType(
            "forecast", "FORECAST", PowerClass.TIMER,
            // Like the barometer: the forecast is only as good as its unbroken history.
            defaultTriggers = emptySet(),
        ) { ForecastTool(it) },
        ToolType(
            "magnet", "MAGNET", PowerClass.TIMER,
            defaultTriggers = ALL_TRIGGERS,
        ) { MagnetTool(it) },
        ToolType(
            "system", "SYSTEM", PowerClass.TIMER,
            defaultTriggers = ALL_TRIGGERS,
        ) { SystemTool(it) },
        ToolType(
            "gps", "GPS", PowerClass.REALTIME,
            // The receiver is the hungriest sensor there is.
            defaultTriggers = ALL_TRIGGERS,
        ) { GpsTool(it) },
        ToolType(
            "gforce", "G-FORCE", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { GForceTool(it) },
        ToolType(
            "compass", "COMPASS", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { CompassTool(it) },
        ToolType(
            "level", "LEVEL", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { LevelTool(it) },
        ToolType(
            "spectrum", "SPECTRUM", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { SpectrumTool(it) },
        ToolType(
            "waterfall", "WATERFALL", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { WaterfallTool(it) },
        ToolType(
            "zooda", "ZOODA", PowerClass.REALTIME,
            // Always active: a warning that sleeps with the screen is no warning.
            defaultTriggers = emptySet(),
        ) { ZoodaTool(it) },
    )

    fun byId(id: String?): ToolType? = types.firstOrNull { it.id == id }
}
