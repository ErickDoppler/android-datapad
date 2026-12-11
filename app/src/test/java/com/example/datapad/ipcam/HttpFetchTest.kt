package com.example.datapad.ipcam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpFetchTest {
    private fun parse(s: String) = HttpFetch.read(s.toByteArray(Charsets.ISO_8859_1).inputStream())

    @Test
    fun aBodyOfTheGivenLength() {
        val r = parse("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: 5\r\n\r\nhello-extra")
        assertEquals(200, r.status)
        assertArrayEquals("hello".toByteArray(), r.body)
    }

    @Test
    fun aChunkedBody() {
        val r = parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2\r\nde\r\n0\r\n\r\n")
        assertArrayEquals("abcde".toByteArray(), r.body)
    }

    @Test
    fun aChallengeCarriesItsHeader() {
        val r = parse("HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"x\", nonce=\"n\"\r\nContent-Length: 0\r\n\r\n")
        assertEquals(401, r.status)
        assertEquals("Digest realm=\"x\", nonce=\"n\"", r.headers["www-authenticate"])
    }

    @Test(expected = java.io.IOException::class)
    fun notHttpIsRefused() {
        parse("SSH-2.0-OpenSSH\r\n\r\n")
    }
}
