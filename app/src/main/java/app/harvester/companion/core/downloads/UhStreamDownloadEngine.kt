package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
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
 * Supports true segment-range clip trimming for HLS/DASH, encrypted AES-128 HLS,
 * multi-language MKV muxing, and resumable direct transfers with captured browser headers.
 */
internal object UhStreamDownloadEngine {

    private const val MAX_SEGMENT_RETRIES = 3
    private const val CLIP_PADDING_SEC = 2.0

    internal val streamClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    internal data class LocalTrackArtifact(
        val file: File,
        val isMpegTs: Boolean,
        val startOffsetSec: Double = 0.0,
    )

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
        val isPrivate = initialState.private
        val isOpusAudio = initialState.contentType.equals("audio/x-uh-extract-opus", ignoreCase = true) ||
            initialState.fileName.orEmpty().endsWith(".opus", ignoreCase = true)
        val isAudioOnly = initialState.contentType.equals("audio/x-uh-extract-m4a", ignoreCase = true) ||
            isOpusAudio || meta?.kind == "audio_extract" || meta?.kind == "audio"
        val hasAnySubs = !isAudioOnly && meta?.subtitleTracks.orEmpty().isNotEmpty()
        val isMultiAudioMkv = !isAudioOnly && (
            initialState.contentType.equals("video/x-matroska", ignoreCase = true) ||
                initialState.fileName.orEmpty().endsWith(".mkv", ignoreCase = true) ||
                (meta?.allAudioUrls?.size ?: 0) > 1 ||
                (meta?.allAudioDashRepIds?.size ?: 0) > 1 ||
                (meta?.selectedAudioTracks?.size ?: 0) > 1 ||
                hasAnySubs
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
        val workDir = UhMediaProbeCacheAndCheckpoints.checkpointWorkDir(context, initialState.id, isPrivate)
        val remuxDoneMarker = File(workDir, ".remux_done")

        var latestState = initialState.copy(contentType = outMime, status = DownloadState.Status.DOWNLOADING, response = null)
        val capturedHdrs = if (isPrivate) meta?.headers.orEmpty() else (UhMediaStreamDownloader.capturedHeadersFor(initialState.url) + meta?.headers.orEmpty())
        val referer = initialState.referrerUrl?.takeIf { it.isNotBlank() } ?: meta?.referer
        val userAgent = initialState.userAgent

        val progressUpdate: (Long, Long, Int) -> Unit = { copied, knownTotal, tick ->
            val safeTotal = knownTotal.takeIf { it > 0L && it >= copied }
            latestState = latestState.copy(currentBytesCopied = copied, contentLength = safeTotal, status = DownloadState.Status.DOWNLOADING)
            onStateUpdate(latestState)
            if (tick % 3 == 0) onPostNotification(latestState, false)
        }

        val clipStartSec = meta?.clipStartSec
        val clipEndSec = meta?.clipEndSec
        val subtitleFiles = if (!isAudioOnly && meta != null && meta.subtitleTracks.isNotEmpty()) {
            UhMediaMuxHelper.downloadSubtitleFiles(
                workDir = workDir,
                tracks = meta.subtitleTracks,
                defaultHeaders = capturedHdrs,
                client = streamClient,
                isCancelledOrPaused = isCancelledOrPaused,
                clipStartSec = clipStartSec,
                clipEndSec = clipEndSec,
            )
        } else emptyList()

        // Force MKV whenever resolved subtitle tracks exist so all SRT subtitles embed cleanly.
        if (!isAudioOnly && subtitleFiles.isNotEmpty() && outExt != "mkv") {
            outExt = "mkv"
            outMime = "video/x-matroska"
        }

        val coverFile = if (embedMeta && meta != null && meta.thumbnailUrl.isNotBlank()) {
            UhMediaMuxHelper.downloadCoverArtwork(workDir, meta.thumbnailUrl, capturedHdrs, streamClient)
        } else null
        val titleMeta = if (embedMeta) meta?.title.orEmpty() else ""
        val artistMeta = if (embedMeta) meta?.uploader.orEmpty() else ""
        val chaptersMeta = meta?.chapters.orEmpty()
        val embedChaptersMeta = meta?.embedChapters ?: true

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
            val muxRes = when {
                isHls -> executeHlsLocalPipeline(
                    url = initialState.url, meta = meta, isAudioOnly = isAudioOnly, isPrivate = isPrivate,
                    workDir = workDir, outputFile = plannedOutFile, outExt = outExt,
                    referer = referer, userAgent = userAgent, headers = capturedHdrs, workerThreads = workerThreads,
                    subtitleFiles = subtitleFiles, coverFile = coverFile, titleMeta = titleMeta, artistMeta = artistMeta,
                    chapters = chaptersMeta, embedChapters = embedChaptersMeta, clipStartSec = clipStartSec, clipEndSec = clipEndSec,
                    isCancelledOrPaused = isCancelledOrPaused, onProgress = progressUpdate,
                )
                isDash -> UhStreamDashAndDirectPipelines.executeDashLocalPipeline(
                    manifestUrl = initialState.url, meta = meta, isAudioOnly = isAudioOnly, isPrivate = isPrivate,
                    workDir = workDir, outputFile = plannedOutFile, outExt = outExt,
                    referer = referer, userAgent = userAgent, headers = capturedHdrs, workerThreads = workerThreads,
                    subtitleFiles = subtitleFiles, coverFile = coverFile, titleMeta = titleMeta, artistMeta = artistMeta,
                    chapters = chaptersMeta, embedChapters = embedChaptersMeta, clipStartSec = clipStartSec, clipEndSec = clipEndSec,
                    isCancelledOrPaused = isCancelledOrPaused, onProgress = progressUpdate,
                )
                isAudioOnly -> {
                    UhStreamDashAndDirectPipelines.executeDirectAudioExtractPipeline(
                        context = context, isPrivate = isPrivate, url = initialState.url, workDir = workDir,
                        outputFile = plannedOutFile, outExt = outExt, referer = referer, userAgent = userAgent,
                        headers = capturedHdrs, coverFile = coverFile, titleMeta = titleMeta, artistMeta = artistMeta,
                        clipStartSec = clipStartSec, clipEndSec = clipEndSec,
                        isCancelledOrPaused = isCancelledOrPaused, onProgress = progressUpdate,
                    )
                    MuxResult(plannedOutFile, outExt, outMime)
                }
                else -> UhStreamDashAndDirectPipelines.executeDirectVideoPipeline(
                    url = initialState.url, meta = meta, workDir = workDir,
                    outputFile = plannedOutFile, outExt = outExt, referer = referer, userAgent = userAgent,
                    headers = capturedHdrs, subtitleFiles = subtitleFiles, coverFile = coverFile,
                    titleMeta = titleMeta, artistMeta = artistMeta, chapters = chaptersMeta, embedChapters = embedChaptersMeta,
                    clipStartSec = clipStartSec, clipEndSec = clipEndSec,
                    isCancelledOrPaused = isCancelledOrPaused, onProgress = progressUpdate,
                )
            }
            if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled stream download")
            resolvedOutFile = muxRes.outputFile
            outExt = muxRes.actualExt
            outMime = muxRes.actualMime
            if (!resolvedOutFile.exists() || resolvedOutFile.length() <= 0L) throw IOException("Output media file was empty")
            remuxDoneMarker.writeText(resolvedOutFile.absolutePath)
        }

