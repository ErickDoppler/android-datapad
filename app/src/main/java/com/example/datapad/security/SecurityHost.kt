package com.example.datapad.security

/**
 * What SETTINGS > SECURITY and the menu's LOCK NOW ask of DesktopActivity,
 * which owns the lock screen and the ZZZ confirm screen.
 */
interface SecurityHost {
    val store: SecurityStore

    /** Set a new PIN or password; asks for the current one first if there is one. */
    fun setSecret(kind: SecretHash.Kind)

    /** Take the lock off, after the current secret. */
    fun removeSecret()

    /** Ask for the ZZZ key sequence of the user's own choosing. */
    fun setZzzKeys()

    /** Open Android's folder picker for the folder ZZZ is to erase. */
    fun chooseZzzFolder()

    fun removeZzzFolder()

    fun lockNow()

    /** Straight to the ZZZ confirm screen. */
    fun runZzz()
}
