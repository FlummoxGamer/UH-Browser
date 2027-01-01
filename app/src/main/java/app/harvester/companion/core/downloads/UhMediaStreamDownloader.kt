package app.harvester.companion.core.downloads

import android.content.Context
import android.widget.Toast
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.media.UhDetectedStream
import app.harvester.companion.media.UhMediaSnapshot
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: StreamVariantModels ---

data class UhStreamQualityVariant(
    val id: String,
    val label: String,
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
    val bandwidthBps: Long = 0L,
    val kind: String = "video", // "video" | "hls" | "dash" | "audio" | "audio_extract"
    val mime: String = "video/mp4",
    val referer: String = "",
    val headers: Map<String, String> = emptyMap(),
    val pairedAudioUrl: String = "",
    val dashVideoRepId: String = "",
    val dashAudioRepId: String = "",
    val contentLength: Long = 0L,
    val isEstimatedSize: Boolean = false,
    val formatBadge: String = "MP4",
    val langCode: String = "",
    val allAudioUrls: List<Pair<String, String>> = emptyList(),
    val allAudioDashRepIds: List<Pair<String, String>> = emptyList(),
    val subtitleTracks: List<UhExtractedSubtitleTrack> = emptyList(),
    val isVideoOnly: Boolean = false,
    val codec: String = "",
    val role: String = "",
    val isDefault: Boolean = false,
    val fps: Int = 0,
) {
    val isAudioTrack: Boolean get() = kind == "audio" || kind == "audio_extract"
}

internal data class UhStreamTaskMeta(
    val kind: String,
    val pairedAudioUrl: String = "",
    val dashVideoRepId: String = "",
    val dashAudioRepId: String = "",
    val referer: String = "",
    val headers: Map<String, String> = emptyMap(),
    val allAudioUrls: List<Pair<String, String>> = emptyList(),
    val allAudioDashRepIds: List<Pair<String, String>> = emptyList(),
    val subtitleTracks: List<UhExtractedSubtitleTrack> = emptyList(),
    val selectedAudioTracks: List<UhExtractedAudioTrack> = emptyList(),
    val thumbnailUrl: String = "",
    val title: String = "",
    val uploader: String = "",
    val embedThumbnailAndMetadata: Boolean = true,
    val isVideoOnly: Boolean = false,
    val chapters: List<UhChapterItem> = emptyList(),
    val embedChapters: Boolean = true,
    val clipStartSec: Long? = null,
    val clipEndSec: Long? = null,
)

// --- Section: ProactiveStreamSnifferCacheAndResolver ---

object UhMediaStreamDownloader {

    private const val MAX_CACHE_ENTRIES = 64
    private const val PREFETCH_TTL_MS = 10 * 60 * 1000L

    private data class CachedPrefetch(
        val variants: List<UhStreamQualityVariant>,
        val fetchedAtMs: Long,
    )

