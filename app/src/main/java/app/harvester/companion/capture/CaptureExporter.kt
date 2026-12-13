package app.harvester.companion.capture

import android.content.Context
import app.harvester.companion.BuildConfig
import app.harvester.companion.DownloadHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// --- Section: CaptureExporter ---

internal object CaptureExporter {

    private const val EXPORT_SUBFOLDER = "UH/CaptureStudio"

    suspend fun export(
        context: Context,
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
        format: CaptureExportFormat,
        redactSecrets: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        val brain = CaptureSiteBrain.analyze(context, state)
        val intel = CaptureAnalyzer.synthesizeIntelligence(state)
        val strict = redactSecrets && state.strictPrivacyMode
        val primaryHost = brain.primaryHost
            .ifBlank { intel.primaryHosts.firstOrNull().orEmpty() }
            .replace(Regex("[^a-zA-Z0-9.-]"), "_")
            .take(28)
            .ifBlank { "session" }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val prefix = when (format) {
            CaptureExportFormat.SUMMARY_MD -> "summary"
            CaptureExportFormat.FULL_REPORT_MD -> "report"
            CaptureExportFormat.COMPACT_ZIP -> "bundle"
            CaptureExportFormat.STRUCTURED_JSON -> "data"
            CaptureExportFormat.HAR_1_2 -> "network"
            CaptureExportFormat.CURL_SCRIPT -> "replay"
        }
        val filename = "${prefix}_${primaryHost}_$ts.${format.ext}"

        val bytes: ByteArray = when (format) {
            CaptureExportFormat.SUMMARY_MD ->
                buildSummaryMarkdown(state, brain, intel, redactSecrets, strict).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.FULL_REPORT_MD ->
                buildFullConsolidatedReport(state, brain, intel, spool, redactSecrets, strict).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.COMPACT_ZIP ->
                buildCompactSixFileZip(state, brain, intel, spool, redactSecrets, strict)
            CaptureExportFormat.STRUCTURED_JSON ->
                buildStructuredJson(state, brain, intel, redactSecrets, strict).toString(2).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.HAR_1_2 ->
                buildHar12Json(state, spool, redactSecrets, strict).toString(2).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.CURL_SCRIPT ->
                buildCurlScript(state, intel, redactSecrets, strict).toByteArray(Charsets.UTF_8)
        }

        val ok = DownloadHelper.saveBytesToDownloads(
            ctx = context.applicationContext,
            filename = filename,
            bytes = bytes,
            mime = format.mime,
            subfolder = EXPORT_SUBFOLDER,
        )
        if (ok) "$EXPORT_SUBFOLDER/$filename" else null
    }

    // --- Section: CompactSixFileZip ---

    private fun buildCompactSixFileZip(
        state: CaptureSessionState,
        brain: SiteBrainReport,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        spool: CaptureDiskSpool?,
        redact: Boolean,
        strict: Boolean,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun putText(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            putText("01_summary_briefing.md", buildSummaryMarkdown(state, brain, intel, redact, strict))
            putText("02_streams_media_downloads.md", buildMediaAndDownloadsSection(state, brain, spool, redact, strict, standalone = true))
            putText("03_network_apis.md", buildNetworkApisSection(state, spool, redact, strict, standalone = true))
            putText("04_scripts_and_hooks.md", buildScriptsAndHooksSection(state, spool, redact, strict, standalone = true))
            putText("05_dom_storage_journey.md", buildDomStorageJourneySection(state, redact, strict, standalone = true))
            putText("06_structured_data.json", buildStructuredJson(state, brain, intel, redact, strict).toString(2))
        }
        return baos.toByteArray()
    }

    // --- Section: SummaryMarkdown ---

