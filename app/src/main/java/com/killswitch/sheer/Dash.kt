package com.killswitch.sheer

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil

/**
 * Reads a DASH manifest (.mpd) into the same shapes as an HLS playlist, so the quality list, the parallel download and the joining of
 * video and sound are shared. One quality is named by a "#dash=period-set-representation" ending on the manifest's address.
 * Protected (DRM) and live streams are reported, never opened. Plain Java XML, so tools/EngineTest.kt can run it.
 */
object Dash {
    private const val MAX_PIECES = 20_000

    class Stream(val master: Hls.Master, val seconds: Double, val live: Boolean, val protected: Boolean)

    private class Rep(
        val key: String, val video: Boolean, val bandwidth: Long, val width: Int, val height: Int, val codecs: String,
        val mime: String, val protected: Boolean, val chain: List<Element>, val base: String,
    )

    private class Period(val reps: List<Rep>, val seconds: Double)

    fun isDash(text: String): Boolean = text.take(4000).contains("<MPD") || text.take(4000).contains(":MPD")

    fun read(text: String, url: String): Stream {
        val root = root(text)
        val period = longest(root, url)
        val videos = best(period.reps.filter { it.video })
        val audios = best(period.reps.filter { !it.video })
        val sound = audios.maxByOrNull { it.bandwidth }
        val at = url.substringBefore('#') + "#dash="
        val variants = if (videos.isNotEmpty()) {
            // One entry for each height: the panel names a quality by its height only.
            videos.groupBy { if (it.height > 0) it.height.toLong() else -it.bandwidth }.values
                .map { same -> same.maxByOrNull { it.bandwidth }!! }
                .sortedByDescending { it.height * 1_000_000_000L + it.bandwidth }
                .map { Hls.Variant(at + it.key, it.bandwidth, it.width, it.height, it.codecs, if (sound != null) "a" else null) }
        } else {
            audios.sortedByDescending { it.bandwidth }.map { Hls.Variant(at + it.key, it.bandwidth, 0, 0, it.codecs, null) }
        }
        val audio: Map<String, String> = if (videos.isNotEmpty() && sound != null) mapOf("a" to at + sound.key) else emptyMap()
        val locked = (videos + audios).isNotEmpty() && (videos + audios).all { it.protected }
        return Stream(Hls.Master(variants, audio), period.seconds, root.getAttribute("type") == "dynamic", locked)
    }

    /** The pieces of the one quality named at the end of [url]. */
    fun media(text: String, url: String): Hls.Media {
        val root = root(text)
        val period = longest(root, url)
        val key = url.substringAfter("#dash=", "")
        val rep = period.reps.firstOrNull { it.key == key } ?: throw IOException("This quality is no longer listed")
        val live = root.getAttribute("type") == "dynamic"
        if (rep.protected) return Hls.Media(emptyList(), null, !live, true, period.seconds)
        val (init, pieces) = pieces(rep, period.seconds)
        for (p in pieces + listOfNotNull(init)) {
            if (!p.url.startsWith("http://") && !p.url.startsWith("https://")) throw IOException("The stream points somewhere unsafe")
        }
        return Hls.Media(pieces, init, !live, false, period.seconds)
    }

    /** WebM cannot go into an MP4 file, so it is only offered when there is nothing else. */
    private fun best(reps: List<Rep>): List<Rep> = reps.filter { !it.mime.endsWith("webm") }.ifEmpty { reps }

