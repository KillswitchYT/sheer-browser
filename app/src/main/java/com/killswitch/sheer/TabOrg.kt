package com.killswitch.sheer

/** Tab groups, inactive tabs and tab search. Plain Kotlin on purpose (no Android types): tools/EngineTest.kt runs it on a normal JVM. */
object TabOrg {
    const val INACTIVE_DAYS = 14
    private const val DAY_MS = 86_400_000L
    private val SPACES = Regex("\\s+")

    /** Not shown for [days] days. Never the tab in front, a private tab, or a tab with no recorded time. */
    fun isInactive(lastUsed: Long, now: Long, selected: Boolean, incognito: Boolean, days: Int = INACTIVE_DAYS): Boolean =
        !selected && !incognito && lastUsed > 0L && now - lastUsed > days * DAY_MS

    /** Every word of the query must be in the title or the address, in any order, ignoring case. An empty query matches everything. */
    fun matches(title: String, url: String, query: String): Boolean {
        val words = query.trim().lowercase().split(SPACES).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = (title + " " + url).lowercase()
        return words.all { hay.contains(it) }
    }

    /** The next free group id. Ids start at 1; 0 means no group. */
    fun nextGroupId(used: Collection<Int>): Int = (used.maxOrNull() ?: 0) + 1

    /** "Group 1", "Group 2": the first number that no group has. */
    fun defaultName(names: Collection<String>): String {
        var n = 1
        while ("Group $n" in names) n++
        return "Group $n"
    }

    /** A name the person typed: spaces tidied, cut to 40 characters. Null when nothing is left. */
    fun cleanName(s: String): String? = s.trim().replace(SPACES, " ").take(40).trim().takeIf { it.isNotEmpty() }

    /** How long ago, in plain words: "3 days", "2 weeks", "5 months". */
    fun idleText(lastUsed: Long, now: Long): String {
        val days = ((now - lastUsed) / DAY_MS).coerceAtLeast(0L).toInt()
        return when {
            days < 14 -> "$days days"
            days < 60 -> "${days / 7} weeks"
            days < 730 -> "${days / 30} months"
            else -> "${days / 365} years"
        }
    }
}
