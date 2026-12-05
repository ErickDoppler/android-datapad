package com.example.datapad.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.IOException

/**
 * USB-to-serial (USB to TTL) adapters, driven over Android's USB host API with
 * no library: the five chip families nearly every adapter uses.
 *
 *  - CH340 / CH341 (WCH, 1A86): the cheap blue boards.
 *  - CP210x (Silicon Labs, 10C4).
 *  - FT232R / FT-X and kin (FTDI, 0403).
 *  - PL2303 (Prolific, 067B), the older HX family; the newer G types talk
 *    differently and may refuse.
 *  - CDC-ACM: anything that is a standard USB modem (CH9102, Arduino, STM32,
 *    Pico, ESP32-S2/S3 native USB).
 *
 * 8 data bits, no parity, one stop bit, no flow control, DTR and RTS on.
 * The control sequences follow the chips' published behaviour as the
 * widely used open drivers (Linux, usb-serial-for-android) send them.
 */
abstract class UsbSerial(val device: UsbDevice) {

    /** The chip family, for the port list. */
    abstract val kind: String

    protected lateinit var conn: UsbDeviceConnection
    protected lateinit var dataIf: UsbInterface
    protected lateinit var inEp: UsbEndpoint
    protected lateinit var outEp: UsbEndpoint

    /** Claims the interface and sets the line to [baud] 8N1. */
    fun open(c: UsbDeviceConnection, baud: Int) {
        conn = c
        dataIf = pickInterface()
        if (!c.claimInterface(dataIf, true)) throw IOException("cannot claim interface")
        findEndpoints(dataIf)
        init(baud)
    }

    fun close() {
        try { conn.releaseInterface(dataIf) } catch (_: Exception) {}
        try { conn.close() } catch (_: Exception) {}
    }

    /** Reads what has arrived into [buf], waiting up to [timeoutMs]. Returns the count of payload bytes (0 on timeout). */
    open fun read(buf: ByteArray, timeoutMs: Int): Int {
        val n = conn.bulkTransfer(inEp, buf, buf.size, timeoutMs)
        return if (n < 0) 0 else n
    }

