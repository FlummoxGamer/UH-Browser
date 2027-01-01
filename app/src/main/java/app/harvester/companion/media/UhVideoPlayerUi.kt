package app.harvester.companion.media

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// --- Section: NativePlayerScreen ---

@UnstableApi
@Composable
internal fun NativePlayerScreen(
    player: ExoPlayer,
    title: String,
    streamUrl: String,
    inPip: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    errorMessage: String?,
    durationMs: Long,
    positionMs: Long,
    videoWidth: Int,
    videoHeight: Int,
    playbackSpeed: Float,
    isMuted: Boolean,
    repeatOne: Boolean,
    playAsAudio: Boolean,
    aspectMode: String,
    zoomScale: Float,
    qualities: List<NativeQualityChoice>,
    isAutoQuality: Boolean,
    audioTracks: List<NativeTrackChoice>,
    subtitleTracks: List<NativeTrackChoice>,
    activeSubtitleText: String,
    subtitleConfig: PlayerSubtitleConfig,
    audioBoostEnabled: Boolean,
    audioBoostPercent: Int,
    audioDelayMs: Long,
    monoDownmix: Boolean,
    dialogueBoost: Boolean,
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    sleepTimer: SleepTimerOption,
    sleepRemainingSec: Long,
    abLoop: AbLoopState,
    customConfig: PlayerUiCustomConfig,
    seekStepSec: Int,
    holdBoostSpeed: Float,
    hardwareVolumePercent: Int,
    hardwareVolumeTick: Long,
    isOrientationLocked: Boolean,
    hasVideoTrack: Boolean,
    onBack: () -> Unit,
    onRetryPlayback: () -> Unit,
    onReturnToVideo: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekRelative: (Long) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onToggleRepeatOne: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onSetAspectMode: (String) -> Unit,
    onCycleAspect: () -> Unit,
    onSetZoomScale: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleRotate: () -> Unit,
    onEnterPip: () -> Unit,
    onSelectQuality: (NativeQualityChoice?) -> Unit,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onLoadLocalSubtitle: () -> Unit,
    onClearLocalSubtitle: () -> Unit,
    onUpdateSubtitleConfig: (PlayerSubtitleConfig) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onSetAudioDelayMs: (Long) -> Unit,
    onToggleMonoDownmix: (Boolean) -> Unit,
    onToggleDialogueBoost: (Boolean) -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onSaveCustomConfig: (PlayerUiCustomConfig) -> Unit,
    onGetBrightnessPercent: () -> Int,
    onSetBrightnessPercent: (Int) -> Int,
    onGetVolumePercent: () -> Int,
    onSetVolumePercent: (Int) -> Int,
    onVideoRectChanged: (android.graphics.Rect) -> Unit,
) {
    var hudVisible by remember { mutableStateOf(true) }
    var screenLocked by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf(PlayerSheetMode.NONE) }
    var showCustomizeDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = showCustomizeDialog || activeSheet != PlayerSheetMode.NONE) {
        if (showCustomizeDialog) {
            showCustomizeDialog = false
        } else {
            activeSheet = PlayerSheetMode.NONE
        }
    }
    var livePosMs by remember { mutableLongStateOf(positionMs) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var isHorizontalSeeking by remember { mutableStateOf(false) }
    var horizSeekBaseMs by remember { mutableLongStateOf(0L) }
    var horizSeekTargetMs by remember { mutableLongStateOf(0L) }
    var isHoldBoosting by remember { mutableStateOf(false) }
    var preBoostSpeed by remember { mutableFloatStateOf(playbackSpeed) }
    var hudBadge by remember { mutableStateOf<String?>(null) }
    var gaugeMode by remember { mutableStateOf(GaugeMode.NONE) }
    var gaugePercent by remember { mutableIntStateOf(50) }
    var gaugeTick by remember { mutableLongStateOf(0L) }
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }
    val latestZoom by rememberUpdatedState(zoomScale)

    LaunchedEffect(player, aspectMode) {
        val targetScale = if (aspectMode == "fill") {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        } else {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT
        }
        if (player.videoScalingMode != targetScale) player.videoScalingMode = targetScale
    }

    LaunchedEffect(player, isPlaying, isScrubbing, isHorizontalSeeking) {
        while (!isScrubbing && !isHorizontalSeeking) {
            livePosMs = player.currentPosition.coerceAtLeast(0L)
            delay(300L)
        }
    }

    LaunchedEffect(
        hudVisible, isPlaying, screenLocked, activeSheet, showCustomizeDialog,
        isScrubbing, isHorizontalSeeking, isHoldBoosting, customConfig.hudTimeoutMs,
    ) {
        val timeout = customConfig.hudTimeoutMs
        if (timeout > 0L && hudVisible && isPlaying && !screenLocked && activeSheet == PlayerSheetMode.NONE &&
            !showCustomizeDialog && !isScrubbing && !isHorizontalSeeking && !isHoldBoosting
        ) {
            delay(timeout.coerceIn(2000L, 5000L))
            hudVisible = false
        }
    }

    LaunchedEffect(hudBadge) {
        if (hudBadge != null) {
            delay(1200L)
            hudBadge = null
        }
    }

    LaunchedEffect(hardwareVolumeTick) {
        if (hardwareVolumeTick > 0L) {
            gaugeMode = GaugeMode.VOLUME
            gaugePercent = hardwareVolumePercent
            gaugeTick = hardwareVolumeTick
        }
    }

    LaunchedEffect(gaugeMode, gaugePercent, gaugeTick) {
        if (gaugeMode != GaugeMode.NONE) {
            delay(1050L)
            gaugeMode = GaugeMode.NONE
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
            // Direct 2-finger pinch-to-zoom (ignores single-finger gestures completely)
            .pointerInput(screenLocked) {
                if (screenLocked) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var pinchActive = false
                    var runningZoom = latestZoom
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            pinchActive = true
                            val zoomChange = event.calculateZoom()
                            if (abs(zoomChange - 1f) > 0.005f) {
                                runningZoom = (runningZoom * zoomChange).coerceIn(1.0f, 3.0f)
                                onSetZoomScale(runningZoom)
                                hudBadge = "Zoom ${UhPlayerMathHelper.formatZoomScale(runningZoom)}"
                                event.changes.forEach { it.consume() }
                            }
                        } else if (pressed == 0) {
                            break
                        } else if (pinchActive) {
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
            .pointerInput(
                screenLocked, customConfig.doubleTapEnabled, customConfig.holdBoostEnabled,
                seekStepSec, holdBoostSpeed, playbackSpeed,
            ) {
                detectTapGestures(
                    onTap = {
                        if (activeSheet != PlayerSheetMode.NONE) activeSheet = PlayerSheetMode.NONE
                        else hudVisible = !hudVisible
                    },
                    onDoubleTap = { offset ->
                        if (screenLocked || !customConfig.doubleTapEnabled) return@detectTapGestures
                        val w = containerSize.width.coerceAtLeast(1)
                        val deltaMs = seekStepSec * 1000L
                        when {
                            offset.x < w * 0.33f -> { onSeekRelative(-deltaMs); hudBadge = "-${seekStepSec}s" }
                            offset.x > w * 0.67f -> { onSeekRelative(deltaMs); hudBadge = "+${seekStepSec}s" }
                            else -> onTogglePlay()
                        }
                    },
                    onPress = {
                        if (screenLocked || !customConfig.holdBoostEnabled) return@detectTapGestures
                        val releasedEarly = try {
                            withTimeoutOrNull(420L) { tryAwaitRelease() } != null
                        } catch (_: Throwable) { true }
                        if (!releasedEarly) {
                            preBoostSpeed = playbackSpeed
                            isHoldBoosting = true
                            onSetSpeed(holdBoostSpeed)
                            tryAwaitRelease()
                            isHoldBoosting = false
                            onSetSpeed(preBoostSpeed)
                        }
                    },
                )
            }
            .pointerInput(screenLocked, customConfig.swipeSeekEnabled, durationMs) {
                if (screenLocked || !customConfig.swipeSeekEnabled) return@pointerInput
                var totalDragX = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        totalDragX = 0f
                        horizSeekBaseMs = player.currentPosition.coerceAtLeast(0L)
                        horizSeekTargetMs = horizSeekBaseMs
                        isHorizontalSeeking = true
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        totalDragX += dragAmount
                        val w = containerSize.width.coerceAtLeast(1).toFloat()
                        val spanMs = if (durationMs > 0L) durationMs.coerceAtMost(180_000L) else 90_000L
                        val upper = if (durationMs > 0L) durationMs else Long.MAX_VALUE
                        horizSeekTargetMs = (horizSeekBaseMs + ((totalDragX / w) * spanMs).toLong()).coerceIn(0L, upper)
                    },
                    onDragEnd = {
                        if (isHorizontalSeeking) {
                            livePosMs = horizSeekTargetMs
                            isHorizontalSeeking = false
                            onSeekTo(horizSeekTargetMs)
                        }
                    },
                    onDragCancel = { isHorizontalSeeking = false },
                )
            }
            .pointerInput(screenLocked, customConfig.swipeBrVolEnabled, audioBoostEnabled) {
                if (screenLocked || !customConfig.swipeBrVolEnabled) return@pointerInput
                var isBrightnessSide = true
                var startPercent = 50
                var totalDragY = 0f
                var lastApplied = -1
                detectVerticalDragGestures(
                    onDragStart = { pos ->
                        isBrightnessSide = pos.x < containerSize.width * 0.5f
                        startPercent = if (isBrightnessSide) onGetBrightnessPercent() else onGetVolumePercent()
                        totalDragY = 0f
                        lastApplied = startPercent
                    },
                    onVerticalDrag = { _, dragAmount ->
                        totalDragY += dragAmount
                        val h = containerSize.height.coerceAtLeast(1).toFloat()
                        val maxRange = if (isBrightnessSide) 100f else if (audioBoostEnabled) 200f else 100f
                        val travelPx = (h * 0.58f).coerceAtLeast(180f)
                        val target = (startPercent + (-totalDragY / travelPx) * maxRange).roundToInt()
                            .coerceIn(0, maxRange.toInt())
                        if (target != lastApplied) {
                            lastApplied = target
                            if (isBrightnessSide) {
                                gaugePercent = onSetBrightnessPercent(target)
                                gaugeMode = GaugeMode.BRIGHTNESS
                            } else {
                                gaugePercent = onSetVolumePercent(target)
                                gaugeMode = GaugeMode.VOLUME
                            }
                            gaugeTick = System.nanoTime()
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val naturalRatio = (videoWidth.toFloat() / videoHeight.coerceAtLeast(1).toFloat()).coerceIn(0.35f, 3.2f)
            val surfaceModifier = when (aspectMode) {
                "stretch", "fill" -> Modifier.fillMaxSize()
                else -> computeFittedModifier(maxWidth.value, maxHeight.value, naturalRatio)
            }

            PlayerSurface(
                player = player,
                surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                modifier = surfaceModifier
                    .graphicsLayer(scaleX = zoomScale, scaleY = zoomScale)
                    .onGloballyPositioned { coords ->
                        val b = coords.boundsInWindow()
                        if (b.width > 16f && b.height > 16f) {
                            onVideoRectChanged(
                                android.graphics.Rect(
                                    b.left.roundToInt(), b.top.roundToInt(),
                                    b.right.roundToInt(), b.bottom.roundToInt(),
                                ),
                            )
                        }
                    },
            )

            if (playAsAudio && !inPip && errorMessage == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(horizontal = 32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.size(96.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FILE_AUDIO_24),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(42.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = title,
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isBuffering) "Buffering audio…" else if (isPlaying) "Audio Playback" else "Paused",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    if (hasVideoTrack) {
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = onReturnToVideo,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_24),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Return to Video", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (activeSubtitleText.isNotBlank()) {
                val baseBottomDp = if (inPip) 8 else if (hudVisible && !screenLocked) 128 else 24
                val offsetDp = (maxHeight.value * (subtitleConfig.bottomOffsetPercent.coerceIn(0, 35) / 100f)).roundToInt()
                val bottomPad = maxOf(baseBottomDp, offsetDp).dp
                SubtitleOverlayText(
                    text = activeSubtitleText,
                    config = subtitleConfig,
                    inPip = inPip,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 24.dp, end = 24.dp, bottom = bottomPad),
                )
            }
        }

        val hudFg = playerHudContentColor()
        val hudBg = playerHudSurfaceColor(alpha = 0.84f)

        if (isBuffering && errorMessage == null) {
            CircularProgressIndicator(color = hudFg, strokeWidth = 2.6.dp, modifier = Modifier.size(40.dp))
        }

        if (!inPip) {
            AnimatedVisibility(visible = hudVisible && !isHorizontalSeeking, enter = fadeIn(), exit = fadeOut()) {
                if (screenLocked) {
                    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.CenterStart) {
                        Surface(
                            shape = CircleShape,
                            color = hudBg,
                            border = BorderStroke(1.dp, hudFg.copy(alpha = 0.28f)),
                        ) {
                            IconButton(onClick = { screenLocked = false }, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_LOCK), contentDescription = "Unlock", tint = hudFg, modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                } else {
                    PlayerHudControls(
                        title = title,
                        isPlaying = isPlaying,
                        durationMs = durationMs,
                        shownPosMs = if (isScrubbing) scrubPosMs else livePosMs,
                        videoWidth = videoWidth,
                        videoHeight = videoHeight,
                        playbackSpeed = playbackSpeed,
                        isMuted = isMuted,
                        repeatOne = repeatOne,
                        playAsAudio = playAsAudio,
                        aspectMode = aspectMode,
                        zoomScale = zoomScale,
                        qualities = qualities,
                        isAutoQuality = isAutoQuality,
                        subtitleTracks = subtitleTracks,
                        subtitleConfig = subtitleConfig,
                        audioBoostPercent = audioBoostPercent,
                        eqEnabled = eqEnabled,
                        sleepTimer = sleepTimer,
                        sleepRemainingSec = sleepRemainingSec,
                        abLoop = abLoop,
                        customConfig = customConfig,
                        seekStepSec = seekStepSec,
                        onBack = onBack,
                        onTogglePlay = onTogglePlay,
                        onScrubChange = { frac ->
                            isScrubbing = true
                            scrubPosMs = (frac * durationMs.coerceAtLeast(1L)).toLong()
                        },
                        onScrubFinish = {
                            livePosMs = scrubPosMs
                            isScrubbing = false
                            onSeekTo(scrubPosMs)
                        },
                        onSkipRelative = { deltaSec ->
                            onSeekRelative(deltaSec * 1000L)
                            hudBadge = if (deltaSec < 0) "${deltaSec}s" else "+${deltaSec}s"
                        },
                        onToggleRotate = onToggleRotate,
                        onEnterPip = onEnterPip,
                        onOpenSheet = { activeSheet = it },
                        onCycleAspect = {
                            onCycleAspect()
                            val nextLabel = when (aspectMode) {
                                "fit" -> "Fill"
                                "fill" -> "Stretch"
                                else -> "Fit"
                            }
                            hudBadge = "Aspect: $nextLabel"
                        },
                        onToggleRepeatOne = {
                            onToggleRepeatOne()
                            hudBadge = if (!repeatOne) "Repeat One" else "Repeat Off"
                        },
                        onPlayAsAudio = onPlayAsAudio,
                        onToggleMute = onToggleMute,
                        onLockScreen = { screenLocked = true; hudVisible = true },
                    )
                }
            }

            PlayerStatusBadges(
                errorMessage = errorMessage,
                streamUrl = streamUrl,
                isHoldBoosting = isHoldBoosting,
                holdBoostSpeed = holdBoostSpeed,
                isHorizontalSeeking = isHorizontalSeeking,
                horizSeekBaseMs = horizSeekBaseMs,
                horizSeekTargetMs = horizSeekTargetMs,
                gaugeMode = gaugeMode,
                gaugePercent = gaugePercent,
                audioBoostEnabled = audioBoostEnabled,
                hudVisible = hudVisible && !screenLocked,
                hudBadge = hudBadge,
                onBack = onBack,
                onRetryPlayback = onRetryPlayback,
            )

            PlayerModalHost(
                activeSheet = activeSheet,
                currentPosMs = player.currentPosition.coerceAtLeast(0L),
                durationMs = durationMs,
                playbackSpeed = playbackSpeed,
                repeatOne = repeatOne,
                aspectMode = aspectMode,
                zoomScale = zoomScale,
                qualities = qualities,
                isAutoQuality = isAutoQuality,
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
                subtitleConfig = subtitleConfig,
                audioBoostEnabled = audioBoostEnabled,
                audioBoostPercent = audioBoostPercent,
                audioDelayMs = audioDelayMs,
                monoDownmix = monoDownmix,
                dialogueBoost = dialogueBoost,
                eqEnabled = eqEnabled,
                eqPreset = eqPreset,
                eqBands = eqBands,
                sleepTimer = sleepTimer,
                sleepRemainingSec = sleepRemainingSec,
                abLoop = abLoop,
                isOrientationLocked = isOrientationLocked,
                isLandscape = containerSize.width >= containerSize.height,
                onDismiss = { activeSheet = PlayerSheetMode.NONE },
                onNavigateSheet = { activeSheet = it },
                onSelectQuality = onSelectQuality,
                onSelectTrack = onSelectTrack,
                onLoadLocalSubtitle = onLoadLocalSubtitle,
                onClearLocalSubtitle = onClearLocalSubtitle,
                onUpdateSubtitleConfig = onUpdateSubtitleConfig,
                onSetAudioBoostPercent = onSetAudioBoostPercent,
                onSetAudioDelayMs = onSetAudioDelayMs,
                onToggleMonoDownmix = onToggleMonoDownmix,
                onToggleDialogueBoost = onToggleDialogueBoost,
                onToggleEqEnabled = onToggleEqEnabled,
                onSelectEqPreset = onSelectEqPreset,
                onSetEqBandLevel = onSetEqBandLevel,
                onSetSpeed = onSetSpeed,
                onToggleRepeatOne = onToggleRepeatOne,
                onToggleRotate = onToggleRotate,
                onPlayAsAudio = { activeSheet = PlayerSheetMode.NONE; onPlayAsAudio() },
                onJumpToTime = { targetMs ->
                    livePosMs = targetMs
                    onSeekTo(targetMs)
                    hudBadge = "Jumped to ${formatPlayerTime(targetMs)}"
                },
                onSetAbPointA = onSetAbPointA,
                onSetAbPointB = onSetAbPointB,
                onClearAbLoop = onClearAbLoop,
                onSetAspectMode = onSetAspectMode,
                onSetZoomScale = onSetZoomScale,
                onSelectSleepTimer = onSelectSleepTimer,
                onOpenCustomize = { activeSheet = PlayerSheetMode.NONE; showCustomizeDialog = true },
            )

            if (showCustomizeDialog) {
                PlayerCustomizeDialog(
                    initialConfig = customConfig,
                    onSave = { updated -> onSaveCustomConfig(updated); showCustomizeDialog = false },
                    onDismiss = { showCustomizeDialog = false },
                )
            }
        }
    }
}

private fun computeFittedModifier(maxW: Float, maxH: Float, targetRatio: Float): Modifier {
    val safeW = maxW.coerceAtLeast(1f)
    val safeH = maxH.coerceAtLeast(1f)
    val ratio = targetRatio.coerceIn(0.35f, 3.2f)
    val fitW = min(safeW, safeH * ratio)
    val fitH = min(safeH, safeW / ratio)
    return Modifier.size(width = fitW.dp, height = fitH.dp)
}

// --- Section: MonochromePlayerHudControls ---

@Composable
private fun PlayerHudControls(
    title: String,
    isPlaying: Boolean,
    durationMs: Long,
    shownPosMs: Long,
    videoWidth: Int,
    videoHeight: Int,
    playbackSpeed: Float,
    isMuted: Boolean,
    repeatOne: Boolean,
    playAsAudio: Boolean,
    aspectMode: String,
    zoomScale: Float,
    qualities: List<NativeQualityChoice>,
    isAutoQuality: Boolean,
    subtitleTracks: List<NativeTrackChoice>,
    subtitleConfig: PlayerSubtitleConfig,
    audioBoostPercent: Int,
    eqEnabled: Boolean,
    sleepTimer: SleepTimerOption,
    sleepRemainingSec: Long,
    abLoop: AbLoopState,
    customConfig: PlayerUiCustomConfig,
    seekStepSec: Int,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubFinish: () -> Unit,
    onSkipRelative: (Int) -> Unit,
    onToggleRotate: () -> Unit,
    onEnterPip: () -> Unit,
    onOpenSheet: (PlayerSheetMode) -> Unit,
    onCycleAspect: () -> Unit,
    onToggleRepeatOne: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onToggleMute: () -> Unit,
    onLockScreen: () -> Unit,
) {
    val hudFg = playerHudContentColor()
    val hudSurface = playerHudSurfaceColor(alpha = 0.70f)
    val hudScrimTop = playerHudSurfaceColor(alpha = 0.84f)
    val hudScrimBottom = playerHudSurfaceColor(alpha = 0.88f)
    val hudActiveBg = playerHudActiveSurfaceColor()
    val hudActiveFg = playerHudActiveContentColor()

    Box(modifier = Modifier.fillMaxSize()) {
        // Top translucent header aligned with monochrome player tokens and 48dp touch targets
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Brush.verticalGradient(listOf(hudScrimTop, Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(uhIconPainter(UhIconId.UH_IC_BACK_24), contentDescription = "Close", tint = hudFg)
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(title, color = hudFg, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val metaParts = buildList {
                    if (videoWidth > 0 && videoHeight > 0) add("${videoHeight}p")
                    if (abs(playbackSpeed - 1f) > 0.02f) add(UhPlayerMathHelper.formatSpeed(playbackSpeed))
                    if (eqEnabled) add("EQ")
                    if (audioBoostPercent > 100) add("Boost ${audioBoostPercent}%")
                    if (repeatOne) add("Repeat")
                    if (abLoop.isActive) add("A-B")
                    if (sleepTimer != SleepTimerOption.OFF) {
                        if (sleepTimer == SleepTimerOption.END_OF_VIDEO) add("Sleep: End")
                        else if (sleepRemainingSec > 0L) add("Sleep ${(sleepRemainingSec + 59) / 60}m")
                    }
                    if (zoomScale > 1.05f) add(UhPlayerMathHelper.formatZoomScale(zoomScale))
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" • "),
                        color = hudFg.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (customConfig.isVisible(PlayerBtnId.ROTATE)) {
                IconButton(onClick = onToggleRotate, modifier = Modifier.size(48.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_ROTATE_24), contentDescription = "Rotate", tint = hudFg, modifier = Modifier.size(20.dp))
                }
            }
            if (customConfig.isVisible(PlayerBtnId.PIP)) {
                IconButton(onClick = onEnterPip, modifier = Modifier.size(48.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24), contentDescription = "PiP", tint = hudFg, modifier = Modifier.size(20.dp))
                }
            }
            IconButton(onClick = { onOpenSheet(PlayerSheetMode.TOOLS_GRID) }, modifier = Modifier.size(48.dp)) {
                Icon(uhIconPainter(UhIconId.UH_IC_MORE_24), contentDescription = "More Tools", tint = hudFg, modifier = Modifier.size(22.dp))
            }
        }

        // Center crisp monochrome playback controls
        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = CircleShape, color = hudSurface, border = BorderStroke(1.dp, hudFg.copy(alpha = 0.24f))) {
                IconButton(onClick = { onSkipRelative(-seekStepSec) }, modifier = Modifier.size(50.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_REPLAY10_24), contentDescription = "-${seekStepSec}s", tint = hudFg, modifier = Modifier.size(25.dp))
                }
            }
            Surface(shape = CircleShape, color = hudActiveBg, border = BorderStroke(1.dp, hudActiveBg)) {
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(64.dp)) {
                    Icon(
                        uhIconPainter(if (isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24),
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = hudActiveFg,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            Surface(shape = CircleShape, color = hudSurface, border = BorderStroke(1.dp, hudFg.copy(alpha = 0.24f))) {
                IconButton(onClick = { onSkipRelative(seekStepSec) }, modifier = Modifier.size(50.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_FORWARD10_24), contentDescription = "+${seekStepSec}s", tint = hudFg, modifier = Modifier.size(25.dp))
                }
            }
        }

        // Bottom monochrome timeline + permanent neutral-named action chips with mini state tags
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, hudScrimBottom)))
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            val dur = durationMs.coerceAtLeast(1L)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenSheet(PlayerSheetMode.JUMP_TIME) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = formatPlayerTime(shownPosMs),
                        color = hudFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Slider(
                    value = (shownPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                    onValueChange = onScrubChange,
                    onValueChangeFinished = onScrubFinish,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = hudFg,
                        activeTrackColor = hudFg,
                        inactiveTrackColor = hudFg.copy(alpha = 0.26f),
                    ),
                )
                Text(formatPlayerTime(durationMs), color = hudFg.copy(alpha = 0.78f), fontSize = 11.sp)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (customConfig.isVisible(PlayerBtnId.LOCK)) {
                        HudIconPill(iconId = UhIconId.UH_IC_LOCK_OPEN, contentDescription = "Lock", onClick = onLockScreen)
                    }
                    if (customConfig.isVisible(PlayerBtnId.TRACKS)) {
                        val subActive = subtitleConfig.localLabel.isNotBlank() || subtitleTracks.any { it.selected }
                        MonochromeTaggedChip(
                            label = "Tracks",
                            tag = if (subActive) "CC" else "",
                            iconId = UhIconId.UH_IC_VIDEO_TRACKS_24,
                            active = false,
                            onClick = { onOpenSheet(PlayerSheetMode.TRACKS) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.SPEED)) {
                        MonochromeTaggedChip(
                            label = "Speed",
                            tag = UhPlayerMathHelper.formatSpeed(playbackSpeed),
                            active = abs(playbackSpeed - 1f) > 0.02f,
                            onClick = { onOpenSheet(PlayerSheetMode.SPEED) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.ASPECT)) {
                        MonochromeTaggedChip(
                            label = "Aspect",
                            tag = aspectMode.replaceFirstChar { it.uppercase() },
                            active = aspectMode != "fit",
                            onClick = onCycleAspect,
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.EQUALIZER)) {
                        val eqTag = when {
                            audioBoostPercent > 100 -> "${audioBoostPercent}%"
                            eqEnabled -> "On"
                            else -> ""
                        }
                        MonochromeTaggedChip(
                            label = "EQ",
                            tag = eqTag,
                            iconId = UhIconId.UH_IC_VIDEO_EQ_24,
                            active = eqEnabled || audioBoostPercent > 100,
                            onClick = { onOpenSheet(PlayerSheetMode.EQUALIZER) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.AB_LOOP)) {
                        MonochromeTaggedChip(
                            label = "A-B",
                            tag = if (abLoop.isActive) "On" else "",
                            iconId = UhIconId.UH_IC_VIDEO_AB_LOOP_24,
                            active = abLoop.isActive,
                            onClick = { onOpenSheet(PlayerSheetMode.AB_LOOP) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.REPEAT)) {
                        MonochromeTaggedChip(
                            label = "Repeat",
                            tag = if (repeatOne) "1×" else "",
                            active = repeatOne,
                            onClick = onToggleRepeatOne,
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.AUDIO_ONLY)) {
                        MonochromeTaggedChip(
                            label = "Bg Audio",
                            tag = if (playAsAudio) "On" else "",
                            iconId = UhIconId.UH_IC_VIDEO_BG_AUDIO_24,
                            active = playAsAudio,
                            onClick = onPlayAsAudio,
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.SLEEP_TIMER)) {
                        val sleepTag = when {
                            sleepTimer == SleepTimerOption.END_OF_VIDEO -> "End"
                            sleepTimer != SleepTimerOption.OFF && sleepRemainingSec > 0L -> "${(sleepRemainingSec + 59) / 60}m"
                            sleepTimer != SleepTimerOption.OFF -> "On"
                            else -> ""
                        }
                        MonochromeTaggedChip(
                            label = "Sleep",
                            tag = sleepTag,
                            active = sleepTimer != SleepTimerOption.OFF,
                            onClick = { onOpenSheet(PlayerSheetMode.SLEEP_TIMER) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.QUALITY) && qualities.isNotEmpty()) {
                        val qTag = if (isAutoQuality) "Auto"
                        else qualities.firstOrNull { it.selected }?.let { if (it.height > 0) "${it.height}p" else "HD" } ?: "Auto"
                        MonochromeTaggedChip(
                            label = "Quality",
                            tag = qTag,
                            active = !isAutoQuality,
                            onClick = { onOpenSheet(PlayerSheetMode.QUALITY) },
                        )
                    }
                }
                if (customConfig.isVisible(PlayerBtnId.MUTE)) {
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = onToggleMute, modifier = Modifier.size(48.dp)) {
                        Icon(
                            uhIconPainter(if (isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24),
                            contentDescription = "Mute",
                            tint = hudFg,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HudIconPill(iconId: Int, contentDescription: String, onClick: () -> Unit) {
    val pillBg = playerHudSurfaceColor(alpha = 0.72f)
    val pillFg = playerHudContentColor()
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = pillBg,
            border = BorderStroke(1.dp, pillFg.copy(alpha = 0.22f)),
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(uhIconPainter(iconId), contentDescription = contentDescription, tint = pillFg, modifier = Modifier.size(18.dp))
            }
        }
    }
}

// --- Section: MonochromePlayerStatusBadges ---

@Composable
private fun androidx.compose.foundation.layout.BoxScope.PlayerStatusBadges(
    errorMessage: String?,
    streamUrl: String,
    isHoldBoosting: Boolean,
    holdBoostSpeed: Float,
    isHorizontalSeeking: Boolean,
    horizSeekBaseMs: Long,
    horizSeekTargetMs: Long,
    gaugeMode: GaugeMode,
    gaugePercent: Int,
    audioBoostEnabled: Boolean,
    hudVisible: Boolean,
    hudBadge: String?,
    onBack: () -> Unit,
    onRetryPlayback: () -> Unit,
) {
    val hudBg = playerHudSurfaceColor(alpha = 0.90f)
    val hudFg = playerHudContentColor()

    if (errorMessage != null) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.align(Alignment.Center).padding(24.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Playback Error",
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    errorMessage,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    streamUrl.take(80),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text("Back", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    Button(
                        onClick = onRetryPlayback,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text("Retry", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (isHoldBoosting) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudFg.copy(alpha = 0.40f)),
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 60.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24), contentDescription = null, tint = hudFg, modifier = Modifier.size(16.dp))
                Text("${holdBoostSpeed}x Speed", color = hudFg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    if (isHorizontalSeeking) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudFg.copy(alpha = 0.24f)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatPlayerTime(horizSeekTargetMs), color = hudFg, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(
                    UhPlayerMathHelper.formatSeekDelta(horizSeekTargetMs - horizSeekBaseMs),
                    color = hudFg.copy(alpha = 0.78f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                )
            }
        }
    }
    if (gaugeMode != GaugeMode.NONE && !isHorizontalSeeking) {
        val maxPct = if (gaugeMode == GaugeMode.VOLUME && (audioBoostEnabled || gaugePercent > 100)) 200 else 100
        SlimGesturePillGauge(
            mode = gaugeMode,
            percent = gaugePercent,
            maxPercent = maxPct,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 64.dp),
        )
    }
    if (hudBadge != null && !isHorizontalSeeking && gaugeMode == GaugeMode.NONE) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudFg.copy(alpha = 0.24f)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (hudVisible) 118.dp else 30.dp),
        ) {
            Text(
                text = hudBadge,
                color = hudFg,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}
