package com.killswitch.sheer.ui

/** The search box on the Settings page: finds rows by what they are called and what they say. No Android types, so it is tested on a plain JVM. */
object SettingsSearch {
    /** Every typed word has to appear somewhere. A title that starts with a word counts most, then a title that contains it, then the page name, then the small print. */
    fun find(query: String, hits: List<SettingsHit> = SETTINGS_INDEX, limit: Int = 30): List<SettingsHit> {
        val words = query.lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return hits.mapNotNull { h ->
            val title = h.title.lowercase()
            val page = h.pageTitle.lowercase()
            val rest = (h.sub + ' ' + h.words).lowercase()
            var score = 0
            for (w in words) {
                score += when {
                    title.startsWith(w) -> 6
                    title.contains(' ' + w) -> 5
                    title.contains(w) -> 4
                    page.contains(w) -> 2
                    rest.contains(w) -> 1
                    else -> return@mapNotNull null
                }
            }
            h to score
        }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.page + "/" + it.title }.take(limit)
    }
}
