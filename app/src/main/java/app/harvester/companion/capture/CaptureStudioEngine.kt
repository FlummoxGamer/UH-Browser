package app.harvester.companion.capture

import android.content.Context
import android.util.Base64
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.UHLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// --- Section: CaptureStudioEngine ---

/**
 * Thread-safe singleton engine driving Capture Studio v2:
 * manages zero-idle WebExtension config, bounded disk spool, 2-segment differential XOR key
 * derivation, split A/V manifest pairing, multi-hop journey graph, Tap-to-Pick selectors,
 * Global Value Tracer, editable Replay Lab, local multi-session archive, and AI-ready exports.
 */
object CaptureStudioEngine {

    private const val MAX_NETWORK_ENTRIES = 600
    private const val MAX_HOOK_EVENTS = 500
    private const val MAX_DOM_SNAPSHOTS = 40
    private const val MAX_JOURNEY_NODES = 200

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val idSeq = AtomicInteger(1)
    private val pendingDeobfuscate = ConcurrentHashMap<String, CompletableDeferred<DeobfuscateResult>>()
    private val segmentSamplesByHost = ConcurrentHashMap<String, ByteArray>()

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var spool: CaptureDiskSpool? = null

    private val _state = MutableStateFlow(CaptureSessionState())
    val state: StateFlow<CaptureSessionState> = _state.asStateFlow()

    fun init(ctx: Context) {
        val appCtx = ctx.applicationContext
        appContext = appCtx
        val pillPref = app.harvester.companion.SettingsPrefs.getBool(
            appCtx,
            app.harvester.companion.SettingsPrefs.K_CAPTURE_FLOATING_PILL,
            true,
        )
        val autoMitmPref = app.harvester.companion.SettingsPrefs.getBool(
            appCtx,
            app.harvester.companion.SettingsPrefs.K_CAPTURE_VPN_MITM_AUTO_PROMPT,
            true,
        )
        val cur = _state.value
        if (cur.sessionId.isBlank()) {
            val sid = UHLog.sessionId.ifBlank { "cap_${System.currentTimeMillis()}" }
            spool = CaptureDiskSpool(appCtx, sid)
            _state.update {
                it.copy(
                    sessionId = sid,
                    floatingPillEnabled = pillPref,
                    mitmAutoPromptEnabled = autoMitmPref,
                )
            }
            refreshSavedSessions(appCtx)
            refreshMitmTrustStatus(appCtx)
        } else {
            if (spool == null) {
                spool = CaptureDiskSpool(appCtx, cur.sessionId)
            }
            if (cur.floatingPillEnabled != pillPref || cur.mitmAutoPromptEnabled != autoMitmPref) {
                _state.update {
                    it.copy(
                        floatingPillEnabled = pillPref,
                        mitmAutoPromptEnabled = autoMitmPref,
                    )
                }
            }
        }
    }

    fun isActive(): Boolean = _state.value.active

    fun start(ctx: Context? = appContext) {
        ctx?.let { init(it) }
        _state.update { cur ->
            if (cur.active) cur
            else cur.copy(
                active = true,
                startedAtMs = if (cur.startedAtMs > 0L) cur.startedAtMs else System.currentTimeMillis(),
            )
        }
        pushConfigToExtension()
    }

    fun stop() {
        _state.update { it.copy(active = false) }
        pushConfigToExtension()
    }

    fun reset(ctx: Context? = appContext) {
        ctx?.let { init(it) }
        spool?.clearAll()
        segmentSamplesByHost.clear()
        val nextId = "cap_${System.currentTimeMillis().toString(36)}"
        appContext?.let { spool = CaptureDiskSpool(it, nextId) }
        _state.update { cur ->
            CaptureSessionState(
                sessionId = nextId,
                active = cur.active,
                startedAtMs = if (cur.active) System.currentTimeMillis() else 0L,
                preset = cur.preset,
                enabledModules = cur.enabledModules,
                floatingPillEnabled = cur.floatingPillEnabled,
                antiTrapShieldEnabled = cur.antiTrapShieldEnabled,
                privacyShieldEnabled = cur.privacyShieldEnabled,
                strictPrivacyMode = cur.strictPrivacyMode,
                mitmEnabled = cur.mitmEnabled,
                mitmStatus = cur.mitmStatus,
                mitmCertTrusted = cur.mitmCertTrusted,
                mitmAutoPromptEnabled = cur.mitmAutoPromptEnabled,
                savedSessions = cur.savedSessions,
            )
        }
        pushConfigToExtension()
    }

    fun setPreset(preset: CapturePreset) {
        _state.update { it.copy(preset = preset) }
        pushConfigToExtension()
    }

    fun setModuleEnabled(module: CaptureModule, enabled: Boolean) {
        _state.update { cur ->
            val next = cur.enabledModules.toMutableSet()
            if (enabled) next.add(module) else next.remove(module)
            cur.copy(enabledModules = next)
        }
        pushConfigToExtension()
    }

    fun setFloatingPillEnabled(enabled: Boolean) {
        appContext?.let { ctx ->
            app.harvester.companion.SettingsPrefs.setBool(
                ctx,
                app.harvester.companion.SettingsPrefs.K_CAPTURE_FLOATING_PILL,
                enabled,
            )
        }
        _state.update { it.copy(floatingPillEnabled = enabled) }
    }

