package app.harvester.companion.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.util.Rational
import app.harvester.companion.core.network.UhHttpClient
import java.net.URI
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.concept.engine.mediasession.MediaSession
import okhttp3.Request

// --- Section: UhMediaMetadataHelper ---

internal object UhMediaMetadataHelper {

    private val artworkCache = object : LruCache<String, Bitmap>(12) {}

    fun getCachedArtwork(url: String): Bitmap? =
        url.takeIf { it.isNotBlank() }?.let { artworkCache.get(it) }

    fun fetchArtworkSync(url: String): Bitmap? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        artworkCache.get(url)?.let { return it }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
                .build()
            UhHttpClient.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) return@use null

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@use null
                artworkCache.put(url, bmp)
                bmp
            }
        } catch (_: Exception) {
            null
        }
    }

    fun pickCleanTitle(vararg candidates: String?): String {
        val url = candidates.lastOrNull().orEmpty()
        for (i in 0 until candidates.size - 1) {
            val raw = candidates[i]?.trim().orEmpty()
            if (raw.isNotBlank() && !looksLikeUrl(raw)) {
                return raw
                    .replace(Regex("\\s*-\\s*YouTube\\s*$", RegexOption.IGNORE_CASE), "")
                    .trim()
                    .ifBlank { raw }
            }
        }
        return friendlySiteName(url)
    }

    fun pickCleanArtist(vararg candidates: String?): String {
        val url = candidates.lastOrNull().orEmpty()
        for (i in 0 until candidates.size - 1) {
            val raw = candidates[i]?.trim().orEmpty()
            if (raw.isNotBlank() && !looksLikeUrl(raw)) {
                return raw
            }
        }
        return cleanHost(url).ifBlank { "UH Browser" }
    }

    private fun looksLikeUrl(value: String?): Boolean {
        val t = value?.trim().orEmpty()
        if (t.isBlank()) return true
        if (t.startsWith("http://", ignoreCase = true) ||
            t.startsWith("https://", ignoreCase = true) ||
            t.startsWith("about:", ignoreCase = true) ||
            t.startsWith("blob:", ignoreCase = true)
        ) return true
        if (!t.contains(' ') && t.contains('.') && t.contains('/')) return true
        return false
    }

    private fun cleanHost(url: String): String {
        if (url.isBlank()) return ""
        return try {
            val h = URI(url).host.orEmpty().lowercase(Locale.ROOT)
            h.removePrefix("www.").removePrefix("m.")
        } catch (_: Exception) {
            url.removePrefix("https://").removePrefix("http://")
                .substringBefore('/')
                .lowercase(Locale.ROOT)
                .removePrefix("www.")
                .removePrefix("m.")
        }
    }

    fun samePageUrl(a: String, b: String): Boolean {
        val ca = a.trim().substringBefore('#').trimEnd('/')
        val cb = b.trim().substringBefore('#').trimEnd('/')
        if (ca.isBlank() || cb.isBlank()) return false
        return ca.equals(cb, ignoreCase = true)
    }

    fun sameHost(a: String, b: String): Boolean {
        val ha = cleanHost(a)
        val hb = cleanHost(b)
        return ha.isNotBlank() && hb.isNotBlank() && ha == hb
    }

    private fun friendlySiteName(url: String): String {
        val host = cleanHost(url)
        if (host.isBlank()) return "Playing Media"
        return when {
            host == "youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com") -> "YouTube"
            host == "music.youtube.com" -> "YouTube Music"
            host == "twitch.tv" || host.endsWith(".twitch.tv") -> "Twitch"
            host == "vimeo.com" -> "Vimeo"
            host == "spotify.com" || host.endsWith(".spotify.com") -> "Spotify"
            host == "soundcloud.com" -> "SoundCloud"
            host == "dailymotion.com" -> "Dailymotion"
            else -> host.substringBefore('.').replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
            }.ifBlank { host }
        }
    }
}

// --- Section: UhMediaPipHelper ---

internal object UhMediaPipHelper {