    fun write(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val len = minOf(data.size - off, outEp.maxPacketSize.coerceAtLeast(64))
            val chunk = if (off == 0 && len == data.size) data else data.copyOfRange(off, off + len)
            val n = conn.bulkTransfer(outEp, chunk, len, 1000)
            if (n < 0) throw IOException("write failed")
            off += n
        }
    }

    protected open fun pickInterface(): UsbInterface = device.getInterface(0)

    protected abstract fun init(baud: Int)

    private fun findEndpoints(i: UsbInterface) {
        var bin: UsbEndpoint? = null
        var bout: UsbEndpoint? = null
        for (k in 0 until i.endpointCount) {
            val e = i.getEndpoint(k)
            if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (e.direction == UsbConstants.USB_DIR_IN) bin = bin ?: e else bout = bout ?: e
        }
        inEp = bin ?: throw IOException("no bulk in")
        outEp = bout ?: throw IOException("no bulk out")
    }

    protected fun ctrlOut(type: Int, req: Int, value: Int, index: Int, data: ByteArray? = null) {
        val n = conn.controlTransfer(type, req, value, index, data, data?.size ?: 0, TIMEOUT)
        if (n < 0) throw IOException(String.format("control %02X/%02X failed", type, req))
    }

    protected fun ctrlIn(type: Int, req: Int, value: Int, index: Int, len: Int): ByteArray {
        val b = ByteArray(len)
        val n = conn.controlTransfer(type, req, value, index, b, len, TIMEOUT)
        if (n < 0) throw IOException(String.format("control %02X/%02X failed", type, req))
        return b
    }

    companion object {
        const val TIMEOUT = 1000

        /** The driver for [d], or null if it is not a serial adapter we know. */
        fun probe(d: UsbDevice): UsbSerial? = when (d.vendorId) {
            0x1A86 -> if (d.productId == 0x7523 || d.productId == 0x5523 || d.productId == 0x7522) Ch34x(d) else Cdc(d).takeIf { Cdc.looksCdc(d) }
            0x10C4 -> Cp210x(d)
            0x0403 -> Ftdi(d)
            0x067B -> Pl2303(d)
            else -> if (Cdc.looksCdc(d)) Cdc(d) else null
        }

        /** 115200 -> its 8N1 line-coding block (CDC and PL2303 share it). */
        fun lineCoding(baud: Int) = byteArrayOf(
            (baud and 0xFF).toByte(), (baud shr 8 and 0xFF).toByte(), (baud shr 16 and 0xFF).toByte(), (baud shr 24 and 0xFF).toByte(),
            0, // 1 stop bit
            0, // no parity
            8, // data bits
        )

        /**
         * The CH34x divisor registers for [baud]: (value for 0x1312, value for 0x0F2C).
         * The base clock is divided by 8^k; the factor is a 16-bit count down from 0x10000.
         */
        fun ch34xDivisor(baud: Int): Pair<Int, Int> {
            var factor: Long
            var divisor: Long
            if (baud == 921600) {
                divisor = 7
                factor = 0xF300
            } else {
                factor = 1532620800L / baud
                divisor = 3
                while (factor > 0xFFF0 && divisor > 0) {
                    factor = factor shr 3
                    divisor--
                }
                if (factor > 0xFFF0) throw IOException("baud $baud unsupported")
                factor = 0x10000 - factor
            }
            divisor = divisor or 0x80 // or the CH341A holds bytes until its buffer fills
            return ((factor and 0xFF00) or divisor).toInt() to (factor and 0xFF).toInt()
        }

        /**
         * The FTDI (FT232R / FT-X class) baud value and index for [baud]: a
         * 14-bit divisor of 3 MHz with a 1/8-step fraction spread over two
         * bits of the value and one of the index.
         */
        fun ftdiDivisor(baud: Int): Pair<Int, Int> {
            val div: Int
            val sub: Int
            when {
                baud >= 2_500_000 -> { div = 0; sub = 0 }
                baud >= 1_750_000 -> { div = 1; sub = 0 }
                else -> {
                    var d = (24_000_000 shl 1) / baud
                    d = (d + 1) shr 1
                    sub = d and 7
                    div = d shr 3
                    if (div > 0x3FFF) throw IOException("baud $baud too slow")
                }
            }
            var value = div
            var index = 0
            when (sub) {
                0 -> Unit
                4 -> value = value or 0x4000
                2 -> value = value or 0x8000
                1 -> value = value or 0xC000
                3 -> index = 1
                5 -> { value = value or 0x4000; index = 1 }
                6 -> { value = value or 0x8000; index = 1 }
                7 -> { value = value or 0xC000; index = 1 }
            }
            return value to index
        }
    }
}

private const val VENDOR_OUT = 0x40
private const val VENDOR_IN = 0xC0
private const val CLASS_IF_OUT = 0x21

class Ch34x(d: UsbDevice) : UsbSerial(d) {
    override val kind = "CH340"

    override fun init(baud: Int) {
        ctrlIn(VENDOR_IN, 0x5F, 0, 0, 2) // version
        ctrlOut(VENDOR_OUT, 0xA1, 0, 0) // serial init
        setBaud(baud)
        ctrlIn(VENDOR_IN, 0x95, 0x2518, 0, 2)
        ctrlOut(VENDOR_OUT, 0x9A, 0x2518, 0xC3) // LCR: enable RX, TX, 8 bits
        ctrlIn(VENDOR_IN, 0x95, 0x0706, 0, 2)
        ctrlOut(VENDOR_OUT, 0xA1, 0x501F, 0xD90A)
        setBaud(baud)
        ctrlOut(VENDOR_OUT, 0xA4, 0x60.inv() and 0xFFFF, 0) // DTR + RTS on (active low)
    }

    private fun setBaud(baud: Int) {
        val (a, b) = ch34xDivisor(baud)
        ctrlOut(VENDOR_OUT, 0x9A, 0x1312, a)
        ctrlOut(VENDOR_OUT, 0x9A, 0x0F2C, b)
    }
}

class Cp210x(d: UsbDevice) : UsbSerial(d) {
    override val kind = "CP210X"