    fun setAntiTrapShieldEnabled(enabled: Boolean) {
        _state.update { it.copy(antiTrapShieldEnabled = enabled) }
        pushConfigToExtension()
    }

    fun setPrivacyShieldEnabled(enabled: Boolean) {
        _state.update { it.copy(privacyShieldEnabled = enabled) }
    }

    fun setStrictPrivacyMode(enabled: Boolean) {
        _state.update { it.copy(strictPrivacyMode = enabled) }
    }

    fun setMitmAutoPromptEnabled(enabled: Boolean) {
        appContext?.let { ctx ->
            app.harvester.companion.SettingsPrefs.setBool(
                ctx,
                app.harvester.companion.SettingsPrefs.K_CAPTURE_VPN_MITM_AUTO_PROMPT,
                enabled,
            )
        }
        _state.update {
            it.copy(
                mitmAutoPromptEnabled = enabled,
                mitmRecommendedReason = if (!enabled) null else it.mitmRecommendedReason,
            )
        }
    }

    fun dismissMitmRecommendation(host: String = "") {
        _state.update { it.copy(mitmRecommendedReason = null, mitmDismissedHost = host) }
    }

    fun setMitmState(
        enabled: Boolean,
        status: CaptureMitmStatus,
        certTrusted: Boolean? = null,
        error: String? = null,
    ) {
        _state.update { cur ->
            cur.copy(
                mitmEnabled = enabled,
                mitmStatus = status,
                mitmCertTrusted = certTrusted ?: cur.mitmCertTrusted,
                mitmError = error,
                mitmRecommendedReason = if (enabled) null else cur.mitmRecommendedReason,
            )
        }
    }

    fun refreshMitmTrustStatus(ctx: Context? = appContext) {
        val target = ctx?.applicationContext ?: return
        scope.launch {
            val trusted = CaptureCertManager.getInstance(target).isCaTrustedByDevice()
            _state.update { it.copy(mitmCertTrusted = trusted) }
        }
    }

    fun startVpnMitm(ctx: Context) {
        init(ctx)
        CaptureVpnMitmService.start(ctx)
    }

    fun stopVpnMitm(ctx: Context) {
        CaptureVpnMitmService.stop(ctx)
    }

    fun getBrainReport(ctx: Context? = appContext): SiteBrainReport =
        CaptureSiteBrain.analyze(ctx ?: appContext, _state.value)

    fun triggerActiveTabSnapshot() {
        GeckoWebExtensionBridge.triggerCaptureSnapshot()
    }

    fun startSelectorPicker() {
        GeckoWebExtensionBridge.startCaptureSelectorPicker()
    }

    fun removePickedSelector(id: String) {
        _state.update { st -> st.copy(pickedSelectors = st.pickedSelectors.filterNot { it.id == id }) }
    }

    fun pushConfigToExtension() {
        val cur = _state.value
        val mods = JSONObject()
        CaptureModule.entries.forEach { m -> mods.put(m.key, m in cur.enabledModules) }
        GeckoWebExtensionBridge.pushCaptureConfig(
            JSONObject().apply {
                put("action", "SET_CAPTURE_CONFIG")
                put("active", cur.active)
                put("preset", cur.preset.id)
                put("autoDomSnapshot", CaptureModule.DOM in cur.enabledModules)
                put("antiTrapShield", cur.antiTrapShieldEnabled)
                put("modules", mods)
            },
        )
    }

    fun readBlobUtf8(blobId: String?, maxChars: Int = 200_000): String =
        spool?.readUtf8(blobId, maxChars).orEmpty()

    suspend fun readBlobUtf8Async(blobId: String?, maxChars: Int = 200_000): String =
        withContext(Dispatchers.IO) { readBlobUtf8(blobId, maxChars) }

    // --- Section: ExtensionIngestion ---

