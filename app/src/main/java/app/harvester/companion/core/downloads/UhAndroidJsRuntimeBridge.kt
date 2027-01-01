package app.harvester.companion.core.downloads

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import app.harvester.companion.UHLog
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

// --- Section: NativeQuickJsAndBinaryRuntimeBridge ---

/**
 * Provides W^X-compliant native JavaScript challenge execution for the rebuilt Alpha extractor:
 * 1. Discovers any executable standalone `libdeno.so` / `libqjs.so` packaged in `nativeLibraryDir`.
 * 2. Executes challenge scripts in-process using native C QuickJS-ng (`quickjs-kt` JNI) with
 *    zero Android Binder 1MB limit and zero Chromium UI-thread blocking.
 * 3. Keeps an isolated headless WebView fallback only if JNI library loading fails on a device.
 */
internal object UhAndroidJsRuntimeBridge {

    private const val INIT_TIMEOUT_SEC = 5L
    private const val EVAL_TIMEOUT_SEC = 12L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var nativeQuickJsAvailable: Boolean? = null

    @Volatile
    private var runtimeWebView: WebView? = null

    @Volatile
    private var pageReady = false

    private val prewarmStarted = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val nativeEvalLock = Any()
    private val webViewEvalLock = Any()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun isNativeQuickJsReady(context: Context): Boolean {
        init(context)
        if (UhMediaExtractorParsers.discoverQuickJsBinaryPath(context.applicationContext).isNotBlank()) {
            return true
        }
        return verifyNativeQuickJsJni()
    }

    fun prewarmAsync(context: Context) {
        init(context)
        if (!prewarmStarted.compareAndSet(false, true)) return
        val ctx = context.applicationContext
        if (UhMediaExtractorParsers.discoverQuickJsBinaryPath(ctx).isNotBlank()) return
        if (!verifyNativeQuickJsJni()) {
            ensureWebViewReady(ctx)
        }
    }

    fun testQuickJsBinary(path: String): Boolean {
        if (path.isBlank()) return false
        val file = File(path)
        if (!file.isFile || !file.canExecute()) return false
        return runCatching {
            val isDeno = file.name.contains("deno", ignoreCase = true)
            val args = if (isDeno) {
                listOf(path, "eval", "console.log('uh_qjs_ok')")
            } else {
                listOf(path, "--eval", "console.log('uh_qjs_ok')")
            }
            val proc = ProcessBuilder(args)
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

        // Primary W^X-safe engine: native QuickJS-ng via JNI (no Binder size cap, runs off main thread).
        if (verifyNativeQuickJsJni()) {
            val nativeOut = runCatching { evalWithNativeQuickJs(script) }.getOrNull()
            if (nativeOut != null) return nativeOut
        }
        return evalWithWebViewFallback(ctx, script)
    }

    private fun verifyNativeQuickJsJni(): Boolean {
        nativeQuickJsAvailable?.let { return it }
        val ok = runCatching {
            runBlocking(Dispatchers.Default) {
                val qjs = QuickJs.create(Dispatchers.Default)
                try {
                    qjs.evaluate<Int>("1 + 1") == 2
                } finally {
                    runCatching { qjs.close() }
                }
            }
        }.getOrDefault(false)
        nativeQuickJsAvailable = ok
        return ok
    }

    private fun evalWithNativeQuickJs(script: String): String {
        synchronized(nativeEvalLock) {
            val result = runBlocking(Dispatchers.Default) {
                withTimeoutOrNull(EVAL_TIMEOUT_SEC * 1000L) {
                    val qjs = QuickJs.create(Dispatchers.Default)
                    val outLines = ArrayList<String>(8)
                    try {
                        qjs.define("console") {
                            function("log") { args: Array<Any?> ->
                                outLines.add(formatJsArgs(args))
                            }
                            function("info") { args: Array<Any?> ->
                                outLines.add(formatJsArgs(args))
                            }
                            function("warn") { args: Array<Any?> ->
                                outLines.add(formatJsArgs(args))
                            }
                            function("error") { args: Array<Any?> ->
                                outLines.add(formatJsArgs(args))
                            }
                        }
                        qjs.function("print") { args: Array<Any?> ->
                            outLines.add(formatJsArgs(args))
                        }
                        qjs.evaluate<Any?>(
                            """
                            if (typeof globalThis !== 'undefined') {
                              if (!globalThis.scriptArgs) globalThis.scriptArgs = [];
                              if (typeof globalThis.print === 'undefined') globalThis.print = function() { console.log.apply(console, arguments); };
                            }
                            """.trimIndent(),
                        )
                        val evalRet = qjs.evaluate<Any?>(script)
                        if (outLines.isNotEmpty()) {
                            outLines.joinToString("\n")
                        } else {
                            evalRet?.toString().orEmpty()
                        }
                    } finally {
                        runCatching { qjs.close() }
                    }
                }
            }
            return result ?: throw IllegalStateException("Native QuickJS-ng solver timed out")
        }
    }

    private fun formatJsArgs(args: Array<Any?>): String =
        args.joinToString(" ") { v ->
            when (v) {
                null -> "null"
                is Unit -> "undefined"
                else -> v.toString()
            }
        }

    // --- Section: HeadlessWebViewFallback ---

    private fun evalWithWebViewFallback(ctx: Context, script: String): String {
        synchronized(webViewEvalLock) {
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
