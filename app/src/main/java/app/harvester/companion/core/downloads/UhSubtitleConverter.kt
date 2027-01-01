package app.harvester.companion.core.downloads

import app.harvester.companion.UHLog
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

// --- Section: SubtitleModelsAndDownload ---

internal data class LocalSubtitleArtifact(
    val file: File,
    val langCode: String,
    val label: String,
    val srtFallbackFile: File? = null,
    val isPreShifted: Boolean = false,
)

/**
 * Fetches subtitles from direct caption tracks, YouTube timedtext (`vtt`/`srv3`/`json3`),
 * or segmented HLS VTT playlists, converts everything into clean UTF-8 `.srt`,
 * and shifts/slices cues accurately when downloading a clipped time window.
 */
internal object UhSubtitleConverter {

    fun downloadSubtitleFiles(
        workDir: File,
        tracks: List<UhExtractedSubtitleTrack>,
        defaultHeaders: Map<String, String>,
        client: OkHttpClient,
        isCancelledOrPaused: () -> Boolean,
        clipStartSec: Long? = null,
        clipEndSec: Long? = null,
    ): List<LocalSubtitleArtifact> {
        if (tracks.isEmpty()) return emptyList()
        val hasClip = clipStartSec != null || clipEndSec != null
        val clipTag = if (hasClip) "_c${clipStartSec ?: 0}_${clipEndSec ?: "end"}" else ""
        val out = ArrayList<LocalSubtitleArtifact>(tracks.size)

        tracks.forEachIndexed { idx, track ->
            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            if (track.url.isBlank()) return@forEachIndexed

            val cachedSrt = File(workDir, "sub_${idx}${clipTag}.srt")
            if (cachedSrt.isFile && cachedSrt.length() > 8L) {
                out.add(
                    LocalSubtitleArtifact(
                        file = cachedSrt,
                        langCode = track.langCode,
                        label = track.label,
                        srtFallbackFile = cachedSrt,
                        isPreShifted = hasClip,
                    ),
                )
                return@forEachIndexed
            }

            val fullSrtFile = File(workDir, "sub_${idx}.srt")
            val rawExt = track.ext.lowercase(Locale.ROOT).ifBlank { "vtt" }.take(6)
            val fullSrtText: String? = if (fullSrtFile.isFile && fullSrtFile.length() > 8L) {
                runCatching { fullSrtFile.readText(Charsets.UTF_8) }.getOrNull()
            } else {
                val hdrs = if (track.httpHeaders.isNotEmpty()) track.httpHeaders else defaultHeaders
                val rawText = fetchSubtitlePayloadText(
                    subUrl = track.url,
                    headers = hdrs,
                    client = client,
                    isCancelledOrPaused = isCancelledOrPaused,
                )
                if (rawText.isNullOrBlank()) {
                    null
                } else {
                    val converted = convertSubtitleTextToSrt(rawText, rawExt)
                    if (converted.isNotBlank()) {
                        fullSrtFile.writeText(converted, Charsets.UTF_8)
                        converted
                    } else {
                        val rawFile = File(workDir, "sub_${idx}_raw.$rawExt")
                        rawFile.writeText(rawText, Charsets.UTF_8)
                        val convCmd = arrayOf(
                            "-y", "-protocol_whitelist", "file",
                            "-i", rawFile.absolutePath,
                            "-c:s", "srt",
                            fullSrtFile.absolutePath,
                        )
                        val convSession = FFmpegKit.executeWithArguments(convCmd)
                        runCatching { rawFile.delete() }
                        if (ReturnCode.isSuccess(convSession.returnCode) && fullSrtFile.isFile && fullSrtFile.length() > 8L) {
                            runCatching { fullSrtFile.readText(Charsets.UTF_8) }.getOrNull()
                        } else {
                            UHLog.w("download_warn", "Could not parse subtitle track '${track.label}' ($rawExt)")
                            null
                        }
                    }
                }
            }

            if (fullSrtText.isNullOrBlank()) return@forEachIndexed
            val finalSrt = if (hasClip) {
                shiftAndClipSrt(fullSrtText, clipStartSec, clipEndSec)
            } else {
                fullSrtText
            }
            if (finalSrt.isBlank()) {
                // Skip cue-less clipped track so FFmpeg never aborts on an empty SRT input.
                return@forEachIndexed
            }
            cachedSrt.writeText(finalSrt, Charsets.UTF_8)
            out.add(
                LocalSubtitleArtifact(
                    file = cachedSrt,
                    langCode = track.langCode,
                    label = track.label,
                    srtFallbackFile = cachedSrt,
                    isPreShifted = hasClip,
                ),
            )
        }
        return out
    }

