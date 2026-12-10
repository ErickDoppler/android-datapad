package com.example.datapad.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.datapad.camera.CameraMath
import com.example.datapad.depth.DepthMath
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.TouchKind
import com.example.datapad.tool.ToolStyle
import com.example.datapad.nav.DistanceUnit
import com.example.datapad.nav.Units
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Distance by the depth (time-of-flight) camera some phones carry beside the main lens (Samsung DepthVision, Pixel 4,
 * LG, OPPO, Huawei...). Camera2 hides it from ordinary apps, so this looks for a DEPTH16 stream the way android-depth-cam
 * does: listed cameras, then the physical cameras behind a logical one, then hidden numeric ids. The view is the depth
 * image coloured near to far; a crosshair reads the distance (median of a small window, so noise and holes do not
 * show). Tap or drag to move the crosshair.
 *
 * With no depth camera it says so. Nothing is drawn that the sensor did not measure.
 *
 * Publishes: `distance` (metres, 2 decimals) while a reading is held.
 */
class DistanceTool(ctx: ToolContext) : Tool(ctx) {

    private class Source(val cameraId: String, val physicalId: String?)

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var generation = 0

    private val frameLock = Any()
    private var frame: Bitmap? = null
    private var pixels = IntArray(0)
    @Volatile private var frameTurn = 0

    @Volatile private var status: String? = "WAITING"
    @Volatile private var distMm = 0f
    private var rangeMin = 0f
    private var rangeMax = 0f
    private var rangeInit = false
    @Volatile private var nearMm = 0
    @Volatile private var farMm = 0
    private var sensorOrientation = 90
    private var front = false

    private var cfg: JSONObject = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
    private val feet get() = Units.distance != DistanceUnit.METRIC
    private val palette get() = cfg.optInt("palette", 0).coerceIn(0, LUTS.size - 1)
    @Volatile private var pu = cfg.optDouble("u", 0.5).toFloat()
    @Volatile private var pv = cfg.optDouble("v", 0.5).toFloat()

    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shown: RectF? = null

    // ------------------------------------------------------------------ camera

    private fun permitted() =
        ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private val manager get() = ctx.app.getSystemService(CameraManager::class.java)

    private fun characteristics(id: String): CameraCharacteristics? = try {
        manager.getCameraCharacteristics(id)
    } catch (_: Throwable) {
        null // OEMs throw many things for an id that is not theirs
    }

