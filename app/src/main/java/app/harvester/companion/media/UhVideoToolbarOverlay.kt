package app.harvester.companion.media

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.HomeActivity
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.core.downloads.UhMediaStreamDownloader
import app.harvester.companion.settings.video.VideoOptionsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// --- Section: FloatingWebVideoToolbar ---

/**
 * Always-translucent, theme-adaptive neutral monochrome floating Video Toolbar.
 * - Appears when a webpage video is playing OR recently tapped/interacted with.
 * - Hides automatically while the page is scrolling and reappears smoothly when scroll settles.
 * - Follows the active video smoothly with spring animation AND supports free hold-and-drag
 *   repositioning anywhere within safe viewport bounds.
 * - 3-dot overflow exposes Playback Speed, Mute/Unmute, Background Audio Only, Reset Position,
 *   Hide for this video, Hide on host, and Video Options.
 */
@Composable
fun UhWebVideoToolbar(
    tabUrl: String,
    isBarBottom: Boolean,
    isHtml5Fullscreen: Boolean,
) {
    val context = LocalContext.current
    val activity = context as? HomeActivity
    val media by UhMediaController.state.collectAsState()

    val currentHost = remember(tabUrl, media.pageUrl) {
        val raw = tabUrl.ifBlank { media.pageUrl }
        runCatching { URI(raw).host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.") }.getOrDefault("")
    }

    var hiddenForSessionKey by remember { mutableStateOf("") }
    var hiddenHostsVersion by remember { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }

    val sessionKey = "${media.tabId}|${media.pageUrl}"
    var hasUserDragged by remember(sessionKey) { mutableStateOf(false) }
    var dragPosX by remember(sessionKey) { mutableFloatStateOf(0f) }
    var dragPosY by remember(sessionKey) { mutableFloatStateOf(0f) }

    val isHostHidden = remember(currentHost, hiddenHostsVersion) {
        currentHost.isNotBlank() &&
            currentHost in SettingsPrefs.getStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS)
    }

    val vRect = media.videoRect
    val videoVisibleInViewport = vRect != null &&
        vRect.bottom > 0.06f &&
        vRect.top < 0.94f &&
        (vRect.right - vRect.left) > 0.14f &&
        (vRect.bottom - vRect.top) > 0.08f

    var interactionWindowActive by remember(sessionKey) { mutableStateOf(false) }
    LaunchedEffect(media.interactedAtMs, media.isPlaying, menuExpanded) {
        if (media.interactedAtMs <= 0L) {
            interactionWindowActive = false
            return@LaunchedEffect
        }
        val remaining = 12_000L - (System.currentTimeMillis() - media.interactedAtMs)
        if (remaining > 0L) {
            interactionWindowActive = true
            if (!media.isPlaying && !menuExpanded) {
                delay(remaining)
                interactionWindowActive = false
            }
        } else {
            interactionWindowActive = menuExpanded
        }
    }

    val shouldShow = !isHtml5Fullscreen &&
        media.isActive &&
        media.hasVideo &&
        !media.isNativePlayer &&
        media.updatedAtMs > 0L &&
        (media.isPlaying || interactionWindowActive || menuExpanded) &&
        !media.isScrolling &&
        videoVisibleInViewport &&
        !isHostHidden &&
        hiddenForSessionKey != sessionKey

    LaunchedEffect(shouldShow) {
        if (!shouldShow) menuExpanded = false
    }

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val pillBg = if (isDark) Color(0xB8121212) else Color(0xD9FFFFFF)
    val pillFg = if (isDark) Color.White else Color(0xFF111111)
    val pillBorder = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.14f)

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(240f)
        val maxHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(240f)
        val pillWidthPx = with(density) { 176.dp.toPx() }
        val pillHeightPx = with(density) { 42.dp.toPx() }
        val edgePadPx = with(density) { 12.dp.toPx() }
        val gapBelowVideoPx = with(density) { 8.dp.toPx() }
        val topMinY = with(density) { if (isBarBottom) 12.dp.toPx() else 68.dp.toPx() }
        val bottomMaxY = (maxHeightPx - with(density) { if (isBarBottom) 76.dp.toPx() else 18.dp.toPx() } - pillHeightPx)
            .coerceAtLeast(topMinY)
        val maxClampX = (maxWidthPx - pillWidthPx - edgePadPx).coerceAtLeast(edgePadPx)

        val autoX = if (vRect != null) {
            (vRect.right * maxWidthPx - pillWidthPx - with(density) { 4.dp.toPx() })
                .coerceIn(edgePadPx, maxClampX)
        } else {
            maxClampX
        }
        val autoY = if (vRect != null) {
            (vRect.bottom * maxHeightPx + gapBelowVideoPx)
                .coerceIn(topMinY, bottomMaxY)
        } else {
            bottomMaxY
        }

        val targetOffset = if (hasUserDragged) {
            IntOffset(
                dragPosX.coerceIn(edgePadPx, maxClampX).roundToInt(),
                dragPosY.coerceIn(topMinY, bottomMaxY).roundToInt(),
            )
        } else {
            IntOffset(autoX.roundToInt(), autoY.roundToInt())
        }

        val animatedOffset by animateIntOffsetAsState(
            targetValue = targetOffset,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "video_toolbar_offset",
        )

        val renderOffset = if (hasUserDragged) targetOffset else animatedOffset

        val latestAutoX by rememberUpdatedState(autoX)
        val latestAutoY by rememberUpdatedState(autoY)

        Box(
            modifier = Modifier.offset { renderOffset },
        ) {
            AnimatedVisibility(
                visible = shouldShow,
                enter = fadeIn() + scaleIn(initialScale = 0.92f),
                exit = fadeOut() + scaleOut(targetScale = 0.92f),
            ) {
                Surface(
                    shape = RoundedCornerShape(21.dp),
                    color = pillBg,
                    contentColor = pillFg,
                    border = BorderStroke(1.dp, pillBorder),
                    shadowElevation = 6.dp,
                    modifier = Modifier.pointerInput(sessionKey, maxClampX, topMinY, bottomMaxY) {
                        detectDragGestures(
                            onDragStart = {
                                if (!hasUserDragged) {
                                    dragPosX = latestAutoX
                                    dragPosY = latestAutoY
                                    hasUserDragged = true
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragPosX = (dragPosX + dragAmount.x).coerceIn(edgePadPx, maxClampX)
                                dragPosY = (dragPosY + dragAmount.y).coerceIn(topMinY, bottomMaxY)
                            },
                        )
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                UhMediaStreamDownloader.promptDownloadFromMedia(
                                    context = context,
                                    media = media,
                                    pageUrl = tabUrl.ifBlank { media.pageUrl },
                                )
                            },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                                contentDescription = "Download video",
                                tint = pillFg,
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        IconButton(
                            onClick = { activity?.requestWebPipOnly() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24),
                                contentDescription = "Picture-in-Picture",
                                tint = pillFg,
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        IconButton(
                            onClick = { UhMediaController.toggleFullscreen() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FULLSCREEN_24),
                                contentDescription = "Fullscreen",
                                tint = pillFg,
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_MORE_24),
                                    contentDescription = "More video controls",
                                    tint = pillFg,
                                    modifier = Modifier.size(19.dp),
                                )
                            }

                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Playback Speed",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { rate ->
                                            val active = abs(media.playbackRate - rate) < 0.05f
                                            val chipBg = if (active) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                                            }
                                            val chipFg = if (active) {
                                                MaterialTheme.colorScheme.surface
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(chipBg)
                                                    .clickable {
                                                        UhMediaController.setPlaybackRate(rate)
                                                        menuExpanded = false
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                            ) {
                                                Text(
                                                    text = if (rate == 1.0f) "1x" else "${rate}x",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = chipFg,
                                                )
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                DropdownMenuItem(
                                    text = { Text(if (media.isMuted) "Unmute video" else "Mute video") },
                                    leadingIcon = {
                                        Icon(
                                            painter = uhIconPainter(
                                                if (media.isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24,
                                            ),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        UhMediaController.toggleMute()
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(if (media.audioOnly) "Exit background audio mode" else "Background audio only")
                                    },
                                    leadingIcon = {
                                        Icon(
                                            painter = uhIconPainter(UhIconId.UH_IC_VIDEO_AUDIO_24),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        UhMediaController.toggleAudioOnly()
                                    },
                                )
                                if (hasUserDragged) {
                                    DropdownMenuItem(
                                        text = { Text("Reset toolbar position") },
                                        onClick = {
                                            menuExpanded = false
                                            hasUserDragged = false
                                        },
                                    )
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                DropdownMenuItem(
                                    text = { Text("Hide for this video") },
                                    onClick = {
                                        menuExpanded = false
                                        hiddenForSessionKey = sessionKey
                                    },
                                )
                                if (currentHost.isNotBlank()) {
                                    DropdownMenuItem(
                                        text = { Text("Hide on $currentHost") },
                                        onClick = {
                                            menuExpanded = false
                                            val updated = SettingsPrefs
                                                .getStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS)
                                                .toMutableSet()
                                            updated.add(currentHost)
                                            SettingsPrefs.setStringSet(
                                                context,
                                                SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS,
                                                updated,
                                            )
                                            hiddenHostsVersion++
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Video Options") },
                                    onClick = {
                                        menuExpanded = false
                                        context.startActivity(Intent(context, VideoOptionsActivity::class.java))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- Section: NonInvasiveWebFullscreenGestures ---

internal data class WebFsGestureHudState(
    val badgeText: String? = null,
    val holdBoostLabel: String? = null,
    val gaugeMode: GaugeMode = GaugeMode.NONE,
    val gaugePercent: Int = 50,
    val seekPreviewMs: Long? = null,
    val seekDeltaMs: Long = 0L,
)

/**
 * Non-invasive touch gesture observer for webpage HTML5 fullscreen videos.
 * Dispatches a synthetic ACTION_CANCEL to the underlying browser surface the moment
 * a vertical drag, horizontal drag, or hold-boost claims ownership so GeckoView's
 * touch/click state machine never locks up after gestures.
 */
object UhWebFullscreenGestureController {

    private val _hudState = MutableStateFlow(WebFsGestureHudState())
    internal val hudState: StateFlow<WebFsGestureHudState> = _hudState.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var clearBadgeRunnable: Runnable? = null
    private var holdBoostRunnable: Runnable? = null

    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var downTimeMs = 0L
    private var lastTapUpTimeMs = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f

    private var activeVerticalDrag = false
    private var activeHorizontalDrag = false
    private var isHoldBoosting = false
    private var cancelledUnderlying = false
    private var preBoostRate = 1f
    private var dragSideBrightness = false
    private var verticalAccum = 0f
    private var horizBaseMs = 0L
    private var horizTargetMs = 0L

    fun onDispatchTouchEvent(
        activity: HomeActivity,
        ev: MotionEvent,
        isHtml5Fullscreen: Boolean,
        isInPipMode: Boolean,
        onCancelUnderlyingTouch: ((MotionEvent) -> Unit)? = null,
    ): Boolean {
        if (!isHtml5Fullscreen || isInPipMode) {
            if (isHoldBoosting || activeVerticalDrag || activeHorizontalDrag) {
                resetGestureState(restoreBoost = true)
            }
            return false
        }

        val doubleTapOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, true)
        val holdBoostOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, true)
        val swipeBrVolOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL, true)
        val swipeSeekOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK, false)
        if (!doubleTapOn && !holdBoostOn && !swipeBrVolOn && !swipeSeekOn) return false

        val metrics = activity.resources.displayMetrics
        val density = metrics.density.coerceAtLeast(1f)
        val screenW = metrics.widthPixels.coerceAtLeast(1).toFloat()
        val screenH = metrics.heightPixels.coerceAtLeast(1).toFloat()
        val slopPx = 18f * density

        if (ev.pointerCount > 1) {
            resetGestureState(restoreBoost = true)
            return false
        }

        fun emitCancelOnce(source: MotionEvent) {
            if (cancelledUnderlying) return
            cancelledUnderlying = true
            val cancelEv = MotionEvent.obtain(source).apply { action = MotionEvent.ACTION_CANCEL }
            try {
                onCancelUnderlyingTouch?.invoke(cancelEv)
            } finally {
                cancelEv.recycle()
            }
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelHoldTimer()
                downX = ev.rawX
                downY = ev.rawY
                lastY = downY
                downTimeMs = ev.eventTime
                activeVerticalDrag = false
                activeHorizontalDrag = false
                cancelledUnderlying = false
                verticalAccum = 0f

                if (holdBoostOn && downY > screenH * 0.18f && downY < screenH * 0.80f) {
                    val boostSpeed = SettingsPrefs.getString(activity, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, "2.0")
                        .toFloatOrNull()?.coerceIn(1.25f, 3.0f) ?: 2.0f
                    val task = Runnable {
                        val snap = UhMediaController.state.value
                        if (snap.isPlaying && !activeVerticalDrag && !activeHorizontalDrag) {
                            preBoostRate = snap.playbackRate.coerceIn(0.25f, 3.0f)
                            isHoldBoosting = true
                            UhMediaController.setPlaybackRate(boostSpeed)
                            _hudState.value = _hudState.value.copy(holdBoostLabel = "${boostSpeed}x Speed")
                        }
                    }
                    holdBoostRunnable = task
                    mainHandler.postDelayed(task, 460L)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                    cancelHoldTimer()
                }
                if (isHoldBoosting) {
                    emitCancelOnce(ev)
                    return true
                }

                if (!activeVerticalDrag && !activeHorizontalDrag) {
                    val inTopOrBottomControlBand = downY < screenH * 0.16f || downY > screenH * 0.82f
                    if (!inTopOrBottomControlBand && swipeBrVolOn && abs(dy) > slopPx && abs(dy) > abs(dx) * 1.5f) {
                        val onLeft = downX < screenW * 0.36f
                        val onRight = downX > screenW * 0.64f
                        if (onLeft || onRight) {
                            activeVerticalDrag = true
                            dragSideBrightness = onLeft
                            lastY = ev.rawY
                            emitCancelOnce(ev)
                        }
                    } else if (!inTopOrBottomControlBand && swipeSeekOn && abs(dx) > slopPx * 1.4f && abs(dx) > abs(dy) * 1.6f) {
                        activeHorizontalDrag = true
                        val snap = UhMediaController.state.value
                        horizBaseMs = snap.positionMs
                        horizTargetMs = horizBaseMs
                        emitCancelOnce(ev)
                    }
                }

                if (activeVerticalDrag) {
                    val stepDy = ev.rawY - lastY
                    lastY = ev.rawY
                    verticalAccum += -stepDy / screenH
                    if (abs(verticalAccum) >= 0.025f) {
                        val delta = verticalAccum
                        verticalAccum = 0f
                        val pct = if (dragSideBrightness) adjustBrightness(activity, delta) else adjustVolume(activity, delta)
                        _hudState.value = _hudState.value.copy(
                            gaugeMode = if (dragSideBrightness) GaugeMode.BRIGHTNESS else GaugeMode.VOLUME,
                            gaugePercent = pct,
                        )
                    }
                    return true
                }

                if (activeHorizontalDrag) {
                    val snap = UhMediaController.state.value
                    val spanMs = if (snap.durationMs > 0L) snap.durationMs.coerceAtMost(180_000L) else 90_000L
                    val deltaMs = ((dx / screenW) * spanMs).toLong()
                    val upper = if (snap.durationMs > 0L) snap.durationMs else Long.MAX_VALUE
                    horizTargetMs = (horizBaseMs + deltaMs).coerceIn(0L, upper)
                    _hudState.value = _hudState.value.copy(
                        seekPreviewMs = horizTargetMs,
                        seekDeltaMs = horizTargetMs - horizBaseMs,
                    )
                    return true
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelHoldTimer()
                if (isHoldBoosting) {
                    isHoldBoosting = false
                    emitCancelOnce(ev)
                    UhMediaController.setPlaybackRate(preBoostRate)
                    _hudState.value = _hudState.value.copy(holdBoostLabel = null)
                    return true
                }
                if (activeVerticalDrag) {
                    activeVerticalDrag = false
                    scheduleClearGauge()
                    return true
                }
                if (activeHorizontalDrag) {
                    activeHorizontalDrag = false
                    if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        UhMediaController.seekTo(horizTargetMs)
                    }
                    _hudState.value = _hudState.value.copy(seekPreviewMs = null, seekDeltaMs = 0L)
                    return true
                }

                // Double-tap on outer edges without interfering with single taps on site player controls.
                if (ev.actionMasked == MotionEvent.ACTION_UP && doubleTapOn) {
                    val dt = ev.eventTime - downTimeMs
                    val moved = hypot((ev.rawX - downX).toDouble(), (ev.rawY - downY).toDouble())
                    if (dt < 250L && moved < slopPx) {
                        val sinceLastTap = ev.eventTime - lastTapUpTimeMs
                        val tapDist = hypot((ev.rawX - lastTapUpX).toDouble(), (ev.rawY - lastTapUpY).toDouble())
                        val inMiddleBand = ev.rawY > screenH * 0.18f && ev.rawY < screenH * 0.80f
                        if (sinceLastTap in 40L..290L && tapDist < 52f * density && inMiddleBand) {
                            val stepSec = SettingsPrefs.getInt(activity, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, 10)
                                .coerceIn(5, 30)
                            when {
                                ev.rawX < screenW * 0.30f -> {
                                    emitCancelOnce(ev)
                                    UhMediaController.seekRelative(-stepSec.toLong())
                                    showTransientBadge("-${stepSec}s")
                                    lastTapUpTimeMs = 0L
                                    return true
                                }
                                ev.rawX > screenW * 0.70f -> {
                                    emitCancelOnce(ev)
                                    UhMediaController.seekRelative(stepSec.toLong())
                                    showTransientBadge("+${stepSec}s")
                                    lastTapUpTimeMs = 0L
                                    return true
                                }
                            }
                        } else {
                            lastTapUpTimeMs = ev.eventTime
                            lastTapUpX = ev.rawX
                            lastTapUpY = ev.rawY
                        }
                    }
                }
                return false
            }
        }
        return false
    }

    private fun showTransientBadge(text: String) {
        clearBadgeRunnable?.let { mainHandler.removeCallbacks(it) }
        _hudState.value = _hudState.value.copy(badgeText = text)
        val r = Runnable { _hudState.value = _hudState.value.copy(badgeText = null) }
        clearBadgeRunnable = r
        mainHandler.postDelayed(r, 900L)
    }

    private fun scheduleClearGauge() {
        mainHandler.postDelayed({
            if (!activeVerticalDrag) {
                _hudState.value = _hudState.value.copy(gaugeMode = GaugeMode.NONE)
            }
        }, 780L)
    }

    private fun cancelHoldTimer() {
        holdBoostRunnable?.let { mainHandler.removeCallbacks(it) }
        holdBoostRunnable = null
    }

    private fun resetGestureState(restoreBoost: Boolean) {
        cancelHoldTimer()
        if (restoreBoost && isHoldBoosting) {
            UhMediaController.setPlaybackRate(preBoostRate)
        }
        isHoldBoosting = false
        activeVerticalDrag = false
        activeHorizontalDrag = false
        cancelledUnderlying = false
        _hudState.value = WebFsGestureHudState()
    }

    private fun adjustBrightness(activity: HomeActivity, delta: Float): Int {
        val lp = activity.window.attributes
        val current = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.5f
        val next = (current + delta).coerceIn(0.02f, 1f)
        lp.screenBrightness = next
        activity.window.attributes = lp
        return (next * 100f).roundToInt()
    }

    private fun adjustVolume(activity: HomeActivity, delta: Float): Int {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val next = (cur + (delta * max).roundToInt()).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
        return ((next.toFloat() / max.toFloat()) * 100f).roundToInt()
    }
}

/**
 * Pure monochrome visual feedback overlay for webpage fullscreen gestures.
 */
@Composable
fun UhWebFullscreenGestureHud(isHtml5Fullscreen: Boolean) {
    if (!isHtml5Fullscreen) return
    val hud by UhWebFullscreenGestureController.hudState.collectAsState()

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        hud.holdBoostLabel?.let { lbl ->
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xCC000000),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 18.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24), contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Text(lbl, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        hud.seekPreviewMs?.let { targetMs ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xCC000000),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(formatPlayerTime(targetMs), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(UhPlayerMathHelper.formatSeekDelta(hud.seekDeltaMs), color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.Medium, fontSize = 12.sp)
                }
            }
        }

        if (hud.gaugeMode != GaugeMode.NONE && hud.seekPreviewMs == null) {
            VerticalGestureGauge(
                mode = hud.gaugeMode,
                percent = hud.gaugePercent,
                modifier = Modifier
                    .align(if (hud.gaugeMode == GaugeMode.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 24.dp),
            )
        }

        hud.badgeText?.let { badge ->
            if (hud.seekPreviewMs == null && hud.gaugeMode == GaugeMode.NONE) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xCC000000),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                ) {
                    Text(
                        text = badge,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}
