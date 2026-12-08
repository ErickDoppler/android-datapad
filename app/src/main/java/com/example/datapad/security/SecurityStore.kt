package com.example.datapad.security

import android.content.Context
import android.content.SharedPreferences

/**
 * The lock and ZZZ settings and the secret's hash, in their own preferences
 * file ("security"), apart from the desktop. Main thread.
 */
class SecurityStore(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private val listeners = ArrayList<() -> Unit>()

    var config: SecurityConfig = SecurityConfig.parse(sp.getString(KEY_CONFIG, null))
        set(value) {
            if (value == field) return
            field = value
            sp.edit().putString(KEY_CONFIG, value.toJson()).apply()
            changed()
        }

    /** The PIN or password, as a hash; null = no lock. */
    var secret: SecretHash? = readSecret()
        private set

    fun setSecret(s: SecretHash?) {
        secret = s
        val e = sp.edit()
        if (s == null) {
            e.remove(KEY_KIND).remove(KEY_SALT).remove(KEY_ITER).remove(KEY_HASH)
        } else {
            e.putString(KEY_KIND, s.kind.id).putString(KEY_SALT, s.salt)
                .putInt(KEY_ITER, s.iterations).putString(KEY_HASH, s.hash)
        }
        e.putInt(KEY_FAILS, 0).putLong(KEY_UNTIL, 0).commit() // the lock must survive a crash right after
        changed()
    }

    /** Shadow mode is on; kept so that a restart does not show the desktop. */
    var shadowed: Boolean
        get() = sp.getBoolean(KEY_SHADOWED, false)
        set(value) { sp.edit().putBoolean(KEY_SHADOWED, value).commit() }

    /** Wrong tries in a row, kept across restarts so a restart does not reset the wait. */
    val fails: Int get() = sp.getInt(KEY_FAILS, 0)

    /** Wall-clock time before which no try is accepted. */
    val lockedOutUntil: Long get() = sp.getLong(KEY_UNTIL, 0)

    /**
     * Checks [attempt] against the secret and clears it from memory. True on a
     * match. A miss counts towards the wait; a match clears it.
     */
    fun check(attempt: CharArray, now: Long): Boolean {
        val s = secret ?: return true
        if (now < lockedOutUntil) { attempt.fill(' '); return false }
        val ok = s.matches(attempt)
        attempt.fill(' ')
        if (ok) {
            sp.edit().putInt(KEY_FAILS, 0).putLong(KEY_UNTIL, 0).apply()
        } else {
            val f = fails + 1
            sp.edit().putInt(KEY_FAILS, f).putLong(KEY_UNTIL, now + SecretHash.lockoutMs(f)).commit()
        }
        return ok
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    private fun readSecret(): SecretHash? {
        val kind = SecretHash.Kind.values().firstOrNull { it.id == sp.getString(KEY_KIND, null) } ?: return null
        val salt = sp.getString(KEY_SALT, null) ?: return null
        val hash = sp.getString(KEY_HASH, null) ?: return null
        return SecretHash(kind, salt, sp.getInt(KEY_ITER, SecretHash.ITERATIONS), hash)
    }

    companion object {
        const val NAME = "security"
        private const val KEY_CONFIG = "config"
        private const val KEY_SHADOWED = "shadowed"
        private const val KEY_KIND = "kind"
        private const val KEY_SALT = "salt"
        private const val KEY_ITER = "iterations"
        private const val KEY_HASH = "hash"
        private const val KEY_FAILS = "fails"
        private const val KEY_UNTIL = "locked_out_until"
    }
}
