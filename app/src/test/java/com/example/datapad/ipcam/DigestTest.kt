package com.example.datapad.ipcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DigestTest {
    private val challenge = "Digest realm=\"testrealm@host.com\", qop=\"auth,auth-int\", " +
        "nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""

    @Test
    fun theExampleOfRfc2617() {
        val d = Digest.parse(challenge)!!
        val h = d.build("Mufasa", "Circle Of Life", "GET", "/dir/index.html", "0a4f113b", "00000001")
        assertTrue(h, "response=\"6629fae49393a05397450978507c4ef1\"" in h)
        assertTrue(h, "nc=00000001" in h && "cnonce=\"0a4f113b\"" in h && "qop=auth" in h)
    }

    @Test
    fun basicAndOtherAlgorithmsAreNotDigest() {
        assertNull(Digest.parse("Basic realm=\"x\""))
        assertNull(Digest.parse("Digest realm=\"x\", nonce=\"n\", algorithm=SHA-256"))
    }

    @Test
    fun theCounterRises() {
        val d = Digest.parse(challenge)!!
        assertTrue("nc=00000001" in d.header("u", "p", "GET", "/", "c"))
        assertTrue("nc=00000002" in d.header("u", "p", "GET", "/", "c"))
    }

    @Test
    fun aCameraIsKeptAsJsonWithoutItsPassword() {
        val c = IpCamera("GATE", "192.168.1.64", 8080, "admin", 2)
        assertEquals("/ISAPI/Streaming/channels/201/picture", c.path)
        val back = IpCamera.listFrom(IpCamera.listToJson(listOf(c)))
        assertEquals(listOf(c), back)
        assertTrue("password" !in c.toJson().toString())
    }
}
