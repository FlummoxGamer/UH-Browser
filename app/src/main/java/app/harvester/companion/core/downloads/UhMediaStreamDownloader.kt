package app.harvester.companion.core.downloads

import android.content.Context
import android.webkit.CookieManager
import android.widget.Toast
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.media.UhMediaSnapshot
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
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
    val kind: String = "video", // "video" | "hls" | "dash"
    val mime: String = "video/mp4",
    val referer: String = "",
)

// --- Section: StreamResolutionParserAndProber ---

object UhMediaStreamDownloader {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val probeClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun isHlsStream(url: String, contentType: String? = null): Boolean {
        val lowerUrl = url.lowercase(Locale.ROOT)
        val lowerMime = contentType.orEmpty().lowercase(Locale.ROOT)
        return lowerMime.contains("mpegurl") ||
            lowerUrl.contains(".m3u8")
    }

    fun promptDownloadFromMedia(
        context: Context,
        media: UhMediaSnapshot,
        pageUrl: String,
    ) {
        val candidates = collectStreamCandidates(media, pageUrl)
        if (candidates.isEmpty()) {
            Toast.makeText(
                context,
                "No downloadable MP4 or HLS stream found for this video",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }

        val initialPrimary = candidates.first()
        val ext = when {
            initialPrimary.url.contains(".webm", ignoreCase = true) -> "webm"
            else -> "mp4"
        }
        val cleanTitle = sanitizeVideoFileName(media.title, ext)
        val probeId = UUID.randomUUID().toString()

        UhDownloadPromptController.requestStreamDownload(
            context = context,
            probeSessionId = probeId,
            fileName = cleanTitle,
            initialVariants = candidates,
            isPrivate = media.isPrivate,
            pageUrl = pageUrl,
        )

        val hlsCandidates = candidates.filter { it.kind == "hls" }
        if (hlsCandidates.isNotEmpty()) {
            ioScope.launch {
                val expanded = ArrayList<UhStreamQualityVariant>()
                for (hls in hlsCandidates.take(3)) {
                    val parsed = runCatching { fetchAndParseHlsVariants(hls, pageUrl) }.getOrDefault(emptyList())
                    if (parsed.isNotEmpty()) {
                        expanded.addAll(parsed)
                    } else {
                        expanded.add(hls)
                    }
                }
                val directOnes = candidates.filter { it.kind == "video" }
                val merged = (expanded + directOnes)
                    .distinctBy { it.url }
                    .sortedWith(
                        compareByDescending<UhStreamQualityVariant> { it.height }
                            .thenByDescending { it.bandwidthBps },
                    )
                UhDownloadPromptController.updateStreamProbeVariants(
                    probeSessionId = probeId,
                    variants = merged.ifEmpty { candidates },
                )
            }
        }
    }

    private fun collectStreamCandidates(media: UhMediaSnapshot, pageUrl: String): List<UhStreamQualityVariant> {
        val out = ArrayList<UhStreamQualityVariant>()
        fun addIfHttp(url: String, kindHint: String, referer: String, mime: String) {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
            if (url.contains(".mpd", ignoreCase = true)) return // DASH encrypted streams excluded unless manifest MP4
            val kind = when {
                kindHint == "hls" || url.contains(".m3u8", true) || mime.contains("mpegurl", true) -> "hls"
                else -> "video"
            }
            val label = when {
                kind == "hls" -> "HLS Stream (Auto)"
                url.contains("1080", true) -> "1080p MP4"
                url.contains("720", true) -> "720p MP4"
                url.contains("480", true) -> "480p MP4"
                url.contains(".webm", true) -> "WebM Video"
                else -> "Original Video (${if (media.videoHeight > 0) "${media.videoHeight}p" else "Direct"})"
            }
            out.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    url = url,
                    height = if (kind == "video") media.videoHeight else 0,
                    kind = kind,
                    mime = if (kind == "hls") "application/vnd.apple.mpegurl" else "video/mp4",
                    referer = referer.ifBlank { pageUrl },
                ),
            )
        }

