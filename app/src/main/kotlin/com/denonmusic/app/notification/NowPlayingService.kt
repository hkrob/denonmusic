package com.denonmusic.app.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.denonmusic.app.MainActivity
import com.denonmusic.app.R
import com.denonmusic.app.player.PlayerStateTracker
import com.denonmusic.app.ui.RemoteArt
import com.denonmusic.app.update.ApkInstaller
import com.denonmusic.heos.PlayState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Draws the now-playing notification and turns its buttons back into receiver commands.
 *
 * A foreground service, because a plain notification would be killed the moment the app is no
 * longer visible - which is exactly when these controls are worth having.
 *
 * It outlives the UI. [PlayerStateTracker] is a singleton that keeps resolving the player and
 * refreshing its state for as long as this service is attached to it, so swiping the app away
 * leaves the notification both present and correct - verified by changing the track on the
 * receiver itself, with no screen open, and watching the shade follow.
 *
 * It stops itself when there is nothing left to show: the queue ran out, or playback stopped with
 * no screen attached (see [PlayerStateTracker.publishToShade]). Music on the receiver carries on
 * regardless either way - nothing here is in the audio path.
 */
class NowPlayingService : Service() {

    /**
     * Reached through an entry point rather than `@AndroidEntryPoint` + `@Inject lateinit var`.
     * Field injection is the one Hilt shape this project's Dagger/Kotlin pairing cannot compile -
     * it fails with "Unable to read Kotlin metadata due to unsupported metadata version" - which is
     * why `MainActivity` avoids it too. Constructor injection is not an option for a Service, so
     * this is the remaining way to ask the graph for something.
     */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Graph {
        fun nowPlayingNotifier(): NowPlayingNotifier

        fun playerStateTracker(): PlayerStateTracker

        fun nowPlayingShade(): NowPlayingShade
    }

