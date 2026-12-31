package app.harvester.companion.update

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import app.harvester.companion.BuildConfig
import app.harvester.companion.UHLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Slim coordinator for update availability, Smart Delta eligibility, release history,
 * badge visibility, launch-sheet gating, and download/install lifecycle transitions.
 */
internal object UpdateRepository {

    const val UPDATES_SUBDIR = UpdateCacheManager.UPDATES_SUBDIR

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkInFlight = AtomicBoolean(false)
    private val releaseDownloadStarting = AtomicBoolean(false)

    private val _manifest = MutableStateFlow<UpdateManifestInfo?>(null)
    val manifest: StateFlow<UpdateManifestInfo?> = _manifest.asStateFlow()

    private val _releaseHistory = MutableStateFlow<List<ReleaseHistoryItem>>(emptyList())
    val releaseHistory: StateFlow<List<ReleaseHistoryItem>> = _releaseHistory.asStateFlow()

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    private val _updateBadgeVisible = MutableStateFlow(false)
    val updateBadgeVisible: StateFlow<Boolean> = _updateBadgeVisible.asStateFlow()

    private val _showLaunchSheet = MutableStateFlow(false)
    val showLaunchSheet: StateFlow<Boolean> = _showLaunchSheet.asStateFlow()

    private val _lastCheckedMs = MutableStateFlow(0L)
    val lastCheckedMs: StateFlow<Long> = _lastCheckedMs.asStateFlow()

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    private val _installedFingerprint = MutableStateFlow("")
    val installedFingerprint: StateFlow<String> = _installedFingerprint.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var launchSheetPromptedCode: Int = 0

    @Volatile
    private var lastLaunchSheetShownMs: Long = 0L

