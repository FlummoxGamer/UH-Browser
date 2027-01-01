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
        val recommendation: String,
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
                body = "The domain name could not be resolved. The site may be down, mistyped, or unreachable on the current DNS resolver.",
                recommendation = "Check the spelling of the web address or switch to system OS DNS if your encrypted resolver cannot find this host.",
                showOsDnsButton = dohActive,
                showHttpButton = false,
            )

            ErrorType.ERROR_NO_INTERNET,
            ErrorType.ERROR_OFFLINE -> ErrorPresentation(
                codeTag = "ERR_INTERNET_DISCONNECTED",
                title = "No internet connection",
                body = "Your device is not connected to the internet right now.",
                recommendation = "Check your Wi-Fi or mobile data settings and ensure airplane mode is turned off, then reload.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_NET_TIMEOUT -> ErrorPresentation(
                codeTag = "ERR_CONNECTION_TIMED_OUT",
                title = "$host took too long to respond",
                body = "The server didn't reply in time. It may be experiencing high traffic, undergoing maintenance, or blocked on this network.",
                recommendation = "Wait a moment and try again, or continue over standard HTTP if available.",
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
                body = "The remote server actively refused or abruptly closed the connection.",
                recommendation = "Check your network firewall or proxy settings, or reload the page.",
                showOsDnsButton = dohActive,
                showHttpButton = isHttps,
            )

            ErrorType.ERROR_HTTPS_ONLY -> ErrorPresentation(
                codeTag = "ERR_HTTPS_ONLY_REQUIRED",
                title = "Secure HTTPS connection unavailable",
                body = "$host does not support an encrypted HTTPS connection.",
                recommendation = "You can retry over encrypted HTTPS or proceed with standard HTTP for this site.",
                showOsDnsButton = false,
                showHttpButton = isHttps,
            )

            ErrorType.ERROR_SECURITY_SSL,
            ErrorType.ERROR_SECURITY_BAD_CERT,
            ErrorType.ERROR_BAD_HSTS_CERT -> ErrorPresentation(
                codeTag = "ERR_CERT_AUTHORITY_INVALID",
                title = "Your connection to $host is not private",
                body = "The site's security certificate could not be verified. A network intermediary or misconfigured server may be intercepting data.",
                recommendation = "Do not enter sensitive information or passwords on this site until its certificate is validated.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_REDIRECT_LOOP -> ErrorPresentation(
                codeTag = "ERR_TOO_MANY_REDIRECTS",
                title = "$host redirected you too many times",
                body = "This page is trapped in a redirect loop and could not complete loading.",
                recommendation = "Clearing site cookies or cache for this domain often resolves redirect loops.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_SAFEBROWSING_MALWARE_URI,
            ErrorType.ERROR_SAFEBROWSING_PHISHING_URI,
            ErrorType.ERROR_SAFEBROWSING_UNWANTED_URI,
            ErrorType.ERROR_SAFEBROWSING_HARMFUL_URI -> ErrorPresentation(
                codeTag = "ERR_SAFE_BROWSING_BLOCKED",
                title = "Blocked dangerous site",
                body = "$host is identified as harmful, deceptive, or infected with malware.",
                recommendation = "Navigation was stopped to protect your personal data and device security.",
                showOsDnsButton = false,
                showHttpButton = false,
            )

            ErrorType.ERROR_UNKNOWN_PROXY_HOST,
            ErrorType.ERROR_PROXY_CONNECTION_REFUSED -> ErrorPresentation(
                codeTag = "ERR_PROXY_CONNECTION_FAILED",
                title = "Proxy connection failed",
                body = "Unable to establish contact with the configured proxy server or encrypted DNS resolver.",
                recommendation = "Verify your proxy or resolver settings, or switch to your default system DNS.",
                showOsDnsButton = dohActive,
                showHttpButton = false,
            )

            else -> ErrorPresentation(
                codeTag = errorType.name,
                title = "This site can't be reached",
                body = "An unexpected network error occurred while loading $host.",
                recommendation = "Try reloading the page, or check your internet connection.",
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
        val dohConfig = UhDohConfig.resolve(appCtx)
        val dohActive = dohConfig.provider != DohProvider.OFF
        val isHttps = targetUrl.startsWith("https://", ignoreCase = true)

        val bg = when {
            isAmoled -> "#000000"
            isDark -> "#111215"
            else -> "#F8F9FA"
        }
        val card = when {
            isAmoled -> "#0B0C0E"
            isDark -> "#1A1D24"
            else -> "#FFFFFF"
        }
        val border = when {
            isAmoled -> "#22252E"
            isDark -> "#2A2E3B"
            else -> "#E2E8F0"
        }
        val fg = if (isDark || isAmoled) "#F8FAFC" else "#0F172A"
        val muted = if (isDark || isAmoled) "#94A3B8" else "#64748B"
        val primaryBg = if (isDark || isAmoled) "#3B82F6" else "#2563EB"
        val primaryFg = "#FFFFFF"
        val secBg = if (isDark || isAmoled) "#242834" else "#EDF2F7"
        val secFg = if (isDark || isAmoled) "#E2E8F0" else "#1E293B"
        val warningAccent = if (isDark || isAmoled) "#F59E0B" else "#D97706"
        val boxBg = if (isDark || isAmoled) "#14171E" else "#F1F5F9"

        val safeTitle = TextUtils.htmlEncode(info.title)
        val safeBody = TextUtils.htmlEncode(info.body)
        val safeRec = TextUtils.htmlEncode(info.recommendation)
        val safeTag = TextUtils.htmlEncode(info.codeTag)
        val safeErrorType = TextUtils.htmlEncode(errorType.name)
        val safeHost = TextUtils.htmlEncode(host)
        val displayUrl = if (targetUrl.length > MAX_DISPLAY_URL_CHARS) {
            targetUrl.take(MAX_DISPLAY_URL_CHARS) + "..."
        } else {
            targetUrl
        }
        val safeUrlText = TextUtils.htmlEncode(displayUrl)
        val safeProtocol = if (isHttps) "HTTPS (Encrypted)" else "HTTP (Cleartext)"
        val safeDnsMode = if (dohActive) "Encrypted DNS (${dohConfig.provider.name})" else "System OS DNS"
        val nowIso = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val safeTimestamp = TextUtils.htmlEncode(nowIso)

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
                * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
                html, body {
                  margin: 0;
                  padding: 0;
                  min-height: 100%;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
                  -webkit-font-smoothing: antialiased;
                }
                .wrap {
                  min-height: 100dvh;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  padding: 24px 16px;
                }
                .card {
                  width: 100%;
                  max-width: 480px;
                  background: $card;
                  border: 1px solid $border;
                  border-radius: 24px;
                  padding: 28px 24px;
                  box-shadow: ${if (isDark || isAmoled) "none" else "0 10px 25px -5px rgba(0,0,0,0.06), 0 8px 10px -6px rgba(0,0,0,0.04)"};
                }
                .header-row {
                  display: flex;
                  align-items: center;
                  gap: 12px;
                  margin-bottom: 18px;
                }
                .icon-badge {
                  width: 40px;
                  height: 40px;
                  border-radius: 12px;
                  background: $secBg;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  flex-shrink: 0;
                  color: $warningAccent;
                }
                .icon-badge svg {
                  width: 22px;
                  height: 22px;
                  fill: currentColor;
                }
                .badge {
                  display: inline-flex;
                  align-items: center;
                  font-size: 11px;
                  font-weight: 700;
                  letter-spacing: 0.05em;
                  color: $muted;
                  background: $secBg;
                  border-radius: 999px;
                  padding: 5px 12px;
                  word-break: break-all;
                }
                h1 {
                  margin: 0 0 10px 0;
                  font-size: 22px;
                  line-height: 1.3;
                  font-weight: 700;
                  word-break: break-word;
                }
                p.body-text {
                  margin: 0 0 12px 0;
                  font-size: 14px;
                  line-height: 1.55;
                  color: $muted;
                }
                .rec-box {
                  background: $boxBg;
                  border-left: 3px solid $warningAccent;
                  border-radius: 0 8px 8px 0;
                  padding: 10px 14px;
                  font-size: 13px;
                  line-height: 1.45;
                  color: $fg;
                  margin-bottom: 16px;
                }
                .url-box {
                  background: $secBg;
                  border-radius: 10px;
                  padding: 8px 12px;
                  font-size: 12px;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
                  line-height: 1.4;
                  color: $muted;
                  word-break: break-all;
                  margin-bottom: 22px;
                }
                .actions {
                  display: flex;
                  flex-wrap: wrap;
                  gap: 10px;
                  margin-bottom: 20px;
                }
                .btn {
                  display: inline-flex;
                  align-items: center;
                  justify-content: center;
                  min-height: 48px;
                  padding: 0 18px;
                  border-radius: 14px;
                  font-size: 14px;
                  font-weight: 600;
                  text-decoration: none;
                  cursor: pointer;
                  transition: opacity 0.15s ease;
                }
                .btn:active {
                  opacity: 0.85;
                }
                .btn-primary {
                  background: $primaryBg;
                  color: $primaryFg;
                  flex: 1 1 130px;
                }
                .btn-sec {
                  background: $secBg;
                  color: $secFg;
                  flex: 1 1 130px;
                }
                .btn-ghost {
                  background: transparent;
                  border: 1px solid $border;
                  color: $muted;
                  flex: 0 0 auto;
                }
                .diag-details {
                  border-top: 1px solid $border;
                  padding-top: 14px;
                  margin-top: 10px;
                }
                .diag-summary {
                  font-size: 13px;
                  font-weight: 600;
                  color: $muted;
                  cursor: pointer;
                  display: flex;
                  align-items: center;
                  justify-content: space-between;
                  user-select: none;
                  outline: none;
                  list-style: none;
                }
                .diag-summary::-webkit-details-marker {
                  display: none;
                }
                .diag-chevron {
                  font-size: 10px;
                  transition: transform 0.2s ease;
                }
                .diag-details[open] .diag-chevron {
                  transform: rotate(180deg);
                }
                .diag-content {
                  margin-top: 12px;
                  background: $boxBg;
                  border-radius: 12px;
                  padding: 10px 14px;
                  font-size: 12px;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
                }
                .diag-row {
                  display: flex;
                  flex-direction: column;
                  padding: 6px 0;
                  border-bottom: 1px dashed $border;
                }
                .diag-row:last-child {
                  border-bottom: none;
                }
                .diag-label {
                  font-size: 11px;
                  font-weight: 600;
                  color: $muted;
                  text-transform: uppercase;
                  letter-spacing: 0.04em;
                  margin-bottom: 2px;
                }
                .diag-val {
                  color: $fg;
                  word-break: break-all;
                }
              </style>
            </head>
            <body>
              <main class="wrap">
                <section class="card" role="alert">
                  <div class="header-row">
                    <div class="icon-badge">
                      <svg viewBox="0 0 24 24"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z"/></svg>
                    </div>
                    <div class="badge">$safeTag</div>
                  </div>
                  <h1>$safeTitle</h1>
                  <p class="body-text">$safeBody</p>
                  <div class="rec-box">$safeRec</div>
                  <div class="url-box">$safeUrlText</div>
                  <div class="actions">
                    <a class="btn btn-primary" href="$retryHref">Try Again</a>
                    $extraButtons
                  </div>
                  <details class="diag-details">
                    <summary class="diag-summary">
                      <span>Technical Details</span>
                      <span class="diag-chevron">▼</span>
                    </summary>
                    <div class="diag-content">
                      <div class="diag-row"><span class="diag-label">Error Code</span><span class="diag-val">$safeTag</span></div>
                      <div class="diag-row"><span class="diag-label">Error Type</span><span class="diag-val">$safeErrorType</span></div>
                      <div class="diag-row"><span class="diag-label">Target Host</span><span class="diag-val">$safeHost</span></div>
                      <div class="diag-row"><span class="diag-label">Full Target URL</span><span class="diag-val">$safeUrlText</span></div>
                      <div class="diag-row"><span class="diag-label">Protocol Security</span><span class="diag-val">$safeProtocol</span></div>
                      <div class="diag-row"><span class="diag-label">DNS Mode</span><span class="diag-val">$safeDnsMode</span></div>
                      <div class="diag-row"><span class="diag-label">Incident Timestamp</span><span class="diag-val">$safeTimestamp</span></div>
                    </div>
                  </details>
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
