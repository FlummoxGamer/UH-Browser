package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.lang.reflect.Method
import java.net.URI
import java.util.Locale
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse

// --- Section: SharedRuntimeAndCookieParsers ---

internal object UhMediaExtractorParsers {

    internal data class PyBridgeRefs(
        val builtins: Any,
        val pyGlobals: Any,
        val callAttr: Method,
    )

    fun discoverJsRuntimeBinary(appCtx: Context): Pair<String, String> {
        val libDir = runCatching { File(appCtx.applicationInfo.nativeLibraryDir) }.getOrNull() ?: return "" to ""
        val denoCandidates = listOf(File(libDir, "libdeno.so"), File(libDir, "deno"))
        denoCandidates.firstOrNull {
            it.isFile && it.canExecute() && UhAndroidJsRuntimeBridge.testQuickJsBinary(it.absolutePath)
        }?.let { return "deno" to it.absolutePath }

        val qjsCandidates = listOf(File(libDir, "libqjs.so"), File(libDir, "qjs"), File(libDir, "libquickjs.so"))
        qjsCandidates.firstOrNull {
            it.isFile && it.canExecute() && UhAndroidJsRuntimeBridge.testQuickJsBinary(it.absolutePath)
        }?.let { return "quickjs" to it.absolutePath }
        return "" to ""
    }

    fun discoverQuickJsBinaryPath(appCtx: Context): String = discoverJsRuntimeBinary(appCtx).second

    fun discoverFfmpegBinaryPath(appCtx: Context): String {
        val libDir = runCatching { File(appCtx.applicationInfo.nativeLibraryDir) }.getOrNull()
        val candidates = listOfNotNull(
            libDir?.let { File(it, "libffmpeg_bin.so") },
            libDir?.let { File(it, "ffmpeg") },
        )
        return candidates.firstOrNull { it.isFile && it.canExecute() }?.absolutePath.orEmpty()
    }

    fun normalizeYouTubeUrlForBeta(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        val path = uri.rawPath.orEmpty()
        var videoId: String? = null
        if (host == "youtu.be") {
            videoId = path.trim('/').substringBefore('/').takeIf { it.isNotBlank() }
        } else if (host == "youtube.com" || host.endsWith(".youtube.com")) {
            when {
                path.startsWith("/shorts/") -> videoId = path.removePrefix("/shorts/").substringBefore('/').takeIf { it.isNotBlank() }
                path.startsWith("/live/") -> videoId = path.removePrefix("/live/").substringBefore('/').takeIf { it.isNotBlank() }
                path.startsWith("/embed/") -> videoId = path.removePrefix("/embed/").substringBefore('/').takeIf { it.isNotBlank() }
                path == "/watch" || path.isBlank() || path == "/" -> {
                    val query = uri.rawQuery.orEmpty()
                    for (pair in query.split('&')) {
                        val eq = pair.indexOf('=')
                        if (eq > 0 && pair.substring(0, eq).equals("v", ignoreCase = true)) {
                            videoId = pair.substring(eq + 1).trim().takeIf { it.isNotBlank() }
                            break
                        }
                    }
                }
            }
        }
        return if (!videoId.isNullOrBlank()) "https://www.youtube.com/watch?v=$videoId" else trimmed
    }

    // --- Section: PythonProbeJsonParser ---