    private val graph: Graph by lazy { EntryPointAccessors.fromApplication(applicationContext, Graph::class.java) }
    private val notifier: NowPlayingNotifier by lazy { graph.nowPlayingNotifier() }
    private val tracker: PlayerStateTracker by lazy { graph.playerStateTracker() }
    private val shade: NowPlayingShade by lazy { graph.nowPlayingShade() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSessionCompat? = null
    private var artJob: Job? = null
    private var shownArtUrl: String? = null
    private var art: Bitmap? = null
    private var started = false
    private var shownContent: Pair<NowPlayingSnapshot, Bitmap?>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Keeps the state this notification shows being refreshed once the last screen is gone -
        // without this the shade would be a snapshot of whatever was true when the app closed.
        tracker.attach(fromUi = false)
        createChannel()
        mediaSession = MediaSessionCompat(this, "DenonMusic").apply {
            isActive = true
            // Lock screen, Bluetooth and Android Auto all scrub through this callback rather than a
            // notification action - there's no PendingIntent for "drag to position", only a reported
            // target in milliseconds. Goes through the tracker, same as the in-app slider, so both
            // paths share one optimistic-update rule - see PlayerStateTracker.seekTo.
            setCallback(
                object : MediaSessionCompat.Callback() {
                    // From Android 13 the system's media panel draws its buttons from this session's
                    // actions rather than the notification's own. Headset keys don't arrive here:
                    // Android gives those to the last app that played audio on the phone itself.
                    override fun onPlay() = transport { notifier.setPlayState(PlayState.Play) }

                    override fun onPause() = transport { notifier.setPlayState(PlayState.Pause) }

                    override fun onSkipToNext() = transport { notifier.playNext() }

                    override fun onSkipToPrevious() = transport { notifier.playPrevious() }

                    override fun onStop() = stopPlayback()

                    override fun onSeekTo(pos: Long) {
                        scope.launch { tracker.seekTo(pos) }
                    }
                },
            )
        }
        scope.launch {
            notifier.snapshot.collect { snapshot ->
                if (snapshot.isEmpty) stopSelf() else show(snapshot)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> transport {
                val current = notifier.snapshot.value
                notifier.setPlayState(if (current.isPlaying) PlayState.Pause else PlayState.Play)
            }
            ACTION_PREVIOUS -> transport { notifier.playPrevious() }
            ACTION_NEXT -> transport { notifier.playNext() }
            ACTION_STOP -> stopPlayback()
        }
        // Going foreground has a deadline - a few seconds from startForegroundService - and
        // missing it kills the process. Waiting for the state collector to produce something first
        // is a race against that, so post whatever is known right now, even if that is only the
        // app's name, and let the collector replace it a moment later.
        val snapshot = notifier.snapshot.value
        if (snapshot.isEmpty) {
            if (!started) startForegroundOrFallBack(build(snapshot))
        } else {
            show(snapshot)
        }
        // START_STICKY: if the system reclaims the process while the receiver is still playing,
        // coming back is the right answer - the tracker re-attaches and refreshes from the receiver,
        // so there is no stale state to inherit.
        return START_STICKY
    }

    private fun transport(action: suspend () -> Unit) {
        scope.launch { action() }
    }

    private fun stopPlayback() = transport {
        // Through the state, so the shade knows the notification is gone and shows it again when
        // something next plays. If the stop failed the music is still going, and so is this.
        if (!notifier.setPlayState(PlayState.Stop)) return@transport
        tracker.update { it.copy(playState = PlayState.Stop) }
        stopSelf()
    }

    override fun onDestroy() {
        ApkInstaller.hold(TAG, false)
        tracker.detach(fromUi = false)
        mediaSession?.release()
        mediaSession = null
        scope.cancel()
        super.onDestroy()
    }

    private fun show(snapshot: NowPlayingSnapshot) {
        if (snapshot.artUrl != shownArtUrl) {
            shownArtUrl = snapshot.artUrl
            art = snapshot.artUrl?.let(RemoteArt::cached)
            artJob?.cancel()
            artJob = scope.launch {
                val loaded = snapshot.artUrl?.let { RemoteArt.load(it) }
                // Only repaint if the track has not moved on while the image was downloading.
                if (loaded != null && notifier.snapshot.value.artUrl == snapshot.artUrl) {
                    art = loaded
                    notify(notifier.snapshot.value)
                }
            }
        }
        notify(snapshot)
    }

    private fun notify(snapshot: NowPlayingSnapshot) {
        // A background update would end this process, and with it the lock-screen controls, mid-song.
        ApkInstaller.hold(TAG, snapshot.isPlaying)
        if (snapshot.isEmpty && started) return
        mediaSession?.publish(snapshot, art)
        // The position moves every second and is the session's to show; the notification itself
        // only changes with the track.
        val content = snapshot.copy(positionMillis = 0, durationMillis = 0) to art
        if (started && content == shownContent) return
        shownContent = content
        val notification = build(snapshot)
        if (started) {
            // startForeground below is allowed without POST_NOTIFICATIONS, but these later updates
            // are not: from Android 13 the user can refuse the permission, and posting anyway
            // throws. MainActivity asks for it; if the answer was no, the first notification stays
            // as it was rather than the service dying over a cosmetic update.
            val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (allowed) {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
            }
        } else {
            startForegroundOrFallBack(notification)
        }
    }

    /**
     * Goes foreground, and if the system refuses, still shows the notification.
     *
     * Three things here exist only for Android 10 and later, and all three were missing while this
     * was developed against an Android 9 phone - where a bare `startForeground(id, notification)`
     * is simply correct and none of this is reachable:
     *
     *  - the foreground service type has to be passed explicitly from API 29, and from API 34 a
     *    typed service that does not is rejected outright;
     *  - going foreground can be refused (a background start, or a `mediaPlayback` service the
     *    system is not satisfied is playing media), which throws rather than returning anything;
     *  - and an uncaught throw here takes the service down, which is a notification that never
     *    appears and says nothing about why.
     *
     * So a refusal falls back to an ordinary notification: it loses the promise that the process
     * stays alive, but the controls are there and they work, which beats silence.
     */
    private fun startForegroundOrFallBack(notification: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            started = true
            shade.report(ShadeStatus.Running)
        } catch (e: Exception) {
            val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (allowed) {
                runCatching {
                    NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
                    started = true
                    shade.report(ShadeStatus.Degraded(e.describe()))
                }.onFailure { shade.report(ShadeStatus.Blocked(it.describe())) }
            } else {
                shade.report(ShadeStatus.Blocked("notifications not permitted, and " + e.describe()))
            }
            Log.w(TAG, "Could not start in the foreground; showing a plain notification instead", e)
        }
    }