        if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled stream download")
        val finalSize = resolvedOutFile.length()
        val finalState = latestState.copy(
            fileName = replaceExtension(initialState.fileName, outExt),
            currentBytesCopied = finalSize,
            contentLength = finalSize,
            contentType = outMime,
        )
        uhWriter.useFileStream(
            download = finalState,
            append = false,
            shouldUseScopedStorage = shouldUseScopedStorage,
            onUpdateState = { updated -> latestState = updated; onStateUpdate(updated) },
        ) { outStream: OutputStream ->
            resolvedOutFile.inputStream().use { it.copyTo(outStream, bufferSize = 64 * 1024) }
            outStream.flush()
        }
        onCompleted(finalState, finalSize)
        UhMediaProbeCacheAndCheckpoints.clearCheckpoint(context, initialState.id)
    }

    // --- Section: HlsSegmentRangePipeline ---

    private suspend fun executeHlsLocalPipeline(
        url: String,
        meta: UhStreamTaskMeta?,
        isAudioOnly: Boolean,
        isPrivate: Boolean,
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
        val (resolvedPrimaryUrl, resolvedPrimaryBody, discoveredAudio) = resolveHlsMediaPlaylist(
            url, referer, userAgent, headers, isPrivate, preferAudioOnly = isAudioOnly,
        ) ?: throw IOException("Could not load HLS playlist")

        val effectiveAudioUrl = meta?.pairedAudioUrl.orEmpty().ifBlank { discoveredAudio }
        if (isAudioOnly) {
            val targetUrl = if (effectiveAudioUrl.isNotBlank() && effectiveAudioUrl != resolvedPrimaryUrl) effectiveAudioUrl else resolvedPrimaryUrl
            val audioPlaylist = if (targetUrl == resolvedPrimaryUrl) {
                resolvedPrimaryUrl to resolvedPrimaryBody
            } else {
                val res = resolveHlsMediaPlaylist(targetUrl, referer, userAgent, headers, isPrivate, preferAudioOnly = true)
                if (res != null) res.first to res.second else resolvedPrimaryUrl to resolvedPrimaryBody
            }
            val localAudio = downloadHlsPlaylistToFile(
                audioPlaylist.first, audioPlaylist.second, "hls_audio", workDir, referer, userAgent, headers,
                workerThreads, clipStartSec, clipEndSec, isCancelledOrPaused, onProgress,
            )
            val adjStart = clipStartSec?.let { (it.toDouble() - localAudio.startOffsetSec).coerceAtLeast(0.0).toLong() }
            val adjEnd = clipEndSec?.let { (it.toDouble() - localAudio.startOffsetSec).coerceAtLeast(1.0).toLong() }
            UhMediaMuxHelper.applyCoverAndMetadataToAudio(
                localAudio.file, coverFile, titleMeta, artistMeta, outputFile, outExt, adjStart, adjEnd,
            )
            return MuxResult(outputFile, outExt, UhMediaSelectionHelpers.mimeForExt(outExt))
        }

        val localVideo = downloadHlsPlaylistToFile(
            resolvedPrimaryUrl, resolvedPrimaryBody, "hls_video", workDir, referer, userAgent, headers,
            workerThreads, clipStartSec, clipEndSec, isCancelledOrPaused, onProgress,
        )

        val audioTargets: List<Pair<String, String>> = when {
            (meta?.selectedAudioTracks?.size ?: 0) > 1 -> meta?.selectedAudioTracks.orEmpty().mapNotNull { t ->
                t.directUrl.takeIf { it.isNotBlank() }?.let { it to "${t.langCode}|${UhMediaSelectionHelpers.displayLanguageLabelForVideo(t)}" }
            }
            (meta?.allAudioUrls?.size ?: 0) > 1 -> meta?.allAudioUrls.orEmpty()
            effectiveAudioUrl.isNotBlank() && effectiveAudioUrl != resolvedPrimaryUrl -> listOf(effectiveAudioUrl to "")
            else -> emptyList()
        }
        val audioArtifacts = ArrayList<Pair<File, String>>()
        audioTargets.forEachIndexed { idx, (aUrl, tag) ->
            if (aUrl.isBlank() || aUrl == resolvedPrimaryUrl) return@forEachIndexed
            val audioRes = runCatching {
                resolveHlsMediaPlaylist(aUrl, referer, userAgent, headers, isPrivate, preferAudioOnly = true)
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return@forEachIndexed
            val artifact = runCatching {
                downloadHlsPlaylistToFile(
                    audioRes.first, audioRes.second, "hls_audio_$idx", workDir, referer, userAgent, headers,
                    workerThreads, clipStartSec, clipEndSec, isCancelledOrPaused, { _, _, _ -> },
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (artifact != null) audioArtifacts.add(artifact.file to tag)
        }

        val adjStart = clipStartSec?.let { (it.toDouble() - localVideo.startOffsetSec).coerceAtLeast(0.0).toLong() }
        val adjEnd = clipEndSec?.let { (it.toDouble() - localVideo.startOffsetSec).coerceAtLeast(1.0).toLong() }
        return UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
            videoFile = localVideo.file, audioFiles = audioArtifacts, subtitleFiles = subtitleFiles,
            coverFile = coverFile, title = titleMeta, artist = artistMeta, outputFile = outputFile, outputExt = outExt,
            primaryIsTs = localVideo.isMpegTs, chapters = chapters, embedChapters = embedChapters,
            clipStartSec = clipStartSec, clipEndSec = clipEndSec, mediaSeekStartSec = adjStart, mediaSeekEndSec = adjEnd,
        )
    }

    private fun resolveHlsMediaPlaylist(
        url: String,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        isPrivate: Boolean,
        preferAudioOnly: Boolean,
        depth: Int = 0,
    ): Triple<String, String, String>? {
        if (depth > 3) return null
        val (finalUrl, body) = fetchTextResilient(url, referer, userAgent, headers, isPrivate) ?: return null
        if (!body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return Triple(finalUrl, body, "")
        val variants = UhStreamManifestParser.parseHlsMasterPlaylistText(finalUrl, body, referer.orEmpty(), headers)
        if (preferAudioOnly) {
            variants.firstOrNull { it.isAudioTrack }?.let { audioTrack ->
                return resolveHlsMediaPlaylist(audioTrack.url, referer, userAgent, headers, isPrivate, true, depth + 1)
            }
        }
        val bestVideo = variants.firstOrNull { it.kind == "hls" } ?: return null
        val sub = resolveHlsMediaPlaylist(bestVideo.url, referer, userAgent, headers, isPrivate, false, depth + 1) ?: return null
        return Triple(sub.first, sub.second, sub.third.ifBlank { bestVideo.pairedAudioUrl })
    }

    private suspend fun downloadHlsPlaylistToFile(
        playlistUrl: String,
        playlistText: String,
        prefix: String,
        workDir: File,
        referer: String?,
        userAgent: String?,
        headers: Map<String, String>,
        workerThreads: Int,
        clipStartSec: Long?,
        clipEndSec: Long?,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): LocalTrackArtifact {
        val parsed = UhStreamManifestParser.parseHlsMediaPlaylist(playlistUrl, playlistText, referer, headers, streamClient, fetchKeys = true)
        if (parsed.segments.isEmpty()) throw IOException("HLS playlist contained no downloadable segments")

        val keptJobs = filterSegmentsByClipWindow(parsed.segments, clipStartSec, clipEndSec) { it.startSec to it.endSec }
        val clipOffsetSec = keptJobs.first().startSec
        val clipKey = if (clipStartSec != null || clipEndSec != null) "_${clipStartSec ?: 0}_${clipEndSec ?: "end"}" else ""

        val segDir = File(workDir, "${prefix}${clipKey}_segs").apply { mkdirs() }
        val initFile = File(segDir, "init_map.bin")
        val initBytes: ByteArray? = parsed.mapUrl?.let { mUrl ->
            if (initFile.isFile && initFile.length() > 0L) initFile.readBytes()
            else (fetchBytesResilient(mUrl, referer, userAgent, headers, parsed.mapByteRange)
                ?: throw IOException("Could not download HLS init map")).also { initFile.writeBytes(it) }
        }

        var preBytes = initBytes?.size?.toLong() ?: 0L
        var preCount = 0
        keptJobs.forEach { job ->
            val f = File(segDir, String.format(Locale.US, "s_%06d.bin", job.index))
            if (f.isFile && f.length() > 0L) { preBytes += f.length(); preCount++ }
        }
        val copiedBytes = AtomicLong(preBytes)
        val doneCount = AtomicInteger(preCount)
        if (preCount > 0) onProgress(preBytes, 0L, preCount)
        val sem = Semaphore(workerThreads.coerceIn(1, 8))

        coroutineScope {
            keptJobs.map { job ->
                async(Dispatchers.IO) {
                    val outSeg = File(segDir, String.format(Locale.US, "s_%06d.bin", job.index))
                    if (outSeg.isFile && outSeg.length() > 0L) return@async
                    sem.withPermit {
                        if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                        val rawBytes = fetchBytesResilient(job.url, referer, userAgent, headers, job.byteRange)
                            ?: throw IOException("Failed to fetch HLS segment #${job.index}")
                        val plainBytes = decryptHlsSegmentIfNeeded(rawBytes, job.keySpec, job.sequence)
                        writeAtomically(outSeg, plainBytes)
                        onProgress(copiedBytes.addAndGet(plainBytes.size.toLong()), 0L, doneCount.incrementAndGet())
                    }
                }
            }.awaitAll()
        }

        val firstSegFile = File(segDir, String.format(Locale.US, "s_%06d.bin", keptJobs.first().index))
        val looksLikeFmp4 = initBytes != null ||
            keptJobs.first().url.contains(".m4s", true) ||
            keptJobs.first().url.contains(".mp4", true) ||
            looksLikeMp4Box(firstSegFile)
        val combinedFile = File(workDir, if (looksLikeFmp4) "${prefix}${clipKey}_combined.mp4" else "${prefix}${clipKey}_combined.ts")
        FileOutputStream(combinedFile).use { out ->
            if (initBytes != null) out.write(initBytes)
            for (job in keptJobs) {
                File(segDir, String.format(Locale.US, "s_%06d.bin", job.index)).inputStream().use { it.copyTo(out, 64 * 1024) }
            }
            out.flush()
        }
        return LocalTrackArtifact(file = combinedFile, isMpegTs = !looksLikeFmp4, startOffsetSec = clipOffsetSec)
    }

    // --- Section: SegmentWindowHttpAndCryptoHelpers ---

    internal inline fun <T> filterSegmentsByClipWindow(
        allSegments: List<T>,
        clipStartSec: Long?,
        clipEndSec: Long?,
        bounds: (T) -> Pair<Double, Double>,
    ): List<T> {
        if (allSegments.isEmpty() || (clipStartSec == null && clipEndSec == null)) return allSegments
        val maxEnd = bounds(allSegments.last()).second
        if (maxEnd <= 0.0) return allSegments
        val winStart = ((clipStartSec ?: 0L).toDouble() - CLIP_PADDING_SEC).coerceAtLeast(0.0)
        val winEnd = clipEndSec?.let { it.toDouble() + CLIP_PADDING_SEC } ?: Double.MAX_VALUE
        val sliced = allSegments.filter { seg ->
            val (sStart, sEnd) = bounds(seg)
            sEnd > winStart && sStart < winEnd
        }
        return sliced.ifEmpty { allSegments }
    }

    internal fun writeAtomically(dest: File, bytes: ByteArray) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.${System.nanoTime()}.part")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(dest)) dest.writeBytes(bytes)
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun replaceExtension(rawName: String?, targetExt: String): String {
        val base = rawName?.trim().orEmpty().ifBlank { "media_download" }
        val cleanExt = targetExt.trim().lowercase(Locale.ROOT).trimStart('.').ifBlank { "mp4" }
        val dotIdx = base.lastIndexOf('.')
        return if (dotIdx > 0) "${base.substring(0, dotIdx)}.$cleanExt" else "$base.$cleanExt"
    }

    internal fun buildRequest(url: String, referer: String?, userAgent: String?, headers: Map<String, String>, rangeHeader: String? = null, stripOrigin: Boolean = false, minimal: Boolean = false): Request {
        val merged = UhMediaStreamDownloader.capturedHeadersFor(url) + headers
        val ua = merged.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: userAgent?.takeIf { it.isNotBlank() } ?: UhHttpClient.DEFAULT_USER_AGENT
        val builder = Request.Builder().url(url).get().header("User-Agent", ua)
        val ref = merged.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: referer?.takeIf { it.isNotBlank() }
        if (!ref.isNullOrBlank()) builder.header("Referer", ref)
        if (!minimal) {
            merged.forEach { (k, v) ->
                if (k.equals("User-Agent", true) || k.equals("Referer", true) || v.isBlank()) return@forEach
                if (stripOrigin && k.equals("Origin", true)) return@forEach
                builder.header(k, v)
            }
        }
        if (!rangeHeader.isNullOrBlank()) builder.header("Range", rangeHeader)
        return builder.build()
    }

    internal fun fetchTextResilient(url: String, referer: String?, userAgent: String?, headers: Map<String, String>, isPrivate: Boolean): Pair<String, String>? {
        if (!isPrivate) UhMediaStreamDownloader.cachedManifestTextFor(url)?.let { return it }
        for ((stripOrigin, minimal) in listOf(false to false, true to false, false to true)) {
            runCatching {
                streamClient.newCall(buildRequest(url, referer, userAgent, headers, null, stripOrigin, minimal)).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val pair = resp.request.url.toString() to resp.body?.string().orEmpty()
                        if (!isPrivate) UhMediaStreamDownloader.cacheManifestText(url, pair.first, pair.second)
                        return pair
                    }
                }
            }
        }
        return null
    }

    internal suspend fun fetchBytesResilient(url: String, referer: String?, userAgent: String?, headers: Map<String, String>, rangeHeader: String?): ByteArray? {
        for (attempt in 0 until MAX_SEGMENT_RETRIES) {
            val res = runCatching {
                streamClient.newCall(buildRequest(url, referer, userAgent, headers, rangeHeader, attempt == 1, attempt == 2))
                    .execute().use { if (it.isSuccessful) it.body?.bytes() else null }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (res != null && res.isNotEmpty()) return res
            if (attempt < MAX_SEGMENT_RETRIES - 1) delay(250L * (attempt + 1))
        }
        return null
    }

    private fun decryptHlsSegmentIfNeeded(data: ByteArray, keySpec: HlsKeySpec?, sequence: Long): ByteArray {
        val key = keySpec?.keyBytes ?: return data
        if (keySpec.method != "AES-128" || key.size != 16) return data
        val iv = keySpec.explicitIv ?: ByteBuffer.allocate(16).putLong(0L).putLong(sequence).array()
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }.doFinal(data)
    }

    private fun looksLikeMp4Box(file: File): Boolean {
        if (!file.exists() || file.length() < 8L) return false
        val header = ByteArray(12)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (read < 8 || header[0] == 0x47.toByte()) return false
        return String(header, 4, 4, Charsets.US_ASCII) in setOf("ftyp", "styp", "moof", "moov", "sidx")
    }
}
