package com.killswitch.sheer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession as SystemSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession

/**
 * The page's own media session (a video or a song playing on a site) made visible to Android: a notification with play, pause,
 * previous and next, lock screen and Bluetooth buttons, audio focus (it pauses for a call or another player), and a foreground
 * service so the sound keeps going with the screen off. One session at a time: the one that started last. A private tab only
 * shows "Private tab" and no picture.
 */
object PageMedia {
    @Volatile var app: Context? = null
    var session: MediaSession? = null
    var tab: BTab? = null
    var title = ""
    var artist = ""
    var art: Bitmap? = null
    var playing = false
    var features = 0L
    var duration = 0.0
    var position = 0.0
    var rate = 1.0

    /** Shape of the fullscreen video, for the picture-in-picture window. */
    var pipW = 16
    var pipH = 9

    /** Told when the fullscreen video's shape becomes known, so the picture-in-picture window can be given it. */
    var onShape: (() -> Unit)? = null

    private var focus: AudioFocusRequest? = null
    private var lostTemporarily = false

    fun activate(t: BTab, ms: MediaSession) {
        if (session != null && session !== ms) releaseFocus()
        session = ms
        tab = t
        title = t.title
        artist = ""
        art = null
        playing = false
        features = 0L
        duration = 0.0
        position = 0.0
        rate = 1.0
        val c = app ?: return
        try {
            ContextCompat.startForegroundService(c, Intent(c, MediaService::class.java))
        } catch (e: Throwable) {
            CrashLog.event(c, "media service could not start: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    fun deactivate(ms: MediaSession) {
        if (session !== ms) return
        session = null
        tab = null
        playing = false
        art = null
        releaseFocus()
        MediaService.live?.end()
    }

    fun setPlaying(ms: MediaSession, on: Boolean) {
        if (session !== ms) return
        playing = on
        if (on) takeFocus() else if (!lostTemporarily) releaseFocus()
        MediaService.live?.refresh(true)
    }

    fun changed(full: Boolean) { MediaService.live?.refresh(full) }

    /** The notification's buttons and the lock screen. All on the main thread. */
    fun play() { session?.play() }
    fun pause() { session?.pause() }
    fun next() { session?.nextTrack() }
    fun previous() { session?.previousTrack() }
    fun seek(ms: Long) { session?.seekTo(ms / 1000.0, false) }
    fun stop() {
        val s = session
        session = null
        tab = null
        playing = false
        releaseFocus()
        s?.stop()
        MediaService.live?.end()
    }

    private fun takeFocus() {
        val c = app ?: return
        if (focus != null) return
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> { lostTemporarily = false; session?.pause() }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) { lostTemporarily = true; session?.pause() }
                    AudioManager.AUDIOFOCUS_GAIN -> if (lostTemporarily) { lostTemporarily = false; session?.play() }
                    else -> { }
                }
            }
            .build()
        focus = req
        try { am.requestAudioFocus(req) } catch (e: Exception) { }
    }

    private fun releaseFocus() {
        val c = app ?: return
        val req = focus ?: return
        focus = null
        lostTemporarily = false
        try { (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(req) } catch (e: Exception) { }
    }
}

/** Listens to one tab's page for media. Set on every tab in Browser.attach. */
class SheerMedia(private val t: BTab) : MediaSession.Delegate {
    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) { PageMedia.activate(t, mediaSession) }

    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) { PageMedia.deactivate(mediaSession) }

    override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
        if (PageMedia.session !== mediaSession) return
        PageMedia.title = meta.title?.takeIf { it.isNotBlank() } ?: t.title
        PageMedia.artist = listOfNotNull(meta.artist, meta.album).filter { it.isNotBlank() }.joinToString(" \u2022 ")
        PageMedia.changed(true)
        if (!t.incognito) {
            try {
                meta.artwork?.getBitmap(256)?.accept(
                    GeckoResult.Consumer<Bitmap> { bmp ->
                        if (PageMedia.session === mediaSession && bmp != null) { PageMedia.art = bmp; PageMedia.changed(true) }
                    },
                    GeckoResult.Consumer<Throwable> { },
                )
            } catch (e: Exception) { }
        }
    }

    override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) {
        if (PageMedia.session !== mediaSession) return
        PageMedia.features = features
        PageMedia.changed(true)
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) { PageMedia.setPlaying(mediaSession, true) }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) { PageMedia.setPlaying(mediaSession, false) }

    override fun onStop(session: GeckoSession, mediaSession: MediaSession) { PageMedia.deactivate(mediaSession) }

    override fun onPositionState(session: GeckoSession, mediaSession: MediaSession, state: MediaSession.PositionState) {
        if (PageMedia.session !== mediaSession) return
        PageMedia.duration = state.duration
        PageMedia.position = state.position
        PageMedia.rate = if (state.playbackRate > 0.0) state.playbackRate else 1.0
        PageMedia.changed(false)
    }

    override fun onFullscreen(session: GeckoSession, mediaSession: MediaSession, enabled: Boolean, meta: MediaSession.ElementMetadata?) {
        if (enabled && meta != null && meta.width > 0 && meta.height > 0) {
            PageMedia.pipW = meta.width.toInt()
            PageMedia.pipH = meta.height.toInt()
            PageMedia.onShape?.invoke()
        }
    }
}

