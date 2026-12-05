package com.example.datapad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.View

/**
 * The desktop surface. For now it is the blank black working area the vision
 * starts from; areas, the grid and the context menu are drawn here in the next
 * steps.
 */
class DesktopView(context: Context) : View(context) {

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = false
    }

    override fun onDraw(canvas: Canvas) {
        // Intentionally empty: black is the default working area.
    }
}
