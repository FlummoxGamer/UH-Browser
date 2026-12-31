package app.harvester.companion.privacy

import android.content.Context
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.Settings
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Clean, deduplicated Secure DNS (DoH) catalog ranked best-to-worst with zero tier labels.
 * Codes align with SettingsPrefs.K_ADV_DOH_PROVIDER migration mapping.
 */
enum class DohProvider(
    val code: Int,
    val label: String,
    val summary: String,
    val dohUrl: String,
    val dohIpUrl: String,
    val bootstrapIp: String,
    val recommended: Boolean = false,
) {
    CLOUDFLARE(
        code = 1,
        label = "Cloudflare",
        summary = "Fastest global DoH with DNSSEC & ECH",
        dohUrl = "https://cloudflare-dns.com/dns-query",
        dohIpUrl = "https://1.1.1.1/dns-query",
        bootstrapIp = "1.1.1.1",
        recommended = true,
    ),
    QUAD9(
        code = 2,
        label = "Quad9",
        summary = "Malware-blocking resolver with Swiss privacy",
        dohUrl = "https://dns.quad9.net/dns-query",
        dohIpUrl = "https://9.9.9.9/dns-query",
        bootstrapIp = "9.9.9.9",
    ),
    ADGUARD(
        code = 3,
        label = "AdGuard DNS",
        summary = "Network-level ad and tracker filtering",
        dohUrl = "https://dns.adguard-dns.com/dns-query",
        dohIpUrl = "https://94.140.14.14/dns-query",
        bootstrapIp = "94.140.14.14",
    ),
    OPENDNS(
        code = 4,
        label = "OpenDNS",
        summary = "High-reliability encrypted global DNS",
        dohUrl = "https://doh.opendns.com/dns-query",
        dohIpUrl = "https://208.67.222.222/dns-query",
        bootstrapIp = "208.67.222.222",
    ),
    CLEANBROWSING(
        code = 6,
        label = "CleanBrowsing",
        summary = "Security-filtered encrypted DNS",
        dohUrl = "https://doh.cleanbrowsing.org/doh/security-filter/",
        dohIpUrl = "https://185.228.168.9/doh/security-filter/",
        bootstrapIp = "185.228.168.9",
    ),
    GOOGLE(
        code = 7,
        label = "Google Public DNS",
        summary = "Global high-availability fallback resolver",
        dohUrl = "https://dns.google/dns-query",
        dohIpUrl = "https://8.8.8.8/dns-query",
        bootstrapIp = "8.8.8.8",
    ),
    CUSTOM(
        code = 5,
        label = "Custom DoH",
        summary = "Use your own HTTPS DNS endpoint",
        dohUrl = "",
        dohIpUrl = "",
        bootstrapIp = "",
    ),
    OFF(
        code = 0,
        label = "Off (OS Default)",
        summary = "Use system or carrier DNS resolver",
        dohUrl = "",
        dohIpUrl = "",
        bootstrapIp = "",
    );

    fun endpointUrl(preferIp: Boolean = false): String {
        return if (preferIp && dohIpUrl.isNotBlank()) dohIpUrl else dohUrl
    }

    companion object {
        val DEFAULT_PROVIDER: DohProvider = CLOUDFLARE

        fun fromCode(code: Int): DohProvider {
            if (code == 8) return ADGUARD
            return entries.firstOrNull { it.code == code } ?: DEFAULT_PROVIDER
        }
    }
}

data class ResolvedDohConfig(
    val mode: Engine.DohSettingsMode,
    val url: String,
    val bootstrapIp: String,
    val provider: DohProvider,
)

/**
 * Resolves Encrypted DNS (DoH TRR mode 2 / INCREASED with OS DNS fallback),
 * automatic secondary DoH failover, VPN / Android Private DNS auto-yield, and
 * strict custom endpoint validation.
 */
object UhDohConfig {

    private val FAILOVER_CHAIN = listOf(
        DohProvider.CLOUDFLARE,
        DohProvider.QUAD9,
        DohProvider.GOOGLE,
        DohProvider.ADGUARD,
        DohProvider.OPENDNS,
    )

    private val failoverIndex = AtomicInteger(0)
    private val lastFailoverAtMs = AtomicLong(0L)
    @Volatile
    private var overrideProvider: DohProvider? = null
    @Volatile
    private var overridePreferIp: Boolean = false
    @Volatile
    private var sessionOsFallbackActive: Boolean = false
    private const val FAILOVER_COOLDOWN_MS = 2_500L

