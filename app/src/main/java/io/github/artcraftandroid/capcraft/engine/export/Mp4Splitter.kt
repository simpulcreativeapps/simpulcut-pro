package io.github.artcraftandroid.capcraft.engine.export

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import io.github.artcraftandroid.capcraft.ui.editor.ExportPresetMath
import java.io.File
import java.nio.ByteBuffer

/**
 * Cuts a finished MP4 into parts no longer than a limit (a WhatsApp Status), copying the encoded
 * samples as they are: nothing is encoded again, so it is quick and loses nothing. Each part starts
 * on a key frame, so it plays on its own.
 */
object Mp4Splitter {

    /** The key frames of [file]'s video track and its length, microseconds; null when it has no video. */
    fun keyframes(file: File): Pair<List<Long>, Long>? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            val video = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return null
            val format = ex.getTrackFormat(video)
            ex.selectTrack(video)
            val keys = mutableListOf<Long>()
            var last = 0L
            while (true) {
                val t = ex.sampleTime
                if (t < 0) break
                if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) keys += t
                last = maxOf(last, t)
                if (!ex.advance()) break
            }
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else last
            return keys to maxOf(duration, last)
        } finally {
            ex.release()
        }
    }

    /**
     * [file] in parts of at most [maxSeconds] each, written beside it as `name_part1of3.mp4`... in
     * order; [file] itself when it is short enough. The original is deleted once the parts are made.
     */
    fun split(file: File, maxSeconds: Int): List<File> {
        val (keys, duration) = keyframes(file) ?: return listOf(file)
        val cuts = ExportPresetMath.splitPoints(keys, duration, maxSeconds * 1_000_000L)
        if (cuts.isEmpty()) return listOf(file)
        val bounds = listOf(0L) + cuts + listOf(Long.MAX_VALUE)
        val parts = mutableListOf<File>()
        val base = file.nameWithoutExtension
        try {
            for (i in 0 until bounds.size - 1) {
                val out = File(file.parentFile, "${base}_part${i + 1}of${bounds.size - 1}.mp4")
                copyRange(file, out, bounds[i], bounds[i + 1])
                parts += out
            }
        } catch (t: Throwable) {
            parts.forEach { runCatching { it.delete() } }
            throw t
        }
        file.delete()
        return parts
    }

    /** Copies every track's samples from [from] (inclusive) to [to] (exclusive) into [out], timed from 0. */
    private fun copyRange(src: File, out: File, from: Long, to: Long) {
        val probe = MediaExtractor().apply { setDataSource(src.absolutePath) }
        val tracks = (0 until probe.trackCount).filter {
            val mime = probe.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
            mime.startsWith("video/") || mime.startsWith("audio/")
        }
        val formats = tracks.map { probe.getTrackFormat(it) }
        probe.release()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        // one reader per track, so the samples can be written in time order across them
        val readers = tracks.map { track ->
            MediaExtractor().apply {
                setDataSource(src.absolutePath)
                selectTrack(track)
                seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
        }
        try {
            val muxTracks = formats.map { muxer.addTrack(it) }
            muxer.start()
            val size = formats.maxOf { if (it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) it.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0 }
                .coerceAtLeast(2 * 1024 * 1024)
            val buffer = ByteBuffer.allocateDirect(size)
            val info = MediaCodec.BufferInfo()
            val done = BooleanArray(readers.size)
            while (true) {
                // the reader whose next sample is earliest
                var pick = -1
                var earliest = Long.MAX_VALUE
                for (i in readers.indices) {
                    if (done[i]) continue
                    val t = readers[i].sampleTime
                    if (t < 0 || t >= to) {
                        done[i] = true
                        continue
                    }
                    if (t < earliest) {
                        earliest = t
                        pick = i
                    }
                }
                if (pick < 0) break
                val r = readers[pick]
                buffer.clear()
                val n = r.readSampleData(buffer, 0)
                if (n >= 0 && r.sampleTime >= from) {
                    info.offset = 0
                    info.size = n
                    info.presentationTimeUs = r.sampleTime - from
                    info.flags = if (r.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    muxer.writeSampleData(muxTracks[pick], buffer, info)
                }
                if (!r.advance()) done[pick] = true
            }
            muxer.stop()
        } finally {
            readers.forEach { it.release() }
            runCatching { muxer.release() }
        }
    }
}
