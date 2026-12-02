package com.auratv.launcher.screensaver

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Saves a [lengthSec]-second piece of a web video, starting at [startSec], as a small local file
 * with the picture only: the audio track is never read, so the screensaver can't make a sound.
 *
 * MediaExtractor reads the remote file with HTTP range requests, so only the piece (plus the
 * container's index) is downloaded, not the whole video: a 44-minute NASA video yields ~16 MB.
 * The piece starts on a key frame at or before [startSec] and timestamps are rebased to 0.
 */
object ClipCutter {

    class Result(val file: File, val seconds: Int, val bytes: Long, val width: Int, val height: Int)

    fun cut(url: String, startSec: Int, lengthSec: Int, out: File, userAgent: String,
            stop: () -> Boolean = { false }): Result? {
        val ex = MediaExtractor()
        val tmp = File(out.path + ".part")
        var muxer: MediaMuxer? = null
        var started = false
        try {
            ex.setDataSource(url, mapOf("User-Agent" to userAgent))
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { track = i; format = f; break }
            }
            if (track < 0 || format == null) return null
            ex.selectTrack(track) // video only: no audio in the saved clip
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val container = if (mime == MediaFormat.MIMETYPE_VIDEO_VP9 || mime == MediaFormat.MIMETYPE_VIDEO_VP8)
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            tmp.delete()
            muxer = MediaMuxer(tmp.path, container)
            val outTrack = muxer.addTrack(format)
            muxer.start(); started = true

            ex.seekTo(startSec * 1_000_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocate(maxOf(format.optInt(MediaFormat.KEY_MAX_INPUT_SIZE, 0), 2 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            var first = -1L
            var last = 0L
            val endUs = lengthSec * 1_000_000L
            while (!stop()) {
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                val t = ex.sampleTime
                if (first < 0) first = t
                val rel = t - first
                if (rel >= endUs) break
                info.set(0, size, rel, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(outTrack, buf, info)
                last = rel
                ex.advance()
            }
            if (stop() || last < 10_000_000L) return null // stopped, or less than 10 s: not worth keeping
            muxer.stop(); started = false
            muxer.release(); muxer = null
            if (!tmp.renameTo(out)) return null
            return Result(out, (last / 1_000_000L).toInt(), out.length(),
                format.optInt(MediaFormat.KEY_WIDTH, 0), format.optInt(MediaFormat.KEY_HEIGHT, 0))
        } finally {
            try { if (started) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            ex.release()
            tmp.delete()
        }
    }

    private fun MediaFormat.optInt(key: String, def: Int) = if (containsKey(key)) getInteger(key) else def
}
