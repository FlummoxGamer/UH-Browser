package app.harvester.companion.media

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.HomeActivity
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.browser.BrowserOverlayTracker
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// --- Section: WebFullscreenGestureController ---

internal data class WebFsGestureHudState(
    val badgeText: String? = null,
    val holdBoostLabel: String? = null,
    val gaugeMode: GaugeMode = GaugeMode.NONE,
    val gaugePercent: Int = 50,
    val gaugeMaxPercent: Int = 100,
    val gaugeSeq: Long = 0L,
    val seekPreviewMs: Long? = null,
    val seekDeltaMs: Long = 0L,
    val isTouchLocked: Boolean = false,
    val quickPillVisible: Boolean = true,
    val quickPillPokeSeq: Long = 0L,
)

/**
 * Non-invasive touch and hardware-key gesture controller for webpage HTML5 fullscreen videos.
 * Supports two-finger pinch (Fit <-> Fill), smooth continuous left/right vertical swipes for real
 * brightness (0..100%) and unified volume + speaker-safe boost (0..200%), hardware Volume Up/Down
 * boost stepping past system max, outer-edge double-tap skip, hold-to-boost, and horizontal seek.
 */
object UhWebFullscreenGestureController {

    private val _hudState = MutableStateFlow(WebFsGestureHudState())
    internal val hudState: StateFlow<WebFsGestureHudState> = _hudState.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var clearBadgeRunnable: Runnable? = null
    private var clearGaugeRunnable: Runnable? = null
    private var holdBoostRunnable: Runnable? = null

    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var lastTapUpTimeMs = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f

    private var activeVerticalDrag = false
    private var activeHorizontalDrag = false
    private var isHoldBoosting = false
    private var isPinching = false
    private var pinchStartSpan = 0f
    private var pinchHandled = false
    private var cancelledUnderlying = false
    private var preBoostRate = 1f
    private var dragSideBrightness = false
    private var dragStartY = 0f
    private var dragStartPercent = 50
    private var lastAppliedGaugePercent = -1
    private var horizBaseMs = 0L
    private var horizTargetMs = 0L

    @Volatile
    private var webOverlayTouchActive = false

    @Volatile
    private var composeFsOverlayActive = false

    fun setWebOverlayTouchActive(active: Boolean) {
        webOverlayTouchActive = active
        if (active && (isHoldBoosting || activeVerticalDrag || activeHorizontalDrag || isPinching)) {
            resetGestureState(restoreBoost = true, clearLock = false)
        }
    }

    fun setComposeFsOverlayActive(active: Boolean) {
        composeFsOverlayActive = active
        if (active && (isHoldBoosting || activeVerticalDrag || activeHorizontalDrag || isPinching)) {
            resetGestureState(restoreBoost = true, clearLock = false)
        }
    }

    fun onFullscreenExited() {
        webOverlayTouchActive = false
        composeFsOverlayActive = false
        resetGestureState(restoreBoost = true, clearLock = true)
    }

    fun setTouchLocked(locked: Boolean) {
        if (locked) {
            resetGestureState(restoreBoost = true, clearLock = false)
        }
        _hudState.value = _hudState.value.copy(
            isTouchLocked = locked,
            quickPillVisible = !locked,
            quickPillPokeSeq = _hudState.value.quickPillPokeSeq + 1L,
        )
        showTransientBadge(if (locked) "Screen Locked" else "Unlocked")
    }

    fun pokeQuickPill() {
        val cur = _hudState.value
        if (cur.isTouchLocked) return
        _hudState.value = cur.copy(
            quickPillVisible = true,
            quickPillPokeSeq = cur.quickPillPokeSeq + 1L,
        )
    }

    fun hideQuickPill() {
        val cur = _hudState.value
        if (!cur.quickPillVisible) return
        _hudState.value = cur.copy(quickPillVisible = false)
    }

    fun showBadge(text: String) {
        showTransientBadge(text)
    }

