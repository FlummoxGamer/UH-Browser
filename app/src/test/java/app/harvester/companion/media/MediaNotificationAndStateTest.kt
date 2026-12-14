package app.harvester.companion.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaNotificationAndStateTest {

    @Test
    fun reconcileTiming_prefersFreshWebPositionOverStaleGeckoPosition() {
        val result = UhMediaTimingPolicy.reconcileTiming(
            geckoPosSec = 1.0,
            geckoDurSec = 600.0,
            geckoRate = 1.0,
            webPosMs = 142_500L,
            webDurMs = 600_000L,
            webRate = 1.0f,
            webFresh = true,
            isPlaying = true,
        )
        assertEquals(142_500L, result.positionMs)
        assertEquals(600_000L, result.durationMs)
    }

    @Test
    fun reconcileTiming_fallsBackToGeckoWhenWebIsStale() {
        val result = UhMediaTimingPolicy.reconcileTiming(
            geckoPosSec = 45.0,
            geckoDurSec = 300.0,
            geckoRate = 1.0,
            webPosMs = 5_000L,
            webDurMs = 300_000L,
            webRate = 1.0f,
            webFresh = false,
            isPlaying = true,
        )
        assertEquals(45_000L, result.positionMs)
        assertEquals(300_000L, result.durationMs)
    }

    @Test
    fun shouldPushPlaybackState_suppressesSmallDriftToPreventLoopingNotification() {
        // Playing at 1.0x from t=10s -> 1s later expected pos is 11s; incoming 11.4s is within tolerance
        val push = UhMediaTimingPolicy.shouldPushPlaybackState(
            prevIsPlaying = true,
            prevPosMs = 10_000L,
            prevRate = 1.0f,
            prevPushedElapsedMs = 100_000L,
            nextIsPlaying = true,
            nextPosMs = 11_400L,
            nextRate = 1.0f,
            nowElapsedMs = 101_000L,
        )
        assertFalse(push)
    }

    @Test
    fun shouldPushPlaybackState_pushesImmediatelyOnSeekOrPauseOrSpeedChange() {
        val onSeek = UhMediaTimingPolicy.shouldPushPlaybackState(
            prevIsPlaying = true,
            prevPosMs = 10_000L,
            prevRate = 1.0f,
            prevPushedElapsedMs = 100_000L,
            nextIsPlaying = true,
            nextPosMs = 42_000L,
            nextRate = 1.0f,
            nowElapsedMs = 101_000L,
        )
        assertTrue(onSeek)

        val onPause = UhMediaTimingPolicy.shouldPushPlaybackState(
            prevIsPlaying = true,
            prevPosMs = 10_000L,
            prevRate = 1.0f,
            prevPushedElapsedMs = 100_000L,
            nextIsPlaying = false,
            nextPosMs = 10_200L,
            nextRate = 1.0f,
            nowElapsedMs = 100_200L,
        )
        assertTrue(onPause)

        val onSpeed = UhMediaTimingPolicy.shouldPushPlaybackState(
            prevIsPlaying = true,
            prevPosMs = 10_000L,
            prevRate = 1.0f,
            prevPushedElapsedMs = 100_000L,
            nextIsPlaying = true,
            nextPosMs = 10_500L,
            nextRate = 2.0f,
            nowElapsedMs = 100_500L,
        )
        assertTrue(onSpeed)
    }

    @Test
    fun subtitleParser_parsesSrtAndVttAndAppliesSyncOffset() {
        val srt = """
            1
            00:00:01,500 --> 00:00:04,000
            <i>Hello</i> world!

            2
            00:00:05,000 --> 00:00:08,250
            Second line
            with break
        """.trimIndent()

        val cues = UhSubtitleParser.parseSrtOrVtt(srt)
        assertEquals(2, cues.size)
        assertEquals("Hello world!", UhSubtitleParser.findActiveCueText(cues, 2_000L, 0L))
        // Positive +1.0s offset delays subtitle appearance by 1s (so at 2.0s video pos, effective is 1.0s -> empty)
        assertEquals("", UhSubtitleParser.findActiveCueText(cues, 2_000L, 1_000L))
        assertEquals("Hello world!", UhSubtitleParser.findActiveCueText(cues, 3_000L, 1_000L))
        // Negative -0.5s offset advances subtitle by 0.5s
        assertEquals("Second line\nwith break", UhSubtitleParser.findActiveCueText(cues, 4_600L, -500L))
    }

    @Test
    fun resumeStore_savesReadsSkipsCompletedAndPrunesLru() {
        var json = ""
        json = UhPlaybackResumeStore.upsertResumeJson(json, "https://example.com/a.mp4#frag", 65_000L, 600_000L, nowMs = 100L, maxEntries = 2)
        assertEquals(65_000L, UhPlaybackResumeStore.readPositionFromJson(json, "https://example.com/a.mp4"))

        // Near end (>= 95%) removes saved position
        val finishedJson = UhPlaybackResumeStore.upsertResumeJson(json, "https://example.com/a.mp4", 580_000L, 600_000L, nowMs = 150L, maxEntries = 2)
        assertEquals(0L, UhPlaybackResumeStore.readPositionFromJson(finishedJson, "https://example.com/a.mp4"))

        // LRU pruning keeps newest 2 entries
        json = UhPlaybackResumeStore.upsertResumeJson(json, "https://example.com/b.mp4", 20_000L, 600_000L, nowMs = 200L, maxEntries = 2)
        json = UhPlaybackResumeStore.upsertResumeJson(json, "https://example.com/c.mp4", 30_000L, 600_000L, nowMs = 300L, maxEntries = 2)
        assertEquals(0L, UhPlaybackResumeStore.readPositionFromJson(json, "https://example.com/a.mp4"))
        assertEquals(20_000L, UhPlaybackResumeStore.readPositionFromJson(json, "https://example.com/b.mp4"))
        assertEquals(30_000L, UhPlaybackResumeStore.readPositionFromJson(json, "https://example.com/c.mp4"))
    }

    @Test
    fun abLoop_returnsPointAOnlyWhenPastPointB() {
        assertNull(UhPlayerMathHelper.computeAbLoopSeekTarget(15_000L, 10_000L, 20_000L))
        assertEquals(10_000L, UhPlayerMathHelper.computeAbLoopSeekTarget(20_100L, 10_000L, 20_000L))
        assertNull(UhPlayerMathHelper.computeAbLoopSeekTarget(25_000L, 20_000L, 20_100L))
    }

    @Test
    fun playerPresetsAndFormatters_migrateMinimalAndFormatCleanly() {
        assertEquals(PlayerPreset.STANDARD, PlayerPreset.fromId("minimal"))
        assertEquals(PlayerPreset.PRO, PlayerPreset.fromId("pro"))
        assertEquals(PlayerPreset.CUSTOM, PlayerPreset.fromId("custom"))
        assertEquals("1.0x", UhPlayerMathHelper.formatSpeed(1.0f))
        assertEquals("1.25x", UhPlayerMathHelper.formatSpeed(1.25f))
        assertEquals("1.5x", UhPlayerMathHelper.formatSpeed(1.5f))
        assertEquals("0 ms", UhPlayerMathHelper.formatDelayMs(0L))
        assertEquals("+250 ms", UhPlayerMathHelper.formatDelayMs(250L))
        assertEquals("-150 ms", UhPlayerMathHelper.formatDelayMs(-150L))
    }

    @Test
    fun hlsMasterParser_pairsAudioGroupWithVideoVariants() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",DEFAULT=YES,URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1920x1080,AUDIO="aac"
            video/1080p.m3u8
        """.trimIndent()
        val variants = app.harvester.companion.core.downloads.UhMediaStreamDownloader.parseHlsMasterPlaylistText(
            masterUrl = "https://cdn.example.com/stream/master.m3u8",
            playlistText = master,
            referer = "https://example.com/watch",
        )
        val video = variants.firstOrNull { it.kind == "hls" }
        val audio = variants.firstOrNull { it.kind == "audio_extract" }
        assertEquals("1080p", video?.label)
        assertEquals("https://cdn.example.com/stream/video/1080p.m3u8", video?.url)
        assertEquals("https://cdn.example.com/stream/audio/en.m3u8", video?.pairedAudioUrl)
        assertEquals("https://cdn.example.com/stream/audio/en.m3u8", audio?.url)
    }

    @Test
    fun dashManifestParser_pairsSeparateVideoAndAudioAndSkipsDrm() {
        val mpd = """
            <MPD mediaPresentationDuration="PT30S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="v720" bandwidth="1500000" width="1280" height="720">
                    <BaseURL>vid_720.mp4?a=1&amp;b=2</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4">
                  <Representation id="a128" bandwidth="128000">
                    <BaseURL>aud_128.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val variants = app.harvester.companion.core.downloads.UhMediaStreamDownloader.parseDashManifestText(
            manifestUrl = "https://cdn.example.com/v/manifest.mpd",
            mpdXml = mpd,
            referer = "https://example.com",
        )
        val video = variants.firstOrNull { it.height == 720 }
        val audio = variants.firstOrNull { it.kind == "audio" }
        assertEquals("dash", video?.kind)
        assertEquals("v720", video?.dashVideoRepId)
        assertEquals("a128", video?.dashAudioRepId)
        assertEquals("https://cdn.example.com/v/aud_128.m4a", video?.pairedAudioUrl)
        assertEquals("https://cdn.example.com/v/aud_128.m4a", audio?.url)

        val drmMpd = """<MPD><ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/></MPD>"""
        assertTrue(
            app.harvester.companion.core.downloads.UhMediaStreamDownloader
                .parseDashManifestText("https://cdn.example.com/drm.mpd", drmMpd, "")
                .isEmpty(),
        )
    }
}