    private fun depthSizes(id: String) =
        characteristics(id)?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.DEPTH16)?.takeIf { it.isNotEmpty() }

    /** Depth streams in preference order. Slow on some phones: off the main thread. */
    private fun findSources(): List<Source> {
        val out = ArrayList<Source>()
        val covered = HashSet<String>()
        val listed = try { manager.cameraIdList.toList() } catch (_: Throwable) { emptyList() }
        for (id in listed) if (depthSizes(id) != null) { out += Source(id, null); covered += id }
        for (id in listed) {
            val physical = try { characteristics(id)?.physicalCameraIds ?: emptySet() } catch (_: Throwable) { emptySet() }
            for (pid in physical) {
                if (pid in covered || depthSizes(pid) == null) continue
                covered += pid
                out += if (pid in listed) Source(pid, null) else Source(id, pid)
            }
        }
        for (n in 0..79) {
            val id = n.toString()
            if (id in listed || id in covered) continue
            if (depthSizes(id) != null) { out += Source(id, null); covered += id }
        }
        return out
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) open() else close("STOPPED")
    }

    override fun onPermissionsChanged() {
        if (state.run == Run.RUNNING) { close("WAITING"); open() }
        ctx.redraw(0)
    }

    private fun open() {
        if (thread != null) return
        if (!ctx.app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) { status = "NO CAMERA"; return }
        if (!permitted()) { status = "NO PERMISSION - MENU: ALLOW CAMERA"; return }
        status = "LOOKING FOR THE DEPTH CAMERA"
        val gen = ++generation
        val t = HandlerThread("datapad-depth").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        h.post { start(gen, h) }
    }

    @SuppressLint("MissingPermission") // checked in open()
    private fun start(gen: Int, h: Handler) {
        val sources = findSources()
        if (gen != generation) return
        val src = sources.firstOrNull()
        if (src == null) { fail(gen, "NO DEPTH CAMERA ON THIS DEVICE"); return }
        val id = src.physicalId ?: src.cameraId
        val ch = characteristics(id)
        sensorOrientation = ch?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        front = ch?.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val size = depthSizes(id)?.maxByOrNull { it.width * it.height }
        if (size == null) { fail(gen, "NO DEPTH CAMERA ON THIS DEVICE"); return }
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.DEPTH16, 2)
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try { if (gen == generation) colorize(img) } finally { img.close() }
        }, h)
        reader = r
        try {
            manager.openCamera(src.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    if (gen != generation) { cam.close(); return }
                    device = cam
                    session(gen, h, cam, r, src.physicalId)
                }
                override fun onDisconnected(cam: CameraDevice) { cam.close(); if (gen == generation) fail(gen, "CAMERA TAKEN - GO AGAIN") }
                override fun onError(cam: CameraDevice, error: Int) { cam.close(); if (gen == generation) fail(gen, "CAMERA ERROR $error") }
            }, h)
        } catch (_: Throwable) {
            fail(gen, "CAMERA UNAVAILABLE")
        }
    }

    private fun session(gen: Int, h: Handler, cam: CameraDevice, r: ImageReader, physicalId: String?) {
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (gen != generation) { s.close(); return }
                session = s
                try {
                    val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    req.addTarget(r.surface)
                    s.setRepeatingRequest(req.build(), null, h)
                    status = null
                } catch (_: Exception) { fail(gen, "CAMERA ERROR") }
            }
            override fun onConfigureFailed(s: CameraCaptureSession) = fail(gen, "CAMERA WOULD NOT START")
        }
        try {
            val oc = OutputConfiguration(r.surface).apply { if (physicalId != null) setPhysicalCameraId(physicalId) }
            cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(oc), { run -> h.post(run) }, cb))
        } catch (_: Throwable) { fail(gen, "CAMERA ERROR") }
    }

    private fun fail(gen: Int, why: String) {
        if (gen != generation) return
        main.post { if (gen == generation) { close(why) } }
    }

    private fun close(why: String?) {
        generation++
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        session = null; device = null; reader = null
        thread?.quitSafely(); thread = null; handler = null
        status = why
        synchronized(frameLock) { frame = null }
        distMm = 0f
        rangeInit = false
        ctx.redraw(0)
    }

    override fun onDestroy() = close(null)

    // ------------------------------------------------------------------ frames

    private fun colorize(img: Image) {
        val w = img.width; val h = img.height
        val plane = img.planes[0]
        val stride = plane.rowStride / 2
        val sb = plane.buffer.asShortBuffer()
        val data = ShortArray(sb.remaining()).also { sb.get(it) }
        // The frame's real depth extent, smoothed, so the palette spans what is in view.
        var lo = Int.MAX_VALUE; var hi = 0
        for (y in 0 until h) for (x in 0 until w) {
            val m = DepthMath.mm(data[y * stride + x].toInt() and 0xFFFF)
            if (m > 0) { if (m < lo) lo = m; if (m > hi) hi = m }
        }
        if (hi > 0) {
            if (!rangeInit) { rangeMin = lo.toFloat(); rangeMax = hi.toFloat(); rangeInit = true }
            else { rangeMin += ALPHA * (lo - rangeMin); rangeMax += ALPHA * (hi - rangeMax) }
        }
        val span = max(rangeMax - rangeMin, MIN_SPAN_MM)
        val k = 255f / span
        val lut = LUTS[palette]
        if (pixels.size != w * h) pixels = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val m = DepthMath.mm(data[y * stride + x].toInt() and 0xFFFF)
            pixels[y * w + x] = if (m == 0) lut[255] else lut[((m - rangeMin) * k).toInt().coerceIn(0, 255)]
        }
        // The crosshair, in raw-frame coordinates.
        val (rx, ry) = DepthMath.toRaw(frameTurn, pu, pv)
        val d = DepthMath.median(data, w, h, stride, (rx * (w - 1)).toInt(), (ry * (h - 1)).toInt(), max(2, w / 40))
        distMm = when {
            d <= 0 -> 0f
            distMm <= 0f -> d.toFloat()
            else -> distMm + (d - distMm) * 0.35f
        }
        nearMm = if (hi > 0) lo else 0
        farMm = hi
        synchronized(frameLock) {
            val b = frame?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.setPixels(pixels, 0, w, 0, 0, w, h)
            frame = b
        }
        frameTurn = CameraMath.rotationFor(sensorOrientation, CameraMath.degrees(DisplayRotation.rotation), front)
        if (d > 0) ctx.publish("distance", Math.round(distMm) / 1000.0)
        ctx.redraw(50)
    }

    // ------------------------------------------------------------------ touch and menu

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        val s = shown ?: return false
        pu = ((x - s.left) / s.width()).coerceIn(0f, 1f)
        pv = ((y - s.top) / s.height()).coerceIn(0f, 1f)
        if (kind == TouchKind.TAP || kind == TouchKind.DRAG_END) {
            cfg.put("u", pu.toDouble()); cfg.put("v", pv.toDouble())
            ctx.saveConfig(cfg.toString())
        }
        ctx.redraw(0)
        return true
    }

    override fun menuItems(): List<Pair<String, String>> = buildList {
        if (!permitted()) add("allow" to "ALLOW CAMERA")
        add("unit" to Units.distanceItem())
        add("palette" to "PALETTE: ${NAMES[palette]}")
        add("centre" to "CROSSHAIR TO CENTRE")
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "allow" -> if (!ctx.askPermissions(Manifest.permission.CAMERA)) status = "OPEN THE DESKTOP TO ALLOW"
            "unit" -> Units.setDistance(Units.distance.next())
            "palette" -> save("palette", (palette + 1) % LUTS.size)
            "centre" -> { pu = 0.5f; pv = 0.5f; cfg.put("u", 0.5); cfg.put("v", 0.5); ctx.saveConfig(cfg.toString()) }
        }
        ctx.redraw(0)
        return false
    }

    private fun save(key: String, v: Any) { cfg.put(key, v); ctx.saveConfig(cfg.toString()) }

    // ------------------------------------------------------------------ drawing

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val why = status
        shown = null
        var got = false
        synchronized(frameLock) {
            val f = frame
            if (f != null && why == null) {
                val turn = frameTurn
                val quarter = turn % 180 != 0
                val iw = if (quarter) f.height else f.width
                val ih = if (quarter) f.width else f.height
                val k = min(r.width() / iw, r.height() / ih)
                matrix.reset()
                matrix.postTranslate(-f.width / 2f, -f.height / 2f)
                matrix.postRotate(turn.toFloat())
                matrix.postScale(k, k)
                matrix.postTranslate(r.centerX(), r.centerY())
                c.save()
                c.clipRect(r)
                c.drawBitmap(f, matrix, null)
                c.restore()
                shown = RectF(r.centerX() - iw * k / 2, r.centerY() - ih * k / 2, r.centerX() + iw * k / 2, r.centerY() + ih * k / 2)
                got = true
            }
        }
        if (!got) {
            val t = why ?: "WAITING"
            c.save()
            c.clipRect(r)
            shrunk(c, "DISTANCE", r.left + pad, r.top + pad - s.dim.ascent(), r.width() - pad * 2, s.dim, Paint.Align.LEFT)
            shrunk(c, t, r.centerX(), r.centerY(), r.width() - pad * 2, s.dim, Paint.Align.CENTER)
            c.restore()
            return
        }
        val box = shown ?: return
        val px = box.left + pu * box.width()
        val py = box.top + pv * box.height()
        val arm = s.text.textSize * 1.2f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(2f, s.text.textSize * 0.1f)
        paint.color = Color.WHITE
        c.drawCircle(px, py, arm * 0.5f, paint)
        c.drawLine(px - arm, py, px - arm * 0.25f, py, paint); c.drawLine(px + arm * 0.25f, py, px + arm, py, paint)
        c.drawLine(px, py - arm, px, py - arm * 0.25f, paint); c.drawLine(px, py + arm * 0.25f, px, py + arm, paint)
        // The reading, on a plate so any palette leaves it legible.
        val d = distMm
        val text = if (d > 0f) DepthMath.format(d, feet) else "NO READING"
        // Both texts shrink to the picture, and the reading is never taller than a fifth of it.
        val avail = box.width() - pad * 4
        val tp = Paint(s.big)
        tp.textSize = min(s.big.textSize, box.height() / 5f / 1.4f)
        if (tp.measureText(text) > avail) tp.textSize *= avail / tp.measureText(text)
        val w = tp.measureText(text)
        val plate = RectF(box.left + pad, box.top + pad, box.left + pad + w + pad * 2, box.top + pad + tp.textSize * 1.4f)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(170, 0, 0, 0)
        c.drawRoundRect(plate, 10f, 10f, paint)
        c.drawText(text, plate.left + pad, plate.bottom - tp.textSize * 0.28f, tp)
        if (nearMm > 0) {
            val line = "VIEW " + DepthMath.format(nearMm.toFloat(), feet) + " - " + DepthMath.format(farMm.toFloat(), feet)
            val dp = Paint(s.dim)
            if (dp.measureText(line) > avail) dp.textSize *= avail / dp.measureText(line)
            val lw = dp.measureText(line)
            paint.color = Color.argb(170, 0, 0, 0)
            c.drawRoundRect(RectF(box.left + pad, box.bottom - pad - dp.textSize * 1.6f, box.left + pad * 3 + lw, box.bottom - pad), 8f, 8f, paint)
            c.drawText(line, box.left + pad * 2, box.bottom - pad - dp.textSize * 0.4f, dp)
        }
    }

    private fun shrunk(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint, align: Paint.Align) {
        val p = Paint(from)
        p.textAlign = align
        val w = p.measureText(text)
        if (w > maxW && maxW > 2f) p.textSize *= maxW / w
        c.drawText(text, x, base, p)
    }

    private companion object {
        const val MIN_SPAN_MM = 150f
        const val ALPHA = 0.25f
        val NAMES = listOf("RAINBOW", "WHITE CLOSE", "BLACK CLOSE", "GREEN")
        val LUTS: List<IntArray> by lazy {
            listOf(
                IntArray(256) { Color.HSVToColor(floatArrayOf(270f * it / 255f, 1f, 1f)) },
                IntArray(256) { val v = 255 - it; Color.rgb(v, v, v) },
                IntArray(256) { Color.rgb(it, it, it) },
                IntArray(256) { Color.rgb(0, 255 - it * 3 / 4, (70 * (255 - it)) / 255) },
            )
        }
    }
}
