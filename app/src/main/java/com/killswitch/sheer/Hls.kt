package com.killswitch.sheer

import java.net.URI

/** Reads HLS (.m3u8) playlists. Plain text work with no Android in it, so it is tested on a plain JVM. */
object Hls {
    class Key(val method: String, val uri: String?, val iv: ByteArray?)
    class Segment(val url: String, val seconds: Double, val sequence: Long, val key: Key?, val rangeStart: Long, val rangeLength: Long)
    class Variant(val url: String, val bandwidth: Long, val width: Int, val height: Int, val codecs: String, val audioGroup: String?)

    /** A playlist that lists qualities. [audio] maps an audio group to the playlist of that separate audio track. */
    class Master(val variants: List<Variant>, val audio: Map<String, String>)

    /**
     * A playlist that lists the pieces of one stream. [init] is the header piece of fragmented MP4 streams. [finished] is false for live
     * streams, which never end. [protected] means the pieces use a kind of encryption this app does not open (DRM).
     */
    class Media(val segments: List<Segment>, val init: Segment?, val finished: Boolean, val protected: Boolean, val seconds: Double)

    fun isMaster(text: String): Boolean = text.contains("#EXT-X-STREAM-INF")

    fun master(text: String, base: String): Master {
        val variants = ArrayList<Variant>()
        val audio = LinkedHashMap<String, String>()
        var pending: Map<String, String>? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pending = attrs(line.substringAfter(':'))
            } else if (line.startsWith("#EXT-X-MEDIA:")) {
                val a = attrs(line.substringAfter(':'))
                val uri = a["URI"]
                val group = a["GROUP-ID"]
                if (a["TYPE"]?.uppercase() == "AUDIO" && uri != null && group != null) audio.putIfAbsent(group, resolve(base, uri))
            } else if (!line.startsWith("#") && pending != null) {
                val p = pending
                val size = p["RESOLUTION"].orEmpty().lowercase().split('x')
                variants.add(
                    Variant(
                        resolve(base, line), p["BANDWIDTH"]?.toLongOrNull() ?: 0L,
                        size.getOrNull(0)?.toIntOrNull() ?: 0, size.getOrNull(1)?.toIntOrNull() ?: 0,
                        p["CODECS"].orEmpty(), p["AUDIO"],
                    ),
                )
                pending = null
            }
        }
        val best = variants.distinctBy { it.url }.sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.bandwidth })
        return Master(best, audio)
    }

    fun media(text: String, base: String): Media {
        var sequence = 0L
        var key: Key? = null
        var init: Segment? = null
        var seconds = 0.0
        var rangeStart = -1L
        var rangeLength = -1L
        var lastEnd = 0L
        var finished = false
        var protected = false
        var total = 0.0
        val segments = ArrayList<Segment>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                when {
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    line.startsWith("#EXTINF:") -> seconds = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    line.startsWith("#EXT-X-ENDLIST") -> finished = true
                    line.startsWith("#EXT-X-KEY:") -> {
                        val a = attrs(line.substringAfter(':'))
                        val method = a["METHOD"]?.uppercase() ?: "NONE"
                        val format = a["KEYFORMAT"]?.lowercase()
                        if (method == "NONE") {
                            key = null
                        } else {
                            if (method != "AES-128" || (format != null && format != "identity")) protected = true
                            key = Key(method, a["URI"]?.let { resolve(base, it) }, a["IV"]?.let { hex(it) })
                        }
                    }
                    line.startsWith("#EXT-X-MAP:") -> {
                        val a = attrs(line.substringAfter(':'))
                        val uri = a["URI"]
                        if (uri != null) {
                            val r = a["BYTERANGE"]?.let { range(it, 0L) }
                            init = Segment(resolve(base, uri), 0.0, -1L, key, r?.first ?: -1L, r?.second ?: -1L)
                        }
                    }
                    line.startsWith("#EXT-X-BYTERANGE:") -> {
                        val r = range(line.substringAfter(':'), lastEnd)
                        if (r != null) {
                            rangeStart = r.first
                            rangeLength = r.second
                            lastEnd = r.first + r.second
                        }
                    }
                }
                continue
            }
            segments.add(Segment(resolve(base, line), seconds, sequence + segments.size, key, rangeStart, rangeLength))
            total += seconds
            seconds = 0.0
            rangeStart = -1L
            rangeLength = -1L
        }
        return Media(segments, init, finished, protected, total)
    }

    /** "length@offset", where a missing offset means "right after the last piece". Returns start and length. */
    private fun range(s: String, after: Long): Pair<Long, Long>? {
        val length = s.substringBefore('@').trim().toLongOrNull() ?: return null
        val start = s.substringAfter('@', "").trim().toLongOrNull() ?: after
        return Pair(start, length)
    }

    /** Splits `A=1,B="x,y",C=z` into a map. Names are upper case, quotes are taken off. */
    fun attrs(s: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        while (i < s.length) {
            val eq = s.indexOf('=', i)
            if (eq < 0) break
            val name = s.substring(i, eq).trim().uppercase()
            var j = eq + 1
            val value: String
            if (j < s.length && s[j] == '"') {
                val end = s.indexOf('"', j + 1).let { if (it < 0) s.length else it }
                value = s.substring(j + 1, end)
                j = end + 1
            } else {
                val end = s.indexOf(',', j).let { if (it < 0) s.length else it }
                value = s.substring(j, end)
                j = end
            }
            out[name] = value
            i = j + 1
        }
        return out
    }

    /** "0x00ff..." as 16 bytes, padded on the left when it is shorter. */
    fun hex(s: String): ByteArray? {
        val h = s.trim().removePrefix("0x").removePrefix("0X")
        if (h.isEmpty() || h.length % 2 != 0 || h.any { Character.digit(it, 16) < 0 }) return null
        val raw = ByteArray(h.length / 2) { ((Character.digit(h[it * 2], 16) shl 4) or Character.digit(h[it * 2 + 1], 16)).toByte() }
        if (raw.size >= 16) return raw.copyOfRange(raw.size - 16, raw.size)
        return ByteArray(16 - raw.size) + raw
    }

    /** The IV a piece uses when the playlist names none: its sequence number as 16 big-endian bytes. */
    fun ivFromSequence(sequence: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) iv[15 - i] = (sequence shr (8 * i)).toByte()
        return iv
    }

    fun resolve(base: String, ref: String): String {
        val r = ref.trim()
        return try {
            URI(base).resolve(r).toString()
        } catch (e: Exception) {
            when {
                r.startsWith("http://") || r.startsWith("https://") -> r
                r.startsWith("//") -> base.substringBefore("://") + ":" + r
                r.startsWith("/") -> base.substringBefore("://") + "://" + base.substringAfter("://").substringBefore('/') + r
                else -> base.substringBefore('?').substringBeforeLast('/') + "/" + r
            }
        }
    }

    /** "1080p" for a stream with a size, "2.4 Mbps" for one with only a speed. */
    fun label(v: Variant): String = when {
        v.height > 0 -> "${v.height}p"
        v.bandwidth > 0 -> "${(v.bandwidth / 100_000L) / 10.0} Mbps"
        else -> "Stream"
    }
}
