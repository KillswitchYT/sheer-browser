package com.killswitch.sheer

import org.json.JSONObject

/**
 * Sheer's own settings as a file, and the rules for taking such a file back in. Plain Kotlin (no Android types): tools/ImportTest.kt runs it on a normal JVM.
 *
 * A settings file is untrusted input, so only the keys listed here are ever read, each value must have the right type and a sane range or
 * form, and anything else is dropped without a word. Not in the lists on purpose: the open tabs, the blocked-trackers counter, the Bitwarden
 * device id, one-time "already asked" flags, and Tor mode (it has its own switch with its own confirmation).
 */
object SettingsCodec {
    val INT_KEYS = setOf(
        "afaddr", "afcards", "askdl", "autotext", "bwaskupd", "bwfill", "bwgenlen", "bwlock", "bwsave", "calm", "cap60", "cbanner", "etp", "fastdl",
        "fastpage", "flatpanels", "frost2", "fzoom", "https", "linkapps", "passkeys", "pip", "pmode", "privlock", "pullr", "pw_bw", "realblocks", "sb",
        "se2", "skiphid", "sugonline", "testhide", "textpct", "th", "top", "tr_online", "under",
        "dlparts", "dlmax", "dlspeed", "dlwifi", "dlbatt", "dlretry", "dlretries", "dlwait", "dltimeout", "dlrestart", "dlsort", "dlts", "dljoin",
        "dlclear", "dlbits", "dlbar", "dlhide", "dlsound", "dlvib", "dlmsg", "ton", "tdown", "tup", "tconn", "tmax", "trandom", "tport", "tdht",
        "tlsd", "tpex", "tutp", "tupnp", "tnatpmp", "tseq", "tseed", "tenc", "talltr", "tcert",
    )
    val STRING_KEYS = setOf("dlua", "tname", "ttrackers", "cse", "dns", "home", "lang")

    const val MARK = "sheer_settings"

    class Parsed(val ints: Map<String, Int>, val strings: Map<String, String>) {
        val size: Int get() = ints.size + strings.size
    }

    fun encode(ints: Map<String, Int>, strings: Map<String, String>): String {
        val i = JSONObject()
        ints.toSortedMap().forEach { (k, v) -> if (k in INT_KEYS) i.put(k, v) }
        val s = JSONObject()
        strings.toSortedMap().forEach { (k, v) -> if (k in STRING_KEYS) s.put(k, v) }
        return JSONObject().put(MARK, 1).put("ints", i).put("strings", s).toString(2)
    }

    /** A string value that is allowed for [key], cleaned, or null when it is not. */
    fun cleanString(key: String, v: String): String? = when (key) {
        "dns" -> if (Dns.ALL.any { it.key == v }) v else null
        "lang" -> if (Langs.ALL.any { it.tag == v }) v else null
        "home" -> if (v.isEmpty() || (v.length <= 2000 && UrlInput.isWeb(v) && v.none { it.isWhitespace() })) v else null
        "cse" -> CustomEngines.encode(CustomEngines.parse(v)) // anything that is not a good https engine line is dropped
        else -> null
    }

    fun cleanInt(key: String, v: Long): Int? {
        if (key !in INT_KEYS || v < -1 || v > 100_000) return null
        return v.toInt()
    }

    /** The settings in [text], or null when it is not a Sheer settings file. Unknown keys, wrong types and bad values are skipped one by one. */
    fun parse(text: String): Parsed? {
        val root = try { JSONObject(text) } catch (e: Exception) { return null }
        if (root.optInt(MARK, 0) != 1) return null
        val ints = LinkedHashMap<String, Int>()
        val strings = LinkedHashMap<String, String>()
        root.optJSONObject("ints")?.let { o ->
            val names = o.names() ?: return@let
            for (n in 0 until names.length()) {
                val k = names.optString(n)
                val raw = o.opt(k)
                if (raw is Int || raw is Long) cleanInt(k, (raw as Number).toLong())?.let { ints[k] = it }
            }
        }
        root.optJSONObject("strings")?.let { o ->
            val names = o.names() ?: return@let
            for (n in 0 until names.length()) {
                val k = names.optString(n)
                val raw = o.opt(k)
                if (k in STRING_KEYS && raw is String) cleanString(k, raw)?.let { strings[k] = it }
            }
        }
        return Parsed(ints, strings)
    }
}
