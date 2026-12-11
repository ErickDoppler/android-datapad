package com.example.datapad.saver

import com.example.datapad.saver.SaverGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SaverGateTest {

    @Test fun pluggedAndIdleShowsTheSaver() =
        assertEquals(Decision.SHOW, SaverGate.decide(plugged = true, radioOn = false, mapRunning = false, instrumentRunning = false))

    @Test fun onBatteryTheScreenGoesBlank() =
        assertEquals(Decision.BLANK, SaverGate.decide(plugged = false, radioOn = false, mapRunning = false, instrumentRunning = false))

    @Test fun aRadioMapOrInstrumentInUseHoldsItOff() {
        for (plugged in listOf(true, false)) {
            assertEquals(Decision.LATER, SaverGate.decide(plugged, true, false, false))
            assertEquals(Decision.LATER, SaverGate.decide(plugged, false, true, false))
            assertEquals(Decision.LATER, SaverGate.decide(plugged, false, false, true))
        }
    }

    @Test fun theToolSetsNameRealTools() {
        val ids = com.example.datapad.tool.ToolRegistry.types.map { it.id }.toSet()
        assertTrue(ids.containsAll(SaverGate.MAPS))
        assertTrue(ids.containsAll(SaverGate.INSTRUMENTS))
    }
}
