package com.example.datapad

import com.example.datapad.bus.Bus
import com.example.datapad.desk.Power
import com.example.datapad.desk.Trigger
import com.example.datapad.power.FaceDownDetector
import com.example.datapad.sensors.SharedSource
import com.example.datapad.tool.PowerPolicy
import com.example.datapad.tool.Run
import com.example.datapad.tool.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerPolicyTest {
    private val all = Trigger.values().toSet()

    @Test
    fun theUserComesFirst() {
        assertEquals(ToolState.HALTED, PowerPolicy.effective(Power.HALT, all, emptySet()))
        assertEquals(ToolState.STOPPED, PowerPolicy.effective(Power.STOP, all, all))
    }

    @Test
    fun anEnabledActiveTriggerHolds() {
        assertEquals(ToolState(Run.HALTED, Trigger.SCREEN_OFF),
            PowerPolicy.effective(Power.RUN, all, setOf(Trigger.SCREEN_OFF)))
    }

    @Test
    fun aDisabledTriggerDoesNot() {
        // The dictaphone keeps running with the screen off.
        val dictaphone = setOf(Trigger.BATTERY_LOW)
        assertEquals(ToolState.RUNNING,
            PowerPolicy.effective(Power.RUN, dictaphone, setOf(Trigger.SCREEN_OFF, Trigger.FACE_DOWN)))
        // Zooda: nothing ever holds it.
        assertEquals(ToolState.RUNNING, PowerPolicy.effective(Power.RUN, emptySet(), all))
    }

    @Test
    fun powerCutIsAnEventNotAHold() {
        assertEquals(ToolState.RUNNING,
            PowerPolicy.effective(Power.RUN, setOf(Trigger.POWER_CUT), setOf(Trigger.POWER_CUT)))
    }

    @Test
    fun batteryLowIsNamedFirst() {
        assertEquals(Trigger.BATTERY_LOW, PowerPolicy.effective(Power.RUN, all, all).heldBy)
    }
}

class BusTest {
    private val queue = ArrayList<Runnable>()
    private val bus = Bus { queue += it }
    private fun drain() { while (queue.isNotEmpty()) queue.removeAt(0).run() }

    @Test
    fun valuesAreKeptAndDeliveredThroughPost() {
        val got = ArrayList<String>()
        bus.subscribe(3, "level") { a, n, v -> got += "$a.$n=$v" }
        bus.publish(3, "level", 87)
        assertTrue("delivered only via post", got.isEmpty())
        drain()
        assertEquals(listOf("3.level=87"), got)
        assertEquals(87, bus.value(3, "level"))
    }

    @Test
    fun unchangedValuesAreNotRedelivered() {
        var n = 0
        bus.subscribe(null, null) { _, _, _ -> n++ }
        bus.publish(1, "g", 1.0f); bus.publish(1, "g", 1.0f); bus.publish(1, "g", 1.5f)
        drain()
        assertEquals(2, n)
    }

    @Test
    fun filtersAndUnsubscribe() {
        val got = ArrayList<String>()
        val s = bus.subscribe(2, null) { a, n, _ -> got += "$a.$n" }
        bus.publish(1, "x", 1); bus.publish(2, "y", 1)
        drain()
        assertEquals(listOf("2.y"), got)
        s.close()
        bus.publish(2, "z", 1)
        drain()
        assertEquals(listOf("2.y"), got)
    }

    @Test
    fun commandsReachTheAreaTool() {
        val got = ArrayList<String>()
        assertFalse(bus.command(5, "play"))
        val h = bus.handle(5) { name, args -> got += "$name ${args["file"]}" }
        assertTrue(bus.command(5, "play", mapOf("file" to "a.mod")))
        drain()
        assertEquals(listOf("play a.mod"), got)
        h.close()
        assertFalse(bus.command(5, "play"))
    }

    @Test
    fun clearAreaForgetsItsValues() {
        bus.publish(4, "a", 1); bus.publish(40, "a", 2)
        bus.clearArea(4)
        assertNull(bus.value(4, "a"))
        assertEquals(2, bus.value(40, "a"))
    }
}

class SharedSourceTest {
    private class Fake : SharedSource<Int>() {
        val log = ArrayList<String>()
        override fun open(periodUs: Int): Boolean { log += "open $periodUs"; return true }
        override fun close() { log += "close" }
        fun send(v: Int) = emit(v)
    }

    @Test
    fun firstOpensLastClosesFastestWins() {
        val s = Fake()
        val a = ArrayList<Int>(); val b = ArrayList<Int>()
        val ha = s.acquire(200_000) { a += it }
        val hb = s.acquire(20_000) { b += it }
        s.send(7)
        assertEquals(listOf(7), a); assertEquals(listOf(7), b)
        assertEquals(20_000, s.periodUs)
        hb.close()
        assertEquals(200_000, s.periodUs) // slows back down when the fast client leaves
        ha.close()
        assertFalse(s.isOpen)
        assertEquals(listOf("open 200000", "close", "open 20000", "close", "open 200000", "close"), s.log)
        ha.close() // twice is harmless
    }
}

class FaceDownDetectorTest {
    private val g = FaceDownDetector.G

    @Test
    fun holdsAfterSettlingAndReleasesOnPickup() {
        val d = FaceDownDetector(settleMs = 2000)
        assertFalse(d.feed(0, 0f, 0f, -g))
        assertFalse(d.feed(1900, 0.1f, 0f, -g))
        assertTrue(d.feed(2000, 0f, 0.1f, -g))
        assertTrue(d.held)
        assertTrue(d.feed(2100, 0f, 0f, g)) // turned over
        assertFalse(d.held)
    }

    @Test
    fun faceUpNeverHolds() {
        val d = FaceDownDetector()
        for (t in 0L..10_000L step 100) d.feed(t, 0f, 0f, g)
        assertFalse(d.held)
    }

    @Test
    fun aSmallKnockKeepsAnExistingHold() {
        val d = FaceDownDetector(settleMs = 1000)
        d.feed(0, 0f, 0f, -g); d.feed(1000, 0f, 0f, -g)
        assertTrue(d.held)
        d.feed(1100, 0f, 0f, -(g + 1.0f)) // knock: between still and release
        assertTrue(d.held)
        d.feed(1200, 0f, 0f, -(g + 3f)) // lifted
        assertFalse(d.held)
    }
}
