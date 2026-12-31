package com.killswitch.sheer

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Looks inside a downloaded file, and turns sound into MP3, M4A or WAV with the phone's own decoders. */
object AudioConvert {
    class Inside(val video: Boolean, val audio: String?)

    /** Which tracks [f] holds, or null when Android cannot open it. */
    fun probe(f: File): Inside? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            var video = false
            var audio: String? = null
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) video = true
                if (mime.startsWith("audio/") && audio == null) audio = mime
            }
            Inside(video, audio)
        } catch (e: Exception) {
            null
        } finally {
            ex.release()
        }
    }

    /** Where decoded sound goes: 16-bit, channels side by side. */
    private interface Sink {
        fun write(pcm: ShortArray, count: Int)
        fun finish()
        fun close()
    }

    /** [target] is "mp3", "m4a" or "wav". */
    fun convert(input: File, target: String, out: File, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var sink: Sink? = null
        try {
            ex.setDataSource(input.absolutePath)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("no sound in this file")
            val format = ex.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("unknown sound")
            ex.selectTrack(track)
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var sentAll = false
            var pcm = ShortArray(8192)
            var idle = 0
            var shown = 0f
            while (true) {
                if (cancelled()) throw IOException("cancelled")
                if (!sentAll) {
                    val i = decoder.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(decoder.getInputBuffer(i) ?: throw IOException("no buffer"), 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sentAll = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // The decoder's word beats the file's header (some AAC plays at twice the rate it states).
                    rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    idle = 0
                    if (info.size > 0) {
                        val buf = decoder.getOutputBuffer(o) ?: throw IOException("no buffer")
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val shorts = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val count = shorts.remaining()
                        if (pcm.size < count) pcm = ShortArray(count)
                        shorts.get(pcm, 0, count)
                        val s = sink ?: sinkFor(target, out, rate, channels).also { sink = it }
                        s.write(pcm, count)
                        if (duration > 0) {
                            val at = (info.presentationTimeUs.toFloat() / duration).coerceIn(0f, 1f)
                            if (at - shown >= 0.01f) {
                                shown = at
                                progress(at)
                            }
                        }
                    }
                    decoder.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (++idle > 3000) {
                    throw IOException("the decoder stopped answering")
                }
            }
            (sink ?: throw IOException("nothing could be read from this file")).finish()
        } finally {
            runCatching { sink?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    private fun sinkFor(target: String, out: File, rate: Int, channels: Int): Sink = when (target) {
        "mp3" -> Mp3Sink(out, rate, channels)
        "wav" -> WavSink(out, rate, channels)
        else -> M4aSink(out, rate, channels)
    }

    private class Mp3Sink(out: File, rate: Int, channels: Int) : Sink {
        private val stream = FileOutputStream(out).buffered()
        private val mp3 = AudioFormats.Mp3(stream, rate, channels)
        override fun write(pcm: ShortArray, count: Int) = mp3.write(pcm, count)
        override fun finish() {
            mp3.finish()
            stream.flush()
        }
        override fun close() = stream.close()
    }

    private class WavSink(out: File, private val rate: Int, private val channels: Int) : Sink {
        private val file = RandomAccessFile(out, "rw")
        private var bytes = 0L

        init {
            file.write(ByteArray(44))
        }

        override fun write(pcm: ShortArray, count: Int) {
            val b = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) b.putShort(pcm[i])
            file.write(b.array())
            bytes += count * 2
        }

        override fun finish() {
            file.seek(0)
            file.write(AudioFormats.wavHeader(rate, channels, bytes))
        }

        override fun close() = file.close()
    }

    /** AAC in an MP4 file, 192 kbps. More than two channels keep the first two. */
    private class M4aSink(out: File, private val rate: Int, private val channels: Int) : Sink {
        private val kept = minOf(channels, 2)
        private val encoder = MediaCodec.createEncoderByType("audio/mp4a-latm")
        private val muxer: MediaMuxer
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var frames = 0L

        init {
            val f = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, kept)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            encoder.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        override fun write(pcm: ShortArray, count: Int) {
            val total = count / channels
            var done = 0
            var waited = 0
            while (done < total) {
                val i = encoder.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = encoder.getInputBuffer(i) ?: throw IOException("no buffer")
                    buf.clear()
                    val n = minOf(total - done, buf.capacity() / (2 * kept))
                    val shorts = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                    for (k in 0 until n) for (c in 0 until kept) shorts.put(pcm[(done + k) * channels + c])
                    encoder.queueInputBuffer(i, 0, n * kept * 2, frames * 1_000_000L / rate, 0)
                    frames += n
                    done += n
                    waited = 0
                } else if (++waited > 3000) {
                    throw IOException("the encoder stopped answering")
                }
                drain(false)
            }
        }

        /** Moves what the encoder has ready into the file. At the [end], waits for all of it. */
        private fun drain(end: Boolean) {
            var waited = 0
            while (true) {
                val o = encoder.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                } else if (o >= 0) {
                    val buf = encoder.getOutputBuffer(o) ?: throw IOException("no buffer")
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !config && track >= 0) muxer.writeSampleData(track, buf, info)
                    encoder.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else {
                    if (!end) return
                    if (++waited > 3000) throw IOException("the encoder stopped answering")
                }
            }
        }

        override fun finish() {
            var waited = 0
            var i = encoder.dequeueInputBuffer(10_000)
            while (i < 0) {
                drain(false)
                if (++waited > 3000) throw IOException("the encoder stopped answering")
                i = encoder.dequeueInputBuffer(10_000)
            }
            encoder.queueInputBuffer(i, 0, 0, frames * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            muxer.stop()
        }

        override fun close() {
            runCatching { encoder.stop() }
            encoder.release()
            muxer.release()
        }
    }
}
