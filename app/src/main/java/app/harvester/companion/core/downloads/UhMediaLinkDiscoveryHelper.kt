package app.harvester.companion.core.downloads

import android.content.Context
import android.webkit.MimeTypeMap
import app.harvester.companion.core.network.UhHttpClient
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.state.content.DownloadState
import okhttp3.Request

// --- Section: HttpInspectionAndSizeProbing ---

internal object UhMediaLinkDiscoveryHelper {

    private const val MAX_HTML_PEEK_BYTES = 524_288

    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "flv", "ts", "m3u8", "mpd", "3gp")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "weba", "mka", "wma")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "heic", "heif")
    private val DOC_EXTS = setOf(
        "pdf", "zip", "rar", "7z", "tar", "gz", "apk", "xapk", "doc", "docx",
        "xls", "xlsx", "ppt", "pptx", "epub", "mobi", "txt", "csv", "json", "xml",
        "exe", "dmg", "iso", "bin",
    )

    internal val probeClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    internal data class HttpInspection(
        val finalUrl: String,
        val contentType: String,
        val contentLength: Long,
        val dispositionName: String,
        val htmlSnippet: String,
    )

    fun inspectHttpUrl(url: String, headers: Map<String, String>): HttpInspection? {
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
                    return@use HttpInspection(res.request.url.toString(), ct, len, disp, "")
                }
                null
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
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

    fun buildVideoThumbnailAsset(
        thumbUrl: String,
        videoTitle: String,
        pageUrl: String,
        headers: Map<String, String>,
    ): DiscoveredDirectAsset? {
        if (!thumbUrl.startsWith("http", true)) return null
        val lower = thumbUrl.lowercase(Locale.ROOT)
        if (lower.contains("favicon") || lower.endsWith(".ico")) return null
        val rawExt = extFromUrl(thumbUrl).takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        val cleanBase = videoTitle.replace(Regex("""[\\/:*?"<>|]+"""), " ").replace(Regex("""\s+"""), " ").trim().take(54).ifBlank { "thumbnail" }
        val fileName = "$cleanBase thumbnail.$rawExt"
        val probedLen = probeRemoteContentLength(thumbUrl, pageUrl, headers)
        return DiscoveredDirectAsset(
            id = UUID.randomUUID().toString(),
            url = thumbUrl,
            fileName = fileName,
            ext = rawExt,
            mime = guessMime(rawExt, LinkAssetCategory.IMAGE),
            category = LinkAssetCategory.IMAGE,
            sizeBytes = probedLen,
            refererUrl = pageUrl,
        )
    }

    suspend fun probeMissingDirectAssetSizes(
        assets: List<DiscoveredDirectAsset>,
        headers: Map<String, String>,
    ): List<DiscoveredDirectAsset> = withTimeoutOrNull(3_500L) {
        coroutineScope {
            val needProbe = assets.withIndex().filter { it.value.sizeBytes <= 0L }.take(10)
            val resolvedMap = needProbe.map { (idx, asset) ->
                async(Dispatchers.IO) {
                    idx to probeRemoteContentLength(asset.url, asset.refererUrl, headers)
                }
            }.awaitAll().toMap()
            assets.mapIndexed { idx, asset ->
                val len = resolvedMap[idx] ?: asset.sizeBytes
                if (len > 0L) asset.copy(sizeBytes = len) else asset
            }
        }
    } ?: assets

    private fun isManifestUrl(url: String): Boolean {
        val clean = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return clean.endsWith(".m3u8") || clean.endsWith(".mpd") ||
            url.contains(".m3u8?", true) || url.contains(".mpd?", true)
    }

    private fun isManifestOrTextMime(mime: String): Boolean {
        val m = mime.lowercase(Locale.ROOT)
        return isHtmlMime(m) ||
            m.contains("mpegurl") ||
            m.contains("dash+xml") ||
            m.contains("xml") ||
            m.contains("json") ||
            m.startsWith("text/")
    }

    suspend fun probeMissingExtractedFormatSizes(
        media: UhExtractedMedia,
        headers: Map<String, String>,
    ): UhExtractedMedia = withTimeoutOrNull(4_200L) {
        coroutineScope {
            val videoJobs = media.videoFormats.mapIndexed { idx, fmt ->
                val clen = UhMediaExtractorParsers.extractClenFromUrl(fmt.directUrl)
                if (clen > 32_768L && (fmt.sizeBytes <= 0L || fmt.isEstimatedSize)) {
                    async { fmt.copy(sizeBytes = clen, isEstimatedSize = false) }
                } else if (idx < 10 && fmt.sizeBytes <= 0L &&
                    fmt.directUrl.startsWith("http", true) &&
                    !isManifestUrl(fmt.directUrl) &&
                    fmt.nativeVariant?.kind !in setOf("hls", "dash")
                ) {
                    async(Dispatchers.IO) {
                        val len = probeRemoteContentLength(fmt.directUrl, media.pageUrl, fmt.httpHeaders.ifEmpty { headers })
                        if (len > 32_768L) fmt.copy(sizeBytes = len, isEstimatedSize = false) else fmt
                    }
                } else {
                    async { fmt }
                }
            }
            val audioJobs = media.audioTracks.mapIndexed { idx, track ->
                val clen = UhMediaExtractorParsers.extractClenFromUrl(track.directUrl)
                if (clen > 4_096L && (track.sizeBytes <= 0L || track.isEstimatedSize)) {
                    async { track.copy(sizeBytes = clen, isEstimatedSize = false) }
                } else if (idx < 10 && track.sizeBytes <= 0L &&
                    track.directUrl.startsWith("http", true) &&
                    !isManifestUrl(track.directUrl)
                ) {
                    async(Dispatchers.IO) {
                        val len = probeRemoteContentLength(track.directUrl, media.pageUrl, track.httpHeaders.ifEmpty { headers })
                        if (len > 4_096L) track.copy(sizeBytes = len, isEstimatedSize = false) else track
                    }
                } else {
                    async { track }
                }
            }
            media.copy(
                videoFormats = videoJobs.awaitAll(),
                audioTracks = audioJobs.awaitAll(),
            )
        }
    } ?: media

    fun probeRemoteContentLength(
        url: String,
        referer: String,
        headers: Map<String, String>,
    ): Long {
        if (!url.startsWith("http", true) || isManifestUrl(url)) return 0L
        val urlClen = UhMediaExtractorParsers.extractClenFromUrl(url)
        if (urlClen > 0L) return urlClen
        fun callMethod(range: Boolean): Long = runCatching {
            val req = Request.Builder().url(url).apply {
                val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: UhHttpClient.DEFAULT_USER_AGENT
                header("User-Agent", ua)
                val ref = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.takeIf { it.isNotBlank() } ?: referer
                if (ref.isNotBlank()) header("Referer", ref)
                headers.forEach { (k, v) ->
                    if (v.isNotBlank() &&
                        !k.equals("User-Agent", true) &&
                        !k.equals("Referer", true) &&
                        !k.equals("Range", true) &&
                        !k.equals("If-Range", true)
                    ) {
                        header(k, v)
                    }
                }
                if (range) {
                    header("Range", "bytes=0-0")
                    get()
                } else {
                    head()
                }
            }.build()
            probeClient.newCall(req).execute().use { res ->
                val ct = res.header("Content-Type").orEmpty().substringBefore(';').trim()
                if (isManifestOrTextMime(ct)) return@use 0L
                val crTotal = res.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: 0L
                val cl = res.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
                if (crTotal > 0L) crTotal else if (!range && res.isSuccessful && cl > 0L) cl else 0L
            }
        }.getOrDefault(0L)

        return callMethod(range = false).takeIf { it > 0L } ?: callMethod(range = true)
    }

    // --- Section: HtmlAndFileClassificationHelpers ---

    fun discoverAssetsFromHtml(html: String, baseUrl: String): List<DiscoveredDirectAsset> {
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
                val wholeTag = m.value.lowercase(Locale.ROOT)
                val raw = m.groupValues[1]
                val smallDim = Regex("""\b(?:width|height)\s*=\s*["']?(\d+)""").findAll(wholeTag)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                    .any { it in 1..63 }
                val low = raw.lowercase(Locale.ROOT)
                val isUiNoise = low.contains("favicon") || low.contains("1x1") || low.contains("sprite") ||
                    low.contains("apple-touch-icon") || low.contains("logo-icon") || low.endsWith(".ico") ||
                    low.endsWith(".svg") || smallDim
                if (!isUiNoise) {
                    addCandidate(raw, LinkAssetCategory.IMAGE)
                }
            }

        Regex("""<a[^>]+href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                val href = m.groupValues[1]
                val ext = extFromUrl(href)
                if (ext != "ico" && ext != "svg") addCandidate(href, null)
            }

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

    fun extractCandidateIframeUrls(html: String, baseUrl: String): List<String> {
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

    fun extractHtmlTitle(html: String): String {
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

    fun extractMetaImage(html: String, baseUrl: String): String {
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

    fun isHtmlMime(mime: String): Boolean {
        val m = mime.lowercase(Locale.ROOT)
        return m.contains("text/html") || m.contains("application/xhtml")
    }

    fun classifyAsset(ext: String, mime: String): LinkAssetCategory = when {
        mime.startsWith("video/") || mime.contains("mpegurl") || mime.contains("dash+xml") || ext in VIDEO_EXTS -> LinkAssetCategory.VIDEO
        mime.startsWith("audio/") || ext in AUDIO_EXTS -> LinkAssetCategory.AUDIO
        mime.startsWith("image/") || ext in IMAGE_EXTS -> LinkAssetCategory.IMAGE
        else -> LinkAssetCategory.DOCUMENT
    }

    fun guessMime(ext: String, category: LinkAssetCategory): String {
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

    fun resolveFileName(url: String, dispositionName: String, mime: String): String {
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

    fun extFromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/', "")
        return if (name.contains('.')) name.substringAfterLast('.').lowercase(Locale.ROOT).take(10) else ""
    }

    fun extFromMime(mime: String): String {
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

    fun hostOf(url: String): String =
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