    fun onHardwareVolumeKey(activity: HomeActivity, directionUp: Boolean): Boolean {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val snap = UhMediaController.state.value
        val boostAllowed = snap.audioBoostSupported &&
            SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED, true)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        val curBoost = snap.audioBoostPercent.coerceIn(100, 200)

        val resultingPct = if (directionUp) {
            if (cur < max) {
                val nextIdx = (cur + 1).coerceAtMost(max)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, nextIdx, 0)
                ((nextIdx.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            } else if (boostAllowed) {
                val nextBoost = (curBoost + 10).coerceAtMost(200)
                if (nextBoost != curBoost) UhMediaController.setWebAudioBoost(nextBoost)
                nextBoost
            } else {
                100
            }
        } else {
            if (curBoost > 100) {
                val nextBoost = (curBoost - 10).coerceAtLeast(100)
                UhMediaController.setWebAudioBoost(nextBoost)
                nextBoost
            } else {
                val nextIdx = (cur - 1).coerceAtLeast(0)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, nextIdx, 0)
                ((nextIdx.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            }
        }

        val curHud = _hudState.value
        _hudState.value = curHud.copy(
            gaugeMode = GaugeMode.VOLUME,
            gaugePercent = resultingPct,
            gaugeMaxPercent = if (boostAllowed || resultingPct > 100) 200 else 100,
            gaugeSeq = curHud.gaugeSeq + 1L,
        )
        scheduleClearGauge()
        return true
    }

    fun onDispatchTouchEvent(
        activity: HomeActivity,
        ev: MotionEvent,
        isHtml5Fullscreen: Boolean,
        isInPipMode: Boolean,
        onCancelUnderlyingTouch: ((MotionEvent) -> Unit)? = null,
    ): Boolean {
        if (!isHtml5Fullscreen || isInPipMode) {
            if (isHoldBoosting || activeVerticalDrag || activeHorizontalDrag || isPinching || _hudState.value.isTouchLocked) {
                resetGestureState(restoreBoost = true, clearLock = true)
            }
            return false
        }

        // While Touch Lock is active, Compose's full-screen shield handles all taps & unlock UI.
        if (_hudState.value.isTouchLocked) {
            return false
        }

        // Strict overlay priority: never trigger brightness/volume/seek/pinch/hold gestures
        // when any Compose sheet/dialog/menu, expanded fullscreen strip, or webpage DOM popup is active.
        val overlayActive = BrowserOverlayTracker.hasBlockingOverlay.value ||
            composeFsOverlayActive ||
            webOverlayTouchActive
        if (overlayActive) {
            if (isHoldBoosting || activeVerticalDrag || activeHorizontalDrag || isPinching) {
                resetGestureState(restoreBoost = true, clearLock = false)
            }
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                webOverlayTouchActive = false
            }
            return false
        }

        val doubleTapOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, true)
        val holdBoostOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, true)
        val swipeBrVolOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL, true)
        val swipeSeekOn = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK, false)

        val metrics = activity.resources.displayMetrics
        val density = metrics.density.coerceAtLeast(1f)
        val screenW = metrics.widthPixels.coerceAtLeast(1).toFloat()
        val screenH = metrics.heightPixels.coerceAtLeast(1).toFloat()
        val slopPx = 18f * density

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

        // Two-finger pinch toggles Fit <-> Fill cleanly without breaking webpage touch tracking.
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount == 2) {
                    cancelHoldTimer()
                    if (isHoldBoosting) {
                        isHoldBoosting = false
                        UhMediaController.setPlaybackRate(preBoostRate, persistPreference = false)
                        _hudState.value = _hudState.value.copy(holdBoostLabel = null)
                    }
                    activeVerticalDrag = false
                    activeHorizontalDrag = false
                    isPinching = true
                    pinchHandled = false
                    pinchStartSpan = pointerSpan(ev)
                    return false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPinching && ev.pointerCount >= 2) {
                    val span = pointerSpan(ev)
                    if (!pinchHandled && pinchStartSpan > 24f * density) {
                        val ratio = span / pinchStartSpan
                        if (ratio >= 1.18f) {
                            pinchHandled = true
                            emitCancelOnce(ev)
                            UhMediaController.setAspectMode("fill")
                            showTransientBadge("Fill")
                            return true
                        } else if (ratio <= 0.85f) {
                            pinchHandled = true
                            emitCancelOnce(ev)
                            UhMediaController.setAspectMode("fit")
                            showTransientBadge("Fit")
                            return true
                        }
                    }
                    return pinchHandled
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (isPinching && ev.pointerCount <= 2) {
                    val consumed = pinchHandled
                    isPinching = false
                    pinchStartSpan = 0f
                    pinchHandled = false
                    return consumed
                }
            }
        }

        if (ev.pointerCount > 1 || isPinching) {
            return pinchHandled
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelHoldTimer()
                pokeQuickPill()
                downX = ev.rawX
                downY = ev.rawY
                downTimeMs = ev.eventTime
                activeVerticalDrag = false
                activeHorizontalDrag = false
                cancelledUnderlying = false

                if (holdBoostOn && downY > screenH * 0.18f && downY < screenH * 0.80f) {
                    val boostSpeed = SettingsPrefs.getString(activity, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, "2.0")
                        .toFloatOrNull()?.coerceIn(1.25f, 3.0f) ?: 2.0f
                    val task = Runnable {
                        val snap = UhMediaController.state.value
                        if (snap.isPlaying && !activeVerticalDrag && !activeHorizontalDrag && !isPinching) {
                            preBoostRate = snap.playbackRate.coerceIn(0.25f, 3.0f)
                            isHoldBoosting = true
                            UhMediaController.setPlaybackRate(boostSpeed, persistPreference = false)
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
                    val inTopOrBottomControlBand = downY < screenH * 0.18f || downY > screenH * 0.82f
                    if (!inTopOrBottomControlBand && swipeBrVolOn && abs(dy) > slopPx && abs(dy) > abs(dx) * 1.5f) {
                        val onLeft = downX < screenW * 0.22f
                        val onRight = downX > screenW * 0.78f
                        if (onLeft || onRight) {
                            activeVerticalDrag = true
                            dragSideBrightness = onLeft
                            dragStartY = ev.rawY
                            dragStartPercent = if (onLeft) {
                                readCurrentBrightnessPercent(activity)
                            } else {
                                readUnifiedVolumePercent(activity)
                            }
                            lastAppliedGaugePercent = dragStartPercent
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
                    val snap = UhMediaController.state.value
                    val boostAllowed = !dragSideBrightness &&
                        snap.audioBoostSupported &&
                        SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED, true)
                    val maxRange = if (dragSideBrightness) 100f else if (boostAllowed) 200f else 100f
                    val travelPx = (screenH * 0.58f).coerceAtLeast(180f)
                    val totalDragY = ev.rawY - dragStartY
                    val target = (dragStartPercent + (-totalDragY / travelPx) * maxRange)
                        .roundToInt()
                        .coerceIn(if (dragSideBrightness) 1 else 0, maxRange.toInt())
                    if (target != lastAppliedGaugePercent) {
                        lastAppliedGaugePercent = target
                        val appliedPct = if (dragSideBrightness) {
                            setAbsoluteBrightnessPercent(activity, target)
                        } else {
                            setUnifiedVolumePercent(activity, target, boostAllowed)
                        }
                        val curHud = _hudState.value
                        _hudState.value = curHud.copy(
                            gaugeMode = if (dragSideBrightness) GaugeMode.BRIGHTNESS else GaugeMode.VOLUME,
                            gaugePercent = appliedPct,
                            gaugeMaxPercent = maxRange.toInt(),
                            gaugeSeq = curHud.gaugeSeq + 1L,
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
                isPinching = false
                pinchStartSpan = 0f
                pinchHandled = false
                if (isHoldBoosting) {
                    isHoldBoosting = false
                    emitCancelOnce(ev)
                    UhMediaController.setPlaybackRate(preBoostRate, persistPreference = false)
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

                // Outer-edge double-tap seek only (never intercepts center single/double taps).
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

    private fun pointerSpan(ev: MotionEvent): Float {
        if (ev.pointerCount < 2) return 0f
        val dx = ev.getX(0) - ev.getX(1)
        val dy = ev.getY(0) - ev.getY(1)
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    private fun showTransientBadge(text: String) {
        clearBadgeRunnable?.let { mainHandler.removeCallbacks(it) }
        _hudState.value = _hudState.value.copy(badgeText = text)
        val r = Runnable { _hudState.value = _hudState.value.copy(badgeText = null) }
        clearBadgeRunnable = r
        mainHandler.postDelayed(r, 950L)
    }

    private fun scheduleClearGauge() {
        clearGaugeRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!activeVerticalDrag) {
                _hudState.value = _hudState.value.copy(gaugeMode = GaugeMode.NONE)
            }
        }
        clearGaugeRunnable = r
        mainHandler.postDelayed(r, 950L)
    }

    private fun cancelHoldTimer() {
        holdBoostRunnable?.let { mainHandler.removeCallbacks(it) }
        holdBoostRunnable = null
    }

    private fun resetGestureState(restoreBoost: Boolean, clearLock: Boolean) {
        cancelHoldTimer()
        clearGaugeRunnable?.let { mainHandler.removeCallbacks(it) }
        clearBadgeRunnable?.let { mainHandler.removeCallbacks(it) }
        if (restoreBoost && isHoldBoosting) {
            UhMediaController.setPlaybackRate(preBoostRate, persistPreference = false)
        }
        isHoldBoosting = false
        activeVerticalDrag = false
        activeHorizontalDrag = false
        isPinching = false
        pinchStartSpan = 0f
        pinchHandled = false
        cancelledUnderlying = false
        val keepLock = if (clearLock) false else _hudState.value.isTouchLocked
        _hudState.value = WebFsGestureHudState(isTouchLocked = keepLock, quickPillVisible = !keepLock)
    }

    private fun readCurrentBrightnessPercent(activity: HomeActivity): Int {
        val lp = activity.window.attributes
        if (lp.screenBrightness in 0f..1f) {
            return (lp.screenBrightness * 100f).roundToInt().coerceIn(1, 100)
        }
        val sysRaw = runCatching {
            Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        }.getOrDefault(128)
        val resId = activity.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val maxVal = runCatching {
            if (resId != 0) activity.resources.getInteger(resId) else 255
        }.getOrDefault(255)
            .let { if (sysRaw > it) maxOf(sysRaw, 255) else it }
            .coerceAtLeast(255)
        return ((sysRaw.toFloat() / maxVal.toFloat()) * 100f).roundToInt().coerceIn(5, 100)
    }

    private fun setAbsoluteBrightnessPercent(activity: HomeActivity, percent: Int): Int {
        val clamped = percent.coerceIn(1, 100)
        val lp = activity.window.attributes
        lp.screenBrightness = (clamped / 100f).coerceIn(0.01f, 1f)
        activity.window.attributes = lp
        return clamped
    }

    private fun readUnifiedVolumePercent(activity: HomeActivity): Int {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        val sysPct = ((cur.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        val boost = UhMediaController.state.value.audioBoostPercent.coerceIn(100, 200)
        return if (cur >= max && boost > 100) boost else sysPct
    }

    private fun setUnifiedVolumePercent(activity: HomeActivity, targetPercent: Int, boostAllowed: Boolean): Int {
        val maxPct = if (boostAllowed) 200 else 100
        val clamped = targetPercent.coerceIn(0, maxPct)
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return clamped
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curBoost = UhMediaController.state.value.audioBoostPercent
        if (clamped <= 100) {
            val volIdx = ((clamped / 100f) * max).roundToInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, volIdx, 0)
            if (curBoost != 100) {
                UhMediaController.setWebAudioBoost(100)
            }
        } else {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
            if (curBoost != clamped) {
                UhMediaController.setWebAudioBoost(clamped)
            }
        }
        return clamped
    }
}

// --- Section: FullscreenCollapsibleStripAndHud ---

/**
 * Monochrome webpage HTML5 fullscreen overlay providing:
 * 1. Mid-right collapsible vertical handle (draggable vertically along right edge) expanding into a
 *    compact quick strip (Aspect, Lock, Speed & Boost, Subtitles, PiP, Rotate) synced with site HUD controls.
 * 2. Fullscreen Touch Lock shield blocking accidental taps until unlocked.
 * 3. Non-overlapping gesture feedback (top Slim Floating Pill Gauge, bottom-center status badge).
 */
@Composable
fun UhWebFullscreenGestureHud(isHtml5Fullscreen: Boolean) {
    LaunchedEffect(isHtml5Fullscreen) {
        if (isHtml5Fullscreen) {
            UhWebFullscreenGestureController.pokeQuickPill()
        } else {
            UhWebFullscreenGestureController.onFullscreenExited()
        }
    }
    if (!isHtml5Fullscreen) return

    val context = LocalContext.current
    val activity = context as? HomeActivity
    val hud by UhWebFullscreenGestureController.hudState.collectAsState()
    val media by UhMediaController.state.collectAsState()

    val showQuickStrip = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_FS_QUICK_STRIP, true)
    var stripExpanded by remember { mutableStateOf(false) }
    var speedMenuOpen by remember { mutableStateOf(false) }
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var unlockPillVisible by remember { mutableStateOf(true) }
    var unlockPokeSeq by remember { mutableStateOf(0L) }
    var stripYPct by remember {
        mutableFloatStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_FS_STRIP_Y_PCT, 50).coerceIn(18, 82).toFloat())
    }

    val controlsVisible = hud.quickPillVisible || media.playerControlsVisible || !media.isPlaying || stripExpanded || speedMenuOpen

    LaunchedEffect(stripExpanded, speedMenuOpen, showSubtitleSheet) {
        UhWebFullscreenGestureController.setComposeFsOverlayActive(
            stripExpanded || speedMenuOpen || showSubtitleSheet,
        )
    }

    LaunchedEffect(hud.quickPillVisible, hud.quickPillPokeSeq, stripExpanded, speedMenuOpen, showSubtitleSheet, hud.isTouchLocked) {
        if (!hud.isTouchLocked && !speedMenuOpen && !showSubtitleSheet && (hud.quickPillVisible || stripExpanded)) {
            delay(4_000L)
            stripExpanded = false
            UhWebFullscreenGestureController.hideQuickPill()
        }
    }

    LaunchedEffect(hud.isTouchLocked, unlockPokeSeq) {
        if (hud.isTouchLocked) {
            stripExpanded = false
            speedMenuOpen = false
            unlockPillVisible = true
            delay(2_800L)
            unlockPillVisible = false
        }
    }

    val aspectOrder = remember { listOf("fit", "fill", "stretch") }
    val normalizedAspect = UhWebVideoPrefs.normalizeAspect(media.aspectMode)
    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val totalHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(240f)

        // Touch Lock shield consumes all taps, swipes, and pinches except the top-right Unlock pill.
        if (hud.isTouchLocked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.any { it.pressed && !it.previousPressed }) {
                                    unlockPokeSeq++
                                }
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
            )

            AnimatedVisibility(
                visible = unlockPillVisible,
                enter = fadeIn() + scaleIn(initialScale = 0.92f),
                exit = fadeOut() + scaleOut(targetScale = 0.92f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(top = 12.dp, end = 12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xCC0D0D0D),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                    modifier = Modifier.clickable {
                        UhWebFullscreenGestureController.setTouchLocked(false)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_LOCK),
                            contentDescription = "Unlock screen",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Unlock",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        } else if (showQuickStrip && !showSubtitleSheet) {
            val anchorYPx = ((stripYPct / 100f) * totalHeightPx).coerceIn(totalHeightPx * 0.18f, totalHeightPx * 0.82f)
            val panelHalfPx = with(density) { if (stripExpanded) 132.dp.toPx() else 28.dp.toPx() }
            val topMarginPx = with(density) { 42.dp.toPx() }
            val bottomMarginPx = totalHeightPx - with(density) { 42.dp.toPx() }
            val offsetY = (anchorYPx - panelHalfPx)
                .coerceIn(topMarginPx, (bottomMarginPx - panelHalfPx * 2f).coerceAtLeast(topMarginPx))
                .roundToInt()

            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn() + scaleIn(initialScale = 0.94f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .offset { IntOffset(0, offsetY) },
            ) {
                if (!stripExpanded) {
                    // Collapsed sleek draggable right-edge grip handle
                    Surface(
                        shape = RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp),
                        color = Color(0xC20D0D0D),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.26f)),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .pointerInput(totalHeightPx) {
                                detectVerticalDragGestures(
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        val nextPct = (stripYPct + (dragAmount / totalHeightPx) * 100f).coerceIn(18f, 82f)
                                        stripYPct = nextPct
                                        UhWebFullscreenGestureController.pokeQuickPill()
                                    },
                                    onDragEnd = {
                                        SettingsPrefs.setInt(
                                            context,
                                            SettingsPrefs.K_VIDEO_FS_STRIP_Y_PCT,
                                            stripYPct.roundToInt().coerceIn(18, 82),
                                        )
                                    },
                                )
                            }
                            .clickable {
                                stripExpanded = true
                                UhWebFullscreenGestureController.pokeQuickPill()
                            },
                    ) {
                        Box(
                            modifier = Modifier.width(20.dp).height(56.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(26.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.88f)),
                            )
                        }
                    }
                } else {
                    // Expanded mid-right vertical strip: Aspect, Lock, Speed/Boost, Subtitles, PiP, Rotate
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0xD90E0E0E),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        shadowElevation = 8.dp,
                        modifier = Modifier.padding(end = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // 1. Aspect Mode (Fit -> Fill -> Stretch)
                            IconButton(
                                onClick = {
                                    val nextIdx = (aspectOrder.indexOf(normalizedAspect) + 1) % aspectOrder.size
                                    val nextMode = aspectOrder[nextIdx]
                                    UhMediaController.setAspectMode(nextMode)
                                    val label = when (nextMode) {
                                        "fill" -> "Fill"
                                        "stretch" -> "Stretch"
                                        else -> "Fit"
                                    }
                                    UhWebFullscreenGestureController.showBadge("Aspect: $label")
                                    stripExpanded = false
                                    UhWebFullscreenGestureController.pokeQuickPill()
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_ASPECT_24),
                                    contentDescription = "Aspect mode",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            // 2. Touch Lock
                            IconButton(
                                onClick = {
                                    speedMenuOpen = false
                                    stripExpanded = false
                                    UhWebFullscreenGestureController.setTouchLocked(true)
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_LOCK_OPEN),
                                    contentDescription = "Lock screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            // 3. Speed & Audio Boost
                            Box {
                                IconButton(
                                    onClick = {
                                        speedMenuOpen = true
                                        UhWebFullscreenGestureController.pokeQuickPill()
                                    },
                                    modifier = Modifier.size(38.dp),
                                ) {
                                    Icon(
                                        painter = uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24),
                                        contentDescription = "Speed and audio boost",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                FullscreenSpeedBoostMenu(
                                    expanded = speedMenuOpen,
                                    onDismiss = {
                                        speedMenuOpen = false
                                        UhWebFullscreenGestureController.pokeQuickPill()
                                    },
                                    media = media,
                                    normalizedAspect = normalizedAspect,
                                )
                            }

                            // 4. Web Subtitle Style
                            IconButton(
                                onClick = {
                                    speedMenuOpen = false
                                    stripExpanded = false
                                    showSubtitleSheet = true
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_SUBTITLE_24),
                                    contentDescription = "Subtitles style",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            // 5. Picture-in-Picture
                            IconButton(
                                onClick = {
                                    speedMenuOpen = false
                                    stripExpanded = false
                                    activity?.requestWebPipOnly()
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24),
                                    contentDescription = "Picture-in-Picture",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            // 6. Rotate orientation
                            IconButton(
                                onClick = {
                                    stripExpanded = false
                                    activity?.toggleFullscreenOrientation()
                                    UhWebFullscreenGestureController.pokeQuickPill()
                                },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_ROTATE_24),
                                    contentDescription = "Rotate screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Hold-boost indicator
        hud.holdBoostLabel?.let { lbl ->
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xDC000000),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.34f)),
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
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_VIDEO_SPEED_24),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(lbl, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Optional horizontal seek preview
        hud.seekPreviewMs?.let { targetMs ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xDC000000),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(formatPlayerTime(targetMs), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(
                        UhPlayerMathHelper.formatSeekDelta(hud.seekDeltaMs),
                        color = Color.White.copy(alpha = 0.78f),
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        // Top-center slim floating pill bar gauge for continuous brightness & 0..200% volume/boost
        if (hud.gaugeMode != GaugeMode.NONE && hud.seekPreviewMs == null) {
            SlimGesturePillGauge(
                mode = hud.gaugeMode,
                percent = hud.gaugePercent,
                maxPercent = hud.gaugeMaxPercent,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp),
            )
        }

        // Bottom-center non-overlapping status badge (never collides with center controls)
        hud.badgeText?.let { badge ->
            if (hud.seekPreviewMs == null && hud.gaugeMode == GaugeMode.NONE) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xDC000000),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 86.dp),
                ) {
                    Text(
                        text = badge,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }

        if (showSubtitleSheet) {
            UhWebSubtitleStyleSheet(
                pageUrl = media.pageUrl,
                isPrivate = media.isPrivate,
                onDismiss = {
                    showSubtitleSheet = false
                    UhWebFullscreenGestureController.pokeQuickPill()
                },
            )
        }
    }
}

@Composable
private fun FullscreenSpeedBoostMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    media: UhMediaSnapshot,
    normalizedAspect: String,
) {
    val context = LocalContext.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Playback Speed",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { rate ->
                    VideoOptionChip(
                        label = if (rate == 1.0f) "1x" else "${rate}x",
                        selected = abs(media.playbackRate - rate) < 0.05f,
                        onClick = {
                            UhMediaController.setPlaybackRate(rate)
                            UhWebFullscreenGestureController.showBadge(if (rate == 1.0f) "1x" else "${rate}x")
                            onDismiss()
                        },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (media.audioBoostSupported) "Volume Boost" else "Volume Boost (site-restricted)",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${media.audioBoostPercent}%",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (media.audioBoostSupported) {
                Slider(
                    value = media.audioBoostPercent.toFloat().coerceIn(100f, 200f),
                    onValueChange = { raw ->
                        val snapped = ((raw.roundToInt() / 5) * 5).coerceIn(100, 200)
                        if (snapped != media.audioBoostPercent) {
                            UhMediaController.setWebAudioBoost(snapped)
                        }
                    },
                    valueRange = 100f..200f,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(100, 125, 150, 200).forEach { pct ->
                    VideoOptionChip(
                        label = "${pct}%",
                        selected = media.audioBoostPercent == pct,
                        enabled = media.audioBoostSupported || pct == 100,
                        onClick = {
                            UhMediaController.setWebAudioBoost(pct)
                            UhWebFullscreenGestureController.showBadge("Boost ${pct}%")
                            onDismiss()
                        },
                    )
                }
            }
        }

        if (!media.isPrivate) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            DropdownMenuItem(
                text = { Text("Apply speed & aspect to all sites", fontSize = 13.sp) },
                onClick = {
                    UhMediaController.setPlaybackRate(media.playbackRate, applyGlobally = true)
                    UhMediaController.setAspectMode(normalizedAspect, applyGlobally = true)
                    Toast.makeText(context, "Saved as default for all sites", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
            )
        }
    }
}
