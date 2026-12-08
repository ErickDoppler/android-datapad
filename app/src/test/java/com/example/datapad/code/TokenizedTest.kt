package com.example.datapad.code

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TokenizedTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun refused(block: () -> Unit): String {
        try {
            block()
        } catch (e: BadProgram) {
            return e.message!!
        }
        fail("accepted")
        return ""
    }

    /** A tape block's bytes, its check byte included, cancel out. */
    private fun sum(block: ByteArray): Int = block.fold(0) { a, b -> a xor (b.toInt() and 0xFF) }

    private fun prg(listing: String) = Tokenized.PRG.encode(listing, null, "a.prg")
    private fun tap(listing: String) = Tokenized.TAP.encode(listing, null, "game.tap")

    @Test
    fun commodoreBytesAreTheMachines() {
        // 10 PRINT"HI"  at $0801: link $080B, line 10, token $99.
        val expected = bytes(0x01, 0x08, 0x0B, 0x08, 0x0A, 0x00, 0x99, 0x22, 0x48, 0x49, 0x22, 0x00, 0x00, 0x00)
        assertArrayEquals(expected, prg("10 PRINT\"HI\"\n"))
        assertArrayEquals(expected, prg("10 print\"hi\""))
        assertArrayEquals(expected, prg("10 ?\"HI\""))
        assertEquals("10 PRINT\"HI\"\n", Tokenized.PRG.decode(expected))
    }

    @Test
    fun commodoreListingComesBack() {
        val listing = "10 PRINT\"{CLR}{\$C1} FOR\"\n20 FORI=1TO10:POKE53280,I:NEXT\n" +
            "30 REM PRINT THIS\n40 DATA FOR,TO:GOTO 20\n50 IFA>=2THENA\$=CHR\$(34)\n"
        assertEquals(listing, Tokenized.PRG.decode(prg(listing)))
        // Words in a REM or DATA stay letters.
        assertTrue(prg("30 REM PRINT").none { it == 0x99.toByte() })
    }

    @Test
    fun commodoreRefusesWhatItWouldSpoil() {
        assertTrue(refused { prg("PRINT 1") }.contains("NO LINE NUMBER"))
        assertTrue(refused { prg("20 END\n10 END") }.contains("MUST RISE"))
        assertTrue(refused { prg("10 PRINT\"~\"") }.contains("NO CHARACTER"))
        val withCode = prg("10 SYS2061") + bytes(0xA9, 0x00, 0x60)
        assertEquals("10 SYS2061\n", Tokenized.PRG.decode(withCode))
        assertTrue(refused { Tokenized.PRG.encode("10 SYS2061", withCode, "a.prg") }.contains("MACHINE CODE"))
        assertTrue(refused { Tokenized.PRG.decode(bytes(0x00, 0xC0, 0xA9, 0x00, 0x60)) }.contains("NOT A BASIC"))
    }

    @Test
    fun spectrumNumbersAreStoredTwice() {
        val file = tap("10 PRINT 5\n")
        // Header block, then flag, line 10, length 9, PRINT, "5", the hidden five bytes, enter.
        val data = bytes(0xFF, 0, 10, 9, 0, 0xF5, 0x35, 0x0E, 0, 0, 5, 0, 0, 0x0D)
        assertArrayEquals(data, file.copyOfRange(23, 23 + data.size))
        assertEquals(19, file[0].toInt())
        assertEquals("game      ", String(file, 4, 10))
        assertEquals(0, sum(file.copyOfRange(2, 21)))
        assertEquals(0, sum(file.copyOfRange(23, file.size)))
    }

    @Test
    fun spectrumFloatingPoint() {
        fun five(v: Double) = Spectrum.number(v)
        assertArrayEquals(bytes(0x80, 0, 0, 0, 0), five(0.5))
        assertArrayEquals(bytes(0x7D, 0x4C, 0xCC, 0xCC, 0xCD), five(0.1))
        assertArrayEquals(bytes(0, 0xFF, 0xFF, 0xFF, 0), five(-1.0))
        assertArrayEquals(bytes(0x91, 0x00, 0x00, 0x00, 0x00), five(65536.0))
    }

    @Test
    fun spectrumListingComesBack() {
        val listing = "10 REM  two spaces TO keep\n20 FOR i=1 TO 10: PRINT AT i,0;\"GO TO\";i*.5: NEXT i\n" +
            "30 IF a1<=2 THEN GO SUB 100\n40 DEF FN s(x,y)=x+y: PRINT FN s(1,2)\n50 POKE 23692,BIN 101\n100 RETURN\n"
        val file = tap(listing)
        assertEquals(listing, Tokenized.TAP.decode(file))
        // And the same bytes again from its own listing.
        assertArrayEquals(file, Tokenized.TAP.encode(Tokenized.TAP.decode(file), file, "game.tap"))
        assertEquals(Tokenized.TAP.decode(tap("10 goto 10")), "10 GO TO 10\n")
    }

    @Test
    fun theRestOfTheTapeIsKept() {
        // A screen block on either side of the program.
        val extra = bytes(4, 0, 0xFF, 1, 2, 0xFC)
        val tape = extra + tap("10 CLS") + extra
        val saved = Tokenized.TAP.encode("10 CLS\n20 STOP", tape, "game.tap")
        assertArrayEquals(extra, saved.copyOfRange(0, extra.size))
        assertArrayEquals(extra, saved.copyOfRange(saved.size - extra.size, saved.size))
        assertEquals("10 CLS\n20 STOP\n", Tokenized.TAP.decode(saved))
        assertTrue(refused { Tokenized.TAP.encode("10 CLS", extra, "x.tap") }.contains("NO BASIC"))
    }

    @Test
    fun otherTapesAreNamed() {
        assertTrue(refused { Tokenized.TAP.decode("C64-TAPE-RAW\u0001".toByteArray()) }.contains("RECORDING"))
        assertTrue(refused { Tokenized.TAP.decode(ByteArray(0)) }.contains("NO BASIC"))
    }

    @Test
    fun damagedFilesOnlyEverRefuse() {
        val random = java.util.Random(7)
        val good = listOf(Tokenized.PRG to prg("10 PRINT 1\n20 GOTO 10"), Tokenized.TAP to tap("10 PRINT 1\n20 GO TO 10"))
        repeat(3000) {
            val (format, file) = good[it % 2]
            val bad = file.copyOf(1 + random.nextInt(file.size))
            repeat(1 + random.nextInt(4)) { bad[random.nextInt(bad.size)] = random.nextInt(256).toByte() }
            try {
                format.decode(bad)
            } catch (_: BadProgram) {
            }
        }
    }
}
