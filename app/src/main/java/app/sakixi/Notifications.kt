package app.sakixi

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification

/*
 * Notification access (granted once in Android settings). Two uses, nothing leaves the phone (no network):
 *  - badges: unread count per app, next to its name in the list;
 *  - now playing (Spotify, etc.), next to the weather.
 */
class NotificationWatcher : NotificationListenerService() {
    override fun onListenerConnected() { instance = this; recount() }
    override fun onListenerDisconnected() { if (instance === this) instance = null; Notifications.publish(emptyMap()) }
    override fun onNotificationPosted(sbn: StatusBarNotification) = recount()
    override fun onNotificationRemoved(sbn: StatusBarNotification) = recount()

    private fun recount() {
        val n = runCatching { activeNotifications }.getOrNull() ?: return
        val counts = HashMap<String, Int>()
        val ranking = runCatching { currentRanking }.getOrNull()
        val r = Ranking()
        for (s in n) {
            val f = s.notification.flags
            // Skip ongoing ones (playback, VPN…) and group summaries (would count twice).
            if (!s.isClearable || f and Notification.FLAG_ONGOING_EVENT != 0 || f and Notification.FLAG_GROUP_SUMMARY != 0) continue
            // Skip channels with badges turned off, like Android's launchers (e.g. "update available").
            if (ranking != null && ranking.getRanking(s.key, r) && !r.canShowBadge()) continue
            val messages = s.notification.extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.size ?: 0
            val k = when {
                messages > 0 -> messages                       // conversation: one per message
                s.notification.number > 0 -> s.notification.number
                else -> 1
            }
            counts[s.packageName] = (counts[s.packageName] ?: 0) + k
        }
        Notifications.publish(counts)
    }

    companion object { @Volatile var instance: NotificationWatcher? = null }
}

/** What is playing now. */
data class NowPlaying(val title: String, val artist: String, val isPlaying: Boolean, val pkg: String)

object Notifications {
    private val mainHandler = Handler(Looper.getMainLooper())
    var badges: Map<String, Int> = emptyMap(); private set
    /** Called on the main thread when badges or now playing change. */
    var onChange: (() -> Unit)? = null

    fun publish(m: Map<String, Int>) = mainHandler.post { badges = m; onChange?.invoke() }

    /** Opens Android's notification-access page for Tozen Home directly (the one switch to flip). */
    fun openAccessSettings(ctx: Context) = runCatching {
        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(ctx, NotificationWatcher::class.java).flattenToString()))
    }.isSuccess

    fun isGranted(ctx: Context): Boolean =
        ctx.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(ctx, NotificationWatcher::class.java))

    // --- Now playing (Android media sessions, visible through the same access)
    var nowPlaying: NowPlaying? = null; private set
    private var sessions: MediaSessionManager? = null
    private var controller: MediaController? = null
    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = rereadPlaying()
        override fun onMetadataChanged(metadata: MediaMetadata?) = rereadPlaying()
        override fun onSessionDestroyed() = rereadSessions()
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { rereadSessions() }
    private var appContext: Context? = null

    fun start(ctx: Context) {
        if (!isGranted(ctx)) return
        appContext = ctx.applicationContext
        val m = ctx.getSystemService(MediaSessionManager::class.java)
        sessions = m
        runCatching { m.addOnActiveSessionsChangedListener(sessionsListener, ComponentName(ctx, NotificationWatcher::class.java), mainHandler) }
        rereadSessions()
        // Android may have put the listener to sleep: ask it to reconnect.
        if (NotificationWatcher.instance == null) runCatching { NotificationListenerService.requestRebind(ComponentName(ctx, NotificationWatcher::class.java)) }
    }

    fun stop() {
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsListener) }
        controller?.unregisterCallback(controllerCallback); controller = null
        sessions = null
    }

    private fun rereadSessions() {
        val ctx = appContext ?: return
        val list = runCatching { sessions?.getActiveSessions(ComponentName(ctx, NotificationWatcher::class.java)) }.getOrNull().orEmpty()
        // The one playing; else the most recent paused one with a title.
        val c = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list.firstOrNull { it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) != null }
        if (c?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(controllerCallback)
            controller = c
            c?.registerCallback(controllerCallback, mainHandler)
        }
        rereadPlaying()
    }

    private fun rereadPlaying() {
        val c = controller
        val title = c?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        nowPlaying = if (c == null || title.isNullOrBlank()) null else NowPlaying(
            title = title,
            artist = c.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            isPlaying = c.playbackState?.state == PlaybackState.STATE_PLAYING,
            pkg = c.packageName,
        )
        onChange?.invoke()
    }

    fun playPause() {
        val c = controller ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
    }
    fun next() { controller?.transportControls?.skipToNext() }
}
