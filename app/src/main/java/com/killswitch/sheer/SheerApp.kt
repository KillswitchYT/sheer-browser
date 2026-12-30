package com.killswitch.sheer

import android.app.Application

/** Holds the open tabs for the whole process, so rebuilding the screen never closes a page. */
class SheerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android keeps 5 idle connections by default, so a download with 32 would reconnect all the time. Read once, on first use.
        System.setProperty("http.maxConnections", "32")
        CrashLog.install(this)
        Keep.app = this
        PageMedia.app = this
    }

    val browser: Browser by lazy { Browser(this) }
}