    fun buildSummaryMarkdown(
        state: CaptureSessionState,
        brain: SiteBrainReport,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redact: Boolean,
        strict: Boolean,
    ): String {
        val sb = StringBuilder()
        val clusters = EndpointClustererAndValueTracer.clusterEndpoints(state.networkEntries)
        sb.appendLine("# Capture Studio — Bloat-Free Summary")
        sb.appendLine()
        sb.appendLine("- **Site Type**: ${brain.archetypeLabel}")
        sb.appendLine("- **Primary Host**: `${brain.primaryHost.ifBlank { "unknown" }}`")
        sb.appendLine("- **Privacy Shield**: ${if (!redact) "Off (Raw)" else if (strict) "Strict Redaction" else "Smart Shield (PII & personal logins masked)"}")
        sb.appendLine("- **Coverage**: ${brain.collectedCount}/${brain.totalCount} key areas (${brain.progressPercent}%) • ${state.networkEntries.size} requests (${clusters.size} unique endpoints) • ${state.mediaItems.size} streams • ${state.subtitleTracks.size} subtitles • ${brain.downloadLinksCount} downloads")
        if (brain.detectedPlayers.isNotEmpty()) sb.appendLine("- **Players**: ${brain.detectedPlayers.joinToString(", ")}")
        if (brain.detectedCdns.isNotEmpty()) sb.appendLine("- **CDNs**: ${brain.detectedCdns.joinToString(", ")}")
        if (brain.detectedHosters.isNotEmpty()) sb.appendLine("- **Hosters / Embeds**: ${brain.detectedHosters.joinToString(", ")}")
        if (brain.detectedWafs.isNotEmpty()) sb.appendLine("- **Protection / WAF**: ${brain.detectedWafs.joinToString(", ")}")
        if (brain.serverMirrors.isNotEmpty()) sb.appendLine("- **Server Mirrors (${brain.serverMirrors.size})**: ${brain.serverMirrors.joinToString(", ") { "`$it`" }}")
        sb.appendLine()

        sb.appendLine("## Collection Checklist")
        brain.checklist.forEach { item ->
            val mark = if (item.collected) "[x]" else "[ ]"
            sb.appendLine("- $mark **${item.title}** — ${item.detail}" + if (!item.collected) " _(Next: ${item.nextStep})_" else "")
        }
        sb.appendLine()

        if (state.mediaItems.isNotEmpty()) {
            sb.appendLine("## Video & Audio Streams (${state.mediaItems.size})")
            state.mediaItems.distinctBy { it.url }.take(35).forEachIndexed { idx, m ->
                val cleanUrl = CapturePrivacyShield.sanitizeUrl(m.url, redact, strict)
                sb.appendLine("${idx + 1}. **[${m.kind}]** `$cleanUrl`")
                if (m.referer.isNotBlank()) sb.appendLine("   - Referer: `${CapturePrivacyShield.sanitizeUrl(m.referer, redact, strict)}`")
                if (m.variants.isNotEmpty()) {
                    sb.appendLine("   - Variants: ${m.variants.take(8).joinToString(", ") { it.resolution.ifBlank { it.label }.ifBlank { "stream" } }}")
                }
                if (m.encryptionMethod.isNotBlank() || m.drmKeySystem.isNotBlank()) {
                    sb.appendLine("   - Encryption/DRM: `${m.encryptionMethod.ifBlank { m.drmKeySystem }}`")
                }
            }
            sb.appendLine()
        }

        if (state.subtitleTracks.isNotEmpty()) {
            sb.appendLine("## Subtitles (${state.subtitleTracks.size})")
            state.subtitleTracks.distinctBy { it.url }.take(30).forEach { s ->
                val lang = s.normalizedLang.ifBlank { s.language }.ifBlank { s.label }.ifBlank { "auto" }
                sb.appendLine("- **[${s.format} • $lang]** `${CapturePrivacyShield.sanitizeUrl(s.url, redact, strict)}`")
            }
            sb.appendLine()
        }

        val downloads = collectUniqueDownloads(state)
        if (downloads.isNotEmpty()) {
            sb.appendLine("## Download & Hoster Links (${downloads.size})")
            downloads.take(35).forEach { (cat, label, url) ->
                sb.appendLine("- **[$cat]** ${label.ifBlank { "Link" }} -> `${CapturePrivacyShield.sanitizeUrl(url, redact, strict)}`")
            }
            sb.appendLine()
        }

        if (clusters.isNotEmpty()) {
            sb.appendLine("## Key API & Resource Endpoints (${clusters.size})")
            clusters.take(40).forEach { c ->
                sb.appendLine("- `${c.method} https://${c.host}${c.templatePath}` (${c.hitCount}x • HTTP ${c.statuses.joinToString("/")})")
            }
            sb.appendLine()
        }

        val keyCookies = state.cookiesByHost.values.flatten().filter { it.isAuthOrChallenge }.distinctBy { "${it.domain}:${it.name}" }
        if (keyCookies.isNotEmpty()) {
            sb.appendLine("## Session & Challenge Cookies (${keyCookies.size})")
            keyCookies.take(25).forEach { c ->
                val masked = CapturePrivacyShield.maskCookieValue(c.name, c.value, redact, strict)
                sb.appendLine("- `${c.domain}` • `${c.name}=${masked.take(64)}`")
            }
            sb.appendLine()
        }

        if (state.pickedSelectors.isNotEmpty()) {
            sb.appendLine("## Picked CSS Selectors (${state.pickedSelectors.size})")
            state.pickedSelectors.forEach { s ->
                sb.appendLine("- **${s.role}**: `${s.cssSelector}` (${s.matchCount} matches) — sample: `${s.sampleText.take(60)}`")
            }
            sb.appendLine()
        }

        return sb.toString().trimEnd() + "\n"
    }

