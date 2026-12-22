package com.killswitch.sheer

import org.json.JSONArray
import org.json.JSONObject

/**
 * Saved cards and addresses, as plain data. No Android types here, so tools/AutofillTest.kt runs it on a normal JVM.
 * The engine never gives Sheer a card's security code (the class it hands over has no field for it), so there is nothing to keep.
 */
object AutofillCodec {
    const val MAX_CARDS = 20
    const val MAX_ADDRESSES = 20

    class Card(
        val id: String, var name: String, var number: String, var month: String, var year: String,
        val created: Long, var used: Long,
    )

    class Addr(
        val id: String, var name: String, var given: String, var additional: String, var family: String, var org: String,
        var street: String, var level1: String, var level2: String, var level3: String, var postal: String, var country: String,
        var tel: String, var email: String, val created: Long, var used: Long,
    ) {
        /** The same place and person, whatever else differs. Used to update instead of adding a twin. */
        fun sameAs(o: Addr): Boolean =
            norm(street) == norm(o.street) && norm(postal) == norm(o.postal) && norm(name.ifEmpty { "$given $family" }) == norm(o.name.ifEmpty { "${o.given} ${o.family}" })

        fun isEmpty(): Boolean = listOf(name, given, family, org, street, level1, level2, level3, postal, country, tel, email).all { it.isBlank() }

        /** One line for a list: the name, then the street. */
        fun label(): String {
            val who = name.ifBlank { listOf(given, family).filter { it.isNotBlank() }.joinToString(" ") }
            return listOf(who, street.replace('\n', ' ')).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { "Saved address" }
        }
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun digits(n: String): String = n.filter { it in '0'..'9' }

    /** The Luhn check every real card number passes. */
    fun luhn(number: String): Boolean {
        val d = digits(number)
        if (d.isEmpty()) return false
        var sum = 0
        var dbl = false
        for (i in d.indices.reversed()) {
            var n = d[i] - '0'
            if (dbl) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            dbl = !dbl
        }
        return sum % 10 == 0
    }

    /** 12 to 19 digits that pass the Luhn check. */
    fun validNumber(number: String): Boolean {
        val d = digits(number)
        return d.length in 12..19 && luhn(d)
    }

    fun last4(number: String): String = digits(number).takeLast(4)

    fun brand(number: String): String {
        val d = digits(number)
        fun pre(n: Int) = if (d.length >= n) d.substring(0, n).toInt() else -1
        return when {
            d.startsWith("4") -> "Visa"
            pre(2) in 51..55 || pre(4) in 2221..2720 -> "Mastercard"
            pre(2) == 34 || pre(2) == 37 -> "American Express"
            pre(4) == 6011 || pre(2) == 65 || pre(3) in 644..649 -> "Discover"
            pre(2) == 35 -> "JCB"
            else -> "Card"
        }
    }

    /** "Visa 4242": what a list shows. Never more of the number than its last four digits. */
    fun masked(number: String): String = brand(number) + " \u2022\u2022\u2022\u2022 " + last4(number)

    /** A month from 1 to 12, as two digits, or null. */
    fun cleanMonth(m: String): String? {
        val n = digits(m).toIntOrNull() ?: return null
        return if (n in 1..12) n.toString().padStart(2, '0') else null
    }

    /** A year as four digits (a two-digit year means 20xx), or null. */
    fun cleanYear(y: String): String? {
        val d = digits(y)
        return when (d.length) {
            2 -> "20$d"
            4 -> d
            else -> null
        }
    }

    /** "12/28", or empty when the date is not usable. */
    fun expiryText(month: String, year: String): String {
        val m = cleanMonth(month) ?: return ""
        val y = cleanYear(year) ?: return ""
        return "$m/${y.takeLast(2)}"
    }

    /** True when the card's last day has passed at [nowYear] and [nowMonth]. A card with no usable date is not called expired. */
    fun expired(month: String, year: String, nowYear: Int, nowMonth: Int): Boolean {
        val m = cleanMonth(month)?.toInt() ?: return false
        val y = cleanYear(year)?.toInt() ?: return false
        return y < nowYear || (y == nowYear && m < nowMonth)
    }

    /** A card as the engine gave it, cleaned: digits only, a good month and year. Null when it is not a usable card. */
    fun cleanCard(id: String, name: String?, number: String?, month: String?, year: String?, now: Long): Card? {
        val d = digits(number.orEmpty())
        if (!validNumber(d)) return null
        val m = cleanMonth(month.orEmpty()) ?: ""
        val y = cleanYear(year.orEmpty()) ?: ""
        return Card(id, name.orEmpty().trim().take(80), d, m, y, now, now)
    }

    fun encodeCards(list: List<Card>): String {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("n", it.name).put("p", it.number).put("m", it.month).put("y", it.year).put("c", it.created).put("t", it.used)) }
        return a.toString()
    }

    /** Cards from [text]. A damaged entry is skipped. A damaged file gives an empty list. */
    fun decodeCards(text: String): List<Card> {
        val out = ArrayList<Card>()
        try {
            val a = JSONArray(text)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val number = o.optString("p")
                if (id.isEmpty() || !validNumber(number)) continue
                out.add(Card(id, o.optString("n"), digits(number), o.optString("m"), o.optString("y"), o.optLong("c"), o.optLong("t")))
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }

    fun encodeAddrs(list: List<Addr>): String {
        val a = JSONArray()
        list.forEach {
            a.put(
                JSONObject().put("id", it.id).put("n", it.name).put("g", it.given).put("a", it.additional).put("f", it.family).put("o", it.org)
                    .put("s", it.street).put("l1", it.level1).put("l2", it.level2).put("l3", it.level3).put("z", it.postal).put("k", it.country)
                    .put("tel", it.tel).put("e", it.email).put("c", it.created).put("t", it.used),
            )
        }
        return a.toString()
    }

    fun decodeAddrs(text: String): List<Addr> {
        val out = ArrayList<Addr>()
        try {
            val a = JSONArray(text)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isEmpty()) continue
                val x = Addr(
                    id, o.optString("n"), o.optString("g"), o.optString("a"), o.optString("f"), o.optString("o"), o.optString("s"),
                    o.optString("l1"), o.optString("l2"), o.optString("l3"), o.optString("z"), o.optString("k"), o.optString("tel"),
                    o.optString("e"), o.optLong("c"), o.optLong("t"),
                )
                if (!x.isEmpty()) out.add(x)
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }
}
