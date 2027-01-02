package app.harvester.companion.core.downloads

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import app.harvester.companion.UHLog
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// --- Section: LinkProbeModels ---

enum class LinkAssetCategory(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    IMAGE("Images"),
    DOCUMENT("Files"),
}

internal data class DiscoveredDirectAsset(
    val id: String,
    val url: String,
    val fileName: String,
    val ext: String,
    val mime: String,
    val category: LinkAssetCategory,
    val sizeBytes: Long = 0L,
    val refererUrl: String = "",
)

internal data class ProbedLinkCard(
    val id: String,
    val inputUrl: String,
    val resolvedUrl: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String,
    val sourceBadge: String,
    val isPrivate: Boolean,
    val selectedEngineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
    val extractedMedia: UhExtractedMedia? = null,
    val directAssets: List<DiscoveredDirectAsset> = emptyList(),
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

// --- Section: LinkProbeSessionStore ---

/**
 * Coordinates the active UH Downloader scan card, cached in-session probes, smart asset filtering,
 * missing Content-Length size probing, and persistent non-private Recent scan records.
 */
internal object UhMediaDownloaderSessionStore {

    private const val MAX_CARDS = 24
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _cards = MutableStateFlow<List<ProbedLinkCard>>(emptyList())
    val cards: StateFlow<List<ProbedLinkCard>> = _cards.asStateFlow()

    private val _activeCard = MutableStateFlow<ProbedLinkCard?>(null)
    val activeCard: StateFlow<ProbedLinkCard?> = _activeCard.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanningUrl = MutableStateFlow("")
    val scanningUrl: StateFlow<String> = _scanningUrl.asStateFlow()

    @Volatile
    private var activeScanJob: Job? = null

    @Volatile
    private var activeScanId: String = ""

    @Volatile
    private var prescanJob: Job? = null

    @Volatile
    private var lastPrescanUrlKey: String = ""

    private val prescanCooldownMsByKey = ConcurrentHashMap<String, Long>()
    private const val PRESCAN_COOLDOWN_MS = 60_000L

    fun isLikelyMediaPageUrl(url: String): Boolean {
        val clean = url.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return false
        val uri = runCatching { URI(clean) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        val query = uri.rawQuery.orEmpty().lowercase(Locale.ROOT)
        if (host.isBlank()) return false
        if (host == "youtube.com" || host == "youtu.be" || host == "music.youtube.com") {
            return path.startsWith("/watch") ||
                path.startsWith("/shorts/") ||
                path.startsWith("/live/") ||
                path.startsWith("/playlist") ||
                (host == "youtu.be" && path.length > 1) ||
                query.contains("v=") ||
                query.contains("list=")
        }
        return host in setOf(
            "vimeo.com", "player.vimeo.com", "dailymotion.com", "dai.ly",
            "twitch.tv", "clips.twitch.tv", "tiktok.com", "vm.tiktok.com",
            "instagram.com", "facebook.com", "fb.watch", "x.com", "twitter.com",
            "reddit.com", "v.redd.it", "soundcloud.com", "bandcamp.com",
            "bilibili.com", "b23.tv", "rumble.com", "odysee.com", "streamable.com",
        ) && path.length > 1
    }

    fun cancelBackgroundPrescan() {
        prescanJob?.cancel()
        prescanJob = null
        lastPrescanUrlKey = ""
    }

    /**
     * Quietly warms the probe cache in the background when viewing a media page in a non-private tab.
     * Never updates visible UI state, Recent Scans, toasts, or popups until the user explicitly opens UH Downloader.
     */
    fun scheduleBackgroundPrescanIfEligible(
        context: Context,
        pageUrl: String,
        pageTitle: String = "",
        isPrivate: Boolean,
        hasVideoHint: Boolean = false,
        hasActiveDownloads: Boolean = false,
    ) {
        if (isPrivate || hasActiveDownloads) {
            if (isPrivate) cancelBackgroundPrescan()
            return
        }
        val cleanUrl = pageUrl.trim()
        if (!isLikelyMediaPageUrl(cleanUrl) && !(hasVideoHint && cleanUrl.startsWith("http", true))) {
            return
        }
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(cleanUrl)
        if (key.isBlank()) return
        if (UhMediaProbeCacheAndCheckpoints.getCachedProbe(cleanUrl, isPrivate = false, UhExtractorEngineMode.AUTO.id) != null) {
            return
        }
        val now = System.currentTimeMillis()
        val lastAt = prescanCooldownMsByKey[key] ?: 0L
        if (now - lastAt < PRESCAN_COOLDOWN_MS) return
        if (key == lastPrescanUrlKey && prescanJob?.isActive == true) return

        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            if (am.isLowRamDevice) return
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            if (memInfo.lowMemory) return
        }

        lastPrescanUrlKey = key
        prescanJob?.cancel()
        prescanJob = probeScope.launch {
            delay(1_800L)
            if (UhMediaProbeCacheAndCheckpoints.getCachedProbe(cleanUrl, isPrivate = false, UhExtractorEngineMode.AUTO.id) != null) {
                return@launch
            }
            prescanCooldownMsByKey[key] = System.currentTimeMillis()
            if (prescanCooldownMsByKey.size > 32) prescanCooldownMsByKey.clear()
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            withTimeoutOrNull(11_000L) {
                UhMediaExtractorEngine.extractMediaInfo(
                    context = appCtx,
                    pageUrl = cleanUrl,
                    fallbackTitle = pageTitle,
                    fallbackArtwork = "",
                    fallbackDurationSec = 0L,
                    isPrivate = false,
                    headers = emptyMap(),
                    forceRefresh = false,
                    timeoutMs = 10_500L,
                    engineMode = UhExtractorEngineMode.AUTO,
                )
            }
        }
    }

    fun extractFirstHttpUrl(rawText: String): String? {
        val match = Regex("""https?://[^\s<>"'\]]+""", RegexOption.IGNORE_CASE).find(rawText.trim())
        val raw = match?.value ?: return null
        return raw.trimEnd('.', ',', ';', ')', ']', '>', '!', '?')
    }

    fun normalizeInputUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null
        extractFirstHttpUrl(trimmed)?.let { return it }
        if (!trimmed.contains("://") && trimmed.contains('.') && !trimmed.contains(' ')) {
            return "https://$trimmed"
        }
        return null
    }

    fun scanUrl(
        context: Context,
        rawInput: String,
        isPrivate: Boolean,
        headers: Map<String, String> = emptyMap(),
        forceRefresh: Boolean = false,
        engineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
    ) {
        val cleanUrl = normalizeInputUrl(rawInput) ?: return
        val appCtx = context.applicationContext
        prescanJob?.cancel()
        activeScanJob?.cancel()
        val scanCardId = UUID.randomUUID().toString()
        activeScanId = scanCardId
        _isScanning.value = true
        _scanningUrl.value = cleanUrl

        activeScanJob = probeScope.launch {
            try {
                val card = UhMediaLinkProbeRunner.executeProbe(
                    context = appCtx,
                    cardId = scanCardId,
                    cleanUrl = cleanUrl,
                    isPrivate = isPrivate,
                    headers = headers,
                    forceRefresh = forceRefresh,
                    engineMode = engineMode,
                    onPartialCard = { partial ->
                        upsertCard(appCtx, partial, recordRecent = false)
                    },
                )
                upsertCard(appCtx, card, recordRecent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                UHLog.w("media_dl", "Link prober failed cleanly for $cleanUrl: ${t.message}")
                upsertCard(
                    appCtx,
                    ProbedLinkCard(
                        id = scanCardId,
                        inputUrl = cleanUrl,
                        resolvedUrl = cleanUrl,
                        title = UhMediaLinkDiscoveryHelper.hostOf(cleanUrl).ifBlank { cleanUrl },
                        subtitle = cleanUrl,
                        thumbnailUrl = "",
                        sourceBadge = "Scan failed",
                        isPrivate = isPrivate,
                        selectedEngineMode = engineMode,
                        errorMessage = t.message ?: "Could not scan link",
                    ),
                    recordRecent = false,
                )
            } finally {
                if (activeScanId == scanCardId) {
                    _isScanning.value = false
                    _scanningUrl.value = ""
                }
            }
        }
    }

    fun selectRecentRecord(
        context: Context,
        record: RecentScanRecord,
        isPrivate: Boolean,
        headers: Map<String, String> = emptyMap(),
        forceRescan: Boolean = false,
        engineMode: UhExtractorEngineMode = UhExtractorEngineMode.AUTO,
    ) {
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(record.inputUrl)
        val cachedCard = if (!forceRescan) {
            _cards.value.firstOrNull {
                UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.inputUrl) == key &&
                    it.selectedEngineMode == engineMode
            }
        } else null
        if (cachedCard != null) {
            _activeCard.value = cachedCard
            return
        }
        scanUrl(
            context = context,
            rawInput = record.inputUrl,
            isPrivate = isPrivate,
            headers = headers,
            forceRefresh = forceRescan,
            engineMode = engineMode,
        )
    }

    fun removeCard(id: String) {
        _cards.value = _cards.value.filterNot { it.id == id }
        if (_activeCard.value?.id == id) {
            _activeCard.value = null
        }
    }

    fun clearActiveCard() {
        activeScanId = ""
        activeScanJob?.cancel()
        _isScanning.value = false
        _scanningUrl.value = ""
        _activeCard.value = null
    }

    fun clearAll() {
        activeScanId = ""
        activeScanJob?.cancel()
        _isScanning.value = false
        _scanningUrl.value = ""
        _cards.value = emptyList()
        _activeCard.value = null
    }

    fun clearPrivateCards() {
        _cards.value = _cards.value.filterNot { it.isPrivate }
        if (_activeCard.value?.isPrivate == true) {
            _activeCard.value = null
        }
    }

    private fun upsertCard(context: Context, card: ProbedLinkCard, recordRecent: Boolean = true) {
        val key = UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(card.inputUrl)
        val filtered = _cards.value.filterNot {
            UhMediaProbeCacheAndCheckpoints.canonicalUrlKey(it.inputUrl) == key
        }
        _cards.value = (listOf(card) + filtered).take(MAX_CARDS)
        _activeCard.value = card
        if (recordRecent && !card.isPrivate && card.errorMessage == null) {
            UhMediaProbeCacheAndCheckpoints.recordRecentScan(context, card)
        }
    }
}
