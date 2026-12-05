package com.example.datapad.sensors

/**
 * One hardware source shared by every area that wants it: the first client
 * opens it, the last one closes it, and it runs at the fastest rate any client
 * asked for. Two spectrum areas get one microphone; two G-meters and the
 * face-down detector get one accelerometer.
 *
 * Clients are called on the source's own thread, synchronously, with an event
 * that may be reused afterwards: copy what you keep, and do no slow work there.
 * Pure Kotlin; the Android side only implements [open], [close] and calls [emit].
 */
abstract class SharedSource<T> {

    private class Client<T>(val periodUs: Int, val fn: (T) -> Unit)

    private val lock = Any()
    @Volatile
    private var clients: List<Client<T>> = emptyList()
    private var openPeriodUs = -1

    val isOpen: Boolean get() = synchronized(lock) { openPeriodUs >= 0 }

    /** The period the source currently runs at, or -1 when closed. For tests and logs. */
    val periodUs: Int get() = synchronized(lock) { openPeriodUs }

    fun acquire(periodUs: Int, fn: (T) -> Unit): AutoCloseable {
        val c = Client(periodUs, fn)
        synchronized(lock) {
            clients = clients + c
            retune()
        }
        return AutoCloseable {
            synchronized(lock) {
                if (c in clients) {
                    clients = clients - c
                    retune()
                }
            }
        }
    }

    private fun retune() {
        val want = clients.minOfOrNull { it.periodUs } ?: -1
        if (want == openPeriodUs) return
        if (openPeriodUs >= 0) close()
        openPeriodUs = -1
        if (want >= 0 && open(want)) openPeriodUs = want
    }

    /** Called by the implementation on its own thread for every reading. */
    protected fun emit(value: T) {
        for (c in clients) c.fn(value)
    }

    /** Start the hardware at [periodUs]. False if it does not exist or refused. */
    protected abstract fun open(periodUs: Int): Boolean

    protected abstract fun close()
}
