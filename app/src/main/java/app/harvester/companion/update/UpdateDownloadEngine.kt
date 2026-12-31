package app.harvester.companion.update

import android.content.Context
import app.harvester.companion.UHLog
import app.harvester.companion.core.downloads.UhDownloadEstimator
import app.harvester.companion.core.network.UhHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import mozilla.components.support.utils.DefaultDateTimeProvider
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

internal sealed class DownloadOutcome {
    data class Completed(val apkFile: File) : DownloadOutcome()
    data object Cancelled : DownloadOutcome()
    data class Paused(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val reason: String,
        val waitingForPolicy: Boolean,
    ) : DownloadOutcome()
    data class Failed(val reason: String) : DownloadOutcome()
}

/**
 * Handles resumable byte-range APK downloads with parallel mirror racing on start,
 * transient retry-before-wipe, and automatic mirror failover.
 */
internal class UpdateDownloadEngine(
    private val context: Context,
    private val pauseRequested: AtomicBoolean,
    private val cancelRequested: AtomicBoolean,
    private val onProgress: (
        copied: Long,
        totalBytes: Long,
        speedBps: Long?,
        etaSec: Long?,
        mirrorLabel: String,
        startedAtMs: Long,
    ) -> Unit,
) {
    companion object {
        private const val PROGRESS_INTERVAL_MS = 350L
        private const val MAX_RETRIES_PER_MIRROR = 2
    }

    private val estimator = UhDownloadEstimator(DefaultDateTimeProvider())

    private val downloadClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun execute(
        versionName: String,
        versionCode: Int,
        apkUrl: String,
        isAutoDownload: Boolean,
    ): DownloadOutcome = executeFile(
        downloadId = "update_$versionCode",
        url = apkUrl,
        targetFile = UpdateCacheManager.apkFile(context, versionName),
        partFile = UpdateCacheManager.partFile(context, versionName),
        metaFile = UpdateCacheManager.metaFile(context, versionName),
        isAutoDownload = isAutoDownload,
        requireZipHeader = true,
    )

    suspend fun executeFile(
        downloadId: String,
        url: String,
        targetFile: File,
        partFile: File,
        metaFile: File,
        isAutoDownload: Boolean,
        requireZipHeader: Boolean,
    ): DownloadOutcome {
        val preferredPrefix = UpdatePrefs.getLastGoodMirrorPrefix(context)
        val candidates = UpdateMirrorResolver.apkCandidateUrls(url, preferredPrefix)
        if (candidates.isEmpty()) {
            return DownloadOutcome.Failed("No update download URL available")
        }

        val startedAtMs = System.currentTimeMillis()
        estimator.clear(downloadId)

        var lastError = "Download failed"
        var guardPausedReason: String? = null
        var succeeded = false
        var failedWinnerUrl: String? = null

        // Phase 1: Race healthy mirrors in parallel so the fastest server starts streaming right away.
        if (candidates.size > 1 && !pauseRequested.get() && !cancelRequested.get()) {
            val raceWin = raceInitialMirror(candidates, partFile, metaFile)
            if (raceWin != null) {
                val mirrorLabel = UpdateMirrorResolver.mirrorLabelForUrl(raceWin.url)
                val streamResult = consumeResponse(
                    downloadId = downloadId,
                    startedAtMs = startedAtMs,
                    url = raceWin.url,
                    mirrorLabel = mirrorLabel,
                    resp = raceWin.response,
                    part = partFile,
                    meta = metaFile,
                    isAutoDownload = isAutoDownload,
                    onGuardPause = { reason -> guardPausedReason = reason },
                )
                val headerValid = if (requireZipHeader) {
                    UpdateIntegrityVerifier.isValidZipHeader(partFile)
                } else {
                    partFile.exists() && partFile.length() >= 20L
                }
                if (streamResult == null && headerValid) {
                    if (targetFile.exists()) targetFile.delete()
                    if (partFile.renameTo(targetFile)) {
                        runCatching { metaFile.delete() }
                        UpdatePrefs.setLastGoodMirrorPrefix(
                            context,
                            UpdateMirrorResolver.proxyPrefixForUrl(raceWin.url),
                        )
                        succeeded = true
                    } else {
                        lastError = "Unable to save update package"
                    }
                } else if (!pauseRequested.get() && !cancelRequested.get() && guardPausedReason == null) {
                    failedWinnerUrl = raceWin.url
                    lastError = streamResult ?: "Downloaded file is corrupted or incomplete"
                    if (streamResult == null || streamResult == "HTTP 416 range mismatch") {
                        runCatching { partFile.delete(); metaFile.delete() }
                    }
                    UHLog.w("update", "Raced mirror $mirrorLabel failed mid-stream: $lastError")
                }
            }
        }

        // Phase 2: Sequential failover/retry across remaining mirrors (skipping already-failed race winner first).
        val orderedFallback = if (failedWinnerUrl != null) {
            candidates.filter { it != failedWinnerUrl } + failedWinnerUrl
        } else {
            candidates
        }

        if (!succeeded && !pauseRequested.get() && !cancelRequested.get() && guardPausedReason == null) {
            mirrorLoop@ for (candidate in orderedFallback) {
                if (pauseRequested.get() || cancelRequested.get()) break
                if (UpdateMirrorResolver.isMirrorSkipped(candidate)) continue
                val mirrorLabel = UpdateMirrorResolver.mirrorLabelForUrl(candidate)

                for (attempt in 1..MAX_RETRIES_PER_MIRROR) {
                    if (pauseRequested.get() || cancelRequested.get()) break@mirrorLoop
                    val streamResult = streamWithByteRange(
                        downloadId = downloadId,
                        startedAtMs = startedAtMs,
                        url = candidate,
                        mirrorLabel = mirrorLabel,
                        part = partFile,
                        meta = metaFile,
                        isAutoDownload = isAutoDownload,
                        onGuardPause = { reason -> guardPausedReason = reason },
                    )

                    val headerValid = if (requireZipHeader) {
                        UpdateIntegrityVerifier.isValidZipHeader(partFile)
                    } else {
                        partFile.exists() && partFile.length() >= 20L
                    }

                    if (streamResult == null && headerValid) {
                        if (targetFile.exists()) targetFile.delete()
                        if (partFile.renameTo(targetFile)) {
                            runCatching { metaFile.delete() }
                            UpdatePrefs.setLastGoodMirrorPrefix(
                                context,
                                UpdateMirrorResolver.proxyPrefixForUrl(candidate),
                            )
                            succeeded = true
                            break@mirrorLoop
                        } else {
                            lastError = "Unable to save update package"
                        }
                    } else {
                        if (pauseRequested.get() || cancelRequested.get() || guardPausedReason != null) {
                            break@mirrorLoop
                        }
                        lastError = streamResult ?: "Downloaded file is corrupted or incomplete"
                        val isHardHttpError = streamResult?.startsWith("HTTP 4") == true
                        val isCorruptComplete = streamResult == null
                        UHLog.w("update", "Mirror $mirrorLabel attempt $attempt failed: $lastError")

                        if (isCorruptComplete || streamResult == "HTTP 416 range mismatch") {
                            runCatching { partFile.delete(); metaFile.delete() }
                        }
                        if (isHardHttpError && streamResult != "HTTP 416 range mismatch") {
                            break
                        }
                        if (UpdateMirrorResolver.isMirrorSkipped(candidate)) {
                            break
                        }
                        if (attempt < MAX_RETRIES_PER_MIRROR) {
                            delay(200L * attempt)
                        }
                    }
                }
            }
        }

        estimator.clear(downloadId)

        if (cancelRequested.get()) {
            runCatching { partFile.delete(); metaFile.delete() }
            return DownloadOutcome.Cancelled
        }

        if (pauseRequested.get() || guardPausedReason != null) {
            val copied = if (partFile.exists()) partFile.length() else 0L
            val knownTotal = readTotalFromMeta(metaFile)
            val reason = guardPausedReason ?: "Paused"
            return DownloadOutcome.Paused(
                bytesDownloaded = copied,
                totalBytes = knownTotal,
                reason = reason,
                waitingForPolicy = guardPausedReason != null,
            )
        }

        return if (succeeded) {
            DownloadOutcome.Completed(targetFile)
        } else {
            DownloadOutcome.Failed(lastError)
        }
    }

    private data class RacedMirrorResponse(val url: String, val response: Response)

    private fun buildByteRangeRequest(url: String, part: File, meta: File): Request {
        val savedMeta = readMeta(meta)
        val existingBytes = if (part.exists()) part.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "UH-Browser-Updater/2.1 (Android)")
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
            if (savedMeta != null && savedMeta.etag.isNotBlank() && savedMeta.url == url) {
                reqBuilder.header("If-Range", savedMeta.etag)
            }
        }
        return reqBuilder.build()
    }

    private suspend fun raceInitialMirror(
        candidates: List<String>,
        part: File,
        meta: File,
    ): RacedMirrorResponse? {
        val active = candidates.filterNot { UpdateMirrorResolver.isMirrorSkipped(it) }.ifEmpty { candidates }
        if (active.isEmpty()) return null
        return suspendCancellableCoroutine { cont ->
            val won = AtomicBoolean(false)
            val remaining = AtomicInteger(active.size)
            val calls = CopyOnWriteArrayList<Call>()

            cont.invokeOnCancellation {
                calls.forEach { runCatching { it.cancel() } }
            }

            for (url in active) {
                val req = buildByteRangeRequest(url, part, meta)
                val call = downloadClient.newCall(req)
                calls.add(call)
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!call.isCanceled()) {
                            UpdateMirrorResolver.reportMirrorFailure(url, e)
                        }
                        if (remaining.decrementAndGet() == 0 && won.compareAndSet(false, true)) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val usable = response.isSuccessful || response.code == 206 || response.code == 416
                        if (usable && !pauseRequested.get() && !cancelRequested.get() && won.compareAndSet(false, true)) {
                            calls.forEach { other -> if (other !== call) runCatching { other.cancel() } }
                            if (cont.isActive) {
                                cont.resume(RacedMirrorResponse(url, response))
                            } else {
                                runCatching { response.close() }
                            }
                        } else {
                            runCatching { response.close() }
                            if (remaining.decrementAndGet() == 0 && won.compareAndSet(false, true)) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    }
                })
            }
        }
    }

    private fun streamWithByteRange(
        downloadId: String,
        startedAtMs: Long,
        url: String,
        mirrorLabel: String,
        part: File,
        meta: File,
        isAutoDownload: Boolean,
        onGuardPause: (String) -> Unit,
    ): String? {
        try {
            val req = buildByteRangeRequest(url, part, meta)
            val resp = downloadClient.newCall(req).execute()
            return consumeResponse(
                downloadId = downloadId,
                startedAtMs = startedAtMs,
                url = url,
                mirrorLabel = mirrorLabel,
                resp = resp,
                part = part,
                meta = meta,
                isAutoDownload = isAutoDownload,
                onGuardPause = onGuardPause,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            UpdateMirrorResolver.reportMirrorFailure(url, e)
            return e.message ?: "Network error"
        }
    }

    private fun consumeResponse(
        downloadId: String,
        startedAtMs: Long,
        url: String,
        mirrorLabel: String,
        resp: Response,
        part: File,
        meta: File,
        isAutoDownload: Boolean,
        onGuardPause: (String) -> Unit,
    ): String? {
        try {
            resp.use { r ->
                val savedMeta = readMeta(meta)
                val existingBytes = if (part.exists()) part.length() else 0L
                if (r.code == 416) {
                    val rangeHeader = r.header("Content-Range").orEmpty()
                    val serverTotal = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)
                        .find(rangeHeader)?.groupValues?.getOrNull(1)?.toLongOrNull()
                        ?: savedMeta?.totalBytes
                        ?: -1L
                    return if (serverTotal > 0L && existingBytes == serverTotal) {
                        null
                    } else {
                        "HTTP 416 range mismatch"
                    }
                }
                if (!r.isSuccessful && r.code != 206) {
                    return "HTTP ${r.code}"
                }
                val isPartial = r.code == 206
                val body = r.body ?: return "Empty response body"
                val contentLength = body.contentLength()
                val totalBytes = when {
                    isPartial && contentLength > 0L -> existingBytes + contentLength
                    contentLength > 0L -> contentLength
                    else -> savedMeta?.totalBytes ?: -1L
                }
                val etag = r.header("ETag") ?: r.header("Last-Modified") ?: ""
                writeMeta(meta, url, etag, totalBytes)

                val appendMode = isPartial && existingBytes > 0L
                var copied = if (appendMode) existingBytes else 0L
                onProgress(copied, totalBytes, null, null, mirrorLabel, startedAtMs)
                var lastUiAt = System.currentTimeMillis()
                val buf = ByteArray(128 * 1024)

                body.byteStream().use { input ->
                    FileOutputStream(part, appendMode).use { output ->
                        while (true) {
                            if (pauseRequested.get() || cancelRequested.get()) {
                                output.flush()
                                return "Paused"
                            }
                            if (isAutoDownload) {
                                val block = UpdateGuards.autoDownloadBlockReason(
                                    context,
                                    UpdatePrefs.getNetworkPolicy(context),
                                )
                                if (block != null) {
                                    onGuardPause(block)
                                    output.flush()
                                    return block
                                }
                            }
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            copied += read
                            estimator.recordProgress(downloadId, copied)

                            val now = System.currentTimeMillis()
                            if (now - lastUiAt >= PROGRESS_INTERVAL_MS) {
                                lastUiAt = now
                                val speed = estimator.currentSpeedBytesPerSec(downloadId, startedAtMs, copied)
                                val eta = if (totalBytes > 0L) {
                                    estimator.estimatedRemainingTime(downloadId, startedAtMs, copied, totalBytes)
                                } else null
                                onProgress(copied, totalBytes, speed, eta, mirrorLabel, startedAtMs)
                            }
                        }
                        output.flush()
                    }
                }
                return null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            UpdateMirrorResolver.reportMirrorFailure(url, e)
            return e.message ?: "Network error"
        }
    }

    private data class SavedPartMeta(val url: String, val etag: String, val totalBytes: Long)

    private fun writeMeta(file: File, url: String, etag: String, totalBytes: Long) {
        runCatching { file.writeText("$url\n$etag\n$totalBytes") }
    }

    private fun readMeta(file: File): SavedPartMeta? {
        if (!file.exists()) return null
        return runCatching {
            val lines = file.readLines()
            if (lines.size < 3) return null
            SavedPartMeta(lines[0], lines[1], lines[2].toLongOrNull() ?: -1L)
        }.getOrNull()
    }

    fun readTotalFromMeta(file: File): Long = readMeta(file)?.totalBytes ?: -1L
}
