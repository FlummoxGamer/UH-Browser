package app.harvester.companion.core.downloads

import android.content.Context
import android.os.SystemClock
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URI
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// --- Section: PythonAlphaBridgeAndSolver ---

/**
 * Rebuilt Alpha extraction tier built on self-updating Python core wheels (`yt-dlp` + `yt-dlp-ejs`),
 * packaged Deno/QuickJS binaries or in-process native QuickJS-ng (`quickjs-kt`) JNI challenge solver,
 * interruptible bounded probe execution, smart guest clients, and gated browser cookie fallback.
 */
internal object UhMediaExtractorAlpha {

    private val SMART_GUEST_CLIENTS = listOf("android_vr", "tv", "ios", "web_safari", "web")
    private val RECOVERY_GUEST_CLIENTS = listOf("android_vr", "tv", "ios")

    private val probeThreadSeq = AtomicInteger(1)
    private val alphaProbeExecutor = Executors.newCachedThreadPool(
        ThreadFactory { r ->
            Thread(r, "uh-alpha-probe-${probeThreadSeq.getAndIncrement()}").apply {
                isDaemon = true
            }
        },
    )

    fun prewarmPythonBridge(appCtx: Context) {
        val py = preparePythonGlobals(appCtx)
        py.callAttr.invoke(
            py.builtins,
            "exec",
            arrayOf<Any?>(
                "import json, yt_dlp\n_uh_register_native_js_runtime()",
                py.pyGlobals,
            ),
        )
    }