/** Foreground service of type mediaPlayback: keeps the sound going in the background and owns the notification and the system media session. */
class MediaService : Service() {
    private var system: SystemSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Playing media", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        system = SystemSession(this, "Sheer").apply {
            setCallback(object : SystemSession.Callback() {
                override fun onPlay() { PageMedia.play() }
                override fun onPause() { PageMedia.pause() }
                override fun onSkipToNext() { PageMedia.next() }
                override fun onSkipToPrevious() { PageMedia.previous() }
                override fun onSeekTo(pos: Long) { PageMedia.seek(pos) }
                override fun onStop() { PageMedia.stop() }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PLAY -> PageMedia.play()
            PAUSE -> PageMedia.pause()
            NEXT -> PageMedia.next()
            PREV -> PageMedia.previous()
            CLOSE -> { PageMedia.stop(); return START_NOT_STICKY }
        }
        // Android wants startForeground within five seconds of startForegroundService, so it comes before any early exit.
        try {
            ServiceCompat.startForeground(
                this, ID, build(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
            )
        } catch (e: Throwable) {
            CrashLog.event(this, "media service: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (PageMedia.session == null) {
            end()
            return START_NOT_STICKY
        }
        refresh(true)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { system?.release() }
        system = null
        if (live === this) live = null
        super.onDestroy()
    }

    fun end() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** [full]: the title, buttons or picture changed. Otherwise only the play position moved. */
    fun refresh(full: Boolean) {
        val s = system ?: return
        val priv = PageMedia.tab?.incognito == true
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (PageMedia.features and MediaSession.Feature.SEEK_TO != 0L) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (PageMedia.features and MediaSession.Feature.NEXT_TRACK != 0L) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (PageMedia.features and MediaSession.Feature.PREVIOUS_TRACK != 0L) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        val pos = if (PageMedia.position.isFinite() && PageMedia.position >= 0.0) (PageMedia.position * 1000).toLong() else PlaybackState.PLAYBACK_POSITION_UNKNOWN
        s.setPlaybackState(
            PlaybackState.Builder().setActions(actions)
                .setState(if (PageMedia.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, pos, if (PageMedia.playing) PageMedia.rate.toFloat() else 0f)
                .build(),
        )
        if (!full) return
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, if (priv) "Private tab" else PageMedia.title.ifBlank { "Sheer" })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, if (priv) "" else subtitle())
        if (PageMedia.duration.isFinite() && PageMedia.duration > 0.0) md.putLong(MediaMetadata.METADATA_KEY_DURATION, (PageMedia.duration * 1000).toLong())
        if (!priv) PageMedia.art?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        s.setMetadata(md.build())
        runCatching { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build()) }
    }

    private fun subtitle() = PageMedia.artist.ifBlank { UrlInput.host(PageMedia.tab?.url.orEmpty()) }

    private fun action(res: Int, label: String, what: String): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(this, res), label,
            PendingIntent.getService(this, what.hashCode(), Intent(this, MediaService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        ).build()

    private fun build(): Notification {
        val priv = PageMedia.tab?.incognito == true
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(if (priv) "Private tab" else PageMedia.title.ifBlank { "Sheer" })
            .setContentText(if (priv) "Playing" else subtitle())
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setDeleteIntent(PendingIntent.getService(this, CLOSE.hashCode(), Intent(this, MediaService::class.java).setAction(CLOSE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(PageMedia.playing)
        if (!priv) PageMedia.art?.let { b.setLargeIcon(it) }
        val compact = ArrayList<Int>()
        var n = 0
        if (PageMedia.features and MediaSession.Feature.PREVIOUS_TRACK != 0L) {
            b.addAction(action(android.R.drawable.ic_media_previous, "Previous", PREV))
            compact.add(n++)
        }
        b.addAction(if (PageMedia.playing) action(android.R.drawable.ic_media_pause, "Pause", PAUSE) else action(android.R.drawable.ic_media_play, "Play", PLAY))
        compact.add(n++)
        if (PageMedia.features and MediaSession.Feature.NEXT_TRACK != 0L) {
            b.addAction(action(android.R.drawable.ic_media_next, "Next", NEXT))
            compact.add(n++)
        }
        val style = Notification.MediaStyle().setShowActionsInCompactView(*compact.toIntArray())
        system?.let { style.setMediaSession(it.sessionToken) }
        return b.setStyle(style).build()
    }

    companion object {
        @Volatile var live: MediaService? = null
        private const val ID = 4108
        private const val CHANNEL = "media"
        private const val PLAY = "com.killswitch.sheer.MEDIA_PLAY"
        private const val PAUSE = "com.killswitch.sheer.MEDIA_PAUSE"
        private const val NEXT = "com.killswitch.sheer.MEDIA_NEXT"
        private const val PREV = "com.killswitch.sheer.MEDIA_PREV"
        private const val CLOSE = "com.killswitch.sheer.MEDIA_CLOSE"
    }
}
