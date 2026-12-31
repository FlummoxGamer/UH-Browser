package app.harvester.companion

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import app.harvester.companion.browser.BrowserViewModel
import app.harvester.companion.browser.tabs.HomeTabLauncher
import app.harvester.companion.home.host.UhAppRouter
import app.harvester.companion.home.host.UhHostViewIds
import app.harvester.companion.home.host.UhRoute
import app.harvester.companion.media.UhMediaController
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.UhSystemIconHelper
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.selector.selectedTab

// --- Section: HomeIntentRouter ---

object HomeIntentRouter {

    private const val EXTRA_INTERNAL_ROUTE_TOKEN = "app.harvester.companion.INTERNAL_ROUTE_TOKEN"
    private val approvedInternalUrls = ConcurrentHashMap<String, String>()

    fun createInternalUrlIntent(context: Context, url: String): Intent {
        val intent = Intent(context, HomeActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (url.startsWith("moz-extension://", ignoreCase = true)) {
            val token = UUID.randomUUID().toString()
            approvedInternalUrls[token] = url
            intent.putExtra(EXTRA_INTERNAL_ROUTE_TOKEN, token)
        }
        return intent
    }

    fun createInternalLocalFileIntent(context: Context, uri: Uri, mimeType: String? = null): Intent {
        val url = uri.toString()
        val token = UUID.randomUUID().toString()
        approvedInternalUrls[token] = url
        return Intent(context, HomeActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            if (!mimeType.isNullOrBlank()) {
                setDataAndType(uri, mimeType)
            } else {
                data = uri
            }
            addFlags(
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            putExtra(EXTRA_INTERNAL_ROUTE_TOKEN, token)
        }
    }

    @Volatile
    internal var globalPipSuppressedUntilElapsedMs: Long = 0L
        private set

    fun clearGlobalPipSuppression() {
        globalPipSuppressedUntilElapsedMs = 0L
    }

    fun suppressAutoPipForContext(context: Context?, durationMs: Long = 8_000L) {
        val targetUntil = SystemClock.elapsedRealtime() + durationMs.coerceAtLeast(1_500L)
        if (targetUntil > globalPipSuppressedUntilElapsedMs) {
            globalPipSuppressedUntilElapsedMs = targetUntil
        }
        var current = context
        var hops = 0
        while (current is ContextWrapper && hops < 8) {
            if (current is HomeActivity) {
                current.suppressAutoPipForChooser(durationMs)
                return
            }
            current = current.baseContext
            hops++
        }
        if (current is HomeActivity) {
            current.suppressAutoPipForChooser(durationMs)
        }
    }

    fun navigateFromMenu(activity: HomeActivity, router: UhAppRouter, route: UhRoute) {
        activity.window?.decorView?.post {
            try {
                router.openLibrary(route)
            } catch (e: Exception) {
                UHLog.throwable("ui_error", "Menu navigation failed for route $route", e)
            }
        }
    }

    fun extractSharedHttpUrl(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.action != Intent.ACTION_SEND) return null
        val mime = intent.type.orEmpty()
        if (mime.isNotBlank() && !mime.startsWith("text/", ignoreCase = true)) return null
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
            ?: return null
        return app.harvester.companion.core.downloads.UhMediaDownloaderSessionStore.extractFirstHttpUrl(sharedText)
    }

    fun handleIntent(
        activity: HomeActivity,
        intent: Intent?,
        router: UhAppRouter,
        browserViewModel: BrowserViewModel,
    ) {
        if (intent == null) return

        val sharedUrl = extractSharedHttpUrl(intent)
        if (!sharedUrl.isNullOrBlank()) {
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.removeExtra(Intent.EXTRA_SUBJECT)
            browserViewModel.exitEditMode()
            router.openLibrary(UhRoute.MediaDownloader(initialUrl = sharedUrl))
            return
        }

        val targetTabId = intent.getStringExtra(HomeActivity.EXTRA_SELECT_TAB_ID)
        if (!targetTabId.isNullOrBlank()) {
            intent.removeExtra(HomeActivity.EXTRA_SELECT_TAB_ID)
            browserViewModel.exitEditMode()
            val components = (activity.application as? UHApp)?.components
            if (components != null) {
                components.useCases.tabsUseCases.selectTab(targetTabId)
                if (router.currentRoute !is UhRoute.Browser) {
                    router.navigateToBrowser(
                        deferRevealUntilFirstPaint = false,
                        targetTabId = targetTabId,
                    )
                }
            }
            return
        }

        val url = intent.data?.toString()?.trim() ?: return
        val internalToken = intent.getStringExtra(EXTRA_INTERNAL_ROUTE_TOKEN)
        intent.removeExtra(EXTRA_INTERNAL_ROUTE_TOKEN)
        val isInternalAllowedScheme = url.startsWith("moz-extension://", ignoreCase = true) ||
            url.startsWith("content://", ignoreCase = true) ||
            url.startsWith("file://", ignoreCase = true)
        val approvedInternal = !internalToken.isNullOrBlank() &&
            approvedInternalUrls.remove(internalToken) == url &&
            isInternalAllowedScheme

        val isSupportedScheme = url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true) ||
            approvedInternal
        if (!isSupportedScheme) {
            UHLog.w("ui_warn", "Ignored unsupported intent URL: $url")
            return
        }
        try {
            if (approvedInternal) {
                browserViewModel.exitEditMode()
                (activity.application as? UHApp)?.components?.useCases?.tabsUseCases?.addTab(
                    url = url,
                    selectTab = true,
                    private = false,
                )
                if (router.currentRoute !is UhRoute.Browser) {
                    router.navigateToBrowser(deferRevealUntilFirstPaint = false)
                }
            } else if (router.currentRoute is UhRoute.Home) {
                HomeTabLauncher.openUrlFromHome(
                    context = activity,
                    router = router,
                    viewModel = browserViewModel,
                    url = url,
                    isPrivate = false,
                )
            } else {
                browserViewModel.setPendingUrl(url)
                (activity.application as? UHApp)?.components?.useCases?.tabsUseCases?.addTab(
                    url = url,
                    selectTab = true,
                    private = false,
                )
                if (router.currentRoute !is UhRoute.Browser) {
                    router.navigateToBrowser(deferRevealUntilFirstPaint = false)
                }
            }
        } catch (e: Exception) {
            UHLog.throwable("ui_error", "Failed to navigate for intent URL: $url", e)
        }
    }
}

