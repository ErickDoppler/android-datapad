package com.example.datapad.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SecurityTest {

    @Test
    fun hashMatchesOnlyTheSecretAndIsSalted() {
        val a = SecretHash.create(SecretHash.Kind.PIN, "4711".toCharArray(), iterations = 1000)
        assertTrue(a.matches("4711".toCharArray()))
        assertFalse(a.matches("4712".toCharArray()))
        assertFalse(a.matches("".toCharArray()))
        // The same PIN twice: different salt, different hash; the PIN appears nowhere.
        val b = SecretHash.create(SecretHash.Kind.PIN, "4711".toCharArray(), iterations = 1000)
        assertNotEquals(a.salt, b.salt)
        assertNotEquals(a.hash, b.hash)
        assertFalse(a.toString().contains("4711"))
    }

    @Test
    fun secretRules() {
        assertNull(SecretHash.problem(SecretHash.Kind.PIN, "1234".toCharArray()))
        assertEquals("DIGITS ONLY", SecretHash.problem(SecretHash.Kind.PIN, "12a4".toCharArray()))
        assertEquals("AT LEAST 4 DIGITS", SecretHash.problem(SecretHash.Kind.PIN, "123".toCharArray()))
        assertEquals("AT MOST 12 DIGITS", SecretHash.problem(SecretHash.Kind.PIN, "1234567890123".toCharArray()))
        assertNull(SecretHash.problem(SecretHash.Kind.PASSWORD, "pa ss".toCharArray()))
        assertEquals("AT LEAST 4 CHARACTERS", SecretHash.problem(SecretHash.Kind.PASSWORD, "abc".toCharArray()))
    }

    @Test
    fun waitGrowsAfterFiveWrongTries() {
        for (f in 0 until 5) assertEquals(0L, SecretHash.lockoutMs(f))
        assertEquals(30_000L, SecretHash.lockoutMs(5))
        assertEquals(60_000L, SecretHash.lockoutMs(6))
        assertEquals(3_600_000L, SecretHash.lockoutMs(100))
    }

    @Test
    fun configRoundTripsAndFallsBack() {
        val c = SecurityConfig(lockOnLeave = false, idleLockMin = 15, zzz = true, zzzVolumePairs = 5, zzzLongPresses = 3, zzzKeyboard = true)
        assertEquals(c, SecurityConfig.parse(c.toJson()))
        assertEquals(SecurityConfig(), SecurityConfig.parse(null))
        assertEquals(SecurityConfig(), SecurityConfig.parse("not json"))
        assertEquals(0, SecurityConfig.parse("""{"zzzVolumePairs":4}""").zzzVolumePairs)
        assertFalse(SecurityConfig(zzz = true).zzzArmed)
        assertFalse(SecurityConfig(zzz = false, zzzKeyboard = true).zzzArmed)
        assertTrue(SecurityConfig(zzz = true, zzzKeyboard = true).zzzArmed)
    }

    @Test
    fun volumeTriggerCountsUpDownPairs() {
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzVolumePairs = 3))
        var now = 1000L
        assertTrue(t.onVolume(true, now) is ZzzTrigger.Result.None)
        val p = t.onVolume(false, now + 100)
        assertEquals("ZZZ: 2 MORE VOLUME UP+DOWN", (p as ZzzTrigger.Result.Progress).text)
        now += 500
        t.onVolume(true, now); t.onVolume(false, now + 100)
        t.onVolume(true, now + 200)
        assertTrue(t.onVolume(false, now + 300) is ZzzTrigger.Result.Fire)
        // Down without up first does not count.
        assertTrue(t.onVolume(false, now + 400) is ZzzTrigger.Result.None)
    }

    @Test
    fun aPauseStartsTheTriggerAgain() {
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzVolumePairs = 3))
        t.onVolume(true, 0); t.onVolume(false, 100)
        t.onVolume(true, 200); t.onVolume(false, 300)
        // Four seconds later: back to the first pair.
        t.onVolume(true, 4300)
        val p = t.onVolume(false, 4400)
        assertEquals("ZZZ: 2 MORE VOLUME UP+DOWN", (p as ZzzTrigger.Result.Progress).text)
    }

    @Test
    fun pressesAndKeyboard() {
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzLongPresses = 3, zzzKeyboard = true))
        assertTrue(t.onLongPress(1500, 0) is ZzzTrigger.Result.None) // too short
        assertTrue(t.onLongPress(2100, 0) is ZzzTrigger.Result.Progress)
        assertTrue(t.onLongPress(2100, 2500) is ZzzTrigger.Result.Progress)
        assertTrue(t.onLongPress(2100, 5000) is ZzzTrigger.Result.Fire)
        // A keyboard step resets the presses, and needs three of its own.
        assertTrue(t.onKeyboardCombo(6000) is ZzzTrigger.Result.Progress)
        assertTrue(t.onKeyboardCombo(6500) is ZzzTrigger.Result.Progress)
        assertTrue(t.onKeyboardCombo(7000) is ZzzTrigger.Result.Fire)
        // With the master switch off nothing counts.
        t.config = t.config.copy(zzz = false)
        assertTrue(t.onKeyboardCombo(8000) is ZzzTrigger.Result.None)
    }

    @Test
    fun theGapBetweenPressesIsFromReleaseToTheNextPress() {
        // Real 2.3 s presses with a second between them: releases 3.3 s apart.
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzLongPresses = 3))
        assertTrue(t.onLongPress(2300, 2300) is ZzzTrigger.Result.Progress)
        assertEquals(
            "ZZZ: 2-SECOND PRESS DETECTED. PRESS FOR 2 SECONDS 1 MORE TIME.",
            (t.onLongPress(2300, 5600) as ZzzTrigger.Result.Progress).text,
        )
        assertTrue(t.onLongPress(2300, 8900) is ZzzTrigger.Result.Fire)
        // Four seconds between letting go and pressing again starts over.
        t.onLongPress(2300, 20_000)
        val p = t.onLongPress(2300, 26_300)
        assertEquals("ZZZ: 2-SECOND PRESS DETECTED. PRESS FOR 2 SECONDS 2 MORE TIMES.", (p as ZzzTrigger.Result.Progress).text)
    }

    @Test
    fun wiperOverwritesAndDeletesEverythingInside() {
        val root = Files.createTempDirectory("zzz").toFile()
        val outside = Files.createTempDirectory("keep").toFile()
        try {
            File(root, "desktop.json").writeText("{\"secret\":1}")
            File(root, "DOCS").mkdirs()
            File(root, "DOCS/note.txt").writeText("x".repeat(100_000))
            File(root, "DOCS/deep/er").mkdirs()
            File(root, "DOCS/deep/er/a.bin").writeBytes(ByteArray(10) { 7 })
            val keep = File(outside, "keep.txt").apply { writeText("keep") }
            assertEquals(3, Wiper.wipeContents(listOf(root)))
            assertTrue(root.exists())
            assertArrayEquals(arrayOf<String>(), root.list())
            assertEquals("keep", keep.readText())
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }
}
