package com.killswitch.sheer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.killswitch.sheer.ui.sizeLabel

/**
 * Keeps Sheer's process alive and on the network while anything downloads, so Android does not slow it down or kill it once the
 * person leaves the app (downloads are plain threads and have no other protection). Started by [Transfers] and [PartsRunner],
 * it looks at what is running once a second, shows one notification with the progress, and stops itself a few seconds after
 * the last download ends.
 */
object Keep {
    @Volatile var app: Context? = null
    @Volatile var running = false

    /** A download is starting: make sure the service is up. Safe from any thread; never throws. */
    fun ensure() {
        val c = app ?: return
        if (running) return
        try {
            ContextCompat.startForegroundService(c, Intent(c, DownloadService::class.java))
        } catch (e: Throwable) {
            CrashLog.event(c, "download service could not start: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    /** Android 13+: asks once for the right to show the progress notification. The downloads start either way. */
    fun askOnce(browser: Browser, c: Context) {
        if (Build.VERSION.SDK_INT < 33 || Settings.str(c, "asked_notif", "") == "1") return
        Settings.setStr(c, "asked_notif", "1")
        Handler(Looper.getMainLooper()).post { browser.askAndroid?.invoke(listOf(Manifest.permission.POST_NOTIFICATIONS)) { } }
    }

    /** What is running now, for the notification. Read on the main thread. */
    class Snap(
        val items: Int, val name: String, val done: Long, val total: Long, val speed: Long,
        /** 0..100, or -1 when something running does not know its size. */
        val pct: Int, val waiting: Boolean, val pausable: Boolean,
    )

    fun snapshot(): Snap {
        var items = 0
        var name = ""
        var done = 0L
        var total = 0L
        var sizesKnown = true
        var speed = 0L
        var fracSum = 0f
        var fracKnown = true
        var waiting = false
        var pausable = false
        for (r in Torrents.latest) {
            if (!Torrents.busy(r)) continue
            items++
            name = r.name
            speed += r.downRate
            done += r.done
            if (r.wanted > 0) {
                total += r.wanted
                fracSum += r.done.toFloat() / r.wanted
            } else {
                sizesKnown = false
                fracKnown = false
            }
            pausable = true
        }
        for (t in Transfers.list.toList()) {
            if (t.state != 0) continue
            items++
            name = t.name
            speed += t.speed
            done += t.done
            if (t.total > 0) total += t.total else sizesKnown = false
            val f = when {
                t.fraction >= 0f -> t.fraction
                t.total > 0 -> minOf(1f, t.done.toFloat() / t.total)
                else -> -1f
            }
            if (f >= 0f) fracSum += f else fracKnown = false
        }
        for (j in PartsJobs.jobs.toList()) {
            if (j.removed || j.parts.none { it.active.get() }) continue
            items++
            name = j.name
            val d = j.parts.sumOf { if (it.done) it.length else it.bytes }
            done += d
            total += j.total
            val s = j.parts.sumOf { it.speed }
            speed += s
            fracSum += minOf(1f, d.toFloat() / j.total)
            if (s == 0L && j.parts.any { it.phase == PartRun.WAITING }) waiting = true
            pausable = true
        }
        val pct = if (items > 0 && fracKnown) (fracSum * 100 / items).toInt().coerceIn(0, 100) else -1
        return Snap(items, name, done, if (sizesKnown) total else 0L, speed, pct, waiting, pausable)
    }
}

class DownloadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var idle = 0
    private var lock: PowerManager.WakeLock? = null

    private val tick = object : Runnable {
        override fun run() {
            val s = Keep.snapshot()
            if (s.items == 0) {
                // A few quiet seconds first: one part ends and the next one starts a moment later.
                if (++idle >= 8) {
                    ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return
                }
            } else {
                idle = 0
            }
            runCatching { lock?.acquire(10 * 60_000L) }
            runCatching { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build(s)) }
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Keep.running = true
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sheer:downloads")
            .apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) {
            for (j in PartsJobs.jobs.toList()) PartsRunner.pauseAll(applicationContext, j)
            Torrents.pauseAll()
        }
        // Android wants this within five seconds of startForegroundService, so it comes before anything else.
        try {
            ServiceCompat.startForeground(
                this, ID, build(Keep.snapshot()),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        } catch (e: Throwable) {
            CrashLog.event(this, "download service: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        main.removeCallbacks(tick)
        main.post(tick)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        runCatching { lock?.let { if (it.isHeld) it.release() } }
        Keep.running = false
        super.onDestroy()
    }

    private fun build(s: Keep.Snap): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        val bits = ArrayList<String>()
        val held = DownloadPrefs.blocked(this)
        if (held != null) {
            bits.add(held)
        } else if (s.waiting) {
            bits.add("Waiting for space on the phone")
        } else {
            if (s.pct >= 0) bits.add("${s.pct}%")
            if (s.items == 1 && s.total > 0) bits.add("${sizeLabel(s.done)} of ${sizeLabel(s.total)}")
            if (s.speed > 0) bits.add(speedLabel(s.speed, DownloadPrefs.bits(this)))
        }
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (s.items > 1) "${s.items} downloads" else s.name.ifEmpty { "Downloading" })
            .setContentText(bits.joinToString("  \u2022  ").ifEmpty { "Starting" })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (DownloadPrefs.bar(this)) b.setProgress(100, maxOf(s.pct, 0), s.pct < 0)
        if (DownloadPrefs.hideOnLock(this)) b.setVisibility(NotificationCompat.VISIBILITY_SECRET)
        if (s.pausable) {
            val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(PAUSE), flags)
            b.addAction(0, "Pause", pause)
        }
        return b.build()
    }

    private companion object {
        const val ID = 4107
        const val CHANNEL = "downloads"
        const val PAUSE = "com.killswitch.sheer.PAUSE"
    }
}
