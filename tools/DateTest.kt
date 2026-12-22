import com.killswitch.sheer.DateTimeLogic
import com.killswitch.sheer.UrlInput

/** The date and time pickers' logic and the homepage check. Reference values come from Python's datetime (an independent implementation). */
fun dateTests() {
    section("date and time pickers: the text the engine wants")
    val D = DateTimeLogic
    val weekVec = listOf(
        Triple("2020-12-31", "2020-W53", "2020-12-28"),
        Triple("2021-01-03", "2020-W53", "2020-12-28"),
        Triple("2026-01-01", "2026-W01", "2025-12-29"),
        Triple("2024-12-30", "2025-W01", "2024-12-30"),
        Triple("2027-01-01", "2026-W53", "2026-12-28"),
        Triple("2024-02-29", "2024-W09", "2024-02-26"),
        Triple("2000-01-01", "1999-W52", "1999-12-27"),
        Triple("1999-12-31", "1999-W52", "1999-12-27"),
        Triple("2026-12-14", "2026-W51", "2026-12-14"),
        Triple("2031-03-04", "2031-W10", "2031-03-03"),
        Triple("2050-06-10", "2050-W23", "2050-06-06"),
        Triple("2033-07-20", "2033-W29", "2033-07-18"),
        Triple("2031-01-27", "2031-W05", "2031-01-27"),
        Triple("2041-02-13", "2041-W07", "2041-02-11"),
        Triple("2055-05-24", "2055-W21", "2055-05-24"),
        Triple("1984-01-28", "1984-W04", "1984-01-23"),
        Triple("1983-02-18", "1983-W07", "1983-02-14"),
        Triple("2041-11-07", "2041-W45", "2041-11-04"),
        Triple("2035-05-14", "2035-W20", "2035-05-14"),
        Triple("1983-05-29", "1983-W21", "1983-05-23"),
        Triple("1966-11-21", "1966-W47", "1966-11-21"),
        Triple("2030-02-17", "2030-W07", "2030-02-11"),
        Triple("2004-06-09", "2004-W24", "2004-06-07"),
        Triple("1975-06-11", "1975-W24", "1975-06-09"),
        Triple("1966-04-09", "1966-W14", "1966-04-04"),
        Triple("2046-08-28", "2046-W35", "2046-08-27"),
        Triple("1957-07-07", "1957-W27", "1957-07-01"),
        Triple("2056-11-02", "2056-W44", "2056-10-30"),
        Triple("2021-01-30", "2021-W04", "2021-01-25"),
        Triple("2031-04-13", "2031-W15", "2031-04-07"),
        Triple("1978-04-05", "1978-W14", "1978-04-03"),
        Triple("1952-09-10", "1952-W37", "1952-09-08"),
        Triple("2044-10-21", "2044-W42", "2044-10-17"),
        Triple("1961-05-02", "1961-W18", "1961-05-01"),
        Triple("1960-09-07", "1960-W36", "1960-09-05"),
        Triple("1956-05-25", "1956-W21", "1956-05-21"),
        Triple("1984-02-17", "1984-W07", "1984-02-13"),
        Triple("1993-05-30", "1993-W21", "1993-05-24"),
        Triple("2057-08-03", "2057-W31", "2057-07-30"),
        Triple("1955-05-26", "1955-W21", "1955-05-23"),
        Triple("2033-03-30", "2033-W13", "2033-03-28"),
        Triple("2008-07-18", "2008-W29", "2008-07-14"),
        Triple("2029-01-16", "2029-W03", "2029-01-15"),
        Triple("2056-01-14", "2056-W02", "2056-01-10"),
        Triple("1985-01-17", "1985-W03", "1985-01-14"),
        Triple("2043-02-23", "2043-W09", "2043-02-23"),
        Triple("1991-12-04", "1991-W49", "1991-12-02"),
        Triple("2002-10-12", "2002-W41", "2002-10-07"),
        Triple("2039-09-04", "2039-W35", "2039-08-29")
    )
    val leadVec = listOf(
        intArrayOf(1990, 11, 1, 3, 30),
        intArrayOf(1990, 11, 7, 4, 30),
        intArrayOf(2000, 8, 1, 1, 31),
        intArrayOf(2000, 8, 7, 2, 31),
        intArrayOf(2025, 7, 1, 1, 31),
        intArrayOf(2025, 7, 7, 2, 31),
        intArrayOf(2060, 2, 1, 6, 29),
        intArrayOf(2060, 2, 7, 0, 29),
        intArrayOf(2022, 6, 1, 2, 30),
        intArrayOf(2022, 6, 7, 3, 30),
        intArrayOf(2019, 9, 1, 6, 30),
        intArrayOf(2019, 9, 7, 0, 30),
        intArrayOf(2026, 1, 1, 3, 31),
        intArrayOf(2026, 1, 7, 4, 31),
        intArrayOf(1998, 10, 1, 3, 31),
        intArrayOf(1998, 10, 7, 4, 31),
        intArrayOf(2003, 7, 1, 1, 31),
        intArrayOf(2003, 7, 7, 2, 31),
        intArrayOf(2003, 5, 1, 3, 31),
        intArrayOf(2003, 5, 7, 4, 31),
        intArrayOf(2039, 2, 1, 1, 28),
        intArrayOf(2039, 2, 7, 2, 28),
        intArrayOf(1992, 11, 1, 6, 30),
        intArrayOf(1992, 11, 7, 0, 30),
        intArrayOf(1990, 4, 1, 6, 30),
        intArrayOf(1990, 4, 7, 0, 30),
        intArrayOf(2016, 1, 1, 4, 31),
        intArrayOf(2016, 1, 7, 5, 31),
        intArrayOf(2050, 7, 1, 4, 31),
        intArrayOf(2050, 7, 7, 5, 31),
        intArrayOf(2040, 7, 1, 6, 31),
        intArrayOf(2040, 7, 7, 0, 31),
        intArrayOf(1999, 10, 1, 4, 31),
        intArrayOf(1999, 10, 7, 5, 31),
        intArrayOf(2015, 11, 1, 6, 30),
        intArrayOf(2015, 11, 7, 0, 30),
        intArrayOf(2024, 6, 1, 5, 30),
        intArrayOf(2024, 6, 7, 6, 30),
        intArrayOf(2001, 5, 1, 1, 31),
        intArrayOf(2001, 5, 7, 2, 31),
        intArrayOf(2032, 1, 1, 3, 31),
        intArrayOf(2032, 1, 7, 4, 31),
        intArrayOf(2042, 2, 1, 5, 28),
        intArrayOf(2042, 2, 7, 6, 28),
        intArrayOf(2007, 4, 1, 6, 30),
        intArrayOf(2007, 4, 7, 0, 30),
        intArrayOf(2002, 1, 1, 1, 31),
        intArrayOf(2002, 1, 7, 2, 31),
        intArrayOf(1997, 8, 1, 4, 31),
        intArrayOf(1997, 8, 7, 5, 31),
        intArrayOf(2052, 3, 1, 4, 31),
        intArrayOf(2052, 3, 7, 5, 31),
        intArrayOf(2014, 8, 1, 4, 31),
        intArrayOf(2014, 8, 7, 5, 31),
        intArrayOf(2055, 4, 1, 3, 30),
        intArrayOf(2055, 4, 7, 4, 30),
        intArrayOf(2006, 7, 1, 5, 31),
        intArrayOf(2006, 7, 7, 6, 31),
        intArrayOf(2039, 2, 1, 1, 28),
        intArrayOf(2039, 2, 7, 2, 28)
    )

    for ((date, week, monday) in weekVec) {
        val v = D.parse(D.DATE, date)!!
        check("$date is in $week", D.format(D.WEEK, v) == week)
        val m = D.weekStart(v)
        check("the Monday of $date is $monday", D.format(D.DATE, m) == monday)
        val back = D.parse(D.WEEK, week)
        check("$week parses back to $monday", back != null && D.format(D.DATE, back) == monday)
    }
    for (r in leadVec) {
        check("lead of ${r[0]}-${r[1]} starting on day ${r[2]} is ${r[3]}", D.lead(r[0], r[1], r[2]) == r[3])
        check("${r[0]}-${r[1]} has ${r[4]} days", D.daysIn(r[0], r[1]) == r[4])
    }
    check("Sunday first from Android's Calendar is 7, Monday is 1, Saturday is 6", D.isoFirstDay(1) == 7 && D.isoFirstDay(2) == 1 && D.isoFirstDay(7) == 6)

    // round trips of every kind
    check("date round trip", D.format(D.DATE, D.parse(D.DATE, "2026-11-20")!!) == "2026-11-20")
    check("month round trip", D.format(D.MONTH, D.parse(D.MONTH, "2026-11")!!) == "2026-11")
    check("time round trip", D.format(D.TIME, D.parse(D.TIME, "07:05")!!) == "07:05")
    check("datetime round trip", D.format(D.DATETIME, D.parse(D.DATETIME, "2026-11-20T14:30")!!) == "2026-11-20T14:30")
    check("a time with seconds still parses", D.parse(D.TIME, "14:30:15.250")?.let { it.hour == 14 && it.minute == 30 } == true)
    check("a datetime with a space and seconds still parses", D.parse(D.DATETIME, "2026-11-20 14:30:00")?.minute == 30)

    // text that is not a value of that kind
    for (bad in listOf("", "  ", "2026-13-01", "2026-02-30", "2026-11", "20261120", "26-11-20", "2026-11-20T14:30", "hello"))
        check("not a date: \"$bad\"", D.parse(D.DATE, bad) == null)
    check("February 29 only in a leap year", D.parse(D.DATE, "2024-02-29") != null && D.parse(D.DATE, "2026-02-29") == null && D.parse(D.DATE, "2100-02-29") == null)
    check("month 00 and 13 are refused", D.parse(D.MONTH, "2026-00") == null && D.parse(D.MONTH, "2026-13") == null)
    check("week 00, 54 and a 53 in a 52 week year are refused", D.parse(D.WEEK, "2026-W00") == null && D.parse(D.WEEK, "2026-W54") == null && D.parse(D.WEEK, "2025-W53") == null && D.parse(D.WEEK, "2026-W53") != null)
    check("hour 24 and minute 60 are refused", D.parse(D.TIME, "24:00") == null && D.parse(D.TIME, "12:60") == null && D.parse(D.DATETIME, "2026-11-20T25:00") == null)
    check("a time is not a date", D.parse(D.DATE, "14:30") == null && D.parse(D.TIME, "2026-11-20") == null)

    section("date and time pickers: limits and steps")
    val lo = D.parse(D.DATE, "2026-03-10")!!
    val hi = D.parse(D.DATE, "2026-03-20")!!
    check("inside the limits fits", D.fits(D.DATE, D.parse(D.DATE, "2026-03-15")!!, lo, hi))
    check("the limits themselves fit", D.fits(D.DATE, lo, lo, hi) && D.fits(D.DATE, hi, lo, hi))
    check("outside the limits does not fit", !D.fits(D.DATE, D.parse(D.DATE, "2026-03-09")!!, lo, hi) && !D.fits(D.DATE, D.parse(D.DATE, "2026-03-21")!!, lo, hi))
    check("no limits fit everything", D.fits(D.DATE, lo, null, null))
    check("clamp moves a low value up and a high value down", D.format(D.DATE, D.clamp(D.DATE, D.parse(D.DATE, "2020-01-01")!!, lo, hi)) == "2026-03-10" && D.format(D.DATE, D.clamp(D.DATE, D.parse(D.DATE, "2030-01-01")!!, lo, hi)) == "2026-03-20")
    val tlo = D.parse(D.TIME, "09:00")!!
    val thi = D.parse(D.TIME, "17:30")!!
    check("time limits work", D.fits(D.TIME, D.parse(D.TIME, "12:00")!!, tlo, thi) && !D.fits(D.TIME, D.parse(D.TIME, "08:59")!!, tlo, thi) && !D.fits(D.TIME, D.parse(D.TIME, "17:31")!!, tlo, thi))
    check("a time range past midnight is not checked", D.fits(D.TIME, D.parse(D.TIME, "03:00")!!, D.parse(D.TIME, "22:00")!!, D.parse(D.TIME, "06:00")!!))
    check("a week fits by its Monday", D.fits(D.WEEK, D.parse(D.DATE, "2026-03-15")!!, D.parse(D.WEEK, "2026-W11")!!, D.parse(D.WEEK, "2026-W12")!!) && !D.fits(D.WEEK, D.parse(D.DATE, "2026-03-08")!!, D.parse(D.WEEK, "2026-W11")!!, D.parse(D.WEEK, "2026-W12")!!))
    check("month limits compare year and month only", D.fits(D.MONTH, D.parse(D.DATE, "2026-03-31")!!, D.parse(D.MONTH, "2026-03"), D.parse(D.MONTH, "2026-03")) && !D.fits(D.MONTH, D.parse(D.DATE, "2026-04-01")!!, D.parse(D.MONTH, "2026-03"), D.parse(D.MONTH, "2026-03")))

    check("adding months keeps the day or shrinks it to a short month", D.addMonths(D.parse(D.DATE, "2026-01-31")!!, 1).let { it.month == 2 && it.day == 28 } && D.addMonths(D.parse(D.DATE, "2026-03-31")!!, -1).day == 28 && D.addMonths(D.parse(D.DATE, "2026-12-15")!!, 1).let { it.year == 2027 && it.month == 1 && it.day == 15 } && D.addMonths(D.parse(D.DATE, "2026-01-15")!!, -1).let { it.year == 2025 && it.month == 12 })
    check("a 900 second step is 15 minutes", D.minuteStep("900") == 15 && D.minuteStep("60") == 1 && D.minuteStep("1") == 1 && D.minuteStep(null) == 1 && D.minuteStep("abc") == 1 && D.minuteStep("90") == 1 && D.minuteStep("7200") == 1 && D.minuteStep("300.0") == 5)
    check("24 hour steps wrap", D.stepHour(23, 1, true) == 0 && D.stepHour(0, -1, true) == 23 && D.stepHour(10, 1, true) == 11)
    check("12 hour steps stay in AM or PM", D.stepHour(11, 1, false) == 0 && D.stepHour(0, -1, false) == 11 && D.stepHour(23, 1, false) == 12 && D.stepHour(12, -1, false) == 23 && D.stepHour(13, 1, false) == 14)
    check("minute steps wrap inside the hour", D.stepMinute(59, 1, 1) == 0 && D.stepMinute(0, -1, 1) == 59 && D.stepMinute(45, 1, 15) == 0 && D.stepMinute(0, -1, 15) == 45 && D.stepMinute(37, 1, 15) == 45 && D.stepMinute(37, -1, 15) == 15)

    // fuzz: whatever the picker holds formats to text that parses back to the same value
    val rnd = java.util.Random(5)
    var fuzzOk = true
    for (i in 0 until 3000) {
        val y = 1 + rnd.nextInt(9999); val mo = 1 + rnd.nextInt(12)
        val d = 1 + rnd.nextInt(D.daysIn(y, mo)); val h = rnd.nextInt(24); val mi = rnd.nextInt(60)
        val v = DateTimeLogic.Value(y, mo, d, h, mi)
        val dt = D.parse(D.DATETIME, D.format(D.DATETIME, v))
        val dd = D.parse(D.DATE, D.format(D.DATE, v))
        val ww = D.parse(D.WEEK, D.format(D.WEEK, v))
        if (dt != v || dd == null || dd.year != y || dd.month != mo || dd.day != d || ww == null || ww != D.weekStart(v).copy(hour = 0, minute = 0)) { fuzzOk = false; println("  fuzz miss at $v"); break }
    }
    check("3000 random values survive format and parse (date, datetime, week)", fuzzOk)

    section("homepage: only web addresses")
    check("a web address stays as typed", UrlInput.homepage("https://example.com/start") == "https://example.com/start" && UrlInput.homepage("  http://a.b/c  ") == "http://a.b/c")
    check("a bare host becomes https", UrlInput.homepage("example.com") == "https://example.com" && UrlInput.homepage("duckduckgo.com/?q=a") == "https://duckduckgo.com/?q=a")
    check("an IP address or localhost becomes http", UrlInput.homepage("192.168.1.1:8080") == "http://192.168.1.1:8080" && UrlInput.homepage("localhost:3000") == "http://localhost:3000")
    for (bad in listOf("", "   ", "javascript:alert(1)", "data:text/html,hi", "file:///sdcard/a.html", "content://x/y", "about:config", "cats are nice", "ftp://example.com", "intent://x#Intent;end"))
        check("refused as a homepage: \"$bad\"", UrlInput.homepage(bad) == null)
}
