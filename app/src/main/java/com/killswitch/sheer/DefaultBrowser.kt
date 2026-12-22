package com.killswitch.sheer

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

/** Whether links from other apps open in Sheer, and the system screen where that is chosen. */
object DefaultBrowser {
    fun held(c: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_BROWSER) == true
        else c.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), 0)?.activityInfo?.packageName == c.packageName
    } catch (e: Throwable) {
        false
    }

    /** The screen to choose it on: a one-tap dialog on Android 10 and up, the list of default apps before that. Null when there is nothing to ask. */
    fun request(c: Context): Intent? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = c.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER) && !rm.isRoleHeld(RoleManager.ROLE_BROWSER)) rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER) else null
        } else {
            Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        }
    } catch (e: Throwable) {
        null
    }
}
