package app.harvester.companion.core.downloads

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// --- Section: DashAndDirectStreamPipelines ---

internal object UhStreamDashAndDirectPipelines {

    suspend fun executeDashLocalPipeline(
        manifestUrl: String,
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
        val (finalMpdUrl, mpdXml) = UhStreamDownloadEngine.fetchTextResilient(manifestUrl, referer, userAgent, headers, isPrivate)
            ?: throw IOException("Could not load DASH manifest")
        if (UhStreamManifestParser.isDrmMpd(mpdXml)) throw IOException("DRM-protected DASH streams cannot be downloaded")

        val tracks = UhStreamManifestParser.parseDashTracksForDownload(finalMpdUrl, mpdXml)
        val audioTracks = tracks.filter { it.isAudio && (it.initUrl != null || it.segments.isNotEmpty()) }
        val videoTracks = tracks.filter { !it.isAudio && (it.initUrl != null || it.segments.isNotEmpty()) }
        val audioRepId = meta?.dashAudioRepId.orEmpty()
        val chosenAudio = audioTracks.firstOrNull { audioRepId.isNotBlank() && it.id == audioRepId } ?: audioTracks.maxByOrNull { it.bandwidth }

        if (isAudioOnly) {
            val target = chosenAudio ?: videoTracks.maxByOrNull { it.bandwidth } ?: throw IOException("No audio track found")
            val localAudio = downloadDashTrackToFile(
                target, File(workDir, "dash_audio.bin"), workDir, referer, userAgent, headers,
                workerThreads, clipStartSec, clipEndSec, isCancelledOrPaused, onProgress,
            )
            val adjStart = clipStartSec?.let { (it.toDouble() - localAudio.startOffsetSec).coerceAtLeast(0.0).toLong() }
            val adjEnd = clipEndSec?.let { (it.toDouble() - localAudio.startOffsetSec).coerceAtLeast(1.0).toLong() }
            UhMediaMuxHelper.applyCoverAndMetadataToAudio(localAudio.file, coverFile, titleMeta, artistMeta, outputFile, outExt, adjStart, adjEnd)
            return MuxResult(outputFile, outExt, UhMediaSelectionHelpers.mimeForExt(outExt))
        }

        val videoRepId = meta?.dashVideoRepId.orEmpty()
        val chosenVideo = videoTracks.firstOrNull { videoRepId.isNotBlank() && it.id == videoRepId }
            ?: videoTracks.maxWithOrNull(compareBy<DashTrackSpec> { it.height }.thenBy { it.bandwidth })
            ?: throw IOException("No video track found")
        val localVideo = downloadDashTrackToFile(
            chosenVideo, File(workDir, "dash_video.bin"), workDir, referer, userAgent, headers,
            workerThreads, clipStartSec, clipEndSec, isCancelledOrPaused, onProgress,
        )

        val audioTargets: List<Pair<DashTrackSpec, String>> = when {
            (meta?.selectedAudioTracks?.size ?: 0) > 1 -> meta?.selectedAudioTracks.orEmpty().mapNotNull { t ->
                val repId = t.nativeVariant?.dashAudioRepId.orEmpty()
                audioTracks.firstOrNull { it.id == repId }?.let { it to "${t.langCode}|${UhMediaSelectionHelpers.displayLanguageLabelForVideo(t)}" }
            }
            (meta?.allAudioDashRepIds?.size ?: 0) > 1 -> meta?.allAudioDashRepIds.orEmpty().mapNotNull { (repId, tag) ->
                audioTracks.firstOrNull { it.id == repId }?.let { it to tag }
            }
            else -> chosenAudio?.let { listOf(it to "") }.orEmpty()
        }
        val audioArtifacts = ArrayList<Pair<File, String>>()
        audioTargets.forEachIndexed { idx, (spec, tag) ->
            val af = runCatching {
                downloadDashTrackToFile(
                    spec, File(workDir, "dash_audio_$idx.bin"), workDir, referer, userAgent, headers,
                    workerThreads, clipStartSec, clipEndSec, isCancelledOrPaused, { _, _, _ -> },
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (af != null) audioArtifacts.add(af.file to tag)
        }

        val adjStart = clipStartSec?.let { (it.toDouble() - localVideo.startOffsetSec).coerceAtLeast(0.0).toLong() }
        val adjEnd = clipEndSec?.let { (it.toDouble() - localVideo.startOffsetSec).coerceAtLeast(1.0).toLong() }
        return UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
            videoFile = localVideo.file, audioFiles = audioArtifacts, subtitleFiles = subtitleFiles,
            coverFile = coverFile, title = titleMeta, artist = artistMeta, outputFile = outputFile, outputExt = outExt,
            primaryIsTs = false, chapters = chapters, embedChapters = embedChapters,
            clipStartSec = clipStartSec, clipEndSec = clipEndSec, mediaSeekStartSec = adjStart, mediaSeekEndSec = adjEnd,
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
        clipStartSec: Long?,
        clipEndSec: Long?,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): UhStreamDownloadEngine.LocalTrackArtifact {
        if (track.initUrl == null && track.segments.size == 1) {
            downloadDirectToFile(track.segments.first().url, outFile, referer, userAgent, headers, isCancelledOrPaused, onProgress)
            return UhStreamDownloadEngine.LocalTrackArtifact(outFile, isMpegTs = false, startOffsetSec = 0.0)
        }
        val keptSegs = UhStreamDownloadEngine.filterSegmentsByClipWindow(track.segments, clipStartSec, clipEndSec) { it.startSec to it.endSec }
        val clipOffsetSec = keptSegs.first().startSec
        val clipKey = if (clipStartSec != null || clipEndSec != null) "_${clipStartSec ?: 0}_${clipEndSec ?: "end"}" else ""
        val targetOut = if (clipKey.isEmpty()) outFile else File(outFile.parentFile, "${outFile.nameWithoutExtension}$clipKey.${outFile.extension}")
        val segDir = File(workDir, "dash_segs_${track.id.replace(Regex("[^a-zA-Z0-9]"), "_")}$clipKey").apply { mkdirs() }
        val initFile = File(segDir, "init_map.bin")
        val initBytes = track.initUrl?.let { u ->
            if (initFile.isFile && initFile.length() > 0L) initFile.readBytes()
            else (UhStreamDownloadEngine.fetchBytesResilient(u, referer, userAgent, headers, track.initByteRange)
                ?: throw IOException("Could not download DASH init segment")).also { initFile.writeBytes(it) }
        }
        var preBytes = initBytes?.size?.toLong() ?: 0L
        var preCount = 0
        keptSegs.forEach { seg ->
            val f = File(segDir, String.format(Locale.US, "d_%06d.bin", seg.index))
            if (f.isFile && f.length() > 0L) { preBytes += f.length(); preCount++ }
        }
        val copiedBytes = AtomicLong(preBytes)
        val doneCount = AtomicInteger(preCount)
        if (preCount > 0) onProgress(preBytes, 0L, preCount)
        val sem = Semaphore(workerThreads.coerceIn(1, 8))

        coroutineScope {
            keptSegs.map { seg ->
                async(Dispatchers.IO) {
                    val outSeg = File(segDir, String.format(Locale.US, "d_%06d.bin", seg.index))
                    if (outSeg.isFile && outSeg.length() > 0L) return@async
                    sem.withPermit {
                        if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                        val bytes = UhStreamDownloadEngine.fetchBytesResilient(seg.url, referer, userAgent, headers, seg.byteRange)
                            ?: throw IOException("Failed to fetch DASH segment #${seg.index}")
                        UhStreamDownloadEngine.writeAtomically(outSeg, bytes)
                        onProgress(copiedBytes.addAndGet(bytes.size.toLong()), 0L, doneCount.incrementAndGet())
                    }
                }
            }.awaitAll()
        }

        FileOutputStream(targetOut).use { out ->
            if (initBytes != null) out.write(initBytes)
            for (seg in keptSegs) {
                File(segDir, String.format(Locale.US, "d_%06d.bin", seg.index)).inputStream().use { it.copyTo(out, 64 * 1024) }
            }
            out.flush()
        }
        return UhStreamDownloadEngine.LocalTrackArtifact(targetOut, isMpegTs = false, startOffsetSec = clipOffsetSec)
    }

    suspend fun executeDirectAudioExtractPipeline(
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
                downloadDirectToFile(url, localInput, referer, userAgent, headers, isCancelledOrPaused, onProgress)
            }
            if (firstTry.isFailure) {
                val err = firstTry.exceptionOrNull()
                if (err is CancellationException) throw err
                val pageSrc = referer.orEmpty()
                val msg = err?.message.orEmpty()
                if ((msg.contains("403") || msg.contains("410")) && pageSrc.startsWith("http", true)) {
                    val fresh = UhMediaExtractorEngine.extractMediaInfo(context, pageSrc, titleMeta, "", 0L, isPrivate, headers, forceRefresh = true).getOrNull()
                    val bestAudio = fresh?.audioTracks?.maxByOrNull { it.bitrateBps }
                    val fbUrl = bestAudio?.directUrl.orEmpty()
                    if (fbUrl.startsWith("http", true)) {
                        downloadDirectToFile(fbUrl, localInput, pageSrc, null, bestAudio?.httpHeaders.orEmpty(), isCancelledOrPaused, onProgress)
                    } else throw (err ?: IOException("Direct media fetch failed"))
                } else throw (err ?: IOException("Direct media fetch failed"))
            }
        }
        UhMediaMuxHelper.applyCoverAndMetadataToAudio(localInput, coverFile, titleMeta, artistMeta, outputFile, outExt, clipStartSec, clipEndSec)
    }