    private fun build(snapshot: NowPlayingSnapshot): android.app.Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val playPauseIcon = if (snapshot.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseLabel = if (snapshot.isPlaying) "Pause" else "Play"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(snapshot.title ?: getString(R.string.app_name))
            .setContentText(listOfNotNull(snapshot.artist, snapshot.album).joinToString(" - ").ifBlank { null })
            .setLargeIcon(art)
            .setContentIntent(openApp)
            .setDeleteIntent(command(ACTION_STOP))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(snapshot.isPlaying)
            .addAction(android.R.drawable.ic_media_previous, "Previous", command(ACTION_PREVIOUS))
            .addAction(playPauseIcon, playPauseLabel, command(ACTION_PLAY_PAUSE))
            .addAction(android.R.drawable.ic_media_next, "Next", command(ACTION_NEXT))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", command(ACTION_STOP))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    // Previous, play/pause and next stay visible on the collapsed notification; stop is one
                    // expand away, since it is the one press here that is not easily undone.
                    .setShowActionsInCompactView(0, 1, 2)
                    .setShowCancelButton(true)
                    .setCancelButtonIntent(command(ACTION_STOP)),
            )
            .build()
    }

    private fun command(action: String): PendingIntent = PendingIntent.getService(
        this,
        action.hashCode(),
        Intent(this, NowPlayingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun MediaSessionCompat.publish(snapshot: NowPlayingSnapshot, artwork: Bitmap?) {
        setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, snapshot.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, snapshot.artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, snapshot.album)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artwork)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, snapshot.durationMillis)
                .build(),
        )
        setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_STOP or
                        PlaybackStateCompat.ACTION_SEEK_TO,
                )
                // Speed must be 1 while playing. It was 0 here - meaning "playing, but the
                // clock is stopped" - on the theory that the receiver owns the clock and this app
                // should not animate a position it cannot drive precisely. Stock Android tolerated
                // the contradiction; Samsung's One UI does not, and dropped the session from its
                // media panel entirely, which is where a MediaStyle notification is shown. The
                // result was no notification at all on a Galaxy running Android 16, while the same
                // build was fine on an Android 16 emulator.
                //
                // The position comes from the receiver's own progress events, so the shade now has
                // something real to extrapolate from between them.
                .setState(
                    if (snapshot.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    snapshot.positionMillis,
                    if (snapshot.isPlaying) 1f else 0f,
                )
                .build(),
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, "Now playing", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows what the receiver is playing, with transport controls."
            setShowBadge(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "NowPlayingService"
        private const val CHANNEL_ID = "now_playing"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_PLAY_PAUSE = "com.denonmusic.app.PLAY_PAUSE"
        private const val ACTION_PREVIOUS = "com.denonmusic.app.PREVIOUS"
        private const val ACTION_NEXT = "com.denonmusic.app.NEXT"
        private const val ACTION_STOP = "com.denonmusic.app.STOP"

        /**
         * `startForegroundService`, not `startService`: from Android 8 a plain `startService` from
         * anywhere but the foreground throws, and this is called from a state collector that can
         * fire at any time - including while the app is in the background, which is precisely when
         * the notification matters.
         */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, NowPlayingService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NowPlayingService::class.java))
        }
    }
}
