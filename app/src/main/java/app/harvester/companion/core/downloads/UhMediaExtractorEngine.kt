package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: MultiEngineExtractorCoordinator ---

/**
 * Coordinates the three extraction tiers:
 * - Beta (Native 6 services: YouTube, YT Music, SoundCloud, Bandcamp, PeerTube, media.ccc.de)
 * - Alpha (Python core + QuickJS Bionic / WebView JS solver across 1,800+ sites)
 * - Stream (Sniffed manifest / caption fallback orchestrated with probe callers)
 */
internal object UhMediaExtractorEngine {

    const val MIME_EXTRACTOR_TASK = "application/x-uh-media-extract"
    const val PROBE_TIMEOUT_MS = 22_000L
    private const val TASK_URL_PREFIX = "uh-extract://"

    private val engineInitLock = Any()
    private val pythonEngineReady = AtomicBoolean(false)
    private val newPipeReady = AtomicBoolean(false)
    private val prewarmStarted = AtomicBoolean(false)
    private val prewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val taskMetaCache = ConcurrentHashMap<String, UhExtractorTaskMeta>()

    internal val downloadClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun engineDisplayBadge(sourceEngine: String): String = when (sourceEngine.lowercase(Locale.ROOT)) {
        ENGINE_TIER_ALPHA, "ytdlp" -> "Engine • Alpha"
        ENGINE_TIER_BETA, "newpipe" -> "Engine • Beta"
        else -> "Engine • Stream"
    }

    fun isExtractorTask(url: String, contentType: String?): Boolean =
        url.startsWith(TASK_URL_PREFIX) || contentType.equals(MIME_EXTRACTOR_TASK, ignoreCase = true)

    fun registerTask(
        taskId: String,
        meta: UhExtractorTaskMeta,
        context: Context? = null,
        downloadId: String = taskId,
    ): String {
        if (taskMetaCache.size >= 48) {
            taskMetaCache.clear()
        }
        val url = "$TASK_URL_PREFIX$taskId"
        taskMetaCache[url] = meta
        UhMediaProbeCacheAndCheckpoints.recordSourceUrlMapping(url, meta.pageUrl, context = context, isPrivate = meta.isPrivate)
        if (context != null) {
            UhMediaProbeCacheAndCheckpoints.saveTaskMeta(context, downloadId, url, meta)
        }
        return url
    }

    internal fun getCachedTaskMeta(taskUrl: String): UhExtractorTaskMeta? = taskMetaCache[taskUrl]

    internal fun updateCachedTaskMeta(context: Context, downloadId: String, taskUrl: String, meta: UhExtractorTaskMeta) {
        taskMetaCache[taskUrl] = meta
        UhMediaProbeCacheAndCheckpoints.saveTaskMeta(context, downloadId, taskUrl, meta)
    }

