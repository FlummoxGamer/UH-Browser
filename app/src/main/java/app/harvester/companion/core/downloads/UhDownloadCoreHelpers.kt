package app.harvester.companion.core.downloads

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.harvester.companion.HomeActivity
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import mozilla.components.browser.state.state.content.DownloadState
import mozilla.components.support.utils.DateTimeProvider

// --- Section: UhFileSizeFormatter ---

interface UhFileSizeFormatter {
    fun formatSizeInBytes(sizeInBytes: Long): String
}

class UhDefaultFileSizeFormatter(private val context: Context) : UhFileSizeFormatter {
    override fun formatSizeInBytes(sizeInBytes: Long): String = Formatter.formatFileSize(context, sizeInBytes)
}

// --- Section: DownloadStartOptionsRegistry ---

/**
 * Thread-safe handoff registry between the UI download prompt and [UhDownloadService].
 * Ensures "Start Over (From 0%)" never silently resumes a partial file and moves
 * cross-folder partial file adoption off the Main Thread onto the worker IO dispatcher.
 */
object DownloadStartOptionsRegistry {

    private const val ENTRY_TTL_MS = 60_000L

    data class StartOption(
        val forceStartNew: Boolean = false,
        val adoptedCandidate: PartialDownloadScanner.PartialCandidate? = null,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    private val byDownloadId = ConcurrentHashMap<String, StartOption>()
    private val byUrlAndName = ConcurrentHashMap<String, StartOption>()

    fun registerResume(
        download: DownloadState,
        candidate: PartialDownloadScanner.PartialCandidate,
    ) {
        pruneExpired()
        val option = StartOption(forceStartNew = false, adoptedCandidate = candidate)
        byDownloadId[download.id] = option
        byUrlAndName[fallbackKey(download.url, download.fileName)] = option
    }

    fun registerStartNew(download: DownloadState) {
        pruneExpired()
        val option = StartOption(forceStartNew = true, adoptedCandidate = null)
        byDownloadId[download.id] = option
        byUrlAndName[fallbackKey(download.url, download.fileName)] = option
    }

    fun consume(download: DownloadState): StartOption? {
        pruneExpired()
        val key = fallbackKey(download.url, download.fileName)
        val fromId = byDownloadId.remove(download.id)
        val fromKey = byUrlAndName.remove(key)
        return fromId ?: fromKey
    }

    private fun fallbackKey(url: String, fileName: String?): String =
        "${url.trim()}|${fileName?.trim().orEmpty()}"

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        byDownloadId.entries.removeIf { now - it.value.createdAtMs > ENTRY_TTL_MS }
        byUrlAndName.entries.removeIf { now - it.value.createdAtMs > ENTRY_TTL_MS }
    }
}

// --- Section: UhDownloadFileRouter ---

/**
 * Single shared classifier and intent builder for completed downloads across
 * notification taps, "Already Exists" prompts, and the Downloads screen.
 */
internal object UhDownloadFileRouter {

    enum class Target { VIDEO, AUDIO, IMAGE, BROWSER_TAB, LOCAL_READER, EXTERNAL }

