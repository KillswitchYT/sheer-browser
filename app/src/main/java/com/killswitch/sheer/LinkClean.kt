package com.killswitch.sheer

/** Takes tracking parameters (utm_source, fbclid and friends) off a link and says how many it took. Plain text work, so it runs on a plain JVM too. */
object LinkClean {
    class Result(val url: String, val removed: Int)

    private val exact = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "gad_source", "gad_campaignid", "msclkid", "yclid", "twclid", "ttclid",
        "li_fat_id", "igshid", "igsh", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "mkt_tok", "vero_id", "wickedid", "oly_anon_id", "oly_enc_id",
        "ref_src", "ref_url", "_ga", "_gl", "ocid", "s_cid", "trk", "trkinfo", "fb_action_ids", "fb_action_types", "fb_source", "fb_ref", "spm",
        "pk_campaign", "pk_kwd", "pk_keyword", "pk_source", "pk_medium", "pk_content",
    )
    private val prefixes = listOf("utm_", "mtm_", "hsa_")

    /** "si" is only a tracker on these sites; elsewhere it can be a real parameter. */
    private val siHosts = listOf("youtube.com", "youtu.be", "spotify.com")

    fun clean(url: String): Result {
        val hash = url.indexOf('#')
        val frag = if (hash >= 0) url.substring(hash) else ""
        val head = if (hash >= 0) url.substring(0, hash) else url
        val q = head.indexOf('?')
        if (q < 0) return Result(url, 0)
        val base = head.substring(0, q)
        val host = hostOf(base)
        val kept = ArrayList<String>()
        var removed = 0
        for (part in head.substring(q + 1).split('&')) {
            if (part.isEmpty()) continue
            if (isTracker(part.substringBefore('=').lowercase(), host)) removed++ else kept.add(part)
        }
        if (removed == 0) return Result(url, 0)
        return Result(base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + frag, removed)
    }

    private fun isTracker(key: String, host: String): Boolean =
        key in exact || prefixes.any { key.startsWith(it) } || (key == "si" && siHosts.any { host == it || host.endsWith(".$it") })

    private fun hostOf(u: String): String = u.substringAfter("://", u).substringBefore('/').substringAfter('@').substringBefore(':').lowercase()
}
