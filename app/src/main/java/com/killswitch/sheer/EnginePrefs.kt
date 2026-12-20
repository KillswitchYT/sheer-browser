package com.killswitch.sheer

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult

/**
 * Sets and clears Gecko preferences at run time (the engine's own settings that GeckoView has no method for). Call from the main thread.
 * Every call reports back whether the engine took it, and a failure is logged and never thrown, so one bad preference cannot crash the app.
 */
object EnginePrefs {
    private const val TAG = "SheerPrefs"
    private val main = Handler(Looper.getMainLooper())

    /** Sets one preference. [done] gets true when the engine took it and false when the call failed. */
    fun set(name: String, value: Any, done: (Boolean) -> Unit = {}) {
        try {
            val branch = GeckoPreferenceController.PREF_BRANCH_USER
            val r: GeckoResult<Void> = when (value) {
                is Boolean -> GeckoPreferenceController.setGeckoPref(name, value, branch)
                is Int -> GeckoPreferenceController.setGeckoPref(name, value, branch)
                else -> GeckoPreferenceController.setGeckoPref(name, value.toString(), branch)
            }
            r.accept(
                GeckoResult.Consumer<Void> { main.post { done(true) } }, // it resolves with nothing when the engine took the preference
                GeckoResult.Consumer<Throwable> { t -> Log.w(TAG, "could not set $name", t); main.post { done(false) } },
            )
        } catch (t: Throwable) {
            Log.w(TAG, "could not set $name", t)
            done(false)
        }
    }

    /** Sets every preference in [list]. [done] gets the names the engine did not accept (empty when all went in). */
    fun setAll(list: List<TorRoute.Pref>, done: (List<String>) -> Unit) {
        if (list.isEmpty()) { done(emptyList()); return }
        val failed = ArrayList<String>()
        var left = list.size
        for (p in list) {
            set(p.name, p.value) { ok ->
                if (!ok) failed.add(p.name)
                left--
                if (left == 0) done(failed)
            }
        }
    }

    /** Puts a preference back to the engine's own default. */
    fun clear(name: String) {
        try {
            GeckoPreferenceController.clearGeckoUserPref(name).accept(
                GeckoResult.Consumer<Void> { },
                GeckoResult.Consumer<Throwable> { t -> Log.w(TAG, "could not clear $name", t) },
            )
        } catch (t: Throwable) {
            Log.w(TAG, "could not clear $name", t)
        }
    }
}
