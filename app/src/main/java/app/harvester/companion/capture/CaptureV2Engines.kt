package app.harvester.companion.capture

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// --- Section: RepeatingXorKeyDeriver ---

internal object RepeatingXorKeyDeriver {

    data class XorDerivationResult(
        val keyHex: String,
        val asciiPreview: String,
        val keyLength: Int,
        val note: String,
    )

    /**
     * Inspects 1 or 2 disguised media segment samples for repeating-key XOR masking over
     * 188-byte MPEG-TS packets (known plaintext sync byte 0x47 at every i * 188 boundary).
     */
    fun deriveFromSegments(sampleA: ByteArray, sampleB: ByteArray? = null): XorDerivationResult? {
        if (sampleA.size < 188 * 4) return null
        val syncByte = 0x47
        // Test candidate repeating key lengths 1..32
        for (keyLen in 1..32) {
            val derived = IntArray(keyLen) { -1 }
            var conflict = false
            var matchedSyncs = 0
            val maxPackets = (sampleA.size / 188).coerceAtMost(20)
            for (pkt in 0 until maxPackets) {
                val pos = pkt * 188
                val candidateKeyByte = (sampleA[pos].toInt() and 0xFF) xor syncByte
                val slot = pos % keyLen
                if (derived[slot] == -1) {
                    derived[slot] = candidateKeyByte
                } else if (derived[slot] != candidateKeyByte) {
                    conflict = true
                    break
                }
                matchedSyncs++
            }
            if (conflict || matchedSyncs < 4) continue

            // Cross-verify against 2nd segment sample if available (also fills any missing slots when gcd(188, keyLen) > 1)
            var crossVerified = false
            if (sampleB != null && sampleB.size >= 188 * 4) {
                val maxPktB = (sampleB.size / 188).coerceAtMost(20)
                for (pkt in 0 until maxPktB) {
                    val pos = pkt * 188
                    val kb = (sampleB[pos].toInt() and 0xFF) xor syncByte
                    val slot = pos % keyLen
                    if (derived[slot] == -1) {
                        derived[slot] = kb
                    } else if (derived[slot] != kb) {
                        conflict = true
                        break
                    }
                }
                if (conflict) continue
                crossVerified = true
            }

            // Skip all-zero key (unmasked standard TS)
            val nonMissing = derived.filter { it >= 0 }
            if (nonMissing.isEmpty() || nonMissing.all { it == 0 }) continue

            // Require at least half of key positions known (exact for odd lengths & lengths 1,2,4)
            val knownCount = derived.count { it >= 0 }
            if (knownCount == keyLen || (keyLen <= 8 && knownCount >= keyLen / 2)) {
                val hex = derived.joinToString("") { if (it >= 0) "%02x".format(it) else "??" }
                val ascii = derived.joinToString("") { b ->
                    if (b in 32..126) b.toChar().toString() else "."
                }
                val note = buildString {
                    append("Derived $keyLen-byte repeating XOR mask from $matchedSyncs MPEG-TS 0x47 sync boundaries")
                    if (crossVerified) append(" (cross-verified on 2 segments)")
                    if (knownCount < keyLen) append(" ($knownCount/$keyLen bytes observed)")
                }
                return XorDerivationResult(hex, ascii, keyLen, note)
            }
        }
        return null
    }
}

// --- Section: SplitManifestAndSubNormalizer ---

internal object SplitManifestAndSubNormalizer {

    private val LANG_MAP = mapOf(
        "en" to "en", "eng" to "en", "english" to "en",
        "es" to "es", "spa" to "es", "spanish" to "es", "espanol" to "es", "latino" to "es",
        "fr" to "fr", "fre" to "fr", "fra" to "fr", "french" to "fr",
        "de" to "de", "ger" to "de", "deu" to "de", "german" to "de",
        "it" to "it", "ita" to "it", "italian" to "it",
        "pt" to "pt", "por" to "pt", "portuguese" to "pt", "brazilian" to "pt-BR", "pt-br" to "pt-BR",
        "ja" to "ja", "jpn" to "ja", "japanese" to "ja",
        "ko" to "ko", "kor" to "ko", "korean" to "ko",
        "zh" to "zh", "zho" to "zh", "chi" to "zh", "chinese" to "zh",
        "ar" to "ar", "ara" to "ar", "arabic" to "ar",
        "hi" to "hi", "hin" to "hi", "hindi" to "hi",
        "bn" to "bn", "ben" to "bn", "bengali" to "bn", "bangla" to "bn",
        "ru" to "ru", "rus" to "ru", "russian" to "ru",
        "tr" to "tr", "tur" to "tr", "turkish" to "tr",
        "id" to "id", "ind" to "id", "indonesian" to "id",
        "vi" to "vi", "vie" to "vi", "vietnamese" to "vi",
        "th" to "th", "tha" to "th", "thai" to "th",
        "pl" to "pl", "pol" to "pl", "polish" to "pl",
        "nl" to "nl", "nld" to "nl", "dut" to "nl", "dutch" to "nl",
    )

