package com.thuyav.artist

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object ImageLoader {
    /** Loads a picture as a normal (software) bitmap, no bigger than [maxDim] on its long side. */
    fun load(context: Context, uri: Uri, maxDim: Int): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val s = min(1f, maxDim.toFloat() / max(w, h))
            if (s < 1f) decoder.setTargetSize(max(1, (w * s).toInt()), max(1, (h * s).toInt()))
        }
        return if (bmp.config != Bitmap.Config.ARGB_8888) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp
    }
}

/** Turns a character photo into a cut-out sticker with a white outline. */
object StickerMaker {

    suspend fun make(context: Context, uri: Uri): Bitmap {
        val src = ImageLoader.load(context, uri, 1024)
        val cut = try {
            subjectCutout(src)
        } catch (_: Exception) {
            try {
                selfieCutout(src)
            } catch (_: Exception) {
                src
            }
        }
        return addOutline(cropToContent(cut))
    }

    /** Google's on-device subject cut-out. The model may need a moment to download the first time. */
    private suspend fun subjectCutout(src: Bitmap): Bitmap {
        val options = SubjectSegmenterOptions.Builder().enableForegroundBitmap().build()
        val client = SubjectSegmentation.getClient(options)
        try {
            var lastError: Exception? = null
            repeat(20) { attempt ->
                try {
                    val result = client.process(InputImage.fromBitmap(src, 0)).await()
                    val fg = result.foregroundBitmap
                    if (fg != null) return fg
                } catch (e: Exception) {
                    lastError = e
                }
                if (attempt < 19) delay(1500)
            }
            throw lastError ?: IllegalStateException("No subject found")
        } finally {
            client.close()
        }
    }

    /** Fallback cut-out for people. */
    private suspend fun selfieCutout(src: Bitmap): Bitmap {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val client = Segmentation.getClient(options)
        try {
            val mask = client.process(InputImage.fromBitmap(src, 0)).await()
            val mw = mask.width
            val mh = mask.height
            val buf = mask.buffer
            buf.rewind()
            buf.order(ByteOrder.nativeOrder())
            val conf = FloatArray(mw * mh)
            buf.asFloatBuffer().get(conf)
            val scaled = if (src.width == mw && src.height == mh) src
            else Bitmap.createScaledBitmap(src, mw, mh, true)
            val px = IntArray(mw * mh)
            scaled.getPixels(px, 0, mw, 0, 0, mw, mh)
            for (i in px.indices) {
                val a = (conf[i].coerceIn(0f, 1f) * 255).toInt()
                px[i] = (a shl 24) or (px[i] and 0x00FFFFFF)
            }
            return Bitmap.createBitmap(px, mw, mh, Bitmap.Config.ARGB_8888)
        } finally {
            client.close()
        }
    }

    private fun cropToContent(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if ((px[row + x] ushr 24) > 24) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return src
        return Bitmap.createBitmap(src, minX, minY, maxX - minX + 1, maxY - minY + 1)
    }

    /** Colour outline like the reference: cyan outside, then pink, then yellow next to the character. */
    private fun addOutline(src: Bitmap): Bitmap {
        val stroke = max(8, (max(src.width, src.height) * 0.035f).toInt())
        val out = Bitmap.createBitmap(src.width + stroke * 2, src.height + stroke * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bands = listOf(
            0xFF22E5FF.toInt() to floatArrayOf(0.75f, 1.0f),   // cyan
            0xFFFF3DB4.toInt() to floatArrayOf(0.45f, 0.67f),  // pink
            0xFFFFE53D.toInt() to floatArrayOf(0.15f, 0.34f),  // yellow
        )
        val steps = 32
        for ((color, radii) in bands) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            }
            for (f in radii) {
                val r = stroke * f
                for (i in 0 until steps) {
                    val a = 2 * PI * i / steps
                    canvas.drawBitmap(src, stroke + (cos(a) * r).toFloat(), stroke + (sin(a) * r).toFloat(), p)
                }
            }
        }
        canvas.drawBitmap(src, stroke.toFloat(), stroke.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
