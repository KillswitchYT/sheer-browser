package com.killswitch.sheer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.mozilla.geckoview.WebNotification
import org.mozilla.geckoview.WebNotificationDelegate

/**
 * Notifications from sites the person allowed. The engine hands each one over here and Sheer shows it as an Android notification. There is
 * no push service behind this: only a page (or its service worker) that is alive inside the running app can raise one. Private tabs never
 * show any. A tap brings Sheer to the front and tells the engine the notification was clicked.
 */
object SiteNotifications : WebNotificationDelegate {
    const val EXTRA = "sheer_site_notification"
    private const val CHANNEL = "sites"

    private var app: Context? = null
    private val shown = ConcurrentHashMap<Int, WebNotification>()
    private val next = AtomicInteger(6000)

    /** Creates the channel and returns this delegate, for the runtime to be given. */
    fun attach(c: Context): SiteNotifications {
        val ctx = c.applicationContext
        app = ctx
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Site notifications", NotificationManager.IMPORTANCE_DEFAULT))
        } catch (e: Throwable) { }
        return this
    }

    /** The same site and the same tag is the same notification: a newer one replaces the older one. */
    private fun sameSlot(a: WebNotification, b: WebNotification): Boolean =
        a === b || (!b.tag.isNullOrEmpty() && a.tag == b.tag && a.origin == b.origin)

    override fun onShowNotification(notification: WebNotification) {
        try {
            val c = app ?: return
            if (notification.privateBrowsing) {
                notification.dismiss()
                return
            }
            val id = shown.entries.firstOrNull { sameSlot(it.value, notification) }?.key ?: next.incrementAndGet()
            shown[id] = notification
            val open = PendingIntent.getActivity(
                c, id,
                Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA, id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val site = SiteRules.originOf(notification.origin)?.let { SiteRules.label(it) }.orEmpty()
            val b = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(notification.title.orEmpty().ifEmpty { site })
                .setContentText(notification.text.orEmpty())
                .setContentIntent(open)
                .setAutoCancel(true)
                .setSilent(notification.silent)
            if (site.isNotEmpty()) b.setSubText(site)
            (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(id, b.build())
        } catch (e: Throwable) { }
    }

    override fun onCloseNotification(notification: WebNotification) {
        try {
            val c = app ?: return
            val id = shown.entries.firstOrNull { sameSlot(it.value, notification) }?.key ?: return
            shown.remove(id)
            (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        } catch (e: Throwable) { }
    }

    /** The person tapped notification [id]. When the app was closed in between, the engine no longer knows it and nothing is sent. */
    fun clicked(id: Int) {
        try { shown.remove(id)?.click() } catch (e: Throwable) { }
    }
}
