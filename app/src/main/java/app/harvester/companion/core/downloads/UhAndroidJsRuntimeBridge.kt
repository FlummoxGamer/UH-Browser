package app.harvester.companion.core.downloads

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import app.harvester.companion.UHLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.json.JSONTokener

// --- Section: JsRuntimeBridgeAndQuickJsVerifier ---

/**
 * Provides two layers of JavaScript challenge evaluation for [UhMediaExtractorEngine]:
 * 1. Verifies native QuickJS (`qjs`) execution safely via [testQuickJsBinary] so Android W^X
 *    restrictions on `filesDir` never feed a non-executable binary to Python core.
 * 2. In-process headless WebView V8 bridge ([evalJs]) invoked from Python's custom EJS
 *    provider when no standalone executable JS binary can run on Android 10–16 (`targetSdk 36`).
 */
internal object UhAndroidJsRuntimeBridge {

    private const val INIT_TIMEOUT_SEC = 5L
    private const val EVAL_TIMEOUT_SEC = 15L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var runtimeWebView: WebView? = null

    @Volatile
    private var pageReady = false

    private val prewarmStarted = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val evalLock = Any()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun prewarmAsync(context: Context) {
        init(context)
        if (!prewarmStarted.compareAndSet(false, true)) return
        val ctx = appContext ?: return
        if (UhMediaExtractorParsers.discoverQuickJsBinaryPath(ctx).isNotBlank()) return
        ensureWebViewReady(ctx)
    }

    fun testQuickJsBinary(path: String): Boolean {
        if (path.isBlank()) return false
        val file = File(path)
        if (!file.isFile || !file.canExecute()) return false
        return runCatching {
            val proc = ProcessBuilder(path, "--eval", "console.log('uh_qjs_ok')")
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(2, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching false
            }
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.exitValue() == 0 && out.contains("uh_qjs_ok")
        }.getOrDefault(false)
    }

    @JvmStatic
    fun evalJs(script: String): String {
        val ctx = appContext ?: throw IllegalStateException("JS bridge not initialized")
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("JS bridge cannot block main thread")
        }
        if (script.isBlank()) return ""

        synchronized(evalLock) {
            val wv = ensureWebViewReady(ctx)
                ?: throw IllegalStateException("In-process JS engine unavailable")

            val quotedScript = JSONObject.quote(script)
            val wrapper = """
                (function() {
                  var __uh_out = [];
                  var __uh_origLog = console.log;
                  var __uh_origInfo = console.info;
                  var __uh_origWarn = console.warn;
                  var __uh_origErr = console.error;
                  var __uh_fmt = function() {
                    var parts = [];
                    for (var i = 0; i < arguments.length; i++) {
                      var v = arguments[i];
                      if (typeof v === 'string') {
                        parts.push(v);
                      } else if (v === undefined) {
                        parts.push('undefined');
                      } else if (v === null) {
                        parts.push('null');
                      } else {
                        try { parts.push(typeof v === 'object' ? JSON.stringify(v) : String(v)); }
                        catch (_) { parts.push(String(v)); }
                      }
                    }
                    return parts.join(' ');
                  };
                  console.log = function() { __uh_out.push(__uh_fmt.apply(null, arguments)); };
                  console.info = console.log;
                  console.warn = console.log;
                  console.error = function() { __uh_out.push(__uh_fmt.apply(null, arguments)); };
                  var print = console.log;
                  if (typeof globalThis !== 'undefined') {
                    globalThis.print = print;
                    if (!globalThis.scriptArgs) globalThis.scriptArgs = [];
                  }
                  try {
                    (0, eval)($quotedScript);
                    return JSON.stringify({ ok: true, out: __uh_out.join('\n') });
                  } catch (e) {
                    var msg = (e && e.stack) ? String(e.stack) : String(e);
                    return JSON.stringify({ ok: false, err: msg });
                  } finally {
                    console.log = __uh_origLog;
                    console.info = __uh_origInfo;
                    console.warn = __uh_origWarn;
                    console.error = __uh_origErr;
                  }
                })()
            """.trimIndent()

            val latch = CountDownLatch(1)
            var rawResult: String? = null
            mainHandler.post {
                runCatching {
                    wv.evaluateJavascript(wrapper) { value ->
                        rawResult = value
                        latch.countDown()
                    }
                }.onFailure {
                    latch.countDown()
                }
            }
            if (!latch.await(EVAL_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                pageReady = false
                mainHandler.post {
                    runCatching { runtimeWebView?.destroy() }
                    runtimeWebView = null
                }
                throw IllegalStateException("In-process JS solver timed out")
            }
            val payload = unquoteEvaluateResult(rawResult)
                ?: throw IllegalStateException("In-process JS solver returned empty result")
            val json = JSONObject(payload)
            if (!json.optBoolean("ok", false)) {
                val err = json.optString("err", "Unknown JS error").take(180)
                throw IllegalStateException("In-process JS error: $err")
            }
            return json.optString("out", "")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebViewReady(ctx: Context): WebView? {
        runtimeWebView?.let { existing ->
            if (pageReady) return existing
        }
        val readyLatch = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val wv = runtimeWebView ?: WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.databaseEnabled = false
                    settings.loadsImagesAutomatically = false
                    settings.blockNetworkLoads = true
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    settings.setSupportMultipleWindows(false)
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            pageReady = true
                            readyLatch.countDown()
                        }
                    }
                    runtimeWebView = this
                }
                if (!pageReady) {
                    wv.loadDataWithBaseURL(
                        "https://localhost/",
                        "<!doctype html><html><head></head><body></body></html>",
                        "text/html",
                        "utf-8",
                        null,
                    )
                } else {
                    readyLatch.countDown()
                }
            }.onFailure { t ->
                UHLog.w("media_dl", "In-process JS init skipped: ${t.message}")
                readyLatch.countDown()
            }
        }
        readyLatch.await(INIT_TIMEOUT_SEC, TimeUnit.SECONDS)
        if (!pageReady) {
            mainHandler.post {
                runCatching { runtimeWebView?.destroy() }
                runtimeWebView = null
            }
            return null
        }
        return runtimeWebView
    }

    private fun unquoteEvaluateResult(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val decoded = JSONTokener(raw).nextValue()
            decoded as? String
        }.getOrNull()
    }
}
