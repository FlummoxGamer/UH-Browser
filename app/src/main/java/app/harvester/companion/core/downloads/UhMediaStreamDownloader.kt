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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import mozilla.components.browser.state.state.content.DownloadState
import okhttp3.Request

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
    val formatBadge: String = "MP4",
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
)

// --- Section: ProactiveStreamSnifferCacheAndProber ---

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

    internal fun cacheManifestText(requestedUrl: String, finalUrl: String, body: String) {
        if (body.isBlank()) return
        if (prefetchedManifestTextCache.size >= MAX_CACHE_ENTRIES) {
            prefetchedManifestTextCache.clear()
        }
        val entry = CachedManifestText(finalUrl, body, System.currentTimeMillis())
        prefetchedManifestTextCache[requestedUrl] = entry
        if (finalUrl != requestedUrl) {
            prefetchedManifestTextCache[finalUrl] = entry
        }
    }

    internal fun cachedManifestTextFor(url: String): Pair<String, String>? {
        val entry = prefetchedManifestTextCache[url] ?: return null
        if ((System.currentTimeMillis() - entry.fetchedAtMs) >= PREFETCH_TTL_MS) {
            prefetchedManifestTextCache.remove(url)
            return null
        }
        return entry.finalUrl to entry.body
    }

    private val probeClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun recordCapturedHeaders(url: String, headers: Map<String, String>) {
        if (url.isBlank() || headers.isEmpty()) return
        if (capturedHeadersCache.size >= MAX_CACHE_ENTRIES * 2) {
            capturedHeadersCache.clear()
        }
        val prev = capturedHeadersCache[url].orEmpty()
        capturedHeadersCache[url] = prev + headers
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
        if (variant.headers.isNotEmpty()) {
            recordCapturedHeaders(variant.url, variant.headers)
        }
        if (selectedTaskMetaCache.size >= MAX_CACHE_ENTRIES) {
            selectedTaskMetaCache.clear()
        }
        selectedTaskMetaCache[variant.url] = UhStreamTaskMeta(
            kind = variant.kind,
            pairedAudioUrl = variant.pairedAudioUrl,
            dashVideoRepId = variant.dashVideoRepId,
            dashAudioRepId = variant.dashAudioRepId,
            referer = variant.referer,
            headers = variant.headers,
        )
    }

    internal fun taskMetaFor(url: String): UhStreamTaskMeta? = selectedTaskMetaCache[url]

    fun isHlsStream(url: String, contentType: String? = null): Boolean {
        val lowerUrl = url.lowercase(Locale.ROOT)
        val lowerMime = contentType.orEmpty().lowercase(Locale.ROOT)
        return lowerMime.contains("mpegurl") || lowerUrl.contains(".m3u8")
    }

    fun isDashStream(url: String, contentType: String? = null): Boolean {
        val lowerUrl = url.lowercase(Locale.ROOT)
        val lowerMime = contentType.orEmpty().lowercase(Locale.ROOT)
        return lowerMime.contains("dash+xml") || lowerUrl.contains(".mpd")
    }

    fun requiresRemuxDownload(url: String, contentType: String? = null): Boolean {
        val mime = contentType.orEmpty().lowercase(Locale.ROOT)
        if (mime == "audio/x-uh-extract-m4a") return true
        val metaKind = selectedTaskMetaCache[url]?.kind
        if (metaKind == "hls" || metaKind == "dash" || metaKind == "audio_extract") return true
        return isHlsStream(url, contentType) || isDashStream(url, contentType)
    }

    fun prefetchStreamAsync(stream: UhDetectedStream) {
        if (stream.url.isBlank()) return
        if (stream.headers.isNotEmpty()) {
            recordCapturedHeaders(stream.url, stream.headers)
        }
        val kind = classifyKind(stream.url, stream.kind, stream.mime)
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
                    "hls" -> runCatching { fetchAndParseHlsVariants(baseVariant, stream.pageUrl) }.getOrDefault(emptyList())
                    "dash" -> runCatching { fetchAndParseDashVariants(baseVariant, stream.pageUrl) }.getOrDefault(emptyList())
                    else -> emptyList()
                }
                if (prefetchedVariantsCache.size >= MAX_CACHE_ENTRIES) {
                    prefetchedVariantsCache.clear()
                }
                prefetchedVariantsCache[stream.url] = CachedPrefetch(
                    variants = parsed,
                    fetchedAtMs = System.currentTimeMillis(),
                )
            } finally {
                inFlightPrefetches.remove(stream.url)
            }
        }
    }

    fun promptDownloadFromMedia(
        context: Context,
        media: UhMediaSnapshot,
        pageUrl: String,
    ) {
        val rawCandidates = collectStreamCandidates(media, pageUrl)
        val isYouTubeHost = runCatching {
            val h = URI(pageUrl).host.orEmpty().lowercase(Locale.ROOT)
            h == "youtube.com" || h.endsWith(".youtube.com") || h == "youtu.be"
        }.getOrDefault(false)
        if (rawCandidates.isEmpty()) {
            val msg = if (isYouTubeHost) {
                "YouTube protects this video from direct download. Use a supported stream or share the link instead."
            } else {
                "No downloadable video or audio stream detected on this page yet"
            }
            Toast.makeText(
                context,
                msg,
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val allRangeOnlyCiphered = isYouTubeHost && rawCandidates.all {
            it.url.contains("/videoplayback", true) &&
                (it.url.contains("s=", true) || it.url.contains("lsig=", true) || it.url.contains("c=WEB", true)) &&
                it.kind != "hls" && it.kind != "dash" && it.label.contains("(Muted)", true)
        }
        if (allRangeOnlyCiphered) {
            Toast.makeText(
                context,
                "YouTube splits or protects this video's audio/video streams; direct download may be muted or unavailable.",
                Toast.LENGTH_LONG,
            ).show()
        }

        val immediate = ArrayList<UhStreamQualityVariant>()
        val uncachedManifests = ArrayList<UhStreamQualityVariant>()
        val now = System.currentTimeMillis()
        for (c in rawCandidates) {
            if (c.kind == "hls" || c.kind == "dash") {
                val cached = prefetchedVariantsCache[c.url]
                if (cached != null && (now - cached.fetchedAtMs) < PREFETCH_TTL_MS) {
                    if (cached.variants.isNotEmpty()) immediate.addAll(cached.variants)
                    else immediate.add(c)
                } else {
                    immediate.add(c)
                    uncachedManifests.add(c)
                }
            } else {
                immediate.add(c)
            }
        }

        val initialMerged = mergeAndAppendAudioOption(immediate)
        val first = initialMerged.first()
        val cleanTitle = sanitizeVideoFileName(media.title, extensionForVariant(first))
        val probeId = UUID.randomUUID().toString()

        UhDownloadPromptController.requestStreamDownload(
            context = context,
            probeSessionId = probeId,
            fileName = cleanTitle,
            initialVariants = initialMerged,
            isPrivate = media.isPrivate,
            pageUrl = pageUrl,
            needsAsyncProbe = uncachedManifests.isNotEmpty(),
        )

        if (uncachedManifests.isNotEmpty()) {
            ioScope.launch {
                val expanded = ArrayList<UhStreamQualityVariant>()
                for (manifest in uncachedManifests.take(3)) {
                    val parsed = when (manifest.kind) {
                        "hls" -> runCatching { fetchAndParseHlsVariants(manifest, pageUrl) }.getOrDefault(emptyList())
                        "dash" -> runCatching { fetchAndParseDashVariants(manifest, pageUrl) }.getOrDefault(emptyList())
                        else -> emptyList()
                    }
                    prefetchedVariantsCache[manifest.url] = CachedPrefetch(parsed, System.currentTimeMillis())
                    if (parsed.isNotEmpty()) expanded.addAll(parsed) else expanded.add(manifest)
                }
                val alreadyReady = immediate.filter { v -> uncachedManifests.none { it.url == v.url } }
                val merged = mergeAndAppendAudioOption(expanded + alreadyReady)
                UhDownloadPromptController.updateStreamProbeVariants(
                    probeSessionId = probeId,
                    variants = merged.ifEmpty { initialMerged },
                )
            }
        }
    }

    internal fun extensionForVariant(v: UhStreamQualityVariant): String = when {
        v.kind == "audio_extract" -> "m4a"
        v.kind == "audio" -> when {
            v.url.contains(".mp3", true) || v.mime.contains("mpeg", true) -> "mp3"
            v.url.contains(".ogg", true) || v.url.contains(".opus", true) -> "ogg"
            v.url.contains(".webm", true) -> "webm"
            else -> "m4a"
        }
        v.url.contains(".webm", true) || v.mime.contains("webm", true) -> "webm"
        else -> "mp4"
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
        UhStreamDownloadEngine.executeStreamDownload(
            context = context,
            initialState = initialState,
            shouldUseScopedStorage = shouldUseScopedStorage,
            uhWriter = uhWriter,
            isCancelledOrPaused = isCancelledOrPaused,
            onStateUpdate = onStateUpdate,
            onPostNotification = onPostNotification,
            onCompleted = onCompleted,
        )
    }

    // --- Section: CandidateCollectionAndSorting ---

    private fun mergeAndAppendAudioOption(list: List<UhStreamQualityVariant>): List<UhStreamQualityVariant> {
        val sorted = list
            .distinctBy { "${it.kind}|${it.url}|${it.height}|${it.dashVideoRepId}|${it.dashAudioRepId}" }
            .sortedWith(
                compareBy<UhStreamQualityVariant> { if (it.isAudioTrack) 1 else 0 }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bandwidthBps }
                    .thenByDescending { it.contentLength },
            )
            .toMutableList()

        val hasAudio = sorted.any { it.isAudioTrack }
        val primaryVideo = sorted.firstOrNull { !it.isAudioTrack }
        if (!hasAudio && primaryVideo != null) {
            sorted.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = "Extract Audio Track",
                    url = primaryVideo.pairedAudioUrl.ifBlank { primaryVideo.url },
                    kind = "audio_extract",
                    mime = "audio/x-uh-extract-m4a",
                    referer = primaryVideo.referer,
                    headers = primaryVideo.headers,
                    dashAudioRepId = primaryVideo.dashAudioRepId,
                    formatBadge = "M4A",
                ),
            )
        }
        return sorted
    }

    private fun classifyKind(url: String, kindHint: String, mime: String): String {
        val low = url.lowercase(Locale.ROOT)
        val m = mime.lowercase(Locale.ROOT)
        return when {
            kindHint == "hls" || low.contains(".m3u8") || m.contains("mpegurl") -> "hls"
            kindHint == "dash" || low.contains(".mpd") || m.contains("dash+xml") -> "dash"
            kindHint == "audio" || m.startsWith("audio/") || low.contains(".m4a") || low.contains(".mp3") || low.contains(".ogg") -> "audio"
            else -> "video"
        }
    }

    private data class ItagSpec(
        val height: Int,
        val label: String,
        val isAudio: Boolean,
        val mime: String,
        val badge: String,
    )

    private fun parseItagSpec(itag: String): ItagSpec? = when (itag.trim()) {
        "18" -> ItagSpec(360, "360p Video", false, "video/mp4", "MP4")
        "22" -> ItagSpec(720, "720p HD Video", false, "video/mp4", "MP4")
        "37" -> ItagSpec(1080, "1080p HD Video", false, "video/mp4", "MP4")
        "134" -> ItagSpec(360, "360p Video (Muted)", false, "video/mp4", "MP4")
        "135" -> ItagSpec(480, "480p Video (Muted)", false, "video/mp4", "MP4")
        "136" -> ItagSpec(720, "720p Video (Muted)", false, "video/mp4", "MP4")
        "137" -> ItagSpec(1080, "1080p Video (Muted)", false, "video/mp4", "MP4")
        "298" -> ItagSpec(720, "720p60 Video (Muted)", false, "video/mp4", "MP4")
        "299" -> ItagSpec(1080, "1080p60 Video (Muted)", false, "video/mp4", "MP4")
        "243" -> ItagSpec(360, "360p Video (Muted)", false, "video/webm", "WEBM")
        "244" -> ItagSpec(480, "480p Video (Muted)", false, "video/webm", "WEBM")
        "247" -> ItagSpec(720, "720p Video (Muted)", false, "video/webm", "WEBM")
        "248" -> ItagSpec(1080, "1080p Video (Muted)", false, "video/webm", "WEBM")
        "271" -> ItagSpec(1440, "1440p Video (Muted)", false, "video/webm", "WEBM")
        "313" -> ItagSpec(2160, "2160p 4K (Muted)", false, "video/webm", "WEBM")
        "139" -> ItagSpec(0, "Audio Low (M4A)", true, "audio/mp4", "M4A")
        "140" -> ItagSpec(0, "Audio High (M4A)", true, "audio/mp4", "M4A")
        "141" -> ItagSpec(0, "Audio HD (M4A)", true, "audio/mp4", "M4A")
        "249" -> ItagSpec(0, "Audio Low (Opus)", true, "audio/webm", "WEBM")
        "250" -> ItagSpec(0, "Audio Med (Opus)", true, "audio/webm", "WEBM")
        "251" -> ItagSpec(0, "Audio High (Opus)", true, "audio/webm", "WEBM")
        else -> null
    }

    private fun extractQueryParam(url: String, key: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return ""
        val query = url.substring(qIdx + 1).substringBefore('#')
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq).equals(key, ignoreCase = true)) {
                return runCatching { java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault(pair.substring(eq + 1))
            }
        }
        return ""
    }

    private fun stripRangeQueryParams(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return url
        val base = url.substring(0, qIdx)
        val afterQ = url.substring(qIdx + 1)
        val hashIdx = afterQ.indexOf('#')
        val query = if (hashIdx >= 0) afterQ.substring(0, hashIdx) else afterQ
        val fragment = if (hashIdx >= 0) afterQ.substring(hashIdx) else ""
        val kept = query.split('&').filter { pair ->
            val key = pair.substringBefore('=').lowercase(Locale.ROOT)
            key.isNotBlank() && key != "range" && key != "rn" && key != "rbuf"
        }
        return if (kept.isEmpty()) base + fragment else "$base?${kept.joinToString("&")}$fragment"
    }

    private fun collectStreamCandidates(media: UhMediaSnapshot, pageUrl: String): List<UhStreamQualityVariant> {
        val out = ArrayList<UhStreamQualityVariant>()
        fun addIfHttp(
            url: String,
            kindHint: String,
            referer: String,
            mime: String,
            itagHint: String,
            contentLength: Long,
            headers: Map<String, String>,
        ) {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
            val isVp = url.contains("/videoplayback", ignoreCase = true)
            val normalizedUrl = if (isVp) stripRangeQueryParams(url) else url
            if (headers.isNotEmpty()) {
                recordCapturedHeaders(url, headers)
                if (normalizedUrl != url) recordCapturedHeaders(normalizedUrl, headers)
            }
            val itag = itagHint.ifBlank { if (isVp) extractQueryParam(normalizedUrl, "itag") else "" }
            val itagSpec = if (itag.isNotBlank()) parseItagSpec(itag) else null
            val urlMime = if (isVp) extractQueryParam(normalizedUrl, "mime") else ""
            val resolvedMime = mime.ifBlank { urlMime }.ifBlank { itagSpec?.mime.orEmpty() }
            val clen = if (isVp) extractQueryParam(normalizedUrl, "clen").toLongOrNull() ?: 0L else 0L
            val resolvedLength = maxOf(contentLength, clen)

            val kind = when {
                itagSpec?.isAudio == true -> "audio"
                itagSpec != null -> "video"
                else -> classifyKind(url, kindHint, resolvedMime)
            }
            val badge = when {
                itagSpec != null -> itagSpec.badge
                kind == "hls" -> "HLS"
                kind == "dash" -> "DASH"
                kind == "audio" -> extensionForUrl(url).uppercase(Locale.ROOT)
                else -> if (url.contains(".webm", true) || resolvedMime.contains("webm", true)) "WEBM" else "MP4"
            }
            val label = when {
                itagSpec != null -> itagSpec.label
                kind == "hls" -> "Adaptive Video Stream"
                kind == "dash" -> "Adaptive Video Stream"
                kind == "audio" -> "Original Audio"
                url.contains("2160", true) -> "2160p Video"
                url.contains("1080", true) -> "1080p Video"
                url.contains("720", true) -> "720p Video"
                url.contains("480", true) -> "480p Video"
                else -> if (media.videoHeight > 0) "${media.videoHeight}p Video" else "Original Video"
            }
            val resolvedHeight = when {
                itagSpec != null -> itagSpec.height
                kind == "video" -> media.videoHeight
                else -> 0
            }
            out.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    url = normalizedUrl,
                    height = resolvedHeight,
                    kind = kind,
                    mime = when (kind) {
                        "hls" -> "application/vnd.apple.mpegurl"
                        "dash" -> "application/dash+xml"
                        "audio" -> resolvedMime.ifBlank { "audio/mp4" }
                        else -> resolvedMime.ifBlank { if (badge == "WEBM") "video/webm" else "video/mp4" }
                    },
                    referer = referer.ifBlank { pageUrl },
                    headers = headers,
                    contentLength = resolvedLength,
                    formatBadge = badge,
                ),
            )
        }

        if (media.streamUrl.isNotBlank()) {
            addIfHttp(media.streamUrl, "", pageUrl, "", "", 0L, capturedHeadersFor(media.streamUrl))
        }
        media.detectedStreams.asReversed().forEach { s ->
            addIfHttp(s.url, s.kind, s.referer, s.mime, s.itag, s.contentLength, s.headers)
        }
        return out
            .sortedByDescending { it.contentLength }
            .distinctBy { v ->
                if (v.url.contains("/videoplayback", ignoreCase = true)) {
                    val it = extractQueryParam(v.url, "itag")
                    val id = extractQueryParam(v.url, "id")
                    if (it.isNotBlank()) "vp|$id|$it" else v.url
                } else {
                    v.url
                }
            }
    }

    private fun extensionForUrl(url: String): String = when {
        url.contains(".mp3", true) -> "mp3"
        url.contains(".ogg", true) || url.contains(".opus", true) -> "ogg"
        url.contains(".webm", true) -> "webm"
        else -> "m4a"
    }

    // --- Section: HlsAndDashManifestParsers ---

    internal fun parseHlsMasterPlaylistText(
        masterUrl: String,
        playlistText: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
    ): List<UhStreamQualityVariant> {
        val lines = playlistText.replace("\r\n", "\n").split('\n')
        val out = ArrayList<UhStreamQualityVariant>()
        val audioGroups = LinkedHashMap<String, String>()
        var defaultAudioUrl = ""

        // Pass 1: Collect #EXT-X-MEDIA audio renditions and group mappings
        for (raw in lines) {
            val line = raw.trim()
            if (!line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) ||
                !line.contains("TYPE=AUDIO", ignoreCase = true)
            ) {
                continue
            }
            val uri = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
            val resolved = uri?.let { resolveRelativeUrl(masterUrl, it) } ?: continue
            val groupId = Regex("""GROUP-ID="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1).orEmpty()
            val name = Regex("""NAME="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                .orEmpty().ifBlank { "Audio Track" }
            val isDefault = line.contains("DEFAULT=YES", ignoreCase = true)
            if (groupId.isNotBlank() && (!audioGroups.containsKey(groupId) || isDefault)) {
                audioGroups[groupId] = resolved
            }
            if (defaultAudioUrl.isBlank() || isDefault) defaultAudioUrl = resolved
            if (headers.isNotEmpty()) recordCapturedHeaders(resolved, headers)
            out.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = name,
                    url = resolved,
                    kind = "audio_extract",
                    mime = "audio/x-uh-extract-m4a",
                    referer = referer,
                    headers = headers,
                    formatBadge = "M4A",
                ),
            )
        }

        // Pass 2: Collect #EXT-X-STREAM-INF video variants with paired audio track URL
        var pendingInf: String? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                pendingInf = line
            } else if (pendingInf != null && !line.startsWith('#')) {
                val attrs = pendingInf
                pendingInf = null
                val resolvedUrl = resolveRelativeUrl(masterUrl, line) ?: continue
                if (headers.isNotEmpty()) recordCapturedHeaders(resolvedUrl, headers)
                val bw = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(attrs)
                val width = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val height = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                val name = Regex("""NAME="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                val audioGroup = Regex("""AUDIO="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                val pairedAudio = audioGroups[audioGroup] ?: defaultAudioUrl
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = buildQualityLabel(height, name, "HLS Video"),
                        url = resolvedUrl,
                        width = width,
                        height = height,
                        bandwidthBps = bw,
                        kind = "hls",
                        mime = "application/vnd.apple.mpegurl",
                        referer = referer,
                        headers = headers,
                        pairedAudioUrl = pairedAudio,
                        formatBadge = "HLS",
                    ),
                )
            }
        }
        return out
    }

    internal fun parseDashManifestText(
        manifestUrl: String,
        mpdXml: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
    ): List<UhStreamQualityVariant> {
        if (mpdXml.contains("<ContentProtection", ignoreCase = true) &&
            (mpdXml.contains("cenc", true) || mpdXml.contains("edef8ba9", true) || mpdXml.contains("widevine", true))
        ) {
            return emptyList()
        }
        val audioCandidates = ArrayList<UhStreamQualityVariant>()
        val videoCandidates = ArrayList<UhStreamQualityVariant>()
        val adaptRegex = Regex("""<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>""", RegexOption.IGNORE_CASE)
        val repRegex = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
        val adaptMatches = adaptRegex.findAll(mpdXml).toList()
        val blocks = if (adaptMatches.isNotEmpty()) {
            adaptMatches.map { it.groupValues[1] to it.groupValues[2] }
        } else {
            listOf("" to mpdXml)
        }

        for ((adaptAttrs, adaptBody) in blocks) {
            val adaptMime = Regex("""mimeType="([^"]+)"""", RegexOption.IGNORE_CASE).find(adaptAttrs)?.groupValues?.getOrNull(1).orEmpty()
            val adaptType = Regex("""contentType="([^"]+)"""", RegexOption.IGNORE_CASE).find(adaptAttrs)?.groupValues?.getOrNull(1).orEmpty()
            for (m in repRegex.findAll(adaptBody)) {
                val attrs = m.groupValues[1]
                val body = m.groupValues[2]
                val repId = Regex("""id="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                val bw = Regex("""bandwidth="(\d+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val w = Regex("""width="(\d+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val h = Regex("""height="(\d+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val mime = Regex("""mimeType="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1).orEmpty().ifBlank { adaptMime }
                val baseUrlRaw = Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE).find(body)?.groupValues?.getOrNull(1)?.trim()
                val hasTemplate = body.contains("<SegmentTemplate", true) || adaptBody.contains("<SegmentTemplate", true)
                val targetUrl = if (!hasTemplate && baseUrlRaw != null) {
                    resolveRelativeUrl(manifestUrl, baseUrlRaw.replace("&amp;", "&")) ?: manifestUrl
                } else {
                    manifestUrl
                }
                if (headers.isNotEmpty()) recordCapturedHeaders(targetUrl, headers)
                val isDirectBase = !hasTemplate && baseUrlRaw != null && !targetUrl.contains(".mpd", true)
                val isAudio = mime.startsWith("audio/", true) || adaptType.equals("audio", true) || (h == 0 && w == 0 && bw in 1L..320_000L)
                if (isAudio) {
                    audioCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = if (bw > 0) "Audio Track (${bw / 1000L} kbps)" else "Audio Track",
                            url = targetUrl,
                            bandwidthBps = bw,
                            kind = if (isDirectBase) "audio" else "audio_extract",
                            mime = if (isDirectBase) mime.ifBlank { "audio/mp4" } else "audio/x-uh-extract-m4a",
                            referer = referer,
                            headers = headers,
                            dashAudioRepId = repId,
                            formatBadge = if (mime.contains("webm", true)) "WEBM" else "M4A",
                        ),
                    )
                } else if (h > 0 || isDirectBase) {
                    videoCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = buildQualityLabel(h, "", "DASH Video"),
                            url = targetUrl,
                            width = w,
                            height = h,
                            bandwidthBps = bw,
                            kind = if (isDirectBase) "video" else "dash",
                            mime = if (isDirectBase) mime.ifBlank { "video/mp4" } else "application/dash+xml",
                            referer = referer,
                            headers = headers,
                            dashVideoRepId = repId,
                            formatBadge = if (isDirectBase) (if (mime.contains("webm", true)) "WEBM" else "MP4") else "DASH",
                        ),
                    )
                }
            }
        }

        val bestAudio = audioCandidates.maxByOrNull { it.bandwidthBps }
        val pairedVideos = videoCandidates.map { v ->
            if (bestAudio != null && v.url != bestAudio.url) {
                v.copy(
                    url = manifestUrl,
                    kind = "dash",
                    mime = "application/dash+xml",
                    dashAudioRepId = bestAudio.dashAudioRepId,
                    pairedAudioUrl = bestAudio.url,
                    formatBadge = "DASH",
                )
            } else {
                v
            }
        }
        return (pairedVideos + audioCandidates).distinctBy { "${it.height}_${it.kind}_${it.url}_${it.dashVideoRepId}_${it.dashAudioRepId}" }
    }

    private fun buildQualityLabel(height: Int, name: String, fallback: String): String = when {
        height > 0 -> "${height}p"
        name.isNotBlank() -> name
        else -> fallback
    }

    private fun fetchAndParseHlsVariants(hls: UhStreamQualityVariant, pageUrl: String): List<UhStreamQualityVariant> {
        val hdrs = hls.headers.ifEmpty { capturedHeadersFor(hls.url) }
        val req = buildHttpRequest(hls.url, hls.referer.ifBlank { pageUrl }, hdrs)
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty()
            cacheManifestText(hls.url, finalUrl, body)
            if (!body.contains("#EXT-X-STREAM-INF", ignoreCase = true) &&
                !body.contains("#EXT-X-MEDIA:", ignoreCase = true)
            ) {
                return emptyList()
            }
            return parseHlsMasterPlaylistText(finalUrl, body, hls.referer.ifBlank { pageUrl }, hdrs)
        }
    }

    private fun fetchAndParseDashVariants(dash: UhStreamQualityVariant, pageUrl: String): List<UhStreamQualityVariant> {
        val hdrs = dash.headers.ifEmpty { capturedHeadersFor(dash.url) }
        val req = buildHttpRequest(dash.url, dash.referer.ifBlank { pageUrl }, hdrs)
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty()
            cacheManifestText(dash.url, finalUrl, body)
            if (!body.contains("<MPD", ignoreCase = true)) return emptyList()
            return parseDashManifestText(finalUrl, body, dash.referer.ifBlank { pageUrl }, hdrs)
        }
    }

    private fun sanitizeVideoFileName(title: String, ext: String): String {
        val cleaned = title
            .replace(Regex("""[\\/:*?"<>|]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(80)
            .ifBlank { "video_${System.currentTimeMillis()}" }
        return if (cleaned.endsWith(".$ext", ignoreCase = true)) cleaned else "$cleaned.$ext"
    }

    private fun resolveRelativeUrl(baseUrl: String, rel: String): String? =
        runCatching { URI(baseUrl).resolve(rel.trim()).toString() }.getOrNull()

    private fun buildHttpRequest(
        url: String,
        referer: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val merged = capturedHeadersFor(url) + extraHeaders
        val ua = merged.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: UhHttpClient.DEFAULT_USER_AGENT
        val builder = Request.Builder().url(url).get().header("User-Agent", ua)
        val effectiveReferer = merged.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?: referer?.takeIf { it.isNotBlank() }
        effectiveReferer?.let { builder.header("Referer", it) }
        merged.forEach { (k, v) ->
            if (!k.equals("User-Agent", true) && !k.equals("Referer", true) && v.isNotBlank()) {
                builder.header(k, v)
            }
        }
        return builder.build()
    }
}
