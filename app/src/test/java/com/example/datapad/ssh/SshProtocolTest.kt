package com.example.datapad.ssh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SshProtocolTest {

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun mpintsMatchRfc4251() {
        // The examples in RFC 4251 section 5.
        assertArrayEquals(hex("00000000"), SshOut().mpint(BigInteger.ZERO).toByteArray())
        assertArrayEquals(hex("00000008 09a378f9b2e332a7"), SshOut().mpint(BigInteger("9a378f9b2e332a7", 16)).toByteArray())
        assertArrayEquals(hex("00000002 0080"), SshOut().mpint(BigInteger.valueOf(0x80)).toByteArray())
        assertEquals(BigInteger("9a378f9b2e332a7", 16), SshIn(hex("00000008 09a378f9b2e332a7")).mpint())
    }

    @Test
    fun stringsAndNameLists() {
        val b = SshOut().byte(7).bool(true).u32(0xFFFFFFFFL).string("héllo").nameList(listOf("a", "b")).nameList(emptyList()).toByteArray()
        val r = SshIn(b)
        assertEquals(7, r.byte())
        assertTrue(r.bool())
        assertEquals(0xFFFFFFFFL, r.u32())
        assertEquals("héllo", r.str())
        assertEquals(listOf("a", "b"), r.nameList())
        assertEquals(emptyList<String>(), r.nameList())
        assertEquals(0, r.remaining)
    }

    @Test
    fun readingPastTheEndIsAnErrorNotACrash() {
        try {
            SshIn(hex("00000010 41")).string()
            fail()
        } catch (e: SshException) {
            // expected
        }
    }

    // ------------------------------------------------------------ group 14

    /** pi to [bits] fractional bits, by Machin's formula, in fixed point. */
    private fun piFixed(bits: Int): BigInteger {
        val guard = 64
        val one = BigInteger.ONE.shiftLeft(bits + guard)
        fun arctanInv(x: Int): BigInteger {
            val x2 = BigInteger.valueOf(x.toLong() * x)
            var term = one.divide(BigInteger.valueOf(x.toLong()))
            var sum = term
            var n = 1
            while (term.signum() != 0) {
                term = term.divide(x2)
                n += 2
                val t = term.divide(BigInteger.valueOf(n.toLong()))
                sum = if ((n / 2) % 2 == 1) sum.subtract(t) else sum.add(t)
            }
            return sum
        }
        val pi = arctanInv(5).multiply(BigInteger.valueOf(16)).subtract(arctanInv(239).multiply(BigInteger.valueOf(4)))
        return pi.shiftRight(guard)
    }

    @Test
    fun group14PrimeIsTheOneRfc3526Defines() {
        // p = 2^2048 - 2^1984 - 1 + 2^64 * ( floor(2^1918 * pi) + 124476 )
        val two = BigInteger.valueOf(2)
        val expect = two.pow(2048).subtract(two.pow(1984)).subtract(BigInteger.ONE)
            .add(two.pow(64).multiply(piFixed(1918).add(BigInteger.valueOf(124476))))
        assertEquals(expect, SshAlgs.GROUP14_P)
        assertEquals(2048, SshAlgs.GROUP14_P.bitLength())
        assertTrue(SshAlgs.GROUP14_P.isProbablePrime(40))
        assertTrue(SshAlgs.GROUP14_P.subtract(BigInteger.ONE).shiftRight(1).isProbablePrime(40)) // a safe prime
    }

    // ------------------------------------------------------------ curve and signatures

    @Test
    fun pointsRoundTripAndBadOnesAreRefused() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val w = (kp.public as ECPublicKey).w
        val q = SshAlgs.encodePoint(w.affineX, w.affineY)
        assertEquals(65, q.size)
        val back = SshAlgs.decodePoint(q)
        assertEquals(w.affineX, back.affineX)
        assertEquals(w.affineY, back.affineY)
        val bad = q.copyOf().also { it[64] = (it[64] + 1).toByte() } // off the curve
        try {
            SshAlgs.decodePoint(bad)
            fail()
        } catch (e: SshException) {
            // expected
        }
    }

    /** DER SEQUENCE { INTEGER r, INTEGER s } back to the pair. */
    private fun rs(der: ByteArray): Pair<BigInteger, BigInteger> {
        var i = 2
        if (der[1].toInt() and 0x80 != 0) i = 3
        fun int(): BigInteger {
            val n = der[i + 1].toInt() and 0xFF
            val v = BigInteger(der.copyOfRange(i + 2, i + 2 + n))
            i += 2 + n
            return v
        }
        return int() to int()
    }

    @Test
    fun ecdsaHostSignatureVerifies() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val w = (kp.public as ECPublicKey).w
        val blob = SshOut().string("ecdsa-sha2-nistp256").string("nistp256").string(SshAlgs.encodePoint(w.affineX, w.affineY)).toByteArray()
        val data = "exchange hash".toByteArray()
        val der = Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(data); sign() }
        val (r, s) = rs(der)
        val sigBlob = SshOut().string("ecdsa-sha2-nistp256").string(SshOut().mpint(r).mpint(s).toByteArray()).toByteArray()
        assertTrue(SshAlgs.verifyHostSignature("ecdsa-sha2-nistp256", blob, data, sigBlob))
        assertFalse(SshAlgs.verifyHostSignature("ecdsa-sha2-nistp256", blob, "other".toByteArray(), sigBlob))
        // A signature made by another key does not verify against this host key.
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val der2 = Signature.getInstance("SHA256withECDSA").run { initSign(other.private); update(data); sign() }
        val (r2, s2) = rs(der2)
        val sig2 = SshOut().string("ecdsa-sha2-nistp256").string(SshOut().mpint(r2).mpint(s2).toByteArray()).toByteArray()
        assertFalse(SshAlgs.verifyHostSignature("ecdsa-sha2-nistp256", blob, data, sig2))
    }

    @Test
    fun rsaHostSignaturesVerifyForTheOldAndNewNames() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = kp.public as RSAPublicKey
        val blob = SshOut().string("ssh-rsa").mpint(pub.publicExponent).mpint(pub.modulus).toByteArray()
        val data = "exchange hash".toByteArray()
        for ((alg, jca) in listOf("ssh-rsa" to "SHA1withRSA", "rsa-sha2-256" to "SHA256withRSA", "rsa-sha2-512" to "SHA512withRSA")) {
            val sig = Signature.getInstance(jca).run { initSign(kp.private); update(data); sign() }
            val sigBlob = SshOut().string(alg).string(sig).toByteArray()
            assertTrue(alg, SshAlgs.verifyHostSignature(alg, blob, data, sigBlob))
            assertFalse(alg, SshAlgs.verifyHostSignature(alg, blob, "x".toByteArray(), sigBlob))
        }
        // The signature must be named for the algorithm that was negotiated.
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(kp.private); update(data); sign() }
        assertFalse(SshAlgs.verifyHostSignature("ssh-rsa", blob, data, SshOut().string("rsa-sha2-256").string(sig).toByteArray()))
    }

    @Test
    fun fingerprintsLookLikeOpenSsh() {
        val f = SshAlgs.fingerprint(ByteArray(10))
        assertTrue(f.startsWith("SHA256:"))
        assertEquals(7 + 43, f.length) // 32 bytes in unpadded base64
        assertEquals("ssh-rsa", SshAlgs.keyType(SshOut().string("ssh-rsa").toByteArray()))
    }

    // ------------------------------------------------------------ packets

    private fun keyed(cipher: CipherSpec, mac: MacSpec): Pair<SshTransport, ByteArrayOutputStream> {
        val sink = ByteArrayOutputStream()
        val t = SshTransport(ByteArrayInputStream(ByteArray(0)), sink)
        val rnd = SecureRandom(byteArrayOf(1))
        val key = ByteArray(cipher.keyLen).also { rnd.nextBytes(it) }
        val iv = ByteArray(16).also { rnd.nextBytes(it) }
        val mk = ByteArray(mac.len).also { rnd.nextBytes(it) }
        t.enableOut(cipher, key, iv, mac, mk)
        keys = Triple(key, iv, mk)
        return t to sink
    }

    private var keys = Triple(ByteArray(0), ByteArray(0), ByteArray(0))

    @Test
    fun packetsSurviveEveryCipherAndMacWeOffer() {
        for (c in SshAlgs.CIPHERS) for (m in SshAlgs.MACS) {
            val (w, sink) = keyed(c, m)
            val (key, iv, mk) = keys
            val payloads = listOf(byteArrayOf(21), ByteArray(200) { it.toByte() }, ByteArray(15) { 9 }, ByteArray(5000) { (it * 7).toByte() })
            for (p in payloads) w.write(p)
            val r = SshTransport(ByteArrayInputStream(sink.toByteArray()), ByteArrayOutputStream())
            r.enableIn(c, key, iv, m, mk)
            for (p in payloads) assertArrayEquals("${c.name} ${m.name}", p, r.read())
        }
    }

    @Test
    fun aFlippedBitIsCaughtByTheMac() {
        val (w, sink) = keyed(SshAlgs.CIPHERS[0], SshAlgs.MACS[0])
        val (key, iv, mk) = keys
        w.write(ByteArray(100) { 5 })
        val wire = sink.toByteArray()
        wire[30] = (wire[30].toInt() xor 1).toByte()
        val r = SshTransport(ByteArrayInputStream(wire), ByteArrayOutputStream())
        r.enableIn(SshAlgs.CIPHERS[0], key, iv, SshAlgs.MACS[0], mk)
        try {
            r.read()
            fail()
        } catch (e: SshException) {
            assertTrue(e.message!!.contains("MAC"))
        }
    }

    @Test
    fun plainPacketsBeforeKeysAndTheIdentLine() {
        val sink = ByteArrayOutputStream()
        val w = SshTransport(ByteArrayInputStream(ByteArray(0)), sink)
        w.writeIdent("SSH-2.0-test")
        w.write(byteArrayOf(20, 1, 2, 3))
        val wire = sink.toByteArray()
        val ident = "SSH-2.0-test\r\n".toByteArray()
        assertArrayEquals(ident, wire.copyOf(ident.size))
        val r = SshTransport(ByteArrayInputStream("Welcome\r\nSSH-2.0-OpenSSH_9.2\r\n".toByteArray() + wire.copyOfRange(ident.size, wire.size)), ByteArrayOutputStream())
        assertEquals("SSH-2.0-OpenSSH_9.2", r.readIdent())
        assertArrayEquals(byteArrayOf(20, 1, 2, 3), r.read())
        assertEquals(0, (wire.size - ident.size) % 8) // padded to the 8-byte block
    }

    @Test
    fun anSshOneServerIsRefused() {
        val r = SshTransport(ByteArrayInputStream("SSH-1.5-ancient\r\n".toByteArray()), ByteArrayOutputStream())
        try {
            r.readIdent()
            fail()
        } catch (e: SshException) {
            assertTrue(e.message!!.contains("TOO OLD"))
        }
    }
}
