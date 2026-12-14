package app.harvester.companion.media

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
 * Floating pill toolbar anchored directly below the bottom-right corner of the active playing
 * webpage video. Never covers the video frame or interferes with the website's own player UI.
 * Actions: Download (instant quality sheet), PiP, Fullscreen, and Overflow (Hide / Video Options).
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
    var hiddenHostsVersion by remember { mutableStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }

    val sessionKey = "${media.tabId}|${media.pageUrl}"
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

    val shouldShow = !isHtml5Fullscreen &&
        media.isActive &&
        media.hasVideo &&
        media.isPlaying &&
        !media.isNativePlayer &&
        media.updatedAtMs > 0L &&
        videoVisibleInViewport &&
        !isHostHidden &&
        hiddenForSessionKey != sessionKey

    LaunchedEffect(shouldShow) {
        if (!shouldShow) menuExpanded = false
    }

    if (!shouldShow) return

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(240f)
        val maxHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(240f)
        val pillWidthPx = with(density) { 184.dp.toPx() }
        val pillHeightPx = with(density) { 44.dp.toPx() }
        val edgePadPx = with(density) { 12.dp.toPx() }
        val gapBelowVideoPx = with(density) { 8.dp.toPx() }
        val topMinY = with(density) { if (isBarBottom) 12.dp.toPx() else 68.dp.toPx() }
        val bottomMaxY = (maxHeightPx - with(density) { if (isBarBottom) 76.dp.toPx() else 18.dp.toPx() } - pillHeightPx)
            .coerceAtLeast(topMinY)

        // Anchor directly beneath the bottom-right corner of the playing video frame.
        val desiredX = (vRect.right * maxWidthPx - pillWidthPx - with(density) { 4.dp.toPx() })
            .coerceIn(edgePadPx, (maxWidthPx - pillWidthPx - edgePadPx).coerceAtLeast(edgePadPx))
        val desiredY = (vRect.bottom * maxHeightPx + gapBelowVideoPx)
            .coerceIn(topMinY, bottomMaxY)

        Box(
            modifier = Modifier
                .offset { IntOffset(desiredX.roundToInt(), desiredY.roundToInt()) },
        ) {
            AnimatedVisibility(
                visible = true,
                enter = fadeIn() + scaleIn(initialScale = 0.92f),
                exit = fadeOut() + scaleOut(targetScale = 0.92f),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = { activity?.requestWebPipOnly() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24),
                                contentDescription = "Picture-in-Picture",
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = { UhMediaController.toggleFullscreen() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FULLSCREEN_24),
                                contentDescription = "Fullscreen",
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_MORE_24),
                                    contentDescription = "More video options",
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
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
 * Runs from HomeActivity.dispatchTouchEvent so single taps and website player controls
 * (play/pause, seekbar, captions, quality) pass straight through to GeckoView untouched.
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
        val slopPx = 16f * density

        if (ev.pointerCount > 1) {
            resetGestureState(restoreBoost = true)
            return false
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
                verticalAccum = 0f

                if (holdBoostOn && downY > screenH * 0.14f && downY < screenH * 0.84f) {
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
                    mainHandler.postDelayed(task, 440L)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (hypot(dx.toDouble(), dy.toDouble()) > slopPx) {
                    cancelHoldTimer()
                }
                if (isHoldBoosting) return true

                if (!activeVerticalDrag && !activeHorizontalDrag) {
                    val inTopOrBottomSystemZone = downY < screenH * 0.12f || downY > screenH * 0.88f
                    if (!inTopOrBottomSystemZone && swipeBrVolOn && abs(dy) > slopPx && abs(dy) > abs(dx) * 1.4f) {
                        val onLeft = downX < screenW * 0.42f
                        val onRight = downX > screenW * 0.58f
                        if (onLeft || onRight) {
                            activeVerticalDrag = true
                            dragSideBrightness = onLeft
                            lastY = ev.rawY
                        }
                    } else if (!inTopOrBottomSystemZone && swipeSeekOn && abs(dx) > slopPx * 1.3f && abs(dx) > abs(dy) * 1.5f) {
                        activeHorizontalDrag = true
                        val snap = UhMediaController.state.value
                        horizBaseMs = snap.positionMs
                        horizTargetMs = horizBaseMs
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

                // Detect double-tap on outer thirds without blocking single taps on website controls.
                if (ev.actionMasked == MotionEvent.ACTION_UP && doubleTapOn) {
                    val dt = ev.eventTime - downTimeMs
                    val moved = hypot((ev.rawX - downX).toDouble(), (ev.rawY - downY).toDouble())
                    if (dt < 260L && moved < slopPx) {
                        val sinceLastTap = ev.eventTime - lastTapUpTimeMs
                        val tapDist = hypot((ev.rawX - lastTapUpX).toDouble(), (ev.rawY - lastTapUpY).toDouble())
                        val inMiddleBand = ev.rawY > screenH * 0.16f && ev.rawY < screenH * 0.84f
                        if (sinceLastTap in 40L..300L && tapDist < 56f * density && inMiddleBand) {
                            val stepSec = SettingsPrefs.getInt(activity, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, 10)
                                .coerceIn(5, 30)
                            when {
                                ev.rawX < screenW * 0.34f -> {
                                    UhMediaController.seekRelative(-stepSec.toLong())
                                    showTransientBadge("-${stepSec}s")
                                    lastTapUpTimeMs = 0L
                                }
                                ev.rawX > screenW * 0.66f -> {
                                    UhMediaController.seekRelative(stepSec.toLong())
                                    showTransientBadge("+${stepSec}s")
                                    lastTapUpTimeMs = 0L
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
        mainHandler.postDelayed(r, 950L)
    }

    private fun scheduleClearGauge() {
        mainHandler.postDelayed({
            if (!activeVerticalDrag) {
                _hudState.value = _hudState.value.copy(gaugeMode = GaugeMode.NONE)
            }
        }, 800L)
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
 * Purely visual, non-interactive feedback overlay for webpage fullscreen gestures.
 */
@Composable
fun UhWebFullscreenGestureHud(isHtml5Fullscreen: Boolean) {
    if (!isHtml5Fullscreen) return
    val hud by UhWebFullscreenGestureController.hudState.collectAsState()
    val accent = MaterialTheme.colorScheme.primary

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        hud.holdBoostLabel?.let { lbl ->
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xDD11141B),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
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
                    Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24), contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                    Text(lbl, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        hud.seekPreviewMs?.let { targetMs ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xDD11141B),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(formatPlayerTime(targetMs), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(UhPlayerMathHelper.formatSeekDelta(hud.seekDeltaMs), color = accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
            }
        }

        if (hud.gaugeMode != GaugeMode.NONE && hud.seekPreviewMs == null) {
            VerticalGestureGauge(
                mode = hud.gaugeMode,
                percent = hud.gaugePercent,
                accent = accent,
                modifier = Modifier
                    .align(if (hud.gaugeMode == GaugeMode.BRIGHTNESS) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 24.dp),
            )
        }

        hud.badgeText?.let { badge ->
            if (hud.seekPreviewMs == null && hud.gaugeMode == GaugeMode.NONE) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xDD11141B),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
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
