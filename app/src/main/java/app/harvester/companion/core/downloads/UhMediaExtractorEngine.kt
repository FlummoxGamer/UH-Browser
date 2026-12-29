package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo

// --- Section: ExtractedMediaModels ---

internal const val AUDIO_MODE_ALL_MKV = "__all_mkv__"
internal const val ENGINE_TIER_ALPHA = "alpha"
internal const val ENGINE_TIER_BETA = "beta"
internal const val ENGINE_TIER_GAMMA = "gamma"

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
    val httpHeaders: Map<String, String> = emptyMap(),
    val sourceEngine: String = ENGINE_TIER_ALPHA,
    val nativeVariant: UhStreamQualityVariant? = null,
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
    val sourceEngine: String = ENGINE_TIER_ALPHA, // "alpha" | "beta" | "gamma" | "native"
    val httpHeaders: Map<String, String> = emptyMap(),
    val nativeVariant: UhStreamQualityVariant? = null,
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

// --- Section: BuiltInMediaExtractorEngine ---

/**
 * Multi-tier Built-in Media Engine orchestrating:
 * - Engine Alpha: PyPI self-updating Python core + EJS challenge solver + runtime JS engine discovery.
 * - Engine Beta: Fast native fallback extractor for resilient YouTube parity.
 * - Unified checkpointed `.part` range downloads with HTTP 403/410 token refresh and FFmpeg multi-audio muxing.
 */
internal object UhMediaExtractorEngine {

    const val MIME_EXTRACTOR_TASK = "application/x-uh-media-extract"
    const val PROBE_TIMEOUT_MS = 14_000L
    private const val TASK_URL_PREFIX = "uh-extract://"
    private const val RANGE_CHUNK_BYTES = 4L * 1024L * 1024L

    private val engineInitLock = Any()
    private val pythonEngineReady = AtomicBoolean(false)
    private val newPipeReady = AtomicBoolean(false)
    private val taskMetaCache = ConcurrentHashMap<String, UhExtractorTaskMeta>()

    private val downloadClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun engineDisplayBadge(sourceEngine: String): String = when (sourceEngine.lowercase(Locale.ROOT)) {
        ENGINE_TIER_ALPHA, "ytdlp" -> "Engine · Alpha"
        ENGINE_TIER_BETA, "newpipe" -> "Engine · Beta"
        else -> "Engine · Gamma"
    }

    fun isExtractorTask(url: String, contentType: String?): Boolean =
        url.startsWith(TASK_URL_PREFIX) || contentType.equals(MIME_EXTRACTOR_TASK, ignoreCase = true)