// --- Section: HomePipController ---

class HomePipController(
    private val activity: HomeActivity,
    private val browserViewModel: BrowserViewModel,
    private val onPipChromeHidden: (Boolean) -> Unit = {},
) {
    companion object {
        private const val ACTION_PIP_REPLAY_10 = "app.harvester.companion.pip.REPLAY_10"
        private const val ACTION_PIP_TOGGLE_PLAY = "app.harvester.companion.pip.TOGGLE_PLAY"
        private const val ACTION_PIP_FORWARD_10 = "app.harvester.companion.pip.FORWARD_10"
        private const val ACTION_PIP_TOGGLE_MUTE = "app.harvester.companion.pip.TOGGLE_MUTE"
    }

    private var receiverRegistered = false
    @Volatile
    var isInPipMode: Boolean = false
        private set
    @Volatile
    private var isTransitioningPip: Boolean = false
    @Volatile
    private var pipIsolationApplied: Boolean = false
    @Volatile
    private var autoEnterArmed: Boolean = false
    @Volatile
    private var lockedPipAspectRatio: android.util.Rational? = null
    @Volatile
    private var pipSuppressedUntilElapsedMs: Long = 0L
    @Volatile
    private var activePipTabId: String? = null
    private var scopeRef: LifecycleCoroutineScope? = null

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PIP_REPLAY_10 -> UhMediaController.seekRelative(-10L)
                ACTION_PIP_TOGGLE_PLAY -> UhMediaController.togglePlayPause()
                ACTION_PIP_FORWARD_10 -> UhMediaController.seekRelative(10L)
                ACTION_PIP_TOGGLE_MUTE -> UhMediaController.toggleMute()
            }
        }
    }

    fun register(scope: LifecycleCoroutineScope) {
        scopeRef = scope
        try {
            val filter = IntentFilter().apply {
                addAction(ACTION_PIP_REPLAY_10)
                addAction(ACTION_PIP_TOGGLE_PLAY)
                addAction(ACTION_PIP_FORWARD_10)
                addAction(ACTION_PIP_TOGGLE_MUTE)
            }
            ContextCompat.registerReceiver(
                activity,
                pipActionReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        } catch (e: Exception) {
            UHLog.w("media", "Failed registering PiP action receiver: ${e.message}")
        }

        scope.launch {
            var lastPipActionSig: String? = null
            var lastAutoEnterSig: String? = null
            UhMediaController.state.collect { snap ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@collect
                if (isInPipMode && !isTransitioningPip) {
                    val sig = "${snap.isPlaying}|${snap.isMuted}"
                    if (lastPipActionSig != sig) {
                        lastPipActionSig = sig
                        runCatching {
                            // Keep aspect ratio locked while inside PiP so play/pause/mute updates never jump window size.
                            activity.setPictureInPictureParams(
                                buildPipParams(
                                    isPlaying = snap.isPlaying,
                                    isMuted = snap.isMuted,
                                    includeSourceRect = false,
                                    autoEnter = false,
                                    aspectOverride = lockedPipAspectRatio,
                                ),
                            )
                        }
                    }
                } else if (!isInPipMode && !isTransitioningPip) {
                    lastPipActionSig = null
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val pipEnabled = SettingsPrefs.getBool(activity, SettingsPrefs.K_PIP_ENABLED, true)
                        val onBrowser = activity.appRouter.currentRoute is UhRoute.Browser &&
                            activity.isPersistentBrowserVisible()
                        val tab = (activity.application as? UHApp)?.components?.store?.state?.selectedTab
                        val canAutoEnter = pipEnabled && onBrowser && !isPipSuppressed() &&
                            UhMediaController.hasActivePlayingVideo(tab, allowPaused = false)
                        val ratio = if (canAutoEnter) UhMediaController.resolveActiveVideoAspectRatio() else null
                        val rectSig = if (canAutoEnter && snap.videoRect != null) {
                            "${(snap.videoRect.left * 20).toInt()},${(snap.videoRect.top * 20).toInt()},${(snap.videoRect.right * 20).toInt()},${(snap.videoRect.bottom * 20).toInt()}"
                        } else {
                            ""
                        }
                        val nextAutoSig = "$canAutoEnter|${snap.isMuted}|$ratio|$rectSig"
                        if (nextAutoSig != lastAutoEnterSig) {
                            lastAutoEnterSig = nextAutoSig
                            autoEnterArmed = canAutoEnter
                            runCatching {
                                activity.setPictureInPictureParams(
                                    buildPipParams(
                                        isPlaying = true,
                                        isMuted = snap.isMuted,
                                        includeSourceRect = canAutoEnter,
                                        autoEnter = canAutoEnter,
                                        aspectOverride = ratio,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isPipSuppressed(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return now < maxOf(pipSuppressedUntilElapsedMs, HomeIntentRouter.globalPipSuppressedUntilElapsedMs)
    }

    fun suppressAutoPipTemporarily(durationMs: Long = 8_000L) {
        pipSuppressedUntilElapsedMs = SystemClock.elapsedRealtime() + durationMs
        autoEnterArmed = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isInPipMode && !isTransitioningPip) {
            runCatching {
                val snap = UhMediaController.state.value
                activity.setPictureInPictureParams(
                    buildPipParams(
                        isPlaying = snap.isPlaying,
                        isMuted = snap.isMuted,
                        includeSourceRect = false,
                        autoEnter = false,
                        aspectOverride = lockedPipAspectRatio,
                    ),
                )
            }
        }
    }

    fun clearTemporaryPipSuppression() {
        pipSuppressedUntilElapsedMs = 0L
        HomeIntentRouter.clearGlobalPipSuppression()
    }

    fun isTransitioning(): Boolean = isTransitioningPip

    fun shouldHideChromeForLeave(isOnBrowserDestination: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isOnBrowserDestination) return false
        if (isPipSuppressed()) return false
        if (!SettingsPrefs.getBool(activity, SettingsPrefs.K_PIP_ENABLED, true)) return false
        val tab = (activity.application as? UHApp)?.components?.store?.state?.selectedTab ?: return false
        return UhMediaController.hasActivePlayingVideo(tab, allowPaused = false)
    }

    fun unregister() {
        if (receiverRegistered) {
            runCatching { activity.unregisterReceiver(pipActionReceiver) }
            receiverRegistered = false
        }
        activePipTabId = null
        app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(null)
    }

    fun tryEnterPipIfVideoPlaying(isOnBrowserDestination: Boolean, isManualRequest: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!isManualRequest && isPipSuppressed()) return
        if (!SettingsPrefs.getBool(activity, SettingsPrefs.K_PIP_ENABLED, true)) {
            if (isManualRequest) {
                android.widget.Toast.makeText(activity, "Picture-in-Picture is disabled in Video Options", android.widget.Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (!isOnBrowserDestination) return
        if (activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode || isTransitioningPip) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val tab = (activity.application as? UHApp)?.components?.store?.state?.selectedTab ?: return

        if (!UhMediaController.hasActivePlayingVideo(tab, allowPaused = isManualRequest)) {
            if (isManualRequest) {
                android.widget.Toast.makeText(
                    activity,
                    "Picture-in-Picture isn't available for this video",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
            return
        }

        // On Android 12+, if user swiped Home with auto-enter already armed, prepare video isolation immediately
        // and let Android execute the native seamless auto-enter transition without double-calling enterPictureInPictureMode.
        if (!isManualRequest && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && autoEnterArmed) {
            val ratio = UhMediaController.resolveActiveVideoAspectRatio()
            lockedPipAspectRatio = ratio
            activePipTabId = tab.id
            app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(tab.id)
            onPipChromeHidden(true)
            browserViewModel.setPipMode(true)
            applyIsolationIfChanged(true)
            return
        }

        val snap = UhMediaController.state.value
        val ratio = UhMediaController.resolveActiveVideoAspectRatio()
        val params = buildPipParams(
            isPlaying = snap.isPlaying,
            isMuted = snap.isMuted,
            includeSourceRect = true,
            autoEnter = false,
            aspectOverride = ratio,
        )

        isTransitioningPip = true
        lockedPipAspectRatio = ratio
        activePipTabId = tab.id
        app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(tab.id)
        val needsFreshIsolation = !pipIsolationApplied
        val ackBefore = UhMediaController.pipIsolationAckTick.value
        onPipChromeHidden(true)
        browserViewModel.setPipMode(true)
        applyIsolationIfChanged(true)

        val enterNow = {
            if (!activity.isFinishing && !activity.isDestroyed && !activity.isInPictureInPictureMode) {
                try {
                    val entered = activity.enterPictureInPictureMode(params)
                    if (!entered) {
                        rollbackPipEntry()
                    }
                } catch (e: Exception) {
                    rollbackPipEntry()
                    UHLog.w("media", "PiP entry skipped: ${e.message}")
                }
            }
        }

        if (isManualRequest) {
            val activeScope = scopeRef
            if (needsFreshIsolation && activeScope != null) {
                activeScope.launch {
                    withTimeoutOrNull(140L) {
                        UhMediaController.pipIsolationAckTick.first { it > ackBefore }
                    }
                    enterNow()
                }
            } else {
                val decor = activity.window?.decorView
                if (decor != null) {
                    decor.postOnAnimation { enterNow() }
                } else {
                    enterNow()
                }
            }
        } else {
            enterNow()
        }
    }

    private fun rollbackPipEntry() {
        isTransitioningPip = false
        lockedPipAspectRatio = null
        activePipTabId = null
        app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(null)
        applyIsolationIfChanged(false)
        browserViewModel.setPipMode(false)
        onPipChromeHidden(false)
    }

    fun onPipTransitioning(transitioning: Boolean) {
        isTransitioningPip = transitioning
        if (transitioning) {
            val tabId = (activity.application as? UHApp)?.components?.store?.state?.selectedTabId
            if (!tabId.isNullOrBlank()) {
                activePipTabId = tabId
                app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(tabId)
            }
            if (lockedPipAspectRatio == null) {
                lockedPipAspectRatio = UhMediaController.resolveActiveVideoAspectRatio()
            }
            onPipChromeHidden(true)
            browserViewModel.setPipMode(true)
            applyIsolationIfChanged(true)
        }
    }

    fun onPipModeChanged(active: Boolean) {
        val wasInPip = isInPipMode
        isTransitioningPip = false
        isInPipMode = active
        onPipChromeHidden(active)
        browserViewModel.setPipMode(active)
        applyIsolationIfChanged(active)
        if (active) {
            val tabId = activePipTabId ?: (activity.application as? UHApp)?.components?.store?.state?.selectedTabId
            if (!tabId.isNullOrBlank()) {
                activePipTabId = tabId
                app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(tabId)
            }
            if (lockedPipAspectRatio == null) {
                lockedPipAspectRatio = UhMediaController.resolveActiveVideoAspectRatio()
            }
        } else {
            lockedPipAspectRatio = null
            activePipTabId = null
            app.harvester.companion.core.lifecycle.AppSleepManager.setActivePipTabId(null)
            // When user drags PiP window to the bottom X dismiss target, Android exits PiP
            // while moving the Activity to CREATED/STOPPED (not RESUMED). Pause only if
            // background playback is disabled so active audio/media survives task transitions.
            val bgPlayEnabled = SettingsPrefs.getBool(activity, SettingsPrefs.K_BACKGROUND_PLAY, true)
            val dismissedToBackground = wasInPip && !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (dismissedToBackground && !bgPlayEnabled) {
                UhMediaController.pause()
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    private fun applyIsolationIfChanged(enable: Boolean) {
        if (pipIsolationApplied == enable) return
        pipIsolationApplied = enable
        GeckoWebExtensionBridge.setPipVideoIsolation(enable)
    }

    private fun buildPipParams(
        isPlaying: Boolean,
        isMuted: Boolean,
        includeSourceRect: Boolean = true,
        autoEnter: Boolean = false,
        aspectOverride: android.util.Rational? = null,
    ): PictureInPictureParams {
        val replayAction = RemoteAction(
            UhSystemIconHelper.platformIcon(activity, UhIconId.UH_IC_MEDIA_REPLAY10_24),
            "Rewind 10s",
            "Rewind 10 seconds",
            pipPendingIntent(ACTION_PIP_REPLAY_10, 201),
        )
        val playPauseAction = RemoteAction(
            UhSystemIconHelper.platformIcon(
                activity,
                if (isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24,
            ),
            if (isPlaying) "Pause" else "Play",
            if (isPlaying) "Pause playback" else "Resume playback",
            pipPendingIntent(ACTION_PIP_TOGGLE_PLAY, 202),
        )
        val forwardAction = RemoteAction(
            UhSystemIconHelper.platformIcon(activity, UhIconId.UH_IC_MEDIA_FORWARD10_24),
            "Forward 10s",
            "Forward 10 seconds",
            pipPendingIntent(ACTION_PIP_FORWARD_10, 203),
        )
        val muteAction = RemoteAction(
            UhSystemIconHelper.platformIcon(
                activity,
                if (isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24,
            ),
            if (isMuted) "Unmute" else "Mute",
            if (isMuted) "Unmute audio" else "Mute audio",
            pipPendingIntent(ACTION_PIP_TOGGLE_MUTE, 204),
        )

        val maxActions = runCatching { activity.maxNumPictureInPictureActions }.getOrDefault(3).coerceAtLeast(3)
        val actions = if (maxActions >= 4) {
            listOf(replayAction, playPauseAction, forwardAction, muteAction)
        } else {
            listOf(replayAction, playPauseAction, forwardAction)
        }

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspectOverride ?: UhMediaController.resolveActiveVideoAspectRatio())
            .setActions(actions)

        if (includeSourceRect) {
            val hostView = activity.findViewById<View>(UhHostViewIds.PERSISTENT_BROWSER_CONTAINER)
            if (hostView != null && hostView.width > 0 && hostView.height > 0) {
                val rect = Rect()
                hostView.getGlobalVisibleRect(rect)
                val snap = UhMediaController.state.value
                val vRect = snap.videoRect
                if (!rect.isEmpty && vRect != null && !snap.isDocumentFullscreen &&
                    (vRect.right - vRect.left) > 0.08f && (vRect.bottom - vRect.top) > 0.12f
                ) {
                    val w = rect.width().toFloat()
                    val h = rect.height().toFloat()
                    // Clamp bottom inside the actual video bounds and exclude bottom browser bar space.
                    val safeBottomNorm = vRect.bottom.coerceAtMost(0.88f)
                    val projected = Rect(
                        (rect.left + vRect.left * w).toInt().coerceIn(rect.left, rect.right - 16),
                        (rect.top + vRect.top * h).toInt().coerceIn(rect.top, rect.bottom - 16),
                        (rect.left + vRect.right * w).toInt().coerceIn(rect.left + 16, rect.right),
                        (rect.top + safeBottomNorm * h).toInt().coerceIn(rect.top + 16, rect.bottom),
                    )
                    if (!projected.isEmpty && projected.height() >= 32 && projected.width() >= 32) {
                        builder.setSourceRectHint(projected)
                    }
                } else if (!rect.isEmpty && snap.isDocumentFullscreen) {
                    builder.setSourceRectHint(rect)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
            builder.setAutoEnterEnabled(autoEnter)
        }
        return builder.build()
    }

    private fun pipPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).apply { setPackage(activity.packageName) }
        return PendingIntent.getBroadcast(
            activity,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
