package com.killswitch.sheer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager

/** The download settings, and what they ask of the phone. */
object DownloadPrefs {
    fun parts(c: Context) = Settings.int(c, "dlparts", 32).coerceIn(1, 32)
    fun atOnce(c: Context) = Settings.int(c, "dlmax", 2)
    fun speedKBs(c: Context) = Settings.int(c, "dlspeed", 0)
    fun wifiOnly(c: Context) = Settings.int(c, "dlwifi", 0) == 1
    fun battery(c: Context) = Settings.int(c, "dlbatt", 0)
    fun retry(c: Context) = Settings.int(c, "dlretry", 1) == 1
    fun retries(c: Context) = Settings.int(c, "dlretries", 0)
    fun waitSeconds(c: Context) = Settings.int(c, "dlwait", 5).coerceAtLeast(1)
    fun timeoutSeconds(c: Context) = Settings.int(c, "dltimeout", 60).coerceIn(5, 600)
    fun restart(c: Context) = Settings.int(c, "dlrestart", 0) == 1
    fun sort(c: Context) = Settings.int(c, "dlsort", 0) == 1
    fun moveTo(c: Context) = Settings.str(c, "dlmove")
    fun rewrapTs(c: Context) = Settings.int(c, "dlts", 1) == 1
    fun joinMissing(c: Context) = Settings.int(c, "dljoin", 0) == 1
    fun agent(c: Context) = Settings.str(c, "dlua")
    /** 0 keeps finished rows, -1 drops them at once, otherwise days. */
    fun clearAfter(c: Context) = Settings.int(c, "dlclear", 0)
    fun bits(c: Context) = Settings.int(c, "dlbits", 0) == 1
    fun bar(c: Context) = Settings.int(c, "dlbar", 1) == 1
    fun hideOnLock(c: Context) = Settings.int(c, "dlhide", 0) == 1
    fun sound(c: Context) = Settings.int(c, "dlsound", 0) == 1
    fun vibrate(c: Context) = Settings.int(c, "dlvib", 0) == 1
    fun message(c: Context) = Settings.int(c, "dlmsg", 1) == 1

    /** Why nothing should be downloading right now, or null. */
    fun blocked(c: Context): String? {
        if (wifiOnly(c)) {
            val net = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = net.activeNetwork
            val caps = if (active != null) net.getNetworkCapabilities(active) else null
            val wifi = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && !net.isActiveNetworkMetered))
            if (!wifi) return "Waiting for Wi-Fi"
        }
        val low = battery(c)
        if (low > 0) {
            val battery = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val left = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (left in 1..low && !battery.isCharging) return "Battery is low"
        }
        return null
    }

    /** Waits while [blocked]. Never on the main thread. */
    fun hold(c: Context, cancelled: () -> Boolean = { false }) {
        while (!cancelled() && blocked(c) != null) Thread.sleep(1500)
    }

    /** Sleeps the time between two tries, giving up early when [cancelled]. */
    fun pause(c: Context, cancelled: () -> Boolean) {
        val until = System.currentTimeMillis() + waitSeconds(c) * 1000L
        while (!cancelled() && System.currentTimeMillis() < until) Thread.sleep(250)
    }

    fun mayRetry(c: Context, tried: Int) = mayTry(retry(c), tried, retries(c))

    /** One speed limit and one queue for the whole app. */
    val pace = Pace()
    val turns = Turns()

    fun apply(c: Context) {
        pace.bytesPerSecond = speedKBs(c) * 1024L
    }
}