    fun onExtensionNetworkEvent(json: JSONObject) {
        val cur = _state.value
        if (!cur.active || CaptureModule.NETWORK !in cur.enabledModules) return

        val url = json.optString("url").trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val method = json.optString("method", "GET").uppercase()
        val reqType = json.optString("reqType", "other")
        val statusCode = json.optInt("statusCode", 0)
        val contentType = json.optString("contentType")
        val isPrivate = json.optBoolean("isPrivate", false)

        if (CaptureAnalyzer.isNoiseUrl(url, reqType, cur.preset)) {
            _state.update { it.copy(filteredNoiseCount = it.filteredNoiseCount + 1) }
            return
        }

        val reqHeaders = CaptureIngestionMapper.jsonObjectToMap(json.optJSONObject("reqHeaders"))
        val resHeaders = CaptureIngestionMapper.jsonObjectToMap(json.optJSONObject("resHeaders"))
        val rawReqBody = json.optString("reqBody").take(8000)
        val reqBody = CapturePrivacyShield.sanitizeText(rawReqBody, cur.privacyShieldEnabled, cur.strictPrivacyMode)
        val bodyEncoding = json.optString("bodyEncoding", "none")
        val bodyText = json.optString("bodyText")
        val bodyBase64 = json.optString("bodyBase64")
        val redirects = CaptureIngestionMapper.parseRedirects(json.optJSONArray("redirects"))
        val dedupeKey = CaptureAnalyzer.buildDedupeKey(method, url, statusCode, rawReqBody)

        // Fast-path check before spooling body bytes; final dedupe is enforced atomically in _state.update below
        if (cur.preset != CapturePreset.RAW && bodyEncoding != "segment_probe") {
            if (cur.networkEntries.any { it.dedupeKey == dedupeKey }) {
                var merged = false
                _state.update { st ->
                    val list = st.networkEntries.toMutableList()
                    val idx = list.indexOfFirst { it.dedupeKey == dedupeKey }
                    if (idx >= 0) {
                        merged = true
                        list[idx] = list[idx].copy(hitCount = list[idx].hitCount + 1)
                        st.copy(networkEntries = list, deduplicatedCount = st.deduplicatedCount + 1)
                    } else st
                }
                if (merged) return
            }
        }

        val activeSpool = spool
        var blobId: String? = null
        var segmentProbe: SegmentProbeResult? = null
        when (bodyEncoding) {
            "utf8" -> if (bodyText.isNotEmpty()) {
                blobId = activeSpool?.writeUtf8(bodyText, CaptureIngestionMapper.guessExtForBlob(url, contentType))
            }
            "base64" -> if (bodyBase64.isNotEmpty()) {
                val raw = runCatching { Base64.decode(bodyBase64, Base64.DEFAULT) }.getOrNull()
                if (raw != null && raw.isNotEmpty()) {
                    blobId = activeSpool?.writeBytes(raw, CaptureIngestionMapper.guessExtForBlob(url, contentType))
                }
            }
            "segment_probe" -> if (bodyBase64.isNotEmpty()) {
                val raw = runCatching { Base64.decode(bodyBase64, Base64.DEFAULT) }.getOrNull()
                if (raw != null && raw.isNotEmpty()) {
                    blobId = activeSpool?.writeBytes(raw, "seg")
                    val baseProbe = CaptureAnalyzer.sniffSegmentBytes(url, raw, blobId)
                    val prevSample = segmentSamplesByHost.putIfAbsent(baseProbe.host, raw)
                    val xorRes = if (baseProbe.disguiseOffset != 0) {
                        RepeatingXorKeyDeriver.deriveFromSegments(raw, prevSample)
                    } else null
                    segmentProbe = if (xorRes != null) {
                        baseProbe.copy(
                            classification = "${baseProbe.classification} · XOR (${xorRes.keyLength}B)",
                            derivedXorKeyHex = xorRes.keyHex,
                            derivedXorAscii = xorRes.asciiPreview,
                            xorNote = xorRes.note,
                        )
                    } else baseProbe
                }
            }
        }

        val antiBotSignals = CaptureAnalyzer.detectAntiBotSignals(statusCode, resHeaders, bodyText.take(8000))
        val isAttachment = json.optBoolean("isAttachmentDownload", false)
        val rawTags = CaptureAnalyzer.classifyTags(url, reqType, contentType, bodyText.take(4096), redirects, antiBotSignals).toMutableSet()
        if (isAttachment) rawTags.add("Download")

        val entryId = "net_${idSeq.getAndIncrement()}"
        val entry = CapturedNetworkEntry(
            id = entryId,
            timestampMs = json.optLong("startedAt", System.currentTimeMillis()),
            url = url,
            host = CaptureAnalyzer.extractHost(url),
            method = method,
            resourceType = reqType,
            initiator = json.optString("initiator"),
            statusCode = statusCode,
            statusLine = json.optString("statusLine"),
            contentType = contentType,
            durationMs = json.optLong("durationMs", 0L),
            reqHeaders = reqHeaders,
            resHeaders = resHeaders,
            reqBodyPreview = reqBody,
            redirects = redirects,
            bodyBlobId = blobId,
            bodyEncoding = bodyEncoding,
            bodySizeBytes = json.optLong("bodyTotalBytes", bodyText.length.toLong()),
            bodyTruncated = json.optBoolean("bodyTruncated", false),
            magicHex = json.optString("magicHex"),
            tags = rawTags,
            antiBotSignals = antiBotSignals,
            isPrivate = isPrivate,
            error = json.optString("error"),
            dedupeKey = dedupeKey,
            frameId = json.optInt("frameId", 0),
            parentFrameId = json.optInt("parentFrameId", -1),
            contentDisposition = json.optString("contentDisposition"),
            isAttachmentDownload = isAttachment,
        )

        val referer = reqHeaders.entries.firstOrNull { it.key.equals("referer", true) }?.value.orEmpty()
        val origin = reqHeaders.entries.firstOrNull { it.key.equals("origin", true) }?.value.orEmpty()
        val parsedMedia = mutableListOf<CapturedMediaItem>()
        val parsedSubs = mutableListOf<CapturedSubtitleTrack>()
        var streamJourneyNode: JourneyNode? = null

        if ("HLS" in rawTags && bodyText.isNotBlank()) {
            val (item, subs) = CaptureAnalyzer.parseHlsManifest(url, bodyText, entryId, referer, origin, blobId)
            parsedMedia.add(item)
            parsedSubs.addAll(CaptureIngestionMapper.normalizeSubs(subs))
            streamJourneyNode = JourneyNode("jn_${idSeq.getAndIncrement()}", entry.timestampMs, "STREAM_FOUND", referer, url, statusCode, entry.frameId, entry.parentFrameId, "HLS (${item.variants.size} variants)")
        } else if ("DASH" in rawTags && bodyText.isNotBlank()) {
            val (item, subs) = CaptureAnalyzer.parseDashManifest(url, bodyText, entryId, referer, origin, blobId)
            parsedMedia.add(item)
            parsedSubs.addAll(CaptureIngestionMapper.normalizeSubs(subs))
            streamJourneyNode = JourneyNode("jn_${idSeq.getAndIncrement()}", entry.timestampMs, "STREAM_FOUND", referer, url, statusCode, entry.frameId, entry.parentFrameId, "DASH (${item.variants.size} tracks)")
        } else if ("Media" in rawTags && !url.contains(".ts", true) && !url.contains(".m4s", true)) {
            parsedMedia.add(
                CapturedMediaItem(
                    id = "media_${url.hashCode()}", url = url, host = entry.host,
                    kind = if (url.contains(".mp4", true)) "MP4" else "DIRECT",
                    sourceEntryId = entryId, referer = referer, origin = origin, segmentProbe = segmentProbe,
                ),
            )
            streamJourneyNode = JourneyNode("jn_${idSeq.getAndIncrement()}", entry.timestampMs, "STREAM_FOUND", referer, url, statusCode, entry.frameId, entry.parentFrameId, "Direct Media")
        }

        if ("Subtitle" in rawTags && !CaptureAnalyzer.isStoryboardVtt(bodyText)) {
            parsedSubs.add(
                CapturedSubtitleTrack(
                    id = "sub_${url.hashCode()}", url = url, format = CaptureAnalyzer.guessSubtitleFormat(url),
                    normalizedLang = SplitManifestAndSubNormalizer.normalizeLanguage("", "", url),
                    source = "network", blobId = blobId,
                ),
            )
        }

        val mergedMediaPreview = mergeMediaItems(cur.mediaItems, parsedMedia)
        val splitPairs = if (parsedMedia.isNotEmpty()) {
            SplitManifestAndSubNormalizer.detectSplitPairs(mergedMediaPreview, activeSpool)
        } else cur.splitManifestPairs

        val mitmHint = if (!cur.mitmEnabled && cur.mitmAutoPromptEnabled && entry.host != cur.mitmDismissedHost) {
            CaptureMitmDetector.evaluateRecommendation(
                url = url,
                statusCode = statusCode,
                reqHeaders = reqHeaders,
                resHeaders = resHeaders,
                antiBotSignals = antiBotSignals,
                bodyPreview = bodyText,
            )
        } else null

        _state.update { st ->
            // Atomic deduplication check to prevent concurrent IO threads inserting identical entries
            if (st.preset != CapturePreset.RAW && bodyEncoding != "segment_probe") {
                val dupIdx = st.networkEntries.indexOfFirst { it.dedupeKey == dedupeKey }
                if (dupIdx >= 0) {
                    val updatedList = st.networkEntries.toMutableList()
                    updatedList[dupIdx] = updatedList[dupIdx].copy(hitCount = updatedList[dupIdx].hitCount + 1)
                    return@update st.copy(
                        networkEntries = updatedList,
                        deduplicatedCount = st.deduplicatedCount + 1,
                        spoolBytes = activeSpool?.totalBytes() ?: st.spoolBytes,
                    )
                }
            }
            val nextProbes = if (segmentProbe != null) {
                (listOf(segmentProbe) + st.segmentProbes.filterNot {
                    it.url == segmentProbe.url || (it.host == segmentProbe.host && it.derivedXorKeyHex.isBlank())
                }).take(30)
            } else st.segmentProbes
            val nextJourney = if (streamJourneyNode != null) {
                (st.journeyNodes + streamJourneyNode).takeLast(MAX_JOURNEY_NODES)
            } else st.journeyNodes
            st.copy(
                containsPrivateData = st.containsPrivateData || isPrivate,
                mitmRecommendedReason = mitmHint ?: st.mitmRecommendedReason,
                networkEntries = (listOf(entry) + st.networkEntries).take(MAX_NETWORK_ENTRIES),
                mediaItems = mergeMediaItems(st.mediaItems, parsedMedia),
                splitManifestPairs = splitPairs,
                subtitleTracks = mergeSubtitles(st.subtitleTracks, parsedSubs),
                segmentProbes = nextProbes,
                journeyNodes = nextJourney,
                spoolBytes = activeSpool?.totalBytes() ?: st.spoolBytes,
            )
        }
    }

