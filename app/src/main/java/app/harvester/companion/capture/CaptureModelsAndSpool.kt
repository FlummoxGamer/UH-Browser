package app.harvester.companion.capture

import android.content.Context
import java.io.File
import java.security.MessageDigest

// --- Section: CaptureEnumsAndModels ---

enum class CapturePreset(val id: String, val label: String, val summary: String) {
    SMART(
        id = "smart",
        label = "Smart Media & API",
        summary = "Keeps APIs, streams, subtitles, scripts, WASM, cookies; drops ads, fonts, static images & dupes",
    ),
    BALANCED(
        id = "balanced",
        label = "Balanced",
        summary = "Keeps HTML, APIs, scripts, and media; drops fonts, static images, and exact duplicates",
    ),
    RAW(
        id = "raw",
        label = "Raw (All)",
        summary = "Captures all network requests and hooks with minimal filtering",
    ),
}

enum class CaptureModule(val key: String, val label: String, val subtitle: String) {
    NETWORK("network", "HTTP & Response Bodies", "Requests, headers, redirects, attachments & streamed bodies"),
    WEBSOCKET("websocket", "WebSockets & SSE", "Live WebSocket handshakes, frames & EventSource streams"),
    CRYPTO("crypto", "WebCrypto", "crypto.subtle keys, IVs, encrypt/decrypt & digest calls"),
    WASM("wasm", "WebAssembly", "WASM binaries, exported functions & linear memory strings"),
    DECODE("decode", "Decoders, postMessage & JSON", "atob, TextDecoder, cross-frame postMessage & JSON.parse taps"),
    WORKERS("workers", "Workers & ServiceWorkers", "Web Workers, Blob worker source & SW registrations"),
    EVAL("eval", "Dynamic eval Unpacker", "Runtime eval() / dynamically generated script code"),
    MEDIA("media", "MSE, EME & Segment Probe", "HLS/DASH manifests, DRM metadata, XOR & magic-byte sniffer"),
    DOM("dom", "DOM, Forms & Storage", "Page snapshots, forms, data-* attrs, IndexedDB & CacheStorage"),
}

enum class CaptureExportFormat(
    val id: String,
    val label: String,
    val ext: String,
    val mime: String,
    val subtitle: String,
    val isAdvanced: Boolean = false,
) {
    SUMMARY_MD(
        id = "summary_md",
        label = "Bloat-Free Summary (.md)",
        ext = "md",
        mime = "text/markdown",
        subtitle = "Clean, zero-noise briefing of every stream, API, server, subtitle, download & protection",
    ),
    FULL_REPORT_MD(
        id = "full_md",
        label = "Single-File Full Report (.md)",
        ext = "md",
        mime = "text/markdown",
        subtitle = "Complete session data in one organized file with numbered section headers",
    ),
    COMPACT_ZIP(
        id = "zip",
        label = "Compact Smart ZIP (6 Files)",
        ext = "zip",
        mime = "application/zip",
        subtitle = "All captured data merged into 6 clean header-organized files with zero scatter or bloat",
    ),
    STRUCTURED_JSON(
        id = "json",
        label = "Structured JSON (.json)",
        ext = "json",
        mime = "application/json",
        subtitle = "Deduplicated, machine-readable capture data ready for scripts and AI tools",
    ),
    HAR_1_2(
        id = "har",
        label = "Raw HAR 1.2 (.har)",
        ext = "har",
        mime = "application/json",
        subtitle = "Standard HTTP Archive for desktop browser inspection tools",
        isAdvanced = true,
    ),
    CURL_SCRIPT(
        id = "sh",
        label = "Raw cURL Script (.sh)",
        ext = "sh",
        mime = "text/x-shellscript",
        subtitle = "Executable shell commands for key captured APIs and streams",
        isAdvanced = true,
    ),
}

data class CapturedRedirectHop(
    val from: String,
    val to: String,
    val statusCode: Int,
)

data class SegmentProbeResult(
    val url: String,
    val host: String,
    val magicHex: String,
    val classification: String,
    val disguiseOffset: Int = -1,
    val entropy: Double = 0.0,
    val sampleBlobId: String? = null,
    val notes: String = "",
    val derivedXorKeyHex: String = "",
    val derivedXorAscii: String = "",
    val xorNote: String = "",
)

