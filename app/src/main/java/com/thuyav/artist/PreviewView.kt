package com.thuyav.artist

import android.content.Context
import android.graphics.Canvas
import android.view.View
import kotlin.math.min

/** Shows the video as it will look, following the song while it plays. */
class PreviewView(context: Context) : View(context) {
    var scene: Scene? = null
    var timeSource: () -> Double = { 0.0 }
    var playing = false
        set(value) {
            field = value
            invalidate()
        }

    private val renderer = FrameRenderer()

    override fun onDraw(canvas: Canvas) {
        val s = scene ?: return
        val sc = min(width / OUT_W.toFloat(), height / OUT_H.toFloat())
        canvas.save()
        canvas.translate((width - OUT_W * sc) / 2f, (height - OUT_H * sc) / 2f)
        canvas.scale(sc, sc)
        canvas.clipRect(0, 0, OUT_W, OUT_H)
        renderer.draw(canvas, OUT_W, OUT_H, timeSource(), s)
        canvas.restore()
        if (playing) postInvalidateOnAnimation()
    }
}
