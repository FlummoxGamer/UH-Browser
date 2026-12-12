package app.harvester.companion.capture

import android.net.Uri
import kotlin.math.ln

// --- Section: NoiseFilterAndClassifier ---

internal object CaptureAnalyzer {

    private val AD_OR_ANALYTICS_HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "google-analytics.com", "googletagmanager.com",
        "facebook.net", "hotjar.com", "clarity.ms", "mc.yandex.ru", "scorecardresearch.com",
        "adnxs.com", "taboola.com", "outbrain.com", "popads.net", "exoclick.com", "juicyads.com",
        "histats.com", "sentry.io", "datadoghq.com", "newrelic.com", "pagead2.googlesyndication.com",
    )

    private val CHALLENGE_COOKIE_NAMES = setOf(
        "cf_clearance", "__cf_bm", "cf_chl_2", "cf_chl_prog", "datadome", "_abck", "bm_sz",
        "ak_bmsc", "__ddg1_", "__ddg2_", "ddg_last_challenge", "reese84", "px3", "_px3",
        "session", "sessionid", "phpsessid", "auth", "token", "access_token", "jwt",
    )

    private val HLS_RE = Regex("""\.m3u8(?:[?#]|$)|/hls/""", RegexOption.IGNORE_CASE)
    private val DASH_RE = Regex("""\.mpd(?:[?#]|$)|/dash/""", RegexOption.IGNORE_CASE)
    private val SUBTITLE_RE = Regex("""\.(vtt|srt|ass|ssa|ttml|dfxp)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val DIRECT_MEDIA_RE = Regex("""\.(mp4|mkv|webm|mov|avi|flv|m4v|mp3|aac|flac)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val SEGMENT_RE = Regex("""\.(ts|m4s|cmfv|cmfa|seg)(?:[?#]|$)|seg[-_]?\d+""", RegexOption.IGNORE_CASE)
    private val DOWNLOAD_RE = Regex("""\.(zip|rar|7z|tar|gz|apk|iso|exe|pdf|epub|torrent)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
    private val API_PATH_RE = Regex("""/(api|v\d+|ajax|graphql|rpc|embed|source|sources|stream|streams|player|playlist|episode|episodes|movie|series|search|catalog|servers|link|links|download|token|auth)(?:/|[?#]|$)""", RegexOption.IGNORE_CASE)

    fun extractHost(url: String): String =
        runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")

    fun isNoiseUrl(url: String, resourceType: String, preset: CapturePreset): Boolean {
        if (preset == CapturePreset.RAW) return false
        val host = extractHost(url)
        if (preset == CapturePreset.SMART && AD_OR_ANALYTICS_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return true
        }
        if (HLS_RE.containsMatchIn(url) || DASH_RE.containsMatchIn(url) || SUBTITLE_RE.containsMatchIn(url) || DIRECT_MEDIA_RE.containsMatchIn(url)) {
            return false
        }
        val lowerType = resourceType.lowercase()
        if (lowerType in setOf("font", "beacon", "csp_report", "ping")) return true
        if (lowerType in setOf("image", "imageset") && !SEGMENT_RE.containsMatchIn(url)) return true
        if (preset == CapturePreset.SMART && lowerType == "stylesheet") return true
        return false
    }

    fun buildDedupeKey(method: String, url: String, statusCode: Int, reqBodyPreview: String): String {
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        val host = parsed?.host.orEmpty().lowercase()
        val path = parsed?.path.orEmpty()
        val queryKeys = parsed?.queryParameterNames.orEmpty().sorted().joinToString(",")
        return "$method|$host$path|$queryKeys|$statusCode|${reqBodyPreview.hashCode()}"
    }

    fun classifyTags(
        url: String,
        resourceType: String,
        contentType: String,
        bodyPreview: String,
        redirects: List<CapturedRedirectHop>,
        antiBotSignals: List<String>,
    ): Set<String> {
        val tags = linkedSetOf<String>()
        val ct = contentType.lowercase()
        val bodyTrim = bodyPreview.trimStart()

        if (HLS_RE.containsMatchIn(url) || ct.contains("mpegurl") || bodyTrim.startsWith("#EXTM3U")) tags.add("HLS")
        if (DASH_RE.containsMatchIn(url) || ct.contains("dash+xml") || bodyTrim.startsWith("<MPD") || bodyTrim.contains("<MPD ")) tags.add("DASH")
        if (SUBTITLE_RE.containsMatchIn(url) || ct.contains("text/vtt") || ct.contains("subrip") || (bodyTrim.startsWith("WEBVTT") && !isStoryboardVtt(bodyTrim))) {
            tags.add("Subtitle")
        }
        if (DIRECT_MEDIA_RE.containsMatchIn(url) || ct.startsWith("video/") || ct.startsWith("audio/")) tags.add("Media")
        if (DOWNLOAD_RE.containsMatchIn(url) || ct.contains("application/octet-stream")) tags.add("Download")
        if (url.contains(".wasm", ignoreCase = true) || ct.contains("wasm")) tags.add("WASM")
        if (resourceType.equals("script", ignoreCase = true) || ct.contains("javascript") || url.substringBefore('?').endsWith(".js", ignoreCase = true)) {
            tags.add("Script")
        }
        if (
            resourceType.equals("xmlhttprequest", ignoreCase = true) ||
            resourceType.equals("fetch", ignoreCase = true) ||
            ct.contains("application/json") ||
            API_PATH_RE.containsMatchIn(url) ||
            (bodyTrim.startsWith("{") && bodyTrim.endsWith("}")) ||
            (bodyTrim.startsWith("[") && bodyTrim.endsWith("]"))
        ) {
            tags.add("API")
        }
        if (resourceType.equals("main_frame", ignoreCase = true)) tags.add("Page")
        if (resourceType.equals("sub_frame", ignoreCase = true)) tags.add("Iframe")
        if (redirects.isNotEmpty()) tags.add("Redirect")
        if (antiBotSignals.isNotEmpty()) tags.add("Anti-Bot")
        if (url.contains("token=", true) || url.contains("key=", true) || url.contains("auth", true)) tags.add("Auth")
        return tags
    }

    fun detectAntiBotSignals(
        statusCode: Int,
        resHeaders: Map<String, String>,
        bodyPreview: String,
    ): List<String> {
        val signals = linkedSetOf<String>()
        val lowerHeaders = resHeaders.entries.associate { it.key.lowercase() to it.value.lowercase() }
        val server = lowerHeaders["server"].orEmpty()
        val cfMitigated = lowerHeaders["cf-mitigated"].orEmpty()
        if (cfMitigated.contains("challenge")) signals.add("Cloudflare Challenge (cf-mitigated)")
        if (server.contains("cloudflare") && statusCode in setOf(403, 429, 503)) signals.add("Cloudflare HTTP $statusCode")
        if (lowerHeaders.containsKey("x-datadome") || server.contains("datadome")) signals.add("DataDome WAF")
        if (server.contains("ddos-guard")) signals.add("DDoS-Guard")
        if (lowerHeaders["set-cookie"].orEmpty().contains("cf_clearance")) signals.add("Issues cf_clearance")
        if (lowerHeaders["set-cookie"].orEmpty().contains("_abck") || server.contains("akamaighost")) signals.add("Akamai Bot Manager")

        val bodyLower = bodyPreview.take(8000).lowercase()
        if (bodyLower.contains("challenges.cloudflare.com") || bodyLower.contains("cf-turnstile") || bodyLower.contains("just a moment...")) {
            signals.add("Turnstile / JS Challenge Page")
        }
        if (bodyLower.contains("g-recaptcha") || bodyLower.contains("hcaptcha.com")) {
            signals.add("CAPTCHA Gate")
        }
        if (bodyLower.contains("access denied") && statusCode == 403) {
            signals.add("WAF 403 Block")
        }
        return signals.toList()
    }

    fun isAuthOrChallengeCookie(name: String): Boolean {
        val lower = name.lowercase()
        return CHALLENGE_COOKIE_NAMES.any { lower == it || lower.contains(it) } ||
            lower.contains("auth") || lower.contains("token") || lower.contains("sess") || lower.contains("cf_")
    }

    fun isStoryboardVtt(body: String): Boolean {
        if (!body.startsWith("WEBVTT")) return false
        return body.contains("#xywh=") || body.contains("storyboard") || body.contains("sprite")
    }

    // --- Section: StreamAndSubtitleParsers ---

    fun parseHlsManifest(
        manifestUrl: String,
        body: String,
        sourceEntryId: String?,
        referer: String,
        origin: String,
        blobId: String?,
    ): Pair<CapturedMediaItem, List<CapturedSubtitleTrack>> {
        val variants = mutableListOf<CapturedMediaVariant>()
        val subs = mutableListOf<CapturedSubtitleTrack>()
        var encMethod = ""
        var encKeyUri = ""
        var encIv = ""

        val lines = body.lines().map { it.trim() }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val attrs = parseM3u8Attributes(line.substringAfter(':'))
                val nextUrl = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }.orEmpty()
                if (nextUrl.isNotBlank()) {
                    val resolved = resolveUrl(manifestUrl, nextUrl)
                    val res = attrs["RESOLUTION"].orEmpty()
                    val bw = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                    val codecs = attrs["CODECS"].orEmpty()
                    val label = when {
                        res.isNotBlank() -> res
                        bw > 0L -> "${bw / 1000} kbps"
                        else -> "Variant ${variants.size + 1}"
                    }
                    variants.add(CapturedMediaVariant(label, resolved, res, bw, codecs, "application/vnd.apple.mpegurl"))
                }
            } else if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) {
                val attrs = parseM3u8Attributes(line.substringAfter(':'))
                val mediaType = attrs["TYPE"].orEmpty().uppercase()
                val uri = attrs["URI"].orEmpty()
                if (mediaType == "SUBTITLES" && uri.isNotBlank()) {
                    val resolved = resolveUrl(manifestUrl, uri)
                    subs.add(
                        CapturedSubtitleTrack(
                            id = "sub_${resolved.hashCode()}",
                            url = resolved,
                            format = guessSubtitleFormat(resolved, "VTT"),
                            language = attrs["LANGUAGE"].orEmpty(),
                            label = attrs["NAME"].orEmpty(),
                            source = "manifest",
                        ),
                    )
                }
            } else if (line.startsWith("#EXT-X-KEY:", ignoreCase = true) && encMethod.isEmpty()) {
                val attrs = parseM3u8Attributes(line.substringAfter(':'))
                val m = attrs["METHOD"].orEmpty()
                if (m.isNotBlank() && !m.equals("NONE", ignoreCase = true)) {
                    encMethod = m
                    encKeyUri = attrs["URI"]?.let { resolveUrl(manifestUrl, it) }.orEmpty()
                    encIv = attrs["IV"].orEmpty()
                }
            }
            i++
        }

        val item = CapturedMediaItem(
            id = "hls_${manifestUrl.hashCode()}",
            url = manifestUrl,
            host = extractHost(manifestUrl),
            kind = "HLS",
            sourceEntryId = sourceEntryId,
            referer = referer,
            origin = origin,
            variants = variants.distinctBy { it.url },
            encryptionMethod = encMethod,
            encryptionKeyUri = encKeyUri,
            encryptionIv = encIv,
            manifestBlobId = blobId,
        )
        return item to subs.distinctBy { it.url }
    }

    fun parseDashManifest(
        manifestUrl: String,
        body: String,
        sourceEntryId: String?,
        referer: String,
        origin: String,
        blobId: String?,
    ): Pair<CapturedMediaItem, List<CapturedSubtitleTrack>> {
        val variants = mutableListOf<CapturedMediaVariant>()
        val subs = mutableListOf<CapturedSubtitleTrack>()
        var pssh = ""
        var drmSystem = ""

        val repRe = Regex("""<Representation\b([^>]+)>""", RegexOption.IGNORE_CASE)
        repRe.findAll(body).take(24).forEach { match ->
            val attrs = match.groupValues[1]
            val bw = Regex("""bandwidth="(\d+)"""").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val w = Regex("""width="(\d+)"""").find(attrs)?.groupValues?.get(1).orEmpty()
            val h = Regex("""height="(\d+)"""").find(attrs)?.groupValues?.get(1).orEmpty()
            val codecs = Regex("""codecs="([^"]+)"""").find(attrs)?.groupValues?.get(1).orEmpty()
            val mime = Regex("""mimeType="([^"]+)"""").find(attrs)?.groupValues?.get(1).orEmpty()
            val res = if (w.isNotBlank() && h.isNotBlank()) "${w}x$h" else ""
            val label = res.ifBlank { if (bw > 0) "${bw / 1000} kbps" else mime.ifBlank { "Track" } }
            variants.add(CapturedMediaVariant(label, manifestUrl, res, bw, codecs, mime))
        }

        Regex("""<cenc:pssh[^>]*>([A-Za-z0-9+/=\s]+)</cenc:pssh>""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)?.replace(Regex("\\s+"), "")?.let { pssh = it }
        if (body.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true)) {
            drmSystem = "Widevine (edef8ba9-79d6-4ace-a3c8-27dcd51d21ed)"
        } else if (body.contains("9a04f079-9840-4286-ab92-e65be0885f95", ignoreCase = true)) {
            drmSystem = "PlayReady"
        } else if (body.contains("e2719d58-a985-b3c9-781a-b030af78d30e", ignoreCase = true)) {
            drmSystem = "ClearKey"
        }

        Regex("""<BaseURL[^>]*>([^<]+\.(?:vtt|srt|ttml|dfxp)[^<]*)</BaseURL>""", RegexOption.IGNORE_CASE)
            .findAll(body).take(12).forEach { m ->
                val resolved = resolveUrl(manifestUrl, m.groupValues[1].trim())
                subs.add(
                    CapturedSubtitleTrack(
                        id = "sub_${resolved.hashCode()}",
                        url = resolved,
                        format = guessSubtitleFormat(resolved, "VTT"),
                        source = "manifest",
                    ),
                )
            }

        val item = CapturedMediaItem(
            id = "dash_${manifestUrl.hashCode()}",
            url = manifestUrl,
            host = extractHost(manifestUrl),
            kind = "DASH",
            sourceEntryId = sourceEntryId,
            referer = referer,
            origin = origin,
            variants = variants,
            drmKeySystem = drmSystem,
            psshBase64 = pssh,
            manifestBlobId = blobId,
        )
        return item to subs.distinctBy { it.url }
    }

    fun guessSubtitleFormat(url: String, fallback: String = "VTT"): String {
        val m = SUBTITLE_RE.find(url)?.groupValues?.get(1)?.uppercase()
        return m ?: fallback
    }

    private fun parseM3u8Attributes(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val re = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")
        re.findAll(raw).forEach { m ->
            val key = m.groupValues[1].uppercase()
            val value = if (m.groupValues[3].isNotEmpty()) m.groupValues[3] else m.groupValues[4]
            out[key] = value.trim()
        }
        return out
    }

    fun resolveUrl(baseUrl: String, relative: String): String {
        val trimmed = relative.trim()
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return trimmed
        return runCatching { java.net.URI(baseUrl).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    // --- Section: SegmentByteSniffer ---

    fun sniffSegmentBytes(
        url: String,
        bytes: ByteArray,
        sampleBlobId: String?,
    ): SegmentProbeResult {
        val host = extractHost(url)
        val hex = bytes.take(32).joinToString("") { "%02x".format(it) }
        val entropy = shannonEntropy(bytes)

        if (bytes.size >= 4 && bytes[0] == 0x47.toByte() && (bytes.size < 189 || bytes[188] == 0x47.toByte())) {
            return SegmentProbeResult(
                url = url,
                host = host,
                magicHex = hex,
                classification = "Standard MPEG-TS",
                disguiseOffset = 0,
                entropy = entropy,
                sampleBlobId = sampleBlobId,
                notes = "Clean 188-byte MPEG-TS sync header (0x47) at byte 0.",
            )
        }
        if (bytes.size >= 8) {
            val box = String(bytes, 4, 4, Charsets.ISO_8859_1)
            if (box in setOf("ftyp", "moof", "styp", "sidx", "mdat", "moov")) {
                return SegmentProbeResult(
                    url = url,
                    host = host,
                    magicHex = hex,
                    classification = "Standard fMP4 / ISO-BMFF ($box)",
                    disguiseOffset = 0,
                    entropy = entropy,
                    sampleBlobId = sampleBlobId,
                    notes = "Valid MP4/fMP4 box signature '$box' at offset 4.",
                )
            }
        }
        if (bytes.size >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() && bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()) {
            return SegmentProbeResult(
                url = url,
                host = host,
                magicHex = hex,
                classification = "Standard Matroska / WebM (EBML)",
                disguiseOffset = 0,
                entropy = entropy,
                sampleBlobId = sampleBlobId,
                notes = "Valid EBML header (1A 45 DF A3).",
            )
        }

        // Check fake image disguise (PNG, GIF, JPEG, BMP, WebP) prepended before MPEG-TS
        val fakeHeader = when {
            hex.startsWith("89504e470d0a1a0a") -> "Disguised PNG Header"
            hex.startsWith("474946383961") || hex.startsWith("474946383761") -> "Disguised GIF Header"
            hex.startsWith("ffd8ff") -> "Disguised JPEG Header"
            hex.startsWith("424d") -> "Disguised BMP Header"
            hex.startsWith("52494646") && hex.length >= 24 && hex.substring(16, 24) == "57454250" -> "Disguised WebP Header"
            else -> null
        }

        val tsOffset = findEmbeddedMpegTsOffset(bytes)
        if (fakeHeader != null) {
            val offsetNote = if (tsOffset > 0) {
                "MPEG-TS 0x47 sync detected at byte offset $tsOffset — strip first $tsOffset bytes to recover clean TS."
            } else {
                "Fake image magic bytes detected; check player JS for header-skip offset or XOR transform."
            }
            return SegmentProbeResult(
                url = url,
                host = host,
                magicHex = hex,
                classification = "$fakeHeader + Stream",
                disguiseOffset = tsOffset,
                entropy = entropy,
                sampleBlobId = sampleBlobId,
                notes = offsetNote,
            )
        }

        if (tsOffset > 0) {
            return SegmentProbeResult(
                url = url,
                host = host,
                magicHex = hex,
                classification = "Prepended Junk Header + MPEG-TS",
                disguiseOffset = tsOffset,
                entropy = entropy,
                sampleBlobId = sampleBlobId,
                notes = "Non-standard prefix of $tsOffset bytes before valid 188-byte MPEG-TS packets.",
            )
        }

        val suspectLabel = if (entropy >= 7.6) "Encrypted / AES / XOR Suspect" else "Custom / Obfuscated Container"
        return SegmentProbeResult(
            url = url,
            host = host,
            magicHex = hex,
            classification = suspectLabel,
            disguiseOffset = -1,
            entropy = entropy,
            sampleBlobId = sampleBlobId,
            notes = "Unrecognized header (entropy ${"%.2f".format(entropy)}/8.0). Inspect HLS #EXT-X-KEY, WebCrypto, or WASM hooks.",
        )
    }

    private fun findEmbeddedMpegTsOffset(bytes: ByteArray): Int {
        val maxStart = (bytes.size - 377).coerceAtMost(2048)
        if (maxStart <= 0) return -1
        for (offset in 1..maxStart) {
            if (bytes[offset] == 0x47.toByte() &&
                bytes[offset + 188] == 0x47.toByte() &&
                bytes[offset + 376] == 0x47.toByte()
            ) {
                return offset
            }
        }
        return -1
    }

    private fun shannonEntropy(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val counts = IntArray(256)
        for (b in bytes) counts[b.toInt() and 0xFF]++
        val n = bytes.size.toDouble()
        var h = 0.0
        for (c in counts) {
            if (c > 0) {
                val p = c / n
                h -= p * (ln(p) / ln(2.0))
            }
        }
        return h
    }

    // --- Section: UniversalIntelligenceSynthesizer ---

    data class UniversalSiteIntelligence(
        val primaryHosts: List<String>,
        val apiEndpoints: List<CapturedNetworkEntry>,
        val mediaItems: List<CapturedMediaItem>,
        val subtitleTracks: List<CapturedSubtitleTrack>,
        val downloadLinks: List<Pair<String, String>>,
        val antiBotFindings: List<String>,
        val authCookies: List<CapturedCookie>,
        val iframeChain: List<String>,
        val playersDetected: List<String>,
        val cryptoHighlights: List<CapturedHookEvent>,
        val wasmHighlights: List<CapturedHookEvent>,
        val websocketUrls: List<String>,
    )

    fun synthesizeIntelligence(state: CaptureSessionState): UniversalSiteIntelligence {
        val hosts = linkedSetOf<String>()
        state.domSnapshots.forEach { if (it.origin.isNotBlank()) hosts.add(extractHost(it.url)) }
        state.networkEntries.filter { "Page" in it.tags || "API" in it.tags }.forEach {
            if (it.host.isNotBlank()) hosts.add(it.host)
        }
        val apis = state.networkEntries.filter { "API" in it.tags || "Auth" in it.tags }.take(120)
        val downloads = linkedMapOf<String, String>()
        state.domSnapshots.forEach { snap ->
            snap.downloadLinks.forEach { (href, label) -> downloads.putIfAbsent(href, label) }
        }
        state.networkEntries.filter { "Download" in it.tags }.forEach { e ->
            downloads.putIfAbsent(e.url, "${e.method} ${e.statusCode}")
        }

        val antiBot = linkedSetOf<String>()
        state.networkEntries.forEach { e ->
            e.antiBotSignals.forEach { sig -> antiBot.add("${e.host}: $sig") }
        }
        state.replayResults.values.forEach { r ->
            if (r.verdict.contains("Blocked", true) || r.verdict.contains("Cookie", true)) {
                antiBot.add("${extractHost(r.url)}: ${r.verdict}")
            }
        }

        val authCookies = state.cookiesByHost.values.flatten().filter { it.isAuthOrChallenge }
            .distinctBy { "${it.domain}|${it.name}" }
        val iframes = state.domSnapshots.flatMap { it.iframeUrls }.distinct()
        val players = state.domSnapshots.flatMap { it.playersDetected }.distinct()
        val crypto = state.hookEvents.filter { it.category == "crypto" }.take(40)
        val wasm = state.hookEvents.filter { it.category.startsWith("wasm") }.take(40)
        val wsUrls = state.hookEvents.filter { it.category == "websocket" }
            .mapNotNull { it.metadata["url"]?.takeIf { u -> u.isNotBlank() } }
            .distinct()

        return UniversalSiteIntelligence(
            primaryHosts = hosts.filter { it.isNotBlank() }.take(16),
            apiEndpoints = apis,
            mediaItems = state.mediaItems,
            subtitleTracks = state.subtitleTracks,
            downloadLinks = downloads.entries.map { it.key to it.value },
            antiBotFindings = antiBot.toList(),
            authCookies = authCookies,
            iframeChain = iframes,
            playersDetected = players,
            cryptoHighlights = crypto,
            wasmHighlights = wasm,
            websocketUrls = wsUrls,
        )
    }
}
