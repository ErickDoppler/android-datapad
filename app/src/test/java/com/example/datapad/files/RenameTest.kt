package com.example.datapad.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RenameTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val dir get() = tmp.root.path.replace('\\', '/')

    private fun names() = tmp.root.list()!!.sorted()

    @Test fun renames() {
        File(tmp.root, "a.txt").writeText("one")
        FileOps.rename(LocalFs, dir, "a.txt", "b.txt")
        assertEquals(listOf("b.txt"), names())
    }

    @Test fun neverWritesOverAnother() {
        File(tmp.root, "a.txt").writeText("one")
        File(tmp.root, "b.txt").writeText("two")
        assertThrows(IOException::class.java) { FileOps.rename(LocalFs, dir, "a.txt", "b.txt") }
        assertEquals("one", File(tmp.root, "a.txt").readText())
        assertEquals("two", File(tmp.root, "b.txt").readText())
    }

    @Test fun changesCaseAlone() {
        File(tmp.root, "readme").writeText("x")
        FileOps.rename(LocalFs, dir, "readme", "README")
        assertEquals(listOf("README"), names())
    }

    @Test fun namesThatCannotBe() {
        assertNotNull(Paths.badName("", false))
        assertNotNull(Paths.badName("..", false))
        assertNotNull(Paths.badName("a/b", false))
        assertNull(Paths.badName("a:b?", false))
        assertNotNull(Paths.badName("a:b?", true))
        assertNull(Paths.badName("report 1.txt", true))
    }
}
