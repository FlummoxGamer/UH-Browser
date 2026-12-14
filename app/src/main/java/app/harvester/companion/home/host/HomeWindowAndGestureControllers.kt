package app.harvester.companion.home.host

import android.content.res.Configuration
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.LifecycleCoroutineScope
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.HomeActivity
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.ThemePrefs
import app.harvester.companion.UHApp
import app.harvester.companion.UHLog
import app.harvester.companion.WallpaperStore
import app.harvester.companion.browser.BrowserOverlayTracker
import app.harvester.companion.browser.BrowserViewModel
import app.harvester.companion.browser.reader.ReaderModeManager
import app.harvester.companion.browser.tabs.TabHistoryStore
import kotlin.math.abs
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import mozilla.components.browser.state.selector.selectedTab

// --- Section: HomeStatusBarStyle ---

internal data class HomeSystemBarOverrides(
    val lightStatusBar: Boolean?,
    val lightNavigationBar: Boolean?,
)

internal fun resolveBrowserStatusBarColorInt(
    pageThemeState: GeckoWebExtensionBridge.PageThemeColorState,
    tabUrl: String?,
    fallbackBgColorInt: Int,
): Int {
    val matched = GeckoWebExtensionBridge.resolveMatchedPageThemeColor(pageThemeState, tabUrl)
    return matched ?: fallbackBgColorInt
}

@Composable
internal fun resolveHomeSystemBarOverrides(
    context: android.content.Context,
    mountHostLayers: Boolean,
    isCoreReady: Boolean,
    showComposeSplash: Boolean,
    currentRoute: UhRoute,
    isBrowserFragmentVisible: Boolean,
    isHoldingHomeForFirstPaint: Boolean,
    isEditing: Boolean,
): HomeSystemBarOverrides {
    val wallpaperState = if (mountHostLayers) {
        WallpaperStore.wallpaperFlow(context).collectAsState().value
    } else {
        null
    }
    val readerState = if (mountHostLayers) {
        ReaderModeManager.state.collectAsState().value
    } else {
        null
    }
    val isOnBrowser = (currentRoute is UhRoute.Browser || isBrowserFragmentVisible) && !isHoldingHomeForFirstPaint && !isEditing
    val isOnHome = !isOnBrowser && (currentRoute is UhRoute.Home || isHoldingHomeForFirstPaint) && !isEditing
    val isInReader = isOnBrowser && readerState?.isActive == true

    val pageThemeState by GeckoWebExtensionBridge.pageThemeColor.collectAsState()
    val app = context.applicationContext as? UHApp
    val activeTabUrl = if (mountHostLayers && isCoreReady && app != null) {
        val tabUrlFlow = remember(app) {
            app.components.store.stateFlow
                .map { state -> state.selectedTab?.content?.url.orEmpty() }
                .distinctUntilChanged()
        }
        tabUrlFlow.collectAsState(initial = "").value
    } else {
        ""
    }
    val isBarBottom = if (mountHostLayers) SettingsPrefs.addressBarBottomFlow(context).collectAsState().value else false
    val landscapeStripEnabled = if (mountHostLayers) SettingsPrefs.tabLandscapeStripFlow(context).collectAsState().value else false
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val showingTopLandscapeStrip = isLandscape && landscapeStripEnabled && isBarBottom
    val resolvedBrowserBarColor = if (isOnBrowser && !isInReader && !showingTopLandscapeStrip) {
        resolveBrowserStatusBarColorInt(
            pageThemeState = pageThemeState,
            tabUrl = activeTabUrl,
            fallbackBgColorInt = ThemePrefs.resolveBackgroundColorInt(context),
        )
    } else {
        null
    }

    val lightStatusOverride = when {
        showComposeSplash -> null
        isInReader -> !readerState.prefs.theme.isDark
        resolvedBrowserBarColor != null -> ColorUtils.calculateLuminance(resolvedBrowserBarColor) > 0.50
        isOnHome -> wallpaperState?.isTopDark?.let { !it }
        else -> null
    }
    val lightNavOverride = when {
        showComposeSplash -> null
        isInReader -> !readerState.prefs.theme.isDark
        isOnHome -> wallpaperState?.isBottomDark?.let { !it }
        else -> null
    }
    return HomeSystemBarOverrides(
        lightStatusBar = lightStatusOverride,
        lightNavigationBar = lightNavOverride,
    )
}

// --- Section: HomeToolbarGestureTracker ---

/**
 * Tracks active finger axis/velocity above the browser viewport so auto-hide toolbar
 * transitions commit strictly on finger lift and never hijack inner HTML sheets or dialogs.
 */
