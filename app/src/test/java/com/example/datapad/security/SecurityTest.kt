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
        val c = SecurityConfig(lockOnLeave = false, idleLockMin = 15, zzz = true, zzzVolumePairs = 5, zzzLongPresses = 3, zzzKeys = "A1B2", zzzMods = SecurityConfig.Mods.ALT_SHIFT, zzzFolder = "content://x/tree/primary%3AS")
        assertEquals(c, SecurityConfig.parse(c.toJson()))
        assertEquals(SecurityConfig(), SecurityConfig.parse(null))
        assertEquals(SecurityConfig(), SecurityConfig.parse("not json"))
        assertEquals(0, SecurityConfig.parse("""{"zzzVolumePairs":4}""").zzzVolumePairs)
        assertFalse(SecurityConfig(zzz = true).zzzArmed)
        assertFalse(SecurityConfig(zzz = false, zzzKeys = "ZZZ").zzzArmed)
        assertTrue(SecurityConfig(zzz = true, zzzKeys = "ZZZ").zzzArmed)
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
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzLongPresses = 3, zzzKeys = "ZZZ"))
        assertTrue(t.onLongPress(1500, 0) is ZzzTrigger.Result.None) // too short
        assertTrue(t.onLongPress(2100, 0) is ZzzTrigger.Result.Progress)
        assertTrue(t.onLongPress(2100, 2500) is ZzzTrigger.Result.Progress)
        assertTrue(t.onLongPress(2100, 5000) is ZzzTrigger.Result.Fire)
        // A keyboard step resets the presses, and needs the whole sequence of its own.
        assertTrue(t.onKey('Z', 6000) is ZzzTrigger.Result.Progress)
        assertTrue(t.onKey('Z', 6500) is ZzzTrigger.Result.Progress)
        assertTrue(t.onKey('Z', 7000) is ZzzTrigger.Result.Fire)
        // With the master switch off nothing counts.
        t.config = t.config.copy(zzz = false)
        assertTrue(t.onKey('Z', 8000) is ZzzTrigger.Result.None)
    }

    private fun said(r: ZzzTrigger.Result) = (r as ZzzTrigger.Result.Progress).text

    @Test
    fun aLongSequenceShowsWhatIsLeft() {
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzKeys = "ZZZNOW"))
        assertEquals("ZZZ: PRESS CTRL+ALT+Z+Z+N+O+W", said(t.onKey('Z', 0)))
        assertEquals("ZZZ: PRESS CTRL+ALT+Z+N+O+W", said(t.onKey('Z', 500)))
        assertEquals("ZZZ: PRESS CTRL+ALT+N+O+W", said(t.onKey('Z', 1000)))
        // One Z too many still leaves three behind.
        assertEquals("ZZZ: PRESS CTRL+ALT+N+O+W", said(t.onKey('Z', 1500)))
        t.onKey('N', 2000)
        t.onKey('O', 2500)
        assertTrue(t.onKey('W', 3000) is ZzzTrigger.Result.Fire)
    }

    @Test
    fun aWrongKeyOrAPauseStartsTheSequenceAgain() {
        val t = ZzzTrigger(SecurityConfig(zzz = true, zzzKeys = "ABC", zzzMods = SecurityConfig.Mods.CTRL_SHIFT))
        t.onKey('A', 0)
        t.onKey('B', 100)
        assertTrue(t.onKey('X', 200) is ZzzTrigger.Result.None)
        assertTrue(t.onKey('C', 300) is ZzzTrigger.Result.None)
        // A wrong key that begins the sequence counts as its first.
        t.onKey('A', 400)
        assertEquals("ZZZ: PRESS CTRL+SHIFT+B+C", said(t.onKey('A', 500)))
        t.onKey('B', 600)
        assertTrue(t.onKey('C', 3601) is ZzzTrigger.Result.None)
    }

    @Test
    fun keySequenceRulesAndTheOldSwitch() {
        assertEquals("ZZZ9", SecurityConfig.keys("zzZ9"))
        assertNull(SecurityConfig.keys("ZZ"))
        assertNull(SecurityConfig.keys("ABCDEFGHIJKLM"))
        assertNull(SecurityConfig.keys("AB C"))
        assertNull(SecurityConfig.keys("ЯЯЯ"))
        assertEquals("ZZZ", SecurityConfig.parse("""{"zzzKeyboard":true}""").zzzKeys)
        assertEquals("", SecurityConfig.parse("""{"zzzKeyboard":false}""").zzzKeys)
        assertEquals("", SecurityConfig.parse("""{"zzzKeys":"a b"}""").zzzKeys)
        assertTrue(SecurityConfig.Mods.CTRL_ALT.held(true, true, false))
        assertFalse(SecurityConfig.Mods.CTRL_ALT.held(true, false, true))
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

    /** A folder tree in memory. [stuck] refuses to be deleted, [broken] cannot be listed. */
    private class Node(
        override val isFolder: Boolean,
        val kids: MutableList<Node> = mutableListOf(),
        val stuck: Boolean = false,
        val broken: Boolean = false,
    ) : Entry {
        var parent: Node? = null
        var zeroed = false

        init { kids.forEach { it.parent = this } }

        override fun children(): List<Entry> = if (broken) throw SecurityException("no") else kids.toList()
        override fun overwrite() { zeroed = true }
        override fun delete(): Boolean {
            if (stuck || (isFolder && kids.isNotEmpty())) return false
            parent?.kids?.remove(this)
            return true
        }
    }

    @Test
    fun theChosenFolderIsEmptiedAndKept() {
        val deep = Node(false)
        val top = Node(false)
        val root = Node(true, mutableListOf(top, Node(true, mutableListOf(Node(true, mutableListOf(deep))))))
        assertEquals(TreeWiper.Tally(files = 2), TreeWiper.wipeContents(root))
        assertTrue(root.kids.isEmpty())
        assertTrue(top.zeroed && deep.zeroed)
    }

    @Test
    fun oneStubbornFileDoesNotStopTheRest() {
        val root = Node(true, mutableListOf(Node(false, stuck = true), Node(true, broken = true), Node(false)))
        val t = TreeWiper.wipeContents(root)
        assertEquals(1, t.files)
        // The stuck file, the folder that cannot be listed; the empty-looking folder itself goes.
        assertEquals(2, t.failed)
        assertEquals(1, root.kids.size)
    }

    @Test
    fun folderNames() {
        val base = "content://com.android.externalstorage.documents/tree/"
        assertEquals("Secret/Plans", FolderWipe.name(base + "primary%3ASecret%2FPlans"))
        assertEquals("1A2B-3C4D: Stash", FolderWipe.name(base + "1A2B-3C4D%3AStash"))
        assertEquals("CHOSEN FOLDER", FolderWipe.name("nonsense"))
    }
}
