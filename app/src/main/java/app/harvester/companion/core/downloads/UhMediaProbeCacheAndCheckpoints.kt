package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.UHLog
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

// --- Section: RecentScanModel ---

internal data class RecentScanRecord(
    val id: String,
    val inputUrl: String,
    val resolvedUrl: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String,
    val sourceBadge: String,
    val mediaTypeBadge: String,
    val scannedAtMs: Long,
)

// --- Section: ProbeCacheStore ---

/**
 * Coordinates the 10-minute partitioned media probe cache, persistent Recent Scans drawer
 * history (excluding Private tabs), and checkpoint storage (`.part` resume offsets, HLS/DASH
 * segment resumption, and task metadata across retries and process restarts).
 */
internal object UhMediaProbeCacheAndCheckpoints {

    private const val PROBE_CACHE_TTL_MS = 10L * 60L * 1000L
    private const val MAX_PROBE_CACHE = 48
    private const val CHECKPOINTS_DIR = "uh_dl_checkpoints"
    private const val PRIVATE_CHECKPOINTS_DIR = "uh_dl_priv_checkpoints"
    private const val META_FILE = "task_meta.json"
    private const val RECENT_SCANS_FILE = "uh_dl_recent_scans.json"
    private const val MAX_RECENT_SCANS = 40
    private const val PART_META_SUFFIX = ".partmeta"
    private const val SOURCE_URL_PREFS = "uh_dl_source_urls"
    private const val MAX_PERSISTED_SOURCE_URLS = 200
    @Volatile
    private var sourcePrefs: android.content.SharedPreferences? = null
    @Volatile
    private var sourcePrefsLoaded = false
    @Volatile
    private var recentLoaded = false

    private val _recentScans = MutableStateFlow<List<RecentScanRecord>>(emptyList())
    val recentScans: StateFlow<List<RecentScanRecord>> = _recentScans.asStateFlow()

    private data class CachedProbe(
        val media: UhExtractedMedia,
        val cachedAtMs: Long,
        val isPrivate: Boolean,
    )

    private val probeCache = ConcurrentHashMap<String, CachedProbe>()
    private val resolvedSourceUrlMap = ConcurrentHashMap<String, String>()

    fun canonicalUrlKey(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        return runCatching {
            val u = URI(trimmed)
            val host = u.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
            val path = u.rawPath.orEmpty().trimEnd('/')
            val query = u.rawQuery.orEmpty()
            buildString {
                append(u.scheme.orEmpty().lowercase(Locale.ROOT))
                append("://")
                append(host)
                append(path)
                if (query.isNotBlank()) {
                    append('?').append(query)
                }
            }
        }.getOrDefault(trimmed)
    }

    private fun cacheKey(url: String, isPrivate: Boolean, engineModeId: String = "auto"): String =
        "${if (isPrivate) "P" else "N"}|$engineModeId|${canonicalUrlKey(url)}"

    fun getCachedProbe(url: String, isPrivate: Boolean, engineModeId: String = "auto"): UhExtractedMedia? {
        val key = cacheKey(url, isPrivate, engineModeId)
        val entry = probeCache[key] ?: return null
        if (System.currentTimeMillis() - entry.cachedAtMs > PROBE_CACHE_TTL_MS) {
            probeCache.remove(key)
            return null
        }
        return entry.media
    }

    fun putCachedProbe(url: String, isPrivate: Boolean, media: UhExtractedMedia, engineModeId: String = "auto") {
        if (media.videoFormats.isEmpty() && media.audioTracks.isEmpty()) return
        if (probeCache.size >= MAX_PROBE_CACHE) {
            val now = System.currentTimeMillis()
            probeCache.entries.removeIf { (now - it.value.cachedAtMs) > PROBE_CACHE_TTL_MS }
            if (probeCache.size >= MAX_PROBE_CACHE) {
                probeCache.clear()
            }
        }
        val entry = CachedProbe(media = media, cachedAtMs = System.currentTimeMillis(), isPrivate = isPrivate)
        probeCache[cacheKey(url, isPrivate, engineModeId)] = entry
        if (media.pageUrl.isNotBlank() && canonicalUrlKey(media.pageUrl) != canonicalUrlKey(url)) {
            probeCache[cacheKey(media.pageUrl, isPrivate, engineModeId)] = entry
        }
    }

