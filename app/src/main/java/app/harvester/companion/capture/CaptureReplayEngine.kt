package app.harvester.companion.capture

import app.harvester.companion.core.network.UhHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

// --- Section: SecretRedactor ---

internal object CaptureSecretRedactor {

    private val SENSITIVE_HEADER_KEYS = setOf(
        "cookie", "set-cookie", "authorization", "proxy-authorization", "x-api-key",
        "x-auth-token", "x-access-token", "x-csrf-token", "x-xsrf-token", "api-key",
    )

    private val JWT_RE = Regex("""eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""")

    fun maskHeaders(headers: Map<String, String>, redact: Boolean): Map<String, String> {
        if (!redact) return headers
        return headers.mapValues { (k, v) ->
            if (k.lowercase() in SENSITIVE_HEADER_KEYS) "[REDACTED]" else redactInlineTokens(v)
        }
    }

    fun redactInlineTokens(text: String): String =
        JWT_RE.replace(text, "[REDACTED_JWT]")
}

// --- Section: OkHttpReplayAndHeaderDetective ---

internal object CaptureReplayEngine {

    private val probeClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(16, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val HOP_BY_HOP_HEADERS = setOf(
        "host", "content-length", "connection", "accept-encoding", "transfer-encoding",
        "te", "upgrade", "keep-alive", "sec-fetch-dest", "sec-fetch-mode", "sec-fetch-site", "sec-fetch-user",
    )

    fun buildCurlCommand(
        entry: CapturedNetworkEntry,
        redactSecrets: Boolean = false,
        onlyHeaderNames: Set<String>? = null,
    ): String {
        val sb = StringBuilder()
        sb.append("curl -i -sS -X ").append(entry.method)
        sb.append(" '").append(entry.url.replace("'", "'\\''")).append("'")
        val hdrs = CaptureSecretRedactor.maskHeaders(entry.reqHeaders, redactSecrets)
        for ((k, v) in hdrs) {
            val lower = k.lowercase()
            if (lower in setOf("host", "content-length", "connection")) continue
            if (onlyHeaderNames != null && lower !in onlyHeaderNames) continue
            sb.append(" \\\n  -H '").append(k.replace("'", "'\\''")).append(": ")
                .append(v.replace("'", "'\\''")).append("'")
        }
        if (entry.reqBodyPreview.isNotBlank() && entry.method !in setOf("GET", "HEAD")) {
            val body = if (redactSecrets) CaptureSecretRedactor.redactInlineTokens(entry.reqBodyPreview) else entry.reqBodyPreview
            sb.append(" \\\n  --data-raw '").append(body.replace("'", "'\\''")).append("'")
        }
        return sb.toString()
    }

    private data class SingleProbe(
        val status: Int,
        val contentType: String,
        val bodyBytes: Long,
        val bodyPreview: String,
        val resHeaders: Map<String, String>,
        val durationMs: Long,
        val error: String = "",
    )

    private fun executeSingleProbe(
        entry: CapturedNetworkEntry,
        headersToSend: Map<String, String>,
    ): SingleProbe {
        val start = System.currentTimeMillis()
        return try {
            val builder = Request.Builder().url(entry.url)
            for ((k, v) in headersToSend) {
                if (k.lowercase() in HOP_BY_HOP_HEADERS) continue
                runCatching { builder.header(k, v) }
            }
            val method = entry.method.uppercase()
            if (method in setOf("POST", "PUT", "PATCH", "DELETE")) {
                val ct = headersToSend.entries.firstOrNull { it.key.equals("content-type", true) }?.value
                    ?: "application/x-www-form-urlencoded"
                val body = entry.reqBodyPreview.toRequestBody(ct.toMediaTypeOrNull())
                builder.method(method, body)
            } else {
                builder.method(method, null)
            }

            probeClient.newCall(builder.build()).execute().use { resp ->
                val raw = resp.body?.bytes() ?: ByteArray(0)
                val preview = String(raw.copyOf(raw.size.coerceAtMost(4096)), Charsets.UTF_8)
                val rHeaders = linkedMapOf<String, String>()
                for (i in 0 until resp.headers.size) {
                    rHeaders[resp.headers.name(i)] = resp.headers.value(i)
                }
                SingleProbe(
                    status = resp.code,
                    contentType = resp.header("Content-Type").orEmpty(),
                    bodyBytes = raw.size.toLong(),
                    bodyPreview = preview,
                    resHeaders = rHeaders,
                    durationMs = (System.currentTimeMillis() - start).coerceAtLeast(0L),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SingleProbe(
                status = -1,
                contentType = "",
                bodyBytes = 0L,
                bodyPreview = "",
                resHeaders = emptyMap(),
                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(0L),
                error = e.message ?: "Request failed",
            )
        }
    }

    suspend fun compareOkHttpVsBrowser(
        entry: CapturedNetworkEntry,
        detectMinimalHeaders: Boolean = false,
    ): ReplayDiagnosticResult = withContext(Dispatchers.IO) {
        val fullProbe = executeSingleProbe(entry, entry.reqHeaders)
        val challengeSignals = CaptureAnalyzer.detectAntiBotSignals(
            statusCode = fullProbe.status,
            resHeaders = fullProbe.resHeaders,
            bodyPreview = fullProbe.bodyPreview,
        )

        val browserSucceeded = entry.statusCode in 200..299
        val okHttpSucceeded = fullProbe.status in 200..299 && challengeSignals.isEmpty()

        val verdict = when {
            fullProbe.error.isNotBlank() -> "OkHttp Error: ${fullProbe.error}"
            okHttpSucceeded && browserSucceeded -> "Direct OkHttp Compatible"
            !okHttpSucceeded && challengeSignals.isNotEmpty() -> "Blocked by TLS / Anti-Bot (${challengeSignals.first()})"
            fullProbe.status == 403 || fullProbe.status == 401 -> "Auth / Cookie / Referer Gate (HTTP ${fullProbe.status})"
            fullProbe.status == 429 || fullProbe.status == 503 -> "Rate-Limited or Challenge (HTTP ${fullProbe.status})"
            else -> "Status Mismatch (Browser ${entry.statusCode} vs OkHttp ${fullProbe.status})"
        }

        val required = mutableListOf<String>()
        val dropped = mutableListOf<String>()

        if (detectMinimalHeaders && okHttpSucceeded) {
            val workingHeaders = LinkedHashMap<String, String>()
            entry.reqHeaders.forEach { (k, v) ->
                if (k.lowercase() !in HOP_BY_HOP_HEADERS) workingHeaders[k] = v
            }
            val bareProbe = executeSingleProbe(entry, emptyMap())
            if (bareProbe.status in 200..299 &&
                CaptureAnalyzer.detectAntiBotSignals(bareProbe.status, bareProbe.resHeaders, bareProbe.bodyPreview).isEmpty() &&
                isPayloadComparable(fullProbe.bodyBytes, bareProbe.bodyBytes)
            ) {
                dropped.addAll(workingHeaders.keys)
            } else {
                val keysToTest = workingHeaders.keys.toList()
                for (key in keysToTest) {
                    ensureActive()
                    val candidate = LinkedHashMap(workingHeaders)
                    candidate.remove(key)
                    val testProbe = executeSingleProbe(entry, candidate)
                    val stillValid = testProbe.status in 200..299 &&
                        CaptureAnalyzer.detectAntiBotSignals(testProbe.status, testProbe.resHeaders, testProbe.bodyPreview).isEmpty() &&
                        isPayloadComparable(fullProbe.bodyBytes, testProbe.bodyBytes)
                    if (stillValid) {
                        workingHeaders.remove(key)
                        dropped.add(key)
                    } else {
                        required.add(key)
                    }
                }
            }
        }

        val minimalSet = if (detectMinimalHeaders && okHttpSucceeded) {
            required.map { it.lowercase() }.toSet()
        } else {
            null
        }

        ReplayDiagnosticResult(
            entryId = entry.id,
            url = entry.url,
            browserStatus = entry.statusCode,
            okHttpStatus = fullProbe.status,
            okHttpContentType = fullProbe.contentType,
            okHttpBodyBytes = fullProbe.bodyBytes,
            okHttpDurationMs = fullProbe.durationMs,
            okHttpChallengeSignals = challengeSignals,
            verdict = verdict,
            requiredHeaders = required,
            optionalHeadersDropped = dropped,
            minimalCurl = buildCurlCommand(entry, redactSecrets = false, onlyHeaderNames = minimalSet),
            error = fullProbe.error,
        )
    }

    private fun isPayloadComparable(refBytes: Long, candidateBytes: Long): Boolean {
        if (refBytes <= 0L) return true
        if (candidateBytes <= 0L) return false
        val ratio = candidateBytes.toDouble() / refBytes.toDouble()
        return ratio in 0.45..1.85
    }

    suspend fun executeCustomReplay(req: CustomReplayRequest): CustomReplayResponse = withContext(Dispatchers.IO) {
        val url = req.url.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            return@withContext CustomReplayResponse(
                statusCode = -1, contentType = "", durationMs = 0L, bodyBytes = 0L,
                resHeaders = emptyMap(), bodyPreview = "", curlCommand = "", error = "URL must start with http:// or https://",
            )
        }
        val method = req.method.trim().uppercase().ifBlank { "GET" }
        val parsedHeaders = linkedMapOf<String, String>()
        req.headersText.lines().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotBlank()) parsedHeaders[k] = v
            }
        }
        if (req.cookieHeader.isNotBlank()) {
            parsedHeaders["Cookie"] = req.cookieHeader.trim()
        }

