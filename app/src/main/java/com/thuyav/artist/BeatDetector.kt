package com.thuyav.artist

import android.content.Context
import android.net.Uri
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds the beats of a song by itself:
 * spectral-flux onset strength -> tempo by autocorrelation -> beat times by dynamic programming.
 */
object BeatDetector {
    private const val N = 1024
    private const val HOP = 512

    class Result(val beats: DoubleArray, val bpm: Double, val durationSec: Double)

    fun analyze(context: Context, uri: Uri): Result {
        val fft = Fft(N)
        val win = FloatArray(N) { (0.5 - 0.5 * cos(2.0 * PI * it / (N - 1))).toFloat() }
        val re = FloatArray(N)
        val im = FloatArray(N)
        val prev = FloatArray(N / 2 + 1)
        var havePrev = false
        val pending = FloatArray(N)
        var fill = 0
        var onset = FloatArray(4096)
        var count = 0
        var sr = 44100
        var ch = 2
        var monoSamples = 0L

        AudioDecoder.decode(
            context, uri,
            onFormat = { rate, chans ->
                sr = rate
                ch = max(1, chans)
            },
        ) { pcm, n ->
            var i = 0
            while (i + ch <= n) {
                var sum = 0
                for (c in 0 until ch) sum += pcm[i + c]
                pending[fill++] = sum / (ch * 32768f)
                i += ch
                monoSamples++
                if (fill == N) {
                    for (k in 0 until N) {
                        re[k] = pending[k] * win[k]
                        im[k] = 0f
                    }
                    fft.transform(re, im)
                    var flux = 0f
                    for (k in 1..N / 2) {
                        val mag = ln(1f + 100f * sqrt(re[k] * re[k] + im[k] * im[k]))
                        if (havePrev) {
                            val d = mag - prev[k]
                            if (d > 0f) flux += d
                        }
                        prev[k] = mag
                    }
                    if (count == onset.size) onset = onset.copyOf(count * 2)
                    onset[count++] = if (havePrev) flux else 0f
                    havePrev = true
                    System.arraycopy(pending, HOP, pending, 0, N - HOP)
                    fill = N - HOP
                }
            }
        }

        val duration = monoSamples.toDouble() / sr
        val frameRate = sr.toDouble() / HOP
        val offset = N / 2.0 / sr
        val (frames, bpm) = track(onset.copyOf(count), frameRate)
        val beats = DoubleArray(frames.size) { frames[it] / frameRate + offset }
        return Result(beats, bpm, duration)
    }

    private fun track(raw: FloatArray, fr: Double): Pair<IntArray, Double> {
        val n = raw.size
        if (n < fr * 4) return Pair(IntArray(0), 0.0)

        // Remove the slow-moving level so only the hits stay.
        val w = max(1, (fr * 0.25).toInt())
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + raw[i]
        val env = DoubleArray(n)
        for (i in 0 until n) {
            val a = max(0, i - w)
            val b = min(n, i + w + 1)
            val mean = (prefix[b] - prefix[a]) / (b - a)
            env[i] = max(0.0, raw[i] - mean)
        }
        var sq = 0.0
        for (v in env) sq += v * v
        val std = sqrt(sq / n)
        if (std <= 1e-9) return Pair(IntArray(0), 0.0)
        for (i in 0 until n) env[i] /= std

        // Tempo: autocorrelation, leaning towards ~120 BPM.
        val minLag = max(2, (fr * 60.0 / 200.0).toInt())
        val maxLag = min(n / 2, (fr * 60.0 / 60.0).toInt() + 1)
        if (maxLag <= minLag + 1) return Pair(IntArray(0), 0.0)
        val ac = DoubleArray(maxLag + 2)
        for (lag in minLag..maxLag + 1) {
            if (lag >= n) break
            var s = 0.0
            for (i in 0 until n - lag) s += env[i] * env[i + lag]
            ac[lag] = s / (n - lag)
        }
        var bestLag = minLag
        var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val bpm = 60.0 * fr / lag
            val oct = ln(bpm / 120.0) / ln(2.0)
            val weight = exp(-0.5 * (oct / 0.9) * (oct / 0.9))
            val score = ac[lag] * weight
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        var period = bestLag.toDouble()
        if (bestLag > minLag && bestLag < maxLag + 1) {
            val a = ac[bestLag - 1]
            val b = ac[bestLag]
            val c = ac[bestLag + 1]
            val denom = a - 2 * b + c
            if (abs(denom) > 1e-12) {
                val off = 0.5 * (a - c) / denom
                if (abs(off) < 1.0) period += off
            }
        }

        // Beat tracking: each beat wants a strong hit about one period after the last one.
        val alpha = 100.0
        val lo = max(1, (period / 2).roundToInt())
        val hi = max(lo + 1, (period * 2).roundToInt())
        val penalty = DoubleArray(hi + 1) { d ->
            if (d == 0) 0.0 else {
                val l = ln(d / period)
                alpha * l * l
            }
        }
        val score = DoubleArray(n)
        val back = IntArray(n) { -1 }
        for (t in 0 until n) {
            var best = Double.NEGATIVE_INFINITY
            var arg = -1
            val start = max(0, t - hi)
            val end = t - lo
            var p = start
            while (p <= end) {
                val v = score[p] - penalty[t - p]
                if (v > best) {
                    best = v
                    arg = p
                }
                p++
            }
            score[t] = env[t] + if (arg >= 0) best else 0.0
            back[t] = arg
        }
        var last = max(0, n - period.roundToInt())
        for (t in last until n) if (score[t] > score[last]) last = t
        val list = ArrayList<Int>()
        var t = last
        while (t >= 0) {
            list.add(t)
            t = back[t]
        }
        list.reverse()
        return Pair(list.toIntArray(), 60.0 * fr / period)
    }
}

/** Small radix-2 FFT. */
class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { (-sin(2.0 * PI * it / n)).toFloat() }
    private val rev: IntArray

    init {
        val bits = Integer.numberOfTrailingZeros(n)
        rev = IntArray(n) { Integer.reverse(it) ushr (32 - bits) }
    }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val c = cosT[k]
                    val s = sinT[k]
                    val l = j + half
                    val tr = re[l] * c - im[l] * s
                    val ti = re[l] * s + im[l] * c
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                i += size
            }
            size *= 2
        }
    }
}
