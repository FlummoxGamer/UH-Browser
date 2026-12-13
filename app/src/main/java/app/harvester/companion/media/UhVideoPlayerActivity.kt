package app.harvester.companion.media

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.UhSystemIconHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

// --- Section: NativeVideoPlayerActivity ---

@androidx.annotation.OptIn(UnstableApi::class)
class UhVideoPlayerActivity : AppCompatActivity(), UhNativePlayerBridge {

    private var exoPlayer: ExoPlayer? = null
    private val audioBoost = UhAudioBoostController()
    private var monitorJob: Job? = null
    private var manualOrientationLocked = false
    private var pipReceiverRegistered = false
    private var lastVideoSourceRect: Rect? = null

    private var currentStreamUrl = ""
    private var currentTitle = "UH Player"
    private var syncBackOnClose = false
    private var isPrivateSession = false
    private var pendingAutoEnterPip = false

    private val inPipModeState = mutableStateOf(false)
    private val videoWidthState = mutableIntStateOf(16)
    private val videoHeightState = mutableIntStateOf(9)
    private val isPlayingState = mutableStateOf(true)
    private val isBufferingState = mutableStateOf(true)
    private val errorMessageState = mutableStateOf<String?>(null)
    private val durationMsState = mutableLongStateOf(0L)
    private val positionMsState = mutableLongStateOf(0L)
    private val playbackSpeedState = mutableFloatStateOf(1f)
    private val isMutedState = mutableStateOf(false)
    private val aspectModeState = mutableStateOf("fit")
    private val zoomScaleState = mutableFloatStateOf(1f)
    private val qualitiesState = mutableStateOf<List<NativeQualityChoice>>(emptyList())
    private val isAutoQualityState = mutableStateOf(true)
    private val audioChoicesState = mutableStateOf<List<NativeTrackChoice>>(emptyList())
    private val subtitleChoicesState = mutableStateOf<List<NativeTrackChoice>>(emptyList())
    private val embeddedCueTextState = mutableStateOf("")
    private val localSubCuesState = mutableStateOf<List<SubtitleCueItem>>(emptyList())
    private val activeSubtitleTextState = mutableStateOf("")
    private val subtitleConfigState = mutableStateOf(PlayerSubtitleConfig())
    private val audioBoostPercentState = mutableIntStateOf(100)
    private val sleepTimerState = mutableStateOf(SleepTimerOption.OFF)
    private val sleepRemainingSecState = mutableLongStateOf(0L)
    private val abLoopState = mutableStateOf(AbLoopState())
    private val customConfigState = mutableStateOf(PlayerUiCustomConfig())