    override fun init(baud: Int) {
        val i = dataIf.id
        val t = 0x41 // vendor, interface
        ctrlOut(t, 0x00, 0x0001, i) // IFC_ENABLE
        ctrlOut(t, 0x1E, 0, i, byteArrayOf( // SET_BAUDRATE, little-endian
            (baud and 0xFF).toByte(), (baud shr 8 and 0xFF).toByte(), (baud shr 16 and 0xFF).toByte(), (baud shr 24 and 0xFF).toByte(),
        ))
        ctrlOut(t, 0x03, 0x0800, i) // SET_LINE_CTL: 8 bits, no parity, 1 stop
        ctrlOut(t, 0x07, 0x0303, i) // SET_MHS: DTR + RTS on
    }
}

class Ftdi(d: UsbDevice) : UsbSerial(d) {
    override val kind = "FTDI"
    private var packet = 64
    private var raw = ByteArray(0)

    override fun init(baud: Int) {
        packet = inEp.maxPacketSize.coerceAtLeast(64)
        val port = dataIf.id + 1
        ctrlOut(VENDOR_OUT, 0, 0, port) // reset
        ctrlOut(VENDOR_OUT, 1, 0x0303, port) // DTR + RTS on
        ctrlOut(VENDOR_OUT, 2, 0, port) // no flow control
        ctrlOut(VENDOR_OUT, 4, 0x0008, port) // 8N1
        val (value, index) = ftdiDivisor(baud)
        // Multi-port chips take the port in the index's low byte.
        val idx = if (device.getInterfaceCount() > 1) (index shl 8) or port else index
        ctrlOut(VENDOR_OUT, 3, value, idx)
        ctrlOut(VENDOR_OUT, 9, 1, port) // latency timer 1 ms: answers arrive at once
    }

    /** Every packet starts with two modem-status bytes: strip them. */
    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        if (raw.size < buf.size + packet) raw = ByteArray(buf.size + packet)
        val n = conn.bulkTransfer(inEp, raw, buf.size, timeoutMs)
        if (n <= 2) return 0
        var out = 0
        var p = 0
        while (p < n) {
            val end = minOf(p + packet, n)
            val len = end - p - 2
            if (len > 0) {
                System.arraycopy(raw, p + 2, buf, out, len)
                out += len
            }
            p = end
        }
        return out
    }
}

class Pl2303(d: UsbDevice) : UsbSerial(d) {
    override val kind = "PL2303"

    override fun init(baud: Int) {
        // The vendor handshake every PL2303 driver sends, HX flavour.
        fun vin(v: Int, i: Int) = ctrlIn(VENDOR_IN, 0x01, v, i, 1)
        fun vout(v: Int, i: Int) = ctrlOut(VENDOR_OUT, 0x01, v, i)
        vin(0x8484, 0); vout(0x0404, 0); vin(0x8484, 0); vin(0x8383, 0)
        vin(0x8484, 0); vout(0x0404, 1); vin(0x8484, 0); vin(0x8383, 0)
        vout(0, 1); vout(1, 0); vout(2, 0x44)
        ctrlOut(CLASS_IF_OUT, 0x20, 0, 0, lineCoding(baud)) // SET_LINE_CODING
        ctrlOut(CLASS_IF_OUT, 0x22, 0x0003, 0) // SET_CONTROL_LINE_STATE: DTR + RTS
    }
}

class Cdc(d: UsbDevice) : UsbSerial(d) {
    override val kind = "CDC-ACM"
    private var controlIf = 0

    /** The data interface (class 10); the control one (class 2) is remembered for line coding. */
    override fun pickInterface(): UsbInterface {
        var data: UsbInterface? = null
        for (k in 0 until device.interfaceCount) {
            val i = device.getInterface(k)
            if (i.interfaceClass == UsbConstants.USB_CLASS_COMM) controlIf = i.id
            if (i.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA && data == null) data = i
        }
        // Single-interface devices keep everything on interface 0.
        return data ?: device.getInterface(0)
    }

    override fun init(baud: Int) {
        // Some devices stall these; the data still flows, so failures are not fatal.
        try { ctrlOut(CLASS_IF_OUT, 0x20, 0, controlIf, lineCoding(baud)) } catch (_: IOException) {}
        try { ctrlOut(CLASS_IF_OUT, 0x22, 0x0003, controlIf) } catch (_: IOException) {}
    }

    companion object {
        fun looksCdc(d: UsbDevice): Boolean {
            if (d.deviceClass == UsbConstants.USB_CLASS_COMM) return true
            for (k in 0 until d.interfaceCount) {
                if (d.getInterface(k).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) return true
            }
            return false
        }
    }
}