    fun onVpnMitmNetworkEvent(
        url: String,
        method: String,
        statusCode: Int,
        statusLine: String,
        contentType: String,
        durationMs: Long,
        reqHeaders: Map<String, String>,
        resHeaders: Map<String, String>,
        reqBodyPreview: String,
        bodyBytes: ByteArray,
        totalBodyBytes: Long,
        bodyTruncated: Boolean,
        ja3Fingerprint: String,
        alpnProtocol: String,
    ) {
        val cur = _state.value
        if (!cur.active || CaptureModule.NETWORK !in cur.enabledModules) return
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val reqType = when {
            contentType.contains("html", true) -> "main_frame"
            contentType.contains("javascript", true) -> "script"
            contentType.contains("json", true) || contentType.contains("xml", true) -> "fetch"
            else -> "other"
        }
        if (CaptureAnalyzer.isNoiseUrl(url, reqType, cur.preset)) {
            _state.update { it.copy(filteredNoiseCount = it.filteredNoiseCount + 1, mitmPacketCount = it.mitmPacketCount + 1) }
            return
        }

        val isText = contentType.contains("text", true) ||
            contentType.contains("json", true) ||
            contentType.contains("javascript", true) ||
            contentType.contains("xml", true) ||
            contentType.contains("mpegurl", true) ||
            url.contains(".m3u8", true) ||
            url.contains(".mpd", true) ||
            url.contains(".vtt", true)
        val bodyText = if (isText && bodyBytes.isNotEmpty()) String(bodyBytes, Charsets.UTF_8) else ""
        val activeSpool = spool
        val blobId = when {
            bodyText.isNotEmpty() -> activeSpool?.writeUtf8(bodyText, CaptureIngestionMapper.guessExtForBlob(url, contentType))
            bodyBytes.isNotEmpty() -> activeSpool?.writeBytes(bodyBytes, CaptureIngestionMapper.guessExtForBlob(url, contentType))
            else -> null
        }
        val bodyEncoding = when {
            bodyText.isNotEmpty() -> "utf8"
            bodyBytes.isNotEmpty() -> "base64"
            else -> "none"
        }

        val cleanReqBody = CapturePrivacyShield.sanitizeText(reqBodyPreview.take(8000), cur.privacyShieldEnabled, cur.strictPrivacyMode)
        val antiBotSignals = CaptureAnalyzer.detectAntiBotSignals(statusCode, resHeaders, bodyText.take(8000))
        val tags = CaptureAnalyzer.classifyTags(url, reqType, contentType, bodyText.take(4096), emptyList(), antiBotSignals).toMutableSet()
        tags.add("VPN-MITM")

        val entryId = "mitm_${idSeq.getAndIncrement()}"
        val dedupeKey = "mitm|" + CaptureAnalyzer.buildDedupeKey(method, url, statusCode, reqBodyPreview)
        val magicHex = bodyBytes.take(32).joinToString("") { "%02x".format(it) }
        val entry = CapturedNetworkEntry(
            id = entryId,
            timestampMs = System.currentTimeMillis(),
            url = url,
            host = CaptureAnalyzer.extractHost(url),
            method = method,
            resourceType = reqType,
            initiator = reqHeaders.entries.firstOrNull { it.key.equals("referer", true) }?.value.orEmpty(),
            statusCode = statusCode,
            statusLine = statusLine,
            contentType = contentType,
            durationMs = durationMs,
            reqHeaders = reqHeaders,
            resHeaders = resHeaders,
            reqBodyPreview = cleanReqBody,
            redirects = emptyList(),
            bodyBlobId = blobId,
            bodyEncoding = bodyEncoding,
            bodySizeBytes = totalBodyBytes,
            bodyTruncated = bodyTruncated,
            magicHex = magicHex,
            tags = tags,
            antiBotSignals = antiBotSignals,
            isPrivate = false,
            dedupeKey = dedupeKey,
            viaVpnMitm = true,
            ja3Fingerprint = ja3Fingerprint,
            alpnProtocol = alpnProtocol,
            captureSource = "vpn_mitm",
        )

        val referer = entry.initiator
        val origin = reqHeaders.entries.firstOrNull { it.key.equals("origin", true) }?.value.orEmpty()
        val parsedMedia = mutableListOf<CapturedMediaItem>()
        val parsedSubs = mutableListOf<CapturedSubtitleTrack>()
        if ("HLS" in tags && bodyText.isNotBlank()) {
            val (item, subs) = CaptureAnalyzer.parseHlsManifest(url, bodyText, entryId, referer, origin, blobId)
            parsedMedia.add(item)
            parsedSubs.addAll(CaptureIngestionMapper.normalizeSubs(subs))
        } else if ("DASH" in tags && bodyText.isNotBlank()) {
            val (item, subs) = CaptureAnalyzer.parseDashManifest(url, bodyText, entryId, referer, origin, blobId)
            parsedMedia.add(item)
            parsedSubs.addAll(CaptureIngestionMapper.normalizeSubs(subs))
        }
        if ("Subtitle" in tags && !CaptureAnalyzer.isStoryboardVtt(bodyText)) {
            parsedSubs.add(
                CapturedSubtitleTrack(
                    id = "sub_${url.hashCode()}",
                    url = url,
                    format = CaptureAnalyzer.guessSubtitleFormat(url),
                    normalizedLang = SplitManifestAndSubNormalizer.normalizeLanguage("", "", url),
                    source = "vpn_mitm",
                    blobId = blobId,
                ),
            )
        }

        _state.update { st ->
            st.copy(
                mitmPacketCount = st.mitmPacketCount + 1,
                networkEntries = (listOf(entry) + st.networkEntries).take(MAX_NETWORK_ENTRIES),
                mediaItems = mergeMediaItems(st.mediaItems, parsedMedia),
                subtitleTracks = mergeSubtitles(st.subtitleTracks, parsedSubs),
                spoolBytes = activeSpool?.totalBytes() ?: st.spoolBytes,
            )
        }
    }

