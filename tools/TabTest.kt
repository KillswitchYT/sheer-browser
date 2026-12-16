import com.killswitch.sheer.LoginCsv
import com.killswitch.sheer.TabOrg

/** Tab organisation and the login export. The expected CSV text was written by Python's csv module (QUOTE_ALL), an independent implementation. */
fun tabTests() {
    section("tabs: inactive, search, groups")
    val day = 86_400_000L
    val now = 1_800_000_000_000L
    check("a tab idle for 15 days is inactive", TabOrg.isInactive(now - 15 * day, now, false, false))
    check("a tab idle for exactly 14 days is not yet inactive", !TabOrg.isInactive(now - 14 * day, now, false, false))
    check("a tab idle for 14 days and a second is inactive", TabOrg.isInactive(now - 14 * day - 1000, now, false, false))
    check("the tab in front is never inactive", !TabOrg.isInactive(now - 90 * day, now, true, false))
    check("a private tab is never inactive", !TabOrg.isInactive(now - 90 * day, now, false, true))
    check("a tab with no recorded time is never inactive", !TabOrg.isInactive(0L, now, false, false))
    check("a recent tab is not inactive", !TabOrg.isInactive(now - day, now, false, false))

    check("an empty query matches everything", TabOrg.matches("Title", "https://a.b", "") && TabOrg.matches("", "", "   "))
    check("search ignores case", TabOrg.matches("Kotlin Docs", "https://kotlinlang.org", "kOTLIN"))
    check("search looks in the address too", TabOrg.matches("Home", "https://example.com/pricing", "pricing"))
    check("every word must match, in any order", TabOrg.matches("Learn Compose basics", "https://x.y", "basics compose") && !TabOrg.matches("Learn Compose", "https://x.y", "compose kotlin"))
    check("a word that is nowhere does not match", !TabOrg.matches("Cats", "https://cats.example", "dogs"))
    check("extra spaces in the query do not matter", TabOrg.matches("Learn Compose", "u", "  learn    compose  "))

    check("the first group id is 1, then the next free one", TabOrg.nextGroupId(emptyList()) == 1 && TabOrg.nextGroupId(listOf(1, 2, 3)) == 4 && TabOrg.nextGroupId(listOf(1, 5)) == 6)
    check("default names skip the taken ones", TabOrg.defaultName(emptyList()) == "Group 1" && TabOrg.defaultName(listOf("Group 1")) == "Group 2" && TabOrg.defaultName(listOf("Group 1", "Group 3")) == "Group 2" && TabOrg.defaultName(listOf("Work")) == "Group 1")
    check("a typed name is tidied", TabOrg.cleanName("  Work   stuff ") == "Work stuff" && TabOrg.cleanName("") == null && TabOrg.cleanName("   ") == null && TabOrg.cleanName("x".repeat(60))!!.length == 40)
    check("idle text in plain words", TabOrg.idleText(now - 10 * day, now) == "10 days" && TabOrg.idleText(now - 15 * day, now) == "2 weeks" && TabOrg.idleText(now - 21 * day, now) == "3 weeks" && TabOrg.idleText(now - 90 * day, now) == "3 months" && TabOrg.idleText(now - 800 * day, now) == "2 years" && TabOrg.idleText(now + day, now) == "0 days")

    section("saved logins: the CSV export")
    val entries = listOf(
        LoginCsv.Entry("https://example.com", "bob", "pass123", "11111111-1111-1111-1111-111111111111", 1700000000000L, 1700000001000L),
        LoginCsv.Entry("https://a.b/c?d=1,2", "ann@x.org", "pa,ss\"word", "22222222-2222-2222-2222-222222222222", 1L, 2L),
        LoginCsv.Entry("http://localhost:8080", "", "line1\nline2", "33333333-3333-3333-3333-333333333333", 0L, 0L),
        LoginCsv.Entry("https://bücher.example/ü", "üser", "pässwörd✓", "44444444-4444-4444-4444-444444444444", 5L, 6L),
        LoginCsv.Entry("https://q.example", "say \"hi\"", "''\\", "55555555-5555-5555-5555-555555555555", 7L, 8L)
    )
    val want = "url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged\r\n\"https://example.com\",\"bob\",\"pass123\",\"\",\"https://example.com\",\"{11111111-1111-1111-1111-111111111111}\",\"1700000000000\",\"1700000001000\",\"1700000001000\"\r\n\"https://a.b/c?d=1,2\",\"ann@x.org\",\"pa,ss\"\"word\",\"\",\"https://a.b/c?d=1,2\",\"{22222222-2222-2222-2222-222222222222}\",\"1\",\"2\",\"2\"\r\n\"http://localhost:8080\",\"\",\"line1\nline2\",\"\",\"http://localhost:8080\",\"{33333333-3333-3333-3333-333333333333}\",\"0\",\"0\",\"0\"\r\n\"https://bücher.example/ü\",\"üser\",\"pässwörd✓\",\"\",\"https://bücher.example/ü\",\"{44444444-4444-4444-4444-444444444444}\",\"5\",\"6\",\"6\"\r\n\"https://q.example\",\"say \"\"hi\"\"\",\"''\\\",\"\",\"https://q.example\",\"{55555555-5555-5555-5555-555555555555}\",\"7\",\"8\",\"8\"\r\n"
    val got = LoginCsv.build(entries)
    check("the export matches Python's csv output, quotes, commas, newlines and unicode included", got == want)
    check("an empty list is just the header", LoginCsv.build(emptyList()) == LoginCsv.HEADER + "\r\n")
    check("a quote in a field is doubled", LoginCsv.field("a\"b") == "\"a\"\"b\"" && LoginCsv.field("") == "\"\"")
}