    fun invalidateProbe(url: String, isPrivate: Boolean, engineModeId: String? = null) {
        if (engineModeId != null) {
            probeCache.remove(cacheKey(url, isPrivate, engineModeId))
        } else {
            val suffix = "|${canonicalUrlKey(url)}"
            probeCache.keys.removeIf { it.startsWith(if (isPrivate) "P|" else "N|") && it.endsWith(suffix) }
        }
    }

    fun clearPrivateCaches() {
        probeCache.entries.removeIf { it.value.isPrivate }
    }

    // --- Section: PersistentRecentScans ---

    fun ensureRecentScansLoaded(context: Context) {
        if (recentLoaded) return
        val file = File(context.applicationContext.filesDir, RECENT_SCANS_FILE)
        val parsed = if (file.isFile) {
            runCatching {
                val arr = JSONArray(file.readText())
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val url = obj.optString("inputUrl", "").trim()
                        if (url.isBlank()) continue
                        add(
                            RecentScanRecord(
                                id = obj.optString("id", "").ifBlank { url },
                                inputUrl = url,
                                resolvedUrl = obj.optString("resolvedUrl", url),
                                title = obj.optString("title", "").ifBlank { url },
                                subtitle = obj.optString("subtitle", ""),
                                thumbnailUrl = obj.optString("thumbnailUrl", ""),
                                sourceBadge = obj.optString("sourceBadge", ""),
                                mediaTypeBadge = obj.optString("mediaTypeBadge", "Link"),
                                scannedAtMs = obj.optLong("scannedAtMs", 0L),
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        } else emptyList()
        _recentScans.value = parsed
        recentLoaded = true
    }

    fun recordRecentScan(context: Context, card: ProbedLinkCard) {
        if (card.isPrivate) return
        ensureRecentScansLoaded(context)
        val typeBadge = when {
            card.extractedMedia?.videoFormats?.isNotEmpty() == true -> "Video"
            card.extractedMedia?.audioTracks?.isNotEmpty() == true -> "Audio"
            card.directAssets.any { it.category == LinkAssetCategory.VIDEO } -> "Video"
            card.directAssets.any { it.category == LinkAssetCategory.AUDIO } -> "Audio"
            card.directAssets.any { it.category == LinkAssetCategory.IMAGE } -> "Image"
            card.directAssets.isNotEmpty() -> "File"
            else -> "Link"
        }
        val entry = RecentScanRecord(
            id = card.id,
            inputUrl = card.inputUrl,
            resolvedUrl = card.resolvedUrl,
            title = card.title,
            subtitle = card.subtitle,
            thumbnailUrl = card.thumbnailUrl,
            sourceBadge = card.sourceBadge,
            mediaTypeBadge = typeBadge,
            scannedAtMs = card.createdAtMs,
        )
        val key = canonicalUrlKey(entry.inputUrl)
        val next = (listOf(entry) + _recentScans.value.filterNot { canonicalUrlKey(it.inputUrl) == key })
            .take(MAX_RECENT_SCANS)
        _recentScans.value = next
        writeRecentScansFile(context, next)
    }

    fun removeRecentScans(context: Context, ids: Set<String>) {
        if (ids.isEmpty()) return
        ensureRecentScansLoaded(context)
        val next = _recentScans.value.filterNot { it.id in ids }
        _recentScans.value = next
        writeRecentScansFile(context, next)
    }

    fun clearRecentScans(context: Context) {
        recentLoaded = true
        _recentScans.value = emptyList()
        writeRecentScansFile(context, emptyList())
    }

    private fun writeRecentScansFile(context: Context, items: List<RecentScanRecord>) {
        runCatching {
            val arr = JSONArray().apply {
                items.forEach { item ->
                    put(
                        JSONObject().put("id", item.id).put("inputUrl", item.inputUrl)
                            .put("resolvedUrl", item.resolvedUrl).put("title", item.title)
                            .put("subtitle", item.subtitle).put("thumbnailUrl", item.thumbnailUrl)
                            .put("sourceBadge", item.sourceBadge).put("mediaTypeBadge", item.mediaTypeBadge)
                            .put("scannedAtMs", item.scannedAtMs),
                    )
                }
            }
            File(context.applicationContext.filesDir, RECENT_SCANS_FILE).writeText(arr.toString())
        }
    }

    // --- Section: PersistentCheckpointWorkDirs ---

    fun sanitizeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(48).ifBlank { "task" }

    private fun existingCheckpointDir(context: Context, downloadId: String, isPrivate: Boolean): File? {
        if (downloadId.isBlank()) return null
        val appCtx = context.applicationContext
        val safeId = sanitizeId(downloadId)
        val candidates = if (isPrivate) {
            listOf(File(File(appCtx.cacheDir, PRIVATE_CHECKPOINTS_DIR), safeId))
        } else {
            listOf(
                File(File(appCtx.filesDir, CHECKPOINTS_DIR), safeId),
                File(File(appCtx.cacheDir, PRIVATE_CHECKPOINTS_DIR), safeId),
            )
        }
        return candidates.firstOrNull { it.isDirectory }
    }

    fun inspectCheckpointBytes(context: Context, downloadId: String, isPrivate: Boolean): Long {
        val dir = existingCheckpointDir(context, downloadId, isPrivate) ?: return 0L
        return runCatching {
            var total = 0L
            dir.walkTopDown().maxDepth(2).forEach { f ->
                if (f.isFile) {
                    val name = f.name
                    val isProgressArtifact = name.endsWith(".part", true) ||
                        name.endsWith(".bin", true) ||
                        name.endsWith(".mp4", true) ||
                        name.endsWith(".m4a", true) ||
                        name.endsWith(".webm", true) ||
                        name.endsWith(".mkv", true) ||
                        name.endsWith(".opus", true) ||
                        name.endsWith(".ts", true)
                    if (isProgressArtifact && !name.startsWith("final_", true)) {
                        total += f.length().coerceAtLeast(0L)
                    } else if (name.startsWith("final_", true)) {
                        total = maxOf(total, f.length().coerceAtLeast(0L))
                    }
                }
            }
            total
        }.getOrDefault(0L)
    }

    fun checkpointWorkDir(context: Context, downloadId: String, isPrivate: Boolean): File {
        val appCtx = context.applicationContext
        val safeId = sanitizeId(downloadId)
        val root = if (isPrivate) {
            File(appCtx.cacheDir, PRIVATE_CHECKPOINTS_DIR)
        } else {
            File(appCtx.filesDir, CHECKPOINTS_DIR)
        }
        return File(root, safeId).apply { mkdirs() }
    }

    fun clearCheckpoint(context: Context, downloadId: String) {
        if (downloadId.isBlank()) return
        val appCtx = context.applicationContext
        val safeId = sanitizeId(downloadId)
        runCatching { File(File(appCtx.filesDir, CHECKPOINTS_DIR), safeId).deleteRecursively() }
        runCatching { File(File(appCtx.cacheDir, PRIVATE_CHECKPOINTS_DIR), safeId).deleteRecursively() }
    }

    fun clearPrivateCheckpoints(context: Context) {
        runCatching { File(context.applicationContext.cacheDir, PRIVATE_CHECKPOINTS_DIR).deleteRecursively() }
    }

    // --- Section: PersistentTaskMetadataAndRealSourceUrls ---

    fun initSourceUrlPrefs(context: Context) {
        if (sourcePrefsLoaded && sourcePrefs != null) return
        val prefs = sourcePrefs ?: context.applicationContext
            .getSharedPreferences(SOURCE_URL_PREFS, Context.MODE_PRIVATE)
            .also { sourcePrefs = it }
        if (!sourcePrefsLoaded) {
            sourcePrefsLoaded = true
            runCatching {
                prefs.all.forEach { (k, v) ->
                    val str = v as? String
                    if (!k.isNullOrBlank() && !str.isNullOrBlank() &&
                        (str.startsWith("http://", true) || str.startsWith("https://", true))
                    ) {
                        resolvedSourceUrlMap.putIfAbsent(k, str)
                    }
                }
            }
        }
    }

    fun recordSourceUrlMapping(
        taskOrExtractUrl: String,
        realPageUrl: String,
        context: Context? = null,
        isPrivate: Boolean = false,
    ) {
        if (taskOrExtractUrl.isBlank() || realPageUrl.isBlank()) return
        if (!realPageUrl.startsWith("http://", true) && !realPageUrl.startsWith("https://", true)) return
        if (context != null) initSourceUrlPrefs(context)
        if (resolvedSourceUrlMap.size >= 256) resolvedSourceUrlMap.clear()
        resolvedSourceUrlMap[taskOrExtractUrl] = realPageUrl
        if (!isPrivate) {
            val prefs = sourcePrefs ?: return
            runCatching {
                val edit = prefs.edit()
                val existing = prefs.all
                if (existing.size >= MAX_PERSISTED_SOURCE_URLS && !existing.containsKey(taskOrExtractUrl)) {
                    existing.keys.take(existing.size - MAX_PERSISTED_SOURCE_URLS + 25).forEach { edit.remove(it) }
                }
                edit.putString(taskOrExtractUrl, realPageUrl).apply()
            }
        }
    }

    fun resolveRealSourceUrl(url: String, referrerUrl: String?): String {
        val cleanRef = referrerUrl?.trim().orEmpty()
        if (cleanRef.startsWith("http://", true) || cleanRef.startsWith("https://", true)) {
            return cleanRef
        }
        resolvedSourceUrlMap[url]?.let { mapped ->
            if (mapped.startsWith("http://", true) || mapped.startsWith("https://", true)) return mapped
        }
        sourcePrefs?.getString(url, null)?.let { mapped ->
            if (mapped.startsWith("http://", true) || mapped.startsWith("https://", true)) {
                resolvedSourceUrlMap[url] = mapped
                return mapped
            }
        }
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            return url
        }
        return ""
    }

    fun saveTaskMeta(
        context: Context,
        downloadId: String,
        taskUrl: String,
        meta: UhExtractorTaskMeta,
    ) {
        recordSourceUrlMapping(taskUrl, meta.pageUrl, context = context, isPrivate = meta.isPrivate)
        runCatching {
            val dir = checkpointWorkDir(context, downloadId, meta.isPrivate)
            val json = JSONObject()
                .put("taskUrl", taskUrl).put("pageUrl", meta.pageUrl)
                .put("outputExt", meta.outputExt).put("outputMime", meta.outputMime)
                .put("isPrivate", meta.isPrivate).put("videoFormat", encodeFormat(meta.videoFormat))
                .put("audioTracks", JSONArray().apply { meta.selectedAudioTracks.forEach { put(encodeAudio(it)) } })
                .put("subtitleTracks", JSONArray().apply { meta.selectedSubtitleTracks.forEach { put(encodeSubtitle(it)) } })
                .put("embedThumbMeta", meta.embedThumbnailAndMetadata).put("thumbnailUrl", meta.thumbnailUrl)
                .put("title", meta.title).put("uploader", meta.uploader)
                .put("concurrentFragments", meta.concurrentFragments)
                .put("embedChapters", meta.embedChapters)
                .apply {
                    if (meta.clipStartSec != null) put("clipStartSec", meta.clipStartSec)
                    if (meta.clipEndSec != null) put("clipEndSec", meta.clipEndSec)
                    if (meta.chapters.isNotEmpty()) {
                        put(
                            "chapters",
                            JSONArray().apply {
                                meta.chapters.forEach { ch ->
                                    put(
                                        JSONObject()
                                            .put("title", ch.title)
                                            .put("startMs", ch.startMs)
                                            .put("endMs", ch.endMs),
                                    )
                                }
                            },
                        )
                    }
                    if (!meta.isPrivate && meta.headers.isNotEmpty()) {
                        put("headers", encodeHeaders(meta.headers, includeCookie = false))
                    }
                }
            File(dir, META_FILE).writeText(json.toString())
        }.onFailure { t ->
            UHLog.w("media_dl", "Checkpoint meta write note: ${t.message}")
        }
    }

    fun loadTaskMeta(
        context: Context,
        downloadId: String,
        taskUrl: String,
        fallbackPrivate: Boolean,
    ): UhExtractorTaskMeta? {
        val appCtx = context.applicationContext
        val safeId = sanitizeId(downloadId)
        val candidates = listOf(
            File(File(File(appCtx.cacheDir, PRIVATE_CHECKPOINTS_DIR), safeId), META_FILE),
            File(File(File(appCtx.filesDir, CHECKPOINTS_DIR), safeId), META_FILE),
        )
        val metaFile = candidates.firstOrNull { it.isFile && it.length() > 0L } ?: return null
        return runCatching {
            val root = JSONObject(metaFile.readText())
            val savedTaskUrl = root.optString("taskUrl", "")
            if (savedTaskUrl.isNotBlank() && savedTaskUrl != taskUrl && taskUrl.startsWith("uh-extract://")) {
                return@runCatching null
            }
            val pageUrl = root.optString("pageUrl", "").trim()
            if (pageUrl.isBlank()) return@runCatching null
            val videoObj = root.optJSONObject("videoFormat") ?: return@runCatching null
            val tracksArr = root.optJSONArray("audioTracks") ?: JSONArray()
            val tracks = ArrayList<UhExtractedAudioTrack>(tracksArr.length())
            for (i in 0 until tracksArr.length()) {
                val obj = tracksArr.optJSONObject(i) ?: continue
                tracks.add(decodeAudio(obj))
            }
            val subsArr = root.optJSONArray("subtitleTracks") ?: JSONArray()
            val subs = ArrayList<UhExtractedSubtitleTrack>(subsArr.length())
            for (i in 0 until subsArr.length()) {
                val obj = subsArr.optJSONObject(i) ?: continue
                subs.add(decodeSubtitle(obj))
            }
            val chaptersArr = root.optJSONArray("chapters") ?: JSONArray()
            val chapters = ArrayList<UhChapterItem>(chaptersArr.length())
            for (i in 0 until chaptersArr.length()) {
                val cObj = chaptersArr.optJSONObject(i) ?: continue
                chapters.add(
                    UhChapterItem(
                        title = cObj.optString("title", "Chapter ${i + 1}"),
                        startMs = cObj.optLong("startMs", 0L).coerceAtLeast(0L),
                        endMs = cObj.optLong("endMs", 0L).coerceAtLeast(0L),
                    ),
                )
            }
            UhExtractorTaskMeta(
                pageUrl = pageUrl,
                videoFormat = decodeFormat(videoObj),
                selectedAudioTracks = tracks,
                outputExt = root.optString("outputExt", "mp4").ifBlank { "mp4" },
                outputMime = root.optString("outputMime", "video/mp4").ifBlank { "video/mp4" },
                isPrivate = root.optBoolean("isPrivate", fallbackPrivate),
                headers = decodeHeaders(root.optJSONObject("headers")),
                selectedSubtitleTracks = subs,
                embedThumbnailAndMetadata = root.optBoolean("embedThumbMeta", true),
                thumbnailUrl = root.optString("thumbnailUrl", ""),
                title = root.optString("title", ""),
                uploader = root.optString("uploader", ""),
                concurrentFragments = root.optInt("concurrentFragments", 4).coerceIn(1, 8),
                chapters = chapters,
                embedChapters = root.optBoolean("embedChapters", true),
                clipStartSec = if (root.has("clipStartSec")) root.optLong("clipStartSec", 0L).coerceAtLeast(0L) else null,
                clipEndSec = if (root.has("clipEndSec")) root.optLong("clipEndSec", 0L).coerceAtLeast(0L) else null,
            )
        }.getOrNull()
    }

    // --- Section: PartByteProgressMetadata ---

    data class PartProgressMeta(
        val totalBytes: Long = 0L,
        val etag: String = "",
        val lastModified: String = "",
    )

    fun readPartMeta(partFile: File): PartProgressMeta {
        val f = File(partFile.parentFile, "${partFile.name}$PART_META_SUFFIX")
        if (!f.isFile) return PartProgressMeta()
        return runCatching {
            val obj = JSONObject(f.readText())
            PartProgressMeta(
                totalBytes = obj.optLong("total", 0L).coerceAtLeast(0L),
                etag = obj.optString("etag", ""),
                lastModified = obj.optString("lastMod", ""),
            )
        }.getOrDefault(PartProgressMeta())
    }

    fun writePartMeta(partFile: File, meta: PartProgressMeta) {
        runCatching {
            val f = File(partFile.parentFile, "${partFile.name}$PART_META_SUFFIX")
            val obj = JSONObject()
                .put("total", meta.totalBytes)
                .put("etag", meta.etag)
                .put("lastMod", meta.lastModified)
            f.writeText(obj.toString())
        }
    }

    fun deletePartWithMeta(partFile: File) {
        runCatching { partFile.delete() }
        runCatching { File(partFile.parentFile, "${partFile.name}$PART_META_SUFFIX").delete() }
    }

    private fun encodeHeaders(map: Map<String, String>, includeCookie: Boolean): JSONObject =
        JSONObject().apply {
            map.forEach { (k, v) ->
                if (v.isNotBlank() && (includeCookie || !k.equals("Cookie", true))) {
                    put(k, v)
                }
            }
        }

    private fun decodeHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k, "").trim()
            if (v.isNotBlank()) out[k] = v
        }
        return out
    }

    private fun encodeFormat(f: UhExtractedFormat): JSONObject = JSONObject()
        .put("id", f.id).put("label", f.label).put("formatSelector", f.formatSelector)
        .put("directUrl", f.directUrl).put("ext", f.ext).put("mime", f.mime)
        .put("height", f.height).put("fps", f.fps).put("vcodecBadge", f.vcodecBadge)
        .put("bitrateBps", f.bitrateBps).put("sizeBytes", f.sizeBytes)
        .put("isEstimatedSize", f.isEstimatedSize).put("isAudioOnly", f.isAudioOnly)
        .put("isVideoOnly", f.isVideoOnly).put("sourceEngine", f.sourceEngine)
        .put("httpHeaders", encodeHeaders(f.httpHeaders, includeCookie = false))

    private fun decodeFormat(obj: JSONObject): UhExtractedFormat = UhExtractedFormat(
        id = obj.optString("id", ""), label = obj.optString("label", ""),
        formatSelector = obj.optString("formatSelector", ""), directUrl = obj.optString("directUrl", ""),
        ext = obj.optString("ext", "mp4"), mime = obj.optString("mime", "video/mp4"),
        height = obj.optInt("height", 0), fps = obj.optInt("fps", 0),
        vcodecBadge = obj.optString("vcodecBadge", ""), bitrateBps = obj.optLong("bitrateBps", 0L),
        sizeBytes = obj.optLong("sizeBytes", 0L), isEstimatedSize = obj.optBoolean("isEstimatedSize", false),
        isAudioOnly = obj.optBoolean("isAudioOnly", false), isVideoOnly = obj.optBoolean("isVideoOnly", false),
        sourceEngine = obj.optString("sourceEngine", "alpha"),
        httpHeaders = decodeHeaders(obj.optJSONObject("httpHeaders")),
    )

    private fun encodeAudio(a: UhExtractedAudioTrack): JSONObject = JSONObject()
        .put("id", a.id).put("label", a.label).put("langCode", a.langCode)
        .put("formatSelector", a.formatSelector).put("directUrl", a.directUrl)
        .put("ext", a.ext).put("mime", a.mime).put("bitrateBps", a.bitrateBps)
        .put("sizeBytes", a.sizeBytes).put("isEstimatedSize", a.isEstimatedSize)
        .put("isDefault", a.isDefault).put("sourceEngine", a.sourceEngine)
        .put("codec", a.codec).put("role", a.role).put("sampleRateHz", a.sampleRateHz)
        .put("httpHeaders", encodeHeaders(a.httpHeaders, includeCookie = false))

    private fun decodeAudio(obj: JSONObject): UhExtractedAudioTrack = UhExtractedAudioTrack(
        id = obj.optString("id", ""), label = obj.optString("label", ""), langCode = obj.optString("langCode", ""),
        formatSelector = obj.optString("formatSelector", ""), directUrl = obj.optString("directUrl", ""),
        ext = obj.optString("ext", "m4a"), mime = obj.optString("mime", "audio/mp4"),
        bitrateBps = obj.optLong("bitrateBps", 0L), sizeBytes = obj.optLong("sizeBytes", 0L),
        isEstimatedSize = obj.optBoolean("isEstimatedSize", false), isDefault = obj.optBoolean("isDefault", false),
        sourceEngine = obj.optString("sourceEngine", "alpha"),
        codec = obj.optString("codec", ""),
        role = obj.optString("role", ""),
        sampleRateHz = obj.optInt("sampleRateHz", 0),
        httpHeaders = decodeHeaders(obj.optJSONObject("httpHeaders")),
    )

    private fun encodeSubtitle(s: UhExtractedSubtitleTrack): JSONObject = JSONObject()
        .put("id", s.id).put("langCode", s.langCode).put("label", s.label).put("url", s.url)
        .put("ext", s.ext).put("isAutoGenerated", s.isAutoGenerated)
        .put("httpHeaders", encodeHeaders(s.httpHeaders, includeCookie = false))

    private fun decodeSubtitle(obj: JSONObject): UhExtractedSubtitleTrack = UhExtractedSubtitleTrack(
        id = obj.optString("id", ""), langCode = obj.optString("langCode", ""),
        label = obj.optString("label", ""), url = obj.optString("url", ""),
        ext = obj.optString("ext", "vtt"), isAutoGenerated = obj.optBoolean("isAutoGenerated", false),
        httpHeaders = decodeHeaders(obj.optJSONObject("httpHeaders")),
    )
}