    fun preparePythonGlobals(appCtx: Context): UhMediaExtractorParsers.PyBridgeRefs {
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
        val (jsKind, jsPath) = UhMediaExtractorParsers.discoverJsRuntimeBinary(appCtx)
        val nativeLibDir = runCatching { appCtx.applicationInfo.nativeLibraryDir.orEmpty() }.getOrDefault("")
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_bundles", activeBundles.joinToString("\n")))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_reload", reloadMods))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_js_kind", jsKind))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_js_path", jsPath))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_native_lib_dir", nativeLibDir))
        callAttr.invoke(pyGlobals, "__setitem__", arrayOf<Any?>("_uh_ffmpeg_path", UhMediaExtractorParsers.discoverFfmpegBinaryPath(appCtx)))

        val bootScript = """
import os, sys
if _uh_native_lib_dir:
    _cur_path = os.environ.get("PATH", "")
    if _uh_native_lib_dir not in _cur_path.split(os.pathsep):
        os.environ["PATH"] = _uh_native_lib_dir + (os.pathsep + _cur_path if _cur_path else "")

for _bp in [p for p in _uh_bundles.splitlines() if p]:
    if _bp not in sys.path:
        sys.path.insert(0, _bp)
if _uh_reload:
    for _m in [k for k in list(sys.modules.keys()) if k == "yt_dlp" or k.startswith("yt_dlp.") or k == "yt_dlp_ejs" or k.startswith("yt_dlp_ejs.")]:
        del sys.modules[_m]

def _uh_has_local_ejs():
    try:
        import yt_dlp_ejs
        return True
    except Exception:
        return False

def _uh_register_native_js_runtime():
    if _uh_js_path:
        return
    try:
        from java import jclass
        _bridge = jclass("app.harvester.companion.core.downloads.UhAndroidJsRuntimeBridge")
        _rt_ver = "2025.09.13"
        _rt_ver_t = (2025, 9, 13)
        try:
            from yt_dlp.utils._jsruntime import QuickJsRuntime, JsRuntimeInfo
            if not getattr(QuickJsRuntime, "_uh_patched", False):
                def _uh_make_rt_info():
                    return JsRuntimeInfo(
                        name="quickjs",
                        path="uh_native_quickjs_ng",
                        version=_rt_ver,
                        version_tuple=_rt_ver_t,
                        supported=True,
                    )
                QuickJsRuntime._info = lambda self: _uh_make_rt_info()
                try:
                    QuickJsRuntime.info = property(lambda self: _uh_make_rt_info())
                except Exception:
                    pass
                QuickJsRuntime._uh_patched = True
        except Exception:
            pass
        from yt_dlp.extractor.youtube.jsc._builtin.quickjs import QuickJSJCP
        if not getattr(QuickJSJCP, "_uh_patched", False):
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
                        path="uh_native_quickjs_ng",
                        version=_rt_ver,
                        version_tuple=_rt_ver_t,
                        supported=True,
                    )
                except Exception:
                    pass
            QuickJSJCP._uh_patched = True
    except Exception:
        pass
""".trimIndent()
        callAttr.invoke(builtins, "exec", arrayOf<Any?>(bootScript, pyGlobals))
        return UhMediaExtractorParsers.PyBridgeRefs(builtins = builtins, pyGlobals = pyGlobals, callAttr = callAttr)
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
        timeoutMs: Long = UhMediaExtractorEngine.ALPHA_PROBE_TIMEOUT_MS,
    ): String {
        val safeTimeoutMs = timeoutMs.coerceIn(3_000L, 20_000L)
        val future = alphaProbeExecutor.submit(
            Callable {
                val py = preparePythonGlobals(appCtx)
                val safeHeaders = JSONObject()
                if (!isYt) {
                    headers.forEach { (k, v) ->
                        if (v.isNotBlank() && !k.equals("Cookie", true)) safeHeaders.put(k, v)
                    }
                }
                val headersJson = if (safeHeaders.length() > 0) safeHeaders.toString() else ""
                val effectiveClients = (clientOverride ?: SMART_GUEST_CLIENTS).filter { it.isNotBlank() }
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
_uh_register_native_js_runtime()
_opts = {
    "quiet": True,
    "no_warnings": True,
    "no_color": True,
    "noplaylist": (not bool(_uh_playlist)),
    "skip_download": True,
    "socket_timeout": 8,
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
if _uh_js_kind and _uh_js_path:
    _opts["js_runtimes"] = {_uh_js_kind: {"path": _uh_js_path}}
else:
    _opts["js_runtimes"] = {"quickjs": {}}
if not _uh_has_local_ejs():
    _opts["remote_components"] = ["ejs:github"]
if _uh_is_yt:
    _clients = json.loads(_uh_yt_clients) if _uh_yt_clients else ["android_vr", "tv", "ios", "web_safari", "web"]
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

                py.callAttr.invoke(py.builtins, "exec", arrayOf<Any?>(script, py.pyGlobals))
                val jsonObj = py.callAttr.invoke(py.pyGlobals, "get", arrayOf<Any?>("_uh_json"))
                jsonObj?.toString().orEmpty()
            },
        )
        return try {
            future.get(safeTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw IllegalStateException("Alpha extractor timed out after ${safeTimeoutMs / 1000L}s")
        }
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
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_url", safeUrl))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_fmt", formatSelector))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_out", outTemplate))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_private", meta.isPrivate))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_is_yt", isYt))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cookie", cookieFile?.absolutePath.orEmpty()))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_headers", headersJson))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_cancel_path", cancelFlagFile.absolutePath))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_frags", concurrentFragments.coerceIn(1, 8)))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_clip_start", meta.clipStartSec?.toDouble()))
            py.callAttr.invoke(py.pyGlobals, "__setitem__", arrayOf<Any?>("_uh_clip_end", meta.clipEndSec?.toDouble()))

            val script = """
import json, os, yt_dlp
_uh_register_native_js_runtime()
def _uh_hook(d):
    if _uh_cancel_path and os.path.exists(_uh_cancel_path):
        raise yt_dlp.utils.DownloadCancelled("Cancelled by user")
_opts = {
    "quiet": True,
    "no_warnings": True,
    "no_color": True,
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
    if _uh_clip_start is not None or _uh_clip_end is not None:
        try:
            from yt_dlp.utils import download_range_func
            _s = float(_uh_clip_start) if _uh_clip_start is not None else 0.0
            _e = float(_uh_clip_end) if _uh_clip_end is not None else float("inf")
            if _e > _s:
                _opts["download_ranges"] = download_range_func(None, [(_s, _e)])
        except Exception:
            pass
if _uh_js_kind and _uh_js_path:
    _opts["js_runtimes"] = {_uh_js_kind: {"path": _uh_js_path}}
else:
    _opts["js_runtimes"] = {"quickjs": {}}
if not _uh_has_local_ejs():
    _opts["remote_components"] = ["ejs:github"]
if _uh_is_yt:
    _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv", "ios", "web_safari", "web"]}}
try:
    with yt_dlp.YoutubeDL(_opts) as _ydl:
        _ydl.download([_uh_url])
except TypeError:
    _opts.pop("js_runtimes", None)
    _opts.pop("remote_components", None)
    _opts.pop("download_ranges", None)
    if _uh_is_yt:
        _opts["extractor_args"] = {"youtube": {"player_client": ["android_vr", "tv", "ios", "web"]}}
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
        timeoutMs: Long = UhMediaExtractorEngine.ALPHA_PROBE_TIMEOUT_MS,
    ): Result<UhExtractedMedia> {
        val totalBudgetMs = timeoutMs.coerceIn(5_000L, 20_000L)
        val deadlineMs = SystemClock.elapsedRealtime() + totalBudgetMs

        fun remainingBudgetMs(): Long = (deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

        // 1. Smart guest-first attempt so stale account cookies never trigger bot/sign-in rejection.
        val res = extractWithAlphaEngine(
            appCtx = appCtx,
            pageUrl = pageUrl,
            fallbackTitle = fallbackTitle,
            fallbackArtwork = fallbackArtwork,
            fallbackDurationSec = fallbackDurationSec,
            isPrivate = isPrivate,
            headers = headers,
            allowCookies = false,
            isPlaylistProbe = isPlaylistProbe,
            timeoutMs = remainingBudgetMs().coerceAtLeast(3_500L),
        )

        val firstMsg = res.exceptionOrNull()?.message
        val firstMaxHeight = res.getOrNull()?.videoFormats?.maxOfOrNull { it.height } ?: 0
        val cookieFallbackEnabled = !isPrivate && SettingsPrefs.getBool(appCtx, SettingsPrefs.K_DL_COOKIE_FALLBACK, true)
        val isYt = UhMediaExtractorEngine.isYouTubeUrl(pageUrl)

        val shouldTryCookies = cookieFallbackEnabled &&
            remainingBudgetMs() >= 4_500L && (
                (res.isFailure && UhMediaExtractorEngine.isAuthOrGateError(firstMsg)) ||
                    (isYt && res.isSuccess && firstMaxHeight in 1..480)
                )

        if (shouldTryCookies) {
            val authedHeaders = UhMediaExtractorEngine.resolveNonPrivateSiteHeaders(pageUrl, headers)
            val hasCookies = authedHeaders.entries.any { it.key.equals("Cookie", true) && it.value.isNotBlank() }
            if (hasCookies && remainingBudgetMs() >= 4_000L) {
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
                    timeoutMs = remainingBudgetMs().coerceAtLeast(3_500L),
                )
                val cookieHeight = cookieRes.getOrNull()?.videoFormats?.maxOfOrNull { it.height } ?: 0
                if (cookieRes.isSuccess && (res.isFailure || cookieHeight > firstMaxHeight)) {
                    return cookieRes
                }
                if (isYt &&
                    remainingBudgetMs() >= 4_000L &&
                    cookieRes.isFailure &&
                    UhMediaExtractorEngine.isAuthOrGateError(cookieRes.exceptionOrNull()?.message)
                ) {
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
                        timeoutMs = remainingBudgetMs().coerceAtLeast(3_500L),
                    )
                    if (guestClientRes.isSuccess) return guestClientRes
                }
            }
        }

        if (isYt && remainingBudgetMs() >= 4_000L && res.isFailure && UhMediaExtractorEngine.isAuthOrGateError(firstMsg)) {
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
                timeoutMs = remainingBudgetMs().coerceAtLeast(3_500L),
            )
            if (guestFallback.isSuccess) return guestFallback
        }
        return res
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
        timeoutMs: Long = UhMediaExtractorEngine.ALPHA_PROBE_TIMEOUT_MS,
    ): Result<UhExtractedMedia> {
        if (!UhMediaExtractorEngine.ensurePythonEngineInitialized(appCtx)) {
            return Result.failure(IllegalStateException("Built-in Media Engine unavailable on this device"))
        }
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
                timeoutMs = timeoutMs,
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
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException ?: ite
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe failed: ${cause.message?.lineSequence()?.firstOrNull()?.take(120)}")
            Result.failure(cause)
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Alpha probe error: ${t.message?.lineSequence()?.firstOrNull()?.take(120)}")
            Result.failure(t)
        } finally {
            runCatching { cookieFile?.delete() }
            runCatching { tempDir.deleteRecursively() }
        }
    }
}
