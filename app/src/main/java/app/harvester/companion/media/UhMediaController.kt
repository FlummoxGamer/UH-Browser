package app.harvester.companion.media

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Rational
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHApp
import app.harvester.companion.UHLog
import app.harvester.companion.core.downloads.UhMediaDownloaderSessionStore
import app.harvester.companion.core.downloads.UhMediaStreamDownloader
import app.harvester.companion.safeStartForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mozilla.components.browser.state.selector.selectedTab
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.browser.state.state.content.DownloadState
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.mediasession.MediaSession
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

data class UhMediaTrack(
    val index: Int,
    val label: String,
    val language: String = "",
    val kind: String = "subtitles",
    val active: Boolean = false,
)

data class NormalizedVideoRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

data class UhDetectedStream(
    val url: String,
    val kind: String, // "video" | "hls" | "dash" | "audio"
    val tabId: String = "",
    val pageUrl: String = "",
    val referer: String = "",
    val mime: String = "",
    val itag: String = "",
    val contentLength: Long = 0L,
    val headers: Map<String, String> = emptyMap(),
    val detectedAtMs: Long = System.currentTimeMillis(),
    val isPrivate: Boolean = false,
    val qualityLabel: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrateBps: Long = 0L,
    val codec: String = "",
    val langCode: String = "",
    val label: String = "",
    val isAudioOnly: Boolean = false,
    val isVideoOnly: Boolean = false,
    val durationSec: Double = 0.0,
    val acceptRanges: Boolean = false,
)

data class UhDetectedSubtitle(
    val url: String,
    val langCode: String = "",
    val label: String = "",
    val isAuto: Boolean = false,
    val mime: String = "",
    val pageUrl: String = "",
    val referer: String = "",
    val headers: Map<String, String> = emptyMap(),
    val tabId: String = "",
    val isPrivate: Boolean = false,
    val detectedAtMs: Long = System.currentTimeMillis(),
)

data class UhMediaSnapshot(
    val tabId: String = "",
    val title: String = "",
    val artist: String = "",
    val pageUrl: String = "",
    val streamUrl: String = "",
    val artworkUrl: String = "",
    val artworkBitmap: Bitmap? = null,
    val isPrivate: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String = "",
    val hasUserStartedPlayback: Boolean = false,
    val isMuted: Boolean = false,
    val audioOnly: Boolean = false,
    val isScrolling: Boolean = false,
    val interactedAtMs: Long = 0L,
    val isActive: Boolean = false,
    val isNativePlayer: Boolean = false,
    val hasVideo: Boolean = false,
    val videoReady: Boolean = false,
    val videoInViewport: Boolean = true,
    val isDocumentFullscreen: Boolean = false,
    val isInPipMode: Boolean = false,
    val playerControlsVisible: Boolean = true,
    val videoRect: NormalizedVideoRect? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val playbackRate: Float = 1f,
    val aspectMode: String = "fit",
    val audioBoostPercent: Int = 100,
    val audioBoostSupported: Boolean = true,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val subtitles: List<UhMediaTrack> = emptyList(),
    val audioTracks: List<UhMediaTrack> = emptyList(),
    val detectedStreams: List<UhDetectedStream> = emptyList(),
    val detectedSubtitles: List<String> = emptyList(),
    val detectedSubtitleTracks: List<UhDetectedSubtitle> = emptyList(),
    val updatedAtMs: Long = 0L,
)

interface UhNativePlayerBridge {
    fun onNotificationPlay()
    fun onNotificationPause()
    fun onNotificationSeekTo(positionMs: Long)
    fun onNotificationSeekRelative(deltaSec: Long)
    fun onNotificationStop()
    fun onNotificationToggleMute() {}
    fun onNotificationSetRate(rate: Float) {}
    fun onNotificationSetAspect(mode: String) {}
}

/**
 * Unified Media Playback State & Control Hub for UH Browser.
 * Coordinates both GeckoView web playback and the native Media3 UH Video Player
 * with the system MediaSession notification.
 */
object UhMediaController {

    private val initialized = AtomicBoolean(false)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var storeRef: BrowserStore? = null

    @Volatile
    private var activeTabId: String = ""

    @Volatile
    private var webCache = WebMediaCache()

