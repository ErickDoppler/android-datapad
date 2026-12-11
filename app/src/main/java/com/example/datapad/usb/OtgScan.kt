package com.example.datapad.usb

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File

/** A removable drive that is mounted: a flash drive or an SD card. */
class OtgDrive(val label: String, val path: String, val totalBytes: Long, val freeBytes: Long)

/** What a USB device is, by its interfaces. */
enum class OtgKind(val label: String) {
    STORAGE("STORAGE"), VIDEO("VIDEO CAMERA"), HUB("HUB"), INPUT("KEYBOARD / MOUSE"), AUDIO("AUDIO"), OTHER("DEVICE");
}

class OtgDevice(val name: String, val kind: OtgKind, val vid: Int, val pid: Int)

/** Everything plugged into the phone's USB port, and the drives mounted from it. Reads only; asks for no permission. */
object OtgScan {

    fun drives(context: Context): List<OtgDrive> {
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return emptyList()
        val out = ArrayList<OtgDrive>()
        for (v in sm.storageVolumes) {
            if (!v.isRemovable || v.state != android.os.Environment.MEDIA_MOUNTED) continue
            val dir = directory(v) ?: continue
            val stat = try { StatFs(dir.path) } catch (_: Exception) { null }
            out += OtgDrive(
                v.getDescription(context) ?: dir.name, dir.path,
                stat?.totalBytes ?: 0L, stat?.availableBytes ?: 0L,
            )
        }
        return out
    }

    private fun directory(v: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) return v.directory
        return try {
            File(StorageVolume::class.java.getMethod("getPath").invoke(v) as String)
        } catch (_: Exception) { null }
    }

    fun devices(context: Context): List<OtgDevice> {
        val um = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        return um.deviceList.values.map { OtgDevice(nameOf(it), kindOf(it), it.vendorId, it.productId) }
    }

    private fun nameOf(d: UsbDevice): String {
        val p = if (Build.VERSION.SDK_INT >= 21) d.productName else null
        val m = if (Build.VERSION.SDK_INT >= 21) d.manufacturerName else null
        return listOfNotNull(m, p).joinToString(" ").ifBlank { String.format(java.util.Locale.US, "USB %04X:%04X", d.vendorId, d.productId) }
    }

    fun kindOf(d: UsbDevice): OtgKind {
        val classes = HashSet<Int>()
        classes += d.deviceClass
        for (i in 0 until d.interfaceCount) classes += d.getInterface(i).interfaceClass
        return when {
            UsbConstants.USB_CLASS_MASS_STORAGE in classes -> OtgKind.STORAGE
            UsbConstants.USB_CLASS_VIDEO in classes -> OtgKind.VIDEO
            UsbConstants.USB_CLASS_HUB in classes -> OtgKind.HUB
            UsbConstants.USB_CLASS_HID in classes -> OtgKind.INPUT
            UsbConstants.USB_CLASS_AUDIO in classes -> OtgKind.AUDIO
            else -> OtgKind.OTHER
        }
    }

    /** True when the camera service itself offers an external camera, which the camera tool can open after SCAN CAMERAS. */
    fun systemSeesExternalCamera(context: Context): Boolean {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        return try {
            cm.cameraIdList.any { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL }
        } catch (_: Exception) { false }
    }

    /** "14.9 GB". */
    fun size(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var u = 0
        while (v >= 1000 && u < units.size - 1) { v /= 1000; u++ }
        return String.format(java.util.Locale.US, if (u == 0) "%.0f %s" else "%.1f %s", v, units[u])
    }
}
