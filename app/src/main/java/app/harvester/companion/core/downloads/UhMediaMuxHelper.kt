package app.harvester.companion.core.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.harvester.companion.UHLog
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request

// --- Section: SubtitleAndCoverFetchers ---

internal data class LocalSubtitleArtifact(
    val file: File,
    val langCode: String,
    val label: String,
)

/**
 * Shared local FFmpeg muxing pipeline for [UhMediaExtractorEngine] and [UhStreamDownloadEngine].
 * Downloads & normalizes subtitle tracks, converts thumbnail cover art to JPEG when needed,
 * and safely muxes video + audio + subtitles + metadata + artwork with non-fatal fallbacks.
 */
internal object UhMediaMuxHelper {

    fun downloadSubtitleFiles(
        workDir: File,
        tracks: List<UhExtractedSubtitleTrack>,
        defaultHeaders: Map<String, String>,
        client: OkHttpClient,
        isCancelledOrPaused: () -> Boolean,
    ): List<LocalSubtitleArtifact> {
        if (tracks.isEmpty()) return emptyList()
        val out = ArrayList<LocalSubtitleArtifact>(tracks.size)
        tracks.forEachIndexed { idx, track ->
            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            if (track.url.isBlank()) return@forEachIndexed

            val cachedSrt = File(workDir, "sub_$idx.srt")
            if (cachedSrt.isFile && cachedSrt.length() > 8L) {
                out.add(LocalSubtitleArtifact(cachedSrt, track.langCode, track.label))
                return@forEachIndexed
            }

            val rawExt = track.ext.lowercase(Locale.ROOT).ifBlank { "vtt" }.take(6)
            val rawFile = File(workDir, "sub_${idx}_raw.$rawExt")
            val hdrs = if (track.httpHeaders.isNotEmpty()) track.httpHeaders else defaultHeaders
            val rawText = fetchSubtitlePayloadText(
                subUrl = track.url,
                headers = hdrs,
                client = client,
                isCancelledOrPaused = isCancelledOrPaused,
            ) ?: return@forEachIndexed

            if (rawExt == "ass" || rawExt == "ssa") {
                val assOut = File(workDir, "sub_$idx.$rawExt")
                assOut.writeText(rawText, Charsets.UTF_8)
                out.add(LocalSubtitleArtifact(assOut, track.langCode, track.label))
                return@forEachIndexed
            }

            val normalizedSrt = convertSubtitleTextToSrt(rawText, rawExt)
            if (normalizedSrt.isNotBlank()) {
                cachedSrt.writeText(normalizedSrt, Charsets.UTF_8)
                out.add(LocalSubtitleArtifact(cachedSrt, track.langCode, track.label))
                return@forEachIndexed
            }

            rawFile.writeText(rawText, Charsets.UTF_8)
            val convCmd = arrayOf(
                "-y", "-protocol_whitelist", "file",
                "-i", rawFile.absolutePath,
                "-c:s", "srt",
                cachedSrt.absolutePath,
            )
            val convSession = FFmpegKit.executeWithArguments(convCmd)
            if (ReturnCode.isSuccess(convSession.returnCode) && cachedSrt.isFile && cachedSrt.length() > 8L) {
                out.add(LocalSubtitleArtifact(cachedSrt, track.langCode, track.label))
            } else {
                UHLog.w("download_warn", "Could not parse subtitle track '${track.label}' ($rawExt)")
            }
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
                add(if (url.contains('?')) "$url&fmt=vtt" else "$url?fmt=vtt")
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

    internal fun convertSubtitleTextToSrt(rawText: String, rawExt: String): String {
        val clean = rawText.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (clean.length < 6) return ""
        val extLower = rawExt.lowercase(Locale.ROOT)
        if (extLower == "srt" && !clean.startsWith("WEBVTT", true) && !clean.startsWith("<")) {
            return renumberSrtCues(clean)
        }
        if (clean.startsWith("WEBVTT", true) || extLower == "vtt" || clean.contains("-->")) {
            val vttOut = convertWebVttToSrt(clean)
            if (vttOut.isNotBlank()) return vttOut
        }
        if (clean.startsWith("<") || extLower == "srv3" || extLower == "ttml" || extLower == "xml") {
            val xmlOut = convertXmlTimedTextToSrt(clean)
            if (xmlOut.isNotBlank()) return xmlOut
        }
        return ""
    }

    private fun convertWebVttToSrt(vtt: String): String {
        val lines = vtt.split('\n')
        val cues = ArrayList<Pair<String, String>>()
        val tsRegex = Regex("""^((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})\s*-->\s*((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})(?:[^\S\n].*)?$""")
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("WEBVTT", true) || line.startsWith("Kind:", true) || line.startsWith("Language:", true)) {
                i++
                continue
            }
            if (line.startsWith("NOTE", true) || line.startsWith("STYLE", true) || line.startsWith("REGION", true)) {
                i++
                while (i < lines.size && lines[i].trim().isNotEmpty()) i++
                i++
                continue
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
                if (textBody.isNotBlank()) {
                    cues.add("$startTs --> $endTs" to textBody)
                }
            }
            i++
        }
        if (cues.isEmpty()) return ""
        return cues.mapIndexed { idx, (time, text) -> "${idx + 1}\n$time\n$text" }.joinToString("\n\n") + "\n"
    }

