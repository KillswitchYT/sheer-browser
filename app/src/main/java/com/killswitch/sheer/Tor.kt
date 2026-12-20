package com.killswitch.sheer

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import org.torproject.jni.TorService

/**
 * Tor mode. Sheer runs the Tor program (Guardian Project's tor-android) inside the app and points the whole engine at it: every page, every
 * lookup of a site's name, every download and suggestion the engine makes goes through Tor, and a set of privacy switches is forced on.
 *
 * Fail closed: from the moment Tor mode is switched on, the engine's proxy points at a port nobody listens on, so nothing can load directly.
 * Only when Tor reports that it is fully connected does the proxy move to Tor's port. If Tor stops, the proxy stays where it is and pages fail.
 *
 * This hides your address and the sites you visit from the network and from the sites. It does NOT make you look like every other Tor
 * Browser user: Sheer runs the stock engine, so a site that fingerprints phones can still tell yours apart over time.
 */
object Tor {
    enum class State { OFF, CONNECTING, ON, FAILED }

    private const val TAG = "SheerTor"
    private val BOOT = Regex("PROGRESS=(\\d+)")
    private val main = Handler(Looper.getMainLooper())

    /** What the screen shows. */
    var state by mutableStateOf(State.OFF)
        private set

    /** A short line to go with the state: how far Tor is, or why it failed. */
    var detail by mutableStateOf("")
        private set

    /** True from the moment Tor mode is on until it is off. Read by code with no Context, such as the updater. */
    @Volatile var active = false
        private set

    private var bound = false
    private var receiver: BroadcastReceiver? = null
    private var service: TorService? = null
    @Volatile private var epoch = 0

    fun enabled(c: Context) = Settings.int(c, "tormode", 0) == 1

    /** Tor mode is on (the switch), whether or not Tor has connected yet. */
    fun on(c: Context): Boolean = enabled(c)

    /** Read once when the engine starts, so [active] is right before anything is loaded. */
    fun init(c: Context) { setActive(enabled(c)) }

    private fun setActive(on: Boolean) {
        active = on
        OwnNet.blocked = on // Sheer's own network calls (updates, Bitwarden) do not use the engine and would show your address, so they refuse to run
    }

    /** The Tor mode switch. */
    fun set(c: Context, on: Boolean) {
        val app = c.applicationContext
        Settings.flag(app, "tormode", on)
        setActive(on)
        if (on) {
            // Proxy first (to a dead port), then the settings that follow Tor mode, then Tor itself.
            EnginePrefs.setAll(TorRoute.closed()) { failed -> if (failed.isNotEmpty()) fail("The engine did not accept: ${failed.joinToString()}") }
            Gecko.reapplyAll(app)
            start(app)
        } else {
            stop(app)
            TorRoute.names().forEach { EnginePrefs.clear(it) }
            Gecko.reapplyAll(app)
        }
    }

    /** Called right after the engine is created, before any page is opened. */
    fun startAtLaunch(c: Context) {
        val app = c.applicationContext
        if (!enabled(app)) return
        setActive(true)
        EnginePrefs.setAll(TorRoute.closed()) { failed -> if (failed.isNotEmpty()) fail("The engine did not accept: ${failed.joinToString()}") }
        start(app)
    }

    private fun fail(why: String) {
        Log.w(TAG, why)
        state = State.FAILED
        detail = why
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            service = (b as? TorService.LocalBinder)?.service
        }

        override fun onServiceDisconnected(n: ComponentName?) {
            service = null
            if (active && state == State.ON) main.post { fail("Tor stopped. Pages stay blocked until it is back.") }
        }
    }

    private fun start(app: Context) {
        if (bound) return
        state = State.CONNECTING
        detail = "Starting Tor"
        val mine = ++epoch
        try {
            // Tor also sends its status as a normal broadcast: keep that inside Sheer.
            TorService.setBroadcastPackageName(app.packageName)
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, i: Intent?) {
                    Log.i(TAG, "status " + i?.getStringExtra(TorService.EXTRA_STATUS))
                }
            }
            LocalBroadcastManager.getInstance(app).registerReceiver(r, IntentFilter(TorService.ACTION_STATUS))
            receiver = r
            bound = app.bindService(Intent(app, TorService::class.java), conn, Context.BIND_AUTO_CREATE)
            if (!bound) fail("Android would not start Tor") else watch(app, mine)
        } catch (t: Throwable) {
            fail("Tor could not start: ${t.javaClass.simpleName}")
        }
    }

    /** Waits, in the background, until Tor has built its circuits, then moves the engine's proxy to Tor's port. */
    private fun watch(app: Context, mine: Int) {
        val t = Thread({
            try {
                val end = System.currentTimeMillis() + 180_000
                while (mine == epoch && System.currentTimeMillis() < end) {
                    Thread.sleep(1000)
                    val s = service ?: continue
                    val port = TorService.socksPort
                    val info = try { s.getInfo("status/bootstrap-phase") } catch (e: Throwable) { null }
                    val pct = BOOT.find(info.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    if (pct in 0..99) main.post { if (mine == epoch) detail = "Connecting to Tor, $pct%" }
                    if (pct == 100 && port > 0) {
                        main.post { if (mine == epoch) connected(port) }
                        return@Thread
                    }
                }
                main.post { if (mine == epoch && state != State.ON) fail("Tor did not connect in three minutes. The network may block Tor.") }
            } catch (e: Throwable) {
                Log.w(TAG, "waiting for Tor failed", e)
                main.post { if (mine == epoch) fail("Tor stopped while connecting") }
            }
        }, "tor-wait")
        t.isDaemon = true
        t.start()
    }

    private fun connected(port: Int) {
        val prefs = TorRoute.connected(port)
        if (prefs == null) {
            fail("Tor gave an unusable port")
            return
        }
        EnginePrefs.setAll(prefs) { failed ->
            if (failed.isEmpty()) {
                state = State.ON
                detail = "Connected"
            } else {
                fail("The engine did not accept: ${failed.joinToString()}")
            }
        }
    }

    private fun stop(app: Context) {
        epoch++
        try { receiver?.let { LocalBroadcastManager.getInstance(app).unregisterReceiver(it) } } catch (t: Throwable) { Log.w(TAG, "unregister failed", t) }
        receiver = null
        if (bound) {
            try { app.unbindService(conn) } catch (t: Throwable) { Log.w(TAG, "unbind failed", t) }
            bound = false
        }
        try { app.stopService(Intent(app, TorService::class.java)) } catch (t: Throwable) { Log.w(TAG, "stop failed", t) }
        service = null
        state = State.OFF
        detail = ""
    }
}
