package app.harvester.companion.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import app.harvester.companion.HomeActivity
import app.harvester.companion.UHLog
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.UhSystemIconHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Rich Media Playback Foreground Service.
 *
 * Features:
 * - Full [MediaSessionCompat] with live seekbar scrubbing (`ACTION_SEEK_TO`), duration & position sync
 * - High-res album/video thumbnail artwork (`setLargeIcon`), cleanly redacted in Private Browsing
 * - Clean title & channel/site origin (never raw URLs)
 * - 5 crisp media controls: Previous, Seek -10s, Play/Pause, Seek +10s, Next
 * - Tap notification to return directly to the playing tab in [HomeActivity]
 * - Automatic pause on headphone / Bluetooth audio disconnect (`ACTION_AUDIO_BECOMING_NOISY`)
 */
class UhMediaSessionService : Service() {

    companion object {
        const val CHANNEL_ID = "uh_media_playback"
        const val NOTIFICATION_ID = 4092

        const val ACTION_SYNC_STATE = "app.harvester.companion.media.SYNC_STATE"
        const val ACTION_PREV = "app.harvester.companion.media.PREV"
        const val ACTION_REPLAY_10 = "app.harvester.companion.media.REPLAY_10"
        const val ACTION_PLAY_PAUSE = "app.harvester.companion.media.PLAY_PAUSE"
        const val ACTION_FORWARD_10 = "app.harvester.companion.media.FORWARD_10"
        const val ACTION_NEXT = "app.harvester.companion.media.NEXT"
        const val ACTION_STOP = "app.harvester.companion.media.STOP"
        const val EXTRA_STARTED_IN_FOREGROUND = "extra_started_in_foreground"

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var mediaSession: MediaSessionCompat
    private var noisyReceiverRegistered = false
    private var isForeground = false

    private var lastMetadataKey: String = ""
    private var lastNotificationKey: String = ""
    private var lastStatePlaying: Boolean? = null
    private var lastStatePosMs: Long = 0L
    private var lastStateRate: Float = 1f
    private var lastStateElapsedMs: Long = 0L
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasWebAudioFocus: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                hasWebAudioFocus = false
                if (!UhMediaController.state.value.isNativePlayer && UhMediaController.state.value.isPlaying) {
                    UhMediaController.pause()
                }
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                UhMediaController.pause()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureChannel()

        mediaSession = MediaSessionCompat(this, "UHBrowserMedia").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { UhMediaController.play() }
                override fun onPause() { UhMediaController.pause() }
                override fun onSkipToNext() { UhMediaController.nextTrack() }
                override fun onSkipToPrevious() { UhMediaController.previousTrack() }
                override fun onFastForward() { UhMediaController.seekRelative(10L) }
                override fun onRewind() { UhMediaController.seekRelative(-10L) }
                override fun onSeekTo(pos: Long) { UhMediaController.seekTo(pos) }
                override fun onStop() {
                    UhMediaController.stopAndDismiss()
                    stopSelf()
                }
            })
            isActive = true
        }

        try {
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        } catch (e: Exception) {
            UHLog.w("media", "Failed registering AUDIO_BECOMING_NOISY receiver: ${e.message}")
        }

        serviceScope.launch {
            UhMediaController.state.collect { snapshot ->
                val eligible = snapshot.isActive && (
                    snapshot.isPlaying ||
                        snapshot.hasUserStartedPlayback ||
                        snapshot.isNativePlayer ||
                        snapshot.isInPipMode
                    )
                if (!eligible) {
                    teardownNotificationAndStop()
                } else {
                    renderSnapshot(snapshot)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PREV -> UhMediaController.previousTrack()
            ACTION_REPLAY_10 -> UhMediaController.seekRelative(-10L)
            ACTION_PLAY_PAUSE -> UhMediaController.togglePlayPause()
            ACTION_FORWARD_10 -> UhMediaController.seekRelative(10L)
            ACTION_NEXT -> UhMediaController.nextTrack()
            ACTION_STOP -> {
                if (intent.getBooleanExtra(EXTRA_STARTED_IN_FOREGROUND, false) && !isForeground) {
                    promoteToForegroundSafely(buildNotification(UhMediaController.state.value))
                }
                UhMediaController.stopAndDismiss()
                teardownNotificationAndStop()
                return START_NOT_STICKY
            }
        }

        val snap = UhMediaController.state.value
        // Satisfy Android's foreground service contract using the freshly updated snapshot.
        if (intent?.getBooleanExtra(EXTRA_STARTED_IN_FOREGROUND, false) == true && !isForeground) {
            promoteToForegroundSafely(buildNotification(snap))
        }

        if (snap.isActive) {
            renderSnapshot(snap)
        } else {
            teardownNotificationAndStop()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val snap = UhMediaController.state.value
        if (!snap.isPlaying && !snap.isInPipMode) {
            teardownNotificationAndStop()
        }
    }

    override fun onDestroy() {
        isRunning = false
        serviceScope.cancel()
        abandonWebAudioFocus()
        if (noisyReceiverRegistered) {
            try { unregisterReceiver(becomingNoisyReceiver) } catch (_: Exception) {}
            noisyReceiverRegistered = false
        }
        try {
            mediaSession.isActive = false
            mediaSession.release()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun syncWebAudioFocus(snapshot: UhMediaSnapshot) {
        if (snapshot.isActive && snapshot.isPlaying && !snapshot.isNativePlayer) {
            requestWebAudioFocus()
        } else {
            abandonWebAudioFocus()
        }
    }

    private fun requestWebAudioFocus() {
        if (hasWebAudioFocus) return
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
            .also { audioFocusRequest = it }
        runCatching {
            val res = am.requestAudioFocus(req)
            hasWebAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    private fun abandonWebAudioFocus() {
        val req = audioFocusRequest ?: return
        if (!hasWebAudioFocus) return
        hasWebAudioFocus = false
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    private var lastPlaybackStateCode: Int = PlaybackStateCompat.STATE_NONE
    private var lastPausedAtMs: Long = 0L

    private fun renderSnapshot(snapshot: UhMediaSnapshot) {
        syncWebAudioFocus(snapshot)
        updateMediaSession(snapshot)
        val nowMs = System.currentTimeMillis()
        if (snapshot.isPlaying || snapshot.isBuffering || snapshot.isInPipMode) {
            lastPausedAtMs = 0L
        } else if (lastPausedAtMs == 0L) {
            lastPausedAtMs = nowMs
        }
        val bgPlayEnabled = app.harvester.companion.SettingsPrefs.getBool(
            this,
            app.harvester.companion.SettingsPrefs.K_BACKGROUND_PLAY,
            true,
        )
        val inShortPauseGrace = snapshot.hasUserStartedPlayback &&
            snapshot.errorMessage.isBlank() &&
            lastPausedAtMs > 0L &&
            (nowMs - lastPausedAtMs) < 25_000L
        val keepForeground = snapshot.isPlaying ||
            snapshot.isBuffering ||
            snapshot.isInPipMode ||
            (bgPlayEnabled && inShortPauseGrace)
        val artHash = if (!snapshot.isPrivate && snapshot.artworkBitmap != null) System.identityHashCode(snapshot.artworkBitmap) else 0
        val notifKey = "${snapshot.title}|${snapshot.artist}|${snapshot.isPlaying}|${snapshot.isBuffering}|${snapshot.errorMessage}|${snapshot.isInPipMode}|${snapshot.isPrivate}|${snapshot.isNativePlayer}|$artHash"
        val fgMismatch = (keepForeground && !isForeground) || (!keepForeground && isForeground)
        if (notifKey == lastNotificationKey && !fgMismatch) {
            return
        }
        lastNotificationKey = notifKey

        val notification = buildNotification(snapshot)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        try {
            if (keepForeground) {
                if (!isForeground) {
                    promoteToForegroundSafely(notification)
                } else {
                    nm.notify(NOTIFICATION_ID, notification)
                }
            } else {
                if (isForeground) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                    isForeground = false
                }
                nm.notify(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            UHLog.w("media", "Failed updating media notification: ${e.message}")
        }
    }

    private fun promoteToForegroundSafely(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForeground = true
        } catch (e: Exception) {
            UHLog.w("media", "Failed promoting media service to foreground: ${e.message}")
        }
    }

    private fun teardownNotificationAndStop() {
        abandonWebAudioFocus()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        lastMetadataKey = ""
        lastNotificationKey = ""
        lastStatePlaying = null
        lastPlaybackStateCode = PlaybackStateCompat.STATE_NONE
        lastPausedAtMs = 0L
        try {
            if (isForeground) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                isForeground = false
            }
            nm?.cancel(NOTIFICATION_ID)
        } catch (_: Exception) {}
        stopSelf()
    }

    private fun updateMediaSession(snapshot: UhMediaSnapshot) {
        val title = snapshot.title.ifBlank { "Playing Media" }
        val artist = snapshot.artist.ifBlank { "UH Browser" }
        val art = snapshot.artworkBitmap
        val artHash = if (!snapshot.isPrivate && art != null && !art.isRecycled) System.identityHashCode(art) else 0
        val metaKey = "$title|$artist|${snapshot.durationMs}|${snapshot.isPrivate}|$artHash"
        if (metaKey != lastMetadataKey) {
            lastMetadataKey = metaKey
            val metadataBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artist)

            if (snapshot.durationMs > 0L) {
                metadataBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, snapshot.durationMs)
            }
            if (!snapshot.isPrivate && art != null && !art.isRecycled) {
                metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
                metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art)
            }
            mediaSession.setMetadata(metadataBuilder.build())
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        val safePos = snapshot.positionMs.coerceAtLeast(0L)
        val safeRate = if (snapshot.isPlaying) snapshot.playbackRate.coerceIn(0.25f, 4.0f) else 0f
        val nextStateCode = when {
            snapshot.errorMessage.isNotBlank() -> PlaybackStateCompat.STATE_ERROR
            snapshot.isBuffering -> PlaybackStateCompat.STATE_BUFFERING
            snapshot.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        val stateCodeChanged = nextStateCode != lastPlaybackStateCode
        if (!stateCodeChanged && !UhMediaTimingPolicy.shouldPushPlaybackState(
                prevIsPlaying = lastStatePlaying,
                prevPosMs = lastStatePosMs,
                prevRate = lastStateRate,
                prevPushedElapsedMs = lastStateElapsedMs,
                nextIsPlaying = snapshot.isPlaying,
                nextPosMs = safePos,
                nextRate = safeRate,
                nowElapsedMs = nowElapsed,
            )
        ) {
            return
        }

        lastPlaybackStateCode = nextStateCode
        lastStatePlaying = snapshot.isPlaying
        lastStatePosMs = safePos
        lastStateRate = safeRate
        lastStateElapsedMs = nowElapsed

        val supportedActions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_REWIND or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_STOP

        val playbackStateBuilder = PlaybackStateCompat.Builder()
            .setActions(supportedActions)
            .setState(nextStateCode, safePos, safeRate, nowElapsed)
        if (snapshot.errorMessage.isNotBlank()) {
            playbackStateBuilder.setErrorMessage(PlaybackStateCompat.ERROR_CODE_UNKNOWN_ERROR, snapshot.errorMessage)
        }
        mediaSession.setPlaybackState(playbackStateBuilder.build())
    }

    private fun buildNotification(snapshot: UhMediaSnapshot): Notification {
        val openIntent = if (snapshot.isNativePlayer) {
            Intent(this, UhVideoPlayerActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            }
        } else {
            Intent(this, HomeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                if (snapshot.tabId.isNotBlank()) {
                    putExtra(HomeActivity.EXTRA_SELECT_TAB_ID, snapshot.tabId)
                }
            }
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            if (snapshot.isNativePlayer) 109 else 100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val deletePendingIntent = serviceActionIntent(ACTION_STOP, 106)

        val prevAction = UhSystemIconHelper.notificationAction(
            this,
            UhIconId.UH_IC_MEDIA_PREV_24,
            "Previous",
            serviceActionIntent(ACTION_PREV, 101),
        )
        val replay10Action = UhSystemIconHelper.notificationAction(
            this,
            UhIconId.UH_IC_MEDIA_REPLAY10_24,
            "Rewind 10 seconds",
            serviceActionIntent(ACTION_REPLAY_10, 102),
        )
        val playPauseAction = UhSystemIconHelper.notificationAction(
            this,
            if (snapshot.isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24,
            if (snapshot.isPlaying) "Pause" else "Play",
            serviceActionIntent(ACTION_PLAY_PAUSE, 103),
        )
        val forward10Action = UhSystemIconHelper.notificationAction(
            this,
            UhIconId.UH_IC_MEDIA_FORWARD10_24,
            "Forward 10 seconds",
            serviceActionIntent(ACTION_FORWARD_10, 104),
        )
        val nextAction = UhSystemIconHelper.notificationAction(
            this,
            UhIconId.UH_IC_MEDIA_NEXT_24,
            "Next",
            serviceActionIntent(ACTION_NEXT, 105),
        )

        val statusLine = when {
            snapshot.errorMessage.isNotBlank() -> snapshot.errorMessage
            snapshot.isBuffering -> "Buffering…"
            else -> snapshot.artist.ifBlank { "UH Browser" }
        }
        val keepOngoing = snapshot.isPlaying || snapshot.isBuffering || snapshot.isInPipMode
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(
                UhSystemIconHelper.notificationSmallIconRes(
                    if (snapshot.isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24,
                )
            )
            .setContentTitle(snapshot.title.ifBlank { "Playing Media" })
            .setContentText(statusLine)
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .setVisibility(
                if (snapshot.isPrivate) NotificationCompat.VISIBILITY_PRIVATE
                else NotificationCompat.VISIBILITY_PUBLIC
            )
            .setOngoing(keepOngoing)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(prevAction)
            .addAction(replay10Action)
            .addAction(playPauseAction)
            .addAction(forward10Action)
            .addAction(nextAction)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(1, 2, 3)
            )

        val art = snapshot.artworkBitmap
        if (!snapshot.isPrivate && art != null && !art.isRecycled) {
            builder.setLargeIcon(art)
        }

        return builder.build()
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, UhMediaSessionService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Media Playback",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Playback controls for audio and video playing in UH Browser"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(ch)
        }
    }
}
