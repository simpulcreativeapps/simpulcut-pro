package io.github.artcraftandroid.capcraft.engine.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds a song's chorus (reff) on the phone, with no model: the chorus is the part that is both
 * loud and repeated. The song is decoded to mono at about 11 kHz, cut into 0.5 s frames, and each
 * frame described by its loudness and a 12-band pitch-class profile. Every window of [windowSec]
 * is scored by how loud it is and how closely another, non-overlapping window matches it.
 */
object ChorusFinder {
    private const val FRAME_SEC = 0.5
    private const val TARGET_RATE = 11025
    private const val FFT = 2048

    /**
     * [startSec] the chorus to use by default (the first strong one), [choruses] every time it comes
     * back in order, [buildUpSec] where the lift into the first one starts (null when it opens the song).
     */
    data class Result(
        val startSec: Double,
        val confidence: Double,
        val songSec: Double,
        val choruses: List<Double> = listOf(startSec),
        val buildUpSec: Double? = null,
    )

    /** Songs shorter than this have no chorus to find. */
    const val MIN_SONG_SEC = 30.0

    /** [path] a local audio or video file; null when it cannot be read or is too short. */
    fun find(
        path: String,
        windowSec: Double = 15.0,
        cancelled: () -> Boolean = { false },
        /** 0..1 and a plain stage name, from the worker thread. */
        progress: (Float, String) -> Unit = { _, _ -> },
    ): Result? {
        progress(0f, "Reading the song")
        val pcm = decodeMono(path, cancelled) { progress(it * 0.6f, "Reading the song") } ?: return null
        val (samples, rate) = pcm
        val hop = (rate * FRAME_SEC).toInt().coerceAtLeast(1)
        val frames = samples.size / hop
        val win = (windowSec / FRAME_SEC).toInt()
        if (frames < win * 2) return null

        val energy = DoubleArray(frames)
        val chroma = Array(frames) { DoubleArray(12) }
        val buf = DoubleArray(FFT)
        val re = DoubleArray(FFT)
        val im = DoubleArray(FFT)
        for (f in 0 until frames) {
            if (cancelled()) return null
            if (f % 40 == 0) progress(0.6f + 0.2f * f / frames, "Listening to the music")
            val off = f * hop
            var sum = 0.0
            for (i in 0 until FFT) {
                val s = if (off + i < samples.size) samples[off + i].toDouble() else 0.0
                sum += s * s
                buf[i] = s * (0.5 - 0.5 * cos(2 * PI * i / (FFT - 1)))
            }
            energy[f] = sqrt(sum / FFT)
            fft(buf, re, im)
            val c = chroma[f]
            for (k in 1 until FFT / 2) {
                val hz = k.toDouble() * rate / FFT
                if (hz < 80 || hz > 4000) continue
                val pc = ((12 * ln(hz / 440.0) / ln(2.0)).let { Math.round(it).toInt() } % 12 + 12) % 12
                c[pc] += sqrt(re[k] * re[k] + im[k] * im[k])
            }
            val n = sqrt(c.sumOf { it * it })
            if (n > 0) for (j in 0 until 12) c[j] /= n
        }

        // window loudness, normalised 0..1
        val maxE = energy.max().takeIf { it > 0 } ?: return null
        val winE = DoubleArray(frames - win + 1) { s -> (s until s + win).sumOf { energy[it] } / win / maxE }

        // repetition: best match of each window with a window at least one window away (stride 2 frames)
        val step = 2
        val rep = DoubleArray(winE.size)
        for (a in winE.indices step step) {
            if (cancelled()) return null
            if (a % 20 == 0) progress(0.8f + 0.18f * a / winE.size, "Finding the parts that repeat")
            var best = 0.0
            var b = 0
            while (b < winE.size) {
                if (kotlin.math.abs(a - b) >= win) {
                    var sim = 0.0
                    var i = 0
                    while (i < win) {
                        val x = chroma[a + i]; val y = chroma[b + i]
                        var d = 0.0
                        for (j in 0 until 12) d += x[j] * y[j]
                        sim += d
                        i += 2
                    }
                    best = max(best, sim / ((win + 1) / 2))
                }
                b += step
            }
            for (k in a until minOf(a + step, rep.size)) rep[k] = best
        }

        // skip the first 10 % (intro) a little: choruses rarely open a song
        var bestIdx = -1
        var bestScore = -1.0
        val introFrames = (frames * 0.1).toInt()
        for (s in winE.indices) {
            val score = 0.45 * winE[s] + 0.55 * rep[s] - if (s < introFrames) 0.15 else 0.0
            if (score > bestScore) { bestScore = score; bestIdx = s }
        }
        if (bestIdx < 0) return null
        val bestWin = bestIdx

        // Every time the chorus comes back: windows whose pitch profile follows the best one's
        // closely and that are nearly as loud, one per stretch of [win] frames.
        fun simTo(ref: Int, other: Int): Double {
            var sim = 0.0
            var i = 0
            while (i < win) {
                val x = chroma[ref + i]; val y = chroma[other + i]
                var d = 0.0
                for (j in 0 until 12) d += x[j] * y[j]
                sim += d
                i += 2
            }
            return sim / ((win + 1) / 2)
        }
        // Every time the chorus comes back: windows that score high (loud and repeated), sound like
        // the best one, and lie at least two windows from another pick, so one long chorus
        // section (often doubled at the end) counts once.
        val sims = DoubleArray(winE.size) { if (cancelled()) 0.0 else simTo(bestWin, it) }
        val scores = DoubleArray(winE.size) { 0.45 * winE[it] + 0.55 * rep[it] }
        val spacing = win * 2
        val picks = ArrayList<Int>()
        val order = scores.indices
            .filter { it == bestWin || (scores[it] >= bestScore * 0.82 && sims[it] >= 0.6 && winE[it] >= winE[bestWin] * 0.55) }
            .sortedByDescending { scores[it] }
        for (s in order) if (picks.none { kotlin.math.abs(it - s) < spacing }) picks += s
        picks.sort()
        // intros that only sound like the chorus are not a chorus
        val choruses = picks.filter { it >= introFrames || it == bestWin }.ifEmpty { listOf(bestWin) }

        // land each one on the loudness rise just before it, so the cut starts on its first beat
        val look = (2.0 / FRAME_SEC).toInt()
        fun onBeat(at: Int): Int {
            var start = at
            var steepest = 0.0
            for (s in max(1, at - look)..at) {
                val rise = energy[s] - energy[s - 1]
                if (rise > steepest) { steepest = rise; start = s }
            }
            return start
        }
        val starts = choruses.map { onBeat(it) * FRAME_SEC }

        // the build-up: the quiet moment 5 to 12 s before the first chorus, where the lift begins
        val first = (starts.first() / FRAME_SEC).toInt()
        val from = max(0, first - (12.0 / FRAME_SEC).toInt())
        val to = first - (5.0 / FRAME_SEC).toInt()
        val buildUp = if (to > from) (from..to).minByOrNull { energy[it] }!! * FRAME_SEC else null

        val confidence = (0.45 * winE[bestWin] + 0.55 * rep[bestWin]).coerceIn(0.0, 1.0)
        progress(1f, "Done")
        return Result(starts.first(), confidence, samples.size.toDouble() / rate, starts, buildUp)
    }

