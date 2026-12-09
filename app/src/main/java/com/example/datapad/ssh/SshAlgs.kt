package com.example.datapad.ssh

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** A cipher the transport can run: the JCA transformation and its key size. Block size is 16 for all. */
class CipherSpec(val name: String, val transform: String, val keyLen: Int)

/** A MAC: the JCA name and its key and tag size (the same for these). */
class MacSpec(val name: String, val jca: String, val len: Int)

/**
 * What this client offers, in order of preference, and what it takes to check
 * a host's signature. Everything here is the platform's own crypto (JCA), so
 * the app needs no library. The legacy entries (CBC, SHA-1, ssh-rsa,
 * group 14 with SHA-1) are there because the routers and old boxes this is
 * for often offer nothing newer.
 */
object SshAlgs {

    const val KEX_ECDH = "ecdh-sha2-nistp256"
    const val KEX_G14_256 = "diffie-hellman-group14-sha256"
    const val KEX_G14_1 = "diffie-hellman-group14-sha1"

    val KEX = listOf(KEX_ECDH, KEX_G14_256, KEX_G14_1)
    val HOST_KEYS = listOf("ecdsa-sha2-nistp256", "rsa-sha2-512", "rsa-sha2-256", "ssh-rsa")

    val CIPHERS = listOf(
        CipherSpec("aes128-ctr", "AES/CTR/NoPadding", 16),
        CipherSpec("aes256-ctr", "AES/CTR/NoPadding", 32),
        CipherSpec("aes192-ctr", "AES/CTR/NoPadding", 24),
        CipherSpec("aes128-cbc", "AES/CBC/NoPadding", 16),
        CipherSpec("aes256-cbc", "AES/CBC/NoPadding", 32),
    )

    val MACS = listOf(
        MacSpec("hmac-sha2-256", "HmacSHA256", 32),
        MacSpec("hmac-sha2-512", "HmacSHA512", 64),
        MacSpec("hmac-sha1", "HmacSHA1", 20),
    )

    fun cipher(name: String) = CIPHERS.first { it.name == name }
    fun mac(name: String) = MACS.first { it.name == name }

    /** RFC 3526 group 14: the 2048-bit MODP prime, generator 2. Checked against its definition in the tests. */
    val GROUP14_P: BigInteger = BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
            "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
            "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
            "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
            "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
            "3995497CEA956AE515D2261898FA051015728E5A8AACAA68FFFFFFFFFFFFFFFF",
        16,
    )

    fun hashFor(kex: String) = if (kex == KEX_G14_1) "SHA-1" else "SHA-256"

    // ------------------------------------------------------------ elliptic curve

    val P256: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    /** SEC1 uncompressed point (04 || X || Y), 32-byte coordinates. */
    fun encodePoint(x: BigInteger, y: BigInteger): ByteArray {
        val out = ByteArray(65)
        out[0] = 4
        fixed(x, 32).copyInto(out, 1)
        fixed(y, 32).copyInto(out, 33)
        return out
    }

    /** The point on P-256, or an error if it is not one: an invalid point would leak the private key. */
    fun decodePoint(q: ByteArray): ECPoint {
        if (q.size != 65 || q[0].toInt() != 4) throw SshException("BAD ELLIPTIC CURVE POINT FROM SERVER")
        val x = BigInteger(1, q.copyOfRange(1, 33))
        val y = BigInteger(1, q.copyOfRange(33, 65))
        val c = P256.curve
        val p = (c.field as java.security.spec.ECFieldFp).p
        val lhs = y.multiply(y).mod(p)
        val rhs = x.pow(3).add(c.a.multiply(x)).add(c.b).mod(p)
        if (x >= p || y >= p || lhs != rhs) throw SshException("BAD ELLIPTIC CURVE POINT FROM SERVER")
        return ECPoint(x, y)
    }

    private fun fixed(v: BigInteger, n: Int): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == n -> b
            b.size > n -> b.copyOfRange(b.size - n, b.size) // a leading zero sign byte
            else -> ByteArray(n).also { b.copyInto(it, n - b.size) }
        }
    }

    // ------------------------------------------------------------ host keys

    fun fingerprint(blob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))

    fun keyType(blob: ByteArray): String = SshIn(blob).str()

    /**
     * Checks the server's signature over the exchange hash with its host key
     * (RFC 4253 section 8): proof that whoever answered holds the key that
     * we are about to trust or compare with the one we know.
     */
    fun verifyHostSignature(alg: String, keyBlob: ByteArray, data: ByteArray, sigBlob: ByteArray): Boolean {
        return try {
            val sb = SshIn(sigBlob)
            if (sb.str() != alg) return false
            val sig = sb.string()
            val kb = SshIn(keyBlob)
            val type = kb.str()
            when (alg) {
                "ecdsa-sha2-nistp256" -> {
                    if (type != alg || kb.str() != "nistp256") return false
                    val pub = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(decodePoint(kb.string()), P256))
                    val rs = SshIn(sig)
                    val der = derSignature(rs.mpint(), rs.mpint())
                    Signature.getInstance("SHA256withECDSA").run {
                        initVerify(pub)
                        update(data)
                        verify(der)
                    }
                }
                "ssh-rsa", "rsa-sha2-256", "rsa-sha2-512" -> {
                    if (type != "ssh-rsa") return false
                    val e = kb.mpint()
                    val n = kb.mpint()
                    val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
                    val hash = when (alg) { "rsa-sha2-256" -> "SHA256withRSA"; "rsa-sha2-512" -> "SHA512withRSA"; else -> "SHA1withRSA" }
                    Signature.getInstance(hash).run {
                        initVerify(pub)
                        update(data)
                        verify(sig)
                    }
                }
                else -> false
            }
        } catch (e: SshException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** ASN.1 DER SEQUENCE { INTEGER r, INTEGER s }: what the JCA wants for an ECDSA signature. */
    fun derSignature(r: BigInteger, s: BigInteger): ByteArray {
        fun int(v: BigInteger): ByteArray = v.toByteArray().let { byteArrayOf(2, it.size.toByte()) + it }
        val body = int(r) + int(s)
        return if (body.size < 128) byteArrayOf(0x30, body.size.toByte()) + body
        else byteArrayOf(0x30, 0x81.toByte(), body.size.toByte()) + body
    }
}
