package com.thuyav.artist

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

const val OUT_W = 720
const val OUT_H = 1280

class Sprite(val bitmap: Bitmap)

class Scene(
    val backgrounds: List<Bitmap>,
    val characters: List<Sprite>,
    val clock: BeatClock,
    val zoom: Boolean,
    val shake: Boolean,
)

/** Tells where a moment falls between the song's beats. */
class BeatClock(private val beats: DoubleArray) {
    class Pos(val index: Int, val phase: Double, val interval: Double)

    /** Typical time between two beats, in seconds. */
    val interval: Double = run {
        if (beats.size < 2) 0.5
        else {
            val d = DoubleArray(beats.size - 1) { beats[it + 1] - beats[it] }
            d.sort()
            max(0.2, d[d.size / 2])
        }
    }

    fun at(t: Double): Pos {
        if (beats.size < 2) return grid(t, 0.0, 0, 0.5)
        val last = beats.size - 1
        if (t < beats[0]) return grid(t, beats[0], 0, beats[1] - beats[0])
        if (t >= beats[last]) return grid(t, beats[last], last, beats[last] - beats[last - 1])
        var lo = 0
        var hi = last
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (beats[mid] <= t) lo = mid else hi = mid
        }
        val iv = max(0.05, beats[lo + 1] - beats[lo])
        return Pos(lo, ((t - beats[lo]) / iv).coerceIn(0.0, 1.0), iv)
    }

    private fun grid(t: Double, origin: Double, baseIndex: Int, interval: Double): Pos {
        val iv = max(0.2, interval)
        val x = (t - origin) / iv
        val k = floor(x)
        return Pos(baseIndex + k.toInt(), x - k, iv)
    }
}

/** Draws one video frame. Used by both the preview and the MP4 export. */
class FrameRenderer {
    companion object {
        /** A shot lasts at least this long before the next cut (cuts stay on the beat). */
        const val MIN_SHOT_SEC = 2.5

        /** How many beats one shot lasts: 4, or 8 for fast songs, so a shot is about 3-4 s. */
        fun beatsPerShot(clock: BeatClock): Int {
            var k = 4
            while (k * clock.interval < MIN_SHOT_SEC && k < 32) k *= 2
            return k
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val m = Matrix()

    fun draw(canvas: Canvas, w: Int, h: Int, t: Double, s: Scene) {
        canvas.drawColor(Color.BLACK)
        val pos = s.clock.at(t)
        val since = pos.phase * pos.interval
        val k = beatsPerShot(s.clock)
        val shot = Math.floorDiv(pos.index, k)
        // 0 at the cut, 1 just before the next cut
        val q = ((Math.floorMod(pos.index, k) + pos.phase) / k).toFloat()

        // Camera: the whole frame slowly zooms in and pans a little; each cut starts a new move.
        canvas.save()
        if (s.zoom) {
            val dir = if (Math.floorMod(shot, 2) == 0) 1f else -1f
            val cs = 1f + 0.10f * q
            val px = w * 0.03f * dir * (q - 0.5f)
            val py = h * 0.012f * (q - 0.5f)
            canvas.translate(w / 2f + px, h / 2f + py)
            canvas.scale(cs, cs)
            canvas.translate(-w / 2f, -h / 2f)
        }

        // Background: changes on the cut, shake on the beat.
        if (s.backgrounds.isNotEmpty()) {
            val bg = s.backgrounds[Math.floorMod(shot, s.backgrounds.size)]
            // a little bigger than the frame so the pan never shows an edge
            var scale = max(w.toFloat() / bg.width, h.toFloat() / bg.height) * 1.08f
            var dx = 0f
            var dy = 0f
            if (s.shake) {
                val env = exp(-since / 0.12)
                dx = (w * 0.025 * env * sin(2 * PI * 11 * since)).toFloat()
                dy = (w * 0.018 * env * sin(2 * PI * 13 * since + 1.3)).toFloat()
                scale *= (1.05f + 0.03f * env.toFloat())
            }
            m.reset()
            m.postTranslate(-bg.width / 2f, -bg.height / 2f)
            m.postScale(scale, scale)
            m.postTranslate(w / 2f + dx, h / 2f + dy)
            canvas.drawBitmap(bg, m, paint)
        }

        drawGroup(canvas, w, h, s.characters)
        canvas.restore()
    }

    /**
     * Characters stand big and overlapping as one group: one row for 1-2 characters,
     * otherwise a back row and a front row. The middle ones are drawn last, so they sit on top.
     */
    private fun drawGroup(canvas: Canvas, w: Int, h: Int, list: List<Sprite>) {
        val n = list.size
        if (n == 0) return
        if (n <= 2) {
            drawRow(canvas, w, list, cellH = h * 0.80f, bottom = h * 0.97f)
        } else {
            val back = n / 2
            drawRow(canvas, w, list.subList(0, back), cellH = h * 0.50f, bottom = h * 0.60f)
            drawRow(canvas, w, list.subList(back, n), cellH = h * 0.54f, bottom = h * 0.97f)
        }
    }

    private fun drawRow(canvas: Canvas, w: Int, row: List<Sprite>, cellH: Float, bottom: Float) {
        val count = row.size
        val left = w * 0.02f
        val cellW = w * 0.96f / count
        val mid = (count - 1) / 2f
        // outer ones first, middle one last
        val order = (0 until count).sortedByDescending { kotlin.math.abs(it - mid) }
        for (i in order) {
            val bmp = row[i].bitmap
            // overlap: a sticker may be wider than its cell
            val sc = minOf(cellH / bmp.height, cellW * 1.35f / bmp.width)
            m.reset()
            // origin at the sticker's bottom centre
            m.postTranslate(-bmp.width / 2f, -bmp.height.toFloat())
            m.postScale(sc, sc)
            m.postTranslate(left + cellW * (i + 0.5f), bottom)
            canvas.drawBitmap(bmp, m, paint)
        }
    }
}
