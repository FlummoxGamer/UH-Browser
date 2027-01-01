package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mozilla.components.browser.state.state.content.DownloadState
import okhttp3.Request

// --- Section: LocalProtocolStreamExecutionEngine ---

/**
 * 100% local-protocol stream download & remux engine.
 * Fetches all HLS (TS, fMP4, AES-128, paired audio), unencrypted DASH (BaseURL,
 * SegmentTemplate, SegmentList), and direct audio-extract sources over OkHttp with
 * captured browser cookies/headers and invokes FFmpegKit strictly on local file paths.
 */
internal object UhStreamDownloadEngine {

    private const val MAX_SEGMENT_RETRIES = 3

    private val streamClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    internal suspend fun executeStreamDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) {
        val meta = UhMediaStreamDownloader.taskMetaFor(initialState.url)
        val isOpusAudio = initialState.contentType.equals("audio/x-uh-extract-opus", ignoreCase = true) ||
            initialState.fileName.orEmpty().endsWith(".opus", ignoreCase = true)
        val isAudioOnly = initialState.contentType.equals("audio/x-uh-extract-m4a", ignoreCase = true) ||
            isOpusAudio ||
            meta?.kind == "audio_extract" ||
            meta?.kind == "audio"
        val hasAssSubs = !isAudioOnly && meta?.subtitleTracks.orEmpty().any {
            it.ext.equals("ass", true) || it.ext.equals("ssa", true)
        }
        val isMultiAudioMkv = !isAudioOnly && (
            initialState.contentType.equals("video/x-matroska", ignoreCase = true) ||
                initialState.fileName.orEmpty().endsWith(".mkv", ignoreCase = true) ||
                (meta?.allAudioUrls?.size ?: 0) > 1 ||
                (meta?.allAudioDashRepIds?.size ?: 0) > 1 ||
                (meta?.selectedAudioTracks?.size ?: 0) > 1 ||
                hasAssSubs
            )
        var outMime = when {
            isOpusAudio -> "audio/ogg"
            isAudioOnly -> "audio/mp4"
            isMultiAudioMkv -> "video/x-matroska"
            else -> "video/mp4"
        }
        var outExt = when {
            isOpusAudio -> "opus"
            isAudioOnly -> "m4a"
            isMultiAudioMkv -> "mkv"
            else -> "mp4"
        }
        val prefs = UhDownloaderPrefs.load(context)
        val workerThreads = prefs.concurrentFragments
        val embedMeta = meta?.embedThumbnailAndMetadata ?: prefs.embedThumbnailAndMetadata
        val workDir = UhMediaProbeCacheAndCheckpoints.checkpointWorkDir(context, initialState.id, initialState.private)
        val remuxDoneMarker = File(workDir, ".remux_done")

        var latestState = initialState.copy(
            contentType = outMime,
            status = DownloadState.Status.DOWNLOADING,
            response = null,
        )
        val capturedHdrs = (UhMediaStreamDownloader.capturedHeadersFor(initialState.url) + (meta?.headers.orEmpty()))
        val referer = initialState.referrerUrl?.takeIf { it.isNotBlank() } ?: meta?.referer
        val userAgent = initialState.userAgent

        val progressUpdate: (Long, Long, Int) -> Unit = { copied, knownTotal, tick ->
            val safeTotal = knownTotal.takeIf { it > 0L && it >= copied }
            latestState = latestState.copy(
                currentBytesCopied = copied,
                contentLength = safeTotal,
                status = DownloadState.Status.DOWNLOADING,
            )
            onStateUpdate(latestState)
            if (tick % 3 == 0) onPostNotification(latestState, false)
        }

        val subtitleFiles = if (!isAudioOnly && meta != null && meta.subtitleTracks.isNotEmpty()) {
            UhMediaMuxHelper.downloadSubtitleFiles(
                workDir = workDir,
                tracks = meta.subtitleTracks,
                defaultHeaders = capturedHdrs,
                client = streamClient,
                isCancelledOrPaused = isCancelledOrPaused,
            )
        } else {
            emptyList()
        }
        val coverFile = if (embedMeta && meta != null && meta.thumbnailUrl.isNotBlank()) {
            UhMediaMuxHelper.downloadCoverArtwork(workDir, meta.thumbnailUrl, capturedHdrs, streamClient)
        } else {
            null
        }
        val titleMeta = if (embedMeta) meta?.title.orEmpty() else ""
        val artistMeta = if (embedMeta) meta?.uploader.orEmpty() else ""
        val chaptersMeta = meta?.chapters.orEmpty()
        val embedChaptersMeta = meta?.embedChapters ?: true
        val clipStartSec = meta?.clipStartSec
        val clipEndSec = meta?.clipEndSec

        val plannedOutFile = File(workDir, "final_output.$outExt")
        val cachedMarkerPath = if (remuxDoneMarker.isFile) runCatching { remuxDoneMarker.readText().trim() }.getOrDefault("") else ""
        val cachedOutFile = cachedMarkerPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile && it.length() > 0L }

        val resolvedOutFile: File
        if (cachedOutFile != null) {
            resolvedOutFile = cachedOutFile
            outExt = cachedOutFile.extension.lowercase(Locale.ROOT).ifBlank { outExt }
            outMime = UhMediaSelectionHelpers.mimeForExt(outExt)
        } else {
            remuxDoneMarker.delete()
            val isHls = UhMediaStreamDownloader.isHlsStream(initialState.url, initialState.contentType) || meta?.kind == "hls"
            val isDash = UhMediaStreamDownloader.isDashStream(initialState.url, initialState.contentType) || meta?.kind == "dash"

            val muxRes: MuxResult = when {
                isHls -> {
                    executeHlsLocalPipeline(
                        url = initialState.url,
                        pairedAudioUrl = meta?.pairedAudioUrl.orEmpty(),
                        allAudioUrls = meta?.allAudioUrls.orEmpty(),
                        isAudioOnly = isAudioOnly,
                        workDir = workDir,
                        outputFile = plannedOutFile,
                        outExt = outExt,
                        referer = referer,
                        userAgent = userAgent,
                        headers = capturedHdrs,
                        workerThreads = workerThreads,
                        subtitleFiles = subtitleFiles,
                        coverFile = coverFile,
                        titleMeta = titleMeta,
                        artistMeta = artistMeta,
                        chapters = chaptersMeta,
                        embedChapters = embedChaptersMeta,
                        clipStartSec = clipStartSec,
                        clipEndSec = clipEndSec,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = progressUpdate,
                    )
                }
                isDash -> {
                    executeDashLocalPipeline(
                        manifestUrl = initialState.url,
                        videoRepId = meta?.dashVideoRepId.orEmpty(),
                        audioRepId = meta?.dashAudioRepId.orEmpty(),
                        allAudioDashRepIds = meta?.allAudioDashRepIds.orEmpty(),
                        isAudioOnly = isAudioOnly,
                        workDir = workDir,
                        outputFile = plannedOutFile,
                        outExt = outExt,
                        referer = referer,
                        userAgent = userAgent,
                        headers = capturedHdrs,
                        workerThreads = workerThreads,
                        subtitleFiles = subtitleFiles,
                        coverFile = coverFile,
                        titleMeta = titleMeta,
                        artistMeta = artistMeta,
                        chapters = chaptersMeta,
                        embedChapters = embedChaptersMeta,
                        clipStartSec = clipStartSec,
                        clipEndSec = clipEndSec,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = progressUpdate,
                    )
                }
                isAudioOnly -> {
                    executeDirectAudioExtractPipeline(
                        context = context,
                        isPrivate = initialState.private,
                        url = initialState.url,
                        workDir = workDir,
                        outputFile = plannedOutFile,
                        outExt = outExt,
                        referer = referer,
                        userAgent = userAgent,
                        headers = capturedHdrs,
                        coverFile = coverFile,
                        titleMeta = titleMeta,
                        artistMeta = artistMeta,
                        clipStartSec = clipStartSec,
                        clipEndSec = clipEndSec,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = progressUpdate,
                    )
                    MuxResult(plannedOutFile, outExt, outMime)
                }
                else -> {
                    executeDirectVideoPipeline(
                        context = context,
                        isPrivate = initialState.private,
                        url = initialState.url,
                        pairedAudioUrl = meta?.pairedAudioUrl.orEmpty(),
                        selectedAudioTracks = meta?.selectedAudioTracks.orEmpty(),
                        isVideoOnly = meta?.isVideoOnly == true,
                        workDir = workDir,
                        outputFile = plannedOutFile,
                        outExt = outExt,
                        referer = referer,
                        userAgent = userAgent,
                        headers = capturedHdrs,
                        subtitleFiles = subtitleFiles,
                        coverFile = coverFile,
                        titleMeta = titleMeta,
                        artistMeta = artistMeta,
                        chapters = chaptersMeta,
                        embedChapters = embedChaptersMeta,
                        clipStartSec = clipStartSec,
                        clipEndSec = clipEndSec,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = progressUpdate,
                    )
                }
            }

            if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled stream download")
            resolvedOutFile = muxRes.outputFile
            outExt = muxRes.actualExt
            outMime = muxRes.actualMime
            if (!resolvedOutFile.exists() || resolvedOutFile.length() <= 0L) {
                throw IOException("Output media file was empty after local remux")
            }
            remuxDoneMarker.writeText(resolvedOutFile.absolutePath)
        }

        if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled stream download")
        val finalSize = resolvedOutFile.length()
        val updatedFileName = replaceExtension(initialState.fileName, outExt)
        val finalState = latestState.copy(
            fileName = updatedFileName,
            currentBytesCopied = finalSize,
            contentLength = finalSize,
            contentType = outMime,
        )
        uhWriter.useFileStream(
            download = finalState,
            append = false,
            shouldUseScopedStorage = shouldUseScopedStorage,
            onUpdateState = { updated ->
                latestState = updated
                onStateUpdate(updated)
            },
        ) { outStream: OutputStream ->
            resolvedOutFile.inputStream().use { input -> input.copyTo(outStream, bufferSize = 64 * 1024) }
            outStream.flush()
        }
        onCompleted(finalState, finalSize)
        UhMediaProbeCacheAndCheckpoints.clearCheckpoint(context, initialState.id)
    }

    private fun replaceExtension(rawName: String?, targetExt: String): String {
        val base = rawName?.trim().orEmpty().ifBlank { "media_download" }
        val cleanExt = targetExt.trim().lowercase(Locale.ROOT).trimStart('.').ifBlank { "mp4" }
        val dotIdx = base.lastIndexOf('.')
        return if (dotIdx > 0) "${base.substring(0, dotIdx)}.$cleanExt" else "$base.$cleanExt"
    }

    // --- Section: HlsLocalDownloadAndDecryptPipeline ---

    private data class HlsKeySpec(
        val method: String,
        val keyBytes: ByteArray?,
        val explicitIv: ByteArray?,
    )

    private data class HlsSegmentJob(
        val index: Int,
        val sequence: Long,
        val url: String,
        val byteRange: String?,
        val keySpec: HlsKeySpec?,
    )

    private data class LocalTrackArtifact(
        val file: File,
        val isMpegTs: Boolean,
    )

    private suspend fun executeHlsLocalPipeline(
        url: String,
        pairedAudioUrl: String,
        allAudioUrls: List<Pair<String, String>>,
        isAudioOnly: Boolean,
        workDir: File,
        outputFile: File,
        outExt: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        workerThreads: Int,
        subtitleFiles: List<LocalSubtitleArtifact>,
        coverFile: File?,
        titleMeta: String,
        artistMeta: String,
        chapters: List<UhChapterItem>,
        embedChapters: Boolean,
        clipStartSec: Long?,
        clipEndSec: Long?,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): MuxResult {
        val (resolvedPrimaryUrl, resolvedPrimaryBody, discoveredPairedAudio) = resolveHlsMediaPlaylist(
            url = url,
            referer = referer,
            userAgent = userAgent,
            headers = headers,
            preferAudioOnly = isAudioOnly,
        ) ?: throw IOException("Could not load HLS playlist")

        val effectiveAudioUrl = pairedAudioUrl.ifBlank { discoveredPairedAudio }
        if (isAudioOnly) {
            val targetUrl = if (effectiveAudioUrl.isNotBlank() && effectiveAudioUrl != resolvedPrimaryUrl) {
                effectiveAudioUrl
            } else {
                resolvedPrimaryUrl
            }
            val audioPlaylist = if (targetUrl == resolvedPrimaryUrl) {
                resolvedPrimaryUrl to resolvedPrimaryBody
            } else {
                val res = resolveHlsMediaPlaylist(targetUrl, referer, userAgent, headers, preferAudioOnly = true)
                if (res != null) res.first to res.second else resolvedPrimaryUrl to resolvedPrimaryBody
            }
            val localAudio = downloadHlsPlaylistToSingleLocalFile(
                playlistUrl = audioPlaylist.first,
                playlistText = audioPlaylist.second,
                prefix = "hls_audio",
                workDir = workDir,
                referer = referer,
                userAgent = userAgent,
                headers = headers,
                workerThreads = workerThreads,
                isCancelledOrPaused = isCancelledOrPaused,
                onProgress = onProgress,
            )
            UhMediaMuxHelper.applyCoverAndMetadataToAudio(
                inputAudio = localAudio.file,
                coverFile = coverFile,
                title = titleMeta,
                artist = artistMeta,
                outputFile = outputFile,
                targetExt = outExt,
                clipStartSec = clipStartSec,
                clipEndSec = clipEndSec,
            )
            return MuxResult(outputFile, outExt, UhMediaSelectionHelpers.mimeForExt(outExt))
        }

        val localVideo = downloadHlsPlaylistToSingleLocalFile(
            playlistUrl = resolvedPrimaryUrl,
            playlistText = resolvedPrimaryBody,
            prefix = "hls_video",
            workDir = workDir,
            referer = referer,
            userAgent = userAgent,
            headers = headers,
            workerThreads = workerThreads,
            isCancelledOrPaused = isCancelledOrPaused,
            onProgress = onProgress,
        )

        val audioTargets = if (allAudioUrls.size > 1) {
            allAudioUrls
        } else if (effectiveAudioUrl.isNotBlank() && effectiveAudioUrl != resolvedPrimaryUrl) {
            listOf(effectiveAudioUrl to "")
        } else {
            emptyList()
        }
        val audioArtifacts = ArrayList<Pair<File, String>>()
        audioTargets.forEachIndexed { idx, (aUrl, tag) ->
            if (aUrl.isBlank() || aUrl == resolvedPrimaryUrl) return@forEachIndexed
            val audioRes = runCatching {
                resolveHlsMediaPlaylist(aUrl, referer, userAgent, headers, preferAudioOnly = true)
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return@forEachIndexed
            val artifact = runCatching {
                downloadHlsPlaylistToSingleLocalFile(
                    playlistUrl = audioRes.first,
                    playlistText = audioRes.second,
                    prefix = "hls_audio_$idx",
                    workDir = workDir,
                    referer = referer,
                    userAgent = userAgent,
                    headers = headers,
                    workerThreads = workerThreads,
                    isCancelledOrPaused = isCancelledOrPaused,
                    onProgress = { _, _, _ -> },
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (artifact != null) audioArtifacts.add(artifact.file to tag)
        }

        return UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
            videoFile = localVideo.file,
            audioFiles = audioArtifacts,
            subtitleFiles = subtitleFiles,
            coverFile = coverFile,
            title = titleMeta,
            artist = artistMeta,
            outputFile = outputFile,
            outputExt = outExt,
            primaryIsTs = localVideo.isMpegTs,
            chapters = chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        )
    }

    private fun resolveHlsMediaPlaylist(
        url: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        preferAudioOnly: Boolean,
        depth: Int = 0,
    ): Triple<String, String, String>? {
        if (depth > 3) return null
        val (finalUrl, body) = fetchTextResilient(url, referer, userAgent, headers) ?: return null
        if (!body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
            return Triple(finalUrl, body, "")
        }
        val variants = UhMediaStreamDownloader.parseHlsMasterPlaylistText(finalUrl, body, referer.orEmpty(), headers)
        if (preferAudioOnly) {
            val audioTrack = variants.firstOrNull { it.kind == "audio_extract" || it.kind == "audio" }
            if (audioTrack != null) {
                return resolveHlsMediaPlaylist(audioTrack.url, referer, userAgent, headers, true, depth + 1)
            }
        }
        val bestVideo = variants.firstOrNull { it.kind == "hls" } ?: return null
        val sub = resolveHlsMediaPlaylist(bestVideo.url, referer, userAgent, headers, false, depth + 1)
            ?: return null
        return Triple(sub.first, sub.second, sub.third.ifBlank { bestVideo.pairedAudioUrl })
    }

    private suspend fun downloadHlsPlaylistToSingleLocalFile(
        playlistUrl: String,
        playlistText: String,
        prefix: String,
        workDir: File,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        workerThreads: Int,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): LocalTrackArtifact {
        val lines = playlistText.replace("\r\n", "\n").split('\n')
        var mediaSequence = 0L
        var mapUrl: String? = null
        var mapByteRange: String? = null
        var currentKeySpec: HlsKeySpec? = null
        var pendingByteRange: String? = null
        var lastByteRangeEnd = 0L
        val keyCache = HashMap<String, ByteArray>()
        val jobs = ArrayList<HlsSegmentJob>()

        for (raw in lines) {
            if (isCancelledOrPaused()) throw CancellationException("Cancelled")
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val uri = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                    mapUrl = uri?.let { resolveRelativeUrl(playlistUrl, it) }
                    val br = Regex("""BYTERANGE="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                    mapByteRange = br?.let { parseHlsByteRangeHeader(it, 0L).first }
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val method = Regex("""METHOD=([A-Z0-9-]+)""", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT) ?: "NONE"
                    if (method == "NONE") {
                        currentKeySpec = null
                    } else if (method == "AES-128") {
                        val keyUriRaw = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                        val keyUrl = keyUriRaw?.let { resolveRelativeUrl(playlistUrl, it) }
                        val ivHex = Regex("""IV=0x([0-9a-fA-F]+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                        val keyBytes = keyUrl?.let { ku ->
                            keyCache.getOrPut(ku) {
                                fetchBytesResilient(ku, referer, userAgent, headers, null)
                                    ?: throw IOException("Could not download HLS AES-128 key")
                            }
                        }
                        currentKeySpec = HlsKeySpec(
                            method = method,
                            keyBytes = keyBytes,
                            explicitIv = ivHex?.let { hexTo16Bytes(it) },
                        )
                    } else {
                        throw IOException("Protected stream ($method) cannot be downloaded")
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    val spec = line.substringAfter(':').trim()
                    val (hdr, nextEnd) = parseHlsByteRangeHeader(spec, lastByteRangeEnd)
                    pendingByteRange = hdr
                    lastByteRangeEnd = nextEnd
                }
                !line.startsWith('#') -> {
                    val segUrl = resolveRelativeUrl(playlistUrl, line)
                    if (segUrl != null) {
                        val idx = jobs.size
                        jobs.add(
                            HlsSegmentJob(
                                index = idx,
                                sequence = mediaSequence + idx,
                                url = segUrl,
                                byteRange = pendingByteRange,
                                keySpec = currentKeySpec,
                            ),
                        )
                        pendingByteRange = null
                    }
                }
            }
        }

        if (jobs.isEmpty()) throw IOException("HLS playlist contained no downloadable segments")

        val segDir = File(workDir, "${prefix}_segs").apply { mkdirs() }
        val initFile = File(segDir, "init_map.bin")
        val initBytes: ByteArray? = mapUrl?.let { mUrl ->
            if (initFile.isFile && initFile.length() > 0L) {
                initFile.readBytes()
            } else {
                val downloadedInit = fetchBytesResilient(mUrl, referer, userAgent, headers, mapByteRange)
                    ?: throw IOException("Could not download HLS init map")
                initFile.writeBytes(downloadedInit)
                downloadedInit
            }
        }

        val totalSeg = jobs.size
        var preExistingBytes = initBytes?.size?.toLong() ?: 0L
        var preExistingCount = 0
        for (job in jobs) {
            val existingSeg = File(segDir, String.format(Locale.US, "s_%06d.bin", job.index))
            if (existingSeg.isFile && existingSeg.length() > 0L) {
                preExistingBytes += existingSeg.length()
                preExistingCount++
            }
        }
        val copiedBytes = AtomicLong(preExistingBytes)
        val doneCount = AtomicInteger(preExistingCount)
        if (preExistingCount > 0) {
            onProgress(preExistingBytes, 0L, preExistingCount)
        }
        val sem = Semaphore(workerThreads.coerceIn(1, 8))

        coroutineScope {
            jobs.map { job ->
                async(Dispatchers.IO) {
                    val outSeg = File(segDir, String.format(Locale.US, "s_%06d.bin", job.index))
                    if (outSeg.isFile && outSeg.length() > 0L) {
                        return@async
                    }
                    sem.withPermit {
                        if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                        val rawBytes = fetchBytesResilient(job.url, referer, userAgent, headers, job.byteRange)
                            ?: throw IOException("Failed to fetch HLS segment #${job.index}")
                        val plainBytes = decryptHlsSegmentIfNeeded(rawBytes, job.keySpec, job.sequence)
                        outSeg.parentFile?.mkdirs()
                        val tmpSeg = File(outSeg.parentFile, String.format(Locale.US, "s_%06d.%d.part", job.index, System.nanoTime()))
                        try {
                            tmpSeg.writeBytes(plainBytes)
                            if (!tmpSeg.renameTo(outSeg)) {
                                outSeg.writeBytes(plainBytes)
                            }
                        } finally {
                            runCatching { if (tmpSeg.exists()) tmpSeg.delete() }
                        }
                        val done = doneCount.incrementAndGet()
                        val copied = copiedBytes.addAndGet(plainBytes.size.toLong())
                        // Pass 0L (unknown total) so notifications never fluctuate or show 100% mid-download.
                        onProgress(copied, 0L, done)
                    }
                }
            }.awaitAll()
        }

        val firstSegFile = File(segDir, "s_000000.bin")
        val looksLikeFmp4 = initBytes != null ||
            jobs.first().url.contains(".m4s", true) ||
            jobs.first().url.contains(".mp4", true) ||
            looksLikeMp4Box(firstSegFile)
        val combinedFile = File(workDir, if (looksLikeFmp4) "${prefix}_combined.mp4" else "${prefix}_combined.ts")
        FileOutputStream(combinedFile).use { out ->
            if (initBytes != null) out.write(initBytes)
            for (i in 0 until totalSeg) {
                val f = File(segDir, String.format(Locale.US, "s_%06d.bin", i))
                f.inputStream().use { it.copyTo(out, 64 * 1024) }
            }
            out.flush()
        }
        return LocalTrackArtifact(file = combinedFile, isMpegTs = !looksLikeFmp4)
    }

    // --- Section: DashLocalDownloadPipeline ---

    private data class DashTrackSpec(
        val id: String,
        val isAudio: Boolean,
        val height: Int,
        val bandwidth: Long,
        val mime: String,
        val initUrl: String?,
        val segmentUrls: List<String>,
    )

    private suspend fun executeDashLocalPipeline(
        manifestUrl: String,
        videoRepId: String,
        audioRepId: String,
        allAudioDashRepIds: List<Pair<String, String>>,
        isAudioOnly: Boolean,
        workDir: File,
        outputFile: File,
        outExt: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        workerThreads: Int,
        subtitleFiles: List<LocalSubtitleArtifact>,
        coverFile: File?,
        titleMeta: String,
        artistMeta: String,
        chapters: List<UhChapterItem>,
        embedChapters: Boolean,
        clipStartSec: Long?,
        clipEndSec: Long?,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): MuxResult {
        val (finalMpdUrl, mpdXml) = fetchTextResilient(manifestUrl, referer, userAgent, headers)
            ?: throw IOException("Could not load DASH manifest")
        if (isDrmMpd(mpdXml)) {
            throw IOException("DRM-protected DASH streams cannot be downloaded")
        }

        val tracks = parseDashTracksForDownload(finalMpdUrl, mpdXml)
        val audioTracks = tracks.filter { it.isAudio && (it.initUrl != null || it.segmentUrls.isNotEmpty()) }
        val videoTracks = tracks.filter { !it.isAudio && (it.initUrl != null || it.segmentUrls.isNotEmpty()) }

        val chosenAudio = audioTracks.firstOrNull { audioRepId.isNotBlank() && it.id == audioRepId }
            ?: audioTracks.maxByOrNull { it.bandwidth }

        if (isAudioOnly) {
            val target = chosenAudio ?: videoTracks.maxByOrNull { it.bandwidth }
                ?: throw IOException("No audio track found in DASH manifest")
            val localAudio = downloadDashTrackToFile(
                track = target,
                outFile = File(workDir, "dash_audio.bin"),
                workDir = workDir,
                referer = referer,
                userAgent = userAgent,
                headers = headers,
                workerThreads = workerThreads,
                isCancelledOrPaused = isCancelledOrPaused,
                onProgress = onProgress,
            )
            UhMediaMuxHelper.applyCoverAndMetadataToAudio(
                inputAudio = localAudio,
                coverFile = coverFile,
                title = titleMeta,
                artist = artistMeta,
                outputFile = outputFile,
                targetExt = outExt,
                clipStartSec = clipStartSec,
                clipEndSec = clipEndSec,
            )
            return MuxResult(outputFile, outExt, UhMediaSelectionHelpers.mimeForExt(outExt))
        }

        val chosenVideo = videoTracks.firstOrNull { videoRepId.isNotBlank() && it.id == videoRepId }
            ?: videoTracks.maxWithOrNull(compareBy<DashTrackSpec> { it.height }.thenBy { it.bandwidth })
            ?: throw IOException("No downloadable video track found in DASH manifest")

        val localVideo = downloadDashTrackToFile(
            track = chosenVideo,
            outFile = File(workDir, "dash_video.bin"),
            workDir = workDir,
            referer = referer,
            userAgent = userAgent,
            headers = headers,
            workerThreads = workerThreads,
            isCancelledOrPaused = isCancelledOrPaused,
            onProgress = onProgress,
        )

        val audioTargets: List<Pair<DashTrackSpec, String>> = if (allAudioDashRepIds.size > 1) {
            allAudioDashRepIds.mapNotNull { (repId, tag) ->
                audioTracks.firstOrNull { it.id == repId }?.let { it to tag }
            }
        } else {
            chosenAudio?.let { listOf(it to "") }.orEmpty()
        }

        val audioArtifacts = ArrayList<Pair<File, String>>()
        audioTargets.forEachIndexed { idx, (spec, tag) ->
            val af = runCatching {
                downloadDashTrackToFile(
                    track = spec,
                    outFile = File(workDir, "dash_audio_$idx.bin"),
                    workDir = workDir,
                    referer = referer,
                    userAgent = userAgent,
                    headers = headers,
                    workerThreads = workerThreads,
                    isCancelledOrPaused = isCancelledOrPaused,
                    onProgress = { _, _, _ -> },
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (af != null) audioArtifacts.add(af to tag)
        }

        return UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
            videoFile = localVideo,
            audioFiles = audioArtifacts,
            subtitleFiles = subtitleFiles,
            coverFile = coverFile,
            title = titleMeta,
            artist = artistMeta,
            outputFile = outputFile,
            outputExt = outExt,
            primaryIsTs = false,
            chapters = chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        )
    }

    private suspend fun downloadDashTrackToFile(
        track: DashTrackSpec,
        outFile: File,
        workDir: File,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        workerThreads: Int,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): File {
        if (track.initUrl == null && track.segmentUrls.size == 1) {
            downloadDirectToFile(
                url = track.segmentUrls.first(),
                outFile = outFile,
                referer = referer,
                userAgent = userAgent,
                headers = headers,
                isCancelledOrPaused = isCancelledOrPaused,
                onProgress = onProgress,
            )
            return outFile
        }
        val segDir = File(workDir, "dash_segs_${track.id.replace(Regex("[^a-zA-Z0-9]"), "_")}").apply { mkdirs() }
        val initFile = File(segDir, "init_map.bin")
        val initBytes = track.initUrl?.let { u ->
            if (initFile.isFile && initFile.length() > 0L) {
                initFile.readBytes()
            } else {
                val downloadedInit = fetchBytesResilient(u, referer, userAgent, headers, null)
                    ?: throw IOException("Could not download DASH init segment")
                initFile.writeBytes(downloadedInit)
                downloadedInit
            }
        }
        var preExistingBytes = initBytes?.size?.toLong() ?: 0L
        var preExistingCount = 0
        for (idx in track.segmentUrls.indices) {
            val f = File(segDir, String.format(Locale.US, "d_%06d.bin", idx))
            if (f.isFile && f.length() > 0L) {
                preExistingBytes += f.length()
                preExistingCount++
            }
        }
        val copiedBytes = AtomicLong(preExistingBytes)
        val doneCount = AtomicInteger(preExistingCount)
        if (preExistingCount > 0) {
            onProgress(preExistingBytes, 0L, preExistingCount)
        }
        val sem = Semaphore(workerThreads.coerceIn(1, 8))

        coroutineScope {
            track.segmentUrls.mapIndexed { idx, segUrl ->
                async(Dispatchers.IO) {
                    val outSeg = File(segDir, String.format(Locale.US, "d_%06d.bin", idx))
                    if (outSeg.isFile && outSeg.length() > 0L) {
                        return@async
                    }
                    sem.withPermit {
                        if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                        val bytes = fetchBytesResilient(segUrl, referer, userAgent, headers, null)
                            ?: throw IOException("Failed to fetch DASH segment #$idx")
                        outSeg.parentFile?.mkdirs()
                        val tmpSeg = File(outSeg.parentFile, String.format(Locale.US, "d_%06d.%d.part", idx, System.nanoTime()))
                        try {
                            tmpSeg.writeBytes(bytes)
                            if (!tmpSeg.renameTo(outSeg)) {
                                outSeg.writeBytes(bytes)
                            }
                        } finally {
                            runCatching { if (tmpSeg.exists()) tmpSeg.delete() }
                        }
                        val done = doneCount.incrementAndGet()
                        val copied = copiedBytes.addAndGet(bytes.size.toLong())
                        onProgress(copied, 0L, done)
                    }
                }
            }.awaitAll()
        }

        FileOutputStream(outFile).use { out ->
            if (initBytes != null) out.write(initBytes)
            for (i in track.segmentUrls.indices) {
                val f = File(segDir, String.format(Locale.US, "d_%06d.bin", i))
                f.inputStream().use { it.copyTo(out, 64 * 1024) }
            }
            out.flush()
        }
        return outFile
    }

    private fun parseDashTracksForDownload(manifestUrl: String, mpdXml: String): List<DashTrackSpec> {
        val mpdDurationSec = parseIsoDurationSec(
            Regex("""mediaPresentationDuration="([^"]+)"""", RegexOption.IGNORE_CASE).find(mpdXml)?.groupValues?.getOrNull(1),
        )
        val mpdBaseUrl = extractFirstTagText(mpdXml.substringBefore("<Period", mpdXml), "BaseURL")
            ?.let { resolveRelativeUrl(manifestUrl, unescapeXml(it)) } ?: manifestUrl

        val tracks = ArrayList<DashTrackSpec>()
        val adaptRegex = Regex("""<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>""", RegexOption.IGNORE_CASE)
        val repRegex = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)

        val adaptMatches = adaptRegex.findAll(mpdXml).toList()
        val blocks = if (adaptMatches.isNotEmpty()) {
            adaptMatches.map { it.groupValues[1] to it.groupValues[2] }
        } else {
            listOf("" to mpdXml)
        }

        for ((adaptAttrs, adaptBody) in blocks) {
            val adaptMime = xmlAttr(adaptAttrs, "mimeType").orEmpty()
            val adaptContentType = xmlAttr(adaptAttrs, "contentType").orEmpty()
            val adaptBase = extractFirstTagText(adaptBody.substringBefore("<Representation", adaptBody), "BaseURL")
                ?.let { resolveRelativeUrl(mpdBaseUrl, unescapeXml(it)) } ?: mpdBaseUrl
            val adaptTemplate = extractSegmentTemplate(adaptBody.substringBefore("<Representation", adaptBody))

            for (repMatch in repRegex.findAll(adaptBody)) {
                val repAttrs = repMatch.groupValues[1]
                val repBody = repMatch.groupValues[2]
                val repId = xmlAttr(repAttrs, "id").orEmpty()
                val repMime = xmlAttr(repAttrs, "mimeType").orEmpty().ifBlank { adaptMime }
                val bw = xmlAttr(repAttrs, "bandwidth")?.toLongOrNull() ?: 0L
                val h = xmlAttr(repAttrs, "height")?.toIntOrNull() ?: 0
                val adaptCodecs = xmlAttr(adaptAttrs, "codecs").orEmpty()
                val repCodecs = xmlAttr(repAttrs, "codecs").orEmpty().ifBlank { adaptCodecs }
                val isAudio = repMime.startsWith("audio/", true) ||
                    adaptContentType.equals("audio", true) ||
                    (h == 0 && !repMime.startsWith("video/", true) &&
                        Regex("""^(mp4a|opus|vorbis|ec-3|ac-3|flac|aac).*""", RegexOption.IGNORE_CASE).matches(repCodecs.trim()))

                val repBase = extractFirstTagText(repBody, "BaseURL")
                    ?.let { resolveRelativeUrl(adaptBase, unescapeXml(it)) }
                val segTemplate = extractSegmentTemplate(repBody) ?: adaptTemplate
                val segList = extractSegmentList(repBody, repBase ?: adaptBase)

                val (initUrl, segUrls) = when {
                    segTemplate != null -> expandSegmentTemplate(
                        template = segTemplate,
                        baseUrl = repBase ?: adaptBase,
                        repId = repId,
                        bandwidth = bw,
                        mpdDurationSec = mpdDurationSec,
                    )
                    segList != null -> segList
                    repBase != null && !repBase.contains(".mpd", true) -> null to listOf(repBase)
                    else -> null to emptyList()
                }
                if (segUrls.isNotEmpty()) {
                    tracks.add(
                        DashTrackSpec(
                            id = repId,
                            isAudio = isAudio,
                            height = h,
                            bandwidth = bw,
                            mime = repMime,
                            initUrl = initUrl,
                            segmentUrls = segUrls,
                        ),
                    )
                }
            }
        }
        return tracks
    }

    private data class DashSegTemplate(
        val init: String?,
        val media: String?,
        val timescale: Long,
        val duration: Long,
        val startNumber: Long,
        val timelineXml: String?,
    )

    private fun extractSegmentTemplate(xml: String): DashSegTemplate? {
        val m = Regex("""<SegmentTemplate\b([^>]*)(?:/>|>([\s\S]*?)</SegmentTemplate>)""", RegexOption.IGNORE_CASE)
            .find(xml) ?: return null
        val attrs = m.groupValues[1]
        val body = m.groupValues.getOrNull(2).orEmpty()
        val media = xmlAttr(attrs, "media")?.let(::unescapeXml)
        val init = xmlAttr(attrs, "initialization")?.let(::unescapeXml)
        if (media.isNullOrBlank()) return null
        val timeline = Regex("""<SegmentTimeline\b[^>]*>([\s\S]*?)</SegmentTimeline>""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.getOrNull(1)
        return DashSegTemplate(
            init = init,
            media = media,
            timescale = xmlAttr(attrs, "timescale")?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L,
            duration = xmlAttr(attrs, "duration")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            startNumber = xmlAttr(attrs, "startNumber")?.toLongOrNull() ?: 1L,
            timelineXml = timeline,
        )
    }

    private fun expandSegmentTemplate(
        template: DashSegTemplate,
        baseUrl: String,
        repId: String,
        bandwidth: Long,
        mpdDurationSec: Double,
    ): Pair<String?, List<String>> {
        val initUrl = template.init?.let { raw ->
            val filled = substituteDashVars(raw, repId, bandwidth, template.startNumber, 0L)
            resolveRelativeUrl(baseUrl, filled)
        }
        val mediaTpl = template.media ?: return initUrl to emptyList()
        val urls = ArrayList<String>()

        if (!template.timelineXml.isNullOrBlank()) {
            val sRegex = Regex("""<S\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
            var currentTime = 0L
            var currentNumber = template.startNumber
            for (s in sRegex.findAll(template.timelineXml)) {
                val a = s.groupValues[1]
                val t = xmlAttr(a, "t")?.toLongOrNull()
                val d = xmlAttr(a, "d")?.toLongOrNull() ?: 0L
                val rRaw = xmlAttr(a, "r")?.toLongOrNull() ?: 0L
                if (t != null) currentTime = t
                val repeats = if (rRaw < 0L && d > 0L && mpdDurationSec > 0.0) {
                    val remaining = ((mpdDurationSec * template.timescale).toLong() - currentTime).coerceAtLeast(0L)
                    (remaining / d).coerceIn(0L, 4000L)
                } else {
                    rRaw.coerceIn(0L, 4000L)
                }
                for (step in 0L..repeats) {
                    val filled = substituteDashVars(mediaTpl, repId, bandwidth, currentNumber, currentTime)
                    resolveRelativeUrl(baseUrl, filled)?.let { urls.add(it) }
                    currentNumber++
                    currentTime += d
                    if (urls.size >= 4000) break
                }
                if (urls.size >= 4000) break
            }
        } else if (template.duration > 0L && mpdDurationSec > 0.0) {
            val segDurSec = template.duration.toDouble() / template.timescale.toDouble()
            val count = ceil(mpdDurationSec / segDurSec).toInt().coerceIn(1, 4000)
            for (i in 0 until count) {
                val num = template.startNumber + i
                val time = i * template.duration
                val filled = substituteDashVars(mediaTpl, repId, bandwidth, num, time)
                resolveRelativeUrl(baseUrl, filled)?.let { urls.add(it) }
            }
        }
        return initUrl to urls
    }

    private fun extractSegmentList(xml: String, baseUrl: String): Pair<String?, List<String>>? {
        val m = Regex("""<SegmentList\b[^>]*>([\s\S]*?)</SegmentList>""", RegexOption.IGNORE_CASE).find(xml) ?: return null
        val body = m.groupValues[1]
        val initRaw = Regex("""<Initialization\b[^>]*sourceURL="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.getOrNull(1)?.let(::unescapeXml)
        val initUrl = initRaw?.let { resolveRelativeUrl(baseUrl, it) }
        val segs = Regex("""<SegmentURL\b[^>]*media="([^"]+)"""", RegexOption.IGNORE_CASE)
            .findAll(body)
            .mapNotNull { resolveRelativeUrl(baseUrl, unescapeXml(it.groupValues[1])) }
            .toList()
        if (segs.isEmpty()) return null
        return initUrl to segs
    }

    // --- Section: DirectAudioExtractAndLocalFfmpegMux ---

    private suspend fun executeDirectAudioExtractPipeline(
        context: Context,
        isPrivate: Boolean,
        url: String,
        workDir: File,
        outputFile: File,
        outExt: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        coverFile: File?,
        titleMeta: String,
        artistMeta: String,
        clipStartSec: Long?,
        clipEndSec: Long?,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ) {
        val localInput = File(workDir, "direct_media_source.bin")
        if (!(localInput.isFile && localInput.length() > 0L)) {
            val firstTry = runCatching {
                downloadDirectToFile(
                    url = url,
                    outFile = localInput,
                    referer = referer,
                    userAgent = userAgent,
                    headers = headers,
                    isCancelledOrPaused = isCancelledOrPaused,
                    onProgress = onProgress,
                )
            }
            if (firstTry.isFailure) {
                val err = firstTry.exceptionOrNull()
                if (err is CancellationException) throw err
                val pageSrc = referer.orEmpty()
                val msg = err?.message.orEmpty()
                if ((msg.contains("403") || msg.contains("410")) && pageSrc.startsWith("http", true)) {
                    val fresh = UhMediaExtractorEngine.extractMediaInfo(
                        context = context,
                        pageUrl = pageSrc,
                        fallbackTitle = titleMeta,
                        fallbackArtwork = "",
                        fallbackDurationSec = 0L,
                        isPrivate = isPrivate,
                        headers = headers,
                        forceRefresh = true,
                    ).getOrNull()
                    val bestAudio = fresh?.audioTracks?.maxByOrNull { it.bitrateBps }
                    val fbUrl = bestAudio?.directUrl.orEmpty()
                    if (fbUrl.startsWith("http", true)) {
                        downloadDirectToFile(
                            url = fbUrl,
                            outFile = localInput,
                            referer = pageSrc,
                            userAgent = null,
                            headers = bestAudio?.httpHeaders.orEmpty(),
                            isCancelledOrPaused = isCancelledOrPaused,
                            onProgress = onProgress,
                        )
                    } else {
                        throw (err ?: IOException("Direct media fetch failed"))
                    }
                } else {
                    throw (err ?: IOException("Direct media fetch failed"))
                }
            }
        }
        UhMediaMuxHelper.applyCoverAndMetadataToAudio(
            inputAudio = localInput,
            coverFile = coverFile,
            title = titleMeta,
            artist = artistMeta,
            outputFile = outputFile,
            targetExt = outExt,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        )
    }

    private suspend fun executeDirectVideoPipeline(
        context: Context,
        isPrivate: Boolean,
        url: String,
        pairedAudioUrl: String,
        selectedAudioTracks: List<UhExtractedAudioTrack>,
        isVideoOnly: Boolean,
        workDir: File,
        outputFile: File,
        outExt: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        subtitleFiles: List<LocalSubtitleArtifact>,
        coverFile: File?,
        titleMeta: String,
        artistMeta: String,
        chapters: List<UhChapterItem>,
        embedChapters: Boolean,
        clipStartSec: Long?,
        clipEndSec: Long?,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): MuxResult {
        val localVideo = File(workDir, "direct_video_source.bin")
        downloadDirectToFile(
            url = url,
            outFile = localVideo,
            referer = referer,
            userAgent = userAgent,
            headers = headers,
            isCancelledOrPaused = isCancelledOrPaused,
            onProgress = onProgress,
        )

        val audioArtifacts = ArrayList<Pair<File, String>>()
        val targets = if (selectedAudioTracks.isNotEmpty()) {
            selectedAudioTracks.mapIndexedNotNull { idx, tr ->
                val aUrl = tr.directUrl.takeIf { it.startsWith("http", true) } ?: return@mapIndexedNotNull null
                val cleanLabel = tr.label.substringBefore(" (").substringBefore(" •").trim()
                val tag = if (tr.langCode.isNotBlank()) "${tr.langCode}|$cleanLabel" else cleanLabel
                Triple(aUrl, tr.httpHeaders.ifEmpty { headers }, "direct_audio_$idx.bin" to tag)
            }
        } else if (isVideoOnly && pairedAudioUrl.startsWith("http", true)) {
            listOf(Triple(pairedAudioUrl, headers, "direct_audio_0.bin" to "Original Audio"))
        } else {
            emptyList()
        }

        targets.forEach { (aUrl, aHdrs, nameAndTag) ->
            val outAudio = File(workDir, nameAndTag.first)
            val ok = runCatching {
                downloadDirectToFile(
                    url = aUrl,
                    outFile = outAudio,
                    referer = referer,
                    userAgent = userAgent,
                    headers = aHdrs,
                    isCancelledOrPaused = isCancelledOrPaused,
                    onProgress = { _, _, _ -> },
                )
            }.onFailure { if (it is CancellationException) throw it }.isSuccess
            if (ok && outAudio.isFile && outAudio.length() > 0L) {
                audioArtifacts.add(outAudio to nameAndTag.second)
            }
        }

        val needsMux = audioArtifacts.isNotEmpty() ||
            subtitleFiles.isNotEmpty() ||
            coverFile != null ||
            titleMeta.isNotBlank() ||
            artistMeta.isNotBlank() ||
            (embedChapters && chapters.isNotEmpty()) ||
            clipStartSec != null ||
            clipEndSec != null

        if (!needsMux) {
            if (outputFile.exists()) outputFile.delete()
            if (!localVideo.renameTo(outputFile)) {
                localVideo.copyTo(outputFile, overwrite = true)
            }
            return MuxResult(outputFile, outExt, UhMediaSelectionHelpers.mimeForExt(outExt))
        }

        return UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
            videoFile = localVideo,
            audioFiles = audioArtifacts,
            subtitleFiles = subtitleFiles,
            coverFile = coverFile,
            title = titleMeta,
            artist = artistMeta,
            outputFile = outputFile,
            outputExt = outExt,
            primaryIsTs = false,
            chapters = chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        )
    }

    // --- Section: ResilientHttpAndCryptoHelpers ---

    private fun buildRequest(
        url: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        rangeHeader: String? = null,
        stripOrigin: Boolean = false,
        minimalHeadersOnly: Boolean = false,
    ): Request {
        val merged = UhMediaStreamDownloader.capturedHeadersFor(url) + headers
        val ua = merged.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: userAgent?.takeIf { it.isNotBlank() }
            ?: UhHttpClient.DEFAULT_USER_AGENT
        val builder = Request.Builder().url(url).get().header("User-Agent", ua)
        val ref = merged.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?: referer?.takeIf { it.isNotBlank() }
        if (!ref.isNullOrBlank()) builder.header("Referer", ref)
        if (!minimalHeadersOnly) {
            merged.forEach { (k, v) ->
                if (k.equals("User-Agent", true) || k.equals("Referer", true) || v.isBlank()) return@forEach
                if (stripOrigin && k.equals("Origin", true)) return@forEach
                builder.header(k, v)
            }
        }
        if (!rangeHeader.isNullOrBlank()) builder.header("Range", rangeHeader)
        return builder.build()
    }

    private fun fetchTextResilient(
        url: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
    ): Pair<String, String>? {
        UhMediaStreamDownloader.cachedManifestTextFor(url)?.let { return it }
        val modes = listOf(false to false, true to false, false to true)
        for ((stripOrigin, minimal) in modes) {
            runCatching {
                streamClient.newCall(buildRequest(url, referer, userAgent, headers, null, stripOrigin, minimal))
                    .execute().use { resp ->
                        if (resp.isSuccessful) {
                            val pair = resp.request.url.toString() to resp.body?.string().orEmpty()
                            UhMediaStreamDownloader.cacheManifestText(url, pair.first, pair.second)
                            return pair
                        }
                    }
            }
        }
        return null
    }

    private suspend fun fetchBytesResilient(
        url: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        rangeHeader: String?,
    ): ByteArray? {
        for (attempt in 0 until MAX_SEGMENT_RETRIES) {
            val stripOrigin = attempt == 1
            val minimal = attempt == 2
            val res = runCatching {
                streamClient.newCall(buildRequest(url, referer, userAgent, headers, rangeHeader, stripOrigin, minimal))
                    .execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.bytes() else null
                    }
            }.getOrNull()
            if (res != null && res.isNotEmpty()) return res
            if (attempt < MAX_SEGMENT_RETRIES - 1) delay(250L * (attempt + 1))
        }
        return null
    }

    private fun downloadDirectToFile(
        url: String,
        outFile: File,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ) {
        if (outFile.isFile && outFile.length() > 0L) return
        val partFile = File(outFile.parentFile, "${outFile.name}.part")
        val modes = listOf(false to false, true to false, false to true)
        var lastCode = 0
        for ((stripOrigin, minimal) in modes) {
            val existingLen = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
            val partMeta = if (existingLen > 0L) UhMediaProbeCacheAndCheckpoints.readPartMeta(partFile) else UhMediaProbeCacheAndCheckpoints.PartProgressMeta()
            val rangeHdr = if (existingLen > 0L) "bytes=$existingLen-" else null
            val req = buildRequest(url, referer, userAgent, headers, rangeHdr, stripOrigin, minimal)
            streamClient.newCall(req).execute().use { resp ->
                lastCode = resp.code
                if (resp.code == 416 && existingLen > 0L) {
                    val cr = resp.header("Content-Range").orEmpty()
                    val crTotal = cr.substringAfter('/', "").toLongOrNull() ?: 0L
                    if (crTotal in 1L..existingLen || (partMeta.totalBytes in 1L..existingLen)) {
                        if (!partFile.renameTo(outFile)) {
                            partFile.copyTo(outFile, overwrite = true)
                            UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                        } else {
                            File(partFile.parentFile, "${partFile.name}.partmeta").delete()
                        }
                        onProgress(outFile.length(), outFile.length(), 3)
                        return
                    }
                    UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                    return@use
                }
                if (!resp.isSuccessful) return@use
                val body = resp.body ?: throw IOException("Empty media body")
                val isAppend = resp.code == 206 && existingLen > 0L
                val remainingLen = body.contentLength().coerceAtLeast(0L)
                val crTotal = resp.header("Content-Range").orEmpty().substringAfter('/', "").toLongOrNull() ?: 0L
                val totalLen = when {
                    isAppend && crTotal > 0L -> crTotal
                    isAppend && remainingLen > 0L -> existingLen + remainingLen
                    partMeta.totalBytes > 0L && isAppend -> partMeta.totalBytes
                    else -> remainingLen
                }
                if (!isAppend && existingLen > 0L) {
                    UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                }
                UhMediaProbeCacheAndCheckpoints.writePartMeta(
                    partFile,
                    UhMediaProbeCacheAndCheckpoints.PartProgressMeta(
                        totalBytes = totalLen,
                        etag = resp.header("ETag").orEmpty(),
                        lastModified = resp.header("Last-Modified").orEmpty(),
                    ),
                )
                var copied = if (isAppend) existingLen else 0L
                var tick = 0
                if (isAppend) onProgress(copied, totalLen, 1)
                body.byteStream().use { input ->
                    FileOutputStream(partFile, isAppend).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                            val n = input.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                            copied += n
                            tick++
                            if (tick % 12 == 0) onProgress(copied, totalLen, tick / 12)
                        }
                        output.flush()
                    }
                }
                if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                if (!partFile.renameTo(outFile)) {
                    partFile.copyTo(outFile, overwrite = true)
                    UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                } else {
                    File(partFile.parentFile, "${partFile.name}.partmeta").delete()
                }
                onProgress(copied, totalLen, 3)
                return
            }
        }
        throw IOException("Direct media fetch failed with HTTP $lastCode")
    }

    private fun decryptHlsSegmentIfNeeded(data: ByteArray, keySpec: HlsKeySpec?, sequence: Long): ByteArray {
        val key = keySpec?.keyBytes ?: return data
        if (keySpec.method != "AES-128" || key.size != 16) return data
        val iv = keySpec.explicitIv ?: ByteBuffer.allocate(16).putLong(0L).putLong(sequence).array()
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun hexTo16Bytes(hex: String): ByteArray {
        val clean = hex.trim().padStart(32, '0').takeLast(32)
        val out = ByteArray(16)
        for (i in 0 until 16) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun parseHlsByteRangeHeader(spec: String, defaultOffset: Long): Pair<String?, Long> {
        val parts = spec.split('@')
        val len = parts.getOrNull(0)?.toLongOrNull() ?: return null to defaultOffset
        val offset = parts.getOrNull(1)?.toLongOrNull() ?: defaultOffset
        if (len <= 0L || offset < 0L) return null to defaultOffset
        val end = offset + len - 1L
        return "bytes=$offset-$end" to (end + 1L)
    }

    private fun looksLikeMp4Box(file: File): Boolean {
        if (!file.exists() || file.length() < 8L) return false
        val header = ByteArray(12)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (read < 8) return false
        if (header[0] == 0x47.toByte()) return false
        val box = String(header, 4, 4, Charsets.US_ASCII)
        return box == "ftyp" || box == "styp" || box == "moof" || box == "moov" || box == "sidx"
    }

    private fun isDrmMpd(xml: String): Boolean =
        xml.contains("<ContentProtection", ignoreCase = true) &&
            (xml.contains("cenc", true) || xml.contains("edef8ba9", true) || xml.contains("widevine", true))

    private fun xmlAttr(attrs: String, name: String): String? =
        Regex("""\b$name="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)

    private fun extractFirstTagText(xml: String, tag: String): String? =
        Regex("""<$tag\b[^>]*>([^<]+)</$tag>""", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.getOrNull(1)?.trim()

    private fun unescapeXml(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private fun substituteDashVars(
        template: String,
        repId: String,
        bandwidth: Long,
        number: Long,
        time: Long,
    ): String {
        var out = template
            .replace("\$RepresentationID\$", repId)
            .replace("\$Bandwidth\$", bandwidth.toString())
        out = Regex("\\\$Number(%0(\\d+)d)?\\\$").replace(out) { m ->
            val width = m.groupValues.getOrNull(2)?.toIntOrNull()
            if (width != null && width > 0) String.format(Locale.US, "%0${width}d", number) else number.toString()
        }
        out = Regex("\\\$Time(%0(\\d+)d)?\\\$").replace(out) { m ->
            val width = m.groupValues.getOrNull(2)?.toIntOrNull()
            if (width != null && width > 0) String.format(Locale.US, "%0${width}d", time) else time.toString()
        }
        return out.replace("$$", "$")
    }

    private fun parseIsoDurationSec(iso: String?): Double {
        if (iso.isNullOrBlank()) return 0.0
        val m = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""", RegexOption.IGNORE_CASE)
            .find(iso) ?: return 0.0
        val h = m.groupValues.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val min = m.groupValues.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        val s = m.groupValues.getOrNull(3)?.toDoubleOrNull() ?: 0.0
        return h * 3600.0 + min * 60.0 + s
    }

    private fun resolveRelativeUrl(baseUrl: String, rel: String): String? =
        runCatching { URI(baseUrl).resolve(rel.trim()).toString() }.getOrNull()
}
