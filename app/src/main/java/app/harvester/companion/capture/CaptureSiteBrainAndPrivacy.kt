package app.harvester.companion.capture

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.util.Locale

// --- Section: SiteBrainModels ---

data class BrainChecklistItem(
    val id: String,
    val title: String,
    val collected: Boolean,
    val count: Int,
    val detail: String,
    val nextStep: String,
)

data class SiteBrainReport(
    val archetypeId: String,
    val archetypeLabel: String,
    val primaryHost: String,
    val rulebookVersion: String,
    val detectedPlayers: List<String>,
    val detectedCdns: List<String>,
    val detectedHosters: List<String>,
    val detectedWafs: List<String>,
    val detectedSubServers: List<String>,
    val serverMirrors: List<String>,
    val audioStreamsCount: Int,
    val subtitleLanguages: List<String>,
    val downloadLinksCount: Int,
    val checklist: List<BrainChecklistItem>,
    val collectedCount: Int,
    val totalCount: Int,
    val progressPercent: Int,
    val nextStepHint: String,
)

// --- Section: CaptureSiteBrain ---

internal object CaptureSiteBrain {

    private data class PatternRule(val name: String, val patterns: List<String>)
    private data class CdnRule(val name: String, val hosts: List<String>, val headers: List<String>)

    private data class LoadedRulebook(
        val version: String,
        val players: List<PatternRule>,
        val cdns: List<CdnRule>,
        val hosters: List<PatternRule>,
        val wafs: List<PatternRule>,
        val subProviders: List<PatternRule>,
    )

    @Volatile
    private var cachedRulebook: LoadedRulebook? = null

