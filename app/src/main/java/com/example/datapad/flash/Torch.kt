package com.example.datapad.flash

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper

/**
 * The phone's LED, through the camera service. No permission is needed to light it. It goes dark by itself
 * when something else opens that camera, which [onLost] reports. Main thread to create and close; [set] from any.
 */
class Torch(context: Context, private val onLost: () -> Unit) {

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val id: String? = try {
        manager?.cameraIdList?.firstOrNull {
            val c = manager.getCameraCharacteristics(it)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    } catch (_: Exception) { null }

    /** False on a device with no flash. */
    val available: Boolean get() = id != null

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == id) onLost()
        }
    }
    private var watching = false

    fun watch() {
        if (watching || manager == null || id == null) return
        manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
        watching = true
    }

    fun close() {
        if (watching) manager?.unregisterTorchCallback(callback)
        watching = false
    }

    /** Lights or darkens the LED; false when the camera service refused (the camera is busy). */
    fun set(on: Boolean): Boolean {
        val m = manager ?: return false
        val i = id ?: return false
        return try {
            m.setTorchMode(i, on)
            true
        } catch (_: CameraAccessException) { false } catch (_: IllegalArgumentException) { false }
    }
}
