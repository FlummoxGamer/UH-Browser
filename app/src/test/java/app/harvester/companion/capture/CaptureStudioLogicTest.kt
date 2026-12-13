package app.harvester.companion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStudioLogicTest {

    @Test
    fun privacyShield_masksPersonalCookiesAndPreservesChallengeCookiesInStandardMode() {
        val raw = "cf_clearance=abc123456; sessionid=supersecret99; theme=dark"
        val standard = CapturePrivacyShield.sanitizeCookieHeader(raw, enabled = true, strict = false)
        assertTrue(standard.contains("cf_clearance=abc123456"))
        assertTrue(standard.contains("sessionid=<REDACTED_PERSONAL_COOKIE>"))
        assertTrue(standard.contains("theme=dark"))

        val strict = CapturePrivacyShield.sanitizeCookieHeader(raw, enabled = true, strict = true)
        assertEquals("<REDACTED_COOKIE_HEADER>", strict)
    }

    @Test
    fun privacyShield_redactsAuthHeadersEmailsAndTokens() {
        val headers = mapOf(
            "Authorization" to "Bearer topsecrettoken12345",
            "X-Note" to "contact user@example.com for details",
            "Accept" to "application/json",
        )
        val clean = CapturePrivacyShield.sanitizeHeaders(headers, enabled = true, strict = false)
        assertEquals("<REDACTED_CREDENTIAL>", clean["Authorization"])
        assertEquals("contact <REDACTED_EMAIL> for details", clean["X-Note"])
        assertEquals("application/json", clean["Accept"])
    }

    @Test
    fun captureAnalyzer_classifiesStreamsAndFiltersSmartNoise() {
        val hlsTags = CaptureAnalyzer.classifyTags(
            url = "https://cdn.example.com/hls/master.m3u8?token=abc",
            resourceType = "xmlhttprequest",
            contentType = "application/vnd.apple.mpegurl",
            bodyPreview = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000",
            redirects = emptyList(),
            antiBotSignals = emptyList(),
        )
        assertTrue("HLS" in hlsTags)
        assertTrue("Auth" in hlsTags)

        assertFalse(CaptureAnalyzer.isNoiseUrl("https://cdn.example.com/hls/master.m3u8", "xmlhttprequest", CapturePreset.SMART))
        assertTrue(CaptureAnalyzer.isNoiseUrl("https://site.example.com/font.woff2", "font", CapturePreset.SMART))
        assertFalse(CaptureAnalyzer.isNoiseUrl("https://site.example.com/font.woff2", "font", CapturePreset.RAW))
    }
}
