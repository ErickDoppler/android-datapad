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

    /** Whether the datapad can save its documents into the folder ZZZ erases. */
    fun documentsThere(): Boolean

    fun lockNow()

    fun shadowNow()

    /** Takes the place to watch from where the GPS says the device is now. */
    fun setPlaceHere()

    /** Ask Android for what a lock condition needs: the microphone or the location. */
    fun askFor(permission: String)

    /** Straight to the ZZZ confirm screen. */
    fun runZzz()
}
