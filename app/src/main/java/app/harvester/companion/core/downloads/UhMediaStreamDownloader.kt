package app.harvester.companion.core.downloads

import android.content.Context
import android.widget.Toast
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.media.UhDetectedStream
import app.harvester.companion.media.UhMediaSnapshot
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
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
)

// --- Section: ProactiveStreamSnifferCacheAndProber ---

object UhMediaStreamDownloader {

    private const val MAX_CACHE_ENTRIES = 64
    private const val PREFETCH_TTL_MS = 10 * 60 * 1000L

    private data class CachedPrefetch(
        val variants: List<UhStreamQualityVariant>,
        val fetchedAtMs: Long,
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val capturedHeadersCache = ConcurrentHashMap<String, Map<String, String>>()
    private val prefetchedVariantsCache = ConcurrentHashMap<String, CachedPrefetch>()
    private val inFlightPrefetches = ConcurrentHashMap.newKeySet<String>()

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
        return isHlsStream(url, contentType) || isDashStream(url, contentType)
    }

    /**
     * Proactively parses detected HLS/DASH manifests in the background while the video plays
     * so tapping Download renders all resolutions & audio choices instantaneously.
     */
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
        if (rawCandidates.isEmpty()) {
            Toast.makeText(
                context,
                "No downloadable MP4, WebM, HLS, or DASH stream found yet",
                Toast.LENGTH_SHORT,
            ).show()
            return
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

    private fun mergeAndAppendAudioOption(list: List<UhStreamQualityVariant>): List<UhStreamQualityVariant> {
        val sorted = list
            .distinctBy { "${it.kind}|${it.url}|${it.height}" }
            .sortedWith(
                compareBy<UhStreamQualityVariant> { if (it.kind == "audio" || it.kind == "audio_extract") 1 else 0 }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bandwidthBps },
            )
            .toMutableList()
        val hasAudio = sorted.any { it.kind == "audio" || it.kind == "audio_extract" }
        val primaryVideo = sorted.firstOrNull { it.kind == "video" || it.kind == "hls" || it.kind == "dash" }
        if (!hasAudio && primaryVideo != null) {
            sorted.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = "Audio Only • M4A",
                    url = primaryVideo.url,
                    kind = "audio_extract",
                    mime = "audio/x-uh-extract-m4a",
                    referer = primaryVideo.referer,
                    headers = primaryVideo.headers,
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
            kindHint == "audio" || m.startsWith("audio/") || low.contains(".m4a") || low.contains(".mp3") -> "audio"
            else -> "video"
        }
    }

