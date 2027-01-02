package app.harvester.companion.core.downloads

import android.content.Context
import android.os.Looper
import app.harvester.companion.UHLog
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

// --- Section: NativeQuickJsRuntimeBridge ---

/**
 * Provides in-process native QuickJS execution for [UhMediaExtractorAlpha] without spawning
 * external binaries on W^X-restricted storage or creating heavy WebView instances on the main thread.
 * 1. [testQuickJsBinary] verifies optional packaged `libqjs.so` executable binaries if present.
 * 2. [evalJs] runs challenge/extractor scripts in-process via native `quickjs-kt` C bindings.
 */
internal object UhAndroidJsRuntimeBridge {

    private const val EVAL_TIMEOUT_MS = 12_000L

    @Volatile
    private var appContext: Context? = null

    private val prewarmStarted = AtomicBoolean(false)
    private val warmReady = AtomicBoolean(false)
    private val prewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val evalLock = Any()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun isReady(): Boolean = warmReady.get()

    fun prewarmAsync(context: Context) {
        init(context)
        if (!prewarmStarted.compareAndSet(false, true)) return
        val ctx = appContext ?: return
        if (UhMediaExtractorParsers.discoverQuickJsBinaryPath(ctx).isNotBlank()) {
            warmReady.set(true)
            return
        }
        prewarmScope.launch {
            runCatching {
                val probe = evalJs("console.log('uh_qjs_warm');")
                if (probe.contains("uh_qjs_warm")) {
                    warmReady.set(true)
                }
            }.onFailure { t ->
                UHLog.w("media_dl", "Native QuickJS prewarm note: ${t.message}")
            }
        }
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
        val ctx = appContext
        if (ctx == null) {
            throw IllegalStateException("QuickJS runtime not initialized")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("QuickJS solver cannot run on main thread")
        }
        if (script.isBlank()) return ""

        synchronized(evalLock) {
            return runBlocking(Dispatchers.Default) {
                withTimeout(EVAL_TIMEOUT_MS) {
                    val outLines = ArrayList<String>(8)
                    var scriptError: String? = null
                    val quotedScript = JSONObject.quote(script)

                    quickJs(Dispatchers.Default) {
                        function<String, Unit>("__uhEmit") { line ->
                            outLines.add(line)
                        }
                        function<String, Unit>("__uhFail") { err ->
                            scriptError = err
                        }

                        val harness = """
                            (function() {
                              var __uh_fmt = function(args) {
                                var parts = [];
                                for (var i = 0; i < args.length; i++) {
                                  var v = args[i];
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
                              var __uh_log = function() { __uhEmit(__uh_fmt(arguments)); };
                              globalThis.console = {
                                log: __uh_log,
                                info: __uh_log,
                                warn: __uh_log,
                                debug: __uh_log,
                                error: __uh_log
                              };
                              globalThis.print = __uh_log;
                              if (!globalThis.scriptArgs) globalThis.scriptArgs = [];
                              try {
                                (0, eval)($quotedScript);
                              } catch (e) {
                                var msg = (e && e.stack) ? String(e.stack) : String(e);
                                __uhFail(msg);
                              }
                            })();
                        """.trimIndent()

                        evaluate<Any?>(harness)
                    }

                    scriptError?.let { err ->
                        throw IllegalStateException("QuickJS solver error: ${err.take(200)}")
                    }
                    warmReady.set(true)
                    outLines.joinToString("\n")
                }
            }
        }
    }
}
