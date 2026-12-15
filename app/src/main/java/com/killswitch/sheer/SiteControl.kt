package com.killswitch.sheer

import android.content.Context
import org.mozilla.gecko.EventDispatcher
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.GeckoSession.PermissionDelegate

/**
 * The answers the engine keeps for a site in its own permission store: location, notifications, and the tracking protection exception.
 * Reading and resetting use the engine's public StorageController. Setting a value for a site that has none yet has no public call in
 * GeckoView 160, so [write] sends the engine's own event for it ("GeckoView:SetPermissionByURI", the one StorageController's setPermission
 * is built on) and then reads the site back, so the caller knows what the engine really holds.
 */
object SiteControl {
    /** What the engine holds for one site. [trackingOff] is a tracking protection exception; the others are [SiteRules] states. */
    class Saved(val trackingOff: Boolean, val location: Int, val notifications: Int)

    const val TRACKING = "trackingprotection"
    const val LOCATION = "geolocation"
    const val NOTIFICATIONS = "desktop-notification"

    private fun saved(list: List<PermissionDelegate.ContentPermission>): Saved {
        var off = false
        var loc = SiteRules.ASK
        var note = SiteRules.ASK
        for (p in list) {
            if (p.privateMode) continue
            when (p.permission) {
                PermissionDelegate.PERMISSION_TRACKING -> if (p.value == PermissionDelegate.ContentPermission.VALUE_ALLOW) off = true
                PermissionDelegate.PERMISSION_GEOLOCATION -> loc = SiteRules.stateOf(p.value)
                PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> note = SiteRules.stateOf(p.value)
            }
        }
        return Saved(off, loc, note)
    }

    /** Reads what the engine holds for the site at [origin]. [done] gets null when the engine could not answer. Call on the main thread. */
    fun read(c: Context, origin: String, done: (Saved?) -> Unit) {
        try {
            Gecko.runtime(c).storageController.getPermissions(origin, false).accept(
                { list -> done(saved(list.orEmpty())) },
                { _ -> done(null) },
            )
        } catch (e: Throwable) {
            done(null)
        }
    }

    /**
     * Saves [value] (the engine's number: 1 allow, 2 block, 3 ask) for [perm] on the site at [origin], then reads the site back into [done].
     * The caller compares what comes back with what it asked for. Both go through the engine's one event queue, so the read sees the write.
     */
    fun write(c: Context, origin: String, perm: String, value: Int, done: (Saved?) -> Unit) {
        try {
            val b = GeckoBundle()
            b.putString("uri", origin)
            b.putString("perm", perm)
            b.putInt("newValue", value)
            b.putInt("privateId", 0)
            EventDispatcher.getInstance().dispatch("GeckoView:SetPermissionByURI", b)
        } catch (e: Throwable) {
            done(null)
            return
        }
        read(c, origin, done)
    }

    /** Every site with an answer the engine holds, for the Settings list. Null when the engine could not answer. */
    fun readAll(c: Context, done: (List<PermissionDelegate.ContentPermission>?) -> Unit) {
        try {
            Gecko.runtime(c).storageController.getAllPermissions().accept(
                { list -> done(list.orEmpty()) },
                { _ -> done(null) },
            )
        } catch (e: Throwable) {
            done(null)
        }
    }

    /** Which saved answers the Settings list shows: location, notifications and tracking exceptions. The rest are the engine's own business. */
    fun listed(p: PermissionDelegate.ContentPermission): Boolean =
        !p.privateMode && (p.permission == PermissionDelegate.PERMISSION_TRACKING && p.value == PermissionDelegate.ContentPermission.VALUE_ALLOW ||
            (p.permission == PermissionDelegate.PERMISSION_GEOLOCATION || p.permission == PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION) &&
            (p.value == PermissionDelegate.ContentPermission.VALUE_ALLOW || p.value == PermissionDelegate.ContentPermission.VALUE_DENY))

    /** Forgets one saved answer. A tracking exception cannot be set back to "ask", so it is set to "block", which is no exception. */
    fun reset(c: Context, p: PermissionDelegate.ContentPermission) {
        try {
            val v = if (p.permission == PermissionDelegate.PERMISSION_TRACKING) PermissionDelegate.ContentPermission.VALUE_DENY else PermissionDelegate.ContentPermission.VALUE_PROMPT
            Gecko.runtime(c).storageController.setPermission(p, v)
        } catch (e: Throwable) { }
    }
}
