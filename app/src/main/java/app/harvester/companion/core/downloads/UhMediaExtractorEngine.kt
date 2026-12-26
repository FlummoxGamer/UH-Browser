package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.state.content.DownloadState
import org.json.JSONObject

// --- Section: ExtractedMediaModels ---

internal data class UhExtractedFormat(
    val id: String,
    val label: String,
    val formatSelector: String,
    val pairedAudioSelector: String = "",
    val ext: String,
    val mime: String,
    val height: Int = 0,
    val fps: Int = 0,
    val vcodecBadge: String = "",
    val abrKbps: Int = 0,
    val sizeBytes: Long = 0L,
    val isEstimatedSize: Boolean = false,
    val isAudioOnly: Boolean = false,
    val needsMux: Boolean = false,
)

internal data class UhExtractedMedia(
    val pageUrl: String,
    val title: String,
    val uploader: String,
    val thumbnailUrl: String,
    val durationSec: Long,
    val videoFormats: List<UhExtractedFormat>,
    val audioFormats: List<UhExtractedFormat>,
)

internal data class UhExtractorTaskMeta(
    val pageUrl: String,
    val format: UhExtractedFormat,
    val isPrivate: Boolean,
    val headers: Map<String, String>,
)

// --- Section: UniversalMediaExtractorEngine ---

/**
 * Local Python-backed universal media extractor reusing the app's existing FFmpegKit
 * for muxing separate video and audio tracks (no bundled duplicate FFmpeg binary).
 * Checks for script updates once per day silently in the background on any network.
 */
internal object UhMediaExtractorEngine {

    const val MIME_EXTRACTOR_TASK = "application/x-uh-media-extract"
    private const val DAILY_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val TASK_URL_PREFIX = "uh-extract://"

    private val initLock = Any()
    private val initialized = AtomicBoolean(false)
    private val updateInFlight = AtomicBoolean(false)
    private val taskMetaCache = ConcurrentHashMap<String, UhExtractorTaskMeta>()

    fun isExtractorTask(url: String, contentType: String?): Boolean =
        url.startsWith(TASK_URL_PREFIX) ||
            contentType.equals(MIME_EXTRACTOR_TASK, ignoreCase = true)

    fun taskUrlFor(taskId: String): String = "$TASK_URL_PREFIX$taskId"

    fun registerTask(taskId: String, meta: UhExtractorTaskMeta): String {
        val url = taskUrlFor(taskId)
        taskMetaCache[url] = meta
        return url
    }

    private fun ensureInitialized(context: Context): Boolean {
        if (initialized.get()) return true
        synchronized(initLock) {
            if (initialized.get()) return true
            return try {
                YoutubeDL.getInstance().init(context.applicationContext)
                initialized.set(true)
                true
            } catch (t: Throwable) {
                UHLog.w("media_dl", "Extractor init failed: ${t.message}")
                false
            }
        }
    }

