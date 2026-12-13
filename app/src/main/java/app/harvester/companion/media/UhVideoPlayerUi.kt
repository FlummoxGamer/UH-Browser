package app.harvester.companion.media

import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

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
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onSaveCustomConfig: (PlayerUiCustomConfig) -> Unit,
    onAdjustBrightness: (Float) -> Int,
    onAdjustVolume: (Float) -> Int,
    onVideoRectChanged: (android.graphics.Rect) -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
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

    LaunchedEffect(player, isPlaying, isScrubbing, isHorizontalSeeking) {
        while (!isScrubbing && !isHorizontalSeeking) {
            livePosMs = player.currentPosition.coerceAtLeast(0L)
            delay(350L)
        }
    }

    LaunchedEffect(
        hudVisible,
        isPlaying,
        screenLocked,
        activeSheet,
        showCustomizeDialog,
        isScrubbing,
        isHorizontalSeeking,
        isHoldBoosting,
        customConfig.hudTimeoutMs,
    ) {
        if (hudVisible && isPlaying && !screenLocked && activeSheet == PlayerSheetMode.NONE &&
            !showCustomizeDialog && !isScrubbing && !isHorizontalSeeking && !isHoldBoosting
        ) {
            delay(customConfig.hudTimeoutMs.coerceIn(1500L, 10_000L))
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

    val ratio = (videoWidth.toFloat() / videoHeight.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 3.0f)
    val surfaceModifier = when (aspectMode) {
        "stretch", "fill" -> Modifier.fillMaxSize()
        else -> Modifier.fillMaxWidth().aspectRatio(ratio)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
            .pointerInput(
                screenLocked,
                customConfig.doubleTapEnabled,
                customConfig.holdBoostEnabled,
                seekStepSec,
                holdBoostSpeed,
                playbackSpeed,
            ) {
                detectTapGestures(
                    onTap = {
                        if (activeSheet != PlayerSheetMode.NONE) {
                            activeSheet = PlayerSheetMode.NONE
                        } else {
                            hudVisible = !hudVisible
                        }
                    },
                    onDoubleTap = { offset ->
                        if (screenLocked || !customConfig.doubleTapEnabled) return@detectTapGestures
                        val w = containerSize.width.coerceAtLeast(1)
                        val deltaMs = seekStepSec * 1000L
                        when {
                            offset.x < w * 0.33f -> {
                                onSeekRelative(-deltaMs)
                                hudBadge = "-${seekStepSec}s"
                            }
                            offset.x > w * 0.67f -> {
                                onSeekRelative(deltaMs)
                                hudBadge = "+${seekStepSec}s"
                            }
                            else -> onTogglePlay()
                        }
                    },
                    onPress = {
                        if (screenLocked || !customConfig.holdBoostEnabled) return@detectTapGestures
                        val releasedBeforeLongPress = try {
                            withTimeoutOrNull(420L) { tryAwaitRelease() } != null
                        } catch (_: Throwable) {
                            true
                        }
                        if (!releasedBeforeLongPress) {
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
                        val deltaMs = ((totalDragX / w) * spanMs).toLong()
                        val upper = if (durationMs > 0L) durationMs else Long.MAX_VALUE
                        horizSeekTargetMs = (horizSeekBaseMs + deltaMs).coerceIn(0L, upper)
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
        // SurfaceView bound strictly once inside AndroidView factory (never re-bound on update).
        AndroidView(
            modifier = surfaceModifier
                .graphicsLayer(scaleX = zoomScale, scaleY = zoomScale)
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    if (b.width > 16f && b.height > 16f) {
                        onVideoRectChanged(
                            android.graphics.Rect(
                                b.left.roundToInt(),
                                b.top.roundToInt(),
                                b.right.roundToInt(),
                                b.bottom.roundToInt(),
                            ),
                        )
                    }
                },
            factory = { ctx ->
                SurfaceView(ctx).also { sv -> player.setVideoSurfaceView(sv) }
            },
            update = {
                val targetScaleMode = if (aspectMode == "fill") {
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                } else {
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                }
                if (player.videoScalingMode != targetScaleMode) {
                    player.videoScalingMode = targetScaleMode
                }
            },
        )

        if (activeSubtitleText.isNotBlank()) {
            SubtitleOverlayText(
                text = activeSubtitleText,
                config = subtitleConfig,
                inPip = inPip,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = if (inPip) 8.dp else if (hudVisible && !screenLocked) 118.dp else 28.dp),
            )
        }

        if (isBuffering && errorMessage == null) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.8.dp, modifier = Modifier.size(42.dp))
        }

        if (errorMessage != null && !inPip) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xDD11141B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                modifier = Modifier.padding(24.dp),
            ) {
                Column(modifier = Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Playback Error", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(errorMessage, color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(10.dp))
                    Text(streamUrl.take(80), color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (isHoldBoosting && !inPip) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xDD11141B),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 18.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24), contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                    Text("${holdBoostSpeed}x Speed", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (isHorizontalSeeking && !inPip) {
            val delta = horizSeekTargetMs - horizSeekBaseMs
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xDD11141B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(formatPlayerTime(horizSeekTargetMs), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(UhPlayerMathHelper.formatSeekDelta(delta), color = accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
            }
        }

        if (gaugeMode != GaugeMode.NONE && !inPip && !isHorizontalSeeking) {
            VerticalGestureGauge(
                mode = gaugeMode,
                percent = gaugePercent,
                accent = accent,
                modifier = Modifier
                    .align(if (gaugeMode == GaugeMode.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 24.dp),
            )
        }

        if (hudBadge != null && !inPip && !isHorizontalSeeking && gaugeMode == GaugeMode.NONE) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xDD11141B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            ) {
                Text(
                    text = hudBadge.orEmpty(),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }

        // --- Section: MinimalistCinemaHud ---

        if (!inPip) {
            AnimatedVisibility(visible = hudVisible && !isHorizontalSeeking, enter = fadeIn(), exit = fadeOut()) {
                if (screenLocked) {
                    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.CenterStart) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xCC11141B),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        ) {
                            IconButton(onClick = { screenLocked = false }, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_LOCK), contentDescription = "Unlock", tint = Color.White, modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .background(Brush.verticalGradient(listOf(Color(0xC0000000), Color.Transparent)))
                                .statusBarsPadding()
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_BACK_24), contentDescription = "Close", tint = Color.White)
                            }
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val metaParts = buildList {
                                    if (videoWidth > 0 && videoHeight > 0) add("${videoHeight}p")
                                    if (abLoop.isActive) add("A-B Loop")
                                    if (sleepTimer != SleepTimerOption.OFF) {
                                        if (sleepTimer == SleepTimerOption.END_OF_VIDEO) add("Sleep: End")
                                        else if (sleepRemainingSec > 0L) add("Sleep ${(sleepRemainingSec + 59) / 60}m")
                                    }
                                    if (zoomScale > 1.05f) add(UhPlayerMathHelper.formatZoomScale(zoomScale))
                                }
                                Text(
                                    text = if (metaParts.isEmpty()) "UH Player • ${customConfig.preset.label}" else metaParts.joinToString(" • "),
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (customConfig.isVisible(PlayerBtnId.ROTATE)) {
                                IconButton(onClick = onToggleRotate, modifier = Modifier.size(46.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_DEVICE_MOBILE_24), contentDescription = "Rotate", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                            if (customConfig.isVisible(PlayerBtnId.PIP)) {
                                IconButton(onClick = onEnterPip, modifier = Modifier.size(46.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24), contentDescription = "PiP", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                            if (customConfig.isVisible(PlayerBtnId.SHARE)) {
                                IconButton(onClick = onShare, modifier = Modifier.size(46.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_SHARE_24), contentDescription = "Share", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                            IconButton(onClick = { showCustomizeDialog = true }, modifier = Modifier.size(46.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_CUSTOMIZE_24), contentDescription = "Customize Player", tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                        }

                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(26.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(shape = CircleShape, color = Color(0x9911141B), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))) {
                                IconButton(
                                    onClick = { onSeekRelative(-seekStepSec * 1000L); hudBadge = "-${seekStepSec}s" },
                                    modifier = Modifier.size(52.dp),
                                ) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_REPLAY10_24), contentDescription = "-${seekStepSec}s", tint = Color.White, modifier = Modifier.size(26.dp))
                                }
                            }
                            Surface(shape = CircleShape, color = accent, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.3f))) {
                                IconButton(onClick = onTogglePlay, modifier = Modifier.size(64.dp)) {
                                    Icon(
                                        uhIconPainter(if (isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24),
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp),
                                    )
                                }
                            }
                            Surface(shape = CircleShape, color = Color(0x9911141B), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))) {
                                IconButton(
                                    onClick = { onSeekRelative(seekStepSec * 1000L); hudBadge = "+${seekStepSec}s" },
                                    modifier = Modifier.size(52.dp),
                                ) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_FORWARD10_24), contentDescription = "+${seekStepSec}s", tint = Color.White, modifier = Modifier.size(26.dp))
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD4000000))))
                                .navigationBarsPadding()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            val dur = durationMs.coerceAtLeast(1L)
                            val shownPosMs = if (isScrubbing) scrubPosMs else livePosMs
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(formatPlayerTime(shownPosMs), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Slider(
                                    value = (shownPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                                    onValueChange = { frac ->
                                        isScrubbing = true
                                        scrubPosMs = (frac * dur).toLong()
                                    },
                                    onValueChangeFinished = {
                                        livePosMs = scrubPosMs
                                        isScrubbing = false
                                        onSeekTo(scrubPosMs)
                                    },
                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = accent,
                                        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                                    ),
                                )
                                Text(formatPlayerTime(durationMs), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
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
                                    if (customConfig.isVisible(PlayerBtnId.QUALITY)) {
                                        val qualityLabel = if (isAutoQuality) "Auto"
                                        else qualities.firstOrNull { it.selected }?.let { if (it.height > 0) "${it.height}p" else "HD" } ?: "Quality"
                                        GlassActionChip(label = qualityLabel, onClick = { activeSheet = PlayerSheetMode.QUALITY })
                                    }
                                    if (customConfig.isVisible(PlayerBtnId.AUDIO)) {
                                        GlassActionChip(
                                            label = if (audioBoostPercent > 100) "Audio ${audioBoostPercent}%" else "Audio",
                                            onClick = { activeSheet = PlayerSheetMode.AUDIO },
                                        )
                                    }
                                    if (customConfig.isVisible(PlayerBtnId.SUBTITLES)) {
                                        GlassActionChip(
                                            label = if (subtitleConfig.localLabel.isNotBlank() || subtitleTracks.any { it.selected }) "CC On" else "CC",
                                            onClick = { activeSheet = PlayerSheetMode.SUBTITLES },
                                        )
                                    }
                                    if (customConfig.isVisible(PlayerBtnId.ASPECT)) {
                                        GlassActionChip(label = aspectMode.replaceFirstChar { it.uppercase() }, onClick = onCycleAspect)
                                    }
                                    if (customConfig.isVisible(PlayerBtnId.SPEED_TOOLS)) {
                                        GlassActionChip(label = "${playbackSpeed}x", onClick = { activeSheet = PlayerSheetMode.TOOLS })
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (customConfig.isVisible(PlayerBtnId.MUTE)) {
                                        IconButton(onClick = onToggleMute, modifier = Modifier.size(44.dp)) {
                                            Icon(
                                                uhIconPainter(if (isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24),
                                                contentDescription = "Mute",
                                                tint = Color.White,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                    }
                                    if (customConfig.isVisible(PlayerBtnId.LOCK)) {
                                        IconButton(onClick = { screenLocked = true; hudVisible = true }, modifier = Modifier.size(44.dp)) {
                                            Icon(uhIconPainter(UhIconId.UH_IC_LOCK_OPEN), contentDescription = "Lock", tint = Color.White, modifier = Modifier.size(19.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        PlayerModalHost(
            activeSheet = activeSheet,
            accent = accent,
            currentPosMs = player.currentPosition.coerceAtLeast(0L),
            playbackSpeed = playbackSpeed,
            zoomScale = zoomScale,
            qualities = qualities,
            isAutoQuality = isAutoQuality,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            subtitleConfig = subtitleConfig,
            audioBoostEnabled = audioBoostEnabled,
            audioBoostPercent = audioBoostPercent,
            sleepTimer = sleepTimer,
            abLoop = abLoop,
            onDismiss = { activeSheet = PlayerSheetMode.NONE },
            onSelectQuality = onSelectQuality,
            onSelectTrack = onSelectTrack,
            onLoadLocalSubtitle = onLoadLocalSubtitle,
            onClearLocalSubtitle = onClearLocalSubtitle,
            onUpdateSubtitleConfig = onUpdateSubtitleConfig,
            onSetAudioBoostPercent = onSetAudioBoostPercent,
            onSetSpeed = onSetSpeed,
            onSetAbPointA = onSetAbPointA,
            onSetAbPointB = onSetAbPointB,
            onClearAbLoop = onClearAbLoop,
            onSetZoomScale = onSetZoomScale,
            onSelectSleepTimer = onSelectSleepTimer,
            onOpenCustomize = { showCustomizeDialog = true },
        )

        if (showCustomizeDialog) {
            PlayerCustomizeDialog(
                initialConfig = customConfig,
                onSave = { updated ->
                    onSaveCustomConfig(updated)
                    showCustomizeDialog = false
                },
                onDismiss = { showCustomizeDialog = false },
            )
        }
    }
}