    private val frameCacheLock = Any()
    private val frameWebCaches = object : LinkedHashMap<String, WebMediaCache>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WebMediaCache>?): Boolean =
            size > 32
    }

    @Volatile
    private var geckoArtworkBitmap: Bitmap? = null

    @Volatile
    private var geckoArtworkKey: String = ""

    @Volatile
    private var nativeBridge: UhNativePlayerBridge? = null

    private class PageSniffBucket(
        val isPrivate: Boolean,
        val streams: LinkedHashMap<String, UhDetectedStream> = LinkedHashMap(),
        val subtitles: LinkedHashMap<String, UhDetectedSubtitle> = LinkedHashMap(),
    )

    private const val MAX_SNIFF_BUCKETS = 16
    private const val MAX_STREAMS_PER_BUCKET = 60
    private const val MAX_SUBS_PER_BUCKET = 120

    private val streamLock = Any()
    private val sniffBuckets = object : LinkedHashMap<String, PageSniffBucket>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PageSniffBucket>?): Boolean =
            size > MAX_SNIFF_BUCKETS
    }

    @Volatile
    private var optimisticPlayState: Boolean? = null

    @Volatile
    private var optimisticPlayAtMs: Long = 0L

    @Volatile
    private var optimisticSubTrackIdx: Int? = null

    @Volatile
    private var optimisticSubTrackAtMs: Long = 0L

    @Volatile
    private var lastAppliedPrefSessionKey: String = ""

    @Volatile
    private var pipActiveFlag: Boolean = false

    @Volatile
    private var notificationDismissedByUser: Boolean = false

    @Volatile
    private var dismissedMediaKey: String = ""

    private val _pipIsolationAckTick = MutableStateFlow(0L)
    val pipIsolationAckTick: StateFlow<Long> = _pipIsolationAckTick.asStateFlow()

    private val _state = MutableStateFlow(UhMediaSnapshot())
    val state: StateFlow<UhMediaSnapshot> = _state.asStateFlow()

    fun setPipActive(inPip: Boolean) {
        pipActiveFlag = inPip
        val cur = _state.value
        if (cur.isActive) {
            publishSnapshot(cur.copy(isInPipMode = inPip, updatedAtMs = System.currentTimeMillis()))
        } else if (cur.isInPipMode != inPip) {
            _state.update { it.copy(isInPipMode = inPip) }
        }
    }

    fun onPipIsolationAck() {
        _pipIsolationAckTick.value = System.currentTimeMillis()
    }

    fun isNotificationDismissed(): Boolean = notificationDismissedByUser

    fun init(ctx: Context, store: BrowserStore) {
        if (!initialized.compareAndSet(false, true)) return
        appContext = ctx.applicationContext
        storeRef = store

        mainScope.launch {
            store.stateFlow.collect { browserState ->
                val activeSelTab = browserState.selectedTab
                val ctxRef = appContext
                if (ctxRef != null && activeSelTab != null) {
                    val hasActiveDl = browserState.downloads.values.any {
                        it.status == DownloadState.Status.DOWNLOADING || it.status == DownloadState.Status.INITIATED
                    }
                    UhMediaDownloaderSessionStore.scheduleBackgroundPrescanIfEligible(
                        context = ctxRef,
                        pageUrl = activeSelTab.content.url,
                        pageTitle = activeSelTab.content.title,
                        isPrivate = activeSelTab.content.private,
                        hasVideoHint = false,
                        hasActiveDownloads = hasActiveDl,
                    )
                }

                val validTabIds = browserState.tabs.map { it.id }.toSet()
                synchronized(frameCacheLock) {
                    pruneFrameCachesLocked(System.currentTimeMillis(), validTabIds)
                }

                if (nativeBridge != null) return@collect
                val tabs = browserState.tabs
                val playingTab = tabs.firstOrNull {
                    it.mediaSessionState?.playbackState == MediaSession.PlaybackState.PLAYING
                }
                val pausedTab = tabs.firstOrNull {
                    it.id == activeTabId &&
                        it.mediaSessionState?.playbackState == MediaSession.PlaybackState.PAUSED
                } ?: tabs.firstOrNull {
                    it.mediaSessionState?.playbackState == MediaSession.PlaybackState.PAUSED
                }

                val targetTab = playingTab ?: pausedTab
                if (targetTab != null) {
                    activeTabId = targetTab.id
                    synchronized(frameCacheLock) {
                        selectBestWebCacheLocked(targetTab)?.let { webCache = it }
                    }
                    reconcileFromTab(targetTab)
                } else {
                    val curSnap = _state.value
                    val keepTabFirst = curSnap.isActive &&
                        !curSnap.isNativePlayer &&
                        (curSnap.audioOnly || webCache.audioOnly || curSnap.isPlaying)
                    val trackedTab = tabs.firstOrNull { it.id == activeTabId }
                    val sel = if (keepTabFirst && trackedTab != null) {
                        trackedTab
                    } else {
                        browserState.selectedTab ?: trackedTab
                    }
                    val selBestWeb = if (sel != null) {
                        synchronized(frameCacheLock) { selectBestWebCacheLocked(sel) }
                    } else {
                        null
                    }
                    if (selBestWeb != null) {
                        webCache = selBestWeb
                    }
                    val activeWeb = selBestWeb ?: webCache
                    val bgPlayEnabled = appContext?.let {
                        SettingsPrefs.getBool(it, SettingsPrefs.K_BACKGROUND_PLAY, true)
                    } ?: true
                    val webFresh = (System.currentTimeMillis() - activeWeb.lastUpdateMs) < 12_000L
                    val keepAliveInBackground = curSnap.isActive &&
                        !curSnap.isNativePlayer &&
                        (curSnap.isPlaying || curSnap.audioOnly || activeWeb.audioOnly || (curSnap.hasUserStartedPlayback && bgPlayEnabled))
                    if (sel != null && ((webFresh && (activeWeb.playing || curSnap.isActive || (activeWeb.hasVideo && activeWeb.androidTabId == sel.id))) || keepAliveInBackground)) {
                        activeTabId = sel.id
                        reconcileFromWebOnly(sel)
                    } else if (curSnap.isActive && !curSnap.isNativePlayer) {
                        clearMediaState()
                    }
                }
            }
        }
    }

    // --- Section: NativePlayerNotificationSync ---

    fun attachNativePlayer(ctx: Context, bridge: UhNativePlayerBridge) {
        if (appContext == null) appContext = ctx.applicationContext
        nativeBridge = bridge
        notificationDismissedByUser = false
        dismissedMediaKey = ""
    }

    fun updateNativePlayerState(
        title: String,
        streamUrl: String,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        playbackRate: Float,
        videoWidth: Int,
        videoHeight: Int,
        isPrivate: Boolean = false,
        isMuted: Boolean = false,
        aspectMode: String = "fit",
        isBuffering: Boolean = false,
        errorMessage: String = "",
        hasVideo: Boolean = true,
    ) {
        if (nativeBridge == null) return
        val cleanTitle = if (isPrivate) "Private Media" else title.ifBlank { "UH Player" }
        val cleanArtist = if (isPrivate) "Private Browsing" else if (hasVideo) "UH Native Player" else "UH Audio Player"
        val prev = _state.value
        val preservedArtwork = if (!isPrivate && prev.artworkBitmap != null && !prev.artworkBitmap.isRecycled &&
            (prev.isNativePlayer || prev.title == cleanTitle)
        ) {
            prev.artworkBitmap
        } else {
            null
        }
        publishSnapshot(
            UhMediaSnapshot(
                tabId = activeTabId,
                title = cleanTitle,
                artist = cleanArtist,
                pageUrl = "",
                streamUrl = if (isPrivate) "" else streamUrl,
                artworkUrl = "",
                artworkBitmap = preservedArtwork,
                isPrivate = isPrivate,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                errorMessage = errorMessage,
                hasUserStartedPlayback = true,
                isMuted = isMuted,
                isActive = true,
                isNativePlayer = true,
                hasVideo = hasVideo,
                durationMs = durationMs.coerceAtLeast(0L),
                positionMs = positionMs.coerceAtLeast(0L),
                playbackRate = playbackRate.coerceIn(0.25f, 4.0f),
                aspectMode = normalizeAspectMode(aspectMode),
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    fun detachNativePlayer(bridge: UhNativePlayerBridge, returnPositionMs: Long = -1L, syncBackToWeb: Boolean = false) {
        if (nativeBridge !== bridge) return
        nativeBridge = null
        if (syncBackToWeb && returnPositionMs > 0L) {
            GeckoWebExtensionBridge.sendMediaControlAction("SEEK_TO", positionSec = returnPositionMs / 1000.0)
        }
        val tab = findActiveTab()
        val geckoPlaying = tab?.mediaSessionState?.playbackState == MediaSession.PlaybackState.PLAYING
        if (tab != null && geckoPlaying) {
            reconcileFromTab(tab)
        } else {
            clearMediaState()
        }
    }

    // --- Section: WebMediaIngestion ---

    fun onWebMediaStreamDetected(json: JSONObject) {
        val url = json.optString("url", "").trim()
        val kind = json.optString("kind", "").trim().lowercase()
        val pageUrl = json.optString("pageUrl", "").trim()
        val referer = json.optString("referer", "").trim()
        val mime = json.optString("mime", "").trim()
        val itag = json.optString("itag", "").trim()
        val langCode = json.optString("langCode", "").trim()
        val label = json.optString("label", "").trim()
        val isAuto = json.optBoolean("isAuto", false)
        val qualityLabel = json.optString("qualityLabel", "").trim()
        val width = json.optInt("width", 0).coerceAtLeast(0)
        val height = json.optInt("height", 0).coerceAtLeast(0)
        val fps = json.optInt("fps", 0).coerceAtLeast(0)
        val bitrateBps = json.optLong("bitrateBps", 0L).coerceAtLeast(0L)
        val codec = json.optString("codec", "").trim()
        val durationSec = json.optDouble("durationSec", 0.0).let { if (it.isFinite() && it > 0.0) it else 0.0 }
        val acceptRanges = json.optBoolean("acceptRanges", false)
        val extTabKey = json.optInt("tabId", -1).takeIf { it >= 0 }?.let { "ext:$it" }.orEmpty()
        val contentLength = json.optLong("contentLength", 0L).coerceAtLeast(0L)
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val hdrsObj = json.optJSONObject("headers")
        val capturedHeaders = parseHeaderMap(hdrsObj)
        val activeTopUrl = _state.value.pageUrl.ifBlank { pageUrl }
        val resolvedPageUrl = if (pageUrl.startsWith("http://", true) || pageUrl.startsWith("https://", true)) pageUrl else activeTopUrl
        val activePrivate = findActiveTab()?.content?.private ?: _state.value.isPrivate
        val bucketKey = buildBucketKey(resolvedPageUrl, activePrivate, extTabKey)

        var recordedHeadersUrl = ""
        var recordedHeaders: Map<String, String> = emptyMap()
        synchronized(streamLock) {
            val bucket = sniffBuckets.getOrPut(bucketKey) { PageSniffBucket(isPrivate = activePrivate) }
            if (kind == "subtitle") {
                val prevSub = bucket.subtitles[url]
                val mergedSubHeaders = (prevSub?.headers.orEmpty()) + capturedHeaders
                val subItem = UhDetectedSubtitle(
                    url = url,
                    langCode = langCode.ifBlank { prevSub?.langCode.orEmpty() },
                    label = label.ifBlank { prevSub?.label.orEmpty() },
                    isAuto = isAuto || (prevSub?.isAuto == true),
                    mime = mime.ifBlank { prevSub?.mime.orEmpty() },
                    pageUrl = resolvedPageUrl.ifBlank { prevSub?.pageUrl.orEmpty() },
                    referer = referer.ifBlank { prevSub?.referer.orEmpty() }.ifBlank { resolvedPageUrl },
                    headers = mergedSubHeaders,
                    tabId = extTabKey.ifBlank { prevSub?.tabId.orEmpty() },
                    isPrivate = activePrivate || (prevSub?.isPrivate == true),
                )
                bucket.subtitles.remove(url)
                bucket.subtitles[url] = subItem
                trimMapHead(bucket.subtitles, MAX_SUBS_PER_BUCKET)
                if (mergedSubHeaders.isNotEmpty()) {
                    recordedHeadersUrl = url
                    recordedHeaders = mergedSubHeaders
                }
            } else {
                val prev = bucket.streams[url]
                val mergedHeaders = (prev?.headers.orEmpty()) + capturedHeaders
                val resolvedMime = mime.ifBlank { prev?.mime.orEmpty() }
                val resolvedKind = when {
                    kind.isNotBlank() -> kind
                    resolvedMime.startsWith("audio/", ignoreCase = true) -> "audio"
                    else -> prev?.kind ?: "video"
                }
                val item = UhDetectedStream(
                    url = url,
                    kind = resolvedKind,
                    tabId = extTabKey.ifBlank { prev?.tabId.orEmpty() },
                    pageUrl = resolvedPageUrl.ifBlank { prev?.pageUrl.orEmpty() },
                    referer = referer.ifBlank { prev?.referer.orEmpty() }.ifBlank { resolvedPageUrl },
                    mime = resolvedMime,
                    itag = itag.ifBlank { prev?.itag.orEmpty() },
                    contentLength = maxOf(prev?.contentLength ?: 0L, contentLength),
                    headers = mergedHeaders,
                    isPrivate = activePrivate || (prev?.isPrivate == true),
                    qualityLabel = qualityLabel.ifBlank { prev?.qualityLabel.orEmpty() },
                    width = maxOf(prev?.width ?: 0, width),
                    height = maxOf(prev?.height ?: 0, height),
                    fps = maxOf(prev?.fps ?: 0, fps),
                    bitrateBps = maxOf(prev?.bitrateBps ?: 0L, bitrateBps),
                    codec = codec.ifBlank { prev?.codec.orEmpty() },
                    langCode = langCode.ifBlank { prev?.langCode.orEmpty() },
                    label = label.ifBlank { prev?.label.orEmpty() },
                    isAudioOnly = resolvedKind == "audio" || (prev?.isAudioOnly == true),
                    isVideoOnly = (prev?.isVideoOnly == true),
                    durationSec = maxOf(prev?.durationSec ?: 0.0, durationSec),
                    acceptRanges = acceptRanges || (prev?.acceptRanges == true),
                )
                bucket.streams.remove(url)
                bucket.streams[url] = item
                trimMapHead(bucket.streams, MAX_STREAMS_PER_BUCKET)
                if (mergedHeaders.isNotEmpty()) {
                    recordedHeadersUrl = url
                    recordedHeaders = mergedHeaders
                }
            }
        }
        if (recordedHeadersUrl.isNotBlank() && recordedHeaders.isNotEmpty() && !activePrivate) {
            UhMediaStreamDownloader.recordCapturedHeaders(recordedHeadersUrl, recordedHeaders)
        }
        refreshActiveSnapshotSniffedLists()
    }

    fun onWebMediaSniffBundle(json: JSONObject) {
        val pageUrl = json.optString("pageUrl", "").trim()
        val referer = json.optString("referer", "").trim()
        val extTabKey = json.optInt("tabId", -1).takeIf { it >= 0 }?.let { "ext:$it" }.orEmpty()
        val resolvedPageUrl = if (pageUrl.startsWith("http://", true) || pageUrl.startsWith("https://", true)) {
            pageUrl
        } else {
            _state.value.pageUrl
        }
        if (resolvedPageUrl.isBlank()) return
        val activePrivate = findActiveTab()?.content?.private ?: _state.value.isPrivate
        val bucketKey = buildBucketKey(resolvedPageUrl, activePrivate, extTabKey)
        val hdrPairs = ArrayList<Pair<String, Map<String, String>>>()

        synchronized(streamLock) {
            val bucket = sniffBuckets.getOrPut(bucketKey) { PageSniffBucket(isPrivate = activePrivate) }
            val streamsArr = json.optJSONArray("streams")
            if (streamsArr != null) {
                for (i in 0 until streamsArr.length().coerceAtMost(80)) {
                    val s = streamsArr.optJSONObject(i) ?: continue
                    val u = s.optString("url", "").trim()
                    if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) continue
                    val prev = bucket.streams[u]
                    val hdrs = parseHeaderMap(s.optJSONObject("headers"))
                    val mergedHeaders = (prev?.headers.orEmpty()) + hdrs
                    val k = s.optString("kind", "").trim().lowercase().ifBlank { prev?.kind ?: "video" }
                    val mimeVal = s.optString("mime", "").trim().ifBlank { prev?.mime.orEmpty() }
                    val item = UhDetectedStream(
                        url = u,
                        kind = k,
                        tabId = extTabKey.ifBlank { prev?.tabId.orEmpty() },
                        pageUrl = resolvedPageUrl,
                        referer = referer.ifBlank { prev?.referer.orEmpty() }.ifBlank { resolvedPageUrl },
                        mime = mimeVal,
                        itag = s.optString("itag", "").trim().ifBlank { prev?.itag.orEmpty() },
                        contentLength = maxOf(prev?.contentLength ?: 0L, s.optLong("contentLength", 0L).coerceAtLeast(0L)),
                        headers = mergedHeaders,
                        isPrivate = activePrivate || (prev?.isPrivate == true),
                        qualityLabel = s.optString("qualityLabel", "").trim().ifBlank { prev?.qualityLabel.orEmpty() },
                        width = maxOf(prev?.width ?: 0, s.optInt("width", 0).coerceAtLeast(0)),
                        height = maxOf(prev?.height ?: 0, s.optInt("height", 0).coerceAtLeast(0)),
                        fps = maxOf(prev?.fps ?: 0, s.optInt("fps", 0).coerceAtLeast(0)),
                        bitrateBps = maxOf(prev?.bitrateBps ?: 0L, s.optLong("bitrateBps", 0L).coerceAtLeast(0L)),
                        codec = s.optString("codec", "").trim().ifBlank { prev?.codec.orEmpty() },
                        langCode = s.optString("langCode", "").trim().ifBlank { prev?.langCode.orEmpty() },
                        label = s.optString("label", "").trim().ifBlank { prev?.label.orEmpty() },
                        isAudioOnly = s.optBoolean("isAudioOnly", k == "audio") || (prev?.isAudioOnly == true),
                        isVideoOnly = s.optBoolean("isVideoOnly", false) || (prev?.isVideoOnly == true),
                        durationSec = maxOf(
                            prev?.durationSec ?: 0.0,
                            s.optDouble("durationSec", 0.0).let { if (it.isFinite() && it > 0.0) it else 0.0 },
                        ),
                        acceptRanges = s.optBoolean("acceptRanges", false) || (prev?.acceptRanges == true),
                    )
                    bucket.streams.remove(u)
                    bucket.streams[u] = item
                    trimMapHead(bucket.streams, MAX_STREAMS_PER_BUCKET)
                    if (mergedHeaders.isNotEmpty() && !activePrivate) hdrPairs.add(u to mergedHeaders)
                }
            }
            val subsArr = json.optJSONArray("subtitles")
            if (subsArr != null) {
                for (i in 0 until subsArr.length().coerceAtMost(120)) {
                    val sub = subsArr.optJSONObject(i) ?: continue
                    val u = sub.optString("url", "").trim()
                    if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) continue
                    val prevSub = bucket.subtitles[u]
                    val hdrs = parseHeaderMap(sub.optJSONObject("headers"))
                    val mergedHeaders = (prevSub?.headers.orEmpty()) + hdrs
                    val subItem = UhDetectedSubtitle(
                        url = u,
                        langCode = sub.optString("langCode", "").trim().ifBlank { prevSub?.langCode.orEmpty() },
                        label = sub.optString("label", "").trim().ifBlank { prevSub?.label.orEmpty() },
                        isAuto = sub.optBoolean("isAuto", false) || (prevSub?.isAuto == true),
                        mime = sub.optString("mime", "").trim().ifBlank { prevSub?.mime.orEmpty() },
                        pageUrl = resolvedPageUrl,
                        referer = referer.ifBlank { prevSub?.referer.orEmpty() }.ifBlank { resolvedPageUrl },
                        headers = mergedHeaders,
                        tabId = extTabKey.ifBlank { prevSub?.tabId.orEmpty() },
                        isPrivate = activePrivate || (prevSub?.isPrivate == true),
                    )
                    bucket.subtitles.remove(u)
                    bucket.subtitles[u] = subItem
                    trimMapHead(bucket.subtitles, MAX_SUBS_PER_BUCKET)
                    if (mergedHeaders.isNotEmpty() && !activePrivate) hdrPairs.add(u to mergedHeaders)
                }
            }
        }
        hdrPairs.forEach { (u, h) -> UhMediaStreamDownloader.recordCapturedHeaders(u, h) }
        refreshActiveSnapshotSniffedLists()
    }

    fun clearPrivateSniffedMedia() {
        synchronized(streamLock) {
            val it = sniffBuckets.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value.isPrivate || entry.key.startsWith("P|")) {
                    it.remove()
                }
            }
        }
        if (_state.value.isPrivate) {
            _state.update {
                it.copy(
                    detectedStreams = emptyList(),
                    detectedSubtitles = emptyList(),
                    detectedSubtitleTracks = emptyList(),
                )
            }
        }
    }

    private fun refreshActiveSnapshotSniffedLists() {
        if (nativeBridge != null || !_state.value.isActive) return
        val cur = _state.value
        val (streams, subTracks) = snapshotDetectedLists(cur.pageUrl, cur.isPrivate)
        _state.update {
            it.copy(
                detectedStreams = streams,
                detectedSubtitles = subTracks.map { s -> s.url },
                detectedSubtitleTracks = subTracks,
            )
        }
    }

    private fun parseHeaderMap(hdrsObj: JSONObject?): Map<String, String> {
        if (hdrsObj == null) return emptyMap()
        return buildMap {
            val keys = hdrsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = hdrsObj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
            }
        }
    }

    private fun <V> trimMapHead(map: LinkedHashMap<String, V>, maxEntries: Int) {
        while (map.size > maxEntries) {
            val firstKey = map.keys.firstOrNull() ?: break
            map.remove(firstKey)
        }
    }

    private fun buildBucketKey(pageUrl: String, isPrivate: Boolean, extTabKey: String): String {
        val priv = if (isPrivate) "P" else "N"
        val key = canonicalPageKey(pageUrl)
        return when {
            key.isNotBlank() -> "$priv|$key"
            extTabKey.isNotBlank() -> "$priv|tab:$extTabKey"
            else -> "$priv|default"
        }
    }

    private fun buildFrameCacheKey(extTabId: Int, frameId: Int, frameToken: String, pageUrl: String): String {
        val tok = frameToken.ifBlank { pageUrl.substringBefore('#').takeLast(32) }.ifBlank { "default" }
        return "$extTabId:$frameId:$tok"
    }

    private fun pruneFrameCachesLocked(nowMs: Long, validTabIds: Set<String>?) {
        val it = frameWebCaches.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            val tabGone = validTabIds != null && entry.androidTabId.isNotBlank() && entry.androidTabId !in validTabIds
            val staleIdle = !entry.playing && !entry.audioOnly && (nowMs - entry.lastUpdateMs) > 45_000L
            if (tabGone || staleIdle) {
                it.remove()
            }
        }
    }

    private fun scoreWebCache(c: WebMediaCache, nowMs: Long): Long {
        var score = 0L
        if (c.playing) score += 10_000_000L
        val interactedAgoMs = if (c.interactedAtMs > 0L) (nowMs - c.interactedAtMs).coerceAtLeast(0L) else Long.MAX_VALUE
        if (interactedAgoMs <= 12_000L) score += 3_000_000L
        if (c.isDocumentFullscreen || c.audioOnly) score += 2_000_000L
        if (c.hasVideo && c.videoReady) score += 1_000_000L
        else if (c.hasVideo) score += 250_000L
        if (c.hasUserStartedPlayback) score += 100_000L
        val rectArea = c.videoRect?.let {
            (((it.right - it.left).coerceAtLeast(0f) * (it.bottom - it.top).coerceAtLeast(0f)) * 10_000f).toLong()
        } ?: 0L
        val dimArea = ((c.videoWidth.toLong() * c.videoHeight.toLong()) / 100L).coerceAtMost(30_000L)
        score += rectArea + dimArea
        if (!c.hasUserStartedPlayback && c.muted && (rectArea < 300L || (c.videoWidth in 1 until 160 && c.videoHeight in 1 until 120))) {
            score -= 6_000_000L
        }
        if (c.interactedAtMs > 0L) score += 5_000L
        return score
    }

    private fun selectBestWebCacheLocked(tab: TabSessionState?, extTabId: Int = -1): WebMediaCache? {
        val nowMs = System.currentTimeMillis()
        var best: WebMediaCache? = null
        var bestScore = Long.MIN_VALUE
        var bestUpdatedAt = -1L
        val tabUrl = tab?.content?.url.orEmpty()
        for (c in frameWebCaches.values) {
            if (!c.playing && !c.audioOnly && (nowMs - c.lastUpdateMs) > 30_000L) continue
            val matchesTab = when {
                tab != null && c.androidTabId.isNotBlank() -> c.androidTabId == tab.id
                extTabId >= 0 && c.extTabId >= 0 -> c.extTabId == extTabId
                tab != null && tabUrl.isNotBlank() && c.topPageUrl.isNotBlank() ->
                    UhMediaMetadataHelper.samePageUrl(c.topPageUrl, tabUrl)
                else -> true
            }
            if (!matchesTab) continue
            val s = scoreWebCache(c, nowMs)
            if (s > bestScore || (s == bestScore && c.lastUpdateMs > bestUpdatedAt)) {
                best = c
                bestScore = s
                bestUpdatedAt = c.lastUpdateMs
            }
        }
        return best
    }

    private fun resolveTabForWebState(
        extTabId: Int,
        topPageUrl: String,
        pageUrl: String,
        tabActive: Boolean,
        isPrivate: Boolean,
    ): TabSessionState? {
        val st = storeRef?.state ?: return null
        val selected = st.selectedTab
        val urlCandidates = listOf(topPageUrl, pageUrl).filter { it.isNotBlank() }
        if (selected != null && tabActive && selected.content.private == isPrivate) {
            if (topPageUrl.isBlank() ||
                UhMediaMetadataHelper.samePageUrl(selected.content.url, topPageUrl) ||
                UhMediaMetadataHelper.sameHost(selected.content.url, topPageUrl)
            ) {
                return selected
            }
        }
        for (u in urlCandidates) {
            st.tabs.firstOrNull {
                it.content.private == isPrivate && UhMediaMetadataHelper.samePageUrl(it.content.url, u)
            }?.let { return it }
        }
        if (tabActive && selected != null && selected.content.private == isPrivate) {
            return selected
        }
        if (extTabId >= 0) {
            val mappedId = synchronized(frameCacheLock) {
                frameWebCaches.values.firstOrNull { it.extTabId == extTabId && it.androidTabId.isNotBlank() }?.androidTabId
            }
            if (!mappedId.isNullOrBlank()) {
                st.tabs.firstOrNull { it.id == mappedId }?.let { return it }
            }
        }
        return findActiveTab() ?: selected
    }

    fun onWebMediaState(json: JSONObject) {
        if (nativeBridge != null) return
        val extTabId = json.optInt("tabId", -1)
        val frameId = json.optInt("frameId", 0)
        val frameToken = json.optString("frameToken", "").trim()
        val isTopFrame = json.optBoolean("isTopFrame", frameId == 0)
        val tabActive = json.optBoolean("tabActive", true)
        val msgPrivate = json.optBoolean("isPrivate", false)
        val pageUrl = json.optString("pageUrl", "").trim()
        val topPageUrl = json.optString("topPageUrl", "").trim()
        val frameKey = buildFrameCacheKey(extTabId, frameId, frameToken, pageUrl)
        val targetTab = resolveTabForWebState(extTabId, topPageUrl, pageUrl, tabActive, msgPrivate)
        val nowMs = System.currentTimeMillis()

        val active = json.optBoolean("active", true)
        if (!active) {
            val remaining = synchronized(frameCacheLock) {
                frameWebCaches.remove(frameKey)
                if (frameToken.isBlank() && extTabId >= 0) {
                    val prefix = "$extTabId:$frameId:"
                    val keysToRemove = frameWebCaches.keys.filter { it.startsWith(prefix) }
                    keysToRemove.forEach { frameWebCaches.remove(it) }
                }
                pruneFrameCachesLocked(nowMs, storeRef?.state?.tabs?.map { it.id }?.toSet())
                selectBestWebCacheLocked(targetTab ?: findActiveTab(), extTabId)
            }
            if (remaining != null) {
                webCache = remaining
                val tab = targetTab ?: findActiveTab()
                if (tab != null) {
                    if (tab.mediaSessionState != null) reconcileFromTab(tab) else reconcileFromWebOnly(tab)
                }
                return
            }
            val currentOwnerTabId = _state.value.tabId
            val targetMatchesCurrent = targetTab == null ||
                currentOwnerTabId.isBlank() ||
                targetTab.id == currentOwnerTabId
            if (!targetMatchesCurrent) {
                return
            }
            webCache = WebMediaCache()
            appContext?.let { syncEngineBackgroundAudioLock(it, false) }
            val tab = targetTab ?: findActiveTab()
            val geckoPlaying = tab?.mediaSessionState?.playbackState == MediaSession.PlaybackState.PLAYING
            if (!geckoPlaying) {
                clearMediaState()
            } else if (tab != null) {
                reconcileFromTab(tab)
            }
            return
        }

        val durSec = json.optDouble("durationSec", 0.0)
        val posSec = json.optDouble("positionSec", 0.0)
        val rate = json.optDouble("playbackRate", 1.0).toFloat().let { if (it.isFinite() && it > 0f) it.coerceIn(0.25f, 4f) else 1f }
        val rectJson = json.optJSONObject("videoRect")
        val rect = rectJson?.let {
            NormalizedVideoRect(
                left = it.optDouble("left", 0.0).toFloat().coerceIn(0f, 1f),
                top = it.optDouble("top", 0.0).toFloat().coerceIn(0f, 1f),
                right = it.optDouble("right", 1.0).toFloat().coerceIn(0f, 1f),
                bottom = it.optDouble("bottom", 1.0).toFloat().coerceIn(0f, 1f),
            )
        }
        val streamUrl = json.optString("streamUrl", "").trim()
        if (streamUrl.startsWith("http://", true) || streamUrl.startsWith("https://", true)) {
            val kind = if (streamUrl.contains(".m3u8", true)) "hls" else if (streamUrl.contains(".mpd", true)) "dash" else "video"
            onWebMediaStreamDetected(
                JSONObject()
                    .put("url", streamUrl)
                    .put("kind", kind)
                    .put("tabId", extTabId)
                    .put("pageUrl", topPageUrl.ifBlank { pageUrl })
                    .put("referer", pageUrl.ifBlank { topPageUrl }),
            )
        }
        val incomingPlaying = json.optBoolean("playing", false)
        val prevFrameCache = synchronized(frameCacheLock) { frameWebCaches[frameKey] }
        val incomingStarted = json.optBoolean("hasUserStartedPlayback", false) || incomingPlaying
        val opt = optimisticPlayState
        if (opt != null && opt == incomingPlaying) {
            optimisticPlayState = null
        }
        val rawIncomingSubs = parseTrackArray(json.optJSONArray("subtitles"), defaultKind = "subtitles")
        val subOptIdx = optimisticSubTrackIdx
        val subOptFresh = subOptIdx != null && (nowMs - optimisticSubTrackAtMs) < 1600L
        val incomingSubs = if (subOptFresh && rawIncomingSubs.isNotEmpty()) {
            val idxVal = subOptIdx ?: -1
            val matchesOpt = if (idxVal < 0) rawIncomingSubs.none { it.active } else rawIncomingSubs.any { it.index == idxVal && it.active }
            if (matchesOpt) {
                optimisticSubTrackIdx = null
                rawIncomingSubs
            } else {
                rawIncomingSubs.map { it.copy(active = idxVal >= 0 && it.index == idxVal) }
            }
        } else {
            if (!subOptFresh) optimisticSubTrackIdx = null
            rawIncomingSubs
        }
        val incomingEntry = WebMediaCache(
            extTabId = extTabId,
            frameId = frameId,
            frameToken = frameToken,
            androidTabId = targetTab?.id.orEmpty(),
            isTopFrame = isTopFrame,
            title = json.optString("title", "").trim(),
            artist = json.optString("artist", "").trim(),
            artworkUrl = json.optString("artworkUrl", "").trim(),
            pageUrl = pageUrl,
            topPageUrl = topPageUrl,
            streamUrl = streamUrl,
            playing = incomingPlaying,
            buffering = json.optBoolean("buffering", false),
            errorMessage = json.optString("error", "").trim(),
            hasUserStartedPlayback = incomingStarted || (prevFrameCache?.hasUserStartedPlayback == true),
            muted = json.optBoolean("muted", false),
            audioOnly = json.optBoolean("audioOnly", false),
            isScrolling = json.optBoolean("isScrolling", false),
            interactedAtMs = json.optLong("interactedAtMs", 0L).coerceAtLeast(0L),
            playbackRate = rate,
            aspectMode = normalizeAspectMode(json.optString("aspectMode", "fit")),
            audioBoostPercent = json.optInt("audioBoostPercent", 100).coerceIn(100, 200),
            audioBoostSupported = json.optBoolean("audioBoostSupported", true),
            hasVideo = json.optBoolean("hasVideo", false),
            videoReady = json.optBoolean("videoReady", json.optBoolean("hasVideo", false)),
            videoInViewport = json.optBoolean("videoInViewport", true),
            isDocumentFullscreen = json.optBoolean("isDocumentFullscreen", false),
            playerControlsVisible = json.optBoolean("playerControlsVisible", true),
            videoRect = rect,
            durationMs = if (durSec.isFinite() && durSec > 0.0) (durSec * 1000.0).toLong() else 0L,
            positionMs = if (posSec.isFinite() && posSec >= 0.0) (posSec * 1000.0).toLong() else 0L,
            videoWidth = json.optInt("videoWidth", 0).coerceAtLeast(0),
            videoHeight = json.optInt("videoHeight", 0).coerceAtLeast(0),
            subtitles = incomingSubs,
            audioTracks = parseTrackArray(json.optJSONArray("audioTracks"), defaultKind = "audio"),
            lastUpdateMs = nowMs,
        )

        val selectedForTab = synchronized(frameCacheLock) {
            frameWebCaches.remove(frameKey)
            frameWebCaches[frameKey] = incomingEntry
            pruneFrameCachesLocked(nowMs, storeRef?.state?.tabs?.map { it.id }?.toSet())
            selectBestWebCacheLocked(targetTab, extTabId) ?: incomingEntry
        }
        webCache = selectedForTab

        val tab = targetTab ?: findActiveTab() ?: storeRef?.state?.selectedTab
        if (tab != null) {
            val shouldFocusTab = tabActive ||
                activeTabId.isBlank() ||
                activeTabId == tab.id ||
                !_state.value.isActive ||
                (!_state.value.isPlaying && selectedForTab.playing)
            if (!shouldFocusTab) return
            activeTabId = tab.id
            val hostUrl = tab.content.url.ifBlank { topPageUrl }.ifBlank { pageUrl }
            maybeApplySavedWebVideoPrefs(tab, hostUrl)
            if (webCache.hasVideo) {
                appContext?.let { ctx ->
                    val hasActiveDl = storeRef?.state?.downloads?.values?.any {
                        it.status == DownloadState.Status.DOWNLOADING || it.status == DownloadState.Status.INITIATED
                    } == true
                    UhMediaDownloaderSessionStore.scheduleBackgroundPrescanIfEligible(
                        context = ctx,
                        pageUrl = hostUrl,
                        pageTitle = webCache.title.ifBlank { tab.content.title },
                        isPrivate = tab.content.private,
                        hasVideoHint = true,
                        hasActiveDownloads = hasActiveDl,
                    )
                }
            }
            if (tab.mediaSessionState != null) {
                reconcileFromTab(tab)
            } else {
                reconcileFromWebOnly(tab)
            }
        }
    }

    private fun maybeApplySavedWebVideoPrefs(tab: TabSessionState, pageUrl: String) {
        val ctx = appContext ?: return
        if (!webCache.hasVideo) return
        val host = UhWebVideoPrefs.normalizeHost(pageUrl)
        if (host.isBlank()) return
        val sessionKey = "${tab.id}|$host|${webCache.streamUrl.ifBlank { pageUrl }}"
        if (lastAppliedPrefSessionKey == sessionKey) return
        lastAppliedPrefSessionKey = sessionKey

        val savedRate = UhWebVideoPrefs.resolveSpeed(ctx, host, tab.content.private)
        val savedAspect = UhWebVideoPrefs.resolveAspect(ctx, host, tab.content.private)
        if (kotlin.math.abs(savedRate - webCache.playbackRate) >= 0.05f) {
            webCache = webCache.copy(playbackRate = savedRate)
            GeckoWebExtensionBridge.sendMediaControlAction("SET_RATE", rate = savedRate)
        }
        if (savedAspect != webCache.aspectMode) {
            webCache = webCache.copy(aspectMode = savedAspect)
            GeckoWebExtensionBridge.sendMediaControlAction("SET_ASPECT", aspectMode = savedAspect)
        }
    }

    private fun parseTrackArray(arr: org.json.JSONArray?, defaultKind: String): List<UhMediaTrack> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<UhMediaTrack>(arr.length().coerceAtMost(64))
        for (i in 0 until arr.length().coerceAtMost(64)) {
            val obj = arr.optJSONObject(i) ?: continue
            val idx = obj.optInt("index", i)
            val label = obj.optString("label", "").trim().ifBlank { "Track ${idx + 1}" }
            out.add(
                UhMediaTrack(
                    index = idx,
                    label = label,
                    language = obj.optString("language", "").trim(),
                    kind = obj.optString("kind", defaultKind).trim().ifBlank { defaultKind },
                    active = obj.optBoolean("active", false),
                )
            )
        }
        return out
    }

    private fun reconcileFromTab(tab: TabSessionState) {
        if (tab.mediaSessionState?.playbackState == MediaSession.PlaybackState.PAUSED &&
            (optimisticPlayState != true || (System.currentTimeMillis() - optimisticPlayAtMs) > 900L)
        ) {
            optimisticPlayState = null
            if (webCache.playing) {
                webCache = webCache.copy(playing = false)
            }
        }
        val (streams, subTracks) = snapshotDetectedLists(tab.content.url.ifBlank { webCache.pageUrl }, tab.content.private)
        val snapshot = UhMediaStateReconciler.buildSnapshotFromTab(
            tab = tab,
            web = webCache,
            detectedStreams = streams,
            detectedSubtitles = subTracks.map { it.url },
            detectedSubtitleTracks = subTracks,
            geckoArtworkBitmap = geckoArtworkBitmap,
            geckoArtworkKey = geckoArtworkKey,
            ioScope = ioScope,
            optimisticPlayState = optimisticPlayState,
            optimisticAtMs = optimisticPlayAtMs,
            onNewArtworkKey = { artKey ->
                geckoArtworkKey = artKey
                geckoArtworkBitmap = null
            },
            onGeckoArtworkLoaded = { artKey, bmp ->
                if (geckoArtworkKey == artKey && nativeBridge == null) {
                    geckoArtworkBitmap = bmp
                    updateArtworkInState(bmp)
                }
            },
            onFetchWebArtwork = ::fetchArtworkAsync,
        )
        if (snapshot == null) {
            clearMediaState()
        } else {
            publishSnapshot(snapshot)
        }
    }

    private fun reconcileFromWebOnly(tab: TabSessionState) {
        val (streams, subTracks) = snapshotDetectedLists(tab.content.url.ifBlank { webCache.pageUrl }, tab.content.private)
        publishSnapshot(
            UhMediaStateReconciler.buildSnapshotFromWebOnly(
                tab = tab,
                web = webCache,
                detectedStreams = streams,
                detectedSubtitles = subTracks.map { it.url },
                detectedSubtitleTracks = subTracks,
                onFetchWebArtwork = ::fetchArtworkAsync,
            ),
        )
    }

    fun findCapturedStreamsForPage(pageUrl: String, isPrivate: Boolean): List<UhDetectedStream> {
        return snapshotDetectedLists(pageUrl, isPrivate).first
    }

    fun findCapturedSubtitlesForPage(pageUrl: String, isPrivate: Boolean): List<UhDetectedSubtitle> {
        return snapshotDetectedLists(pageUrl, isPrivate).second
    }

    private fun snapshotDetectedLists(
        pageUrl: String,
        isPrivate: Boolean,
    ): Pair<List<UhDetectedStream>, List<UhDetectedSubtitle>> {
        val targetKey = canonicalPageKey(pageUrl)
        val targetHost = extractHostSafe(pageUrl)
        if (targetKey.isBlank() && targetHost.isBlank()) return emptyList<UhDetectedStream>() to emptyList()
        return synchronized(streamLock) {
            val streamOut = LinkedHashMap<String, UhDetectedStream>()
            val subOut = LinkedHashMap<String, UhDetectedSubtitle>()
            val primaryPrefix = if (isPrivate) "P|" else "N|"
            val exactBucketKey = if (targetKey.isNotBlank()) "$primaryPrefix$targetKey" else ""
            sniffBuckets[exactBucketKey]?.let { b ->
                if (isPrivate || !b.isPrivate) {
                    b.streams.values.forEach { if (isPrivate || !it.isPrivate) streamOut[it.url] = it }
                    b.subtitles.values.forEach { if (isPrivate || !it.isPrivate) subOut[it.url] = it }
                }
            }
            if (!isPrivate && streamOut.isEmpty() && subOut.isEmpty() && targetHost.isNotBlank()) {
                for (b in sniffBuckets.values) {
                    if (b.isPrivate) continue
                    for (s in b.streams.values) {
                        if (!s.isPrivate && (canonicalPageKey(s.pageUrl) == targetKey || (targetKey.isBlank() && extractHostSafe(s.pageUrl) == targetHost))) {
                            streamOut[s.url] = s
                        }
                    }
                    for (sub in b.subtitles.values) {
                        if (!sub.isPrivate && (canonicalPageKey(sub.pageUrl) == targetKey || (targetKey.isBlank() && extractHostSafe(sub.pageUrl) == targetHost))) {
                            subOut[sub.url] = sub
                        }
                    }
                }
            }
            streamOut.values.toList() to subOut.values.toList()
        }
    }

    private fun canonicalPageKey(url: String): String {
        val raw = url.trim().substringBefore('#').trimEnd('/')
        if (raw.isBlank()) return ""
        return runCatching {
            val u = java.net.URI(raw)
            val host = u.host.orEmpty().lowercase()
                .removePrefix("www.")
                .removePrefix("m.")
            val path = u.rawPath.orEmpty().trimEnd('/')
            val query = u.rawQuery.orEmpty()
            buildString {
                append(host)
                append(path)
                if (query.isNotBlank()) append('?').append(query)
            }
        }.getOrDefault(raw)
    }

    private fun extractHostSafe(url: String): String {
        if (url.isBlank()) return ""
        return runCatching {
            java.net.URI(url).host.orEmpty().lowercase()
                .removePrefix("www.")
                .removePrefix("m.")
        }.getOrDefault("")
    }

    private fun publishSnapshot(snapshot: UhMediaSnapshot) {
        val normalized = if (snapshot.isInPipMode == pipActiveFlag) {
            snapshot
        } else {
            snapshot.copy(isInPipMode = pipActiveFlag)
        }
        val mediaKey = "${normalized.tabId}|${normalized.streamUrl.ifBlank { normalized.pageUrl }}"
        if (normalized.isPlaying || normalized.isBuffering || normalized.isInPipMode ||
            (mediaKey.isNotBlank() && dismissedMediaKey.isNotBlank() && mediaKey != dismissedMediaKey)
        ) {
            notificationDismissedByUser = false
            dismissedMediaKey = ""
        }
        _state.value = normalized
        // Never post a media notification for decorative/paused elements (e.g. Wikipedia)
        // until the user has actually started playback or entered native player / PiP,
        // and never resurrect a paused notification after the user swiped it away.
        val suppressedAfterSwipe = notificationDismissedByUser &&
            !normalized.isPlaying &&
            !normalized.isBuffering &&
            !normalized.isInPipMode
        val notificationEligible = !suppressedAfterSwipe && (
            normalized.isPlaying ||
                normalized.hasUserStartedPlayback ||
                normalized.audioOnly ||
                normalized.isNativePlayer ||
                normalized.isInPipMode
            )
        if (!notificationEligible) {
            if (UhMediaSessionService.isRunning) {
                appContext?.let { ctx ->
                    try { ctx.stopService(Intent(ctx, UhMediaSessionService::class.java)) } catch (_: Exception) {}
                }
            }
            return
        }
        // When the service is already running, its live StateFlow collector renders the
        // updated notification immediately without risking Android 12+ background startService errors.
        if (UhMediaSessionService.isRunning) return
        val useForegroundStart = normalized.isPlaying ||
            normalized.isBuffering ||
            normalized.audioOnly ||
            normalized.isInPipMode
        if (!useForegroundStart) {
            // Never call bare ctx.startService(...) from potentially backgrounded state when media is already paused.
            return
        }
        val ctx = appContext ?: return
        try {
            val intent = Intent(ctx, UhMediaSessionService::class.java).apply {
                action = UhMediaSessionService.ACTION_SYNC_STATE
                putExtra(UhMediaSessionService.EXTRA_STARTED_IN_FOREGROUND, true)
            }
            safeStartForegroundService(ctx, intent, "media")
        } catch (e: Exception) {
            UHLog.w("media", "Failed starting UhMediaSessionService: ${e.message}")
        }
    }

    private fun updateArtworkInState(bitmap: Bitmap) {
        val cur = _state.value
        if (!cur.isActive || cur.isPrivate || cur.isNativePlayer) return
        _state.update { it.copy(artworkBitmap = bitmap, updatedAtMs = System.currentTimeMillis()) }
    }

    private fun fetchArtworkAsync(url: String) {
        ioScope.launch {
            val bmp = UhMediaMetadataHelper.fetchArtworkSync(url) ?: return@launch
            if (_state.value.artworkUrl == url && nativeBridge == null) {
                updateArtworkInState(bmp)
            }
        }
    }

    private fun clearMediaState() {
        val prevTabId = _state.value.tabId
        val wasActive = _state.value.isActive
        _state.value = UhMediaSnapshot()
        if (nativeBridge == null) {
            synchronized(frameCacheLock) {
                if (prevTabId.isNotBlank()) {
                    val toRemove = frameWebCaches.entries.filter { it.value.androidTabId == prevTabId }.map { it.key }
                    toRemove.forEach { frameWebCaches.remove(it) }
                } else {
                    frameWebCaches.clear()
                }
            }
            activeTabId = ""
            webCache = WebMediaCache()
            geckoArtworkBitmap = null
            geckoArtworkKey = ""
        }
        if (wasActive) {
            val ctx = appContext ?: return
            syncEngineBackgroundAudioLock(ctx, false)
            try {
                ctx.stopService(Intent(ctx, UhMediaSessionService::class.java))
            } catch (_: Exception) {}
        }
    }

    private fun syncEngineBackgroundAudioLock(ctx: Context, audioOnlyActive: Boolean) {
        val uhApp = ctx.applicationContext as? UHApp ?: return
        val applyTask = {
            try {
                val bgPlay = SettingsPrefs.getBool(uhApp, SettingsPrefs.K_BACKGROUND_PLAY, true)
                uhApp.components.engine.settings.suspendMediaWhenInactive = !(bgPlay || audioOnlyActive)
            } catch (_: Exception) {}
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyTask()
        } else {
            mainHandler.post { applyTask() }
        }
    }

    // --- Section: PlaybackCommands ---

    fun play() {
        notificationDismissedByUser = false
        dismissedMediaKey = ""
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationPlay() }
            return
        }
        val now = System.currentTimeMillis()
        optimisticPlayState = true
        optimisticPlayAtMs = now
        webCache = webCache.copy(playing = true, lastUpdateMs = now)
        mainHandler.post { try { findActiveTab()?.mediaSessionState?.controller?.play() } catch (_: Exception) {} }
        GeckoWebExtensionBridge.sendMediaControlAction("PLAY")
        val cur = _state.value
        if (cur.isActive) {
            publishSnapshot(cur.copy(isPlaying = true, updatedAtMs = now))
        }
    }

    fun pause() {
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationPause() }
            return
        }
        val now = System.currentTimeMillis()
        optimisticPlayState = false
        optimisticPlayAtMs = now
        webCache = webCache.copy(playing = false, lastUpdateMs = now)
        mainHandler.post { try { findActiveTab()?.mediaSessionState?.controller?.pause() } catch (_: Exception) {} }
        GeckoWebExtensionBridge.sendMediaControlAction("PAUSE")
        val cur = _state.value
        if (cur.isActive) {
            publishSnapshot(cur.copy(isPlaying = false, updatedAtMs = now))
        }
    }

    fun togglePlayPause() {
        if (_state.value.isPlaying) pause() else play()
    }

    fun seekRelative(deltaSec: Long) {
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationSeekRelative(deltaSec) }
            return
        }
        val cur = _state.value
        val curSec = (cur.positionMs / 1000.0).coerceAtLeast(0.0)
        val durSec = if (cur.durationMs > 0L) cur.durationMs / 1000.0 else Double.MAX_VALUE
        val targetSec = (curSec + deltaSec).coerceIn(0.0, durSec)

        mainHandler.post {
            try { findActiveTab()?.mediaSessionState?.controller?.seekTo(targetSec, fast = false) } catch (_: Exception) {}
        }
        GeckoWebExtensionBridge.sendMediaControlAction("SEEK_RELATIVE", deltaSec = deltaSec.toDouble())
        _state.update { it.copy(positionMs = (targetSec * 1000.0).toLong(), updatedAtMs = System.currentTimeMillis()) }
    }

    fun seekTo(positionMs: Long) {
        val safeMs = positionMs.coerceAtLeast(0L)
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationSeekTo(safeMs) }
            return
        }
        val targetSec = safeMs / 1000.0
        mainHandler.post {
            try { findActiveTab()?.mediaSessionState?.controller?.seekTo(targetSec, fast = false) } catch (_: Exception) {}
        }
        GeckoWebExtensionBridge.sendMediaControlAction("SEEK_TO", positionSec = targetSec)
        _state.update { it.copy(positionMs = safeMs, updatedAtMs = System.currentTimeMillis()) }
    }

    fun nextTrack() {
        if (nativeBridge != null) {
            seekRelative(30L)
            return
        }
        mainHandler.post { try { findActiveTab()?.mediaSessionState?.controller?.nextTrack() } catch (_: Exception) {} }
        GeckoWebExtensionBridge.sendMediaControlAction("NEXT")
    }

    fun previousTrack() {
        if (nativeBridge != null) {
            seekRelative(-30L)
            return
        }
        mainHandler.post { try { findActiveTab()?.mediaSessionState?.controller?.previousTrack() } catch (_: Exception) {} }
        GeckoWebExtensionBridge.sendMediaControlAction("PREV")
    }

    fun onNotificationDismissed(fromPauseSwipe: Boolean) {
        val cur = _state.value
        notificationDismissedByUser = true
        dismissedMediaKey = "${cur.tabId}|${cur.streamUrl.ifBlank { cur.pageUrl }}"
        if (!fromPauseSwipe) {
            stopAndDismiss()
        } else if (UhMediaSessionService.isRunning) {
            appContext?.let { ctx ->
                try { ctx.stopService(Intent(ctx, UhMediaSessionService::class.java)) } catch (_: Exception) {}
            }
        }
    }

    fun stopAndDismiss() {
        val cur = _state.value
        notificationDismissedByUser = true
        dismissedMediaKey = "${cur.tabId}|${cur.streamUrl.ifBlank { cur.pageUrl }}"
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationStop() }
            clearMediaState()
            return
        }
        mainHandler.post {
            try {
                val ctrl = findActiveTab()?.mediaSessionState?.controller
                ctrl?.pause()
                ctrl?.stop()
            } catch (_: Exception) {}
        }
        GeckoWebExtensionBridge.sendMediaControlAction("PAUSE")
        clearMediaState()
    }

    fun toggleFullscreen() {
        GeckoWebExtensionBridge.sendMediaControlAction("TOGGLE_FULLSCREEN")
    }

    fun exitWebFullscreenAndPause() {
        GeckoWebExtensionBridge.sendMediaControlAction("EXIT_FULLSCREEN_AND_PAUSE")
        mainHandler.post {
            try { findActiveTab()?.mediaSessionState?.controller?.pause() } catch (_: Exception) {}
        }
    }

    fun toggleMute() {
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationToggleMute() }
            return
        }
        GeckoWebExtensionBridge.sendMediaControlAction("TOGGLE_MUTE")
        _state.update { it.copy(isMuted = !it.isMuted, updatedAtMs = System.currentTimeMillis()) }
    }

    fun toggleAudioOnly() {
        val next = !_state.value.audioOnly
        if (next) {
            notificationDismissedByUser = false
            dismissedMediaKey = ""
        }
        webCache = webCache.copy(audioOnly = next)
        appContext?.let { syncEngineBackgroundAudioLock(it, next) }
        GeckoWebExtensionBridge.sendMediaControlAction(if (next) "TOGGLE_AUDIO_ONLY" else "EXIT_AUDIO_ONLY")
        val cur = _state.value
        publishSnapshot(cur.copy(audioOnly = next, updatedAtMs = System.currentTimeMillis()))
    }

    fun exitAudioOnly() {
        webCache = webCache.copy(audioOnly = false)
        appContext?.let { syncEngineBackgroundAudioLock(it, false) }
        GeckoWebExtensionBridge.sendMediaControlAction("EXIT_AUDIO_ONLY")
        val cur = _state.value
        publishSnapshot(cur.copy(audioOnly = false, updatedAtMs = System.currentTimeMillis()))
    }

    fun setPlaybackRate(rate: Float, persistPreference: Boolean = true, applyGlobally: Boolean = false) {
        val safe = rate.coerceIn(0.25f, 3.0f)
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationSetRate(safe) }
            return
        }
        if (persistPreference) {
            val ctx = appContext
            val snap = _state.value
            if (ctx != null) {
                if (applyGlobally && !snap.isPrivate) {
                    UhWebVideoPrefs.setGlobalSpeed(ctx, safe)
                }
                UhWebVideoPrefs.setSiteSpeed(ctx, snap.pageUrl, safe, snap.isPrivate)
            }
        }
        webCache = webCache.copy(playbackRate = safe)
        GeckoWebExtensionBridge.sendMediaControlAction("SET_RATE", rate = safe)
        _state.update { it.copy(playbackRate = safe, updatedAtMs = System.currentTimeMillis()) }
    }

    fun setAspectMode(mode: String, persistPreference: Boolean = true, applyGlobally: Boolean = false) {
        val safe = normalizeAspectMode(mode)
        nativeBridge?.let { b ->
            mainHandler.post { b.onNotificationSetAspect(safe) }
            return
        }
        if (persistPreference) {
            val ctx = appContext
            val snap = _state.value
            if (ctx != null) {
                if (applyGlobally && !snap.isPrivate) {
                    UhWebVideoPrefs.setGlobalAspect(ctx, safe)
                }
                UhWebVideoPrefs.setSiteAspect(ctx, snap.pageUrl, safe, snap.isPrivate)
            }
        }
        webCache = webCache.copy(aspectMode = safe)
        GeckoWebExtensionBridge.sendMediaControlAction("SET_ASPECT", aspectMode = safe)
        _state.update { it.copy(aspectMode = safe, updatedAtMs = System.currentTimeMillis()) }
    }

    fun setWebAudioBoost(percent: Int) {
        val safe = percent.coerceIn(100, 200)
        val snap = _state.value
        if (safe > 100 && !snap.audioBoostSupported) {
            val ctx = appContext
            if (ctx != null) {
                mainHandler.post {
                    android.widget.Toast.makeText(
                        ctx,
                        "Volume boost isn't supported on this cross-origin video",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            return
        }
        webCache = webCache.copy(audioBoostPercent = safe)
        GeckoWebExtensionBridge.sendMediaControlAction("SET_AUDIO_BOOST", boostPercent = safe)
        _state.update { it.copy(audioBoostPercent = safe, updatedAtMs = System.currentTimeMillis()) }
    }

    private fun normalizeAspectMode(raw: String): String = when (raw.trim().lowercase()) {
        "fill", "cover" -> "fill"
        else -> "fit"
    }

    fun selectSubtitleTrack(trackIndex: Int) {
        val now = System.currentTimeMillis()
        optimisticSubTrackIdx = trackIndex
        optimisticSubTrackAtMs = now
        val updatedSubs = _state.value.subtitles.map { it.copy(active = trackIndex >= 0 && it.index == trackIndex) }
        webCache = webCache.copy(subtitles = updatedSubs)
        GeckoWebExtensionBridge.sendMediaControlAction("SELECT_SUBTITLE", trackIndex = trackIndex)
        _state.update { snap ->
            snap.copy(
                subtitles = snap.subtitles.map { it.copy(active = trackIndex >= 0 && it.index == trackIndex) },
                updatedAtMs = now,
            )
        }
    }

    fun setWebSubtitleDelay(delayMs: Int) {
        val safe = delayMs.coerceIn(-5000, 5000)
        GeckoWebExtensionBridge.sendMediaControlAction("SET_SUBTITLE_DELAY", delayMs = safe)
    }

    fun selectAudioTrack(trackIndex: Int) {
        GeckoWebExtensionBridge.sendMediaControlAction("SELECT_AUDIO", trackIndex = trackIndex)
        _state.update { snap ->
            snap.copy(
                audioTracks = snap.audioTracks.map { it.copy(active = it.index == trackIndex) },
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun requestMediaSnapshot() {
        GeckoWebExtensionBridge.sendMediaControlAction("REQUEST_MEDIA_SNAPSHOT")
    }

    fun isTabProtectedFromSleep(tabId: String, ctx: Context): Boolean {
        if (tabId.isBlank()) return false
        val snap = _state.value
        if (!snap.isActive || snap.isNativePlayer || snap.tabId != tabId) return false
        if (snap.isInPipMode || snap.audioOnly) return true
        val bgPlay = SettingsPrefs.getBool(ctx, SettingsPrefs.K_BACKGROUND_PLAY, true)
        return bgPlay && (snap.isPlaying || snap.isBuffering)
    }

    fun shouldKeepSessionActiveInBackground(ctx: Context): Boolean {
        val snap = _state.value
        if (!snap.isActive || snap.isNativePlayer) return false
        if (snap.isInPipMode || snap.audioOnly) return true
        val bgPlay = SettingsPrefs.getBool(ctx, SettingsPrefs.K_BACKGROUND_PLAY, true)
        return bgPlay && (snap.isPlaying || snap.isBuffering)
    }

    fun hasActivePlayingVideo(selectedTab: TabSessionState?, allowPaused: Boolean = false): Boolean =
        UhMediaPipHelper.hasActivePlayingVideo(selectedTab, _state.value, allowPaused = allowPaused)

    fun resolveActiveVideoAspectRatio(): Rational =
        UhMediaPipHelper.resolveActiveVideoAspectRatio(_state.value)

    private fun findActiveTab(): TabSessionState? {
        val st = storeRef?.state ?: return null
        if (activeTabId.isNotBlank()) {
            st.tabs.firstOrNull { it.id == activeTabId }?.let { return it }
        }
        return st.tabs.firstOrNull {
            it.mediaSessionState?.playbackState == MediaSession.PlaybackState.PLAYING
        } ?: st.selectedTab
    }
}