    private val reconnectCallbackLock = Any()
    private var reconnectCallback: ConnectivityManager.NetworkCallback? = null
    private val transientRetryCount = AtomicInteger(0)
    private val maxTransientRetries = 2

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        _lastCheckedMs.value = UpdatePrefs.getLastCheckedMs(appCtx)
        if (_installedFingerprint.value.isBlank()) {
            _installedFingerprint.value = UpdateIntegrityVerifier.getInstalledSigningFingerprint(appCtx)
        }
        val prevKnownCode = UpdatePrefs.getLastKnownVersionCode(appCtx)
        val prevNotifiedUpgradeCode = UpdatePrefs.getLastUpgradeNotifiedCode(appCtx)
        if (prevKnownCode == 0 && prevNotifiedUpgradeCode == 0) {
            UpdatePrefs.setLastUpgradeNotifiedCode(appCtx, BuildConfig.VERSION_CODE)
        } else if (
            prevKnownCode in 1 until BuildConfig.VERSION_CODE ||
            (prevNotifiedUpgradeCode in 1 until BuildConfig.VERSION_CODE)
        ) {
            UpdatePrefs.setLastUpgradeNotifiedCode(appCtx, BuildConfig.VERSION_CODE)
            UhUpdateNotification.safeNotify(
                appCtx,
                UhUpdateNotification.UPDATED_NOTIFICATION_ID,
                UhUpdateNotification.createUpdatedNotification(appCtx, BuildConfig.VERSION_NAME),
            )
        }
        UpdateCacheManager.cleanStaleApkAfterUpgrade(appCtx)
        refreshCacheSize(appCtx)
        val cur = _downloadState.value
        val alreadyActive = cur is UpdateDownloadState.Downloading ||
            cur is UpdateDownloadState.Patching ||
            cur is UpdateDownloadState.Verifying ||
            cur is UpdateDownloadState.Installing ||
            cur is UpdateDownloadState.ReadyToInstall
        if (!alreadyActive) {
            UpdateCacheManager.restoreVerifiedReadyState(appCtx)?.let { ready ->
                _downloadState.value = ready
                _updateBadgeVisible.value = true
            }
        }
        if (_manifest.value == null) {
            val cached = UpdatePrefs.loadCachedManifest(appCtx)
            if (cached != null && cached.versionCode > BuildConfig.VERSION_CODE) {
                if (cached.channel == UpdatePrefs.getChannel(appCtx)) {
                    // Publish cached manifest immediately without blocking on 210MB base-APK SHA-256.
                    _manifest.value = cached
                    recomputeBadge(appCtx, cached)
                    launchAsyncDeltaEvaluation(appCtx, cached)
                }
            } else if (cached != null) {
                UpdatePrefs.clearCachedManifest(appCtx)
            }
        }
        // Precompute installed base-APK SHA-256 asynchronously on launch so starting a download is instant.
        scope.launch {
            runCatching { UpdateDeltaPatcher.getInstalledApkSha256(appCtx) }
        }
    }

    fun needsNotificationPermissionPrompt(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return !UhUpdateNotification.canPostNotifications(context) &&
            !UpdatePrefs.hasPromptedNotificationPermission(context)
    }

    fun onFreshAppLaunch(context: Context? = null) {
        launchSheetPromptedCode = 0
        lastLaunchSheetShownMs = 0L
        if (context != null && !UpdatePrefs.isAutoCheckEnabled(context)) {
            _showLaunchSheet.value = false
        }
    }

    fun onWarmForegroundResume() {
        // Re-prompt on long-lived warm resume (> 6 hours) without re-nagging after brief app switches.
        if (!_showLaunchSheet.value &&
            lastLaunchSheetShownMs > 0L &&
            (System.currentTimeMillis() - lastLaunchSheetShownMs) > 6L * 60L * 60L * 1000L
        ) {
            launchSheetPromptedCode = 0
        }
    }

    fun onAutoCheckToggled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        if (!enabled) {
            _showLaunchSheet.value = false
            launchSheetPromptedCode = 0
            unregisterReconnectRetry(appCtx)
            return
        }
        launchSheetPromptedCode = 0
        ensureLaunchSheetPromptedIfEligible(appCtx)
        checkForUpdates(appCtx, userInitiated = false)
    }

    fun ensureLaunchSheetPromptedIfEligible(context: Context) {
        val appCtx = context.applicationContext
        val ready = (_downloadState.value as? UpdateDownloadState.ReadyToInstall)
            ?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
        if (!UpdatePrefs.isAutoCheckEnabled(appCtx) && ready == null) {
            _showLaunchSheet.value = false
            return
        }
        val channel = UpdatePrefs.getChannel(appCtx)
        val existingManifest = _manifest.value?.takeIf {
            it.versionCode > BuildConfig.VERSION_CODE &&
                (it.channel == channel || (ready != null && ready.versionCode == it.versionCode))
        }
        val cachedManifest = existingManifest ?: UpdatePrefs.loadCachedManifest(appCtx)?.takeIf {
            it.versionCode > BuildConfig.VERSION_CODE &&
                (it.channel == channel || (ready != null && ready.versionCode == it.versionCode))
        }
        val candidate = cachedManifest ?: if (ready != null) {
            val hist = _releaseHistory.value.firstOrNull { it.versionCode == ready.versionCode }
            val readyChannel = if (hist != null) {
                if (hist.isPrerelease) UpdateChannel.DEV else UpdateChannel.STABLE
            } else {
                channel
            }
            val apkSize = runCatching { File(ready.apkPath).takeIf { it.exists() }?.length() ?: 0L }.getOrDefault(0L)
            val resolvedHistUrl = hist?.let {
                UpdateMirrorResolver.selectAbiApkUrl(it.apkUrlArm64, it.apkUrlArm32, it.apkUrlUniversal)
            }.orEmpty().ifBlank { UpdatePrefs.activeUrl(appCtx) }
            UpdateManifestInfo(
                versionCode = ready.versionCode,
                versionName = ready.versionName.ifBlank { hist?.versionName.orEmpty().ifBlank { ready.versionCode.toString() } },
                apkUrlArm64 = hist?.apkUrlArm64.orEmpty(),
                apkUrlArm32 = hist?.apkUrlArm32.orEmpty(),
                apkUrl = resolvedHistUrl,
                selectedApkUrl = resolvedHistUrl,
                sha256 = ready.sha256Digest.ifBlank { hist?.sha256.orEmpty().ifBlank { UpdatePrefs.activeSha256(appCtx) } },
                changelog = hist?.notes.orEmpty().ifBlank {
                    "Update v${ready.versionName} is downloaded, verified, and ready to install."
                },
                builtAt = hist?.publishedAt.orEmpty(),
                apkSizeBytes = apkSize.takeIf { it > 0L } ?: (hist?.apkSizeBytes ?: 0L),
                channel = readyChannel,
            )
        } else {
            null
        }
        if (candidate != null) {
            if (_manifest.value == null || _manifest.value?.versionCode != candidate.versionCode) {
                _manifest.value = candidate
            }
            recomputeBadge(appCtx, candidate)
            maybeShowLaunchSheetOnce(appCtx, candidate, candidate.channel, userInitiated = false)
        }
    }

    fun checkForUpdatesOnLaunch(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            init(appCtx)
            if (!UpdatePrefs.isAutoCheckEnabled(appCtx)) {
                _showLaunchSheet.value = false
                return@launch
            }
            ensureLaunchSheetPromptedIfEligible(appCtx)
            checkForUpdates(appCtx, userInitiated = false)
        }
    }

    fun checkForUpdates(
        context: Context,
        userInitiated: Boolean = true,
        channelOverride: UpdateChannel? = null,
    ) {
        val appCtx = context.applicationContext
        if (userInitiated) {
            transientRetryCount.set(0)
        }
        if (!checkInFlight.compareAndSet(false, true)) {
            if (!userInitiated && UpdatePrefs.isAutoCheckEnabled(appCtx)) {
                ensureLaunchSheetPromptedIfEligible(appCtx)
            }
            return
        }

        val channel = channelOverride ?: UpdatePrefs.getChannel(appCtx)
        if (channelOverride != null) {
            UpdatePrefs.setChannel(appCtx, channelOverride)
        }

        val currentState = _downloadState.value
        val isDownloadBusy = currentState is UpdateDownloadState.Downloading ||
            currentState is UpdateDownloadState.Patching ||
            currentState is UpdateDownloadState.Verifying ||
            currentState is UpdateDownloadState.Installing
        val hasReadyPackage = currentState is UpdateDownloadState.ReadyToInstall

        if (!isDownloadBusy && (!hasReadyPackage || userInitiated)) {
            if (!hasReadyPackage) {
                _downloadState.value = UpdateDownloadState.Checking
            }
        }

        scope.launch {
            try {
                supervisorScope {
                    val releasesDeferred = async {
                        runCatching { UpdateManifestClient.fetchReleaseHistory(appCtx) }.getOrDefault(emptyList())
                    }
                    val manifestDeferred = async {
                        runCatching { UpdateManifestClient.fetchManifest(channel, appCtx) }.getOrNull()
                    }

                    // Fast path: publish raw manifest and reveal launch sheet IMMEDIATELY without
                    // stalling on 210MB installed-APK SHA-256 hashing or GitHub Releases API pagination.
                    val rawManifest = manifestDeferred.await()
                    if (rawManifest != null) {
                        unregisterReconnectRetry(appCtx)
                        val existing = _manifest.value
                        val immediateManifest = if (
                            existing != null &&
                            existing.versionCode == rawManifest.versionCode &&
                            existing.channel == rawManifest.channel &&
                            existing.deltaEligible
                        ) {
                            rawManifest.copy(
                                deltaPatch = existing.deltaPatch ?: rawManifest.deltaPatch,
                                deltaEligible = existing.deltaEligible,
                                deltaStatusReason = existing.deltaStatusReason,
                            )
                        } else {
                            rawManifest
                        }
                        _manifest.value = immediateManifest
                        if (immediateManifest.versionCode > BuildConfig.VERSION_CODE) {
                            UpdatePrefs.saveCachedManifest(appCtx, immediateManifest)
                        } else {
                            UpdatePrefs.clearCachedManifest(appCtx)
                        }
                        recomputeBadge(appCtx, immediateManifest)
                        if (!userInitiated && immediateManifest.versionCode > BuildConfig.VERSION_CODE) {
                            maybeShowLaunchSheetOnce(appCtx, immediateManifest, channel, userInitiated = false)
                        }
                        if (immediateManifest.versionCode > BuildConfig.VERSION_CODE && !immediateManifest.deltaEligible) {
                            launchAsyncDeltaEvaluation(appCtx, immediateManifest)
                        }
                    }

                    val fetchedReleases = releasesDeferred.await()
                    if (fetchedReleases.isNotEmpty()) {
                        _releaseHistory.value = fetchedReleases
                    }

                    val releaseFallback = UpdateManifestClient.synthesizeManifestFromReleases(channel, fetchedReleases)
                    var fetchedManifest = when {
                        rawManifest == null -> releaseFallback
                        releaseFallback != null && releaseFallback.versionCode > rawManifest.versionCode -> releaseFallback
                        else -> rawManifest
                    }
                    if (fetchedManifest != null) {
                        transientRetryCount.set(0)
                        unregisterReconnectRetry(appCtx)
                        fetchedManifest = UpdateManifestClient.enrichManifestFromReleases(fetchedManifest, fetchedReleases)
                        if (fetchedManifest.apkSizeBytes <= 0L && fetchedManifest.selectedApkUrl.isNotBlank()) {
                            val probedSize = UpdateManifestClient.probeApkSize(fetchedManifest.selectedApkUrl)
                            if (probedSize > 0L) {
                                fetchedManifest = fetchedManifest.copy(apkSizeBytes = probedSize)
                            }
                        }
                        // Publish enriched manifest first so launch sheet shows right away even when falling back to Releases API.
                        val currentShown = _manifest.value
                        val mergedPreDelta = if (
                            currentShown != null &&
                            currentShown.versionCode == fetchedManifest.versionCode &&
                            currentShown.channel == fetchedManifest.channel &&
                            currentShown.deltaEligible
                        ) {
                            fetchedManifest.copy(
                                deltaPatch = currentShown.deltaPatch ?: fetchedManifest.deltaPatch,
                                deltaEligible = currentShown.deltaEligible,
                                deltaStatusReason = currentShown.deltaStatusReason,
                            )
                        } else {
                            fetchedManifest
                        }
                        _manifest.value = mergedPreDelta
                        if (mergedPreDelta.versionCode > BuildConfig.VERSION_CODE) {
                            UpdatePrefs.saveCachedManifest(appCtx, mergedPreDelta)
                        } else {
                            UpdatePrefs.clearCachedManifest(appCtx)
                        }
                        val now = System.currentTimeMillis()
                        UpdatePrefs.setLastCheckedMs(appCtx, now)
                        _lastCheckedMs.value = now
                        recomputeBadge(appCtx, mergedPreDelta)
                        handlePostCheckState(appCtx, mergedPreDelta, channel, userInitiated, isDownloadBusy)
                        if (mergedPreDelta.versionCode > BuildConfig.VERSION_CODE) {
                            launchAsyncDeltaEvaluation(appCtx, mergedPreDelta)
                        }
                    } else {
                        recomputeBadge(appCtx, _manifest.value)
                        handlePostCheckState(appCtx, null, channel, userInitiated, isDownloadBusy)
                        if (!userInitiated && UpdatePrefs.isAutoCheckEnabled(appCtx)) {
                            registerOneShotReconnectRetry(appCtx)
                            scheduleTransientRetryIfOnline(appCtx)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UHLog.throwable("update", "Update check error", e)
                if (!isDownloadBusy && _downloadState.value !is UpdateDownloadState.ReadyToInstall) {
                    _downloadState.value = UpdateDownloadState.Error(
                        message = e.message ?: "Unable to check for updates",
                        canRetry = true,
                    )
                }
            } finally {
                checkInFlight.set(false)
                refreshCacheSize(appCtx)
            }
        }
    }

    private fun launchAsyncDeltaEvaluation(context: Context, manifest: UpdateManifestInfo) {
        if (manifest.allDeltaCandidates().isEmpty()) return
        scope.launch {
            val evaluated = runCatching { evaluateDeltaEligibility(context, manifest) }.getOrNull() ?: return@launch
            val cur = _manifest.value
            if (cur != null && cur.versionCode == evaluated.versionCode && cur.channel == evaluated.channel) {
                val updated = cur.copy(
                    deltaPatch = evaluated.deltaPatch ?: cur.deltaPatch,
                    deltaEligible = evaluated.deltaEligible,
                    deltaStatusReason = evaluated.deltaStatusReason,
                )
                _manifest.value = updated
                if (updated.versionCode > BuildConfig.VERSION_CODE) {
                    UpdatePrefs.saveCachedManifest(context, updated)
                }
            }
        }
    }

    private fun registerOneShotReconnectRetry(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        synchronized(reconnectCallbackLock) {
            if (reconnectCallback != null) return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    unregisterReconnectRetry(context)
                    if (UpdatePrefs.isAutoCheckEnabled(context)) {
                        checkForUpdates(context, userInitiated = false)
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching {
                cm.registerNetworkCallback(request, callback)
                reconnectCallback = callback
            }
        }
    }

    private fun unregisterReconnectRetry(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        synchronized(reconnectCallbackLock) {
            val cb = reconnectCallback ?: return
            reconnectCallback = null
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    private fun scheduleTransientRetryIfOnline(context: Context) {
        val attempt = transientRetryCount.incrementAndGet()
        if (attempt > maxTransientRetries) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return) ?: return
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
        val delayMs = if (attempt == 1) 4_000L else 12_000L
        scope.launch {
            delay(delayMs)
            if (UpdatePrefs.isAutoCheckEnabled(context) && _manifest.value == null) {
                checkForUpdates(context, userInitiated = false)
            }
        }
    }

    private fun evaluateDeltaEligibility(
        context: Context,
        manifest: UpdateManifestInfo,
    ): UpdateManifestInfo {
        val eval = UpdateDeltaMatcher.evaluate(
            manifestVersionCode = manifest.versionCode,
            manifestChannel = manifest.channel,
            defaultChannel = UpdateMirrorResolver.defaultChannel(),
            installedVersionCode = BuildConfig.VERSION_CODE,
            candidates = manifest.allDeltaCandidates(),
            baseShaVerifier = { expectedSha ->
                UpdateDeltaPatcher.verifyBaseApkMatches(context, expectedSha)
            },
        )
        return manifest.copy(
            deltaPatch = eval.matchedPatch ?: manifest.deltaPatch,
            deltaEligible = eval.eligible,
            deltaStatusReason = eval.reason,
        )
    }

    private fun maybeShowLaunchSheetOnce(
        context: Context,
        info: UpdateManifestInfo,
        channel: UpdateChannel,
        userInitiated: Boolean,
    ) {
        val isReadyForVersion = (_downloadState.value as? UpdateDownloadState.ReadyToInstall)
            ?.versionCode == info.versionCode
        val shouldShow = UpdateLaunchPromptPolicy.shouldShowSheet(
            manifestVersionCode = info.versionCode,
            installedVersionCode = BuildConfig.VERSION_CODE,
            autoCheckEnabled = UpdatePrefs.isAutoCheckEnabled(context),
            isVersionSkipped = UpdatePrefs.isVersionSkipped(context, info.versionCode, channel),
            promptedVersionCode = launchSheetPromptedCode,
            isReadyForVersion = isReadyForVersion,
            userInitiated = userInitiated,
            isAlreadyShowingSameVersion = _showLaunchSheet.value && _manifest.value?.versionCode == info.versionCode,
        )
        if (!shouldShow) return
        lastLaunchSheetShownMs = System.currentTimeMillis()
        _showLaunchSheet.value = true
    }

    fun markLaunchSheetPresented(versionCode: Int) {
        if (versionCode > BuildConfig.VERSION_CODE) {
            launchSheetPromptedCode = versionCode
            lastLaunchSheetShownMs = System.currentTimeMillis()
        }
    }

    private fun handlePostCheckState(
        context: Context,
        info: UpdateManifestInfo?,
        channel: UpdateChannel,
        userInitiated: Boolean,
        isDownloadBusy: Boolean,
    ) {
        if (info == null) {
            if (!isDownloadBusy && _downloadState.value !is UpdateDownloadState.ReadyToInstall) {
                _downloadState.value = UpdateDownloadState.Error(
                    message = "Could not reach the update server. Check your connection and retry.",
                    canRetry = true,
                )
            }
            if (!userInitiated) {
                ensureLaunchSheetPromptedIfEligible(context)
            }
            return
        }

        val isNewer = info.versionCode > BuildConfig.VERSION_CODE
        if (!isNewer) {
            if (!isDownloadBusy) {
                _downloadState.value = UpdateDownloadState.UpToDate(System.currentTimeMillis())
            }
            _showLaunchSheet.value = false
            return
        }

        val existingApk = UpdateCacheManager.findCachedApkForVersion(context, info.versionName)
        if (existingApk != null && UpdateIntegrityVerifier.isValidZipHeader(existingApk)) {
            val verified = UpdateIntegrityVerifier.verifyApk(context, existingApk, info.sha256)
            if (verified.isValid) {
                _downloadState.value = UpdateDownloadState.ReadyToInstall(
                    versionName = info.versionName,
                    versionCode = info.versionCode,
                    apkPath = existingApk.absolutePath,
                    sha256Verified = verified.sha256Checked,
                    sha256Digest = verified.sha256Hex,
                    signatureVerified = verified.signatureVerified,
                    stagedSessionId = null,
                )
                maybeShowLaunchSheetOnce(context, info, channel, userInitiated)
                return
            }
        }

        val cur = _downloadState.value
        val preserveReady = cur is UpdateDownloadState.ReadyToInstall && cur.versionCode >= info.versionCode
        if (!isDownloadBusy && !preserveReady && cur !is UpdateDownloadState.Paused) {
            _downloadState.value = UpdateDownloadState.Idle
        }

        val isSkipped = UpdatePrefs.isVersionSkipped(context, info.versionCode, channel)
        if (!userInitiated && !isSkipped) {
            maybeShowLaunchSheetOnce(context, info, channel, userInitiated = false)
            if (UpdatePrefs.isAutoDownloadEnabled(context) && !isDownloadBusy && !preserveReady) {
                val guardReason = UpdateGuards.autoDownloadBlockReason(context, UpdatePrefs.getNetworkPolicy(context))
                if (guardReason == null) {
                    startDownload(context, info, isAutoDownload = true)
                }
            }
        }
    }

    fun startReleaseDownload(
        context: Context,
        item: ReleaseHistoryItem,
        selectedApkUrl: String,
    ) {
        val cur = _downloadState.value
        val isBusy = cur is UpdateDownloadState.Downloading ||
            cur is UpdateDownloadState.Patching ||
            cur is UpdateDownloadState.Verifying ||
            cur is UpdateDownloadState.Installing
        if (isBusy || !releaseDownloadStarting.compareAndSet(false, true)) return

        val appCtx = context.applicationContext
        val releaseVersionName = item.versionName.ifBlank { item.tagName }
        _downloadState.value = UpdateDownloadState.Downloading(
            versionName = releaseVersionName,
            versionCode = item.versionCode,
            bytesDownloaded = UpdateCacheManager.partialBytesForVersion(appCtx, releaseVersionName),
            totalBytes = item.apkSizeBytes.takeIf { it > 0L } ?: -1L,
            speedBps = null,
            etaSeconds = null,
            mirrorLabel = "Connecting…",
            isAutoDownload = false,
            isDelta = false,
        )
        scope.launch {
            try {
                val channel = if (item.isPrerelease) UpdateChannel.DEV else UpdateChannel.STABLE
                val currentManifest = _manifest.value
                val manifestCandidates = if (
                    currentManifest != null &&
                    currentManifest.versionCode == item.versionCode &&
                    currentManifest.channel == channel
                ) {
                    currentManifest.allDeltaCandidates()
                } else {
                    emptyList()
                }

                val historyCandidates = ArrayList<UpdateDeltaPatchInfo>()
                if (manifestCandidates.isEmpty()) {
                    item.deltaAssets.forEach { asset ->
                        val baseRel = _releaseHistory.value.firstOrNull {
                            it.versionCode == asset.fromVersionCode &&
                                it.isPrerelease == item.isPrerelease &&
                                it.sha256.length == 64
                        }
                        if (baseRel != null && asset.patchSha256.length == 64 && asset.patchSizeBytes > 0L) {
                            historyCandidates.add(asset.copy(fromSha256 = baseRel.sha256))
                        }
                    }
                    if (historyCandidates.isEmpty()) {
                        val prefersArm64 = UpdateMirrorResolver.primaryAbi().startsWith("arm64", ignoreCase = true)
                        val historyDeltaUrl = if (prefersArm64) item.deltaUrlArm64 else item.deltaUrlArm32
                        if (
                            item.deltaFromVersionCode == BuildConfig.VERSION_CODE &&
                            historyDeltaUrl.isNotBlank() &&
                            item.deltaSha256.length == 64 &&
                            item.deltaSizeBytes > 0L
                        ) {
                            val baseRelease = _releaseHistory.value.firstOrNull {
                                it.versionCode == item.deltaFromVersionCode &&
                                    it.isPrerelease == item.isPrerelease &&
                                    it.sha256.length == 64
                            }
                            baseRelease?.let { prev ->
                                historyCandidates.add(
                                    UpdateDeltaPatchInfo(
                                        fromVersionCode = item.deltaFromVersionCode,
                                        fromSha256 = prev.sha256,
                                        patchUrl = historyDeltaUrl,
                                        patchSizeBytes = item.deltaSizeBytes,
                                        patchSha256 = item.deltaSha256,
                                    ),
                                )
                            }
                        }
                    }
                }
                val combinedDeltas = manifestCandidates.ifEmpty { historyCandidates }

                val rawInfo = UpdateManifestInfo(
                    versionCode = item.versionCode,
                    versionName = item.versionName.ifBlank { item.tagName },
                    apkUrlArm64 = item.apkUrlArm64,
                    apkUrlArm32 = item.apkUrlArm32,
                    apkUrl = selectedApkUrl,
                    selectedApkUrl = selectedApkUrl,
                    sha256 = item.sha256,
                    changelog = item.notes,
                    builtAt = item.publishedAt,
                    apkSizeBytes = item.apkSizeBytes,
                    channel = channel,
                    deltaPatch = combinedDeltas.firstOrNull(),
                    deltaPatches = combinedDeltas,
                )
                val evaluated = evaluateDeltaEligibility(appCtx, rawInfo)
                startDownload(
                    context = appCtx,
                    info = evaluated,
                    isAutoDownload = false,
                    ignoreNetworkPolicy = true,
                )
            } finally {
                releaseDownloadStarting.set(false)
            }
        }
    }

    fun startDownload(
        context: Context,
        info: UpdateManifestInfo,
        isAutoDownload: Boolean = false,
        ignoreNetworkPolicy: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        if (UpdatePrefs.isVersionSkipped(appCtx, info.versionCode, info.channel)) {
            UpdatePrefs.clearSkippedVersion(appCtx)
        }
        val policy = UpdatePrefs.getNetworkPolicy(appCtx)
        val delta = if (info.hasUsableDelta()) info.deltaPatch else null
        val plannedSize = info.effectiveDownloadSizeBytes().coerceAtLeast(-1L)

        if (!ignoreNetworkPolicy) {
            val blocked = if (isAutoDownload) {
                UpdateGuards.autoDownloadBlockReason(appCtx, policy)
            } else {
                UpdateGuards.networkBlockReason(appCtx, policy)
            }
            if (blocked != null) {
                val copied = UpdateCacheManager.partialBytesForVersion(appCtx, info.versionName)
                _downloadState.value = UpdateDownloadState.Paused(
                    versionName = info.versionName,
                    versionCode = info.versionCode,
                    bytesDownloaded = copied,
                    totalBytes = plannedSize,
                    reason = blocked,
                    waitingForPolicy = true,
                )
                UhUpdateNotification.safeNotify(
                    appCtx,
                    UhUpdateNotification.NOTIFICATION_ID,
                    UhUpdateNotification.createPausedNotification(
                        context = appCtx,
                        versionName = info.versionName,
                        bytesDownloaded = copied,
                        totalBytes = plannedSize,
                        reason = blocked,
                    ),
                )
                return
            }
        }

        UpdatePrefs.saveActiveDownloadMeta(
            ctx = appCtx,
            versionCode = info.versionCode,
            versionName = info.versionName,
            apkUrl = info.selectedApkUrl,
            sha256 = info.sha256,
            isAutoDownload = isAutoDownload,
            deltaUrl = delta?.patchUrl.orEmpty(),
            deltaSha256 = delta?.patchSha256.orEmpty(),
            deltaFromSha256 = delta?.fromSha256.orEmpty(),
            deltaSizeBytes = delta?.patchSizeBytes ?: 0L,
        )

        _downloadState.value = UpdateDownloadState.Downloading(
            versionName = info.versionName,
            versionCode = info.versionCode,
            bytesDownloaded = UpdateCacheManager.partialBytesForVersion(appCtx, info.versionName),
            totalBytes = plannedSize,
            speedBps = null,
            etaSeconds = null,
            mirrorLabel = "Connecting…",
            isAutoDownload = isAutoDownload,
            isDelta = delta != null,
        )

        val intent = Intent(appCtx, UhUpdateService::class.java).apply {
            action = UhUpdateService.ACTION_START
            putExtra(UhUpdateService.EXTRA_VERSION_NAME, info.versionName)
            putExtra(UhUpdateService.EXTRA_VERSION_CODE, info.versionCode)
            putExtra(UhUpdateService.EXTRA_APK_URL, info.selectedApkUrl)
            putExtra(UhUpdateService.EXTRA_SHA256, info.sha256)
            putExtra(UhUpdateService.EXTRA_IS_AUTO, isAutoDownload)
            if (delta != null) {
                putExtra(UhUpdateService.EXTRA_DELTA_URL, delta.patchUrl)
                putExtra(UhUpdateService.EXTRA_DELTA_SHA256, delta.patchSha256)
                putExtra(UhUpdateService.EXTRA_DELTA_FROM_SHA256, delta.fromSha256)
                putExtra(UhUpdateService.EXTRA_DELTA_SIZE, delta.patchSizeBytes)
            }
        }
        if (!app.harvester.companion.safeStartForegroundService(appCtx, intent, "update")) {
            _downloadState.value = UpdateDownloadState.Paused(
                versionName = info.versionName,
                versionCode = info.versionCode,
                bytesDownloaded = UpdateCacheManager.partialBytesForVersion(appCtx, info.versionName),
                totalBytes = info.effectiveDownloadSizeBytes(),
                reason = "Paused until app returns to foreground",
                waitingForPolicy = true,
            )
        }
    }

    fun pauseDownload(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.startService(Intent(appCtx, UhUpdateService::class.java).apply {
                action = UhUpdateService.ACTION_PAUSE
            })
        }
    }

    fun resumeDownload(context: Context, ignoreNetworkPolicy: Boolean = false) {
        val appCtx = context.applicationContext
        val policy = UpdatePrefs.getNetworkPolicy(appCtx)
        if (!ignoreNetworkPolicy) {
            val blocked = UpdateGuards.networkBlockReason(appCtx, policy)
            if (blocked != null) {
                val activeName = UpdatePrefs.activeVersionName(appCtx)
                val activeCode = UpdatePrefs.activeVersionCode(appCtx)
                val deltaSize = UpdatePrefs.activeDeltaSizeBytes(appCtx)
                val expectedTotal = if (deltaSize > 0L) deltaSize else (_manifest.value?.apkSizeBytes ?: -1L)
                _downloadState.value = UpdateDownloadState.Paused(
                    versionName = activeName,
                    versionCode = activeCode,
                    bytesDownloaded = UpdateCacheManager.partialBytesForVersion(appCtx, activeName),
                    totalBytes = expectedTotal,
                    reason = blocked,
                    waitingForPolicy = true,
                )
                return
            }
        }
        val resumeIntent = Intent(appCtx, UhUpdateService::class.java).apply {
            action = UhUpdateService.ACTION_RESUME
        }
        if (!app.harvester.companion.safeStartForegroundService(appCtx, resumeIntent, "update")) {
            val activeName = UpdatePrefs.activeVersionName(appCtx)
            val activeCode = UpdatePrefs.activeVersionCode(appCtx)
            val deltaSize = UpdatePrefs.activeDeltaSizeBytes(appCtx)
            val expectedTotal = if (deltaSize > 0L) deltaSize else (_manifest.value?.apkSizeBytes ?: -1L)
            _downloadState.value = UpdateDownloadState.Paused(
                versionName = activeName,
                versionCode = activeCode,
                bytesDownloaded = UpdateCacheManager.partialBytesForVersion(appCtx, activeName),
                totalBytes = expectedTotal,
                reason = "Paused until app returns to foreground",
                waitingForPolicy = true,
            )
        }
    }

    fun cancelDownload(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.startService(Intent(appCtx, UhUpdateService::class.java).apply {
                action = UhUpdateService.ACTION_CANCEL
            })
        }
        UpdatePrefs.clearActiveDownloadMeta(appCtx)
        UhUpdateNotification.cancelAll(appCtx)
        UpdateCacheManager.deletePartialFiles(appCtx)
        _downloadState.value = UpdateDownloadState.Idle
        refreshCacheSize(appCtx)
    }

    fun dismissLaunchSheet() {
        _manifest.value?.versionCode?.let { vc ->
            if (vc > BuildConfig.VERSION_CODE) launchSheetPromptedCode = vc
        }
        _showLaunchSheet.value = false
    }

    fun skipCurrentVersion(context: Context) {
        val info = _manifest.value ?: return
        launchSheetPromptedCode = info.versionCode
        UpdatePrefs.setSkippedVersion(context.applicationContext, info.versionCode, info.channel)
        _showLaunchSheet.value = false
        recomputeBadge(context.applicationContext, info)
    }

    fun onProgressUpdate(state: UpdateDownloadState) {
        _downloadState.value = state
    }

    fun onReadyStateUpdated(state: UpdateDownloadState.ReadyToInstall) {
        if (state.versionCode <= BuildConfig.VERSION_CODE) return
        _downloadState.value = state
        _updateBadgeVisible.value = true
        (appContext ?: PackageInstallerStager.currentForegroundActivity())?.let { ctx ->
            refreshCacheSize(ctx)
            ensureLaunchSheetPromptedIfEligible(ctx)
        }
    }

    fun onInstallError(context: Context, message: String) {
        _downloadState.value = UpdateDownloadState.Error(message = message, canRetry = true)
        UhUpdateNotification.safeNotify(
            context,
            UhUpdateNotification.READY_NOTIFICATION_ID,
            UhUpdateNotification.createFailedNotification(context, message),
        )
    }

    fun clearUpdateCache(context: Context) {
        val appCtx = context.applicationContext
        UpdateCacheManager.clearAllCachedFiles(appCtx)
        if (_downloadState.value is UpdateDownloadState.ReadyToInstall ||
            _downloadState.value is UpdateDownloadState.Paused
        ) {
            _downloadState.value = UpdateDownloadState.Idle
        }
        refreshCacheSize(appCtx)
    }

    suspend fun verifyCachedApk(context: Context): ApkVerificationResult? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val apk = UpdateCacheManager.latestCachedApk(appCtx) ?: return@withContext null
        val expectedSha = _manifest.value?.sha256.orEmpty().ifBlank { UpdatePrefs.activeSha256(appCtx) }
        UpdateIntegrityVerifier.verifyApk(appCtx, apk, expectedSha)
    }

    fun refreshCacheSize(context: Context) {
        _cacheSizeBytes.value = UpdateCacheManager.computeCacheSizeBytes(context)
    }

    fun updatesDir(context: Context): File = UpdateCacheManager.updatesDir(context)

    fun safeVersionTag(versionName: String): String = UpdateCacheManager.safeVersionTag(versionName)

    private fun recomputeBadge(context: Context, info: UpdateManifestInfo?) {
        val ready = _downloadState.value is UpdateDownloadState.ReadyToInstall
        val availableAndUnskipped = info != null &&
            info.versionCode > BuildConfig.VERSION_CODE &&
            !UpdatePrefs.isVersionSkipped(context, info.versionCode, info.channel)
        _updateBadgeVisible.value = ready || availableAndUnskipped
    }
}
