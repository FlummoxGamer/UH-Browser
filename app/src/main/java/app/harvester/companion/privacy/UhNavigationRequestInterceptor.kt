package app.harvester.companion.privacy

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Base64
import app.harvester.companion.ThemePrefs
import app.harvester.companion.UHApp
import app.harvester.companion.UHLog
import mozilla.components.browser.errorpages.ErrorType
import mozilla.components.browser.state.selector.selectedTab
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.request.RequestInterceptor
import java.net.URI

// --- Section: UhNavigationRequestInterceptor ---

/**
 * Intercepts failed main-frame navigations to commit a styled inline error page directly
 * on the failed URL (preventing bounce-back to Search Results or parent pages), and handles
 * safe action links (`Try Again`, `Switch to OS DNS`, `Load HTTP`, `Go Back`).
 */
internal class UhNavigationRequestInterceptor(
    private val context: Context,
) : RequestInterceptor {

    companion object {
        private const val ACTION_SCHEME = "uh-err"
        private const val ACTION_HOST = "action"
        private const val MAX_DISPLAY_URL_CHARS = 180
    }

    private val appCtx: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun interceptsAppInitiatedRequests(): Boolean = false

    override fun onLoadRequest(
        engineSession: EngineSession,
        uri: String,
        lastUri: String?,
        hasUserGesture: Boolean,
        isSameDomain: Boolean,
        isRedirect: Boolean,
        isDirectNavigation: Boolean,
        isSubframeRequest: Boolean,
    ): RequestInterceptor.InterceptionResponse? {
        if (isSubframeRequest) return null
        if (!uri.startsWith("$ACTION_SCHEME://", ignoreCase = true)) return null

        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return RequestInterceptor.InterceptionResponse.Deny
        if (!parsed.host.equals(ACTION_HOST, ignoreCase = true)) {
            return RequestInterceptor.InterceptionResponse.Deny
        }

        val op = parsed.getQueryParameter("op").orEmpty().lowercase()
        val rawTarget = parsed.getQueryParameter("url").orEmpty().trim()
        val safeTarget = sanitizeHttpUrl(rawTarget)

        mainHandler.post {
            when (op) {
                "retry" -> {
                    if (safeTarget != null) {
                        engineSession.loadUrl(
                            url = safeTarget,
                            flags = EngineSession.LoadUrlFlags.select(EngineSession.LoadUrlFlags.LOAD_FLAGS_REPLACE_HISTORY),
                        )
                    } else {
                        engineSession.reload()
                    }
                }

                "osdns" -> {
                    UhDohConfig.switchToVerifiedProvider(appCtx, DohProvider.OFF) {
                        if (safeTarget != null) {
                            engineSession.loadUrl(
                                url = safeTarget,
                                flags = EngineSession.LoadUrlFlags.select(EngineSession.LoadUrlFlags.LOAD_FLAGS_REPLACE_HISTORY),
                            )
                        } else {
                            engineSession.reload()
                        }
                    }
                }

                "http" -> {
                    val httpUrl = safeTarget?.let { toHttpFallbackUrl(it) }
                    if (httpUrl != null) {
                        UhPrivacyController.allowHttpFallbackForSite(appCtx, httpUrl)
                        engineSession.loadUrl(
                            url = httpUrl,
                            flags = EngineSession.LoadUrlFlags.select(EngineSession.LoadUrlFlags.LOAD_FLAGS_REPLACE_HISTORY),
                        )
                    }
                }

                "back" -> {
                    val components = (appCtx as? UHApp)?.components
                    val selectedTab = components?.store?.state?.selectedTab
                    val canGoBack = selectedTab?.content?.canGoBack ?: true
                    if (canGoBack) {
                        engineSession.goBack()
                    } else {
                        components.useCases.sessionUseCases.loadUrl.invoke("about:blank")
                    }
                }
            }
        }
        return RequestInterceptor.InterceptionResponse.Deny
    }

    override fun onErrorRequest(
        session: EngineSession,
        errorType: ErrorType,
        uri: String?,
    ): RequestInterceptor.ErrorResponse? {
        val rawUrl = uri?.trim().orEmpty()
        val safeTarget = sanitizeHttpUrl(rawUrl) ?: return null
        val host = extractHost(safeTarget).ifBlank { safeTarget.take(64) }

        UHLog.w("nav_diag", "Committing inline error page type=${errorType.name} url=$safeTarget")
        val html = buildStyledErrorHtml(
            errorType = errorType,
            targetUrl = safeTarget,
            host = host,
            isDark = ThemePrefs.isDark(appCtx),
            isAmoled = ThemePrefs.isAmoled(appCtx),
        )
        val encoded = Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return RequestInterceptor.ErrorResponse("data:text/html;charset=utf-8;base64,$encoded")
    }

    // --- Section: Error Page Copy & Styling ---

    private data class ErrorPresentation(
        val codeTag: String,
        val title: String,
        val body: String,
        val showOsDnsButton: Boolean,
        val showHttpButton: Boolean,
    )

    private fun describeError(errorType: ErrorType, host: String, targetUrl: String): ErrorPresentation {
        val dohActive = UhDohConfig.resolve(appCtx).provider != DohProvider.OFF
        val isHttps = targetUrl.startsWith("https://", ignoreCase = true)
        return when (errorType) {
            ErrorType.ERROR_UNKNOWN_HOST -> ErrorPresentation(
                codeTag = "DNS_PROBE_FINISHED_NXDOMAIN",
                title = "We couldn't find $host",
                body = "The domain name could not be resolved right now. The site may be down, mistyped, or unreachable on the active DNS resolver.",
                showOsDnsButton = dohActive,
                showHttpButton = false,
            )

            ErrorType.ERROR_NO_INTERNET,
            ErrorType.ERROR_OFFLINE -> ErrorPresentation(
                codeTag = "ERR_INTERNET_DISCONNECTED",
                title = "No internet connection",
                body = "Check your Wi-Fi or mobile data connection, then reload this page.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_NET_TIMEOUT -> ErrorPresentation(
                codeTag = "ERR_CONNECTION_TIMED_OUT",
                title = "$host took too long to respond",
                body = "The server didn't reply in time. It may be overloaded, temporarily offline, or blocked on this network.",
                showOsDnsButton = dohActive,
                showHttpButton = isHttps,
            )

            ErrorType.ERROR_CONNECTION_REFUSED,
            ErrorType.ERROR_NET_RESET,
            ErrorType.ERROR_NET_INTERRUPT,
            ErrorType.ERROR_PORT_BLOCKED,
            ErrorType.ERROR_LOCAL_NETWORK_ACCESS_DENIED -> ErrorPresentation(
                codeTag = "ERR_CONNECTION_FAILED",
                title = "Unable to connect to $host",
                body = "The remote server closed or refused the connection unexpectedly.",
                showOsDnsButton = dohActive,
                showHttpButton = isHttps,
            )

            ErrorType.ERROR_HTTPS_ONLY -> ErrorPresentation(
                codeTag = "ERR_HTTPS_ONLY_REQUIRED",
                title = "Secure HTTPS connection unavailable",
                body = "$host did not respond over an encrypted HTTPS connection. You can retry or continue with standard HTTP for this site.",
                showOsDnsButton = false,
                showHttpButton = isHttps,
            )

            ErrorType.ERROR_SECURITY_SSL,
            ErrorType.ERROR_SECURITY_BAD_CERT,
            ErrorType.ERROR_BAD_HSTS_CERT -> ErrorPresentation(
                codeTag = "ERR_CERT_AUTHORITY_INVALID",
                title = "Your connection to $host is not private",
                body = "The site's security certificate could not be verified. Attackers or network proxies may be intercepting this request.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_REDIRECT_LOOP -> ErrorPresentation(
                codeTag = "ERR_TOO_MANY_REDIRECTS",
                title = "$host redirected you too many times",
                body = "This page is stuck in a redirect loop. Clearing site data or retrying may resolve it.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_SAFEBROWSING_MALWARE_URI,
            ErrorType.ERROR_SAFEBROWSING_PHISHING_URI,
            ErrorType.ERROR_SAFEBROWSING_UNWANTED_URI,
            ErrorType.ERROR_SAFEBROWSING_HARMFUL_URI -> ErrorPresentation(
                codeTag = "ERR_SAFE_BROWSING_BLOCKED",
                title = "Blocked dangerous site",
                body = "$host has been flagged for phishing, malware, or deceptive software. Navigation was stopped to protect your device.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_UNKNOWN_PROXY_HOST,
            ErrorType.ERROR_PROXY_CONNECTION_REFUSED -> ErrorPresentation(
                codeTag = "ERR_PROXY_CONNECTION_FAILED",
                title = "Proxy connection failed",
                body = "Unable to reach the configured proxy or encrypted resolver while loading $host.",
                showOsDnsButton = dohActive,
                showHttpButton = false,
            )

            else -> ErrorPresentation(
                codeTag = errorType.name,
                title = "This site can't be reached",
                body = "An unexpected network error prevented $host from loading.",
                showOsDnsButton = dohActive,
                showHttpButton = isHttps,
            )
        }
    }

    private fun buildStyledErrorHtml(
        errorType: ErrorType,
        targetUrl: String,
        host: String,
        isDark: Boolean,
        isAmoled: Boolean,
    ): String {
        val info = describeError(errorType, host, targetUrl)
        val bg = when {
            isAmoled -> "#000000"
            isDark -> "#121316"
            else -> "#F7F8FA"
        }
        val card = when {
            isAmoled -> "#0C0D10"
            isDark -> "#1C1E24"
            else -> "#FFFFFF"
        }
        val border = when {
            isAmoled -> "#24262E"
            isDark -> "#2B2F3A"
            else -> "#E2E5EC"
        }
        val fg = if (isDark || isAmoled) "#F2F4F8" else "#16181D"
        val muted = if (isDark || isAmoled) "#9AA1B2" else "#5B6270"
        val primaryBg = if (isDark || isAmoled) "#F2F4F8" else "#16181D"
        val primaryFg = if (isDark || isAmoled) "#111215" else "#FFFFFF"
        val secBg = if (isDark || isAmoled) "#252933" else "#ECEEF3"

        val safeTitle = TextUtils.htmlEncode(info.title)
        val safeBody = TextUtils.htmlEncode(info.body)
        val safeTag = TextUtils.htmlEncode(info.codeTag)
        val displayUrl = if (targetUrl.length > MAX_DISPLAY_URL_CHARS) {
            targetUrl.take(MAX_DISPLAY_URL_CHARS) + "..."
        } else {
            targetUrl
        }
        val safeUrlText = TextUtils.htmlEncode(displayUrl)
        val encTarget = Uri.encode(targetUrl)

        val retryHref = "$ACTION_SCHEME://$ACTION_HOST?op=retry&url=$encTarget"
        val osDnsHref = "$ACTION_SCHEME://$ACTION_HOST?op=osdns&url=$encTarget"
        val httpHref = "$ACTION_SCHEME://$ACTION_HOST?op=http&url=$encTarget"
        val backHref = "$ACTION_SCHEME://$ACTION_HOST?op=back"

        val extraButtons = buildString {
            if (info.showOsDnsButton) {
                append("""<a class="btn btn-sec" href="$osDnsHref">Switch to OS DNS</a>""")
            }
            if (info.showHttpButton) {
                append("""<a class="btn btn-sec" href="$httpHref">Continue to HTTP</a>""")
            }
            append("""<a class="btn btn-ghost" href="$backHref">Go Back</a>""")
        }

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
              <title>$safeTitle</title>
              <style>
                :root { color-scheme: ${if (isDark || isAmoled) "dark" else "light"}; }
                * { box-sizing: border-box; }
                html, body {
                  margin: 0;
                  padding: 0;
                  min-height: 100%;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  -webkit-font-smoothing: antialiased;
                }
                .wrap {
                  min-height: 100dvh;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  padding: 24px 18px;
                }
                .card {
                  width: 100%;
                  max-width: 440px;
                  background: $card;
                  border: 1px solid $border;
                  border-radius: 20px;
                  padding: 26px 22px;
                }
                .badge {
                  display: inline-flex;
                  align-items: center;
                  gap: 8px;
                  font-size: 11px;
                  font-weight: 700;
                  letter-spacing: 0.04em;
                  color: $muted;
                  background: $secBg;
                  border-radius: 999px;
                  padding: 6px 11px;
                  margin-bottom: 16px;
                  word-break: break-word;
                }
                h1 {
                  margin: 0 0 10px 0;
                  font-size: 21px;
                  line-height: 1.28;
                  font-weight: 700;
                  word-break: break-word;
                }
                p {
                  margin: 0 0 14px 0;
                  font-size: 14px;
                  line-height: 1.55;
                  color: $muted;
                }
                .url-box {
                  background: $secBg;
                  border-radius: 10px;
                  padding: 9px 12px;
                  font-size: 12px;
                  line-height: 1.4;
                  color: $muted;
                  word-break: break-all;
                  margin-bottom: 20px;
                }
                .actions {
                  display: flex;
                  flex-wrap: wrap;
                  gap: 10px;
                }
                .btn {
                  display: inline-flex;
                  align-items: center;
                  justify-content: center;
                  min-height: 44px;
                  padding: 0 18px;
                  border-radius: 12px;
                  font-size: 14px;
                  font-weight: 600;
                  text-decoration: none;
                  -webkit-tap-highlight-color: transparent;
                }
                .btn-primary {
                  background: $primaryBg;
                  color: $primaryFg;
                  flex: 1 1 140px;
                }
                .btn-sec {
                  background: $secBg;
                  color: $fg;
                  flex: 1 1 140px;
                }
                .btn-ghost {
                  background: transparent;
                  border: 1px solid $border;
                  color: $muted;
                }
              </style>
            </head>
            <body>
              <main class="wrap">
                <section class="card" role="alert">
                  <div class="badge">$safeTag</div>
                  <h1>$safeTitle</h1>
                  <p>$safeBody</p>
                  <div class="url-box">$safeUrlText</div>
                  <div class="actions">
                    <a class="btn btn-primary" href="$retryHref">Try Again</a>
                    $extraButtons
                  </div>
                </section>
              </main>
            </body>
            </html>
        """.trimIndent()
    }

    private fun sanitizeHttpUrl(rawUrl: String): String? {
        if (rawUrl.isBlank()) return null
        val lower = rawUrl.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        return try {
            val parsed = URI(rawUrl)
            val scheme = parsed.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (parsed.host.isNullOrBlank()) return null
            rawUrl
        } catch (_: Exception) {
            null
        }
    }

    private fun toHttpFallbackUrl(httpsUrl: String): String? {
        return if (httpsUrl.startsWith("https://", ignoreCase = true)) {
            "http://" + httpsUrl.substring(8)
        } else {
            null
        }
    }

    private fun extractHost(url: String): String {
        return runCatching {
            URI(url).host?.lowercase()?.removePrefix("www.").orEmpty()
        }.getOrDefault("")
    }
}
