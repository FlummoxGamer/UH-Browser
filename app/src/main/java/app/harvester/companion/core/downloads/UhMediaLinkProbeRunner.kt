package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.media.UhDetectedStream
import app.harvester.companion.media.UhMediaController
import app.harvester.companion.media.UhMediaSnapshot
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope

// --- Section: LinkProbeRunner ---

internal object UhMediaLinkProbeRunner {

    private const val MIN_PAGE_IMAGE_BYTES = 3_072L

    suspend fun executeProbe(
        context: Context,
        cardId: String,
        cleanUrl: String,
        isPrivate: Boolean,
        headers: Map<String, String>,
        forceRefresh: Boolean,
        engineMode: UhExtractorEngineMode,
        onPartialCard: (ProbedLinkCard) -> Unit,
    ): ProbedLinkCard = coroutineScope {
        val helper = UhMediaLinkDiscoveryHelper
        val inspected = runCatching { helper.inspectHttpUrl(cleanUrl, headers) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        val effectiveUrl = inspected?.finalUrl?.takeIf { it.startsWith("http", true) } ?: cleanUrl
        val mime = inspected?.contentType?.lowercase(Locale.ROOT).orEmpty()
        val isStreamManifest = mime.contains("mpegurl") || mime.contains("dash+xml") ||
            helper.extFromUrl(effectiveUrl) in setOf("m3u8", "mpd")

        if (inspected != null && mime.isNotBlank() && !helper.isHtmlMime(mime) && !isStreamManifest) {
            val fileName = helper.resolveFileName(effectiveUrl, inspected.dispositionName, mime)
            val ext = fileName.substringAfterLast('.', helper.extFromMime(mime)).lowercase(Locale.ROOT)
            val cat = helper.classifyAsset(ext, mime)
            val asset = DiscoveredDirectAsset(
                id = UUID.randomUUID().toString(),
                url = effectiveUrl,
                fileName = fileName,
                ext = ext,
                mime = mime,
                category = cat,
                sizeBytes = inspected.contentLength,
                refererUrl = cleanUrl,
            )
            return@coroutineScope ProbedLinkCard(
                id = cardId,
                inputUrl = cleanUrl,
                resolvedUrl = effectiveUrl,
                title = fileName,
                subtitle = helper.hostOf(effectiveUrl),
                thumbnailUrl = if (cat == LinkAssetCategory.IMAGE) effectiveUrl else "",
                sourceBadge = "Direct File",
                isPrivate = isPrivate,
                selectedEngineMode = engineMode,
                directAssets = listOf(asset),
            )
        }

        val htmlTitle = helper.extractHtmlTitle(inspected?.htmlSnippet.orEmpty())
        val metaThumb = helper.extractMetaImage(inspected?.htmlSnippet.orEmpty(), effectiveUrl)
        val snippet = inspected?.htmlSnippet?.takeIf { it.isNotBlank() }

        var htmlDiscovery = if (snippet != null) {
            helper.discoverAssetsFromHtml(snippet, effectiveUrl)
        } else if (isStreamManifest) {
            val fileName = helper.resolveFileName(effectiveUrl, inspected?.dispositionName.orEmpty(), mime)
            val ext = helper.extFromUrl(effectiveUrl).ifBlank { "mp4" }
            listOf(
                DiscoveredDirectAsset(
                    id = UUID.randomUUID().toString(),
                    url = effectiveUrl,
                    fileName = fileName,
                    ext = ext,
                    mime = mime.ifBlank { if (ext == "mpd") "application/dash+xml" else "application/vnd.apple.mpegurl" },
                    category = LinkAssetCategory.VIDEO,
                    sizeBytes = inspected?.contentLength ?: 0L,
                    refererUrl = cleanUrl,
                ),
            )
        } else {
            emptyList()
        }

        val capturedStreams = buildList {
            addAll(UhMediaController.findCapturedStreamsForPage(effectiveUrl, isPrivate))
            if (cleanUrl != effectiveUrl) {
                addAll(UhMediaController.findCapturedStreamsForPage(cleanUrl, isPrivate))
            }
        }.distinctBy { UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.url) }

        val capturedSubs = buildList {
            addAll(UhMediaController.findCapturedSubtitlesForPage(effectiveUrl, isPrivate))
            if (cleanUrl != effectiveUrl) {
                addAll(UhMediaController.findCapturedSubtitlesForPage(cleanUrl, isPrivate))
            }
        }.distinctBy { it.url }

        var extracted: UhExtractedMedia? = null
        var explicitEngineFailure: String? = null

        if (engineMode == UhExtractorEngineMode.STREAM) {
            val manifestUrls = htmlDiscovery.filter {
                it.ext in setOf("m3u8", "mpd") ||
                    it.mime.contains("mpegurl", true) ||
                    it.mime.contains("dash+xml", true)
            }.map {
                val isDashStream = it.ext == "mpd" || it.mime.contains("dash+xml", true)
                UhDetectedStream(
                    url = it.url,
                    kind = if (isDashStream) "dash" else "hls",
                    pageUrl = effectiveUrl,
                    referer = it.refererUrl.ifBlank { effectiveUrl },
                    mime = it.mime,
                    isPrivate = isPrivate,
                )
            }
            val streams = (capturedStreams + manifestUrls).distinctBy {
                UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.url)
            }
            if (streams.isNotEmpty()) {
                val fakeSnap = UhMediaSnapshot(
                    title = htmlTitle.ifBlank { helper.hostOf(effectiveUrl) },
                    pageUrl = effectiveUrl,
                    streamUrl = streams.first().url,
                    artworkUrl = metaThumb,
                    isPrivate = isPrivate,
                    detectedStreams = streams,
                    detectedSubtitleTracks = capturedSubs,
                )
                extracted = UhMediaStreamDownloader.resolveNativeMediaForSheet(fakeSnap, effectiveUrl)
            } else if (isStreamManifest) {
                val isDashStream = mime.contains("dash+xml", true) || helper.extFromUrl(effectiveUrl) == "mpd"
                val fakeSnap = UhMediaSnapshot(
                    title = htmlTitle.ifBlank { helper.hostOf(effectiveUrl) },
                    pageUrl = effectiveUrl,
                    streamUrl = effectiveUrl,
                    artworkUrl = metaThumb,
                    isPrivate = isPrivate,
                    detectedStreams = listOf(
                        UhDetectedStream(
                            url = effectiveUrl,
                            kind = if (isDashStream) "dash" else "hls",
                            pageUrl = effectiveUrl,
                            referer = cleanUrl,
                            mime = mime,
                            isPrivate = isPrivate,
                        ),
                    ),
                    detectedSubtitleTracks = capturedSubs,
                )
                extracted = UhMediaStreamDownloader.resolveNativeMediaForSheet(fakeSnap, effectiveUrl)
            }
            if (extracted == null) {
                explicitEngineFailure = "Stream Engine did not find a live HLS/DASH stream here yet — play the video briefly in a tab or switch to Auto/Alpha."
            }
        } else {
            var lastPartialMedia: UhExtractedMedia? = null
            val extractorResult = UhMediaExtractorEngine.extractMediaInfo(
                context = context,
                pageUrl = effectiveUrl,
                fallbackTitle = htmlTitle.ifBlank { helper.hostOf(effectiveUrl) },
                fallbackArtwork = metaThumb,
                fallbackDurationSec = 0L,
                isPrivate = isPrivate,
                headers = headers,
                forceRefresh = forceRefresh,
                engineMode = engineMode,
                onPartialResult = { partialMedia ->
                    lastPartialMedia = partialMedia
                    val partialTitle = partialMedia.title.takeIf { it.isNotBlank() }
                        ?: htmlTitle.takeIf { it.isNotBlank() }
                        ?: helper.hostOf(effectiveUrl).ifBlank { effectiveUrl }
                    val partialThumb = partialMedia.thumbnailUrl.takeIf { it.isNotBlank() } ?: metaThumb
                    onPartialCard(
                        ProbedLinkCard(
                            id = cardId,
                            inputUrl = cleanUrl,
                            resolvedUrl = effectiveUrl,
                            title = partialTitle,
                            subtitle = helper.hostOf(effectiveUrl),
                            thumbnailUrl = partialThumb,
                            sourceBadge = "${UhMediaExtractorEngine.engineDisplayBadge(partialMedia.sourceEngine)} • Refining",
                            isPrivate = isPrivate,
                            selectedEngineMode = engineMode,
                            extractedMedia = partialMedia,
                            directAssets = listOfNotNull(
                                helper.buildVideoThumbnailAsset(partialThumb, partialTitle, effectiveUrl, headers),
                            ),
                        ),
                    )
                },
            )
            extracted = extractorResult.getOrNull() ?: lastPartialMedia?.takeIf { UhMediaExtractorEngine.hasUsableMedia(it) }
            explicitEngineFailure = if (extracted == null) extractorResult.exceptionOrNull()?.message else null

            if (extracted == null && engineMode == UhExtractorEngineMode.AUTO && capturedStreams.isNotEmpty()) {
                val fakeSnap = UhMediaSnapshot(
                    title = htmlTitle.ifBlank { helper.hostOf(effectiveUrl) },
                    pageUrl = effectiveUrl,
                    streamUrl = capturedStreams.first().url,
                    artworkUrl = metaThumb,
                    isPrivate = isPrivate,
                    detectedStreams = capturedStreams,
                    detectedSubtitleTracks = capturedSubs,
                )
                extracted = UhMediaStreamDownloader.resolveNativeMediaForSheet(fakeSnap, effectiveUrl)
            }

            if (extracted == null &&
                engineMode != UhExtractorEngineMode.BETA &&
                htmlDiscovery.none { it.category == LinkAssetCategory.VIDEO || it.category == LinkAssetCategory.AUDIO } &&
                snippet != null
            ) {
                val iframeUrls = helper.extractCandidateIframeUrls(snippet, effectiveUrl)
                val extraAssets = ArrayList<DiscoveredDirectAsset>()
                for (frameUrl in iframeUrls) {
                    val frameInspect = runCatching {
                        helper.inspectHttpUrl(frameUrl, headers + mapOf("Referer" to effectiveUrl))
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    if (frameInspect != null && frameInspect.htmlSnippet.isNotBlank()) {
                        extraAssets += helper.discoverAssetsFromHtml(frameInspect.htmlSnippet, frameUrl)
                    }
                    val frameExtracted = UhMediaExtractorEngine.extractMediaInfo(
                        context = context,
                        pageUrl = frameUrl,
                        fallbackTitle = htmlTitle.ifBlank { helper.hostOf(effectiveUrl) },
                        fallbackArtwork = metaThumb,
                        fallbackDurationSec = 0L,
                        isPrivate = isPrivate,
                        headers = headers + mapOf("Referer" to effectiveUrl),
                        forceRefresh = forceRefresh,
                        timeoutMs = 7_500L,
                        engineMode = engineMode,
                    ).getOrNull()
                    if (frameExtracted != null) {
                        extracted = frameExtracted
                        break
                    }
                }
                if (extraAssets.isNotEmpty()) {
                    val seenUrls = htmlDiscovery.map { UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.url) }.toHashSet()
                    val merged = ArrayList(htmlDiscovery)
                    extraAssets.forEach { a ->
                        if (seenUrls.add(UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(a.url))) {
                            merged.add(a)
                        }
                    }
                    htmlDiscovery = merged.take(60)
                }
            }
        }