    fun hasActivePlayingVideo(
        selectedTab: TabSessionState?,
        snap: UhMediaSnapshot,
        allowPaused: Boolean = false,
    ): Boolean {
        if (selectedTab == null || snap.audioOnly) return false
        val sameTab = snap.tabId.isBlank() || snap.tabId == selectedTab.id
        val fresh = snap.updatedAtMs > 0L && (System.currentTimeMillis() - snap.updatedAtMs) < 20_000L
        val hasIsolatableVideo = sameTab && fresh && snap.hasVideo && snap.videoReady &&
            (snap.videoWidth > 0 || snap.videoRect != null || snap.videoInViewport || selectedTab.content.fullScreen)
        if (!hasIsolatableVideo) return false
        if (allowPaused) return true
        val msPlaying = selectedTab.mediaSessionState?.playbackState == MediaSession.PlaybackState.PLAYING
        return snap.isPlaying || msPlaying
    }

    fun resolveActiveVideoAspectRatio(snap: UhMediaSnapshot): Rational {
        val w = snap.videoWidth
        val h = snap.videoHeight
        if (w <= 0 || h <= 0) return Rational(16, 9)
        val rawRatio = (w.toFloat() / h.toFloat()).coerceIn(0.42f, 2.39f)
        // Snap near-standard aspect ratios to prevent sub-pixel resize jitter during PiP transitions.
        val presets = listOf(
            Rational(16, 9),
            Rational(4, 3),
            Rational(9, 16),
            Rational(1, 1),
            Rational(21, 9),
        )
        for (p in presets) {
            val pr = p.numerator.toFloat() / p.denominator.toFloat()
            if (abs(rawRatio - pr) <= 0.03f) return p
        }
        val scaledW = (rawRatio * 100f).roundToInt().coerceIn(42, 239)
        return Rational(scaledW, 100)
    }
}

// --- Section: UhMediaTimingAndSessionPolicy ---

internal data class ReconciledPlaybackTiming(
    val durationMs: Long,
    val positionMs: Long,
    val playbackRate: Float,
)

/**
 * Pure-Kotlin timing reconciliation preventing GeckoView's stale MediaSession.positionState
 * (often stuck near 0-1s) from overriding fresh DOM video.currentTime reports.
 */
internal object UhMediaTimingPolicy {

    const val WEB_FRESH_WINDOW_MS = 8_000L
    const val SESSION_DRIFT_TOLERANCE_MS = 1_200L

    fun reconcileTiming(
        geckoPosSec: Double,
        geckoDurSec: Double,
        geckoRate: Double,
        webPosMs: Long,
        webDurMs: Long,
        webRate: Float,
        webFresh: Boolean,
        isPlaying: Boolean,
    ): ReconciledPlaybackTiming {
        val validGeckoDurMs = if (geckoDurSec.isFinite() && geckoDurSec > 0.0) (geckoDurSec * 1000.0).toLong() else 0L
        val validGeckoPosMs = if (geckoPosSec.isFinite() && geckoPosSec >= 0.0) (geckoPosSec * 1000.0).toLong() else 0L

        val durationMs = when {
            webFresh && webDurMs > 0L -> webDurMs
            validGeckoDurMs > 0L -> validGeckoDurMs
            webDurMs > 0L -> webDurMs
            else -> 0L
        }

        val positionMs = when {
            // Prefer fresh DOM currentTime whenever available; GeckoView's MediaSession position
            // frequently stalls near 0-1s on sites without explicit MediaSession.setPositionState().
            webFresh && (webPosMs > 0L || validGeckoPosMs <= 0L) -> webPosMs.coerceAtLeast(0L)
            validGeckoPosMs > 0L -> validGeckoPosMs
            webPosMs > 0L -> webPosMs
            else -> 0L
        }.let { pos ->
            if (durationMs > 0L) pos.coerceAtMost(durationMs) else pos
        }

        val rawRate = when {
            webFresh && webRate.isFinite() && webRate > 0f -> webRate
            geckoRate.isFinite() && geckoRate > 0.0 -> geckoRate.toFloat()
            webRate.isFinite() && webRate > 0f -> webRate
            else -> 1f
        }.coerceIn(0.25f, 4.0f)

        return ReconciledPlaybackTiming(
            durationMs = durationMs,
            positionMs = positionMs,
            playbackRate = if (isPlaying) rawRate else rawRate,
        )
    }

