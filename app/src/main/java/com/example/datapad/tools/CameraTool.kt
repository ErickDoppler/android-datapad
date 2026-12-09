package com.example.datapad.tools

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.datapad.camera.CameraMath
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A viewfinder and shutter. The picture comes from a camera of the device (BACK or
 * FRONT) through the system camera API, is turned upright for the screen as it is
 * now, and is fitted into the area; the round button takes a full-size JPEG into
 * the Camera folder of the datapad's storage, where the file browser shows it.
 *
 * The camera is open only while the tool runs, and Android closes it the moment
 * the desktop leaves the screen: the tool then says so and waits for the next
 * GO. Without a camera, or the permission, it says that and shows nothing made
 * up. The permission is asked only from the menu (ALLOW CAMERA).
 *
 * Accepts the commands "shoot" and "flip". Publishes: photo (the path of the last one).
 */
class CameraTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val manager: CameraManager? = ctx.app.getSystemService(CameraManager::class.java)

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewReader: ImageReader? = null
    private var stillReader: ImageReader? = null

    /** Which lens: 0 back, 1 front (the next one in the list when a device has more). */
    private var lens = 0
    private var sensorOrientation = 90
    private var front = false
    private var generation = 0

    @Volatile private var status: String? = "WAITING"
    private val frameLock = Any()
    private var frame: Bitmap? = null
    private var pixels = IntArray(0)
    private var lastFrameAt = 0L
    private var frameTurn = 0 // degrees, as of the last frame

    private var note: String? = null
    private var noteUntil = 0L
    private var shutter: RectF? = null
    private var flip: RectF? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()

    init {
        try {
            lens = JSONObject(ctx.config).optInt("lens", 0).coerceAtLeast(0)
        } catch (_: Exception) {
        }
        status = check()
    }

    private fun hasCamera() = manager != null && try { manager.cameraIdList.isNotEmpty() } catch (_: Exception) { false }

    private fun permitted() =
        ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Why nothing can be shown, or null when a camera can be opened. */
    private fun check(): String? = when {
        !ctx.app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) || !hasCamera() -> "NO CAMERA"
        !permitted() -> "NO PERMISSION - MENU: ALLOW CAMERA"
        else -> null
    }

    // ------------------------------------------------------------ opening and closing

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) open() else close("WAITING")
    }

    private fun ids(): List<String> = try {
        manager?.cameraIdList?.toList().orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    private fun open() {
        if (device != null) return
        val problem = check()
        if (problem != null) {
            status = problem
            ctx.redraw(0)
            return
        }
        val mgr = manager ?: return
        val list = ids()
        if (list.isEmpty()) {
            status = "NO CAMERA"
            return
        }
        lens %= list.size
        // Back cameras first, so lens 0 is the one people mean.
        val sorted = list.sortedBy { id ->
            val facing = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) 0 else 1
        }
        val id = sorted[lens % sorted.size]
        val ch = mgr.getCameraCharacteristics(id)
        front = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map == null) {
            status = "CAMERA GIVES NO PICTURE"
            return
        }
        val yuv = map.getOutputSizes(ImageFormat.YUV_420_888)?.map { it.width to it.height }.orEmpty()
        val jpg = map.getOutputSizes(ImageFormat.JPEG)?.map { it.width to it.height }.orEmpty()
        val prev = CameraMath.pickPreview(yuv, PREVIEW_WIDTH, 4f / 3)
        if (prev == null) {
            status = "CAMERA GIVES NO PICTURE"
            return
        }
        val still = CameraMath.pickStill(jpg, prev.first.toFloat() / prev.second, MAX_STILL_PIXELS)

        val gen = ++generation
        val t = HandlerThread("datapad-camera").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        status = "OPENING"
        try {
            val pr = ImageReader.newInstance(prev.first, prev.second, ImageFormat.YUV_420_888, 2)
            pr.setOnImageAvailableListener({ r -> onPreview(r, gen) }, h)
            previewReader = pr
            if (still != null) {
                val sr = ImageReader.newInstance(still.first, still.second, ImageFormat.JPEG, 2)
                sr.setOnImageAvailableListener({ r -> onStill(r) }, h)
                stillReader = sr
            }
            @Suppress("MissingPermission")
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) { camera.close(); return }
                    device = camera
                    startSession(camera, gen)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (gen == generation) fail(gen, "CAMERA TAKEN - GO AGAIN")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (gen == generation) fail(gen, "CAMERA ERROR $error")
                }
            }, h)
        } catch (e: SecurityException) {
            status = "NO PERMISSION - MENU: ALLOW CAMERA"
            close(status)
        } catch (e: Exception) {
            Log.w(TAG, "open failed", e)
            close("CAMERA UNAVAILABLE")
        }
        ctx.redraw(0)
    }

    private fun startSession(camera: CameraDevice, gen: Int) {
        val pr = previewReader ?: return
        val targets = listOfNotNull(pr.surface, stillReader?.surface)
        try {
            @Suppress("DEPRECATION")
            camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (gen != generation) { s.close(); return }
                    session = s
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(pr.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        s.setRepeatingRequest(req.build(), null, handler)
                    } catch (e: Exception) {
                        Log.w(TAG, "preview failed", e)
                        fail(gen, "CAMERA ERROR")
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) = fail(gen, "CAMERA WOULD NOT START")
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "session failed", e)
            fail(gen, "CAMERA ERROR")
        }
    }

    private fun fail(gen: Int, why: String) {
        main.post {
            if (gen == generation) close(why)
        }
    }

    private fun close(why: String?) {
        generation++
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        try { previewReader?.close() } catch (_: Exception) {}
        try { stillReader?.close() } catch (_: Exception) {}
        session = null
        device = null
        previewReader = null
        stillReader = null
        thread?.quitSafely()
        thread = null
        handler = null
        synchronized(frameLock) { frame = null }
        status = why ?: check() ?: "WAITING"
        ctx.redraw(0)
    }

    // ------------------------------------------------------------ pictures

    /** Camera thread: a frame for the viewfinder, at most about 15 a second. */
    private fun onPreview(reader: ImageReader, gen: Int) {
        val img = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (gen != generation || now - lastFrameAt < FRAME_GAP_MS) return
            lastFrameAt = now
            val w = img.width
            val h = img.height
            val planes = img.planes
            if (pixels.size != w * h) pixels = IntArray(w * h)
            CameraMath.yuvToArgb(
                planes[0].buffer, planes[0].rowStride,
                planes[1].buffer, planes[2].buffer, planes[1].rowStride, planes[1].pixelStride,
                w, h, pixels,
            )
            synchronized(frameLock) {
                var f = frame
                if (f == null || f.width != w || f.height != h) {
                    f = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    frame = f
                }
                f!!.setPixels(pixels, 0, w, 0, 0, w, h)
                frameTurn = CameraMath.rotationFor(sensorOrientation, CameraMath.degrees(DisplayRotation.rotation), front)
            }
            if (status != null) status = null
            ctx.redraw(33)
        } catch (e: Exception) {
            Log.w(TAG, "frame lost", e)
        } finally {
            img.close()
        }
    }

    private fun shoot() {
        val cam = device
        val s = session
        val sr = stillReader
        if (cam == null || s == null || sr == null || status != null) return say("NO PICTURE TO TAKE")
        try {
            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(sr.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.JPEG_ORIENTATION, CameraMath.rotationFor(sensorOrientation, CameraMath.degrees(DisplayRotation.rotation), front))
                set(CaptureRequest.JPEG_QUALITY, 92.toByte())
            }
            s.capture(req.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureBufferLost(session: CameraCaptureSession, request: CaptureRequest, target: android.view.Surface, frameNumber: Long) {
                    Log.w(TAG, "capture buffer lost")
                    main.post { say("COULD NOT TAKE A PICTURE") }
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                    Log.w(TAG, "capture failed, reason ${failure.reason}")
                    main.post { say("COULD NOT TAKE A PICTURE") }
                }
            }, handler)
            say("...")
        } catch (e: Exception) {
            Log.w(TAG, "capture failed", e)
            say("COULD NOT TAKE A PICTURE")
        }
    }

    /** Camera thread: a still arrived; write it out. */
    private fun onStill(reader: ImageReader) {
        // Every picture waiting, not only the newest: two shots can arrive together.
        while (true) {
            val img = try { reader.acquireNextImage() } catch (e: Exception) { Log.w(TAG, "still not acquired", e); null } ?: return
            try {
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                val dir = File(ctx.app.getExternalFilesDir(null) ?: ctx.app.filesDir, "Camera")
                dir.mkdirs()
                val stamp = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                var f = File(dir, "$stamp.jpg")
                var n = 1
                while (f.exists()) f = File(dir, "${stamp}_${n++}.jpg")
                FileOutputStream(f).use { it.write(bytes) }
                main.post {
                    ctx.publish("photo", f.path)
                    say("SAVED ${f.name}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                main.post { say("COULD NOT SAVE") }
            } finally {
                img.close()
            }
        }
    }

    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + 3000
        ctx.redraw(0)
        main.postDelayed({ ctx.redraw(0) }, 3100)
    }

    private fun switchLens() {
        val n = ids().size
        if (n < 2) return say("ONLY ONE CAMERA")
        lens = (lens + 1) % n
        ctx.saveConfig(JSONObject().put("lens", lens).toString())
        if (state.run == Run.RUNNING) {
            close("OPENING")
            open()
        }
    }

    // ------------------------------------------------------------ the tool

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        when {
            shutter?.contains(x, y) == true -> shoot()
            flip?.contains(x, y) == true -> switchLens()
        }
        return false
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (hasCamera() && !permitted()) add("allow" to "ALLOW CAMERA")
        add("shoot" to "TAKE PHOTO")
        if (ids().size > 1) add("flip" to "CAMERA: ${if (front) "FRONT" else "BACK"}")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> if (!ctx.askPermissions(Manifest.permission.CAMERA)) status = "OPEN THE DESKTOP TO ALLOW"
            "shoot" -> shoot()
            "flip" -> switchLens()
        }
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "shoot" -> shoot()
            "flip" -> switchLens()
        }
    }

    override fun onPermissionsChanged() {
        if (state.run == Run.RUNNING && device == null && permitted()) open() else status = if (device == null) check() ?: "WAITING" else status
        ctx.redraw(0)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        shutter = null
        flip = null
        val why = status
        var shown = false
        synchronized(frameLock) {
            val f = frame
            if (f != null && why == null) {
                val turn = frameTurn
                val quarter = turn % 180 != 0
                val iw = if (quarter) f.height else f.width
                val ih = if (quarter) f.width else f.height
                val k = minOf(r.width() / iw, r.height() / ih)
                matrix.reset()
                matrix.postTranslate(-f.width / 2f, -f.height / 2f)
                matrix.postRotate(turn.toFloat())
                if (front) matrix.postScale(-1f, 1f)
                matrix.postScale(k, k)
                matrix.postTranslate(r.centerX(), r.centerY())
                c.save()
                c.clipRect(r)
                c.drawBitmap(f, matrix, null)
                c.restore()
                shown = true
            }
        }
        if (!shown) {
            val t = why ?: "WAITING"
            val tw = s.dim.measureText(t)
            c.drawText(t, r.centerX() - tw / 2, r.centerY(), s.dim)
            c.drawText("CAMERA", r.left + pad, r.top + pad - s.dim.ascent(), s.dim)
        }
        // The round shutter, and the lens switch when there is a second camera.
        val rad = minOf(r.width(), r.height()) * 0.07f
        if (rad >= 12f && shown) {
            val cx = r.centerX()
            val cy = r.bottom - pad - rad
            paint.style = Paint.Style.STROKE
            paint.color = Color.WHITE
            paint.strokeWidth = rad * 0.12f
            c.drawCircle(cx, cy, rad, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            paint.alpha = 200
            c.drawCircle(cx, cy, rad * 0.78f, paint)
            paint.alpha = 255
            shutter = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
            if (ids().size > 1) {
                val label = "FLIP"
                val tw = s.text.measureText(label)
                val fl = RectF(r.left + pad, r.bottom - pad - rad * 1.2f, r.left + pad * 3 + tw, r.bottom - pad)
                paint.color = Color.BLACK
                paint.alpha = 150
                c.drawRect(fl, paint)
                paint.alpha = 255
                c.drawRect(fl, s.line)
                c.drawText(label, fl.centerX() - tw / 2, fl.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
                flip = fl
            }
        }
        val n = note
        if (n != null && SystemClock.uptimeMillis() < noteUntil) {
            val tw = s.text.measureText(n)
            paint.color = Color.BLACK
            paint.alpha = 190
            c.drawRect(r.left + pad, r.top + pad, r.left + pad * 3 + tw, r.top + pad * 3 + s.text.fontSpacing, paint)
            paint.alpha = 255
            c.drawText(n, r.left + pad * 2, r.top + pad * 2 - s.text.ascent(), s.text)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        close(null)
    }

    companion object {
        private const val TAG = "CameraTool"
        private const val PREVIEW_WIDTH = 800
        private const val MAX_STILL_PIXELS = 13_000_000
        private const val FRAME_GAP_MS = 66L
    }
}