internal class HomeToolbarGestureTracker(
    private val resources: Resources,
    private val browserViewModel: BrowserViewModel,
) {
    companion object {
        private const val AXIS_LOCK_RATIO = 1.25f
    }

    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var lastEventTimeMs = 0L
    private var velocityPxPerSec = 0f
    private var tracking = false
    private var axisLockedVertical = false

    fun onTouchEvent(
        ev: MotionEvent,
        isOnBrowser: Boolean,
        isInPipMode: Boolean,
        isHtml5VideoFullscreen: Boolean = false,
    ) {
        val onBrowser = isOnBrowser
        val readerActive = ReaderModeManager.state.value.isActive
        if (!onBrowser ||
            !browserViewModel.isAutoHideBarEnabled.value ||
            !browserViewModel.isPageScrollable.value ||
            browserViewModel.isEditing.value ||
            browserViewModel.isImmersiveFullscreen.value ||
            browserViewModel.showFindInPage.value ||
            browserViewModel.showZoomBar.value ||
            BrowserOverlayTracker.hasBlockingOverlay.value ||
            readerActive ||
            isInPipMode ||
            isHtml5VideoFullscreen
        ) {
            browserViewModel.setUserTouchActive(false)
            resetTracking()
            return
        }

        val density = resources.displayMetrics.density
        if (ev.pointerCount > 1) {
            if (tracking) {
                browserViewModel.completeUserTouch(velocityPxPerSec = 0f, density = density)
            } else {
                browserViewModel.setUserTouchActive(false)
            }
            resetTracking()
            return
        }

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val measuredBarPx = browserViewModel.measuredToolbarHeightPx.value
        val fallbackBarPx = ((if (isLandscape) 50f else 58f) * density).toInt()
        val effectiveBarPx = (if (measuredBarPx > 0) measuredBarPx else fallbackBarPx).coerceAtLeast(1)
        val visibleRatio = (1f - browserViewModel.toolbarHideProgress.value).coerceIn(0f, 1f)
        val activeBarZonePx = effectiveBarPx * visibleRatio
        val screenH = resources.displayMetrics.heightPixels.toFloat()
        val isBottom = browserViewModel.isBarBottom.value

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val y = ev.rawY
                val inVisibleBar = activeBarZonePx > 4f &&
                    if (isBottom) y > (screenH - activeBarZonePx) else y < activeBarZonePx
                tracking = !inVisibleBar
                browserViewModel.setUserTouchActive(tracking)
                startX = ev.rawX
                startY = y
                lastY = y
                lastEventTimeMs = ev.eventTime
                velocityPxPerSec = 0f
                axisLockedVertical = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return
                val dy = ev.rawY - lastY
                val dtMs = (ev.eventTime - lastEventTimeMs).coerceAtLeast(1L)
                lastY = ev.rawY
                lastEventTimeMs = ev.eventTime

                val totalDx = abs(ev.rawX - startX)
                val totalDy = abs(ev.rawY - startY)
                val touchSlopPx = 8f * density

                if (!axisLockedVertical) {
                    if (totalDx > touchSlopPx && totalDx > totalDy * 1.05f) {
                        browserViewModel.setUserTouchActive(false)
                        resetTracking()
                        return
                    }
                    if (totalDy >= touchSlopPx && totalDy > totalDx * AXIS_LOCK_RATIO) {
                        axisLockedVertical = true
                    } else {
                        return
                    }
                }

                if (abs(dy) < 0.25f) return

                val instantVel = (-dy / dtMs.toFloat()) * 1000f
                velocityPxPerSec = (velocityPxPerSec * 0.4f) + (instantVel * 0.6f)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (tracking) {
                    val releaseVel = if (axisLockedVertical) velocityPxPerSec else 0f
                    browserViewModel.completeUserTouch(velocityPxPerSec = releaseVel, density = density)
                } else {
                    browserViewModel.setUserTouchActive(false)
                }
                resetTracking()
            }
        }
    }

    private fun resetTracking() {
        tracking = false
        axisLockedVertical = false
        velocityPxPerSec = 0f
    }
}

// --- Section: HomeWindowController ---

/**
 * Manages system bars immersion, HTML5 video fullscreen rotation & keep-screen-on,
 * private tab FLAG_SECURE enforcement, and active tab access logging.
 */