    fun parsePythonProbeJson(
        root: JSONObject,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
    ): UhExtractedMedia {
        val title = root.optString("title", "").trim().ifBlank { fallbackTitle.ifBlank { "Video" } }
        val uploader = root.optString("uploader", "").trim().ifBlank { root.optString("channel", "").trim() }
        val thumb = root.optString("thumbnail", "").trim().ifBlank { fallbackArtwork }
        val durationSec = root.optDouble("duration", 0.0).let {
            if (it.isFinite() && it > 0.0) it.toLong() else fallbackDurationSec.coerceAtLeast(0L)
        }
        val rootHeaders = parseJsonStringMap(root.optJSONObject("http_headers"))
        val arr = root.optJSONArray("formats")
        val rawVideos = LinkedHashMap<String, UhExtractedFormat>()
        val rawAudios = ArrayList<UhExtractedAudioTrack>()

        if (arr != null) {
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val fid = f.optString("format_id", "").trim()
                if (fid.isEmpty()) continue
                val ext = f.optString("ext", "mp4").lowercase(Locale.ROOT)
                val proto = f.optString("protocol", "").lowercase(Locale.ROOT)
                if (proto.contains("mhtml") || ext == "mhtml") continue
                val vcodec = f.optString("vcodec", "none").lowercase(Locale.ROOT)
                val acodec = f.optString("acodec", "none").lowercase(Locale.ROOT)
                val rawDirect = f.optString("url", "").trim()
                val isSegmented = proto.contains("m3u8") || proto.contains("dash") ||
                    rawDirect.contains(".m3u8", true) || rawDirect.contains(".mpd", true)
                val safeDirectUrl = if (!isSegmented && rawDirect.startsWith("http", true)) rawDirect else ""
                val fmtHeaders = rootHeaders + parseJsonStringMap(f.optJSONObject("http_headers"))

                val exact = f.optLong("filesize", 0L).coerceAtLeast(0L)
                val clenFromUrl = extractClenFromUrl(safeDirectUrl)
                val approx = f.optLong("filesize_approx", 0L).coerceAtLeast(0L)
                val tbrBps = f.optDouble("tbr", 0.0).let { if (it.isFinite() && it > 0.0) (it * 1000.0).toLong() else 0L }
                val abrBps = f.optDouble("abr", 0.0).let { if (it.isFinite() && it > 0.0) (it * 1000.0).toLong() else 0L }
                val asrHz = f.optInt("asr", 0).coerceAtLeast(0)
                val sizePair = when {
                    exact > 0L -> exact to false
                    clenFromUrl > 0L -> clenFromUrl to false
                    approx > 0L -> approx to true
                    vcodec == "none" && abrBps > 0L && durationSec > 0L -> estimateBytes(abrBps, durationSec) to true
                    tbrBps > 0L && durationSec > 0L -> estimateBytes(tbrBps, durationSec) to true
                    abrBps > 0L && durationSec > 0L -> estimateBytes(abrBps, durationSec) to true
                    else -> 0L to false
                }

                if (vcodec == "none" && acodec != "none") {
                    val lang = f.optString("language", "").trim().lowercase(Locale.ROOT)
                    val note = f.optString("format_note", "").trim()
                    val role = when {
                        note.contains("original", true) -> "Original"
                        note.contains("dubbed", true) -> "Dubbed"
                        note.contains("descriptive", true) -> "Descriptive"
                        else -> ""
                    }
                    val langName = resolveLanguageDisplay(lang)
                    val computedBitrate = if (sizePair.first > 0L && durationSec > 0L) (sizePair.first * 8L) / durationSec else 0L
                    val audioBps = maxOf(abrBps, tbrBps, computedBitrate)
                    val kbps = (audioBps / 1000L).toInt()
                    val codecTag = audioCodecLabel(acodec, ext)
                    val outExt = when (codecTag) {
                        "Opus" -> "opus"
                        "MP3" -> "mp3"
                        else -> "m4a"
                    }
                    val outMime = UhMediaSelectionHelpers.mimeForExt(outExt)
                    val label = buildRealAudioLabel(langName, note, codecTag, kbps, asrHz)
                    val isDefault = note.contains("original", true) ||
                        note.contains("default", true) ||
                        f.optInt("language_preference", 0) > 0
                    rawAudios.add(
                        UhExtractedAudioTrack(
                            id = "yt_a_$fid",
                            label = label,
                            langCode = lang,
                            formatSelector = fid,
                            directUrl = safeDirectUrl,
                            ext = outExt,
                            mime = outMime,
                            bitrateBps = audioBps,
                            sizeBytes = sizePair.first,
                            isEstimatedSize = sizePair.second,
                            isDefault = isDefault,
                            httpHeaders = fmtHeaders,
                            sourceEngine = ENGINE_TIER_ALPHA,
                            codec = codecTag,
                            role = role,
                            sampleRateHz = asrHz,
                            isSegmentedStream = isSegmented,
                        ),
                    )
                } else if (vcodec != "none") {
                    val height = f.optInt("height", 0).coerceAtLeast(0)
                    if (height <= 0) continue
                    val fps = f.optDouble("fps", 0.0).let { if (it.isFinite() && it > 0.0) it.toInt() else 0 }
                    val outExt = if (ext == "webm") "webm" else "mp4"
                    val isVideoOnly = acodec == "none"
                    val fpsTag = if (fps >= 50) "$fps" else ""
                    val key = "${height}_${fps >= 50}_${outExt}_$isVideoOnly"
                    val fmt = UhExtractedFormat(
                        id = "yt_v_$fid",
                        label = "${height}p$fpsTag",
                        formatSelector = fid,
                        directUrl = safeDirectUrl,
                        ext = outExt,
                        mime = UhMediaSelectionHelpers.mimeForExt(outExt),
                        height = height,
                        fps = fps,
                        vcodecBadge = codecBadge(vcodec),
                        bitrateBps = tbrBps,
                        sizeBytes = sizePair.first,
                        isEstimatedSize = sizePair.second,
                        isVideoOnly = isVideoOnly,
                        sourceEngine = ENGINE_TIER_ALPHA,
                        httpHeaders = fmtHeaders,
                        isSegmentedStream = isSegmented,
                    )
                    val prev = rawVideos[key]
                    if (prev == null || fmt.sizeBytes > prev.sizeBytes || (fmt.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264")) {
                        rawVideos[key] = fmt
                    }
                }
            }
        }

        val subs = ArrayList<UhExtractedSubtitleTrack>()
        collectSubtitlesFromJson(root.optJSONObject("subtitles"), isAuto = false, rootHeaders = rootHeaders, out = subs)
        collectSubtitlesFromJson(root.optJSONObject("automatic_captions"), isAuto = true, rootHeaders = rootHeaders, out = subs)

        val chaptersArr = root.optJSONArray("chapters")
        val chapters = if (chaptersArr != null) {
            buildList {
                for (i in 0 until chaptersArr.length()) {
                    val ch = chaptersArr.optJSONObject(i) ?: continue
                    val chTitle = ch.optString("title", "").trim().ifBlank { "Chapter ${i + 1}" }
                    val startMs = (ch.optDouble("start_time", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                    val endMs = (ch.optDouble("end_time", 0.0) * 1000.0).toLong().coerceAtLeast(startMs)
                    if (endMs > startMs) add(UhChapterItem(title = chTitle, startMs = startMs, endMs = endMs))
                }
            }
        } else {
            emptyList()
        }

        val entriesArr = root.optJSONArray("entries")
        val playlistEntries = parsePythonPlaylistEntries(entriesArr, fallbackThumb = thumb)
        val isPlaylist = playlistEntries.isNotEmpty() && (root.optString("_type", "") == "playlist" || rawVideos.isEmpty())

        return UhExtractedMedia(
            pageUrl = pageUrl,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumb,
            durationSec = durationSec,
            sourceEngine = ENGINE_TIER_ALPHA,
            videoFormats = sortVideoFormats(rawVideos.values),
            audioTracks = dedupeAudioTracks(rawAudios),
            subtitleTracks = subs.distinctBy { "${it.langCode.lowercase(Locale.ROOT)}|${it.isAutoGenerated}" },
            chapters = chapters,
            playlistEntries = playlistEntries,
            playlistTitle = if (isPlaylist) title else "",
            isPlaylist = isPlaylist,
        )
    }

    private fun parsePythonPlaylistEntries(entries: JSONArray?, fallbackThumb: String): List<UhPlaylistEntry> {
        if (entries == null || entries.length() == 0) return emptyList()
        val out = ArrayList<UhPlaylistEntry>(entries.length().coerceAtMost(100))
        for (i in 0 until entries.length().coerceAtMost(100)) {
            val e = entries.optJSONObject(i) ?: continue
            val rawUrl = e.optString("webpage_url", "").ifBlank { e.optString("url", "") }.trim()
            val id = e.optString("id", "").trim()
            val resolvedUrl = when {
                rawUrl.startsWith("http", true) -> rawUrl
                id.isNotBlank() && e.optString("ie_key", "").contains("Youtube", true) -> "https://www.youtube.com/watch?v=$id"
                else -> ""
            }
            if (resolvedUrl.isBlank()) continue
            val eTitle = e.optString("title", "").trim().ifBlank { "Video ${i + 1}" }
            val dur = e.optDouble("duration", 0.0).let { if (it.isFinite() && it > 0.0) it.toLong() else 0L }
            val eThumb = e.optString("thumbnail", "").ifBlank {
                e.optJSONArray("thumbnails")?.let { arr ->
                    if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url", "").orEmpty() else ""
                }.orEmpty()
            }.ifBlank { fallbackThumb }
            out.add(
                UhPlaylistEntry(
                    id = id.ifBlank { "pl_$i" },
                    title = eTitle,
                    url = resolvedUrl,
                    durationSec = dur,
                    uploader = e.optString("uploader", "").ifBlank { e.optString("channel", "") }.trim(),
                    thumbnailUrl = eThumb,
                    index = i,
                ),
            )
        }
        return out
    }

    private fun collectSubtitlesFromJson(
        obj: JSONObject?,
        isAuto: Boolean,
        rootHeaders: Map<String, String>,
        out: MutableList<UhExtractedSubtitleTrack>,
    ) {
        if (obj == null) return
        val deviceLang = Locale.getDefault().language.lowercase(Locale.ROOT).ifBlank { "en" }
        val keys = obj.keys()
        val collected = ArrayList<UhExtractedSubtitleTrack>()
        while (keys.hasNext()) {
            val lang = keys.next().trim()
            if (lang.isBlank() || lang == "live_chat") continue
            val entries = obj.optJSONArray(lang) ?: continue
            val bestEntry = pickBestSubJsonEntry(entries) ?: continue
            val url = bestEntry.optString("url", "").trim()
            if (!url.startsWith("http", true)) continue
            val ext = bestEntry.optString("ext", "vtt").lowercase(Locale.ROOT).ifBlank { "vtt" }
            val rawName = bestEntry.optString("name", "").trim()
            val label = if (rawName.isNotBlank()) {
                rawName
            } else {
                val baseLang = resolveLanguageDisplay(lang).ifBlank { lang.uppercase(Locale.ROOT) }
                if (isAuto && !baseLang.contains("auto", true)) "$baseLang (Auto)" else baseLang
            }
            collected.add(
                UhExtractedSubtitleTrack(
                    id = "py_sub_${if (isAuto) "a" else "m"}_$lang",
                    langCode = lang,
                    label = label,
                    url = url,
                    ext = ext,
                    isAutoGenerated = isAuto,
                    httpHeaders = rootHeaders,
                ),
            )
        }
        // Keep ALL creator-uploaded and auto-generated subtitle tracks without truncation.
        val sorted = if (isAuto) {
            collected.sortedWith(
                compareBy<UhExtractedSubtitleTrack> {
                    val base = it.langCode.lowercase(Locale.ROOT).substringBefore('-')
                    when (base) {
                        deviceLang -> 0
                        "en" -> 1
                        else -> 2
                    }
                }.thenBy { it.label },
            )
        } else {
            collected.sortedBy { it.label }
        }
        out.addAll(sorted)
    }

    private fun pickBestSubJsonEntry(entries: JSONArray): JSONObject? {
        val priority = listOf("vtt", "srt", "ttml", "ass", "ssa", "srv3")
        var fallback: JSONObject? = null
        for (wanted in priority) {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                val url = item.optString("url", "")
                if (!url.startsWith("http", true)) continue
                if (fallback == null) fallback = item
                if (item.optString("ext", "").equals(wanted, true)) return item
            }
        }
        return fallback
    }

    // --- Section: SharedFormattingAndCookieHelpers ---

    fun extractClenFromUrl(url: String): Long {
        if (!url.contains("clen=", ignoreCase = true)) return 0L
        return Regex("""(?:^|[?&])clen=(\d+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    fun resolveLanguageDisplay(lang: String): String {
        if (lang.isBlank()) return ""
        return runCatching {
            Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang.uppercase(Locale.ROOT) }
        }.getOrDefault(lang.uppercase(Locale.ROOT))
    }

    fun audioCodecLabel(acodec: String, ext: String): String {
        val a = acodec.lowercase(Locale.ROOT)
        return when {
            a.contains("opus") -> "Opus"
            a.contains("mp3") || ext == "mp3" -> "MP3"
            a.contains("vorbis") -> "Vorbis"
            a.contains("flac") -> "FLAC"
            else -> "M4A"
        }
    }

    fun buildRealAudioLabel(langOrRole: String, note: String, codecTag: String, kbps: Int, asrHz: Int): String {
        val cleanNote = note.replace(Regex("""\b(tiny|low|medium|high|ultralow|audio only|audio\s*\d+)\b""", RegexOption.IGNORE_CASE), "").trim()
        val parts = ArrayList<String>()
        val mainName = langOrRole.ifBlank { cleanNote }.ifBlank { "Original" }
        parts.add(mainName)
        if (cleanNote.isNotBlank() && !mainName.contains(cleanNote, true)) parts.add(cleanNote)
        if (codecTag.isNotBlank()) parts.add(codecTag)
        val joined = parts.joinToString(" • ")
        return when {
            kbps > 0 -> "$joined ($kbps kbps)"
            asrHz > 0 -> "$joined (${asrHz / 1000} kHz)"
            else -> joined
        }
    }

    private fun parseJsonStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k, "").trim()
            if (v.isNotBlank()) out[k] = v
        }
        return out
    }

    fun dedupeAudioTracks(list: List<UhExtractedAudioTrack>): List<UhExtractedAudioTrack> {
        val byKey = LinkedHashMap<String, UhExtractedAudioTrack>()
        list.sortedWith(compareByDescending<UhExtractedAudioTrack> { it.isDefault }.thenByDescending { it.bitrateBps })
            .forEach { t ->
                val baseLang = t.langCode.lowercase(Locale.ROOT).ifBlank {
                    t.label.substringBefore(" •").substringBefore(" (").lowercase(Locale.ROOT)
                }
                val roleKey = t.role.lowercase(Locale.ROOT)
                val codecKey = t.codec.ifBlank { t.ext }.lowercase(Locale.ROOT)
                val bitrateTier = (t.bitrateBps / 16_000L).coerceAtLeast(0L)
                val key = "$baseLang|$roleKey|$codecKey|$bitrateTier"
                val prev = byKey[key]
                if (prev == null || t.bitrateBps > prev.bitrateBps) byKey[key] = t
            }
        return byKey.values.toList()
    }

    fun sortVideoFormats(values: Collection<UhExtractedFormat>): List<UhExtractedFormat> =
        values.sortedWith(
            compareByDescending<UhExtractedFormat> { it.height }
                .thenBy { if (it.ext == "mp4") 0 else 1 }
                .thenByDescending { it.fps }
                .thenBy { if (it.vcodecBadge == "H.264") 0 else 1 },
        )

    fun estimateBytes(bps: Long, durationSec: Long): Long =
        if (bps > 0L && durationSec > 0L) (bps * durationSec) / 8L else 0L

    fun codecBadge(codec: String): String = when {
        codec.startsWith("av01") -> "AV1"
        codec.startsWith("vp9") || codec.startsWith("vp09") -> "VP9"
        codec.startsWith("avc") || codec.startsWith("h264") -> "H.264"
        codec.startsWith("hev") || codec.startsWith("hvc") -> "HEVC"
        else -> ""
    }

    fun writeCookieFile(tempDir: File, url: String, headers: Map<String, String>): File? {
        val cookieHeader = headers.entries.firstOrNull { it.key.equals("Cookie", true) }?.value
        if (cookieHeader.isNullOrBlank()) return null
        val parsedUri = runCatching { URI(url) }.getOrNull() ?: return null
        val rawHost = parsedUri.host.orEmpty().lowercase(Locale.ROOT)
        if (rawHost.isBlank()) return null
        val isHttps = parsedUri.scheme.equals("https", ignoreCase = true)
        val secureFlag = if (isHttps) "TRUE" else "FALSE"
        val netscapeDomain = when {
            rawHost == "youtu.be" || rawHost == "youtube.com" || rawHost.endsWith(".youtube.com") -> ".youtube.com"
            rawHost.startsWith("www.") -> ".${rawHost.removePrefix("www.")}"
            else -> ".$rawHost"
        }
        val futureExpiry = (System.currentTimeMillis() / 1000L) + 86400L * 30L
        tempDir.mkdirs()
        val cookieFile = File(tempDir, "c_${System.nanoTime()}.txt")
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        var count = 0
        cookieHeader.split(';').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val n = pair.substring(0, idx).trim()
                val v = pair.substring(idx + 1).trim()
                if (n.isNotEmpty() && v.isNotEmpty() && !n.contains('\t') && !v.contains('\n')) {
                    sb.append(netscapeDomain).append("\tTRUE\t/\t").append(secureFlag).append('\t')
                        .append(futureExpiry).append('\t').append(n).append('\t').append(v).append('\n')
                    count++
                }
            }
        }
        if (count == 0) return null
        cookieFile.writeText(sb.toString())
        return cookieFile
    }
}
