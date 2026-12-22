package com.killswitch.sheer

import android.content.Context

/** Everything the person can change, in one private preferences file on the phone. Nothing here is ever sent anywhere. */
object Settings {
    private fun p(c: Context) = c.getSharedPreferences("sheer", Context.MODE_PRIVATE)

    fun int(c: Context, k: String, def: Int): Int = p(c).getInt(k, def)
    fun setInt(c: Context, k: String, v: Int) { p(c).edit().putInt(k, v).apply() }
    fun str(c: Context, k: String, def: String = ""): String = p(c).getString(k, def) ?: def
    fun setStr(c: Context, k: String, v: String) { p(c).edit().putString(k, v).apply() }

    /** 0 follows the phone, 1 dark, 2 light. */
    fun theme(c: Context) = int(c, "th", 0).coerceIn(0, 2)

    /** Index into [UrlInput.ENGINES]. The key is "se2" because the list changed: an older saved choice must not point at a different engine. */
    fun engine(c: Context) = int(c, "se2", 0).coerceIn(0, engines(c).lastIndex)

    /** The built-in engines, then the ones the person added (see [CustomEngines]). The saved choice is an index into this list. */
    fun engines(c: Context): List<UrlInput.Engine> = UrlInput.ENGINES + CustomEngines.parse(str(c, "cse"))

    /** The engine the address bar uses now. */
    fun engineObj(c: Context): UrlInput.Engine = engines(c)[engine(c)]

    fun customEngines(c: Context): List<UrlInput.Engine> = CustomEngines.parse(str(c, "cse"))
    fun setCustomEngines(c: Context, list: List<UrlInput.Engine>) = setStr(c, "cse", CustomEngines.encode(list))
    fun setEngine(c: Context, i: Int) = setInt(c, "se2", i)

    /** Pages that only offer plain http are refused. On until the person turns it off. */
    fun httpsOnly(c: Context) = int(c, "https", 1) == 1

    /** Strict tracking protection. On until the person turns it off. */
    fun strictTracking(c: Context) = int(c, "etp", 1) == 1

    /** Google's list of dangerous sites, checked on the phone. On until the person turns it off. */
    fun safeBrowsing(c: Context) = int(c, "sb", 1) == 1

    /** The address bar at the top instead of the bottom. Test builds can flip the default with -PtestTop=true. */
    fun addressTop(c: Context) = int(c, "top", if (c.resources.getBoolean(R.bool.default_address_top)) 1 else 0) == 1

    /** The page scrolls under the glass bars (the look it started with). Off keeps the page clear of the bars. */
    fun pageUnder(c: Context) = int(c, "under", 1) == 1

    /** Frosted glass on the bars (blurred and tinted, readable over any page). Off, the default, is clear glass: no blur, almost no tint, a strong lens at the rim. */
    fun frosted(c: Context) = int(c, "frost2", 0) == 1

    /** While a page scrolls, the bars skip bending it (smoother). On until the person turns it off. */
    fun calmGlass(c: Context) = int(c, "calm", 0) == 1

    /** Do not paint the glass background where the page covers the whole screen. No visible change, less for the GPU. On by default. */
    fun skipHidden(c: Context) = int(c, "skiphid", 1) == 1

    /** Settings blocks with the real glass lens instead of the painted look. */
    fun realBlocks(c: Context) = int(c, "realblocks", 0) == 1

    /** Pages stop reporting the surface to the engine after every frame (see GeckoTexture.kt). On by default. */
    fun fastPage(c: Context) = int(c, "fastpage", 1) == 1

    /** Test: hide the bars while a page scrolls, to see whether the glass costs anything at all. Off by default. */
    fun testHide(c: Context) = int(c, "testhide", 0) == 1

    /** Test: big glass panels drawn flat. Off by default. */
    fun flatPanels(c: Context) = int(c, "flatpanels", 0) == 1

    /** Test: draw the page on a SurfaceView instead of a TextureView. The bars then cannot bend it. Off by default. */

    /** Test: ask Android to run Sheer at 60 Hz. Off by default. */
    fun cap60(c: Context) = int(c, "cap60", 0) == 1

    /** Ask before a download that a page starts. On by default. */
    fun askDownload(c: Context) = int(c, "askdl", 1) == 1

    /** Fetch big files over several connections at once. On by default. */
    fun fastDownloads(c: Context) = int(c, "fastdl", 1) == 1
    /** A fullscreen video keeps playing in a small window when the person leaves the app. */
    fun pip(c: Context) = int(c, "pip", 1) == 1

    fun pullRefresh(c: Context) = int(c, "pullr", 1) == 1

    /** Ask the search engine for suggestions while typing. Off by default: the engine would see every letter. */
    fun onlineSuggest(c: Context) = int(c, "sugonline", 0) == 1

    /** What to do with a link that belongs to another app: 0 ask first, 1 open it, 2 never. */
    fun linkApps(c: Context) = int(c, "linkapps", 0).coerceIn(0, 2)

    /** Pages follow Android's font size setting. On by default, which is how the engine behaved before this setting existed. */
    fun autoText(c: Context) = int(c, "autotext", 1) == 1

    /** Page text size in percent when it does not follow Android: 50 to 200. */
    fun textPercent(c: Context) = int(c, "textpct", 100).coerceIn(50, 200)

    /** The web address new tabs open, or empty for Sheer's own start page. A private tab always opens the start page. */
    fun homepage(c: Context) = str(c, "home", "")

    /** Press "reject" on common cookie banners and hide the ones that only offer "accept". On by default; takes effect on the next page. */
    fun forceZoom(c: Context) = int(c, "fzoom", 0) == 1
    fun siteLanguage(c: Context) = str(c, "lang")
    fun dns(c: Context) = str(c, "dns")
    fun defaultAsked(c: Context) = int(c, "defask", 0) == 1
    fun cookieBanners(c: Context) = int(c, "cbanner", 1) == 1

    /** Private tabs are hidden behind Android's confirm prompt every time Sheer leaves the screen. Off by default. */
    fun privateLock(c: Context) = int(c, "privlock", 0) == 1

    fun flag(c: Context, k: String, on: Boolean) = setInt(c, k, if (on) 1 else 0)

    /** The settings that go in an export (the keys listed in [SettingsCodec]), as they are saved now. Open tabs, counters and ids are not among them. */
    fun exportable(c: Context): Pair<Map<String, Int>, Map<String, String>> {
        val ints = HashMap<String, Int>()
        val strs = HashMap<String, String>()
        for ((k, v) in p(c).all) {
            if (k in SettingsCodec.INT_KEYS && v is Int) ints[k] = v else if (k in SettingsCodec.STRING_KEYS && v is String) strs[k] = v
        }
        return ints to strs
    }

    /** Saves imported settings in one go. They were already checked by [SettingsCodec.parse]. */
    fun applyImported(c: Context, s: SettingsCodec.Parsed) {
        val e = p(c).edit()
        s.ints.forEach { (k, v) -> e.putInt(k, v) }
        s.strings.forEach { (k, v) -> e.putString(k, v) }
        e.apply()
    }
}
