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

/** How a character sticker dances. */
enum class Move(val label: String) {
    HOP("Hop"),
    SWAY("Sway"),
    TILT("Tilt"),
    SPIN("Spin"),
}

class Sprite(val bitmap: Bitmap, val move: Move)

class Scene(
    val backgrounds: List<Bitmap>,
    val characters: List<Sprite>,
    val clock: BeatClock,
    val zoom: Boolean,
    val shake: Boolean,
    val dance: Boolean,
)

/** Tells where a moment falls between the song's beats. */
class BeatClock(private val beats: DoubleArray) {
    class Pos(val index: Int, val phase: Double, val interval: Double)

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
        /** A new background image comes in every this many beats. */
        const val BEATS_PER_IMAGE = 4
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val m = Matrix()

    fun draw(canvas: Canvas, w: Int, h: Int, t: Double, s: Scene) {
        canvas.drawColor(Color.BLACK)
        val pos = s.clock.at(t)
        val since = pos.phase * pos.interval

        // Background: changes on the beat, gentle zoom, shake on the beat.
        if (s.backgrounds.isNotEmpty()) {
            val seg = Math.floorDiv(pos.index, BEATS_PER_IMAGE)
            val bg = s.backgrounds[Math.floorMod(seg, s.backgrounds.size)]
            val inSeg = (Math.floorMod(pos.index, BEATS_PER_IMAGE) + pos.phase) / BEATS_PER_IMAGE
            var scale = max(w.toFloat() / bg.width, h.toFloat() / bg.height)
            if (s.zoom) scale *= (1f + 0.08f * inSeg.toFloat())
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

        // Character stickers on top, each dancing on its own.
        val list = s.characters
        val n = list.size
        if (n == 0) return
        val slotW = w.toFloat() / n
        val targetH = h * when (n) {
            1 -> 0.42f
            2 -> 0.36f
            3 -> 0.30f
            else -> 0.26f
        }
        val bottom = h * 0.88f
        for (i in 0 until n) {
            val sp = list[i]
            val bmp = sp.bitmap
            var sc = targetH / bmp.height
            if (bmp.width * sc > slotW * 1.15f) sc = slotW * 1.15f / bmp.width
            val sh = bmp.height * sc
            val cx = slotW * (i + 0.5f)

            m.reset()
            // origin at the sticker's bottom centre
            m.postTranslate(-bmp.width / 2f, -bmp.height.toFloat())
            m.postScale(sc, sc)
            if (s.dance) applyMove(sp.move, pos, sh, w)
            m.postTranslate(cx, bottom)
            canvas.drawBitmap(bmp, m, paint)
        }
    }

    /** Fast start, slow finish: the big part of the motion lands right on the beat. */
    private fun easeOut(x: Double): Double = 1 - (1 - x) * (1 - x) * (1 - x)

    /** Peaks shortly after the beat, then eases back to rest by the next beat. */
    private fun punch(p: Double): Double {
        val attack = 0.18
        return if (p < attack) easeOut(p / attack)
        else {
            val x = (p - attack) / (1 - attack)
            1 - x * x * (3 - 2 * x)
        }
    }

    private fun applyMove(move: Move, pos: BeatClock.Pos, stickerH: Float, w: Int) {
        val p = pos.phase
        val even = Math.floorMod(pos.index, 2) == 0
        when (move) {
            // jump up and land on the next beat
            Move.HOP -> m.postTranslate(0f, (-stickerH * 0.16 * sin(PI * p)).toFloat())
            // snaps to the other side right on the beat, then holds
            Move.SWAY -> {
                val dir = if (even) 1.0 else -1.0
                val e = easeOut((p / 0.3).coerceAtMost(1.0))
                m.postTranslate((w * 0.05 * dir * (2 * e - 1)).toFloat(), 0f)
            }
            // leans over right on the beat, then comes back
            Move.TILT -> {
                val dir = if (even) 1.0 else -1.0
                m.postRotate((14.0 * dir * punch(p)).toFloat(), 0f, 0f)
            }
            // one quick full turn starting on every other beat
            Move.SPIN -> if (even) {
                val e = easeOut((p / 0.55).coerceAtMost(1.0))
                m.postRotate((360.0 * e).toFloat(), 0f, -stickerH / 2f)
            }
        }
    }
}
