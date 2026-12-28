package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import dev.ffmpegkit_maintained.ytdlp.YtDlpException
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest
import java.io.File
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.state.content.DownloadState
import okhttp3.Headers
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo

// --- Section: ExtractedMediaModels ---

internal const val AUDIO_MODE_ALL_MKV = "__all_mkv__"

internal data class UhExtractedAudioTrack(
    val id: String,
    val label: String,
    val langCode: String = "",
    val formatSelector: String = "",
    val directUrl: String = "",
    val ext: String = "m4a",
    val mime: String = "audio/mp4",
    val bitrateBps: Long = 0L,
    val sizeBytes: Long = 0L,
    val isEstimatedSize: Boolean = false,
    val isDefault: Boolean = false,
)

internal data class UhExtractedFormat(
    val id: String,
    val label: String,
    val formatSelector: String = "",
    val directUrl: String = "",
    val ext: String,
    val mime: String,
    val height: Int = 0,
    val fps: Int = 0,
    val vcodecBadge: String = "",
    val bitrateBps: Long = 0L,
    val sizeBytes: Long = 0L,
    val isEstimatedSize: Boolean = false,
    val isAudioOnly: Boolean = false,
    val isVideoOnly: Boolean = false,
    val sourceEngine: String = "ytdlp", // "newpipe" | "ytdlp"
)

internal data class UhExtractedMedia(
    val pageUrl: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String,
    val durationSec: Long,
    val sourceEngine: String,
    val videoFormats: List<UhExtractedFormat>,
    val audioTracks: List<UhExtractedAudioTrack>,
)

internal data class UhExtractorTaskMeta(
    val pageUrl: String,
    val videoFormat: UhExtractedFormat,
    val selectedAudioTracks: List<UhExtractedAudioTrack>,
    val outputExt: String,
    val outputMime: String,
    val isPrivate: Boolean,
    val headers: Map<String, String>,
)

// --- Section: ThreeTierMediaExtractorEngine ---

/**
 * Tier 1: Pure-JVM NewPipeExtractor v0.27.1 for YouTube (no external JS runtime binary).
 * Tier 2: Maintained yt-dlp-android 2.0.2 (Chaquopy Python 3.13) for 1,000+ other sites.
 * Tier 3: Hardened native HLS/DASH stream fallback (auto-invoked after 12s timeout or failure).
 * Muxes all audio languages losslessly into MKV by default using the app's existing FFmpegKit.
 */
internal object UhMediaExtractorEngine {

    const val MIME_EXTRACTOR_TASK = "application/x-uh-media-extract"
    const val PROBE_TIMEOUT_MS = 12_000L
    private const val TASK_URL_PREFIX = "uh-extract://"

    private val ytDlpInitLock = Any()
    private val ytDlpReady = AtomicBoolean(false)
    private val newPipeReady = AtomicBoolean(false)
    private val taskMetaCache = ConcurrentHashMap<String, UhExtractorTaskMeta>()

    private val downloadClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun isExtractorTask(url: String, contentType: String?): Boolean =
        url.startsWith(TASK_URL_PREFIX) || contentType.equals(MIME_EXTRACTOR_TASK, ignoreCase = true)