    // --- Section: FullConsolidatedReport ---

    private fun buildFullConsolidatedReport(
        state: CaptureSessionState,
        brain: SiteBrainReport,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        spool: CaptureDiskSpool?,
        redact: Boolean,
        strict: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("# Capture Studio — Single-File Full Consolidated Report")
        sb.appendLine()
        sb.appendLine("> Generated by UH Browser ${BuildConfig.VERSION_NAME} • Session `${state.sessionId}` • All sections deduplicated and privacy-checked.")
        sb.appendLine()
        sb.appendLine("---")
        sb.appendLine()
        sb.appendLine(buildSummaryMarkdown(state, brain, intel, redact, strict))
        sb.appendLine("---")
        sb.appendLine()
        sb.appendLine(buildMediaAndDownloadsSection(state, brain, spool, redact, strict, standalone = false))
        sb.appendLine("---")
        sb.appendLine()
        sb.appendLine(buildNetworkApisSection(state, spool, redact, strict, standalone = false))
        sb.appendLine("---")
        sb.appendLine()
        sb.appendLine(buildScriptsAndHooksSection(state, spool, redact, strict, standalone = false))
        sb.appendLine("---")
        sb.appendLine()
        sb.appendLine(buildDomStorageJourneySection(state, redact, strict, standalone = false))
        return sb.toString()
    }

    // --- Section: MergedTopicFiles ---

