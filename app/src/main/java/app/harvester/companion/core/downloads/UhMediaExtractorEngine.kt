package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: BuiltInMediaExtractorEngine ---

/**
 * Multi-tier Built-in Media Engine orchestrating:
 * - Engine Alpha: PyPI self-updating Python core + EJS solver + QuickJS/In-process JS engine.
 * - Engine Beta: Native fallback extractor for resilient YouTube parity and 403/360p recovery.
 * - Unified checkpointed `.part` downloads + FFmpeg multi-audio, subtitle & artwork muxing.
 */
internal object UhMediaExtractorEngine {

    const val MIME_EXTRACTOR_TASK = "application/x-uh-media-extract"
    const val PROBE_TIMEOUT_MS = 16_000L
    private const val TASK_URL_PREFIX = "uh-extract://"
    private const val RANGE_CHUNK_BYTES = 4L * 1024L * 1024L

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

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    private fun isYouTubeCdnHost(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host.endsWith("googlevideo.com") || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    private fun isYouTubeSignInGateError(message: String?): Boolean {
        val msg = message.orEmpty().lowercase(Locale.ROOT)
        if (msg.isBlank()) return false
        return msg.contains("sign in") ||
            msg.contains("confirm you") ||
            msg.contains("not a bot") ||
            msg.contains("accounts.google.com") ||
            msg.contains("signin/rejected") ||
            msg.contains("login_required") ||
            msg.contains("cookies are required") ||
            msg.contains("age-restricted")
    }

    private suspend fun resolveNonPrivateYouTubeHeaders(
        pageUrl: String,
        baseHeaders: Map<String, String>,
    ): Map<String, String> {
        val existing = baseHeaders.entries.firstOrNull { it.key.equals("Cookie", true) }?.value.orEmpty()
        if (existing.isNotBlank()) return baseHeaders
        val geckoCookie = runCatching { GeckoWebExtensionBridge.requestSiteCookieHeader(pageUrl) }.getOrDefault("")
        return if (geckoCookie.isNotBlank()) baseHeaders + ("Cookie" to geckoCookie) else baseHeaders
    }

    private fun ensurePythonEngineInitialized(context: Context): Boolean {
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
                UhMediaExtractorParsers.ensureBetaInitialized(downloadClient, newPipeReady)
                if (ensurePythonEngineInitialized(appCtx)) {
                    val py = UhMediaExtractorParsers.preparePythonGlobals(appCtx)
                    py.callAttr.invoke(py.builtins, "exec", arrayOf<Any?>("import json, yt_dlp\n_uh_register_webview_jcp()", py.pyGlobals))
                }
            }.onFailure { t ->
                UHLog.w("media_dl", "Prewarm skipped cleanly: ${t.message}")
            }
        }
    }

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
        val effectiveTimeout = timeoutMs.coerceIn(5_000L, 24_000L)
        val isYt = isYouTubeUrl(cleanUrl)
        val isPlaylist = isYt && UhMediaExtractorParsers.isYouTubePlaylistOrChannelUrl(cleanUrl)

        val timedResult = withTimeoutOrNull(effectiveTimeout) {
            when (engineMode) {
                UhExtractorEngineMode.ALPHA -> {
                    extractAlphaWithRecovery(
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

                UhExtractorEngineMode.BETA -> {
                    if (!isYt) {
                        Result.failure(IllegalStateException("Engine Beta supports YouTube links — try Auto, Alpha, or Stream"))
                    } else {
                        UhMediaExtractorParsers.extractWithBetaEngine(
                            downloadClient, newPipeReady, cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate,
                        )
                    }
                }

                UhExtractorEngineMode.STREAM -> {
                    Result.failure(IllegalStateException("Use Stream Engine resolver for captured streams"))
                }

                UhExtractorEngineMode.AUTO -> {
                    if (isYt) {
                        if (preferBetaFallback) {
                            val betaFirst = UhMediaExtractorParsers.extractWithBetaEngine(
                                downloadClient, newPipeReady, cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate,
                            )
                            if (betaFirst.isSuccess) return@withTimeoutOrNull betaFirst
                            extractAlphaWithRecovery(
                                appCtx = appCtx,
                                pageUrl = cleanUrl,
                                fallbackTitle = fallbackTitle,
                                fallbackArtwork = fallbackArtwork,
                                fallbackDurationSec = fallbackDurationSec,
                                isPrivate = isPrivate,
                                headers = headers,
                                isPlaylistProbe = isPlaylist,
                            )
                        } else {
                            // Race Alpha and Beta concurrently; emit progressive partial result as soon as the faster engine finishes.
                            coroutineScope {
                                val partialEmitted = AtomicBoolean(false)
                                val betaDeferred = async {
                                    UhMediaExtractorParsers.extractWithBetaEngine(
                                        downloadClient, newPipeReady, cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate,
                                    ).also { res ->
                                        val media = res.getOrNull()
                                        if (media != null && hasUsableMedia(media) && partialEmitted.compareAndSet(false, true)) {
                                            onPartialResult?.invoke(media)
                                        }
                                    }
                                }
                                val alphaBudget = (effectiveTimeout * 4L / 5L).coerceIn(7_000L, 14_000L)
                                val alphaDeferred = async {
                                    (withTimeoutOrNull(alphaBudget) {
                                        extractAlphaWithRecovery(
                                            appCtx = appCtx,
                                            pageUrl = cleanUrl,
                                            fallbackTitle = fallbackTitle,
                                            fallbackArtwork = fallbackArtwork,
                                            fallbackDurationSec = fallbackDurationSec,
                                            isPrivate = isPrivate,
                                            headers = headers,
                                            isPlaylistProbe = isPlaylist,
                                        )
                                    } ?: Result.failure(IllegalStateException("Primary extractor timed out"))).also { res ->
                                        val media = res.getOrNull()
                                        if (media != null && hasUsableMedia(media) && partialEmitted.compareAndSet(false, true)) {
                                            onPartialResult?.invoke(media)
                                        }
                                    }
                                }

                                val betaRes = runCatching { betaDeferred.await() }
                                    .getOrElse { if (it is CancellationException) throw it else Result.failure(it) }
                                val alphaRes = runCatching { alphaDeferred.await() }
                                    .getOrElse { if (it is CancellationException) throw it else Result.failure(it) }

                                val alphaMedia = alphaRes.getOrNull()
                                val betaMedia = betaRes.getOrNull()
                                when {
                                    alphaMedia != null && betaMedia != null -> Result.success(mergeDualEngineMedia(alphaMedia, betaMedia))
                                    alphaMedia != null -> alphaRes
                                    betaMedia != null -> betaRes
                                    else -> Result.failure(
                                        alphaRes.exceptionOrNull()
                                            ?: betaRes.exceptionOrNull()
                                            ?: IllegalStateException("No playable formats returned"),
                                    )
                                }
                            }
                        }
                    } else {
                        extractWithAlphaEngine(
                            appCtx = appCtx,
                            pageUrl = cleanUrl,
                            fallbackTitle = fallbackTitle,
                            fallbackArtwork = fallbackArtwork,
                            fallbackDurationSec = fallbackDurationSec,
                            isPrivate = isPrivate,
                            headers = headers,
                            allowYtCookies = false,
                        )
                    }
                }
            }
        } ?: Result.failure(IllegalStateException("Timed out after ${effectiveTimeout / 1000L} seconds"))

        timedResult.getOrNull()?.let { media ->
            UhMediaProbeCacheAndCheckpoints.putCachedProbe(cleanUrl, isPrivate, media, modeKey)
        }
        timedResult
    }

    private fun hasUsableMedia(media: UhExtractedMedia): Boolean =
        media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty() || media.playlistEntries.isNotEmpty()

    private suspend fun extractAlphaWithRecovery(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
        isPlaylistProbe: Boolean,
    ): Result<UhExtractedMedia> {
        // 1. Guest-first attempt so stale account cookies never trigger accounts.google.com/v3/signin/rejected.
        var res = extractWithAlphaEngine(
            appCtx = appCtx,
            pageUrl = pageUrl,
            fallbackTitle = fallbackTitle,
            fallbackArtwork = fallbackArtwork,
            fallbackDurationSec = fallbackDurationSec,
            isPrivate = isPrivate,
            headers = headers,
            allowYtCookies = false,
            isPlaylistProbe = isPlaylistProbe,
        )
        if (!isYouTubeUrl(pageUrl)) return res

        val firstMsg = res.exceptionOrNull()?.message
        val firstMaxHeight = res.getOrNull()?.videoFormats?.maxOfOrNull { it.height } ?: 0
        if (!isPrivate && ((res.isFailure && isYouTubeSignInGateError(firstMsg)) || (res.isSuccess && firstMaxHeight in 1..480))) {
            val ytHeaders = resolveNonPrivateYouTubeHeaders(pageUrl, headers)
            val hasCookies = ytHeaders.entries.any { it.key.equals("Cookie", true) && it.value.isNotBlank() }
            if (hasCookies) {
                val cookieRes = extractWithAlphaEngine(
                    appCtx = appCtx,
                    pageUrl = pageUrl,
                    fallbackTitle = fallbackTitle,
                    fallbackArtwork = fallbackArtwork,
                    fallbackDurationSec = fallbackDurationSec,
                    isPrivate = false,
                    headers = ytHeaders,
                    allowYtCookies = true,
                    isPlaylistProbe = isPlaylistProbe,
                )
                val cookieHeight = cookieRes.getOrNull()?.videoFormats?.maxOfOrNull { it.height } ?: 0
                if (cookieRes.isSuccess && (res.isFailure || cookieHeight > firstMaxHeight)) {
                    return cookieRes
                }
                // 3. If cookie session itself failed with signin/rejected, fall back to clean guest API clients only.
                if (cookieRes.isFailure && isYouTubeSignInGateError(cookieRes.exceptionOrNull()?.message)) {
                    val guestClientRes = extractWithAlphaEngine(
                        appCtx = appCtx,
                        pageUrl = pageUrl,
                        fallbackTitle = fallbackTitle,
                        fallbackArtwork = fallbackArtwork,
                        fallbackDurationSec = fallbackDurationSec,
                        isPrivate = isPrivate,
                        headers = emptyMap(),
                        allowYtCookies = false,
                        clientOverride = listOf("android_vr", "tv_simply", "ios"),
                        isPlaylistProbe = isPlaylistProbe,
                    )
                    if (guestClientRes.isSuccess) return guestClientRes
                }
            }
        }
        if (res.isFailure && isYouTubeSignInGateError(firstMsg)) {
            val guestFallback = extractWithAlphaEngine(
                appCtx = appCtx,
                pageUrl = pageUrl,
                fallbackTitle = fallbackTitle,
                fallbackArtwork = fallbackArtwork,
                fallbackDurationSec = fallbackDurationSec,
                isPrivate = isPrivate,
                headers = emptyMap(),
                allowYtCookies = false,
                clientOverride = listOf("android_vr", "tv_simply", "ios"),
                isPlaylistProbe = isPlaylistProbe,
            )
            if (guestFallback.isSuccess) return guestFallback
        }
        return res
    }

    private fun mergeDualEngineMedia(
        alpha: UhExtractedMedia,
        beta: UhExtractedMedia,
    ): UhExtractedMedia {
        if (alpha.isPlaylist && alpha.playlistEntries.isNotEmpty()) {
            val mergedEntries = if (alpha.playlistEntries.size >= beta.playlistEntries.size) alpha.playlistEntries else beta.playlistEntries
            return alpha.copy(playlistEntries = mergedEntries)
        }
        if (beta.isPlaylist && beta.playlistEntries.isNotEmpty() && alpha.videoFormats.isEmpty()) {
            return beta
        }

        val combinedVideos = LinkedHashMap<String, UhExtractedFormat>()
        (alpha.videoFormats + beta.videoFormats).forEach { f ->
            val key = "${f.height}_${f.fps >= 50}_${f.ext}_${f.isVideoOnly}"
            val prev = combinedVideos[key]
            val shouldReplace = when {
                prev == null -> true
                !f.isEstimatedSize && f.sizeBytes > 0L && (prev.isEstimatedSize || prev.sizeBytes <= 0L) -> true
                f.directUrl.isNotBlank() && prev.directUrl.isBlank() -> true
                f.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264" && f.height == prev.height -> true
                f.sizeBytes > prev.sizeBytes -> true
                else -> false
            }
            if (shouldReplace) combinedVideos[key] = f
        }
        val sortedVideos = combinedVideos.values.sortedWith(
            compareByDescending<UhExtractedFormat> { it.height }
                .thenBy { if (it.ext == "mp4") 0 else 1 }
                .thenByDescending { it.fps }
                .thenBy { if (it.vcodecBadge == "H.264") 0 else 1 },
        )

        val mergedAudios = UhMediaExtractorParsers.dedupeAudioTracks(alpha.audioTracks + beta.audioTracks)
        val mergedSubs = (alpha.subtitleTracks + beta.subtitleTracks)
            .sortedWith(compareBy<UhExtractedSubtitleTrack> { if (it.isAutoGenerated) 1 else 0 }.thenBy { if (it.ext == "ass" || it.ext == "vtt") 0 else 1 })
            .distinctBy { "${it.langCode.lowercase(Locale.ROOT)}|${it.isAutoGenerated}" }

        return alpha.copy(
            title = alpha.title.ifBlank { beta.title },
            uploader = alpha.uploader.ifBlank { beta.uploader },
            thumbnailUrl = alpha.thumbnailUrl.ifBlank { beta.thumbnailUrl },
            durationSec = if (alpha.durationSec > 0L) alpha.durationSec else beta.durationSec,
            sourceEngine = ENGINE_TIER_ALPHA,
            videoFormats = sortedVideos,
            audioTracks = mergedAudios,
            subtitleTracks = mergedSubs,
            chapters = if (alpha.chapters.isNotEmpty()) alpha.chapters else beta.chapters,
            playlistEntries = if (alpha.playlistEntries.isNotEmpty()) alpha.playlistEntries else beta.playlistEntries,
            playlistTitle = alpha.playlistTitle.ifBlank { beta.playlistTitle },
            isPlaylist = alpha.isPlaylist || beta.isPlaylist,
        )
    }

    private fun extractWithAlphaEngine(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
        allowYtCookies: Boolean = false,
        clientOverride: List<String>? = null,
        isPlaylistProbe: Boolean = false,
    ): Result<UhExtractedMedia> {
        if (!ensurePythonEngineInitialized(appCtx)) {
            return Result.failure(IllegalStateException("Built-in Media Engine unavailable on this device"))
        }
        val tempDir = File(appCtx.cacheDir, "uh_probe_${System.nanoTime()}")
        var cookieFile: File? = null
        return try {
            val isYt = isYouTubeUrl(pageUrl)
            val probeUrl = if (isYt) UhMediaExtractorParsers.normalizeYouTubeUrlForAlpha(pageUrl) else pageUrl
            cookieFile = if (!isPrivate && (!isYt || allowYtCookies)) {
                UhMediaExtractorParsers.writeCookieFile(tempDir, probeUrl, headers)
            } else null
            val rawOut = UhMediaExtractorParsers.probeViaPythonBridge(
                appCtx = appCtx,
                pageUrl = probeUrl,
                isPrivate = isPrivate,
                isYt = isYt,
                headers = headers,
                cookiePath = cookieFile?.absolutePath,
                clientOverride = clientOverride,
                isPlaylistProbe = isPlaylistProbe,
            ).trim()
            val jsonStart = rawOut.indexOf('{')
            if (jsonStart < 0) return Result.failure(IllegalStateException("No downloadable formats found"))
            val parsed = UhMediaExtractorParsers.parsePythonProbeJson(
                org.json.JSONObject(rawOut.substring(jsonStart)),
                probeUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec,
            )
            if (!hasUsableMedia(parsed)) {
                Result.failure(IllegalStateException("No playable formats returned"))
            } else {
                Result.success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException ?: ite
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe failed: ${cause.message?.lineSequence()?.firstOrNull()?.take(120)}")
            Result.failure(cause)
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe error: ${t.message?.lineSequence()?.firstOrNull()?.take(120)}")
            Result.failure(t)
        } finally {
            runCatching { cookieFile?.delete() }
            runCatching { tempDir.deleteRecursively() }
        }
    }

    // --- Section: ResumableCheckpointedDownloadExecution ---

    suspend fun executeDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) {
        val appCtx = context.applicationContext
        var meta = taskMetaCache[initialState.url]
            ?: UhMediaProbeCacheAndCheckpoints.loadTaskMeta(appCtx, initialState.id, initialState.url, initialState.private)
            ?: throw IllegalStateException("Download task metadata unavailable; please re-analyze the media")

        val prefs = UhDownloaderPrefs.load(appCtx)
        val fragThreads = meta.concurrentFragments.takeIf { it in 1..8 } ?: prefs.concurrentFragments
        UhMediaProbeCacheAndCheckpoints.saveTaskMeta(appCtx, initialState.id, initialState.url, meta)
        val workDir = UhMediaProbeCacheAndCheckpoints.checkpointWorkDir(appCtx, initialState.id, meta.isPrivate)

        var latestState = initialState.copy(contentType = meta.outputMime, status = DownloadState.Status.DOWNLOADING, response = null)
        onStateUpdate(latestState)
        onPostNotification(latestState, true)

        if (meta.videoFormat.id.startsWith("pl_") && meta.videoFormat.directUrl.isBlank()) {
            val resolvedMedia = extractMediaInfo(
                context = appCtx,
                pageUrl = meta.pageUrl,
                fallbackTitle = meta.title,
                fallbackArtwork = meta.thumbnailUrl,
                fallbackDurationSec = 0L,
                isPrivate = meta.isPrivate,
                headers = meta.headers,
                forceRefresh = false,
                timeoutMs = 18_000L,
            ).getOrNull()
            if (resolvedMedia != null) {
                val wantAudioOnly = meta.videoFormat.isAudioOnly
                val wantBatchSubs = meta.selectedSubtitleTracks.any { it.id == "__auto_batch__" }
                val resolvedSubs = if (wantBatchSubs && !wantAudioOnly) {
                    val devLang = Locale.getDefault().language.ifBlank { "en" }
                    val prefLang = if (prefs.preferredSubtitleLang == "auto") devLang else prefs.preferredSubtitleLang
                    UhMediaSelectionHelpers.pickDefaultSubtitleTracks(resolvedMedia.subtitleTracks, prefs, prefLang)
                } else {
                    emptyList()
                }
                val chosenAudios = if (wantAudioOnly) {
                    UhMediaSelectionHelpers.pickDefaultAudioTracks(
                        resolvedMedia.audioTracks,
                        prefs.copy(defaultAudioFormat = meta.outputExt),
                    ).ifEmpty { meta.selectedAudioTracks }
                } else {
                    UhMediaSelectionHelpers.pickDefaultAudioTracks(resolvedMedia.audioTracks, prefs)
                }
                val chosenVideo = if (wantAudioOnly) {
                    val a = chosenAudios.firstOrNull()
                    if (a != null) {
                        meta.videoFormat.copy(
                            id = a.id,
                            label = a.label,
                            formatSelector = a.formatSelector,
                            directUrl = a.directUrl,
                            ext = a.ext,
                            mime = a.mime,
                            sizeBytes = a.sizeBytes,
                            isEstimatedSize = a.isEstimatedSize,
                            sourceEngine = a.sourceEngine,
                            httpHeaders = a.httpHeaders,
                        )
                    } else meta.videoFormat
                } else {
                    UhMediaSelectionHelpers.pickDefaultVideoFormat(
                        resolvedMedia.videoFormats,
                        prefs.copy(defaultQualityHeight = meta.videoFormat.height),
                    ) ?: meta.videoFormat
                }
                val resolvedExt = UhMediaSelectionHelpers.resolveOutputContainerExt(
                    chosenFormat = chosenVideo,
                    selectedAudios = chosenAudios,
                    selectedSubtitles = resolvedSubs,
                    prefs = prefs.copy(defaultContainer = if (meta.outputExt == "mkv") "mkv" else prefs.defaultContainer),
                )
                meta = meta.copy(
                    videoFormat = chosenVideo,
                    selectedAudioTracks = chosenAudios,
                    selectedSubtitleTracks = resolvedSubs,
                    outputExt = resolvedExt,
                    outputMime = UhMediaSelectionHelpers.mimeForExt(resolvedExt),
                    thumbnailUrl = resolvedMedia.thumbnailUrl.ifBlank { meta.thumbnailUrl },
                    title = resolvedMedia.title.ifBlank { meta.title },
                    uploader = resolvedMedia.uploader.ifBlank { meta.uploader },
                    chapters = if (meta.chapters.isEmpty()) resolvedMedia.chapters else meta.chapters,
                )
                taskMetaCache[initialState.url] = meta
                UhMediaProbeCacheAndCheckpoints.saveTaskMeta(appCtx, initialState.id, initialState.url, meta)
                val estTotal = chosenVideo.sizeBytes + (if (chosenVideo.isVideoOnly) chosenAudios.sumOf { it.sizeBytes } else 0L)
                val updatedBase = latestState.fileName.orEmpty().substringBeforeLast('.', latestState.fileName.orEmpty()).ifBlank { "media" }
                latestState = latestState.copy(
                    fileName = "$updatedBase.$resolvedExt",
                    contentType = meta.outputMime,
                    contentLength = estTotal.takeIf { it > 0L },
                )
                onStateUpdate(latestState)
                onPostNotification(latestState, true)
            } else if (meta.selectedSubtitleTracks.any { it.url.isBlank() }) {
                meta = meta.copy(selectedSubtitleTracks = meta.selectedSubtitleTracks.filter { it.url.isNotBlank() })
            }
        }

        val vFmt = meta.videoFormat
        val primaryFile: File
        val audioFiles = ArrayList<Pair<File, String>>()

        if (vFmt.isAudioOnly) {
            val track = meta.selectedAudioTracks.firstOrNull() ?: throw IllegalStateException("No audio track selected")
            val rawAudio = fetchTrackWithCheckpoint(
                appCtx = appCtx,
                downloadId = initialState.id,
                taskUrl = initialState.url,
                meta = meta,
                onMetaRefreshed = { meta = it },
                trackId = track.id,
                isAudioTrack = true,
                directUrl = track.directUrl,
                formatSelector = track.formatSelector.ifBlank { "bestaudio/best" },
                trackHeaders = track.httpHeaders,
                sourceEngine = track.sourceEngine,
                workDir = workDir,
                prefix = "audio_only",
                ext = track.ext,
                expectedBytes = track.sizeBytes,
                concurrentFragments = fragThreads,
                isCancelledOrPaused = isCancelledOrPaused,
            ) { copied, total ->
                latestState = latestState.copy(currentBytesCopied = copied, contentLength = total.takeIf { it > 0L && it >= copied })
                onStateUpdate(latestState)
                onPostNotification(latestState, false)
            }
            val coverFile = if (meta.embedThumbnailAndMetadata) {
                UhMediaMuxHelper.downloadCoverArtwork(workDir, meta.thumbnailUrl, meta.headers, downloadClient)
            } else null

            val needsAudioPostProcess = coverFile != null ||
                !rawAudio.extension.equals(meta.outputExt, true) ||
                meta.embedThumbnailAndMetadata ||
                meta.clipStartSec != null ||
                meta.clipEndSec != null

            primaryFile = if (needsAudioPostProcess) {
                val outAudio = File(workDir, "audio_final.${meta.outputExt}")
                UhMediaMuxHelper.applyCoverAndMetadataToAudio(
                    inputAudio = rawAudio,
                    coverFile = coverFile,
                    title = if (meta.embedThumbnailAndMetadata) meta.title else "",
                    artist = if (meta.embedThumbnailAndMetadata) meta.uploader else "",
                    outputFile = outAudio,
                    targetExt = meta.outputExt,
                    clipStartSec = meta.clipStartSec,
                    clipEndSec = meta.clipEndSec,
                )
                outAudio
            } else {
                rawAudio
            }
        } else {
            val fallbackVideoSelector = vFmt.formatSelector.ifBlank {
                val h = vFmt.height.coerceAtLeast(360)
                "bestvideo[height<=?$h]/best[height<=?$h]/best"
            }
            primaryFile = fetchTrackWithCheckpoint(
                appCtx = appCtx,
                downloadId = initialState.id,
                taskUrl = initialState.url,
                meta = meta,
                onMetaRefreshed = { meta = it },
                trackId = vFmt.id,
                isAudioTrack = false,
                directUrl = vFmt.directUrl,
                formatSelector = fallbackVideoSelector,
                trackHeaders = vFmt.httpHeaders,
                sourceEngine = vFmt.sourceEngine,
                workDir = workDir,
                prefix = "video_part",
                ext = vFmt.ext,
                expectedBytes = vFmt.sizeBytes,
                concurrentFragments = fragThreads,
                isCancelledOrPaused = isCancelledOrPaused,
            ) { copied, total ->
                val scaledTotal = latestState.contentLength?.takeIf { it >= copied } ?: total.takeIf { it > 0L && it >= copied }
                latestState = latestState.copy(currentBytesCopied = copied, contentLength = scaledTotal)
                onStateUpdate(latestState)
                onPostNotification(latestState, false)
            }

            // Pair audio whenever video stream is muted (isVideoOnly), multi-track/MKV, or a non-default dub track is selected
            val hasCustomNonDefaultAudio = meta.selectedAudioTracks.any {
                !it.isDefault && it.formatSelector != "auto_bestaudio"
            }
            val effectiveAudioTracks = when {
                meta.selectedAudioTracks.isNotEmpty() &&
                    (vFmt.isVideoOnly || meta.selectedAudioTracks.size > 1 || meta.outputExt == "mkv" || hasCustomNonDefaultAudio) ->
                    meta.selectedAudioTracks
                vFmt.isVideoOnly -> listOf(
                    UhExtractedAudioTrack(id = "auto_bestaudio", label = "Original Audio", formatSelector = "bestaudio/best", isDefault = true),
                )
                else -> emptyList()
            }
            effectiveAudioTracks.forEachIndexed { idx, track ->
                if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                val af = fetchTrackWithCheckpoint(
                    appCtx = appCtx,
                    downloadId = initialState.id,
                    taskUrl = initialState.url,
                    meta = meta,
                    onMetaRefreshed = { meta = it },
                    trackId = track.id,
                    isAudioTrack = true,
                    directUrl = track.directUrl,
                    formatSelector = track.formatSelector.ifBlank { "bestaudio/best" },
                    trackHeaders = track.httpHeaders,
                    sourceEngine = track.sourceEngine,
                    workDir = workDir,
                    prefix = "audio_$idx",
                    ext = track.ext,
                    expectedBytes = track.sizeBytes,
                    concurrentFragments = fragThreads,
                    isCancelledOrPaused = isCancelledOrPaused,
                ) { _, _ -> }
                val cleanTitle = track.label.substringBefore(" (").substringBefore(" •").trim()
                val tag = if (track.langCode.isNotBlank()) "${track.langCode}|$cleanTitle" else cleanTitle
                audioFiles.add(af to tag)
            }

            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            val subtitleFiles = if (meta.selectedSubtitleTracks.isNotEmpty()) {
                UhMediaMuxHelper.downloadSubtitleFiles(workDir, meta.selectedSubtitleTracks, meta.headers, downloadClient, isCancelledOrPaused)
            } else emptyList()
            val coverFile = if (meta.embedThumbnailAndMetadata && meta.thumbnailUrl.isNotBlank()) {
                UhMediaMuxHelper.downloadCoverArtwork(workDir, meta.thumbnailUrl, meta.headers, downloadClient)
            } else null

            val needsMux = audioFiles.isNotEmpty() ||
                subtitleFiles.isNotEmpty() ||
                coverFile != null ||
                meta.embedThumbnailAndMetadata ||
                (meta.embedChapters && meta.chapters.isNotEmpty()) ||
                meta.clipStartSec != null ||
                meta.clipEndSec != null ||
                !primaryFile.extension.equals(meta.outputExt, true)

            val resolvedOutFile: File
            if (needsMux) {
                val muxed = File(workDir, "final_muxed.${meta.outputExt}")
                val muxRes = UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
                    videoFile = primaryFile,
                    audioFiles = audioFiles,
                    subtitleFiles = subtitleFiles,
                    coverFile = coverFile,
                    title = if (meta.embedThumbnailAndMetadata) meta.title else "",
                    artist = if (meta.embedThumbnailAndMetadata) meta.uploader else "",
                    outputFile = muxed,
                    outputExt = meta.outputExt,
                    chapters = meta.chapters,
                    embedChapters = meta.embedChapters,
                    clipStartSec = meta.clipStartSec,
                    clipEndSec = meta.clipEndSec,
                )
                resolvedOutFile = muxRes.outputFile
                val baseCur = latestState.fileName.orEmpty().substringBeforeLast('.', latestState.fileName.orEmpty()).ifBlank {
                    sanitizeMediaFileBaseName(meta.title)
                }
                latestState = latestState.copy(
                    fileName = "$baseCur.${muxRes.actualExt}",
                    contentType = muxRes.actualMime,
                )
                onStateUpdate(latestState)
            } else {
                resolvedOutFile = primaryFile
            }
            writeFinalFileAndComplete(resolvedOutFile, latestState, shouldUseScopedStorage, uhWriter, isCancelledOrPaused, onStateUpdate, onCompleted, appCtx, initialState)
            return
        }

        writeFinalFileAndComplete(primaryFile, latestState, shouldUseScopedStorage, uhWriter, isCancelledOrPaused, onStateUpdate, onCompleted, appCtx, initialState)
    }

    private fun writeFinalFileAndComplete(
        finalFile: File,
        initialLatest: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
        appCtx: Context,
        initialState: DownloadState,
    ) {
        val finalSize = finalFile.length()
        var latestState = initialLatest.copy(currentBytesCopied = finalSize, contentLength = finalSize, contentType = initialLatest.contentType)
        uhWriter.useFileStream(
            download = latestState,
            append = false,
            shouldUseScopedStorage = shouldUseScopedStorage,
            onUpdateState = { updated -> latestState = updated; onStateUpdate(updated) },
        ) { outStream: OutputStream ->
            finalFile.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                    val n = input.read(buf)
                    if (n <= 0) break
                    outStream.write(buf, 0, n)
                }
            }
            outStream.flush()
        }
        taskMetaCache.remove(initialState.url)
        UhMediaProbeCacheAndCheckpoints.clearCheckpoint(appCtx, initialState.id)
        onCompleted(latestState, finalSize)
    }

    private suspend fun refreshTaskUrlsIfNeeded(
        appCtx: Context,
        downloadId: String,
        taskUrl: String,
        oldMeta: UhExtractorTaskMeta,
        preferBeta: Boolean,
    ): UhExtractorTaskMeta? {
        val freshRes = extractMediaInfo(
            context = appCtx,
            pageUrl = oldMeta.pageUrl,
            fallbackTitle = oldMeta.title,
            fallbackArtwork = oldMeta.thumbnailUrl,
            fallbackDurationSec = 0L,
            isPrivate = oldMeta.isPrivate,
            headers = oldMeta.headers,
            forceRefresh = true,
            preferBetaFallback = preferBeta,
        )
        val fresh = freshRes.getOrNull() ?: return null
        val oldV = oldMeta.videoFormat
        val matchedAudios = oldMeta.selectedAudioTracks.map { oldA ->
            fresh.audioTracks.firstOrNull { it.formatSelector.isNotBlank() && it.formatSelector == oldA.formatSelector }
                ?: fresh.audioTracks.firstOrNull { it.langCode.isNotBlank() && it.langCode == oldA.langCode && it.ext == oldA.ext }
                ?: fresh.audioTracks.firstOrNull { it.langCode.isNotBlank() && it.langCode == oldA.langCode }
                ?: fresh.audioTracks.firstOrNull { it.ext == oldA.ext }
                ?: fresh.audioTracks.firstOrNull()
                ?: oldA
        }
        val matchedVideo = if (oldV.isAudioOnly) {
            val a = matchedAudios.firstOrNull()
            if (a != null) {
                oldV.copy(
                    directUrl = a.directUrl.ifBlank { oldV.directUrl },
                    formatSelector = a.formatSelector.ifBlank { oldV.formatSelector },
                    httpHeaders = a.httpHeaders.ifEmpty { oldV.httpHeaders },
                    sourceEngine = a.sourceEngine,
                )
            } else oldV
        } else {
            fresh.videoFormats.firstOrNull { it.formatSelector.isNotBlank() && it.formatSelector == oldV.formatSelector }
                ?: fresh.videoFormats.firstOrNull { it.height == oldV.height && it.ext == oldV.ext && it.isVideoOnly == oldV.isVideoOnly }
                ?: fresh.videoFormats.firstOrNull { it.height == oldV.height && it.ext == oldV.ext }
                ?: fresh.videoFormats.firstOrNull { it.height == oldV.height }
                ?: fresh.videoFormats.filter { it.height <= oldV.height.coerceAtLeast(360) }.maxByOrNull { it.height }
                ?: fresh.videoFormats.firstOrNull()
                ?: oldV
        }
        val updated = oldMeta.copy(videoFormat = matchedVideo, selectedAudioTracks = matchedAudios)
        taskMetaCache[taskUrl] = updated
        UhMediaProbeCacheAndCheckpoints.saveTaskMeta(appCtx, downloadId, taskUrl, updated)
        return updated
    }

    private suspend fun fetchTrackWithCheckpoint(
        appCtx: Context,
        downloadId: String,
        taskUrl: String,
        meta: UhExtractorTaskMeta,
        onMetaRefreshed: (UhExtractorTaskMeta) -> Unit,
        trackId: String,
        isAudioTrack: Boolean,
        directUrl: String,
        formatSelector: String,
        trackHeaders: Map<String, String>,
        sourceEngine: String,
        workDir: File,
        prefix: String,
        ext: String,
        expectedBytes: Long,
        concurrentFragments: Int,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val out = File(workDir, "$prefix.$ext")
        val doneMarker = File(workDir, "$prefix.done")
        if (doneMarker.isFile && out.isFile && out.length() > 0L) {
            onProgress(out.length(), out.length())
            return out
        }

        val partFile = File(workDir, "$prefix.$ext.part")
        var activeUrl = directUrl
        var activeHeaders = trackHeaders
        var activeEngine = sourceEngine
        var currentMeta = meta
        var triedAlphaRefresh = false
        var triedBetaFallback = activeEngine == ENGINE_TIER_BETA || activeEngine == "newpipe"

        for (attempt in 0..2) {
            if (activeUrl.isNotBlank()) {
                val effectiveHeaders = when {
                    activeHeaders.isNotEmpty() -> activeHeaders
                    isYouTubeCdnHost(activeUrl) -> mapOf("User-Agent" to UhHttpClient.DEFAULT_USER_AGENT)
                    else -> currentMeta.headers
                }
                val res = runCatching {
                    downloadPartResumable(
                        url = activeUrl,
                        partFile = partFile,
                        finalOut = out,
                        headers = effectiveHeaders,
                        useRangeChunks = (activeEngine == ENGINE_TIER_BETA || activeEngine == "newpipe") && isYouTubeCdnHost(activeUrl),
                        expectedBytes = expectedBytes,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = onProgress,
                    )
                }
                if (res.isSuccess && out.exists() && out.length() > 0L) {
                    runCatching { doneMarker.writeText("1") }
                    return out
                }
                val ex = res.exceptionOrNull()
                if (ex is CancellationException) throw ex
                if (isCancelledOrPaused()) throw CancellationException("Download stopped")

                val msg = ex?.message.orEmpty()
                val isAuthExpired = msg.contains("403") || msg.contains("410") || msg.contains("401")
                if (isAuthExpired) {
                    val useBetaNow = isYouTubeUrl(currentMeta.pageUrl) && (triedAlphaRefresh || attempt >= 1) && !triedBetaFallback
                    if (!triedAlphaRefresh || useBetaNow) {
                        if (useBetaNow) triedBetaFallback = true else triedAlphaRefresh = true
                        val refreshed = refreshTaskUrlsIfNeeded(appCtx, downloadId, taskUrl, currentMeta, preferBeta = useBetaNow)
                        if (refreshed != null) {
                            currentMeta = refreshed
                            onMetaRefreshed(refreshed)
                            val candidate = if (isAudioTrack) {
                                val na = refreshed.selectedAudioTracks.firstOrNull { it.id == trackId } ?: refreshed.selectedAudioTracks.firstOrNull()
                                Triple(na?.directUrl.orEmpty(), na?.httpHeaders.orEmpty(), na?.sourceEngine.orEmpty())
                            } else {
                                Triple(refreshed.videoFormat.directUrl, refreshed.videoFormat.httpHeaders, refreshed.videoFormat.sourceEngine)
                            }
                            if (candidate.first.isNotBlank()) {
                                activeUrl = candidate.first
                                activeHeaders = candidate.second
                                activeEngine = candidate.third
                                continue
                            }
                        }
                    }
                }
                UHLog.w("media_dl", "Direct transfer fallback for $prefix: ${msg.lineSequence().firstOrNull()?.take(90)}")
            }
            break
        }

        if (ensurePythonEngineInitialized(appCtx)) {
            var pyRes = runCatching {
                UhMediaExtractorParsers.downloadWithPythonEngine(
                    appCtx = appCtx,
                    meta = currentMeta,
                    formatSelector = formatSelector,
                    trackHeaders = activeHeaders,
                    workDir = workDir,
                    prefix = prefix,
                    expectedBytes = expectedBytes,
                    concurrentFragments = concurrentFragments,
                    isCancelledOrPaused = isCancelledOrPaused,
                    allowYtCookies = false,
                    onProgress = onProgress,
                )
            }
            val firstPyErr = pyRes.exceptionOrNull()
            if (pyRes.isFailure && !currentMeta.isPrivate && isYouTubeUrl(currentMeta.pageUrl) && isYouTubeSignInGateError(firstPyErr?.message)) {
                val ytHeaders = resolveNonPrivateYouTubeHeaders(currentMeta.pageUrl, currentMeta.headers)
                val hasCookies = ytHeaders.entries.any { it.key.equals("Cookie", true) && it.value.isNotBlank() }
                if (hasCookies) {
                    val authedMeta = currentMeta.copy(headers = ytHeaders)
                    pyRes = runCatching {
                        UhMediaExtractorParsers.downloadWithPythonEngine(
                            appCtx = appCtx,
                            meta = authedMeta,
                            formatSelector = formatSelector,
                            trackHeaders = activeHeaders,
                            workDir = workDir,
                            prefix = prefix,
                            expectedBytes = expectedBytes,
                            concurrentFragments = concurrentFragments,
                            isCancelledOrPaused = isCancelledOrPaused,
                            allowYtCookies = true,
                            onProgress = onProgress,
                        )
                    }
                }
            }
            val pyFile = pyRes.getOrNull()
            if (pyFile != null) {
                runCatching { doneMarker.writeText("1") }
                return pyFile
            }
            val pyErr = pyRes.exceptionOrNull()
            if (pyErr is CancellationException) throw pyErr
            if (isCancelledOrPaused()) throw CancellationException("Download stopped")

            if (isYouTubeUrl(currentMeta.pageUrl) && !triedBetaFallback) {
                triedBetaFallback = true
                val betaMeta = refreshTaskUrlsIfNeeded(appCtx, downloadId, taskUrl, currentMeta, preferBeta = true)
                if (betaMeta != null) {
                    currentMeta = betaMeta
                    onMetaRefreshed(betaMeta)
                    val fbUrl = if (isAudioTrack) {
                        (betaMeta.selectedAudioTracks.firstOrNull { it.id == trackId } ?: betaMeta.selectedAudioTracks.firstOrNull())?.directUrl.orEmpty()
                    } else {
                        betaMeta.videoFormat.directUrl
                    }
                    if (fbUrl.isNotBlank()) {
                        downloadPartResumable(
                            url = fbUrl,
                            partFile = partFile,
                            finalOut = out,
                            headers = mapOf("User-Agent" to UhHttpClient.DEFAULT_USER_AGENT),
                            useRangeChunks = isYouTubeCdnHost(fbUrl),
                            expectedBytes = expectedBytes,
                            isCancelledOrPaused = isCancelledOrPaused,
                            onProgress = onProgress,
                        )
                        if (out.exists() && out.length() > 0L) {
                            runCatching { doneMarker.writeText("1") }
                            return out
                        }
                    }
                }
            }
            throw (pyErr ?: IllegalStateException("Media track did not finish downloading"))
        }
        throw IllegalStateException("Media track could not be downloaded")
    }

    private fun downloadPartResumable(
        url: String,
        partFile: File,
        finalOut: File,
        headers: Map<String, String>,
        useRangeChunks: Boolean,
        expectedBytes: Long,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ) {
        val partMeta = UhMediaProbeCacheAndCheckpoints.readPartMeta(partFile)
        var existingBytes = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
        var totalSize = partMeta.totalBytes.takeIf { it > 0L } ?: expectedBytes.takeIf { it > 0L } ?: -1L
        var savedEtag = partMeta.etag
        var savedLastMod = partMeta.lastModified

        if (totalSize > 0L && existingBytes >= totalSize) {
            promotePartToFinal(partFile, finalOut)
            onProgress(finalOut.length(), finalOut.length())
            return
        }

        fun buildReq(rangeHeader: String?): okhttp3.Request {
            val builder = okhttp3.Request.Builder().url(url).get()
            var hasUa = false
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Cookie", true) && !k.equals("Range", true) && !k.equals("If-Range", true)) {
                    if (k.equals("User-Agent", true)) hasUa = true
                    builder.header(k, v)
                }
            }
            if (!hasUa) builder.header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
            if (!rangeHeader.isNullOrBlank()) {
                builder.header("Range", rangeHeader)
                val token = savedEtag.takeIf { it.isNotBlank() && !it.startsWith("W/", true) } ?: savedLastMod
                if (token.isNotBlank() && !useRangeChunks) builder.header("If-Range", token)
            }
            return builder.build()
        }

        if (!useRangeChunks) {
            val rangeHdr = if (existingBytes > 0L) "bytes=$existingBytes-" else null
            downloadClient.newCall(buildReq(rangeHdr)).execute().use { resp ->
                if (resp.code == 416 && existingBytes > 0L) {
                    val crTotal = parseTotalFromContentRange(resp.header("Content-Range")) ?: totalSize
                    if (crTotal > 0L && existingBytes >= crTotal) {
                        promotePartToFinal(partFile, finalOut)
                        onProgress(finalOut.length(), crTotal)
                        return
                    }
                    UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                    throw IllegalStateException("HTTP 416 range mismatch")
                }
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")

                val append = existingBytes > 0L && resp.code == 206
                if (!append && existingBytes > 0L) existingBytes = 0L
                val body = resp.body ?: throw IllegalStateException("Empty media body")
                val lenHdr = body.contentLength().coerceAtLeast(0L)
                val crTotal = parseTotalFromContentRange(resp.header("Content-Range"))
                totalSize = crTotal ?: if (lenHdr > 0L) (if (append) existingBytes + lenHdr else lenHdr) else totalSize
                savedEtag = resp.header("ETag")?.trim().orEmpty()
                savedLastMod = resp.header("Last-Modified")?.trim().orEmpty()
                UhMediaProbeCacheAndCheckpoints.writePartMeta(
                    partFile,
                    UhMediaProbeCacheAndCheckpoints.PartProgressMeta(totalSize.coerceAtLeast(0L), savedEtag, savedLastMod),
                )

                var copied = existingBytes
                var lastMs = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partFile, append).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            copied += n
                            val now = System.currentTimeMillis()
                            if (now - lastMs > 300L) {
                                lastMs = now
                                onProgress(copied, totalSize.coerceAtLeast(0L))
                            }
                        }
                        output.flush()
                    }
                }
                if (totalSize > 0L && copied < totalSize) {
                    throw IllegalStateException("Truncated stream ($copied/$totalSize bytes)")
                }
            }
            promotePartToFinal(partFile, finalOut)
            onProgress(finalOut.length(), finalOut.length())
            return
        }

        var offset = existingBytes
        var lastMs = 0L
        FileOutputStream(partFile, offset > 0L).use { output ->
            while (true) {
                if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                val end = offset + RANGE_CHUNK_BYTES - 1L
                var chunkRead = 0L
                downloadClient.newCall(buildReq("bytes=$offset-$end")).execute().use { resp ->
                    if (resp.code == 416) { chunkRead = -1L; return@use }
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    if (totalSize <= 0L) {
                        val crTotal = parseTotalFromContentRange(resp.header("Content-Range"))
                        totalSize = crTotal ?: resp.body?.contentLength()?.coerceAtLeast(0L) ?: -1L
                        if (totalSize > 0L) {
                            UhMediaProbeCacheAndCheckpoints.writePartMeta(partFile, UhMediaProbeCacheAndCheckpoints.PartProgressMeta(totalSize, "", ""))
                        }
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty range chunk")
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            chunkRead += n
                            val now = System.currentTimeMillis()
                            if (now - lastMs > 300L) {
                                lastMs = now
                                onProgress(offset + chunkRead, totalSize.coerceAtLeast(0L))
                            }
                        }
                    }
                    if (resp.code == 200) totalSize = offset + chunkRead
                }
                if (chunkRead <= 0L) break
                offset += chunkRead
                if (totalSize > 0L && offset >= totalSize) break
                if (chunkRead < RANGE_CHUNK_BYTES) break
            }
            output.flush()
        }
        promotePartToFinal(partFile, finalOut)
        onProgress(finalOut.length(), finalOut.length())
    }

    private fun promotePartToFinal(partFile: File, finalOut: File) {
        if (finalOut.exists()) finalOut.delete()
        if (partFile.exists() && !partFile.renameTo(finalOut)) {
            partFile.copyTo(finalOut, overwrite = true)
            partFile.delete()
        }
        UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash >= header.length - 1) return null
        return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
    }
}
