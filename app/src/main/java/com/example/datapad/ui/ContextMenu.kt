package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.RectF

/**
 * The long-press menu: a header naming the area, a column of items, and, apart
 * from the menu, a delete button for the area that needs two taps (the first
 * arms it, the second deletes).
 *
 * Opened under the finger that swiped out of the ring, offset so the finger is
 * not already on an item: the user can keep sliding onto an item and lift to
 * choose it, or lift first and tap.
 */
class ContextMenu(private val look: Look) {

    data class Item(val id: String, val label: String, val enabled: Boolean = true)

    var areaId = -1
        private set
    private var header = ""
    private var items: List<Item> = emptyList()

    val box = RectF()
    private var rowH = 0f
    private var headerH = 0f
    private var pad = 0f

    /** Null when the area cannot be deleted (it is the only one). */
    var deleteBox: RectF? = null
        private set
    var deleteArmed = false
        private set

    /** The item under the finger, or -1. */
    var pressed = -1

    fun open(areaId: Int, header: String, items: List<Item>, canDelete: Boolean,
             x: Float, y: Float, viewW: Int, viewH: Int) {
        this.areaId = areaId
        this.header = header
        this.items = items
        pressed = -1
        deleteArmed = false

        pad = look.dp(14f)
        rowH = look.dp(48f)
        headerH = look.dp(36f)
        val textW = (items.map { it.label } + header).maxOf { look.text.measureText(it) }
        val w = textW + pad * 2
        val h = headerH + rowH * items.size
        val gap = look.dp(24f)
        val margin = look.dp(8f)

        // Below-right of the finger if it fits, otherwise mirrored; then clamped.
        var left = if (x + gap + w <= viewW - margin) x + gap else x - gap - w
        var top = if (y + gap + h <= viewH - margin) y + gap else y - gap - h
        left = left.coerceIn(margin, (viewW - margin - w).coerceAtLeast(margin))
        top = top.coerceIn(margin + rowH, (viewH - margin - h).coerceAtLeast(margin))
        box.set(left, top, left + w, top + h)

        deleteBox = if (canDelete) {
            val s = look.dp(44f)
            // Its own button above the menu's right edge, apart from the items.
            RectF(box.right - s, box.top - s - look.dp(10f), box.right, box.top - look.dp(10f))
        } else null
    }

    fun itemAt(x: Float, y: Float): Int {
        if (!box.contains(x, y)) return -1
        val i = ((y - box.top - headerH) / rowH).toInt()
        return if (y >= box.top + headerH && i in items.indices) i else -1
    }

    fun item(i: Int): Item = items[i]

    fun inDelete(x: Float, y: Float): Boolean = deleteBox?.contains(x, y) == true

    /** First tap arms, second confirms. Returns true when the delete should happen. */
    fun tapDelete(): Boolean {
        if (deleteArmed) return true
        deleteArmed = true
        return false
    }

    fun draw(c: Canvas) {
        c.drawRect(box, look.panel)
        c.drawRect(box, look.panelLine)
        val fm = look.text.fontMetrics
        val base = (rowH - (fm.descent - fm.ascent)) / 2 - fm.ascent
        c.drawText(header, box.left + pad, box.top + (headerH - look.textSmall.textSize) / 2 +
            look.textSmall.textSize * 0.8f, look.textSmall)
        c.drawLine(box.left, box.top + headerH, box.right, box.top + headerH, look.panelLine)
        for ((i, it) in items.withIndex()) {
            val top = box.top + headerH + i * rowH
            if (i == pressed && it.enabled) c.drawRect(box.left, top, box.right, top + rowH, look.pressed)
            c.drawText(it.label, box.left + pad, top + base, if (it.enabled) look.text else look.textDim)
        }

        deleteBox?.let { d ->
            c.drawRect(d, look.panel)
            if (deleteArmed) {
                c.drawRect(d, look.dangerFill)
                val label = "TAP AGAIN TO DELETE"
                val tw = look.textDanger.measureText(label)
                c.drawText(label, (d.right - tw).coerceAtLeast(look.dp(8f)), d.top - look.dp(8f), look.textDanger)
            }
            c.drawRect(d, look.dangerLine)
            // A plain X, so it reads the same in every font.
            val inset = d.width() * 0.3f
            c.drawLine(d.left + inset, d.top + inset, d.right - inset, d.bottom - inset, look.dangerX)
            c.drawLine(d.right - inset, d.top + inset, d.left + inset, d.bottom - inset, look.dangerX)
        }
    }
}
