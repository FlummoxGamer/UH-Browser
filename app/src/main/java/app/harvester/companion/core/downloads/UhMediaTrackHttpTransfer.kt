package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import okhttp3.Request

// --- Section: ResumableCheckpointTrackDownloader ---

internal object UhMediaTrackHttpTransfer {

    private const val RANGE_CHUNK_BYTES = 4L * 1024L * 1024L

    suspend fun fetchTrackWithCheckpoint(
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
                    UhMediaExtractorEngine.isYouTubeCdnHost(activeUrl) -> mapOf("User-Agent" to UhHttpClient.DEFAULT_USER_AGENT)
                    else -> currentMeta.headers
                }
                val res = runCatching {
                    downloadPartResumable(
                        url = activeUrl,
                        partFile = partFile,
                        finalOut = out,
                        headers = effectiveHeaders,
                        useRangeChunks = (activeEngine == ENGINE_TIER_BETA || activeEngine == "newpipe") &&
                            UhMediaExtractorEngine.isYouTubeCdnHost(activeUrl),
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
                    val isBetaUrl = UhMediaExtractorBeta.isBetaSupportedUrl(currentMeta.pageUrl)
                    val useBetaNow = isBetaUrl && (triedAlphaRefresh || attempt >= 1) && !triedBetaFallback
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

        if (UhMediaExtractorEngine.ensurePythonEngineInitialized(appCtx)) {
            var pyRes = runCatching {
                UhMediaExtractorAlpha.downloadWithPythonEngine(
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
            val allowCookieRetry = !currentMeta.isPrivate &&
                SettingsPrefs.getBool(appCtx, SettingsPrefs.K_DL_COOKIE_FALLBACK, true) &&
                UhMediaExtractorEngine.isAuthOrGateError(firstPyErr?.message)
            if (pyRes.isFailure && allowCookieRetry) {
                val siteHeaders = UhMediaExtractorEngine.resolveNonPrivateSiteHeaders(currentMeta.pageUrl, currentMeta.headers)
                val hasCookies = siteHeaders.entries.any { it.key.equals("Cookie", true) && it.value.isNotBlank() }
                if (hasCookies) {
                    val authedMeta = currentMeta.copy(headers = siteHeaders)
                    pyRes = runCatching {
                        UhMediaExtractorAlpha.downloadWithPythonEngine(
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

            if (UhMediaExtractorBeta.isBetaSupportedUrl(currentMeta.pageUrl) && !triedBetaFallback) {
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
                            useRangeChunks = UhMediaExtractorEngine.isYouTubeCdnHost(fbUrl),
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

    private suspend fun refreshTaskUrlsIfNeeded(
        appCtx: Context,
        downloadId: String,
        taskUrl: String,
        oldMeta: UhExtractorTaskMeta,
        preferBeta: Boolean,
    ): UhExtractorTaskMeta? {
        val freshRes = UhMediaExtractorEngine.extractMediaInfo(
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
        UhMediaExtractorEngine.updateCachedTaskMeta(appCtx, downloadId, taskUrl, updated)
        return updated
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

        fun buildReq(rangeHeader: String?): Request {
            val builder = Request.Builder().url(url).get()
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
            UhMediaExtractorEngine.downloadClient.newCall(buildReq(rangeHdr)).execute().use { resp ->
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
                UhMediaExtractorEngine.downloadClient.newCall(buildReq("bytes=$offset-$end")).execute().use { resp ->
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
