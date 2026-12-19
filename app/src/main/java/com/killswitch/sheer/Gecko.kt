package com.killswitch.sheer

import android.content.Context
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/**
 * The one Gecko engine for the whole process. The privacy settings are set here before any page loads, and the few the person can
 * change in Settings are re-applied live. The strict level also blocks fingerprinting and cryptominers.
 */
object Gecko {
    private var rt: GeckoRuntime? = null

    fun runtime(c: Context): GeckoRuntime {
        rt?.let { return it }
        val app = c.applicationContext
        val strict = Settings.strictTracking(app)
        val cb = ContentBlocking.Settings.Builder()
            .antiTracking(if (strict) ContentBlocking.AntiTracking.STRICT else ContentBlocking.AntiTracking.DEFAULT)
            .enhancedTrackingProtectionLevel(if (strict) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
            .strictSocialTrackingProtection(strict)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookiePurging(true)
            .queryParameterStrippingEnabled(true)
            .safeBrowsing(if (Settings.safeBrowsing(app)) ContentBlocking.SafeBrowsing.DEFAULT else ContentBlocking.SafeBrowsing.NONE)
            .build()
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(cb)
            .allowInsecureConnections(httpsLevel(app))
            .globalPrivacyControlEnabled(true)
            .remoteDebuggingEnabled(false)
            .aboutConfigEnabled(false)
            .consoleOutput(false)
            .preferredColorScheme(colorScheme(app))
            // Lets addons.mozilla.org offer "Add to Firefox" like normal Firefox (Sheer shows its own question first), and keeps extensions
            // in a process of their own so a heavy one cannot stall the app.
            .extensionsWebAPIEnabled(true)
            .extensionsProcessEnabled(true)
            // Saved logins live in the Bitwarden vault: the engine asks BwStorage for them and fills forms itself.
            .loginAutofillEnabled(Bitwarden.fillOn(app))
            .automaticFontSizeAdjustment(Settings.autoText(app))
        // A chosen size only matters when the page text does not follow Android.
        if (!Settings.autoText(app)) settings.fontSizeFactor(Settings.textPercent(app) / 100f)
        if (Settings.forceZoom(app)) settings.forceUserScalableEnabled(true)
        Langs.list(Settings.siteLanguage(app)).takeIf { it.isNotEmpty() }?.let { settings.locales(it.toTypedArray()) }
        Dns.of(Settings.dns(app))?.let { settings.trustedRecursiveResolverMode(2).trustedRecursiveResolverUri(it.uri) }
        return GeckoRuntime.create(app, settings.build()).also { rt = it; it.autocompleteStorageDelegate = BwStorage; it.webNotificationDelegate = SiteNotifications.attach(app) }
    }

    private fun httpsLevel(c: Context) = if (Settings.httpsOnly(c)) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL

    private fun colorScheme(c: Context) = when (Settings.theme(c)) {
        1 -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
        2 -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
        else -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
    }

    fun applyTracking(c: Context) {
        val strict = Settings.strictTracking(c)
        val cb = runtime(c).settings.contentBlocking
        cb.setAntiTracking(if (strict) ContentBlocking.AntiTracking.STRICT else ContentBlocking.AntiTracking.DEFAULT)
        cb.setEnhancedTrackingProtectionLevel(if (strict) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
        cb.setStrictSocialTrackingProtection(strict)
    }

    fun applySafeBrowsing(c: Context) {
        runtime(c).settings.contentBlocking.setSafeBrowsing(
            if (Settings.safeBrowsing(c)) ContentBlocking.SafeBrowsing.DEFAULT else ContentBlocking.SafeBrowsing.NONE,
        )
    }

    fun applyHttps(c: Context) { runtime(c).settings.setAllowInsecureConnections(httpsLevel(c)) }

    /** The "Fill passwords on pages" switch, applied right away. */
    fun applyLoginFill(c: Context) { runtime(c).settings.setLoginAutofillEnabled(Bitwarden.fillOn(c)) }

    /** The text size choice, applied right away. The follow-Android switch is set first, then the factor, so the factor is the last word. */
    fun applyTextSize(c: Context) {
        val s = runtime(c).settings
        val auto = Settings.autoText(c)
        s.setAutomaticFontSizeAdjustment(auto)
        if (!auto) s.setFontSizeFactor(Settings.textPercent(c) / 100f)
    }

    /** "Allow zoom on every page": a page opened after this follows it. */
    fun applyForceZoom(c: Context) { runtime(c).settings.setForceUserScalableEnabled(Settings.forceZoom(c)) }

    /** "Website language": sent to sites as the language the owner wants. */
    fun applyLanguage(c: Context) {
        val l = Langs.list(Settings.siteLanguage(c))
        runtime(c).settings.setLocales(if (l.isEmpty()) arrayOf(java.util.Locale.getDefault().toLanguageTag()) else l.toTypedArray())
    }

    /** The DNS provider: new connections use it. Off means the network's own DNS. */
    fun applyDns(c: Context) {
        val s = runtime(c).settings
        val d = Dns.of(Settings.dns(c))
        if (d == null) {
            s.setTrustedRecursiveResolverMode(0)
        } else {
            s.setTrustedRecursiveResolverUri(d.uri)
            s.setTrustedRecursiveResolverMode(2)
        }
    }

    fun applyColorScheme(c: Context) { runtime(c).settings.setPreferredColorScheme(colorScheme(c)) }
}
