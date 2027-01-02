package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import java.io.File
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// --- Section: NativePythonAndQuickJsBridge ---

/**
 * Alpha extraction tier built on `yt-dlp-android` (Chaquopy Python runtime) + in-process
 * native QuickJS challenge solver (`quickjs-kt`), self-updating PyPI wheels with automatic
 * rollback, fast initial format streaming with progressive refinement, and gated cookie fallback.
 */
internal object UhMediaExtractorAlpha {

    private val FAST_YT_CLIENTS = listOf("android_vr", "tv")
    private val FULL_YT_CLIENTS = listOf("web_safari", "web", "android_vr", "tv")
    private val RECOVERY_GUEST_CLIENTS = listOf("android_vr", "tv", "ios")

    private val warmLock = Any()

    @Volatile
    private var extractorsWarmed = false

    internal data class AlphaPyEnv(
        val builtins: PyObject,
        val pyGlobals: PyObject,
    )

    fun preparePythonGlobals(appCtx: Context): AlphaPyEnv {
        UhAndroidJsRuntimeBridge.init(appCtx)
        val py = Python.getInstance()
        val builtins = py.getModule("builtins")
        val pyGlobals = builtins.callAttr("dict")

        val activeBundles = UhExtractorUpdater.activeBundlePaths(appCtx)
        val reloadMods = UhExtractorUpdater.consumeReloadFlag()
        if (reloadMods) {
            extractorsWarmed = false
        }
        val hasLocalEjs = activeBundles.any { it.contains("engine_ejs", ignoreCase = true) }

        pyGlobals.callAttr("__setitem__", "_uh_bundles", activeBundles.joinToString("\n"))
        pyGlobals.callAttr("__setitem__", "_uh_reload", reloadMods)
        pyGlobals.callAttr("__setitem__", "_uh_has_ejs", hasLocalEjs)
        pyGlobals.callAttr("__setitem__", "_uh_qjs_path", UhMediaExtractorParsers.discoverQuickJsBinaryPath(appCtx))
        pyGlobals.callAttr("__setitem__", "_uh_ffmpeg_path", UhMediaExtractorParsers.discoverFfmpegBinaryPath(appCtx))

        val bootScript = """
import sys
for _bp in [p for p in _uh_bundles.splitlines() if p]:
    if _bp not in sys.path:
        sys.path.insert(0, _bp)
if _uh_reload:
    for _m in [k for k in list(sys.modules.keys()) if k == "yt_dlp" or k.startswith("yt_dlp.") or k == "yt_dlp_ejs" or k.startswith("yt_dlp_ejs.")]:
        del sys.modules[_m]

def _uh_register_quickjs_jcp():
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
                        path="uh_native_quickjs",
                        version="2025.09.13",
                        version_tuple=(2025, 9, 13),
                        supported=True,
                    )
                QuickJsRuntime._info = _uh_rt_info
                if hasattr(QuickJsRuntime, "_determine_runtime_path"):
                    QuickJsRuntime._determine_runtime_path = lambda self: "uh_native_quickjs"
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
                        path="uh_native_quickjs",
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
        builtins.callAttr("exec", bootScript, pyGlobals)
        return AlphaPyEnv(builtins = builtins, pyGlobals = pyGlobals)
    }

    fun warmPythonAndExtractors(appCtx: Context) {
        if (extractorsWarmed) return
        synchronized(warmLock) {
            if (extractorsWarmed) return
            val env = preparePythonGlobals(appCtx)
            val warmScript = """
import json, yt_dlp
_uh_register_quickjs_jcp()
try:
    with yt_dlp.YoutubeDL({"quiet": True, "no_warnings": True, "skip_download": True}) as _ydl:
        _ydl.get_info_extractor("Generic")
except Exception:
    pass
""".trimIndent()
            env.builtins.callAttr("exec", warmScript, env.pyGlobals)
            extractorsWarmed = true
        }
    }

    fun normalizeYouTubeUrlForAlpha(rawUrl: String): String {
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

    fun isYouTubePlaylistOrChannelUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        val query = uri.rawQuery.orEmpty().lowercase(Locale.ROOT)
        if (path.startsWith("/playlist") && query.contains("list=")) return true
        if ((path.startsWith("/@") || path.startsWith("/channel/") || path.startsWith("/c/")) && !query.contains("v=")) return true
        return false
    }

    // --- Section: AlphaProbeAndDownloadExecution ---

    fun probeViaPythonBridge(
        appCtx: Context,
        pageUrl: String,
        isPrivate: Boolean,
        isYt: Boolean,
        headers: Map<String, String>,
        cookiePath: String?,
        clientOverride: List<String>? = null,
        isPlaylistProbe: Boolean = false,
        socketTimeoutSec: Int = 8,
    ): String {
        val env = preparePythonGlobals(appCtx)
        val safeHeaders = JSONObject()
        if (!isYt) {
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Cookie", true)) safeHeaders.put(k, v)
            }
        }
        val headersJson = if (safeHeaders.length() > 0) safeHeaders.toString() else ""
        val effectiveClients = (clientOverride ?: FULL_YT_CLIENTS).filter { it.isNotBlank() }
        val clientsJson = JSONArray(effectiveClients).toString()

        env.pyGlobals.callAttr("__setitem__", "_uh_url", pageUrl)
        env.pyGlobals.callAttr("__setitem__", "_uh_private", isPrivate)
        env.pyGlobals.callAttr("__setitem__", "_uh_is_yt", isYt)
        env.pyGlobals.callAttr("__setitem__", "_uh_cookie", cookiePath.orEmpty())
        env.pyGlobals.callAttr("__setitem__", "_uh_headers", headersJson)
        env.pyGlobals.callAttr("__setitem__", "_uh_yt_clients", clientsJson)
        env.pyGlobals.callAttr("__setitem__", "_uh_playlist", isPlaylistProbe)
        env.pyGlobals.callAttr("__setitem__", "_uh_sock_timeout", socketTimeoutSec.coerceIn(5, 15))

        val script = """
import json, yt_dlp
_uh_register_quickjs_jcp()
_opts = {
    "quiet": True,
    "no_warnings": True,
    "noplaylist": (not bool(_uh_playlist)),
    "skip_download": True,
    "socket_timeout": int(_uh_sock_timeout or 8),
    "extractor_retries": 1,
    "retries": 1,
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
if _uh_ffmpeg_path:
    _opts["ffmpeg_location"] = _uh_ffmpeg_path
if not _uh_has_ejs:
    _opts["remote_components"] = ["ejs:github"]
if _uh_qjs_path:
    _opts["js_runtimes"] = {"quickjs": {"path": _uh_qjs_path}}
else:
    _opts["js_runtimes"] = {"quickjs": {}}
if _uh_is_yt:
    _clients = json.loads(_uh_yt_clients) if _uh_yt_clients else ["web_safari", "web", "android_vr", "tv"]
    _opts["extractor_args"] = {"youtube": {"player_client": _clients}}
try:
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _info = _ydl.extract_info(_uh_url, download=False)
except TypeError:
    _opts.pop("js_runtimes", None)
    _opts.pop("remote_components", None)
    _opts.pop("check_formats", None)
    if _uh_is_yt:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv", "ios", "web"]}}
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _info = _ydl.extract_info(_uh_url, download=False)
_uh_json = json.dumps(_info or {}, default=str)
""".trimIndent()

        env.builtins.callAttr("exec", script, env.pyGlobals)
        val jsonObj = env.pyGlobals.callAttr("get", "_uh_json")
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
        if (!UhMediaExtractorEngine.ensurePythonEngineInitialized(appCtx)) {
            throw IllegalStateException("Built-in Media Engine unavailable on this device")
        }
        val env = preparePythonGlobals(appCtx)
        val isYt = UhMediaExtractorEngine.isYouTubeUrl(meta.pageUrl)
        val safeUrl = if (isYt) normalizeYouTubeUrlForAlpha(meta.pageUrl) else meta.pageUrl
        val cookieFile = if (!meta.isPrivate && (!isYt || allowYtCookies)) {
            UhMediaExtractorParsers.writeCookieFile(workDir, safeUrl, meta.headers)
        } else null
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
            env.pyGlobals.callAttr("__setitem__", "_uh_url", safeUrl)
            env.pyGlobals.callAttr("__setitem__", "_uh_fmt", formatSelector)
            env.pyGlobals.callAttr("__setitem__", "_uh_out", outTemplate)
            env.pyGlobals.callAttr("__setitem__", "_uh_private", meta.isPrivate)
            env.pyGlobals.callAttr("__setitem__", "_uh_is_yt", isYt)
            env.pyGlobals.callAttr("__setitem__", "_uh_cookie", cookieFile?.absolutePath.orEmpty())
            env.pyGlobals.callAttr("__setitem__", "_uh_headers", headersJson)
            env.pyGlobals.callAttr("__setitem__", "_uh_cancel_path", cancelFlagFile.absolutePath)
            env.pyGlobals.callAttr("__setitem__", "_uh_frags", concurrentFragments.coerceIn(1, 8))

            val script = """
import json, os, yt_dlp
_uh_register_quickjs_jcp()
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
if _uh_ffmpeg_path:
    _opts["ffmpeg_location"] = _uh_ffmpeg_path
if not _uh_has_ejs:
    _opts["remote_components"] = ["ejs:github"]
if _uh_qjs_path:
    _opts["js_runtimes"] = {"quickjs": {"path": _uh_qjs_path}}
else:
    _opts["js_runtimes"] = {"quickjs": {}}
if _uh_is_yt:
    _opts["extractor_args"] = {"youtube": {"player_client": ["web_safari", "web", "android_vr", "tv"]}}
try:
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
except TypeError:
    _opts.pop("js_runtimes", None)
    _opts.pop("remote_components", None)
    if _uh_is_yt:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv", "ios", "web"]}}
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
""".trimIndent()
            env.builtins.callAttr("exec", script, env.pyGlobals)
        } catch (pe: PyException) {
            if (isCancelledOrPaused() || pe.message?.contains("Cancel", true) == true) {
                throw CancellationException("Download stopped")
            }
            if (UhExtractorUpdater.rollbackBrokenUpdateIfNeeded(appCtx, pe.message)) {
                throw IllegalStateException("Engine self-repaired; please retry this download")
            }
            throw IllegalStateException("Media download failed: ${pe.message?.take(120)}")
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

    // --- Section: AlphaExtractionAndSmartRecovery ---

    suspend fun extractAlphaWithRecovery(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
        isPlaylistProbe: Boolean,
        onPartialResult: ((UhExtractedMedia) -> Unit)? = null,
    ): Result<UhExtractedMedia> {
        val isYt = UhMediaExtractorEngine.isYouTubeUrl(pageUrl)

        // Phase 1: Fast shallow probe (no heavy webpage/JS challenge delay for YT Innertube fast clients;
        // single crisp 8s timeout for general sites). Emit immediately once usable formats arrive.
        val initialClients = if (isYt && !isPlaylistProbe) FAST_YT_CLIENTS else null
        var bestRes = extractWithAlphaEngine(
            appCtx = appCtx,
            pageUrl = pageUrl,
            fallbackTitle = fallbackTitle,
            fallbackArtwork = fallbackArtwork,
            fallbackDurationSec = fallbackDurationSec,
            isPrivate = isPrivate,
            headers = headers,
            allowCookies = false,
            clientOverride = initialClients,
            isPlaylistProbe = isPlaylistProbe,
            socketTimeoutSec = if (isYt) 7 else 8,
        )
        bestRes.getOrNull()?.let { firstMedia ->
            onPartialResult?.invoke(firstMedia)
        }

        // Phase 2 (YouTube single-video refinement): If fast Innertube omitted high-res adaptive
        // formats, dubbed audio, or creator subtitles, enrich via web clients + QuickJS solver.
        if (isYt && !isPlaylistProbe) {
            val fastMedia = bestRes.getOrNull()
            val needsFullRefinement = fastMedia == null ||
                fastMedia.subtitleTracks.isEmpty() ||
                fastMedia.videoFormats.none { it.height >= 1080 } ||
                fastMedia.audioTracks.size <= 1
            if (needsFullRefinement) {
                val refinedRes = extractWithAlphaEngine(
                    appCtx = appCtx,
                    pageUrl = pageUrl,
                    fallbackTitle = fallbackTitle,
                    fallbackArtwork = fallbackArtwork,
                    fallbackDurationSec = fallbackDurationSec,
                    isPrivate = isPrivate,
                    headers = headers,
                    allowCookies = false,
                    clientOverride = FULL_YT_CLIENTS,
                    isPlaylistProbe = false,
                    socketTimeoutSec = 9,
                )
                val refinedMedia = refinedRes.getOrNull()
                if (refinedMedia != null) {
                    val combined = if (fastMedia != null) mergeAlphaMedia(fastMedia, refinedMedia) else refinedMedia
                    bestRes = Result.success(combined)
                }
            }
        }

        val firstMsg = bestRes.exceptionOrNull()?.message
        val firstMaxHeight = bestRes.getOrNull()?.videoFormats?.maxOfOrNull { it.height } ?: 0
        val cookieFallbackEnabled = !isPrivate && SettingsPrefs.getBool(appCtx, SettingsPrefs.K_DL_COOKIE_FALLBACK, true)

        val shouldTryCookies = cookieFallbackEnabled && (
            (bestRes.isFailure && UhMediaExtractorEngine.isAuthOrGateError(firstMsg)) ||
                (isYt && bestRes.isSuccess && firstMaxHeight in 1..480)
            )

        if (shouldTryCookies) {
            val authedHeaders = UhMediaExtractorEngine.resolveNonPrivateSiteHeaders(pageUrl, headers)
            val hasCookies = authedHeaders.entries.any { it.key.equals("Cookie", true) && it.value.isNotBlank() }
            if (hasCookies) {
                val cookieRes = extractWithAlphaEngine(
                    appCtx = appCtx,
                    pageUrl = pageUrl,
                    fallbackTitle = fallbackTitle,
                    fallbackArtwork = fallbackArtwork,
                    fallbackDurationSec = fallbackDurationSec,
                    isPrivate = false,
                    headers = authedHeaders,
                    allowCookies = true,
                    isPlaylistProbe = isPlaylistProbe,
                    socketTimeoutSec = 9,
                )
                val cookieMedia = cookieRes.getOrNull()
                val cookieHeight = cookieMedia?.videoFormats?.maxOfOrNull { it.height } ?: 0
                if (cookieMedia != null && (bestRes.isFailure || cookieHeight > firstMaxHeight)) {
                    val prev = bestRes.getOrNull()
                    return Result.success(if (prev != null) mergeAlphaMedia(prev, cookieMedia) else cookieMedia)
                }
                if (isYt && cookieRes.isFailure && UhMediaExtractorEngine.isAuthOrGateError(cookieRes.exceptionOrNull()?.message)) {
                    val guestClientRes = extractWithAlphaEngine(
                        appCtx = appCtx,
                        pageUrl = pageUrl,
                        fallbackTitle = fallbackTitle,
                        fallbackArtwork = fallbackArtwork,
                        fallbackDurationSec = fallbackDurationSec,
                        isPrivate = isPrivate,
                        headers = emptyMap(),
                        allowCookies = false,
                        clientOverride = RECOVERY_GUEST_CLIENTS,
                        isPlaylistProbe = isPlaylistProbe,
                        socketTimeoutSec = 8,
                    )
                    if (guestClientRes.isSuccess) return guestClientRes
                }
            }
        }

        if (isYt && bestRes.isFailure && UhMediaExtractorEngine.isAuthOrGateError(firstMsg)) {
            val guestFallback = extractWithAlphaEngine(
                appCtx = appCtx,
                pageUrl = pageUrl,
                fallbackTitle = fallbackTitle,
                fallbackArtwork = fallbackArtwork,
                fallbackDurationSec = fallbackDurationSec,
                isPrivate = isPrivate,
                headers = emptyMap(),
                allowCookies = false,
                clientOverride = RECOVERY_GUEST_CLIENTS,
                isPlaylistProbe = isPlaylistProbe,
                socketTimeoutSec = 8,
            )
            if (guestFallback.isSuccess) return guestFallback
        }
        return bestRes
    }

    private fun mergeAlphaMedia(
        primary: UhExtractedMedia,
        refined: UhExtractedMedia,
    ): UhExtractedMedia {
        val mergedVideos = LinkedHashMap<String, UhExtractedFormat>()
        (primary.videoFormats + refined.videoFormats).forEach { f ->
            val key = "${f.height}_${f.fps >= 50}_${f.ext}_${f.isVideoOnly}"
            val prev = mergedVideos[key]
            val replace = prev == null ||
                (!f.isEstimatedSize && f.sizeBytes > 0L && (prev.isEstimatedSize || prev.sizeBytes <= 0L)) ||
                f.sizeBytes > prev.sizeBytes ||
                (f.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264" && f.height == prev.height)
            if (replace) mergedVideos[key] = f
        }
        val mergedAudios = UhMediaExtractorParsers.dedupeAudioTracks(primary.audioTracks + refined.audioTracks)
        val mergedSubs = (refined.subtitleTracks + primary.subtitleTracks)
            .distinctBy {
                "${it.langCode.lowercase(Locale.ROOT)}|${it.label.trim().lowercase(Locale.ROOT)}|${it.isAutoGenerated}"
            }
        return refined.copy(
            title = refined.title.ifBlank { primary.title },
            uploader = refined.uploader.ifBlank { primary.uploader },
            thumbnailUrl = refined.thumbnailUrl.ifBlank { primary.thumbnailUrl },
            durationSec = if (refined.durationSec > 0L) refined.durationSec else primary.durationSec,
            videoFormats = UhMediaExtractorParsers.sortVideoFormats(mergedVideos.values),
            audioTracks = mergedAudios,
            subtitleTracks = mergedSubs,
            chapters = if (refined.chapters.isNotEmpty()) refined.chapters else primary.chapters,
            playlistEntries = if (refined.playlistEntries.isNotEmpty()) refined.playlistEntries else primary.playlistEntries,
        )
    }

    fun extractWithAlphaEngine(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
        allowCookies: Boolean = false,
        clientOverride: List<String>? = null,
        isPlaylistProbe: Boolean = false,
        socketTimeoutSec: Int = 8,
    ): Result<UhExtractedMedia> {
        if (!UhMediaExtractorEngine.ensurePythonEngineInitialized(appCtx)) {
            return Result.failure(IllegalStateException("Built-in Media Engine unavailable on this device"))
        }
        var res = runSingleAlphaExtractAttempt(
            appCtx = appCtx,
            pageUrl = pageUrl,
            fallbackTitle = fallbackTitle,
            fallbackArtwork = fallbackArtwork,
            fallbackDurationSec = fallbackDurationSec,
            isPrivate = isPrivate,
            headers = headers,
            allowCookies = allowCookies,
            clientOverride = clientOverride,
            isPlaylistProbe = isPlaylistProbe,
            socketTimeoutSec = socketTimeoutSec,
        )
        val errMsg = res.exceptionOrNull()?.message
        if (res.isFailure && UhExtractorUpdater.rollbackBrokenUpdateIfNeeded(appCtx, errMsg)) {
            extractorsWarmed = false
            res = runSingleAlphaExtractAttempt(
                appCtx = appCtx,
                pageUrl = pageUrl,
                fallbackTitle = fallbackTitle,
                fallbackArtwork = fallbackArtwork,
                fallbackDurationSec = fallbackDurationSec,
                isPrivate = isPrivate,
                headers = headers,
                allowCookies = allowCookies,
                clientOverride = clientOverride,
                isPlaylistProbe = isPlaylistProbe,
                socketTimeoutSec = socketTimeoutSec,
            )
        }
        return res
    }

    private fun runSingleAlphaExtractAttempt(
        appCtx: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
        headers: Map<String, String>,
        allowCookies: Boolean,
        clientOverride: List<String>?,
        isPlaylistProbe: Boolean,
        socketTimeoutSec: Int,
    ): Result<UhExtractedMedia> {
        val tempDir = File(appCtx.cacheDir, "uh_probe_${System.nanoTime()}")
        var cookieFile: File? = null
        return try {
            val isYt = UhMediaExtractorEngine.isYouTubeUrl(pageUrl)
            val probeUrl = if (isYt) normalizeYouTubeUrlForAlpha(pageUrl) else pageUrl
            cookieFile = if (!isPrivate && allowCookies) {
                UhMediaExtractorParsers.writeCookieFile(tempDir, probeUrl, headers)
            } else null
            val rawOut = probeViaPythonBridge(
                appCtx = appCtx,
                pageUrl = probeUrl,
                isPrivate = isPrivate,
                isYt = isYt,
                headers = headers,
                cookiePath = cookieFile?.absolutePath,
                clientOverride = clientOverride,
                isPlaylistProbe = isPlaylistProbe,
                socketTimeoutSec = socketTimeoutSec,
            ).trim()
            val jsonStart = rawOut.indexOf('{')
            if (jsonStart < 0) return Result.failure(IllegalStateException("No downloadable formats found"))
            val parsed = UhMediaExtractorParsers.parsePythonProbeJson(
                JSONObject(rawOut.substring(jsonStart)),
                probeUrl, fallbackTitle, fallbackArtwork, fallbackDurationSec,
            )
            if (!UhMediaExtractorEngine.hasUsableMedia(parsed)) {
                Result.failure(IllegalStateException("No playable formats returned"))
            } else {
                Result.success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (pe: PyException) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe failed: ${pe.message?.lineSequence()?.firstOrNull()?.take(120)}")
            Result.failure(pe)
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe error: ${t.message?.lineSequence()?.firstOrNull()?.take(120)}")
            Result.failure(t)
        } finally {
            runCatching { cookieFile?.delete() }
            runCatching { tempDir.deleteRecursively() }
        }
    }
}
