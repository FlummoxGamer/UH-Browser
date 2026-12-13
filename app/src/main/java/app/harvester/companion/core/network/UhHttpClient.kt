package app.harvester.companion.core.network

import android.os.SystemClock
import app.harvester.companion.capture.CaptureStudioEngine
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object UhHttpClient {
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private val captureInterceptor = Interceptor { chain ->
        val req = chain.request()
        if (!CaptureStudioEngine.isActive()) {
            return@Interceptor chain.proceed(req)
        }
        val startedMs = SystemClock.elapsedRealtime()
        val res = chain.proceed(req)
        val durationMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
        runCatching {
            val reqHdrs = linkedMapOf<String, String>()
            for (i in 0 until req.headers.size) {
                reqHdrs[req.headers.name(i)] = req.headers.value(i)
            }
            val resHdrs = linkedMapOf<String, String>()
            for (i in 0 until res.headers.size) {
                resHdrs[res.headers.name(i)] = res.headers.value(i)
            }
            val contentType = res.header("Content-Type").orEmpty()
            val alpn = res.protocol.toString()
            val tlsCipher = res.handshake?.cipherSuite?.javaName.orEmpty()
            val bodyPreview = if (contentType.contains("json", true) ||
                contentType.contains("text", true) ||
                contentType.contains("mpegurl", true) ||
                contentType.contains("xml", true)
            ) {
                runCatching { res.peekBody(32_768L).string() }.getOrDefault("")
            } else ""
            CaptureStudioEngine.onNativeOkHttpEvent(
                url = req.url.toString(),
                method = req.method,
                statusCode = res.code,
                contentType = contentType,
                durationMs = durationMs,
                reqHeaders = reqHdrs,
                resHeaders = resHdrs,
                bodyText = bodyPreview,
                alpnProtocol = if (tlsCipher.isNotBlank()) "$alpn/$tlsCipher" else alpn,
            )
        }
        res
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .addNetworkInterceptor(captureInterceptor)
            .build()
    }
}
