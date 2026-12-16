package com.killswitch.sheer

/**
 * Saved logins as a CSV file in the layout Firefox exports, which Bitwarden, Firefox and most password managers import.
 * Plain Kotlin on purpose (no Android types): tools/EngineTest.kt runs it on a normal JVM.
 */
object LoginCsv {
    const val HEADER = "url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged"

    class Entry(val url: String, val username: String, val password: String, val guid: String, val created: Long, val used: Long)

    /** A field in quotes, with any quote inside it doubled. A comma, a newline or a quote in a password cannot break the row. */
    fun field(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

    fun build(entries: List<Entry>): String {
        val sb = StringBuilder(HEADER).append("\r\n")
        for (e in entries) {
            sb.append(field(e.url)).append(',')
                .append(field(e.username)).append(',')
                .append(field(e.password)).append(',')
                .append(field("")).append(',')
                .append(field(e.url)).append(',')
                .append(field("{" + e.guid + "}")).append(',')
                .append(field(e.created.toString())).append(',')
                .append(field(e.used.toString())).append(',')
                .append(field(e.used.toString()))
                .append("\r\n")
        }
        return sb.toString()
    }
}
