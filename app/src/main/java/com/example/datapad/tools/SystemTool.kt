package com.example.datapad.tools

import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.io.File
import java.util.Locale

/**
 * Telemetry of the device itself: memory in use (the number and the graph),
 * CPU load and clock, and what the datapad itself costs in CPU.
 *
 * Android 8 closed /proc/stat to apps, so whole-device CPU load is shown only
 * where it can still be read; elsewhere the line says so rather than guess.
 * Clock speeds come from cpufreq, which most devices still expose. GPU load
 * is readable on almost none and is not attempted.
 *
 * Publishes: ramPct, ramUsedMb, cpuPct (where readable), cpuMHz (where
 * readable), appCpuPct.
 */
class SystemTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "SYSTEM"
    override val unit = "% RAM"
    override val sampleMs = 2_000L
    override val graphMin = 0f
    override val graphMax = 100f

    private val main = Handler(Looper.getMainLooper())
    private val am = ctx.app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val mem = ActivityManager.MemoryInfo()
    private val cores = Runtime.getRuntime().availableProcessors()

    private var lastStat: LongArray? = null
    private var statReadable = true
    private var lastAppCpu = 0L
    private var lastAppAt = 0L

    @Volatile
    private var ramPct = Float.NaN

    private val tick = object : Runnable {
        override fun run() {
            sample()
            main.postDelayed(this, sampleMs)
        }
    }

    override fun onRun(run: Boolean) {
        main.removeCallbacks(tick)
        if (run) {
            lastAppCpu = Process.getElapsedCpuTime()
            lastAppAt = SystemClock.elapsedRealtime()
            main.post(tick)
        }
    }

    private fun sample() {
        am.getMemoryInfo(mem)
        val total = mem.totalMem
        val used = total - mem.availMem
        val pct = if (total > 0) used * 100f / total else Float.NaN
        ramPct = pct
        val lines = ArrayList<String>()
        lines += String.format(Locale.US, "RAM %.1f / %.1f GB%s", used / GB, total / GB, if (mem.lowMemory) " LOW" else "")

        val load = cpuLoad()
        val mhz = cpuMHz()
        val cpu = StringBuilder("CPU ${cores}x")
        if (mhz != null) cpu.append(String.format(Locale.US, " %.2f GHz", mhz / 1000f))
        cpu.append(if (load != null) String.format(Locale.US, " LOAD %.0f%%", load) else " LOAD N/A")
        lines += cpu.toString()

        val now = SystemClock.elapsedRealtime()
        val app = Process.getElapsedCpuTime()
        val appPct = if (now > lastAppAt) (app - lastAppCpu) * 100f / ((now - lastAppAt) * cores) else 0f
        lastAppCpu = app
        lastAppAt = now
        lines += String.format(Locale.US, "DATAPAD %.1f%% CPU", appPct)
        lines += "UPTIME " + uptime(now)

        if (!pct.isNaN()) {
            ctx.publish("ramPct", Math.round(pct))
            ctx.publish("ramUsedMb", used / (1024 * 1024))
        }
        load?.let { ctx.publish("cpuPct", Math.round(it)) }
        mhz?.let { ctx.publish("cpuMHz", Math.round(it)) }
        ctx.publish("appCpuPct", Math.round(appPct * 10f) / 10f)
        report(pct, String.format(Locale.US, "%.0f", pct), lines)
    }

    /** Whole-device CPU busy %, from the change in /proc/stat since the last call. Null where closed. */
    private fun cpuLoad(): Float? {
        if (!statReadable) return null
        val now = try {
            val f = File("/proc/stat").bufferedReader().use { it.readLine() } ?: return null
            f.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }.toLongArray()
        } catch (_: Exception) {
            statReadable = false
            return null
        }
        if (now.size < 4) return null
        val prev = lastStat
        lastStat = now
        if (prev == null || prev.size != now.size) return null
        val idle = (now[3] + now.getOrElse(4) { 0 }) - (prev[3] + prev.getOrElse(4) { 0 })
        val all = now.sum() - prev.sum()
        return if (all > 0) (all - idle) * 100f / all else null
    }

    /** Average current clock of the online cores, MHz. Null where cpufreq is closed. */
    private fun cpuMHz(): Float? {
        var sum = 0L
        var n = 0
        for (k in 0 until cores) {
            val v = try {
                File("/sys/devices/system/cpu/cpu$k/cpufreq/scaling_cur_freq").readText().trim().toLongOrNull()
            } catch (_: Exception) {
                null
            } ?: continue
            sum += v
            n++
        }
        return if (n == 0) null else sum / n / 1000f
    }

    private fun uptime(ms: Long): String {
        val m = ms / 60_000
        val d = m / (60 * 24)
        val h = (m / 60) % 24
        return if (d > 0) String.format(Locale.US, "%dd %02d:%02d", d, h, m % 60)
        else String.format(Locale.US, "%02d:%02d", h, m % 60)
    }

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // A chip with pins; memory in use fills it from the bottom.
        val w = box.width()
        val chip = RectF(box.left + w * 0.22f, box.top + w * 0.22f, box.right - w * 0.22f, box.bottom - w * 0.22f)
        val p = ramPct
        if (status == null && !p.isNaN()) {
            val f = (p / 100f).coerceIn(0f, 1f)
            c.drawRect(chip.left, chip.bottom - chip.height() * f, chip.right, chip.bottom, s.fill)
        }
        c.drawRect(chip, stroke)
        val pins = 5
        for (k in 0 until pins) {
            val t = chip.left + chip.width() * (k + 0.5f) / pins
            val u = chip.top + chip.height() * (k + 0.5f) / pins
            c.drawLine(t, chip.top, t, box.top + w * 0.08f, stroke)
            c.drawLine(t, chip.bottom, t, box.bottom - w * 0.08f, stroke)
            c.drawLine(chip.left, u, box.left + w * 0.08f, u, stroke)
            c.drawLine(chip.right, u, box.right - w * 0.08f, u, stroke)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(tick)
    }

    private companion object {
        const val GB = 1024f * 1024f * 1024f
    }
}
