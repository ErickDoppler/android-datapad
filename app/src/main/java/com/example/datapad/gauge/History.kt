package com.example.datapad.gauge

import kotlin.math.max

/**
 * A gauge's recent past: readings averaged into fixed time buckets in a ring,
 * so memory is bounded (24 h of 10 s buckets, ~100 KB) whatever the sample
 * rate, and any span up to that can be drawn without keeping raw samples.
 *
 * Times are milliseconds on a monotonic clock (elapsedRealtime), never wall
 * time: a clock change must not tear the graph. Thread-safe; pure Kotlin.
 */
class History(val bucketMs: Long = 10_000L, val capacity: Int = 8_640) {

    private val ids = LongArray(capacity) { -1L }
    private val sums = DoubleArray(capacity)
    private val counts = IntArray(capacity)
    private var oldestId = -1L
    private var newestId = -1L

    /** Bumped on every [add]; lets a drawer cache what it computed. */
    @Volatile
    var version = 0
        private set

    val spanMs: Long get() = bucketMs * capacity

    @Synchronized
    fun add(t: Long, v: Float) {
        if (v.isNaN() || t < 0) return
        val id = t / bucketMs
        if (newestId >= 0 && id < newestId - capacity + 1) return // older than the ring holds
        val i = (id % capacity).toInt()
        if (ids[i] != id) {
            ids[i] = id
            sums[i] = 0.0
            counts[i] = 0
        }
        sums[i] += v
        counts[i]++
        if (id > newestId) newestId = id
        oldestId = if (oldestId < 0) id else max(minOf(oldestId, id), newestId - capacity + 1)
        version++
    }

    @Synchronized
    fun clear() {
        ids.fill(-1L)
        oldestId = -1L
        newestId = -1L
        version++
    }

    /**
     * The history as text to keep across a restart: one "wall-clock ms,value" line per [resMs], the readings
     * of the last [maxAgeMs]. [nowElapsed] and [nowWall] are the same instant on the two clocks.
     */
    @Synchronized
    fun export(nowElapsed: Long, nowWall: Long, maxAgeMs: Long, resMs: Long = 60_000L): String {
        val sb = StringBuilder()
        if (newestId < 0) return ""
        val firstId = max(oldestId, (nowElapsed - maxAgeMs) / bucketMs)
        var id = max(firstId, 0L)
        var slot = Long.MIN_VALUE
        var sum = 0.0
        var count = 0
        fun flush() {
            if (count > 0) sb.append(slot * resMs + resMs / 2).append(',').append((sum / count).toFloat()).append('\n')
        }
        while (id <= newestId) {
            val i = (id % capacity).toInt()
            if (ids[i] == id && counts[i] > 0) {
                val wall = nowWall - (nowElapsed - (id * bucketMs + bucketMs / 2))
                val s = wall / resMs
                if (s != slot) { flush(); slot = s; sum = 0.0; count = 0 }
                sum += sums[i] / counts[i]
                count++
            }
            id++
        }
        flush()
        return sb.toString()
    }

    /** Takes back what [export] wrote; lines from the future or older than [maxAgeMs] are dropped. */
    fun import(text: String, nowElapsed: Long, nowWall: Long, maxAgeMs: Long) {
        for (line in text.lineSequence()) {
            val k = line.indexOf(',')
            if (k <= 0) continue
            val wall = line.substring(0, k).toLongOrNull() ?: continue
            val v = line.substring(k + 1).toFloatOrNull() ?: continue
            val age = nowWall - wall
            if (age < 0 || age > maxAgeMs) continue
            add(nowElapsed - age, v)
        }
    }

    /** Start of the oldest bucket still held, or null when empty. */
    @Synchronized
    fun oldest(): Long? = if (oldestId < 0) null else oldestId * bucketMs

    /**
     * The span ending at [now] cut into [n] equal columns, each the average of
     * the buckets whose middle falls in it; NaN where there was nothing.
     */
    @Synchronized
    fun series(now: Long, spanMs: Long, n: Int): FloatArray {
        val out = FloatArray(n) { Float.NaN }
        if (n <= 0 || spanMs <= 0 || newestId < 0) return out
        val start = now - spanMs
        val s = DoubleArray(n)
        val c = IntArray(n)
        val last = now / bucketMs
        val first = max(start / bucketMs, last - capacity + 1)
        var id = first
        while (id <= last) {
            val i = (id % capacity).toInt()
            if (id >= 0 && ids[i] == id && counts[i] > 0) {
                val mid = id * bucketMs + bucketMs / 2
                if (mid in start..now) {
                    val col = ((mid - start) * n / spanMs).toInt().coerceIn(0, n - 1)
                    s[col] += sums[i]
                    c[col] += counts[i]
                }
            }
            id++
        }
        for (k in 0 until n) if (c[k] > 0) out[k] = (s[k] / c[k]).toFloat()
        return out
    }

    /** Average of every reading in [from, to), or NaN if none. */
    @Synchronized
    fun average(from: Long, to: Long): Float {
        if (to <= from || newestId < 0) return Float.NaN
        var s = 0.0
        var c = 0
        val first = max(from / bucketMs, newestId - capacity + 1)
        var id = first
        val last = (to - 1) / bucketMs
        while (id <= last) {
            val i = (id % capacity).toInt()
            if (id >= 0 && ids[i] == id) {
                s += sums[i]
                c += counts[i]
            }
            id++
        }
        return if (c == 0) Float.NaN else (s / c).toFloat()
    }

    /**
     * Change per [perMs], from the oldest data inside [lookbackMs] to now,
     * each end averaged over [windowMs]. Null until at least [minAgeMs] of
     * history exists — a barometer trend over five minutes is noise.
     */
    fun rate(now: Long, lookbackMs: Long, windowMs: Long, minAgeMs: Long, perMs: Long): Float? {
        val old = oldest() ?: return null
        val t0 = max(old, now - lookbackMs)
        val age = now - t0
        if (age < minAgeMs) return null
        val a = average(t0, t0 + windowMs)
        val b = average(now - windowMs, now + 1)
        if (a.isNaN() || b.isNaN()) return null
        val dt = (now - windowMs / 2) - (t0 + windowMs / 2)
        if (dt <= 0) return null
        return (b - a) * perMs / dt
    }
}
