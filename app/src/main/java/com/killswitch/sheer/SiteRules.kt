package com.killswitch.sheer

/**
 * How a site is named and what a saved answer for it can be. Plain Kotlin on purpose (no Android types):
 * tools/EngineTest.kt runs it on a normal JVM.
 */
object SiteRules {
    /** The three answers a person can give a site. The engine's own numbers are 3 (ask), 1 (allow) and 2 (block). */
    const val ASK = 0
    const val ALLOW = 1
    const val BLOCK = 2

    private val ORIGIN = Regex("^(https?)://(?:[^/?#@]*@)?(\\[[0-9a-fA-F:.]+\\]|[^/?#:@\\s]+)(?::(\\d{1,5}))?(?:[/?#]|$)", RegexOption.IGNORE_CASE)

    /** The origin of a web page (scheme, host, and port when it is not the usual one), lowercase. Null for anything that is not http or https. */
    fun originOf(url: String?): String? {
        val m = ORIGIN.find(url?.trim().orEmpty()) ?: return null
        val scheme = m.groupValues[1].lowercase()
        val host = m.groupValues[2].lowercase()
        val port = m.groupValues[3].let { if (it.isEmpty()) null else it.toIntOrNull() ?: return null }
        if (port != null && port > 65535) return null
        val usual = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (port == null || usual) "$scheme://$host" else "$scheme://$host:$port"
    }

    /** What to show for a site: the host without the scheme and without "www.". */
    fun label(origin: String): String {
        val rest = origin.substringAfter("://", origin)
        return if (rest.startsWith("www.")) rest.substring(4) else rest
    }

    /** The answer the engine's number stands for. Anything but allow and block means the site is asked. */
    fun stateOf(engineValue: Int): Int = when (engineValue) { 1 -> ALLOW; 2 -> BLOCK; else -> ASK }

    /** The number to give the engine for an answer. Asking again is its "prompt" value. */
    fun engineValue(state: Int): Int = when (state) { ALLOW -> 1; BLOCK -> 2; else -> 3 }

    fun stateName(state: Int): String = when (state) { ALLOW -> "Allowed"; BLOCK -> "Blocked"; else -> "Ask" }
}
