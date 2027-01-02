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
 * safe recovery actions (`Reload`, `Use System DNS`, `Try Secure DNS`, `Continue to HTTP Site`, `Go Back`).
 */
internal class UhNavigationRequestInterceptor(
    private val context: Context,
) : RequestInterceptor {

    companion object {
        private const val ACTION_SCHEME = "uh-err"
        private const val ACTION_HOST = "action"
        private const val MAX_DISPLAY_URL_CHARS = 200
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

        val reloadTarget: () -> Unit = {
            if (safeTarget != null) {
                engineSession.loadUrl(
                    url = safeTarget,
                    flags = EngineSession.LoadUrlFlags.select(EngineSession.LoadUrlFlags.LOAD_FLAGS_REPLACE_HISTORY),
                )
            } else {
                engineSession.reload()
            }
        }

        mainHandler.post {
            when (op) {
                "retry" -> reloadTarget()

                "osdns" -> {
                    val switched = UhDohConfig.switchToVerifiedProvider(appCtx, DohProvider.OFF) {
                        reloadTarget()
                    }
                    if (!switched) reloadTarget()
                }

                "doh" -> {
                    val switched = UhDohConfig.switchToVerifiedProvider(
                        appCtx,
                        DohProvider.CLOUDFLARE,
                        preferIpEndpoint = true,
                    ) {
                        reloadTarget()
                    }
                    if (!switched) reloadTarget()
                }

                "http" -> {
                    val httpUrl = safeTarget?.let { toHttpFallbackUrl(it) }
                    if (httpUrl != null) {
                        val isPrivateSession = (appCtx as? UHApp)?.components?.store?.state?.let { st ->
                            st.tabs.firstOrNull { it.engineState.engineSession === engineSession }?.content?.private
                                ?: st.selectedTab?.content?.private
                        } ?: false
                        UhPrivacyController.allowHttpFallbackForSite(appCtx, httpUrl, isPrivate = isPrivateSession)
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

    // --- Section: Error Page Classification & Recovery Logic ---

    private enum class ErrorSeverity {
        OFFLINE,
        NETWORK,
        SECURITY,
        DANGER,
    }

    private data class ErrorPresentation(
        val codeTag: String,
        val headline: String,
        val summaryBeforeHost: String,
        val summaryAfterHost: String,
        val suggestions: List<String>,
        val severity: ErrorSeverity,
        val showOsDnsButton: Boolean,
        val showEnableDohButton: Boolean,
        val showHttpButton: Boolean,
        val autoReloadOnOnline: Boolean,
    )

    private fun describeError(errorType: ErrorType, host: String, targetUrl: String): ErrorPresentation {
        val resolvedDoh = UhDohConfig.resolve(appCtx)
        val dohActive = resolvedDoh.provider != DohProvider.OFF
        val vpnActive = VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)
        val isHttps = targetUrl.startsWith("https://", ignoreCase = true)

        return when (errorType) {
            ErrorType.ERROR_UNKNOWN_HOST -> ErrorPresentation(
                codeTag = "DNS_PROBE_FINISHED_NXDOMAIN",
                headline = "This site can't be reached",
                summaryBeforeHost = "Check if there is a typo in ",
                summaryAfterHost = ".",
                suggestions = listOf(
                    "Check the web address for typos",
                    if (dohActive) "Try switching back to your device's system DNS" else "Try enabling Secure DNS if your network blocks this domain",
                    "Check your Wi-Fi, mobile data, or VPN connection",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = dohActive && !vpnActive,
                showEnableDohButton = !dohActive && !vpnActive,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_NO_INTERNET,
            ErrorType.ERROR_OFFLINE -> ErrorPresentation(
                codeTag = "ERR_INTERNET_DISCONNECTED",
                headline = "No internet",
                summaryBeforeHost = "There is no internet connection to reach ",
                summaryAfterHost = ".",
                suggestions = listOf(
                    "Checking the network cables, modem, and router",
                    "Reconnecting to Wi-Fi or enabling mobile data",
                    "Turning off Airplane mode if enabled",
                ),
                severity = ErrorSeverity.OFFLINE,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = true,
            )

            ErrorType.ERROR_NET_TIMEOUT -> ErrorPresentation(
                codeTag = "ERR_CONNECTION_TIMED_OUT",
                headline = "This site can't be reached",
                summaryBeforeHost = "",
                summaryAfterHost = " took too long to respond.",
                suggestions = listOf(
                    "Checking the connection",
                    if (dohActive) "Switching DNS resolver or checking your firewall" else "Checking your proxy and firewall settings",
                    "Reloading this page in a few moments",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = dohActive && !vpnActive,
                showEnableDohButton = !dohActive && !vpnActive,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_PORT_BLOCKED -> ErrorPresentation(
                codeTag = "ERR_UNSAFE_PORT",
                headline = "This port is blocked for safety",
                summaryBeforeHost = "The port used by ",
                summaryAfterHost = " is restricted because it is commonly targeted by network attacks.",
                suggestions = listOf(
                    "Use the standard web address without a custom port number",
                    "Return to the previous safe page",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_CONNECTION_REFUSED,
            ErrorType.ERROR_NET_RESET,
            ErrorType.ERROR_NET_INTERRUPT,
            ErrorType.ERROR_LOCAL_NETWORK_ACCESS_DENIED,
            ErrorType.ERROR_UNKNOWN_SOCKET_TYPE -> ErrorPresentation(
                codeTag = when (errorType) {
                    ErrorType.ERROR_CONNECTION_REFUSED -> "ERR_CONNECTION_REFUSED"
                    ErrorType.ERROR_NET_RESET -> "ERR_CONNECTION_RESET"
                    ErrorType.ERROR_LOCAL_NETWORK_ACCESS_DENIED -> "ERR_ADDRESS_UNREACHABLE"
                    else -> "ERR_CONNECTION_FAILED"
                },
                headline = "This site can't be reached",
                summaryBeforeHost = "",
                summaryAfterHost = " unexpectedly closed or refused the connection.",
                suggestions = listOf(
                    "Reloading the page",
                    if (dohActive) "Using System DNS or checking your VPN" else "Trying Secure DNS or checking your network",
                    "Making sure local network permissions aren't blocking this address",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = dohActive && !vpnActive,
                showEnableDohButton = !dohActive && !vpnActive,
                showHttpButton = isHttps,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_HTTPS_ONLY -> ErrorPresentation(
                codeTag = "ERR_HTTPS_ONLY_MODE",
                headline = "This site does not support HTTPS",
                summaryBeforeHost = "An encrypted connection to ",
                summaryAfterHost = " is not available right now.",
                suggestions = listOf(
                    "Wait and reload if the site is updating its security certificate",
                    "Continue to the unencrypted HTTP version only if you trust this site",
                ),
                severity = ErrorSeverity.SECURITY,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = isHttps,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_SECURITY_SSL,
            ErrorType.ERROR_SECURITY_BAD_CERT,
            ErrorType.ERROR_BAD_HSTS_CERT -> ErrorPresentation(
                codeTag = if (errorType == ErrorType.ERROR_BAD_HSTS_CERT) {
                    "ERR_SSL_PINNED_KEY_NOT_IN_CERT_CHAIN"
                } else {
                    "ERR_CERT_AUTHORITY_INVALID"
                },
                headline = "Your connection is not private",
                summaryBeforeHost = "Attackers might be trying to steal your information from ",
                summaryAfterHost = " (for example, passwords, messages, or credit cards).",
                suggestions = listOf(
                    "Confirm your device's date and time are accurate",
                    "Disconnect from captive portals or untrusted public Wi-Fi proxies",
                    "Return to the previous safe page",
                ),
                severity = ErrorSeverity.DANGER,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_REDIRECT_LOOP -> ErrorPresentation(
                codeTag = "ERR_TOO_MANY_REDIRECTS",
                headline = "This page isn't working",
                summaryBeforeHost = "",
                summaryAfterHost = " redirected you too many times.",
                suggestions = listOf(
                    "Clearing site cookies for this domain",
                    "Reloading the page after signing in again",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_SAFEBROWSING_MALWARE_URI,
            ErrorType.ERROR_SAFEBROWSING_PHISHING_URI,
            ErrorType.ERROR_SAFEBROWSING_UNWANTED_URI,
            ErrorType.ERROR_SAFEBROWSING_HARMFUL_URI -> ErrorPresentation(
                codeTag = "ERR_SAFE_BROWSING_BLOCKED",
                headline = "Dangerous site ahead",
                summaryBeforeHost = "Attackers on ",
                summaryAfterHost = " might trick you into installing harmful software or revealing personal details.",
                suggestions = listOf(
                    "Go back to safety immediately",
                    "Do not enter passwords, recovery codes, or payment details on this link",
                ),
                severity = ErrorSeverity.DANGER,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_UNKNOWN_PROXY_HOST,
            ErrorType.ERROR_PROXY_CONNECTION_REFUSED -> ErrorPresentation(
                codeTag = "ERR_PROXY_CONNECTION_FAILED",
                headline = "There is something wrong with the proxy server",
                summaryBeforeHost = "The proxy or DNS gateway failed to reach ",
                summaryAfterHost = ".",
                suggestions = listOf(
                    "Checking your proxy or VPN configuration",
                    "Switching back to your device's system DNS",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = dohActive && !vpnActive,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_INVALID_CONTENT_ENCODING,
            ErrorType.ERROR_CORRUPTED_CONTENT -> ErrorPresentation(
                codeTag = "ERR_CONTENT_DECODING_FAILED",
                headline = "This page isn't working",
                summaryBeforeHost = "",
                summaryAfterHost = " sent a response that could not be decoded.",
                suggestions = listOf(
                    "Reloading the page",
                    "Checking whether an external proxy is altering HTTP traffic",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            ErrorType.ERROR_MALFORMED_URI,
            ErrorType.ERROR_UNKNOWN_PROTOCOL,
            ErrorType.ERROR_FILE_NOT_FOUND -> ErrorPresentation(
                codeTag = when (errorType) {
                    ErrorType.ERROR_FILE_NOT_FOUND -> "ERR_FILE_NOT_FOUND"
                    else -> "ERR_INVALID_URL"
                },
                headline = "This address can't be opened",
                summaryBeforeHost = "The link to ",
                summaryAfterHost = " is malformed or uses a restricted port or scheme.",
                suggestions = listOf(
                    "Check that the URL starts with https:// or http://",
                    "Return to the previous page",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = false,
                showEnableDohButton = false,
                showHttpButton = false,
                autoReloadOnOnline = false,
            )

            else -> ErrorPresentation(
                codeTag = "ERR_${errorType.name}",
                headline = "This site can't be reached",
                summaryBeforeHost = "An unexpected network error prevented ",
                summaryAfterHost = " from loading.",
                suggestions = listOf(
                    "Checking the internet connection",
                    if (dohActive) "Trying System DNS or reloading the page" else "Reloading the page",
                ),
                severity = ErrorSeverity.NETWORK,
                showOsDnsButton = dohActive && !vpnActive,
                showEnableDohButton = !dohActive && !vpnActive,
                showHttpButton = isHttps,
                autoReloadOnOnline = false,
            )
        }
    }

    // --- Section: Responsive HTML / SVG Renderer ---

    private fun buildIconSvg(severity: ErrorSeverity): String {
        return when (severity) {
            ErrorSeverity.OFFLINE -> """
                <svg class="hero-icon" viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M8.5 18.5a23 23 0 0 1 31 0"/>
                  <path d="M14.5 24.5a14.5 14.5 0 0 1 19 0"/>
                  <path d="M20.5 30.5a6 6 0 0 1 7 0"/>
                  <circle cx="24" cy="37" r="1.8" fill="currentColor" stroke="none"/>
                  <line x1="9" y1="9" x2="39" y2="39"/>
                </svg>
            """.trimIndent()

            ErrorSeverity.SECURITY -> """
                <svg class="hero-icon" viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M24 6 38 11.5v11.2c0 9.1-6 16.4-14 19.3-8-2.9-14-10.2-14-19.3V11.5L24 6z"/>
                  <line x1="24" y1="16" x2="24" y2="25.5"/>
                  <circle cx="24" cy="31.5" r="1.6" fill="currentColor" stroke="none"/>
                </svg>
            """.trimIndent()

            ErrorSeverity.DANGER -> """
                <svg class="hero-icon" viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <polygon points="16.5 6 31.5 6 42 16.5 42 31.5 31.5 42 16.5 42 6 31.5 6 16.5"/>
                  <line x1="24" y1="15.5" x2="24" y2="26"/>
                  <circle cx="24" cy="32" r="1.7" fill="currentColor" stroke="none"/>
                </svg>
            """.trimIndent()

            ErrorSeverity.NETWORK -> """
                <svg class="hero-icon" viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M13 6h14l10 10v24a2 2 0 0 1-2 2H13a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z"/>
                  <path d="M27 6v10h10"/>
                  <circle cx="19.5" cy="24" r="1.4" fill="currentColor" stroke="none"/>
                  <circle cx="28.5" cy="24" r="1.4" fill="currentColor" stroke="none"/>
                  <path d="M19 33c1.6-2 3.2-2.8 5-2.8s3.4.8 5 2.8"/>
                </svg>
            """.trimIndent()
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
        val resolvedDoh = UhDohConfig.resolve(appCtx)
        val dnsLabel = if (VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)) {
            "VPN / Private DNS"
        } else {
            resolvedDoh.provider.label
        }

        val bg = when {
            isAmoled -> "#000000"
            isDark -> "#16171B"
            else -> "#FFFFFF"
        }
        val surface = when {
            isAmoled -> "#111216"
            isDark -> "#20222A"
            else -> "#F4F5F8"
        }
        val border = when {
            isAmoled -> "#272A34"
            isDark -> "#323540"
            else -> "#DADCE4"
        }
        val fg = if (isDark || isAmoled) "#EFF1F5" else "#1D1F24"
        val muted = if (isDark || isAmoled) "#A2A7B5" else "#5E636E"
        val accent = when (info.severity) {
            ErrorSeverity.DANGER -> if (isDark || isAmoled) "#F28B82" else "#C5221F"
            ErrorSeverity.SECURITY -> if (isDark || isAmoled) "#F7A96D" else "#C65A11"
            ErrorSeverity.OFFLINE -> if (isDark || isAmoled) "#F4C266" else "#9E6A03"
            ErrorSeverity.NETWORK -> if (isDark || isAmoled) "#F7875C" else "#E65222"
        }
        val primaryBg = when (info.severity) {
            ErrorSeverity.DANGER -> if (isDark || isAmoled) "#F28B82" else "#C5221F"
            else -> if (isDark || isAmoled) "#F4784B" else "#EB4D1C"
        }
        val primaryFg = if (isDark || isAmoled) "#111215" else "#FFFFFF"

        val safeHeadline = TextUtils.htmlEncode(info.headline)
        val safeHost = TextUtils.htmlEncode(host)
        val safeSummary = "${TextUtils.htmlEncode(info.summaryBeforeHost)}<strong>$safeHost</strong>${TextUtils.htmlEncode(info.summaryAfterHost)}"
        val safeTag = TextUtils.htmlEncode(info.codeTag)
        val safeDns = TextUtils.htmlEncode(dnsLabel)
        val displayUrl = if (targetUrl.length > MAX_DISPLAY_URL_CHARS) {
            targetUrl.take(MAX_DISPLAY_URL_CHARS) + "..."
        } else {
            targetUrl
        }
        val safeUrlText = TextUtils.htmlEncode(displayUrl)
        val encTarget = Uri.encode(targetUrl)

        val retryHref = "$ACTION_SCHEME://$ACTION_HOST?op=retry&url=$encTarget"
        val osDnsHref = "$ACTION_SCHEME://$ACTION_HOST?op=osdns&url=$encTarget"
        val dohHref = "$ACTION_SCHEME://$ACTION_HOST?op=doh&url=$encTarget"
        val httpHref = "$ACTION_SCHEME://$ACTION_HOST?op=http&url=$encTarget"
        val backHref = "$ACTION_SCHEME://$ACTION_HOST?op=back"

        val suggestionHtml = buildString {
            for (tip in info.suggestions) {
                append("<li>").append(TextUtils.htmlEncode(tip)).append("</li>")
            }
        }

        val secondaryActions = buildString {
            if (info.showOsDnsButton) {
                append("""<a class="btn btn-outline" href="$osDnsHref">Use System DNS</a>""")
            }
            if (info.showEnableDohButton) {
                append("""<a class="btn btn-outline" href="$dohHref">Try Secure DNS</a>""")
            }
            if (info.showHttpButton) {
                append("""<a class="btn btn-outline" href="$httpHref">Continue to HTTP Site</a>""")
            }
            if (info.severity == ErrorSeverity.DANGER) {
                append("""<a class="btn btn-outline" href="$retryHref">Reload</a>""")
            } else {
                append("""<a class="btn btn-outline" href="$backHref">Go Back</a>""")
            }
        }

        val autoOnlineScript = if (info.autoReloadOnOnline) {
            """
            window.addEventListener('online', function () {
              setTimeout(function () { window.location.href = "$retryHref"; }, 350);
            });
            """.trimIndent()
        } else {
            ""
        }

        val primaryHref = if (info.severity == ErrorSeverity.DANGER) backHref else retryHref
        val primaryLabel = if (info.severity == ErrorSeverity.DANGER) "Go Back to Safety" else "Reload"

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
              <title>$safeHost</title>
              <style>
                :root { color-scheme: ${if (isDark || isAmoled) "dark" else "light"}; }
                * { box-sizing: border-box; }
                html, body {
                  margin: 0;
                  padding: 0;
                  min-height: 100%;
                  background: $bg;
                  color: $fg;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", sans-serif;
                  -webkit-font-smoothing: antialiased;
                }
                .page {
                  width: 100%;
                  max-width: 600px;
                  margin: 0 auto;
                  padding: clamp(32px, 9vh, 72px) 24px 40px 24px;
                }
                .hero-icon {
                  width: 48px;
                  height: 48px;
                  color: $accent;
                  margin-bottom: 22px;
                  display: block;
                }
                h1 {
                  margin: 0 0 12px 0;
                  font-size: clamp(22px, 5vw, 26px);
                  line-height: 1.24;
                  font-weight: 600;
                  letter-spacing: -0.015em;
                  word-break: break-word;
                }
                .summary {
                  margin: 0 0 14px 0;
                  font-size: 15px;
                  line-height: 1.55;
                  color: $muted;
                }
                .summary strong {
                  color: $fg;
                  font-weight: 600;
                  word-break: break-word;
                }
                .tips-label {
                  margin: 0 0 8px 0;
                  font-size: 14px;
                  font-weight: 500;
                  color: $muted;
                }
                .tips {
                  margin: 0 0 18px 0;
                  padding-left: 20px;
                  font-size: 14px;
                  line-height: 1.65;
                  color: $muted;
                }
                .error-code {
                  display: inline-block;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  font-size: 12px;
                  letter-spacing: 0.03em;
                  color: $muted;
                  margin-bottom: 26px;
                }
                .primary-bar {
                  display: flex;
                  align-items: center;
                  justify-content: space-between;
                  flex-wrap: wrap;
                  gap: 12px;
                }
                .secondary-bar {
                  display: flex;
                  flex-wrap: wrap;
                  gap: 10px;
                  margin-top: 14px;
                }
                .btn {
                  display: inline-flex;
                  align-items: center;
                  justify-content: center;
                  min-height: 44px;
                  padding: 0 20px;
                  border-radius: 999px;
                  font-size: 14px;
                  font-weight: 600;
                  text-decoration: none;
                  border: 1px solid transparent;
                  cursor: pointer;
                  background: transparent;
                  color: $fg;
                  font-family: inherit;
                  -webkit-tap-highlight-color: transparent;
                }
                .btn-primary {
                  background: $primaryBg;
                  color: $primaryFg;
                  padding: 0 24px;
                }
                .btn-outline {
                  border-color: $border;
                  color: $fg;
                }
                .btn-subtle {
                  border-color: $border;
                  color: $muted;
                  padding: 0 16px;
                }
                .details-panel {
                  display: none;
                  margin-top: 22px;
                  padding: 16px;
                  border-radius: 14px;
                  background: $surface;
                  border: 1px solid $border;
                }
                .details-panel.open {
                  display: block;
                }
                .diag-row {
                  display: flex;
                  justify-content: space-between;
                  gap: 12px;
                  padding: 5px 0;
                  font-size: 12.5px;
                  line-height: 1.45;
                  border-bottom: 1px solid $border;
                }
                .diag-row:last-of-type {
                  border-bottom: none;
                }
                .diag-k {
                  color: $muted;
                  flex-shrink: 0;
                }
                .diag-v {
                  color: $fg;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  text-align: right;
                  word-break: break-all;
                }
                .diag-actions {
                  display: flex;
                  justify-content: flex-end;
                  margin-top: 12px;
                }
                .copy-btn {
                  min-height: 36px;
                  padding: 0 14px;
                  border-radius: 999px;
                  border: 1px solid $border;
                  background: $bg;
                  color: $fg;
                  font-size: 12.5px;
                  font-weight: 600;
                  cursor: pointer;
                }
              </style>
            </head>
            <body>
              <main class="page" role="alert">
                ${buildIconSvg(info.severity)}
                <h1>$safeHeadline</h1>
                <p class="summary">$safeSummary</p>
                <p class="tips-label">Try:</p>
                <ul class="tips">$suggestionHtml</ul>
                <div class="error-code">$safeTag</div>

                <div class="primary-bar">
                  <button type="button" id="details-btn" class="btn btn-subtle" aria-expanded="false">Details</button>
                  <a class="btn btn-primary" href="$primaryHref">$primaryLabel</a>
                </div>

                ${if (secondaryActions.isNotBlank()) """<div class="secondary-bar">$secondaryActions</div>""" else ""}

                <section id="details-panel" class="details-panel" aria-label="Technical details">
                  <div class="diag-row"><span class="diag-k">Code</span><span class="diag-v">$safeTag</span></div>
                  <div class="diag-row"><span class="diag-k">Host</span><span class="diag-v">$safeHost</span></div>
                  <div class="diag-row"><span class="diag-k">DNS</span><span class="diag-v">$safeDns</span></div>
                  <div class="diag-row"><span class="diag-k">URL</span><span class="diag-v">$safeUrlText</span></div>
                  <div class="diag-row"><span class="diag-k">Time</span><span id="diag-time" class="diag-v">—</span></div>
                  <div class="diag-actions">
                    <button type="button" id="copy-btn" class="copy-btn">Copy details</button>
                  </div>
                </section>
              </main>
              <script>
                (function () {
                  var btn = document.getElementById('details-btn');
                  var panel = document.getElementById('details-panel');
                  var timeEl = document.getElementById('diag-time');
                  var copyBtn = document.getElementById('copy-btn');
                  var ts = new Date().toISOString();
                  if (timeEl) timeEl.textContent = ts;
                  if (btn && panel) {
                    btn.addEventListener('click', function () {
                      var open = panel.classList.toggle('open');
                      btn.setAttribute('aria-expanded', open ? 'true' : 'false');
                      btn.textContent = open ? 'Hide details' : 'Details';
                    });
                  }
                  if (copyBtn) {
                    copyBtn.addEventListener('click', function () {
                      var rows = panel ? panel.querySelectorAll('.diag-row') : [];
                      var lines = [];
                      for (var i = 0; i < rows.length; i++) {
                        var k = rows[i].querySelector('.diag-k');
                        var v = rows[i].querySelector('.diag-v');
                        if (k && v) lines.push(k.textContent + ': ' + v.textContent);
                      }
                      var summaryText = lines.join('\n');
                      var markCopied = function () {
                        copyBtn.textContent = 'Copied';
                        setTimeout(function () { copyBtn.textContent = 'Copy details'; }, 1800);
                      };
                      if (navigator.clipboard && navigator.clipboard.writeText) {
                        navigator.clipboard.writeText(summaryText).then(markCopied).catch(function () {
                          fallbackCopy(summaryText, markCopied);
                        });
                      } else {
                        fallbackCopy(summaryText, markCopied);
                      }
                    });
                  }
                  function fallbackCopy(text, done) {
                    try {
                      var ta = document.createElement('textarea');
                      ta.value = text;
                      ta.style.position = 'fixed';
                      ta.style.opacity = '0';
                      document.body.appendChild(ta);
                      ta.select();
                      document.execCommand('copy');
                      ta.remove();
                      done();
                    } catch (_e) {}
                  }
                  $autoOnlineScript
                })();
              </script>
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
