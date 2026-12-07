package com.example.datapad.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class TextFileTest {

    private fun roundTrip(bytes: ByteArray, encoding: Encoding = Encoding.UTF8) {
        val f = TextFile.of(bytes, encoding)
        assertArrayEquals(bytes, f.encode(f.text))
    }

    @Test
    fun savingUnchangedTextChangesNoByte() {
        for (s in listOf("10 PRINT \"HI\"\n20 GOTO 10\n", "windows\r\nlines\r\n", "﻿marked\r\n", "mixed\r\nends\n", "no end", "Привет 😀")) {
            roundTrip(s.toByteArray(Charsets.UTF_8))
        }
        assertEquals("a\nb", TextFile.of("a\r\nb".toByteArray(), Encoding.UTF8).text)
        // Any bytes at all, broken UTF-8 and undefined table entries included.
        val broken = intArrayOf(0xD0, 0xC0, 0xAF, 0xED, 0xA0, 0x80, 0xE2)
        val all = ByteArray(256) { it.toByte() } + ByteArray(broken.size) { broken[it].toByte() }
        for (e in Encoding.entries) roundTrip(all, e)
    }

    @Test
    fun theTablesMatchTheJdks() {
        val names = mapOf(
            Encoding.CP866 to "IBM866", Encoding.CP1251 to "windows-1251", Encoding.KOI8R to "KOI8-R",
            Encoding.KOI8U to "KOI8-U", Encoding.ISO5 to "ISO-8859-5", Encoding.MAC to "x-MacCyrillic",
        )
        for ((e, name) in names) {
            for (i in 0..255) {
                val one = byteArrayOf(i.toByte())
                val jdk = String(one, Charset.forName(name))
                if (jdk != "�") assertEquals("$name $i", jdk, e.decode(one))
            }
        }
    }

    @Test
    fun theEncodingIsGuessed() {
        val text = "Съешь же ещё этих мягких французских булок, да выпей чаю. Ошибка соединения с сервером."
        for (e in listOf(Encoding.UTF8, Encoding.CP1251, Encoding.CP866, Encoding.KOI8R, Encoding.ISO5)) {
            assertEquals(e, Encoding.guess(e.encode(text)))
        }
        assertEquals(Encoding.UTF8, Encoding.guess("plain ascii".toByteArray()))
        // A sample cut through a character is still UTF-8.
        assertEquals(Encoding.UTF8, Encoding.guess(text.toByteArray().copyOf(11)))
    }

    @Test
    fun unknownCharactersAreRefusedNotReplaced() {
        try {
            Encoding.CP866.encode("price €5")
            assertTrue(false)
        } catch (e: CannotEncode) {
            assertEquals("€", e.characters)
        }
        assertTrue(TextFile.binary(byteArrayOf(1, 0, 2)))
        assertFalse(TextFile.binary("text".toByteArray()))
    }

    @Test
    fun aByteOffsetIsFoundInTheText() {
        val bytes = "﻿дом\r\nкот".toByteArray()
        val f = TextFile.of(bytes, Encoding.UTF8)
        assertEquals(4, f.charAt(bytes, bytes.size - "кот".toByteArray().size))
        assertEquals(0, f.charAt(bytes, 3))
    }
}
