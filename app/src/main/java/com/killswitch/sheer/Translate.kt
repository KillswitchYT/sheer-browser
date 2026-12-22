package com.killswitch.sheer

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.TranslationsController
import org.mozilla.geckoview.TranslationsController.SessionTranslation
import java.util.Locale

/** What the engine says about translating the page of one tab. [from] is the language it found on the page. */
class PageTranslation(
    val from: String?, val to: String, val supported: Boolean,
    /** A translation was asked for: it is running, or already shown. */
    val requested: Boolean,
    /** The page text on screen is the translated one. */
    val visible: Boolean,
    val error: String?,
)

/**
 * Page translation with the engine's own on-device translator. The page text never leaves the phone. The first time for a language
 * pair the engine downloads its language files from Mozilla; [size] tells how much before anything is fetched.
 */
object Translate {
    /** Whether the engine can translate on this phone. Null until it has answered. */
    var engine by mutableStateOf<Boolean?>(null)
        private set

    /** Runs one engine call and hands its answer on. A call the engine refuses, or one that throws, ends up in [fail] instead of crashing. */
    private fun <T> ask(call: () -> GeckoResult<T>, ok: (T?) -> Unit = {}, fail: (Throwable) -> Unit = {}) {
        try {
            call().then(
                object : GeckoResult.OnValueListener<T, Void> {
                    override fun onValue(value: T?): GeckoResult<Void>? { ok(value); return null }
                },
                object : GeckoResult.OnExceptionListener<Void> {
                    override fun onException(exception: Throwable): GeckoResult<Void>? { fail(exception); return null }
                },
            )
        } catch (e: Throwable) {
            fail(e)
        }
    }

    /** Asks the engine once. An answer that never comes leaves [engine] null and the page's own state decides. */
    fun checkEngine() {
        if (engine != null) return
        ask({ TranslationsController.RuntimeTranslation.isTranslationsEngineSupported() }, { engine = it == true })
    }

    /** Listens to one page: the engine reports the language it detected and how a translation is going. */
    fun delegate(tab: BTab): SessionTranslation.Delegate = object : SessionTranslation.Delegate {
        override fun onTranslationStateChange(session: GeckoSession, translationState: SessionTranslation.TranslationState?) {
            val s = translationState
            if (s == null) {
                tab.translation = null
                return
            }
            val d = s.detectedLanguages
            tab.translation = PageTranslation(
                from = d?.docLangTag,
                to = d?.userLangTag ?: "en",
                supported = d?.isDocLangTagSupported == true,
                requested = s.requestedTranslationPair != null,
                visible = s.hasVisibleChange,
                error = s.error,
            )
            if (s.hasVisibleChange || s.error != null) tab.translateBusy = false
        }
    }

    /** What the person's phone is set to, as a language code. The language a page gets translated into. */
    val deviceLanguage: String get() = Locale.getDefault().language.ifEmpty { "en" }

    /** The convenient way: the tab goes to the address where Google shows the page translated. */
    fun runOnline(browser: Browser, tab: BTab, to: String) {
        val address = GoogleTranslate.wrap(tab.url, to)
        if (address == null) {
            tab.translateError = "Google cannot translate this address."
            return
        }
        tab.translateError = null
        browser.go(address)
    }

    /** Back to the page itself: off Google's address when it is translated that way, otherwise the engine puts the text back. */
    fun showOriginal(browser: Browser, tab: BTab) {
        val back = GoogleTranslate.original(tab.url)
        if (back != null) browser.go(back) else restore(tab)
    }

    fun run(tab: BTab, from: String, to: String) {
        val session = tab.session ?: return
        tab.translateBusy = true
        tab.translateError = null
        val options = SessionTranslation.TranslationOptions.Builder().downloadModel(true).build()
        ask({ (session.sessionTranslation ?: error("no translation on this page")).translate(from, to, options) }, fail = { e ->
            tab.translateBusy = false
            tab.translateError = why(e)
        })
    }

    /** Puts the page's own text back. Also what "stop" does while a translation is still going. */
    fun restore(tab: BTab) {
        tab.translateBusy = false
        val session = tab.session ?: return
        ask({ (session.sessionTranslation ?: error("no translation on this page")).restoreOriginalPage() }, fail = { tab.translateError = "Could not bring the original text back. Reload the page." })
    }

    /** Bytes the engine still has to download for this pair. 0 means nothing, or that it could not tell; null means it failed. */
    fun size(from: String, to: String, done: (Long?) -> Unit) {
        ask({ TranslationsController.RuntimeTranslation.checkPairDownloadSize(from, to) }, { done(it) }, { done(null) })
    }

    fun name(tag: String): String {
        val shown = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault()).ifEmpty { tag }
        return shown.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    /** True on mobile data and on any connection the phone counts as limited. Null when Android would not say. */
    fun metered(c: Context): Boolean? = runCatching {
        (c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    }.getOrNull()

    private fun why(e: Throwable): String = when ((e as? TranslationsController.TranslationsException)?.code) {
        TranslationsController.TranslationsException.ERROR_ENGINE_NOT_SUPPORTED,
        TranslationsController.TranslationsException.ERROR_ENGINE_DEACTIVATED -> "Translation is not available on this phone."
        TranslationsController.TranslationsException.ERROR_LANGUAGE_NOT_SUPPORTED -> "That language is not supported yet."
        TranslationsController.TranslationsException.ERROR_MODEL_COULD_NOT_DOWNLOAD,
        TranslationsController.TranslationsException.ERROR_MODEL_COULD_NOT_RETRIEVE,
        TranslationsController.TranslationsException.ERROR_COULD_NOT_LOAD_LANGUAGES -> "Could not get the language files. Check your connection and try again."
        else -> "Translation failed. Try again."
    }
}