        val resolvedTitle = extracted?.title?.takeIf { it.isNotBlank() }
            ?: htmlTitle.takeIf { it.isNotBlank() }
            ?: helper.hostOf(effectiveUrl).ifBlank { effectiveUrl }
        val resolvedThumb = extracted?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: metaThumb

        val curatedDirectAssets: List<DiscoveredDirectAsset>
        val enrichedExtracted: UhExtractedMedia?
        if (extracted != null) {
            val thumbAsset = helper.buildVideoThumbnailAsset(resolvedThumb, resolvedTitle, effectiveUrl, headers)
            curatedDirectAssets = listOfNotNull(thumbAsset)
            enrichedExtracted = helper.probeMissingExtractedFormatSizes(extracted, headers)
        } else if (engineMode == UhExtractorEngineMode.AUTO) {
            val probedAssets = helper.probeMissingDirectAssetSizes(htmlDiscovery, headers)
            curatedDirectAssets = probedAssets.filterNot { a ->
                a.category == LinkAssetCategory.IMAGE && a.sizeBytes in 1L until MIN_PAGE_IMAGE_BYTES
            }
            enrichedExtracted = null
        } else {
            curatedDirectAssets = emptyList()
            enrichedExtracted = null
        }

        val engineBadge = when {
            enrichedExtracted != null -> UhMediaExtractorEngine.engineDisplayBadge(enrichedExtracted.sourceEngine)
            curatedDirectAssets.isNotEmpty() -> "Page Media"
            engineMode != UhExtractorEngineMode.AUTO -> "${engineMode.label} Engine • No result"
            else -> "No media found"
        }
        val errMsg = if (enrichedExtracted == null && curatedDirectAssets.isEmpty()) {
            explicitEngineFailure?.takeIf { it.isNotBlank() }
                ?: "No downloadable video, audio, images, or files found at this link."
        } else {
            null
        }

        ProbedLinkCard(
            id = cardId,
            inputUrl = cleanUrl,
            resolvedUrl = effectiveUrl,
            title = resolvedTitle,
            subtitle = helper.hostOf(effectiveUrl),
            thumbnailUrl = resolvedThumb,
            sourceBadge = engineBadge,
            isPrivate = isPrivate,
            selectedEngineMode = engineMode,
            extractedMedia = enrichedExtracted,
            directAssets = curatedDirectAssets,
            errorMessage = errMsg,
        )
    }
}