    private fun root(text: String): Element {
        // A manifest has no use for a document type, and entity tricks need one.
        if (text.contains("<!DOCTYPE") || text.contains("<!ENTITY")) throw IOException("Not a stream manifest")
        return try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            val root = f.newDocumentBuilder().parse(ByteArrayInputStream(text.trim().removePrefix("\uFEFF").toByteArray())).documentElement
            if (root.localName != "MPD") throw IOException("Not a stream manifest")
            root
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Could not read the stream manifest")
        }
    }

    private fun children(e: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        var n: Node? = e.firstChild
        while (n != null) {
            if (n is Element && n.localName == name) out.add(n)
            n = n.nextSibling
        }
        return out
    }

    private fun under(base: String, e: Element): String {
        val rel = children(e, "BaseURL").firstOrNull()?.textContent?.trim().orEmpty()
        return if (rel.isEmpty()) base else URL(URL(base), rel).toString()
    }

    /** Adverts often sit in periods of their own, so the longest period is the thing itself. */
    private fun longest(root: Element, url: String): Period {
        val total = duration(root.getAttribute("mediaPresentationDuration"))
        val top = under(url.substringBefore('#'), root)
        val periods = children(root, "Period")
        val starts = DoubleArray(periods.size)
        val lengths = DoubleArray(periods.size)
        var clock = 0.0
        for ((i, p) in periods.withIndex()) {
            starts[i] = if (p.hasAttribute("start")) duration(p.getAttribute("start")) else clock
            lengths[i] = duration(p.getAttribute("duration"))
            clock = starts[i] + lengths[i]
        }
        for (i in periods.indices) {
            if (lengths[i] <= 0) {
                val end = if (i + 1 < periods.size) starts[i + 1] else total
                lengths[i] = maxOf(end - starts[i], 0.0)
            }
        }
        val pick = periods.indices.maxByOrNull { lengths[it] } ?: throw IOException("Nothing listed in this stream")
        val period = periods[pick]
        val periodBase = under(top, period)
        val reps = ArrayList<Rep>()
        for ((a, set) in children(period, "AdaptationSet").withIndex()) {
            val setBase = under(periodBase, set)
            for ((r, rep) in children(set, "Representation").withIndex()) {
                fun at(name: String) = rep.getAttribute(name).ifEmpty { set.getAttribute(name) }
                val mime = at("mimeType")
                val codecs = at("codecs")
                val kind = set.getAttribute("contentType").ifEmpty { mime.substringBefore('/') }
                val video = when {
                    kind == "video" -> true
                    kind == "audio" -> false
                    kind.isNotEmpty() && kind != "application" -> continue
                    codecs.startsWith("avc") || codecs.startsWith("hvc") || codecs.startsWith("hev") || codecs.startsWith("av01") || codecs.startsWith("vp") -> true
                    codecs.startsWith("mp4a") || codecs.startsWith("opus") || codecs.startsWith("ac-3") || codecs.startsWith("ec-3") -> false
                    else -> continue
                }
                reps.add(
                    Rep(
                        "$pick-$a-$r", video, at("bandwidth").toLongOrNull() ?: 0L, at("width").toIntOrNull() ?: 0,
                        at("height").toIntOrNull() ?: 0, codecs, mime,
                        children(set, "ContentProtection").isNotEmpty() || children(rep, "ContentProtection").isNotEmpty(),
                        listOf(period, set, rep), under(setBase, rep),
                    ),
                )
            }
        }
        return Period(reps, lengths[pick])
    }

    private fun piece(url: String, seconds: Double, n: Long, range: String = ""): Hls.Segment {
        val from = range.substringBefore('-').toLongOrNull()
        val to = range.substringAfter('-', "").toLongOrNull()
        return if (from != null && to != null && to >= from) Hls.Segment(url, seconds, n, null, from, to - from + 1)
        else Hls.Segment(url, seconds, n, null, -1L, -1L)
    }

    /** The header piece and the media pieces, from a template, a list, or simply one whole file. */
    private fun pieces(rep: Rep, seconds: Double): Pair<Hls.Segment?, List<Hls.Segment>> {
        fun join(rel: String) = if (rel.isEmpty()) rep.base else URL(URL(rep.base), rel).toString()

        val templates = rep.chain.flatMap { children(it, "SegmentTemplate") }
        if (templates.isNotEmpty()) {
            // Settings on a representation override those of its set and period.
            fun attr(name: String) = templates.lastOrNull { it.hasAttribute(name) }?.getAttribute(name).orEmpty()
            val scale = attr("timescale").toLongOrNull()?.takeIf { it > 0 } ?: 1L
            val first = attr("startNumber").toLongOrNull() ?: 1L
            val each = attr("duration").toLongOrNull() ?: 0L
            val id = rep.chain.last().getAttribute("id")
            val media = attr("media")
            if (media.isEmpty()) throw IOException("Nothing to save in this stream")
            val init = attr("initialization").takeIf { it.isNotEmpty() }
                ?.let { piece(join(fill(it, id, rep.bandwidth, first, 0)), 0.0, 0) }
            val out = ArrayList<Hls.Segment>()
            fun add(number: Long, time: Long, length: Long) {
                if (out.size >= MAX_PIECES) throw IOException("This stream has too many pieces")
                out.add(piece(join(fill(media, id, rep.bandwidth, number, time)), length.toDouble() / scale, number))
            }
            val line = templates.flatMap { children(it, "SegmentTimeline") }.lastOrNull()
            if (line != null) {
                val entries = children(line, "S")
                var time = 0L
                var number = first
                for ((i, s) in entries.withIndex()) {
                    time = s.getAttribute("t").toLongOrNull() ?: time
                    val d = s.getAttribute("d").toLongOrNull() ?: 0L
                    if (d <= 0) continue
                    var repeat = s.getAttribute("r").toLongOrNull() ?: 0L
                    if (repeat < 0) {
                        // "Until the next entry, or the end."
                        val end = entries.getOrNull(i + 1)?.getAttribute("t")?.toLongOrNull()
                            ?: ((attr("presentationTimeOffset").toLongOrNull() ?: 0L) + (seconds * scale).toLong())
                        repeat = maxOf((end - time + d - 1) / d - 1, 0L)
                    }
                    for (k in 0..repeat) {
                        add(number++, time, d)
                        time += d
                    }
                }
            } else {
                if (each <= 0 || seconds <= 0) throw IOException("Nothing to save in this stream")
                val count = ceil(seconds * scale / each - 0.0001).toLong()
                for (k in 0 until count) add(first + k, k * each, each)
            }
            return init to out
        }

        val list = rep.chain.flatMap { children(it, "SegmentList") }.lastOrNull()
        if (list != null) {
            val init = children(list, "Initialization").firstOrNull()
                ?.let { piece(join(it.getAttribute("sourceURL")), 0.0, 0, it.getAttribute("range")) }
            val urls = children(list, "SegmentURL")
            if (urls.size > MAX_PIECES) throw IOException("This stream has too many pieces")
            return init to urls.mapIndexed { i, s -> piece(join(s.getAttribute("media")), 0.0, i.toLong(), s.getAttribute("mediaRange")) }
        }

        // SegmentBase or nothing at all: the address is the whole file, header included.
        return null to listOf(piece(rep.base, seconds, 0))
    }

    private val SLOT = Regex("\\$(RepresentationID|Number|Time|Bandwidth|)(?:%0(\\d{1,2})d)?\\$")

    private fun fill(template: String, id: String, bandwidth: Long, number: Long, time: Long): String = SLOT.replace(template) { m ->
        val value = when (m.groupValues[1]) {
            "RepresentationID" -> id
            "Number" -> number.toString()
            "Time" -> time.toString()
            "Bandwidth" -> bandwidth.toString()
            else -> "$"
        }
        val width = m.groupValues[2].toIntOrNull() ?: 0
        value.padStart(width, '0')
    }

    private val ISO = Regex("P(?:([\\d.]+)D)?(?:T(?:([\\d.]+)H)?(?:([\\d.]+)M)?(?:([\\d.]+)S)?)?")

    /** "PT1H2M3.5S" in seconds, 0 when missing or unreadable. */
    fun duration(text: String): Double {
        // Some packagers write zero years and months first.
        val m = ISO.matchEntire(text.trim().replaceFirst("P0Y0M", "P")) ?: return 0.0
        fun n(i: Int) = m.groupValues[i].toDoubleOrNull() ?: 0.0
        return n(1) * 86400 + n(2) * 3600 + n(3) * 60 + n(4)
    }
}