    fun onNativeOkHttpEvent(
        url: String,
        method: String,
        statusCode: Int,
        contentType: String,
        durationMs: Long,
        reqHeaders: Map<String, String>,
        resHeaders: Map<String, String>,
        bodyText: String,
        alpnProtocol: String,
    ) {
        val cur = _state.value
        if (!cur.active || CaptureModule.NETWORK !in cur.enabledModules) return
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val reqType = if (contentType.contains("json", true)) "fetch" else "other"
        if (CaptureAnalyzer.isNoiseUrl(url, reqType, cur.preset)) return

        val blobId = if (bodyText.isNotEmpty()) {
            spool?.writeUtf8(bodyText, CaptureIngestionMapper.guessExtForBlob(url, contentType))
        } else null
        val antiBotSignals = CaptureAnalyzer.detectAntiBotSignals(statusCode, resHeaders, bodyText.take(8000))
        val tags = CaptureAnalyzer.classifyTags(url, reqType, contentType, bodyText.take(4096), emptyList(), antiBotSignals).toMutableSet()
        tags.add("Native-HTTP")

        val entry = CapturedNetworkEntry(
            id = "nat_${idSeq.getAndIncrement()}",
            timestampMs = System.currentTimeMillis(),
            url = url,
            host = CaptureAnalyzer.extractHost(url),
            method = method,
            resourceType = reqType,
            initiator = reqHeaders.entries.firstOrNull { it.key.equals("referer", true) }?.value.orEmpty(),
            statusCode = statusCode,
            statusLine = "HTTP $statusCode",
            contentType = contentType,
            durationMs = durationMs,
            reqHeaders = reqHeaders,
            resHeaders = resHeaders,
            reqBodyPreview = "",
            redirects = emptyList(),
            bodyBlobId = blobId,
            bodyEncoding = if (blobId != null) "utf8" else "none",
            bodySizeBytes = bodyText.length.toLong(),
            bodyTruncated = false,
            magicHex = "",
            tags = tags,
            antiBotSignals = antiBotSignals,
            isPrivate = false,
            dedupeKey = "native|" + CaptureAnalyzer.buildDedupeKey(method, url, statusCode, ""),
            alpnProtocol = alpnProtocol,
            captureSource = "native",
        )
        _state.update { st ->
            st.copy(
                networkEntries = (listOf(entry) + st.networkEntries).take(MAX_NETWORK_ENTRIES),
                spoolBytes = spool?.totalBytes() ?: st.spoolBytes,
            )
        }
    }

