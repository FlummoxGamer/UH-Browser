package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.lang.reflect.Method
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

// --- Section: PythonAlphaProbeAndDownloadBridge ---

internal object UhMediaExtractorParsers {

    internal data class PyBridgeRefs(
        val builtins: Any,
        val pyGlobals: Any,
        val callAttr: Method,
    )

    fun discoverQuickJsBinaryPath(appCtx: Context): String {
        val libDir = runCatching { File(appCtx.applicationInfo.nativeLibraryDir) }.getOrNull()
        val candidates = listOfNotNull(
            libDir?.let { File(it, "qjs") },
            libDir?.let { File(it, "libqjs.so") },
            libDir?.let { File(it, "libquickjs.so") },
            File(appCtx.filesDir, "uh_media_engine/qjs"),
        )
        return candidates.firstOrNull {
            it.isFile && it.canExecute() && UhAndroidJsRuntimeBridge.testQuickJsBinary(it.absolutePath)
        }?.absolutePath.orEmpty()
    }

    fun preparePythonGlobals(appCtx: Context): PyBridgeRefs {
        UhAndroidJsRuntimeBridge.init(appCtx)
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

def _uh_register_webview_jcp():
    if _uh_qjs_path:
        return
    try:
        from java import jclass
        _bridge = jclass("app.harvester.companion.core.downloads.UhAndroidJsRuntimeBridge")
        try:
            from yt_dlp.utils._jsruntime import QuickJsRuntime, JsRuntimeInfo
            if not getattr(QuickJsRuntime, "_uh_patched", False):
                def _uh_rt_info(self):
                    return JsRuntimeInfo(
                        name="quickjs",
                        path="uh_webview_v8",
                        version="2025.09.13",
                        version_tuple=(2025, 9, 13),
                        supported=True,
                    )
                QuickJsRuntime._info = _uh_rt_info
                QuickJsRuntime._uh_patched = True
        except Exception:
            pass
        from yt_dlp.extractor.youtube.jsc._builtin.quickjs import QuickJSJCP
        if not getattr(QuickJSJCP, "_uh_patched", False):
            QuickJSJCP._uh_orig_is_available = QuickJSJCP.is_available
            def _uh_is_avail(self):
                return True
            def _uh_run_js(self, stdin, /, *args, **kwargs):
                res = _bridge.evalJs(stdin)
                return res if res is not None else ""
            QuickJSJCP.is_available = _uh_is_avail
            QuickJSJCP._run_js_runtime = _uh_run_js
            if hasattr(QuickJSJCP, "_get_runtime_info"):
                try:
                    from yt_dlp.utils._jsruntime import JsRuntimeInfo
                    QuickJSJCP._get_runtime_info = lambda self: JsRuntimeInfo(
                        name="quickjs",
                        path="uh_webview_v8",
                        version="2025.09.13",
                        version_tuple=(2025, 9, 13),
                        supported=True,
                    )
                except Exception:
                    pass
            QuickJSJCP._uh_patched = True
    except Exception:
        pass
""".trimIndent()
        callAttr.invoke(builtins, "exec", arrayOf<Any?>(bootScript, pyGlobals))
        return PyBridgeRefs(builtins = builtins, pyGlobals = pyGlobals, callAttr = callAttr)
    }

    internal fun normalizeYouTubeUrlForAlpha(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        if (host != "m.youtube.com" && host != "music.youtube.com" && host != "youtu.be" &&
            host != "youtube.com" && !host.endsWith(".youtube.com")
        ) {
            return trimmed
        }
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery.orEmpty()
        // Keep playlists/channels as www.youtube.com when no explicit single video watch/shorts/live/embed path is active.
        if (path.startsWith("/playlist") || path.startsWith("/@") || path.startsWith("/channel/") || path.startsWith("/c/")) {
            val outHost = if (host == "m.youtube.com") "www.youtube.com" else host
            return "https://$outHost$path${if (query.isNotBlank()) "?$query" else ""}"
        }
        var videoId: String? = null
        var listId: String? = null
        if (host == "youtu.be") {
            videoId = path.trim('/').substringBefore('/').takeIf { it.isNotBlank() }
        } else {
            when {
                path.startsWith("/shorts/") -> videoId = path.removePrefix("/shorts/").substringBefore('/').takeIf { it.isNotBlank() }
                path.startsWith("/live/") -> videoId = path.removePrefix("/live/").substringBefore('/').takeIf { it.isNotBlank() }
                path.startsWith("/embed/") -> videoId = path.removePrefix("/embed/").substringBefore('/').takeIf { it.isNotBlank() }
            }
        }
        if (query.isNotBlank()) {
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = pair.substring(0, eq)
                    val v = pair.substring(eq + 1).trim()
                    if (k.equals("v", true) && videoId == null && v.isNotBlank()) videoId = v
                    if (k.equals("list", true) && listId == null && v.isNotBlank()) listId = v
                }
            }
        }
        if (!videoId.isNullOrBlank()) {
            return if (!listId.isNullOrBlank()) {
                "https://www.youtube.com/watch?v=$videoId&list=$listId"
            } else {
                "https://www.youtube.com/watch?v=$videoId"
            }
        }
        val safeHost = if (host == "m.youtube.com") "www.youtube.com" else host
        return "https://$safeHost$path${if (query.isNotBlank()) "?$query" else ""}"
    }

    fun probeViaPythonBridge(
        appCtx: Context,
        pageUrl: String,
        isPrivate: Boolean,
        isYt: Boolean,
        headers: Map<String, String>,
        cookiePath: String?,
        clientOverride: List<String>? = null,
        isPlaylistProbe: Boolean = false,
    ): String {
        val py = preparePythonGlobals(appCtx)
        val safeHeaders = JSONObject()
        if (!isYt) {
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Cookie", true)) safeHeaders.put(k, v)
            }
        }
        val headersJson = if (safeHeaders.length() > 0) safeHeaders.toString() else ""
        val effectiveClients = (clientOverride ?: listOf("android_vr", "tv_simply", "tv", "ios", "web_safari", "web"))
            .filter { it.isNotBlank() }
        val clientsJson = JSONArray(effectiveClients).toString()

        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_url", pageUrl))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_private", isPrivate))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_is_yt", isYt))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cookie", cookiePath.orEmpty()))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_headers", headersJson))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_yt_clients", clientsJson))
        py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_playlist", isPlaylistProbe))

        val script = """
import json, yt_dlp
_uh_register_webview_jcp()
_opts = {
    "quiet": True,
    "no_warnings": True,
    "noplaylist": (not bool(_uh_playlist)),
    "skip_download": True,
    "socket_timeout": 9,
    "extractor_retries": 1,
    "retries": 2,
    "check_formats": False,
}
if _uh_playlist:
    _opts["extract_flat"] = "in_playlist"
    _opts["playlistend"] = 100
if _uh_private:
    _opts["cachedir"] = False
if _uh_cookie:
    _opts["cookiefile"] = _uh_cookie
if _uh_headers:
    _opts["http_headers"] = json.loads(_uh_headers)
if _uh_qjs_path:
    _opts["js_runtimes"] = {"quickjs": {"path": _uh_qjs_path}}
else:
    _opts["js_runtimes"] = {"quickjs": {}}
if _uh_is_yt:
    _clients = json.loads(_uh_yt_clients) if _uh_yt_clients else ["android_vr", "tv_simply", "tv", "ios", "web_safari", "web"]
    _opts["extractor_args"] = {"youtube": {"player_client": _clients}}
try:
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _info = _ydl.extract_info(_uh_url, download=False)
except TypeError:
    _opts.pop("js_runtimes", None)
    _opts.pop("check_formats", None)
    if _uh_is_yt:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv_simply", "ios", "web"]}}
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _info = _ydl.extract_info(_uh_url, download=False)
_uh_json = json.dumps(_info or {}, default=str)
""".trimIndent()

        py.callAttr.invoke(py.builtins, "exec", arrayOf<Any?>(script, py.pyGlobals))
        val jsonObj = py.callAttr.invoke(py.pyGlobals, "get", arrayOf<Any?>("_uh_json"))
        return jsonObj?.toString().orEmpty()
    }

    fun downloadWithPythonEngine(
        appCtx: Context,
        meta: UhExtractorTaskMeta,
        formatSelector: String,
        trackHeaders: Map<String, String>,
        workDir: File,
        prefix: String,
        expectedBytes: Long,
        concurrentFragments: Int,
        isCancelledOrPaused: () -> Boolean,
        allowYtCookies: Boolean = false,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val py = preparePythonGlobals(appCtx)
        val isYt = UhMediaExtractorEngine.isYouTubeUrl(meta.pageUrl)
        val safeUrl = if (isYt) normalizeYouTubeUrlForAlpha(meta.pageUrl) else meta.pageUrl
        val cookieFile = if (!meta.isPrivate && (!isYt || allowYtCookies)) writeCookieFile(workDir, safeUrl, meta.headers) else null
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
                if (bytesNow > 0L) onProgress(bytesNow, expectedBytes)
                delay(350L)
            }
        }

        try {
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_url", safeUrl))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_fmt", formatSelector))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_out", outTemplate))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_private", meta.isPrivate))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_is_yt", isYt))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cookie", cookieFile?.absolutePath.orEmpty()))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_headers", headersJson))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cancel_path", cancelFlagFile.absolutePath))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_frags", concurrentFragments.coerceIn(1, 8)))

            val script = """
import json, os, yt_dlp
_uh_register_webview_jcp()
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
    "concurrent_fragment_downloads": int(_uh_frags or 4),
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
else:
    _opts["js_runtimes"] = {"quickjs": {}}
if _uh_is_yt:
    _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv_simply", "tv", "ios", "web_safari", "web"]}}
try:
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
except TypeError:
    _opts.pop("js_runtimes", None)
    if _uh_is_yt:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv_simply", "ios", "web"]}}
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
""".trimIndent()
            py.callAttr.invoke(py.builtins, "exec", arrayOf<Any?>(script, py.pyGlobals))
        } catch (ite: java.lang.reflect.InvocationTargetException) {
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

    // --- Section: PythonAndBetaJsonParsers ---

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
            val name = bestEntry.optString("name", "").trim().ifBlank { resolveLanguageDisplay(lang) }
            val label = if (isAuto && !name.contains("auto", true)) "$name (Auto)" else name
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
            ).take(12)
        } else {
            collected.sortedBy { it.label }
        }
        out.addAll(sorted)
    }

    private fun pickBestSubJsonEntry(entries: JSONArray): JSONObject? {
        // Prefer styled ASS / VTT / SRT first so styling can be preserved in MKV containers.
        val priority = listOf("ass", "ssa", "vtt", "srt", "ttml", "srv3")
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

    internal fun normalizeYouTubeUrlForBeta(rawUrl: String): String {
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

    private fun extractClenFromUrl(url: String): Long {
        if (!url.contains("clen=", ignoreCase = true)) return 0L
        return Regex("""(?:^|[?&])clen=(\d+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    fun ensureBetaInitialized(
        downloadClient: OkHttpClient,
        newPipeReadyFlag: java.util.concurrent.atomic.AtomicBoolean,
    ) {
        if (newPipeReadyFlag.get()) return
        synchronized(newPipeReadyFlag) {
            if (!newPipeReadyFlag.get()) {
                NewPipe.init(UhNewPipeOkHttpDownloader(downloadClient), Localization.DEFAULT)
                newPipeReadyFlag.set(true)
            }
        }
    }

    fun isYouTubePlaylistOrChannelUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        val query = uri.rawQuery.orEmpty().lowercase(Locale.ROOT)
        if (path.startsWith("/playlist") && query.contains("list=")) return true
        if ((path.startsWith("/@") || path.startsWith("/channel/") || path.startsWith("/c/")) && !query.contains("v=")) return true
        return false
    }

    fun extractWithBetaEngine(
        downloadClient: OkHttpClient,
        newPipeReadyFlag: java.util.concurrent.atomic.AtomicBoolean,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
    ): Result<UhExtractedMedia> {
        return try {
            ensureBetaInitialized(downloadClient, newPipeReadyFlag)
            if (isYouTubePlaylistOrChannelUrl(pageUrl)) {
                return extractPlaylistWithBetaEngine(downloadClient, newPipeReadyFlag, pageUrl, fallbackTitle, fallbackArtwork, isPrivate)
            }
            val canonicalUrl = normalizeYouTubeUrlForBeta(pageUrl)
            val info = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
            val title = info.name.orEmpty().trim().ifBlank { fallbackTitle.ifBlank { "Video" } }
            val uploader = info.uploaderName.orEmpty().trim()
            val thumb = info.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { fallbackArtwork }
            val durationSec = info.duration.takeIf { it > 0L } ?: fallbackDurationSec.coerceAtLeast(0L)

            val audioTracks = dedupeAudioTracks(
                info.audioStreams.mapIndexedNotNull { idx, a ->
                    val url = a.content.orEmpty().trim()
                    if (url.isBlank()) return@mapIndexedNotNull null
                    val bps = ((a.itagItem?.bitrate ?: 0).takeIf { it > 0 } ?: (a.averageBitrate.coerceAtLeast(0) * 1000)).toLong()
                    val exactBytes = (a.itagItem?.contentLength ?: 0L).coerceAtLeast(0L)
                        .takeIf { it > 0L } ?: extractClenFromUrl(url)
                    val resolvedBytes = if (exactBytes > 0L) exactBytes else estimateBytes(bps, durationSec)
                    val isEst = exactBytes <= 0L && resolvedBytes > 0L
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
                    val kbps = (bps / 1000L).toInt()
                    val baseRole = listOf(langDisplay, trackName.takeIf { !it.equals(langDisplay, true) }.orEmpty(), roleHint)
                        .filter { it.isNotBlank() && !it.matches(Regex("^audio\\s*\\d*$", RegexOption.IGNORE_CASE)) }
                        .distinct()
                        .joinToString(" • ")
                    UhExtractedAudioTrack(
                        id = "np_a_${lang.ifBlank { "def" }}_${outExt}_$idx",
                        label = buildRealAudioLabel(baseRole, "", codecTag, kbps, 0),
                        langCode = lang,
                        directUrl = url,
                        ext = outExt,
                        mime = UhMediaSelectionHelpers.mimeForExt(outExt),
                        bitrateBps = bps,
                        sizeBytes = resolvedBytes,
                        isEstimatedSize = isEst,
                        isDefault = idx == 0 || a.audioTrackType == AudioTrackType.ORIGINAL,
                        sourceEngine = ENGINE_TIER_BETA,
                        codec = codecTag,
                        role = roleHint,
                    )
                },
            )

            val bestMap = LinkedHashMap<String, UhExtractedFormat>()
            (info.videoOnlyStreams + info.videoStreams).forEachIndexed { idx, v ->
                val url = v.content.orEmpty().trim()
                if (url.isBlank()) return@forEachIndexed
                val height = Regex("""(\d+)""").find(v.getResolution().orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                if (height <= 0) return@forEachIndexed
                val fps = v.fps.coerceAtLeast(0)
                val suffix = v.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                val ext = if (suffix == "webm") "webm" else "mp4"
                val bps = (v.itagItem?.bitrate ?: 0).coerceAtLeast(0).toLong()
                val exactBytes = (v.itagItem?.contentLength ?: 0L).coerceAtLeast(0L)
                    .takeIf { it > 0L } ?: extractClenFromUrl(url)
                val resolvedBytes = if (exactBytes > 0L) exactBytes else estimateBytes(bps, durationSec)
                val isEst = exactBytes <= 0L && resolvedBytes > 0L
                val badge = codecBadge(v.codec.orEmpty().lowercase(Locale.ROOT))
                val fpsTag = if (fps >= 50) "$fps" else ""
                val item = UhExtractedFormat(
                    id = "np_v_${height}_${fps}_$idx",
                    label = "${height}p$fpsTag",
                    directUrl = url,
                    ext = ext,
                    mime = UhMediaSelectionHelpers.mimeForExt(ext),
                    height = height,
                    fps = fps,
                    vcodecBadge = badge,
                    bitrateBps = bps,
                    sizeBytes = resolvedBytes,
                    isEstimatedSize = isEst,
                    isVideoOnly = v.isVideoOnly,
                    sourceEngine = ENGINE_TIER_BETA,
                )
                val key = "${item.height}_${item.fps >= 50}_${item.ext}_${item.isVideoOnly}"
                val prev = bestMap[key]
                if (prev == null || item.bitrateBps > prev.bitrateBps || (item.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264")) {
                    bestMap[key] = item
                }
            }

            val subs = info.subtitles.mapIndexedNotNull { idx, s ->
                val sUrl = s.content.orEmpty().trim()
                if (!sUrl.startsWith("http", true)) return@mapIndexedNotNull null
                val lang = s.languageTag.orEmpty().ifBlank { s.locale?.language.orEmpty() }.lowercase(Locale.ROOT)
                val name = s.displayLanguageName.orEmpty().ifBlank { resolveLanguageDisplay(lang) }
                val ext = s.extension.orEmpty().lowercase(Locale.ROOT).ifBlank { "vtt" }
                UhExtractedSubtitleTrack(
                    id = "np_sub_${idx}_$lang",
                    langCode = lang,
                    label = if (s.isAutoGenerated && !name.contains("auto", true)) "$name (Auto)" else name,
                    url = sUrl,
                    ext = ext,
                    isAutoGenerated = s.isAutoGenerated,
                )
            }.distinctBy { "${it.langCode}|${it.isAutoGenerated}" }

            val chapters = info.streamSegments.mapIndexedNotNull { idx, seg ->
                val startMs = seg.startTimeSeconds.toLong().coerceAtLeast(0L) * 1000L
                val nextStart = info.streamSegments.getOrNull(idx + 1)?.startTimeSeconds?.toLong()?.times(1000L)
                val endMs = nextStart ?: (durationSec * 1000L)
                if (endMs > startMs) {
                    UhChapterItem(title = seg.title.orEmpty().ifBlank { "Chapter ${idx + 1}" }, startMs = startMs, endMs = endMs)
                } else null
            }

            val videos = sortVideoFormats(bestMap.values)
            if (videos.isEmpty() && audioTracks.isEmpty()) {
                return Result.failure(IllegalStateException("No playable formats returned"))
            }
            Result.success(
                UhExtractedMedia(
                    pageUrl = canonicalUrl,
                    title = title,
                    uploader = uploader,
                    thumbnailUrl = thumb,
                    durationSec = durationSec,
                    sourceEngine = ENGINE_TIER_BETA,
                    videoFormats = videos,
                    audioTracks = audioTracks,
                    subtitleTracks = subs,
                    chapters = chapters,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Beta extraction failed: ${t.message?.take(120)}")
            Result.failure(t)
        }
    }

    private fun extractPlaylistWithBetaEngine(
        downloadClient: OkHttpClient,
        newPipeReadyFlag: java.util.concurrent.atomic.AtomicBoolean,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        isPrivate: Boolean,
    ): Result<UhExtractedMedia> {
        return try {
            ensureBetaInitialized(downloadClient, newPipeReadyFlag)
            val info = PlaylistInfo.getInfo(ServiceList.YouTube, pageUrl)
            val title = info.name.orEmpty().trim().ifBlank { fallbackTitle.ifBlank { "Playlist" } }
            val uploader = info.uploaderName.orEmpty().trim()
            val thumb = info.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { fallbackArtwork }
            val entries = info.relatedItems
                .filterIsInstance<StreamInfoItem>()
                .take(100)
                .mapIndexedNotNull { idx, item ->
                    val itemUrl = item.url.orEmpty().trim()
                    if (!itemUrl.startsWith("http", true)) return@mapIndexedNotNull null
                    UhPlaylistEntry(
                        id = "np_pl_$idx",
                        title = item.name.orEmpty().trim().ifBlank { "Video ${idx + 1}" },
                        url = itemUrl,
                        durationSec = item.duration.coerceAtLeast(0L),
                        uploader = item.uploaderName.orEmpty().trim(),
                        thumbnailUrl = item.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { thumb },
                        index = idx,
                    )
                }
            if (entries.isEmpty()) return Result.failure(IllegalStateException("Playlist had no playable items"))
            Result.success(
                UhExtractedMedia(
                    pageUrl = pageUrl,
                    title = title,
                    uploader = uploader,
                    thumbnailUrl = thumb,
                    durationSec = 0L,
                    sourceEngine = ENGINE_TIER_BETA,
                    videoFormats = emptyList(),
                    audioTracks = emptyList(),
                    playlistEntries = entries,
                    playlistTitle = title,
                    isPlaylist = true,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Beta playlist failed: ${t.message?.take(120)}")
            Result.failure(t)
        }
    }

    // --- Section: SharedParsingAndCookieHelpers ---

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

    private fun buildRealAudioLabel(langOrRole: String, note: String, codecTag: String, kbps: Int, asrHz: Int): String {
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

    internal fun dedupeAudioTracks(list: List<UhExtractedAudioTrack>): List<UhExtractedAudioTrack> {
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

    fun writeCookieFile(tempDir: File, url: String, headers: Map<String, String>): File? {
        val cookieHeader = headers.entries.firstOrNull { it.key.equals("Cookie", true) }?.value
        if (cookieHeader.isNullOrBlank()) return null
        val rawHost = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if (rawHost.isBlank()) return null
        val netscapeDomain = when {
            rawHost == "youtu.be" || rawHost == "youtube.com" || rawHost.endsWith(".youtube.com") -> ".youtube.com"
            rawHost.startsWith("www.") -> rawHost.removePrefix("www")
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
                    sb.append(netscapeDomain).append("\tTRUE\t/\tTRUE\t").append(futureExpiry).append('\t')
                        .append(n).append('\t').append(v).append('\n')
                    count++
                }
            }
        }
        if (count == 0) return null
        cookieFile.writeText(sb.toString())
        return cookieFile
    }

    private class UhNewPipeOkHttpDownloader(
        private val client: OkHttpClient,
    ) : Downloader() {
        override fun execute(request: NpRequest): NpResponse {
            val method = request.httpMethod().uppercase(Locale.ROOT)
            val data = request.dataToSend()
            val body = if (method == "POST" || method == "PUT" || method == "PATCH") {
                (data ?: ByteArray(0)).toRequestBody()
            } else null
            val headersBuilder = Headers.Builder()
            request.headers().forEach { (name, values) ->
                values.forEach { v -> headersBuilder.add(name, v) }
            }
            val okReq = Request.Builder().url(request.url()).method(method, body).headers(headersBuilder.build()).build()
            client.newCall(okReq).execute().use { resp ->
                return NpResponse(resp.code, resp.message, resp.headers.toMultimap(), resp.body?.string(), resp.request.url.toString())
            }
        }
    }
}
