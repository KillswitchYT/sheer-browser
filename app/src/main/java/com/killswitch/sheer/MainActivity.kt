package com.killswitch.sheer

import android.content.Intent
import android.content.pm.ActivityInfo
import android.app.PictureInPictureParams
import android.util.Rational
import androidx.lifecycle.Lifecycle
import android.content.pm.PackageManager
import android.net.Uri
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.graphics.toArgb
import com.killswitch.sheer.ui.Aura
import com.killswitch.sheer.ui.SheerShell
import com.killswitch.sheer.ui.UiPrefs
import com.killswitch.sheer.ui.applyRefreshCap

class MainActivity : ComponentActivity() {
    private val jump = mutableIntStateOf(0)
    private val browser: Browser get() = (application as SheerApp).browser

    // A page's file field: the system picker, then the answer goes back to the page.
    private var pickCb: ((List<Uri>) -> Unit)? = null
    private val pickLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = pickCb
        pickCb = null
        val out = ArrayList<Uri>()
        val data = res.data
        if (res.resultCode == RESULT_OK && data != null) {
            data.data?.let { out.add(it) }
            data.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { out.add(it) } }
        }
        cb?.invoke(out.distinct())
    }

    // Camera, microphone and location are asked from Android only when a site actually wants them.
    private var permCb: ((Boolean) -> Unit)? = null
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val cb = permCb
        permCb = null
        cb?.invoke(grants.isNotEmpty() && grants.values.all { it })
    }

    private fun hookPageRequests() {
        // The system bars are always hidden (see hideBars), so a fullscreen video only turns the screen.
        browser.setImmersive = { on ->
            requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            armPip(on)
        }
        PageMedia.onShape = { if (com.killswitch.sheer.ui.UiPrefs.fullscreen) armPip(true) }
        browser.filePicker = { types, multiple, cb ->
            val mimes = types.filter { it.isNotBlank() }
            val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (mimes.size == 1) mimes[0] else "*/*"
                if (mimes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            }
            pickCb = cb
            try { pickLauncher.launch(i) } catch (e: Exception) { pickCb = null; cb(emptyList()) }
        }
        browser.folderPicker = { cb ->
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            pickCb = { uris -> cb(uris.firstOrNull()) }
            try { pickLauncher.launch(i) } catch (e: Exception) { pickCb = null; cb(null) }
        }
        browser.printer = { file, name ->
            try {
                (getSystemService(PRINT_SERVICE) as android.print.PrintManager).print(name, PdfPrint(file, name), null)
            } catch (e: Throwable) {
                browser.toast("Printing is not available")
            }
        }
        browser.askAndroid = { perms, cb ->
            val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) cb(true) else { permCb = cb; permLauncher.launch(missing.toTypedArray()) }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // If the app died last time, say why before starting anything, so the report can be read even if it would die again.
        val report = CrashLog.pending(this)
        // The app died last time with the quiet design on: start on the original look, it can be switched on again in Settings.
        if (report != null && Settings.unslop(this)) Settings.flag(this, "unslop", false)
        if (report != null) showReport(report) { start(b) } else start(b)
    }

    private fun showReport(report: String, then: () -> Unit) {
        val d = android.app.AlertDialog.Builder(this)
            .setTitle("Sheer stopped last time")
            .setMessage(report)
            .setNeutralButton("Copy", null)
            .setPositiveButton("Continue") { _, _ -> then() }
            .setCancelable(false)
            .create()
        d.show()
        // Copy must not close the dialog, so it is wired after show().
        d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Sheer crash report", report))
        }
    }

    private fun start(b: Bundle?) {
        Privacy.load(this)
        Bitwarden.init(this)
        LocalLogins.init(this)
        UiPrefs.addressTop = Settings.addressTop(this)
        UiPrefs.pageUnder = Settings.pageUnder(this)
        UiPrefs.frosted = Settings.frosted(this)
        UiPrefs.unslop = Settings.unslop(this)
        UiPrefs.calmGlass = Settings.calmGlass(this)
        UiPrefs.skipHidden = Settings.skipHidden(this)
        UiPrefs.testHide = Settings.testHide(this)
        UiPrefs.flatPanels = Settings.flatPanels(this)
        UiPrefs.realBlockGlass = Settings.realBlocks(this)
        UiPrefs.cap60 = Settings.cap60(this)
        applyRefreshCap(this, UiPrefs.cap60)
        // The theme is one shared object, so every Activity applies the saved choice itself before drawing anything.
        Aura.apply(Settings.theme(this), (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
        val bars = if (Aura.isDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        // Without this the camera hole would leave a black strip at the top once the status bar is gone.
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.also { it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        hideBars()
        window.decorView.setBackgroundColor(Aura.Ink.toArgb())
        Gecko.runtime(this)
        hookPageRequests()
        Extensions.start(this, browser)
        if (b == null) open(intent) // a re-created activity still holds the old intent, do not open the link twice
        setContent { SheerShell(browser, jump.intValue) }
    }

    /** Full screen app: no status bar, no navigation bar. A swipe from the top or bottom edge shows them for a moment and they hide again. */
    private fun hideBars() {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(i: Intent?) {
        val act = i?.action
        if (act == SearchWidget.ACTION_SEARCH || act == SearchWidget.ACTION_PRIVATE) {
            // From the Home screen widget: the Browse tab with the address bar ready to type in.
            if (act == SearchWidget.ACTION_PRIVATE) browser.newTab(incognito = true)
            com.killswitch.sheer.ui.UiPrefs.editRequest = 1
            jump.intValue++
            return
        }
        val note = i?.getIntExtra(SiteNotifications.EXTRA, -1) ?: -1
        if (note >= 0) {
            SiteNotifications.clicked(note)
            jump.intValue++ // bring the Browse tab to the front
            return
        }
        if (i?.action != Intent.ACTION_VIEW) return
        val url = i.dataString ?: return
        if (!UrlInput.isWeb(url)) return
        browser.openIncoming(url)
        jump.intValue++ // bring the Browse tab to the front
    }

    override fun onStart() {
        super.onStart()
        Bitwarden.appBack(this)
        browser.resume()
        FrameMeter.attach(this)
    }

    /** The window a fullscreen video shrinks into: the video's own shape (Android only accepts 1:2.39 to 2.39:1). */
    private fun pipParams(auto: Boolean): PictureInPictureParams {
        val ratio = (PageMedia.pipW.coerceAtLeast(1).toFloat() / PageMedia.pipH.coerceAtLeast(1)).coerceIn(0.45f, 2.3f)
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(auto)
        return b.build()
    }

    /** On Android 12 and later a fullscreen video enters the window by itself when the person goes home; this sets that up and takes it away again. */
    private fun armPip(fullscreen: Boolean) {
        try { setPictureInPictureParams(pipParams(fullscreen && Settings.pip(this))) } catch (e: Exception) { }
    }

    /** Android 8 to 11: no automatic entry, so go into the window when the person leaves with a fullscreen video. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && com.killswitch.sheer.ui.UiPrefs.fullscreen && Settings.pip(this)) {
            try { enterPictureInPictureMode(pipParams(false)) } catch (e: Exception) { }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // The little window was closed with its X: the app is not on screen, so the video must not play on unseen.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) PageMedia.pause()
    }

    override fun onStop() {
        super.onStop()
        Bitwarden.appLeft(this)
        PrivateLock.lockNow(this)
        browser.foreground = false
        FrameMeter.detach()
        browser.save()
    }
}