    private fun buildMediaAndDownloadsSection(
        state: CaptureSessionState,
        brain: SiteBrainReport,
        spool: CaptureDiskSpool?,
        redact: Boolean,
        strict: Boolean,
        standalone: Boolean,
    ): String {
        val sb = StringBuilder()
        if (standalone) sb.appendLine("# 02 — Streams, Media, Subtitles & Downloads\n") else sb.appendLine("## Detailed Media, Manifests & Downloads\n")
        if (brain.serverMirrors.isNotEmpty()) {
            sb.appendLine("### Detected Server Mirrors (${brain.serverMirrors.size})")
            brain.serverMirrors.forEach { sb.appendLine("- `$it`") }
            sb.appendLine()
        }
        if (state.mediaItems.isNotEmpty()) {
            sb.appendLine("### Streams & Parsed Manifests (${state.mediaItems.size})")
            state.mediaItems.distinctBy { it.url }.forEachIndexed { idx, m ->
                sb.appendLine("#### Stream ${idx + 1}: [${m.kind}] ${m.host}")
                sb.appendLine("- URL: `${CapturePrivacyShield.sanitizeUrl(m.url, redact, strict)}`")
                if (m.referer.isNotBlank()) sb.appendLine("- Referer: `${CapturePrivacyShield.sanitizeUrl(m.referer, redact, strict)}`")
                if (m.origin.isNotBlank()) sb.appendLine("- Origin: `${m.origin}`")
                if (m.encryptionMethod.isNotBlank()) sb.appendLine("- Encryption: `${m.encryptionMethod}` key=`${m.encryptionKeyUri}` iv=`${m.encryptionIv}`")
                if (m.drmKeySystem.isNotBlank()) sb.appendLine("- DRM: `${m.drmKeySystem}`")
                if (m.variants.isNotEmpty()) {
                    sb.appendLine("- Variants (${m.variants.size}):")
                    m.variants.take(16).forEach { v ->
                        sb.appendLine("  - `${v.resolution.ifBlank { v.label }.ifBlank { "variant" }}` (${v.codecs.ifBlank { v.mimeType }}) -> `${CapturePrivacyShield.sanitizeUrl(v.url, redact, strict)}`")
                    }
                }
                val manifestText = spool?.readUtf8(m.manifestBlobId, 12_000).orEmpty().trim()
                if (manifestText.isNotBlank()) {
                    val cleanMan = CapturePrivacyShield.sanitizeText(manifestText, redact, strict)
                    sb.appendLine("```text\n${cleanMan.take(4000)}\n```")
                }
                sb.appendLine()
            }
        }
        if (state.splitManifestPairs.isNotEmpty()) {
            sb.appendLine("### Split Video + Audio Pairs (${state.splitManifestPairs.size})")
            state.splitManifestPairs.forEach { sp ->
                sb.appendLine("- **${sp.host}** (${sp.audioLabel.ifBlank { sp.audioLanguage }}): video=`${CapturePrivacyShield.sanitizeUrl(sp.videoUrl, redact, strict)}` | audio=`${CapturePrivacyShield.sanitizeUrl(sp.audioUrl, redact, strict)}`")
            }
            sb.appendLine()
        }
        if (state.segmentProbes.isNotEmpty()) {
            sb.appendLine("### Segment & XOR Analysis (${state.segmentProbes.size})")
            state.segmentProbes.forEach { p ->
                sb.appendLine("- **${p.host}**: ${p.classification} • magic=`${p.magicHex}` • entropy=${"%.2f".format(p.entropy)}")
                if (p.derivedXorKeyHex.isNotBlank()) sb.appendLine("  - Derived XOR Key: `${p.derivedXorKeyHex}` (`${p.derivedXorAscii}`) — ${p.xorNote}")
            }
            sb.appendLine()
        }
        val downloads = collectUniqueDownloads(state)
        if (downloads.isNotEmpty()) {
            sb.appendLine("### All Download & File-Hoster Links (${downloads.size})")
            downloads.forEach { (cat, label, url) ->
                sb.appendLine("- **[$cat]** ${label.ifBlank { "Download" }} -> `${CapturePrivacyShield.sanitizeUrl(url, redact, strict)}`")
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun buildNetworkApisSection(
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
        redact: Boolean,
        strict: Boolean,
        standalone: Boolean,
    ): String {
        val sb = StringBuilder()
        if (standalone) sb.appendLine("# 03 — Network Requests & API Payloads\n") else sb.appendLine("## Detailed API & Network Requests\n")
        val relevant = state.networkEntries
            .filter { "API" in it.tags || "Page" in it.tags || "Auth" in it.tags || "HLS" in it.tags || "DASH" in it.tags || "Download" in it.tags || it.redirects.isNotEmpty() }
            .ifEmpty { state.networkEntries }
            .take(100)

        relevant.forEachIndexed { idx, e ->
            val cleanUrl = CapturePrivacyShield.sanitizeUrl(e.url, redact, strict)
            sb.appendLine("### ${idx + 1}. ${e.method} ${e.statusCode} — `$cleanUrl`")
            sb.appendLine("- Tags: ${e.tags.joinToString(", ").ifBlank { e.resourceType }} • Source: ${e.captureSource} • Duration: ${e.durationMs}ms • Hits: ${e.hitCount}x")
            if (e.ja3Fingerprint.isNotBlank() || e.alpnProtocol.isNotBlank()) {
                sb.appendLine("- TLS Telemetry: ${if (e.alpnProtocol.isNotBlank()) "ALPN=`${e.alpnProtocol}` " else ""}${if (e.ja3Fingerprint.isNotBlank()) "JA3=`${e.ja3Fingerprint}`" else ""}")
            }
            if (e.redirects.isNotEmpty()) {
                sb.appendLine("- Redirects: ${e.redirects.joinToString(" -> ") { "${it.statusCode} ${CapturePrivacyShield.sanitizeUrl(it.to, redact, strict)}" }}")
            }
            val safeReq = CapturePrivacyShield.sanitizeHeaders(e.reqHeaders, redact, strict)
            val keyHdrs = safeReq.filterKeys { it.lowercase(Locale.ROOT) in setOf("referer", "origin", "content-type", "authorization", "x-requested-with", "cookie") }
            if (keyHdrs.isNotEmpty()) {
                sb.appendLine("- Key Request Headers: ${keyHdrs.entries.joinToString(" | ") { "`${it.key}: ${it.value.take(120)}`" }}")
            }
            if (e.reqBodyPreview.isNotBlank()) {
                val safeBody = CapturePrivacyShield.sanitizeText(e.reqBodyPreview, redact, strict)
                sb.appendLine("- Request Body: `${safeBody.take(500).replace("\n", " ")}`")
            }
            if (e.bodyEncoding == "utf8" && ("API" in e.tags || e.contentType.contains("json", true))) {
                val preview = spool?.readUtf8(e.bodyBlobId, 3000).orEmpty().trim()
                if (preview.isNotBlank()) {
                    sb.appendLine("```json\n${CapturePrivacyShield.sanitizeText(preview, redact, strict).take(2200)}\n```")
                }
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun buildScriptsAndHooksSection(
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
        redact: Boolean,
        strict: Boolean,
        standalone: Boolean,
    ): String {
        val sb = StringBuilder()
        if (standalone) sb.appendLine("# 04 — Scripts, Unpacked Findings & Runtime Hooks\n") else sb.appendLine("## Scripts & Runtime Hooks\n")

        val scripts = state.networkEntries.filter { "Script" in it.tags }.distinctBy { it.url }
        if (scripts.isNotEmpty()) {
            sb.appendLine("### Captured Scripts (${scripts.size})")
            scripts.take(40).forEach { s ->
                val unpacked = s.bodyBlobId?.let { state.deobfuscatedByBlob[it] }
                sb.appendLine("- `${CapturePrivacyShield.sanitizeUrl(s.url, redact, strict)}` (${s.bodySizeBytes}B)" +
                    if (unpacked != null) " • Unpacked stages: ${unpacked.stages.joinToString(", ")}" else "")
                if (unpacked != null) {
                    if (unpacked.apiPaths.isNotEmpty()) sb.appendLine("  - Extracted API paths: ${unpacked.apiPaths.take(12).joinToString(", ") { "`$it`" }}")
                    if (unpacked.urls.isNotEmpty()) sb.appendLine("  - Extracted URLs: ${unpacked.urls.take(8).joinToString(", ") { "`${CapturePrivacyShield.sanitizeUrl(it, redact, strict)}`" }}")
                    val code = spool?.readUtf8(unpacked.unpackedBlobId, 4000).orEmpty().trim()
                    if (code.isNotBlank()) {
                        sb.appendLine("```js\n${CapturePrivacyShield.sanitizeText(code, redact, strict).take(2500)}\n```")
                    }
                }
            }
            sb.appendLine()
        }

        if (state.hookEvents.isNotEmpty()) {
            sb.appendLine("### Runtime Hook Events (${state.hookEvents.size})")
            state.hookEvents.take(80).forEach { h ->
                val safePrev = CapturePrivacyShield.sanitizeText(h.preview, redact, strict)
                sb.appendLine("- **[${h.category}]** ${h.summary} — `${safePrev.take(260).replace("\n", " ")}`")
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun buildDomStorageJourneySection(
        state: CaptureSessionState,
        redact: Boolean,
        strict: Boolean,
        standalone: Boolean,
    ): String {
        val sb = StringBuilder()
        if (standalone) sb.appendLine("# 05 — DOM, Storage, Cookies, Selectors & Journey\n") else sb.appendLine("## DOM, Storage, Cookies & Journey\n")

        if (state.domSnapshots.isNotEmpty()) {
            sb.appendLine("### DOM Snapshots (${state.domSnapshots.size})")
            state.domSnapshots.take(15).forEach { d ->
                sb.appendLine("#### ${d.title.ifBlank { d.url }} (`${CapturePrivacyShield.sanitizeUrl(d.url, redact, strict)}`)")
                if (d.playersDetected.isNotEmpty()) sb.appendLine("- Players: ${d.playersDetected.joinToString(", ")}")
                if (d.iframeUrls.isNotEmpty()) {
                    sb.appendLine("- Iframes (${d.iframeUrls.size}): ${d.iframeUrls.take(12).joinToString(", ") { "`${CapturePrivacyShield.sanitizeUrl(it, redact, strict)}`" }}")
                }
                if (d.forms.isNotEmpty()) {
                    sb.appendLine("- Forms (${d.forms.size}): ${d.forms.take(8).joinToString("; ") { "${it.method} ${it.action} [${it.inputNames.joinToString(",")}]" }}")
                }
                val safeLs = CapturePrivacyShield.sanitizeStorageMap(d.localStorage, redact, strict)
                if (safeLs.isNotEmpty()) {
                    sb.appendLine("- localStorage (${safeLs.size} keys): ${safeLs.entries.take(15).joinToString(", ") { "`${it.key}=${it.value.take(60)}`" }}")
                }
                val safeSs = CapturePrivacyShield.sanitizeStorageMap(d.sessionStorage, redact, strict)
                if (safeSs.isNotEmpty()) {
                    sb.appendLine("- sessionStorage (${safeSs.size} keys): ${safeSs.entries.take(10).joinToString(", ") { "`${it.key}=${it.value.take(60)}`" }}")
                }
                sb.appendLine()
            }
        }

        if (state.cookiesByHost.isNotEmpty()) {
            sb.appendLine("### Cookies (${state.cookiesByHost.values.sumOf { it.size }})")
            state.cookiesByHost.forEach { (host, list) ->
                sb.appendLine("- **$host**: ${list.take(20).joinToString(", ") { "`${it.name}=${CapturePrivacyShield.maskCookieValue(it.name, it.value, redact, strict).take(48)}`" }}")
            }
            sb.appendLine()
        }

        if (state.pickedSelectors.isNotEmpty()) {
            sb.appendLine("### Picked CSS Selectors (${state.pickedSelectors.size})")
            state.pickedSelectors.forEach { s ->
                sb.appendLine("- **${s.role}**: `${s.cssSelector}` (${s.matchCount}x) • `${s.sampleText.take(80)}`")
            }
            sb.appendLine()
        }

        if (state.journeyNodes.isNotEmpty()) {
            sb.appendLine("### Navigation Journey (${state.journeyNodes.size} hops)")
            state.journeyNodes.take(80).forEachIndexed { idx, j ->
                sb.appendLine("${idx + 1}. **[${j.kind}]** `${CapturePrivacyShield.sanitizeUrl(j.toUrl.ifBlank { j.fromUrl }, redact, strict)}` ${if (j.detail.isNotBlank()) "— ${j.detail}" else ""}")
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    // --- Section: StructuredJsonHarAndCurl ---

    private fun buildStructuredJson(
        state: CaptureSessionState,
        brain: SiteBrainReport,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redact: Boolean,
        strict: Boolean,
    ): JSONObject = JSONObject().apply {
        put("schemaVersion", 3)
        put("generator", "UH Browser Capture Studio ${BuildConfig.VERSION_NAME}")
        put("sessionId", state.sessionId)
        put("privacyShield", if (!redact) "off" else if (strict) "strict" else "smart")
        put("siteBrain", JSONObject().apply {
            put("archetype", brain.archetypeLabel)
            put("primaryHost", brain.primaryHost)
            put("progressPercent", brain.progressPercent)
            put("players", JSONArray(brain.detectedPlayers))
            put("cdns", JSONArray(brain.detectedCdns))
            put("hosters", JSONArray(brain.detectedHosters))
            put("wafs", JSONArray(brain.detectedWafs))
            put("serverMirrors", JSONArray(brain.serverMirrors))
            put("subtitleLanguages", JSONArray(brain.subtitleLanguages))
        })
        put("streams", JSONArray().apply {
            state.mediaItems.distinctBy { it.url }.forEach { m ->
                put(JSONObject().apply {
                    put("kind", m.kind)
                    put("host", m.host)
                    put("url", CapturePrivacyShield.sanitizeUrl(m.url, redact, strict))
                    put("referer", CapturePrivacyShield.sanitizeUrl(m.referer, redact, strict))
                    put("origin", m.origin)
                    put("encryption", m.encryptionMethod)
                    put("drm", m.drmKeySystem)
                    put("variants", JSONArray().apply {
                        m.variants.forEach { v ->
                            put(JSONObject().apply {
                                put("label", v.label); put("resolution", v.resolution); put("codecs", v.codecs)
                                put("url", CapturePrivacyShield.sanitizeUrl(v.url, redact, strict))
                            })
                        }
                    })
                })
            }
        })
        put("subtitles", JSONArray().apply {
            state.subtitleTracks.distinctBy { it.url }.forEach { s ->
                put(JSONObject().apply {
                    put("format", s.format); put("lang", s.normalizedLang.ifBlank { s.language })
                    put("label", s.label); put("url", CapturePrivacyShield.sanitizeUrl(s.url, redact, strict))
                })
            }
        })
        put("downloads", JSONArray().apply {
            collectUniqueDownloads(state).forEach { (cat, label, url) ->
                put(JSONObject().apply {
                    put("category", cat); put("label", label); put("url", CapturePrivacyShield.sanitizeUrl(url, redact, strict))
                })
            }
        })
        put("endpoints", JSONArray().apply {
            EndpointClustererAndValueTracer.clusterEndpoints(state.networkEntries).forEach { c ->
                put(JSONObject().apply {
                    put("method", c.method); put("host", c.host); put("path", c.templatePath)
                    put("hits", c.hitCount); put("statuses", JSONArray(c.statuses))
                })
            }
        })
        put("selectors", JSONArray().apply {
            state.pickedSelectors.forEach { s ->
                put(JSONObject().apply {
                    put("role", s.role); put("css", s.cssSelector); put("matches", s.matchCount); put("sample", s.sampleText)
                })
            }
        })
        put("hosts", JSONArray(intel.primaryHosts))
    }

    private fun buildHar12Json(
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
        redact: Boolean,
        strict: Boolean,
    ): JSONObject {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val entries = JSONArray()
        state.networkEntries.reversed().take(300).forEach { e ->
            val safeReq = CapturePrivacyShield.sanitizeHeaders(e.reqHeaders, redact, strict)
            val safeRes = CapturePrivacyShield.sanitizeHeaders(e.resHeaders, redact, strict)
            val bodyText = if (e.bodyEncoding == "utf8") {
                CapturePrivacyShield.sanitizeText(spool?.readUtf8(e.bodyBlobId, 16_000).orEmpty(), redact, strict)
            } else ""
            entries.put(JSONObject().apply {
                put("startedDateTime", iso.format(Date(e.timestampMs)))
                put("time", e.durationMs)
                put("request", JSONObject().apply {
                    put("method", e.method)
                    put("url", CapturePrivacyShield.sanitizeUrl(e.url, redact, strict))
                    put("httpVersion", "HTTP/1.1")
                    put("headers", mapToHarPairs(safeReq))
                    put("queryString", JSONArray())
                    put("cookies", JSONArray())
                    put("headersSize", -1)
                    put("bodySize", e.reqBodyPreview.length)
                })
                put("response", JSONObject().apply {
                    put("status", e.statusCode)
                    put("statusText", e.statusLine)
                    put("httpVersion", "HTTP/1.1")
                    put("headers", mapToHarPairs(safeRes))
                    put("cookies", JSONArray())
                    put("content", JSONObject().apply {
                        put("size", e.bodySizeBytes)
                        put("mimeType", e.contentType)
                        if (bodyText.isNotEmpty()) put("text", bodyText)
                    })
                    put("redirectURL", e.redirects.lastOrNull()?.to.orEmpty())
                    put("headersSize", -1)
                    put("bodySize", e.bodySizeBytes)
                })
            })
        }
        return JSONObject().put("log", JSONObject().apply {
            put("version", "1.2")
            put("creator", JSONObject().put("name", "UH Browser Capture Studio").put("version", BuildConfig.VERSION_NAME))
            put("entries", entries)
        })
    }

    private fun buildCurlScript(
        state: CaptureSessionState,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redact: Boolean,
        strict: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("#!/usr/bin/env bash")
        sb.appendLine("# UH Browser Capture Studio — Replay Script")
        sb.appendLine("# Hosts: ${intel.primaryHosts.joinToString(", ")}")
        sb.appendLine()
        val picked = state.networkEntries
            .filter { "API" in it.tags || "HLS" in it.tags || "DASH" in it.tags || "Download" in it.tags }
            .distinctBy { "${it.method}:${it.url}" }
            .take(30)
        picked.forEachIndexed { idx, e ->
            sb.appendLine("# ${idx + 1}. [${e.tags.joinToString(",")}] HTTP ${e.statusCode}")
            sb.append("curl -X ${e.method} '${CapturePrivacyShield.sanitizeUrl(e.url, redact, strict).replace("'", "'\\''")}'")
            val safeHeaders = CapturePrivacyShield.sanitizeHeaders(e.reqHeaders, redact, strict)
            safeHeaders.entries.take(12).forEach { (k, v) ->
                sb.append(" \\\n  -H '${k.replace("'", "")}: ${v.replace("'", "'\\''")}'")
            }
            if (e.reqBodyPreview.isNotBlank() && e.method != "GET") {
                val safeBody = CapturePrivacyShield.sanitizeText(e.reqBodyPreview, redact, strict)
                sb.append(" \\\n  --data-raw '${safeBody.take(1000).replace("'", "'\\''")}'")
            }
            sb.appendLine("\n")
        }
        return sb.toString()
    }

    private fun mapToHarPairs(map: Map<String, String>): JSONArray = JSONArray().apply {
        map.forEach { (k, v) -> put(JSONObject().put("name", k).put("value", v)) }
    }

    private fun collectUniqueDownloads(state: CaptureSessionState): List<Triple<String, String, String>> {
        val seen = LinkedHashMap<String, Triple<String, String, String>>()
        state.networkEntries.filter { "Download" in it.tags || it.isAttachmentDownload }.forEach { e ->
            seen.putIfAbsent(e.url, Triple("network", e.contentDisposition.ifBlank { e.host }, e.url))
        }
        state.domSnapshots.forEach { snap ->
            snap.classifiedDownloads.forEach { d ->
                seen.putIfAbsent(d.href, Triple(d.category, d.text, d.href))
            }
        }
        return seen.values.toList()
    }
}
