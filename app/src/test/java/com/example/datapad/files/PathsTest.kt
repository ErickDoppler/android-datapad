package com.example.datapad.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PathsTest {

    @Test
    fun typedLocationsAreTidied() {
        assertEquals("\\\\server\\docs", Paths.normalise("\\\\server\\docs\\"))
        assertEquals("\\\\10.243.1.22\\docs", Paths.normalise(" \\\\10.243.1.22\\docs "))
        assertEquals("\\\\nas\\media\\films", Paths.normalise("smb://nas/media/films/"))
        assertEquals("\\\\nas\\media", Paths.normalise("//nas/media"))
        assertEquals("/storage/emulated/0", Paths.normalise("/storage//emulated/0/Download/.."))
        // A server alone is the list of its shares.
        assertEquals("\\\\server", Paths.normalise("\\\\server\\"))
        assertNull(Paths.normalise("\\\\"))
        assertNull(Paths.normalise("\\\\server\\docs\\..\\.."))
        assertNull(Paths.normalise("docs"))
        assertNull(Paths.normalise(""))
    }

    @Test
    fun upFromTheTopIsThePlaces() {
        assertEquals("\\\\s\\d\\a", Paths.parent("\\\\s\\d\\a\\b"))
        assertEquals("\\\\s", Paths.parent("\\\\s\\d"))
        assertEquals(Paths.PLACES, Paths.parent("\\\\s"))
        assertEquals(true, Paths.isServer("\\\\s"))
        assertEquals(false, Paths.isServer("\\\\s\\d"))
        assertEquals("/a", Paths.parent("/a/b"))
        assertEquals("/", Paths.parent("/a"))
        assertEquals(Paths.PLACES, Paths.parent("/"))
        // Above the top of a drive are the places, not the system's folders.
        val tops = listOf("/storage/emulated/0", "/storage/AB12-CD34")
        assertEquals(Paths.PLACES, Paths.up("/storage/AB12-CD34", tops))
        assertEquals("/storage/AB12-CD34", Paths.up("/storage/AB12-CD34/DOCS", tops))
        assertEquals(Triple("s", "d", "a\\b"), Paths.netParts("\\\\s\\d\\a\\b"))
    }

    @Test
    fun theHeaderShowsTheLastTwoLevels() {
        assertEquals(".../Download/maps", Paths.label("/storage/emulated/0/Download/maps"))
        assertEquals("\\\\server\\docs", Paths.label("\\\\server\\docs"))
        assertEquals("...\\2026\\june", Paths.label("\\\\server\\docs\\2026\\june"))
        assertEquals("PLACES", Paths.label(Paths.PLACES))
    }

    @Test
    fun sizesAreShort() {
        assertEquals("0", Paths.shortSize(0))
        assertEquals("999", Paths.shortSize(999))
        assertEquals("1.2K", Paths.shortSize(1230))
        assertEquals("1K", Paths.shortSize(1024))
        assertEquals("29M", Paths.shortSize(29L * 1024 * 1024))
        assertEquals("3.4G", Paths.shortSize(3_650_000_000L))
        assertEquals("1M", Paths.shortSize(1024L * 1024 - 1))
    }

    @Test
    fun sortingKeepsFoldersFirst() {
        val items = listOf(
            FileItem("b.txt", false, 5), FileItem("A.zip", false, 50), FileItem("zdir", true),
            FileItem("c.bas", false, 1), FileItem("adir", true),
        )
        fun names(k: SortKey, r: Boolean = false) = sortItems(items, k, r).map { it.name }
        assertEquals(listOf("adir", "zdir", "A.zip", "b.txt", "c.bas"), names(SortKey.NAME))
        assertEquals(listOf("adir", "zdir", "c.bas", "b.txt", "A.zip"), names(SortKey.EXT))
        assertEquals(listOf("adir", "zdir", "A.zip", "b.txt", "c.bas"), names(SortKey.SIZE))
        assertEquals(listOf("zdir", "adir", "c.bas", "b.txt", "A.zip"), names(SortKey.NAME, true))
        assertEquals(FileKind.BASIC, FileKind.of("GAME.BAS"))
        assertEquals(FileKind.OTHER, FileKind.of(".profile"))
    }
}
