package com.example.datapad.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import com.example.datapad.tool.Tool

/** Where a tool's moving picture goes: inside [box], and never outside its area's [clip]. */
class VideoSlot(val areaId: Int, val tool: Tool, val box: Rect, val clip: Path)

/**
 * The pictures of the tools that play video, one surface each, laid over the
 * desktop. It takes no touches: they reach the desktop underneath. While a
 * menu or a panel is up the pictures are hidden, not torn down. Main thread.
 */
@SuppressLint("ViewConstructor")
class VideoLayer(context: Context) : FrameLayout(context) {

    private class Screen(val tool: Tool, val view: TextureView) {
        var surface: Surface? = null
        var clip = Path()
        val box = Rect()
    }

    private val screens = HashMap<Int, Screen>()

    fun show(slots: List<VideoSlot>, visible: Boolean) {
        visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (!visible) return
        val wanted = slots.associateBy { it.areaId }
        for ((id, s) in screens.entries.toList()) {
            if (wanted[id]?.tool !== s.tool) {
                screens.remove(id)
                drop(s)
            }
        }
        for (slot in slots) {
            val s = screens.getOrPut(slot.areaId) { make(slot) }
            s.clip = slot.clip
            if (s.box != slot.box) {
                s.box.set(slot.box)
                s.view.layoutParams = LayoutParams(slot.box.width(), slot.box.height()).apply {
                    leftMargin = slot.box.left
                    topMargin = slot.box.top
                }
            }
        }
    }

    private fun make(slot: VideoSlot): Screen {
        val view = TextureView(context)
        val screen = Screen(slot.tool, view)
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, width: Int, height: Int) {
                val surface = Surface(t)
                screen.surface = surface
                screen.tool.onSurface(surface)
            }

            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                release(screen)
                return true
            }

            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
        }
        addView(view, LayoutParams(1, 1))
        return screen
    }

    private fun release(s: Screen) {
        val surface = s.surface ?: return
        s.surface = null
        s.tool.onSurface(null)
        surface.release()
    }

    private fun drop(s: Screen) {
        release(s)
        removeView(s.view)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val clip = screens.values.firstOrNull { it.view === child }?.clip ?: return super.drawChild(canvas, child, drawingTime)
        canvas.save()
        canvas.clipPath(clip)
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        return more
    }
}
