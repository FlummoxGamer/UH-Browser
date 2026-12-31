package app.harvester.companion.search

import android.content.Context
import app.harvester.companion.SearchEnginePrefs
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

// --- Section: OmniboxModels ---

enum class OmniboxIntent {
    URL,
    SEARCH,
}

data class OmniboxClassification(
    val intent: OmniboxIntent,
    val normalizedTarget: String,
    val host: String?,
    val displayUrl: String,
)

// --- Section: UhOmniboxClassifier ---

/**
 * Classifies omnibox input strictly into [OmniboxIntent.URL] vs [OmniboxIntent.SEARCH]
 * without false-positiving on decimal numbers, software versions (`v1.2`), abbreviations
 * (`e.g.`), or filenames (`notes.txt`), while accurately recognizing valid domains, TLDs,
 * ports (`host:8080`), IPv4, bracketed IPv6, and `localhost`.
 */
object UhOmniboxClassifier {

    private val EXPLICIT_SCHEMES = listOf(
        "https://",
        "http://",
        "about:",
        "file://",
        "view-source:",
    )

    private val HOST_LABEL_RE = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$", RegexOption.IGNORE_CASE)
    private val PUNYCODE_TLD_RE = Regex("^xn--[a-z0-9-]{2,59}$", RegexOption.IGNORE_CASE)
    private val ALPHA_TLD_RE = Regex("^[a-z]{2,24}$", RegexOption.IGNORE_CASE)
    private val VERSION_PREFIX_RE = Regex("^v\\d+$", RegexOption.IGNORE_CASE)

    /**
     * Common single-dot bare filenames that users paste or search rather than hostnames
     * when typed without an explicit scheme or path slash.
     */
    private val NON_WEB_FILE_EXTENSIONS = setOf(
        "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv",
        "json", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf", "log",
        "kt", "kts", "java", "py", "rb", "go", "rs", "cpp", "hpp", "swift",
        "gradle", "properties", "png", "jpg", "jpeg", "gif", "webp", "svg",
        "mp4", "mkv", "mov", "avi", "mp3", "wav", "flac", "aac", "m4a",
        "zip", "rar", "7z", "tar", "gz", "apk", "aab", "exe", "dmg", "iso",
    )