    /**
     * Determines whether MediaSessionCompat.setPlaybackState should be pushed again.
     * Suppresses redundant pushes when Android's local extrapolated clock already matches
     * within [SESSION_DRIFT_TOLERANCE_MS], eliminating notification progress bar 1s->2s->1s resets.
     */
    fun shouldPushPlaybackState(
        prevIsPlaying: Boolean?,
        prevPosMs: Long,
        prevRate: Float,
        prevPushedElapsedMs: Long,
        nextIsPlaying: Boolean,
        nextPosMs: Long,
        nextRate: Float,
        nowElapsedMs: Long,
    ): Boolean {
        if (prevIsPlaying == null) return true
        if (prevIsPlaying != nextIsPlaying) return true
        if (abs(prevRate - nextRate) >= 0.05f) return true
        if (!nextIsPlaying) {
            return abs(nextPosMs - prevPosMs) >= 500L
        }
        val dtMs = (nowElapsedMs - prevPushedElapsedMs).coerceAtLeast(0L)
        val predictedPosMs = prevPosMs + (dtMs * prevRate).toLong()
        return abs(nextPosMs - predictedPosMs) > SESSION_DRIFT_TOLERANCE_MS
    }
}

// --- Section: UhMediaStateReconciler ---

internal data class WebMediaCache(
    val extTabId: Int = -1,
    val frameId: Int = 0,
    val frameToken: String = "",
    val androidTabId: String = "",
    val isTopFrame: Boolean = true,
    val title: String = "",
    val artist: String = "",
    val artworkUrl: String = "",
    val pageUrl: String = "",
    val topPageUrl: String = "",
    val streamUrl: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val errorMessage: String = "",
    val hasUserStartedPlayback: Boolean = false,
    val muted: Boolean = false,
    val audioOnly: Boolean = false,
    val isScrolling: Boolean = false,
    val interactedAtMs: Long = 0L,
    val playbackRate: Float = 1f,
    val aspectMode: String = "fit",
    val audioBoostPercent: Int = 100,
    val audioBoostSupported: Boolean = true,
    val hasVideo: Boolean = false,
    val videoReady: Boolean = false,
    val videoInViewport: Boolean = true,
    val isDocumentFullscreen: Boolean = false,
    val playerControlsVisible: Boolean = true,
    val videoRect: NormalizedVideoRect? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val subtitles: List<UhMediaTrack> = emptyList(),
    val audioTracks: List<UhMediaTrack> = emptyList(),
    val lastUpdateMs: Long = 0L,
)

internal object UhMediaStateReconciler {