    fun registerTask(
        taskId: String,
        meta: UhExtractorTaskMeta,
        context: Context? = null,
        downloadId: String = taskId,
    ): String {
        if (taskMetaCache.size >= 48) {
            taskMetaCache.clear()
        }
        val url = "$TASK_URL_PREFIX$taskId"
        taskMetaCache[url] = meta
        UhMediaProbeCacheAndCheckpoints.recordSourceUrlMapping(url, meta.pageUrl, context = context, isPrivate = meta.isPrivate)
        if (context != null) {
            UhMediaProbeCacheAndCheckpoints.saveTaskMeta(context, downloadId, url, meta)
        }
        return url
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    private fun isYouTubeCdnHost(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host.endsWith("googlevideo.com") || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    private fun ensureFallbackReady() {
        if (newPipeReady.get()) return
        synchronized(newPipeReady) {
            if (newPipeReady.get()) return
            runCatching {
                NewPipe.init(UhNewPipeOkHttpDownloader(downloadClient), Localization.DEFAULT)
                newPipeReady.set(true)
            }.onFailure { t ->
                UHLog.w("media_dl", "Engine Beta init warning: ${t.message}")
            }
        }
    }

    private fun ensurePythonEngineInitialized(context: Context): Boolean {
        if (pythonEngineReady.get()) return true
        synchronized(engineInitLock) {
            if (pythonEngineReady.get()) return true
            return try {
                YtDlp.init(context.applicationContext)
                pythonEngineReady.set(true)
                true
            } catch (t: Throwable) {
                UHLog.w("media_dl", "Built-in Media Engine init failed: ${t.message}")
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
        forceRefresh: Boolean = false,
        preferBetaFallback: Boolean = false,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
    ): Result<UhExtractedMedia> = withContext(Dispatchers.IO) {
        val cleanUrl = pageUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext Result.failure(IllegalArgumentException("Unsupported page address"))
        }

        if (!forceRefresh) {
            UhMediaProbeCacheAndCheckpoints.getCachedProbe(cleanUrl, isPrivate)?.let { cached ->
                return@withContext Result.success(cached)
            }
        } else {
            UhMediaProbeCacheAndCheckpoints.invalidateProbe(cleanUrl, isPrivate)
        }

        val appCtx = context.applicationContext
        UhExtractorUpdater.scheduleBackgroundUpdateCheck(appCtx)
        val effectiveTimeout = timeoutMs.coerceIn(4_500L, 20_000L)

        val timedResult = withTimeoutOrNull(effectiveTimeout) {
            if (isYouTubeUrl(cleanUrl)) {
                if (preferBetaFallback) {
                    val betaFirst = extractWithBetaEngine(cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate)
                    if (betaFirst.isSuccess) return@withTimeoutOrNull betaFirst
                    extractWithAlphaEngine(
                        appCtx = appCtx,
                        pageUrl = cleanUrl,
                        fallbackTitle = fallbackTitle,
                        fallbackArtwork = fallbackArtwork,
                        fallbackDurationSec = fallbackDurationSec,
                        isPrivate = isPrivate,
                        headers = headers,
                    )
                } else {
                    val alphaBudget = (effectiveTimeout * 2L / 3L).coerceAtLeast(4_000L)
                    val primaryRes = withTimeoutOrNull(alphaBudget) {
                        extractWithAlphaEngine(
                            appCtx = appCtx,
                            pageUrl = cleanUrl,
                            fallbackTitle = fallbackTitle,
                            fallbackArtwork = fallbackArtwork,
                            fallbackDurationSec = fallbackDurationSec,
                            isPrivate = isPrivate,
                            headers = headers,
                        )
                    } ?: Result.failure(IllegalStateException("Primary extractor timed out"))
                    if (primaryRes.isSuccess) return@withTimeoutOrNull primaryRes
                    extractWithBetaEngine(cleanUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec, isPrivate)
                }
            } else {
                extractWithAlphaEngine(
                    appCtx = appCtx,
                    pageUrl = cleanUrl,
                    fallbackTitle = fallbackTitle,
                    fallbackArtwork = fallbackArtwork,
                    fallbackDurationSec = fallbackDurationSec,
                    isPrivate = isPrivate,
                    headers = headers,
                )
            }
        } ?: Result.failure(IllegalStateException("Timed out after ${effectiveTimeout / 1000L} seconds"))

        timedResult.getOrNull()?.let { media ->
            UhMediaProbeCacheAndCheckpoints.putCachedProbe(cleanUrl, isPrivate, media)
        }
        timedResult
    }

    // --- Section: EngineAlphaPythonAndJsChallenge ---

    private data class PyBridgeRefs(
        val builtins: Any,
        val pyGlobals: Any,
        val callAttr: Method,
    )

    private fun discoverQuickJsBinaryPath(appCtx: Context): String {
        val libDir = runCatching { File(appCtx.applicationInfo.nativeLibraryDir) }.getOrNull()
        val candidates = listOfNotNull(
            libDir?.let { File(it, "qjs") },
            libDir?.let { File(it, "libqjs.so") },
            libDir?.let { File(it, "libquickjs.so") },
            File(appCtx.filesDir, "uh_media_engine/qjs"),
        )
        return candidates.firstOrNull { it.isFile && it.canExecute() }?.absolutePath.orEmpty()
    }

    private fun preparePythonGlobals(appCtx: Context): PyBridgeRefs {
        val pythonClass = Class.forName("com.chaquo.python.Python")
        val pyObjClass = Class.forName("com.chaquo.python.PyObject")
        val pyInstance = pythonClass.getMethod("getInstance").invoke(null)
            ?: throw IllegalStateException("Media engine runtime not started")
        val getModule = pythonClass.getMethod("getModule", String::class.java)
        val callAttr = pyObjClass.getMethod("callAttr", String::class.java, Array<Any?>::class.java)
        val builtins = getModule.invoke(pyInstance, "builtins")
            ?: throw IllegalStateException("Media engine builtins unavailable")
        val pyGlobals = callAttr.invoke(builtins, "dict", emptyArray<Any?>())
            ?: throw IllegalStateException("Could not allocate media engine environment")

        val activeBundles = UhExtractorUpdater.activeBundlePaths(appCtx)
        val reloadMods = UhExtractorUpdater.consumeReloadFlag()
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_bundles", activeBundles.joinToString("\n")))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_reload", reloadMods))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_qjs_path", discoverQuickJsBinaryPath(appCtx)))

        val bootScript = """
import sys
for _bp in [p for p in _uh_bundles.splitlines() if p]:
    if _bp not in sys.path:
        sys.path.insert(0, _bp)
if _uh_reload:
    for _m in [k for k in list(sys.modules.keys()) if k == "yt_dlp" or k.startswith("yt_dlp.") or k == "yt_dlp_ejs" or k.startswith("yt_dlp_ejs.")]:
        del sys.modules[_m]
""".trimIndent()
        callAttr.invoke(builtins, "exec", arrayOf<Any?>(bootScript, pyGlobals))
        return PyBridgeRefs(builtins = builtins, pyGlobals = pyGlobals, callAttr = callAttr)
    }

    private fun extractWithAlphaEngine(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
    ): Result<UhExtractedMedia> {
        if (!ensurePythonEngineInitialized(appCtx)) {
            return Result.failure(IllegalStateException("Built-in Media Engine unavailable on this device"))
        }
        val tempDir = File(appCtx.cacheDir, "uh_probe_${System.nanoTime()}")
        var cookieFile: File? = null
        return try {
            val isYt = isYouTubeUrl(pageUrl)
            cookieFile = if (!isPrivate && !isYt) writeCookieFile(tempDir, pageUrl, headers) else null
            val rawOut = probeViaPythonBridge(
                appCtx = appCtx,
                pageUrl = pageUrl,
                isPrivate = isPrivate,
                isYt = isYt,
                headers = headers,
                cookiePath = cookieFile?.absolutePath,
            ).trim()
            val jsonStart = rawOut.indexOf('{')
            if (jsonStart < 0) return Result.failure(IllegalStateException("No downloadable formats found"))
            val parsed = parsePythonProbeJson(JSONObject(rawOut.substring(jsonStart)), pageUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec)
            if (parsed.videoFormats.isEmpty() && parsed.audioTracks.isEmpty()) {
                Result.failure(IllegalStateException("No playable formats returned"))
            } else {
                Result.success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException ?: ite
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe failed: ${cause.message?.take(140)}")
            Result.failure(cause)
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe error: ${t.message?.take(140)}")
            Result.failure(t)
        } finally {
            runCatching { cookieFile?.delete() }
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun probeViaPythonBridge(
        appCtx: Context,
        pageUrl: String,
        isPrivate: Boolean,
        isYt: Boolean,
        headers: Map<String, String>,
        cookiePath: String?,
    ): String {
        val py = preparePythonGlobals(appCtx)
        val safeHeaders = JSONObject()
        if (!isYt) {
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Cookie", true)) {
                    safeHeaders.put(k, v)
                }
            }
        }
        val headersJson = if (safeHeaders.length() > 0) safeHeaders.toString() else ""

        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_url", pageUrl))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_private", isPrivate))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_is_yt", isYt))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cookie", cookiePath.orEmpty()))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_headers", headersJson))

        val script = """
import json, yt_dlp
_opts = {
    "quiet": True,
    "no_warnings": True,
    "noplaylist": True,
    "skip_download": True,
    "socket_timeout": 10,
}
if _uh_private:
    _opts["cachedir"] = False
if _uh_cookie:
    _opts["cookiefile"] = _uh_cookie
if _uh_headers:
    _opts["http_headers"] = json.loads(_uh_headers)
if _uh_qjs_path:
    _opts["js_runtimes"] = {"quickjs": {"path": _uh_qjs_path}}
if _uh_is_yt:
    if _uh_qjs_path:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "android", "tv_simply", "mweb"]}}
    else:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "android", "ios", "tv_simply"]}}
try:
    if _uh_is_yt and _uh_qjs_path:
        _opts["remote_components"] = {"ejs": "github"}
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _info = _ydl.extract_info(_uh_url, download=False)
except TypeError:
    _opts.pop("js_runtimes", None)
    _opts.pop("remote_components", None)
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _info = _ydl.extract_info(_uh_url, download=False)
_uh_json = json.dumps(_info or {}, default=str)
""".trimIndent()

        py.callAttr.invoke(py.builtins, "exec", arrayOf<Any?>(script, py.pyGlobals))
        val jsonObj = py.callAttr.invoke(py.pyGlobals, "get", arrayOf<Any?>("_uh_json"))
        return jsonObj?.toString().orEmpty()
    }

    private fun parsePythonProbeJson(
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
                val approx = f.optLong("filesize_approx", 0L).coerceAtLeast(0L)
                val tbrBps = f.optDouble("tbr", 0.0).let { if (it.isFinite() && it > 0.0) (it * 1000.0).toLong() else 0L }
                val abrBps = f.optDouble("abr", 0.0).let { if (it.isFinite() && it > 0.0) (it * 1000.0).toLong() else 0L }
                val asrHz = f.optInt("asr", 0).coerceAtLeast(0)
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
                    val outMime = when (outExt) {
                        "opus" -> "audio/ogg"
                        "mp3" -> "audio/mpeg"
                        else -> "audio/mp4"
                    }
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
                        mime = if (outExt == "webm") "video/webm" else "video/mp4",
                        height = height,
                        fps = fps,
                        vcodecBadge = codecBadge(vcodec),
                        bitrateBps = tbrBps,
                        sizeBytes = sizePair.first,
                        isEstimatedSize = sizePair.second,
                        isVideoOnly = isVideoOnly,
                        sourceEngine = ENGINE_TIER_ALPHA,
                        httpHeaders = fmtHeaders,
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
            sourceEngine = ENGINE_TIER_ALPHA,
            videoFormats = sortVideoFormats(rawVideos.values),
            audioTracks = dedupeAudioTracks(rawAudios),
        )
    }

    // --- Section: EngineBetaNativeFallback ---

    private fun extractWithBetaEngine(
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
    ): Result<UhExtractedMedia> {
        return try {
            ensureFallbackReady()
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
                    val langDisplay = locale?.getDisplayLanguage(Locale.ENGLISH)?.takeIf { it.isNotBlank() }.orEmpty()
                        .ifBlank { resolveLanguageDisplay(lang) }
                    val roleHint = when (a.audioTrackType) {
                        AudioTrackType.ORIGINAL -> "Original"
                        AudioTrackType.DUBBED -> "Dubbed"
                        AudioTrackType.DESCRIPTIVE -> "Descriptive"
                        else -> ""
                    }
                    val trackName = a.audioTrackName?.trim().orEmpty()
                    val suffix = a.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                    val codecTag = audioCodecLabel(a.codec.orEmpty(), suffix)
                    val outExt = if (codecTag == "Opus") "opus" else if (suffix == "webm") "webm" else "m4a"
                    val mime = when (outExt) {
                        "opus" -> "audio/ogg"
                        "webm" -> "audio/webm"
                        else -> "audio/mp4"
                    }
                    val estBytes = estimateBytes(bps, durationSec)
                    val kbps = (bps / 1000L).toInt()
                    val baseRole = listOf(langDisplay, trackName.takeIf { !it.equals(langDisplay, true) }.orEmpty(), roleHint)
                        .filter { it.isNotBlank() && !it.matches(Regex("^audio\\s*\\d*$", RegexOption.IGNORE_CASE)) }
                        .distinct()
                        .joinToString(" • ")
                    val label = buildRealAudioLabel(baseRole, "", codecTag, kbps, 0)
                    UhExtractedAudioTrack(
                        id = "np_a_${lang.ifBlank { "def" }}_${outExt}_$idx",
                        label = label,
                        langCode = lang,
                        directUrl = url,
                        ext = outExt,
                        mime = mime,
                        bitrateBps = bps,
                        sizeBytes = estBytes,
                        isEstimatedSize = estBytes > 0L,
                        isDefault = idx == 0 || a.audioTrackType == AudioTrackType.ORIGINAL,
                        sourceEngine = ENGINE_TIER_BETA,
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
                        sourceEngine = ENGINE_TIER_BETA,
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
                    sourceEngine = ENGINE_TIER_BETA,
                    videoFormats = videos,
                    audioTracks = audioTracks,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Beta extraction failed: ${t.message?.take(140)}")
            Result.failure(t)
        }
    }

    // --- Section: ResumableCheckpointedDownloadExecution ---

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
        val appCtx = context.applicationContext
        var meta = taskMetaCache[initialState.url]
            ?: UhMediaProbeCacheAndCheckpoints.loadTaskMeta(
                context = appCtx,
                downloadId = initialState.id,
                taskUrl = initialState.url,
                fallbackPrivate = initialState.private,
            )
            ?: throw IllegalStateException("Download task metadata unavailable; please re-analyze the media")

        UhMediaProbeCacheAndCheckpoints.saveTaskMeta(appCtx, initialState.id, initialState.url, meta)
        val workDir = UhMediaProbeCacheAndCheckpoints.checkpointWorkDir(appCtx, initialState.id, meta.isPrivate)

        var latestState = initialState.copy(
            contentType = meta.outputMime,
            status = DownloadState.Status.DOWNLOADING,
            response = null,
        )
        onStateUpdate(latestState)
        onPostNotification(latestState, true)

        val vFmt = meta.videoFormat
        val primaryFile: File
        val audioFiles = ArrayList<Pair<File, UhExtractedAudioTrack>>()

        if (vFmt.isAudioOnly) {
            val track = meta.selectedAudioTracks.firstOrNull()
                ?: throw IllegalStateException("No audio track selected")
            val rawAudio = fetchTrackWithCheckpoint(
                appCtx = appCtx,
                downloadId = initialState.id,
                taskUrl = initialState.url,
                meta = meta,
                onMetaRefreshed = { meta = it },
                trackId = track.id,
                isAudioTrack = true,
                directUrl = track.directUrl,
                formatSelector = track.formatSelector.ifBlank { "bestaudio/best" },
                trackHeaders = track.httpHeaders,
                sourceEngine = track.sourceEngine,
                workDir = workDir,
                prefix = "audio_only",
                ext = track.ext,
                expectedBytes = track.sizeBytes,
                isCancelledOrPaused = isCancelledOrPaused,
            ) { copied, total ->
                latestState = latestState.copy(currentBytesCopied = copied, contentLength = total.takeIf { it > 0L && it >= copied })
                onStateUpdate(latestState)
                onPostNotification(latestState, false)
            }
            primaryFile = if (rawAudio.extension.equals("webm", true) && meta.outputExt == "opus") {
                val converted = File(workDir, "audio_final.opus")
                extractAudioOnlyWithFfmpeg(rawAudio, converted, "opus")
                converted
            } else if (!rawAudio.extension.equals(meta.outputExt, true)) {
                val converted = File(workDir, "audio_final.${meta.outputExt}")
                extractAudioOnlyWithFfmpeg(rawAudio, converted, meta.outputExt)
                converted
            } else {
                rawAudio
            }
        } else {
            val fallbackVideoSelector = vFmt.formatSelector.ifBlank {
                val h = vFmt.height.coerceAtLeast(360)
                "bestvideo[height<=?$h]/best[height<=?$h]/best"
            }
            primaryFile = fetchTrackWithCheckpoint(
                appCtx = appCtx,
                downloadId = initialState.id,
                taskUrl = initialState.url,
                meta = meta,
                onMetaRefreshed = { meta = it },
                trackId = vFmt.id,
                isAudioTrack = false,
                directUrl = vFmt.directUrl,
                formatSelector = fallbackVideoSelector,
                trackHeaders = vFmt.httpHeaders,
                sourceEngine = vFmt.sourceEngine,
                workDir = workDir,
                prefix = "video_part",
                ext = vFmt.ext,
                expectedBytes = vFmt.sizeBytes,
                isCancelledOrPaused = isCancelledOrPaused,
            ) { copied, total ->
                val scaledTotal = latestState.contentLength?.takeIf { it >= copied } ?: total.takeIf { it > 0L && it >= copied }
                latestState = latestState.copy(currentBytesCopied = copied, contentLength = scaledTotal)
                onStateUpdate(latestState)
                onPostNotification(latestState, false)
            }
            if (vFmt.isVideoOnly || meta.selectedAudioTracks.size > 1 || meta.outputExt == "mkv") {
                meta.selectedAudioTracks.forEachIndexed { idx, track ->
                    if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                    val af = fetchTrackWithCheckpoint(
                        appCtx = appCtx,
                        downloadId = initialState.id,
                        taskUrl = initialState.url,
                        meta = meta,
                        onMetaRefreshed = { meta = it },
                        trackId = track.id,
                        isAudioTrack = true,
                        directUrl = track.directUrl,
                        formatSelector = track.formatSelector.ifBlank { "bestaudio/best" },
                        trackHeaders = track.httpHeaders,
                        sourceEngine = track.sourceEngine,
                        workDir = workDir,
                        prefix = "audio_$idx",
                        ext = track.ext,
                        expectedBytes = track.sizeBytes,
                        isCancelledOrPaused = isCancelledOrPaused,
                    ) { _, _ -> }
                    audioFiles.add(af to track)
                }
            }
        }

        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
        val finalFile = when {
            audioFiles.isNotEmpty() -> {
                val muxed = File(workDir, "final_muxed.${meta.outputExt}")
                muxMultiAudioWithFfmpeg(primaryFile, audioFiles, muxed, meta.outputExt)
                muxed
            }
            !primaryFile.extension.equals(meta.outputExt, true) -> {
                val remuxed = File(workDir, "final_remuxed.${meta.outputExt}")
                muxMultiAudioWithFfmpeg(primaryFile, emptyList(), remuxed, meta.outputExt)
                remuxed
            }
            else -> primaryFile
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
        taskMetaCache.remove(initialState.url)
        UhMediaProbeCacheAndCheckpoints.clearCheckpoint(appCtx, initialState.id)
        onCompleted(latestState, finalSize)
    }

    private suspend fun refreshTaskUrlsIfNeeded(
        appCtx: Context,
        downloadId: String,
        taskUrl: String,
        oldMeta: UhExtractorTaskMeta,
        preferBeta: Boolean = false,
    ): UhExtractorTaskMeta? {
        val freshRes = extractMediaInfo(
            context = appCtx,
            pageUrl = oldMeta.pageUrl,
            fallbackTitle = "",
            fallbackArtwork = "",
            fallbackDurationSec = 0L,
            isPrivate = oldMeta.isPrivate,
            headers = oldMeta.headers,
            forceRefresh = true,
            preferBetaFallback = preferBeta,
        )
        val fresh = freshRes.getOrNull() ?: return null
        val oldV = oldMeta.videoFormat
        val matchedAudios = oldMeta.selectedAudioTracks.map { oldA ->
            fresh.audioTracks.firstOrNull { it.formatSelector.isNotBlank() && it.formatSelector == oldA.formatSelector }
                ?: fresh.audioTracks.firstOrNull { it.langCode.isNotBlank() && it.langCode == oldA.langCode && it.ext == oldA.ext }
                ?: fresh.audioTracks.firstOrNull { it.langCode.isNotBlank() && it.langCode == oldA.langCode }
                ?: fresh.audioTracks.firstOrNull { it.ext == oldA.ext }
                ?: fresh.audioTracks.firstOrNull()
                ?: oldA
        }
        val matchedVideo = if (oldV.isAudioOnly) {
            val a = matchedAudios.firstOrNull()
            if (a != null) {
                oldV.copy(
                    directUrl = a.directUrl.ifBlank { oldV.directUrl },
                    formatSelector = a.formatSelector.ifBlank { oldV.formatSelector },
                    httpHeaders = a.httpHeaders.ifEmpty { oldV.httpHeaders },
                    sourceEngine = a.sourceEngine,
                )
            } else {
                oldV
            }
        } else {
            fresh.videoFormats.firstOrNull { it.formatSelector.isNotBlank() && it.formatSelector == oldV.formatSelector }
                ?: fresh.videoFormats.firstOrNull { it.height == oldV.height && it.ext == oldV.ext }
                ?: fresh.videoFormats.firstOrNull { it.height == oldV.height }
                ?: fresh.videoFormats.firstOrNull()
                ?: oldV
        }
        val updated = oldMeta.copy(videoFormat = matchedVideo, selectedAudioTracks = matchedAudios)
        taskMetaCache[taskUrl] = updated
        UhMediaProbeCacheAndCheckpoints.saveTaskMeta(appCtx, downloadId, taskUrl, updated)
        return updated
    }

    private suspend fun fetchTrackWithCheckpoint(
        appCtx: Context,
        downloadId: String,
        taskUrl: String,
        meta: UhExtractorTaskMeta,
        onMetaRefreshed: (UhExtractorTaskMeta) -> Unit,
        trackId: String,
        isAudioTrack: Boolean,
        directUrl: String,
        formatSelector: String,
        trackHeaders: Map<String, String>,
        sourceEngine: String,
        workDir: File,
        prefix: String,
        ext: String,
        expectedBytes: Long,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val out = File(workDir, "$prefix.$ext")
        val doneMarker = File(workDir, "$prefix.done")
        if (doneMarker.isFile && out.isFile && out.length() > 0L) {
            onProgress(out.length(), out.length())
            return out
        }

        val partFile = File(workDir, "$prefix.$ext.part")
        var activeUrl = directUrl
        var activeHeaders = trackHeaders
        var activeEngine = sourceEngine
        var currentMeta = meta
        var triedBetaFallback = activeEngine == ENGINE_TIER_BETA || activeEngine == "newpipe"

        for (urlRefreshAttempt in 0..1) {
            if (activeUrl.isNotBlank()) {
                val effectiveHeaders = when {
                    activeEngine == ENGINE_TIER_BETA || activeEngine == "newpipe" -> {
                        if (isYouTubeCdnHost(activeUrl)) {
                            mapOf("User-Agent" to UhHttpClient.DEFAULT_USER_AGENT)
                        } else {
                            activeHeaders.ifEmpty { mapOf("User-Agent" to UhHttpClient.DEFAULT_USER_AGENT) }
                        }
                    }
                    activeHeaders.isNotEmpty() -> activeHeaders
                    else -> currentMeta.headers
                }

                val res = runCatching {
                    downloadPartResumable(
                        url = activeUrl,
                        partFile = partFile,
                        finalOut = out,
                        headers = effectiveHeaders,
                        useRangeChunks = (activeEngine == ENGINE_TIER_BETA || activeEngine == "newpipe") && isYouTubeCdnHost(activeUrl),
                        expectedBytes = expectedBytes,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = onProgress,
                    )
                }
                if (res.isSuccess && out.exists() && out.length() > 0L) {
                    runCatching { doneMarker.writeText("1") }
                    return out
                }
                val ex = res.exceptionOrNull()
                if (ex is CancellationException) throw ex
                if (isCancelledOrPaused()) throw CancellationException("Download stopped")

                val msg = ex?.message.orEmpty()
                val isAuthExpired = msg.contains("403") || msg.contains("410") || msg.contains("401")
                if (isAuthExpired && urlRefreshAttempt == 0) {
                    val useBetaNow = isYouTubeUrl(currentMeta.pageUrl) && !triedBetaFallback
                    val refreshed = refreshTaskUrlsIfNeeded(appCtx, downloadId, taskUrl, currentMeta, preferBeta = useBetaNow)
                    if (useBetaNow) triedBetaFallback = true
                    if (refreshed != null) {
                        currentMeta = refreshed
                        onMetaRefreshed(refreshed)
                        if (isAudioTrack) {
                            val na = refreshed.selectedAudioTracks.firstOrNull { it.id == trackId } ?: refreshed.selectedAudioTracks.firstOrNull()
                            if (na != null && na.directUrl.isNotBlank()) {
                                activeUrl = na.directUrl
                                activeHeaders = na.httpHeaders
                                activeEngine = na.sourceEngine
                                continue
                            }
                        } else if (refreshed.videoFormat.directUrl.isNotBlank()) {
                            activeUrl = refreshed.videoFormat.directUrl
                            activeHeaders = refreshed.videoFormat.httpHeaders
                            activeEngine = refreshed.videoFormat.sourceEngine
                            continue
                        }
                    }
                }
                UHLog.w("media_dl", "Direct resumable transfer fallback for $prefix: ${msg.take(100)}")
            }
            break
        }

        val pyRes = runCatching {
            downloadWithPythonEngine(
                appCtx = appCtx,
                meta = currentMeta,
                formatSelector = formatSelector,
                trackHeaders = activeHeaders,
                workDir = workDir,
                prefix = prefix,
                expectedBytes = expectedBytes,
                isCancelledOrPaused = isCancelledOrPaused,
                onProgress = onProgress,
            )
        }
        val pyFile = pyRes.getOrNull()
        if (pyFile != null) {
            runCatching { doneMarker.writeText("1") }
            return pyFile
        }
        val pyErr = pyRes.exceptionOrNull()
        if (pyErr is CancellationException) throw pyErr
        if (isCancelledOrPaused()) throw CancellationException("Download stopped")

        if (isYouTubeUrl(currentMeta.pageUrl) && !triedBetaFallback) {
            val betaMeta = refreshTaskUrlsIfNeeded(appCtx, downloadId, taskUrl, currentMeta, preferBeta = true)
            if (betaMeta != null) {
                currentMeta = betaMeta
                onMetaRefreshed(betaMeta)
                val fallbackUrl = if (isAudioTrack) {
                    (betaMeta.selectedAudioTracks.firstOrNull { it.id == trackId } ?: betaMeta.selectedAudioTracks.firstOrNull())?.directUrl.orEmpty()
                } else {
                    betaMeta.videoFormat.directUrl
                }
                if (fallbackUrl.isNotBlank()) {
                    downloadPartResumable(
                        url = fallbackUrl,
                        partFile = partFile,
                        finalOut = out,
                        headers = mapOf("User-Agent" to UhHttpClient.DEFAULT_USER_AGENT),
                        useRangeChunks = isYouTubeCdnHost(fallbackUrl),
                        expectedBytes = expectedBytes,
                        isCancelledOrPaused = isCancelledOrPaused,
                        onProgress = onProgress,
                    )
                    if (out.exists() && out.length() > 0L) {
                        runCatching { doneMarker.writeText("1") }
                        return out
                    }
                }
            }
        }
        throw (pyErr ?: IllegalStateException("Media track did not finish downloading"))
    }

    private fun downloadPartResumable(
        url: String,
        partFile: File,
        finalOut: File,
        headers: Map<String, String>,
        useRangeChunks: Boolean,
        expectedBytes: Long,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ) {
        val partMeta = UhMediaProbeCacheAndCheckpoints.readPartMeta(partFile)
        var existingBytes = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
        var totalSize = partMeta.totalBytes.takeIf { it > 0L } ?: expectedBytes.takeIf { it > 0L } ?: -1L
        var savedEtag = partMeta.etag
        var savedLastMod = partMeta.lastModified

        if (totalSize > 0L && existingBytes >= totalSize) {
            promotePartToFinal(partFile, finalOut)
            onProgress(finalOut.length(), finalOut.length())
            return
        }

        fun buildReq(rangeHeader: String?): okhttp3.Request {
            val builder = okhttp3.Request.Builder().url(url).get()
            var hasUa = false
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Cookie", true) && !k.equals("Range", true) && !k.equals("If-Range", true)) {
                    if (k.equals("User-Agent", true)) hasUa = true
                    builder.header(k, v)
                }
            }
            if (!hasUa) {
                builder.header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
            }
            if (!rangeHeader.isNullOrBlank()) {
                builder.header("Range", rangeHeader)
                val token = savedEtag.takeIf { it.isNotBlank() && !it.startsWith("W/", true) } ?: savedLastMod
                if (token.isNotBlank() && !useRangeChunks) {
                    builder.header("If-Range", token)
                }
            }
            return builder.build()
        }

        if (!useRangeChunks) {
            val rangeHdr = if (existingBytes > 0L) "bytes=$existingBytes-" else null
            downloadClient.newCall(buildReq(rangeHdr)).execute().use { resp ->
                if (resp.code == 416 && existingBytes > 0L) {
                    val crTotal = parseTotalFromContentRange(resp.header("Content-Range")) ?: totalSize
                    if (crTotal > 0L && existingBytes >= crTotal) {
                        promotePartToFinal(partFile, finalOut)
                        onProgress(finalOut.length(), crTotal)
                        return
                    }
                    UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
                    throw IllegalStateException("HTTP 416 range mismatch")
                }
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")

                val append = existingBytes > 0L && resp.code == 206
                if (!append && existingBytes > 0L) {
                    existingBytes = 0L
                }
                val body = resp.body ?: throw IllegalStateException("Empty media body")
                val lenHdr = body.contentLength().coerceAtLeast(0L)
                val crTotal = parseTotalFromContentRange(resp.header("Content-Range"))
                totalSize = crTotal ?: if (lenHdr > 0L) (if (append) existingBytes + lenHdr else lenHdr) else totalSize
                savedEtag = resp.header("ETag")?.trim().orEmpty()
                savedLastMod = resp.header("Last-Modified")?.trim().orEmpty()
                UhMediaProbeCacheAndCheckpoints.writePartMeta(
                    partFile,
                    UhMediaProbeCacheAndCheckpoints.PartProgressMeta(totalSize.coerceAtLeast(0L), savedEtag, savedLastMod),
                )

                var copied = existingBytes
                var lastMs = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partFile, append).use { output ->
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
                                onProgress(copied, totalSize.coerceAtLeast(0L))
                            }
                        }
                        output.flush()
                    }
                }
                if (totalSize > 0L && copied < totalSize) {
                    throw IllegalStateException("Truncated stream ($copied/$totalSize bytes)")
                }
            }
            promotePartToFinal(partFile, finalOut)
            onProgress(finalOut.length(), finalOut.length())
            return
        }

        var offset = existingBytes
        var lastMs = 0L
        FileOutputStream(partFile, offset > 0L).use { output ->
            while (true) {
                if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                val end = offset + RANGE_CHUNK_BYTES - 1L
                val rangeHdr = "bytes=$offset-$end"
                var chunkRead = 0L
                downloadClient.newCall(buildReq(rangeHdr)).execute().use { resp ->
                    if (resp.code == 416) {
                        chunkRead = -1L
                        return@use
                    }
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    if (totalSize <= 0L) {
                        val crTotal = parseTotalFromContentRange(resp.header("Content-Range"))
                        totalSize = crTotal ?: resp.body?.contentLength()?.coerceAtLeast(0L) ?: -1L
                        if (totalSize > 0L) {
                            UhMediaProbeCacheAndCheckpoints.writePartMeta(
                                partFile,
                                UhMediaProbeCacheAndCheckpoints.PartProgressMeta(totalSize, "", ""),
                            )
                        }
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty range chunk")
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            chunkRead += n
                            val now = System.currentTimeMillis()
                            if (now - lastMs > 300L) {
                                lastMs = now
                                onProgress(offset + chunkRead, totalSize.coerceAtLeast(0L))
                            }
                        }
                    }
                    if (resp.code == 200) {
                        totalSize = offset + chunkRead
                    }
                }
                if (chunkRead <= 0L) break
                offset += chunkRead
                if (totalSize > 0L && offset >= totalSize) break
                if (chunkRead < RANGE_CHUNK_BYTES) break
            }
            output.flush()
        }
        promotePartToFinal(partFile, finalOut)
        onProgress(finalOut.length(), finalOut.length())
    }

    private fun promotePartToFinal(partFile: File, finalOut: File) {
        if (finalOut.exists()) finalOut.delete()
        if (partFile.exists() && !partFile.renameTo(finalOut)) {
            partFile.copyTo(finalOut, overwrite = true)
            partFile.delete()
        }
        UhMediaProbeCacheAndCheckpoints.deletePartWithMeta(partFile)
    }

    private fun downloadWithPythonEngine(
        appCtx: Context,
        meta: UhExtractorTaskMeta,
        formatSelector: String,
        trackHeaders: Map<String, String>,
        workDir: File,
        prefix: String,
        expectedBytes: Long,
        isCancelledOrPaused: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ): File {
        if (!ensurePythonEngineInitialized(appCtx)) {
            throw IllegalStateException("Built-in Media Engine unavailable on this device")
        }
        val py = preparePythonGlobals(appCtx)
        val isYt = isYouTubeUrl(meta.pageUrl)
        val cookieFile = if (!meta.isPrivate && !isYt) writeCookieFile(workDir, meta.pageUrl, meta.headers) else null
        val cancelFlagFile = File(workDir, ".cancel_$prefix")

        val safeHeaders = JSONObject()
        val effectiveHeaders = if (trackHeaders.isNotEmpty()) trackHeaders else if (!isYt) meta.headers else emptyMap()
        effectiveHeaders.forEach { (k, v) ->
            if (v.isNotBlank() && !k.equals("Cookie", true) && !k.equals("Range", true)) {
                safeHeaders.put(k, v)
            }
        }
        val headersJson = if (safeHeaders.length() > 0) safeHeaders.toString() else ""
        val outTemplate = File(workDir, "$prefix.%(ext)s").absolutePath

        val monitorJob: Job = CoroutineScope(Dispatchers.IO).launch {
            while (true) {
                if (isCancelledOrPaused()) {
                    runCatching { cancelFlagFile.writeText("1") }
                    break
                }
                val bytesNow = workDir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith("$prefix.") && !it.name.endsWith(".partmeta") }
                    ?.sumOf { it.length() } ?: 0L
                if (bytesNow > 0L) {
                    onProgress(bytesNow, expectedBytes)
                }
                delay(350L)
            }
        }

        try {
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_url", meta.pageUrl))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_fmt", formatSelector))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_out", outTemplate))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_private", meta.isPrivate))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_is_yt", isYt))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cookie", cookieFile?.absolutePath.orEmpty()))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_headers", headersJson))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cancel_path", cancelFlagFile.absolutePath))

            val script = """
import json, os, yt_dlp
def _uh_hook(d):
    if _uh_cancel_path and os.path.exists(_uh_cancel_path):
        raise yt_dlp.utils.DownloadCancelled("Cancelled by user")
_opts = {
    "quiet": True,
    "no_warnings": True,
    "noplaylist": True,
    "format": _uh_fmt or "best",
    "outtmpl": _uh_out,
    "continuedl": True,
    "retries": 5,
    "fragment_retries": 5,
    "concurrent_fragment_downloads": 4,
    "progress_hooks": [_uh_hook],
}
if _uh_private:
    _opts["cachedir"] = False
if _uh_cookie:
    _opts["cookiefile"] = _uh_cookie
if _uh_headers:
    _opts["http_headers"] = json.loads(_uh_headers)
if _uh_qjs_path:
    _opts["js_runtimes"] = {"quickjs": {"path": _uh_qjs_path}}
if _uh_is_yt:
    if _uh_qjs_path:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "android", "tv_simply", "mweb"]}}
    else:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "android", "ios", "tv_simply"]}}
try:
    if _uh_is_yt and _uh_qjs_path:
        _opts["remote_components"] = {"ejs": "github"}
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
except TypeError:
    _opts.pop("js_runtimes", None)
    _opts.pop("remote_components", None)
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
""".trimIndent()

            py.callAttr.invoke(py.builtins, "exec", arrayOf<Any?>(script, py.pyGlobals))
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException ?: ite
            if (isCancelledOrPaused() || cause.message?.contains("Cancel", true) == true) {
                throw CancellationException("Download stopped")
            }
            throw IllegalStateException("Media download failed: ${cause.message?.take(120)}")
        } finally {
            monitorJob.cancel()
            runCatching { cancelFlagFile.delete() }
            runCatching { cookieFile?.delete() }
        }

        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
        return workDir.listFiles()?.firstOrNull {
            it.name.startsWith("$prefix.") && !it.name.endsWith(".part") && !it.name.endsWith(".partmeta") && it.isFile && it.length() > 0L
        } ?: workDir.listFiles()?.firstOrNull {
            it.name.startsWith("$prefix.") && !it.name.endsWith(".partmeta") && it.isFile && it.length() > 0L
        } ?: throw IllegalStateException("Media track did not finish downloading")
    }

    private fun extractAudioOnlyWithFfmpeg(
        inputFile: File,
        outputFile: File,
        targetExt: String,
    ) {
        val codecArgs = when (targetExt.lowercase(Locale.ROOT)) {
            "opus" -> listOf("-vn", "-c:a", "libopus", "-b:a", "160k")
            "mp3" -> listOf("-vn", "-c:a", "libmp3lame", "-b:a", "192k")
            else -> listOf("-vn", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart")
        }
        val copyCmd = listOf("-y", "-protocol_whitelist", "file", "-i", inputFile.absolutePath, "-vn", "-c:a", "copy", outputFile.absolutePath).toTypedArray()
        val copySess = FFmpegKit.executeWithArguments(copyCmd)
        if (ReturnCode.isSuccess(copySess.returnCode) && outputFile.exists() && outputFile.length() > 0L) return

        val transCmd = (listOf("-y", "-protocol_whitelist", "file", "-i", inputFile.absolutePath) + codecArgs + outputFile.absolutePath).toTypedArray()
        val transSess = FFmpegKit.executeWithArguments(transCmd)
        if (!ReturnCode.isSuccess(transSess.returnCode) || !outputFile.exists() || outputFile.length() <= 0L) {
            throw IllegalStateException("Could not save audio-only file")
        }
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
            if (audioFiles.isEmpty()) {
                add("-map"); add("0:a?")
            } else {
                audioFiles.forEachIndexed { idx, _ -> add("-map"); add("${idx + 1}:a:0") }
                audioFiles.forEachIndexed { idx, (_, meta) ->
                    if (meta.langCode.isNotBlank()) { add("-metadata:s:a:$idx"); add("language=${meta.langCode}") }
                    val cleanTitle = meta.label.substringBefore(" (").substringBefore(" •").trim()
                    if (cleanTitle.isNotBlank()) { add("-metadata:s:a:$idx"); add("title=$cleanTitle") }
                }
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

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash >= header.length - 1) return null
        return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
    }

    private fun resolveLanguageDisplay(lang: String): String {
        if (lang.isBlank()) return ""
        return runCatching {
            Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang.uppercase(Locale.ROOT) }
        }.getOrDefault(lang.uppercase(Locale.ROOT))
    }

    private fun audioCodecLabel(acodec: String, ext: String): String {
        val a = acodec.lowercase(Locale.ROOT)
        return when {
            a.contains("opus") -> "Opus"
            a.contains("mp3") || ext == "mp3" -> "MP3"
            a.contains("vorbis") -> "Vorbis"
            a.contains("flac") -> "FLAC"
            else -> "M4A"
        }
    }

    private fun buildRealAudioLabel(
        langOrRole: String,
        note: String,
        codecTag: String,
        kbps: Int,
        asrHz: Int,
    ): String {
        val cleanNote = note
            .replace(Regex("""\b(tiny|low|medium|high|ultralow|audio only|audio\s*\d+)\b""", RegexOption.IGNORE_CASE), "")
            .trim()
        val parts = ArrayList<String>()
        val mainName = langOrRole.ifBlank { cleanNote }.ifBlank { "Original" }
        parts.add(mainName)
        if (cleanNote.isNotBlank() && !mainName.contains(cleanNote, true)) {
            parts.add(cleanNote)
        }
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

    private fun dedupeAudioTracks(list: List<UhExtractedAudioTrack>): List<UhExtractedAudioTrack> {
        val byLangAndCodec = LinkedHashMap<String, UhExtractedAudioTrack>()
        list.sortedWith(compareByDescending<UhExtractedAudioTrack> { it.isDefault }.thenByDescending { it.bitrateBps })
            .forEach { t ->
                val baseLang = t.langCode.ifBlank { t.label.substringBefore(" •").substringBefore(" (").lowercase(Locale.ROOT) }
                val key = if (t.langCode.isNotBlank()) "$baseLang|${t.ext}" else "$baseLang|${t.ext}|${t.bitrateBps}"
                val prev = byLangAndCodec[key]
                if (prev == null || t.bitrateBps > prev.bitrateBps) byLangAndCodec[key] = t
            }
        return byLangAndCodec.values.toList()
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