    /**
     * Extracts the candidate hostname from bare or scheme-prefixed input so callers can query
     * [mozilla.components.lib.publicsuffixlist.PublicSuffixList] asynchronously before finalizing.
     */
    fun extractCandidateHost(rawInput: String): String? {
        val t = rawInput.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        val withoutScheme = stripHttpScheme(t) ?: t
        if (withoutScheme.startsWith("[")) {
            val closeIdx = withoutScheme.indexOf(']')
            if (closeIdx <= 1) return null
            return withoutScheme.substring(0, closeIdx + 1)
        }
        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || authority.contains('@')) return null
        val colonIdx = authority.lastIndexOf(':')
        val hostPart = if (colonIdx > 0) authority.substring(0, colonIdx) else authority
        return hostPart.lowercase(Locale.US).takeIf { it.isNotBlank() }
    }

    fun isUrl(
        rawInput: String,
        verifiedPublicSuffix: Boolean? = null,
    ): Boolean = classify(
        rawInput = rawInput,
        verifiedPublicSuffix = verifiedPublicSuffix,
    ).intent == OmniboxIntent.URL

    fun classify(
        rawInput: String,
        verifiedPublicSuffix: Boolean? = null,
        httpExceptionResolver: (String) -> Boolean = { false },
        searchUrlBuilder: (String) -> String = { it },
    ): OmniboxClassification {
        val t = rawInput.trim()
        if (t.isEmpty()) {
            return OmniboxClassification(OmniboxIntent.SEARCH, "", null, "")
        }

        val lower = t.lowercase(Locale.US)
        if (lower.startsWith("about:") || lower.startsWith("file://") || lower.startsWith("view-source:")) {
            if (!t.any { it.isWhitespace() }) {
                return OmniboxClassification(OmniboxIntent.URL, t, null, t)
            }
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        val hasExplicitHttp = lower.startsWith("http://") || lower.startsWith("https://")
        if (t.any { it.isWhitespace() }) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        if (hasExplicitHttp) {
            val candidateHost = extractCandidateHost(t)
            if (candidateHost != null) {
                return OmniboxClassification(OmniboxIntent.URL, t, candidateHost, t)
            }
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        val authority = t.substringBefore('/').substringBefore('?').substringBefore('#')
        val hasPathOrQuery = t.length > authority.length

        // Reject bare emails (`user@example.com`)
        if (authority.contains('@')) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        // 1) Bracketed IPv6 literal (`[::1]`, `[2001:db8::1]:8080`)
        if (authority.startsWith("[")) {
            val parsedIpv6 = parseBracketedIpv6Authority(authority)
            if (parsedIpv6 != null) {
                val url = "http://$t"
                return OmniboxClassification(OmniboxIntent.URL, url, parsedIpv6, url)
            }
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        // 2) Host + optional :port split
        val colonCount = authority.count { it == ':' }
        if (colonCount > 1) {
            // Unbracketed multi-colon tokens (e.g. `12:34:56` time) stay Search unless bracketed IPv6.
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }
        val hostPart: String
        val port: Int?
        if (colonCount == 1) {
            val idx = authority.indexOf(':')
            hostPart = authority.substring(0, idx)
            val portStr = authority.substring(idx + 1)
            port = portStr.toIntOrNull()?.takeIf { it in 1..65535 }
            if (port == null || hostPart.isEmpty()) {
                return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
            }
        } else {
            hostPart = authority
            port = null
        }

        val lowerHost = hostPart.lowercase(Locale.US)

        // 3) localhost(:port)?(/path)?
        if (lowerHost == "localhost") {
            val url = "http://$t"
            return OmniboxClassification(OmniboxIntent.URL, url, lowerHost, url)
        }

        // 4) Strict IPv4 literal (`127.0.0.1`, `192.168.1.1:3000`, `8.8.8.8`)
        if (isStrictIpv4(lowerHost)) {
            val scheme = if (port != null && port != 443) {
                "http"
            } else if (isLocalOrPrivateIpv4(lowerHost) || httpExceptionResolver(t)) {
                "http"
            } else {
                "https"
            }
            val url = "$scheme://$t"
            return OmniboxClassification(OmniboxIntent.URL, url, lowerHost, url)
        }

        // 5) Domain validation (must contain at least one dot, no leading/trailing dot, no `..`)
        if (!lowerHost.contains('.') || lowerHost.startsWith('.') || lowerHost.endsWith('.') || lowerHost.contains("..")) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        val labels = lowerHost.split('.')
        if (labels.size < 2 || labels.any { !HOST_LABEL_RE.matches(it) }) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        // If user provided an explicit valid :port on a valid hostname (e.g. `intranet.box:8080`, `my.dev:3000`)
        if (port != null) {
            val scheme = if (port == 443) "https" else "http"
            val url = "$scheme://$t"
            return OmniboxClassification(OmniboxIntent.URL, url, lowerHost, url)
        }

        val tld = labels.last()
        // Reject decimal / version strings (`3.14`, `v1.2`, `v2.0.1`, `1.2.3`)
        if (tld.all { it.isDigit() }) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }
        if (labels.size == 2 && VERSION_PREFIX_RE.matches(labels[0]) && tld.any { it.isDigit() }) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        // Reject common bare filenames (`notes.txt`, `build.gradle`, `photo.jpg`) unless path/PSL confirms
        if (labels.size == 2 && !hasPathOrQuery && tld in NON_WEB_FILE_EXTENSIONS && verifiedPublicSuffix != true) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        val validTldSyntax = ALPHA_TLD_RE.matches(tld) || PUNYCODE_TLD_RE.matches(tld)
        if (!validTldSyntax) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        // If PSL lookup explicitly checked this domain and said false, allow intranet `.local` / `.lan` / `.home`
        // only when host has a path; reject random dotted tokens unless valid TLD
        val isPrivateSuffix = tld == "local" || tld == "lan" || tld == "internal" || tld == "home" || tld == "onion"
        if (verifiedPublicSuffix == false && !isPrivateSuffix && !hasPathOrQuery) {
            return OmniboxClassification(OmniboxIntent.SEARCH, searchUrlBuilder(t), null, t)
        }

        val scheme = if (isPrivateSuffix || httpExceptionResolver(t)) "http" else "https"
        val url = "$scheme://$t"
        return OmniboxClassification(OmniboxIntent.URL, url, lowerHost, url)
    }

    fun normalizeToUrlOrSearch(
        context: Context,
        rawInput: String,
        verifiedPublicSuffix: Boolean? = null,
        httpExceptionResolver: (String) -> Boolean = { false },
    ): String {
        return classify(
            rawInput = rawInput,
            verifiedPublicSuffix = verifiedPublicSuffix,
            httpExceptionResolver = httpExceptionResolver,
            searchUrlBuilder = { query -> SearchEnginePrefs.getSearchUrl(context, query) },
        ).normalizedTarget
    }

    // --- Section: NetworkLiteralHelpers ---

    private fun stripHttpScheme(value: String): String? {
        val lower = value.lowercase(Locale.US)
        return when {
            lower.startsWith("https://") -> value.substring(8)
            lower.startsWith("http://") -> value.substring(7)
            else -> null
        }
    }

    private fun isStrictIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return@all false
            if (part.length > 1 && part.startsWith('0')) return@all false
            val num = part.toIntOrNull() ?: return@all false
            num in 0..255
        }
    }

    private fun isLocalOrPrivateIpv4(host: String): Boolean {
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        val (a, b) = parts[0] to parts[1]
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    private fun parseBracketedIpv6Authority(authority: String): String? {
        val closeIdx = authority.indexOf(']')
        if (closeIdx <= 1) return null
        val inner = authority.substring(1, closeIdx)
        val remainder = authority.substring(closeIdx + 1)
        if (remainder.isNotEmpty()) {
            if (!remainder.startsWith(':')) return null
            val port = remainder.substring(1).toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        }
        if (!inner.contains(':')) return null
        return runCatching {
            val addr = InetAddress.getByName(inner)
            if (addr is Inet6Address || addr is Inet4Address) "[$inner]" else null
        }.getOrNull()
    }
}
