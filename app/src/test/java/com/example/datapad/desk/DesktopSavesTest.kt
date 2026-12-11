package com.example.datapad.desk

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class DesktopSavesTest {

    @Test
    fun aNameIsTheDesktopAndTheDate() {
        val dir = File.createTempFile("saves", "").apply { delete(); mkdirs() }
        val s = DesktopSaves(dir)
        val day = 1_797_000_000_000L // 2026-12-11 UTC
        val n = s.nameFor("Launchpad", day)
        assertEquals(true, Regex("Launchpad-\\d\\d-\\d\\d-26").matches(n))
    }

    @Test
    fun theDateIsNotStackedOnTheDate() {
        assertEquals("Launchpad", DesktopSaves.stripDate("Launchpad-11-12-26"))
        assertEquals("Launchpad", DesktopSaves.stripDate("Launchpad-11-12-26-3"))
        assertEquals("My desk", DesktopSaves.stripDate("My desk"))
    }

    @Test
    fun readyMadeNamesAreShownInTitleCase() {
        assertEquals("Hacker Tools", DesktopSaves.title("HACKER TOOLS"))
        assertEquals("Hiking | Aviation", DesktopSaves.title("HIKING | AVIATION"))
    }
}