    fun registerTask(taskId: String, meta: UhExtractorTaskMeta): String {
        val url = "$TASK_URL_PREFIX$taskId"
        taskMetaCache[url] = meta
        return url
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    private fun ensureNewPipeInitialized() {
        if (newPipeReady.get()) return
        synchronized(newPipeReady) {
            if (newPipeReady.get()) return
            runCatching {
                NewPipe.init(UhNewPipeOkHttpDownloader(downloadClient), Localization.DEFAULT)
                newPipeReady.set(true)
            }.onFailure { t ->
                UHLog.w("media_dl", "NewPipe init warning: ${t.message}")
            }
        }
    }

    private fun ensureYtDlpInitialized(context: Context): Boolean {
        if (ytDlpReady.get()) return true
        synchronized(ytDlpInitLock) {
            if (ytDlpReady.get()) return true
            return try {
                YtDlp.init(context.applicationContext)
                ytDlpReady.set(true)
                true
            } catch (t: Throwable) {
                UHLog.w("media_dl", "yt-dlp init failed: ${t.message}")
                false
            }
        }
    }

    suspend fun extractMediaInfo(
        context: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
    ): Result<UhExtractedMedia> = withContext(Dispatchers.IO) {
        val cleanUrl = pageUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext Result.failure(IllegalArgumentException("Unsupported page address"))
        }
        val appCtx = context.applicationContext
        val timedResult = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            if (isYouTubeUrl(cleanUrl)) {
                val npRes = extractWithNewPipe(cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate)
                if (npRes.isSuccess) return@withTimeoutOrNull npRes
                extractWithYtDlp(appCtx, cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate, headers)
            } else {
                extractWithYtDlp(appCtx, cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate, headers)
            }
        }
        timedResult ?: Result.failure(IllegalStateException("Timed out after 12 seconds"))
    }

    // --- Section: Tier1NewPipeYouTubeExtractor ---

    private fun extractWithNewPipe(
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
    ): Result<UhExtractedMedia> {
        return try {
            ensureNewPipeInitialized()
            val info = StreamInfo.getInfo(ServiceList.YouTube, pageUrl)
            val title = info.name.orEmpty().trim().ifBlank { fallbackTitle.ifBlank { "Video" } }
            val uploader = info.uploaderName.orEmpty().trim()
            val thumb = info.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { fallbackArtwork }
            val durationSec = info.duration.takeIf { it > 0L } ?: fallbackDurationSec.coerceAtLeast(0L)

            val audioTracks = dedupeAudioTracks(
                info.audioStreams.mapIndexedNotNull { idx, a ->
                    val url = a.content.orEmpty().trim()
                    if (url.isBlank()) return@mapIndexedNotNull null
                    val bps = ((a.itagItem?.bitrate ?: 0).takeIf { it > 0 } ?: (a.averageBitrate.coerceAtLeast(0) * 1000)).toLong()
                    val locale = a.audioLocale
                    val lang = locale?.language.orEmpty().lowercase(Locale.ROOT)
                    val trackLabel = a.audioTrackName?.trim().orEmpty().ifBlank {
                        locale?.getDisplayLanguage(Locale.ENGLISH)?.takeIf { it.isNotBlank() }
                            ?: if (lang.isNotBlank()) lang.uppercase(Locale.ROOT) else "Audio ${idx + 1}"
                    }
                    val suffix = a.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                    val ext = if (suffix == "webm" || a.codec.orEmpty().contains("opus", true)) "webm" else "m4a"
                    val mime = if (ext == "webm") "audio/webm" else "audio/mp4"
                    val estBytes = estimateBytes(bps, durationSec)
                    val kbps = (bps / 1000L).toInt()
                    UhExtractedAudioTrack(
                        id = "np_a_${lang.ifBlank { "def" }}_$idx",
                        label = if (kbps > 0) "$trackLabel ($kbps kbps)" else trackLabel,
                        langCode = lang,
                        directUrl = url,
                        ext = ext,
                        mime = mime,
                        bitrateBps = bps,
                        sizeBytes = estBytes,
                        isEstimatedSize = estBytes > 0L,
                        isDefault = idx == 0 || trackLabel.contains("original", true),
                    )
                },
            )

            val bestMap = LinkedHashMap<String, UhExtractedFormat>()
            fun considerVideo(v: UhExtractedFormat) {
                val key = "${v.height}_${v.fps >= 50}_${v.ext}_${v.isVideoOnly}"
                val prev = bestMap[key]
                if (prev == null || v.bitrateBps > prev.bitrateBps || (v.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264")) {
                    bestMap[key] = v
                }
            }

            (info.videoOnlyStreams + info.videoStreams).forEachIndexed { idx, v ->
                val url = v.content.orEmpty().trim()
                if (url.isBlank()) return@forEachIndexed
                val resStr = v.getResolution().orEmpty()
                val height = Regex("""(\d+)""").find(resStr)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                if (height <= 0) return@forEachIndexed
                val fps = v.fps.coerceAtLeast(0)
                val suffix = v.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                val ext = if (suffix == "webm") "webm" else "mp4"
                val bps = (v.itagItem?.bitrate ?: 0).coerceAtLeast(0).toLong()
                val codec = v.codec.orEmpty().lowercase(Locale.ROOT)
                val badge = codecBadge(codec)
                val estBytes = estimateBytes(bps, durationSec)
                val fpsTag = if (fps >= 50) "$fps" else ""
                considerVideo(
                    UhExtractedFormat(
                        id = "np_v_${height}_${fps}_$idx",
                        label = "${height}p$fpsTag",
                        directUrl = url,
                        ext = ext,
                        mime = if (ext == "webm") "video/webm" else "video/mp4",
                        height = height,
                        fps = fps,
                        vcodecBadge = badge,
                        bitrateBps = bps,
                        sizeBytes = estBytes,
                        isEstimatedSize = estBytes > 0L,
                        isVideoOnly = v.isVideoOnly,
                        sourceEngine = "newpipe",
                    ),
                )
            }

            val videos = sortVideoFormats(bestMap.values)
            if (videos.isEmpty() && audioTracks.isEmpty()) {
                return Result.failure(IllegalStateException("No playable formats returned"))
            }
            Result.success(
                UhExtractedMedia(
                    pageUrl = pageUrl,
                    title = title,
                    uploader = uploader,
                    thumbnailUrl = thumb,
                    durationSec = durationSec,
                    sourceEngine = "newpipe",
                    videoFormats = videos,
                    audioTracks = audioTracks,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "NewPipe probe failed: ${t.message?.take(140)}")
            Result.failure(t)
        }
    }

    // --- Section: Tier2YtDlpExtractor ---

    private fun extractWithYtDlp(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
    ): Result<UhExtractedMedia> {
        if (!ensureYtDlpInitialized(appCtx)) {
            return Result.failure(IllegalStateException("Extractor unavailable on this device"))
        }
        val tempDir = File(appCtx.cacheDir, "uh_probe_${UUID.randomUUID().toString().take(8)}")
        var cookieFile: File? = null
        return try {
            cookieFile = writeCookieFile(tempDir, pageUrl, headers)
            val rawOut = probeYtDlpJsonViaReflection(
                pageUrl = pageUrl,
                isPrivate = isPrivate,
                headers = headers,
                cookiePath = cookieFile?.absolutePath,
            ).trim()
            val jsonStart = rawOut.indexOf('{')
            if (jsonStart < 0) return Result.failure(IllegalStateException("No downloadable formats found"))
            val parsed = parseYtDlpJson(JSONObject(rawOut.substring(jsonStart)), pageUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec)
            if (parsed.videoFormats.isEmpty() && parsed.audioTracks.isEmpty()) {
                Result.failure(IllegalStateException("No playable formats returned"))
            } else {
                Result.success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException ?: ite
            if (!isPrivate) UHLog.w("media_dl", "yt-dlp probe failed: ${cause.message?.take(140)}")
            Result.failure(cause)
        } catch (ye: YtDlpException) {
            if (!isPrivate) UHLog.w("media_dl", "yt-dlp probe failed: ${ye.message?.take(140)}")
            Result.failure(ye)
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "yt-dlp probe error: ${t.message?.take(140)}")
            Result.failure(t)
        } finally {
            runCatching { cookieFile?.delete() }
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * Probes full format/audio metadata using the bundled Chaquopy Python `yt_dlp` module via reflection.
     * Required because yt-dlp-android 2.0.2's `YtDlp.execute(...)` always returns empty stdout and
     * ignores `-J` / `--skip-download`.
     */
    private fun probeYtDlpJsonViaReflection(
        pageUrl: String,
        isPrivate: Boolean,
        headers: Map<String, String>,
        cookiePath: String?,
    ): String {
        val pythonClass = Class.forName("com.chaquo.python.Python")
        val pyObjClass = Class.forName("com.chaquo.python.PyObject")
        val pyInstance = pythonClass.getMethod("getInstance").invoke(null)
            ?: throw IllegalStateException("Python runtime not started")
        val getModule = pythonClass.getMethod("getModule", String::class.java)
        val callAttr = pyObjClass.getMethod("callAttr", String::class.java, Array<Any?>::class.java)

        val builtins = getModule.invoke(pyInstance, "builtins")
            ?: throw IllegalStateException("Python builtins unavailable")
        val pyGlobals = callAttr.invoke(builtins, "dict", emptyArray<Any?>())
            ?: throw IllegalStateException("Could not allocate Python globals")

        val safeHeaders = JSONObject()
        headers.forEach { (k, v) ->
            if (v.isNotBlank() && !k.equals("Cookie", true)) {
                safeHeaders.put(k, v)
            }
        }
        val headersJson = if (safeHeaders.length() > 0) safeHeaders.toString() else ""

        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_url", pageUrl))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_private", isPrivate))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_is_yt", isYouTubeUrl(pageUrl)))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cookie", cookiePath.orEmpty()))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_headers", headersJson))

        val script = """
import json, yt_dlp
_opts = {
    "quiet": True,
    "no_warnings": True,
    "noplaylist": True,
    "skip_download": True,
}
if _uh_private:
    _opts["cachedir"] = False
if _uh_cookie:
    _opts["cookiefile"] = _uh_cookie
if _uh_headers:
    _opts["http_headers"] = json.loads(_uh_headers)
if _uh_is_yt:
    _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "ios", "tv", "mweb"]}}
with yt_dlp.YoutubeDL(_opts) as _ydl:
    _info = _ydl.extract_info(_uh_url, download=False)
_uh_json = json.dumps(_info or {}, default=str)
""".trimIndent()

        callAttr.invoke(builtins, "exec", arrayOf<Any?>(script, pyGlobals))
        val jsonObj = callAttr.invoke(pyGlobals, "get", arrayOf<Any?>("_uh_json"))
        return jsonObj?.toString().orEmpty()
    }

    private fun parseYtDlpJson(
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
                val exact = f.optLong("filesize", 0L).coerceAtLeast(0L)
                val approx = f.optLong("filesize_approx", 0L).coerceAtLeast(0L)
                val tbrBps = f.optDouble("tbr", 0.0).let { if (it.isFinite() && it > 0.0) (it * 1000.0).toLong() else 0L }
                val abrBps = f.optDouble("abr", 0.0).let { if (it.isFinite() && it > 0.0) (it * 1000.0).toLong() else 0L }
                val sizePair = when {
                    exact > 0L -> exact to false
                    approx > 0L -> approx to true
                    tbrBps > 0L && durationSec > 0L -> estimateBytes(tbrBps, durationSec) to true
                    abrBps > 0L && durationSec > 0L -> estimateBytes(abrBps, durationSec) to true
                    else -> 0L to false
                }
                if (vcodec == "none" && acodec != "none") {
                    val lang = f.optString("language", "").trim().lowercase(Locale.ROOT)
                    val note = f.optString("format_note", "").trim()
                    val langName = if (lang.isNotBlank()) Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang.uppercase(Locale.ROOT) } else ""
                    val kbps = (maxOf(abrBps, tbrBps) / 1000L).toInt()
                    val outExt = when {
                        acodec.startsWith("opus") -> "ogg"
                        ext == "webm" -> "webm"
                        else -> "m4a"
                    }
                    val baseLbl = langName.ifBlank { note.ifBlank { "Audio" } }
                    rawAudios.add(
                        UhExtractedAudioTrack(
                            id = "yt_a_$fid",
                            label = if (kbps > 0) "$baseLbl ($kbps kbps)" else baseLbl,
                            langCode = lang,
                            formatSelector = fid,
                            ext = outExt,
                            mime = when (outExt) { "ogg" -> "audio/ogg"; "webm" -> "audio/webm"; else -> "audio/mp4" },
                            bitrateBps = maxOf(abrBps, tbrBps),
                            sizeBytes = sizePair.first,
                            isEstimatedSize = sizePair.second,
                            isDefault = note.contains("original", true) || note.contains("default", true),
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
                        ext = outExt,
                        mime = if (outExt == "webm") "video/webm" else "video/mp4",
                        height = height,
                        fps = fps,
                        vcodecBadge = codecBadge(vcodec),
                        bitrateBps = tbrBps,
                        sizeBytes = sizePair.first,
                        isEstimatedSize = sizePair.second,
                        isVideoOnly = isVideoOnly,
                        sourceEngine = "ytdlp",
                    )
                    val prev = rawVideos[key]
                    if (prev == null || fmt.sizeBytes > prev.sizeBytes || (fmt.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264")) {
                        rawVideos[key] = fmt
                    }
                }
            }
        }

        return UhExtractedMedia(
            pageUrl = pageUrl,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumb,
            durationSec = durationSec,
            sourceEngine = "ytdlp",
            videoFormats = sortVideoFormats(rawVideos.values),
            audioTracks = dedupeAudioTracks(rawAudios),
        )
    }

    // --- Section: BackgroundDownloadAndMultiAudioMkvMux ---

    suspend fun executeDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) {
        val meta = taskMetaCache.remove(initialState.url)
            ?: throw IllegalStateException("Download task expired; please reopen the video")
        val appCtx = context.applicationContext
        val workDir = File(appCtx.cacheDir, "uh_ext_${initialState.id.take(10)}_${System.currentTimeMillis() % 10000}").apply { mkdirs() }
        var latestState = initialState.copy(
            contentType = meta.outputMime,
            status = DownloadState.Status.DOWNLOADING,
            response = null,
        )
        onStateUpdate(latestState)
        onPostNotification(latestState, true)

        try {
            val vFmt = meta.videoFormat
            val primaryFile: File
            val audioFiles = ArrayList<Pair<File, UhExtractedAudioTrack>>()

            if (vFmt.isAudioOnly) {
                val track = meta.selectedAudioTracks.firstOrNull()
                    ?: throw IllegalStateException("No audio track selected")
                primaryFile = fetchTrackFile(appCtx, meta, track.directUrl, track.formatSelector, workDir, "audio_only", track.ext, isCancelledOrPaused) { copied, total ->
                    latestState = latestState.copy(currentBytesCopied = copied, contentLength = total.takeIf { it > 0L && it >= copied })
                    onStateUpdate(latestState); onPostNotification(latestState, false)
                }
            } else {
                primaryFile = fetchTrackFile(appCtx, meta, vFmt.directUrl, vFmt.formatSelector, workDir, "video_part", vFmt.ext, isCancelledOrPaused) { copied, total ->
                    val scaledTotal = latestState.contentLength?.takeIf { it >= copied } ?: total.takeIf { it > 0L && it >= copied }
                    latestState = latestState.copy(currentBytesCopied = copied, contentLength = scaledTotal)
                    onStateUpdate(latestState); onPostNotification(latestState, false)
                }
                if (vFmt.isVideoOnly || meta.selectedAudioTracks.size > 1) {
                    meta.selectedAudioTracks.forEachIndexed { idx, track ->
                        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                        val af = fetchTrackFile(appCtx, meta, track.directUrl, track.formatSelector, workDir, "audio_$idx", track.ext, isCancelledOrPaused) { _, _ -> }
                        audioFiles.add(af to track)
                    }
                }
            }

            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            val finalFile = if (audioFiles.isNotEmpty()) {
                val muxed = File(workDir, "final_muxed.${meta.outputExt}")
                muxMultiAudioWithFfmpeg(primaryFile, audioFiles, muxed, meta.outputExt)
                muxed
            } else {
                primaryFile
            }

            val finalSize = finalFile.length()
            val finalState = latestState.copy(currentBytesCopied = finalSize, contentLength = finalSize, contentType = meta.outputMime)
            latestState = finalState
            uhWriter.useFileStream(
                download = finalState,
                append = false,
                shouldUseScopedStorage = shouldUseScopedStorage,
                onUpdateState = { updated -> latestState = updated; onStateUpdate(updated) },
            ) { outStream: OutputStream ->
                finalFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                        val n = input.read(buf)
                        if (n <= 0) break
                        outStream.write(buf, 0, n)
                    }
                }
                outStream.flush()
            }
            onCompleted(latestState, finalSize)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun fetchTrackFile(
        appCtx: Context,
        meta: UhExtractorTaskMeta,
        directUrl: String,
        formatSelector: String,
        workDir: File,
        prefix: String,
        ext: String,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ): File {
        if (directUrl.isNotBlank()) {
            val out = File(workDir, "$prefix.$ext")
            val reqBuilder = okhttp3.Request.Builder().url(directUrl).get()
            meta.headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Cookie", true)) reqBuilder.header(k, v)
            }
            downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} while downloading media")
                val body = resp.body ?: throw IllegalStateException("Empty media body")
                val total = body.contentLength().coerceAtLeast(0L)
                var copied = 0L
                var lastMs = 0L
                body.byteStream().use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            copied += n
                            val now = System.currentTimeMillis()
                            if (now - lastMs > 300L) {
                                lastMs = now
                                onProgress(copied, total)
                            }
                        }
                        output.flush()
                    }
                }
            }
            if (!out.exists() || out.length() <= 0L) throw IllegalStateException("Downloaded file was empty")
            return out
        }

        if (!ensureYtDlpInitialized(appCtx)) throw IllegalStateException("Extractor unavailable on this device")
        val outTemplate = File(workDir, "$prefix.%(ext)s")
        var cookieFile: File? = null
        try {
            val req = YtDlpRequest(meta.pageUrl).apply {
                setOutputTemplate(outTemplate.absolutePath)
                addOption("-f", formatSelector)
                addOption("--no-playlist")
                cookieFile = applyYtDlpDownloadHeaders(this, workDir, meta.pageUrl, meta.headers)
            }
            val resp = YtDlp.execute(req, null)
            if (!resp.isSuccess) {
                throw IllegalStateException("Media track download failed (code ${resp.exitCode})")
            }
        } finally {
            runCatching { cookieFile?.delete() }
        }
        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
        return workDir.listFiles()?.firstOrNull { it.name.startsWith("$prefix.") && it.isFile && it.length() > 0L }
            ?: throw IllegalStateException("Media track did not finish downloading")
    }

    private fun muxMultiAudioWithFfmpeg(
        videoFile: File,
        audioFiles: List<Pair<File, UhExtractedAudioTrack>>,
        outputFile: File,
        outputExt: String,
    ) {
        val baseArgs = ArrayList<String>().apply {
            add("-y"); add("-protocol_whitelist"); add("file")
            add("-i"); add(videoFile.absolutePath)
            audioFiles.forEach { (af, _) -> add("-i"); add(af.absolutePath) }
            add("-map"); add("0:v:0")
            audioFiles.forEachIndexed { idx, _ -> add("-map"); add("${idx + 1}:a:0") }
            audioFiles.forEachIndexed { idx, (_, meta) ->
                if (meta.langCode.isNotBlank()) { add("-metadata:s:a:$idx"); add("language=${meta.langCode}") }
                val cleanTitle = meta.label.substringBefore(" (").trim()
                if (cleanTitle.isNotBlank()) { add("-metadata:s:a:$idx"); add("title=$cleanTitle") }
            }
        }
        val copyArgs = (baseArgs + listOf("-c", "copy")).toMutableList().apply {
            if (outputExt == "mp4") { add("-movflags"); add("+faststart") }
            add(outputFile.absolutePath)
        }.toTypedArray()
        val copySession = FFmpegKit.executeWithArguments(copyArgs)
        if (ReturnCode.isSuccess(copySession.returnCode) && outputFile.exists() && outputFile.length() > 0L) return

        val fallbackCodec = if (outputExt == "webm") "libopus" else "aac"
        val fbArgs = (baseArgs + listOf("-c:v", "copy", "-c:a", fallbackCodec, "-b:a", "192k")).toMutableList().apply {
            if (outputExt == "mp4") { add("-movflags"); add("+faststart") }
            add(outputFile.absolutePath)
        }.toTypedArray()
        val fbSession = FFmpegKit.executeWithArguments(fbArgs)
        if (!ReturnCode.isSuccess(fbSession.returnCode) || !outputFile.exists() || outputFile.length() <= 0L) {
            throw IllegalStateException("Could not combine video and audio tracks")
        }
    }

    // --- Section: Helpers ---

    private fun dedupeAudioTracks(list: List<UhExtractedAudioTrack>): List<UhExtractedAudioTrack> {
        val byLang = LinkedHashMap<String, UhExtractedAudioTrack>()
        list.sortedWith(compareByDescending<UhExtractedAudioTrack> { it.isDefault }.thenByDescending { it.bitrateBps })
            .forEach { t ->
                val key = t.langCode.ifBlank { t.label.substringBefore(" (").lowercase(Locale.ROOT) }
                val prev = byLang[key]
                if (prev == null || t.bitrateBps > prev.bitrateBps) byLang[key] = t
            }
        return byLang.values.toList()
    }

    private fun sortVideoFormats(values: Collection<UhExtractedFormat>): List<UhExtractedFormat> =
        values.sortedWith(
            compareByDescending<UhExtractedFormat> { it.height }
                .thenBy { if (it.ext == "mp4") 0 else 1 }
                .thenByDescending { it.fps }
                .thenBy { if (it.vcodecBadge == "H.264") 0 else 1 },
        )

    private fun estimateBytes(bps: Long, durationSec: Long): Long =
        if (bps > 0L && durationSec > 0L) (bps * durationSec) / 8L else 0L

    private fun codecBadge(codec: String): String = when {
        codec.startsWith("av01") -> "AV1"
        codec.startsWith("vp9") || codec.startsWith("vp09") -> "VP9"
        codec.startsWith("avc") || codec.startsWith("h264") -> "H.264"
        codec.startsWith("hev") || codec.startsWith("hvc") -> "HEVC"
        else -> ""
    }

    private fun applyYtDlpDownloadHeaders(
        req: YtDlpRequest,
        tempDir: File,
        url: String,
        headers: Map<String, String>,
    ): File? {
        headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { it.isNotBlank() }?.let { req.addOption("--user-agent", it) }
        headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            ?.takeIf { it.isNotBlank() }?.let { req.addOption("--add-header", "Referer:$it") }
        val cookieFile = writeCookieFile(tempDir, url, headers)
        if (cookieFile != null) {
            req.addOption("--cookies", cookieFile.absolutePath)
        }
        return cookieFile
    }

    private fun writeCookieFile(
        tempDir: File,
        url: String,
        headers: Map<String, String>,
    ): File? {
        val cookieHeader = headers.entries.firstOrNull { it.key.equals("Cookie", true) }?.value
        if (cookieHeader.isNullOrBlank()) return null
        val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
        if (host.isBlank()) return null
        tempDir.mkdirs()
        val cookieFile = File(tempDir, "c_${System.nanoTime()}.txt")
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        cookieHeader.split(';').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val n = pair.substring(0, idx).trim()
                val v = pair.substring(idx + 1).trim()
                if (n.isNotEmpty()) sb.append(host).append("\tTRUE\t/\tTRUE\t0\t").append(n).append('\t').append(v).append('\n')
            }
        }
        cookieFile.writeText(sb.toString())
        return cookieFile
    }

    private class UhNewPipeOkHttpDownloader(
        private val client: okhttp3.OkHttpClient,
    ) : Downloader() {
        override fun execute(request: NpRequest): NpResponse {
            val method = request.httpMethod().uppercase(Locale.ROOT)
            val data = request.dataToSend()
            val body = if (method == "POST" || method == "PUT" || method == "PATCH") {
                (data ?: ByteArray(0)).toRequestBody()
            } else {
                null
            }
            val headersBuilder = Headers.Builder()
            request.headers().forEach { (name, values) ->
                values.forEach { v -> headersBuilder.add(name, v) }
            }
            val okReq = okhttp3.Request.Builder()
                .url(request.url())
                .method(method, body)
                .headers(headersBuilder.build())
                .build()
            client.newCall(okReq).execute().use { resp ->
                return NpResponse(
                    resp.code,
                    resp.message,
                    resp.headers.toMultimap(),
                    resp.body?.string(),
                    resp.request.url.toString(),
                )
            }
        }
    }
}
