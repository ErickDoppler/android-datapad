package com.example.datapad.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The lock's PIN or password, kept only as a salted PBKDF2-HMAC-SHA256 hash.
 * The secret itself is never stored, logged or kept after checking. Pure JVM:
 * unit-tested.
 */
data class SecretHash(val kind: Kind, val salt: String, val iterations: Int, val hash: String) {

    enum class Kind(val id: String, val label: String) { PIN("pin", "PIN"), PASSWORD("password", "PASSWORD") }

    /** Constant-time comparison, so timing tells nothing about how much matched. */
    fun matches(secret: CharArray): Boolean =
        MessageDigest.isEqual(derive(secret, Base64.getDecoder().decode(salt), iterations), Base64.getDecoder().decode(hash))

    companion object {
        /** About a quarter of a second on a 2013 phone: slow to guess, quick enough to unlock. */
        const val ITERATIONS = 20_000

        const val PIN_MIN = 4
        const val PIN_MAX = 12
        const val PASSWORD_MIN = 4
        const val PASSWORD_MAX = 64

        fun create(kind: Kind, secret: CharArray, iterations: Int = ITERATIONS): SecretHash {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val enc = Base64.getEncoder()
            return SecretHash(kind, enc.encodeToString(salt), iterations, enc.encodeToString(derive(secret, salt, iterations)))
        }

        /** Null when [secret] is acceptable as a [kind], else what is wrong with it. */
        fun problem(kind: Kind, secret: CharArray): String? = when (kind) {
            Kind.PIN -> when {
                secret.any { it !in '0'..'9' } -> "DIGITS ONLY"
                secret.size < PIN_MIN -> "AT LEAST $PIN_MIN DIGITS"
                secret.size > PIN_MAX -> "AT MOST $PIN_MAX DIGITS"
                else -> null
            }
            Kind.PASSWORD -> when {
                secret.size < PASSWORD_MIN -> "AT LEAST $PASSWORD_MIN CHARACTERS"
                secret.size > PASSWORD_MAX -> "AT MOST $PASSWORD_MAX CHARACTERS"
                else -> null
            }
        }

        private fun derive(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray {
            val spec = PBEKeySpec(secret, salt, iterations, 256)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        /**
         * How long to refuse entry after [fails] wrong tries in a row: nothing
         * for the first four, then 30 s, doubling to at most an hour.
         */
        fun lockoutMs(fails: Int): Long {
            if (fails < FREE_TRIES) return 0
            val doublings = (fails - FREE_TRIES).coerceAtMost(7)
            return (30_000L shl doublings).coerceAtMost(3_600_000L)
        }

        const val FREE_TRIES = 5
    }
}