    private fun getRulebook(ctx: Context?): LoadedRulebook {
        cachedRulebook?.let { return it }
        val loaded = runCatching {
            val raw = ctx?.assets?.open("uh_site_intel_rules.json")?.bufferedReader()?.use { it.readText() }
                ?: return@runCatching null
            val j = JSONObject(raw)
            fun parsePatternList(key: String, field: String): List<PatternRule> {
                val arr = j.optJSONArray(key) ?: return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("name").trim()
                        val pArr = o.optJSONArray(field) ?: continue
                        val pats = buildList {
                            for (k in 0 until pArr.length()) {
                                val s = pArr.optString(k).trim().lowercase(Locale.ROOT)
                                if (s.isNotEmpty()) add(s)
                            }
                        }
                        if (name.isNotEmpty() && pats.isNotEmpty()) add(PatternRule(name, pats))
                    }
                }
            }
            val cdnsArr = j.optJSONArray("cdns")
            val cdns = buildList {
                if (cdnsArr != null) {
                    for (i in 0 until cdnsArr.length()) {
                        val o = cdnsArr.optJSONObject(i) ?: continue
                        val name = o.optString("name").trim()
                        val hosts = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("hosts")).map { it.lowercase(Locale.ROOT) }
                        val headers = CaptureIngestionMapper.jsonArrayToStrings(o.optJSONArray("headers")).map { it.lowercase(Locale.ROOT) }
                        if (name.isNotEmpty()) add(CdnRule(name, hosts, headers))
                    }
                }
            }
            LoadedRulebook(
                version = j.optString("rulebookVersion", "2026.12"),
                players = parsePatternList("players", "patterns"),
                cdns = cdns,
                hosters = parsePatternList("hosters", "domains"),
                wafs = parsePatternList("wafs", "signals"),
                subProviders = parsePatternList("subtitleProviders", "patterns"),
            )
        }.getOrNull() ?: LoadedRulebook("builtin", emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        cachedRulebook = loaded
        return loaded
    }

    fun analyze(ctx: Context?, state: CaptureSessionState): SiteBrainReport {
        val rules = getRulebook(ctx)
        val primaryHost = state.domSnapshots.firstOrNull()?.url?.let { CaptureAnalyzer.extractHost(it) }
            ?.takeIf { it.isNotBlank() }
            ?: state.networkEntries.firstOrNull { "Page" in it.tags }?.host
            ?: state.networkEntries.firstOrNull()?.host.orEmpty()

        val allUrlsLower = buildList {
            state.networkEntries.forEach { add(it.url.lowercase(Locale.ROOT)) }
            state.mediaItems.forEach { add(it.url.lowercase(Locale.ROOT)) }
            state.subtitleTracks.forEach { add(it.url.lowercase(Locale.ROOT)) }
            state.domSnapshots.forEach { snap ->
                snap.iframeUrls.forEach { add(it.lowercase(Locale.ROOT)) }
                snap.classifiedDownloads.forEach { add(it.href.lowercase(Locale.ROOT)) }
                snap.downloadLinks.forEach { add(it.first.lowercase(Locale.ROOT)) }
            }
        }
        val allHostsLower = buildSet {
            state.networkEntries.forEach { if (it.host.isNotBlank()) add(it.host.lowercase(Locale.ROOT)) }
            state.mediaItems.forEach { if (it.host.isNotBlank()) add(it.host.lowercase(Locale.ROOT)) }
            state.domSnapshots.forEach { snap ->
                snap.iframeUrls.forEach { u -> CaptureAnalyzer.extractHost(u).takeIf { it.isNotBlank() }?.let(::add) }
                snap.classifiedDownloads.forEach { d -> CaptureAnalyzer.extractHost(d.href).takeIf { it.isNotBlank() }?.let(::add) }
            }
        }
        val allResHeaderNames = buildSet {
            state.networkEntries.forEach { e ->
                e.resHeaders.keys.forEach { add(it.lowercase(Locale.ROOT)) }
            }
        }
        val allAntiBotText = buildString {
            state.networkEntries.forEach { e ->
                e.antiBotSignals.forEach { append(it.lowercase(Locale.ROOT)).append(' ') }
                e.resHeaders["server"]?.let { append(it.lowercase(Locale.ROOT)).append(' ') }
            }
            state.cookiesByHost.values.flatten().forEach { append(it.name.lowercase(Locale.ROOT)).append(' ') }
        }

        // 1. Detect Players
        val players = linkedSetOf<String>()
        state.domSnapshots.forEach { it.playersDetected.forEach(players::add) }
        rules.players.forEach { rule ->
            if (allUrlsLower.any { u -> rule.patterns.any { p -> u.contains(p) } }) players.add(rule.name)
        }

        // 2. Detect CDNs
        val cdns = linkedSetOf<String>()
        rules.cdns.forEach { rule ->
            val hostHit = allHostsLower.any { h -> rule.hosts.any { p -> h == p || h.endsWith(".$p") || h.contains(p) } }
            val hdrHit = rule.headers.any { hPat -> allResHeaderNames.any { it.startsWith(hPat) } }
            if (hostHit || hdrHit) cdns.add(rule.name)
        }

        // 3. Detect File Hosters / Mirror Embeds
        val hosters = linkedSetOf<String>()
        state.domSnapshots.forEach { snap ->
            snap.classifiedDownloads.forEach { d ->
                if (d.category.startsWith("hoster:")) hosters.add(d.category.removePrefix("hoster:"))
            }
        }
        rules.hosters.forEach { rule ->
            if (allUrlsLower.any { u -> rule.patterns.any { dom -> u.contains(dom) } }) hosters.add(rule.name)
        }

        // 4. Detect WAF / Anti-Bot
        val wafs = linkedSetOf<String>()
        rules.wafs.forEach { rule ->
            if (rule.patterns.any { sig -> allAntiBotText.contains(sig) }) wafs.add(rule.name)
        }

        // 5. Detect Subtitle Servers & Languages
        val subServers = linkedSetOf<String>()
        val subUrlsLower = state.subtitleTracks.map { it.url.lowercase(Locale.ROOT) }
        rules.subProviders.forEach { rule ->
            if (subUrlsLower.any { u -> rule.patterns.any { p -> u.contains(p) } }) subServers.add(rule.name)
        }
        val subLangs = state.subtitleTracks
            .map { it.normalizedLang.ifBlank { it.language }.ifBlank { it.label }.ifBlank { it.format } }
            .distinct()
            .take(16)

        // 6. Multi-Server Mirrors & Multi-Audio detection
        val serverMirrors = linkedSetOf<String>()
        state.mediaItems.forEach { if (it.host.isNotBlank()) serverMirrors.add(it.host) }
        state.domSnapshots.forEach { snap ->
            snap.iframeUrls.forEach { u ->
                val h = CaptureAnalyzer.extractHost(u)
                if (h.isNotBlank() && h != primaryHost && !h.contains("google") && !h.contains("facebook") && !h.contains("disqus")) {
                    serverMirrors.add(h)
                }
            }
        }
        val audioVariantCount = state.mediaItems.sumOf { item ->
            item.variants.count { v ->
                v.mimeType.startsWith("audio/", true) ||
                    v.label.contains("audio", true) ||
                    v.codecs.contains("mp4a", true) && v.resolution.isBlank()
            }
        } + state.splitManifestPairs.size

        val downloadCount = state.networkEntries.count { "Download" in it.tags || it.isAttachmentDownload } +
            state.domSnapshots.sumOf { it.classifiedDownloads.size }
        val apiCount = state.networkEntries.count { "API" in it.tags }
        val scriptCount = state.networkEntries.count { "Script" in it.tags }
        val authCookieCount = state.cookiesByHost.values.flatten().count { it.isAuthOrChallenge }
        val hasCountdownOrForm = state.domSnapshots.any { it.countdownHints.isNotEmpty() || it.forms.isNotEmpty() }

        // 7. Classify Site Archetype
        val (archetypeId, archetypeLabel) = when {
            serverMirrors.size >= 2 && (state.mediaItems.isNotEmpty() || players.isNotEmpty()) ->
                "MULTI_SERVER_HUB" to "Multi-Server Streaming Hub"
            state.mediaItems.isNotEmpty() || players.isNotEmpty() || state.subtitleTracks.isNotEmpty() ->
                "STREAMING_PORTAL" to "Streaming Media Portal"
            hosters.isNotEmpty() || downloadCount >= 2 || hasCountdownOrForm ->
                "DOWNLOAD_HOSTER_CHAIN" to "Download & File-Hoster Chain"
            apiCount >= 4 ->
                "API_SPA" to "API-Driven Web App"
            state.networkEntries.isEmpty() && state.domSnapshots.isEmpty() ->
                "STANDBY" to "Ready to Inspect"
            else ->
                "GENERAL_WEB" to "Web Page & Resources"
        }

        // 8. Build Context-Aware Collected vs Missing Checklist
        val checklist = buildList {
            add(
                BrainChecklistItem(
                    id = "page_dom",
                    title = "Page & DOM Structure",
                    collected = state.domSnapshots.isNotEmpty() || state.networkEntries.any { "Page" in it.tags },
                    count = state.domSnapshots.size.coerceAtLeast(state.networkEntries.count { "Page" in it.tags }),
                    detail = if (state.domSnapshots.isNotEmpty()) "${state.domSnapshots.size} DOM snapshots captured" else "Page headers seen",
                    nextStep = "Open target page or tap Snapshot to inspect DOM, iframes & storage",
                )
            )
            if (archetypeId == "STREAMING_PORTAL" || archetypeId == "MULTI_SERVER_HUB") {
                add(
                    BrainChecklistItem(
                        id = "streams",
                        title = "Video Streams (HLS / DASH / MP4)",
                        collected = state.mediaItems.isNotEmpty(),
                        count = state.mediaItems.size,
                        detail = if (state.mediaItems.isNotEmpty()) "${state.mediaItems.size} streams across ${serverMirrors.size.coerceAtLeast(1)} server(s)" else "Waiting for playback",
                        nextStep = "Press Play on the video player to capture the manifest & stream URL",
                    )
                )
                add(
                    BrainChecklistItem(
                        id = "servers",
                        title = "Alternate Servers & Mirrors",
                        collected = serverMirrors.size >= 2,
                        count = serverMirrors.size,
                        detail = if (serverMirrors.size >= 2) "${serverMirrors.size} mirrors: ${serverMirrors.take(3).joinToString(", ")}" else "${serverMirrors.size} server seen so far",
                        nextStep = "Switch server/mirror buttons on the page to capture backup stream hosts",
                    )
                )
                add(
                    BrainChecklistItem(
                        id = "subtitles",
                        title = "Subtitle Tracks & Servers",
                        collected = state.subtitleTracks.isNotEmpty(),
                        count = state.subtitleTracks.size,
                        detail = if (state.subtitleTracks.isNotEmpty()) "${state.subtitleTracks.size} tracks (${subLangs.take(4).joinToString(", ")})" else "No subtitle requests yet",
                        nextStep = "Open CC / Subtitles inside the player and toggle a language track",
                    )
                )
                add(
                    BrainChecklistItem(
                        id = "audio",
                        title = "Multi-Audio / Quality Variants",
                        collected = audioVariantCount > 0 || state.mediaItems.any { it.variants.size >= 2 },
                        count = audioVariantCount.coerceAtLeast(state.mediaItems.sumOf { it.variants.size }),
                        detail = if (audioVariantCount > 0) "$audioVariantCount audio/split tracks mapped" else "${state.mediaItems.sumOf { it.variants.size }} quality variants",
                        nextStep = "Change Audio language or Video Quality (1080p/720p) to capture all variants",
                    )
                )
            } else if (archetypeId == "DOWNLOAD_HOSTER_CHAIN") {
                add(
                    BrainChecklistItem(
                        id = "downloads",
                        title = "Download & Hoster Links",
                        collected = downloadCount > 0,
                        count = downloadCount,
                        detail = if (downloadCount > 0) "$downloadCount links (${hosters.take(3).joinToString(", ").ifBlank { "direct" }})" else "No final file link yet",
                        nextStep = "Click through the countdown or mirror link until the final file request triggers",
                    )
                )
                add(
                    BrainChecklistItem(
                        id = "redirects",
                        title = "Redirect & Form Chain",
                        collected = state.journeyNodes.size >= 2 || state.networkEntries.any { it.redirects.isNotEmpty() },
                        count = state.journeyNodes.size,
                        detail = "${state.journeyNodes.size} navigation hops logged",
                        nextStep = "Complete any verification/redirect button to record the full hop chain",
                    )
                )
            }
            add(
                BrainChecklistItem(
                    id = "apis",
                    title = "API Endpoints & Data",
                    collected = apiCount > 0,
                    count = apiCount,
                    detail = if (apiCount > 0) "$apiCount API calls captured" else "No JSON/XHR calls captured yet",
                    nextStep = "Scroll, search, or open an episode/item list to trigger site API calls",
                )
            )
            add(
                BrainChecklistItem(
                    id = "auth_waf",
                    title = "Session Tokens & Protection",
                    collected = authCookieCount > 0 || wafs.isNotEmpty() || scriptCount > 0,
                    count = authCookieCount + wafs.size,
                    detail = buildString {
                        if (wafs.isNotEmpty()) append(wafs.joinToString(", "))
                        if (authCookieCount > 0) {
                            if (isNotEmpty()) append(" • ")
                            append("$authCookieCount session/challenge cookies")
                        }
                        if (isEmpty()) append("$scriptCount scripts analyzed")
                    },
                    nextStep = "Reload page if a challenge gate appears so clearance cookies are recorded",
                )
            )
        }

        val collectedCount = checklist.count { it.collected }
        val totalCount = checklist.size.coerceAtLeast(1)
        val progressPct = ((collectedCount * 100f) / totalCount).toInt().coerceIn(0, 100)
        val firstMissing = checklist.firstOrNull { !it.collected }
        val nextHint = when {
            !state.active && state.networkEntries.isEmpty() -> "Tap Start Capture, then browse or play media"
            firstMissing != null -> firstMissing.nextStep
            else -> "All key signals collected — ready to inspect or export"
        }

        return SiteBrainReport(
            archetypeId = archetypeId,
            archetypeLabel = archetypeLabel,
            primaryHost = primaryHost,
            rulebookVersion = rules.version,
            detectedPlayers = players.toList(),
            detectedCdns = cdns.toList(),
            detectedHosters = hosters.toList(),
            detectedWafs = wafs.toList(),
            detectedSubServers = subServers.toList(),
            serverMirrors = serverMirrors.toList(),
            audioStreamsCount = audioVariantCount,
            subtitleLanguages = subLangs,
            downloadLinksCount = downloadCount,
            checklist = checklist,
            collectedCount = collectedCount,
            totalCount = totalCount,
            progressPercent = progressPct,
            nextStepHint = nextHint,
        )
    }
}

