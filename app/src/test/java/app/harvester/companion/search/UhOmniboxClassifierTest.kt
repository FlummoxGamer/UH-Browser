package app.harvester.companion.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UhOmniboxClassifierTest {

    private fun searchBuilder(q: String): String = "https://search.example/?q=$q"

    @Test
    fun classify_recognizesValidDomainsAndExplicitSchemes() {
        val domain = UhOmniboxClassifier.classify(
            rawInput = "anizone.to",
            verifiedPublicSuffix = true,
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, domain.intent)
        assertEquals("https://anizone.to", domain.normalizedTarget)
        assertEquals("anizone.to", domain.host)

        val deepUrl = UhOmniboxClassifier.classify(
            rawInput = "news.ycombinator.com/item?id=12345",
            verifiedPublicSuffix = true,
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, deepUrl.intent)
        assertEquals("https://news.ycombinator.com/item?id=12345", deepUrl.normalizedTarget)

        val httpUrl = UhOmniboxClassifier.classify(
            rawInput = "http://example.org/test",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, httpUrl.intent)
        assertEquals("http://example.org/test", httpUrl.normalizedTarget)

        val aboutUrl = UhOmniboxClassifier.classify(
            rawInput = "about:config",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, aboutUrl.intent)
        assertEquals("about:config", aboutUrl.normalizedTarget)
    }

    @Test
    fun classify_recognizesLocalhostPortsIpv4AndIpv6() {
        val localhost = UhOmniboxClassifier.classify(
            rawInput = "localhost:3000/api",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, localhost.intent)
        assertEquals("http://localhost:3000/api", localhost.normalizedTarget)

        val hostWithPort = UhOmniboxClassifier.classify(
            rawInput = "my.box:9000",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, hostWithPort.intent)
        assertEquals("http://my.box:9000", hostWithPort.normalizedTarget)

        val privateIp = UhOmniboxClassifier.classify(
            rawInput = "192.168.1.1:8080",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, privateIp.intent)
        assertEquals("http://192.168.1.1:8080", privateIp.normalizedTarget)

        val publicIp = UhOmniboxClassifier.classify(
            rawInput = "1.1.1.1",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, publicIp.intent)
        assertEquals("https://1.1.1.1", publicIp.normalizedTarget)

        val ipv6 = UhOmniboxClassifier.classify(
            rawInput = "[::1]:8080",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, ipv6.intent)
        assertEquals("http://[::1]:8080", ipv6.normalizedTarget)

        val ipv6Full = UhOmniboxClassifier.classify(
            rawInput = "[2001:db8::1]",
            searchUrlBuilder = ::searchBuilder,
        )
        assertEquals(OmniboxIntent.URL, ipv6Full.intent)
        assertEquals("http://[2001:db8::1]", ipv6Full.normalizedTarget)
    }

    @Test
    fun classify_keepsDecimalsVersionsAbbrevsFilenamesAndQueriesAsSearch() {
        val cases = listOf(
            "v1.2",
            "v2.0.1",
            "3.14",
            "1.2.3",
            "e.g.",
            "notes.txt",
            "foo:99999",
            "999.1.1.1",
            "12:34:56",
            "user@example.com",
            "hello world",
            "best anime.to watch",
        )
        for (input in cases) {
            val res = UhOmniboxClassifier.classify(
                rawInput = input,
                verifiedPublicSuffix = false,
                searchUrlBuilder = ::searchBuilder,
            )
            assertEquals("Expected SEARCH for '$input'", OmniboxIntent.SEARCH, res.intent)
            assertEquals(searchBuilder(input), res.normalizedTarget)
        }
    }

    @Test
    fun extractCandidateHost_parsesAuthoritiesCleanlyAndRejectsSpaces() {
        assertEquals("anizone.to", UhOmniboxClassifier.extractCandidateHost("https://AniZone.to/watch/1"))
        assertEquals("localhost", UhOmniboxClassifier.extractCandidateHost("localhost:8080/home"))
        assertEquals("[::1]", UhOmniboxClassifier.extractCandidateHost("http://[::1]:3000/test"))
        assertNull(UhOmniboxClassifier.extractCandidateHost("hello world.com"))
        assertNull(UhOmniboxClassifier.extractCandidateHost("user@example.com"))
        assertFalse(UhOmniboxClassifier.isUrl("   "))
        assertTrue(UhOmniboxClassifier.isUrl("example.com", verifiedPublicSuffix = true))
    }
}