    fun normalizeLanguage(rawLang: String, label: String, url: String): String {
        val candidates = listOf(
            rawLang.trim().lowercase(),
            label.trim().lowercase().substringBefore(' ').substringBefore('-').substringBefore('('),
        )
        for (c in candidates) {
            if (c.isBlank()) continue
            LANG_MAP[c]?.let { return it }
            LANG_MAP[c.substringBefore('-').substringBefore('_')]?.let { return it }
        }
        val path = url.substringBefore('?').lowercase()
        val tokenRe = Regex("""[._/-]([a-z]{2,3})(?:[._/-](?:sdh|cc|forced))?\.(?:vtt|srt|ass|ssa|ttml)$""")
        tokenRe.find(path)?.groupValues?.get(1)?.let { tok ->
            LANG_MAP[tok]?.let { return it }
        }
        for ((k, v) in LANG_MAP) {
            if (k.length >= 4 && (label.contains(k, true) || path.contains(k, true))) return v
        }
        return rawLang.trim().lowercase().take(8)
    }

    fun detectSplitPairs(
        mediaItems: List<CapturedMediaItem>,
        spool: CaptureDiskSpool?,
    ): List<SplitManifestPair> {
        val pairs = linkedMapOf<String, SplitManifestPair>()
        val attrRe = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")
        mediaItems.filter { it.kind == "HLS" && it.manifestBlobId != null }.forEach { item ->
            val body = spool?.readUtf8(item.manifestBlobId, 120_000).orEmpty()
            if (body.isBlank()) return@forEach
            val audioTracks = mutableListOf<Triple<String, String, String>>() // uri, lang, name
            body.lines().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) && line.contains("TYPE=AUDIO", true)) {
                    val attrs = linkedMapOf<String, String>()
                    attrRe.findAll(line.substringAfter(':')).forEach { m ->
                        attrs[m.groupValues[1].uppercase()] = (m.groupValues[3].ifEmpty { m.groupValues[4] }).trim()
                    }
                    val uri = attrs["URI"].orEmpty()
                    if (uri.isNotBlank()) {
                        audioTracks.add(
                            Triple(
                                CaptureAnalyzer.resolveUrl(item.url, uri),
                                attrs["LANGUAGE"].orEmpty(),
                                attrs["NAME"].orEmpty(),
                            ),
                        )
                    }
                }
            }
            val primaryVideo = item.variants.firstOrNull()?.url ?: item.url
            audioTracks.forEach { (audioUrl, lang, name) ->
                val key = "$primaryVideo|$audioUrl"
                pairs[key] = SplitManifestPair(
                    id = "pair_${key.hashCode()}",
                    host = item.host,
                    videoUrl = primaryVideo,
                    audioUrl = audioUrl,
                    audioLanguage = normalizeLanguage(lang, name, audioUrl).ifBlank { lang },
                    audioLabel = name.ifBlank { "Separate Audio Track" },
                    note = "Split HLS video + #EXT-X-MEDIA AUDIO track",
                )
            }
        }
        // Heuristic pairing for separate sibling audio/video playlists from same host
        val videoOnly = mediaItems.filter { it.kind == "HLS" && Regex("""video|v\d+|1080|720""", RegexOption.IGNORE_CASE).containsMatchIn(it.url) }
        val audioOnly = mediaItems.filter { it.kind == "HLS" && Regex("""audio|aac|a\d+|sound""", RegexOption.IGNORE_CASE).containsMatchIn(it.url) }
        for (v in videoOnly) {
            val matchAudio = audioOnly.firstOrNull { it.host == v.host && it.url != v.url } ?: continue
            val key = "${v.url}|${matchAudio.url}"
            pairs.putIfAbsent(
                key,
                SplitManifestPair(
                    id = "pair_${key.hashCode()}",
                    host = v.host,
                    videoUrl = v.url,
                    audioUrl = matchAudio.url,
                    audioLabel = "Matched Audio Playlist",
                    note = "Paired sibling video/audio playlists on ${v.host}",
                ),
            )
        }
        return pairs.values.take(30)
    }
}

