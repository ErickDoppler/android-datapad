package com.example.datapad.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The paths here are the PC's, so folders are addressed with forward slashes. */
class FileOpsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val File.unix get() = path.replace('\\', '/')

    private fun file(path: String, text: String): File =
        File(tmp.root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun dir(path: String): File = File(tmp.root, path).apply { mkdirs() }

    private fun items(dir: File, vararg names: String) = LocalFs.list(dir.unix).filter { it.name in names }

    private fun ops(fs: FileSys = Slashes(LocalFs)) = FileOps({ fs })

    /** Windows answers canonicalPath with backslashes; Android does not. */
    private open class Slashes(private val inner: FileSys) : FileSys by inner {
        override fun canonical(path: String) = inner.canonical(path).replace('\\', '/')
    }

    @Test
    fun copiesATreeAndLeavesTheSource() {
        file("a/dir/one.txt", "one")
        file("a/dir/sub/two.txt", "twotwo")
        val a = File(tmp.root, "a")
        val b = dir("b")
        val o = ops()
        val r = o.copy(a.unix, items(a, "dir"), b.unix, overwrite = false)
        assertEquals(emptyList<String>(), r.failures)
        assertEquals(2, r.done)
        assertEquals("twotwo", File(b, "dir/sub/two.txt").readText())
        assertTrue(File(a, "dir/sub/two.txt").exists())
        assertEquals(9L, o.progress.doneBytes)
    }

    @Test
    fun existingFilesAreKeptOrReplacedAsAsked() {
        file("a/x.txt", "new")
        val old = file("b/x.txt", "old")
        val a = File(tmp.root, "a")
        val skip = ops().copy(a.unix, items(a, "x.txt"), old.parentFile!!.unix, overwrite = false)
        assertEquals(1, skip.skipped)
        assertEquals("old", old.readText())
        val over = ops().copy(a.unix, items(a, "x.txt"), old.parentFile!!.unix, overwrite = true)
        assertEquals(1, over.done)
        assertEquals("new", old.readText())
        assertEquals(listOf("x.txt"), old.parentFile!!.list()!!.toList())
    }

    @Test
    fun aFailedCopyLeavesTheOldFileAndNoLitter() {
        file("a/x.txt", "new contents")
        val old = file("b/x.txt", "old")
        val a = File(tmp.root, "a")
        val broken = object : Slashes(LocalFs) {
            override fun read(path: String): InputStream = object : InputStream() {
                override fun read(): Int = throw IOException("link lost")
                override fun read(b: ByteArray): Int = throw IOException("link lost")
            }
        }
        val r = ops(broken).move(a.unix, items(a, "x.txt"), old.parentFile!!.unix, overwrite = true)
        assertEquals(listOf("x.txt: LINK LOST"), r.failures)
        assertEquals("old", old.readText())
        assertEquals("new contents", File(a, "x.txt").readText())
        assertEquals(listOf("x.txt"), old.parentFile!!.list()!!.toList())
    }

    @Test
    fun aMoveThatMustCopyDeletesOnlyWhatArrived() {
        file("a/dir/take.txt", "1")
        file("a/dir/stay.txt", "2")
        file("b/dir/stay.txt", "mine")
        val a = File(tmp.root, "a")
        val b = File(tmp.root, "b")
        // The target folder exists, so it is merged file by file.
        val r = ops().move(a.unix, items(a, "dir"), b.unix, overwrite = false)
        assertEquals(1, r.done)
        assertEquals(1, r.skipped)
        assertTrue(File(a, "dir/stay.txt").exists())
        assertFalse(File(a, "dir/take.txt").exists())
        assertEquals("mine", File(b, "dir/stay.txt").readText())
        assertEquals("1", File(b, "dir/take.txt").readText())
    }

    @Test
    fun aMoveToAFreeNameTakesTheWholeFolder() {
        file("a/dir/sub/f.txt", "f")
        val a = File(tmp.root, "a")
        val b = dir("b")
        val r = ops().move(a.unix, items(a, "dir"), b.unix, overwrite = false)
        assertEquals(1, r.done)
        assertFalse(File(a, "dir").exists())
        assertEquals("f", File(b, "dir/sub/f.txt").readText())
    }

    @Test
    fun aFolderCannotGoIntoItselfOrOntoItself() {
        file("a/dir/sub/f.txt", "f")
        val a = File(tmp.root, "a")
        val o = ops()
        assertNotNull(o.refusal(a.unix, items(a, "dir"), a.unix))
        assertNotNull(o.refusal(a.unix, items(a, "dir"), File(a, "dir").unix))
        assertNotNull(o.refusal(a.unix, items(a, "dir"), File(a, "dir/sub").unix))
        val r = o.move(a.unix, items(a, "dir"), File(a, "dir/sub").unix, overwrite = true)
        assertEquals(1, r.failures.size)
        assertEquals("f", File(a, "dir/sub/f.txt").readText())
    }

    @Test
    fun deleteAndSecureDeleteEmptyTheTree() {
        for (secure in listOf(false, true)) {
            file("d$secure/dir/sub/f.txt", "secret")
            file("d$secure/keep.txt", "k")
            val d = File(tmp.root, "d$secure")
            val r = ops().delete(d.unix, items(d, "dir"), secure)
            assertEquals(emptyList<String>(), r.failures)
            assertEquals(1, r.done)
            assertEquals(listOf("keep.txt"), d.list()!!.toList())
        }
    }

    @Test
    fun secureDeleteOverwritesBeforeItRemoves() {
        file("a/f.bin", "A".repeat(100_000))
        val a = File(tmp.root, "a")
        var seen: ByteArray? = null
        val watching = object : Slashes(LocalFs) {
            override fun delete(path: String) {
                seen = File(path).readBytes()
                LocalFs.delete(path)
            }
        }
        ops(watching).delete(a.unix, items(a, "f.bin"), secure = true)
        assertEquals(100_000, seen!!.size)
        // Random bytes: nothing like a run of the letter.
        assertTrue(seen!!.count { it == 'A'.code.toByte() } < 2000)
    }

    @Test
    fun cancellingStopsTheJob() {
        file("a/one.txt", "1")
        val a = File(tmp.root, "a")
        val o = ops()
        o.progress.cancelled = true
        val r = o.delete(a.unix, items(a, "one.txt"), secure = false)
        assertTrue(r.cancelled)
        assertTrue(File(a, "one.txt").exists())
    }

    @Test
    fun saveReplacesTheFile() {
        val f = file("a/x.txt", "old")
        ops().save(f.unix) { it.write("new".toByteArray()) }
        assertArrayEquals("new".toByteArray(), f.readBytes())
        assertEquals(listOf("x.txt"), f.parentFile!!.list()!!.toList())
    }
}
