package com.example.datapad.sms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsModelTest {

    @Test
    fun theSameNumberWrittenTwoWaysIsOneCorrespondent() {
        assertEquals(SmsModel.keyOf("+380501234567"), SmsModel.keyOf("0501234567"))
        assertEquals(SmsModel.keyOf("050 123 45 67"), SmsModel.keyOf("+38 (050) 123-45-67"))
        assertTrue(SmsModel.keyOf("+380501234567") != SmsModel.keyOf("+380501234568"))
    }

    @Test
    fun aNamedSenderIsItsOwnKeyInCapitals() {
        assertEquals("MYBANK", SmsModel.keyOf("MyBank"))
        assertEquals("MYBANK", SmsModel.keyOf("mybank"))
        assertEquals("112", SmsModel.keyOf("112")) // a short code
    }

    @Test
    fun conversationsAreGroupedAndTheNewestComesFirst() {
        val msgs = listOf(
            Msg("0501234567", "a", 100, 1),
            Msg("MyBank", "ad", 400, 1),
            Msg("+380501234567", "b", 200, 2),
            Msg("0671111111", "x", 300, 1),
            Msg("0501234567", "c", 250, 1),
        )
        val c = SmsModel.conversations(msgs)
        assertEquals(listOf("MyBank", "0671111111", "+380501234567"), c.map { it.address })
        val first = c.last()
        assertEquals(listOf("a", "b", "c"), first.messages.map { it.body }) // oldest first within one
        assertEquals("c", first.last.body)
    }

    @Test
    fun numbersAreTidiedAndNamesRefused() {
        assertEquals("+380501234567", SmsModel.cleanNumber(" +38 (050) 123-45-67 "))
        assertEquals("0501234567", SmsModel.cleanNumber("050.123.45.67"))
        assertEquals("112", SmsModel.cleanNumber("112"))
        assertNull(SmsModel.cleanNumber(""))
        assertNull(SmsModel.cleanNumber("12"))
        assertNull(SmsModel.cleanNumber("MyBank"))
        assertNull(SmsModel.cleanNumber("+"))
        assertNull(SmsModel.cleanNumber("5+0501234567"))
        assertNull(SmsModel.cleanNumber("1234567890123456")) // 16 digits
    }

    private val ten: (String) -> Float = { it.length * 10f }

    @Test
    fun wordsWrapAtTheWidthAndLongWordsAreCut() {
        assertEquals(listOf("hello", "world"), SmsModel.wrap("hello world", 55f, ten))
        assertEquals(listOf("hello world"), SmsModel.wrap("hello world", 110f, ten))
        assertEquals(listOf("abcde", "fghij", "k"), SmsModel.wrap("abcdefghijk", 50f, ten))
        assertEquals(listOf("one", "", "two"), SmsModel.wrap("one\n\ntwo", 100f, ten))
        assertEquals(listOf(""), SmsModel.wrap("", 100f, ten))
    }

    @Test
    fun longTextsGoOutInSeveralParts() {
        assertEquals(1, SmsModel.partsFor(0))
        assertEquals(1, SmsModel.partsFor(160))
        assertEquals(2, SmsModel.partsFor(161))
        assertEquals(2, SmsModel.partsFor(306))
        assertEquals(3, SmsModel.partsFor(307))
    }
}
