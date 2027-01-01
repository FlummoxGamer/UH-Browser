package app.harvester.companion.core.downloads

import android.content.Context
import android.os.Build
import android.webkit.CookieManager
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mozilla.components.browser.state.action.DownloadAction
import mozilla.components.browser.state.state.content.DownloadState
import mozilla.components.browser.state.store.BrowserStore
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Dedicated resumable OkHttp byte-range download worker.
 * Decouples file downloads from GeckoView's shared session fetch stream to eliminate
 * opaque stream interruptions, support reliable Range/If-Range resume, and handle
 * network drops cleanly without losing partial bytes.
 */
internal class UhByteRangeDownloadWorker(
    private val context: Context,
    private val store: BrowserStore,
    private val networkCoordinator: DownloadNetworkCoordinator,
    private val uhWriter: UhDownloadFileWriter,
    private val uhEstimator: UhDownloadEstimator,
    private val onPostNotification: (download: DownloadState, isForeground: Boolean) -> Unit,
    private val onDetachForeground: () -> Unit,
) {
    private data class HttpValidator(
        val etag: String?,
        val lastModified: String?,
    )

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val heavyTaskSemaphore = Semaphore(2)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val validators = ConcurrentHashMap<String, HttpValidator>()
    private val userStoppedIds = ConcurrentHashMap.newKeySet<String>()

    private val downloadClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun isActive(downloadId: String): Boolean = activeJobs[downloadId]?.isActive == true

    fun cancelActiveTransfer(downloadId: String, clearMetadata: Boolean) {
        userStoppedIds.add(downloadId)
        activeCalls.remove(downloadId)?.cancel()
        activeJobs.remove(downloadId)?.cancel()
        if (clearMetadata) {
            uhEstimator.clear(downloadId)
            validators.remove(downloadId)
            uhWriter.clearTrackedUri(downloadId)
            UhMediaProbeCacheAndCheckpoints.clearCheckpoint(context, downloadId)
        }
    }

    fun shutdown() {
        activeCalls.values.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        activeJobs.clear()
        userStoppedIds.clear()
        workerScope.cancel()
    }

    fun startOrResume(downloadId: String, isFreshStart: Boolean) {
        val previousJob = activeJobs.remove(downloadId)
        activeCalls.remove(downloadId)?.cancel()
        previousJob?.cancel()
        userStoppedIds.remove(downloadId)
        val job = workerScope.launch {
            previousJob?.runCatching { cancelAndJoin() }
            val initial = store.state.downloads[downloadId] ?: return@launch
            val shouldScoped = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !initial.directoryPath.startsWith("content://")

            val startOption = if (isFreshStart) {
                DownloadStartOptionsRegistry.consume(initial)
            } else {
                null
            }

            val isExtractor = UhMediaExtractorEngine.isExtractorTask(initial.url, initial.contentType)
            val isRemuxStream = UhMediaStreamDownloader.requiresRemuxDownload(initial.url, initial.contentType)

            var currentOffset: Long = when {
                startOption?.forceStartNew == true -> {
                    validators.remove(downloadId)
                    uhWriter.deleteExistingPartial(initial, shouldScoped)
                    UhMediaProbeCacheAndCheckpoints.clearCheckpoint(context, downloadId)
                    0L
                }
                startOption?.adoptedCandidate != null -> {
                    val targetDir = initial.directoryPath.ifBlank {
                        DownloadLocationResolver.resolveTargetDirectory(context)
                    }
                    val targetName = initial.fileName ?: startOption.adoptedCandidate.baseFileName
                    val adoptedBytes = PartialDownloadScanner.adoptAndTransfer(
                        context = context,
                        candidate = startOption.adoptedCandidate,
                        targetDirectory = targetDir,
                        targetFileName = targetName,
                    )
                    maxOf(adoptedBytes, initial.currentBytesCopied)
                }
                isExtractor || isRemuxStream -> {
                    val checkpointBytes = UhMediaProbeCacheAndCheckpoints.inspectCheckpointBytes(
                        context = context,
                        downloadId = downloadId,
                        isPrivate = initial.private,
                    )
                    maxOf(checkpointBytes, initial.currentBytesCopied)
                }
                else -> {
                    maxOf(
                        uhWriter.inspectExistingPartialBytes(
                            download = initial,
                            shouldUseScopedStorage = shouldScoped,
                            adoptExternalPartials = false,
                        ),
                        UhMediaProbeCacheAndCheckpoints.inspectCheckpointBytes(
                            context = context,
                            downloadId = downloadId,
                            isPrivate = initial.private,
                        ),
                    )
                }
            }

            var latestState = initial.copy(
                response = null,
                currentBytesCopied = currentOffset,
                status = DownloadState.Status.DOWNLOADING,
            )
            store.dispatch(DownloadAction.UpdateDownloadAction(latestState))
            onPostNotification(latestState, true)

            if (isExtractor) {
                try {
                    heavyTaskSemaphore.withPermit {
                        UhMediaExtractorEngine.executeDownload(
                        context = context,
                        initialState = latestState,
                        shouldUseScopedStorage = shouldScoped,
                        uhWriter = uhWriter,
                        isCancelledOrPaused = {
                            val st = store.state.downloads[downloadId]?.status
                            !isActive || downloadId in userStoppedIds || st == DownloadState.Status.PAUSED || st == DownloadState.Status.CANCELLED
                        },
                        onStateUpdate = { updated ->
                            latestState = updated
                            store.dispatch(DownloadAction.UpdateDownloadAction(updated))
                        },
                        onPostNotification = onPostNotification,
                        onCompleted = { finalState, finalBytes ->
                            completeDownload(downloadId, finalState, finalBytes, finalBytes, shouldScoped)
                        },
                        )
                    }
                } catch (ce: CancellationException) {
                    val latest = store.state.downloads[downloadId] ?: latestState
                    if (latest.status == DownloadState.Status.DOWNLOADING) {
                        val preserved = maxOf(
                            latest.currentBytesCopied,
                            UhMediaProbeCacheAndCheckpoints.inspectCheckpointBytes(context, downloadId, initial.private),
                        )
                        val paused = latest.copy(currentBytesCopied = preserved, status = DownloadState.Status.PAUSED)
                        store.dispatch(DownloadAction.UpdateDownloadAction(paused))
                        onPostNotification(paused, false)
                    }
                    onDetachForeground()
                } catch (e: Exception) {
                    val shortMsg = e.message?.lineSequence()?.firstOrNull()?.take(160) ?: e::class.java.simpleName
                    if (e is IOException || e is IllegalStateException) {
                        UHLog.w("download_error", "Media download failed for ${initial.fileName}: $shortMsg")
                    } else {
                        UHLog.throwable("download_error", "Media download failed for ${initial.fileName}", e)
                    }
                    val preserved = maxOf(
                        latestState.currentBytesCopied,
                        UhMediaProbeCacheAndCheckpoints.inspectCheckpointBytes(context, downloadId, initial.private),
                    )
                    val failed = latestState.copy(currentBytesCopied = preserved, status = DownloadState.Status.FAILED)
                    store.dispatch(DownloadAction.UpdateDownloadAction(failed))
                    onPostNotification(failed, false)
                    onDetachForeground()
                } finally {
                    activeJobs.remove(downloadId)
                }
                return@launch
            }

            if (isRemuxStream) {
                try {
                    heavyTaskSemaphore.withPermit {
                        UhMediaStreamDownloader.executeStreamDownload(
                            context = context,
                            initialState = latestState,
                            shouldUseScopedStorage = shouldScoped,
                            uhWriter = uhWriter,
                            isCancelledOrPaused = {
                                val st = store.state.downloads[downloadId]?.status
                                !isActive || downloadId in userStoppedIds || st == DownloadState.Status.PAUSED || st == DownloadState.Status.CANCELLED
                            },
                            onStateUpdate = { updated ->
                                latestState = updated
                                store.dispatch(DownloadAction.UpdateDownloadAction(updated))
                            },
                            onPostNotification = onPostNotification,
                            onCompleted = { finalState, finalBytes ->
                                completeDownload(downloadId, finalState, finalBytes, finalBytes, shouldScoped)
                            },
                        )
                    }
                } catch (ce: CancellationException) {
                    val latest = store.state.downloads[downloadId] ?: latestState
                    if (latest.status == DownloadState.Status.DOWNLOADING) {
                        val preserved = maxOf(
                            latest.currentBytesCopied,
                            UhMediaProbeCacheAndCheckpoints.inspectCheckpointBytes(context, downloadId, initial.private),
                        )
                        val paused = latest.copy(currentBytesCopied = preserved, status = DownloadState.Status.PAUSED)
                        store.dispatch(DownloadAction.UpdateDownloadAction(paused))
                        onPostNotification(paused, false)
                    }
                    onDetachForeground()
                } catch (e: Exception) {
                    val shortMsg = e.message?.lineSequence()?.firstOrNull()?.take(160) ?: e::class.java.simpleName
                    if (e is IOException || e is IllegalStateException) {
                        UHLog.w("download_error", "Stream download failed for ${initial.fileName}: $shortMsg")
                    } else {
                        UHLog.throwable("download_error", "Stream download failed for ${initial.fileName}", e)
                    }
                    val preserved = maxOf(
                        latestState.currentBytesCopied,
                        UhMediaProbeCacheAndCheckpoints.inspectCheckpointBytes(context, downloadId, initial.private),
                    )
                    val failed = latestState.copy(currentBytesCopied = preserved, status = DownloadState.Status.FAILED)
                    store.dispatch(DownloadAction.UpdateDownloadAction(failed))
                    onPostNotification(failed, false)
                    onDetachForeground()
                } finally {
                    activeJobs.remove(downloadId)
                }
                return@launch
            }

            val backoffDelaysMs = longArrayOf(0L, 1200L, 2500L, 5000L)
            var attempt = 0

            while (attempt < backoffDelaysMs.size && isActive) {
                val delayMs = backoffDelaysMs[attempt]
                if (delayMs > 0L) delay(delayMs)
                attempt++

                val currentStatus = store.state.downloads[downloadId]?.status
                if (currentStatus == DownloadState.Status.PAUSED || currentStatus == DownloadState.Status.CANCELLED) {
                    activeJobs.remove(downloadId)
                    return@launch
                }

                if (!networkCoordinator.isNetworkAvailable()) {
                    enterWaitingForNetwork(downloadId, latestState, currentOffset)
                    return@launch
                }

                try {
                    val stripOrigin = attempt == 2
                    val minimalHeadersOnly = attempt >= 3
                    val capturedHeaders = UhMediaStreamDownloader.capturedHeadersFor(initial.url)
                    val resolvedUa = capturedHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                        ?: initial.userAgent?.takeIf { it.isNotBlank() }
                        ?: UhHttpClient.DEFAULT_USER_AGENT
                    val resolvedRef = capturedHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                        ?: initial.referrerUrl?.takeIf { it.isNotBlank() }
                    val headerMap = buildMap<String, String> {
                        put("User-Agent", resolvedUa)
                        if (!resolvedRef.isNullOrBlank()) put("Referer", resolvedRef)
                        if (!minimalHeadersOnly) {
                            capturedHeaders.forEach { (k, v) ->
                                if (k.equals("User-Agent", true) || k.equals("Referer", true) || v.isBlank()) return@forEach
                                if (stripOrigin && k.equals("Origin", true)) return@forEach
                                put(k, v)
                            }
                        }
                    }

                    val requestBuilder = Request.Builder()
                        .url(initial.url)
                        .get()
                    headerMap.forEach { (k, v) -> requestBuilder.header(k, v) }
                    if (currentOffset > 0L) {
                        requestBuilder.header("Range", "bytes=$currentOffset-")
                        val savedValidator = validators[downloadId]
                        val ifRangeToken = savedValidator?.etag?.takeIf { !it.startsWith("W/", ignoreCase = true) }
                            ?: savedValidator?.lastModified
                        if (!ifRangeToken.isNullOrBlank()) {
                            requestBuilder.header("If-Range", ifRangeToken)
                        }
                    }

                    val connThreads = UhDownloaderPrefs.load(context).concurrentFragments.coerceIn(1, 4)
                    val hasChunkPlan = UhSegmentedHttpTransfer.hasSavedPlan(context, downloadId, initial.private)
                    val expectedLen = latestState.contentLength
                    val canUseSegmented = attempt == 1 && (
                        hasChunkPlan ||
                            (currentOffset == 0L && connThreads >= 2 && (expectedLen == null || expectedLen >= 4L * 1024L * 1024L))
                        )

                    val directResponse: Response = if (canUseSegmented) {
                        when (
                            val outcome = UhSegmentedHttpTransfer.trySegmentedOrOpenProbe(
                                context = context,
                                client = downloadClient,
                                download = latestState,
                                threads = connThreads,
                                headers = headerMap,
                                shouldScoped = shouldScoped,
                                uhWriter = uhWriter,
                                uhEstimator = uhEstimator,
                                isCancelledOrPaused = {
                                    val st = store.state.downloads[downloadId]?.status
                                    !isActive || downloadId in userStoppedIds || st == DownloadState.Status.PAUSED || st == DownloadState.Status.CANCELLED
                                },
                                isNetworkAvailable = { networkCoordinator.isNetworkAvailable() },
                                onProgress = { updated, _, _ ->
                                    latestState = updated
                                    store.dispatch(DownloadAction.UpdateDownloadAction(updated))
                                    onPostNotification(updated, false)
                                },
                            )
                        ) {
                            is UhSegmentedHttpTransfer.StartOutcome.SegmentedCompleted -> {
                                completeDownload(downloadId, latestState, outcome.copiedBytes, outcome.totalBytes, shouldScoped)
                                return@launch
                            }
                            is UhSegmentedHttpTransfer.StartOutcome.InlineResponse -> outcome.response
                            UhSegmentedHttpTransfer.StartOutcome.FallbackSingleStream -> {
                                val call = downloadClient.newCall(requestBuilder.build())
                                activeCalls[downloadId] = call
                                call.execute()
                            }
                        }
                    } else {
                        val call = downloadClient.newCall(requestBuilder.build())
                        activeCalls[downloadId] = call
                        call.execute()
                    }

                    directResponse.use { response ->
                        val code = response.code

                        if ((code in 500..599 || code == 400 || code == 401 || code == 403) && attempt < backoffDelaysMs.size) {
                            return@use
                        }

                        if (code == 416 && currentOffset > 0L) {
                            val totalFromRange = parseTotalFromContentRange(response.header("Content-Range"))
                            val expected = totalFromRange ?: latestState.contentLength
                            if (expected != null && currentOffset >= expected) {
                                completeDownload(downloadId, latestState, currentOffset, expected, shouldScoped)
                                return@launch
                            } else {
                                // Remote resource changed or shrank; restart cleanly from byte 0
                                currentOffset = 0L
                                validators.remove(downloadId)
                                return@use
                            }
                        }

                        if (code !in 200..299) {
                            throw IOException("HTTP $code")
                        }

                        val respEtag = response.header("ETag")?.trim()?.ifBlank { null }
                        val respLastMod = response.header("Last-Modified")?.trim()?.ifBlank { null }
                        if (respEtag != null || respLastMod != null) {
                            validators[downloadId] = HttpValidator(respEtag, respLastMod)
                        }

                        val isPartial = code == 206
                        val append = currentOffset > 0L && isPartial
                        var totalCopied = if (append) currentOffset else 0L
                        val responseBody = response.body ?: throw IOException("Empty download body")
                        val contentLenHeader = responseBody.contentLength().takeIf { it > 0L }
                        val contentRangeTotal = parseTotalFromContentRange(response.header("Content-Range"))
                        val totalLength = contentRangeTotal
                            ?: contentLenHeader?.let { if (append) currentOffset + it else it }
                            ?: latestState.contentLength

                        uhEstimator.recordProgress(downloadId, totalCopied)
                        latestState = latestState.copy(
                            currentBytesCopied = totalCopied,
                            contentLength = totalLength,
                            status = DownloadState.Status.DOWNLOADING,
                        )
                        store.dispatch(DownloadAction.UpdateDownloadAction(latestState))
                        onPostNotification(latestState, true)

                        var pausedByUserOrNetwork = false
                        uhWriter.useFileStream(
                            download = latestState,
                            append = append,
                            shouldUseScopedStorage = shouldScoped,
                            onUpdateState = { updated ->
                                latestState = updated
                                store.dispatch(DownloadAction.UpdateDownloadAction(updated))
                            },
                        ) { outStream ->
                            responseBody.byteStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                var lastUiUpdate = 0L
                                var lastNotifUpdate = System.currentTimeMillis()
                                while (isActive) {
                                    val st = store.state.downloads[downloadId]?.status
                                    if (downloadId in userStoppedIds || st == DownloadState.Status.PAUSED || st == DownloadState.Status.CANCELLED) {
                                        pausedByUserOrNetwork = true
                                        return@use
                                    }
                                    if (!networkCoordinator.isNetworkAvailable()) {
                                        pausedByUserOrNetwork = true
                                        currentOffset = totalCopied
                                        enterWaitingForNetwork(downloadId, latestState, totalCopied)
                                        return@use
                                    }
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    outStream.write(buffer, 0, read)
                                    totalCopied += read
                                    currentOffset = totalCopied

                                    val now = System.currentTimeMillis()
                                    if (now - lastUiUpdate >= 350L) {
                                        lastUiUpdate = now
                                        uhEstimator.recordProgress(downloadId, totalCopied)
                                        latestState = latestState.copy(
                                            currentBytesCopied = totalCopied,
                                            contentLength = totalLength,
                                            status = DownloadState.Status.DOWNLOADING,
                                        )
                                        store.dispatch(DownloadAction.UpdateDownloadAction(latestState))
                                        // Throttle Android notification shade updates to 1s so Pause/Cancel taps register smoothly
                                        if (now - lastNotifUpdate >= 1000L) {
                                            lastNotifUpdate = now
                                            onPostNotification(latestState, false)
                                        }
                                    }
                                }
                                outStream.flush()
                            }
                        }

                        if (pausedByUserOrNetwork || !isActive) {
                            activeCalls.remove(downloadId)
                            activeJobs.remove(downloadId)
                            return@launch
                        }

                        val afterStatus = store.state.downloads[downloadId]?.status
                        if (afterStatus != DownloadState.Status.DOWNLOADING) {
                            activeCalls.remove(downloadId)
                            activeJobs.remove(downloadId)
                            return@launch
                        }

                        // Guard against silent premature EOF before completing
                        if (totalLength != null && totalLength > 0L && totalCopied < totalLength) {
                            throw IOException("Truncated download stream ($totalCopied/$totalLength bytes)")
                        }

                        completeDownload(downloadId, latestState, totalCopied, totalLength ?: totalCopied, shouldScoped)
                        return@launch
                    }
                    activeCalls.remove(downloadId)
                } catch (ce: CancellationException) {
                    activeCalls.remove(downloadId)
                    val latest = store.state.downloads[downloadId] ?: latestState
                    if (latest.status == DownloadState.Status.DOWNLOADING) {
                        val paused = latest.copy(
                            currentBytesCopied = currentOffset,
                            status = DownloadState.Status.PAUSED,
                        )
                        store.dispatch(DownloadAction.UpdateDownloadAction(paused))
                        onPostNotification(paused, false)
                    }
                    activeJobs.remove(downloadId)
                    throw ce
                } catch (drop: SegmentedNetworkDropException) {
                    activeCalls.remove(downloadId)
                    currentOffset = drop.copiedBytes
                    enterWaitingForNetwork(downloadId, latestState, currentOffset)
                    return@launch
                } catch (e: Exception) {
                    activeCalls.remove(downloadId)
                    val st = store.state.downloads[downloadId]?.status
                    if (downloadId in userStoppedIds || st == DownloadState.Status.PAUSED || st == DownloadState.Status.CANCELLED) {
                        activeJobs.remove(downloadId)
                        return@launch
                    }

                    val offlineDrop = !networkCoordinator.isNetworkAvailable() ||
                        (e is UnknownHostException || e is ConnectException || e is NoRouteToHostException) &&
                        !networkCoordinator.isNetworkAvailable()
                    if (offlineDrop) {
                        enterWaitingForNetwork(downloadId, latestState, currentOffset)
                        return@launch
                    }

                    UHLog.w("download_warn", "Download attempt $attempt interrupted for $downloadId at $currentOffset bytes: ${e.message}")
                    if (attempt < backoffDelaysMs.size) {
                        continue
                    }

                    val latest = store.state.downloads[downloadId] ?: latestState
                    onDetachForeground()
                    if (latest.status != DownloadState.Status.PAUSED &&
                        latest.status != DownloadState.Status.CANCELLED
                    ) {
                        val failed = latest.copy(
                            currentBytesCopied = currentOffset,
                            status = DownloadState.Status.FAILED,
                        )
                        store.dispatch(DownloadAction.UpdateDownloadAction(failed))
                        onPostNotification(failed, false)
                    }
                    activeJobs.remove(downloadId)
                    return@launch
                }
            }
            activeCalls.remove(downloadId)
            activeJobs.remove(downloadId)
        }
        activeJobs[downloadId] = job
    }

    private fun enterWaitingForNetwork(
        downloadId: String,
        latestState: DownloadState,
        offset: Long,
    ) {
        networkCoordinator.markWaitingForNetwork(downloadId)
        val waiting = latestState.copy(
            currentBytesCopied = offset,
            status = DownloadState.Status.PAUSED,
        )
        store.dispatch(DownloadAction.UpdateDownloadAction(waiting))
        onDetachForeground()
        onPostNotification(waiting, false)
        activeCalls.remove(downloadId)
        activeJobs.remove(downloadId)
    }

    private fun completeDownload(
        downloadId: String,
        latestState: DownloadState,
        copiedBytes: Long,
        finalTotal: Long,
        shouldScoped: Boolean,
    ) {
        val currentAfter = store.state.downloads[downloadId] ?: latestState
        val pendingCompleted = currentAfter.copy(
            currentBytesCopied = copiedBytes,
            contentLength = finalTotal,
            status = DownloadState.Status.COMPLETED,
        )
        // Clear IS_PENDING=0 BEFORE dispatching COMPLETED or building open intents so UH Player never hits a source error.
        val finalizedUri = uhWriter.finalizeCompletedFile(pendingCompleted, shouldScoped)
        uhWriter.clearTrackedUri(downloadId)
        val syncedName = finalizedUri?.let { uhWriter.resolveDisplayName(it) }?.takeIf { it.isNotBlank() }
            ?: pendingCompleted.fileName
        val completed = pendingCompleted.copy(fileName = syncedName)
        store.dispatch(DownloadAction.UpdateDownloadAction(completed))
        networkCoordinator.clearWaitingForNetwork(downloadId)
        uhEstimator.clear(downloadId)
        validators.remove(downloadId)
        onDetachForeground()
        onPostNotification(completed, false)
        activeCalls.remove(downloadId)
        activeJobs.remove(downloadId)
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash >= header.length - 1) return null
        val rawTotal = header.substring(slash + 1).trim()
        return rawTotal.toLongOrNull()?.takeIf { it > 0L }
    }
}