    private val VIDEO_EXT = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "3gp", "ts", "flv", "wmv", "mpg", "mpeg", "ogv", "m3u8", "mpd")
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "weba", "amr", "mka", "wma", "mid", "midi")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "avif", "gif", "bmp", "ico", "jfif", "heic", "heif")
    private val BROWSER_TAB_EXT = setOf("pdf", "svg", "svgz", "html", "htm", "xhtml", "json", "xml", "rss", "atom", "xslt")
    private val LOCAL_READER_EXT = setOf(
        "md", "markdown", "mdx", "mhtml", "mht", "txt", "log", "csv", "tsv", "ini", "conf",
        "yaml", "yml", "toml", "css", "js", "mjs", "cjs", "ts", "tsx", "jsx", "kt", "kts",
        "java", "py", "sh", "bash", "rs", "go", "c", "cc", "cpp", "h", "hpp", "sql",
        "vtt", "srt", "ass", "ssa", "webmanifest", "properties", "gradle",
    )

    fun resolveMimeType(fileName: String, rawContentType: String?): String {
        val cleaned = rawContentType?.substringBefore(';')?.trim().orEmpty()
        if (cleaned.isNotBlank() && cleaned != "application/octet-stream") {
            return cleaned
        }
        val ext = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "svg", "svgz" -> "image/svg+xml"
            "md", "markdown", "mdx" -> "text/markdown"
            "mhtml", "mht" -> "multipart/related"
            "json", "webmanifest" -> "application/json"
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            "opus" -> "audio/opus"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "weba" -> "audio/webm"
            "mkv" -> "video/x-matroska"
            else -> {
                if (ext.isNotBlank()) {
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
                }
                cleaned.ifBlank { "*/*" }
            }
        }
    }

    fun classify(fileName: String, rawContentType: String?): Target {
        val ext = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        val mime = resolveMimeType(fileName, rawContentType).lowercase(java.util.Locale.ROOT)
        return when {
            mime.startsWith("video/") || ext in VIDEO_EXT -> Target.VIDEO
            mime.startsWith("audio/") || ext in AUDIO_EXT -> Target.AUDIO
            mime == "image/svg+xml" || ext in BROWSER_TAB_EXT ||
                mime in setOf(
                    "application/pdf",
                    "text/html",
                    "application/xhtml+xml",
                    "application/json",
                    "text/xml",
                    "application/xml",
                    "application/rss+xml",
                    "application/atom+xml",
                ) -> Target.BROWSER_TAB
            mime.startsWith("image/") || ext in IMAGE_EXT -> Target.IMAGE
            ext in LOCAL_READER_EXT || mime.startsWith("text/") ||
                mime in setOf(
                    "multipart/related",
                    "message/rfc822",
                    "application/javascript",
                    "text/javascript",
                    "application/x-subrip",
                ) -> Target.LOCAL_READER
            else -> Target.EXTERNAL
        }
    }

    fun buildRoutedIntent(
        context: Context,
        uri: android.net.Uri,
        fileName: String,
        rawContentType: String?,
    ): Pair<Intent, Target> {
        val mime = resolveMimeType(fileName, rawContentType)
        val target = classify(fileName, mime)
        val intent = when (target) {
            Target.VIDEO, Target.AUDIO -> Intent(context, app.harvester.companion.media.UhVideoPlayerActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                val safeMime = if (target == Target.AUDIO) {
                    if (mime.startsWith("audio/")) mime else "audio/*"
                } else {
                    if (mime.startsWith("video/")) mime else "video/*"
                }
                setDataAndType(uri, safeMime)
                if (fileName.isNotBlank()) putExtra(app.harvester.companion.media.UhVideoPlayerActivity.EXTRA_TITLE, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            Target.IMAGE -> Intent(context, app.harvester.companion.ImagePreviewActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, if (mime.startsWith("image/")) mime else "image/*")
                if (fileName.isNotBlank()) putExtra("title", fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            Target.BROWSER_TAB -> app.harvester.companion.HomeIntentRouter.createInternalLocalFileIntent(
                context = context,
                uri = uri,
                mimeType = mime,
            )
            Target.LOCAL_READER -> UhLocalFileViewerActivity.createIntent(
                context = context,
                uri = uri,
                title = fileName,
                mimeType = mime,
            )
            Target.EXTERNAL -> Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return intent to target
    }

    fun resolveUri(context: Context, directoryPath: String, fileName: String): android.net.Uri? {
        if (fileName.isBlank()) return null
        if (directoryPath.startsWith("content://")) {
            return runCatching {
                DownloadLocationResolver.findSafFileUri(context, directoryPath, fileName)
            }.getOrNull()
        }
        val dir = directoryPath.ifBlank { DownloadLocationResolver.resolveTargetDirectory(context.applicationContext) }
        // On Android 10+, prefer canonical MediaStore Downloads content:// URI matching File Manager playback.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaUri = runCatching {
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val relativePath = UhDownloadMediaStoreHelper.resolveRelativePath(dir)
                val entry = UhDownloadMediaStoreHelper.findExistingMediaEntry(
                    context = context,
                    collection = collection,
                    fileName = fileName,
                    relativePath = relativePath,
                )
                entry?.takeIf { !it.isPending }?.uri
            }.getOrNull()
            if (mediaUri != null) return mediaUri
        }
        val file = File(dir, fileName)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }
}

// --- Section: UhDownloadOpenIntentBuilder ---

/**
 * Builds a clickable PendingIntent for completed browser download notifications that opens the
 * downloaded file inside UH Browser whenever supported, falling back gracefully to external apps.
 */
internal object UhDownloadOpenIntentBuilder {

    fun buildOpenIntent(context: Context, download: DownloadState): PendingIntent {
        val appCtx = context.applicationContext
        val fileName = download.fileName.orEmpty()
        val openIntent = buildDirectFileIntent(appCtx, download.directoryPath, fileName, download.contentType)
            ?: Intent(appCtx, HomeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }

        val requestCode = (download.id.hashCode() xor 0x51A7) and 0x7fffffff
        return PendingIntent.getActivity(
            appCtx,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal fun buildDirectFileIntent(
        context: Context,
        directoryPath: String,
        fileName: String,
        mime: String?,
    ): Intent? {
        val uri = UhDownloadFileRouter.resolveUri(context, directoryPath, fileName) ?: return null
        return UhDownloadFileRouter.buildRoutedIntent(context, uri, fileName, mime).first
    }
}

// --- Section: UhDownloadEstimator ---

private const val NUM_MS_IN_SEC = 1000f
private const val SPEED_WINDOW_MS = 4500L
private const val MIN_SAMPLE_INTERVAL_MS = 220L

class UhDownloadEstimator(private val dateTimeProvider: DateTimeProvider) {

    private data class SpeedSample(
        val timestampMs: Long,
        val bytesCopied: Long,
    )

    private data class TrackerState(
        val samples: ArrayDeque<SpeedSample> = ArrayDeque(),
        var smoothedBytesPerSec: Double = 0.0,
        var lastBytesCopied: Long = -1L,
    )

    private val trackers = ConcurrentHashMap<String, TrackerState>()

    fun recordProgress(downloadId: String, bytesDownloaded: Long) {
        if (downloadId.isBlank() || bytesDownloaded <= 0L) return
        val now = dateTimeProvider.currentTimeMillis()
        val state = trackers.getOrPut(downloadId) { TrackerState() }
        synchronized(state) {
            if (state.lastBytesCopied > bytesDownloaded) {
                state.samples.clear()
                state.smoothedBytesPerSec = 0.0
            }
            state.lastBytesCopied = bytesDownloaded
            val last = state.samples.lastOrNull()
            if (last == null || now - last.timestampMs >= MIN_SAMPLE_INTERVAL_MS) {
                state.samples.addLast(SpeedSample(now, bytesDownloaded))
            }
            while (state.samples.size > 2 && now - state.samples.first().timestampMs > SPEED_WINDOW_MS) {
                state.samples.removeFirst()
            }
            val oldest = state.samples.firstOrNull()
            val newest = state.samples.lastOrNull()
            if (oldest != null && newest != null && newest.timestampMs > oldest.timestampMs) {
                val deltaBytes = (newest.bytesCopied - oldest.bytesCopied).coerceAtLeast(0L)
                val deltaSecs = (newest.timestampMs - oldest.timestampMs) / NUM_MS_IN_SEC
                if (deltaSecs > 0.05f && deltaBytes > 0L) {
                    val instantSpeed = (deltaBytes / deltaSecs).toDouble()
                    state.smoothedBytesPerSec = if (state.smoothedBytesPerSec <= 0.0) {
                        instantSpeed
                    } else {
                        (state.smoothedBytesPerSec * 0.65) + (instantSpeed * 0.35)
                    }
                }
            }
        }
    }

    fun clear(downloadId: String) {
        trackers.remove(downloadId)
    }

    fun currentSpeedBytesPerSec(
        downloadId: String?,
        startTime: Long,
        bytesDownloaded: Long,
    ): Long? {
        if (bytesDownloaded <= 0L) return null
        if (!downloadId.isNullOrBlank()) {
            recordProgress(downloadId, bytesDownloaded)
            val state = trackers[downloadId]
            if (state != null) {
                val smoothed = synchronized(state) { state.smoothedBytesPerSec.toLong() }
                if (smoothed > 0L) return smoothed
            }
        }
        val elapsedMs = (dateTimeProvider.currentTimeMillis() - startTime).coerceAtLeast(1L)
        if (elapsedMs > 600_000L) return null
        val timeDeltaInSecs: Float = elapsedMs / NUM_MS_IN_SEC
        if (timeDeltaInSecs > 0f) {
            val bps = (bytesDownloaded / timeDeltaInSecs).toLong()
            if (bps > 0L) return bps
        }
        return null
    }

    fun estimatedRemainingTime(
        downloadId: String?,
        startTime: Long,
        bytesDownloaded: Long,
        totalBytes: Long,
    ): Long? {
        if (bytesDownloaded <= 0L || totalBytes <= 0L || totalBytes < bytesDownloaded) return null
        val bps = currentSpeedBytesPerSec(downloadId, startTime, bytesDownloaded) ?: return null
        if (bps <= 0L) return null
        return ((totalBytes - bytesDownloaded) / bps).coerceAtLeast(1L)
    }

    fun estimatedRemainingTime(
        startTime: Long,
        bytesDownloaded: Long,
        totalBytes: Long,
    ): Long? = estimatedRemainingTime(
        downloadId = null,
        startTime = startTime,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
    )
}