// --- Section: EndpointClustererAndValueTracer ---

internal object EndpointClustererAndValueTracer {

    private val UUID_SEG_RE = Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""")
    private val HEX_SEG_RE = Regex("""^[0-9a-fA-F]{16,}$""")
    private val NUM_SEG_RE = Regex("""^\d+$""")
    private val LONG_TOKEN_SEG_RE = Regex("""^[A-Za-z0-9_-]{24,}$""")

    fun normalizeTemplatePath(url: String): String {
        val rawPath = runCatching { Uri.parse(url).path.orEmpty() }.getOrDefault("")
        if (rawPath.isBlank() || rawPath == "/") return "/"
        return rawPath.split('/').joinToString("/") { seg ->
            when {
                seg.isEmpty() -> ""
                NUM_SEG_RE.matches(seg) -> "{id}"
                UUID_SEG_RE.matches(seg) -> "{uuid}"
                HEX_SEG_RE.matches(seg) -> "{hash}"
                LONG_TOKEN_SEG_RE.matches(seg) -> "{token}"
                else -> seg
            }
        }
    }

    fun clusterEndpoints(entries: List<CapturedNetworkEntry>): List<EndpointCluster> {
        val grouped = linkedMapOf<String, MutableList<CapturedNetworkEntry>>()
        entries.forEach { e ->
            val tpl = normalizeTemplatePath(e.url)
            val key = "${e.method}|${e.host}|$tpl"
            grouped.getOrPut(key) { mutableListOf() }.add(e)
        }
        return grouped.entries.map { (k, list) ->
            val parts = k.split('|', limit = 3)
            EndpointCluster(
                method = parts[0],
                host = parts[1],
                templatePath = parts[2],
                hitCount = list.sumOf { it.hitCount },
                statuses = list.map { it.statusCode }.distinct().sorted(),
                sampleEntryId = list.first().id,
                sampleUrl = list.first().url,
            )
        }.sortedByDescending { it.hitCount }.take(120)
    }

    suspend fun traceValue(
        query: String,
        state: CaptureSessionState,
        spool: CaptureDiskSpool?,
    ): List<ValueTraceHit> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.length < 2) return@withContext emptyList()
        val hits = mutableListOf<ValueTraceHit>()
        val maxHits = 80

        // 1. Network entries: URL, headers, request body, and spooled JSON/text response body
        for (e in state.networkEntries) {
            if (hits.size >= maxHits) break
            if (e.url.contains(needle, true)) {
                hits.add(ValueTraceHit("Header", "${e.method} ${e.host} (URL)", "", e.url.take(180), e.id))
            }
            e.reqHeaders.forEach { (k, v) ->
                if (hits.size < maxHits && (k.contains(needle, true) || v.contains(needle, true))) {
                    hits.add(ValueTraceHit("Header", "Req ${e.host} · $k", "", "$k: ${v.take(160)}", e.id))
                }
            }
            e.resHeaders.forEach { (k, v) ->
                if (hits.size < maxHits && (k.contains(needle, true) || v.contains(needle, true))) {
                    hits.add(ValueTraceHit("Header", "Res ${e.host} · $k", "", "$k: ${v.take(160)}", e.id))
                }
            }
            if (hits.size < maxHits && e.bodyEncoding == "utf8" && e.bodyBlobId != null) {
                val text = spool?.readUtf8(e.bodyBlobId, 160_000).orEmpty()
                if (text.contains(needle, true)) {
                    val trimmed = text.trimStart()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        val before = hits.size
                        searchJsonPaths(trimmed, needle, hits, maxHits, "${e.method} ${e.host}${normalizeTemplatePath(e.url)}", e.id)
                        if (hits.size == before) {
                            hits.add(ValueTraceHit("Body", "${e.method} ${e.host}", "", extractSnippet(text, needle), e.id))
                        }
                    } else {
                        hits.add(ValueTraceHit("Body", "${e.method} ${e.host}${normalizeTemplatePath(e.url)}", "", extractSnippet(text, needle), e.id))
                    }
                }
            }
        }

        // 2. Cookies
        state.cookiesByHost.forEach { (host, list) ->
            list.forEach { c ->
                if (hits.size < maxHits && (c.name.contains(needle, true) || c.value.contains(needle, true))) {
                    hits.add(ValueTraceHit("Cookie", "$host · ${c.name}", "", "${c.name}=${c.value.take(140)}"))
                }
            }
        }

        // 3. Runtime Hooks (postMessage, JSON.parse, crypto, atob, TextDecoder, WS)
        state.hookEvents.forEach { h ->
            if (hits.size >= maxHits) return@forEach
            val body = if (h.blobId != null) spool?.readUtf8(h.blobId, 60_000).orEmpty() else h.preview
            val target = if (body.contains(needle, true)) body else h.preview
            if (target.contains(needle, true)) {
                hits.add(ValueTraceHit("Hook", "[${h.category}] ${h.summary}", "", extractSnippet(target, needle)))
            }
        }

        // 4. DOM snapshots (localStorage, sessionStorage, IndexedDB, Forms, data-* attrs)
        state.domSnapshots.forEach { d ->
            if (hits.size >= maxHits) return@forEach
            d.localStorage.forEach { (k, v) ->
                if (hits.size < maxHits && (k.contains(needle, true) || v.contains(needle, true))) {
                    hits.add(ValueTraceHit("Storage", "localStorage · ${d.origin}", "$.$k", "$k = ${v.take(140)}"))
                }
            }
            d.sessionStorage.forEach { (k, v) ->
                if (hits.size < maxHits && (k.contains(needle, true) || v.contains(needle, true))) {
                    hits.add(ValueTraceHit("Storage", "sessionStorage · ${d.origin}", "$.$k", "$k = ${v.take(140)}"))
                }
            }
            d.indexedDb.forEach { (dbName, stores) ->
                stores.forEach { (store, rows) ->
                    rows.forEach { row ->
                        if (hits.size < maxHits && row.contains(needle, true)) {
                            hits.add(ValueTraceHit("IndexedDB", "$dbName/$store", "", extractSnippet(row, needle)))
                        }
                    }
                }
            }
            d.forms.forEach { f ->
                f.hiddenInputs.forEach { (k, v) ->
                    if (hits.size < maxHits && (k.contains(needle, true) || v.contains(needle, true))) {
                        hits.add(ValueTraceHit("DOM", "Form ${f.method} ${f.action.take(50)}", "input[name=$k]", "$k=${v.take(120)}"))
                    }
                }
            }
            d.dataAttributes.forEach { da ->
                da.attrs.forEach { (k, v) ->
                    if (hits.size < maxHits && (k.contains(needle, true) || v.contains(needle, true))) {
                        hits.add(ValueTraceHit("DOM", "<${da.tag}> $k", "[${k}]", "$k=${v.take(120)}"))
                    }
                }
            }
        }
        hits
    }

    private fun searchJsonPaths(
        rawJson: String,
        needle: String,
        out: MutableList<ValueTraceHit>,
        maxHits: Int,
        location: String,
        entryId: String,
    ) {
        fun walk(node: Any?, path: String, depth: Int) {
            if (out.size >= maxHits || depth > 12 || node == null) return
            when (node) {
                is JSONObject -> {
                    val keys = node.keys()
                    while (keys.hasNext() && out.size < maxHits) {
                        val k = keys.next()
                        val childPath = "$path.$k"
                        val v = node.opt(k)
                        if (k.contains(needle, true)) {
                            out.add(ValueTraceHit("JSON", location, childPath, "$k: ${(v?.toString() ?: "null").take(140)}", entryId))
                        }
                        walk(v, childPath, depth + 1)
                    }
                }
                is JSONArray -> {
                    val lim = node.length().coerceAtMost(80)
                    for (i in 0 until lim) {
                        if (out.size >= maxHits) break
                        walk(node.opt(i), "$path[$i]", depth + 1)
                    }
                }
                else -> {
                    val s = node.toString()
                    if (s.contains(needle, true)) {
                        out.add(ValueTraceHit("JSON", location, path, extractSnippet(s, needle), entryId))
                    }
                }
            }
        }
        runCatching {
            val root: Any = if (rawJson.startsWith("[")) JSONArray(rawJson) else JSONObject(rawJson)
            walk(root, "$", 0)
        }
    }

    private fun extractSnippet(text: String, needle: String): String {
        val idx = text.indexOf(needle, ignoreCase = true)
        if (idx < 0) return text.take(160)
        val start = (idx - 48).coerceAtLeast(0)
        val end = (idx + needle.length + 96).coerceAtMost(text.length)
        return text.substring(start, end).replace('\n', ' ').trim()
    }
}
