package com.killswitch.sheer

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The browser's cookies for one address, asked of the built-in extension, so a download fetched outside the engine is still signed
 * in. Only the app can ask (web pages have no way to this port), and it never asks for a private tab. Nothing here is logged or saved.
 */
object EngineCookies {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var port: WebExtension.Port? = null
    private val ids = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, ArrayBlockingQueue<String>>()

    private val replies = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val m = message as? JSONObject ?: return
            waiting.remove(m.optInt("id"))?.offer(m.optString("cookie"))
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (this@EngineCookies.port === port) this@EngineCookies.port = null
        }
    }

    fun connected(p: WebExtension.Port) {
        p.setDelegate(replies)
        port = p
    }

    /** Waits for the answer, so never on the main thread. Null when the extension is not there or too slow. */
    fun get(url: String): String? {
        if (port == null) return null
        val id = ids.incrementAndGet()
        val box = ArrayBlockingQueue<String>(1)
        waiting[id] = box
        main.post {
            try {
                port?.postMessage(JSONObject().put("id", id).put("url", url))
            } catch (e: Exception) {
                Log.w("SheerCookies", "could not ask")
            }
        }
        return try {
            box.poll(3, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            null
        } finally {
            waiting.remove(id)
        }
    }
}
