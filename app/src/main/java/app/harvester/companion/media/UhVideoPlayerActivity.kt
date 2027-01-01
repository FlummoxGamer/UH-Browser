package app.harvester.companion.media

import android.app.PictureInPictureUiState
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
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.KeyEvent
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.theme.UhPlayerMonochromeTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// --- Section: NativeVideoPlayerActivity ---

@androidx.annotation.OptIn(UnstableApi::class)
class UhVideoPlayerActivity : AppCompatActivity(), UhNativePlayerBridge {

    private val playerState = mutableStateOf<ExoPlayer?>(null)
    private val pcmGainLimiter = UhPcmGainLimiterProcessor()
    private val equalizerController = UhEqualizerController()
    private val audioDelayProcessor = UhAudioDelayProcessor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val rehideSystemBarsRunnable = Runnable {
        if (!inPipModeState.value && !isFinishing && !isDestroyed) {
            applyImmersiveFullscreen()
        }
    }

    private var monitorJob: Job? = null
    private var titleJob: Job? = null
    private val manualOrientationLockedState = mutableStateOf(false)
    private var pipReceiverRegistered = false
    private var wasInPipMode = false
    private var lastVideoSourceRect: Rect? = null
    private var lastPipSignature: String = ""
    private var currentSource: ResolvedPlayerSource? = null
    private var pendingAutoEnterPip = false

    private val titleState = mutableStateOf("UH Player")
    private val sourceKeyState = mutableStateOf("")
    private val inPipModeState = mutableStateOf(false)
    private val transitioningToPipState = mutableStateOf(false)
    private val videoWidthState = mutableIntStateOf(16)
    private val videoHeightState = mutableIntStateOf(9)
    private val isPlayingState = mutableStateOf(true)
    private val isBufferingState = mutableStateOf(true)
    private val errorMessageState = mutableStateOf<String?>(null)
    private val durationMsState = mutableLongStateOf(0L)
    private val positionMsState = mutableLongStateOf(0L)
    private val playbackSpeedState = mutableFloatStateOf(1f)
    private val isMutedState = mutableStateOf(false)
    private val repeatOneState = mutableStateOf(false)
    private val playAsAudioState = mutableStateOf(false)
    private val hasVideoTrackState = mutableStateOf(true)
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
    private val audioDelayMsState = mutableLongStateOf(0L)
    private val monoDownmixState = mutableStateOf(false)
    private val dialogueBoostState = mutableStateOf(false)
    private val eqEnabledState = mutableStateOf(false)
    private val eqPresetState = mutableStateOf(EqPreset.FLAT)
    private val eqBandsState = mutableStateOf<List<EqBandUi>>(emptyList())
    private val sleepTimerState = mutableStateOf(SleepTimerOption.OFF)
    private val sleepRemainingSecState = mutableLongStateOf(0L)
    private val abLoopState = mutableStateOf(AbLoopState())
    private val customConfigState = mutableStateOf(PlayerUiCustomConfig())
    private val hardwareVolumePercentState = mutableIntStateOf(50)
    private val hardwareVolumeTickState = mutableLongStateOf(0L)
    private var preferredAudioLang: String = ""
    private var preferredSubtitleLang: String = ""