    internal fun removeCachedTaskMeta(taskUrl: String) {
        taskMetaCache.remove(taskUrl)
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    internal fun isYouTubeCdnHost(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host.endsWith("googlevideo.com") || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    internal fun isAuthOrGateError(message: String?): Boolean {
        val msg = message.orEmpty().lowercase(Locale.ROOT)
        if (msg.isBlank()) return false
        return msg.contains("sign in") ||
            msg.contains("confirm you") ||
            msg.contains("not a bot") ||
            msg.contains("accounts.google.com") ||
            msg.contains("signin/rejected") ||
            msg.contains("login_required") ||
            msg.contains("cookies are required") ||
            msg.contains("age-restricted") ||
            msg.contains("private video") ||
            msg.contains("members-only") ||
            msg.contains("http error 401") ||
            msg.contains("http error 403")
    }

    internal suspend fun resolveNonPrivateSiteHeaders(
        pageUrl: String,
        baseHeaders: Map<String, String>,
    ): Map<String, String> {
        val existing = baseHeaders.entries.firstOrNull { it.key.equals("Cookie", true) }?.value.orEmpty()
        if (existing.isNotBlank()) return baseHeaders
        val geckoCookie = runCatching { GeckoWebExtensionBridge.requestSiteCookieHeader(pageUrl) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrDefault("")
        return if (geckoCookie.isNotBlank()) baseHeaders + ("Cookie" to geckoCookie) else baseHeaders
    }

    internal fun ensurePythonEngineInitialized(context: Context): Boolean {
        if (pythonEngineReady.get()) return true
        synchronized(engineInitLock) {
            if (pythonEngineReady.get()) return true
            return try {
                YtDlp.init(context.applicationContext)
                pythonEngineReady.set(true)
                true
            } catch (t: Throwable) {
                UHLog.w("media_dl", "Built-in Media Engine init failed: ${t.message}")
                false
            }
        }
    }

    fun prewarmAsync(context: Context) {
        if (!prewarmStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        prewarmScope.launch {
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                UhAndroidJsRuntimeBridge.prewarmAsync(appCtx)
                UhMediaExtractorBeta.ensureBetaInitialized(downloadClient, newPipeReady)
                if (ensurePythonEngineInitialized(appCtx)) {
                    UhMediaExtractorAlpha.warmPythonAndExtractors(appCtx)
                }
            }.onFailure { t ->
                UHLog.w("media_dl", "Prewarm skipped cleanly: ${t.message}")
            }
        }
    }

    // --- Section: DomainRoutingAndMerge ---

    suspend fun extractMediaInfo(
        context: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
        forceRefresh: Boolean = false,
        preferBetaFallback: Boolean = false,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
        engineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
        onPartialResult: ((UhExtractedMedia) -> Unit)? = null,
    ): Result<UhExtractedMedia> = withContext(Dispatchers.IO) {
        val cleanUrl = pageUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext Result.failure(IllegalArgumentException("Unsupported page address"))
        }

        val modeKey = when {
            preferBetaFallback && engineMode == UhExtractorEngineMode.AUTO -> UhExtractorEngineMode.BETA.id
            else -> engineMode.id
        }
        if (!forceRefresh) {
            UhMediaProbeCacheAndCheckpoints.getCachedProbe(cleanUrl, isPrivate, modeKey)?.let { cached ->
                return@withContext Result.success(cached)
            }
        } else {
            UhMediaProbeCacheAndCheckpoints.invalidateProbe(cleanUrl, isPrivate, modeKey)
        }

        val appCtx = context.applicationContext
        UhExtractorUpdater.scheduleBackgroundUpdateCheck(appCtx)
        val effectiveTimeout = timeoutMs.coerceIn(5_000L, 28_000L)
        val isYt = isYouTubeUrl(cleanUrl)
        val isBetaSite = UhMediaExtractorBeta.isBetaSupportedUrl(cleanUrl)
        val isPlaylist = isYt && UhMediaExtractorAlpha.isYouTubePlaylistOrChannelUrl(cleanUrl)

        val timedResult = withTimeoutOrNull(effectiveTimeout) {
            when (engineMode) {
                UhExtractorEngineMode.ALPHA -> {
                    UhMediaExtractorAlpha.extractAlphaWithRecovery(
                        appCtx = appCtx,
                        pageUrl = cleanUrl,
                        fallbackTitle = fallbackTitle,
                        fallbackArtwork = fallbackArtwork,
                        fallbackDurationSec = fallbackDurationSec,
                        isPrivate = isPrivate,
                        headers = headers,
                        isPlaylistProbe = isPlaylist,
                        onPartialResult = onPartialResult,
                    )
                }

                UhExtractorEngineMode.BETA -> {
                    UhMediaExtractorBeta.extractWithBetaEngine(
                        downloadClient = downloadClient,
                        newPipeReadyFlag = newPipeReady,
                        pageUrl = cleanUrl,
                        fallbackTitle = fallbackTitle,
                        fallbackArtwork = fallbackArtwork,
                        fallbackDurationSec = fallbackDurationSec,
                        isPrivate = isPrivate,
                    )
                }

                UhExtractorEngineMode.STREAM -> {
                    Result.failure(IllegalStateException("Use Stream Engine resolver for captured streams"))
                }

                UhExtractorEngineMode.AUTO -> {
                    when {
                        isBetaSite -> {
                            // Isolate Beta on all 6 native services; invoke Alpha only as fallback if Beta fails.
                            val betaRes = UhMediaExtractorBeta.extractWithBetaEngine(
                                downloadClient = downloadClient,
                                newPipeReadyFlag = newPipeReady,
                                pageUrl = cleanUrl,
                                fallbackTitle = fallbackTitle,
                                fallbackArtwork = fallbackArtwork,
                                fallbackDurationSec = fallbackDurationSec,
                                isPrivate = isPrivate,
                            )
                            val betaMedia = betaRes.getOrNull()
                            if (betaMedia != null && hasUsableMedia(betaMedia)) {
                                betaRes
                            } else {
                                UhMediaExtractorAlpha.extractAlphaWithRecovery(
                                    appCtx = appCtx,
                                    pageUrl = cleanUrl,
                                    fallbackTitle = fallbackTitle,
                                    fallbackArtwork = fallbackArtwork,
                                    fallbackDurationSec = fallbackDurationSec,
                                    isPrivate = isPrivate,
                                    headers = headers,
                                    isPlaylistProbe = isPlaylist,
                                )
                            }
                        }

                        else -> {
                            UhMediaExtractorAlpha.extractAlphaWithRecovery(
                                appCtx = appCtx,
                                pageUrl = cleanUrl,
                                fallbackTitle = fallbackTitle,
                                fallbackArtwork = fallbackArtwork,
                                fallbackDurationSec = fallbackDurationSec,
                                isPrivate = isPrivate,
                                headers = headers,
                                isPlaylistProbe = false,
                                onPartialResult = onPartialResult,
                            )
                        }
                    }
                }
            }
        } ?: Result.failure(IllegalStateException("Timed out after ${effectiveTimeout / 1000L} seconds"))

        timedResult.getOrNull()?.let { media ->
            UhMediaProbeCacheAndCheckpoints.putCachedProbe(cleanUrl, isPrivate, media, modeKey)
        }
        timedResult
    }

    internal fun hasUsableMedia(media: UhExtractedMedia): Boolean =
        media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty() || media.playlistEntries.isNotEmpty()

    suspend fun executeDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) = UhMediaTrackTransfer.executeDownload(
        context = context,
        initialState = initialState,
        shouldUseScopedStorage = shouldUseScopedStorage,
        uhWriter = uhWriter,
        isCancelledOrPaused = isCancelledOrPaused,
        onStateUpdate = onStateUpdate,
        onPostNotification = onPostNotification,
        onCompleted = onCompleted,
    )
}
