package app.harvester.companion.capture

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

// --- Section: CaptureIngestionMapper ---

/**
 * Pure JSON-to-model mapping helpers for GeckoView `uh_capture` extension messages.
 */
internal object CaptureIngestionMapper {

    data class HookIngestionResult(
        val event: CapturedHookEvent,
        val mediaItems: List<CapturedMediaItem> = emptyList(),
        val subtitleTracks: List<CapturedSubtitleTrack> = emptyList(),
    )

    data class DomIngestionResult(
        val snapshot: CapturedDomSnapshot,
        val subtitleTracks: List<CapturedSubtitleTrack>,
    )

    fun mapHookEvent(
        id: String,
        category: String,
        pageUrl: String,
        isPrivate: Boolean,
        payload: JSONObject,
        spool: CaptureDiskSpool?,
    ): HookIngestionResult {
        var blobId: String? = null
        val meta = linkedMapOf<String, String>()
        var summary = category
        var preview = ""
        val extraMedia = mutableListOf<CapturedMediaItem>()
        val extraSubs = mutableListOf<CapturedSubtitleTrack>()

        when (category) {
            "websocket" -> {
                val ev = payload.optString("event")
                val wsUrl = payload.optString("url")
                meta["event"] = ev
                meta["url"] = wsUrl
                summary = "WS $ev · ${CaptureAnalyzer.extractHost(wsUrl)}"
                val data = payload.optString("data", wsUrl)
                preview = data.take(400)
                if (data.length > 400) blobId = spool?.writeUtf8(data, "txt")
            }
            "crypto" -> {
                val op = payload.optString("op")
                val algo = payload.optString("algo")
                val keyHex = payload.optString("keyHex")
                val ivHex = payload.optString("ivHex")
                val txt = payload.optString("textPreview")
                meta["op"] = op
                meta["algo"] = algo
                if (keyHex.isNotBlank()) meta["keyHex"] = keyHex
                if (ivHex.isNotBlank()) meta["ivHex"] = ivHex
                summary = "crypto.$op ($algo)"
                preview = txt.ifBlank { "key=${keyHex.take(48)} iv=${ivHex.take(32)}" }.take(400)
                if (txt.length > 400) blobId = spool?.writeUtf8(txt, "txt")
            }
            "wasm_blob" -> {
                val b64 = payload.optString("base64")
                val byteLen = payload.optInt("byteLength", 0)
                if (b64.isNotBlank()) {
                    val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) blobId = spool?.writeBytes(bytes, "wasm")
                }
                meta["source"] = payload.optString("source")
                meta["bytes"] = byteLen.toString()
                summary = "WASM Binary (${byteLen / 1024} KB)"
                preview = "magic=${payload.optString("magicHex")} · ${payload.optString("source")}"
            }
            "wasm_call", "wasm_memory" -> {
                val arr = payload.optJSONArray("exports") ?: payload.optJSONArray("strings")
                val joined = jsonArrayToStrings(arr).take(25).joinToString(", ")
                summary = if (category == "wasm_call") "WASM Exports" else "WASM Memory Strings"
                preview = joined.take(400)
                if (joined.length > 400) blobId = spool?.writeUtf8(joined, "txt")
            }
            "postmessage" -> {
                val dir = payload.optString("direction", "recv")
                val orig = payload.optString("origin").ifBlank { payload.optString("targetOrigin") }
                val data = payload.optString("data")
                meta["direction"] = dir
                if (orig.isNotBlank()) meta["origin"] = orig
                summary = "postMessage ($dir) · ${CaptureAnalyzer.extractHost(orig).ifBlank { orig.take(28) }}"
                preview = data.take(400)
                if (data.length > 400) blobId = spool?.writeUtf8(data, "json")
            }
            "json_parse" -> {
                val data = payload.optString("data")
                val stack = payload.optString("stack")
                if (stack.isNotBlank()) meta["stack"] = stack
                summary = "JSON.parse Decrypted Payload (${payload.optInt("length", data.length)} chars)"
                preview = data.take(400)
                if (data.length > 400) blobId = spool?.writeUtf8(data, "json")
            }
            "blob_download" -> {
                val href = payload.optString("href")
                val fname = payload.optString("filename")
                val mime = payload.optString("mime")
                meta["href"] = href
                if (fname.isNotBlank()) meta["filename"] = fname
                if (mime.isNotBlank()) meta["mime"] = mime
                summary = "Blob/Anchor Download · ${fname.ifBlank { mime.ifBlank { "file" } }}"
                preview = payload.optString("preview").ifBlank { href }.take(400)
            }
            "atob", "textdecoder" -> {
                val data = payload.optString("data")
                summary = if (category == "atob") "atob() Decoded (${data.length} chars)" else "TextDecoder (${data.length} chars)"
                preview = data.take(400)
                if (data.length > 400) blobId = spool?.writeUtf8(data, "txt")
            }
            "eval_unpack" -> {
                val code = payload.optString("code")
                summary = "Dynamic eval() (${code.length} chars)"
                preview = code.take(400)
                if (code.isNotEmpty()) blobId = spool?.writeUtf8(code, "js")
            }
            "worker", "service_worker" -> {
                val u = payload.optString("url")
                val src = payload.optString("blobSource")
                meta["url"] = u
                summary = "${if (category == "worker") "Worker" else "ServiceWorker"} · ${u.substringAfterLast('/').take(40)}"
                preview = src.ifBlank { u }.take(400)
                if (src.isNotEmpty()) blobId = spool?.writeUtf8(src, "js")
            }
            "mse_eme" -> {
                val ev = payload.optString("event")
                meta["event"] = ev
                summary = "Media / EME ($ev)"
                preview = payload.toString().take(400)
                if (ev == "eme_pssh" || ev == "eme_key_system") {
                    extraMedia.add(
                        CapturedMediaItem(
                            id = "eme_${pageUrl.hashCode()}_$ev",
                            url = pageUrl,
                            host = CaptureAnalyzer.extractHost(pageUrl),
                            kind = "DRM_SIGNAL",
                            sourceEntryId = null,
                            referer = pageUrl,
                            origin = "",
                            drmKeySystem = payload.optString("keySystem"),
                            psshBase64 = payload.optString("psshBase64"),
                        ),
                    )
                } else if (ev == "blob_manifest") {
                    val data = payload.optString("data")
                    val bId = spool?.writeUtf8(data, "m3u8")
                    blobId = bId
                    if (data.trimStart().startsWith("#EXTM3U")) {
                        val (item, subs) = CaptureAnalyzer.parseHlsManifest(pageUrl, data, null, pageUrl, "", bId)
                        extraMedia.add(item.copy(kind = "BLOB_MANIFEST"))
                        extraSubs.addAll(normalizeSubs(subs))
                    }
                }
            }
            else -> {
                summary = category
                preview = payload.toString().take(360)
            }
        }

