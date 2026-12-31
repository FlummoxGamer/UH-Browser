package app.harvester.companion.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UhDohFailoverTest {

    @Test
    fun dohProvider_returnsDistinctHostnameAndDirectIpEndpoints() {
        val encryptedProviders = listOf(
            DohProvider.CLOUDFLARE,
            DohProvider.QUAD9,
            DohProvider.ADGUARD,
            DohProvider.OPENDNS,
            DohProvider.CLEANBROWSING,
            DohProvider.GOOGLE,
        )
        for (provider in encryptedProviders) {
            val domainUrl = provider.endpointUrl(preferIp = false)
            val ipUrl = provider.endpointUrl(preferIp = true)
            assertTrue("Expected https hostname URL for $provider", domainUrl.startsWith("https://"))
            assertTrue("Expected https direct IP URL for $provider", ipUrl.startsWith("https://"))
            assertTrue("Expected non-blank bootstrapIp for $provider", provider.bootstrapIp.isNotBlank())
            assertTrue("Expected IP literal in $ipUrl", ipUrl.contains(provider.bootstrapIp))
        }
        assertEquals("", DohProvider.OFF.endpointUrl(preferIp = false))
        assertEquals("", DohProvider.OFF.endpointUrl(preferIp = true))
    }

    @Test
    fun ispRecovery_preservesFailedTargetInsteadOfReloadingParentPage() {
        assertFalse(
            IspBlockRecoveryState.shouldReloadInPlace(
                committedTabUrl = "https://duckduckgo.com/?q=anizone",
                targetUrl = "https://anizone.to/watch/1",
            ),
        )
        assertFalse(
            IspBlockRecoveryState.shouldReloadInPlace(
                committedTabUrl = "https://google.com/search?q=test",
                targetUrl = "https://example.org/",
            ),
        )
        assertTrue(
            IspBlockRecoveryState.shouldReloadInPlace(
                committedTabUrl = "https://anizone.to/home",
                targetUrl = "https://www.anizone.to/anime/42",
            ),
        )
    }
}