internal class HomeWindowController(
    private val activity: HomeActivity,
    private val browserViewModel: BrowserViewModel,
) {
    private var privacyObserverStarted = false
    private val _isHtml5Fullscreen = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isHtml5Fullscreen: kotlinx.coroutines.flow.StateFlow<Boolean> = _isHtml5Fullscreen
    private val mainHandler = Handler(Looper.getMainLooper())
    private val rehideSystemBarsRunnable = Runnable {
        if (_isHtml5Fullscreen.value && !activity.isInPictureInPictureMode) {
            reapplyImmersiveIfFullscreen()
        }
    }

    fun reapplyImmersiveIfFullscreen() {
        val html5Fs = _isHtml5Fullscreen.value
        val readerSt = ReaderModeManager.state.value
        val hideNav = browserViewModel.isImmersiveFullscreen.value ||
            (readerSt.isActive && readerSt.prefs.isFullscreen) ||
            html5Fs
        if ((hideNav || html5Fs) && !activity.isInPictureInPictureMode) {
            applySystemBarsImmersive(hideNav = hideNav, hideStatus = html5Fs)
        }
    }

    fun observeImmersiveFullscreen(scope: LifecycleCoroutineScope) {
        ViewCompat.setOnApplyWindowInsetsListener(activity.window.decorView) { view, insets ->
            val barsVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars()) ||
                insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            if (_isHtml5Fullscreen.value && barsVisible && !activity.isInPictureInPictureMode) {
                mainHandler.removeCallbacks(rehideSystemBarsRunnable)
                mainHandler.postDelayed(rehideSystemBarsRunnable, 2200L)
            }
            ViewCompat.onApplyWindowInsets(view, insets)
        }
        scope.launch {
            combine(
                browserViewModel.isImmersiveFullscreen,
                ReaderModeManager.state,
                _isHtml5Fullscreen,
            ) { swipeFs, readerSt, html5Fs ->
                val hideNav = swipeFs || (readerSt.isActive && readerSt.prefs.isFullscreen) || html5Fs
                hideNav to html5Fs
            }
                .distinctUntilChanged()
                .collect { (hideNav, hideStatus) ->
                    if (!hideStatus) mainHandler.removeCallbacks(rehideSystemBarsRunnable)
                    applySystemBarsImmersive(hideNav = hideNav, hideStatus = hideStatus)
                }
        }
        scope.launch {
            combine(
                _isHtml5Fullscreen,
                ReaderModeManager.state,
                app.harvester.companion.media.UhMediaController.state,
                browserViewModel.isHomeLayerActive,
            ) { html5Fs, readerSt, mediaSt, onHome ->
                val browserVisible = !onHome
                val keepAwakePref = SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_KEEP_AWAKE, true)
                val videoActive = browserVisible && keepAwakePref && (html5Fs || (mediaSt.isPlaying && mediaSt.hasVideo))
                val readerActive = (browserVisible && readerSt.isActive) || readerSt.ttsPlaying
                videoActive || readerActive
            }
                .distinctUntilChanged()
                .collect { keepOn ->
                    runCatching {
                        if (keepOn) {
                            activity.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                }
        }
    }

    fun applyActiveTabSecureFlag(isPrivateTab: Boolean) {
        UHLog.setPrivateModeActive(isPrivateTab)
        val blockScreenshots = SettingsPrefs.getBool(
            activity,
            SettingsPrefs.K_TAB_PRIVATE_SECURE_SCREEN,
            true,
        )
        runCatching {
            if (isPrivateTab && blockScreenshots) {
                activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    fun observeActiveTabPrivacyAndAccess(scope: LifecycleCoroutineScope) {
        if (privacyObserverStarted) return
        val store = (activity.application as? UHApp)?.components?.store ?: return
        privacyObserverStarted = true
        scope.launch {
            store.stateFlow
                .map { state ->
                    val tab = state.selectedTab
                    Triple(tab?.id, tab?.content?.private == true, tab?.content?.fullScreen == true)
                }
                .distinctUntilChanged()
                .collect { (tabId, isPrivate, html5Fs) ->
                    applyActiveTabSecureFlag(isPrivate)
                    if (tabId != null && !isPrivate) {
                        TabHistoryStore.recordTabAccess(tabId)
                    }
                    if (_isHtml5Fullscreen.value != html5Fs) {
                        _isHtml5Fullscreen.value = html5Fs
                        applyFullscreenOrientation(html5Fs)
                    }
                }
        }
    }

    fun toggleManualFullscreenOrientation() {
        runCatching {
            val isCurrentlyLandscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            activity.requestedOrientation = if (isCurrentlyLandscape) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
    }

    private fun applyFullscreenOrientation(enteringFullscreen: Boolean) {
        runCatching {
            if (!enteringFullscreen) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                val lp = activity.window?.attributes
                if (lp != null && lp.screenBrightness >= 0f && !ReaderModeManager.state.value.isActive) {
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    activity.window?.attributes = lp
                }
                return
            }
            if (!SettingsPrefs.getBool(activity, SettingsPrefs.K_VIDEO_AUTO_ROTATE, true)) return
            val snap = app.harvester.companion.media.UhMediaController.state.value
            val isPortraitVideo = snap.videoWidth > 0 && snap.videoHeight > 0 && snap.videoHeight > snap.videoWidth
            activity.requestedOrientation = if (isPortraitVideo) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
    }

    private fun applySystemBarsImmersive(hideNav: Boolean, hideStatus: Boolean) {
        runCatching {
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            if (hideNav || hideStatus) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            if (hideStatus) {
                controller.hide(WindowInsetsCompat.Type.statusBars())
            } else {
                controller.show(WindowInsetsCompat.Type.statusBars())
            }
            if (hideNav) {
                controller.hide(WindowInsetsCompat.Type.navigationBars())
            } else {
                controller.show(WindowInsetsCompat.Type.navigationBars())
            }
        }
    }
}
