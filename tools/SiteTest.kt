import com.killswitch.sheer.SiteRules

/** Site origins and saved answers. Expected origins were worked out with Python's urllib (an independent implementation). */
fun siteTests() {
    section("site permissions: origins and answers")
    val origins = listOf(
        "https://example.com" to "https://example.com",
        "https://example.com/" to "https://example.com",
        "https://Example.COM/Path?q=1#frag" to "https://example.com",
        "http://example.com" to "http://example.com",
        "http://example.com:80/x" to "http://example.com",
        "https://example.com:443" to "https://example.com",
        "https://example.com:8443/a" to "https://example.com:8443",
        "http://example.com:8080" to "http://example.com:8080",
        "HTTPS://WWW.Example.com/a/b" to "https://www.example.com",
        "https://user:pw@example.com/x" to "https://example.com",
        "https://user@example.com:444/x" to "https://example.com:444",
        "http://192.168.1.10:3000/app" to "http://192.168.1.10:3000",
        "https://[2001:db8::1]/x" to "https://[2001:db8::1]",
        "https://[2001:db8::1]:8443/x" to "https://[2001:db8::1]:8443",
        "https://sub.domain.example.co.uk/a?b=c" to "https://sub.domain.example.co.uk",
        "http://localhost:3000" to "http://localhost:3000",
        "https://xn--bcher-kva.example/" to "https://xn--bcher-kva.example",
        "https://example.com?x=1" to "https://example.com",
        "https://example.com#top" to "https://example.com",
        "http://a.b" to "http://a.b",
        "https://www.example.com/path" to "https://www.example.com",
        "https://m.youtube.com/watch?v=abc" to "https://m.youtube.com",
        "http://example.com:0080/y" to "http://example.com",
        "https://example.com:00443/y" to "https://example.com"
    )
    for ((url, want) in origins) check("origin of $url is $want", SiteRules.originOf(url) == want)
    check("a port above 65535 is not a web page", SiteRules.originOf("https://example.com:70000/") == null)
    for (url in listOf("", "ftp://example.com", "about:blank", "javascript:alert(1)", "file:///sdcard/x.html", "data:text/html,hi", "example.com", "//example.com", "https://", "https:///x", "content://a/b", "view-source:https://example.com", null))
        check("not a web page: $url", SiteRules.originOf(url) == null)
    check("an origin is its own origin", origins.all { (_, o) -> SiteRules.originOf(o) == o })
    check("label drops the scheme and www", SiteRules.label("https://www.example.com") == "example.com" && SiteRules.label("http://example.com:8080") == "example.com:8080" && SiteRules.label("https://m.example.com") == "m.example.com")
    check("engine numbers map to answers", SiteRules.stateOf(1) == SiteRules.ALLOW && SiteRules.stateOf(2) == SiteRules.BLOCK && SiteRules.stateOf(3) == SiteRules.ASK && SiteRules.stateOf(0) == SiteRules.ASK && SiteRules.stateOf(-1) == SiteRules.ASK && SiteRules.stateOf(99) == SiteRules.ASK)
    check("answers map back to engine numbers", SiteRules.engineValue(SiteRules.ALLOW) == 1 && SiteRules.engineValue(SiteRules.BLOCK) == 2 && SiteRules.engineValue(SiteRules.ASK) == 3)
    check("every answer survives the round trip", listOf(SiteRules.ASK, SiteRules.ALLOW, SiteRules.BLOCK).all { SiteRules.stateOf(SiteRules.engineValue(it)) == it })
    check("answer names", SiteRules.stateName(SiteRules.ALLOW) == "Allowed" && SiteRules.stateName(SiteRules.BLOCK) == "Blocked" && SiteRules.stateName(SiteRules.ASK) == "Ask")
}
