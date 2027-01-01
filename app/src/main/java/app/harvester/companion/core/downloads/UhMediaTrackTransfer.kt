package app.harvester.companion.core.downloads

import android.content.Context
import java.io.File
import java.io.OutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: MediaDownloadOrchestrator ---

/**
 * Coordinates extracted media downloads: resolves playlist items, deduplicates video audio languages
 * per container compatibility, fetches tracks via [UhMediaTrackHttpTransfer], shifts & embeds SRT
 * subtitles inside MKV via [UhMediaMuxHelper], and writes final bytes cleanly to storage.
 */
internal object UhMediaTrackTransfer {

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
        var meta = UhMediaExtractorEngine.getCachedTaskMeta(initialState.url)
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
            meta = resolvePlaylistItemMeta(appCtx, initialState, meta, prefs)
            val estTotal = meta.videoFormat.sizeBytes +
                (if (meta.videoFormat.isVideoOnly || meta.selectedAudioTracks.size > 1) meta.selectedAudioTracks.sumOf { it.sizeBytes } else 0L)
            val updatedBase = latestState.fileName.orEmpty().substringBeforeLast('.', latestState.fileName.orEmpty()).ifBlank { "media" }
            latestState = latestState.copy(
                fileName = "$updatedBase.${meta.outputExt}",
                contentType = meta.outputMime,
                contentLength = estTotal.takeIf { it > 0L },
            )
            onStateUpdate(latestState)
            onPostNotification(latestState, true)
        }

        val vFmt = meta.videoFormat
        val primaryFile: File
        val audioFiles = ArrayList<Pair<File, String>>()

        if (vFmt.isAudioOnly) {
            val track = meta.selectedAudioTracks.firstOrNull() ?: throw IllegalStateException("No audio track selected")
            val rawAudio = UhMediaTrackHttpTransfer.fetchTrackWithCheckpoint(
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
                UhMediaMuxHelper.downloadCoverArtwork(workDir, meta.thumbnailUrl, meta.headers, UhMediaExtractorEngine.downloadClient)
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
            primaryFile = UhMediaTrackHttpTransfer.fetchTrackWithCheckpoint(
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
                val af = UhMediaTrackHttpTransfer.fetchTrackWithCheckpoint(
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
                val cleanTitle = UhMediaSelectionHelpers.displayLanguageLabelForVideo(track)
                val tag = if (track.langCode.isNotBlank()) "${track.langCode}|$cleanTitle" else cleanTitle
                audioFiles.add(af to tag)
            }

            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            val subtitleFiles = if (meta.selectedSubtitleTracks.isNotEmpty()) {
                UhMediaMuxHelper.downloadSubtitleFiles(
                    workDir = workDir,
                    tracks = meta.selectedSubtitleTracks,
                    defaultHeaders = meta.headers,
                    client = UhMediaExtractorEngine.downloadClient,
                    isCancelledOrPaused = isCancelledOrPaused,
                    clipStartSec = meta.clipStartSec,
                    clipEndSec = meta.clipEndSec,
                )
            } else emptyList()
            val coverFile = if (meta.embedThumbnailAndMetadata && meta.thumbnailUrl.isNotBlank()) {
                UhMediaMuxHelper.downloadCoverArtwork(workDir, meta.thumbnailUrl, meta.headers, UhMediaExtractorEngine.downloadClient)
            } else null

            val resolvedMuxExt = if (subtitleFiles.isNotEmpty() || audioFiles.size > 1) "mkv" else meta.outputExt
            val needsMux = audioFiles.isNotEmpty() ||
                subtitleFiles.isNotEmpty() ||
                coverFile != null ||
                meta.embedThumbnailAndMetadata ||
                (meta.embedChapters && meta.chapters.isNotEmpty()) ||
                meta.clipStartSec != null ||
                meta.clipEndSec != null ||
                !primaryFile.extension.equals(resolvedMuxExt, true)

            val resolvedOutFile: File
            if (needsMux) {
                val muxed = File(workDir, "final_muxed.$resolvedMuxExt")
                val muxRes = UhMediaMuxHelper.muxMediaWithTracksAndMetadata(
                    videoFile = primaryFile,
                    audioFiles = audioFiles,
                    subtitleFiles = subtitleFiles,
                    coverFile = coverFile,
                    title = if (meta.embedThumbnailAndMetadata) meta.title else "",
                    artist = if (meta.embedThumbnailAndMetadata) meta.uploader else "",
                    outputFile = muxed,
                    outputExt = resolvedMuxExt,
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

    private suspend fun resolvePlaylistItemMeta(
        appCtx: Context,
        initialState: DownloadState,
        meta: UhExtractorTaskMeta,
        prefs: UhDownloaderSettingsSnapshot,
    ): UhExtractorTaskMeta {
        val resolvedMedia = UhMediaExtractorEngine.extractMediaInfo(
            context = appCtx,
            pageUrl = meta.pageUrl,
            fallbackTitle = meta.title,
            fallbackArtwork = meta.thumbnailUrl,
            fallbackDurationSec = 0L,
            isPrivate = meta.isPrivate,
            headers = meta.headers,
            forceRefresh = false,
            timeoutMs = 20_000L,
        ).getOrNull() ?: return if (meta.selectedSubtitleTracks.any { it.url.isBlank() }) {
            meta.copy(selectedSubtitleTracks = meta.selectedSubtitleTracks.filter { it.url.isNotBlank() })
        } else meta

        val wantAudioOnly = meta.videoFormat.isAudioOnly
        val wantBatchSubs = meta.selectedSubtitleTracks.any { it.id == "__auto_batch__" }
        val resolvedSubs = if (wantBatchSubs && !wantAudioOnly) {
            val devLang = Locale.getDefault().language.ifBlank { "en" }
            val prefLang = if (prefs.preferredSubtitleLang == "auto") devLang else prefs.preferredSubtitleLang
            UhMediaSelectionHelpers.pickDefaultSubtitleTracks(resolvedMedia.subtitleTracks, prefs, prefLang)
        } else emptyList()

        val chosenVideo = if (!wantAudioOnly) {
            UhMediaSelectionHelpers.pickDefaultVideoFormat(
                resolvedMedia.videoFormats,
                prefs.copy(defaultQualityHeight = meta.videoFormat.height),
            ) ?: meta.videoFormat
        } else meta.videoFormat

        val chosenAudios = if (wantAudioOnly) {
            UhMediaSelectionHelpers.pickDefaultAudioTracks(
                resolvedMedia.audioTracks,
                prefs.copy(defaultAudioFormat = meta.outputExt),
            ).ifEmpty { meta.selectedAudioTracks }
        } else {
            val tentativeExt = if (resolvedSubs.isNotEmpty() || meta.outputExt == "mkv") "mkv" else chosenVideo.ext
            val deduped = UhMediaSelectionHelpers.dedupeAudioTracksForVideoContainer(resolvedMedia.audioTracks, tentativeExt)
            if (prefs.downloadAllAudioLanguages && deduped.size > 1) {
                deduped
            } else {
                UhMediaSelectionHelpers.pickDefaultAudioTracks(deduped, prefs)
            }
        }

        val effectiveVideo = if (wantAudioOnly) {
            val a = chosenAudios.firstOrNull()
            if (a != null) {
                meta.videoFormat.copy(
                    id = a.id, label = a.label, formatSelector = a.formatSelector, directUrl = a.directUrl,
                    ext = a.ext, mime = a.mime, sizeBytes = a.sizeBytes, isEstimatedSize = a.isEstimatedSize,
                    sourceEngine = a.sourceEngine, httpHeaders = a.httpHeaders,
                )
            } else meta.videoFormat
        } else chosenVideo

        val resolvedExt = UhMediaSelectionHelpers.resolveOutputContainerExt(
            chosenFormat = effectiveVideo,
            selectedAudios = chosenAudios,
            selectedSubtitles = resolvedSubs,
            prefs = prefs.copy(defaultContainer = if (meta.outputExt == "mkv") "mkv" else prefs.defaultContainer),
        )
        val updated = meta.copy(
            videoFormat = effectiveVideo,
            selectedAudioTracks = chosenAudios,
            selectedSubtitleTracks = resolvedSubs,
            outputExt = resolvedExt,
            outputMime = UhMediaSelectionHelpers.mimeForExt(resolvedExt),
            thumbnailUrl = resolvedMedia.thumbnailUrl.ifBlank { meta.thumbnailUrl },
            title = resolvedMedia.title.ifBlank { meta.title },
            uploader = resolvedMedia.uploader.ifBlank { meta.uploader },
            chapters = if (meta.chapters.isEmpty()) resolvedMedia.chapters else meta.chapters,
        )
        UhMediaExtractorEngine.updateCachedTaskMeta(appCtx, initialState.id, initialState.url, updated)
        return updated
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
        UhMediaExtractorEngine.removeCachedTaskMeta(initialState.url)
        UhMediaProbeCacheAndCheckpoints.clearCheckpoint(appCtx, initialState.id)
        onCompleted(latestState, finalSize)
    }
}