    private val localSubtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadLocalSubtitleUri(uri)
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val player = playerState.value ?: return
            when (intent?.action) {
                ACTION_PIP_TOGGLE -> if (player.isPlaying) player.pause() else player.play()
                ACTION_PIP_REPLAY -> seekRelativeMs(-10_000L)
                ACTION_PIP_FORWARD -> seekRelativeMs(10_000L)
                ACTION_PIP_MUTE -> applyMuteToggle(player)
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
        installSystemBarRehideWatcher()
        if (SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_KEEP_AWAKE, true)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        SettingsPrefs.runDefaultsMigrationIfNeeded(this)
        customConfigState.value = UhPlayerCustomStore.load(this)
        val savedPlayerPrefs = UhNativePlayerPrefs.load(this)
        aspectModeState.value = savedPlayerPrefs.aspectMode
        playbackSpeedState.floatValue = savedPlayerPrefs.playbackSpeed
        repeatOneState.value = savedPlayerPrefs.repeatOne
        isMutedState.value = savedPlayerPrefs.isMuted
        audioBoostPercentState.intValue = savedPlayerPrefs.audioBoostPercent
        audioDelayMsState.longValue = savedPlayerPrefs.audioDelayMs
        monoDownmixState.value = savedPlayerPrefs.monoDownmix
        dialogueBoostState.value = savedPlayerPrefs.dialogueBoost
        eqEnabledState.value = savedPlayerPrefs.eqEnabled
        eqPresetState.value = EqPreset.entries.firstOrNull {
            it.label.equals(savedPlayerPrefs.eqPreset, ignoreCase = true)
        } ?: EqPreset.FLAT
        preferredAudioLang = savedPlayerPrefs.preferredAudioLang
        preferredSubtitleLang = savedPlayerPrefs.preferredSubtitleLang
        subtitleConfigState.value = PlayerSubtitleConfig(
            fontScalePercent = SettingsPrefs.getInt(this, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, 125).coerceIn(60, 200),
            bgStyle = SettingsPrefs.getString(this, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, "shadow"),
            textColor = savedPlayerPrefs.subtitleTextColor,
            bottomOffsetPercent = savedPlayerPrefs.subtitleBottomOffsetPct,
            offsetMs = savedPlayerPrefs.subtitleOffsetMs,
        )
        pcmGainLimiter.setBoostPercent(savedPlayerPrefs.audioBoostPercent)
        pcmGainLimiter.setMonoDownmix(savedPlayerPrefs.monoDownmix)
        pcmGainLimiter.setDialogueBoost(savedPlayerPrefs.dialogueBoost)
        audioDelayProcessor.setDelayMs(savedPlayerPrefs.audioDelayMs)
        eqBandsState.value = equalizerController.restoreState(
            isEnabled = savedPlayerPrefs.eqEnabled,
            preset = eqPresetState.value,
            bandsMb = savedPlayerPrefs.eqBands,
        )

        val resolved = UhVideoPlayerIntentHelper.resolveFromIntent(intent)
        if (resolved == null) {
            Toast.makeText(this, "Cannot open this video", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        registerPipReceiver()
        UhMediaController.attachNativePlayer(this, this)
        loadVideoSource(resolved)

        val seekStepSec = SettingsPrefs.getInt(this, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, 10).coerceIn(5, 30)
        val holdBoostSpeed = SettingsPrefs.getString(this, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, "2.0")
            .toFloatOrNull()?.coerceIn(1.25f, 3.0f) ?: 2.0f
        val boostEnabled = SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED, true)

        setContent {
            UhPlayerMonochromeTheme {
                val activePlayer = playerState.value ?: return@UhPlayerMonochromeTheme
                NativePlayerScreen(
                    player = activePlayer,
                    title = titleState.value,
                    streamUrl = sourceKeyState.value,
                    inPip = inPipModeState.value || transitioningToPipState.value,
                    isPlaying = isPlayingState.value,
                    isBuffering = isBufferingState.value,
                    errorMessage = errorMessageState.value,
                    durationMs = durationMsState.longValue,
                    positionMs = positionMsState.longValue,
                    videoWidth = videoWidthState.intValue,
                    videoHeight = videoHeightState.intValue,
                    playbackSpeed = playbackSpeedState.floatValue,
                    isMuted = isMutedState.value,
                    repeatOne = repeatOneState.value,
                    playAsAudio = playAsAudioState.value,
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
                    audioDelayMs = audioDelayMsState.longValue,
                    monoDownmix = monoDownmixState.value,
                    dialogueBoost = dialogueBoostState.value,
                    eqEnabled = eqEnabledState.value,
                    eqPreset = eqPresetState.value,
                    eqBands = eqBandsState.value,
                    sleepTimer = sleepTimerState.value,
                    sleepRemainingSec = sleepRemainingSecState.longValue,
                    abLoop = abLoopState.value,
                    customConfig = customConfigState.value,
                    seekStepSec = seekStepSec,
                    holdBoostSpeed = holdBoostSpeed,
                    hardwareVolumePercent = hardwareVolumePercentState.intValue,
                    hardwareVolumeTick = hardwareVolumeTickState.longValue,
                    isOrientationLocked = manualOrientationLockedState.value,
                    hasVideoTrack = hasVideoTrackState.value,
                    onBack = { finishAndRemoveTask() },
                    onRetryPlayback = {
                        currentSource?.let { loadVideoSource(it) }
                    },
                    onReturnToVideo = {
                        playAsAudioState.value = false
                        playerState.value?.let { pushNotificationSnapshot(it) }
                    },
                    onTogglePlay = { if (activePlayer.isPlaying) activePlayer.pause() else activePlayer.play() },
                    onSeekTo = { seekAbsoluteMs(it) },
                    onSeekRelative = { seekRelativeMs(it) },
                    onSetSpeed = { applySpeed(activePlayer, it) },
                    onToggleRepeatOne = { toggleRepeatOne(activePlayer) },
                    onPlayAsAudio = { enterPlayAsAudioMode(activePlayer) },
                    onSetAspectMode = { applyAspectMode(activePlayer, it) },
                    onCycleAspect = {
                        val next = when (aspectModeState.value) {
                            "fit" -> "fill"
                            "fill" -> "stretch"
                            else -> "fit"
                        }
                        applyAspectMode(activePlayer, next)
                    },
                    onSetZoomScale = { zoomScaleState.floatValue = it.coerceIn(1.0f, 3.0f) },
                    onToggleMute = { applyMuteToggle(activePlayer) },
                    onToggleRotate = { toggleOrientation() },
                    onEnterPip = { enterNativePip() },
                    onSelectQuality = { applyQualitySelection(activePlayer, it) },
                    onSelectTrack = { isSub, choice -> applyTrackSelection(activePlayer, isSub, choice) },
                    onLoadLocalSubtitle = { runCatching { localSubtitlePicker.launch(arrayOf("*/*")) } },
                    onClearLocalSubtitle = {
                        localSubCuesState.value = emptyList()
                        subtitleConfigState.value = subtitleConfigState.value.copy(localLabel = "")
                        refreshDisplayedSubtitle(activePlayer.currentPosition.coerceAtLeast(0L))
                    },
                    onUpdateSubtitleConfig = { cfg ->
                        subtitleConfigState.value = cfg
                        SettingsPrefs.setInt(this, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, cfg.fontScalePercent)
                        SettingsPrefs.setString(this, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, cfg.bgStyle)
                        persistNativePlayerPrefs()
                        refreshDisplayedSubtitle(activePlayer.currentPosition.coerceAtLeast(0L))
                    },
                    onSetAudioBoostPercent = { pct ->
                        val safe = pct.coerceIn(100, 200)
                        audioBoostPercentState.intValue = safe
                        pcmGainLimiter.setBoostPercent(safe)
                        persistNativePlayerPrefs()
                    },
                    onSetAudioDelayMs = { delayMs ->
                        val safe = delayMs.coerceIn(-2000L, 2000L)
                        audioDelayMsState.longValue = safe
                        audioDelayProcessor.setDelayMs(safe)
                        persistNativePlayerPrefs()
                    },
                    onToggleMonoDownmix = { enabled ->
                        monoDownmixState.value = enabled
                        pcmGainLimiter.setMonoDownmix(enabled)
                        persistNativePlayerPrefs()
                    },
                    onToggleDialogueBoost = { enabled ->
                        dialogueBoostState.value = enabled
                        pcmGainLimiter.setDialogueBoost(enabled)
                        persistNativePlayerPrefs()
                    },
                    onToggleEqEnabled = { enabled ->
                        eqEnabledState.value = enabled
                        eqBandsState.value = equalizerController.setEnabled(enabled)
                        persistNativePlayerPrefs()
                    },
                    onSelectEqPreset = { preset ->
                        eqPresetState.value = preset
                        eqEnabledState.value = preset != EqPreset.FLAT
                        eqBandsState.value = equalizerController.applyPreset(preset)
                        persistNativePlayerPrefs()
                    },
                    onSetEqBandLevel = { bandIdx, mb ->
                        eqPresetState.value = EqPreset.CUSTOM
                        eqEnabledState.value = true
                        eqBandsState.value = equalizerController.setBandLevel(bandIdx, mb)
                        persistNativePlayerPrefs()
                    },
                    onSelectSleepTimer = { opt ->
                        sleepTimerState.value = opt
                        sleepRemainingSecState.longValue = if (opt.minutes > 0) opt.minutes * 60L else 0L
                    },
                    onSetAbPointA = { pos ->
                        val b = abLoopState.value.pointBMs?.takeIf { it > pos + 500L }
                        abLoopState.value = AbLoopState(pointAMs = pos, pointBMs = b)
                    },
                    onSetAbPointB = { pos ->
                        val a = abLoopState.value.pointAMs ?: 0L
                        if (pos > a + 500L) abLoopState.value = AbLoopState(pointAMs = a, pointBMs = pos)
                    },
                    onClearAbLoop = { abLoopState.value = AbLoopState() },
                    onSaveCustomConfig = { updated ->
                        customConfigState.value = updated
                        UhPlayerCustomStore.save(this, updated)
                    },
                    onGetBrightnessPercent = { readCurrentBrightnessPercent() },
                    onSetBrightnessPercent = { setAbsoluteBrightnessPercent(it) },
                    onGetVolumePercent = { readUnifiedVolumePercent() },
                    onSetVolumePercent = { setUnifiedVolumePercent(it, boostEnabled) },
                    onVideoRectChanged = { rect ->
                        lastVideoSourceRect = rect
                        if (!inPipModeState.value && !transitioningToPipState.value) {
                            updatePipParamsIfSupported()
                        }
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val next = UhVideoPlayerIntentHelper.resolveFromIntent(intent) ?: return
        persistResumeProgress()
        loadVideoSource(next)
    }

    // --- Section: FastStartPlayerSetupAndTracks ---

    private fun loadVideoSource(source: ResolvedPlayerSource) {
        monitorJob?.cancel()
        titleJob?.cancel()
        equalizerController.release()
        playerState.value?.release()

        currentSource = source
        titleState.value = source.title
        sourceKeyState.value = source.sourceKey
        pendingAutoEnterPip = source.autoEnterPip
        errorMessageState.value = null
        isBufferingState.value = true
        isPlayingState.value = true
        durationMsState.longValue = 0L
        positionMsState.longValue = 0L
        playAsAudioState.value = source.isAudioOnly
        hasVideoTrackState.value = !source.isAudioOnly
        zoomScaleState.floatValue = 1f
        // Preserve all remembered player preferences (speed, mute, repeat, boost, delay, EQ, subtitle offset, aspect)
        pcmGainLimiter.setBoostPercent(audioBoostPercentState.intValue)
        pcmGainLimiter.setMonoDownmix(monoDownmixState.value)
        pcmGainLimiter.setDialogueBoost(dialogueBoostState.value)
        audioDelayProcessor.setDelayMs(audioDelayMsState.longValue)
        qualitiesState.value = emptyList()
        audioChoicesState.value = emptyList()
        subtitleChoicesState.value = emptyList()
        embeddedCueTextState.value = ""
        localSubCuesState.value = emptyList()
        activeSubtitleTextState.value = ""
        abLoopState.value = AbLoopState()
        manualOrientationLockedState.value = false
        lastPipSignature = ""

        val initialPosMs = when {
            source.startPositionMs > 0L -> source.startPositionMs
            !source.isPrivate -> UhPlaybackResumeStore.loadPosition(this, source.sourceKey)
            else -> 0L
        }
        val player = buildPlayer(source, initialPosMs)
        playerState.value = player
        startPlaybackMonitor()

        // Resolve ContentResolver display filename asynchronously after prepare() for zero startup delay
        if (!source.hasExplicitTitle && source.isLocalFile) {
            titleJob = lifecycleScope.launch(Dispatchers.IO) {
                val resolved = UhVideoPlayerIntentHelper.resolveDisplayTitleAsync(this@UhVideoPlayerActivity, source.uri)
                if (resolved.isNotBlank() && currentSource?.sourceKey == source.sourceKey) {
                    withContext(Dispatchers.Main) {
                        titleState.value = resolved
                        currentSource = currentSource?.copy(title = resolved)
                    }
                }
            }
        }
    }

    private fun buildPlayer(source: ResolvedPlayerSource, initialPosMs: Long): ExoPlayer {
        // Bypass OkHttpDataSource completely for local files (content:// / file://) for instant startup
        val dataSourceFactory = if (source.isLocalFile) {
            DefaultDataSource.Factory(this)
        } else {
            val headers = LinkedHashMap<String, String>()
            if (source.headersJson.isNotBlank()) {
                runCatching {
                    val obj = JSONObject(source.headersJson)
                    obj.keys().forEach { k ->
                        val v = obj.optString(k, "").trim()
                        if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                    }
                }
            }
            val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                ?: UhHttpClient.DEFAULT_USER_AGENT
            val httpFactory = OkHttpDataSource.Factory(UhHttpClient.client)
                .setUserAgent(ua)
                .setDefaultRequestProperties(headers)
            DefaultDataSource.Factory(this, httpFactory)
        }

        val mediaSourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ if (source.isLocalFile) 1500 else 5000,
                /* maxBufferMs = */ if (source.isLocalFile) 15000 else 35000,
                /* bufferForPlaybackMs = */ if (source.isLocalFile) 250 else 1000,
                /* bufferForPlaybackAfterRebufferMs = */ if (source.isLocalFile) 500 else 2000,
            )
            .build()

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setAudioProcessors(arrayOf(audioDelayProcessor, pcmGainLimiter))
                .build()

            override fun createRenderers(
                eventHandler: Handler,
                videoRendererEventListener: VideoRendererEventListener,
                audioRendererEventListener: AudioRendererEventListener,
                textRendererOutput: TextOutput,
                metadataRendererOutput: MetadataOutput,
            ): Array<Renderer> {
                val base = super.createRenderers(
                    eventHandler,
                    videoRendererEventListener,
                    audioRendererEventListener,
                    textRendererOutput,
                    metadataRendererOutput,
                )
                return Array(base.size) { idx ->
                    val r = base[idx]
                    if (r.trackType == C.TRACK_TYPE_TEXT) {
                        UhOffsetTextRenderer(r) { subtitleConfigState.value.offsetMs * 1000L }
                    } else {
                        r
                    }
                }
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)

        val itemBuilder = MediaItem.Builder().setUri(source.uri)
        val lower = source.sourceKey.lowercase()
        when {
            lower.contains(".m3u8") -> itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            lower.contains(".mpd") -> itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        if (source.subtitleUrls.isNotEmpty()) {
            val subConfigs = source.subtitleUrls.distinct().take(12).mapIndexed { idx, subUrl ->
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
                    attachAudioEffects(player.audioSessionId)
                    pushNotificationSnapshot(player)
                    updatePipParamsIfSupported()
                    if (pendingAutoEnterPip && currentSource?.isAudioOnly != true) {
                        pendingAutoEnterPip = false
                        enterNativePip()
                    }
                } else if (playbackState == Player.STATE_BUFFERING) {
                    pushNotificationSnapshot(player)
                } else if (playbackState == Player.STATE_ENDED) {
                    if (sleepTimerState.value == SleepTimerOption.END_OF_VIDEO) {
                        sleepTimerState.value = SleepTimerOption.OFF
                        player.pause()
                    }
                    pushNotificationSnapshot(player)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachAudioEffects(audioSessionId)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidthState.intValue = videoSize.width
                    videoHeightState.intValue = videoSize.height
                    if (!inPipModeState.value && !transitioningToPipState.value) {
                        updatePipParamsIfSupported()
                    }
                    if (!manualOrientationLockedState.value && !inPipModeState.value &&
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
                if (localSubCuesState.value.isEmpty()) activeSubtitleTextState.value = joined
            }

            override fun onPlayerError(error: PlaybackException) {
                isBufferingState.value = false
                errorMessageState.value = error.localizedMessage ?: "Unable to play this media"
                pushNotificationSnapshot(player)
            }
        })

        player.setMediaItem(itemBuilder.build())
        // Re-apply remembered playback parameters & preferred audio/subtitle languages.
        player.playbackParameters = PlaybackParameters(playbackSpeedState.floatValue.coerceIn(0.25f, 4.0f))
        player.repeatMode = if (repeatOneState.value) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.volume = if (isMutedState.value) 0f else 1f
        val trackParams = player.trackSelectionParameters.buildUpon()
        if (preferredAudioLang.isNotBlank()) {
            trackParams.setPreferredAudioLanguage(preferredAudioLang)
        }
        if (preferredSubtitleLang == "__OFF__") {
            trackParams.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else if (preferredSubtitleLang.isNotBlank()) {
            trackParams.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            trackParams.setPreferredTextLanguage(preferredSubtitleLang)
        }
        player.trackSelectionParameters = trackParams.build()

        if (initialPosMs > 0L) {
            player.seekTo(initialPosMs)
            positionMsState.longValue = initialPosMs
        }
        player.playWhenReady = true
        player.prepare()
        return player
    }

    private fun attachAudioEffects(audioSessionId: Int) {
        eqBandsState.value = equalizerController.attach(audioSessionId)
    }

    private fun startPlaybackMonitor() {
        monitorJob?.cancel()
        monitorJob = lifecycleScope.launch {
            var tickCount = 0
            while (isActive) {
                val p = playerState.value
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
                        if (tickCount % 8 == 0) pushNotificationSnapshot(p)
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
                    name to UhSubtitleParser.parseSrtOrVtt(raw)
                }.getOrNull()
            }
            if (result != null && result.second.isNotEmpty()) {
                localSubCuesState.value = result.second
                subtitleConfigState.value = subtitleConfigState.value.copy(localLabel = result.first)
                playerState.value?.let { p ->
                    applyTrackSelection(p, isSubtitle = true, choice = null)
                    refreshDisplayedSubtitle(p.currentPosition.coerceAtLeast(0L))
                }
                Toast.makeText(this@UhVideoPlayerActivity, "Loaded ${result.second.size} subtitle cues", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@UhVideoPlayerActivity, "Could not parse subtitle file (.srt or .vtt)", Toast.LENGTH_SHORT).show()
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
            if (isSubtitle) preferredSubtitleLang = "__OFF__"
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return
            builder.setTrackTypeDisabled(trackType, false)
            builder.clearOverridesOfType(trackType)
            builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
            if (isSubtitle) {
                preferredSubtitleLang = choice.language.ifBlank { "" }
            } else if (choice.language.isNotBlank()) {
                preferredAudioLang = choice.language
            }
        }
        player.trackSelectionParameters = builder.build()
        persistNativePlayerPrefs()
    }

    private fun applySpeed(player: ExoPlayer, speed: Float) {
        val safe = speed.coerceIn(0.25f, 4.0f)
        player.playbackParameters = PlaybackParameters(safe)
        playbackSpeedState.floatValue = safe
        persistNativePlayerPrefs()
        pushNotificationSnapshot(player)
    }

    private fun toggleRepeatOne(player: ExoPlayer) {
        val next = !repeatOneState.value
        repeatOneState.value = next
        player.repeatMode = if (next) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        persistNativePlayerPrefs()
    }

    private fun enterPlayAsAudioMode(player: ExoPlayer) {
        playAsAudioState.value = true
        if (!player.isPlaying) player.play()
        pushNotificationSnapshot(player)
        Toast.makeText(this, "Playing in background audio mode", Toast.LENGTH_SHORT).show()
        moveTaskToBack(true)
    }

    private fun applyMuteToggle(player: ExoPlayer) {
        val mute = !isMutedState.value
        player.volume = if (mute) 0f else 1f
        isMutedState.value = mute
        persistNativePlayerPrefs()
        pushNotificationSnapshot(player)
        updatePipParamsIfSupported()
    }

    private fun applyAspectMode(player: ExoPlayer, mode: String) {
        val safe = UhNativePlayerPrefs.normalizeAspect(mode)
        aspectModeState.value = safe
        SettingsPrefs.setString(this, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, safe)
        persistNativePlayerPrefs()
        pushNotificationSnapshot(player)
    }

    private fun persistNativePlayerPrefs() {
        val bands = eqBandsState.value.take(5).map { it.levelMb }
        UhNativePlayerPrefs.save(
            context = this,
            prefs = NativePlayerSavedPrefs(
                aspectMode = aspectModeState.value,
                playbackSpeed = playbackSpeedState.floatValue,
                repeatOne = repeatOneState.value,
                isMuted = isMutedState.value,
                audioBoostPercent = audioBoostPercentState.intValue,
                audioDelayMs = audioDelayMsState.longValue,
                monoDownmix = monoDownmixState.value,
                dialogueBoost = dialogueBoostState.value,
                eqEnabled = eqEnabledState.value,
                eqPreset = eqPresetState.value.label,
                eqBands = if (bands.size == 5) bands else listOf(0, 0, 0, 0, 0),
                subtitleOffsetMs = subtitleConfigState.value.offsetMs,
                subtitleTextColor = subtitleConfigState.value.textColor,
                subtitleBottomOffsetPct = subtitleConfigState.value.bottomOffsetPercent,
                preferredAudioLang = preferredAudioLang,
                preferredSubtitleLang = preferredSubtitleLang,
            ),
        )
    }

    private fun seekAbsoluteMs(ms: Long) {
        val p = playerState.value ?: return
        val dur = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val safe = ms.coerceIn(0L, dur)
        p.seekTo(safe)
        positionMsState.longValue = safe
        pushNotificationSnapshot(p)
    }

    private fun seekRelativeMs(deltaMs: Long) {
        val p = playerState.value ?: return
        val dur = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val next = (p.currentPosition + deltaMs).coerceIn(0L, dur)
        p.seekTo(next)
        positionMsState.longValue = next
        pushNotificationSnapshot(p)
    }

    // --- Section: NativeNotificationBridge ---

    private fun pushNotificationSnapshot(player: ExoPlayer) {
        val src = currentSource ?: return
        UhMediaController.updateNativePlayerState(
            title = titleState.value.ifBlank { src.title },
            streamUrl = src.sourceKey,
            isPlaying = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.coerceAtLeast(0L),
            playbackRate = playbackSpeedState.floatValue,
            videoWidth = videoWidthState.intValue,
            videoHeight = videoHeightState.intValue,
            isPrivate = src.isPrivate,
            isMuted = isMutedState.value,
            aspectMode = aspectModeState.value,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            errorMessage = errorMessageState.value.orEmpty(),
            hasVideo = !src.isAudioOnly,
        )
    }

    override fun onNotificationPlay() { runOnUiThread { playerState.value?.play() } }
    override fun onNotificationPause() { runOnUiThread { playerState.value?.pause() } }
    override fun onNotificationSeekTo(positionMs: Long) { runOnUiThread { seekAbsoluteMs(positionMs) } }
    override fun onNotificationSeekRelative(deltaSec: Long) { runOnUiThread { seekRelativeMs(deltaSec * 1000L) } }
    override fun onNotificationStop() { runOnUiThread { finish() } }
    override fun onNotificationToggleMute() { runOnUiThread { playerState.value?.let { applyMuteToggle(it) } } }
    override fun onNotificationSetRate(rate: Float) { runOnUiThread { playerState.value?.let { applySpeed(it, rate) } } }
    override fun onNotificationSetAspect(mode: String) { runOnUiThread { playerState.value?.let { applyAspectMode(it, mode) } } }

    // --- Section: SmoothNativePipAndLifecycle ---

    private fun registerPipReceiver() {
        if (pipReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_TOGGLE)
            addAction(ACTION_PIP_REPLAY)
            addAction(ACTION_PIP_FORWARD)
            addAction(ACTION_PIP_MUTE)
        }
        ContextCompat.registerReceiver(this, pipActionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        pipReceiverRegistered = true
    }

    private fun updatePipParamsIfSupported(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return
        if (transitioningToPipState.value && !force) return
        val playing = playerState.value?.isPlaying == true
        val muted = isMutedState.value
        val w = videoWidthState.intValue
        val h = videoHeightState.intValue
        val rectForParams = if (inPipModeState.value) null else lastVideoSourceRect
        val sig = "$playing|$muted|$w|$h|${rectForParams?.left}|${rectForParams?.top}|${rectForParams?.right}|${rectForParams?.bottom}"
        if (!force && sig == lastPipSignature) return
        lastPipSignature = sig
        val params = UhVideoPlayerIntentHelper.buildNativePipParams(
            activity = this,
            isPlaying = playing,
            isMuted = muted,
            videoWidth = w,
            videoHeight = h,
            sourceRect = rectForParams,
        ) ?: return
        runCatching { setPictureInPictureParams(params) }
    }

    private fun enterNativePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return
        val params = UhVideoPlayerIntentHelper.buildNativePipParams(
            activity = this,
            isPlaying = playerState.value?.isPlaying == true,
            isMuted = isMutedState.value,
            videoWidth = videoWidthState.intValue,
            videoHeight = videoHeightState.intValue,
            sourceRect = lastVideoSourceRect,
        ) ?: return
        transitioningToPipState.value = true
        runCatching { enterPictureInPictureMode(params) }
            .onFailure { transitioningToPipState.value = false }
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun installSystemBarRehideWatcher() {
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            val barsVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars()) ||
                insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            if (barsVisible && !inPipModeState.value) {
                mainHandler.removeCallbacks(rehideSystemBarsRunnable)
                mainHandler.postDelayed(rehideSystemBarsRunnable, 2200L)
            }
            ViewCompat.onApplyWindowInsets(view, insets)
        }
    }

    private fun toggleOrientation() {
        manualOrientationLockedState.value = true
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (isLand) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun readCurrentBrightnessPercent(): Int {
        val lp = window.attributes
        if (lp.screenBrightness in 0f..1f) {
            return (lp.screenBrightness * 100f).roundToInt().coerceIn(1, 100)
        }
        val sysRaw = runCatching {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        }.getOrDefault(128)
        val resId = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val maxVal = runCatching { if (resId != 0) resources.getInteger(resId) else 255 }.getOrDefault(255)
            .let { if (sysRaw > it) maxOf(sysRaw, 255) else it }
            .coerceAtLeast(255)
        return ((sysRaw.toFloat() / maxVal.toFloat()) * 100f).roundToInt().coerceIn(5, 100)
    }

    private fun setAbsoluteBrightnessPercent(percent: Int): Int {
        val clamped = percent.coerceIn(1, 100)
        val lp = window.attributes
        lp.screenBrightness = (clamped / 100f).coerceIn(0.01f, 1f)
        window.attributes = lp
        return clamped
    }

    private fun readUnifiedVolumePercent(): Int {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        val sysPct = ((cur.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        val boost = audioBoostPercentState.intValue.coerceIn(100, 200)
        return if (cur >= max && boost > 100) boost else sysPct
    }

    private fun setUnifiedVolumePercent(targetPercent: Int, boostAllowed: Boolean): Int {
        val maxPct = if (boostAllowed) 200 else 100
        val clamped = targetPercent.coerceIn(0, maxPct)
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return clamped
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (clamped <= 100) {
            val volIdx = ((clamped / 100f) * max).roundToInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, volIdx, 0)
            if (audioBoostPercentState.intValue != 100) {
                audioBoostPercentState.intValue = 100
                pcmGainLimiter.setBoostPercent(100)
                persistNativePlayerPrefs()
            }
        } else {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
            if (audioBoostPercentState.intValue != clamped) {
                audioBoostPercentState.intValue = clamped
                pcmGainLimiter.setBoostPercent(clamped)
                persistNativePlayerPrefs()
            }
        }
        return clamped
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!inPipModeState.value && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                val boostAllowed = SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED, true)
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
                val curBoost = audioBoostPercentState.intValue.coerceIn(100, 200)
                val resultingPct = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                    if (cur < max) {
                        val nextIdx = (cur + 1).coerceAtMost(max)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, nextIdx, 0)
                        ((nextIdx.toFloat() / max.toFloat()) * 100f).roundToInt()
                    } else if (boostAllowed) {
                        val nextBoost = (curBoost + 10).coerceAtMost(200)
                        audioBoostPercentState.intValue = nextBoost
                        pcmGainLimiter.setBoostPercent(nextBoost)
                        persistNativePlayerPrefs()
                        nextBoost
                    } else {
                        100
                    }
                } else {
                    if (curBoost > 100) {
                        val nextBoost = (curBoost - 10).coerceAtLeast(100)
                        audioBoostPercentState.intValue = nextBoost
                        pcmGainLimiter.setBoostPercent(nextBoost)
                        persistNativePlayerPrefs()
                        nextBoost
                    } else {
                        val nextIdx = (cur - 1).coerceAtLeast(0)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, nextIdx, 0)
                        ((nextIdx.toFloat() / max.toFloat()) * 100f).roundToInt()
                    }
                }
                hardwareVolumePercentState.intValue = resultingPct
                hardwareVolumeTickState.longValue = System.currentTimeMillis()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun persistResumeProgress() {
        val src = currentSource ?: return
        val p = playerState.value ?: return
        UhPlaybackResumeStore.savePosition(
            context = this,
            streamUrl = src.sourceKey,
            positionMs = p.currentPosition.coerceAtLeast(0L),
            durationMs = p.duration.coerceAtLeast(0L),
            isPrivate = src.isPrivate,
        )
    }

    override fun onPictureInPictureUiStateChanged(pipState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            transitioningToPipState.value = pipState.isTransitioningToPip
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        transitioningToPipState.value = false
        inPipModeState.value = isInPictureInPictureMode
        UhMediaController.setPipActive(isInPictureInPictureMode)
        if (isInPictureInPictureMode) {
            wasInPipMode = true
        } else if (wasInPipMode) {
            wasInPipMode = false
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                playerState.value?.pause()
                persistResumeProgress()
                finishAndRemoveTask()
                return
            }
            applyImmersiveFullscreen()
            updatePipParamsIfSupported(force = true)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (playAsAudioState.value) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            playerState.value?.isPlaying == true &&
            SettingsPrefs.getBool(this, SettingsPrefs.K_PIP_ENABLED, true)
        ) {
            enterNativePip()
        }
    }

    override fun onResume() {
        super.onResume()
        customConfigState.value = UhPlayerCustomStore.load(this)
        if (!inPipModeState.value) applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !inPipModeState.value) applyImmersiveFullscreen()
    }

    override fun onPause() {
        persistResumeProgress()
        persistNativePlayerPrefs()
        super.onPause()
    }

    override fun onStop() {
        persistResumeProgress()
        super.onStop()
        val keepPlayingInBg = playAsAudioState.value || SettingsPrefs.getBool(this, SettingsPrefs.K_BACKGROUND_PLAY, true)
        if (!isInPictureInPictureMode && !keepPlayingInBg) {
            playerState.value?.pause()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(rehideSystemBarsRunnable)
        monitorJob?.cancel()
        titleJob?.cancel()
        val finalPos = playerState.value?.currentPosition?.coerceAtLeast(0L) ?: positionMsState.longValue
        persistResumeProgress()
        persistNativePlayerPrefs()
        UhMediaController.setPipActive(false)
        UhMediaController.detachNativePlayer(
            bridge = this,
            returnPositionMs = finalPos,
            syncBackToWeb = currentSource?.syncBackOnClose == true,
        )
        if (pipReceiverRegistered) {
            runCatching { unregisterReceiver(pipActionReceiver) }
            pipReceiverRegistered = false
        }
        equalizerController.release()
        playerState.value?.release()
        playerState.value = null
        super.onDestroy()
    }

    companion object {
        internal const val EXTRA_URL = "extra_url"
        internal const val EXTRA_TITLE = "extra_title"
        internal const val EXTRA_HEADERS_JSON = "extra_headers_json"
        internal const val EXTRA_SUBTITLE_URLS = "extra_subtitle_urls"
        internal const val EXTRA_START_POS_MS = "extra_start_pos_ms"
        internal const val EXTRA_SYNC_BACK_ON_CLOSE = "extra_sync_back_on_close"
        internal const val EXTRA_AUTO_ENTER_PIP = "extra_auto_enter_pip"
        internal const val EXTRA_IS_PRIVATE = "extra_is_private"

        internal const val ACTION_PIP_TOGGLE = "app.harvester.companion.action.NATIVE_PIP_TOGGLE"
        internal const val ACTION_PIP_REPLAY = "app.harvester.companion.action.NATIVE_PIP_REPLAY"
        internal const val ACTION_PIP_FORWARD = "app.harvester.companion.action.NATIVE_PIP_FORWARD"
        internal const val ACTION_PIP_MUTE = "app.harvester.companion.action.NATIVE_PIP_MUTE"

        fun launchLocalUri(context: Context, uri: Uri, title: String = "", mimeType: String = "video/*") {
            val resolvedMime = mimeType.ifBlank { "video/*" }
            val intent = Intent(context, UhVideoPlayerActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, resolvedMime)
                if (title.isNotBlank()) putExtra(EXTRA_TITLE, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }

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