    suspend fun executeDirectVideoPipeline(
        url: String,
        meta: UhStreamTaskMeta?,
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
        downloadDirectToFile(url, localVideo, referer, userAgent, headers, isCancelledOrPaused, onProgress)

        val audioArtifacts = ArrayList<Pair<File, String>>()
        val targets = if (!meta?.selectedAudioTracks.isNullOrEmpty()) {
            meta!!.selectedAudioTracks.mapIndexedNotNull { idx, tr ->
                val aUrl = tr.directUrl.takeIf { it.startsWith("http", true) } ?: return@mapIndexedNotNull null
                val cleanLabel = UhMediaSelectionHelpers.displayLanguageLabelForVideo(tr)
                val tag = if (tr.langCode.isNotBlank()) "${tr.langCode}|$cleanLabel" else cleanLabel
                Triple(aUrl, tr.httpHeaders.ifEmpty { headers }, "direct_audio_$idx.bin" to tag)
            }
        } else if (meta?.isVideoOnly == true && meta.pairedAudioUrl.startsWith("http", true)) {
            listOf(Triple(meta.pairedAudioUrl, headers, "direct_audio_0.bin" to "Original Audio"))
        } else emptyList()

        targets.forEach { (aUrl, aHdrs, nameAndTag) ->
            val outAudio = File(workDir, nameAndTag.first)
            val ok = runCatching {
                downloadDirectToFile(aUrl, outAudio, referer, userAgent, aHdrs, isCancelledOrPaused) { _, _, _ -> }
            }.onFailure { if (it is CancellationException) throw it }.isSuccess
            if (ok && outAudio.isFile && outAudio.length() > 0L) audioArtifacts.add(outAudio to nameAndTag.second)
        }

        val needsMux = audioArtifacts.isNotEmpty() || subtitleFiles.isNotEmpty() || coverFile != null ||
            titleMeta.isNotBlank() || artistMeta.isNotBlank() || (embedChapters && chapters.isNotEmpty()) ||
            clipStartSec != null || clipEndSec != null
        if (!needsMux) {
            if (outputFile.exists()) outputFile.delete()
            if (!localVideo.renameTo(outputFile)) localVideo.copyTo(outputFile, overwrite = true)
            return MuxResult(outputFile, outExt, UhMediaSelectionHelpers.mimeForExt(outExt))
        }
        return UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
            videoFile = localVideo, audioFiles = audioArtifacts, subtitleFiles = subtitleFiles,
            coverFile = coverFile, title = titleMeta, artist = artistMeta, outputFile = outputFile, outputExt = outExt,
            primaryIsTs = false, chapters = chapters, embedChapters = embedChapters,
            clipStartSec = clipStartSec, clipEndSec = clipEndSec,
        )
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
        var lastCode = 0
        for ((stripOrigin, minimal) in listOf(false to false, true to false, false to true)) {
            val existingLen = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
            val partMeta = if (existingLen > 0L) UhMediaProbeCacheAndCheckpoints.readPartMeta(partFile) else UhMediaProbeCacheAndCheckpoints.PartProgressMeta()
            val req = UhStreamDownloadEngine.buildRequest(url, referer, userAgent, headers, if (existingLen > 0L) "bytes=$existingLen-" else null, stripOrigin, minimal)
            UhStreamDownloadEngine.streamClient.newCall(req).execute().use { resp ->
                lastCode = resp.code
                if (resp.code == 416 && existingLen > 0L) {
                    val crTotal = resp.header("Content-Range").orEmpty().substringAfter('/', "").toLongOrNull() ?: 0L
                    if (crTotal in 1L..existingLen || partMeta.totalBytes in 1L..existingLen) {
                        if (!partFile.renameTo(outFile)) { partFile.copyTo(outFile, overwrite = true); UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile) }
                        else File(partFile.parentFile, "${partFile.name}.partmeta").delete()
                        onProgress(outFile.length(), outFile.length(), 3); return
                    }
                    UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile); return@use
                }
                if (!resp.isSuccessful) return@use
                val body = resp.body ?: throw IOException("Empty media body")
                val isAppend = resp.code == 206 && existingLen > 0L
                val remLen = body.contentLength().coerceAtLeast(0L)
                val crTotal = resp.header("Content-Range").orEmpty().substringAfter('/', "").toLongOrNull() ?: 0L
                val totalLen = when { isAppend && crTotal > 0L -> crTotal; isAppend && remLen > 0L -> existingLen + remLen; partMeta.totalBytes > 0L && isAppend -> partMeta.totalBytes; else -> remLen }
                if (!isAppend && existingLen > 0L) UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                UhMediaProbeCacheAndCheckpoints.writePartMeta(partFile, UhMediaProbeCacheAndCheckpoints.PartProgressMeta(totalLen, resp.header("ETag").orEmpty(), resp.header("Last-Modified").orEmpty()))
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
                            output.write(buf, 0, n); copied += n; tick++
                            if (tick % 12 == 0) onProgress(copied, totalLen, tick / 12)
                        }
                        output.flush()
                    }
                }
                if (isCancelledOrPaused()) throw CancellationException("Cancelled")
                if (!partFile.renameTo(outFile)) { partFile.copyTo(outFile, overwrite = true); UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile) }
                else File(partFile.parentFile, "${partFile.name}.partmeta").delete()
                onProgress(copied, totalLen, 3); return
            }
        }
        throw IOException("Direct media fetch failed with HTTP $lastCode")
    }
}