    fun isValidCustomDohUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < 12 || trimmed.length > 512) return false
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val uri = URI(trimmed)
            val host = uri.host?.lowercase().orEmpty()
            uri.scheme.equals("https", ignoreCase = true) &&
                host.isNotBlank() &&
                host.contains('.') &&
                uri.userInfo == null
        } catch (_: Exception) {
            false
        }
    }

    fun resetFailover() {
        failoverIndex.set(0)
        lastFailoverAtMs.set(0L)
        overrideProvider = null
        overridePreferIp = false
        sessionOsFallbackActive = false
    }

    /**
     * Switches directly to a verified reachable DoH provider (or temporarily yields to OS DNS
     * when every encrypted resolver is unreachable on the active network) and reapplies engine config.
     */
    fun switchToVerifiedProvider(
        ctx: Context,
        provider: DohProvider,
        preferIpEndpoint: Boolean = true,
        onApplied: (() -> Unit)? = null,
    ): Boolean {
        val appCtx = ctx.applicationContext
        if (VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)) return false
        val now = System.currentTimeMillis()
        val prev = lastFailoverAtMs.get()
        if (now - prev < FAILOVER_COOLDOWN_MS) return false
        if (!lastFailoverAtMs.compareAndSet(prev, now)) return false

        if (provider == DohProvider.OFF) {
            sessionOsFallbackActive = true
            overrideProvider = null
            overridePreferIp = false
            UHLog.i("dns", "DoH unavailable on network -> yielding session to OS DNS")
        } else {
            sessionOsFallbackActive = false
            overrideProvider = provider
            overridePreferIp = preferIpEndpoint
            val chosenUrl = provider.endpointUrl(preferIp = preferIpEndpoint)
            UHLog.i("dns", "DoH verified failover -> ${provider.label} ($chosenUrl)")
        }
        UhPrivacyController.applyAllToEngine(appCtx, onApplied = onApplied)
        return true
    }

    /**
     * Advances to the next healthy secondary DoH resolver (using direct IP endpoint to avoid
     * DNS-bootstrap deadlocks) or yields to OS DNS once fallbacks are exhausted.
     */
    fun advanceFailover(ctx: Context, onApplied: (() -> Unit)? = null): Boolean {
        val appCtx = ctx.applicationContext
        if (VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)) return false

        val now = System.currentTimeMillis()
        val prev = lastFailoverAtMs.get()
        if (now - prev < FAILOVER_COOLDOWN_MS) return false

        val configured = DohProvider.fromCode(
            SettingsPrefs.getInt(appCtx, SettingsPrefs.K_ADV_DOH_PROVIDER, DohProvider.DEFAULT_PROVIDER.code)
        )
        val candidates = FAILOVER_CHAIN.filter { it != configured }
        val currentStep = failoverIndex.get()
        if (currentStep >= candidates.size) {
            if (!sessionOsFallbackActive) {
                if (!lastFailoverAtMs.compareAndSet(prev, now)) return false
                sessionOsFallbackActive = true
                overrideProvider = null
                overridePreferIp = false
                UHLog.i("dns", "All DoH fallbacks exhausted -> yielding session to OS DNS")
                UhPrivacyController.applyAllToEngine(appCtx, onApplied = onApplied)
                return true
            }
            return false
        }
        if (!lastFailoverAtMs.compareAndSet(prev, now)) return false

        val nextStep = failoverIndex.incrementAndGet()
        val fallback = pickFailoverProvider(appCtx, nextStep) ?: return false
        sessionOsFallbackActive = false
        overrideProvider = fallback
        overridePreferIp = true
        val chosenUrl = fallback.endpointUrl(preferIp = true)
        UHLog.i("dns", "DoH auto-failover -> ${fallback.label} ($chosenUrl)")
        UhPrivacyController.applyAllToEngine(appCtx, onApplied = onApplied)
        return true
    }

    fun resolve(ctx: Context): ResolvedDohConfig {
        val appCtx = ctx.applicationContext

        // Yield cleanly to active VPN tunnels or Android system Private DNS
        if (VpnNetworkMonitor.isVpnOrPrivateDnsActive(appCtx)) {
            return ResolvedDohConfig(
                mode = Engine.DohSettingsMode.OFF,
                url = "",
                bootstrapIp = "",
                provider = DohProvider.OFF,
            )
        }

        if (sessionOsFallbackActive) {
            return ResolvedDohConfig(
                mode = Engine.DohSettingsMode.OFF,
                url = "",
                bootstrapIp = "",
                provider = DohProvider.OFF,
            )
        }

        val configuredCode = SettingsPrefs.getInt(
            appCtx,
            SettingsPrefs.K_ADV_DOH_PROVIDER,
            DohProvider.DEFAULT_PROVIDER.code,
        )
        val configured = DohProvider.fromCode(configuredCode)
        val sessionActive = IspBlockRecoveryState.isSessionDohActive()

        if (configured == DohProvider.OFF && !sessionActive) {
            return ResolvedDohConfig(
                mode = Engine.DohSettingsMode.OFF,
                url = "",
                bootstrapIp = "",
                provider = DohProvider.OFF,
            )
        }

        overrideProvider?.let { direct ->
            if (direct != DohProvider.OFF && direct != DohProvider.CUSTOM) {
                val chosenUrl = direct.endpointUrl(preferIp = overridePreferIp)
                return ResolvedDohConfig(
                    mode = Engine.DohSettingsMode.INCREASED,
                    url = chosenUrl,
                    bootstrapIp = direct.bootstrapIp,
                    provider = direct,
                )
            }
        }

        val step = failoverIndex.get()
        if (step > 0) {
            val secondary = pickFailoverProvider(appCtx, step)
            if (secondary != null) {
                return ResolvedDohConfig(
                    mode = Engine.DohSettingsMode.INCREASED,
                    url = secondary.dohUrl,
                    bootstrapIp = secondary.bootstrapIp,
                    provider = secondary,
                )
            }
        }

        if (configured == DohProvider.OFF && sessionActive) {
            val def = DohProvider.DEFAULT_PROVIDER
            return ResolvedDohConfig(
                mode = Engine.DohSettingsMode.INCREASED,
                url = def.dohUrl,
                bootstrapIp = def.bootstrapIp,
                provider = def,
            )
        }

        if (configured == DohProvider.CUSTOM) {
            val customUrl = SettingsPrefs.getString(appCtx, SettingsPrefs.K_ADV_DOH_CUSTOM_URL, "").trim()
            return if (isValidCustomDohUrl(customUrl)) {
                ResolvedDohConfig(
                    mode = Engine.DohSettingsMode.INCREASED,
                    url = customUrl,
                    bootstrapIp = "",
                    provider = DohProvider.CUSTOM,
                )
            } else {
                val def = DohProvider.DEFAULT_PROVIDER
                ResolvedDohConfig(
                    mode = Engine.DohSettingsMode.INCREASED,
                    url = def.dohUrl,
                    bootstrapIp = def.bootstrapIp,
                    provider = def,
                )
            }
        }

        return ResolvedDohConfig(
            mode = Engine.DohSettingsMode.INCREASED,
            url = configured.dohUrl,
            bootstrapIp = configured.bootstrapIp,
            provider = configured,
        )
    }

    fun buildPair(ctx: Context): Pair<Engine.DohSettingsMode, String> {
        val resolved = resolve(ctx)
        return resolved.mode to resolved.url
    }

    fun applyToEngineAndRuntime(
        settings: Settings,
        runtimeSettings: GeckoRuntimeSettings?,
        resolved: ResolvedDohConfig,
    ) {
        try {
            settings.dohSettingsMode = resolved.mode
            settings.dohProviderUrl = resolved.url
            if (resolved.url.isNotBlank()) {
                runCatching { settings.dohDefaultProviderUrl = resolved.url }
            }
            // Keep local network/router hostnames working under strict DoH mode
            runCatching {
                settings.dohExceptionsList = listOf("localhost", "local", "lan", "internal", "home.arpa")
            }
            if (runtimeSettings != null && resolved.bootstrapIp.isNotBlank()) {
                applyRuntimeMethodIfPresent(runtimeSettings, "setTrustedRecursiveResolverBootstrapAddress", resolved.bootstrapIp)
            }
        } catch (e: Exception) {
            UHLog.w("dns", "Failed applying DoH config: ${e.message}")
        }
    }

    private fun pickFailoverProvider(ctx: Context, step: Int): DohProvider? {
        val configured = DohProvider.fromCode(
            SettingsPrefs.getInt(ctx, SettingsPrefs.K_ADV_DOH_PROVIDER, DohProvider.DEFAULT_PROVIDER.code)
        )
        val candidates = FAILOVER_CHAIN.filter { it != configured }
        if (candidates.isEmpty()) return DohProvider.QUAD9
        val idx = (step - 1).coerceIn(0, candidates.lastIndex)
        return candidates[idx]
    }

    private fun applyRuntimeMethodIfPresent(target: Any, methodName: String, value: String) {
        try {
            val m = target.javaClass.methods.firstOrNull {
                it.name == methodName && it.parameterTypes.size == 1 && it.parameterTypes[0] == String::class.java
            }
            m?.invoke(target, value)
        } catch (_: Throwable) {
            // Optional GeckoRuntimeSettings API; geckoview-config.yaml provides baseline prefs
        }
    }
}
