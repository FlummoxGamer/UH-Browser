package app.harvester.companion.core.downloads

import android.content.Context
import android.webkit.MimeTypeMap
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.media.UhMediaController
import app.harvester.companion.media.UhMediaSnapshot
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import mozilla.components.browser.state.state.content.DownloadState
import okhttp3.Request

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
    val extractedMedia: UhExtractedMedia? = null,
    val directAssets: List<DiscoveredDirectAsset> = emptyList(),
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

// --- Section: LinkProbeSessionStore ---

/**
 * Session-retained media & universal link prober.
 * Supports streaming/video pages via [UhMediaExtractorEngine] as well as direct video, audio,
 * image, document, and generic file links + HTML page discovery.
 * Results stay pinned in memory until manually cleared or the app process restarts.
 */
internal object UhMediaDownloaderSessionStore {

    private const val MAX_HTML_PEEK_BYTES = 524_288
    private const val MAX_CARDS = 24
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _cards = MutableStateFlow<List<ProbedLinkCard>>(emptyList())
    val cards: StateFlow<List<ProbedLinkCard>> = _cards.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanningUrl = MutableStateFlow("")
    val scanningUrl: StateFlow<String> = _scanningUrl.asStateFlow()

    @Volatile
    private var activeScanJob: Job? = null