data class CapturedNetworkEntry(
    val id: String,
    val timestampMs: Long,
    val url: String,
    val host: String,
    val method: String,
    val resourceType: String,
    val initiator: String,
    val statusCode: Int,
    val statusLine: String,
    val contentType: String,
    val durationMs: Long,
    val reqHeaders: Map<String, String>,
    val resHeaders: Map<String, String>,
    val reqBodyPreview: String,
    val redirects: List<CapturedRedirectHop>,
    val bodyBlobId: String?,
    val bodyEncoding: String,
    val bodySizeBytes: Long,
    val bodyTruncated: Boolean,
    val magicHex: String,
    val tags: Set<String>,
    val antiBotSignals: List<String>,
    val isPrivate: Boolean,
    val error: String = "",
    val hitCount: Int = 1,
    val dedupeKey: String = "",
    val frameId: Int = 0,
    val parentFrameId: Int = -1,
    val contentDisposition: String = "",
    val isAttachmentDownload: Boolean = false,
    val viaVpnMitm: Boolean = false,
    val ja3Fingerprint: String = "",
    val alpnProtocol: String = "",
    val captureSource: String = "browser",
)

data class CapturedMediaVariant(
    val label: String,
    val url: String,
    val resolution: String = "",
    val bandwidth: Long = 0L,
    val codecs: String = "",
    val mimeType: String = "",
)

data class CapturedMediaItem(
    val id: String,
    val url: String,
    val host: String,
    val kind: String, // "HLS" | "DASH" | "MP4" | "DIRECT" | "BLOB_MANIFEST" | "DRM_SIGNAL"
    val sourceEntryId: String?,
    val referer: String,
    val origin: String,
    val variants: List<CapturedMediaVariant> = emptyList(),
    val encryptionMethod: String = "",
    val encryptionKeyUri: String = "",
    val encryptionIv: String = "",
    val drmKeySystem: String = "",
    val psshBase64: String = "",
    val segmentProbe: SegmentProbeResult? = null,
    val manifestBlobId: String? = null,
    val capturedAtMs: Long = System.currentTimeMillis(),
)

data class SplitManifestPair(
    val id: String,
    val host: String,
    val videoUrl: String,
    val audioUrl: String,
    val audioLanguage: String = "",
    val audioLabel: String = "",
    val note: String = "",
)

data class CapturedSubtitleTrack(
    val id: String,
    val url: String,
    val format: String, // "VTT" | "SRT" | "ASS" | "TTML"
    val language: String = "",
    val normalizedLang: String = "",
    val label: String = "",
    val source: String = "", // "network" | "manifest" | "dom"
    val blobId: String? = null,
)

data class CapturedHookEvent(
    val id: String,
    val timestampMs: Long,
    val category: String,
    val pageUrl: String,
    val summary: String,
    val preview: String,
    val metadata: Map<String, String> = emptyMap(),
    val blobId: String? = null,
    val isPrivate: Boolean = false,
)

data class CapturedCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val httpOnly: Boolean,
    val secure: Boolean,
    val sameSite: String,
    val isAuthOrChallenge: Boolean,
)

data class FormCapture(
    val action: String,
    val method: String,
    val id: String = "",
    val hiddenInputs: Map<String, String> = emptyMap(),
    val inputNames: List<String> = emptyList(),
)

data class DataAttrHit(
    val tag: String,
    val text: String,
    val attrs: Map<String, String>,
)

data class DownloadLinkItem(
    val href: String,
    val text: String,
    val category: String = "direct", // "direct" | "magnet" | "torrent" | "hoster:<name>"
)

data class CapturedDomSnapshot(
    val id: String,
    val timestampMs: Long,
    val url: String,
    val title: String,
    val origin: String,
    val referrer: String,
    val iframeUrls: List<String>,
    val mediaElementUrls: List<String>,
    val downloadLinks: List<Pair<String, String>>,
    val localStorage: Map<String, String>,
    val sessionStorage: Map<String, String>,
    val playersDetected: List<String>,
    val inlineMediaUrls: List<String>,
    val rawSnapshotBlobId: String?,
    val isPrivate: Boolean = false,
    val forms: List<FormCapture> = emptyList(),
    val countdownHints: List<String> = emptyList(),
    val dataAttributes: List<DataAttrHit> = emptyList(),
    val classifiedDownloads: List<DownloadLinkItem> = emptyList(),
    val indexedDb: Map<String, Map<String, List<String>>> = emptyMap(),
    val cacheStorage: Map<String, List<String>> = emptyMap(),
)

data class JourneyNode(
    val id: String,
    val timestampMs: Long,
    val kind: String, // NAVIGATE | CLICK | FORM_SUBMIT | REDIRECT | IFRAME_LOAD | POPUP | STREAM_FOUND | DOWNLOAD_FOUND
    val fromUrl: String,
    val toUrl: String,
    val statusCode: Int = 0,
    val frameId: Int = 0,
    val parentFrameId: Int = -1,
    val detail: String = "",
)

