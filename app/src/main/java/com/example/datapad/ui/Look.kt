package com.example.datapad.ui

import android.content.res.Resources
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import com.example.datapad.desk.Theme

/**
 * Paints of the desktop chrome. Sizes are fixed here; colours all come from
 * the user's [Theme] through [apply], which recolours these same Paint
 * objects so everything holding one follows.
 */
class Look(private val res: Resources) {

    var accent = Theme.DEFAULT_MAIN
        private set
    var background = Theme.DEFAULT_BACKGROUND
        private set
    val danger = Color.rgb(0xFF, 0x2A, 0x6D)

    fun dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, res.displayMetrics)
    fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, res.displayMetrics)

    /** Borders between areas. */
    val frame = Paint().apply {
        color = Color.rgb(0x0E, 0x55, 0x60)
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
    }

    /** Fill and outline of the area a menu or a split acts on. */
    val targetFill = Paint().apply { color = Color.argb(28, 0x00, 0xE5, 0xFF) }
    val targetLine = Paint().apply {
        color = accent
        strokeWidth = dp(1.5f)
        style = Paint.Style.STROKE
    }

    /** The hold-progress arc and the armed ring. */
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        strokeWidth = dp(3f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    val ringFaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 0x00, 0xE5, 0xFF)
        strokeWidth = dp(1.5f)
        style = Paint.Style.STROKE
    }

    /** Draw Split: the base grid, the brush grid and the drawn cells. */
    val gridBase = Paint().apply {
        color = Color.rgb(0x0A, 0x2C, 0x32)
        strokeWidth = 1f
    }
    val gridBrush = Paint().apply {
        color = Color.rgb(0x1B, 0x70, 0x7C)
        strokeWidth = dp(1f)
    }
    val drawnCell = Paint().apply { color = Color.argb(120, 0x00, 0xE5, 0xFF) }
    val outsideShade = Paint().apply { color = Color.argb(150, 0, 0, 0) }

    /** Menus, hints and messages. */
    val panel = Paint().apply { color = Color.argb(235, 0x03, 0x10, 0x14) }
    val panelLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
    }
    val pressed = Paint().apply { color = Color.argb(70, 0x00, 0xE5, 0xFF) }

    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        color = accent
        textSize = sp(16f)
    }
    val textDim = Paint(text).apply { color = Color.rgb(0x2F, 0x6A, 0x72) }
    val textSmall = Paint(text).apply { textSize = sp(12f) }
    val textDanger = Paint(text).apply { color = danger }
    val dangerLine = Paint(panelLine).apply { color = danger }
    val dangerFill = Paint().apply { color = Color.argb(80, 0xFF, 0x2A, 0x6D) }
    val dangerX = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = danger
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
    }

    init {
        apply(Theme())
    }

    /** Recolours every paint from [t]. Sizes and styles are untouched. */
    fun apply(t: Theme) {
        accent = t.main
        background = t.background
        frame.color = t.frameLine
        targetFill.color = Theme.withAlpha(t.main, 28)
        targetLine.color = t.main
        ring.color = t.main
        ringFaint.color = Theme.withAlpha(t.main, 70)
        gridBase.color = t.gridBase
        gridBrush.color = t.gridBrush
        drawnCell.color = Theme.withAlpha(t.main, 120)
        outsideShade.color = Theme.withAlpha(t.background, 150)
        panel.color = Theme.withAlpha(t.panel, 235)
        panelLine.color = t.main
        pressed.color = Theme.withAlpha(t.main, 70)
        text.color = t.main
        textDim.color = t.dim
        textSmall.color = t.main
    }
}
