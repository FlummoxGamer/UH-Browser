package app.harvester.companion.core.downloads

import app.harvester.companion.UHLog
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

// --- Section: MultiServiceBetaExtractor ---

/**
 * Native Beta extraction tier covering all 6 built-in native services:
 * YouTube, YouTube Music, SoundCloud, Bandcamp, PeerTube instances, and media.ccc.de.
 */
internal object UhMediaExtractorBeta {

    fun ensureBetaInitialized(
        downloadClient: OkHttpClient,
        newPipeReadyFlag: AtomicBoolean,
    ) {
        if (newPipeReadyFlag.get()) return
        synchronized(newPipeReadyFlag) {
            if (!newPipeReadyFlag.get()) {
                NewPipe.init(UhNewPipeOkHttpDownloader(downloadClient), Localization.DEFAULT)
                newPipeReadyFlag.set(true)
            }
        }
    }

    fun resolveService(
        url: String,
        downloadClient: OkHttpClient,
        newPipeReadyFlag: AtomicBoolean,
    ): StreamingService? {
        ensureBetaInitialized(downloadClient, newPipeReadyFlag)
        val clean = url.trim()
        runCatching { NewPipe.getServiceByUrl(clean) }.getOrNull()?.let { return it }
        // Fast host fallback for shortlinks / Bandcamp subdomains / PeerTube instances
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        return when {
            host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com") -> ServiceList.YouTube
            host == "soundcloud.com" || host.endsWith(".soundcloud.com") || host == "snd.sc" -> ServiceList.SoundCloud
            host == "bandcamp.com" || host.endsWith(".bandcamp.com") -> ServiceList.Bandcamp
            host == "media.ccc.de" || host.endsWith(".media.ccc.de") -> ServiceList.MediaCCC
            host.startsWith("peertube.") || path.startsWith("/w/") || path.startsWith("/videos/watch/") -> ServiceList.PeerTube
            else -> null
        }
    }

