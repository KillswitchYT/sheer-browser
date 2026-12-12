package com.killswitch.sheer

import java.security.SecureRandom

/** Makes strong random passwords. No Android types, so it is tested on a JVM. Uses [SecureRandom] only, and every pick is unbiased (nextInt). */
object PasswordGen {
    private val rnd = SecureRandom()
    const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    const val DIGITS = "0123456789"
    const val SPECIAL = "!@#\$%^&*" // the set that nearly every site accepts

    /**
     * A password of [length] characters (8 to 64) with at least two lowercase, two uppercase, two digits and two special characters,
     * in random order, never starting with a digit or special character (some sites refuse that).
     */
    fun make(length: Int = 20): String {
        val len = length.coerceIn(8, 64)
        val all = LOWER + UPPER + DIGITS + SPECIAL
        val chars = ArrayList<Char>(len)
        for (g in listOf(LOWER, UPPER, DIGITS, SPECIAL)) repeat(2) { chars.add(g[rnd.nextInt(g.length)]) }
        while (chars.size < len) chars.add(all[rnd.nextInt(all.length)])
        for (i in chars.size - 1 downTo 1) { val j = rnd.nextInt(i + 1); val t = chars[i]; chars[i] = chars[j]; chars[j] = t }
        if (!chars[0].isLetter()) {
            val k = chars.indexOfFirst { it.isLetter() }
            val t = chars[0]; chars[0] = chars[k]; chars[k] = t
        }
        return chars.joinToString("")
    }
}
