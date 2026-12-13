package app.harvester.companion.capture

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// --- Section: CaptureSessionArchive ---

internal object CaptureSessionArchive {

    private const val ARCHIVE_DIR = "capture_sessions"
    private const val MAX_SAVED_SESSIONS = 20

    private fun rootDir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, ARCHIVE_DIR).apply { mkdirs() }

    suspend fun listSavedSessions(ctx: Context): List<SavedSessionSummary> = withContext(Dispatchers.IO) {
        val dir = rootDir(ctx)
        dir.listFiles()?.mapNotNull { sub ->
            if (!sub.isDirectory) return@mapNotNull null
            val metaFile = File(sub, "meta.json")
            if (!metaFile.exists()) return@mapNotNull null
            runCatching {
                val j = JSONObject(metaFile.readText())
                SavedSessionSummary(
                    id = j.optString("id", sub.name),
                    title = j.optString("title", sub.name),
                    primaryHost = j.optString("primaryHost"),
                    savedAtMs = j.optLong("savedAtMs", sub.lastModified()),
                    requestCount = j.optInt("requestCount", 0),
                    mediaCount = j.optInt("mediaCount", 0),
                    journeyCount = j.optInt("journeyCount", 0),
                    selectorCount = j.optInt("selectorCount", 0),
                )
            }.getOrNull()
        }?.sortedByDescending { it.savedAtMs } ?: emptyList()
    }

    suspend fun saveSession(ctx: Context, state: CaptureSessionState, customTitle: String): List<SavedSessionSummary> =
        withContext(Dispatchers.IO) {
            val intel = CaptureAnalyzer.synthesizeIntelligence(state)
            val host = intel.primaryHosts.firstOrNull().orEmpty().ifBlank { "session" }
            val saveId = "sav_${System.currentTimeMillis().toString(36)}"
            val title = customTitle.trim().ifBlank { host }
            val sessionDir = File(rootDir(ctx), saveId).apply { mkdirs() }

            val meta = JSONObject().apply {
                put("id", saveId)
                put("title", title)
                put("primaryHost", host)
                put("savedAtMs", System.currentTimeMillis())
                put("requestCount", state.networkEntries.size)
                put("mediaCount", state.mediaItems.size)
                put("journeyCount", state.journeyNodes.size)
                put("selectorCount", state.pickedSelectors.size)
            }
            val payload = JSONObject().apply {
                put("sessionId", state.sessionId)
                put("preset", state.preset.id)
                put("requests", JSONArray().apply {
                    state.networkEntries.take(250).forEach { e ->
                        put(JSONObject().apply {
                            put("id", e.id); put("ts", e.timestampMs); put("url", e.url); put("host", e.host)
                            put("method", e.method); put("type", e.resourceType); put("initiator", e.initiator)
                            put("status", e.statusCode); put("ct", e.contentType); put("dur", e.durationMs)
                            put("reqHeaders", JSONObject(e.reqHeaders)); put("resHeaders", JSONObject(e.resHeaders))
                            put("reqBody", e.reqBodyPreview); put("tags", JSONArray(e.tags.toList()))
                            put("antiBot", JSONArray(e.antiBotSignals)); put("hits", e.hitCount)
                            put("cd", e.contentDisposition); put("isDl", e.isAttachmentDownload)
                            put("mitm", e.viaVpnMitm); put("ja3", e.ja3Fingerprint)
                            put("alpn", e.alpnProtocol); put("src", e.captureSource)
                        })
                    }
                })
                put("media", JSONArray().apply {
                    state.mediaItems.take(80).forEach { m ->
                        put(JSONObject().apply {
                            put("id", m.id); put("url", m.url); put("host", m.host); put("kind", m.kind)
                            put("referer", m.referer); put("origin", m.origin)
                            put("encM", m.encryptionMethod); put("encK", m.encryptionKeyUri); put("encIv", m.encryptionIv)
                            put("drm", m.drmKeySystem); put("pssh", m.psshBase64)
                        })
                    }
                })
                put("subtitles", JSONArray().apply {
                    state.subtitleTracks.take(80).forEach { s ->
                        put(JSONObject().apply {
                            put("id", s.id); put("url", s.url); put("fmt", s.format)
                            put("lang", s.language); put("nlang", s.normalizedLang); put("label", s.label); put("src", s.source)
                        })
                    }
                })
                put("journey", JSONArray().apply {
                    state.journeyNodes.take(150).forEach { j ->
                        put(JSONObject().apply {
                            put("id", j.id); put("ts", j.timestampMs); put("kind", j.kind)
                            put("from", j.fromUrl); put("to", j.toUrl); put("status", j.statusCode); put("detail", j.detail)
                        })
                    }
                })
                put("selectors", JSONArray().apply {
                    state.pickedSelectors.take(60).forEach { s ->
                        put(JSONObject().apply {
                            put("id", s.id); put("css", s.cssSelector); put("role", s.role)
                            put("count", s.matchCount); put("text", s.sampleText); put("attr", s.sampleAttr); put("url", s.pageUrl)
                        })
                    }
                })
                put("cookies", JSONArray().apply {
                    state.cookiesByHost.values.flatten().take(120).forEach { c ->
                        put(JSONObject().apply {
                            put("name", c.name); put("value", c.value); put("domain", c.domain); put("path", c.path)
                            put("httpOnly", c.httpOnly); put("secure", c.secure); put("sameSite", c.sameSite); put("auth", c.isAuthOrChallenge)
                        })
                    }
                })
                put("hooks", JSONArray().apply {
                    state.hookEvents.take(120).forEach { h ->
                        put(JSONObject().apply {
                            put("id", h.id); put("ts", h.timestampMs); put("cat", h.category)
                            put("url", h.pageUrl); put("sum", h.summary)
                            put("prev", CapturePrivacyShield.sanitizeText(h.preview, state.privacyShieldEnabled, state.strictPrivacyMode))
                        })
                    }
                })
                put("domSnapshots", JSONArray().apply {
                    state.domSnapshots.take(25).forEach { d ->
                        put(JSONObject().apply {
                            put("id", d.id); put("ts", d.timestampMs); put("url", d.url); put("title", d.title)
                            put("origin", d.origin); put("referrer", d.referrer)
                            put("iframes", JSONArray(d.iframeUrls.take(30)))
                            put("mediaEls", JSONArray(d.mediaElementUrls.take(20)))
                            put("players", JSONArray(d.playersDetected))
                            put("countdowns", JSONArray(d.countdownHints.take(10)))
                            put("localStorage", JSONObject(CapturePrivacyShield.sanitizeStorageMap(d.localStorage, state.privacyShieldEnabled, state.strictPrivacyMode)))
                            put("sessionStorage", JSONObject(CapturePrivacyShield.sanitizeStorageMap(d.sessionStorage, state.privacyShieldEnabled, state.strictPrivacyMode)))
                            put("downloads", JSONArray().apply {
                                d.classifiedDownloads.take(40).forEach { dl ->
                                    put(JSONObject().apply { put("href", dl.href); put("text", dl.text); put("cat", dl.category) })
                                }
                            })
                        })
                    }
                })
                put("segmentProbes", JSONArray().apply {
                    state.segmentProbes.take(25).forEach { p ->
                        put(JSONObject().apply {
                            put("url", p.url); put("host", p.host); put("magic", p.magicHex)
                            put("cls", p.classification); put("off", p.disguiseOffset); put("ent", p.entropy)
                            put("notes", p.notes); put("xorHex", p.derivedXorKeyHex); put("xorAsc", p.derivedXorAscii); put("xorNote", p.xorNote)
                        })
                    }
                })
                put("splitPairs", JSONArray().apply {
                    state.splitManifestPairs.take(30).forEach { sp ->
                        put(JSONObject().apply {
                            put("id", sp.id); put("host", sp.host); put("v", sp.videoUrl); put("a", sp.audioUrl)
                            put("lang", sp.audioLanguage); put("label", sp.audioLabel); put("note", sp.note)
                        })
                    }
                })
            }

            File(sessionDir, "meta.json").writeText(meta.toString(2))
            File(sessionDir, "session.json").writeText(payload.toString())

            val all = listSavedSessions(ctx)
            if (all.size > MAX_SAVED_SESSIONS) {
                all.drop(MAX_SAVED_SESSIONS).forEach { old ->
                    runCatching { File(rootDir(ctx), old.id).deleteRecursively() }
                }
            }
            listSavedSessions(ctx)
        }

    suspend fun loadSession(ctx: Context, savedId: String): CaptureSessionState? = withContext(Dispatchers.IO) {
        val safeId = savedId.substringAfterLast('/').substringAfterLast('\\')
        val sessionFile = File(File(rootDir(ctx), safeId), "session.json")
        if (!sessionFile.exists()) return@withContext null
        runCatching {
            val j = JSONObject(sessionFile.readText())
            val reqs = buildList {
                val arr = j.optJSONArray("requests") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        CapturedNetworkEntry(
                            id = o.optString("id"), timestampMs = o.optLong("ts"), url = o.optString("url"),
                            host = o.optString("host"), method = o.optString("method", "GET"),
                            resourceType = o.optString("type"), initiator = o.optString("initiator"),
                            statusCode = o.optInt("status"), statusLine = "", contentType = o.optString("ct"),
                            durationMs = o.optLong("dur"),
                            reqHeaders = CaptureIngestionMapper.jsonObjectToMap(o.optJSONObject("reqHeaders")),
                            resHeaders = CaptureIngestionMapper.jsonObjectToMap(o.optJSONObject("resHeaders")),
                            reqBodyPreview = o.optString("reqBody"), redirects = emptyList(),
                            bodyBlobId = null, bodyEncoding = "none", bodySizeBytes = 0L, bodyTruncated = false,
                            magicHex = "", tags = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("tags")).toSet(),
                            antiBotSignals = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("antiBot")),
                            isPrivate = false, hitCount = o.optInt("hits", 1),
                            contentDisposition = o.optString("cd"), isAttachmentDownload = o.optBoolean("isDl", false),
                            viaVpnMitm = o.optBoolean("mitm", false), ja3Fingerprint = o.optString("ja3"),
                            alpnProtocol = o.optString("alpn"), captureSource = o.optString("src", "browser"),
                        ),
                    )
                }
            }
            val media = buildList {
                val arr = j.optJSONArray("media") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        CapturedMediaItem(
                            id = o.optString("id"), url = o.optString("url"), host = o.optString("host"),
                            kind = o.optString("kind"), sourceEntryId = null, referer = o.optString("referer"),
                            origin = o.optString("origin"), encryptionMethod = o.optString("encM"),
                            encryptionKeyUri = o.optString("encK"), encryptionIv = o.optString("encIv"),
                            drmKeySystem = o.optString("drm"), psshBase64 = o.optString("pssh"),
                        ),
                    )
                }
            }
            val subs = buildList {
                val arr = j.optJSONArray("subtitles") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        CapturedSubtitleTrack(
                            id = o.optString("id"), url = o.optString("url"), format = o.optString("fmt"),
                            language = o.optString("lang"), normalizedLang = o.optString("nlang"),
                            label = o.optString("label"), source = o.optString("src"),
                        ),
                    )
                }
            }
            val journey = buildList {
                val arr = j.optJSONArray("journey") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        JourneyNode(
                            id = o.optString("id"), timestampMs = o.optLong("ts"), kind = o.optString("kind"),
                            fromUrl = o.optString("from"), toUrl = o.optString("to"),
                            statusCode = o.optInt("status"), detail = o.optString("detail"),
                        ),
                    )
                }
            }
            val selectors = buildList {
                val arr = j.optJSONArray("selectors") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        PickedSelector(
                            id = o.optString("id"), cssSelector = o.optString("css"), role = o.optString("role"),
                            matchCount = o.optInt("count", 1), sampleText = o.optString("text"),
                            sampleAttr = o.optString("attr"), pageUrl = o.optString("url"),
                        ),
                    )
                }
            }
            val cookiesMap = linkedMapOf<String, MutableList<CapturedCookie>>()
            val cArr = j.optJSONArray("cookies") ?: JSONArray()
            for (i in 0 until cArr.length()) {
                val o = cArr.optJSONObject(i) ?: continue
                val domain = o.optString("domain")
                cookiesMap.getOrPut(domain.trimStart('.')) { mutableListOf() }.add(
                    CapturedCookie(
                        name = o.optString("name"), value = o.optString("value"), domain = domain,
                        path = o.optString("path", "/"), httpOnly = o.optBoolean("httpOnly"),
                        secure = o.optBoolean("secure"), sameSite = o.optString("sameSite"),
                        isAuthOrChallenge = o.optBoolean("auth"),
                    ),
                )
            }
            val hooks = buildList {
                val arr = j.optJSONArray("hooks") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        CapturedHookEvent(
                            id = o.optString("id"), timestampMs = o.optLong("ts"), category = o.optString("cat"),
                            pageUrl = o.optString("url"), summary = o.optString("sum"), preview = o.optString("prev"),
                        ),
                    )
                }
            }
            val domSnaps = buildList {
                val arr = j.optJSONArray("domSnapshots") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val dls = buildList {
                        val dArr = o.optJSONArray("downloads") ?: JSONArray()
                        for (k in 0 until dArr.length()) {
                            val d = dArr.optJSONObject(k) ?: continue
                            add(DownloadLinkItem(d.optString("href"), d.optString("text"), d.optString("cat", "direct")))
                        }
                    }
                    add(
                        CapturedDomSnapshot(
                            id = o.optString("id"), timestampMs = o.optLong("ts"), url = o.optString("url"),
                            title = o.optString("title"), origin = o.optString("origin"), referrer = o.optString("referrer"),
                            iframeUrls = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("iframes")),
                            mediaElementUrls = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("mediaEls")),
                            downloadLinks = dls.map { it.href to it.text },
                            localStorage = CaptureIngestionMapper.jsonObjectToMap(o.optJSONObject("localStorage")),
                            sessionStorage = CaptureIngestionMapper.jsonObjectToMap(o.optJSONObject("sessionStorage")),
                            playersDetected = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("players")),
                            inlineMediaUrls = emptyList(), rawSnapshotBlobId = null,
                            countdownHints = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("countdowns")),
                            classifiedDownloads = dls,
                        ),
                    )
                }
            }
            val probes = buildList {
                val arr = j.optJSONArray("segmentProbes") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        SegmentProbeResult(
                            url = o.optString("url"), host = o.optString("host"), magicHex = o.optString("magic"),
                            classification = o.optString("cls"), disguiseOffset = o.optInt("off", -1),
                            entropy = o.optDouble("ent", 0.0), notes = o.optString("notes"),
                            derivedXorKeyHex = o.optString("xorHex"), derivedXorAscii = o.optString("xorAsc"),
                            xorNote = o.optString("xorNote"),
                        ),
                    )
                }
            }
            val splitPairs = buildList {
                val arr = j.optJSONArray("splitPairs") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        SplitManifestPair(
                            id = o.optString("id"), host = o.optString("host"),
                            videoUrl = o.optString("v"), audioUrl = o.optString("a"),
                            audioLanguage = o.optString("lang"), audioLabel = o.optString("label"), note = o.optString("note"),
                        ),
                    )
                }
            }
            CaptureSessionState(
                sessionId = j.optString("sessionId", safeId),
                active = false,
                preset = CapturePreset.entries.firstOrNull { it.id == j.optString("preset") } ?: CapturePreset.SMART,
                networkEntries = reqs,
                mediaItems = media,
                splitManifestPairs = splitPairs,
                subtitleTracks = subs,
                segmentProbes = probes,
                domSnapshots = domSnaps,
                journeyNodes = journey,
                pickedSelectors = selectors,
                cookiesByHost = cookiesMap,
                hookEvents = hooks,
            )
        }.getOrNull()
    }

    suspend fun deleteSession(ctx: Context, savedId: String): List<SavedSessionSummary> = withContext(Dispatchers.IO) {
        val safeId = savedId.substringAfterLast('/').substringAfterLast('\\')
        runCatching { File(rootDir(ctx), safeId).deleteRecursively() }
        listSavedSessions(ctx)
    }

    fun diffSessions(leftTitle: String, left: CaptureSessionState, rightTitle: String, right: CaptureSessionState): SessionDiffSummary {
        val leftHosts = left.networkEntries.map { it.host }.filter { it.isNotBlank() }.toSet()
        val rightHosts = right.networkEntries.map { it.host }.filter { it.isNotBlank() }.toSet()
        val leftEps = EndpointClustererAndValueTracer.clusterEndpoints(left.networkEntries).map { "${it.method} ${it.host}${it.templatePath}" }.toSet()
        val rightEps = EndpointClustererAndValueTracer.clusterEndpoints(right.networkEntries).map { "${it.method} ${it.host}${it.templatePath}" }.toSet()
        val leftMedia = left.mediaItems.map { it.url }.toSet()
        val rightMedia = right.mediaItems.map { it.url }.toSet()
        val leftCookies = left.cookiesByHost.values.flatten().map { "${it.domain}:${it.name}" }.toSet()
        val rightCookies = right.cookiesByHost.values.flatten().map { "${it.domain}:${it.name}" }.toSet()
        return SessionDiffSummary(
            leftTitle = leftTitle,
            rightTitle = rightTitle,
            addedHosts = (rightHosts - leftHosts).sorted().take(25),
            removedHosts = (leftHosts - rightHosts).sorted().take(25),
            addedEndpoints = (rightEps - leftEps).sorted().take(40),
            removedEndpoints = (leftEps - rightEps).sorted().take(40),
            addedMediaUrls = (rightMedia - leftMedia).sorted().take(25),
            removedMediaUrls = (leftMedia - rightMedia).sorted().take(25),
            addedCookies = (rightCookies - leftCookies).sorted().take(25),
            removedCookies = (leftCookies - rightCookies).sorted().take(25),
        )
    }
}