    fun onExtensionHookEvent(json: JSONObject) {
        if (!_state.value.active) return
        val category = json.optString("category").trim()
        if (category.isBlank()) return
        val mapped = CaptureIngestionMapper.mapHookEvent(
            id = "hk_${idSeq.getAndIncrement()}",
            category = category,
            pageUrl = json.optString("pageUrl"),
            isPrivate = json.optBoolean("isPrivate", false),
            payload = json.optJSONObject("payload") ?: JSONObject(),
            spool = spool,
        )
        _state.update { st ->
            st.copy(
                containsPrivateData = st.containsPrivateData || mapped.event.isPrivate,
                hookEvents = (listOf(mapped.event) + st.hookEvents).take(MAX_HOOK_EVENTS),
                mediaItems = mergeMediaItems(st.mediaItems, mapped.mediaItems),
                subtitleTracks = mergeSubtitles(st.subtitleTracks, mapped.subtitleTracks),
                spoolBytes = spool?.totalBytes() ?: st.spoolBytes,
            )
        }
    }

    fun onExtensionCookies(json: JSONObject) {
        if (!_state.value.active) return
        val host = json.optString("host").lowercase()
        val isPrivate = json.optBoolean("isPrivate", false)
        val arr = json.optJSONArray("cookies") ?: return
        if (host.isBlank()) return
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val name = c.optString("name")
                if (name.isBlank()) continue
                add(
                    CapturedCookie(
                        name = name, value = c.optString("value"), domain = c.optString("domain", host),
                        path = c.optString("path", "/"), httpOnly = c.optBoolean("httpOnly", false),
                        secure = c.optBoolean("secure", false), sameSite = c.optString("sameSite"),
                        isAuthOrChallenge = CaptureAnalyzer.isAuthOrChallengeCookie(name),
                    ),
                )
            }
        }
        if (parsed.isEmpty()) return
        _state.update { st ->
            val map = st.cookiesByHost.toMutableMap()
            map[host] = parsed.sortedByDescending { it.isAuthOrChallenge }
            st.copy(containsPrivateData = st.containsPrivateData || isPrivate, cookiesByHost = map)
        }
    }

    fun onExtensionDomSnapshot(json: JSONObject) {
        if (!_state.value.active) return
        val snap = json.optJSONObject("snapshot") ?: return
        val mapped = CaptureIngestionMapper.mapDomSnapshot(
            id = "dom_${idSeq.getAndIncrement()}", snap = snap,
            fallbackPageUrl = json.optString("pageUrl"),
            isPrivate = json.optBoolean("isPrivate", false), spool = spool,
        ) ?: return
        _state.update { st ->
            st.copy(
                containsPrivateData = st.containsPrivateData || mapped.snapshot.isPrivate,
                domSnapshots = (listOf(mapped.snapshot) + st.domSnapshots.filterNot { it.url == mapped.snapshot.url }).take(MAX_DOM_SNAPSHOTS),
                subtitleTracks = mergeSubtitles(st.subtitleTracks, mapped.subtitleTracks),
                spoolBytes = spool?.totalBytes() ?: st.spoolBytes,
            )
        }
    }

    fun onExtensionJourneyEvent(json: JSONObject) {
        if (!_state.value.active) return
        val node = CaptureIngestionMapper.mapJourneyEvent("jn_${idSeq.getAndIncrement()}", json) ?: return
        _state.update { st ->
            val last = st.journeyNodes.lastOrNull()
            if (last != null && last.kind == node.kind && last.toUrl == node.toUrl && (node.timestampMs - last.timestampMs) < 900L) {
                st
            } else {
                st.copy(journeyNodes = (st.journeyNodes + node).takeLast(MAX_JOURNEY_NODES))
            }
        }
    }

    fun onExtensionSelectorPicked(json: JSONObject) {
        val picked = CaptureIngestionMapper.mapPickedSelector("sel_${idSeq.getAndIncrement()}", json) ?: return
        _state.update { st ->
            val filtered = st.pickedSelectors.filterNot { it.cssSelector == picked.cssSelector && it.role == picked.role }
            st.copy(pickedSelectors = (listOf(picked) + filtered).take(60))
        }
    }

    fun onExtensionSourceMap(json: JSONObject) {
        if (!_state.value.active) return
        val scriptUrl = json.optString("scriptUrl").trim()
        val mapUrl = json.optString("mapUrl").trim()
        val mapText = json.optString("sourceMapText")
        if (scriptUrl.isBlank() || mapText.isBlank()) return
        val blobId = spool?.writeUtf8(mapText, "map") ?: return
        val item = CapturedSourceMap(scriptUrl, mapUrl, blobId, mapText.length)
        _state.update { st ->
            val map = st.sourceMapsByUrl.toMutableMap()
            map[scriptUrl] = item
            st.copy(sourceMapsByUrl = map, spoolBytes = spool?.totalBytes() ?: st.spoolBytes)
        }
    }

    fun onExtensionDeobfuscateResult(json: JSONObject) {
        val reqId = json.optString("requestId")
        val deferred = pendingDeobfuscate.remove(reqId) ?: return
        val err = json.optString("error")
        val code = json.optString("code")
        val unpackedBlobId = if (err.isBlank() && code.isNotBlank()) spool?.writeUtf8(code, "js") else null
        deferred.complete(
            DeobfuscateResult(
                sourceBlobId = reqId.substringBefore('|'), unpackedBlobId = unpackedBlobId,
                stages = CaptureIngestionMapper.jsonArrayToStrings(json.optJSONArray("stages")),
                urls = CaptureIngestionMapper.jsonArrayToStrings(json.optJSONArray("urls")),
                apiPaths = CaptureIngestionMapper.jsonArrayToStrings(json.optJSONArray("apiPaths")),
                tokens = CaptureIngestionMapper.jsonArrayToStrings(json.optJSONArray("tokens")),
                truncated = json.optBoolean("truncated", false), error = err,
            ),
        )
    }

    // --- Section: InteractiveToolsAndArchive ---

    fun runReplayComparison(entryId: String, detectMinimalHeaders: Boolean = false) {
        val entry = _state.value.networkEntries.firstOrNull { it.id == entryId } ?: return
        scope.launch {
            _state.update { it.copy(busyActionLabel = if (detectMinimalHeaders) "Finding minimal required headers…" else "Comparing OkHttp vs Browser…") }
            try {
                val res = CaptureReplayEngine.compareOkHttpVsBrowser(entry, detectMinimalHeaders)
                _state.update { st ->
                    val map = st.replayResults.toMutableMap()
                    map[entryId] = res
                    st.copy(replayResults = map, busyActionLabel = null)
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(busyActionLabel = null) }
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(busyActionLabel = null) }
            }
        }
    }

    suspend fun runCustomReplay(req: CustomReplayRequest): CustomReplayResponse {
        _state.update { it.copy(busyActionLabel = "Sending custom ${req.method} request…") }
        return try {
            val res = CaptureReplayEngine.executeCustomReplay(req)
            _state.update { it.copy(lastCustomReplay = res) }
            res
        } finally {
            _state.update { it.copy(busyActionLabel = null) }
        }
    }

    suspend fun traceValue(query: String): List<ValueTraceHit> =
        EndpointClustererAndValueTracer.traceValue(query, _state.value, spool)

    fun refreshSavedSessions(ctx: Context? = appContext) {
        val target = ctx ?: return
        scope.launch {
            val list = CaptureSessionArchive.listSavedSessions(target)
            _state.update { it.copy(savedSessions = list) }
        }
    }

    suspend fun saveCurrentSession(ctx: Context, customTitle: String): Boolean {
        init(ctx)
        _state.update { it.copy(busyActionLabel = "Saving session locally…") }
        return try {
            val updated = CaptureSessionArchive.saveSession(ctx, _state.value, customTitle)
            _state.update { it.copy(savedSessions = updated) }
            true
        } finally {
            _state.update { it.copy(busyActionLabel = null) }
        }
    }

    suspend fun loadSavedSession(ctx: Context, savedId: String): Boolean {
        init(ctx)
        _state.update { it.copy(busyActionLabel = "Loading saved session…") }
        return try {
            val loaded = CaptureSessionArchive.loadSession(ctx, savedId) ?: return false
            segmentSamplesByHost.clear()
            spool = CaptureDiskSpool(ctx.applicationContext, loaded.sessionId)
            val cur = _state.value
            _state.value = loaded.copy(
                active = false,
                enabledModules = cur.enabledModules,
                floatingPillEnabled = cur.floatingPillEnabled,
                antiTrapShieldEnabled = cur.antiTrapShieldEnabled,
                privacyShieldEnabled = cur.privacyShieldEnabled,
                strictPrivacyMode = cur.strictPrivacyMode,
                savedSessions = cur.savedSessions,
                spoolBytes = spool?.totalBytes() ?: 0L,
            )
            pushConfigToExtension()
            true
        } finally {
            _state.update { it.copy(busyActionLabel = null) }
        }
    }

    suspend fun deleteSavedSession(ctx: Context, savedId: String) {
        val updated = CaptureSessionArchive.deleteSession(ctx, savedId)
        _state.update { it.copy(savedSessions = updated) }
    }

    suspend fun compareWithSavedSession(ctx: Context, savedId: String, savedTitle: String): SessionDiffSummary? {
        val other = CaptureSessionArchive.loadSession(ctx, savedId) ?: return null
        return CaptureSessionArchive.diffSessions(savedTitle, other, "Current Session", _state.value)
    }

    suspend fun deobfuscateBlob(blobId: String): DeobfuscateResult {
        _state.value.deobfuscatedByBlob[blobId]?.let { return it }
        val raw = spool?.readUtf8(blobId, 1_500_000).orEmpty()
        if (raw.isBlank()) return DeobfuscateResult(blobId, null, emptyList(), emptyList(), emptyList(), emptyList(), false, "Empty script body")
        val reqId = "$blobId|${UUID.randomUUID().toString().take(8)}"
        val deferred = CompletableDeferred<DeobfuscateResult>()
        pendingDeobfuscate[reqId] = deferred
        _state.update { it.copy(busyActionLabel = "Beautifying & unpacking script…") }
        return try {
            if (!GeckoWebExtensionBridge.requestCaptureDeobfuscate(reqId, raw)) {
                pendingDeobfuscate.remove(reqId)
                DeobfuscateResult(blobId, null, emptyList(), emptyList(), emptyList(), emptyList(), false, "Capture engine not ready yet")
            } else {
                val res = withTimeoutOrNull(18_000L) { deferred.await() }
                    ?: run {
                        pendingDeobfuscate.remove(reqId)
                        DeobfuscateResult(blobId, null, emptyList(), emptyList(), emptyList(), emptyList(), false, "Unpacker timed out")
                    }
                if (res.error.isBlank()) {
                    _state.update { st ->
                        val map = st.deobfuscatedByBlob.toMutableMap()
                        map[blobId] = res
                        st.copy(deobfuscatedByBlob = map, spoolBytes = spool?.totalBytes() ?: st.spoolBytes)
                    }
                }
                res
            }
        } finally {
            _state.update { it.copy(busyActionLabel = null) }
        }
    }

    suspend fun exportSession(ctx: Context, format: CaptureExportFormat, redactSecrets: Boolean): String? {
        init(ctx)
        _state.update { it.copy(busyActionLabel = "Packaging ${format.label}…") }
        return try {
            CaptureExporter.export(ctx, _state.value, spool, format, redactSecrets)
        } finally {
            _state.update { it.copy(busyActionLabel = null) }
        }
    }

    private fun mergeMediaItems(existing: List<CapturedMediaItem>, incoming: List<CapturedMediaItem>): List<CapturedMediaItem> {
        if (incoming.isEmpty()) return existing
        val map = LinkedHashMap<String, CapturedMediaItem>()
        incoming.forEach { map[it.url] = it }
        existing.forEach { map.putIfAbsent(it.url, it) }
        return map.values.take(120)
    }

    private fun mergeSubtitles(existing: List<CapturedSubtitleTrack>, incoming: List<CapturedSubtitleTrack>): List<CapturedSubtitleTrack> {
        if (incoming.isEmpty()) return existing
        val map = LinkedHashMap<String, CapturedSubtitleTrack>()
        incoming.forEach { map[it.url] = it }
        existing.forEach { map.putIfAbsent(it.url, it) }
        return map.values.take(120)
    }
}