data class PickedSelector(
    val id: String,
    val cssSelector: String,
    val role: String,
    val matchCount: Int,
    val sampleText: String,
    val sampleAttr: String,
    val pageUrl: String,
    val capturedAtMs: Long = System.currentTimeMillis(),
)

data class CapturedSourceMap(
    val scriptUrl: String,
    val mapUrl: String,
    val blobId: String,
    val sizeBytes: Int,
)

data class ValueTraceHit(
    val sourceKind: String, // "JSON" | "Body" | "Header" | "Cookie" | "Storage" | "IndexedDB" | "Hook" | "DOM"
    val location: String,
    val jsonPath: String = "",
    val snippet: String,
    val entryId: String? = null,
)

data class EndpointCluster(
    val method: String,
    val host: String,
    val templatePath: String,
    val hitCount: Int,
    val statuses: List<Int>,
    val sampleEntryId: String,
    val sampleUrl: String,
)

data class SavedSessionSummary(
    val id: String,
    val title: String,
    val primaryHost: String,
    val savedAtMs: Long,
    val requestCount: Int,
    val mediaCount: Int,
    val journeyCount: Int,
    val selectorCount: Int,
)

data class SessionDiffSummary(
    val leftTitle: String,
    val rightTitle: String,
    val addedHosts: List<String>,
    val removedHosts: List<String>,
    val addedEndpoints: List<String>,
    val removedEndpoints: List<String>,
    val addedMediaUrls: List<String>,
    val removedMediaUrls: List<String>,
    val addedCookies: List<String>,
    val removedCookies: List<String>,
)

data class CustomReplayRequest(
    val method: String = "GET",
    val url: String = "",
    val headersText: String = "",
    val cookieHeader: String = "",
    val body: String = "",
)

data class CustomReplayResponse(
    val statusCode: Int,
    val contentType: String,
    val durationMs: Long,
    val bodyBytes: Long,
    val resHeaders: Map<String, String>,
    val bodyPreview: String,
    val curlCommand: String,
    val error: String = "",
)

data class ReplayDiagnosticResult(
    val entryId: String,
    val url: String,
    val browserStatus: Int,
    val okHttpStatus: Int,
    val okHttpContentType: String,
    val okHttpBodyBytes: Long,
    val okHttpDurationMs: Long,
    val okHttpChallengeSignals: List<String>,
    val verdict: String,
    val requiredHeaders: List<String> = emptyList(),
    val optionalHeadersDropped: List<String> = emptyList(),
    val minimalCurl: String = "",
    val error: String = "",
    val testedAtMs: Long = System.currentTimeMillis(),
)

data class DeobfuscateResult(
    val sourceBlobId: String,
    val unpackedBlobId: String?,
    val stages: List<String>,
    val urls: List<String>,
    val apiPaths: List<String>,
    val tokens: List<String>,
    val truncated: Boolean,
    val error: String = "",
)

enum class CaptureMitmStatus { OFF, STARTING, ACTIVE, ERROR }

data class CaptureSessionState(
    val sessionId: String = "",
    val active: Boolean = false,
    val startedAtMs: Long = 0L,
    val preset: CapturePreset = CapturePreset.SMART,
    val enabledModules: Set<CaptureModule> = CaptureModule.entries.toSet(),
    val floatingPillEnabled: Boolean = true,
    val antiTrapShieldEnabled: Boolean = false,
    val privacyShieldEnabled: Boolean = true,
    val strictPrivacyMode: Boolean = false,
    val containsPrivateData: Boolean = false,
    val mitmEnabled: Boolean = false,
    val mitmStatus: CaptureMitmStatus = CaptureMitmStatus.OFF,
    val mitmCertTrusted: Boolean = false,
    val mitmAutoPromptEnabled: Boolean = true,
    val mitmRecommendedReason: String? = null,
    val mitmDismissedHost: String = "",
    val mitmPacketCount: Long = 0L,
    val mitmError: String? = null,
    val networkEntries: List<CapturedNetworkEntry> = emptyList(),
    val mediaItems: List<CapturedMediaItem> = emptyList(),
    val splitManifestPairs: List<SplitManifestPair> = emptyList(),
    val subtitleTracks: List<CapturedSubtitleTrack> = emptyList(),
    val segmentProbes: List<SegmentProbeResult> = emptyList(),
    val hookEvents: List<CapturedHookEvent> = emptyList(),
    val cookiesByHost: Map<String, List<CapturedCookie>> = emptyMap(),
    val domSnapshots: List<CapturedDomSnapshot> = emptyList(),
    val journeyNodes: List<JourneyNode> = emptyList(),
    val pickedSelectors: List<PickedSelector> = emptyList(),
    val sourceMapsByUrl: Map<String, CapturedSourceMap> = emptyMap(),
    val replayResults: Map<String, ReplayDiagnosticResult> = emptyMap(),
    val deobfuscatedByBlob: Map<String, DeobfuscateResult> = emptyMap(),
    val savedSessions: List<SavedSessionSummary> = emptyList(),
    val lastCustomReplay: CustomReplayResponse? = null,
    val filteredNoiseCount: Int = 0,
    val deduplicatedCount: Int = 0,
    val spoolBytes: Long = 0L,
    val busyActionLabel: String? = null,
) {
    val totalCapturedCount: Int
        get() = networkEntries.size + hookEvents.size + domSnapshots.size + cookiesByHost.values.sumOf { it.size }
}