        if (media.streamUrl.isNotBlank()) {
            addIfHttp(media.streamUrl, "", pageUrl, "")
        }
        media.detectedStreams.asReversed().forEach { s ->
            addIfHttp(s.url, s.kind, s.referer, s.mime)
        }
        return out.distinctBy { it.url }
    }

    internal fun parseHlsMasterPlaylistText(
        masterUrl: String,
        playlistText: String,
        referer: String,
    ): List<UhStreamQualityVariant> {
        val lines = playlistText.replace("\r\n", "\n").split('\n')
        val out = ArrayList<UhStreamQualityVariant>()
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
                val bw = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(attrs)
                val width = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val height = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                val name = Regex("""NAME="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                val labelParts = buildList {
                    when {
                        height > 0 -> add("${height}p")
                        name.isNotBlank() -> add(name)
                        else -> add("HLS Variant")
                    }
                    if (bw > 0L) {
                        val mbps = bw / 1_000_000.0
                        add(
                            if (mbps >= 1.0) String.format(Locale.US, "%.1f Mbps", mbps)
                            else "${(bw / 1000L)} kbps",
                        )
                    }
                }
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = labelParts.joinToString(" • "),
                        url = resolvedUrl,
                        width = width,
                        height = height,
                        bandwidthBps = bw,
                        kind = "hls",
                        mime = "application/vnd.apple.mpegurl",
                        referer = referer,
                    ),
                )
            }
        }
        return out
            .sortedWith(compareByDescending<UhStreamQualityVariant> { it.height }.thenByDescending { it.bandwidthBps })
            .distinctBy { "${it.height}_${it.url}" }
    }

    private fun fetchAndParseHlsVariants(
        hls: UhStreamQualityVariant,
        pageUrl: String,
    ): List<UhStreamQualityVariant> {
        val req = buildHttpRequest(hls.url, hls.referer.ifBlank { pageUrl }, null)
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            if (!body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                return emptyList()
            }
            return parseHlsMasterPlaylistText(hls.url, body, hls.referer.ifBlank { pageUrl })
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

    private fun resolveRelativeUrl(baseUrl: String, rel: String): String? {
        return runCatching { URI(baseUrl).resolve(rel).toString() }.getOrNull()
    }

    private fun buildHttpRequest(url: String, referer: String?, userAgent: String?): Request {
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: UhHttpClient.DEFAULT_USER_AGENT)
        referer?.takeIf { it.isNotBlank() }?.let { builder.header("Referer", it) }
        val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (!cookies.isNullOrBlank()) {
            builder.header("Cookie", cookies)
        }
        return builder.build()
    }

    // --- Section: HlsToMp4RemuxExecution ---

    internal suspend fun executeHlsDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) {
        val workDir = File(context.cacheDir, "uh_hls_${initialState.id.take(12)}")
        workDir.mkdirs()
        var latestState = initialState.copy(
            contentType = "video/mp4",
            status = DownloadState.Status.DOWNLOADING,
            response = null,
        )
        try {
            val playlistInfo = resolveMediaPlaylist(
                url = initialState.url,
                referer = initialState.referrerUrl,
                userAgent = initialState.userAgent,
            ) ?: throw IOException("Unable to read HLS playlist")

            val outputMp4 = File(workDir, "remuxed.mp4")
            val hasAesKey = playlistInfo.text.contains("#EXT-X-KEY", ignoreCase = true)
            val segments = parseSegmentUrls(playlistInfo.finalUrl, playlistInfo.text)

            val remuxInputSpec: String = if (hasAesKey || segments.isEmpty()) {
                // Let FFmpegKit handle encrypted keys & byte-range init cleanly over HTTP headers
                playlistInfo.finalUrl
            } else {
                // Download segments locally via UH OkHttp client (keeps browser cookies + live progress)
                val rewrittenLines = ArrayList<String>(segments.size + 16)
                val mapUrlToLocal = LinkedHashMap<String, String>()
                val totalSeg = segments.size.coerceAtLeast(1)
                var copiedBytes = 0L

                val rawLines = playlistInfo.text.replace("\r\n", "\n").split('\n')
                var segIndex = 0
                for (rawLine in rawLines) {
                    if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled HLS download")
                    val trimmed = rawLine.trim()
                    if (trimmed.isEmpty()) continue
                    if (trimmed.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                        val mapUri = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE)
                            .find(trimmed)?.groupValues?.getOrNull(1)
                        val resolvedMap = mapUri?.let { resolveRelativeUrl(playlistInfo.finalUrl, it) }
                        if (resolvedMap != null) {
                            val localName = "init_map.mp4"
                            downloadSingleBinary(resolvedMap, initialState.referrerUrl, initialState.userAgent, File(workDir, localName))
                            rewrittenLines.add(trimmed.replace(mapUri, localName))
                            continue
                        }
                    }
                    if (!trimmed.startsWith('#')) {
                        val segUrl = resolveRelativeUrl(playlistInfo.finalUrl, trimmed)
                        if (segUrl != null) {
                            val localSeg = mapUrlToLocal.getOrPut(segUrl) {
                                val fname = String.format(Locale.US, "seg_%05d.ts", segIndex++)
                                val f = File(workDir, fname)
                                copiedBytes += downloadSingleBinary(segUrl, initialState.referrerUrl, initialState.userAgent, f)
                                val estTotal = ((copiedBytes.toDouble() / segIndex.coerceAtLeast(1)) * totalSeg).roundToInt().toLong()
                                latestState = latestState.copy(
                                    currentBytesCopied = copiedBytes,
                                    contentLength = estTotal.coerceAtLeast(copiedBytes),
                                    status = DownloadState.Status.DOWNLOADING,
                                )
                                onStateUpdate(latestState)
                                if (segIndex % 3 == 0) onPostNotification(latestState, false)
                                fname
                            }
                            rewrittenLines.add(localSeg)
                            continue
                        }
                    }
                    rewrittenLines.add(trimmed)
                }
                val localPlaylist = File(workDir, "local.m3u8")
                localPlaylist.writeText(rewrittenLines.joinToString("\n"))
                localPlaylist.absolutePath
            }

            if (isCancelledOrPaused()) throw CancellationException("User paused/cancelled HLS remux")

            val cmdArgs = buildList {
                add("-y")
                add("-allowed_extensions")
                add("ALL")
                add("-protocol_whitelist")
                add("file,http,https,tcp,tls,crypto")
                if (remuxInputSpec.startsWith("http://", true) || remuxInputSpec.startsWith("https://", true)) {
                    val ua = initialState.userAgent?.takeIf { it.isNotBlank() } ?: UhHttpClient.DEFAULT_USER_AGENT
                    add("-user_agent")
                    add(ua)
                    val hdrs = buildString {
                        initialState.referrerUrl?.takeIf { it.isNotBlank() }?.let { append("Referer: $it\r\n") }
                    }
                    if (hdrs.isNotBlank()) {
                        add("-headers")
                        add(hdrs)
                    }
                }
                add("-i")
                add(remuxInputSpec)
                add("-c")
                add("copy")
                add("-bsf:a")
                add("aac_adtstoasc")
                add("-movflags")
                add("+faststart")
                add(outputMp4.absolutePath)
            }.toTypedArray()

            val session = FFmpegKit.executeWithArguments(cmdArgs)
            if (!ReturnCode.isSuccess(session.returnCode) || !outputMp4.exists() || outputMp4.length() <= 0L) {
                // Retry without aac_adtstoasc for fMP4 / non-ADTS streams
                val fallbackArgs = cmdArgs.filterIndexed { idx, s ->
                    s != "-bsf:a" && (idx == 0 || cmdArgs[idx - 1] != "-bsf:a")
                }.toTypedArray()
                val retry = FFmpegKit.executeWithArguments(fallbackArgs)
                if (!ReturnCode.isSuccess(retry.returnCode) || !outputMp4.exists() || outputMp4.length() <= 0L) {
                    throw IOException("HLS remux failed: ${retry.failStackTrace ?: retry.output?.takeLast(180)}")
                }
            }

            val finalSize = outputMp4.length()
            val finalState = latestState.copy(
                currentBytesCopied = finalSize,
                contentLength = finalSize,
                contentType = "video/mp4",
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
                outputMp4.inputStream().use { input ->
                    input.copyTo(outStream, bufferSize = 64 * 1024)
                }
                outStream.flush()
            }
            onCompleted(finalState, finalSize)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private data class ResolvedPlaylist(val finalUrl: String, val text: String)

    private fun resolveMediaPlaylist(url: String, referer: String?, userAgent: String?): ResolvedPlaylist? {
        probeClient.newCall(buildHttpRequest(url, referer, userAgent)).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            val finalUrl = resp.request.url.toString()
            if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                val variants = parseHlsMasterPlaylistText(finalUrl, body, referer.orEmpty())
                val best = variants.firstOrNull() ?: return null
                return resolveMediaPlaylist(best.url, referer, userAgent)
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

    private fun downloadSingleBinary(url: String, referer: String?, userAgent: String?, outFile: File): Long {
        probeClient.newCall(buildHttpRequest(url, referer, userAgent)).execute().use { resp ->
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