    suspend fun autoUpdateIfDue(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        val lastCheck = SettingsPrefs.getLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, 0L)
        if (lastCheck > 0L && (now - lastCheck) < DAILY_UPDATE_INTERVAL_MS) return@withContext
        if (!updateInFlight.compareAndSet(false, true)) return@withContext
        try {
            if (!ensureInitialized(appCtx)) return@withContext
            val status = YoutubeDL.getInstance().updateYoutubeDL(appCtx, YoutubeDL.UpdateChannel.STABLE)
            SettingsPrefs.setLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, now)
            UHLog.d("media_dl", "Extractor update status: $status")
        } catch (t: Throwable) {
            UHLog.w("media_dl", "Silent extractor update skipped: ${t.message}")
        } finally {
            updateInFlight.set(false)
        }
    }

    suspend fun extractMediaInfo(
        context: Context,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        isPrivate: Boolean,
        headers: Map<String, String>,
    ): Result<UhExtractedMedia> = withContext(Dispatchers.IO) {
        val cleanUrl = pageUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext Result.failure(IllegalArgumentException("Unsupported page address"))
        }
        val appCtx = context.applicationContext
        if (!ensureInitialized(appCtx)) {
            return@withContext Result.failure(IllegalStateException("Media extractor unavailable on this device"))
        }

        val tempDir = File(appCtx.cacheDir, "uh_probe_${UUID.randomUUID().toString().take(8)}")
        var cookieFile: File? = null
        try {
            val req = YoutubeDLRequest(cleanUrl).apply {
                addOption("-J")
                addOption("--no-playlist")
                addOption("--skip-download")
                addOption("--no-warnings")
                if (isPrivate) addOption("--no-cache-dir")
                applyClientArgsIfNeeded(this, cleanUrl)
                cookieFile = applyHeadersAndCookies(this, tempDir, cleanUrl, headers)
            }
            val processId = "probe_${UUID.randomUUID()}"
            val response = YoutubeDL.getInstance().execute(req, processId)
            val rawOut = response.out.orEmpty().trim()
            val jsonStart = rawOut.indexOf('{')
            if (jsonStart < 0) {
                return@withContext Result.failure(IllegalStateException("No downloadable formats found"))
            }
            val root = JSONObject(rawOut.substring(jsonStart))
            val parsed = parseExtractedMedia(root, cleanUrl, fallbackTitle, fallbackArtwork)
            if (parsed.videoFormats.isEmpty() && parsed.audioFormats.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("No playable formats returned"))
            }
            Result.success(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ye: YoutubeDLException) {
            if (!isPrivate) UHLog.w("media_dl", "Extractor probe failed: ${ye.message?.take(160)}")
            Result.failure(ye)
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Extractor probe error: ${t.message?.take(160)}")
            Result.failure(t)
        } finally {
            runCatching { cookieFile?.delete() }
            runCatching { tempDir.deleteRecursively() }
        }
    }

    // --- Section: FormatParsingAndClientSelection ---

    private fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    private fun applyClientArgsIfNeeded(req: YoutubeDLRequest, url: String) {
        if (isYouTubeUrl(url)) {
            // Mobile and TV player clients resolve modern streams cleanly without bundling a JS runtime.
            req.addOption("--extractor-args", "youtube:player_client=android_vr,ios,tv,mweb")
        }
    }

    private fun applyHeadersAndCookies(
        req: YoutubeDLRequest,
        tempDir: File,
        url: String,
        headers: Map<String, String>,
    ): File? {
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
        if (!ua.isNullOrBlank()) req.addOption("--user-agent", ua)
        val ref = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        if (!ref.isNullOrBlank()) req.addOption("--referer", ref)

        val cookieHeader = headers.entries.firstOrNull { it.key.equals("Cookie", true) }?.value
        if (cookieHeader.isNullOrBlank()) return null
        val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
        if (host.isBlank()) return null

        tempDir.mkdirs()
        val cookieFile = File(tempDir, "c_${System.nanoTime()}.txt")
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        cookieHeader.split(';').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val name = pair.substring(0, idx).trim()
                val value = pair.substring(idx + 1).trim()
                if (name.isNotEmpty()) {
                    sb.append(host).append("\tTRUE\t/\tTRUE\t0\t").append(name).append('\t').append(value).append('\n')
                }
            }
        }
        cookieFile.writeText(sb.toString())
        req.addOption("--cookies", cookieFile.absolutePath)
        return cookieFile
    }

    private fun parseExtractedMedia(
        root: JSONObject,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
    ): UhExtractedMedia {
        val title = root.optString("title", "").trim().ifBlank { fallbackTitle.ifBlank { "Video" } }
        val uploader = root.optString("uploader", "").trim()
            .ifBlank { root.optString("channel", "").trim() }
        val thumb = root.optString("thumbnail", "").trim().ifBlank { fallbackArtwork }
        val durationSec = root.optDouble("duration", 0.0).let { if (it.isFinite() && it > 0.0) it.toLong() else 0L }

        val arr = root.optJSONArray("formats")
        data class RawFmt(
            val id: String,
            val ext: String,
            val vcodec: String,
            val acodec: String,
            val height: Int,
            val fps: Int,
            val tbr: Double,
            val abr: Double,
            val exactSize: Long,
            val approxSize: Long,
        )

        val rawList = ArrayList<RawFmt>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val fid = f.optString("format_id", "").trim()
                if (fid.isEmpty()) continue
                val ext = f.optString("ext", "mp4").lowercase(Locale.ROOT)
                val vcodec = f.optString("vcodec", "none").lowercase(Locale.ROOT)
                val acodec = f.optString("acodec", "none").lowercase(Locale.ROOT)
                val proto = f.optString("protocol", "").lowercase(Locale.ROOT)
                if (proto.contains("mhtml") || ext == "mhtml") continue
                rawList.add(
                    RawFmt(
                        id = fid,
                        ext = ext,
                        vcodec = vcodec,
                        acodec = acodec,
                        height = f.optInt("height", 0).coerceAtLeast(0),
                        fps = f.optDouble("fps", 0.0).let { if (it.isFinite() && it > 0) it.toInt() else 0 },
                        tbr = f.optDouble("tbr", 0.0).let { if (it.isFinite() && it > 0) it else 0.0 },
                        abr = f.optDouble("abr", 0.0).let { if (it.isFinite() && it > 0) it else 0.0 },
                        exactSize = f.optLong("filesize", 0L).coerceAtLeast(0L),
                        approxSize = f.optLong("filesize_approx", 0L).coerceAtLeast(0L),
                    ),
                )
            }
        }

        fun sizeFor(r: RawFmt): Pair<Long, Boolean> = when {
            r.exactSize > 0L -> r.exactSize to false
            r.approxSize > 0L -> r.approxSize to true
            r.tbr > 0.0 && durationSec > 0L -> ((r.tbr * 1000.0 / 8.0) * durationSec).toLong() to true
            r.abr > 0.0 && durationSec > 0L -> ((r.abr * 1000.0 / 8.0) * durationSec).toLong() to true
            else -> 0L to false
        }

        fun codecBadge(vcodec: String): String = when {
            vcodec.startsWith("av01") -> "AV1"
            vcodec.startsWith("vp9") || vcodec.startsWith("vp09") -> "VP9"
            vcodec.startsWith("avc") || vcodec.startsWith("h264") -> "H.264"
            vcodec.startsWith("hev") || vcodec.startsWith("hvc") -> "HEVC"
            else -> ""
        }

        val audioOnlyRaw = rawList.filter { it.vcodec == "none" && it.acodec != "none" }
        val bestM4aAudio = audioOnlyRaw
            .filter { it.ext == "m4a" || it.acodec.startsWith("mp4a") }
            .maxByOrNull { maxOf(it.abr, it.tbr) }
        val bestAnyAudio = bestM4aAudio ?: audioOnlyRaw.maxByOrNull { maxOf(it.abr, it.tbr) }

        val videoFormats = ArrayList<UhExtractedFormat>()
        val muxedRaw = rawList.filter { it.vcodec != "none" && it.acodec != "none" && it.height > 0 }
        val videoOnlyRaw = rawList.filter { it.vcodec != "none" && it.acodec == "none" && it.height > 0 }

        val bestPerHeight = LinkedHashMap<String, UhExtractedFormat>()
        fun considerVideo(fmt: UhExtractedFormat, rank: Double) {
            val key = "${fmt.height}_${fmt.fps >= 50}_${fmt.ext}"
            val existing = bestPerHeight[key]
            if (existing == null || fmt.sizeBytes > existing.sizeBytes || (fmt.vcodecBadge == "H.264" && existing.vcodecBadge != "H.264")) {
                if (rank >= 0.0) bestPerHeight[key] = fmt
            }
        }

        for (v in muxedRaw) {
            val (sz, est) = sizeFor(v)
            val badge = codecBadge(v.vcodec)
            val outExt = if (v.ext == "webm") "webm" else "mp4"
            val fpsSuffix = if (v.fps >= 50) "${v.fps}" else ""
            considerVideo(
                UhExtractedFormat(
                    id = "mux_${v.id}",
                    label = "${v.height}p$fpsSuffix",
                    formatSelector = v.id,
                    ext = outExt,
                    mime = if (outExt == "webm") "video/webm" else "video/mp4",
                    height = v.height,
                    fps = v.fps,
                    vcodecBadge = badge,
                    sizeBytes = sz,
                    isEstimatedSize = est,
                    needsMux = false,
                ),
                v.tbr,
            )
        }

        for (v in videoOnlyRaw) {
            val paired = if (v.ext == "webm") {
                audioOnlyRaw.filter { it.ext == "webm" }.maxByOrNull { maxOf(it.abr, it.tbr) } ?: bestAnyAudio
            } else {
                bestM4aAudio ?: bestAnyAudio
            } ?: continue
            val (vSz, vEst) = sizeFor(v)
            val (aSz, aEst) = sizeFor(paired)
            val totalSz = if (vSz > 0L && aSz > 0L) vSz + aSz else maxOf(vSz, aSz)
            val outExt = if (v.ext == "webm" && paired.ext == "webm") "webm" else "mp4"
            val fpsSuffix = if (v.fps >= 50) "${v.fps}" else ""
            considerVideo(
                UhExtractedFormat(
                    id = "pair_${v.id}_${paired.id}",
                    label = "${v.height}p$fpsSuffix",
                    formatSelector = v.id,
                    pairedAudioSelector = paired.id,
                    ext = outExt,
                    mime = if (outExt == "webm") "video/webm" else "video/mp4",
                    height = v.height,
                    fps = v.fps,
                    vcodecBadge = codecBadge(v.vcodec),
                    sizeBytes = totalSz,
                    isEstimatedSize = vEst || aEst || (vSz == 0L || aSz == 0L),
                    needsMux = true,
                ),
                v.tbr,
            )
        }

        videoFormats.addAll(
            bestPerHeight.values.sortedWith(
                compareByDescending<UhExtractedFormat> { it.height }
                    .thenBy { if (it.ext == "mp4") 0 else 1 }
                    .thenByDescending { it.fps }
                    .thenBy { if (it.vcodecBadge == "H.264") 0 else 1 },
            ),
        )

        val audioFormats = audioOnlyRaw
            .sortedByDescending { maxOf(it.abr, it.tbr) }
            .distinctBy { "${it.ext}_${(maxOf(it.abr, it.tbr).toInt() / 32) * 32}" }
            .take(4)
            .map { a ->
                val (sz, est) = sizeFor(a)
                val outExt = when {
                    a.acodec.startsWith("opus") -> "ogg"
                    a.ext == "webm" -> "webm"
                    else -> "m4a"
                }
                val kbps = maxOf(a.abr, a.tbr).toInt()
                UhExtractedFormat(
                    id = "aud_${a.id}",
                    label = if (kbps > 0) "Audio ${kbps} kbps" else "Audio",
                    formatSelector = a.id,
                    ext = outExt,
                    mime = when (outExt) {
                        "ogg" -> "audio/ogg"
                        "webm" -> "audio/webm"
                        else -> "audio/mp4"
                    },
                    abrKbps = kbps,
                    sizeBytes = sz,
                    isEstimatedSize = est,
                    isAudioOnly = true,
                )
            }

        return UhExtractedMedia(
            pageUrl = pageUrl,
            title = title,
            uploader = uploader,
            thumbnailUrl = thumb,
            durationSec = durationSec,
            videoFormats = videoFormats,
            audioFormats = audioFormats,
        )
    }

    // --- Section: BackgroundDownloadExecutionAndMuxing ---

    suspend fun executeDownload(
        context: Context,
        initialState: DownloadState,
        shouldUseScopedStorage: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onStateUpdate: (DownloadState) -> Unit,
        onPostNotification: (DownloadState, Boolean) -> Unit,
        onCompleted: (DownloadState, Long) -> Unit,
    ) {
        val meta = taskMetaCache.remove(initialState.url)
            ?: throw IllegalStateException("Download task expired; please reopen the video")
        val appCtx = context.applicationContext
        if (!ensureInitialized(appCtx)) {
            throw IllegalStateException("Media extractor unavailable on this device")
        }

        val fmt = meta.format
        val workDir = File(appCtx.cacheDir, "uh_ext_${initialState.id.take(10)}_${System.currentTimeMillis() % 10000}")
        workDir.mkdirs()
        val videoProcId = "vid_${initialState.id}"
        val audioProcId = "aud_${initialState.id}"
        var cookieFile: File? = null

        var latestState = initialState.copy(
            contentType = fmt.mime,
            contentLength = fmt.sizeBytes.takeIf { it > 0L },
            status = DownloadState.Status.DOWNLOADING,
            response = null,
        )
        onStateUpdate(latestState)
        onPostNotification(latestState, true)

        try {
            val videoOut = File(workDir, "video_part.%(ext)s")
            val vReq = YoutubeDLRequest(meta.pageUrl).apply {
                addOption("-f", fmt.formatSelector)
                addOption("--no-playlist")
                addOption("--no-warnings")
                if (meta.isPrivate) addOption("--no-cache-dir")
                addOption("-o", videoOut.absolutePath)
                applyClientArgsIfNeeded(this, meta.pageUrl)
                cookieFile = applyHeadersAndCookies(this, workDir, meta.pageUrl, meta.headers)
            }

            val knownTotal = fmt.sizeBytes.takeIf { it > 0L }
            var lastPushMs = 0L
            YoutubeDL.getInstance().execute(vReq, videoProcId) { progress, _, _ ->
                if (isCancelledOrPaused()) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(videoProcId) }
                    return@execute
                }
                val now = System.currentTimeMillis()
                if (now - lastPushMs < 350L) return@execute
                lastPushMs = now
                val frac = (progress / 100f).coerceIn(0f, 1f)
                val scaled = if (fmt.needsMux) frac * 0.72f else frac
                val copied = knownTotal?.let { (it * scaled).toLong() } ?: latestState.currentBytesCopied
                latestState = latestState.copy(
                    currentBytesCopied = copied,
                    contentLength = knownTotal,
                    status = DownloadState.Status.DOWNLOADING,
                )
                onStateUpdate(latestState)
                onPostNotification(latestState, false)
            }

            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            val downloadedVideo = workDir.listFiles()?.firstOrNull { it.name.startsWith("video_part.") && it.isFile && it.length() > 0L }
                ?: throw IllegalStateException("Media file did not finish downloading")

            val finalFile: File = if (fmt.needsMux && fmt.pairedAudioSelector.isNotBlank()) {
                val audioOut = File(workDir, "audio_part.%(ext)s")
                val aReq = YoutubeDLRequest(meta.pageUrl).apply {
                    addOption("-f", fmt.pairedAudioSelector)
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    if (meta.isPrivate) addOption("--no-cache-dir")
                    addOption("-o", audioOut.absolutePath)
                    applyClientArgsIfNeeded(this, meta.pageUrl)
                    cookieFile?.takeIf { it.exists() }?.let { addOption("--cookies", it.absolutePath) }
                }
                YoutubeDL.getInstance().execute(aReq, audioProcId) { progress, _, _ ->
                    if (isCancelledOrPaused()) {
                        runCatching { YoutubeDL.getInstance().destroyProcessById(audioProcId) }
                        return@execute
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastPushMs < 350L) return@execute
                    lastPushMs = now
                    val scaled = 0.72f + (progress / 100f).coerceIn(0f, 1f) * 0.23f
                    val copied = knownTotal?.let { (it * scaled).toLong() } ?: latestState.currentBytesCopied
                    latestState = latestState.copy(
                        currentBytesCopied = copied,
                        contentLength = knownTotal,
                        status = DownloadState.Status.DOWNLOADING,
                    )
                    onStateUpdate(latestState)
                    onPostNotification(latestState, false)
                }
                if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                val downloadedAudio = workDir.listFiles()?.firstOrNull { it.name.startsWith("audio_part.") && it.isFile && it.length() > 0L }
                    ?: throw IllegalStateException("Audio track did not finish downloading")

                val muxed = File(workDir, "final_muxed.${fmt.ext}")
                val copyCmd = "-y -i \"${downloadedVideo.absolutePath}\" -i \"${downloadedAudio.absolutePath}\" -c copy -movflags +faststart \"${muxed.absolutePath}\""
                val copySession = FFmpegKit.execute(copyCmd)
                if (!ReturnCode.isSuccess(copySession.returnCode) || !muxed.exists() || muxed.length() <= 0L) {
                    val transcodeAudio = if (fmt.ext == "webm") "libopus" else "aac"
                    val fallbackCmd = "-y -i \"${downloadedVideo.absolutePath}\" -i \"${downloadedAudio.absolutePath}\" -c:v copy -c:a $transcodeAudio -movflags +faststart \"${muxed.absolutePath}\""
                    val fbSession = FFmpegKit.execute(fallbackCmd)
                    if (!ReturnCode.isSuccess(fbSession.returnCode) || !muxed.exists() || muxed.length() <= 0L) {
                        throw IllegalStateException("Could not combine video and audio tracks")
                    }
                }
                muxed
            } else {
                downloadedVideo
            }

            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            val finalSize = finalFile.length()
            val finalState = latestState.copy(
                currentBytesCopied = finalSize,
                contentLength = finalSize,
                contentType = fmt.mime,
            )
            latestState = finalState
            uhWriter.useFileStream(
                download = finalState,
                append = false,
                shouldUseScopedStorage = shouldUseScopedStorage,
                onUpdateState = { updated ->
                    latestState = updated
                    onStateUpdate(updated)
                },
            ) { outStream: OutputStream ->
                finalFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                        val n = input.read(buf)
                        if (n <= 0) break
                        outStream.write(buf, 0, n)
                    }
                }
                outStream.flush()
            }
            onCompleted(latestState, finalSize)
        } finally {
            runCatching { YoutubeDL.getInstance().destroyProcessById(videoProcId) }
            runCatching { YoutubeDL.getInstance().destroyProcessById(audioProcId) }
            runCatching { cookieFile?.delete() }
            runCatching { workDir.deleteRecursively() }
        }
    }
}
