package app.harvester.companion.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyAndUrlCleanerTest {

    @Test
    fun antiFingerprintPolicy_preservesCanvasFarblingAndLocalTimezone() {
        val enabledOverrides = UhAntiFingerprintPolicy.overridesFor(enabled = true)
        assertTrue(enabledOverrides.contains("+AllTargets"))
        assertTrue(enabledOverrides.contains("+CanvasRandomization"))
        assertTrue(enabledOverrides.contains("-JSDateTimeUTC"))
        assertEquals("", UhAntiFingerprintPolicy.overridesFor(enabled = false))
    }

    @Test
    fun urlCleaner_stripsTrackingParamsButPreservesCloudflareAndRedirects() {
        val cleaned = UhShieldUrlCleaner.cleanTrackingUrl(
            "https://example.com/article?id=42&fbclid=abc123&utm_source=feed#section",
        )
        assertEquals("https://example.com/article?id=42#section", cleaned)

        val cfChallenge = "https://example.com/cdn-cgi/challenge-platform/h/b?__cf_chl_rt_tk=token123&utm_source=keep"
        assertEquals(cfChallenge, UhShieldUrlCleaner.cleanTrackingUrl(cfChallenge))

        val unwrapped = UhShieldUrlCleaner.cleanTrackingUrl(
            "https://www.google.com/url?q=https%3A%2F%2Fexample.org%2Fpage%3Futm_medium%3Dsocial",
        )
        assertEquals("https://example.org/page", unwrapped)
    }

    @Test
    fun dohProvider_resolvesKnownCodesAndCustomUrlValidation() {
        assertEquals(DohProvider.CLOUDFLARE, DohProvider.fromCode(1))
        assertEquals(DohProvider.ADGUARD, DohProvider.fromCode(8))
        assertEquals(DohProvider.DEFAULT_PROVIDER, DohProvider.fromCode(999))

        assertTrue(UhDohConfig.isValidCustomDohUrl("https://dns.quad9.net/dns-query"))
        assertFalse(UhDohConfig.isValidCustomDohUrl("http://dns.quad9.net/dns-query"))
        assertFalse(UhDohConfig.isValidCustomDohUrl("https://user:pass@dns.quad9.net/dns-query"))
        assertFalse(UhDohConfig.isValidCustomDohUrl("not-a-url"))
    }

    @Test
    fun ispRecovery_doesNotReloadSearchPageWhenTargetHostDiffers() {
        assertFalse(
            IspBlockRecoveryState.shouldReloadInPlace(
                committedTabUrl = "https://duckduckgo.com/?q=anizone",
                targetUrl = "https://anizone.to/",
            ),
        )
        assertTrue(
            IspBlockRecoveryState.shouldReloadInPlace(
                committedTabUrl = "https://anizone.to/home",
                targetUrl = "https://www.anizone.to/anime/123",
            ),
        )
    }
}