    private fun fetchSubtitlePayloadText(
        subUrl: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        isCancelledOrPaused: () -> Boolean,
    ): String? {
        val text = executeTextGet(subUrl, headers, client) ?: return null
        if (!text.contains("#EXTM3U", ignoreCase = true) || !text.contains("#EXTINF", ignoreCase = true)) {
            return text
        }
        val baseUri = runCatching { java.net.URI(subUrl) }.getOrNull() ?: return null
        val segUrls = text.replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith('#') }
            .mapNotNull { rel -> runCatching { baseUri.resolve(rel).toString() }.getOrNull() }
            .toList()
        if (segUrls.isEmpty()) return null

        val mergedCues = StringBuilder()
        var segIdx = 0
        for (segUrl in segUrls) {
            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            val chunk = executeTextGet(segUrl, headers, client) ?: continue
            val srtChunk = convertSubtitleTextToSrt(chunk, if (segUrl.contains(".srt", true)) "srt" else "vtt")
            if (srtChunk.isNotBlank()) {
                mergedCues.append(srtChunk.trim()).append("\n\n")
                segIdx++
            }
        }
        return if (segIdx > 0) renumberSrtCues(mergedCues.toString()) else null
    }

    private fun executeTextGet(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
    ): String? {
        val tryUrls = buildList {
            add(url)
            if (url.contains("youtube.com/api/timedtext", true) && !url.contains("fmt=", true)) {
                val sep = if (url.contains('?')) '&' else '?'
                add("${url}${sep}fmt=vtt")
                add("${url}${sep}fmt=srv3")
                add("${url}${sep}fmt=json3")
            }
        }
        for (candidate in tryUrls) {
            val res = runCatching {
                val req = Request.Builder().url(candidate).get().apply {
                    val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                    if (!ua.isNullOrBlank()) header("User-Agent", ua)
                    headers.forEach { (k, v) ->
                        if (!k.equals("User-Agent", true) && !k.equals("Range", true) && v.isNotBlank()) {
                            header(k, v)
                        }
                    }
                }.build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    if (body.length < 8) null else body
                }
            }.getOrNull()
            if (!res.isNullOrBlank()) return res
        }
        return null
    }

    // --- Section: FormatConversionAndClipShifting ---

    internal fun convertSubtitleTextToSrt(rawText: String, rawExt: String): String {
        val clean = rawText.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (clean.length < 6) return ""
        val extLower = rawExt.lowercase(Locale.ROOT)
        if (clean.startsWith("{") && (extLower == "json3" || clean.contains("\"events\""))) {
            val jsonOut = convertJson3ToSrt(clean)
            if (jsonOut.isNotBlank()) return jsonOut
        }
        if (extLower == "ass" || extLower == "ssa" || clean.contains("[Events]", ignoreCase = true)) {
            val assOut = convertAssDialogueToSrt(clean)
            if (assOut.isNotBlank()) return assOut
        }
        if (extLower == "srt" && !clean.startsWith("WEBVTT", true) && !clean.startsWith("<")) {
            return renumberSrtCues(clean)
        }
        if (clean.startsWith("WEBVTT", true) || extLower == "vtt" || extLower == "sbv" || clean.contains("-->")) {
            val vttOut = convertWebVttToSrt(clean)
            if (vttOut.isNotBlank()) return vttOut
        }
        if (clean.startsWith("<") || extLower in setOf("srv1", "srv2", "srv3", "ttml", "dfxp", "xml")) {
            val xmlOut = convertXmlTimedTextToSrt(clean)
            if (xmlOut.isNotBlank()) return xmlOut
        }
        return ""
    }

    internal fun shiftAndClipSrt(
        rawSrt: String,
        clipStartSec: Long?,
        clipEndSec: Long?,
    ): String {
        val winStartMs = (clipStartSec ?: 0L).coerceAtLeast(0L) * 1000L
        val winEndMs = clipEndSec?.takeIf { it > 0L }?.times(1000L)
        if (winEndMs != null && winEndMs <= winStartMs) return ""

        val tsRegex = Regex("""^((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})\s*-->\s*((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})(?:[^\S\n].*)?$""")
        val lines = rawSrt.replace("\r\n", "\n").split('\n')
        val outCues = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < lines.size) {
            val m = tsRegex.matchEntire(lines[i].trim())
            if (m != null) {
                val startMs = parseClockOrSecondsToMs(m.groupValues[1]) ?: 0L
                val endMs = parseClockOrSecondsToMs(m.groupValues[2]) ?: (startMs + 2000L)
                i++
                val body = ArrayList<String>()
                while (i < lines.size && lines[i].trim().isNotEmpty()) {
                    val t = lines[i].trim()
                    if (t.isNotBlank()) body.add(t)
                    i++
                }
                val textBody = body.joinToString("\n").trim()
                if (textBody.isNotBlank() && endMs > winStartMs && (winEndMs == null || startMs < winEndMs)) {
                    val adjStart = (startMs - winStartMs).coerceAtLeast(0L)
                    val adjEnd = (winEndMs?.let { minOf(endMs, it) } ?: endMs) - winStartMs
                    if (adjEnd > adjStart + 50L) {
                        outCues.add("${formatMsToSrtTimestamp(adjStart)} --> ${formatMsToSrtTimestamp(adjEnd)}" to textBody)
                    }
                }
            }
            i++
        }
        if (outCues.isEmpty()) return ""
        return outCues.mapIndexed { idx, (time, text) -> "${idx + 1}\n$time\n$text" }.joinToString("\n\n") + "\n"
    }

    private fun convertJson3ToSrt(jsonText: String): String {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return ""
        val events = root.optJSONArray("events") ?: return ""
        val cues = ArrayList<Pair<String, String>>()
        for (i in 0 until events.length()) {
            val ev = events.optJSONObject(i) ?: continue
            val tStartMs = ev.optLong("tStartMs", -1L)
            if (tStartMs < 0L) continue
            val durMs = ev.optLong("dDurationMs", 3000L).coerceIn(250L, 60_000L)
            val segs = ev.optJSONArray("segs") ?: continue
            val sb = StringBuilder()
            for (j in 0 until segs.length()) {
                val segObj = segs.optJSONObject(j) ?: continue
                sb.append(segObj.optString("utf8", ""))
            }
            val cleaned = stripCaptionTagsAndEntities(sb.toString())
            if (cleaned.isNotBlank()) {
                cues.add("${formatMsToSrtTimestamp(tStartMs)} --> ${formatMsToSrtTimestamp(tStartMs + durMs)}" to cleaned)
            }
        }
        if (cues.isEmpty()) return ""
        return cues.mapIndexed { idx, (time, text) -> "${idx + 1}\n$time\n$text" }.joinToString("\n\n") + "\n"
    }

    private val ASS_DRAWING_BLOCK_RE = Regex("""\{[^}]*\\p[1-9]\d*[^}]*\}.*?(?=\{[^}]*\\p0[^}]*\}|$)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ASS_OVERRIDE_RE = Regex("""\{[^}]*\}""")
    private val PURE_VECTOR_PATH_RE = Regex("""^[mnbclsp]\s+[-\d.\s]+(?:[mnbclsp]\s+[-\d.\s]+)*$""", RegexOption.IGNORE_CASE)

    private fun convertAssDialogueToSrt(ass: String): String {
        val cues = ArrayList<Triple<Long, Long, String>>()
        for (rawLine in ass.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':', "").trimStart()
            val parts = payload.split(',', limit = 10)
            if (parts.size < 10) continue
            val startMs = parseAssTimestampMs(parts[1]) ?: continue
            val endMs = parseAssTimestampMs(parts[2]) ?: continue
            if (endMs <= startMs) continue
            val rawDialogue = parts[9]
            val noDrawings = ASS_DRAWING_BLOCK_RE.replace(rawDialogue, "")
            val stripped = stripCaptionTagsAndEntities(
                ASS_OVERRIDE_RE.replace(noDrawings, "")
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .replace("\\h", " "),
            )
            val cleanedLines = stripped.lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() && !PURE_VECTOR_PATH_RE.matches(it) }
                .toList()
            val text = cleanedLines.joinToString("\n").trim()
            if (text.isNotBlank()) cues.add(Triple(startMs, endMs, text))
        }
        if (cues.isEmpty()) return ""
        return cues.sortedBy { it.first }
            .mapIndexed { idx, (s, e, text) ->
                "${idx + 1}\n${formatMsToSrtTimestamp(s)} --> ${formatMsToSrtTimestamp(e)}\n$text"
            }
            .joinToString("\n\n") + "\n"
    }

    private fun parseAssTimestampMs(raw: String): Long? {
        val p = raw.trim().split(':')
        if (p.size != 3) return null
        val h = p[0].toLongOrNull() ?: return null
        val m = p[1].toLongOrNull() ?: return null
        val sec = p[2].replace(',', '.').toDoubleOrNull() ?: return null
        return h * 3_600_000L + m * 60_000L + (sec * 1000.0).toLong()
    }

    private fun convertWebVttToSrt(vtt: String): String {
        val lines = vtt.split('\n')
        val cues = ArrayList<Pair<String, String>>()
        val tsRegex = Regex("""^((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})\s*(?:-->|,)\s*((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})(?:[^\S\n].*)?$""")
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("WEBVTT", true) || line.startsWith("Kind:", true) || line.startsWith("Language:", true)) {
                i++; continue
            }
            if (line.startsWith("NOTE", true) || line.startsWith("STYLE", true) || line.startsWith("REGION", true)) {
                i++
                while (i < lines.size && lines[i].trim().isNotEmpty()) i++
                i++; continue
            }
            val m = tsRegex.matchEntire(line)
            if (m != null) {
                val startTs = normalizeSrtTimestamp(m.groupValues[1])
                val endTs = normalizeSrtTimestamp(m.groupValues[2])
                i++
                val bodyLines = ArrayList<String>()
                while (i < lines.size && lines[i].trim().isNotEmpty()) {
                    val cleaned = stripCaptionTagsAndEntities(lines[i])
                    if (cleaned.isNotBlank()) bodyLines.add(cleaned)
                    i++
                }
                val textBody = bodyLines.joinToString("\n").trim()
                if (textBody.isNotBlank()) cues.add("$startTs --> $endTs" to textBody)
            }
            i++
        }
        if (cues.isEmpty()) return ""
        return cues.mapIndexed { idx, (time, text) -> "${idx + 1}\n$time\n$text" }.joinToString("\n\n") + "\n"
    }

    private fun convertXmlTimedTextToSrt(xml: String): String {
        val cues = ArrayList<Pair<String, String>>()
        val pRegex = Regex("""<p\b([^>]*)>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        for (m in pRegex.findAll(xml)) {
            val attrs = m.groupValues[1]
            val inner = stripCaptionTagsAndEntities(
                m.groupValues[2].replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n"),
            )
            if (inner.isBlank()) continue
            val tMs = xmlAttrValue(attrs, "t")?.toLongOrNull()
            val dMs = xmlAttrValue(attrs, "d")?.toLongOrNull()
            val (startMs, endMs) = if (tMs != null) {
                val dur = (dMs ?: 3000L).coerceIn(250L, 60_000L)
                tMs to (tMs + dur)
            } else {
                val beginMs = parseClockOrSecondsToMs(xmlAttrValue(attrs, "begin")) ?: continue
                val endParsed = parseClockOrSecondsToMs(xmlAttrValue(attrs, "end"))
                    ?: xmlAttrValue(attrs, "dur")?.let { parseClockOrSecondsToMs(it)?.plus(beginMs) }
                    ?: (beginMs + 3000L)
                beginMs to maxOf(endParsed, beginMs + 250L)
            }
            cues.add("${formatMsToSrtTimestamp(startMs)} --> ${formatMsToSrtTimestamp(endMs)}" to inner)
        }
        if (cues.isEmpty()) {
            val tRegex = Regex("""<text\b([^>]*)>([\s\S]*?)</text>""", RegexOption.IGNORE_CASE)
            for (m in tRegex.findAll(xml)) {
                val attrs = m.groupValues[1]
                val inner = stripCaptionTagsAndEntities(
                    m.groupValues[2].replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n"),
                )
                if (inner.isBlank()) continue
                val startSec = xmlAttrValue(attrs, "start")?.toDoubleOrNull() ?: continue
                val durSec = xmlAttrValue(attrs, "dur")?.toDoubleOrNull() ?: 3.0
                val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
                val endMs = startMs + (durSec * 1000.0).toLong().coerceIn(250L, 60_000L)
                cues.add("${formatMsToSrtTimestamp(startMs)} --> ${formatMsToSrtTimestamp(endMs)}" to inner)
            }
        }
        if (cues.isEmpty()) return ""
        return cues.mapIndexed { idx, (time, text) -> "${idx + 1}\n$time\n$text" }.joinToString("\n\n") + "\n"
    }

    private fun renumberSrtCues(rawSrt: String): String {
        val tsRegex = Regex("""^((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})\s*-->\s*((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})(?:[^\S\n].*)?$""")
        val lines = rawSrt.split('\n')
        val cues = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < lines.size) {
            val m = tsRegex.matchEntire(lines[i].trim())
            if (m != null) {
                val startTs = normalizeSrtTimestamp(m.groupValues[1])
                val endTs = normalizeSrtTimestamp(m.groupValues[2])
                i++
                val body = ArrayList<String>()
                while (i < lines.size && lines[i].trim().isNotEmpty()) {
                    val cleaned = stripCaptionTagsAndEntities(lines[i])
                    if (cleaned.isNotBlank()) body.add(cleaned)
                    i++
                }
                val textBody = body.joinToString("\n").trim()
                if (textBody.isNotBlank()) cues.add("$startTs --> $endTs" to textBody)
            }
            i++
        }
        if (cues.isEmpty()) return rawSrt
        return cues.mapIndexed { idx, (time, text) -> "${idx + 1}\n$time\n$text" }.joinToString("\n\n") + "\n"
    }

    private fun normalizeSrtTimestamp(raw: String): String {
        val commaForm = raw.trim().replace('.', ',')
        return if (commaForm.count { it == ':' } == 1) "00:$commaForm" else commaForm
    }

    private fun formatMsToSrtTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val mins = (safe % 3_600_000L) / 60_000L
        val secs = (safe % 60_000L) / 1000L
        val remMs = safe % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, remMs)
    }

    private fun parseClockOrSecondsToMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s.endsWith("s") && !s.endsWith("ms")) {
            return s.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        if (s.endsWith("ms")) return s.removeSuffix("ms").toLongOrNull()
        val parts = s.replace(',', '.').split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val sec = parts[2].toDoubleOrNull() ?: return null
                h * 3_600_000L + m * 60_000L + (sec * 1000.0).toLong()
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val sec = parts[1].toDoubleOrNull() ?: return null
                m * 60_000L + (sec * 1000.0).toLong()
            }
            1 -> s.toDoubleOrNull()?.let { (it * 1000.0).toLong() }
            else -> null
        }
    }

    private fun xmlAttrValue(attrs: String, name: String): String? =
        Regex("""\b$name\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)

    private fun stripCaptionTagsAndEntities(raw: String): String = raw
        .let { ASS_DRAWING_BLOCK_RE.replace(it, "") }
        .replace(Regex("""\{[^}]*\\[^}]*\}"""), "")
        .replace(Regex("""<[^>]+>"""), "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("""&#(\d+);""")) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: ""
        }
        .let { cleaned ->
            val t = cleaned.trim()
            if (PURE_VECTOR_PATH_RE.matches(t)) "" else t
        }
}
