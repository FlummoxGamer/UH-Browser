package app.harvester.companion.core.downloads

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import app.harvester.companion.UHApp
import java.io.File
import java.util.Locale
import java.util.UUID
import mozilla.components.browser.state.action.DownloadAction
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: SharedMediaDispatchHelpers ---

internal fun sanitizeMediaFileBaseName(raw: String): String =
    raw.replace(Regex("""[\\/:*?"<>|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(72)
        .ifBlank { "media" }

internal fun dispatchExtractedMediaDownload(
    context: Context,
    pageUrl: String,
    media: UhExtractedMedia,
    isPrivate: Boolean,
    headers: Map<String, String>,
    activeTab: Int,
    selectedVideo: UhExtractedFormat?,
    selectedAudioOnly: UhExtractedAudioTrack?,
    chosenTracksForVideo: List<UhExtractedAudioTrack>,
    chosenSubtitlesForVideo: List<UhExtractedSubtitleTrack>,
    useMkvForVideo: Boolean,
    effectiveExt: String,
    effectiveMime: String,
    effectiveSizeBytes: Long,
    fileBaseName: String,
    dlPrefs: UhDownloaderSettingsSnapshot,
    embedChapters: Boolean = media.chapters.isNotEmpty() && dlPrefs.embedThumbnailAndMetadata,
    clipStartSec: Long? = null,
    clipEndSec: Long? = null,
): String {
    val appCtx = context.applicationContext
    val finalName = "${sanitizeMediaFileBaseName(fileBaseName)}.$effectiveExt"
    val targetDir = DownloadLocationResolver.resolveTargetDirectory(appCtx)
    val downloadId = UUID.randomUUID().toString()

    val useNativeAudio = activeTab == 1 && (selectedAudioOnly?.sourceEngine == "native" || selectedAudioOnly?.nativeVariant != null)
    val useNativeVideo = activeTab == 0 && (selectedVideo?.sourceEngine == "native" || selectedVideo?.nativeVariant != null)

    if (useNativeAudio || useNativeVideo) {
        val baseVariant = if (activeTab == 1) {
            val a = selectedAudioOnly ?: return finalName
            (a.nativeVariant ?: UhStreamQualityVariant(
                id = a.id,
                label = a.label,
                url = a.directUrl,
                kind = "audio_extract",
                mime = effectiveMime,
                referer = pageUrl,
                headers = a.httpHeaders,
                formatBadge = effectiveExt.uppercase(Locale.ROOT),
            )).copy(
                kind = "audio_extract",
                mime = when (effectiveExt.lowercase(Locale.ROOT)) {
                    "opus" -> "audio/x-uh-extract-opus"
                    "mp3" -> "audio/mpeg"
                    else -> "audio/x-uh-extract-m4a"
                },
                formatBadge = effectiveExt.uppercase(Locale.ROOT),
            )
        } else {
            val nv = selectedVideo?.nativeVariant ?: return finalName
            val forceMkv = useMkvForVideo || chosenSubtitlesForVideo.isNotEmpty() || chosenTracksForVideo.size > 1
            val targetMime = when {
                forceMkv && (nv.kind == "hls" || nv.kind == "dash") -> "video/x-matroska"
                nv.kind == "hls" -> "application/vnd.apple.mpegurl"
                nv.kind == "dash" -> "application/dash+xml"
                else -> effectiveMime
            }
            if (!forceMkv && chosenTracksForVideo.size == 1) {
                val single = chosenTracksForVideo.first()
                nv.copy(
                    pairedAudioUrl = single.directUrl.ifBlank { nv.pairedAudioUrl },
                    dashAudioRepId = single.nativeVariant?.dashAudioRepId.orEmpty().ifBlank { nv.dashAudioRepId },
                    allAudioUrls = emptyList(),
                    allAudioDashRepIds = emptyList(),
                    mime = targetMime,
                )
            } else {
                nv.copy(mime = targetMime)
            }
        }

        UhMediaStreamDownloader.registerSelectedVariantWithExtras(
            variant = baseVariant,
            selectedSubtitleTracks = if (activeTab == 0) chosenSubtitlesForVideo else emptyList(),
            thumbnailUrl = media.thumbnailUrl,
            title = media.title,
            uploader = media.uploader,
            embedThumbnailAndMetadata = dlPrefs.embedThumbnailAndMetadata,
            selectedAudioTracks = if (activeTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo,
            chapters = media.chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        )
        UhMediaProbeCacheAndCheckpoints.recordSourceUrlMapping(
            taskOrExtractUrl = baseVariant.url,
            realPageUrl = pageUrl,
            context = appCtx,
            isPrivate = isPrivate,
        )
        val state = DownloadState(
            id = downloadId,
            url = baseVariant.url,
            fileName = finalName,
            contentType = baseVariant.mime.ifBlank { effectiveMime },
            contentLength = effectiveSizeBytes.takeIf { it > 0L },
            directoryPath = targetDir,
            referrerUrl = baseVariant.referer.ifBlank { pageUrl },
            private = isPrivate,
        )
        UhDownloadPromptController.handlePostNameSelection(
            appCtx = appCtx,
            state = state,
            isHttp = true,
            offerAlreadyExists = true,
        )
        return finalName
    }

    val chosenVideoFormat = if (activeTab == 1) {
        val a = selectedAudioOnly ?: return finalName
        UhExtractedFormat(
            id = a.id,
            label = a.label,
            formatSelector = a.formatSelector,
            directUrl = a.directUrl,
            ext = a.ext,
            mime = a.mime,
            sizeBytes = a.sizeBytes,
            isEstimatedSize = a.isEstimatedSize,
            isAudioOnly = true,
            sourceEngine = a.sourceEngine,
            httpHeaders = a.httpHeaders,
        )
    } else {
        selectedVideo ?: return finalName
    }
    val tracksToMux = if (activeTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo
    val subsToMux = if (activeTab == 1) emptyList() else chosenSubtitlesForVideo
    val taskUrl = UhMediaExtractorEngine.registerTask(
        taskId = downloadId,
        meta = UhExtractorTaskMeta(
            pageUrl = pageUrl,
            videoFormat = chosenVideoFormat,
            selectedAudioTracks = tracksToMux,
            outputExt = effectiveExt,
            outputMime = effectiveMime,
            isPrivate = isPrivate,
            headers = headers,
            selectedSubtitleTracks = subsToMux,
            embedThumbnailAndMetadata = dlPrefs.embedThumbnailAndMetadata,
            thumbnailUrl = media.thumbnailUrl,
            title = media.title,
            uploader = media.uploader,
            concurrentFragments = dlPrefs.concurrentFragments,
            chapters = media.chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        ),
        context = appCtx,
        downloadId = downloadId,
    )
    val state = DownloadState(
        id = downloadId,
        url = taskUrl,
        fileName = finalName,
        contentType = effectiveMime,
        contentLength = effectiveSizeBytes.takeIf { it > 0L },
        directoryPath = targetDir,
        referrerUrl = pageUrl,
        private = isPrivate,
    )
    UhDownloadPromptController.handlePostNameSelection(
        appCtx = appCtx,
        state = state,
        isHttp = true,
        offerAlreadyExists = true,
    )
    return finalName
}

internal fun dispatchPlaylistBatchDownload(
    context: Context,
    entries: List<UhPlaylistEntry>,
    isPrivate: Boolean,
    headers: Map<String, String>,
    audioOnly: Boolean,
    targetQualityHeight: Int, // 0 = best, 1080, 720, 480, 360
    audioExt: String, // "m4a" | "opus"
    includeSubtitles: Boolean,
    embedChapters: Boolean,
    dlPrefs: UhDownloaderSettingsSnapshot,
): Int {
    val appCtx = context.applicationContext
    val components = (appCtx as? UHApp)?.components ?: return 0
    val targetDir = DownloadLocationResolver.resolveTargetDirectory(appCtx)
    val seenNames = HashSet<String>(entries.size)
    var queued = 0

    entries.forEachIndexed { idx, entry ->
        if (!entry.url.startsWith("http", true)) return@forEachIndexed
        val downloadId = UUID.randomUUID().toString()
        val ext = when {
            audioOnly -> audioExt.lowercase(Locale.ROOT).ifBlank { "m4a" }
            includeSubtitles || dlPrefs.defaultContainer.equals("mkv", true) -> "mkv"
            else -> "mp4"
        }
        val mime = UhMediaSelectionHelpers.mimeForExt(ext)
        val rawBase = sanitizeMediaFileBaseName(entry.title.ifBlank { "video_${idx + 1}" })
        var candidate = "$rawBase.$ext"
        var n = 1
        while (!seenNames.add(candidate.lowercase(Locale.ROOT)) ||
            (!targetDir.startsWith("content://") && File(targetDir, candidate).exists())
        ) {
            candidate = "$rawBase ($n).$ext"
            n++
        }

        val presetFormat = if (audioOnly) {
            UhExtractedFormat(
                id = "pl_audio_$ext",
                label = ext.uppercase(Locale.ROOT),
                formatSelector = if (ext == "opus") "bestaudio[acodec*=opus]/bestaudio/best" else "bestaudio[ext=m4a]/bestaudio/best",
                ext = ext,
                mime = mime,
                isAudioOnly = true,
            )
        } else {
            val hCap = targetQualityHeight.takeIf { it > 0 }
            val selector = if (hCap != null) {
                "bestvideo[height<=?$hCap]/best[height<=?$hCap]/best"
            } else {
                "bestvideo+bestaudio/best"
            }
            UhExtractedFormat(
                id = "pl_vid_${hCap ?: 0}",
                label = if (hCap != null) "${hCap}p" else "Best",
                formatSelector = selector,
                ext = ext,
                mime = mime,
                height = hCap ?: 0,
                isVideoOnly = true,
            )
        }
        val presetAudios = if (audioOnly) {
            listOf(
                UhExtractedAudioTrack(
                    id = "pl_audio_best",
                    label = ext.uppercase(Locale.ROOT),
                    formatSelector = presetFormat.formatSelector,
                    ext = ext,
                    mime = mime,
                    isDefault = true,
                ),
            )
        } else {
            listOf(
                UhExtractedAudioTrack(
                    id = "auto_bestaudio",
                    label = "Original Audio",
                    formatSelector = "bestaudio/best",
                    ext = "m4a",
                    mime = "audio/mp4",
                    isDefault = true,
                ),
            )
        }
        val sentinelSubs = if (!audioOnly && includeSubtitles) {
            listOf(UhExtractedSubtitleTrack(id = "__auto_batch__", langCode = "", label = "Auto", url = ""))
        } else emptyList()

        val taskUrl = UhMediaExtractorEngine.registerTask(
            taskId = downloadId,
            meta = UhExtractorTaskMeta(
                pageUrl = entry.url,
                videoFormat = presetFormat,
                selectedAudioTracks = presetAudios,
                outputExt = ext,
                outputMime = mime,
                isPrivate = isPrivate,
                headers = headers,
                selectedSubtitleTracks = sentinelSubs,
                embedThumbnailAndMetadata = dlPrefs.embedThumbnailAndMetadata,
                thumbnailUrl = entry.thumbnailUrl,
                title = entry.title,
                uploader = entry.uploader,
                concurrentFragments = dlPrefs.concurrentFragments,
                embedChapters = embedChapters,
            ),
            context = appCtx,
            downloadId = downloadId,
        )
        val state = DownloadState(
            id = downloadId,
            url = taskUrl,
            fileName = candidate,
            contentType = mime,
            directoryPath = targetDir,
            referrerUrl = entry.url,
            private = isPrivate,
        )
        components.store.dispatch(DownloadAction.AddDownloadAction(state))
        queued++
    }
    return queued
}

internal fun copyTextToClipboard(context: Context, text: String, toastMessage: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("url", text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}
