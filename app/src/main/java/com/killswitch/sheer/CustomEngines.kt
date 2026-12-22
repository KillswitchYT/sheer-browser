package com.killswitch.sheer

import java.net.URI

/**
 * Search engines the person added. Plain Kotlin on purpose: tools/EngineTest.kt runs it on a normal JVM.
 * Stored as text, one engine per line: name, a tab, the address with %s where the words go. Only https addresses are accepted.
 */
object CustomEngines {
    const val MAX = 8
    private const val MAX_LEN = 300

    /** The engines in [stored]. A damaged or unsafe line is skipped, so one bad line never loses the rest. */
    fun parse(stored: String): List<UrlInput.Engine> {
        val out = ArrayList<UrlInput.Engine>()
        for (line in stored.split('\n')) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val name = line.substring(0, tab).trim()
            val template = line.substring(tab + 1).trim()
            if (name.isEmpty() || name.length > 40 || '\t' in name) continue
            if (!validTemplate(template)) continue
            out.add(UrlInput.Engine(name, template))
            if (out.size >= MAX) break
        }
        return out
    }

    fun encode(list: List<UrlInput.Engine>): String = list.joinToString("\n") { it.name + "\t" + it.template }

    /** True for an https address that has a host, no spaces or control characters, and %s at least once. */
    fun validTemplate(t: String): Boolean {
        if (t.length > MAX_LEN || !t.startsWith("https://", ignoreCase = true)) return false
        if ("%s" !in t) return false
        if (t.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) return false
        val host = hostOf(t) ?: return false
        return host.isNotEmpty() && '.' in host
    }

    /** The host of a template (the %s is replaced first, so it cannot break the address). Null when it does not parse. */
    fun hostOf(t: String): String? = try {
        URI(t.replace("%s", "x")).host?.lowercase()
    } catch (e: Exception) {
        null
    }

    /** An engine from what the person typed, named after its host. Null when it is not acceptable. */
    fun fromTyped(typed: String): UrlInput.Engine? {
        val t = typed.trim()
        if (!validTemplate(t)) return null
        val name = hostOf(t)?.removePrefix("www.")?.take(40) ?: return null
        return UrlInput.Engine(name, t)
    }

    /** [list] with [e] added. Null when it is already there (same address) or the list is full. */
    fun added(list: List<UrlInput.Engine>, e: UrlInput.Engine): List<UrlInput.Engine>? {
        if (list.size >= MAX || list.any { it.template.equals(e.template, ignoreCase = true) }) return null
        return list + e
    }
}
