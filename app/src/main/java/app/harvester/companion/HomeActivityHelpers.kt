package app.harvester.companion

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Build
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
import kotlinx.coroutines.launch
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

    fun navigateFromMenu(activity: HomeActivity, router: UhAppRouter, route: UhRoute) {
        activity.window?.decorView?.post {
            try {
                router.openLibrary(route)
            } catch (e: Exception) {
                UHLog.throwable("ui_error", "Menu navigation failed for route $route", e)
            }
        }
    }

    fun handleIntent(
        activity: HomeActivity,
        intent: Intent?,
        router: UhAppRouter,
        browserViewModel: BrowserViewModel,
    ) {
        if (intent == null) return

        val targetTabId = intent.getStringExtra(HomeActivity.EXTRA_SELECT_TAB_ID)
        if (!targetTabId.isNullOrBlank()) {
            intent.removeExtra(HomeActivity.EXTRA_SELECT_TAB_ID)
            browserViewModel.exitEditMode()
            val components = (activity.application as? UHApp)?.components
            if (components != null) {
                components.useCases.tabsUseCases.selectTab(targetTabId)
                if (router.currentRoute !is UhRoute.Browser) {
                    router.navigateToBrowser(deferRevealUntilFirstPaint = false)
                }
            }
            return
        }

        val url = intent.data?.toString()?.trim() ?: return
        val internalToken = intent.getStringExtra(EXTRA_INTERNAL_ROUTE_TOKEN)
        intent.removeExtra(EXTRA_INTERNAL_ROUTE_TOKEN)
        val approvedInternal = !internalToken.isNullOrBlank() &&
            approvedInternalUrls.remove(internalToken) == url &&
            url.startsWith("moz-extension://", ignoreCase = true)

        val isSupportedScheme = url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true) ||
            approvedInternal
        if (!isSupportedScheme) {
            UHLog.w("ui_warn", "Ignored unsupported intent URL: $url")
            return
        }
        try {
            if (router.currentRoute is UhRoute.Home) {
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
            var lastActionSignature: String? = null
            UhMediaController.state.collect { snap ->
                if (isInPipMode && !isTransitioningPip) {
                    val sig = "${snap.isPlaying}|${snap.isMuted}"
                    if (lastActionSignature != sig) {
                        lastActionSignature = sig
                        runCatching {
                            activity.setPictureInPictureParams(
                                buildPipParams(
                                    isPlaying = snap.isPlaying,
                                    isMuted = snap.isMuted,
                                    includeSourceRect = false,
                                ),
                            )
                        }
                    }
                } else if (!isInPipMode) {
                    lastActionSignature = null
                }
            }
        }
    }

    fun unregister() {
        if (receiverRegistered) {
            runCatching { activity.unregisterReceiver(pipActionReceiver) }
            receiverRegistered = false
        }
    }

    fun tryEnterPipIfVideoPlaying(isOnBrowserDestination: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!SettingsPrefs.getBool(activity, SettingsPrefs.K_PIP_ENABLED, true)) return
        if (!isOnBrowserDestination) return
        if (activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val tab = (activity.application as? UHApp)?.components?.store?.state?.selectedTab ?: return

        if (!UhMediaController.hasActivePlayingVideo(tab)) return

        val snap = UhMediaController.state.value
        try {
            isTransitioningPip = true
            val params = buildPipParams(isPlaying = true, isMuted = snap.isMuted, includeSourceRect = true)
            applyIsolationIfChanged(true)
            browserViewModel.setPipMode(true)
            val entered = activity.enterPictureInPictureMode(params)
            if (!entered) {
                isTransitioningPip = false
                applyIsolationIfChanged(false)
                browserViewModel.setPipMode(false)
            }
        } catch (e: Exception) {
            isTransitioningPip = false
            applyIsolationIfChanged(false)
            browserViewModel.setPipMode(false)
            UHLog.w("media", "PiP entry skipped: ${e.message}")
        }
    }

    fun onPipTransitioning(transitioning: Boolean) {
        isTransitioningPip = transitioning
        if (transitioning) {
            browserViewModel.setPipMode(true)
            applyIsolationIfChanged(true)
        }
    }

    fun onPipModeChanged(active: Boolean) {
        val wasInPip = isInPipMode
        isTransitioningPip = false
        isInPipMode = active
        browserViewModel.setPipMode(active)
        applyIsolationIfChanged(active)
        if (!active) {
            // When user drags PiP window to the bottom X dismiss target, Android exits PiP
            // while moving the Activity to CREATED/STOPPED (not RESUMED). Pause video cleanly.
            val dismissedToBackground = wasInPip && !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (dismissedToBackground) {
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
            .setAspectRatio(UhMediaController.resolveActiveVideoAspectRatio())
            .setActions(actions)

        if (includeSourceRect) {
            val hostView = activity.findViewById<View>(UhHostViewIds.PERSISTENT_BROWSER_CONTAINER)
            if (hostView != null && hostView.width > 0 && hostView.height > 0) {
                val rect = Rect()
                hostView.getGlobalVisibleRect(rect)
                val snap = UhMediaController.state.value
                val vRect = snap.videoRect
                if (!rect.isEmpty && vRect != null && !snap.isDocumentFullscreen &&
                    (vRect.right - vRect.left) > 0.08f && (vRect.bottom - vRect.top) > 0.08f
                ) {
                    val w = rect.width().toFloat()
                    val h = rect.height().toFloat()
                    val projected = Rect(
                        (rect.left + vRect.left * w).toInt().coerceIn(rect.left, rect.right - 16),
                        (rect.top + vRect.top * h).toInt().coerceIn(rect.top, rect.bottom - 16),
                        (rect.left + vRect.right * w).toInt().coerceIn(rect.left + 16, rect.right),
                        (rect.top + vRect.bottom * h).toInt().coerceIn(rect.top + 16, rect.bottom),
                    )
                    if (!projected.isEmpty) {
                        builder.setSourceRectHint(projected)
                    } else {
                        builder.setSourceRectHint(rect)
                    }
                } else if (!rect.isEmpty) {
                    builder.setSourceRectHint(rect)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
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
