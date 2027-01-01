package app.harvester.companion.core.downloads

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.RangedUri
import androidx.media3.exoplayer.dash.manifest.Representation
import app.harvester.companion.core.network.UhHttpClient
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// --- Section: DashManifestModels ---

internal data class DashSegmentJob(
    val index: Int,
    val url: String,
    val startSec: Double,
    val endSec: Double,
    val byteRange: String? = null,
)

internal data class DashTrackSpec(
    val id: String,
    val isAudio: Boolean,
    val height: Int,
    val bandwidth: Long,
    val mime: String,
    val initUrl: String?,
    val initByteRange: String? = null,
    val segments: List<DashSegmentJob>,
    val totalDurationSec: Double,
)

// --- Section: Media3DashManifestParserAndFacade ---

@OptIn(UnstableApi::class)
internal object UhStreamManifestParser {

    suspend fun parseAndSizeHlsVariants(
        hls: UhStreamQualityVariant,
        pageUrl: String,
        durationSec: Long,
        client: OkHttpClient,
    ): List<UhStreamQualityVariant> =
        UhStreamHlsManifestParser.parseAndSizeHlsVariants(hls, pageUrl, durationSec, client)

    fun parseHlsMasterPlaylistText(
        masterUrl: String,
        playlistText: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> =
        UhStreamHlsManifestParser.parseHlsMasterPlaylistText(masterUrl, playlistText, referer, headers, durationSec)

    fun parseHlsMediaPlaylist(
        playlistUrl: String,
        playlistText: String,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        fetchKeys: Boolean = true,
    ): HlsMediaPlaylistParsed =
        UhStreamHlsManifestParser.parseHlsMediaPlaylist(playlistUrl, playlistText, referer, headers, client, fetchKeys)

    suspend fun parseAndSizeDashManifest(
        dash: UhStreamQualityVariant,
        pageUrl: String,
        durationSec: Long,
        client: OkHttpClient,
    ): List<UhStreamQualityVariant> {
        val hdrs = dash.headers.ifEmpty { UhMediaStreamDownloader.capturedHeadersFor(dash.url) }
        val referer = dash.referer.ifBlank { pageUrl }
        val (finalUrl, mpdXml) = fetchText(dash.url, referer, hdrs, client) ?: return emptyList()
        UhMediaStreamDownloader.cacheManifestText(dash.url, finalUrl, mpdXml)
        if (!mpdXml.contains("<MPD", ignoreCase = true)) return emptyList()
        val parsed = parseDashManifestText(finalUrl, mpdXml, referer, hdrs, durationSec)
        val unSized = parsed.filter { it.contentLength <= 0L }.take(6)
        if (unSized.isEmpty()) return parsed

        val tracksById = parseDashTracksForDownload(finalUrl, mpdXml).associateBy { it.id }
        val sampledSizes = withTimeoutOrNull(3_500L) {
            coroutineScope {
                unSized.map { v ->
                    async(Dispatchers.IO) {
                        val repId = v.dashVideoRepId.ifBlank { v.dashAudioRepId }
                        val spec = tracksById[repId] ?: return@async v.id to 0L
                        val avg = sampleAverageSegmentSize(spec.segments.map { it.url }, referer, hdrs, client)
                        v.id to (if (avg > 0L) avg * spec.segments.size else 0L)
                    }
                }.awaitAll().toMap()
            }
        }.orEmpty()
        return parsed.map { v ->
            val sampled = sampledSizes[v.id] ?: 0L
            if (sampled > 0L && v.contentLength <= 0L) v.copy(contentLength = sampled, isEstimatedSize = true) else v
        }
    }

    fun parseDashManifestText(
        manifestUrl: String,
        mpdXml: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> {
        if (isDrmMpd(mpdXml)) return emptyList()
        val mpd = runCatching {
            DashManifestParser().parse(Uri.parse(manifestUrl), ByteArrayInputStream(mpdXml.toByteArray(Charsets.UTF_8)))
        }.getOrNull() ?: return parseDashManifestFallback(manifestUrl, mpdXml, referer, headers, durationSec)

        val effectiveDur = if (mpd.durationMs != C.TIME_UNSET && mpd.durationMs > 0L) {
            mpd.durationMs / 1000L
        } else durationSec

        val audioCandidates = ArrayList<UhStreamQualityVariant>()
        val videoCandidates = ArrayList<UhStreamQualityVariant>()
        val subtitleCandidates = ArrayList<UhExtractedSubtitleTrack>()

        for (pIdx in 0 until mpd.periodCount) {
            val period = mpd.getPeriod(pIdx)
            for (adaptSet in period.adaptationSets) {
                val adaptRole = when {
                    adaptSet.accessibilityDescriptors.isNotEmpty() -> "Descriptive"
                    else -> ""
                }
                for (rep in adaptSet.representations) {
                    val fmt = rep.format
                    if (fmt.drmInitData != null) continue
                    val repId = fmt.id.orEmpty()
                    val bw = fmt.bitrate.takeIf { it > 0 }?.toLong() ?: 0L
                    val w = fmt.width.coerceAtLeast(0)
                    val h = fmt.height.coerceAtLeast(0)
                    val fps = if (fmt.frameRate > 0f) fmt.frameRate.toInt() else 0
                    val mime = fmt.sampleMimeType.orEmpty().ifBlank { fmt.containerMimeType.orEmpty() }
                    val codecs = fmt.codecs.orEmpty()
                    val lang = fmt.language.orEmpty().lowercase(Locale.ROOT)
                    val baseUrl = rep.baseUrls.firstOrNull()?.url?.takeIf { it.isNotBlank() } ?: manifestUrl
                    if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(baseUrl, headers)

                    val isTextSub = adaptSet.type == C.TRACK_TYPE_TEXT ||
                        mime.startsWith("text/", true) ||
                        mime.contains("ttml", true) ||
                        mime.contains("vtt", true)
                    if (isTextSub && !baseUrl.contains(".mpd", true)) {
                        val subExt = when {
                            mime.contains("ttml", true) || baseUrl.contains(".ttml", true) -> "ttml"
                            baseUrl.contains(".srt", true) -> "srt"
                            else -> "vtt"
                        }
                        val exactLabel = fmt.label?.trim()?.takeIf { it.isNotBlank() }
                            ?: resolveLangDisplay(lang).ifBlank { "Subtitles" }
                        subtitleCandidates.add(
                            UhExtractedSubtitleTrack(
                                id = "dash_sub_${subtitleCandidates.size}_$lang",
                                langCode = lang,
                                label = exactLabel,
                                url = baseUrl,
                                ext = subExt,
                                isAutoGenerated = false,
                                httpHeaders = headers,
                            ),
                        )
                        continue
                    }

                    val hasSegIndex = rep.getIndex() != null
                    val isDirectBase = !hasSegIndex && baseUrl != manifestUrl && !baseUrl.contains(".mpd", true)
                    val isAudio = adaptSet.type == C.TRACK_TYPE_AUDIO || mime.startsWith("audio/", true)
                    val clen = UhMediaExtractorParsers.extractClenFromUrl(baseUrl)
                    val estBytes = if (clen > 0L) clen else estimateBytes(bw, effectiveDur)
                    val isEst = clen <= 0L && estBytes > 0L

                    if (isAudio) {
                        val langName = fmt.label?.trim()?.takeIf { it.isNotBlank() }
                            ?: resolveLangDisplay(lang).ifBlank { "Audio Track" }
                        val label = if (bw > 0L) "$langName (${bw / 1000L} kbps)" else langName
                        val codecTag = UhMediaExtractorParsers.audioCodecLabel(codecs, if (mime.contains("webm", true)) "opus" else "m4a")
                        val isDef = (fmt.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0 ||
                            (fmt.roleFlags and C.ROLE_FLAG_MAIN) != 0
                        val role = when {
                            (fmt.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 -> "Descriptive"
                            (fmt.roleFlags and C.ROLE_FLAG_DUB) != 0 -> "Dubbed"
                            isDef -> "Original"
                            else -> adaptRole
                        }
                        audioCandidates.add(
                            UhStreamQualityVariant(
                                id = UUID.randomUUID().toString(),
                                label = label,
                                url = baseUrl,
                                bandwidthBps = bw,
                                kind = if (isDirectBase) "audio" else "audio_extract",
                                mime = if (isDirectBase) mime.ifBlank { "audio/mp4" } else if (codecTag == "Opus") "audio/x-uh-extract-opus" else "audio/x-uh-extract-m4a",
                                referer = referer,
                                headers = headers,
                                dashAudioRepId = repId,
                                contentLength = estBytes,
                                isEstimatedSize = isEst,
                                formatBadge = codecTag.uppercase(Locale.ROOT),
                                langCode = lang,
                                codec = codecTag,
                                role = role,
                                isDefault = isDef,
                            ),
                        )
                    } else if (adaptSet.type == C.TRACK_TYPE_VIDEO || h > 0 || mime.startsWith("video/", true)) {
                        val vCodec = UhMediaExtractorParsers.codecBadge(codecs.lowercase(Locale.ROOT))
                        videoCandidates.add(
                            UhStreamQualityVariant(
                                id = UUID.randomUUID().toString(),
                                label = buildQualityLabel(h, fmt.label.orEmpty(), "DASH Video"),
                                url = if (isDirectBase) baseUrl else manifestUrl,
                                width = w,
                                height = h,
                                fps = fps,
                                bandwidthBps = bw,
                                kind = if (isDirectBase) "video" else "dash",
                                mime = if (isDirectBase) mime.ifBlank { "video/mp4" } else "application/dash+xml",
                                referer = referer,
                                headers = headers,
                                dashVideoRepId = repId,
                                contentLength = estBytes,
                                isEstimatedSize = isEst,
                                formatBadge = if (isDirectBase) (if (mime.contains("webm", true)) "WEBM" else "MP4") else vCodec.ifBlank { "DASH" },
                                codec = vCodec,
                            ),
                        )
                    }
                }
            }
        }

        val allRepPairs = audioCandidates
            .filter { it.dashAudioRepId.isNotBlank() }
            .distinctBy { "${it.langCode}|${it.dashAudioRepId}" }
            .map { a ->
                val baseLabel = a.label.substringBefore(" (")
                val tag = if (a.langCode.isNotBlank()) "${a.langCode}|$baseLabel" else baseLabel
                a.dashAudioRepId to tag
            }
        val bestAudio = audioCandidates.maxByOrNull { it.bandwidthBps }
        val subsList = subtitleCandidates.distinctBy { "${it.langCode}|${it.url}" }
        val pairedVideos = videoCandidates.map { v ->
            if (bestAudio != null && (v.url != bestAudio.url || v.dashVideoRepId != bestAudio.dashVideoRepId)) {
                v.copy(
                    url = manifestUrl,
                    kind = "dash",
                    mime = if (allRepPairs.size > 1) "video/x-matroska" else "application/dash+xml",
                    dashAudioRepId = bestAudio.dashAudioRepId,
                    pairedAudioUrl = bestAudio.url,
                    formatBadge = if (allRepPairs.size > 1) "MKV" else v.formatBadge,
                    allAudioDashRepIds = allRepPairs,
                    subtitleTracks = subsList,
                    isVideoOnly = true,
                )
            } else {
                v.copy(subtitleTracks = subsList)
            }
        }
        return (pairedVideos + audioCandidates).distinctBy {
            "${it.height}_${it.kind}_${it.url}_${it.dashVideoRepId}_${it.dashAudioRepId}_${it.label}"
        }
    }

    private fun parseDashManifestFallback(
        manifestUrl: String,
        mpdXml: String,
        referer: String,
        headers: Map<String, String>,
        durationSec: Long,
    ): List<UhStreamQualityVariant> {
        val audioCandidates = ArrayList<UhStreamQualityVariant>()
        val videoCandidates = ArrayList<UhStreamQualityVariant>()

        val adaptRe = Regex("""<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>""", RegexOption.IGNORE_CASE)
        val repRe = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
        val baseUrlRe = Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE)

        adaptRe.findAll(mpdXml).forEach { adaptMatch ->
            val adaptAttrs = adaptMatch.groupValues[1]
            val adaptBody = adaptMatch.groupValues[2]
            val adaptMime = Regex("""mimeType="([^"]+)"""", RegexOption.IGNORE_CASE).find(adaptAttrs)?.groupValues?.get(1).orEmpty()
            val adaptContentType = Regex("""contentType="([^"]+)"""", RegexOption.IGNORE_CASE).find(adaptAttrs)?.groupValues?.get(1).orEmpty()
            val isAdaptAudio = adaptContentType.equals("audio", true) || adaptMime.startsWith("audio/", true)

            repRe.findAll(adaptBody).forEach { repMatch ->
                val repAttrs = repMatch.groupValues[1]
                val repBody = repMatch.groupValues[2]
                val repId = Regex("""id="([^"]+)"""", RegexOption.IGNORE_CASE).find(repAttrs)?.groupValues?.get(1).orEmpty()
                val bw = Regex("""bandwidth="(\d+)"""", RegexOption.IGNORE_CASE).find(repAttrs)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val w = Regex("""width="(\d+)"""", RegexOption.IGNORE_CASE).find(repAttrs)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val h = Regex("""height="(\d+)"""", RegexOption.IGNORE_CASE).find(repAttrs)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val repMime = Regex("""mimeType="([^"]+)"""", RegexOption.IGNORE_CASE).find(repAttrs)?.groupValues?.get(1).orEmpty().ifBlank { adaptMime }
                val isAudio = isAdaptAudio || repMime.startsWith("audio/", true)

                val rawBaseUrl = baseUrlRe.find(repBody)?.groupValues?.get(1)?.trim()?.replace("&amp;", "&").orEmpty()
                val baseUrl = if (rawBaseUrl.isNotBlank()) resolveRelativeUrl(manifestUrl, rawBaseUrl) ?: manifestUrl else manifestUrl
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(baseUrl, headers)

                if (isAudio) {
                    audioCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = if (bw > 0L) "Audio (${bw / 1000L} kbps)" else "Audio",
                            url = baseUrl,
                            bandwidthBps = bw,
                            kind = "audio",
                            mime = repMime.ifBlank { "audio/mp4" },
                            referer = referer,
                            headers = headers,
                            dashAudioRepId = repId,
                            formatBadge = "M4A",
                        ),
                    )
                } else if (h > 0 || repMime.startsWith("video/", true)) {
                    videoCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = if (h > 0) "${h}p" else "DASH Video",
                            url = manifestUrl,
                            width = w,
                            height = h,
                            bandwidthBps = bw,
                            kind = "dash",
                            mime = repMime.ifBlank { "video/mp4" },
                            referer = referer,
                            headers = headers,
                            dashVideoRepId = repId,
                            formatBadge = "MP4",
                        ),
                    )
                }
            }
        }

        val bestAudio = audioCandidates.maxByOrNull { it.bandwidthBps }
        val pairedVideos = videoCandidates.map { v ->
            if (bestAudio != null) {
                v.copy(
                    dashAudioRepId = bestAudio.dashAudioRepId,
                    pairedAudioUrl = bestAudio.url,
                    isVideoOnly = true,
                )
            } else v
        }
        return (pairedVideos + audioCandidates)
    }

    fun parseDashTracksForDownload(manifestUrl: String, mpdXml: String): List<DashTrackSpec> {
        val mpd = runCatching {
            DashManifestParser().parse(Uri.parse(manifestUrl), ByteArrayInputStream(mpdXml.toByteArray(Charsets.UTF_8)))
        }.getOrNull() ?: return emptyList()

        val manifestDurSec = if (mpd.durationMs != C.TIME_UNSET && mpd.durationMs > 0L) mpd.durationMs / 1000.0 else 0.0
        val tracks = ArrayList<DashTrackSpec>()

        for (pIdx in 0 until mpd.periodCount) {
            val period = mpd.getPeriod(pIdx)
            val periodDurMs = mpd.getPeriodDurationMs(pIdx)
            val periodDurSec = if (periodDurMs != C.TIME_UNSET && periodDurMs > 0L) {
                periodDurMs / 1000.0
            } else manifestDurSec
            val periodDurUs = if (periodDurSec > 0.0) (periodDurSec * 1_000_000.0).toLong() else C.TIME_UNSET

            for (adaptSet in period.adaptationSets) {
                if (adaptSet.type == C.TRACK_TYPE_TEXT) continue
                for (rep: Representation in adaptSet.representations) {
                    val fmt = rep.format
                    if (fmt.drmInitData != null) continue
                    val repId = fmt.id.orEmpty()
                    val repMime = fmt.sampleMimeType.orEmpty().ifBlank { fmt.containerMimeType.orEmpty() }
                    val isAudio = adaptSet.type == C.TRACK_TYPE_AUDIO || repMime.startsWith("audio/", true)
                    val baseUrl = rep.baseUrls.firstOrNull()?.url?.takeIf { it.isNotBlank() } ?: manifestUrl
                    val initRanged = rep.initializationUri
                    val initUrl = initRanged?.resolveUriString(baseUrl)
                    val initRange = formatRangedUriHeader(initRanged)

                    val segIndex = rep.getIndex()
                    val segs = ArrayList<DashSegmentJob>()
                    var trackDur = periodDurSec

                    if (segIndex != null) {
                        val countLong = segIndex.getSegmentCount(periodDurUs)
                        if (countLong > 0L) {
                            val firstNum = segIndex.getFirstSegmentNum()
                            val count = countLong.toInt().coerceAtMost(4000)
                            for (i in 0 until count) {
                                val segNum = firstNum + i
                                val ranged: RangedUri = segIndex.getSegmentUrl(segNum)
                                val segUrl = ranged.resolveUriString(baseUrl)
                                val startSec = segIndex.getTimeUs(segNum).coerceAtLeast(0L) / 1_000_000.0
                                val durUs = segIndex.getDurationUs(segNum, periodDurUs).coerceAtLeast(1L)
                                val endSec = startSec + (durUs / 1_000_000.0)
                                segs.add(DashSegmentJob(i, segUrl, startSec, endSec, formatRangedUriHeader(ranged)))
                                trackDur = maxOf(trackDur, endSec)
                            }
                        }
                    } else if (!baseUrl.contains(".mpd", true)) {
                        segs.add(DashSegmentJob(0, baseUrl, 0.0, periodDurSec))
                    }

                    if (segs.isNotEmpty()) {
                        tracks.add(
                            DashTrackSpec(
                                id = repId,
                                isAudio = isAudio,
                                height = fmt.height.coerceAtLeast(0),
                                bandwidth = fmt.bitrate.takeIf { it > 0 }?.toLong() ?: 0L,
                                mime = repMime,
                                initUrl = initUrl,
                                initByteRange = initRange,
                                segments = segs,
                                totalDurationSec = trackDur,
                            ),
                        )
                    }
                }
            }
        }
        return tracks
    }

    private fun formatRangedUriHeader(ranged: RangedUri?): String? {
        if (ranged == null) return null
        if (ranged.length <= 0L || ranged.length == C.LENGTH_UNSET.toLong() || ranged.start < 0L) return null
        return "bytes=${ranged.start}-${ranged.start + ranged.length - 1L}"
    }

    // --- Section: SegmentSamplingAndUtilities ---

    internal fun sampleAverageSegmentSize(
        urls: List<String>,
        referer: String,
        headers: Map<String, String>,
        client: OkHttpClient,
    ): Long {
        if (urls.isEmpty()) return 0L
        val indices = listOf(0, urls.size / 2, urls.lastIndex).distinct().take(3)
        var total = 0L
        var count = 0
        for (i in indices) {
            val sz = UhMediaLinkDiscoveryHelper.probeRemoteContentLength(urls[i], referer, headers)
            if (sz > 512L) {
                total += sz
                count++
            }
        }
        return if (count > 0) total / count else 0L
    }

    internal fun fetchText(
        url: String,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
    ): Pair<String, String>? {
        UhMediaStreamDownloader.cachedManifestTextFor(url)?.let { return it }
        return runCatching {
            val merged = UhMediaStreamDownloader.capturedHeadersFor(url) + headers
            val ua = merged.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: UhHttpClient.DEFAULT_USER_AGENT
            val req = Request.Builder().url(url).get().header("User-Agent", ua).apply {
                val ref = merged.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: referer?.takeIf { it.isNotBlank() }
                if (!ref.isNullOrBlank()) header("Referer", ref)
                merged.forEach { (k, v) -> if (!k.equals("User-Agent", true) && !k.equals("Referer", true) && v.isNotBlank()) header(k, v) }
            }.build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.request.url.toString() to resp.body?.string().orEmpty()
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    internal fun fetchBytes(url: String, referer: String?, headers: Map<String, String>, client: OkHttpClient): ByteArray? =
        runCatching {
            val merged = UhMediaStreamDownloader.capturedHeadersFor(url) + headers
            val ua = merged.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: UhHttpClient.DEFAULT_USER_AGENT
            val req = Request.Builder().url(url).get().header("User-Agent", ua).apply {
                val ref = merged.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: referer?.takeIf { it.isNotBlank() }
                if (!ref.isNullOrBlank()) header("Referer", ref)
                merged.forEach { (k, v) -> if (!k.equals("User-Agent", true) && !k.equals("Referer", true) && v.isNotBlank()) header(k, v) }
            }.build()
            client.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.bytes() else null }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    fun isDrmMpd(xml: String): Boolean =
        xml.contains("<ContentProtection", ignoreCase = true) &&
            (xml.contains("cenc", true) || xml.contains("edef8ba9", true) || xml.contains("widevine", true))

    fun parseHlsByteRangeHeader(spec: String, defaultOffset: Long): Pair<String?, Long> {
        val parts = spec.split('@')
        val len = parts.getOrNull(0)?.toLongOrNull() ?: return null to defaultOffset
        val offset = parts.getOrNull(1)?.toLongOrNull() ?: defaultOffset
        if (len <= 0L || offset < 0L) return null to defaultOffset
        val end = offset + len - 1L
        return "bytes=$offset-$end" to (end + 1L)
    }

    internal fun estimateBytes(bps: Long, durationSec: Long): Long =
        if (bps > 0L && durationSec > 0L) (bps * durationSec) / 8L else 0L

    internal fun buildQualityLabel(height: Int, name: String, fallback: String): String = when {
        height > 0 -> "${height}p"
        name.isNotBlank() -> name
        else -> fallback
    }

    internal fun resolveLangDisplay(lang: String): String =
        if (lang.isBlank()) "" else Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH).ifBlank { lang.uppercase(Locale.ROOT) }

    fun resolveRelativeUrl(baseUrl: String, rel: String): String? =
        runCatching { URI(baseUrl).resolve(rel.trim()).toString() }.getOrNull()
}
