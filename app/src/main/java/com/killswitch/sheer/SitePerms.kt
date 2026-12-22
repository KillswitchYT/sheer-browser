package com.killswitch.sheer

import android.content.Context

/**
 * Camera and microphone answers that Sheer itself keeps, per site (origin). The engine keeps location and notification answers in its own
 * permission store, but it never saves camera and microphone, so those are written here. Private tabs never read or write this.
 */
object SitePerms {
    const val CAMERA = "camera"
    const val MICROPHONE = "microphone"

    private fun p(c: Context) = c.getSharedPreferences("siteperms", Context.MODE_PRIVATE)
    private fun key(origin: String, kind: String) = "$origin|$kind"

    /** [SiteRules.ASK], [SiteRules.ALLOW] or [SiteRules.BLOCK]. The saved numbers are the states themselves (1 and 2); a missing one is ask. */
    fun get(c: Context, origin: String, kind: String): Int = SiteRules.stateOf(p(c).getInt(key(origin, kind), 0))

    fun set(c: Context, origin: String, kind: String, state: Int) {
        val e = p(c).edit()
        if (state == SiteRules.ASK) e.remove(key(origin, kind)) else e.putInt(key(origin, kind), state)
        e.apply()
    }

    /** Every saved site with its camera and microphone answers: origin, kind, state. */
    fun all(c: Context): List<Triple<String, String, Int>> = p(c).all.mapNotNull { (k, v) ->
        val i = k.lastIndexOf('|')
        if (i <= 0 || v !is Int) null else Triple(k.substring(0, i), k.substring(i + 1), v)
    }.filter { it.third == SiteRules.ALLOW || it.third == SiteRules.BLOCK }.sortedBy { it.first }

    fun clearAll(c: Context) { p(c).edit().clear().apply() }
}
