package app.harvester.companion.core.downloads

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import app.harvester.companion.UHLog
import app.harvester.companion.media.UhDetectedStream
import app.harvester.companion.media.UhMediaController
import app.harvester.companion.media.UhMediaSnapshot
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// --- Section: LinkProbeModels ---

enum class LinkAssetCategory(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGE("Images"),
    DOCUMENT("Files"),
}

internal data class DiscoveredDirectAsset(
    val id: String,
    val url: String,
    val fileName: String,
    val ext: String,
    val mime: String,
    val category: LinkAssetCategory,
    val sizeBytes: Long = 0L,
    val refererUrl: String = "",
)

internal data class ProbedLinkCard(
    val id: String,
    val inputUrl: String,
    val resolvedUrl: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String,
    val sourceBadge: String,
    val isPrivate: Boolean,
    val selectedEngineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
    val extractedMedia: UhExtractedMedia? = null,
    val directAssets: List<DiscoveredDirectAsset> = emptyList(),
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

// --- Section: LinkProbeSessionStore ---

/**
 * Coordinates the active UH Downloader scan card, cached in-session probes, smart asset filtering,
 * missing Content-Length size probing, and persistent non-private Recent scan records.
 */
internal object UhMediaDownloaderSessionStore {

    private const val MAX_CARDS = 24
    private const val MIN_PAGE_IMAGE_BYTES = 3_072L
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _cards = MutableStateFlow<List<ProbedLinkCard>>(emptyList())
    val cards: StateFlow<List<ProbedLinkCard>> = _cards.asStateFlow()

    private val _activeCard = MutableStateFlow<ProbedLinkCard?>(null)
    val activeCard: StateFlow<ProbedLinkCard?> = _activeCard.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanningUrl = MutableStateFlow("")
    val scanningUrl: StateFlow<String> = _scanningUrl.asStateFlow()

    @Volatile
    private var activeScanJob: Job? = null

    @Volatile
    private var prescanJob: Job? = null

    @Volatile
    private var lastPrescanUrlKey: String = ""

    private val prescanCooldownMsByKey = ConcurrentHashMap<String, Long>()
    private const val PRESCAN_COOLDOWN_MS = 60_000L

    fun isLikelyMediaPageUrl(url: String): Boolean {
        val clean = url.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return false
        val uri = runCatching { URI(clean) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        val query = uri.rawQuery.orEmpty().lowercase(Locale.ROOT)
        if (host.isBlank()) return false
        if (host == "youtube.com" || host == "youtu.be" || host == "music.youtube.com") {
            return path.startsWith("/watch") ||
                path.startsWith("/shorts/") ||
                path.startsWith("/live/") ||
                path.startsWith("/playlist") ||
                (host == "youtu.be" && path.length > 1) ||
                query.contains("v=") ||
                query.contains("list=")
        }
        return host in setOf(
            "vimeo.com", "player.vimeo.com", "dailymotion.com", "dai.ly",
            "twitch.tv", "clips.twitch.tv", "tiktok.com", "vm.tiktok.com",
            "instagram.com", "facebook.com", "fb.watch", "x.com", "twitter.com",
            "reddit.com", "v.redd.it", "soundcloud.com", "bandcamp.com",
            "bilibili.com", "b23.tv", "rumble.com", "odysee.com", "streamable.com",
        ) && path.length > 1
    }

    fun cancelBackgroundPrescan() {
        prescanJob?.cancel()
        prescanJob = null
        lastPrescanUrlKey = ""
    }

    /**
     * Quietly warms the probe cache in the background when viewing a media page in a non-private tab.
     * Never updates visible UI state, Recent Scans, toasts, or popups until the user explicitly opens UH Downloader.
     */
    fun scheduleBackgroundPrescanIfEligible(
        context: Context,
        pageUrl: String,
        pageTitle: String = "",
        isPrivate: Boolean,
        hasVideoHint: Boolean = false,
        hasActiveDownloads: Boolean = false,
    ) {
        if (isPrivate || hasActiveDownloads) {
            if (isPrivate) cancelBackgroundPrescan()
            return
        }
        val cleanUrl = pageUrl.trim()
        if (!isLikelyMediaPageUrl(cleanUrl) && !(hasVideoHint && cleanUrl.startsWith("http", true))) {
            return
        }
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(cleanUrl)
        if (key.isBlank()) return
        if (UhMediaProbeCacheAndCheckpoints.getCachedProbe(cleanUrl, isPrivate = false, UhExtractorEngineMode.AUTO.id) != null) {
            return
        }
        val now = System.currentTimeMillis()
        val lastAt = prescanCooldownMsByKey[key] ?: 0L
        if (now - lastAt < PRESCAN_COOLDOWN_MS) return
        if (key == lastPrescanUrlKey && prescanJob?.isActive == true) return

        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            if (am.isLowRamDevice) return
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            if (memInfo.lowMemory) return
        }

        lastPrescanUrlKey = key
        prescanJob?.cancel()
        prescanJob = probeScope.launch {
            delay(1_800L)
            if (UhMediaProbeCacheAndCheckpoints.getCachedProbe(cleanUrl, isPrivate = false, UhExtractorEngineMode.AUTO.id) != null) {
                return@launch
            }
            prescanCooldownMsByKey[key] = System.currentTimeMillis()
            if (prescanCooldownMsByKey.size > 32) prescanCooldownMsByKey.clear()
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            withTimeoutOrNull(11_000L) {
                UhMediaExtractorEngine.extractMediaInfo(
                    context = appCtx,
                    pageUrl = cleanUrl,
                    fallbackTitle = pageTitle,
                    fallbackArtwork = "",
                    fallbackDurationSec = 0L,
                    isPrivate = false,
                    headers = emptyMap(),
                    forceRefresh = false,
                    timeoutMs = 10_500L,
                    engineMode = UhExtractorEngineMode.AUTO,
                )
            }
        }
    }

    fun extractFirstHttpUrl(rawText: String): String? {
        val match = Regex("""https?://[^\s<>"'\]]+""", RegexOption.IGNORE_CASE).find(rawText.trim())
        val raw = match?.value ?: return null
        return raw.trimEnd('.', ',', ';', ')', ']', '>', '!', '?')
    }

    fun normalizeInputUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null
        extractFirstHttpUrl(trimmed)?.let { return it }
        if (!trimmed.contains("://") && trimmed.contains('.') && !trimmed.contains(' ')) {
            return "https://$trimmed"
        }
        return null
    }

    fun scanUrl(
        context: Context,
        rawInput: String,
        isPrivate: Boolean,
        headers: Map<String, String> = emptyMap(),
        forceRefresh: Boolean = false,
        engineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
    ) {
        val cleanUrl = normalizeInputUrl(rawInput) ?: return
        val appCtx = context.applicationContext
        prescanJob?.cancel()
        activeScanJob?.cancel()
        _isScanning.value = true
        _scanningUrl.value = cleanUrl

        activeScanJob = probeScope.launch {
            val scanCardId = UUID.randomUUID().toString()
            try {
                val card = executeProbe(
                    context = appCtx,
                    cardId = scanCardId,
                    cleanUrl = cleanUrl,
                    isPrivate = isPrivate,
                    headers = headers,
                    forceRefresh = forceRefresh,
                    engineMode = engineMode,
                    onPartialCard = { partial ->
                        upsertCard(appCtx, partial, recordRecent = false)
                    },
                )
                upsertCard(appCtx, card, recordRecent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                UHLog.w("media_dl", "Link prober failed cleanly for $cleanUrl: ${t.message}")
                upsertCard(
                    appCtx,
                    ProbedLinkCard(
                        id = scanCardId,
                        inputUrl = cleanUrl,
                        resolvedUrl = cleanUrl,
                        title = UhMediaLinkDiscoveryHelper.hostOf(cleanUrl).ifBlank { cleanUrl },
                        subtitle = cleanUrl,
                        thumbnailUrl = "",
                        sourceBadge = "Scan failed",
                        isPrivate = isPrivate,
                        selectedEngineMode = engineMode,
                        errorMessage = t.message ?: "Could not scan link",
                    ),
                    recordRecent = false,
                )
            } finally {
                _isScanning.value = false
                _scanningUrl.value = ""
            }
        }
    }

    fun selectRecentRecord(
        context: Context,
        record: RecentScanRecord,
        isPrivate: Boolean,
        headers: Map<String, String> = emptyMap(),
        forceRescan: Boolean = false,
        engineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
    ) {
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(record.inputUrl)
        val cachedCard = if (!forceRescan) {
            _cards.value.firstOrNull {
                UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.inputUrl) == key &&
                    it.selectedEngineMode == engineMode
            }
        } else null
        if (cachedCard != null) {
            _activeCard.value = cachedCard
            return
        }
        scanUrl(
            context = context,
            rawInput = record.inputUrl,
            isPrivate = isPrivate,
            headers = headers,
            forceRefresh = forceRescan,
            engineMode = engineMode,
        )
    }

    fun removeCard(id: String) {
        _cards.value = _cards.value.filterNot { it.id == id }
        if (_activeCard.value?.id == id) {
            _activeCard.value = null
        }
    }

    fun clearActiveCard() {
        activeScanJob?.cancel()
        _isScanning.value = false
        _scanningUrl.value = ""
        _activeCard.value = null
    }

    fun clearAll() {
        activeScanJob?.cancel()
        _isScanning.value = false
        _scanningUrl.value = ""
        _cards.value = emptyList()
        _activeCard.value = null
    }

    fun clearPrivateCards() {
        _cards.value = _cards.value.filterNot { it.isPrivate }
        if (_activeCard.value?.isPrivate == true) {
            _activeCard.value = null
        }
    }

    private fun upsertCard(context: Context, card: ProbedLinkCard, recordRecent: Boolean = true) {
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(card.inputUrl)
        val filtered = _cards.value.filterNot {
            UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.inputUrl) == key
        }
        _cards.value = (listOf(card) + filtered).take(MAX_CARDS)
        _activeCard.value = card
        if (recordRecent && !card.isPrivate && card.errorMessage == null) {
            UhMediaProbeCacheAndCheckpoints.recordRecentScan(context, card)
        }
    }

    // --- Section: ProbeOrchestration ---

    private suspend fun executeProbe(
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

        var extracted: UhExtractedMedia? = null
        var explicitEngineFailure: String? = null

        if (engineMode == UhExtractorEngineMode.STREAM) {
            val tabCaptured = UhMediaController.findCapturedStreamsForPage(effectiveUrl, isPrivate)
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
            val streams = (tabCaptured + manifestUrls).distinctBy {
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
                )
                extracted = UhMediaStreamDownloader.resolveNativeMediaForSheet(fakeSnap, effectiveUrl)
            }
            if (extracted == null) {
                explicitEngineFailure = "Stream Engine did not find a live HLS/DASH stream here yet — play the video briefly in a tab or switch to Auto/Alpha."
            }
        } else {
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
            extracted = extractorResult.getOrNull()
            explicitEngineFailure = extractorResult.exceptionOrNull()?.message

            if (extracted == null && engineMode == UhExtractorEngineMode.AUTO) {
                val tabCaptured = UhMediaController.findCapturedStreamsForPage(effectiveUrl, isPrivate)
                if (tabCaptured.isNotEmpty()) {
                    val fakeSnap = UhMediaSnapshot(
                        title = htmlTitle.ifBlank { helper.hostOf(effectiveUrl) },
                        pageUrl = effectiveUrl,
                        streamUrl = tabCaptured.first().url,
                        artworkUrl = metaThumb,
                        isPrivate = isPrivate,
                        detectedStreams = tabCaptured,
                    )
                    extracted = UhMediaStreamDownloader.resolveNativeMediaForSheet(fakeSnap, effectiveUrl)
                }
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