// --- Section: CaptureDiskSpool ---

/**
 * Bounded, SHA-256 deduplicated temporary disk spool inside [Context.getCacheDir]
 * so large JS bundles, WASM binaries, manifests, source maps, and DOM snapshots stay off the JVM heap.
 */
internal class CaptureDiskSpool(context: Context, sessionId: String) {

    companion object {
        private const val MAX_SPOOL_BYTES = 64L * 1024L * 1024L
        private const val MAX_SINGLE_BLOB_BYTES = 10L * 1024L * 1024L
    }

    private val lock = Any()
    private val rootDir: File = File(File(context.applicationContext.cacheDir, "uh_capture_spool"), sanitizeId(sessionId))
        .apply { mkdirs() }
    private val accessOrder = LinkedHashMap<String, Long>(64, 0.75f, true)
    private var totalBytesCached: Long = 0L

    fun writeUtf8(text: String, ext: String = "txt"): String? {
        if (text.isEmpty()) return null
        return writeBytes(text.toByteArray(Charsets.UTF_8), ext)
    }

    fun writeBytes(bytes: ByteArray, ext: String = "bin"): String? {
        if (bytes.isEmpty() || bytes.size > MAX_SINGLE_BLOB_BYTES) return null
        val safeExt = ext.lowercase().filter { it.isLetterOrDigit() }.take(8).ifBlank { "bin" }
        val hash = sha256Short(bytes)
        val blobId = "${hash}_${bytes.size}.$safeExt"
        synchronized(lock) {
            val file = File(rootDir, blobId)
            if (file.exists()) {
                accessOrder[blobId] = file.length()
                return blobId
            }
            evictIfNeeded(bytes.size.toLong())
            return runCatching {
                if (!rootDir.exists()) rootDir.mkdirs()
                file.writeBytes(bytes)
                val len = bytes.size.toLong()
                accessOrder[blobId] = len
                totalBytesCached += len
                blobId
            }.getOrNull()
        }
    }

    fun readUtf8(blobId: String?, maxChars: Int = 250_000): String {
        val bytes = readBytes(blobId) ?: return ""
        val decoded = String(bytes, Charsets.UTF_8)
        return if (decoded.length > maxChars) decoded.substring(0, maxChars) else decoded
    }

    fun readBytes(blobId: String?): ByteArray? {
        if (blobId.isNullOrBlank()) return null
        val safeName = blobId.substringAfterLast('/').substringAfterLast('\\')
        synchronized(lock) {
            val file = File(rootDir, safeName)
            if (!file.exists() || !file.isFile) return null
            accessOrder[safeName] = file.length()
            return runCatching { file.readBytes() }.getOrNull()
        }
    }

    fun totalBytes(): Long = synchronized(lock) { totalBytesCached }

    fun clearAll() {
        synchronized(lock) {
            accessOrder.clear()
            totalBytesCached = 0L
            runCatching { rootDir.deleteRecursively() }
        }
    }

    private fun evictIfNeeded(incomingBytes: Long) {
        val iter = accessOrder.entries.iterator()
        while (totalBytesCached + incomingBytes > MAX_SPOOL_BYTES && iter.hasNext()) {
            val oldest = iter.next()
            runCatching { File(rootDir, oldest.key).delete() }
            totalBytesCached = (totalBytesCached - oldest.value).coerceAtLeast(0L)
            iter.remove()
        }
    }

    private fun sha256Short(bytes: ByteArray): String = try {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        digest.take(10).joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        bytes.contentHashCode().toUInt().toString(16)
    }

    private fun sanitizeId(raw: String): String =
        raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(32).ifBlank { "default" }
}
