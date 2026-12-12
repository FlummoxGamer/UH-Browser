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

// --- Section: MultiFormatExporter ---

internal object CaptureExporter {

    private const val EXPORT_SUBFOLDER = "Harvester/CaptureStudio"

    suspend fun export(
        context: Context,
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
        format: CaptureExportFormat,
        redactSecrets: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        val intel = CaptureAnalyzer.synthesizeIntelligence(state)
        val primaryHost = intel.primaryHosts.firstOrNull()
            ?.replace(Regex("[^a-zA-Z0-9.-]"), "_")
            ?.take(28)
            ?: "session"
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val prefix = if (format == CaptureExportFormat.AI_BRIEFING) "ai_briefing" else "capture"
        val filename = "${prefix}_${primaryHost}_$ts.${format.ext}"

        val bytes: ByteArray = when (format) {
            CaptureExportFormat.AI_BRIEFING ->
                buildAiBriefing(state, intel, redactSecrets).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.MARKDOWN_REPORT ->
                buildMarkdownReport(state, intel, redactSecrets).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.UNIVERSAL_JSON ->
                buildUniversalJson(state, intel, redactSecrets).toString(2).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.HAR_1_2 ->
                buildHar12Json(state, spool, redactSecrets).toString(2).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.CURL_SCRIPT ->
                buildCurlScript(state, intel, redactSecrets).toByteArray(Charsets.UTF_8)
            CaptureExportFormat.SMART_ZIP ->
                buildSmartZip(state, intel, spool, redactSecrets)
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

    private fun buildSmartZip(
        state: CaptureSessionState,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        spool: CaptureDiskSpool?,
        redactSecrets: Boolean,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun putText(path: String, content: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            fun putBytes(path: String, data: ByteArray) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }

            putText("ai-briefing.md", buildAiBriefing(state, intel, redactSecrets))
            putText("report.md", buildMarkdownReport(state, intel, redactSecrets))
            putText("intelligence.json", buildUniversalJson(state, intel, redactSecrets).toString(2))
            putText("network.har", buildHar12Json(state, spool, redactSecrets).toString(2))
            putText("requests.sh", buildCurlScript(state, intel, redactSecrets))

            if (spool != null) {
                var manIdx = 1
                state.mediaItems.forEach { m ->
                    val data = spool.readBytes(m.manifestBlobId) ?: return@forEach
                    val ext = if (m.kind == "DASH") "mpd" else "m3u8"
                    putBytes("assets/manifests/manifest_${manIdx++}_${safeSlug(m.host)}.$ext", data)
                }
                var subIdx = 1
                state.subtitleTracks.forEach { s ->
                    val data = spool.readBytes(s.blobId) ?: return@forEach
                    putBytes("assets/subtitles/sub_${subIdx++}.${s.format.lowercase().ifBlank { "vtt" }}", data)
                }
                var jsIdx = 1
                state.networkEntries.filter { "Script" in it.tags && it.bodyBlobId != null }.take(25).forEach { e ->
                    val data = spool.readBytes(e.bodyBlobId) ?: return@forEach
                    val slug = safeSlug(e.url.substringBefore('?').substringAfterLast('/'))
                    putBytes("assets/scripts/script_${jsIdx}_$slug.js", data)
                    val unpacked = state.deobfuscatedByBlob[e.bodyBlobId]
                    spool.readBytes(unpacked?.unpackedBlobId)?.let { uData ->
                        putBytes("assets/scripts_unpacked/script_${jsIdx}_${slug}_unpacked.js", uData)
                    }
                    jsIdx++
                }
                var mapIdx = 1
                state.sourceMapsByUrl.values.take(15).forEach { sm ->
                    val data = spool.readBytes(sm.blobId) ?: return@forEach
                    putBytes("assets/source_maps/map_${mapIdx++}_${safeSlug(sm.scriptUrl.substringAfterLast('/'))}.map", data)
                }
                var wasmIdx = 1
                state.hookEvents.filter { it.category == "wasm_blob" && it.blobId != null }.take(10).forEach { ev ->
                    val data = spool.readBytes(ev.blobId) ?: return@forEach
                    putBytes("assets/wasm/module_${wasmIdx++}.wasm", data)
                }
                var segIdx = 1
                state.segmentProbes.take(12).forEach { probe ->
                    val data = spool.readBytes(probe.sampleBlobId) ?: return@forEach
                    putBytes("assets/segment_probes/probe_${segIdx++}_${safeSlug(probe.host)}.bin", data)
                }
                var domIdx = 1
                state.domSnapshots.take(15).forEach { snap ->
                    val data = spool.readBytes(snap.rawSnapshotBlobId) ?: return@forEach
                    putBytes("assets/dom_snapshots/snapshot_${domIdx++}_${safeSlug(snap.origin)}.json", data)
                }
            }
        }
        return baos.toByteArray()
    }

    // --- Section: AiReadyBriefing ---

    fun buildAiBriefing(
        state: CaptureSessionState,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redactSecrets: Boolean,
    ): String {
        val sb = StringBuilder()
        val clusters = EndpointClustererAndValueTracer.clusterEndpoints(state.networkEntries)
        sb.appendLine("# Universal Site Architecture Briefing")
        sb.appendLine()
        sb.appendLine("> Structured, token-optimized technical summary for building parsers, scrapers, or integrations. Secrets: **${if (redactSecrets) "Redacted" else "Raw"}**.")
        sb.appendLine()
        sb.appendLine("## 1. Site Overview")
        sb.appendLine("- **Hosts**: ${intel.primaryHosts.joinToString(", ") { "`$it`" }.ifBlank { "none" }}")
        sb.appendLine("- **Totals**: ${state.networkEntries.size} requests (${clusters.size} endpoint templates) · ${state.mediaItems.size} streams · ${state.splitManifestPairs.size} split A/V pairs · ${state.subtitleTracks.size} subtitles · ${state.journeyNodes.size} journey hops · ${state.pickedSelectors.size} CSS selectors")
        if (intel.playersDetected.isNotEmpty()) sb.appendLine("- **Players**: ${intel.playersDetected.joinToString(", ")}")
        if (intel.antiBotFindings.isNotEmpty()) sb.appendLine("- **Anti-Bot / Access**: ${intel.antiBotFindings.joinToString(" | ")}")
        sb.appendLine()

        if (state.journeyNodes.isNotEmpty()) {
            sb.appendLine("## 2. Navigation & Redirect Chain (${state.journeyNodes.size} hops)")
            state.journeyNodes.take(40).forEachIndexed { idx, j ->
                val arrow = if (j.fromUrl.isNotBlank() && j.toUrl.isNotBlank()) "`${j.fromUrl.take(90)}` -> `${j.toUrl.take(110)}`" else "`${(j.toUrl.ifBlank { j.fromUrl }).take(120)}`"
                val extra = listOfNotNull(j.statusCode.takeIf { it > 0 }?.let { "HTTP $it" }, j.detail.takeIf { it.isNotBlank() }).joinToString(" · ")
                sb.appendLine("${idx + 1}. **[${j.kind}]** $arrow${if (extra.isNotBlank()) " ($extra)" else ""}")
            }
            sb.appendLine()
        }

        if (clusters.isNotEmpty()) {
            sb.appendLine("## 3. Parameterized API & Route Map")
            clusters.take(35).forEach { c ->
                val sample = state.networkEntries.firstOrNull { it.id == c.sampleEntryId }
                val diag = sample?.let { state.replayResults[it.id] }
                val reqHdrs = diag?.requiredHeaders?.takeIf { it.isNotEmpty() }?.joinToString(", ")
                sb.appendLine("- `${c.method} ${c.host}${c.templatePath}` · status `${c.statuses.joinToString(",")}` · hits `${c.hitCount}`${if (reqHdrs != null) " · reqHeaders: `$reqHdrs`" else ""}")
            }
            sb.appendLine()
        }

        if (state.mediaItems.isNotEmpty() || state.splitManifestPairs.isNotEmpty() || state.segmentProbes.isNotEmpty()) {
            sb.appendLine("## 4. Streams, Encryption & Segment Forensics")
            state.mediaItems.take(20).forEach { m ->
                sb.appendLine("- **[${m.kind}]** `${m.url}` (Referer: `${m.referer.ifBlank { "none" }}` · Variants: ${m.variants.size}${if (m.encryptionMethod.isNotBlank()) " · Enc: ${m.encryptionMethod}" else ""}${if (m.drmKeySystem.isNotBlank()) " · DRM: ${m.drmKeySystem}" else ""})")
            }
            state.splitManifestPairs.take(10).forEach { p ->
                sb.appendLine("- **Split A/V Pair** (${p.audioLanguage.ifBlank { p.audioLabel }}): Video `${p.videoUrl}` + Audio `${p.audioUrl}`")
            }
            state.segmentProbes.take(10).forEach { sp ->
                val xorInfo = if (sp.derivedXorKeyHex.isNotBlank()) " · Derived XOR Key: `0x${sp.derivedXorKeyHex}` (`${sp.derivedXorAscii}`)" else ""
                sb.appendLine("- **Segment Probe** `${sp.host}`: ${sp.classification} (offset `${sp.disguiseOffset}`, entropy `${"%.2f".format(sp.entropy)}`)$xorInfo")
            }
            if (state.subtitleTracks.isNotEmpty()) {
                sb.appendLine("- **Subtitles**: " + state.subtitleTracks.take(15).joinToString(", ") { "[${it.normalizedLang.ifBlank { it.language }.ifBlank { it.format }}] `${it.url}`" })
            }
            sb.appendLine()
        }

        if (state.pickedSelectors.isNotEmpty()) {
            sb.appendLine("## 5. User-Picked CSS Selectors")
            state.pickedSelectors.forEach { s ->
                sb.appendLine("- **${s.role}**: `${s.cssSelector}` (${s.matchCount} matches · sample: `${s.sampleText.take(60)}` ${s.sampleAttr.take(60)})")
            }
            sb.appendLine()
        }

        val forms = state.domSnapshots.flatMap { it.forms }.take(10)
        val classifiedDl = state.domSnapshots.flatMap { it.classifiedDownloads }.distinctBy { it.href }.take(25)
        if (forms.isNotEmpty() || classifiedDl.isNotEmpty()) {
            sb.appendLine("## 6. Download Links, File-Hosters & Forms")
            classifiedDl.forEach { dl -> sb.appendLine("- **[${dl.category}]** ${dl.text.ifBlank { "Link" }}: `${dl.href}`") }
            forms.forEach { f ->
                val hidden = f.hiddenInputs.entries.take(6).joinToString(", ") { "${it.key}=${if (redactSecrets) "***" else it.value.take(36)}" }
                sb.appendLine("- **Form** `${f.method} ${f.action}` · hidden: `$hidden`")
            }
            sb.appendLine()
        }

        val decodeHooks = state.hookEvents.filter { it.category in setOf("postmessage", "json_parse", "crypto", "atob", "textdecoder") }.take(20)
        if (decodeHooks.isNotEmpty()) {
            sb.appendLine("## 7. Decrypted Payloads & Runtime Hooks")
            decodeHooks.forEach { h ->
                val prev = if (redactSecrets) CaptureSecretRedactor.redactInlineTokens(h.preview) else h.preview
                sb.appendLine("- **[${h.category}]** ${h.summary}: `${prev.replace('\n', ' ').take(180)}`")
            }
            sb.appendLine()
        }

        if (intel.authCookies.isNotEmpty()) {
            sb.appendLine("## 8. Auth & Challenge Cookies")
            intel.authCookies.take(20).forEach { c ->
                sb.appendLine("- `${c.domain}` · `${c.name}` = `${if (redactSecrets) "[REDACTED]" else c.value.take(80)}` (HttpOnly=${c.httpOnly}, Secure=${c.secure})")
            }
        }
        return sb.toString()
    }

    // --- Section: FullMarkdownAndUniversalJson ---

    fun buildMarkdownReport(
        state: CaptureSessionState,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redactSecrets: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("# Site Intelligence Report")
        sb.appendLine()
        sb.appendLine("- **Session ID**: `${state.sessionId}` · **Preset**: `${state.preset.label}` · **Secrets**: `${if (redactSecrets) "Redacted" else "Raw"}`")
        sb.appendLine("- **Captured**: ${state.networkEntries.size} requests (${state.deduplicatedCount} dupes collapsed, ${state.filteredNoiseCount} noise skipped) · ${state.mediaItems.size} streams · ${state.subtitleTracks.size} subtitles · ${state.hookEvents.size} hooks · ${state.domSnapshots.size} DOM snapshots · ${state.journeyNodes.size} journey hops · ${state.pickedSelectors.size} selectors")
        if (intel.primaryHosts.isNotEmpty()) sb.appendLine("- **Primary Hosts**: ${intel.primaryHosts.joinToString(", ") { "`$it`" }}")
        sb.appendLine()

        if (intel.antiBotFindings.isNotEmpty()) {
            sb.appendLine("## Anti-Bot & Access Signals")
            intel.antiBotFindings.forEach { sb.appendLine("- $it") }
            sb.appendLine()
        }
        if (state.journeyNodes.isNotEmpty()) {
            sb.appendLine("## Navigation & Redirect Chain (${state.journeyNodes.size})")
            state.journeyNodes.take(50).forEachIndexed { idx, j ->
                sb.appendLine("${idx + 1}. **[${j.kind}]** `${j.fromUrl.ifBlank { "-" }}` -> `${j.toUrl.ifBlank { "-" }}` ${j.detail}")
            }
            sb.appendLine()
        }
        if (intel.mediaItems.isNotEmpty()) {
            sb.appendLine("## Media Manifests & Streams (${intel.mediaItems.size})")
            intel.mediaItems.forEachIndexed { idx, m ->
                sb.appendLine("### ${idx + 1}. [${m.kind}] `${m.url}`")
                if (m.referer.isNotBlank()) sb.appendLine("- **Referer**: `${m.referer}`")
                if (m.encryptionMethod.isNotBlank()) sb.appendLine("- **Encryption**: `${m.encryptionMethod}` · Key URI: `${m.encryptionKeyUri}` · IV: `${m.encryptionIv}`")
                if (m.drmKeySystem.isNotBlank() || m.psshBase64.isNotBlank()) sb.appendLine("- **DRM / EME**: `${m.drmKeySystem}` · PSSH: `${m.psshBase64.take(96)}`")
                m.variants.take(8).forEach { v -> sb.appendLine("  - Variant `${v.label}` (${v.codecs.ifBlank { "default" }}): `${v.url}`") }
                sb.appendLine()
            }
        }
        if (state.splitManifestPairs.isNotEmpty()) {
            sb.appendLine("## Split Audio + Video Stream Pairs (${state.splitManifestPairs.size})")
            state.splitManifestPairs.forEach { p ->
                sb.appendLine("- **${p.audioLabel}** (`${p.audioLanguage}`): Video `${p.videoUrl}` + Audio `${p.audioUrl}`")
            }
            sb.appendLine()
        }
        if (state.segmentProbes.isNotEmpty()) {
            sb.appendLine("## First-Segment Container, Byte Sniffer & XOR Analysis")
            state.segmentProbes.forEach { p ->
                sb.appendLine("- **${p.classification}** (`${p.host}`) — magic `${p.magicHex.take(24)}` · offset `${p.disguiseOffset}` — ${p.notes}")
                if (p.derivedXorKeyHex.isNotBlank()) {
                    sb.appendLine("  - **Derived Repeating XOR Key**: `0x${p.derivedXorKeyHex}` (ASCII: `${p.derivedXorAscii}`) — ${p.xorNote}")
                }
            }
            sb.appendLine()
        }
        if (intel.subtitleTracks.isNotEmpty()) {
            sb.appendLine("## Subtitle Tracks (${intel.subtitleTracks.size})")
            intel.subtitleTracks.forEach { s ->
                val meta = listOf(s.format, s.normalizedLang.ifBlank { s.language }, s.label).filter { it.isNotBlank() }.joinToString(" / ")
                sb.appendLine("- [$meta] `${s.url}`")
            }
            sb.appendLine()
        }
        if (state.pickedSelectors.isNotEmpty()) {
            sb.appendLine("## Picked CSS Selectors (${state.pickedSelectors.size})")
            state.pickedSelectors.forEach { s ->
                sb.appendLine("- **${s.role}**: `${s.cssSelector}` (${s.matchCount} matches) · `${s.sampleText.take(80)}`")
            }
            sb.appendLine()
        }
        if (intel.apiEndpoints.isNotEmpty()) {
            sb.appendLine("## Detected API & Data Endpoints (${intel.apiEndpoints.size})")
            intel.apiEndpoints.take(50).forEach { e ->
                val diag = state.replayResults[e.id]
                val verdictSuffix = diag?.let { " — Replay: **${it.verdict}**" } ?: ""
                sb.appendLine("- `${e.method} ${e.statusCode}` `${e.url}` (${e.contentType.substringBefore(';').ifBlank { e.resourceType }})$verdictSuffix")
                if (diag != null && diag.requiredHeaders.isNotEmpty()) sb.appendLine("  - Minimal Required Headers: `${diag.requiredHeaders.joinToString(", ")}`")
            }
            sb.appendLine()
        }
        if (intel.downloadLinks.isNotEmpty()) {
            sb.appendLine("## Direct Download & File-Hoster Links (${intel.downloadLinks.size})")
            intel.downloadLinks.take(40).forEach { (url, label) -> sb.appendLine("- ${label.ifBlank { "Link" }}: `$url`") }
            sb.appendLine()
        }
        if (intel.authCookies.isNotEmpty()) {
            sb.appendLine("## Session, Auth & Challenge Cookies (${intel.authCookies.size})")
            intel.authCookies.forEach { c ->
                sb.appendLine("- `${c.domain}` · `${c.name}` = `${if (redactSecrets) "[REDACTED]" else c.value.take(120)}` (HttpOnly=${c.httpOnly}, Secure=${c.secure})")
            }
            sb.appendLine()
        }
        if (state.sourceMapsByUrl.isNotEmpty()) {
            sb.appendLine("## Captured JavaScript Source Maps (${state.sourceMapsByUrl.size})")
            state.sourceMapsByUrl.values.forEach { sm -> sb.appendLine("- `${sm.scriptUrl}` -> `${sm.mapUrl}` (${sm.sizeBytes / 1024} KB)") }
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun buildUniversalJson(
        state: CaptureSessionState,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redactSecrets: Boolean,
    ): JSONObject = JSONObject().apply {
        put("format", "uh_universal_site_intelligence_v3")
        put("appVersion", BuildConfig.VERSION_NAME)
        put("sessionId", state.sessionId)
        put("exportedAt", System.currentTimeMillis())
        put("preset", state.preset.id)
        put("redacted", redactSecrets)
        put("summary", JSONObject().apply {
            put("primaryHosts", JSONArray(intel.primaryHosts))
            put("requestCount", state.networkEntries.size)
            put("mediaCount", state.mediaItems.size)
            put("splitPairCount", state.splitManifestPairs.size)
            put("subtitleCount", state.subtitleTracks.size)
            put("journeyCount", state.journeyNodes.size)
            put("selectorCount", state.pickedSelectors.size)
            put("sourceMapCount", state.sourceMapsByUrl.size)
            put("antiBotSignals", JSONArray(intel.antiBotFindings))
            put("playersDetected", JSONArray(intel.playersDetected))
            put("iframes", JSONArray(intel.iframeChain))
            put("websockets", JSONArray(intel.websocketUrls))
        })
        put("journey", JSONArray().apply {
            state.journeyNodes.forEach { j ->
                put(JSONObject().put("kind", j.kind).put("from", j.fromUrl).put("to", j.toUrl).put("status", j.statusCode).put("detail", j.detail))
            }
        })
        put("pickedSelectors", JSONArray().apply {
            state.pickedSelectors.forEach { s ->
                put(JSONObject().put("role", s.role).put("cssSelector", s.cssSelector).put("matchCount", s.matchCount).put("sampleText", s.sampleText).put("sampleAttr", s.sampleAttr).put("pageUrl", s.pageUrl))
            }
        })
        put("splitManifestPairs", JSONArray().apply {
            state.splitManifestPairs.forEach { p ->
                put(JSONObject().put("host", p.host).put("videoUrl", p.videoUrl).put("audioUrl", p.audioUrl).put("audioLanguage", p.audioLanguage).put("audioLabel", p.audioLabel))
            }
        })
        put("media", JSONArray().apply {
            state.mediaItems.forEach { m ->
                put(JSONObject().apply {
                    put("kind", m.kind); put("url", m.url); put("host", m.host); put("referer", m.referer)
                    put("origin", m.origin); put("encryptionMethod", m.encryptionMethod)
                    put("encryptionKeyUri", m.encryptionKeyUri); put("encryptionIv", m.encryptionIv)
                    put("drmKeySystem", m.drmKeySystem); put("psshBase64", m.psshBase64)
                    put("variants", JSONArray().apply {
                        m.variants.forEach { v ->
                            put(JSONObject().put("label", v.label).put("url", v.url).put("resolution", v.resolution).put("bandwidth", v.bandwidth).put("codecs", v.codecs))
                        }
                    })
                })
            }
        })
        put("subtitles", JSONArray().apply {
            state.subtitleTracks.forEach { s ->
                put(JSONObject().put("url", s.url).put("format", s.format).put("language", s.language).put("normalizedLang", s.normalizedLang).put("label", s.label).put("source", s.source))
            }
        })
        put("segmentProbes", JSONArray().apply {
            state.segmentProbes.forEach { p ->
                put(JSONObject().apply {
                    put("url", p.url); put("host", p.host); put("classification", p.classification)
                    put("magicHex", p.magicHex); put("disguiseOffset", p.disguiseOffset); put("entropy", p.entropy)
                    put("notes", p.notes); put("derivedXorKeyHex", p.derivedXorKeyHex); put("derivedXorAscii", p.derivedXorAscii)
                })
            }
        })
        put("requests", JSONArray().apply {
            state.networkEntries.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id); put("method", e.method); put("url", e.url); put("status", e.statusCode)
                    put("type", e.resourceType); put("contentType", e.contentType); put("durationMs", e.durationMs)
                    put("bodySizeBytes", e.bodySizeBytes); put("hitCount", e.hitCount); put("frameId", e.frameId)
                    put("contentDisposition", e.contentDisposition); put("isAttachmentDownload", e.isAttachmentDownload)
                    put("tags", JSONArray(e.tags.toList())); put("antiBotSignals", JSONArray(e.antiBotSignals))
                    put("reqHeaders", JSONObject(CaptureSecretRedactor.maskHeaders(e.reqHeaders, redactSecrets)))
                    put("resHeaders", JSONObject(CaptureSecretRedactor.maskHeaders(e.resHeaders, redactSecrets)))
                    if (e.reqBodyPreview.isNotBlank()) {
                        put("reqBody", if (redactSecrets) CaptureSecretRedactor.redactInlineTokens(e.reqBodyPreview) else e.reqBodyPreview)
                    }
                    state.replayResults[e.id]?.let { r ->
                        put("replayDiagnostic", JSONObject().put("okHttpStatus", r.okHttpStatus).put("verdict", r.verdict).put("requiredHeaders", JSONArray(r.requiredHeaders)))
                    }
                })
            }
        })
        put("cookies", JSONArray().apply {
            state.cookiesByHost.values.flatten().forEach { c ->
                put(JSONObject().put("domain", c.domain).put("name", c.name).put("value", if (redactSecrets) "[REDACTED]" else c.value).put("httpOnly", c.httpOnly).put("secure", c.secure).put("sameSite", c.sameSite).put("isAuthOrChallenge", c.isAuthOrChallenge))
            }
        })
        put("hooks", JSONArray().apply {
            state.hookEvents.forEach { h ->
                put(JSONObject().put("category", h.category).put("pageUrl", h.pageUrl).put("summary", h.summary).put("preview", if (redactSecrets) CaptureSecretRedactor.redactInlineTokens(h.preview) else h.preview).put("metadata", JSONObject(h.metadata)))
            }
        })
    }

    private fun buildHar12Json(
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
        redactSecrets: Boolean,
    ): JSONObject {
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val entries = JSONArray()
        state.networkEntries.forEach { e ->
            val reqHdrs = JSONArray()
            CaptureSecretRedactor.maskHeaders(e.reqHeaders, redactSecrets).forEach { (k, v) -> reqHdrs.put(JSONObject().put("name", k).put("value", v)) }
            val resHdrs = JSONArray()
            CaptureSecretRedactor.maskHeaders(e.resHeaders, redactSecrets).forEach { (k, v) -> resHdrs.put(JSONObject().put("name", k).put("value", v)) }
            val rawBodyText = if (e.bodyEncoding == "utf8") {
                val raw = spool?.readUtf8(e.bodyBlobId, 120_000).orEmpty()
                if (redactSecrets) CaptureSecretRedactor.redactInlineTokens(raw) else raw
            } else ""

            entries.put(JSONObject().apply {
                put("startedDateTime", isoFmt.format(Date(e.timestampMs)))
                put("time", e.durationMs)
                put("request", JSONObject().apply {
                    put("method", e.method); put("url", e.url); put("httpVersion", "HTTP/1.1")
                    put("headers", reqHdrs); put("queryString", JSONArray()); put("cookies", JSONArray())
                    put("headersSize", -1); put("bodySize", e.reqBodyPreview.length)
                    if (e.reqBodyPreview.isNotBlank()) {
                        put("postData", JSONObject().put("mimeType", e.reqHeaders.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: "text/plain").put("text", if (redactSecrets) CaptureSecretRedactor.redactInlineTokens(e.reqBodyPreview) else e.reqBodyPreview))
                    }
                })
                put("response", JSONObject().apply {
                    put("status", e.statusCode); put("statusText", e.statusLine); put("httpVersion", "HTTP/1.1")
                    put("headers", resHdrs); put("cookies", JSONArray())
                    put("content", JSONObject().put("size", e.bodySizeBytes).put("mimeType", e.contentType).apply { if (rawBodyText.isNotEmpty()) put("text", rawBodyText) })
                    put("redirectURL", e.redirects.lastOrNull()?.to.orEmpty()); put("headersSize", -1); put("bodySize", e.bodySizeBytes)
                })
                put("cache", JSONObject())
                put("timings", JSONObject().put("send", 0).put("wait", e.durationMs).put("receive", 0))
            })
        }
        return JSONObject().put("log", JSONObject().put("version", "1.2").put("creator", JSONObject().put("name", "UH Capture Studio").put("version", BuildConfig.VERSION_NAME)).put("entries", entries))
    }

    private fun buildCurlScript(
        state: CaptureSessionState,
        intel: CaptureAnalyzer.UniversalSiteIntelligence,
        redactSecrets: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("#!/usr/bin/env bash")
        sb.appendLine("# UH Capture Studio — Reproducible Request Script (${state.sessionId})")
        sb.appendLine()
        val keyEntries = (intel.apiEndpoints + state.networkEntries.filter { "HLS" in it.tags || "DASH" in it.tags || "Subtitle" in it.tags })
            .distinctBy { it.id }
            .take(50)
        keyEntries.forEachIndexed { idx, e ->
            sb.appendLine("# ${idx + 1}. [${e.tags.joinToString(",")}] ${e.method} ${e.statusCode}")
            val diag = state.replayResults[e.id]
            val onlySet = diag?.requiredHeaders?.takeIf { it.isNotEmpty() }?.map { it.lowercase() }?.toSet()
            sb.appendLine(CaptureReplayEngine.buildCurlCommand(e, redactSecrets, onlySet))
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun safeSlug(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(36).ifBlank { "asset" }
}