    private val probeClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "flv", "ts", "m3u8", "mpd", "3gp")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "weba", "mka", "wma")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "heic", "heif", "svg", "ico")
    private val DOC_EXTS = setOf(
        "pdf", "zip", "rar", "7z", "tar", "gz", "apk", "xapk", "doc", "docx",
        "xls", "xlsx", "ppt", "pptx", "epub", "mobi", "txt", "csv", "json", "xml",
        "exe", "dmg", "iso", "bin",
    )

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
    ) {
        val cleanUrl = normalizeInputUrl(rawInput) ?: return
        val appCtx = context.applicationContext
        activeScanJob?.cancel()
        _isScanning.value = true
        _scanningUrl.value = cleanUrl

        activeScanJob = probeScope.launch {
            try {
                val card = executeProbe(
                    context = appCtx,
                    cleanUrl = cleanUrl,
                    isPrivate = isPrivate,
                    headers = headers,
                    forceRefresh = forceRefresh,
                )
                upsertCard(card)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                UHLog.w("media_dl", "Link prober failed cleanly for $cleanUrl: ${t.message}")
                upsertCard(
                    ProbedLinkCard(
                        id = UUID.randomUUID().toString(),
                        inputUrl = cleanUrl,
                        resolvedUrl = cleanUrl,
                        title = hostOf(cleanUrl).ifBlank { cleanUrl },
                        subtitle = cleanUrl,
                        thumbnailUrl = "",
                        sourceBadge = "Scan failed",
                        isPrivate = isPrivate,
                        errorMessage = t.message ?: "Could not scan link",
                    ),
                )
            } finally {
                _isScanning.value = false
                _scanningUrl.value = ""
            }
        }
    }

    fun removeCard(id: String) {
        _cards.value = _cards.value.filterNot { it.id == id }
    }

    fun clearAll() {
        activeScanJob?.cancel()
        _isScanning.value = false
        _scanningUrl.value = ""
        _cards.value = emptyList()
    }

    fun clearPrivateCards() {
        _cards.value = _cards.value.filterNot { it.isPrivate }
    }

    private fun upsertCard(card: ProbedLinkCard) {
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(card.inputUrl)
        val filtered = _cards.value.filterNot {
            UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.inputUrl) == key
        }
        _cards.value = (listOf(card) + filtered).take(MAX_CARDS)
    }

    private data class HttpInspection(
        val finalUrl: String,
        val contentType: String,
        val contentLength: Long,
        val dispositionName: String,
        val htmlSnippet: String,
    )

    private suspend fun executeProbe(
        context: Context,
        cleanUrl: String,
        isPrivate: Boolean,
        headers: Map<String, String>,
        forceRefresh: Boolean,
    ): ProbedLinkCard = coroutineScope {
        val inspected = runCatching { inspectHttpUrl(cleanUrl, headers) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        val effectiveUrl = inspected?.finalUrl?.takeIf { it.startsWith("http", true) } ?: cleanUrl
        val mime = inspected?.contentType?.lowercase(Locale.ROOT).orEmpty()
        val isStreamManifest = mime.contains("mpegurl") || mime.contains("dash+xml") ||
            extFromUrl(effectiveUrl) in setOf("m3u8", "mpd")

        if (inspected != null && mime.isNotBlank() && !isHtmlMime(mime) && !isStreamManifest) {
            val fileName = resolveFileName(effectiveUrl, inspected.dispositionName, mime)
            val ext = fileName.substringAfterLast('.', extFromMime(mime)).lowercase(Locale.ROOT)
            val cat = classifyAsset(ext, mime)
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
                id = UUID.randomUUID().toString(),
                inputUrl = cleanUrl,
                resolvedUrl = effectiveUrl,
                title = fileName,
                subtitle = hostOf(effectiveUrl),
                thumbnailUrl = if (cat == LinkAssetCategory.IMAGE) effectiveUrl else "",
                sourceBadge = "Direct File",
                isPrivate = isPrivate,
                directAssets = listOf(asset),
            )
        }

        val extractorDeferred = async {
            UhMediaExtractorEngine.extractMediaInfo(
                context = context,
                pageUrl = effectiveUrl,
                fallbackTitle = extractHtmlTitle(inspected?.htmlSnippet.orEmpty()).ifBlank { hostOf(effectiveUrl) },
                fallbackArtwork = extractMetaImage(inspected?.htmlSnippet.orEmpty(), effectiveUrl),
                fallbackDurationSec = 0L,
                isPrivate = isPrivate,
                headers = headers,
                forceRefresh = forceRefresh,
            ).getOrNull()
        }

        val snippet = inspected?.htmlSnippet?.takeIf { it.isNotBlank() }
        var htmlDiscovery = if (snippet != null) {
            discoverAssetsFromHtml(snippet, effectiveUrl)
        } else if (isStreamManifest) {
            val fileName = resolveFileName(effectiveUrl, inspected?.dispositionName.orEmpty(), mime)
            val ext = extFromUrl(effectiveUrl).ifBlank { "mp4" }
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

        var extracted = extractorDeferred.await()
        val htmlTitle = extractHtmlTitle(inspected?.htmlSnippet.orEmpty())
        val metaThumb = extractMetaImage(inspected?.htmlSnippet.orEmpty(), effectiveUrl)

        if (extracted == null) {
            val tabCaptured = UhMediaController.findCapturedStreamsForPage(effectiveUrl, isPrivate)
            if (tabCaptured.isNotEmpty()) {
                val fakeSnap = UhMediaSnapshot(
                    title = htmlTitle.ifBlank { hostOf(effectiveUrl) },
                    pageUrl = effectiveUrl,
                    streamUrl = tabCaptured.first().url,
                    artworkUrl = metaThumb,
                    isPrivate = isPrivate,
                    detectedStreams = tabCaptured,
                )
                extracted = UhMediaStreamDownloader.resolveNativeMediaForSheet(fakeSnap, effectiveUrl)
            }
        }

        if (extracted == null && htmlDiscovery.none { it.category == LinkAssetCategory.VIDEO || it.category == LinkAssetCategory.AUDIO } && snippet != null) {
            val iframeUrls = extractCandidateIframeUrls(snippet, effectiveUrl)
            val extraAssets = ArrayList<DiscoveredDirectAsset>()
            for (frameUrl in iframeUrls) {
                val frameInspect = runCatching {
                    inspectHttpUrl(frameUrl, headers + mapOf("Referer" to effectiveUrl))
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                if (frameInspect != null && frameInspect.htmlSnippet.isNotBlank()) {
                    extraAssets += discoverAssetsFromHtml(frameInspect.htmlSnippet, frameUrl)
                }
                val frameExtracted = UhMediaExtractorEngine.extractMediaInfo(
                    context = context,
                    pageUrl = frameUrl,
                    fallbackTitle = htmlTitle.ifBlank { hostOf(effectiveUrl) },
                    fallbackArtwork = metaThumb,
                    fallbackDurationSec = 0L,
                    isPrivate = isPrivate,
                    headers = headers + mapOf("Referer" to effectiveUrl),
                    forceRefresh = forceRefresh,
                    timeoutMs = 6_000L,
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

        val resolvedTitle = extracted?.title?.takeIf { it.isNotBlank() }
            ?: htmlTitle.takeIf { it.isNotBlank() }
            ?: hostOf(effectiveUrl).ifBlank { effectiveUrl }
        val resolvedThumb = extracted?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: metaThumb
        val engineBadge = when {
            extracted != null -> UhMediaExtractorEngine.engineDisplayBadge(extracted.sourceEngine)
            htmlDiscovery.isNotEmpty() -> "Page Media"
            else -> "No media found"
        }
        val errMsg = if (extracted == null && htmlDiscovery.isEmpty()) {
            "No downloadable video, audio, images, or files found at this link."
        } else {
            null
        }

        ProbedLinkCard(
            id = UUID.randomUUID().toString(),
            inputUrl = cleanUrl,
            resolvedUrl = effectiveUrl,
            title = resolvedTitle,
            subtitle = hostOf(effectiveUrl),
            thumbnailUrl = resolvedThumb,
            sourceBadge = engineBadge,
            isPrivate = isPrivate,
            extractedMedia = extracted,
            directAssets = htmlDiscovery,
            errorMessage = errMsg,
        )
    }

    private fun inspectHttpUrl(url: String, headers: Map<String, String>): HttpInspection? {
        fun buildReq(method: String, extraRange: Boolean = false): Request =
            Request.Builder().url(url).apply {
                header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
                headers.forEach { (k, v) -> if (v.isNotBlank()) header(k, v) }
                if (extraRange) header("Range", "bytes=0-${MAX_HTML_PEEK_BYTES - 1}")
                if (method == "HEAD") head() else get()
            }.build()

        val headRes = runCatching {
            probeClient.newCall(buildReq("HEAD")).execute().use { res ->
                val ct = res.header("Content-Type").orEmpty().substringBefore(';').trim()
                val len = res.header("Content-Length")?.toLongOrNull() ?: 0L
                val disp = parseContentDispositionName(res.header("Content-Disposition").orEmpty())
                if (res.isSuccessful && ct.isNotBlank() && !isHtmlMime(ct)) {
                    return HttpInspection(res.request.url.toString(), ct, len, disp, "")
                }
                null
            }
        }.getOrNull()
        if (headRes != null) return headRes

        return probeClient.newCall(buildReq("GET", extraRange = true)).execute().use { res ->
            if (!res.isSuccessful && res.code != 206) return@use null
            val finalUrl = res.request.url.toString()
            val ct = res.header("Content-Type").orEmpty().substringBefore(';').trim()
            val totalFromRange = res.header("Content-Range")
                ?.substringAfterLast('/')
                ?.toLongOrNull()
                ?: 0L
            val len = totalFromRange.takeIf { it > 0L }
                ?: res.header("Content-Length")?.toLongOrNull()
                ?: 0L
            val disp = parseContentDispositionName(res.header("Content-Disposition").orEmpty())
            val html = if (isHtmlMime(ct) || ct.isBlank()) {
                val stream = res.body?.byteStream()
                if (stream != null) {
                    val buf = ByteArray(MAX_HTML_PEEK_BYTES)
                    var readTotal = 0
                    while (readTotal < buf.size) {
                        val n = stream.read(buf, readTotal, buf.size - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    String(buf, 0, readTotal, Charsets.UTF_8)
                } else ""
            } else ""
            HttpInspection(finalUrl, ct, len, disp, html)
        }
    }

    // --- Section: HtmlAndFileClassificationHelpers ---

    private fun discoverAssetsFromHtml(html: String, baseUrl: String): List<DiscoveredDirectAsset> {
        if (html.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        val results = ArrayList<DiscoveredDirectAsset>(24)
        val baseUri = runCatching { URI(baseUrl) }.getOrNull()

        fun addCandidate(rawUrl: String, forcedCategory: LinkAssetCategory? = null) {
            val cleaned = rawUrl.trim().replace("&amp;", "&")
            if (cleaned.isBlank() || cleaned.startsWith("data:", true) ||
                cleaned.startsWith("javascript:", true) || cleaned.startsWith("blob:", true)
            ) return
            val resolved = runCatching {
                if (cleaned.startsWith("//")) "${baseUri?.scheme ?: "https"}:$cleaned"
                else baseUri?.resolve(cleaned)?.toString() ?: cleaned
            }.getOrNull() ?: return
            if (!resolved.startsWith("http://", true) && !resolved.startsWith("https://", true)) return
            if (!seen.add(UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(resolved))) return

            val ext = extFromUrl(resolved)
            val category = forcedCategory ?: when {
                ext in VIDEO_EXTS -> LinkAssetCategory.VIDEO
                ext in AUDIO_EXTS -> LinkAssetCategory.AUDIO
                ext in IMAGE_EXTS -> LinkAssetCategory.IMAGE
                ext in DOC_EXTS -> LinkAssetCategory.DOCUMENT
                else -> return
            }
            val mime = guessMime(ext, category)
            val name = resolveFileName(resolved, "", mime).let { n ->
                if (n.contains('.') || ext.isBlank()) n else "$n.$ext"
            }
            results.add(
                DiscoveredDirectAsset(
                    id = UUID.randomUUID().toString(),
                    url = resolved,
                    fileName = name,
                    ext = ext.ifBlank { extFromMime(mime) },
                    mime = mime,
                    category = category,
                    refererUrl = baseUrl,
                ),
            )
        }

        val mediaMetaRegex = Regex(
            """<meta[^>]+(?:property|name)\s*=\s*["'](?:og:video(?::url|:secure_url)?|og:audio|og:image(?::url)?|twitter:image|twitter:player:stream)["'][^>]+content\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        mediaMetaRegex.findAll(html).forEach { m ->
            val whole = m.value.lowercase(Locale.ROOT)
            val url = m.groupValues[1]
            when {
                whole.contains("video") || whole.contains("player:stream") -> addCandidate(url, LinkAssetCategory.VIDEO)
                whole.contains("audio") -> addCandidate(url, LinkAssetCategory.AUDIO)
                whole.contains("image") -> addCandidate(url, LinkAssetCategory.IMAGE)
            }
        }

        Regex("""<(?:video|source)[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { addCandidate(it.groupValues[1], LinkAssetCategory.VIDEO) }

        Regex("""<audio[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { addCandidate(it.groupValues[1], LinkAssetCategory.AUDIO) }

        Regex("""<img[^>]+(?:data-src|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                val raw = m.groupValues[1]
                if (!raw.contains("favicon", true) && !raw.contains("1x1", true) && !raw.contains("sprite", true)) {
                    addCandidate(raw, LinkAssetCategory.IMAGE)
                }
            }

        Regex("""<(?:a|link)[^>]+href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { addCandidate(it.groupValues[1], null) }

        Regex("""https?://[^\s"'<>\\]+\.(?:mp4|m3u8|mpd|webm|mp3|m4a|pdf|zip|apk)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { addCandidate(it.value, null) }

        return results.sortedBy {
            when (it.category) {
                LinkAssetCategory.VIDEO -> 0
                LinkAssetCategory.AUDIO -> 1
                LinkAssetCategory.DOCUMENT -> 2
                LinkAssetCategory.IMAGE -> 3
                LinkAssetCategory.ALL -> 4
            }
        }.take(60)
    }

    private fun extractCandidateIframeUrls(html: String, baseUrl: String): List<String> {
        val baseUri = runCatching { URI(baseUrl) }.getOrNull()
        val skipHints = listOf(
            "googletagmanager", "doubleclick", "googlesyndication", "facebook.com", "twitter.com",
            "recaptcha", "hcaptcha", "turnstile", "disqus", "analytics", "adservice", "adsystem",
        )
        val out = LinkedHashSet<String>()
        Regex("""<iframe[^>]+(?:data-src|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                val raw = m.groupValues[1].trim().replace("&amp;", "&")
                if (raw.isBlank() || raw.startsWith("about:", true) || raw.startsWith("javascript:", true)) return@forEach
                val resolved = runCatching {
                    if (raw.startsWith("//")) "${baseUri?.scheme ?: "https"}:$raw"
                    else baseUri?.resolve(raw)?.toString() ?: raw
                }.getOrNull() ?: return@forEach
                if (!resolved.startsWith("http://", true) && !resolved.startsWith("https://", true)) return@forEach
                if (skipHints.any { resolved.contains(it, ignoreCase = true) }) return@forEach
                out.add(resolved)
                if (out.size >= 2) return@forEach
            }
        return out.toList()
    }

    private fun extractHtmlTitle(html: String): String {
        if (html.isBlank()) return ""
        val ogTitle = Regex(
            """<meta[^>]+(?:property|name)\s*=\s*["']og:title["'][^>]+content\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.getOrNull(1)?.trim()
        if (!ogTitle.isNullOrBlank()) return decodeBasicHtml(ogTitle)
        val rawTitle = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return decodeBasicHtml(rawTitle)
    }

    private fun extractMetaImage(html: String, baseUrl: String): String {
        if (html.isBlank()) return ""
        val raw = Regex(
            """<meta[^>]+(?:property|name)\s*=\s*["'](?:og:image|twitter:image)["'][^>]+content\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (raw.isBlank()) return ""
        return runCatching { URI(baseUrl).resolve(raw).toString() }.getOrDefault(raw)
    }

    private fun decodeBasicHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .trim()

    private fun isHtmlMime(mime: String): Boolean {
        val m = mime.lowercase(Locale.ROOT)
        return m.contains("text/html") || m.contains("application/xhtml")
    }

    private fun classifyAsset(ext: String, mime: String): LinkAssetCategory = when {
        mime.startsWith("video/") || mime.contains("mpegurl") || mime.contains("dash+xml") || ext in VIDEO_EXTS -> LinkAssetCategory.VIDEO
        mime.startsWith("audio/") || ext in AUDIO_EXTS -> LinkAssetCategory.AUDIO
        mime.startsWith("image/") || ext in IMAGE_EXTS -> LinkAssetCategory.IMAGE
        else -> LinkAssetCategory.DOCUMENT
    }

    private fun guessMime(ext: String, category: LinkAssetCategory): String {
        val byMap = if (ext.isNotBlank()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
        if (!byMap.isNullOrBlank()) return byMap
        return when (ext) {
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mpd" -> "application/dash+xml"
            "mkv" -> "video/x-matroska"
            "opus" -> "audio/opus"
            "apk" -> "application/vnd.android.package-archive"
            else -> when (category) {
                LinkAssetCategory.VIDEO -> "video/mp4"
                LinkAssetCategory.AUDIO -> "audio/mp4"
                LinkAssetCategory.IMAGE -> "image/jpeg"
                else -> "application/octet-stream"
            }
        }
    }

    private fun parseContentDispositionName(header: String): String {
        if (header.isBlank()) return ""
        val utfMatch = Regex("""filename\*\s*=\s*(?:utf-8'')?([^;]+)""", RegexOption.IGNORE_CASE).find(header)
        if (utfMatch != null) {
            return runCatching { URLDecoder.decode(utfMatch.groupValues[1].trim().trim('"', '\''), "UTF-8") }.getOrDefault("")
        }
        val plainMatch = Regex("""filename\s*=\s*["']?([^;"']+)""", RegexOption.IGNORE_CASE).find(header)
        return plainMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun resolveFileName(url: String, dispositionName: String, mime: String): String {
        val cleanDisp = dispositionName.replace(Regex("""[\\/:*?"<>|]+"""), "_").trim()
        if (cleanDisp.isNotBlank()) return cleanDisp
        val lastSeg = runCatching {
            URI(url).rawPath.orEmpty().substringAfterLast('/').let { URLDecoder.decode(it, "UTF-8") }
        }.getOrDefault("").replace(Regex("""[\\/:*?"<>|]+"""), "_").trim()
        val ext = extFromMime(mime)
        return when {
            lastSeg.isNotBlank() && lastSeg.contains('.') -> lastSeg
            lastSeg.isNotBlank() && ext.isNotBlank() -> "$lastSeg.$ext"
            lastSeg.isNotBlank() -> lastSeg
            ext.isNotBlank() -> "download_${System.currentTimeMillis() / 1000L}.$ext"
            else -> "download_${System.currentTimeMillis() / 1000L}"
        }
    }

    private fun extFromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/', "")
        return if (name.contains('.')) name.substringAfterLast('.').lowercase(Locale.ROOT).take(10) else ""
    }

    private fun extFromMime(mime: String): String {
        val m = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when (m) {
            "application/vnd.apple.mpegurl", "application/x-mpegurl" -> "mp4"
            "application/dash+xml" -> "mp4"
            "video/x-matroska" -> "mkv"
            "audio/mp4", "audio/m4a" -> "m4a"
            "audio/mpeg" -> "mp3"
            "application/vnd.android.package-archive" -> "apk"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(m).orEmpty()
        }
    }

    private fun hostOf(url: String): String =
        runCatching { URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")
}

// --- Section: DirectAssetDispatchHelper ---

internal fun dispatchDiscoveredAssetDownload(
    context: Context,
    asset: DiscoveredDirectAsset,
    isPrivate: Boolean,
    headers: Map<String, String> = emptyMap(),
) {
    val appCtx = context.applicationContext
    val targetDir = DownloadLocationResolver.resolveTargetDirectory(appCtx)
    val downloadId = UUID.randomUUID().toString()
    val mergedHeaders = buildMap {
        putAll(headers)
        if (asset.refererUrl.isNotBlank()) putIfAbsent("Referer", asset.refererUrl)
    }
    if (asset.ext == "m3u8" || asset.ext == "mpd") {
        UhMediaStreamDownloader.registerSelectedVariant(
            UhStreamQualityVariant(
                id = downloadId,
                label = asset.fileName,
                url = asset.url,
                kind = if (asset.ext == "mpd") "dash" else "hls",
                mime = asset.mime,
                referer = asset.refererUrl,
                headers = mergedHeaders,
            ),
        )
    }
    UhMediaProbeCacheAndCheckpoints.recordSourceUrlMapping(
        taskOrExtractUrl = asset.url,
        realPageUrl = asset.refererUrl.ifBlank { asset.url },
        context = appCtx,
        isPrivate = isPrivate,
    )
    val state = DownloadState(
        id = downloadId,
        url = asset.url,
        fileName = asset.fileName,
        contentType = asset.mime,
        contentLength = asset.sizeBytes.takeIf { it > 0L },
        directoryPath = targetDir,
        referrerUrl = asset.refererUrl.ifBlank { asset.url },
        private = isPrivate,
    )
    UhDownloadPromptController.handlePostNameSelection(
        appCtx = appCtx,
        state = state,
        isHttp = true,
        offerAlreadyExists = true,
    )
}
