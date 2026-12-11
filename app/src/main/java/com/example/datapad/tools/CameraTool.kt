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
import android.media.MediaRecorder
import android.os.Build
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
 * the Camera folder of the datapad's storage, where the file browser and the GALLERY tool show it. Held
 * down, the button takes a series as fast as the camera allows. A switch beside the button changes
 * between PHOTO and VIDEO; in VIDEO the button starts and stops an MP4 (with sound when the
 * microphone is allowed) in the same folder.
 *
 * The camera is open only while the tool runs, and Android closes it the moment
 * the desktop leaves the screen: the tool then says so and waits for the next
 * GO. Without a camera, or the permission, it says that and shows nothing made
 * up. The permission is asked only from the menu (ALLOW CAMERA).
 *
 * Accepts the commands "shoot" (a photo, or start/stop in VIDEO) and "flip". Publishes: photo, video (the path of the last one).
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
    private var grid = 0 // 0 off, 1 thirds, 2 fine, 3 cross
    private var video = false // VIDEO mode rather than PHOTO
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
    private var photoBtn: RectF? = null
    private var videoBtn: RectF? = null
    private var gridBtn: RectF? = null

    // A held shutter takes a series; a video is recorded by a MediaRecorder fed by its own surface.
    private var burst = false
    private var burstSaved = 0
    private var inFlight = 0
    private var recorder: MediaRecorder? = null
    private var recFile: File? = null
    private var recStart = 0L
    @Volatile private var recording = false

    override fun keepsRunningInPanel() = recording
    // Network cameras: listed after the device's own; the password lives in the keystore, never in the config.
    private var ipcams: List<com.example.datapad.ipcam.IpCamera> = emptyList()
    /** False until the user taps SCAN CAMERAS: until then only the device's own front and back cameras are used or listed. */
    private var scanned = false
    private var ipSource: com.example.datapad.ipcam.IpCamSource? = null
    @Volatile private var lastIpJpeg: ByteArray? = null
    private val netAuth by lazy { com.example.datapad.files.NetAuth(ctx.app) }
    private var ipFocus = -1 // the field being typed in, 0 name, 1 host, 2 port, 3 user, 4 channel, 5 password
    private var ipName = ""
    private var ipHost = ""
    private var ipPort = "80"
    private var ipUser = "admin"
    private var ipChan = "1"
    private val ipPass = StringBuilder()
    private val startBurst = Runnable { beginBurst() }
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
            grid = when (val g = o.opt("grid")) { is Boolean -> if (g) 1 else 0; is Number -> g.toInt().coerceIn(0, GRID_NAMES.size - 1); else -> 0 }
            video = o.optBoolean("video", false)
            timer = o.optInt("timer", 0).coerceIn(0, 30)
            mirror = o.optBoolean("mirror", true)
            ipcams = com.example.datapad.ipcam.IpCamera.listFrom(o.optJSONArray("ipcams"))
            scanned = o.optBoolean("scanned", false)
        } catch (_: Exception) {
        }
        status = check()
    }

    private fun save() {
        ctx.saveConfig(
            JSONObject().put("lens", lens).put("prevW", prevW).put("stillMp", stillMp).put("wide", wide)
                .put("fixedFocus", focusFixed).put("flash", flash).put("ev", ev).put("wb", wb).put("zoom", zoom.toDouble())
                .put("quality", quality).put("grid", grid).put("video", video).put("timer", timer).put("mirror", mirror)
                .put("ipcams", com.example.datapad.ipcam.IpCamera.listToJson(ipcams)).put("scanned", scanned).toString(),
        )
    }

    private val aspect get() = if (wide) 16f / 9 else 4f / 3

    /** What kind of camera an id is: 0 back, 1 front, 2 external (USB), 3 depth only, 4 anything else. */
    private fun kindOf(id: String): Int {
        val ch = try { manager?.getCameraCharacteristics(id) } catch (_: Exception) { null } ?: return 4
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
        if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT in caps &&
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in caps) return 3
        return when (ch.get(CameraCharacteristics.LENS_FACING)) {
            CameraCharacteristics.LENS_FACING_BACK -> 0
            CameraCharacteristics.LENS_FACING_FRONT -> 1
            CameraCharacteristics.LENS_FACING_EXTERNAL -> 2
            else -> 4
        }
    }

    /** Back cameras first, so lens 0 is the one people mean; a depth-only camera last. */
    private fun sortedIds(): List<String> = ids().filter { scanned || kindOf(it) <= 1 }.sortedBy { kindOf(it) }

    /** The network camera the lens index points at, or null when it points at one of the device's own. */
    private fun ipAt(): com.example.datapad.ipcam.IpCamera? = ipcams.getOrNull(lens - sortedIds().size)

    /** Every camera the list offers. */
    private fun cameraCount() = sortedIds().size + ipcams.size + usbOnly().size

    /** The list the flip button shows: BACK, FRONT, USB, DEPTH, each numbered when there are several. */
    private fun cameraLabels(): List<String> {
        val kinds = sortedIds().map { kindOf(it) }
        val names = arrayOf("BACK", "FRONT", "USB CAMERA", "DEPTH", "CAMERA")
        val seen = IntArray(5)
        return kinds.map { k -> if (kinds.count { it == k } > 1) "${names[k]} ${++seen[k]}" else names[k] } +
            ipcams.map { "IP: " + it.name } + usbOnly().map { "USB: $it (NO DRIVER)" }
    }

    /** Names of attached USB video devices (class 14) that Android does not give us as a camera. They cannot be shown: UVC needs isochronous transfers, which Android's Java USB API does not offer. */
    private fun usbOnly(): List<String> = if (!scanned) emptyList() else try {
        val um = ctx.app.getSystemService(android.content.Context.USB_SERVICE) as android.hardware.usb.UsbManager
        val video = um.deviceList.values.filter { d -> (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 14 } }
        val exposed = sortedIds().count { kindOf(it) == 2 }
        video.drop(exposed).map { (it.productName ?: "VIDEO DEVICE").take(20).uppercase(Locale.US) }
    } catch (_: Exception) { emptyList() }

    private fun info(): Info? {
        if (info != null && infoLens == lens) return info
        val mgr = manager ?: return null
        val list = sortedIds()
        if (list.isEmpty()) return null
        return try {
            val labels = cameraLabels()
            val ch = mgr.getCameraCharacteristics(list[if (lens < list.size) lens else 0])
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
        if (device != null || ipSource != null) return
        ipAt()?.let { return openIp(it) }
        if (lens >= sortedIds().size + ipcams.size && lens < cameraCount()) {
            status = "ANDROID DOES NOT GIVE THIS USB CAMERA TO APPS: UVC NEEDS A DRIVER THIS APP DOES NOT HAVE"
            return
        }
        val problem = check()
        if (problem != null) {
            status = problem
            ctx.redraw(0)
            return
        }
        val mgr = manager ?: return
        val list = sortedIds()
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
        if (kindOf(id) == 3) return openDepth(mgr, id, ch)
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
                            if (!depthMode) applyControls(this, false)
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

    /** True while the picture is a depth camera's, coloured by distance. */
    @Volatile private var depthMode = false
    private var rangeMin = 0f
    private var rangeMax = 0f
    private var rangeInit = false
    private var depthPixels = IntArray(0)
    private val depthLut: IntArray by lazy { IntArray(256) { Color.HSVToColor(floatArrayOf(270f * it / 255f, 1f, 1f)) } }

    /** A depth-only camera: the largest DEPTH16 size, coloured near (red) to far (violet) over what is in view. */
    private fun openDepth(mgr: CameraManager, id: String, ch: CameraCharacteristics) {
        if (!permitted()) { status = "NO PERMISSION - MENU: ALLOW CAMERA"; return }
        val size = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.DEPTH16)
            ?.maxByOrNull { it.width * it.height }
        if (size == null) { status = "DEPTH CAMERA GIVES NO PICTURE"; return }
        depthMode = true
        rangeInit = false
        val gen = ++generation
        val t = HandlerThread("datapad-camera").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        status = "OPENING DEPTH"
        try {
            val pr = ImageReader.newInstance(size.width, size.height, ImageFormat.DEPTH16, 2)
            pr.setOnImageAvailableListener({ r ->
                val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try { if (gen == generation) colorizeDepth(img) } catch (e: Exception) { Log.w(TAG, "depth frame lost", e) } finally { img.close() }
            }, h)
            previewReader = pr
            @Suppress("MissingPermission")
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) { camera.close(); return }
                    device = camera
                    startSession(camera, gen)
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); if (gen == generation) fail(gen, "CAMERA TAKEN - GO AGAIN") }
                override fun onError(camera: CameraDevice, error: Int) { camera.close(); if (gen == generation) fail(gen, "CAMERA ERROR $error") }
            }, h)
        } catch (e: Exception) {
            Log.w(TAG, "depth open failed", e)
            close("CAMERA UNAVAILABLE")
        }
    }

    /** Camera thread: DEPTH16 samples (13 bits of millimetres, 3 of confidence) to a coloured frame. */
    private fun colorizeDepth(img: android.media.Image) {
        val now = SystemClock.uptimeMillis()
        if (now - lastFrameAt < FRAME_GAP_MS) return
        lastFrameAt = now
        val w = img.width
        val h = img.height
        val plane = img.planes[0]
        val stride = plane.rowStride / 2
        val sb = plane.buffer.asShortBuffer()
        val data = ShortArray(sb.remaining()).also { sb.get(it) }
        var lo = Int.MAX_VALUE
        var hi = 0
        for (y in 0 until h) for (x in 0 until w) {
            val m = com.example.datapad.depth.DepthMath.mm(data[y * stride + x].toInt() and 0xFFFF)
            if (m > 0) { if (m < lo) lo = m; if (m > hi) hi = m }
        }
        if (hi > 0) {
            if (!rangeInit) { rangeMin = lo.toFloat(); rangeMax = hi.toFloat(); rangeInit = true }
            else { rangeMin += 0.25f * (lo - rangeMin); rangeMax += 0.25f * (hi - rangeMax) }
        }
        val k = 255f / maxOf(rangeMax - rangeMin, 150f)
        if (depthPixels.size != w * h) depthPixels = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val m = com.example.datapad.depth.DepthMath.mm(data[y * stride + x].toInt() and 0xFFFF)
            depthPixels[y * w + x] = if (m == 0) depthLut[255] else depthLut[((m - rangeMin) * k).toInt().coerceIn(0, 255)]
        }
        synchronized(frameLock) {
            val b = frame?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.setPixels(depthPixels, 0, w, 0, 0, w, h)
            frame = b
            frameTurn = CameraMath.rotationFor(sensorOrientation, CameraMath.degrees(DisplayRotation.rotation), front)
        }
        if (status != null) status = null
        ctx.redraw(50)
    }

    /** The coloured depth picture, saved as a JPEG. */
    private fun shootDepth() {
        val copy = synchronized(frameLock) { frame?.copy(Bitmap.Config.ARGB_8888, false) }
        if (copy == null || status != null) return say("NO PICTURE TO TAKE")
        Thread {
            try {
                val dir = File(ctx.app.getExternalFilesDir(null) ?: ctx.app.filesDir, "Camera")
                dir.mkdirs()
                val stamp = "DEPTH_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                var f = File(dir, "$stamp.jpg")
                var n = 1
                while (f.exists()) f = File(dir, "${stamp}_${n++}.jpg")
                FileOutputStream(f).use { copy.compress(Bitmap.CompressFormat.JPEG, quality, it) }
                main.post { ctx.publish("photo", f.path); say("SAVED ${f.name}") }
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                main.post { say("COULD NOT SAVE") }
            }
        }.start()
    }

    private fun openIp(cam: com.example.datapad.ipcam.IpCamera) {
        status = "OPENING ${cam.name}"
        front = false
        val pw = netAuth.get(cam.key)?.password ?: ""
        ipSource = com.example.datapad.ipcam.IpCamSource(cam, pw, { bmp, jpeg ->
            synchronized(frameLock) { frame = bmp; frameTurn = 0 }
            lastIpJpeg = jpeg
            if (status != null) status = null
            ctx.redraw(66)
        }, { why ->
            val now = why.ifEmpty { null }
            if (now != status) { status = now; if (now != null) synchronized(frameLock) { frame = null }; ctx.redraw(0) }
        }).also { it.start() }
        ctx.redraw(0)
    }

    /** A setting that needs the camera reopened (which camera, the picture sizes). */
    private fun reopen() {
        if (state.run == Run.RUNNING && (device != null || ipSource != null)) {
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
        burst = false
        main.removeCallbacks(startBurst)
        if (recorder != null) finishRecording(restart = false)
        generation++
        depthMode = false
        ipSource?.stop()
        ipSource = null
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
        status = why ?: (if (ipAt() != null) null else check()) ?: "WAITING"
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
        if (ipSource != null) return shootIp()
        if (depthMode) return shootDepth()
        val cam = device
        val s = session
        val sr = stillReader
        if (recorder != null) return say("STOP THE VIDEO FIRST")
        if (cam == null || s == null || sr == null || status != null) {
            burst = false
            return say("NO PICTURE TO TAKE")
        }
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
                    main.post { inFlight = (inFlight - 1).coerceAtLeast(0); say("COULD NOT TAKE A PICTURE") }
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                    Log.w(TAG, "capture failed, reason ${failure.reason}")
                    main.post { inFlight = (inFlight - 1).coerceAtLeast(0); burst = false; say("COULD NOT TAKE A PICTURE") }
                }
            }, handler)
            inFlight++
            if (!burst) say("...")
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
                    inFlight = (inFlight - 1).coerceAtLeast(0)
                    ctx.publish("photo", f.path)
                    if (burst) {
                        burstSaved++
                        ctx.redraw(0)
                        pumpBurst()
                    } else {
                        say("SAVED ${f.name}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                main.post { say("COULD NOT SAVE") }
            } finally {
                img.close()
            }
        }
    }

    /** The picture the network camera last sent, saved as it came. */
    private fun shootIp() {
        val jpeg = lastIpJpeg
        if (jpeg == null || status != null) return say("NO PICTURE TO TAKE")
        Thread {
            try {
                val dir = File(ctx.app.getExternalFilesDir(null) ?: ctx.app.filesDir, "Camera")
                dir.mkdirs()
                val stamp = "IP_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                var f = File(dir, "$stamp.jpg")
                var n = 1
                while (f.exists()) f = File(dir, "${stamp}_${n++}.jpg")
                FileOutputStream(f).use { it.write(jpeg) }
                main.post { ctx.publish("photo", f.path); say("SAVED ${f.name}") }
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                main.post { say("COULD NOT SAVE") }
            }
        }.start()
    }

    /** A held shutter: shoot, and shoot again as each picture is saved, two in flight at most. */
    private fun beginBurst() {
        if (video || recorder != null || status != null) return
        burst = true
        burstSaved = 0
        pumpBurst()
    }

    private fun pumpBurst() {
        while (burst && inFlight < 2 && device != null) shoot()
    }

    /** The shutter went up: a short press is one photo (or the start/stop of a video), a long one has ended a series. */
    private fun released(long: Boolean) {
        main.removeCallbacks(startBurst)
        if (burst) {
            burst = false
            say("$burstSaved PHOTOS")
        } else if (!long) {
            if (video) toggleRecord() else shootSoon()
        }
        ctx.redraw(0)
    }

    // ------------------------------------------------------------ video

    private fun toggleRecord() {
        if (depthMode) return say("VIDEO NEEDS A COLOUR CAMERA")
        if (ipSource != null) return say("VIDEO NEEDS THE DEVICE'S OWN CAMERA")
        if (recorder != null) finishRecording(restart = true) else startRecording()
    }

    private fun startRecording() {
        val cam = device
        val pr = previewReader
        val ch = chars
        if (cam == null || pr == null || ch == null || status != null) return say("NO PICTURE TO RECORD")
        val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(MediaRecorder::class.java)?.map { it.width to it.height }.orEmpty()
        val size = CameraMath.pickVideo(sizes, aspect) ?: return say("CAMERA CANNOT RECORD")
        val dir = File(ctx.app.getExternalFilesDir(null) ?: ctx.app.filesDir, "Camera")
        dir.mkdirs()
        val stamp = "VID_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var file = File(dir, "$stamp.mp4")
        var n = 1
        while (file.exists()) file = File(dir, "${stamp}_${n++}.mp4")
        val sound = micAllowed()
        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx.app) else MediaRecorder()
        try {
            if (sound) rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setOutputFile(file.path)
            rec.setVideoEncodingBitRate(if (size.first.toLong() * size.second > 1280L * 720) 10_000_000 else 5_000_000)
            rec.setVideoFrameRate(30)
            rec.setVideoSize(size.first, size.second)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (sound) {
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioEncodingBitRate(128_000)
                rec.setAudioSamplingRate(44_100)
            }
            rec.setOrientationHint(CameraMath.rotationFor(sensorOrientation, CameraMath.degrees(DisplayRotation.rotation), front))
            rec.prepare()
        } catch (e: Exception) {
            Log.w(TAG, "recorder not ready", e)
            try { rec.release() } catch (_: Exception) {}
            file.delete()
            return say("COULD NOT START VIDEO")
        }
        recorder = rec
        recFile = file
        val gen = generation
        try {
            session = null // a new session replaces the preview one
            @Suppress("DEPRECATION")
            cam.createCaptureSession(listOf(pr.surface, rec.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (gen != generation || recorder !== rec) { s.close(); return }
                    session = s
                    try {
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(pr.surface)
                            addTarget(rec.surface)
                            applyControls(this, false)
                        }
                        s.setRepeatingRequest(req.build(), null, handler)
                        rec.start()
                        recStart = SystemClock.uptimeMillis()
                        recording = true
                        main.post {
                            say(if (sound) "RECORDING" else "RECORDING, NO SOUND")
                            tickRec()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "recording did not start", e)
                        main.post { finishRecording(restart = true, keep = false, why = "COULD NOT START VIDEO") }
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    main.post { finishRecording(restart = true, keep = false, why = "COULD NOT START VIDEO") }
                }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "video session failed", e)
            finishRecording(restart = true, keep = false, why = "COULD NOT START VIDEO")
        }
        ctx.redraw(0)
    }

    /** Ends the recording and, unless the camera is closing, puts the viewfinder and shutter session back. */
    private fun finishRecording(restart: Boolean, keep: Boolean = true, why: String? = null) {
        val rec = recorder ?: return
        val file = recFile
        val started = recording
        recording = false
        recorder = null
        recFile = null
        try { session?.stopRepeating() } catch (_: Exception) {}
        var ok = keep && started
        if (started) {
            try { rec.stop() } catch (e: RuntimeException) { Log.w(TAG, "recording too short", e); ok = false }
        }
        try { rec.release() } catch (_: Exception) {}
        if (file != null) {
            if (ok) {
                ctx.publish("video", file.path)
                say(why ?: "SAVED ${file.name}")
            } else {
                file.delete()
                say(why ?: "TOO SHORT - NOT SAVED")
            }
        }
        val cam = device
        if (restart && cam != null) startSession(cam, generation)
        ctx.redraw(0)
    }

    private fun tickRec() {
        if (recorder == null) return
        ctx.redraw(0)
        main.postDelayed({ tickRec() }, 500)
    }

    private fun micAllowed() =
        ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun setVideo(on: Boolean) {
        if (recorder != null) return say("STOP THE VIDEO FIRST")
        video = on
        save()
        say(if (on) "VIDEO" else "PHOTO")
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

    /** The list of cameras, opened by the flip button; a tap on a row picks it, any other tap closes it. */
    private var listOpen = false
    private val listRows = ArrayList<Pair<RectF, Int>>()

    private fun switchLens() {
        listOpen = !listOpen
        ctx.redraw(0)
    }

    /** SCAN CAMERAS: look for modules attached to the phone beyond its own front and back cameras (USB cameras Android exposes, depth cameras, USB video devices it does not). */
    private fun scan() {
        val before = scanned
        scanned = true
        val labels = cameraLabels().drop(sortedIds().count { kindOf(it) <= 1 } + ipcams.size)
        scanned = before
        if (labels.isEmpty()) return say("NO EXTRA CAMERAS FOUND")
        scanned = true
        info = null
        save()
        say("FOUND: " + labels.joinToString(", "))
    }

    // CONNECT TO CAMERA: a small form that sits just above the soft keyboard.
    private var connectOpen = false
    private var cFocus = 0 // 0 address, 1 user, 2 password
    private var cAddr = ""
    private var cUser = "admin"
    private val cPass = StringBuilder()
    private val cform = Form()
    private val connectBox = RectF()

    private fun closeConnect() {
        connectOpen = false
        ctx.hideKeyboard()
    }

    private fun drawConnect(c: Canvas, r: RectF, s: ToolStyle, pad: Float) {
        val rowH = s.text.fontSpacing * 1.5f + pad
        val h = rowH * 5 + pad * 2
        val bottom = minOf(r.bottom, ctx.keyboardTop) - pad
        val top = maxOf(r.top + pad, bottom - h)
        val w = minOf(r.width() - 2 * pad, s.text.textSize * 30f)
        connectBox.set(r.centerX() - w / 2, top, r.centerX() + w / 2, bottom)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.alpha = 235
        c.drawRect(connectBox, paint)
        paint.alpha = 255
        c.drawRect(connectBox, s.line)
        cform.begin(connectBox, s)
        cform.text(c, "CONNECT TO A HIKVISION CAMERA", s.dim)
        val fw = connectBox.width() * 0.7f
        cform.field(c, s, "ADDR  ", cAddr, cFocus == 0, fw) { cFocus = 0; ctx.showKeyboard() }
        cform.field(c, s, "USER  ", cUser, cFocus == 1, fw) { cFocus = 1; ctx.showKeyboard() }
        cform.field(c, s, "PASS  ", "*".repeat(cPass.length), cFocus == 2, fw) { cFocus = 2; ctx.showKeyboard() }
        cform.wideButton(c, s, "CONNECT", cAddr.isNotBlank()) { connect() }
    }

    /** ADDR is a host or address, with a port after a colon if it is not 80; a pasted http:// and path are dropped. */
    private fun connect() {
        var a = cAddr.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
        if (a.isEmpty()) return say("TYPE THE CAMERA'S ADDRESS")
        var port = 80
        val colon = a.lastIndexOf(':')
        if (colon > 0 && a.indexOf(':') == colon) { port = a.substring(colon + 1).toIntOrNull()?.coerceIn(1, 65535) ?: 80; a = a.substring(0, colon) }
        val cam = com.example.datapad.ipcam.IpCamera(a.take(24), a, port, cUser.ifBlank { "admin" }, 1)
        netAuth.put(cam.key, com.example.datapad.files.Login(cam.user, cPass.toString(), ""), true)
        ipcams = ipcams.filter { it.key != cam.key || it.channel != cam.channel } + cam
        cAddr = ""; cUser = "admin"; cPass.setLength(0)
        closeConnect()
        info = null
        pickLens(sortedIds().size + ipcams.indexOfFirst { it.key == cam.key && it.channel == cam.channel })
    }

    private fun pickLens(n: Int) {
        listOpen = false
        lens = n
        info = null
        save()
        if (state.run == Run.RUNNING) {
            close("OPENING")
            open()
        }
    }

    // ------------------------------------------------------------ the tool

    override fun claimsPress(x: Float, y: Float) = !listOpen && !connectOpen && shutter?.contains(x, y) == true

    private var pressedAt = 0L

    override fun onPress(down: Boolean, x: Float, y: Float) {
        if (down) {
            pressedAt = SystemClock.uptimeMillis()
            // Held past the time a tap takes, a photo shutter becomes a series.
            if (!video && timer <= 0) main.postDelayed(startBurst, BURST_AFTER_MS)
        } else {
            released(false)
        }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        if (listOpen) {
            val hit = listRows.firstOrNull { it.first.contains(x, y) }
            when {
                hit == null -> { listOpen = false; ctx.redraw(0) }
                hit.second >= 0 -> pickLens(hit.second)
                hit.second == -1 -> { listOpen = false; scan() }
                else -> { listOpen = false; connectOpen = true; cFocus = 0; ctx.showKeyboard(); ctx.redraw(0) }
            }
            return false
        }
        if (connectOpen) {
            if (!cform.tap(x, y) && !connectBox.contains(x, y)) closeConnect()
            ctx.redraw(0)
            return false
        }
        when {
            flip?.contains(x, y) == true -> switchLens()
            photoBtn?.contains(x, y) == true -> setVideo(false)
            videoBtn?.contains(x, y) == true -> setVideo(true)
            gridBtn?.contains(x, y) == true -> { grid = (grid + 1) % GRID_NAMES.size; save(); ctx.redraw(0) }
        }
        return false
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (hasCamera() && !permitted()) add("allow" to "ALLOW CAMERA")
        if (video && !micAllowed()) add("allowmic" to "ALLOW MICROPHONE")
        add("shoot" to (if (video) (if (recorder != null) "STOP VIDEO" else "START VIDEO") else "TAKE PHOTO"))
        add("mode" to "MODE: " + (if (video) "VIDEO > PHOTO" else "PHOTO > VIDEO"))
        add("grid" to "GRID: ${GRID_NAMES[grid]} > ${GRID_NAMES[(grid + 1) % GRID_NAMES.size]}")
        add("flip" to "CAMERAS...")
        add("settings" to "CAMERA SETTINGS")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> if (!ctx.askPermissions(Manifest.permission.CAMERA)) status = "OPEN THE DESKTOP TO ALLOW"
            "allowmic" -> if (!ctx.askPermissions(Manifest.permission.RECORD_AUDIO)) say("OPEN THE DESKTOP TO ALLOW")
            "shoot" -> if (video) toggleRecord() else shootSoon()
            "mode" -> { setVideo(!video); return true }
            "grid" -> { grid = (grid + 1) % GRID_NAMES.size; save(); ctx.redraw(0); return true }
            "flip" -> switchLens()
            "settings" -> ctx.openPanel()
        }
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "shoot" -> if (video) toggleRecord() else shoot()
            "flip" -> switchLens()
        }
    }

    override fun onPermissionsChanged() {
        if (ipSource != null) return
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
                if (grid != 0) drawGrid(c, r.centerX(), r.centerY(), iw * k, ih * k)
                c.restore()
                shown = true
            }
        }
        if (!shown) {
            val t = why ?: "WAITING"
            val tw = s.dim.measureText(t)
            c.drawText(t, r.centerX() - tw / 2, r.centerY(), s.dim)
            c.drawText("CAMERA", r.left + pad, r.top + pad - s.dim.ascent(), s.dim)
            // With no picture the list is still the way to another camera.
            val fr = minOf(r.width(), r.height()) * 0.07f * 0.62f
            if (fr >= 8f) {
                val fx = r.left + pad + fr
                val fy = r.bottom - pad - fr
                roundButton(c, s, fx, fy, fr, false)
                flipIcon(c, fx, fy, fr * 0.55f)
                flip = RectF(fx - fr, fy - fr, fx + fr, fy + fr)
            }
        }
        // The round shutter, the PHOTO/VIDEO switch, the grid button and the lens switch.
        photoBtn = null
        videoBtn = null
        gridBtn = null
        val rad = minOf(r.width(), r.height()) * 0.07f
        if (rad >= 12f && shown) {
            val cx = r.centerX()
            val cy = r.bottom - pad - rad
            val rec = recorder != null
            paint.style = Paint.Style.STROKE
            paint.color = Color.WHITE
            paint.strokeWidth = rad * 0.12f
            c.drawCircle(cx, cy, rad, paint)
            paint.style = Paint.Style.FILL
            if (video) {
                paint.color = 0xFFE02828.toInt()
                paint.alpha = 230
                if (rec) c.drawRoundRect(cx - rad * 0.45f, cy - rad * 0.45f, cx + rad * 0.45f, cy + rad * 0.45f, rad * 0.12f, rad * 0.12f, paint)
                else c.drawCircle(cx, cy, rad * 0.78f, paint)
            } else {
                paint.color = Color.WHITE
                paint.alpha = if (burst) 255 else 200
                c.drawCircle(cx, cy, rad * (if (burst) 0.62f else 0.78f), paint)
            }
            paint.alpha = 255
            shutter = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
            // Round PHOTO and VIDEO buttons with icons beside the shutter, the one in use lit.
            val rb = rad * 0.62f
            val px = cx + rad * 2.4f
            val vx = px + rb * 2.5f
            if (vx + rb < r.right - pad) {
                roundButton(c, s, px, cy, rb, !video)
                cameraIcon(c, px, cy, rb * 0.55f)
                roundButton(c, s, vx, cy, rb, video)
                camcorderIcon(c, vx, cy, rb * 0.55f)
                photoBtn = RectF(px - rb, cy - rb, px + rb, cy + rb)
                videoBtn = RectF(vx - rb, cy - rb, vx + rb, cy + rb)
            }
            // GRID at the top right, naming the grid that is on.
            val gl = "GRID " + GRID_NAMES[grid]
            val gwd = s.dim.measureText(gl) + pad
            val gb = RectF(r.right - pad - gwd, r.top + pad, r.right - pad, r.top + pad * 2 + s.dim.fontSpacing)
            paint.color = Color.BLACK
            paint.alpha = 150
            c.drawRect(gb, paint)
            paint.alpha = 255
            c.drawRect(gb, s.line)
            c.drawText(gl, gb.left + pad / 2, gb.centerY() - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
            gridBtn = gb
            run {
                val fx = r.left + pad + rb0(rad)
                roundButton(c, s, fx, cy, rb0(rad), false)
                flipIcon(c, fx, cy, rb0(rad) * 0.55f)
                flip = RectF(fx - rb0(rad), cy - rb0(rad), fx + rb0(rad), cy + rb0(rad))
            }
            // The state of a recording or a series, at the top.
            val live = when {
                rec -> "REC " + CameraMath.clock(SystemClock.uptimeMillis() - recStart)
                burst -> "BURST $burstSaved"
                else -> null
            }
            if (live != null) {
                val lw = s.text.measureText(live)
                paint.color = Color.BLACK
                paint.alpha = 170
                c.drawRect(r.centerX() - lw / 2 - pad * 2, r.top + pad, r.centerX() + lw / 2 + pad, r.top + pad * 2 + s.text.fontSpacing, paint)
                paint.color = 0xFFE02828.toInt()
                paint.alpha = 255
                c.drawCircle(r.centerX() - lw / 2 - pad, r.top + pad * 1.5f + s.text.fontSpacing / 2, pad * 0.5f, paint)
                c.drawText(live, r.centerX() - lw / 2, r.top + pad * 1.5f + s.text.fontSpacing / 2 - (s.text.ascent() + s.text.descent()) / 2, s.text)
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
        listRows.clear()
        if (listOpen) drawList(c, r, s, pad)
        if (connectOpen) drawConnect(c, r, s, pad)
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

    /** The cameras as a column of rows over the picture; the one in use is marked. */
    private fun drawList(c: Canvas, r: RectF, s: ToolStyle, pad: Float) {
        val labels = cameraLabels()
        val rowH = s.text.fontSpacing + pad * 1.6f
        var w = s.text.measureText("CAMERAS")
        for (l in labels) w = maxOf(w, s.text.measureText("> $l"))
        w = maxOf(w, s.text.measureText("[ CONNECT TO CAMERA ]"), s.text.measureText("[ SCAN CAMERAS ]")) + pad * 3
        val h = rowH * (labels.size + 3)
        val x0 = (r.left + pad).coerceAtMost(r.right - w)
        val y0 = (r.centerY() - h / 2).coerceIn(r.top, maxOf(r.top, r.bottom - h))
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.alpha = 220
        c.drawRect(x0, y0, x0 + w, y0 + h, paint)
        paint.alpha = 255
        c.drawRect(x0, y0, x0 + w, y0 + h, s.line)
        c.drawText("CAMERAS", x0 + pad, y0 + rowH / 2 - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
        val cur = lens % labels.size
        for ((i, l) in labels.withIndex()) {
            val top = y0 + rowH * (i + 1)
            listRows += RectF(x0, top, x0 + w, top + rowH) to i
            c.drawText((if (i == cur) "> " else "  ") + l, x0 + pad, top + rowH / 2 - (s.text.ascent() + s.text.descent()) / 2, s.text)
        }
        for ((j, b) in listOf("[ SCAN CAMERAS ]" to -1, "[ CONNECT TO CAMERA ]" to -2).withIndex()) {
            val top = y0 + rowH * (labels.size + 1 + j)
            val box = RectF(x0 + pad * 0.5f, top + pad * 0.2f, x0 + w - pad * 0.5f, top + rowH - pad * 0.2f)
            c.drawRect(box, s.line)
            listRows += RectF(x0, top, x0 + w, top + rowH) to b.second
            c.drawText(b.first, box.centerX() - s.text.measureText(b.first) / 2, box.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
        }
    }

    private fun rb0(rad: Float) = rad * 0.62f

    private fun roundButton(c: Canvas, s: ToolStyle, x: Float, y: Float, rb: Float, lit: Boolean) {
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.alpha = 150
        c.drawCircle(x, y, rb, paint)
        if (lit) {
            paint.color = s.fill.color
            paint.alpha = 130
            c.drawCircle(x, y, rb, paint)
        }
        paint.alpha = 255
        c.drawCircle(x, y, rb, s.line)
    }

    private fun iconPaint(w: Float): Paint {
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.alpha = 255
        paint.strokeWidth = w
        return paint
    }

    /** A still camera: body, lens and viewfinder bump. */
    private fun cameraIcon(c: Canvas, x: Float, y: Float, k: Float) {
        val p = iconPaint(k * 0.16f)
        c.drawRoundRect(x - k, y - k * 0.6f, x + k, y + k * 0.8f, k * 0.2f, k * 0.2f, p)
        c.drawCircle(x, y + k * 0.1f, k * 0.4f, p)
        c.drawLine(x - k * 0.4f, y - k * 0.6f, x - k * 0.2f, y - k * 0.9f, p)
        c.drawLine(x - k * 0.2f, y - k * 0.9f, x + k * 0.3f, y - k * 0.9f, p)
        c.drawLine(x + k * 0.3f, y - k * 0.9f, x + k * 0.5f, y - k * 0.6f, p)
    }

    /** A video camera: body and the lens horn. */
    private fun camcorderIcon(c: Canvas, x: Float, y: Float, k: Float) {
        val p = iconPaint(k * 0.16f)
        c.drawRoundRect(x - k, y - k * 0.6f, x + k * 0.35f, y + k * 0.6f, k * 0.2f, k * 0.2f, p)
        val path = android.graphics.Path().apply {
            moveTo(x + k * 0.35f, y - k * 0.15f); lineTo(x + k, y - k * 0.6f)
            lineTo(x + k, y + k * 0.6f); lineTo(x + k * 0.35f, y + k * 0.15f)
        }
        c.drawPath(path, p)
    }

    /** Two arrows chasing each other round a circle. */
    private fun flipIcon(c: Canvas, x: Float, y: Float, k: Float) {
        val p = iconPaint(k * 0.16f)
        val o = RectF(x - k * 0.8f, y - k * 0.8f, x + k * 0.8f, y + k * 0.8f)
        c.drawArc(o, 200f, 130f, false, p)
        c.drawArc(o, 20f, 130f, false, p)
        p.style = Paint.Style.FILL
        for (a in doubleArrayOf(330.0, 150.0)) {
            val rad = Math.toRadians(a)
            val tx = x + (k * 0.8f * Math.cos(rad)).toFloat()
            val ty = y + (k * 0.8f * Math.sin(rad)).toFloat()
            val d = Math.toRadians(a + 90)
            val ux = Math.cos(d).toFloat(); val uy = Math.sin(d).toFloat()
            val vx = Math.cos(rad).toFloat(); val vy = Math.sin(rad).toFloat()
            val h = k * 0.4f
            val path = android.graphics.Path().apply {
                moveTo(tx + ux * h, ty + uy * h)
                lineTo(tx + vx * h * 0.7f, ty + vy * h * 0.7f)
                lineTo(tx - vx * h * 0.7f, ty - vy * h * 0.7f)
                close()
            }
            c.drawPath(path, p)
        }
        p.style = Paint.Style.STROKE
    }

    /** The framing grid over the picture, [gw] by [gh] around ([cx], [cy]). */
    private fun drawGrid(c: Canvas, cx: Float, cy: Float, gw: Float, gh: Float) {
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.alpha = 120
        paint.strokeWidth = 1.5f
        val l = cx - gw / 2
        val t = cy - gh / 2
        when (grid) {
            1, 2 -> {
                val n = if (grid == 1) 3 else 6
                val m = if (grid == 1) 3 else 4
                for (i in 1 until n) c.drawLine(l + gw * i / n, t, l + gw * i / n, t + gh, paint)
                for (j in 1 until m) c.drawLine(l, t + gh * j / m, l + gw, t + gh * j / m, paint)
            }
            3 -> {
                val a = minOf(gw, gh) * 0.06f
                c.drawLine(cx - a, cy, cx + a, cy, paint)
                c.drawLine(cx, cy - a, cx, cy + a, paint)
                c.drawLine(l, t, l + gw, t + gh, paint)
                c.drawLine(l + gw, t, l, t + gh, paint)
                c.drawLine(l, cy, l + gw * 0.35f, cy, paint)
                c.drawLine(l + gw * 0.65f, cy, l + gw, cy, paint)
            }
        }
        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    // ------------------------------------------------------------ the settings panel

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        form.begin(r, s)
        form.choices(c, s, "PAGE     ", listOf("DEVICE", "NETWORK"), if (netPage) 1 else 0) { n -> netPage = n == 1; if (!netPage) ipFocus = -1; ctx.redraw(0) }
        if (netPage) return drawNetPage(c, r, s)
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
        form.choices(c, s, "GRID     ", GRID_NAMES, grid) { n -> pick { grid = n } }
        form.choices(c, s, "MODE     ", listOf("PHOTO", "VIDEO"), if (video) 1 else 0) { n -> pick { if (recorder == null) video = n == 1 } }
        form.choices(c, s, "TIMER    ", listOf("OFF", "3S", "10S"), listOf(0, 3, 10).indexOf(timer).coerceAtLeast(0)) { n -> pick { timer = listOf(0, 3, 10)[n] } }
        if (front) form.choices(c, s, "FRONT    ", listOf("MIRROR", "TRUE"), if (mirror) 0 else 1) { n -> pick { mirror = n == 0 } }
        form.text(c, "BIG VIEW SIZES COST SPEED ON AN OLD DEVICE; PHOTOS ARE ALWAYS THEIR OWN SIZE", s.dim)
    }

    private var netPage = false

    /** NETWORK: the cameras added so far, and a form to add a Hikvision one. */
    private fun drawNetPage(c: Canvas, r: RectF, s: ToolStyle) {
        val w = r.width() * 0.7f
        for ((n, cam) in ipcams.withIndex()) {
            val pw = if (netAuth.get(cam.key) != null) "" else "  (NO PASSWORD)"
            form.wideButton(c, s, "REMOVE ${cam.name}  ${cam.host}:${cam.port}$pw", false) {
                netAuth.forget(cam.key)
                ipcams = ipcams.filterIndexed { i, _ -> i != n }
                if (lens >= sortedIds().size) lens = 0
                info = null
                save()
                reopen()
                ctx.redraw(0)
            }
        }
        form.text(c, if (ipcams.isEmpty()) "ADD A HIKVISION CAMERA (SNAPSHOT OVER HTTP)" else "ADD ANOTHER", s.dim)
        form.field(c, s, "NAME  ", ipName, ipFocus == 0, w) { ipFocus = 0; ctx.showKeyboard() }
        form.field(c, s, "HOST  ", ipHost, ipFocus == 1, w) { ipFocus = 1; ctx.showKeyboard() }
        form.field(c, s, "PORT  ", ipPort, ipFocus == 2, w) { ipFocus = 2; ctx.showKeyboard() }
        form.field(c, s, "USER  ", ipUser, ipFocus == 3, w) { ipFocus = 3; ctx.showKeyboard() }
        form.field(c, s, "CHAN  ", ipChan, ipFocus == 4, w) { ipFocus = 4; ctx.showKeyboard() }
        form.field(c, s, "PASS  ", "*".repeat(ipPass.length), ipFocus == 5, w) { ipFocus = 5; ctx.showKeyboard() }
        form.wideButton(c, s, "ADD CAMERA", ipHost.isNotBlank()) { addIpCamera() }
        form.text(c, "THE PASSWORD IS KEPT ENCRYPTED BY THE KEYSTORE. PLAIN HTTP: USE A CAMERA ON YOUR OWN NETWORK.", s.dim)
    }

    private fun addIpCamera() {
        val host = ipHost.trim()
        if (host.isEmpty()) return say("A HOST OR ADDRESS IS NEEDED")
        val cam = com.example.datapad.ipcam.IpCamera(
            ipName.ifBlank { host }.take(24), host, (ipPort.toIntOrNull() ?: 80).coerceIn(1, 65535),
            ipUser.ifBlank { "admin" }, (ipChan.toIntOrNull() ?: 1).coerceIn(1, 64),
        )
        netAuth.put(cam.key, com.example.datapad.files.Login(cam.user, ipPass.toString(), ""), true)
        ipcams = ipcams.filter { it.key != cam.key || it.channel != cam.channel } + cam
        ipName = ""; ipHost = ""; ipPort = "80"; ipUser = "admin"; ipChan = "1"; ipPass.setLength(0); ipFocus = -1
        info = null
        save()
        say("ADDED ${cam.name}: PICK IT FROM THE CAMERA LIST")
    }

    override fun onText(text: String) {
        if (connectOpen) {
            for (ch in text) when (cFocus) {
                0 -> if (!ch.isWhitespace() && cAddr.length < 100) cAddr += ch
                1 -> if (!ch.isWhitespace() && cUser.length < 64) cUser += ch
                else -> if (cPass.length < 128) cPass.append(ch)
            }
            ctx.redraw(0)
            return
        }
        if (ipFocus < 0 || !netPage) return
        for (ch in text) when (ipFocus) {
            0 -> if (ipName.length < 24) ipName += ch
            1 -> if (!ch.isWhitespace() && ipHost.length < 100) ipHost += ch
            2 -> if (ch.isDigit() && ipPort.length < 5) ipPort += ch
            3 -> if (!ch.isWhitespace() && ipUser.length < 64) ipUser += ch
            4 -> if (ch.isDigit() && ipChan.length < 2) ipChan += ch
            else -> if (ipPass.length < 128) ipPass.append(ch)
        }
        ctx.redraw(0)
    }

    override fun onKey(keyCode: Int, ctrl: Boolean): Boolean {
        if (connectOpen) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_DEL -> when (cFocus) {
                    0 -> cAddr = cAddr.dropLast(1)
                    1 -> cUser = cUser.dropLast(1)
                    else -> if (cPass.isNotEmpty()) cPass.setLength(cPass.length - 1)
                }
                android.view.KeyEvent.KEYCODE_TAB -> cFocus = (cFocus + 1) % 3
                android.view.KeyEvent.KEYCODE_ENTER -> if (cFocus < 2) cFocus++ else connect()
                else -> return false
            }
            ctx.redraw(0)
            return true
        }
        if (ipFocus < 0 || !netPage) return false
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_DEL -> when (ipFocus) {
                0 -> ipName = ipName.dropLast(1)
                1 -> ipHost = ipHost.dropLast(1)
                2 -> ipPort = ipPort.dropLast(1)
                3 -> ipUser = ipUser.dropLast(1)
                4 -> ipChan = ipChan.dropLast(1)
                else -> if (ipPass.isNotEmpty()) ipPass.setLength(ipPass.length - 1)
            }
            android.view.KeyEvent.KEYCODE_TAB -> ipFocus = (ipFocus + 1) % 6
            android.view.KeyEvent.KEYCODE_ENTER -> if (ipFocus < 5) ipFocus++ else addIpCamera()
            else -> return false
        }
        ctx.redraw(0)
        return true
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
        private const val BURST_AFTER_MS = 450L
        private val GRID_NAMES = listOf("OFF", "THIRDS", "FINE", "CROSS")
    }
}