// --- Section: CapturePrivacyShield ---

internal object CapturePrivacyShield {

    private val STRUCTURAL_CHALLENGE_COOKIES = setOf(
        "cf_clearance", "__cf_bm", "cf_chl_2", "cf_chl_prog", "datadome",
        "_abck", "bm_sz", "ak_bmsc", "__ddg1_", "__ddg2_", "ddg_last_challenge",
        "reese84", "_px3", "px3", "aws-waf-token",
    )

    private val PERSONAL_COOKIE_KEYWORDS = listOf(
        "session", "sess", "phpsessid", "jsessionid", "sid", "hsid", "ssid", "apisid",
        "sapisid", "c_user", "xs", "auth", "token", "jwt", "bearer", "login", "logged",
        "account", "user", "uid", "member", "remember", "csrf", "xsrf", "oauth",
        "refresh", "id_token", "access_token", "connect.sid", "ct0", "email",
    )

    private val SENSITIVE_HEADER_KEYS = setOf(
        "authorization", "proxy-authorization", "x-api-key", "x-auth-token",
        "x-session-token", "x-access-token", "x-csrf-token", "x-xsrf-token",
    )

    private val EMAIL_RE = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val BEARER_RE = Regex("""(?i)\b(Bearer|Basic|Token)\s+[A-Za-z0-9\-._~+/]+=*""")
    private val JWT_RE = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""")
    private val CRED_KV_RE = Regex("""(?i)("?(?:password|passwd|pwd|pass|secret|otp|2fa|totp|pin|cvv|cvc|card[_-]?number|credit[_-]?card|ssn|api[_-]?key|access[_-]?token|refresh[_-]?token|private[_-]?key)"?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s&,;}\]]+)""")
    private val CARD_NUM_RE = Regex("""\b(?:\d[ -]*?){13,16}\b""")

    fun isChallengeCookie(name: String): Boolean {
        val low = name.trim().lowercase(Locale.ROOT)
        return low in STRUCTURAL_CHALLENGE_COOKIES || low.startsWith("cf_") || low.startsWith("__ddg")
    }

    fun isPersonalCookie(name: String): Boolean {
        val low = name.trim().lowercase(Locale.ROOT)
        if (isChallengeCookie(low)) return false
        return PERSONAL_COOKIE_KEYWORDS.any { low == it || low.contains(it) }
    }

    fun maskCookieValue(name: String, value: String, enabled: Boolean, strict: Boolean): String {
        if (!enabled || value.isBlank()) return value
        if (strict) return "<REDACTED_COOKIE>"
        if (isChallengeCookie(name)) return value
        if (isPersonalCookie(name) || value.length >= 24) return "<REDACTED_PERSONAL_COOKIE>"
        return value
    }

    fun sanitizeCookieHeader(rawCookieHeader: String, enabled: Boolean, strict: Boolean): String {
        if (!enabled || rawCookieHeader.isBlank()) return rawCookieHeader
        if (strict) return "<REDACTED_COOKIE_HEADER>"
        return rawCookieHeader.split(';').joinToString("; ") { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) trimmed else {
                val k = trimmed.substring(0, eq).trim()
                val v = trimmed.substring(eq + 1).trim()
                "$k=${maskCookieValue(k, v, enabled = true, strict = false)}"
            }
        }
    }

    fun sanitizeHeaders(
        headers: Map<String, String>,
        enabled: Boolean,
        strict: Boolean,
    ): Map<String, String> {
        if (!enabled || headers.isEmpty()) return headers
        val out = LinkedHashMap<String, String>(headers.size)
        headers.forEach { (k, v) ->
            val low = k.lowercase(Locale.ROOT)
            out[k] = when {
                low == "cookie" -> sanitizeCookieHeader(v, enabled = true, strict = strict)
                low == "set-cookie" -> sanitizeCookieHeader(v, enabled = true, strict = strict)
                low in SENSITIVE_HEADER_KEYS -> "<REDACTED_CREDENTIAL>"
                else -> sanitizeText(v, enabled = true, strict = strict)
            }
        }
        return out
    }

    fun sanitizeUrl(url: String, enabled: Boolean, strict: Boolean): String {
        if (!enabled || url.isBlank()) return url
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return url
        val query = parsed.query ?: return url
        if (!query.contains('=')) return url
        val sensitiveParams = setOf("email", "password", "passwd", "pwd", "pass", "otp", "phone", "secret", "api_key", "apikey", "access_token", "refresh_token", "session", "sessionid")
        var changed = false
        val cleanedPairs = query.split('&').map { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) pair else {
                val k = pair.substring(0, eq)
                val v = pair.substring(eq + 1)
                if (k.lowercase(Locale.ROOT) in sensitiveParams || (strict && (k.contains("token", true) || k.contains("auth", true)))) {
                    changed = true
                    "$k=<REDACTED>"
                } else pair
            }
        }
        return if (!changed) url else url.substringBefore('?') + "?" + cleanedPairs.joinToString("&")
    }

    fun sanitizeText(text: String, enabled: Boolean, strict: Boolean): String {
        if (!enabled || text.isBlank()) return text
        var out = CRED_KV_RE.replace(text, "$1\"<REDACTED>\"")
        out = EMAIL_RE.replace(out, "<REDACTED_EMAIL>")
        out = BEARER_RE.replace(out, "$1 <REDACTED_TOKEN>")
        out = JWT_RE.replace(out, "<REDACTED_JWT>")
        if (strict) {
            out = CARD_NUM_RE.replace(out) { m ->
                val digits = m.value.filter(Char::isDigit)
                if (digits.length in 13..16) "<REDACTED_CARD>" else m.value
            }
        }
        return out
    }

    fun sanitizeStorageMap(map: Map<String, String>, enabled: Boolean, strict: Boolean): Map<String, String> {
        if (!enabled || map.isEmpty()) return map
        val out = LinkedHashMap<String, String>(map.size)
        map.forEach { (k, v) ->
            val low = k.lowercase(Locale.ROOT)
            val isPersonalKey = low.contains("token") || low.contains("auth") || low.contains("pass") ||
                low.contains("secret") || low.contains("email") || low.contains("user") ||
                low.contains("session") || low.contains("jwt") || low.contains("profile")
            out[k] = if (isPersonalKey || strict) "<REDACTED_STORAGE_VALUE>" else sanitizeText(v, enabled = true, strict = false)
        }
        return out
    }
}
