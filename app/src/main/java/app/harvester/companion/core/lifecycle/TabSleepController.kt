package app.harvester.companion.core.lifecycle

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Build
import android.os.SystemClock
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.SessionService
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import app.harvester.companion.browser.tabs.TabHistoryStore
import app.harvester.companion.browser.tabs.TabMetaStore
import app.harvester.companion.browser.tabs.TabPreviewCache
import app.harvester.companion.components.Components
import app.harvester.companion.media.UhMediaController
import coil.Coil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.browser.engine.gecko.GeckoEngineSession
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.concept.engine.EngineSession
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages optional background tab sleep timers, Gecko session activation, critical memory-pressure
 * trimming, and application-wide child-process kill tracking without force-reloading healthy live tabs.
 */
internal class TabSleepController(
    private val app: Application,
    private val components: Components,
    private val scope: CoroutineScope,
    private val snapshotManager: SessionSnapshotManager,
    private val onWakeAutomations: () -> Unit,
) {
    companion object {
        private const val DEFAULT_SLEEP_DELAY_SEC = 0
    }

    @Volatile
    var isSleeping: Boolean = false
        private set

    @Volatile
    private var backgroundedAtMs: Long = 0L

    @Volatile
    private var activePipTabId: String? = null

    private var sleepJob: Job? = null
    private var processKillMonitorJob: Job? = null
    private val pendingRecoveryTabIds = ConcurrentHashMap.newKeySet<String>()
    private val watchedSessions = IdentityHashMap<EngineSession, Pair<String, EngineSession.Observer>>()

    fun setActivePipTabId(tabId: String?) {
        activePipTabId = tabId?.takeIf { it.isNotBlank() }
        if (activePipTabId != null) {
            sleepJob?.cancel()
            sleepJob = null
            val pipTab = components.store.state.tabs.firstOrNull { it.id == activePipTabId }
            setGeckoSessionActive(pipTab?.engineState?.engineSession, true)
        }
    }

    fun startProcessKillObserver() {
        if (processKillMonitorJob?.isActive == true) return
        processKillMonitorJob = scope.launch(Dispatchers.Main) {
            components.store.stateFlow.collect { state ->
                val activeSessions = IdentityHashMap<EngineSession, String>()
                state.tabs.forEach { tab ->
                    val session = tab.engineState.engineSession
                    if (session != null) {
                        activeSessions[session] = tab.id
                    }
                    if (tab.engineState.crashed) {
                        pendingRecoveryTabIds.add(tab.id)
                    }
                }

                // Prune observers for closed tabs or replaced sessions.
                val iterator = watchedSessions.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    val session = entry.key
                    val (watchedTabId, observer) = entry.value
                    val currentOwner = activeSessions[session]
                    if (currentOwner != watchedTabId) {
                        runCatching { session.unregister(observer) }
                        iterator.remove()
                    }
                }

                // Prune recovery flags for tabs that no longer exist.
                val liveTabIds = state.tabs.mapTo(HashSet(state.tabs.size)) { it.id }
                pendingRecoveryTabIds.retainAll(liveTabIds)

                // Register process-kill observers for any newly attached EngineSessions.
                activeSessions.forEach { (session, tabId) ->
                    if (!watchedSessions.containsKey(session)) {
                        val observer = object : EngineSession.Observer {
                            override fun onCrash() {
                                UHLog.w("gecko_recover", "Recorded background/active onCrash for tab $tabId")
                                pendingRecoveryTabIds.add(tabId)
                            }

                            override fun onProcessKilled() {
                                UHLog.w("gecko_recover", "Recorded background/active onProcessKilled for tab $tabId")
                                pendingRecoveryTabIds.add(tabId)
                            }
                        }
                        runCatching { session.register(observer) }
                        watchedSessions[session] = tabId to observer
                    }
                }
            }
        }
    }

    fun peekTabNeedsRecovery(tabId: String): Boolean = pendingRecoveryTabIds.contains(tabId)

    fun consumeTabNeedsRecovery(tabId: String): Boolean = pendingRecoveryTabIds.remove(tabId)

    fun clearTabNeedsRecovery(tabId: String) {
        pendingRecoveryTabIds.remove(tabId)
    }

    fun setGeckoSessionActive(engineSession: EngineSession?, active: Boolean) {
        val geckoWrapper = engineSession as? GeckoEngineSession ?: return
        try {
            val field = GeckoEngineSession::class.java.getDeclaredField("geckoSession")
            field.isAccessible = true
            val session = field.get(geckoWrapper) as? org.mozilla.geckoview.GeckoSession
            session?.setActive(active)
        } catch (_: Exception) {}
    }

    fun scheduleSleepIfEnabled(startedActivitiesProvider: () -> Int) {
        if (activePipTabId != null) return
        if (backgroundedAtMs == 0L) {
            backgroundedAtMs = SystemClock.elapsedRealtime()
        }
        val sleepSec = SettingsPrefs.getInt(app, SettingsPrefs.K_TAB_SLEEP_SECONDS, DEFAULT_SLEEP_DELAY_SEC)
        sleepJob?.cancel()
        if (sleepSec > 0) {
            sleepJob = scope.launch {
                delay(sleepSec * 1000L)
                enterSleepMode(startedActivitiesProvider())
            }
        }
    }

    fun enterSleepMode(startedActivities: Int) {
        if (startedActivities > 0 || isSleeping) return
        val pipId = activePipTabId
        if (pipId != null) {
            // Keep the active PiP tab awake even when paused for several minutes.
            scope.launch(Dispatchers.Main) {
                val state = components.store.state
                state.tabs.forEach { tab ->
                    if (tab.id == pipId || UhMediaController.isTabProtectedFromSleep(tab.id, app)) {
                        setGeckoSessionActive(tab.engineState.engineSession, true)
                    } else if (tab.engineState.engineSession != null) {
                        setGeckoSessionActive(tab.engineState.engineSession, false)
                        components.store.dispatch(EngineAction.SuspendEngineSessionAction(tab.id))
                    }
                }
            }
            return
        }
        isSleeping = true
        if (backgroundedAtMs == 0L) {
            backgroundedAtMs = SystemClock.elapsedRealtime()
        }
        scope.launch {
            snapshotManager.saveNormalSnapshot(flushEngine = true)
            withContext(Dispatchers.Main) {
                val state = components.store.state
                val selectedId = state.selectedTabId
                val pinnedIds = TabMetaStore.pinnedIdsFlow.value
                state.tabs.forEach { tab ->
                    val protectedMedia = UhMediaController.isTabProtectedFromSleep(tab.id, app)
                    if (protectedMedia) {
                        setGeckoSessionActive(tab.engineState.engineSession, true)
                    } else if (tab.id != selectedId && tab.id !in pinnedIds && tab.engineState.engineSession != null) {
                        setGeckoSessionActive(tab.engineState.engineSession, false)
                        components.store.dispatch(EngineAction.SuspendEngineSessionAction(tab.id))
                    }
                }
                runCatching { Coil.imageLoader(app).memoryCache?.clear() }
            }
        }
    }

    fun wakeFromSleepMode() {
        sleepJob?.cancel()
        sleepJob = null
        backgroundedAtMs = 0L
        isSleeping = false
        scope.launch(Dispatchers.Main) {
            GeckoWebExtensionBridge.ensureExtensionsHealthy(components.runtime)
            val state = components.store.state
            val selectedTab = state.tabs.firstOrNull { it.id == state.selectedTabId }
            // Only recover the selected tab if its engine session actually died or crashed in background;
            // never force-reload healthy live tabs after returning from another app or lock screen.
            if (selectedTab != null && (selectedTab.engineState.engineSession == null || selectedTab.engineState.crashed)) {
                pendingRecoveryTabIds.add(selectedTab.id)
            }
            setGeckoSessionActive(selectedTab?.engineState?.engineSession, true)
            onWakeAutomations()
            SessionService.startOrUpdate(
                context = app,
                isSleeping = false,
                hasTabs = components.store.state.tabs.isNotEmpty(),
                isForeground = true,
            )
            components.resumePendingNetworkDownloads()
        }
    }

    fun ensureSelectedTabAwake() {
        sleepJob?.cancel()
        sleepJob = null
        backgroundedAtMs = 0L
        isSleeping = false
        GeckoWebExtensionBridge.ensureExtensionsHealthy(components.runtime)
        val state = components.store.state
        val selectedTab = state.tabs.firstOrNull { it.id == state.selectedTabId }
        setGeckoSessionActive(selectedTab?.engineState?.engineSession, true)
    }

    fun handleTrimMemory(level: Int, startedActivities: Int) {
        val isUiHidden = level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        @Suppress("DEPRECATION")
        val isSevereBgTrim = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        @Suppress("DEPRECATION")
        val isModerateBgTrim = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
        } else {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        }
        @Suppress("DEPRECATION")
        val isCriticalRunningTrim = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL

        when {
            isSevereBgTrim || isCriticalRunningTrim -> {
                runCatching {
                    Coil.imageLoader(app).memoryCache?.clear()
                    TabPreviewCache.trimMemory(level)
                }
                suspendOldestInactiveBackgroundTabs(keepRecentCount = if (isSevereBgTrim) 0 else 1)
            }
            isModerateBgTrim && startedActivities == 0 -> {
                runCatching {
                    Coil.imageLoader(app).memoryCache?.clear()
                    TabPreviewCache.trimMemory(level)
                }
                suspendOldestInactiveBackgroundTabs(keepRecentCount = 2)
            }
            isUiHidden -> {
                runCatching { TabPreviewCache.trimMemory(level) }
                if (startedActivities == 0) {
                    scope.launch(Dispatchers.IO) {
                        snapshotManager.saveNormalSnapshot(flushEngine = true)
                    }
                }
            }
        }
    }

    private fun suspendOldestInactiveBackgroundTabs(keepRecentCount: Int) {
        scope.launch(Dispatchers.Main) {
            val state = components.store.state
            val selectedId = state.selectedTabId
            val pipId = activePipTabId
            val pinnedIds = TabMetaStore.pinnedIdsFlow.value
            val lastAccessed = TabHistoryStore.lastAccessedFlow.value
            val sortedCandidates = state.tabs
                .filter { tab ->
                    tab.id != selectedId &&
                        tab.id != pipId &&
                        tab.id !in pinnedIds &&
                        !UhMediaController.isTabProtectedFromSleep(tab.id, app) &&
                        tab.engineState.engineSession != null
                }
                .sortedBy { tab -> lastAccessed[tab.id] ?: tab.createdAt }
            val toSuspend = if (keepRecentCount > 0 && sortedCandidates.size > keepRecentCount) {
                sortedCandidates.dropLast(keepRecentCount)
            } else if (keepRecentCount > 0) {
                emptyList()
            } else {
                sortedCandidates
            }
            toSuspend.forEach { tab ->
                setGeckoSessionActive(tab.engineState.engineSession, false)
                components.store.dispatch(EngineAction.SuspendEngineSessionAction(tab.id))
            }
        }
    }
}