    private fun collectStreamCandidates(media: UhMediaSnapshot, pageUrl: String): List<UhStreamQualityVariant> {
        val out = ArrayList<UhStreamQualityVariant>()
        fun addIfHttp(url: String, kindHint: String, referer: String, mime: String, headers: Map<String, String>) {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
            if (headers.isNotEmpty()) recordCapturedHeaders(url, headers)
            val kind = classifyKind(url, kindHint, mime)
            val label = when {
                kind == "hls" -> "HLS Stream (Auto)"
                kind == "dash" -> "DASH Stream (Auto)"
                kind == "audio" -> "Audio Track (${extensionForUrl(url).uppercase(Locale.ROOT)})"
                url.contains("2160", true) -> "2160p Video"
                url.contains("1080", true) -> "1080p Video"
                url.contains("720", true) -> "720p Video"
                url.contains("480", true) -> "480p Video"
                url.contains(".webm", true) || mime.contains("webm", true) -> "WebM Video"
                else -> "Original Video (${if (media.videoHeight > 0) "${media.videoHeight}p" else "Direct"})"
            }
            out.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    url = url,
                    height = if (kind == "video") media.videoHeight else 0,
                    kind = kind,
                    mime = when (kind) {
                        "hls" -> "application/vnd.apple.mpegurl"
                        "dash" -> "application/dash+xml"
                        "audio" -> mime.ifBlank { "audio/mp4" }
                        else -> mime.ifBlank { if (url.contains(".webm", true)) "video/webm" else "video/mp4" }
                    },
                    referer = referer.ifBlank { pageUrl },
                    headers = headers,
                ),
            )
        }

        if (media.streamUrl.isNotBlank()) {
            addIfHttp(media.streamUrl, "", pageUrl, "", capturedHeadersFor(media.streamUrl))
        }
        media.detectedStreams.asReversed().forEach { s ->
            addIfHttp(s.url, s.kind, s.referer, s.mime, s.headers)
        }
        return out.distinctBy { it.url }
    }

    private fun extensionForUrl(url: String): String = when {
        url.contains(".mp3", true) -> "mp3"
        url.contains(".ogg", true) -> "ogg"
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
        var pendingInf: String? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) && line.contains("TYPE=AUDIO", ignoreCase = true)) {
                val uri = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                val resolved = uri?.let { resolveRelativeUrl(masterUrl, it) }
                if (resolved != null) {
                    val name = Regex("""NAME="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                        .orEmpty().ifBlank { "Audio" }
                    if (headers.isNotEmpty()) recordCapturedHeaders(resolved, headers)
                    out.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = "Audio Only • $name (M4A)",
                            url = resolved,
                            kind = "audio_extract",
                            mime = "audio/x-uh-extract-m4a",
                            referer = referer,
                            headers = headers,
                        ),
                    )
                }
            } else if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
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
                val name = Regex("""NAME="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                val label = buildQualityLabel(height, name, bw, "HLS Variant")
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = label,
                        url = resolvedUrl,
                        width = width,
                        height = height,
                        bandwidthBps = bw,
                        kind = "hls",
                        mime = "application/vnd.apple.mpegurl",
                        referer = referer,
                        headers = headers,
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
        // Skip DRM-encrypted MPD manifests cleanly.
        if (mpdXml.contains("<ContentProtection", ignoreCase = true) &&
            (mpdXml.contains("cenc", true) || mpdXml.contains("edef8ba9", true) || mpdXml.contains("widevine", true))
        ) {
            return emptyList()
        }
        val out = ArrayList<UhStreamQualityVariant>()
        val repRegex = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
        for (m in repRegex.findAll(mpdXml)) {
            val attrs = m.groupValues[1]
            val body = m.groupValues[2]
            val bw = Regex("""bandwidth="(\d+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val w = Regex("""width="(\d+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val h = Regex("""height="(\d+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val mime = Regex("""mimeType="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            val baseUrlMatch = Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE).find(body)?.groupValues?.getOrNull(1)?.trim()
            val targetUrl = baseUrlMatch?.let { resolveRelativeUrl(manifestUrl, it) } ?: manifestUrl
            if (headers.isNotEmpty()) recordCapturedHeaders(targetUrl, headers)

            val isDirectBase = baseUrlMatch != null && !targetUrl.contains(".mpd", true)
            val isAudio = mime.startsWith("audio/", true) || (h == 0 && w == 0 && bw in 1L..260_000L)
            if (isAudio) {
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = "Audio Only • ${if (bw > 0) "${bw / 1000L} kbps" else "M4A"}",
                        url = targetUrl,
                        bandwidthBps = bw,
                        kind = if (isDirectBase) "audio" else "audio_extract",
                        mime = if (isDirectBase) mime.ifBlank { "audio/mp4" } else "audio/x-uh-extract-m4a",
                        referer = referer,
                        headers = headers,
                    ),
                )
            } else if (h > 0 || isDirectBase) {
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = buildQualityLabel(h, "", bw, "DASH Video"),
                        url = targetUrl,
                        width = w,
                        height = h,
                        bandwidthBps = bw,
                        kind = if (isDirectBase) "video" else "dash",
                        mime = if (isDirectBase) mime.ifBlank { "video/mp4" } else "application/dash+xml",
                        referer = referer,
                        headers = headers,
                    ),
                )
            }
        }
        return out.distinctBy { "${it.height}_${it.kind}_${it.url}" }
    }

    private fun buildQualityLabel(height: Int, name: String, bw: Long, fallback: String): String {
        val parts = buildList {
            when {
                height > 0 -> add("${height}p")
                name.isNotBlank() -> add(name)
                else -> add(fallback)
            }
            if (bw > 0L) {
                val mbps = bw / 1_000_000.0
                add(if (mbps >= 1.0) String.format(Locale.US, "%.1f Mbps", mbps) else "${bw / 1000L} kbps")
            }
        }
        return parts.joinToString(" • ")
    }

    private fun fetchAndParseHlsVariants(hls: UhStreamQualityVariant, pageUrl: String): List<UhStreamQualityVariant> {
        val hdrs = hls.headers.ifEmpty { capturedHeadersFor(hls.url) }
        val req = buildHttpRequest(hls.url, hls.referer.ifBlank { pageUrl }, null, hdrs)
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            if (!body.contains("#EXT-X-STREAM-INF", ignoreCase = true) &&
                !body.contains("#EXT-X-MEDIA:", ignoreCase = true)
            ) {
                return emptyList()
            }
            return parseHlsMasterPlaylistText(resp.request.url.toString(), body, hls.referer.ifBlank { pageUrl }, hdrs)
        }
    }

    private fun fetchAndParseDashVariants(dash: UhStreamQualityVariant, pageUrl: String): List<UhStreamQualityVariant> {
        val hdrs = dash.headers.ifEmpty { capturedHeadersFor(dash.url) }
        val req = buildHttpRequest(dash.url, dash.referer.ifBlank { pageUrl }, null, hdrs)
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            if (!body.contains("<MPD", ignoreCase = true)) return emptyList()
            return parseDashManifestText(resp.request.url.toString(), body, dash.referer.ifBlank { pageUrl }, hdrs)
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
        runCatching { URI(baseUrl).resolve(rel).toString() }.getOrNull()

    private fun buildHttpRequest(
        url: String,
        referer: String?,
        userAgent: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val merged = capturedHeadersFor(url) + extraHeaders
        val ua = merged.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: userAgent?.takeIf { it.isNotBlank() }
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

    // --- Section: RemuxAndAudioExtractionExecution ---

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
        val isAudioOnly = initialState.contentType.equals("audio/x-uh-extract-m4a", ignoreCase = true)
        val outMime = if (isAudioOnly) "audio/mp4" else "video/mp4"
        val outExt = if (isAudioOnly) "m4a" else "mp4"
        val workDir = File(context.cacheDir, "uh_stream_${initialState.id.take(12)}")
        workDir.mkdirs()
        var latestState = initialState.copy(
            contentType = outMime,
            status = DownloadState.Status.DOWNLOADING,
            response = null,
        )
        try {
            val capturedHdrs = capturedHeadersFor(initialState.url)
            val outputFile = File(workDir, "remuxed.$outExt")
            val remuxInputSpec: String = if (!isAudioOnly && isHlsStream(initialState.url, initialState.contentType)) {
                val playlistInfo = resolveMediaPlaylist(initialState.url, initialState.referrerUrl, initialState.userAgent, capturedHdrs)
                    ?: throw IOException("Unable to read HLS playlist")
                val hasAesKey = playlistInfo.text.contains("#EXT-X-KEY", ignoreCase = true)
                val segments = parseSegmentUrls(playlistInfo.finalUrl, playlistInfo.text)
                if (hasAesKey || segments.isEmpty()) {
                    playlistInfo.finalUrl
                } else {
                    downloadSegmentsToLocalPlaylist(
                        workDir = workDir,
                        playlistInfo = playlistInfo,
                        referer = initialState.referrerUrl,
                        userAgent = initialState.userAgent,
                        extraHeaders = capturedHdrs,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = { copied, estTotal, segIdx ->
                            latestState = latestState.copy(
                                currentBytesCopied = copied,
                                contentLength = estTotal.coerceAtLeast(copied),
                                status = DownloadState.Status.DOWNLOADING,
                            )
                            onStateUpdate(latestState)
                            if (segIdx % 3 == 0) onPostNotification(latestState, false)
                        },
                    )
                }
            } else {
                initialState.url
            }

            if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled stream download")

            val cmdArgs = buildFfmpegArgs(
                inputSpec = remuxInputSpec,
                outputFile = outputFile,
                isAudioOnly = isAudioOnly,
                referer = initialState.referrerUrl,
                userAgent = initialState.userAgent,
                capturedHeaders = capturedHdrs,
                useAdtsBsf = !isAudioOnly,
            )
            var session = FFmpegKit.executeWithArguments(cmdArgs)
            if (!ReturnCode.isSuccess(session.returnCode) || !outputFile.exists() || outputFile.length() <= 0L) {
                val retryArgs = buildFfmpegArgs(
                    inputSpec = remuxInputSpec,
                    outputFile = outputFile,
                    isAudioOnly = isAudioOnly,
                    referer = initialState.referrerUrl,
                    userAgent = initialState.userAgent,
                    capturedHeaders = capturedHdrs,
                    useAdtsBsf = false,
                    reencodeAudio = isAudioOnly,
                )
                session = FFmpegKit.executeWithArguments(retryArgs)
                if (!ReturnCode.isSuccess(session.returnCode) || !outputFile.exists() || outputFile.length() <= 0L) {
                    throw IOException("Stream remux failed: ${session.failStackTrace ?: session.output?.takeLast(180)}")
                }
            }

            val finalSize = outputFile.length()
            val finalState = latestState.copy(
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
                outputFile.inputStream().use { input -> input.copyTo(outStream, bufferSize = 64 * 1024) }
                outStream.flush()
            }
            onCompleted(finalState, finalSize)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun buildFfmpegArgs(
        inputSpec: String,
        outputFile: File,
        isAudioOnly: Boolean,
        referer: String?,
        userAgent: String?,
        capturedHeaders: Map<String, String>,
        useAdtsBsf: Boolean,
        reencodeAudio: Boolean = false,
    ): Array<String> = buildList {
        add("-y")
        add("-allowed_extensions")
        add("ALL")
        add("-protocol_whitelist")
        add("file,http,https,tcp,tls,crypto")
        if (inputSpec.startsWith("http://", true) || inputSpec.startsWith("https://", true)) {
            val ua = capturedHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                ?: userAgent?.takeIf { it.isNotBlank() }
                ?: UhHttpClient.DEFAULT_USER_AGENT
            add("-user_agent")
            add(ua)
            val hdrString = buildString {
                val ref = capturedHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: referer
                ref?.takeIf { it.isNotBlank() }?.let { append("Referer: $it\r\n") }
                capturedHeaders.forEach { (k, v) ->
                    if (!k.equals("User-Agent", true) && !k.equals("Referer", true) && v.isNotBlank()) {
                        append("$k: $v\r\n")
                    }
                }
            }
            if (hdrString.isNotBlank()) {
                add("-headers")
                add(hdrString)
            }
        }
        add("-i")
        add(inputSpec)
        if (isAudioOnly) {
            add("-vn")
            if (reencodeAudio) {
                add("-c:a"); add("aac"); add("-b:a"); add("192k")
            } else {
                add("-c:a"); add("copy")
            }
        } else {
            add("-c")
            add("copy")
            if (useAdtsBsf) {
                add("-bsf:a")
                add("aac_adtstoasc")
            }
        }
        add("-movflags")
        add("+faststart")
        add(outputFile.absolutePath)
    }.toTypedArray()

    private data class ResolvedPlaylist(val finalUrl: String, val text: String)

    private fun resolveMediaPlaylist(
        url: String,
        referer: String?,
        userAgent: String?,
        extraHeaders: Map<String, String>,
    ): ResolvedPlaylist? {
        probeClient.newCall(buildHttpRequest(url, referer, userAgent, extraHeaders)).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            val finalUrl = resp.request.url.toString()
            if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                val variants = parseHlsMasterPlaylistText(finalUrl, body, referer.orEmpty(), extraHeaders)
                val best = variants.firstOrNull { it.kind == "hls" } ?: return null
                return resolveMediaPlaylist(best.url, referer, userAgent, extraHeaders)
            }
            return ResolvedPlaylist(finalUrl, body)
        }
    }

    private fun parseSegmentUrls(baseUrl: String, playlistText: String): List<String> {
        val out = ArrayList<String>()
        playlistText.replace("\r\n", "\n").split('\n').forEach { line ->
            val t = line.trim()
            if (t.isNotEmpty() && !t.startsWith('#')) {
                resolveRelativeUrl(baseUrl, t)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun downloadSegmentsToLocalPlaylist(
        workDir: File,
        playlistInfo: ResolvedPlaylist,
        referer: String?,
        userAgent: String?,
        extraHeaders: Map<String, String>,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long, Int) -> Unit,
    ): String {
        val segments = parseSegmentUrls(playlistInfo.finalUrl, playlistInfo.text)
        val totalSeg = segments.size.coerceAtLeast(1)
        val rewritten = ArrayList<String>(segments.size + 16)
        val mapUrlToLocal = LinkedHashMap<String, String>()
        var copiedBytes = 0L
        var segIndex = 0
        for (rawLine in playlistInfo.text.replace("\r\n", "\n").split('\n')) {
            if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled HLS download")
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                val mapUri = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE).find(trimmed)?.groupValues?.getOrNull(1)
                val resolvedMap = mapUri?.let { resolveRelativeUrl(playlistInfo.finalUrl, it) }
                if (resolvedMap != null) {
                    val localName = "init_map.mp4"
                    downloadSingleBinary(resolvedMap, referer, userAgent, extraHeaders, File(workDir, localName))
                    rewritten.add(trimmed.replace(mapUri, localName))
                    continue
                }
            }
            if (!trimmed.startsWith('#')) {
                val segUrl = resolveRelativeUrl(playlistInfo.finalUrl, trimmed)
                if (segUrl != null) {
                    val localSeg = mapUrlToLocal.getOrPut(segUrl) {
                        val fname = String.format(Locale.US, "seg_%05d.ts", segIndex++)
                        copiedBytes += downloadSingleBinary(segUrl, referer, userAgent, extraHeaders, File(workDir, fname))
                        val estTotal = ((copiedBytes.toDouble() / segIndex.coerceAtLeast(1)) * totalSeg).roundToInt().toLong()
                        onProgress(copiedBytes, estTotal, segIndex)
                        fname
                    }
                    rewritten.add(localSeg)
                    continue
                }
            }
            rewritten.add(trimmed)
        }
        val localPlaylist = File(workDir, "local.m3u8")
        localPlaylist.writeText(rewritten.joinToString("\n"))
        return localPlaylist.absolutePath
    }

    private fun downloadSingleBinary(
        url: String,
        referer: String?,
        userAgent: String?,
        extraHeaders: Map<String, String>,
        outFile: File,
    ): Long {
        probeClient.newCall(buildHttpRequest(url, referer, userAgent, extraHeaders)).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Segment HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty segment")
            var written = 0L
            body.byteStream().use { input ->
                outFile.outputStream().use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                        written += n
                    }
                    output.flush()
                }
            }
            return written
        }
    }
}
