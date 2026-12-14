package app.harvester.companion.media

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    sleepTimer: SleepTimerOption,
    sleepRemainingSec: Long,
    abLoop: AbLoopState,
    customConfig: PlayerUiCustomConfig,
    seekStepSec: Int,
    holdBoostSpeed: Float,
    onBack: () -> Unit,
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
    onShare: () -> Unit,
    onSelectQuality: (NativeQualityChoice?) -> Unit,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onLoadLocalSubtitle: () -> Unit,
    onClearLocalSubtitle: () -> Unit,
    onUpdateSubtitleConfig: (PlayerSubtitleConfig) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onSetAudioDelayMs: (Long) -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onSaveCustomConfig: (PlayerUiCustomConfig) -> Unit,
    onAdjustBrightness: (Float) -> Int,
    onAdjustVolume: (Float) -> Int,
    onVideoRectChanged: (android.graphics.Rect) -> Unit,
) {
    var hudVisible by remember { mutableStateOf(true) }
    var screenLocked by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf(PlayerSheetMode.NONE) }
    var showCustomizeDialog by remember { mutableStateOf(false) }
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
            delay(1100L)
            hudBadge = null
        }
    }

    LaunchedEffect(gaugeMode, gaugePercent) {
        if (gaugeMode != GaugeMode.NONE) {
            delay(950L)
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
            .pointerInput(screenLocked, customConfig.swipeBrVolEnabled) {
                if (screenLocked || !customConfig.swipeBrVolEnabled) return@pointerInput
                var dragStartX = 0f
                var accum = 0f
                detectVerticalDragGestures(
                    onDragStart = { pos -> dragStartX = pos.x; accum = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        val h = containerSize.height.coerceAtLeast(1).toFloat()
                        accum += -dragAmount / h
                        if (abs(accum) >= 0.025f) {
                            val step = accum
                            accum = 0f
                            if (dragStartX < containerSize.width * 0.5f) {
                                gaugePercent = onAdjustBrightness(step)
                                gaugeMode = GaugeMode.BRIGHTNESS
                            } else {
                                gaugePercent = onAdjustVolume(step)
                                gaugeMode = GaugeMode.VOLUME
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Exact fitted surface bounds so portrait and landscape videos never clip in Fit / 16:9 / 4:3 modes
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val naturalRatio = (videoWidth.toFloat() / videoHeight.coerceAtLeast(1).toFloat()).coerceIn(0.35f, 3.2f)
            val surfaceModifier = when (aspectMode) {
                "stretch", "fill" -> Modifier.fillMaxSize()
                "16:9" -> computeFittedModifier(maxWidth.value, maxHeight.value, 16f / 9f)
                "4:3" -> computeFittedModifier(maxWidth.value, maxHeight.value, 4f / 3f)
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
        }

        if (activeSubtitleText.isNotBlank()) {
            SubtitleOverlayText(
                text = activeSubtitleText,
                config = subtitleConfig,
                inPip = inPip,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = if (inPip) 8.dp else if (hudVisible && !screenLocked) 124.dp else 28.dp),
            )
        }

        if (isBuffering && errorMessage == null) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.6.dp, modifier = Modifier.size(40.dp))
        }

        if (!inPip) {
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
                hudBadge = hudBadge,
            )

            AnimatedVisibility(visible = hudVisible && !isHorizontalSeeking, enter = fadeIn(), exit = fadeOut()) {
                if (screenLocked) {
                    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.CenterStart) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xCC000000),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                        ) {
                            IconButton(onClick = { screenLocked = false }, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_LOCK), contentDescription = "Unlock", tint = Color.White, modifier = Modifier.size(22.dp))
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
                        onShare = onShare,
                        onOpenSheet = { activeSheet = it },
                        onCycleAspect = {
                            onCycleAspect()
                            val nextLabel = when (aspectMode) {
                                "fit" -> "Fill"
                                "fill" -> "16:9"
                                "16:9" -> "4:3"
                                "4:3" -> "Stretch"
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
                eqEnabled = eqEnabled,
                eqPreset = eqPreset,
                eqBands = eqBands,
                sleepTimer = sleepTimer,
                abLoop = abLoop,
                onDismiss = { activeSheet = PlayerSheetMode.NONE },
                onNavigateSheet = { activeSheet = it },
                onSelectQuality = onSelectQuality,
                onSelectTrack = onSelectTrack,
                onLoadLocalSubtitle = onLoadLocalSubtitle,
                onClearLocalSubtitle = onClearLocalSubtitle,
                onUpdateSubtitleConfig = onUpdateSubtitleConfig,
                onSetAudioBoostPercent = onSetAudioBoostPercent,
                onSetAudioDelayMs = onSetAudioDelayMs,
                onToggleEqEnabled = onToggleEqEnabled,
                onSelectEqPreset = onSelectEqPreset,
                onSetEqBandLevel = onSetEqBandLevel,
                onSetSpeed = onSetSpeed,
                onToggleRepeatOne = onToggleRepeatOne,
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
                onShare = { activeSheet = PlayerSheetMode.NONE; onShare() },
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
    onShare: () -> Unit,
    onOpenSheet: (PlayerSheetMode) -> Unit,
    onCycleAspect: () -> Unit,
    onToggleRepeatOne: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onToggleMute: () -> Unit,
    onLockScreen: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // Top translucent black scrim + clean monochrome header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(46.dp)) {
                Icon(uhIconPainter(UhIconId.UH_IC_BACK_24), contentDescription = "Close", tint = Color.White)
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (customConfig.isVisible(PlayerBtnId.ROTATE)) {
                IconButton(onClick = onToggleRotate, modifier = Modifier.size(44.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_DEVICE_MOBILE_24), contentDescription = "Rotate", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            if (customConfig.isVisible(PlayerBtnId.PIP)) {
                IconButton(onClick = onEnterPip, modifier = Modifier.size(44.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24), contentDescription = "PiP", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            if (customConfig.isVisible(PlayerBtnId.SHARE)) {
                IconButton(onClick = onShare, modifier = Modifier.size(44.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_SHARE_24), contentDescription = "Share", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            IconButton(onClick = { onOpenSheet(PlayerSheetMode.TOOLS_GRID) }, modifier = Modifier.size(44.dp)) {
                Icon(uhIconPainter(UhIconId.UH_IC_MORE_24), contentDescription = "More Tools", tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }

        // Center crisp monochrome playback controls
        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = CircleShape, color = Color(0x99000000), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f))) {
                IconButton(onClick = { onSkipRelative(-seekStepSec) }, modifier = Modifier.size(50.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_REPLAY10_24), contentDescription = "-${seekStepSec}s", tint = Color.White, modifier = Modifier.size(25.dp))
                }
            }
            Surface(shape = CircleShape, color = Color.White, border = BorderStroke(1.dp, Color.White)) {
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(64.dp)) {
                    Icon(
                        uhIconPainter(if (isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24),
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.Black,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            Surface(shape = CircleShape, color = Color(0x99000000), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f))) {
                IconButton(onClick = { onSkipRelative(seekStepSec) }, modifier = Modifier.size(50.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_FORWARD10_24), contentDescription = "+${seekStepSec}s", tint = Color.White, modifier = Modifier.size(25.dp))
                }
            }
        }

        // Bottom monochrome timeline + icon-first controls (and Pro power strip when active)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDC000000))))
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            val dur = durationMs.coerceAtLeast(1L)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatPlayerTime(shownPosMs),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenSheet(PlayerSheetMode.JUMP_TIME) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
                Slider(
                    value = (shownPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                    onValueChange = onScrubChange,
                    onValueChangeFinished = onScrubFinish,
                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.26f),
                    ),
                )
                Text(formatPlayerTime(durationMs), color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp)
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
                        MonochromeActionChip(
                            label = if (subActive) "CC On" else "Tracks",
                            active = subActive,
                            onClick = { onOpenSheet(PlayerSheetMode.TRACKS) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.SPEED)) {
                        MonochromeActionChip(
                            label = UhPlayerMathHelper.formatSpeed(playbackSpeed),
                            active = abs(playbackSpeed - 1f) > 0.02f,
                            onClick = { onOpenSheet(PlayerSheetMode.SPEED) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.ASPECT)) {
                        MonochromeActionChip(
                            label = aspectMode.replaceFirstChar { it.uppercase() },
                            active = aspectMode != "fit",
                            onClick = onCycleAspect,
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.EQUALIZER)) {
                        MonochromeActionChip(
                            label = if (audioBoostPercent > 100) "EQ ${audioBoostPercent}%" else "EQ",
                            active = eqEnabled || audioBoostPercent > 100,
                            onClick = { onOpenSheet(PlayerSheetMode.EQUALIZER) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.AB_LOOP)) {
                        MonochromeActionChip(
                            label = if (abLoop.isActive) "A-B On" else "A-B",
                            active = abLoop.isActive,
                            onClick = { onOpenSheet(PlayerSheetMode.AB_LOOP) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.REPEAT)) {
                        MonochromeActionChip(
                            label = if (repeatOne) "1× Loop" else "Repeat",
                            active = repeatOne,
                            onClick = onToggleRepeatOne,
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.AUDIO_ONLY)) {
                        MonochromeActionChip(
                            label = "Audio",
                            active = playAsAudio,
                            onClick = onPlayAsAudio,
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.SLEEP_TIMER)) {
                        MonochromeActionChip(
                            label = if (sleepTimer != SleepTimerOption.OFF) "Sleep On" else "Sleep",
                            active = sleepTimer != SleepTimerOption.OFF,
                            onClick = { onOpenSheet(PlayerSheetMode.SLEEP_TIMER) },
                        )
                    }
                    if (customConfig.isVisible(PlayerBtnId.QUALITY) && qualities.isNotEmpty()) {
                        val qLabel = if (isAutoQuality) "Auto"
                        else qualities.firstOrNull { it.selected }?.let { if (it.height > 0) "${it.height}p" else "HD" } ?: "Quality"
                        MonochromeActionChip(
                            label = qLabel,
                            active = !isAutoQuality,
                            onClick = { onOpenSheet(PlayerSheetMode.QUALITY) },
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (customConfig.isVisible(PlayerBtnId.MUTE)) {
                        IconButton(onClick = onToggleMute, modifier = Modifier.size(40.dp)) {
                            Icon(
                                uhIconPainter(if (isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24),
                                contentDescription = "Mute",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    IconButton(onClick = { onOpenSheet(PlayerSheetMode.TOOLS_GRID) }, modifier = Modifier.size(40.dp)) {
                        Icon(uhIconPainter(UhIconId.UH_IC_MORE_24), contentDescription = "Tools", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun HudIconPill(iconId: Int, contentDescription: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0x99000000),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(uhIconPainter(iconId), contentDescription = contentDescription, tint = Color.White, modifier = Modifier.size(18.dp))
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
    hudBadge: String?,
) {
    if (errorMessage != null) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xE6000000),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
            modifier = Modifier.padding(24.dp),
        ) {
            Column(modifier = Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Playback Error", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                Text(errorMessage, color = Color.White.copy(alpha = 0.80f), fontSize = 12.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Text(streamUrl.take(80), color = Color.White.copy(alpha = 0.50f), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (isHoldBoosting) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xE0000000),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.40f)),
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 18.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24), contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text("${holdBoostSpeed}x Speed", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    if (isHorizontalSeeking) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xE0000000),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatPlayerTime(horizSeekTargetMs), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(
                    UhPlayerMathHelper.formatSeekDelta(horizSeekTargetMs - horizSeekBaseMs),
                    color = Color.White.copy(alpha = 0.78f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                )
            }
        }
    }
    if (gaugeMode != GaugeMode.NONE && !isHorizontalSeeking) {
        VerticalGestureGauge(
            mode = gaugeMode,
            percent = gaugePercent,
            modifier = Modifier
                .align(if (gaugeMode == GaugeMode.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 24.dp),
        )
    }
    if (hudBadge != null && !isHorizontalSeeking && gaugeMode == GaugeMode.NONE) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xE0000000),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
        ) {
            Text(
                text = hudBadge,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    }
}
