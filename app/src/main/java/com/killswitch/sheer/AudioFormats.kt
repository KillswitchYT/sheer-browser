package com.killswitch.sheer

import net.sourceforge.lame.mp3.Lame
import net.sourceforge.lame.mp3.MPEGMode
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What an audio file can be turned into, and the parts of that which need no Android, so tools/EngineTest.kt can run them. */
object AudioFormats {
    /** Formats everything plays. Anything else is offered for converting. */
    val COMMON = setOf("mp3", "m4a", "wav", "ogg", "flac")

    /** The 44 bytes in front of 16-bit sound. */
    fun wavHeader(rate: Int, channels: Int, dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        b.putShort((channels * 2).toShort()).putShort(16)
        b.put("data".toByteArray()).putInt(dataBytes.toInt())
        return b.array()
    }

    /** 16-bit interleaved sound in, 192 kbps MP3 out. More than two channels keep the first two. */
    class Mp3(private val out: OutputStream, rate: Int, private val channels: Int) {
        private val lame = Lame()

        init {
            val f = lame.flags
            f.inNumChannels = minOf(channels, 2)
            f.inSampleRate = rate
            f.mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            f.bitRate = 192
            f.quality = 5
            lame.id3.init(f)
            f.isWriteId3tagAutomatic = false
            f.isFindReplayGain = false
            if (lame.initParams() < 0) throw IOException("This sound cannot be made into an MP3")
        }

        /** [count] values of [pcm], a whole number of sample frames. */
        fun write(pcm: ShortArray, count: Int) {
            val frames = count / channels
            var at = 0
            while (at < frames) {
                val n = minOf(frames - at, 4096)
                // The encoder wants each sample in the top half of an int's range.
                val left = FloatArray(n) { pcm[(at + it) * channels] * 65536f }
                val right = if (channels == 1) left.copyOf() else FloatArray(n) { pcm[(at + it) * channels + 1] * 65536f }
                val mp3 = ByteArray(n * 5 / 4 + 7200)
                val wrote = lame.encodeBuffer(left, right, n, mp3)
                if (wrote < 0) throw IOException("The MP3 encoder failed ($wrote)")
                out.write(mp3, 0, wrote)
                at += n
            }
        }

        fun finish() {
            val tail = ByteArray(7200)
            val wrote = lame.encodeFlush(tail)
            if (wrote > 0) out.write(tail, 0, wrote)
            lame.close()
        }
    }
}