    fun buildSnapshotFromTab(
        tab: TabSessionState,
        web: WebMediaCache,
        detectedStreams: List<UhDetectedStream>,
        detectedSubtitles: List<String>,
        detectedSubtitleTracks: List<UhDetectedSubtitle> = emptyList(),
        geckoArtworkBitmap: Bitmap?,
        geckoArtworkKey: String,
        ioScope: CoroutineScope,
        optimisticPlayState: Boolean? = null,
        optimisticAtMs: Long = 0L,
        onNewArtworkKey: (String) -> Unit,
        onGeckoArtworkLoaded: (artKey: String, bitmap: Bitmap) -> Unit,
        onFetchWebArtwork: (String) -> Unit,
    ): UhMediaSnapshot? {
        val ms = tab.mediaSessionState ?: return null
        val isPrivate = tab.content.private
        val pageUrl = tab.content.url.ifBlank { web.topPageUrl }.ifBlank { web.pageUrl }
        val geckoPlaying = ms.playbackState == MediaSession.PlaybackState.PLAYING
        val geckoPaused = ms.playbackState == MediaSession.PlaybackState.PAUSED
        if (!geckoPlaying && !geckoPaused) return null
        val nowMs = System.currentTimeMillis()
        val webMatchesPage = (web.topPageUrl.isNotBlank() && pageUrl.isNotBlank() && UhMediaMetadataHelper.samePageUrl(web.topPageUrl, pageUrl)) ||
            (web.androidTabId.isNotBlank() && web.androidTabId == tab.id && web.topPageUrl.isNotBlank() && pageUrl.isNotBlank() && UhMediaMetadataHelper.sameHost(web.topPageUrl, pageUrl) && !web.isTopFrame && (nowMs - web.lastUpdateMs) <= 3_000L) ||
            web.pageUrl.isBlank() ||
            pageUrl.isBlank() ||
            UhMediaMetadataHelper.samePageUrl(web.pageUrl, pageUrl)
        val webFresh = webMatchesPage && web.lastUpdateMs > 0L && (nowMs - web.lastUpdateMs) <= UhMediaTimingPolicy.WEB_FRESH_WINDOW_MS
        val isPlaying = when {
            optimisticPlayState != null && (nowMs - optimisticAtMs) <= 900L -> optimisticPlayState
            // Always trust engine pause immediately so opening in-app Settings or losing audio focus
            // updates the media notification instantaneously without waiting for the web cache TTL.
            geckoPaused -> false
            webFresh -> web.playing
            else -> geckoPlaying
        }

        val rawTitle = UhMediaMetadataHelper.pickCleanTitle(
            ms.metadata?.title,
            if (webMatchesPage) web.title else null,
            tab.content.title,
            pageUrl,
        )
        val rawArtist = UhMediaMetadataHelper.pickCleanArtist(
            ms.metadata?.artist,
            ms.metadata?.album,
            if (webMatchesPage) web.artist else null,
            pageUrl,
        )

        val timing = UhMediaTimingPolicy.reconcileTiming(
            geckoPosSec = ms.positionState.position,
            geckoDurSec = ms.positionState.duration,
            geckoRate = ms.positionState.playbackRate,
            webPosMs = if (webMatchesPage) web.positionMs else 0L,
            webDurMs = if (webMatchesPage) web.durationMs else 0L,
            webRate = if (webMatchesPage) web.playbackRate else 1f,
            webFresh = webFresh,
            isPlaying = isPlaying,
        )

        val artKey = "${tab.id}|$rawTitle|$pageUrl"
        if (!isPrivate && geckoArtworkKey != artKey) {
            onNewArtworkKey(artKey)
            val getter = ms.metadata?.getArtwork
            if (getter != null) {
                ioScope.launch {
                    try {
                        val bmp = getter.invoke()
                        if (bmp != null && !bmp.isRecycled) {
                            onGeckoArtworkLoaded(artKey, bmp)
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        val webArtUrl = if (webMatchesPage) web.artworkUrl else ""
        val cachedArt = if (isPrivate) {
            null
        } else {
            geckoArtworkBitmap ?: UhMediaMetadataHelper.getCachedArtwork(webArtUrl)
        }

        if (!isPrivate && cachedArt == null && webArtUrl.isNotBlank()) {
            onFetchWebArtwork(webArtUrl)
        }

        val resolvedStream = if (isPrivate || !webMatchesPage) "" else web.streamUrl
        return UhMediaSnapshot(
            tabId = tab.id,
            title = if (isPrivate) "Private Media" else rawTitle,
            artist = if (isPrivate) "Private Browsing" else rawArtist,
            pageUrl = pageUrl,
            streamUrl = resolvedStream,
            artworkUrl = if (isPrivate) "" else webArtUrl,
            artworkBitmap = cachedArt,
            isPrivate = isPrivate,
            isPlaying = isPlaying,
            isBuffering = webFresh && web.buffering,
            errorMessage = if (webFresh) web.errorMessage else "",
            hasUserStartedPlayback = isPlaying || (webMatchesPage && web.hasUserStartedPlayback) || geckoPlaying,
            isMuted = web.muted,
            audioOnly = webMatchesPage && web.audioOnly,
            isScrolling = web.isScrolling,
            interactedAtMs = if (webMatchesPage) web.interactedAtMs else 0L,
            isActive = true,
            isNativePlayer = false,
            hasVideo = (webMatchesPage && web.hasVideo) || tab.content.fullScreen || ms.fullscreen,
            videoReady = webMatchesPage && web.videoReady,
            videoInViewport = !webMatchesPage || web.videoInViewport,
            isDocumentFullscreen = web.isDocumentFullscreen || tab.content.fullScreen,
            playerControlsVisible = web.playerControlsVisible,
            videoRect = if (webMatchesPage) web.videoRect else null,
            durationMs = timing.durationMs,
            positionMs = timing.positionMs,
            playbackRate = timing.playbackRate,
            aspectMode = web.aspectMode,
            audioBoostPercent = web.audioBoostPercent,
            audioBoostSupported = web.audioBoostSupported,
            videoWidth = if (webMatchesPage) web.videoWidth else 0,
            videoHeight = if (webMatchesPage) web.videoHeight else 0,
            subtitles = if (webMatchesPage) web.subtitles else emptyList(),
            audioTracks = if (webMatchesPage) web.audioTracks else emptyList(),
            detectedStreams = if (isPrivate) emptyList() else detectedStreams,
            detectedSubtitles = if (isPrivate) emptyList() else detectedSubtitles,
            detectedSubtitleTracks = if (isPrivate) emptyList() else detectedSubtitleTracks,
            updatedAtMs = nowMs,
        )
    }

    fun buildSnapshotFromWebOnly(
        tab: TabSessionState,
        web: WebMediaCache,
        detectedStreams: List<UhDetectedStream>,
        detectedSubtitles: List<String>,
        detectedSubtitleTracks: List<UhDetectedSubtitle> = emptyList(),
        onFetchWebArtwork: (String) -> Unit,
    ): UhMediaSnapshot {
        val isPrivate = tab.content.private
        val pageUrl = tab.content.url.ifBlank { web.topPageUrl }.ifBlank { web.pageUrl }
        val rawTitle = UhMediaMetadataHelper.pickCleanTitle(web.title, tab.content.title, null, pageUrl)
        val rawArtist = UhMediaMetadataHelper.pickCleanArtist(web.artist, null, null, pageUrl)
        val cachedArt = if (isPrivate) null else UhMediaMetadataHelper.getCachedArtwork(web.artworkUrl)
        if (!isPrivate && cachedArt == null && web.artworkUrl.isNotBlank()) {
            onFetchWebArtwork(web.artworkUrl)
        }

        return UhMediaSnapshot(
            tabId = tab.id,
            title = if (isPrivate) "Private Media" else rawTitle,
            artist = if (isPrivate) "Private Browsing" else rawArtist,
            pageUrl = pageUrl,
            streamUrl = if (isPrivate) "" else web.streamUrl,
            artworkUrl = if (isPrivate) "" else web.artworkUrl,
            artworkBitmap = cachedArt,
            isPrivate = isPrivate,
            isPlaying = web.playing,
            isBuffering = web.buffering,
            errorMessage = web.errorMessage,
            hasUserStartedPlayback = web.playing || web.hasUserStartedPlayback,
            isMuted = web.muted,
            audioOnly = web.audioOnly,
            isScrolling = web.isScrolling,
            interactedAtMs = web.interactedAtMs,
            isActive = true,
            isNativePlayer = false,
            hasVideo = web.hasVideo || tab.content.fullScreen,
            videoReady = web.videoReady,
            videoInViewport = web.videoInViewport,
            isDocumentFullscreen = web.isDocumentFullscreen || tab.content.fullScreen,
            playerControlsVisible = web.playerControlsVisible,
            videoRect = web.videoRect,
            durationMs = web.durationMs,
            positionMs = web.positionMs,
            playbackRate = web.playbackRate,
            aspectMode = web.aspectMode,
            audioBoostPercent = web.audioBoostPercent,
            audioBoostSupported = web.audioBoostSupported,
            videoWidth = web.videoWidth,
            videoHeight = web.videoHeight,
            subtitles = web.subtitles,
            audioTracks = web.audioTracks,
            detectedStreams = if (isPrivate) emptyList() else detectedStreams,
            detectedSubtitles = if (isPrivate) emptyList() else detectedSubtitles,
            detectedSubtitleTracks = if (isPrivate) emptyList() else detectedSubtitleTracks,
            updatedAtMs = System.currentTimeMillis(),
        )
    }
}