    /** Decodes the first audio track to mono 16-bit, decimated to about [TARGET_RATE]. */
    private fun decodeMono(path: String, cancelled: () -> Boolean, progress: (Float) -> Unit): Pair<ShortArray, Int>? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(path)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val totalUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var lastReport = 0L
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val dec = max(1, rate / TARGET_RATE)
            val out = ShortArrayBuilder()
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var phase = 0
            // 10 minutes of song at most
            val cap = TARGET_RATE * 600
            while (!cancelled() && out.size < cap) {
                if (!inDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            if (totalUs > 0 && ex.sampleTime - lastReport > 2_000_000) {
                                lastReport = ex.sampleTime
                                progress((ex.sampleTime.toFloat() / totalUs).coerceIn(0f, 1f))
                            }
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val bb = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    bb.position(info.offset); bb.limit(info.offset + info.size)
                    val sb = bb.asShortBuffer()
                    val ch = max(1, channels)
                    while (sb.remaining() >= ch) {
                        var acc = 0
                        for (c in 0 until ch) acc += sb.get()
                        if (phase++ % dec == 0) out.add((acc / ch).toShort())
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (cancelled()) return null
            return out.toArray() to rate / dec
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { ex.release() }
        }
    }

    private class ShortArrayBuilder {
        private var a = ShortArray(1 shl 16)
        var size = 0
            private set
        fun add(v: Short) {
            if (size == a.size) a = a.copyOf(a.size * 2)
            a[size++] = v
        }
        fun toArray(): ShortArray = a.copyOf(size)
    }

    /** In-place radix-2 FFT of [input] into [re]/[im]. */
    private fun fft(input: DoubleArray, re: DoubleArray, im: DoubleArray) {
        val n = input.size
        for (i in 0 until n) { re[i] = input[i]; im[i] = 0.0 }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
