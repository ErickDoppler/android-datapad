package com.example.datapad.tool

import com.example.datapad.desk.Trigger
import com.example.datapad.tools.FlashlightTool
import com.example.datapad.tools.StopwatchTool
import com.example.datapad.tools.TimerTool
import com.example.datapad.tools.WorldClockTool
import com.example.datapad.tools.OtgTool
import com.example.datapad.tools.BatteryTool
import com.example.datapad.tools.AltimeterTool
import com.example.datapad.tools.DistanceTool
import com.example.datapad.tools.DriftTool
import com.example.datapad.tools.HeelTool
import com.example.datapad.tools.HorizonTool
import com.example.datapad.tools.SpeedoTool
import com.example.datapad.tools.TripTool
import com.example.datapad.tools.TurnTool
import com.example.datapad.tools.VsiTool
import com.example.datapad.tools.CameraTool
import com.example.datapad.tools.GalleryTool
import com.example.datapad.tools.HelpTool
import com.example.datapad.tools.ClockTool
import com.example.datapad.tools.CompassTool
import com.example.datapad.tools.CodeTool
import com.example.datapad.tools.DrawTool
import com.example.datapad.tools.FilesTool
import com.example.datapad.tools.ForecastTool
import com.example.datapad.tools.SmsTool
import com.example.datapad.tools.SshTool
import com.example.datapad.tools.LevelTool
import com.example.datapad.tools.PlayerTool
import com.example.datapad.tools.PlaylistTool
import com.example.datapad.tools.MagnetTool
import com.example.datapad.tools.SystemTool
import com.example.datapad.tools.GForceTool
import com.example.datapad.tools.GpsTool
import com.example.datapad.tools.HumidityTool
import com.example.datapad.tools.LightTool
import com.example.datapad.tools.PressureTool
import com.example.datapad.tools.RunnerTool
import com.example.datapad.tools.SpectrumTool
import com.example.datapad.tools.WaterfallTool
import com.example.datapad.tools.ZoodaTool
import com.example.datapad.tools.BluetoothTool
import com.example.datapad.tools.KeypadTool
import com.example.datapad.tools.NotepadTool
import com.example.datapad.tools.SensorsTool
import com.example.datapad.tools.SerialTool
import com.example.datapad.tools.WeatherTool
import com.example.datapad.tools.WifiTool
import com.example.datapad.tools.RadioTool
import com.example.datapad.tools.AdsbTool
import com.example.datapad.tools.GeneratorTool
import com.example.datapad.tools.MapTool
import com.example.datapad.tools.SdrDialTool
import com.example.datapad.tools.SdrFftTool
import com.example.datapad.tools.SdrFreqTool
import com.example.datapad.tools.SdrParamsTool
import com.example.datapad.tools.SdrWaterfallTool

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
            icon = ToolIcon.FORECAST,
            // Like the barometer: the forecast is only as good as its unbroken history.
            defaultTriggers = emptySet(),
        ) { ForecastTool(it) },
        ToolType(
            "weather", "WEATHER", PowerClass.TIMER,
            icon = ToolIcon.WEATHER,
            // A fetch every half hour; nothing to do while the device sleeps face down.
            defaultTriggers = ALL_TRIGGERS,
        ) { WeatherTool(it) },
        ToolType(
            "magnet", "MAGNET", PowerClass.TIMER,
            defaultTriggers = ALL_TRIGGERS,
        ) { MagnetTool(it) },
        ToolType(
            "system", "SYSTEM", PowerClass.TIMER,
            defaultTriggers = ALL_TRIGGERS,
        ) { SystemTool(it) },
        ToolType(
            "sensors", "SENSORS", PowerClass.REALTIME,
            icon = ToolIcon.SENSORS,
            defaultTriggers = ALL_TRIGGERS,
        ) { SensorsTool(it) },
        ToolType(
            "wifi", "WI-FI", PowerClass.TIMER,
            defaultTriggers = ALL_TRIGGERS,
        ) { WifiTool(it) },
        ToolType(
            "bluetooth", "BLUETOOTH", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
        ) { BluetoothTool(it) },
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
            "distance", "DISTANCE", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // a tap moves the crosshair
        ) { DistanceTool(it) },
        ToolType("horizon", "HORIZON", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { HorizonTool(it) },
        ToolType("speedo", "SPEEDOMETER", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { SpeedoTool(it) },
        ToolType("altimeter", "ALTIMETER", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { AltimeterTool(it) },
        ToolType("vsi", "VERTICAL SPEED", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { VsiTool(it) },
        ToolType("drift", "DRIFT", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { DriftTool(it) },
        ToolType("heel", "HEEL AND TRIM", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { HeelTool(it) },
        ToolType("turn", "TURN RATE", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { TurnTool(it) },
        ToolType("trip", "TRIP", PowerClass.REALTIME, defaultTriggers = ALL_TRIGGERS) { TripTool(it) },
        ToolType(
            "spectrum", "MIC SPECTRUM", PowerClass.REALTIME,
            icon = ToolIcon.SPECTRUM, haltAsIcon = true,
            defaultTriggers = ALL_TRIGGERS,
        ) { SpectrumTool(it) },
        ToolType(
            "waterfall", "MIC WATERFALL", PowerClass.REALTIME,
            icon = ToolIcon.WATERFALL, haltAsIcon = true,
            defaultTriggers = ALL_TRIGGERS,
        ) { WaterfallTool(it) },
        ToolType(
            "zooda", "ZOODA", PowerClass.REALTIME,
            // Always active: a warning that sleeps with the screen is no warning.
            defaultTriggers = emptySet(),
        ) { ZoodaTool(it) },
        ToolType(
            "flashlight", "FLASHLIGHT", PowerClass.SLEEPY,
            icon = ToolIcon.FLASHLIGHT,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap lights it, two taps are SOS
        ) { FlashlightTool(it) },
        ToolType(
            "worldclock", "WORLD CLOCK", PowerClass.TIMER,
            icon = ToolIcon.WORLDCLOCK,
            defaultTriggers = emptySet(),
        ) { WorldClockTool(it) },
        ToolType(
            "stopwatch", "STOPWATCH", PowerClass.TIMER,
            icon = ToolIcon.STOPWATCH,
            defaultTriggers = emptySet(),
            desktopTaps = false, // buttons: a tap is the tool's
        ) { StopwatchTool(it) },
        ToolType(
            "timer", "TIMER", PowerClass.TIMER,
            icon = ToolIcon.TIMER,
            defaultTriggers = emptySet(),
            desktopTaps = false, // buttons: a tap is the tool's
        ) { TimerTool(it) },
        ToolType(
            "otg", "USB OTG", PowerClass.TIMER,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap on a drive opens the files
        ) { OtgTool(it) },
        ToolType(
            "help", "HELP", PowerClass.SLEEPY,
            icon = ToolIcon.HELP,
            defaultTriggers = emptySet(),
            desktopPower = false, // nothing runs: a tap opens the help
        ) { HelpTool(it) },
        ToolType(
            "notepad", "NOTEPAD", PowerClass.SLEEPY,
            icon = ToolIcon.NOTEPAD,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap is where the cursor goes
        ) { NotepadTool(it) },
        ToolType(
            "keypad", "DTMF KEYPAD", PowerClass.SLEEPY,
            icon = ToolIcon.KEYPAD,
            defaultTriggers = emptySet(),
            desktopTaps = false, // quick taps are key presses
        ) { KeypadTool(it) },
        ToolType(
            "serial", "SERIAL", PowerClass.REALTIME,
            icon = ToolIcon.SERIAL,
            // A terminal must not drop a link because the screen went off.
            defaultTriggers = emptySet(),
            desktopTaps = false,
        ) { SerialTool(it) },
        ToolType(
            "player", "MEDIA PLAYER", PowerClass.REALTIME,
            icon = ToolIcon.PLAYER,
            // Music goes on with the screen off or the device face down.
            defaultTriggers = emptySet(),
            desktopTaps = false, // the transport buttons
        ) { PlayerTool(it) },
        ToolType(
            "playlist", "PLAYLIST", PowerClass.SLEEPY,
            icon = ToolIcon.PLAYLIST,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap picks a track or records
        ) { PlaylistTool(it) },
        ToolType(
            "sdr", "SDR RADIO", PowerClass.REALTIME,
            usesSdr = true,
            // The sound goes on with the screen off; the switch is the user's.
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap is the power switch, or opens the full radio
        ) { RadioTool(it) },
        ToolType(
            "sdrfft", "SDR FFT", PowerClass.REALTIME,
            usesSdr = true,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // a tap tunes
        ) { SdrFftTool(it) },
        ToolType(
            "sdrwf", "SDR WATERFALL", PowerClass.REALTIME,
            usesSdr = true,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false,
        ) { SdrWaterfallTool(it) },
        ToolType(
            "sdrfreq", "SDR FREQUENCY", PowerClass.REALTIME,
            usesSdr = true,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // the digits, SQL and volume
        ) { SdrFreqTool(it) },
        ToolType(
            "sdrset", "SDR SETTINGS", PowerClass.REALTIME,
            usesSdr = true,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false,
        ) { SdrParamsTool(it) },
        ToolType(
            "sdrdial", "RADIO PANEL", PowerClass.REALTIME,
            usesSdr = true,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // the round buttons
        ) { SdrDialTool(it) },
        ToolType(
            "adsb", "ADS-B MAP", PowerClass.REALTIME,
            icon = ToolIcon.ADSB, haltAsIcon = true,
            // Aircraft on a map: it halts with the screen, and the feed with it.
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // drag to pan, tap an aircraft
        ) { AdsbTool(it) },
        ToolType(
            "map", "GPS MAP", PowerClass.REALTIME,
            icon = ToolIcon.GPS, haltAsIcon = true,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // drag to pan, the buttons zoom and follow
        ) { MapTool(it) },
        ToolType(
            "tonegen", "TONE GENERATOR", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // a tap opens the generator
        ) { GeneratorTool(it, sweep = false) },
        ToolType(
            "freqgen", "FREQUENCY GENERATOR", PowerClass.REALTIME,
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // a tap opens the generator
        ) { GeneratorTool(it, sweep = true) },
        ToolType(
            "camera", "CAMERA", PowerClass.REALTIME,
            icon = ToolIcon.CAMERA, haltAsIcon = true,
            // Android closes the camera when the screen goes off, so it halts with it.
            defaultTriggers = ALL_TRIGGERS,
            desktopTaps = false, // the shutter and the lens switch
        ) { CameraTool(it) },
        ToolType(
            "gallery", "GALLERY", PowerClass.SLEEPY,
            icon = ToolIcon.GALLERY,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap opens a picture, a drag scrolls
        ) { GalleryTool(it) },
        ToolType(
            "ssh", "SSH", PowerClass.REALTIME,
            icon = ToolIcon.SSH,
            // A session must not be dropped because the screen went off.
            defaultTriggers = emptySet(),
            desktopTaps = false, // the terminal and its keys
        ) { SshTool(it) },
        ToolType(
            "sms", "SMS", PowerClass.SLEEPY,
            icon = ToolIcon.SMS,
            // A message must not wait for the screen to be on.
            defaultTriggers = emptySet(),
            desktopTaps = false, // conversations, the line to type on, SEND
        ) { SmsTool(it) },
        ToolType(
            "draw", "DRAWING", PowerClass.SLEEPY,
            icon = ToolIcon.DRAWING,
            defaultTriggers = emptySet(),
            desktopTaps = false, // taps and strokes are the pen's
        ) { DrawTool(it) },
        ToolType(
            "files", "FILE BROWSER", PowerClass.SLEEPY,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap opens the browser
        ) { FilesTool(it) },
        ToolType(
            "code", "CODE EDITOR", PowerClass.SLEEPY,
            defaultTriggers = emptySet(),
            desktopTaps = false, // a tap opens the editor
        ) { CodeTool(it) },
        ToolType(
            "runner", "BASIC RUNNER", PowerClass.SLEEPY,
            // A program runs until it is paused or stopped, screen on or off.
            defaultTriggers = emptySet(),
            desktopTaps = false, // taps are the program's
            desktopPower = false,
        ) { RunnerTool(it) },
    )

    fun byId(id: String?): ToolType? = types.firstOrNull { it.id == id }
}