        val event = CapturedHookEvent(
            id = id,
            timestampMs = System.currentTimeMillis(),
            category = category,
            pageUrl = pageUrl,
            summary = summary,
            preview = preview,
            metadata = meta,
            blobId = blobId,
            isPrivate = isPrivate,
        )
        return HookIngestionResult(event, extraMedia, extraSubs)
    }

    fun mapDomSnapshot(
        id: String,
        snap: JSONObject,
        fallbackPageUrl: String,
        isPrivate: Boolean,
        spool: CaptureDiskSpool?,
    ): DomIngestionResult? {
        val url = snap.optString("url", fallbackPageUrl)
        if (url.isBlank()) return null

        val rawBlobId = spool?.writeUtf8(snap.toString(2), "json")
        val iframes = mutableListOf<String>()
        snap.optJSONArray("iframes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val src = arr.optJSONObject(i)?.optString("src").orEmpty()
                if (src.isNotBlank()) iframes.add(src)
            }
        }
        val mediaEls = mutableListOf<String>()
        val domSubs = mutableListOf<CapturedSubtitleTrack>()
        snap.optJSONArray("mediaElements")?.let { arr ->
            for (i in 0 until arr.length()) {
                val el = arr.optJSONObject(i) ?: continue
                val src = el.optString("src")
                if (src.isNotBlank()) mediaEls.add(src)
                el.optJSONArray("sources")?.let { sArr ->
                    for (j in 0 until sArr.length()) {
                        val sUrl = sArr.optJSONObject(j)?.optString("src").orEmpty()
                        if (sUrl.isNotBlank()) mediaEls.add(sUrl)
                    }
                }
                el.optJSONArray("tracks")?.let { tArr ->
                    for (j in 0 until tArr.length()) {
                        val t = tArr.optJSONObject(j) ?: continue
                        val tUrl = t.optString("src")
                        if (tUrl.isNotBlank()) {
                            val rawLang = t.optString("srclang")
                            val label = t.optString("label")
                            domSubs.add(
                                CapturedSubtitleTrack(
                                    id = "sub_${tUrl.hashCode()}",
                                    url = tUrl,
                                    format = CaptureAnalyzer.guessSubtitleFormat(tUrl),
                                    language = rawLang,
                                    normalizedLang = SplitManifestAndSubNormalizer.normalizeLanguage(rawLang, label, tUrl),
                                    label = label,
                                    source = "dom",
                                ),
                            )
                        }
                    }
                }
            }
        }
        val downloads = mutableListOf<Pair<String, String>>()
        val classifiedDownloads = mutableListOf<DownloadLinkItem>()
        snap.optJSONArray("downloadLinks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                val href = d.optString("href")
                val text = d.optString("text")
                if (href.isNotBlank()) {
                    downloads.add(href to text)
                    classifiedDownloads.add(DownloadLinkItem(href, text, d.optString("category", "direct")))
                }
            }
        }
        val forms = buildList {
            snap.optJSONArray("forms")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val f = arr.optJSONObject(i) ?: continue
                    add(
                        FormCapture(
                            action = f.optString("action"),
                            method = f.optString("method", "GET"),
                            id = f.optString("id"),
                            hiddenInputs = jsonObjectToMap(f.optJSONObject("hiddenInputs")),
                            inputNames = jsonArrayToStrings(f.optJSONArray("inputNames")),
                        ),
                    )
                }
            }
        }
        val dataAttrs = buildList {
            snap.optJSONArray("dataAttributes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val da = arr.optJSONObject(i) ?: continue
                    val attrMap = jsonObjectToMap(da.optJSONObject("attrs"))
                    if (attrMap.isNotEmpty()) {
                        add(DataAttrHit(da.optString("tag"), da.optString("text"), attrMap))
                    }
                }
            }
        }
        val indexedDb = parseNestedStringListMap(snap.optJSONObject("indexedDb"))
        val cacheStorage = parseStringListMap(snap.optJSONObject("cacheStorage"))

        val configs = snap.optJSONObject("configs")
        val players = mutableListOf<String>()
        configs?.optJSONArray("players")?.let { pArr ->
            for (i in 0 until pArr.length()) {
                val name = pArr.optJSONObject(i)?.optString("name").orEmpty()
                if (name.isNotBlank()) players.add(name)
            }
        }
        val inlineMedia = jsonArrayToStrings(configs?.optJSONArray("inlineMediaUrls"))

        val item = CapturedDomSnapshot(
            id = id,
            timestampMs = snap.optLong("capturedAt", System.currentTimeMillis()),
            url = url,
            title = snap.optString("title"),
            origin = snap.optString("origin"),
            referrer = snap.optString("referrer"),
            iframeUrls = iframes.distinct(),
            mediaElementUrls = mediaEls.distinct(),
            downloadLinks = downloads.distinctBy { it.first },
            localStorage = jsonObjectToMap(snap.optJSONObject("localStorage")),
            sessionStorage = jsonObjectToMap(snap.optJSONObject("sessionStorage")),
            playersDetected = players.distinct(),
            inlineMediaUrls = inlineMedia.distinct(),
            rawSnapshotBlobId = rawBlobId,
            isPrivate = isPrivate,
            forms = forms,
            countdownHints = jsonArrayToStrings(snap.optJSONArray("countdownHints")),
            dataAttributes = dataAttrs,
            classifiedDownloads = classifiedDownloads.distinctBy { it.href },
            indexedDb = indexedDb,
            cacheStorage = cacheStorage,
        )
        return DomIngestionResult(item, domSubs)
    }

    fun mapJourneyEvent(id: String, json: JSONObject): JourneyNode? {
        val kind = json.optString("kind").trim().uppercase()
        val toUrl = json.optString("toUrl").trim()
        val fromUrl = json.optString("fromUrl").trim()
        if (kind.isBlank() || (toUrl.isBlank() && fromUrl.isBlank())) return null
        return JourneyNode(
            id = id,
            timestampMs = json.optLong("timestamp", System.currentTimeMillis()),
            kind = kind,
            fromUrl = fromUrl,
            toUrl = toUrl,
            statusCode = json.optInt("statusCode", 0),
            frameId = json.optInt("frameId", 0),
            parentFrameId = json.optInt("parentFrameId", -1),
            detail = json.optString("detail"),
        )
    }

    fun mapPickedSelector(id: String, json: JSONObject): PickedSelector? {
        val selObj = json.optJSONObject("selector") ?: return null
        val css = selObj.optString("cssSelector").trim()
        if (css.isBlank()) return null
        return PickedSelector(
            id = id,
            cssSelector = css,
            role = selObj.optString("role", "Custom").ifBlank { "Custom" },
            matchCount = selObj.optInt("matchCount", 1),
            sampleText = selObj.optString("sampleText"),
            sampleAttr = selObj.optString("sampleAttr"),
            pageUrl = selObj.optString("pageUrl", json.optString("pageUrl")),
        )
    }

    fun normalizeSubs(subs: List<CapturedSubtitleTrack>): List<CapturedSubtitleTrack> =
        subs.map { s ->
            if (s.normalizedLang.isNotBlank()) s
            else s.copy(normalizedLang = SplitManifestAndSubNormalizer.normalizeLanguage(s.language, s.label, s.url))
        }

    fun jsonObjectToMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = linkedMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.optString(k)
        }
        return out
    }

    fun jsonArrayToStrings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) add(s)
            }
        }
    }

    fun parseRedirects(arr: JSONArray?): List<CapturedRedirectHop> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(CapturedRedirectHop(o.optString("from"), o.optString("to"), o.optInt("statusCode", 302)))
            }
        }
    }

    private fun parseStringListMap(obj: JSONObject?): Map<String, List<String>> {
        if (obj == null) return emptyMap()
        val out = linkedMapOf<String, List<String>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = jsonArrayToStrings(obj.optJSONArray(k))
        }
        return out
    }

    private fun parseNestedStringListMap(obj: JSONObject?): Map<String, Map<String, List<String>>> {
        if (obj == null) return emptyMap()
        val out = linkedMapOf<String, Map<String, List<String>>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = parseStringListMap(obj.optJSONObject(k))
        }
        return out
    }

    fun guessExtForBlob(url: String, contentType: String): String {
        val ct = contentType.lowercase()
        return when {
            ct.contains("javascript") || url.substringBefore('?').endsWith(".js", true) -> "js"
            ct.contains("json") -> "json"
            ct.contains("mpegurl") || url.contains(".m3u8", true) -> "m3u8"
            ct.contains("dash+xml") || url.contains(".mpd", true) -> "mpd"
            ct.contains("wasm") || url.contains(".wasm", true) -> "wasm"
            ct.contains("vtt") || url.contains(".vtt", true) -> "vtt"
            url.contains(".srt", true) -> "srt"
            ct.contains("html") -> "html"
            else -> "txt"
        }
    }
}
