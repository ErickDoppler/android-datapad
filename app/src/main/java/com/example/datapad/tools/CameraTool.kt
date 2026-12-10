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
import android.graphics.Rect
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
import com.example.datapad.ui.Form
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
    // Settings (CAMERA SETTINGS panel); all saved in the area's config.
    private var prevW = 800
    private var stillMp = 13 // megapixel ceiling for photos; 0 = the biggest the camera has
    private var wide = false // 16:9 instead of 4:3
    private var focusFixed = false
    private var flash = 0 // 0 off, 1 auto, 2 on, 3 torch
    private var ev = 0 // exposure compensation in EV, -2..2
    private var wb = 0 // index into WB_NAMES
    private var zoom = 1f
    private var quality = 92
    private var grid = false
    private var timer = 0 // seconds before the shutter fires
    private var mirror = true // front camera shown as a mirror
    private var countEnd = 0L
    private var chars: CameraCharacteristics? = null
    private var infoLens = -1
    private var info: Info? = null
    private val form = Form()

    /** What the chosen camera can do, for the panel. */
    private class Info(
        val labels: List<String>,
        val yuv: List<Pair<Int, Int>>,
        val jpg: List<Pair<Int, Int>>,
        val flash: Boolean,
        val evStep: Float,
        val evLow: Int,
        val evHigh: Int,
        val maxZoom: Float,
        val wbModes: List<Int>,
        val canFocusFixed: Boolean,
    )

    private var shutter: RectF? = null
    private var flip: RectF? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()

    init {
        try {
            val o = JSONObject(ctx.config)
            lens = o.optInt("lens", 0).coerceAtLeast(0)
            prevW = o.optInt("prevW", 800)
            stillMp = o.optInt("stillMp", 13)
            wide = o.optBoolean("wide", false)
            focusFixed = o.optBoolean("fixedFocus", false)
            flash = o.optInt("flash", 0).coerceIn(0, 3)
            ev = o.optInt("ev", 0).coerceIn(-2, 2)
            wb = o.optInt("wb", 0).coerceIn(0, WB_NAMES.size - 1)
            zoom = o.optDouble("zoom", 1.0).toFloat().coerceAtLeast(1f)
            quality = o.optInt("quality", 92).coerceIn(50, 100)
            grid = o.optBoolean("grid", false)
            timer = o.optInt("timer", 0).coerceIn(0, 30)
            mirror = o.optBoolean("mirror", true)
        } catch (_: Exception) {
        }
        status = check()
    }

    private fun save() {
        ctx.saveConfig(
            JSONObject().put("lens", lens).put("prevW", prevW).put("stillMp", stillMp).put("wide", wide)
                .put("fixedFocus", focusFixed).put("flash", flash).put("ev", ev).put("wb", wb).put("zoom", zoom.toDouble())
                .put("quality", quality).put("grid", grid).put("timer", timer).put("mirror", mirror).toString(),
        )
    }

    private val aspect get() = if (wide) 16f / 9 else 4f / 3

    /** Back cameras first, so lens 0 is the one people mean. */
    private fun sortedIds(): List<String> {
        val mgr = manager ?: return emptyList()
        return ids().sortedBy { id ->
            val facing = try { mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) } catch (_: Exception) { null }
            if (facing == CameraCharacteristics.LENS_FACING_BACK) 0 else 1
        }
    }

    private fun info(): Info? {
        if (info != null && infoLens == lens) return info
        val mgr = manager ?: return null
        val list = sortedIds()
        if (list.isEmpty()) return null
        return try {
            var back = 0
            var fr = 0
            val labels = list.map { id ->
                val f = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                if (f == CameraCharacteristics.LENS_FACING_FRONT) "FRONT ${++fr}".replace(" 1", "") else "BACK ${++back}".replace(" 1", "")
            }
            val ch = mgr.getCameraCharacteristics(list[lens % list.size])
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val ev = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            Info(
                labels,
                map?.getOutputSizes(ImageFormat.YUV_420_888)?.map { it.width to it.height }.orEmpty(),
                map?.getOutputSizes(ImageFormat.JPEG)?.map { it.width to it.height }.orEmpty(),
                ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
                ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f,
                ev?.lower ?: 0, ev?.upper ?: 0,
                ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
                ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty(),
                (ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f,
            ).also { info = it; infoLens = lens }
        } catch (e: Exception) {
            Log.w(TAG, "camera info", e)
            null
        }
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
        val sorted = sortedIds()
        val id = sorted[lens % sorted.size]
        val ch = mgr.getCameraCharacteristics(id)
        chars = ch
        front = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map == null) {
            status = "CAMERA GIVES NO PICTURE"
            return
        }
        val yuv = map.getOutputSizes(ImageFormat.YUV_420_888)?.map { it.width to it.height }.orEmpty()
        val jpg = map.getOutputSizes(ImageFormat.JPEG)?.map { it.width to it.height }.orEmpty()
        val prev = CameraMath.pickPreview(yuv, prevW, aspect)
        if (prev == null) {
            status = "CAMERA GIVES NO PICTURE"
            return
        }
        val still = CameraMath.pickStill(jpg, prev.first.toFloat() / prev.second, if (stillMp <= 0) Int.MAX_VALUE else stillMp * 1_000_000)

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
                            applyControls(this, false)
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

    /** The chosen focus, exposure, white balance, zoom and flash on a request. A control the camera lacks is left alone. */
    private fun applyControls(b: CaptureRequest.Builder, still: Boolean) {
        val ch = chars ?: return
        try {
            val i = info()
            if (focusFixed && i?.canFocusFixed == true) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f) // infinity
            } else {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            if (i != null && i.evStep > 0f) {
                val idx = CameraMath.evIndices(i.evLow, i.evHigh, i.evStep).minByOrNull { Math.abs(it * i.evStep - ev) } ?: 0
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, idx)
            }
            val mode = WB_MODES[wb]
            if (mode == CaptureRequest.CONTROL_AWB_MODE_AUTO || i?.wbModes?.contains(mode) == true) b.set(CaptureRequest.CONTROL_AWB_MODE, mode)
            val active: Rect? = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (active != null && zoom > 1f) {
                val c = CameraMath.cropFor(active.width(), active.height(), minOf(zoom, i?.maxZoom ?: 1f))
                b.set(CaptureRequest.SCALER_CROP_REGION, Rect(active.left + c[0], active.top + c[1], active.left + c[2], active.top + c[3]))
            }
            if (i?.flash == true) {
                when {
                    flash == 3 -> b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                    still && flash == 1 -> b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH)
                    still && flash == 2 -> b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "controls", e)
        }
    }

    /** A setting that does not need the camera reopened: send the preview request again. */
    private fun updatePreview() {
        val cam = device ?: return
        val s = session ?: return
        val pr = previewReader ?: return
        try {
            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pr.surface)
                applyControls(this, false)
            }
            s.setRepeatingRequest(req.build(), null, handler)
        } catch (e: Exception) {
            Log.w(TAG, "update preview", e)
        }
    }

    /** A setting that needs the camera reopened (which camera, the picture sizes). */
    private fun reopen() {
        if (state.run == Run.RUNNING && device != null) {
            close("OPENING")
            open()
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
                applyControls(this, true)
                set(CaptureRequest.JPEG_ORIENTATION, CameraMath.rotationFor(sensorOrientation, CameraMath.degrees(DisplayRotation.rotation), front))
                set(CaptureRequest.JPEG_QUALITY, quality.toByte())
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

    /** The shutter button and menu: after the timer when one is set. */
    private fun shootSoon() {
        if (timer <= 0) return shoot()
        if (countEnd != 0L) { countEnd = 0; return ctx.redraw(0).let { } } // a second press cancels
        countEnd = SystemClock.uptimeMillis() + timer * 1000L
        tick()
    }

    private fun tick() {
        if (countEnd == 0L) return
        if (SystemClock.uptimeMillis() >= countEnd) {
            countEnd = 0
            shoot()
        } else {
            main.postDelayed({ tick() }, 200)
        }
        ctx.redraw(0)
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
        save()
        if (state.run == Run.RUNNING) {
            close("OPENING")
            open()
        }
    }

    // ------------------------------------------------------------ the tool

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        when {
            shutter?.contains(x, y) == true -> shootSoon()
            flip?.contains(x, y) == true -> switchLens()
        }
        return false
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (hasCamera() && !permitted()) add("allow" to "ALLOW CAMERA")
        add("shoot" to "TAKE PHOTO")
        if (ids().size > 1) add("flip" to "NEXT CAMERA")
        add("settings" to "CAMERA SETTINGS")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> if (!ctx.askPermissions(Manifest.permission.CAMERA)) status = "OPEN THE DESKTOP TO ALLOW"
            "shoot" -> shootSoon()
            "flip" -> switchLens()
            "settings" -> ctx.openPanel()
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
                if (front && mirror) matrix.postScale(-1f, 1f)
                matrix.postScale(k, k)
                matrix.postTranslate(r.centerX(), r.centerY())
                c.save()
                c.clipRect(r)
                c.drawBitmap(f, matrix, null)
                if (grid) {
                    val gw = iw * k
                    val gh = ih * k
                    paint.style = Paint.Style.STROKE
                    paint.color = Color.WHITE
                    paint.alpha = 110
                    paint.strokeWidth = 1.5f
                    for (n in 1..2) {
                        c.drawLine(r.centerX() - gw / 2 + gw * n / 3, r.centerY() - gh / 2, r.centerX() - gw / 2 + gw * n / 3, r.centerY() + gh / 2, paint)
                        c.drawLine(r.centerX() - gw / 2, r.centerY() - gh / 2 + gh * n / 3, r.centerX() + gw / 2, r.centerY() - gh / 2 + gh * n / 3, paint)
                    }
                    paint.alpha = 255
                    paint.style = Paint.Style.FILL
                }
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
        if (countEnd != 0L) {
            val left = ((countEnd - SystemClock.uptimeMillis() + 999) / 1000).toInt().coerceAtLeast(1)
            val big = (minOf(r.width(), r.height()) * 0.4f)
            paint.textSize = big
            paint.color = Color.WHITE
            paint.alpha = 220
            paint.textAlign = Paint.Align.CENTER
            c.drawText(left.toString(), r.centerX(), r.centerY() + big * 0.35f, paint)
            paint.textAlign = Paint.Align.LEFT
            paint.alpha = 255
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

    // ------------------------------------------------------------ the settings panel

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        form.begin(r, s)
        val i = info()
        if (i == null) {
            form.text(c, "NO CAMERA TO SET UP", s.text)
            return
        }
        val pick = { f: () -> Unit -> f(); save(); ctx.redraw(0) }
        if (i.labels.size > 1) {
            form.choices(c, s, "CAMERA   ", i.labels, lens % i.labels.size) { n -> pick { lens = n; info = null; reopen() } }
        }
        form.choices(c, s, "SHAPE    ", listOf("4:3", "16:9"), if (wide) 1 else 0) { n -> pick { wide = n == 1; reopen() } }
        val widths = CameraMath.previewWidths(i.yuv, aspect)
        if (widths.isNotEmpty()) {
            val labels = widths.map { w -> CameraMath.pickPreview(i.yuv, w, aspect)?.let { "${it.first}x${it.second}" } ?: "$w" }
            val sel = widths.indexOfLast { it <= prevW }.coerceAtLeast(0)
            form.choices(c, s, "VIEW     ", labels, sel) { n -> pick { prevW = widths[n]; reopen() } }
        }
        // One choice per distinct size the camera really offers under each ceiling (0 = the biggest).
        val caps = ArrayList<Int>()
        val capLabels = ArrayList<String>()
        for (cap in listOf(0, 12, 8, 5, 2)) {
            val sz = CameraMath.pickStill(i.jpg, aspect, if (cap == 0) Int.MAX_VALUE else cap * 1_000_000) ?: continue
            val label = String.format(Locale.US, "%.1fMP", sz.first.toLong() * sz.second / 1e6)
            if (label in capLabels) continue
            caps += cap
            capLabels += label
        }
        val current = CameraMath.pickStill(i.jpg, aspect, if (stillMp <= 0) Int.MAX_VALUE else stillMp * 1_000_000)
        val selCap = capLabels.indexOf(current?.let { String.format(Locale.US, "%.1fMP", it.first.toLong() * it.second / 1e6) }).coerceAtLeast(0)
        form.choices(c, s, "PHOTO    ", capLabels, selCap) { n -> pick { stillMp = caps[n]; reopen() } }
        form.choices(c, s, "QUALITY  ", listOf("70", "85", "92", "100"), listOf(70, 85, 92, 100).indexOf(quality).coerceAtLeast(2)) { n -> pick { quality = listOf(70, 85, 92, 100)[n] } }
        if (i.canFocusFixed) form.choices(c, s, "FOCUS    ", listOf("AUTO", "INFINITY"), if (focusFixed) 1 else 0) { n -> pick { focusFixed = n == 1; updatePreview() } }
        if (i.flash) form.choices(c, s, "FLASH    ", listOf("OFF", "AUTO", "ON", "TORCH"), flash) { n -> pick { flash = n; updatePreview() } }
        val evs = CameraMath.evIndices(i.evLow, i.evHigh, i.evStep)
        if (evs.size > 1) {
            val evVals = evs.map { Math.round(it * i.evStep) }
            form.choices(c, s, "EXPOSURE ", evVals.map { if (it > 0) "+$it" else "$it" }, evVals.indexOf(ev).coerceAtLeast(evVals.indexOf(0))) { n -> pick { ev = evVals[n]; updatePreview() } }
        }
        val wbs = WB_MODES.indices.filter { WB_MODES[it] == CaptureRequest.CONTROL_AWB_MODE_AUTO || i.wbModes.contains(WB_MODES[it]) }
        if (wbs.size > 1) form.choices(c, s, "WHITE    ", wbs.map { WB_NAMES[it] }, wbs.indexOf(wb).coerceAtLeast(0)) { n -> pick { wb = wbs[n]; updatePreview() } }
        val zs = CameraMath.zoomSteps(i.maxZoom)
        if (zs.size > 1) form.choices(c, s, "ZOOM     ", zs.map { "${it.toInt()}X" }, zs.indexOfLast { it <= zoom }.coerceAtLeast(0)) { n -> pick { zoom = zs[n]; updatePreview() } }
        form.choices(c, s, "GRID     ", listOf("OFF", "THIRDS"), if (grid) 1 else 0) { n -> pick { grid = n == 1 } }
        form.choices(c, s, "TIMER    ", listOf("OFF", "3S", "10S"), listOf(0, 3, 10).indexOf(timer).coerceAtLeast(0)) { n -> pick { timer = listOf(0, 3, 10)[n] } }
        if (front) form.choices(c, s, "FRONT    ", listOf("MIRROR", "TRUE"), if (mirror) 0 else 1) { n -> pick { mirror = n == 0 } }
        form.text(c, "BIG VIEW SIZES COST SPEED ON AN OLD DEVICE; PHOTOS ARE ALWAYS THEIR OWN SIZE", s.dim)
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) {
            form.tap(x, y)
            ctx.redraw(0)
        }
        return false
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        close(null)
    }

    companion object {
        private const val TAG = "CameraTool"
        private val WB_NAMES = listOf("AUTO", "SUN", "CLOUD", "BULB", "TUBE")
        private val WB_MODES = intArrayOf(
            CaptureRequest.CONTROL_AWB_MODE_AUTO, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
            CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT, CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT,
        )
        private const val FRAME_GAP_MS = 66L
    }
}