        val start = System.currentTimeMillis()
        val syntheticEntry = CapturedNetworkEntry(
            id = "custom", timestampMs = start, url = url, host = CaptureAnalyzer.extractHost(url),
            method = method, resourceType = "fetch", initiator = "", statusCode = 0, statusLine = "",
            contentType = "", durationMs = 0L, reqHeaders = parsedHeaders, resHeaders = emptyMap(),
            reqBodyPreview = req.body, redirects = emptyList(), bodyBlobId = null, bodyEncoding = "none",
            bodySizeBytes = 0L, bodyTruncated = false, magicHex = "", tags = emptySet(),
            antiBotSignals = emptyList(), isPrivate = false,
        )
        val curl = buildCurlCommand(syntheticEntry, redactSecrets = false)

        try {
            val builder = Request.Builder().url(url)
            parsedHeaders.forEach { (k, v) ->
                if (k.lowercase() !in HOP_BY_HOP_HEADERS) runCatching { builder.header(k, v) }
            }
            if (method in setOf("POST", "PUT", "PATCH", "DELETE")) {
                val ct = parsedHeaders.entries.firstOrNull { it.key.equals("content-type", true) }?.value
                    ?: if (req.body.trimStart().startsWith("{")) "application/json" else "application/x-www-form-urlencoded"
                builder.method(method, req.body.toRequestBody(ct.toMediaTypeOrNull()))
            } else {
                builder.method(method, null)
            }
            probeClient.newCall(builder.build()).execute().use { resp ->
                val raw = resp.body?.bytes() ?: ByteArray(0)
                val preview = String(raw.copyOf(raw.size.coerceAtMost(64 * 1024)), Charsets.UTF_8)
                val rHeaders = linkedMapOf<String, String>()
                for (i in 0 until resp.headers.size) {
                    rHeaders[resp.headers.name(i)] = resp.headers.value(i)
                }
                CustomReplayResponse(
                    statusCode = resp.code,
                    contentType = resp.header("Content-Type").orEmpty(),
                    durationMs = (System.currentTimeMillis() - start).coerceAtLeast(0L),
                    bodyBytes = raw.size.toLong(),
                    resHeaders = rHeaders,
                    bodyPreview = preview,
                    curlCommand = curl,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CustomReplayResponse(
                statusCode = -1, contentType = "", durationMs = (System.currentTimeMillis() - start).coerceAtLeast(0L),
                bodyBytes = 0L, resHeaders = emptyMap(), bodyPreview = "", curlCommand = curl,
                error = e.message ?: "Request failed",
            )
        }
    }
}