    private val localSubtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadLocalSubtitleUri(uri)
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val player = exoPlayer ?: return
            when (intent?.action) {
                ACTION_PIP_TOGGLE -> if (player.isPlaying) player.pause() else player.play()
                ACTION_PIP_REPLAY -> seekRelativeMs(-10_000L)
                ACTION_PIP_FORWARD -> seekRelativeMs(10_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        applyImmersiveFullscreen()
        if (SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_KEEP_AWAKE, true)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        customConfigState.value = UhPlayerCustomStore.load(this)
        aspectModeState.value = SettingsPrefs.getString(this, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, "fit")
        subtitleConfigState.value = PlayerSubtitleConfig(
            fontScalePercent = SettingsPrefs.getInt(this, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, 100).coerceIn(70, 180),
            bgStyle = SettingsPrefs.getString(this, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, "pill"),
        )

        currentStreamUrl = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
        currentTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().trim().ifBlank { "UH Player" }
        val headersJson = intent.getStringExtra(EXTRA_HEADERS_JSON).orEmpty()
        val subtitleUrls = intent.getStringArrayListExtra(EXTRA_SUBTITLE_URLS).orEmpty()
        val requestedStartPosMs = intent.getLongExtra(EXTRA_START_POS_MS, 0L).coerceAtLeast(0L)
        syncBackOnClose = intent.getBooleanExtra(EXTRA_SYNC_BACK_ON_CLOSE, false)
        isPrivateSession = intent.getBooleanExtra(EXTRA_IS_PRIVATE, false)
        pendingAutoEnterPip = intent.getBooleanExtra(EXTRA_AUTO_ENTER_PIP, false)

        if (currentStreamUrl.isBlank()) {
            Toast.makeText(this, "No playable stream URL", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val initialPosMs = if (requestedStartPosMs > 0L) {
            requestedStartPosMs
        } else if (!isPrivateSession) {
            UhPlaybackResumeStore.loadPosition(this, currentStreamUrl)
        } else 0L

        registerPipReceiver()
        UhMediaController.attachNativePlayer(this, this)

        val player = buildPlayer(currentStreamUrl, headersJson, subtitleUrls, initialPosMs)
        exoPlayer = player
        startPlaybackMonitor()

        val seekStepSec = SettingsPrefs.getInt(this, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, 10).coerceIn(5, 30)
        val holdBoostSpeed = SettingsPrefs.getString(this, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, "2.0")
            .toFloatOrNull()?.coerceIn(1.25f, 3.0f) ?: 2.0f
        val boostEnabled = SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED, true)

        setContent {
            UHTheme {
                NativePlayerScreen(
                    player = player,
                    title = currentTitle,
                    streamUrl = currentStreamUrl,
                    inPip = inPipModeState.value,
                    isPlaying = isPlayingState.value,
                    isBuffering = isBufferingState.value,
                    errorMessage = errorMessageState.value,
                    durationMs = durationMsState.longValue,
                    positionMs = positionMsState.longValue,
                    videoWidth = videoWidthState.intValue,
                    videoHeight = videoHeightState.intValue,
                    playbackSpeed = playbackSpeedState.floatValue,
                    isMuted = isMutedState.value,
                    aspectMode = aspectModeState.value,
                    zoomScale = zoomScaleState.floatValue,
                    qualities = qualitiesState.value,
                    isAutoQuality = isAutoQualityState.value,
                    audioTracks = audioChoicesState.value,
                    subtitleTracks = subtitleChoicesState.value,
                    activeSubtitleText = activeSubtitleTextState.value,
                    subtitleConfig = subtitleConfigState.value,
                    audioBoostEnabled = boostEnabled,
                    audioBoostPercent = audioBoostPercentState.intValue,
                    sleepTimer = sleepTimerState.value,
                    sleepRemainingSec = sleepRemainingSecState.longValue,
                    abLoop = abLoopState.value,
                    customConfig = customConfigState.value,
                    seekStepSec = seekStepSec,
                    holdBoostSpeed = holdBoostSpeed,
                    onBack = { finish() },
                    onTogglePlay = { if (player.isPlaying) player.pause() else player.play() },
                    onSeekTo = { ms -> seekAbsoluteMs(ms) },
                    onSeekRelative = { deltaMs -> seekRelativeMs(deltaMs) },
                    onSetSpeed = { speed -> applySpeed(player, speed) },
                    onCycleAspect = {
                        val next = when (aspectModeState.value) {
                            "fit" -> "fill"
                            "fill" -> "stretch"
                            else -> "fit"
                        }
                        applyAspectMode(player, next)
                    },
                    onSetZoomScale = { zoomScaleState.floatValue = it.coerceIn(1.0f, 3.0f) },
                    onToggleMute = { applyMuteToggle(player) },
                    onToggleRotate = { toggleOrientation() },
                    onEnterPip = { enterNativePip() },
                    onShare = { shareStreamUrl() },
                    onSelectQuality = { choice -> applyQualitySelection(player, choice) },
                    onSelectTrack = { isSub, choice -> applyTrackSelection(player, isSub, choice) },
                    onLoadLocalSubtitle = {
                        runCatching { localSubtitlePicker.launch(arrayOf("*/*")) }
                    },
                    onClearLocalSubtitle = {
                        localSubCuesState.value = emptyList()
                        subtitleConfigState.value = subtitleConfigState.value.copy(localLabel = "")
                        refreshDisplayedSubtitle(player.currentPosition.coerceAtLeast(0L))
                    },
                    onUpdateSubtitleConfig = { cfg ->
                        subtitleConfigState.value = cfg
                        SettingsPrefs.setInt(this, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, cfg.fontScalePercent)
                        SettingsPrefs.setString(this, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, cfg.bgStyle)
                        refreshDisplayedSubtitle(player.currentPosition.coerceAtLeast(0L))
                    },
                    onSetAudioBoostPercent = { pct ->
                        audioBoostPercentState.intValue = pct.coerceIn(100, 200)
                        audioBoost.applyPercent(pct)
                    },
                    onSelectSleepTimer = { opt ->
                        sleepTimerState.value = opt
                        sleepRemainingSecState.longValue = if (opt.minutes > 0) opt.minutes * 60L else 0L
                    },
                    onSetAbPointA = { pos ->
                        val cur = abLoopState.value
                        val b = cur.pointBMs?.takeIf { it > pos + 500L }
                        abLoopState.value = AbLoopState(pointAMs = pos, pointBMs = b)
                    },
                    onSetAbPointB = { pos ->
                        val cur = abLoopState.value
                        val a = cur.pointAMs ?: 0L
                        if (pos > a + 500L) {
                            abLoopState.value = AbLoopState(pointAMs = a, pointBMs = pos)
                        }
                    },
                    onClearAbLoop = { abLoopState.value = AbLoopState() },
                    onSaveCustomConfig = { updated ->
                        customConfigState.value = updated
                        UhPlayerCustomStore.save(this, updated)
                    },
                    onAdjustBrightness = { delta -> adjustWindowBrightness(delta) },
                    onAdjustVolume = { delta -> adjustSystemVolume(delta) },
                    onVideoRectChanged = { rect ->
                        lastVideoSourceRect = rect
                        updatePipParamsIfSupported()
                    },
                )
            }
        }
    }

    // --- Section: PlayerSetupAndTracks ---

    private fun buildPlayer(
        url: String,
        headersJson: String,
        subtitleUrls: List<String>,
        initialPosMs: Long,
    ): ExoPlayer {
        val headers = LinkedHashMap<String, String>()
        if (headersJson.isNotBlank()) {
            runCatching {
                val obj = JSONObject(headersJson)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "").trim()
                    if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                }
            }
        }
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
            ?: UhHttpClient.DEFAULT_USER_AGENT
        val dsFactory = OkHttpDataSource.Factory(UhHttpClient.client)
            .setUserAgent(ua)
            .setDefaultRequestProperties(headers)
        val mediaSourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(dsFactory)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(url))
        val lower = url.lowercase()
        when {
            lower.contains(".m3u8") -> itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            lower.contains(".mpd") -> itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        if (subtitleUrls.isNotEmpty()) {
            val subConfigs = subtitleUrls.distinct().take(12).mapIndexed { idx, subUrl ->
                val subLower = subUrl.lowercase()
                val mime = when {
                    subLower.contains(".srt") -> MimeTypes.APPLICATION_SUBRIP
                    subLower.contains(".ttml") || subLower.contains(".xml") -> MimeTypes.APPLICATION_TTML
                    subLower.contains(".ass") || subLower.contains(".ssa") -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.TEXT_VTT
                }
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                    .setMimeType(mime)
                    .setLabel("Subtitle ${idx + 1}")
                    .setSelectionFlags(if (idx == 0) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
            itemBuilder.setSubtitleConfigurations(subConfigs)
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayingState.value = isPlaying
                pushNotificationSnapshot(player)
                updatePipParamsIfSupported()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBufferingState.value = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    errorMessageState.value = null
                    durationMsState.longValue = player.duration.coerceAtLeast(0L)
                    audioBoost.attach(player.audioSessionId)
                    pushNotificationSnapshot(player)
                    if (pendingAutoEnterPip) {
                        pendingAutoEnterPip = false
                        enterNativePip()
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    if (sleepTimerState.value == SleepTimerOption.END_OF_VIDEO) {
                        sleepTimerState.value = SleepTimerOption.OFF
                        player.pause()
                    }
                    pushNotificationSnapshot(player)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                audioBoost.attach(audioSessionId)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidthState.intValue = videoSize.width
                    videoHeightState.intValue = videoSize.height
                    updatePipParamsIfSupported()
                    if (!manualOrientationLocked && !inPipModeState.value &&
                        SettingsPrefs.getBool(this@UhVideoPlayerActivity, SettingsPrefs.K_VIDEO_AUTO_ROTATE, true)
                    ) {
                        requestedOrientation = if (videoSize.width > videoSize.height) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        }
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                val extracted = UhPlayerTrackHelper.extract(tracks, isAutoQualityState.value)
                qualitiesState.value = extracted.qualities
                audioChoicesState.value = extracted.audioTracks
                subtitleChoicesState.value = extracted.subtitleTracks
            }

            override fun onCues(cueGroup: CueGroup) {
                val joined = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                embeddedCueTextState.value = joined
                if (localSubCuesState.value.isEmpty()) {
                    activeSubtitleTextState.value = joined
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBufferingState.value = false
                errorMessageState.value = error.localizedMessage ?: "Unable to play this stream"
            }
        })

        player.setMediaItem(itemBuilder.build())
        if (initialPosMs > 0L) {
            player.seekTo(initialPosMs)
            positionMsState.longValue = initialPosMs
        }
        player.playWhenReady = true
        player.prepare()
        return player
    }

    private fun startPlaybackMonitor() {
        monitorJob?.cancel()
        monitorJob = lifecycleScope.launch {
            var tickCount = 0
            while (isActive) {
                val p = exoPlayer
                if (p != null) {
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    positionMsState.longValue = pos
                    refreshDisplayedSubtitle(pos)

                    val loop = abLoopState.value
                    val loopTarget = UhPlayerMathHelper.computeAbLoopSeekTarget(pos, loop.pointAMs, loop.pointBMs)
                    if (loopTarget != null) {
                        p.seekTo(loopTarget)
                        positionMsState.longValue = loopTarget
                    }

                    if (tickCount % 4 == 0) {
                        if (sleepTimerState.value.minutes > 0 && p.isPlaying) {
                            val nextSec = (sleepRemainingSecState.longValue - 1L).coerceAtLeast(0L)
                            sleepRemainingSecState.longValue = nextSec
                            if (nextSec == 0L) {
                                sleepTimerState.value = SleepTimerOption.OFF
                                p.pause()
                                Toast.makeText(this@UhVideoPlayerActivity, "Sleep timer paused playback", Toast.LENGTH_SHORT).show()
                            }
                        }
                        if (tickCount % 8 == 0) {
                            pushNotificationSnapshot(p)
                        }
                    }
                }
                tickCount++
                delay(250L)
            }
        }
    }

    private fun refreshDisplayedSubtitle(positionMs: Long) {
        val localCues = localSubCuesState.value
        activeSubtitleTextState.value = if (localCues.isNotEmpty()) {
            UhSubtitleParser.findActiveCueText(localCues, positionMs, subtitleConfigState.value.offsetMs)
        } else {
            embeddedCueTextState.value
        }
    }

    private fun loadLocalSubtitleUri(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: uri.lastPathSegment ?: "Local subtitles"
                    val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    val cues = UhSubtitleParser.parseSrtOrVtt(raw)
                    name to cues
                }.getOrNull()
            }
            if (result != null && result.second.isNotEmpty()) {
                localSubCuesState.value = result.second
                subtitleConfigState.value = subtitleConfigState.value.copy(localLabel = result.first)
                exoPlayer?.let { p ->
                    applyTrackSelection(p, isSubtitle = true, choice = null)
                    refreshDisplayedSubtitle(p.currentPosition.coerceAtLeast(0L))
                }
                Toast.makeText(this@UhVideoPlayerActivity, "Loaded ${result.second.size} subtitle cues", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@UhVideoPlayerActivity, "Could not parse subtitle file (use .srt or .vtt)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyQualitySelection(player: ExoPlayer, choice: NativeQualityChoice?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (choice == null) {
            isAutoQualityState.value = true
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return
            isAutoQualityState.value = false
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun applyTrackSelection(player: ExoPlayer, isSubtitle: Boolean, choice: NativeTrackChoice?) {
        val trackType = if (isSubtitle) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
        val builder = player.trackSelectionParameters.buildUpon()
        if (choice == null) {
            builder.setTrackTypeDisabled(trackType, true)
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return
            builder.setTrackTypeDisabled(trackType, false)
            builder.clearOverridesOfType(trackType)
            builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun applySpeed(player: ExoPlayer, speed: Float) {
        val safe = speed.coerceIn(0.5f, 3.0f)
        player.playbackParameters = PlaybackParameters(safe)
        playbackSpeedState.floatValue = safe
        pushNotificationSnapshot(player)
    }

    private fun applyMuteToggle(player: ExoPlayer) {
        val mute = !isMutedState.value
        player.volume = if (mute) 0f else 1f
        isMutedState.value = mute
        pushNotificationSnapshot(player)
    }

    private fun applyAspectMode(player: ExoPlayer, mode: String) {
        val normalized = when (mode.trim().lowercase()) {
            "fill", "cover" -> "fill"
            "stretch" -> "stretch"
            else -> "fit"
        }
        aspectModeState.value = normalized
        pushNotificationSnapshot(player)
    }

    private fun seekAbsoluteMs(ms: Long) {
        val p = exoPlayer ?: return
        val safe = ms.coerceAtLeast(0L)
        p.seekTo(safe)
        positionMsState.longValue = safe
        pushNotificationSnapshot(p)
    }

    private fun seekRelativeMs(deltaMs: Long) {
        val p = exoPlayer ?: return
        val dur = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val next = (p.currentPosition + deltaMs).coerceIn(0L, dur)
        p.seekTo(next)
        positionMsState.longValue = next
        pushNotificationSnapshot(p)
    }

    // --- Section: NativeNotificationBridge ---

    private fun pushNotificationSnapshot(player: ExoPlayer) {
        UhMediaController.updateNativePlayerState(
            title = currentTitle,
            streamUrl = currentStreamUrl,
            isPlaying = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.coerceAtLeast(0L),
            playbackRate = playbackSpeedState.floatValue,
            videoWidth = videoWidthState.intValue,
            videoHeight = videoHeightState.intValue,
            isPrivate = isPrivateSession,
            isMuted = isMutedState.value,
            aspectMode = aspectModeState.value,
        )
    }

    override fun onNotificationPlay() {
        runOnUiThread { exoPlayer?.play() }
    }

    override fun onNotificationPause() {
        runOnUiThread { exoPlayer?.pause() }
    }

    override fun onNotificationSeekTo(positionMs: Long) {
        runOnUiThread { seekAbsoluteMs(positionMs) }
    }

    override fun onNotificationSeekRelative(deltaSec: Long) {
        runOnUiThread { seekRelativeMs(deltaSec * 1000L) }
    }

    override fun onNotificationStop() {
        runOnUiThread { finish() }
    }

    override fun onNotificationToggleMute() {
        runOnUiThread { exoPlayer?.let { applyMuteToggle(it) } }
    }

    override fun onNotificationSetRate(rate: Float) {
        runOnUiThread { exoPlayer?.let { applySpeed(it, rate) } }
    }

    override fun onNotificationSetAspect(mode: String) {
        runOnUiThread { exoPlayer?.let { applyAspectMode(it, mode) } }
    }

    // --- Section: NativePipAndWindowLifecycle ---

    private fun registerPipReceiver() {
        if (pipReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_TOGGLE)
            addAction(ACTION_PIP_REPLAY)
            addAction(ACTION_PIP_FORWARD)
        }
        ContextCompat.registerReceiver(this, pipActionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        pipReceiverRegistered = true
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val w = videoWidthState.intValue.coerceAtLeast(16)
        val h = videoHeightState.intValue.coerceAtLeast(9)
        val clamped = (w.toFloat() / h.toFloat()).coerceIn(0.45f, 2.35f)
        val ratio = Rational((clamped * 1000f).roundToInt(), 1000)

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val replayPi = PendingIntent.getBroadcast(this, 71, Intent(ACTION_PIP_REPLAY).setPackage(packageName), flags)
        val togglePi = PendingIntent.getBroadcast(this, 72, Intent(ACTION_PIP_TOGGLE).setPackage(packageName), flags)
        val forwardPi = PendingIntent.getBroadcast(this, 73, Intent(ACTION_PIP_FORWARD).setPackage(packageName), flags)

        val playing = exoPlayer?.isPlaying == true
        val actions = listOf(
            RemoteAction(
                UhSystemIconHelper.platformIcon(this, UhIconId.UH_IC_MEDIA_REPLAY10_24),
                "Rewind 10s",
                "Rewind 10 seconds",
                replayPi,
            ),
            RemoteAction(
                UhSystemIconHelper.platformIcon(
                    this,
                    if (playing) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24,
                ),
                if (playing) "Pause" else "Play",
                if (playing) "Pause playback" else "Resume playback",
                togglePi,
            ),
            RemoteAction(
                UhSystemIconHelper.platformIcon(this, UhIconId.UH_IC_MEDIA_FORWARD10_24),
                "Forward 10s",
                "Forward 10 seconds",
                forwardPi,
            ),
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setActions(actions)
        lastVideoSourceRect?.let { rect ->
            if (rect.width() > 16 && rect.height() > 16) builder.setSourceRectHint(rect)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val allowAuto = playing && SettingsPrefs.getBool(this, SettingsPrefs.K_PIP_ENABLED, true)
            builder.setAutoEnterEnabled(allowAuto)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun updatePipParamsIfSupported() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return
        val params = buildPipParams() ?: return
        runCatching { setPictureInPictureParams(params) }
    }

    private fun enterNativePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val params = buildPipParams() ?: return
        runCatching { enterPictureInPictureMode(params) }
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun toggleOrientation() {
        manualOrientationLocked = true
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (isLand) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun shareStreamUrl() {
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, currentTitle)
                putExtra(Intent.EXTRA_TEXT, currentStreamUrl)
            }, "Share Stream Link"))
        }
    }

    private fun adjustWindowBrightness(delta: Float): Int {
        val lp = window.attributes
        val current = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.5f
        val next = (current + delta).coerceIn(0.02f, 1f)
        lp.screenBrightness = next
        window.attributes = lp
        return (next * 100f).roundToInt()
    }

    private fun adjustSystemVolume(delta: Float): Int {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val next = (cur + (delta * max).roundToInt()).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
        return ((next.toFloat() / max.toFloat()) * 100f).roundToInt()
    }

    private fun persistResumeProgress() {
        val p = exoPlayer ?: return
        UhPlaybackResumeStore.savePosition(
            context = this,
            streamUrl = currentStreamUrl,
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = p.duration.coerceAtLeast(0L),
            isPrivate = isPrivateSession,
        )
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipModeState.value = isInPictureInPictureMode
        if (!isInPictureInPictureMode) applyImmersiveFullscreen()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            exoPlayer?.isPlaying == true &&
            SettingsPrefs.getBool(this, SettingsPrefs.K_PIP_ENABLED, true)
        ) {
            enterNativePip()
        }
    }

    override fun onResume() {
        super.onResume()
        customConfigState.value = UhPlayerCustomStore.load(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !inPipModeState.value) applyImmersiveFullscreen()
    }

    override fun onPause() {
        persistResumeProgress()
        super.onPause()
    }

    override fun onStop() {
        persistResumeProgress()
        super.onStop()
        if (!isInPictureInPictureMode && !SettingsPrefs.getBool(this, SettingsPrefs.K_BACKGROUND_PLAY, true)) {
            exoPlayer?.pause()
        }
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        val finalPos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: positionMsState.longValue
        persistResumeProgress()
        UhMediaController.detachNativePlayer(
            bridge = this,
            returnPositionMs = finalPos,
            syncBackToWeb = syncBackOnClose,
        )
        if (pipReceiverRegistered) {
            runCatching { unregisterReceiver(pipActionReceiver) }
            pipReceiverRegistered = false
        }
        audioBoost.release()
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_HEADERS_JSON = "extra_headers_json"
        private const val EXTRA_SUBTITLE_URLS = "extra_subtitle_urls"
        private const val EXTRA_START_POS_MS = "extra_start_pos_ms"
        private const val EXTRA_SYNC_BACK_ON_CLOSE = "extra_sync_back_on_close"
        private const val EXTRA_AUTO_ENTER_PIP = "extra_auto_enter_pip"
        private const val EXTRA_IS_PRIVATE = "extra_is_private"

        private const val ACTION_PIP_TOGGLE = "app.harvester.companion.action.NATIVE_PIP_TOGGLE"
        private const val ACTION_PIP_REPLAY = "app.harvester.companion.action.NATIVE_PIP_REPLAY"
        private const val ACTION_PIP_FORWARD = "app.harvester.companion.action.NATIVE_PIP_FORWARD"

        fun launch(
            context: Context,
            streamUrl: String,
            title: String = "UH Player",
            headers: Map<String, String> = emptyMap(),
            subtitleUrls: List<String> = emptyList(),
            startPositionMs: Long = 0L,
            syncBackOnClose: Boolean = false,
            autoEnterPip: Boolean = false,
            isPrivate: Boolean = false,
        ) {
            if (streamUrl.isBlank()) return
            val headersJson = if (headers.isEmpty()) "" else JSONObject().apply {
                headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
            }.toString()
            val intent = Intent(context, UhVideoPlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, streamUrl)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_HEADERS_JSON, headersJson)
                putStringArrayListExtra(EXTRA_SUBTITLE_URLS, ArrayList(subtitleUrls.take(12)))
                putExtra(EXTRA_START_POS_MS, startPositionMs.coerceAtLeast(0L))
                putExtra(EXTRA_SYNC_BACK_ON_CLOSE, syncBackOnClose)
                putExtra(EXTRA_AUTO_ENTER_PIP, autoEnterPip)
                putExtra(EXTRA_IS_PRIVATE, isPrivate)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
