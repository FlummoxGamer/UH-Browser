package app.harvester.companion.privacy

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHApp
import app.harvester.companion.UHLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mozilla.components.browser.state.selector.selectedTab
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Near-instant silent ISP-block detector and session-level DoH auto-recovery.
 * When Secure DNS is OFF and an ISP blackholes, sinkholes, or resets a navigation,
 * verifies reachability via fast parallel DoH probe (~150-300ms) and silently enables
 * session DoH + reloads the tab with zero UI pill clutter.
 */
object IspBlockRecoveryState {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val sessionDohEnabled = AtomicBoolean(false)

    private val sessionBlockedHosts = ConcurrentHashMap.newKeySet<String>()
    private val activeWatchdogs = ConcurrentHashMap<String, Job>()
    private val recentlyReloadedHosts = ConcurrentHashMap<String, Long>()

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1200L, TimeUnit.MILLISECONDS)
            .readTimeout(1200L, TimeUnit.MILLISECONDS)
            .callTimeout(1800L, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val ISP_BLOCK_ERROR_TOKENS = listOf(
        "UNKNOWN_HOST",
        "CONNECTION_REFUSED",
        "NET_RESET",
        "NET_INTERRUPT",
        "NET_TIMEOUT",
        "SSL_ERROR_BAD_CERT_DOMAIN",
        "SEC_ERROR_UNKNOWN_ISSUER",
        "NS_ERROR_PROXY_CONNECTION_REFUSED",
        "ERROR_UNKNOWN_HOST",
        "ERROR_CONNECTION_REFUSED",
        "ERROR_NET_RESET",
        "ERROR_NET_TIMEOUT",
        "PR_CONNECT_RESET_ERROR",
        "PR_END_OF_FILE_ERROR",
    )

    private val DOH_PROVIDER_PROBES = listOf(
        DohProvider.CLOUDFLARE to "https://1.1.1.1/dns-query?name=%s&type=A",
        DohProvider.QUAD9 to "https://9.9.9.9:5053/dns-query?name=%s&type=A",
        DohProvider.GOOGLE to "https://8.8.8.8/resolve?name=%s&type=A",
        DohProvider.ADGUARD to "https://94.140.14.14/resolve?name=%s&type=A",
    )

    private val DOH_PROBE_ENDPOINTS = DOH_PROVIDER_PROBES.map { it.second }

    fun isSessionDohActive(): Boolean = sessionDohEnabled.get()

    fun clearSessionOverride() {
        sessionDohEnabled.set(false)
        sessionBlockedHosts.clear()
        activeWatchdogs.values.forEach { it.cancel() }
        activeWatchdogs.clear()
    }

    /**
     * Called as soon as a main-frame navigation starts. If Secure DNS is OFF, runs a fast
     * non-blocking 750ms stall watchdog so ISP blackhole drops don't wait 30+ seconds.
     */
    fun onMainFrameStarted(ctx: Context, url: String) {
        if (!isHttpUrl(url)) return
        val host = UhShieldEngine.normalizeHost(url)
        if (host.isBlank() || isPrivateOrLocalHost(host)) return

        val appCtx = ctx.applicationContext
        val dohCode = SettingsPrefs.getInt(appCtx, SettingsPrefs.K_ADV_DOH_PROVIDER, DohProvider.DEFAULT_PROVIDER.code)
        if (dohCode != DohProvider.OFF.code || sessionDohEnabled.get()) return
        if (VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)) return

        activeWatchdogs.remove(host)?.cancel()
        val job = scope.launch {
            delay(750L)
            if (sessionDohEnabled.get()) return@launch
            val osIps = resolveOsIpsFast(host)
            val osSuspicious = osIps.isEmpty() || osIps.any { isSinkholeIp(it) }
            if (osSuspicious && probeDohReachable(host)) {
                activateSilentSessionDohAndReload(appCtx, host, url, "fast-watchdog")
            }
        }
        activeWatchdogs[host] = job
    }

    fun onHostCommitted(host: String) {
        if (host.isBlank()) return
        activeWatchdogs.remove(host.lowercase())?.cancel()
    }

    fun onMainFrameError(ctx: Context, url: String, error: String) {
        if (!isHttpUrl(url)) return
        val upperErr = error.uppercase()
        if (ISP_BLOCK_ERROR_TOKENS.none { upperErr.contains(it) }) return

        val appCtx = ctx.applicationContext
        if (VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)) return

        val host = UhShieldEngine.normalizeHost(url)
        if (host.isBlank() || isPrivateOrLocalHost(host)) return
        activeWatchdogs.remove(host)?.cancel()

        val dohCode = SettingsPrefs.getInt(appCtx, SettingsPrefs.K_ADV_DOH_PROVIDER, DohProvider.DEFAULT_PROVIDER.code)
        // If DoH is already active and still hitting DNS/timeout failure, verify a healthy resolver
        // first (or fall back to OS DNS if all DoH endpoints are blocked on the network), and load
        // the intended destination URL rather than reloading a stale search results page.
        if (dohCode != DohProvider.OFF.code || sessionDohEnabled.get()) {
            if (upperErr.contains("UNKNOWN_HOST") || upperErr.contains("NET_TIMEOUT") || upperErr.contains("NET_RESET")) {
                val now = System.currentTimeMillis()
                val prevAttempt = recentlyReloadedHosts[host] ?: 0L
                if (now - prevAttempt < 12_000L) return
                recentlyReloadedHosts[host] = now
                scope.launch {
                    val currentProvider = UhDohConfig.resolve(appCtx).provider
                    val healthyForTarget = findHealthyDohProviderExcluding(host, currentProvider)
                    if (healthyForTarget != null) {
                        UhDohConfig.switchToVerifiedProvider(appCtx, healthyForTarget, preferIpEndpoint = true) {
                            reloadOrLoadTarget(appCtx, url)
                        }
                        return@launch
                    }

                    // If current DoH resolves known-good domains cleanly, the failure is genuine
                    // domain/server unavailability (NXDOMAIN or host down) — stop flapping resolvers
                    // so the inline error page commits cleanly on the failed URL.
                    if (isCurrentDohHealthy(currentProvider)) {
                        return@launch
                    }

                    // Active DoH endpoint appears unreachable on this network: try a healthy IP-based
                    // DoH fallback first, or yield cleanly to OS DNS.
                    val workingIpDoh = findHealthyDohProviderExcluding("example.com", currentProvider)
                    if (workingIpDoh != null) {
                        UhDohConfig.switchToVerifiedProvider(appCtx, workingIpDoh, preferIpEndpoint = true) {
                            reloadOrLoadTarget(appCtx, url)
                        }
                    } else {
                        UhDohConfig.switchToVerifiedProvider(appCtx, DohProvider.OFF, preferIpEndpoint = false) {
                            reloadOrLoadTarget(appCtx, url)
                        }
                    }
                }
            }
            return
        }

        // Secure DNS is OFF: verify via fast DoH probe and silently activate session DoH
        scope.launch {
            if (probeDohReachable(host)) {
                activateSilentSessionDohAndReload(appCtx, host, url, error.take(48))
            }
        }
    }

    private fun activateSilentSessionDohAndReload(ctx: Context, host: String, url: String, reason: String) {
        val now = System.currentTimeMillis()
        val prevReload = recentlyReloadedHosts[host] ?: 0L
        if (now - prevReload < 6_000L) return
        recentlyReloadedHosts[host] = now

        sessionBlockedHosts.add(host)
        val firstActivation = sessionDohEnabled.compareAndSet(false, true)
        UHLog.i("dns", "Silent ISP-block recovery ($reason) for $host -> session DoH active (first=$firstActivation)")
        UhPrivacyController.applyAllToEngine(ctx) {
            reloadOrLoadTarget(ctx, url)
        }
    }

    /**
     * Prevents bouncing back to search results when a newly tapped outbound link fails mid-handshake
     * before committing: if the selected tab still points to another URL (such as the search page),
     * load [targetUrl] directly instead of reloading the prior committed entry.
     */
    internal fun shouldReloadInPlace(committedTabUrl: String, targetUrl: String): Boolean {
        val cleanTarget = targetUrl.trim()
        if (cleanTarget.isBlank()) return true
        val committedHost = UhShieldEngine.normalizeHost(committedTabUrl)
        val targetHost = UhShieldEngine.normalizeHost(cleanTarget)
        if (committedHost.isBlank() || targetHost.isBlank()) return false
        return committedHost.equals(targetHost, ignoreCase = true)
    }

    private fun reloadOrLoadTarget(ctx: Context, targetUrl: String) {
        mainHandler.postDelayed({
            try {
                val components = (ctx.applicationContext as? UHApp)?.components ?: return@postDelayed
                val selectedTab = components.store.state.selectedTab
                val selectedId = selectedTab?.id
                val committedUrl = selectedTab?.content?.url.orEmpty()
                if (!selectedId.isNullOrBlank()) {
                    if (shouldReloadInPlace(committedUrl, targetUrl)) {
                        components.useCases.sessionUseCases.reload(selectedId)
                    } else {
                        components.useCases.sessionUseCases.loadUrl(targetUrl, selectedId)
                    }
                } else if (targetUrl.isNotBlank()) {
                    components.useCases.sessionUseCases.loadUrl(targetUrl)
                }
            } catch (e: Exception) {
                UHLog.w("dns", "Auto-reload after DoH switch skipped: ${e.message}")
            }
        }, 220L)
    }

    private fun resolveOsIpsFast(host: String): List<String> {
        return try {
            InetAddress.getAllByName(host).mapNotNull { it.hostAddress }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun isCurrentDohHealthy(provider: DohProvider): Boolean {
        val template = DOH_PROVIDER_PROBES.firstOrNull { it.first == provider }?.second
            ?: DOH_PROBE_ENDPOINTS.first()
        return probeEndpoint(template, "example.com")
    }

    private suspend fun findHealthyDohProviderExcluding(host: String, exclude: DohProvider): DohProvider? {
        return coroutineScope {
            val candidates = DOH_PROVIDER_PROBES.filter { it.first != exclude }
            val checks = candidates.map { (provider, template) ->
                async {
                    provider to probeEndpoint(template, host)
                }
            }
            checks.firstOrNull { it.await().second }?.let { deferred ->
                deferred.await().first
            }
        }
    }

    private suspend fun probeDohReachable(host: String): Boolean {
        return coroutineScope {
            val checks = DOH_PROBE_ENDPOINTS.map { template ->
                async {
                    probeEndpoint(template, host)
                }
            }
            checks.any { it.await() }
        }
    }

    private fun probeEndpoint(template: String, host: String): Boolean {
        return try {
            val req = Request.Builder()
                .url(String.format(template, host))
                .header("Accept", "application/dns-json")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return false
                val json = JSONObject(body)
                if (json.optInt("Status", -1) != 0) return false
                val answers = json.optJSONArray("Answer") ?: return false
                for (i in 0 until answers.length()) {
                    val data = answers.optJSONObject(i)?.optString("data").orEmpty()
                    if (data.isNotBlank() && !isSinkholeIp(data)) {
                        return true
                    }
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isPrivateOrLocalHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "localhost" ||
            h.endsWith(".local") ||
            h.endsWith(".lan") ||
            h.endsWith(".internal") ||
            isSinkholeIp(h)
    }

    private fun isSinkholeIp(ip: String): Boolean {
        return ip == "0.0.0.0" ||
            ip == "127.0.0.1" ||
            ip == "::" ||
            ip == "::1" ||
            ip.startsWith("10.") ||
            ip.startsWith("192.168.") ||
            ip.startsWith("169.254.") ||
            ip.startsWith("100.64.") ||
            (ip.startsWith("172.") && ip.split(".").getOrNull(1)?.toIntOrNull() in 16..31)
    }
}