    private fun convertXmlTimedTextToSrt(xml: String): String {
        val cues = ArrayList<Pair<String, String>>()
        // Pattern 1: YouTube srv3 <p t="ms" d="ms">...</p> or <p begin="..." end="..." / dur="...">...</p>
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
            // Pattern 2: YouTube srv1 <text start="sec" dur="sec">...</text>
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
        val colonCount = commaForm.count { it == ':' }
        return if (colonCount == 1) "00:$commaForm" else commaForm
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
        if (s.endsWith("ms")) {
            return s.removeSuffix("ms").toLongOrNull()
        }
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
        .trim()

    fun downloadCoverArtwork(
        workDir: File,
        thumbnailUrl: String,
        headers: Map<String, String>,
        client: OkHttpClient,
    ): File? {
        if (!thumbnailUrl.startsWith("http", true)) return null
        val cachedCover = File(workDir, "cover.jpg")
        if (cachedCover.isFile && cachedCover.length() > 512L) return cachedCover

        return runCatching {
            val req = Request.Builder().url(thumbnailUrl).get().apply {
                headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.let {
                    if (it.isNotBlank()) header("Referer", it)
                }
            }.build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val bytes = resp.body?.bytes() ?: return@runCatching null
                if (bytes.size < 256) return@runCatching null
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
                FileOutputStream(cachedCover).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    out.flush()
                }
                bmp.recycle()
                cachedCover.takeIf { it.isFile && it.length() > 512L }
            }
        }.getOrNull()
    }

    // --- Section: UnifiedFfmpegMuxing ---

    fun muxMediaWithTracksAndMetadata(
        videoFile: File,
        audioFiles: List<Pair<File, String>>, // file to "lang|label" or label
        subtitleFiles: List<LocalSubtitleArtifact>,
        coverFile: File?,
        title: String,
        artist: String,
        outputFile: File,
        outputExt: String,
        primaryIsTs: Boolean = false,
    ) {
        val extLower = outputExt.lowercase(Locale.ROOT)
        val isMkv = extLower == "mkv"

        fun tryExecute(
            includeSubs: Boolean,
            includeCover: Boolean,
            audioCodec: String?,
            targetFile: File = outputFile,
            targetExt: String = extLower,
        ): Boolean {
            if (targetFile.exists()) targetFile.delete()
            val targetIsMkv = targetExt == "mkv"
            val targetIsMp4 = targetExt == "mp4"
            val targetFastStart = targetExt == "mp4" || targetExt == "m4a"
            val args = ArrayList<String>().apply {
                add("-y"); add("-protocol_whitelist"); add("file")
                add("-i"); add(videoFile.absolutePath)

                var nextInput = 1
                val audioStartIdx = nextInput
                audioFiles.forEach { (af, _) -> add("-i"); add(af.absolutePath); nextInput++ }

                val subsToUse = if (includeSubs) subtitleFiles else emptyList()
                val subStartIdx = nextInput
                subsToUse.forEach { sub -> add("-i"); add(sub.file.absolutePath); nextInput++ }

                val coverInputIdx = if (includeCover && coverFile != null && coverFile.isFile && targetIsMp4) {
                    add("-i"); add(coverFile.absolutePath)
                    nextInput++
                } else {
                    -1
                }

                add("-map"); add("0:v:0")
                if (audioFiles.isEmpty()) {
                    add("-map"); add("0:a?")
                } else {
                    audioFiles.forEachIndexed { idx, (_, tag) ->
                        add("-map"); add("${audioStartIdx + idx}:a:0")
                        val parts = tag.split('|', limit = 2)
                        val lang = if (parts.size == 2) parts[0].trim() else ""
                        val aLabel = (if (parts.size == 2) parts[1] else parts[0]).trim()
                        if (lang.isNotBlank()) { add("-metadata:s:a:$idx"); add("language=${iso6392OrRaw(lang)}") }
                        if (aLabel.isNotBlank()) { add("-metadata:s:a:$idx"); add("title=$aLabel") }
                    }
                }

                subsToUse.forEachIndexed { idx, sub ->
                    add("-map"); add("${subStartIdx + idx}:s:0")
                    if (sub.langCode.isNotBlank()) {
                        add("-metadata:s:s:$idx"); add("language=${iso6392OrRaw(sub.langCode)}")
                    }
                    if (sub.label.isNotBlank()) {
                        add("-metadata:s:s:$idx"); add("title=${sub.label}")
                    }
                }

                if (coverInputIdx >= 0) {
                    add("-map"); add("$coverInputIdx:v:0")
                    add("-disposition:v:1"); add("attached_pic")
                }

                add("-c:v:0"); add("copy")
                if (coverInputIdx >= 0) {
                    add("-c:v:1"); add("copy")
                }

                if (audioCodec == null) {
                    add("-c:a"); add("copy")
                    if (primaryIsTs && audioFiles.isEmpty()) {
                        add("-bsf:a"); add("aac_adtstoasc")
                    }
                } else {
                    add("-c:a"); add(audioCodec); add("-b:a"); add("192k")
                }

                if (subsToUse.isNotEmpty()) {
                    add("-c:s")
                    add(if (targetIsMp4) "mov_text" else "srt")
                }

                if (includeCover && coverFile != null && coverFile.isFile && targetIsMkv) {
                    add("-attach"); add(coverFile.absolutePath)
                    add("-metadata:s:t"); add("mimetype=image/jpeg")
                    add("-metadata:s:t"); add("filename=cover.jpg")
                }

                if (title.isNotBlank()) { add("-metadata"); add("title=$title") }
                if (artist.isNotBlank()) { add("-metadata"); add("artist=$artist") }

                if (audioFiles.isNotEmpty()) add("-shortest")
                if (targetFastStart) {
                    add("-movflags"); add("+faststart")
                }
                add(targetFile.absolutePath)
            }.toTypedArray()

            val sess = FFmpegKit.executeWithArguments(args)
            return ReturnCode.isSuccess(sess.returnCode) && targetFile.isFile && targetFile.length() > 0L
        }

        val fallbackCodec = if (extLower == "webm") "libopus" else "aac"
        var ok = tryExecute(includeSubs = true, includeCover = true, audioCodec = null)
            || tryExecute(includeSubs = true, includeCover = true, audioCodec = fallbackCodec)
            || (coverFile != null && tryExecute(includeSubs = true, includeCover = false, audioCodec = null))
            || (coverFile != null && tryExecute(includeSubs = true, includeCover = false, audioCodec = fallbackCodec))

        // If user selected subtitles and target container rejected mov_text/subtitle codec (e.g., MP4),
        // retry muxing into Matroska (.mkv) so user subtitles are preserved rather than silently dropped.
        if (!ok && subtitleFiles.isNotEmpty() && !isMkv) {
            val mkvTemp = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.subfallback.mkv")
            val mkvOk = tryExecute(includeSubs = true, includeCover = false, audioCodec = null, targetFile = mkvTemp, targetExt = "mkv")
                || tryExecute(includeSubs = true, includeCover = false, audioCodec = fallbackCodec, targetFile = mkvTemp, targetExt = "mkv")
            if (mkvOk && mkvTemp.isFile && mkvTemp.length() > 0L) {
                if (outputFile.exists()) outputFile.delete()
                if (!mkvTemp.renameTo(outputFile)) {
                    mkvTemp.copyTo(outputFile, overwrite = true)
                    mkvTemp.delete()
                }
                ok = true
            } else {
                mkvTemp.delete()
            }
        }

        if (!ok) {
            ok = (subtitleFiles.isNotEmpty() && tryExecute(includeSubs = false, includeCover = false, audioCodec = fallbackCodec))
                || tryExecute(includeSubs = false, includeCover = false, audioCodec = fallbackCodec)
        }

        if (!ok) {
            UHLog.w("download_warn", "Local FFmpeg mux failed for ${outputFile.name}")
            throw IllegalStateException("Could not combine media streams cleanly")
        }
    }

    fun applyCoverAndMetadataToAudio(
        inputAudio: File,
        coverFile: File?,
        title: String,
        artist: String,
        outputFile: File,
        targetExt: String,
    ) {
        val extLower = targetExt.lowercase(Locale.ROOT)
        val canAttachPic = coverFile != null && coverFile.isFile && (extLower == "m4a" || extLower == "mp3")
        val codecArgs = when (extLower) {
            "opus" -> listOf("-c:a", "libopus", "-b:a", "160k")
            "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", "192k")
            else -> listOf("-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart")
        }

        fun runPass(withCover: Boolean, copyAudio: Boolean): Boolean {
            if (outputFile.exists()) outputFile.delete()
            val args = ArrayList<String>().apply {
                add("-y"); add("-protocol_whitelist"); add("file")
                add("-i"); add(inputAudio.absolutePath)
                if (withCover && canAttachPic) {
                    add("-i"); add(coverFile.absolutePath)
                    add("-map"); add("0:a:0")
                    add("-map"); add("1:v:0")
                    add("-c:v"); add("copy")
                    add("-disposition:v:0"); add("attached_pic")
                } else {
                    add("-vn")
                }
                if (copyAudio) {
                    add("-c:a"); add("copy")
                    if (extLower == "m4a") { add("-movflags"); add("+faststart") }
                } else {
                    addAll(codecArgs)
                }
                if (title.isNotBlank()) { add("-metadata"); add("title=$title") }
                if (artist.isNotBlank()) { add("-metadata"); add("artist=$artist") }
                add(outputFile.absolutePath)
            }.toTypedArray()
            val sess = FFmpegKit.executeWithArguments(args)
            return ReturnCode.isSuccess(sess.returnCode) && outputFile.isFile && outputFile.length() > 0L
        }

        val ok = runPass(withCover = canAttachPic, copyAudio = true)
            || runPass(withCover = canAttachPic, copyAudio = false)
            || (canAttachPic && runPass(withCover = false, copyAudio = true))
            || runPass(withCover = false, copyAudio = false)

        if (!ok) {
            throw IllegalStateException("Could not save audio-only file")
        }
    }

    private fun iso6392OrRaw(code: String): String {
        val base = code.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        return when (base) {
            "en" -> "eng"
            "ja" -> "jpn"
            "es" -> "spa"
            "hi" -> "hin"
            "fr" -> "fre"
            "de" -> "ger"
            "ko" -> "kor"
            "zh" -> "chi"
            "ar" -> "ara"
            "pt" -> "por"
            "ru" -> "rus"
            "it" -> "ita"
            "id" -> "ind"
            else -> base.take(3).ifBlank { "und" }
        }
    }
}
