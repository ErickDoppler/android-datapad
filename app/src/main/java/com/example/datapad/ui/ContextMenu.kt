package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.RectF
import kotlin.math.ceil

/**
 * The long-press menu: a header naming the area, its items in as many columns
 * as the screen height needs, and, apart from the menu, a delete button for
 * the area that takes two taps (the first arms it, the second deletes).
 *
 * Opened under the finger that swiped out of the ring, offset so the finger is
 * not already on an item: the user can keep sliding onto an item and lift to
 * choose it, or lift first and tap. Submenus [reopen] in the same place.
 */
class ContextMenu(private val look: Look) {

    /** [color] draws the label in that colour instead of the theme's (the help entry). */
    data class Item(val id: String, val label: String, val enabled: Boolean = true, val color: Int? = null)

    var areaId = -1
        private set
    private var header = ""
    private var items: List<Item> = emptyList()

    /** Everything the menu was given; [items] is the page of it that fits the screen. */
    private var all: List<Item> = emptyList()
    private var page = 0

    val box = RectF()
    private var rowH = 0f
    private var headerH = 0f
    private var pad = 0f
    private var colW = 0f
    private var rows = 1

    private var anchorX = 0f
    private var anchorY = 0f
    private var viewW = 0
    private var viewH = 0
    private var canDelete = false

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
        this.canDelete = canDelete
        anchorX = x
        anchorY = y
        this.viewW = viewW
        this.viewH = viewH
        reopen(header, items)
    }

    /** Replaces the contents (a submenu, a toggled item) at the same place. */
    fun reopen(header: String, items: List<Item>) {
        all = items
        page = 0
        layout(header)
    }

    /** Shows the next page of a menu too long for the screen (the last page returns to the first). */
    fun nextPage() {
        page++
        layout(header)
    }

    private fun layout(header: String) {
        this.header = header
        val items = all
        pressed = -1
        deleteArmed = false

        pad = look.dp(14f)
        rowH = look.dp(48f)
        headerH = look.dp(36f)
        val margin = look.dp(8f)
        val gap = look.dp(24f)
        val deleteS = look.dp(44f)
        val deleteRoom = if (canDelete) deleteS + look.dp(10f) else 0f

        val textW = items.maxOfOrNull { look.text.measureText(it.label) } ?: 0f
        colW = textW + pad * 2
        val fitRows = ((viewH - 2 * margin - deleteRoom - headerH) / rowH).toInt().coerceAtLeast(1)
        // More columns than the screen holds: the rest goes on pages, each ending in MORE and the way back.
        val maxCols = ((viewW - 2 * margin) / colW).toInt().coerceAtLeast(1)
        val perPage = fitRows * maxCols
        var shown = items
        if (items.size > perPage && perPage > 3) {
            val back = items.lastOrNull { it.label.startsWith("< ") }
            val body = if (back != null) items - back else items
            val room = perPage - 1 - (if (back != null) 1 else 0)
            val pages = (body.size + room - 1) / room
            page %= pages
            shown = body.drop(page * room).take(room) +
                Item(MORE, "PAGE ${page + 1} OF $pages  MORE >") + listOfNotNull(back)
        }
        this.items = shown
        val cols = ceil(shown.size / fitRows.toFloat()).toInt().coerceAtLeast(1)
        rows = ceil(shown.size / cols.toFloat()).toInt().coerceAtLeast(1)
        val w = maxOf(colW * cols, look.textSmall.measureText(header) + pad * 2)
        if (w > colW * cols) colW = w / cols
        val h = headerH + rowH * rows

        // Below-right of the finger if it fits, otherwise mirrored; then clamped.
        var left = if (anchorX + gap + w <= viewW - margin) anchorX + gap else anchorX - gap - w
        var top = if (anchorY + gap + h <= viewH - margin) anchorY + gap else anchorY - gap - h
        left = left.coerceIn(margin, (viewW - margin - w).coerceAtLeast(margin))
        top = top.coerceIn(margin + deleteRoom, (viewH - margin - h).coerceAtLeast(margin + deleteRoom))
        box.set(left, top, left + w, top + h)

        deleteBox = if (canDelete) {
            // Its own button above the menu's right edge, apart from the items.
            RectF(box.right - deleteS, box.top - deleteRoom, box.right, box.top - deleteRoom + deleteS)
        } else null
    }

    companion object {
        /** The id of the item that turns to the next page; the desktop answers it with [nextPage]. */
        const val MORE = "~more"
    }

    fun itemAt(x: Float, y: Float): Int {
        if (!box.contains(x, y) || y < box.top + headerH) return -1
        val col = ((x - box.left) / colW).toInt()
        val row = ((y - box.top - headerH) / rowH).toInt()
        if (row >= rows) return -1
        val i = col * rows + row
        return if (i in items.indices) i else -1
    }

    fun item(i: Int): Item = items[i]

    fun inDelete(x: Float, y: Float): Boolean = deleteBox?.contains(x, y) == true

    /** First tap arms, second confirms. Returns true when the delete should happen. */
    fun tapDelete(): Boolean {
        if (deleteArmed) return true
        deleteArmed = true
        return false
    }

    private val tinted = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    fun draw(c: Canvas) {
        c.drawRect(box, look.panel)
        c.drawRect(box, look.panelLine)
        val fm = look.text.fontMetrics
        val base = (rowH - (fm.descent - fm.ascent)) / 2 - fm.ascent
        c.drawText(header, box.left + pad, box.top + (headerH - look.textSmall.textSize) / 2 +
            look.textSmall.textSize * 0.8f, look.textSmall)
        c.drawLine(box.left, box.top + headerH, box.right, box.top + headerH, look.panelLine)
        for ((i, it) in items.withIndex()) {
            val left = box.left + (i / rows) * colW
            val top = box.top + headerH + (i % rows) * rowH
            if (i == pressed && it.enabled) c.drawRect(left, top, left + colW, top + rowH, look.pressed)
            val paint = if (it.enabled) look.text else look.textDim
            val tint = it.color
            if (tint != null) {
                tinted.set(paint)
                tinted.color = tint
                c.drawText(it.label, left + pad, top + base, tinted)
            } else c.drawText(it.label, left + pad, top + base, paint)
        }
        for (col in 1 until ceil(items.size / rows.toFloat()).toInt()) {
            val x = box.left + col * colW
            c.drawLine(x, box.top + headerH, x, box.bottom, look.panelLine)
        }

        deleteBox?.let { d ->
            c.drawRect(d, look.panel)
            if (deleteArmed) {
                c.drawRect(d, look.dangerFill)
                val label = "TAP AGAIN TO DELETE"
                val tw = look.textDanger.measureText(label)
                c.drawText(label, d.left - tw - pad, d.centerY() + look.textDanger.textSize * 0.35f, look.textDanger)
            }
            c.drawRect(d, look.dangerLine)
            // A plain X, so it reads the same in every font.
            val inset = d.width() * 0.3f
            c.drawLine(d.left + inset, d.top + inset, d.right - inset, d.bottom - inset, look.dangerX)
            c.drawLine(d.right - inset, d.top + inset, d.left + inset, d.bottom - inset, look.dangerX)
        }
    }
}