    private data class CachedManifestText(
        val finalUrl: String,
        val body: String,
        val fetchedAtMs: Long,
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val capturedHeadersCache = ConcurrentHashMap<String, Map<String, String>>()
    private val prefetchedVariantsCache = ConcurrentHashMap<String, CachedPrefetch>()
    private val prefetchedManifestTextCache = ConcurrentHashMap<String, CachedManifestText>()
    private val selectedTaskMetaCache = ConcurrentHashMap<String, UhStreamTaskMeta>()
    private val inFlightPrefetches = ConcurrentHashMap.newKeySet<String>()

    private val probeClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    internal fun cacheManifestText(requestedUrl: String, finalUrl: String, body: String) {
        if (body.isBlank()) return
        if (prefetchedManifestTextCache.size >= MAX_CACHE_ENTRIES) prefetchedManifestTextCache.clear()
        val entry = CachedManifestText(finalUrl, body, System.currentTimeMillis())
        prefetchedManifestTextCache[requestedUrl] = entry
        if (finalUrl != requestedUrl) prefetchedManifestTextCache[finalUrl] = entry
    }

    internal fun cachedManifestTextFor(url: String): Pair<String, String>? {
        val entry = prefetchedManifestTextCache[url] ?: return null
        if ((System.currentTimeMillis() - entry.fetchedAtMs) >= PREFETCH_TTL_MS) {
            prefetchedManifestTextCache.remove(url)
            return null
        }
        return entry.finalUrl to entry.body
    }

    fun parseHlsMasterPlaylistText(
        masterUrl: String,
        playlistText: String,
        referer: String = "",
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> =
        UhStreamManifestParser.parseHlsMasterPlaylistText(masterUrl, playlistText, referer, headers, durationSec)

    fun parseDashManifestText(
        manifestUrl: String,
        mpdXml: String,
        referer: String = "",
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> =
        UhStreamManifestParser.parseDashManifestText(manifestUrl, mpdXml, referer, headers, durationSec)

    fun recordCapturedHeaders(url: String, headers: Map<String, String>) {
        if (url.isBlank() || headers.isEmpty()) return
        if (capturedHeadersCache.size >= MAX_CACHE_ENTRIES * 2) capturedHeadersCache.clear()
        val prev = capturedHeadersCache[url].orEmpty()
        capturedHeadersCache[url] = prev + headers
    }

    fun clearPrivateCaches() {
        prefetchedVariantsCache.clear()
        prefetchedManifestTextCache.clear()
        capturedHeadersCache.clear()
    }

    fun capturedHeadersFor(url: String): Map<String, String> {
        capturedHeadersCache[url]?.let { if (it.isNotEmpty()) return it }
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if (host.isBlank()) return emptyMap()
        return capturedHeadersCache.entries.firstOrNull { (k, _) ->
            runCatching { URI(k).host.orEmpty().lowercase(Locale.ROOT) == host }.getOrDefault(false)
        }?.value.orEmpty()
    }

    internal fun registerSelectedVariant(variant: UhStreamQualityVariant) {
        if (variant.headers.isNotEmpty()) recordCapturedHeaders(variant.url, variant.headers)
        if (selectedTaskMetaCache.size >= MAX_CACHE_ENTRIES) selectedTaskMetaCache.clear()
        selectedTaskMetaCache[variant.url] = UhStreamTaskMeta(
            kind = variant.kind,
            pairedAudioUrl = variant.pairedAudioUrl,
            dashVideoRepId = variant.dashVideoRepId,
            dashAudioRepId = variant.dashAudioRepId,
            referer = variant.referer,
            headers = variant.headers,
            allAudioUrls = variant.allAudioUrls,
            allAudioDashRepIds = variant.allAudioDashRepIds,
            subtitleTracks = variant.subtitleTracks,
        )
    }

    internal fun registerSelectedVariantWithExtras(
        variant: UhStreamQualityVariant,
        selectedSubtitleTracks: List<UhExtractedSubtitleTrack>,
        thumbnailUrl: String,
        title: String,
        uploader: String,
        embedThumbnailAndMetadata: Boolean,
        selectedAudioTracks: List<UhExtractedAudioTrack> = emptyList(),
        chapters: List<UhChapterItem> = emptyList(),
        embedChapters: Boolean = true,
        clipStartSec: Long? = null,
        clipEndSec: Long? = null,
    ) {
        if (variant.headers.isNotEmpty()) recordCapturedHeaders(variant.url, variant.headers)
        if (selectedTaskMetaCache.size >= MAX_CACHE_ENTRIES) selectedTaskMetaCache.clear()
        selectedTaskMetaCache[variant.url] = UhStreamTaskMeta(
            kind = variant.kind,
            pairedAudioUrl = variant.pairedAudioUrl,
            dashVideoRepId = variant.dashVideoRepId,
            dashAudioRepId = variant.dashAudioRepId,
            referer = variant.referer,
            headers = variant.headers,
            allAudioUrls = variant.allAudioUrls,
            allAudioDashRepIds = variant.allAudioDashRepIds,
            subtitleTracks = selectedSubtitleTracks,
            selectedAudioTracks = selectedAudioTracks,
            thumbnailUrl = thumbnailUrl,
            title = title,
            uploader = uploader,
            embedThumbnailAndMetadata = embedThumbnailAndMetadata,
            isVideoOnly = variant.isVideoOnly,
            chapters = chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
        )
    }

    internal fun taskMetaFor(url: String): UhStreamTaskMeta? = selectedTaskMetaCache[url]

    fun isHlsStream(url: String, contentType: String? = null): Boolean {
        val lowUrl = url.lowercase(Locale.ROOT)
        val lowMime = contentType.orEmpty().lowercase(Locale.ROOT)
        return lowMime.contains("mpegurl") || lowUrl.contains(".m3u8")
    }

    fun isDashStream(url: String, contentType: String? = null): Boolean {
        val lowUrl = url.lowercase(Locale.ROOT)
        val lowMime = contentType.orEmpty().lowercase(Locale.ROOT)
        return lowMime.contains("dash+xml") || lowUrl.contains(".mpd")
    }

    fun requiresRemuxDownload(url: String, contentType: String? = null): Boolean {
        val mime = contentType.orEmpty().lowercase(Locale.ROOT)
        if (mime == "audio/x-uh-extract-m4a" || mime == "audio/x-uh-extract-opus") return true
        val meta = selectedTaskMetaCache[url]
        if (meta != null && (
                meta.kind in setOf("hls", "dash", "audio_extract") ||
                    meta.subtitleTracks.isNotEmpty() ||
                    meta.selectedAudioTracks.isNotEmpty() ||
                    meta.pairedAudioUrl.isNotBlank() ||
                    meta.isVideoOnly ||
                    meta.clipStartSec != null ||
                    meta.clipEndSec != null ||
                    (meta.chapters.isNotEmpty() && meta.embedChapters) ||
                    (meta.embedThumbnailAndMetadata && meta.thumbnailUrl.isNotBlank())
                )
        ) return true
        return isHlsStream(url, contentType) || isDashStream(url, contentType)
    }

    fun prefetchStreamAsync(stream: UhDetectedStream) {
        if (stream.url.isBlank() || stream.isPrivate) return
        if (stream.headers.isNotEmpty()) recordCapturedHeaders(stream.url, stream.headers)
        val kind = UhStreamCandidateCollector.classifyKind(stream.url, stream.kind, stream.mime)
        if (kind != "hls" && kind != "dash") return
        val existing = prefetchedVariantsCache[stream.url]
        if (existing != null && (System.currentTimeMillis() - existing.fetchedAtMs) < PREFETCH_TTL_MS) return
        if (!inFlightPrefetches.add(stream.url)) return

        ioScope.launch {
            try {
                val baseVariant = UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = if (kind == "dash") "DASH Stream" else "HLS Stream",
                    url = stream.url,
                    kind = kind,
                    mime = if (kind == "dash") "application/dash+xml" else "application/vnd.apple.mpegurl",
                    referer = stream.referer.ifBlank { stream.pageUrl },
                    headers = stream.headers,
                    formatBadge = if (kind == "dash") "DASH" else "HLS",
                )
                val parsed = when (kind) {
                    "hls" -> runCatching {
                        UhStreamManifestParser.parseAndSizeHlsVariants(baseVariant, stream.pageUrl, stream.durationSec.toLong(), probeClient)
                    }.getOrDefault(emptyList())
                    "dash" -> runCatching {
                        UhStreamManifestParser.parseAndSizeDashManifest(baseVariant, stream.pageUrl, stream.durationSec.toLong(), probeClient)
                    }.getOrDefault(emptyList())
                    else -> emptyList()
                }
                if (prefetchedVariantsCache.size >= MAX_CACHE_ENTRIES) prefetchedVariantsCache.clear()
                prefetchedVariantsCache[stream.url] = CachedPrefetch(parsed, System.currentTimeMillis())
            } finally {
                inFlightPrefetches.remove(stream.url)
            }
        }
    }

    fun promptDownloadFromMedia(context: Context, media: UhMediaSnapshot, pageUrl: String) {
        val rawCandidates = UhStreamCandidateCollector.collectStreamCandidates(media, pageUrl)
        if (rawCandidates.isEmpty()) {
            Toast.makeText(context, "No downloadable video or audio stream detected on this page yet", Toast.LENGTH_LONG).show()
            return
        }
        val durationSec = (media.durationMs / 1000L).coerceAtLeast(0L)
        val immediate = ArrayList<UhStreamQualityVariant>()
        val uncached = ArrayList<UhStreamQualityVariant>()
        val now = System.currentTimeMillis()
        for (c in rawCandidates) {
            if (c.kind == "hls" || c.kind == "dash") {
                val cached = if (!media.isPrivate) prefetchedVariantsCache[c.url]?.takeIf { (now - it.fetchedAtMs) < PREFETCH_TTL_MS } else null
                if (cached != null) {
                    immediate.addAll(cached.variants.ifEmpty { listOf(c) }.map { withEstimatedSize(it, durationSec) })
                } else {
                    immediate.add(withEstimatedSize(c, durationSec))
                    uncached.add(c)
                }
            } else immediate.add(withEstimatedSize(c, durationSec))
        }
        val initialMerged = mergeAndSortVariants(immediate)
        val probeId = UUID.randomUUID().toString()
        UhDownloadPromptController.requestStreamDownload(
            context = context,
            probeSessionId = probeId,
            fileName = UhStreamCandidateCollector.sanitizeVideoFileName(media.title, extensionForVariant(initialMerged.first())),
            initialVariants = initialMerged,
            isPrivate = media.isPrivate,
            pageUrl = pageUrl,
            needsAsyncProbe = uncached.isNotEmpty(),
        )
        if (uncached.isNotEmpty()) {
            ioScope.launch {
                val expanded = resolveManifests(uncached, pageUrl, durationSec, media.isPrivate)
                val ready = immediate.filter { v -> uncached.none { it.url == v.url } }
                val merged = mergeAndSortVariants(expanded + ready)
                UhDownloadPromptController.updateStreamProbeVariants(probeId, merged.ifEmpty { initialMerged })
            }
        }
    }

    internal suspend fun resolveNativeMediaForSheet(
        media: UhMediaSnapshot,
        pageUrl: String,
    ): UhExtractedMedia? = withContext(Dispatchers.IO) {
        val rawCandidates = UhStreamCandidateCollector.collectStreamCandidates(media, pageUrl)
        if (rawCandidates.isEmpty()) return@withContext null

        val durationSec = (media.durationMs / 1000L).coerceAtLeast(0L)
        val immediate = ArrayList<UhStreamQualityVariant>()
        val uncached = ArrayList<UhStreamQualityVariant>()
        val now = System.currentTimeMillis()
        for (c in rawCandidates) {
            if (c.kind == "hls" || c.kind == "dash") {
                val cached = if (!media.isPrivate) prefetchedVariantsCache[c.url]?.takeIf { (now - it.fetchedAtMs) < PREFETCH_TTL_MS } else null
                if (cached != null) {
                    immediate.addAll(cached.variants.ifEmpty { listOf(c) }.map { withEstimatedSize(it, durationSec) })
                } else {
                    uncached.add(c)
                }
            } else {
                immediate.add(withEstimatedSize(c, durationSec))
            }
        }
        val expanded = if (uncached.isNotEmpty()) {
            withTimeoutOrNull(9_000L) { resolveManifests(uncached, pageUrl, durationSec, media.isPrivate) }
                ?: uncached.map { withEstimatedSize(it, durationSec) }
        } else emptyList()

        val allVariants = (immediate + expanded)
            .distinctBy { "${it.kind}|${it.url}|${it.height}|${it.dashVideoRepId}|${it.dashAudioRepId}|${it.label}" }

        val rawAudioVariants = allVariants.filter { it.isAudioTrack }.toMutableList()
        val bestDirectAudioUrl = rawAudioVariants
            .filter { it.kind == "audio" && it.url.startsWith("http", true) }
            .maxByOrNull { it.contentLength.takeIf { c -> c > 0L } ?: it.bandwidthBps }
            ?.url.orEmpty()

        val collectedSubs = UhStreamCandidateCollector.collectAllPageAndManifestSubtitles(media, pageUrl, allVariants)

        val videoFormats = allVariants
            .filter { !it.isAudioTrack }
            .sortedWith(
                compareByDescending<UhStreamQualityVariant> { it.height }
                    .thenByDescending { it.fps }
                    .thenByDescending { it.bandwidthBps }
                    .thenByDescending { it.contentLength },
            )
            .map { rawV ->
                val v = if (rawV.isVideoOnly && rawV.pairedAudioUrl.isBlank() && bestDirectAudioUrl.isNotBlank()) {
                    rawV.copy(pairedAudioUrl = bestDirectAudioUrl)
                } else rawV
                val ext = when {
                    v.mime.equals("video/x-matroska", true) || v.formatBadge.equals("MKV", true) -> "mkv"
                    v.url.contains(".webm", true) || v.mime.contains("webm", true) -> "webm"
                    else -> "mp4"
                }
                val isEst = v.isEstimatedSize && v.contentLength > 0L
                UhExtractedFormat(
                    id = "nat_v_${v.id}",
                    label = v.label.removeSuffix(" (Muted)").trim(),
                    directUrl = v.url,
                    ext = ext,
                    mime = if (v.allAudioUrls.size > 1 || v.allAudioDashRepIds.size > 1 || collectedSubs.isNotEmpty()) {
                        "video/x-matroska"
                    } else UhMediaSelectionHelpers.mimeForExt(ext),
                    height = v.height,
                    fps = v.fps,
                    vcodecBadge = v.formatBadge,
                    bitrateBps = v.bandwidthBps,
                    sizeBytes = v.contentLength,
                    isEstimatedSize = isEst,
                    isAudioOnly = false,
                    isVideoOnly = v.isVideoOnly,
                    sourceEngine = ENGINE_TIER_STREAM,
                    httpHeaders = v.headers,
                    nativeVariant = v,
                    isSegmentedStream = v.kind == "hls" || v.kind == "dash",
                )
            }

        val audioTracks = UhStreamCandidateCollector.buildExtractedAudioTracks(rawAudioVariants, durationSec)
        if (videoFormats.isEmpty() && audioTracks.isEmpty()) return@withContext null

        val primarySource = allVariants.firstOrNull { !it.isAudioTrack } ?: allVariants.firstOrNull()
        val baseMedia = UhExtractedMedia(
            pageUrl = pageUrl,
            title = media.title.ifBlank { "Video" },
            uploader = media.artist,
            thumbnailUrl = media.artworkUrl,
            durationSec = durationSec,
            sourceEngine = ENGINE_TIER_STREAM,
            videoFormats = videoFormats,
            audioTracks = UhMediaExtractorParsers.dedupeAudioTracks(audioTracks),
            subtitleTracks = collectedSubs,
        )
        return@withContext UhMediaLinkDiscoveryHelper.probeMissingExtractedFormatSizes(baseMedia, primarySource?.headers.orEmpty())
    }

    private suspend fun resolveManifests(
        uncached: List<UhStreamQualityVariant>,
        pageUrl: String,
        durationSec: Long,
        isPrivate: Boolean,
    ): List<UhStreamQualityVariant> {
        val out = ArrayList<UhStreamQualityVariant>()
        for (manifest in uncached.take(4)) {
            val parsed = when (manifest.kind) {
                "hls" -> runCatching { UhStreamManifestParser.parseAndSizeHlsVariants(manifest, pageUrl, durationSec, probeClient) }
                    .onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                "dash" -> runCatching { UhStreamManifestParser.parseAndSizeDashManifest(manifest, pageUrl, durationSec, probeClient) }
                    .onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                else -> emptyList()
            }
            if (!isPrivate) prefetchedVariantsCache[manifest.url] = CachedPrefetch(parsed, System.currentTimeMillis())
            out.addAll(parsed.ifEmpty { listOf(manifest) }.map { withEstimatedSize(it, durationSec) })
        }
        return out
    }

    internal fun extensionForVariant(v: UhStreamQualityVariant): String = when {
        v.kind == "audio_extract" -> if (v.mime.equals("audio/x-uh-extract-opus", true) || v.formatBadge.equals("Opus", true)) "opus" else "m4a"
        v.kind == "audio" -> UhStreamCandidateCollector.extensionForUrl(v.url)
        v.mime.equals("video/x-matroska", true) || v.formatBadge.equals("MKV", true) -> "mkv"
        v.url.contains(".webm", true) || v.mime.contains("webm", true) -> "webm"
        else -> "mp4"
    }

    private fun withEstimatedSize(v: UhStreamQualityVariant, durationSec: Long): UhStreamQualityVariant {
        if (v.contentLength > 0L || v.bandwidthBps <= 0L || durationSec <= 0L) return v
        val est = UhStreamCandidateCollector.estimateBytes(v.bandwidthBps, durationSec)
        return if (est > 0L) v.copy(contentLength = est, isEstimatedSize = true) else v
    }

    private fun mergeAndSortVariants(list: List<UhStreamQualityVariant>): List<UhStreamQualityVariant> = list
        .distinctBy { "${it.kind}|${it.url}|${it.height}|${it.dashVideoRepId}|${it.dashAudioRepId}|${it.label}" }
        .sortedWith(compareBy<UhStreamQualityVariant> { if (it.isAudioTrack) 1 else 0 }.thenByDescending { it.height }.thenByDescending { it.bandwidthBps }.thenByDescending { it.contentLength })

    internal suspend fun executeStreamDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) = UhStreamDownloadEngine.executeStreamDownload(
        context, initialState, shouldUseScopedStorage, uhWriter, isCancelledOrPaused, onStateUpdate, onPostNotification, onCompleted,
    )
}
