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
}