    fun isBetaSupportedUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        return host == "youtu.be" ||
            host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "soundcloud.com" || host.endsWith(".soundcloud.com") || host == "snd.sc" ||
            host == "bandcamp.com" || host.endsWith(".bandcamp.com") ||
            host == "media.ccc.de" || host.endsWith(".media.ccc.de") ||
            host.startsWith("peertube.") || path.startsWith("/w/") || path.startsWith("/videos/watch/")
    }

    fun extractWithBetaEngine(
        downloadClient: OkHttpClient,
        newPipeReadyFlag: AtomicBoolean,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        fallbackDurationSec: Long,
        isPrivate: Boolean,
    ): Result<UhExtractedMedia> {
        return try {
            val service = resolveService(pageUrl, downloadClient, newPipeReadyFlag)
                ?: return Result.failure(IllegalStateException("Engine Beta supports YouTube, YT Music, SoundCloud, Bandcamp, PeerTube & media.ccc.de"))

            val isYt = service.serviceId == ServiceList.YouTube.serviceId
            if (isYt && UhMediaExtractorAlpha.isYouTubePlaylistOrChannelUrl(pageUrl)) {
                return extractPlaylistWithBetaEngine(service, pageUrl, fallbackTitle, fallbackArtwork, isPrivate)
            }

            val canonicalUrl = if (isYt) UhMediaExtractorParsers.normalizeYouTubeUrlForBeta(pageUrl) else pageUrl.trim()
            val linkType = runCatching { service.getLinkTypeByUrl(canonicalUrl) }.getOrNull()
            if (linkType == StreamingService.LinkType.PLAYLIST) {
                val plRes = extractPlaylistWithBetaEngine(service, canonicalUrl, fallbackTitle, fallbackArtwork, isPrivate)
                if (plRes.isSuccess) return plRes
            }

            val info = StreamInfo.getInfo(service, canonicalUrl)
            val title = info.name.orEmpty().trim().ifBlank { fallbackTitle.ifBlank { "Video" } }
            val uploader = info.uploaderName.orEmpty().trim()
            val thumb = info.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { fallbackArtwork }
            val durationSec = info.duration.takeIf { it > 0L } ?: fallbackDurationSec.coerceAtLeast(0L)

            val hasExplicitOriginal = info.audioStreams.any { it.audioTrackType == AudioTrackType.ORIGINAL }
            val audioTracks = UhMediaExtractorParsers.dedupeAudioTracks(
                info.audioStreams.mapIndexedNotNull { idx, a ->
                    val url = a.content.orEmpty().trim()
                    if (url.isBlank()) return@mapIndexedNotNull null
                    val bps = ((a.itagItem?.bitrate ?: 0).takeIf { it > 0 } ?: (a.averageBitrate.coerceAtLeast(0) * 1000)).toLong()
                    val exactBytes = (a.itagItem?.contentLength ?: 0L).coerceAtLeast(0L)
                        .takeIf { it > 0L } ?: UhMediaExtractorParsers.extractClenFromUrl(url)
                    val resolvedBytes = if (exactBytes > 0L) exactBytes else UhMediaExtractorParsers.estimateBytes(bps, durationSec)
                    val isEst = exactBytes <= 0L && resolvedBytes > 0L
                    val locale = a.audioLocale
                    val lang = locale?.language.orEmpty().lowercase(Locale.ROOT)
                    val langDisplay = locale?.getDisplayLanguage(Locale.ENGLISH)?.takeIf { it.isNotBlank() }.orEmpty()
                        .ifBlank { UhMediaExtractorParsers.resolveLanguageDisplay(lang) }
                    val roleHint = when (a.audioTrackType) {
                        AudioTrackType.ORIGINAL -> "Original"
                        AudioTrackType.DUBBED -> "Dubbed"
                        AudioTrackType.DESCRIPTIVE -> "Descriptive"
                        else -> ""
                    }
                    val trackName = a.audioTrackName?.trim().orEmpty()
                    val suffix = a.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                    val codecTag = UhMediaExtractorParsers.audioCodecLabel(a.codec.orEmpty(), suffix)
                    val outExt = when {
                        codecTag == "Opus" -> "opus"
                        codecTag == "MP3" || suffix == "mp3" -> "mp3"
                        suffix == "webm" -> "webm"
                        else -> "m4a"
                    }
                    val kbps = (bps / 1000L).toInt()
                    val baseRole = listOf(langDisplay, trackName.takeIf { !it.equals(langDisplay, true) }.orEmpty(), roleHint)
                        .filter { it.isNotBlank() && !it.matches(Regex("^audio\\s*\\d*$", RegexOption.IGNORE_CASE)) }
                        .distinct()
                        .joinToString(" • ")
                    val isOriginalDefault = a.audioTrackType == AudioTrackType.ORIGINAL || (!hasExplicitOriginal && idx == 0)
                    UhExtractedAudioTrack(
                        id = "np_a_${lang.ifBlank { "def" }}_${outExt}_$idx",
                        label = UhMediaExtractorParsers.buildRealAudioLabel(baseRole, "", codecTag, kbps, 0),
                        langCode = lang,
                        directUrl = url,
                        ext = outExt,
                        mime = UhMediaSelectionHelpers.mimeForExt(outExt),
                        bitrateBps = bps,
                        sizeBytes = resolvedBytes,
                        isEstimatedSize = isEst,
                        isDefault = isOriginalDefault,
                        sourceEngine = ENGINE_TIER_BETA,
                        codec = codecTag,
                        role = roleHint,
                    )
                },
            )

            val bestMap = LinkedHashMap<String, UhExtractedFormat>()
            (info.videoOnlyStreams + info.videoStreams).forEachIndexed { idx, v ->
                val url = v.content.orEmpty().trim()
                if (url.isBlank()) return@forEachIndexed
                val height = Regex("""(\d+)""").find(v.getResolution().orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                if (height <= 0) return@forEachIndexed
                val fps = v.fps.coerceAtLeast(0)
                val suffix = v.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                val ext = if (suffix == "webm") "webm" else "mp4"
                val bps = (v.itagItem?.bitrate ?: 0).coerceAtLeast(0).toLong()
                val exactBytes = (v.itagItem?.contentLength ?: 0L).coerceAtLeast(0L)
                    .takeIf { it > 0L } ?: UhMediaExtractorParsers.extractClenFromUrl(url)
                val resolvedBytes = if (exactBytes > 0L) exactBytes else UhMediaExtractorParsers.estimateBytes(bps, durationSec)
                val isEst = exactBytes <= 0L && resolvedBytes > 0L
                val badge = UhMediaExtractorParsers.codecBadge(v.codec.orEmpty().lowercase(Locale.ROOT))
                val fpsTag = if (fps >= 50) "$fps" else ""
                val item = UhExtractedFormat(
                    id = "np_v_${height}_${fps}_$idx",
                    label = "${height}p$fpsTag",
                    directUrl = url,
                    ext = ext,
                    mime = UhMediaSelectionHelpers.mimeForExt(ext),
                    height = height,
                    fps = fps,
                    vcodecBadge = badge,
                    bitrateBps = bps,
                    sizeBytes = resolvedBytes,
                    isEstimatedSize = isEst,
                    isVideoOnly = v.isVideoOnly,
                    sourceEngine = ENGINE_TIER_BETA,
                )
                val key = "${item.height}_${item.fps >= 50}_${item.ext}_${item.isVideoOnly}"
                val prev = bestMap[key]
                if (prev == null || item.bitrateBps > prev.bitrateBps || (item.vcodecBadge == "H.264" && prev.vcodecBadge != "H.264")) {
                    bestMap[key] = item
                }
            }

            // Include ALL available subtitle tracks without truncation.
            val subs = info.subtitles.mapIndexedNotNull { idx, s ->
                val sUrl = s.content.orEmpty().trim()
                if (!sUrl.startsWith("http", true)) return@mapIndexedNotNull null
                val lang = s.languageTag.orEmpty().ifBlank { s.locale?.language.orEmpty() }.lowercase(Locale.ROOT)
                val name = s.displayLanguageName.orEmpty().ifBlank { UhMediaExtractorParsers.resolveLanguageDisplay(lang) }
                val ext = s.extension.orEmpty().lowercase(Locale.ROOT).ifBlank { "vtt" }
                UhExtractedSubtitleTrack(
                    id = "np_sub_${idx}_$lang",
                    langCode = lang,
                    label = if (s.isAutoGenerated && !name.contains("auto", true)) "$name (Auto)" else name,
                    url = sUrl,
                    ext = ext,
                    isAutoGenerated = s.isAutoGenerated,
                )
            }.distinctBy {
                "${it.langCode.lowercase(Locale.ROOT)}|${it.label.trim().lowercase(Locale.ROOT)}|${it.isAutoGenerated}"
            }

            val chapters = info.streamSegments.mapIndexedNotNull { idx, seg ->
                val startMs = seg.startTimeSeconds.toLong().coerceAtLeast(0L) * 1000L
                val nextStart = info.streamSegments.getOrNull(idx + 1)?.startTimeSeconds?.toLong()?.times(1000L)
                val endMs = nextStart ?: (durationSec * 1000L)
                if (endMs > startMs) {
                    UhChapterItem(title = seg.title.orEmpty().ifBlank { "Chapter ${idx + 1}" }, startMs = startMs, endMs = endMs)
                } else null
            }

            val videos = UhMediaExtractorParsers.sortVideoFormats(bestMap.values)
            if (videos.isEmpty() && audioTracks.isEmpty()) {
                return Result.failure(IllegalStateException("No playable formats returned"))
            }
            Result.success(
                UhExtractedMedia(
                    pageUrl = canonicalUrl,
                    title = title,
                    uploader = uploader,
                    thumbnailUrl = thumb,
                    durationSec = durationSec,
                    sourceEngine = ENGINE_TIER_BETA,
                    videoFormats = videos,
                    audioTracks = audioTracks,
                    subtitleTracks = subs,
                    chapters = chapters,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Beta extraction failed: ${t.message?.take(120)}")
            Result.failure(t)
        }
    }

    private fun extractPlaylistWithBetaEngine(
        service: StreamingService,
        pageUrl: String,
        fallbackTitle: String,
        fallbackArtwork: String,
        isPrivate: Boolean,
    ): Result<UhExtractedMedia> {
        return try {
            val info = PlaylistInfo.getInfo(service, pageUrl)
            val title = info.name.orEmpty().trim().ifBlank { fallbackTitle.ifBlank { "Playlist" } }
            val uploader = info.uploaderName.orEmpty().trim()
            val thumb = info.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { fallbackArtwork }
            val entries = info.relatedItems
                .filterIsInstance<StreamInfoItem>()
                .take(100)
                .mapIndexedNotNull { idx, item ->
                    val itemUrl = item.url.orEmpty().trim()
                    if (!itemUrl.startsWith("http", true)) return@mapIndexedNotNull null
                    UhPlaylistEntry(
                        id = "np_pl_$idx",
                        title = item.name.orEmpty().trim().ifBlank { "Video ${idx + 1}" },
                        url = itemUrl,
                        durationSec = item.duration.coerceAtLeast(0L),
                        uploader = item.uploaderName.orEmpty().trim(),
                        thumbnailUrl = item.thumbnails.maxByOrNull { it.height }?.url.orEmpty().ifBlank { thumb },
                        index = idx,
                    )
                }
            if (entries.isEmpty()) return Result.failure(IllegalStateException("Playlist had no playable items"))
            Result.success(
                UhExtractedMedia(
                    pageUrl = pageUrl,
                    title = title,
                    uploader = uploader,
                    thumbnailUrl = thumb,
                    durationSec = 0L,
                    sourceEngine = ENGINE_TIER_BETA,
                    videoFormats = emptyList(),
                    audioTracks = emptyList(),
                    playlistEntries = entries,
                    playlistTitle = title,
                    isPlaylist = true,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isPrivate) UHLog.w("media_dl", "Engine Beta playlist failed: ${t.message?.take(120)}")
            Result.failure(t)
        }
    }

    private class UhNewPipeOkHttpDownloader(
        private val client: OkHttpClient,
    ) : Downloader() {
        override fun execute(request: NpRequest): NpResponse {
            val method = request.httpMethod().uppercase(Locale.ROOT)
            val data = request.dataToSend()
            val body = if (method == "POST" || method == "PUT" || method == "PATCH") {
                (data ?: ByteArray(0)).toRequestBody()
            } else null
            val headersBuilder = Headers.Builder()
            request.headers().forEach { (name, values) ->
                values.forEach { v -> headersBuilder.add(name, v) }
            }
            val okReq = Request.Builder().url(request.url()).method(method, body).headers(headersBuilder.build()).build()
            client.newCall(okReq).execute().use { resp ->
                return NpResponse(resp.code, resp.message, resp.headers.toMultimap(), resp.body?.string(), resp.request.url.toString())
            }
        }
    }
}
