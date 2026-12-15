package com.thuyav.artist

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.min

/** Renders the scene frame by frame, adds the song, and writes an MP4. */
class VideoExporter(private val context: Context) {
    companion object {
        const val FPS = 30
    }

    class EncodedSample(val data: ByteArray, val ptsUs: Long, val flags: Int)

    class EncodedAudio(val format: MediaFormat, val samples: List<EncodedSample>, val durationUs: Long, val delayUs: Long)

    fun export(songUri: Uri, scene: Scene, onProgress: (Float) -> Unit): File {
        onProgress(0f)
        val audio = encodeAudio(songUri)
        val out = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        var audioPos = 0

        fun writeAudioUpTo(ptsUs: Long) {
            val info = MediaCodec.BufferInfo()
            while (audioPos < audio.samples.size && audio.samples[audioPos].ptsUs <= ptsUs) {
                val s = audio.samples[audioPos++]
                info.set(0, s.data.size, s.ptsUs, s.flags)
                muxer.writeSampleData(audioTrack, ByteBuffer.wrap(s.data), info)
            }
        }

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, OUT_W, OUT_H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = encoder.createInputSurface()
        encoder.start()
        val egl = EglSurface(inputSurface)
        val drawer = TextureDrawer()
        val frame = Bitmap.createBitmap(OUT_W, OUT_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val renderer = FrameRenderer()
        val info = MediaCodec.BufferInfo()

        fun drain(endOfStream: Boolean) {
            while (true) {
                val idx = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) return
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoTrack = muxer.addTrack(encoder.outputFormat)
                    audioTrack = muxer.addTrack(audio.format)
                    muxer.start()
                    muxerStarted = true
                } else if (idx >= 0) {
                    val buf = encoder.getOutputBuffer(idx)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxerStarted) {
                        writeAudioUpTo(info.presentationTimeUs)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeSampleData(videoTrack, buf, info)
                    }
                    encoder.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }

        try {
            val totalFrames = maxOf(1, ceil(audio.durationUs * FPS / 1_000_000.0).toInt())
            // The AAC encoder puts a short silence at the start, so the song plays that much later.
            // Move the visuals by the same amount so cuts and shakes stay on the beat.
            val audioDelaySec = audio.delayUs / 1_000_000.0
            for (i in 0 until totalFrames) {
                val t = i.toDouble() / FPS - audioDelaySec
                renderer.draw(canvas, OUT_W, OUT_H, t, scene)
                drawer.draw(frame)
                egl.setPresentationTime(i * 1_000_000_000L / FPS)
                egl.swap()
                drain(false)
                if (i % 10 == 0) onProgress(0.05f + 0.95f * i / totalFrames)
            }
            encoder.signalEndOfInputStream()
            drain(true)
            if (muxerStarted) writeAudioUpTo(Long.MAX_VALUE)
            onProgress(1f)
        } finally {
            drawer.release()
            egl.release()
            encoder.stop()
            encoder.release()
            inputSurface.release()
            frame.recycle()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
        return out
    }

    /** Decodes the song and re-encodes it to AAC so it fits in the MP4. */
    private fun encodeAudio(songUri: Uri): EncodedAudio {
        var encoder: MediaCodec? = null
        var outFormat: MediaFormat? = null
        val samples = ArrayList<EncodedSample>()
        var sampleRate = 44100
        var inChannels = 2
        var outChannels = 2
        var framesWritten = 0L
        val info = MediaCodec.BufferInfo()
        var converted = ShortArray(8192)

        fun drain(endOfStream: Boolean) {
            val enc = encoder ?: return
            while (true) {
                val idx = enc.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) return
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outFormat = enc.outputFormat
                } else if (idx >= 0) {
                    val buf = enc.getOutputBuffer(idx)!!
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val bytes = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(bytes, 0, info.size)
                        val flags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                        samples.add(EncodedSample(bytes, info.presentationTimeUs, flags))
                    }
                    enc.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }

        fun feed(data: ShortArray, count: Int) {
            val enc = encoder ?: return
            var off = 0
            while (off < count) {
                val idx = enc.dequeueInputBuffer(10_000)
                if (idx < 0) {
                    drain(false)
                    continue
                }
                val buf = enc.getInputBuffer(idx)!!
                buf.clear()
                val room = buf.remaining() / 2
                var n = min(room - room % outChannels, count - off)
                if (n <= 0) n = min(outChannels, count - off)
                buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(data, off, n)
                val pts = framesWritten * 1_000_000L / sampleRate
                enc.queueInputBuffer(idx, 0, n * 2, pts, 0)
                framesWritten += n / outChannels
                off += n
                drain(false)
            }
        }

        try {
            AudioDecoder.decode(
                context, songUri,
                onFormat = { rate, chans ->
                    sampleRate = rate
                    inChannels = maxOf(1, chans)
                    outChannels = if (inChannels >= 2) 2 else 1
                    val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, outChannels).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
                    }
                    encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                        it.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        it.start()
                    }
                },
            ) { pcm, n ->
                if (inChannels == outChannels) {
                    feed(pcm, n - n % inChannels)
                } else {
                    // more than 2 channels: keep the first two
                    val frames = n / inChannels
                    if (converted.size < frames * 2) converted = ShortArray(frames * 2)
                    for (f in 0 until frames) {
                        converted[f * 2] = pcm[f * inChannels]
                        converted[f * 2 + 1] = pcm[f * inChannels + 1]
                    }
                    feed(converted, frames * 2)
                }
            }
            val enc = encoder ?: throw IllegalStateException("Song audio read panna mudiyala")
            while (true) {
                val idx = enc.dequeueInputBuffer(10_000)
                if (idx >= 0) {
                    val pts = framesWritten * 1_000_000L / sampleRate
                    enc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(false)
            }
            drain(true)
        } finally {
            encoder?.let {
                try {
                    it.stop()
                } catch (_: Exception) {
                }
                it.release()
            }
        }
        val fmt = outFormat ?: throw IllegalStateException("Audio encode aagala")
        val reported = if (fmt.containsKey("encoder-delay")) fmt.getInteger("encoder-delay") else 0
        val delaySamples = if (reported > 0) reported else 2048
        return EncodedAudio(
            fmt, samples, framesWritten * 1_000_000L / sampleRate,
            delaySamples * 1_000_000L / sampleRate,
        )
    }

    /** Copies the finished file into the phone's Movies/Thuyav Artist folder. */
    fun saveToGallery(file: File, name: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Thuyav Artist")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IllegalStateException("Gallery-la save panna mudiyala")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        file.delete()
        return uri
    }
}

/** EGL window surface on the encoder's input, so GL frames go straight into the video. */
private class EglSurface(surface: Surface) {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: EGLContext
    private val eglSurface: EGLSurface

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL init failed" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "No EGL config" }
        val config = configs[0]!!
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }
    }

    fun setPresentationTime(nanos: Long) {
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, nanos)
    }

    fun swap() {
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, eglSurface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142
    }
}

/** Draws a bitmap over the whole GL surface. */
private class TextureDrawer {
    private val program: Int
    private val texture: Int
    private val posLoc: Int
    private val texLoc: Int
    private var uploaded = false
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(
            floatArrayOf(
                // x, y, u, v
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f,
            ),
        )
        position(0)
    }

    init {
        val vs = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = aTex;
            }
        """.trimIndent()
        val fs = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """.trimIndent()
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(program)
        posLoc = GLES20.glGetAttribLocation(program, "aPos")
        texLoc = GLES20.glGetAttribLocation(program, "aTex")
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun compile(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    fun draw(bitmap: Bitmap) {
        GLES20.glViewport(0, 0, OUT_W, OUT_H)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        if (!uploaded) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            uploaded = true
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        quad.position(0)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(posLoc)
        quad.position(2)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
        GLES20.glDeleteProgram(program)
    }
}
