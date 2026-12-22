package com.killswitch.sheer

/** The encrypted DNS providers the owner can choose. The default is none: names are looked up through the network's own DNS. */
object Dns {
    class Provider(val key: String, val name: String, val sub: String, val uri: String)

    val ALL = listOf(
        Provider("", "Your network's DNS", "The default. Whoever runs the network you are on can see every site you visit.", ""),
        Provider("cloudflare", "Cloudflare", "Encrypted. Cloudflare sees the sites you visit instead of your network. Falls back to your network's DNS if it cannot be reached.", "https://mozilla.cloudflare-dns.com/dns-query"),
        Provider("quad9", "Quad9", "Encrypted, and it also refuses known malicious sites. Quad9 sees the sites you visit instead of your network. Falls back to your network's DNS if it cannot be reached.", "https://dns.quad9.net/dns-query"),
    )

    /** The provider with this key, or null for the default (and for a key that no longer exists). */
    fun of(key: String): Provider? = ALL.firstOrNull { it.key == key && it.uri.isNotEmpty() }
}

/** The languages offered for "Website language". The tag is what the engine sends to sites. */
object Langs {
    class Lang(val tag: String, val name: String)

    val ALL = listOf(
        Lang("", "Same as Android"),
        Lang("en-US", "English"),
        Lang("ar", "Arabic (العربية)"),
        Lang("fr", "French (Français)"),
        Lang("de", "German (Deutsch)"),
        Lang("es", "Spanish (Español)"),
        Lang("pt-BR", "Portuguese (Português)"),
        Lang("it", "Italian (Italiano)"),
        Lang("ru", "Russian (Русский)"),
        Lang("tr", "Turkish (Türkçe)"),
        Lang("zh-CN", "Chinese (中文)"),
        Lang("ja", "Japanese (日本語)"),
    )

    /** What goes to the engine: the chosen language, then English as the fallback. Empty means follow Android. */
    fun list(tag: String): List<String> = when {
        tag.isEmpty() -> emptyList()
        tag == "en-US" -> listOf(tag)
        else -> listOf(tag, "en-US")
    }

    fun nameOf(tag: String): String = ALL.firstOrNull { it.tag == tag }?.name ?: ALL[0].name
}
