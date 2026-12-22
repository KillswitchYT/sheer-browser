package com.killswitch.sheer

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoField
import java.time.temporal.IsoFields

/**
 * What a page's date or time field holds, and the exact text the engine wants back. Plain Kotlin on purpose (no Android types):
 * tools/EngineTest.kt runs it on a normal JVM. The kinds are the engine's own numbers (GeckoSession.PromptDelegate.DateTimePrompt.Type).
 */
object DateTimeLogic {
    const val DATE = 1
    const val MONTH = 2
    const val WEEK = 3
    const val TIME = 4
    const val DATETIME = 5

    /** One picked value. A kind ignores the fields it does not use. A week is stored as its Monday. */
    data class Value(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int)

    private val RE_DATE = Regex("^(\\d{4,6})-(\\d{2})-(\\d{2})$")
    private val RE_MONTH = Regex("^(\\d{4,6})-(\\d{2})$")
    private val RE_WEEK = Regex("^(\\d{4,6})-W(\\d{2})$")
    private val RE_TIME = Regex("^(\\d{2}):(\\d{2})(:\\d{2}(\\.\\d{1,3})?)?$")
    private val RE_DT = Regex("^(\\d{4,6})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2})(:\\d{2}(\\.\\d{1,3})?)?$")

    fun now(): Value = LocalDateTime.now().let { Value(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute) }

    private fun date(y: Int, m: Int, d: Int): LocalDate? = try { LocalDate.of(y, m, d) } catch (e: DateTimeException) { null }
    private fun timeOk(h: Int, m: Int) = h in 0..23 && m in 0..59

    /** The Monday of the week that holds this date. */
    fun weekStart(v: Value): Value {
        val d = LocalDate.of(v.year, v.month, v.day).with(ChronoField.DAY_OF_WEEK, 1)
        return v.copy(year = d.year, month = d.monthValue, day = d.dayOfMonth)
    }

    /** Null when the text is not a valid value of this kind (a page may hand over an empty or odd default). */
    fun parse(type: Int, text: String?): Value? {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return null
        when (type) {
            DATE -> RE_DATE.matchEntire(t)?.let { m ->
                val d = date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) ?: return null
                return Value(d.year, d.monthValue, d.dayOfMonth, 0, 0)
            }
            MONTH -> RE_MONTH.matchEntire(t)?.let { m ->
                val d = date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), 1) ?: return null
                return Value(d.year, d.monthValue, 1, 0, 0)
            }
            WEEK -> RE_WEEK.matchEntire(t)?.let { m ->
                val y = m.groupValues[1].toInt()
                val w = m.groupValues[2].toInt()
                if (w < 1 || w > 53) return null
                val d = try { LocalDate.of(y, 1, 4).with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, w.toLong()).with(ChronoField.DAY_OF_WEEK, 1) } catch (e: DateTimeException) { return null }
                if (d.get(IsoFields.WEEK_BASED_YEAR) != y) return null // week 53 of a year that has only 52
                return Value(d.year, d.monthValue, d.dayOfMonth, 0, 0)
            }
            TIME -> RE_TIME.matchEntire(t)?.let { m ->
                val h = m.groupValues[1].toInt()
                val mi = m.groupValues[2].toInt()
                if (!timeOk(h, mi)) return null
                val n = now()
                return n.copy(hour = h, minute = mi)
            }
            DATETIME -> RE_DT.matchEntire(t)?.let { m ->
                val d = date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) ?: return null
                val h = m.groupValues[4].toInt()
                val mi = m.groupValues[5].toInt()
                if (!timeOk(h, mi)) return null
                return Value(d.year, d.monthValue, d.dayOfMonth, h, mi)
            }
        }
        return null
    }

    /** The text the engine wants back for this kind. */
    fun format(type: Int, v: Value): String = when (type) {
        DATE -> "%04d-%02d-%02d".format(v.year, v.month, v.day)
        MONTH -> "%04d-%02d".format(v.year, v.month)
        WEEK -> LocalDate.of(v.year, v.month, v.day).let { "%04d-W%02d".format(it.get(IsoFields.WEEK_BASED_YEAR), it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)) }
        TIME -> "%02d:%02d".format(v.hour, v.minute)
        else -> "%04d-%02d-%02dT%02d:%02d".format(v.year, v.month, v.day, v.hour, v.minute)
    }

    private fun dateKey(v: Value): Long = v.year * 10000L + v.month * 100L + v.day

    /** One number per value, so values of one kind can be compared. A week counts as its Monday. */
    fun key(type: Int, v: Value): Long = when (type) {
        MONTH -> v.year * 100L + v.month
        WEEK -> dateKey(weekStart(v))
        TIME -> v.hour * 100L + v.minute
        DATETIME -> dateKey(v) * 10000L + v.hour * 100L + v.minute
        else -> dateKey(v)
    }

    /** Whether [v] is inside the page's limits. A time range that runs past midnight (min after max) is not checked. */
    fun fits(type: Int, v: Value, min: Value?, max: Value?): Boolean {
        val k = key(type, v)
        if (type == TIME && min != null && max != null && key(type, min) > key(type, max)) return true
        if (min != null && k < key(type, min)) return false
        if (max != null && k > key(type, max)) return false
        return true
    }

    /** The nearest allowed value: [v] itself when it fits, else the limit it broke. */
    fun clamp(type: Int, v: Value, min: Value?, max: Value?): Value {
        if (fits(type, v, min, max)) return v
        if (min != null && key(type, v) < key(type, min)) return min
        return max ?: v
    }

    fun daysIn(year: Int, month: Int): Int = YearMonth.of(year, month).lengthOfMonth()

    /** How many empty cells come before the 1st in a week grid that starts on [firstIso] (1 Monday to 7 Sunday). */
    fun lead(year: Int, month: Int, firstIso: Int): Int =
        (LocalDate.of(year, month, 1).dayOfWeek.value - firstIso + 7) % 7

    /** Android's Calendar numbers days 1 Sunday to 7 Saturday; this turns that into 1 Monday to 7 Sunday. */
    fun isoFirstDay(calendarFirst: Int): Int = if (calendarFirst == 1) 7 else (calendarFirst - 1).coerceIn(1, 7)

    /** A month plus or minus some months; the day stays, or shrinks to the end of a shorter month. */
    fun addMonths(v: Value, n: Int): Value {
        val ym = YearMonth.of(v.year, v.month).plusMonths(n.toLong())
        return v.copy(year = ym.year, month = ym.monthValue, day = minOf(v.day, ym.lengthOfMonth()))
    }

    /** The page's step for minutes: a step of 900 seconds gives 15. Anything that is not a whole number of minutes under an hour gives 1. */
    fun minuteStep(step: String?): Int {
        val s = step?.trim()?.toDoubleOrNull() ?: return 1
        val sec = s.toInt()
        return if (sec >= 60 && sec < 3600 && sec % 60 == 0) sec / 60 else 1
    }

    /** The hour after pressing up (+1) or down (-1). In 12 hour mode the hour stays in its half of the day (AM or PM has its own buttons). */
    fun stepHour(h: Int, d: Int, is24: Boolean): Int =
        if (is24) (h + d + 24) % 24 else (h % 12 + d + 12) % 12 + (if (h >= 12) 12 else 0)

    /** The minute after one press, in steps of [step]. It wraps inside the hour and never moves the hour. */
    fun stepMinute(m: Int, d: Int, step: Int): Int {
        val s = step.coerceAtLeast(1)
        return ((m / s) * s + d * s + 60) % 60
    }
}
