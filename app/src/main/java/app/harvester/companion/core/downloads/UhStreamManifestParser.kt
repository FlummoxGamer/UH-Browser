package app.harvester.companion.core.downloads

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import app.harvester.companion.core.network.UhHttpClient
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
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
)

internal data class DashTrackSpec(
    val id: String,
    val isAudio: Boolean,
    val height: Int,
    val bandwidth: Long,
    val mime: String,
    val initUrl: String?,
    val segments: List<DashSegmentJob>,
    val totalDurationSec: Double,
)

// --- Section: DashManifestParserAndFacade ---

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

    @OptIn(UnstableApi::class)
    fun parseDashManifestText(
        manifestUrl: String,
        mpdXml: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> {
        if (isDrmMpd(mpdXml)) return emptyList()
        val media3Manifest = runCatching {
            DashManifestParser().parse(Uri.parse(manifestUrl), mpdXml.byteInputStream())
        }.getOrNull()
        if (media3Manifest != null && media3Manifest.periodCount > 0) {
            val mapped = mapMedia3DashManifest(
                manifestUrl = manifestUrl,
                manifest = media3Manifest,
                referer = referer,
                headers = headers,
                durationSec = durationSec,
            )
            if (mapped.isNotEmpty()) return mapped
        }
        return parseDashManifestRegex(manifestUrl, mpdXml, referer, headers, durationSec)
    }

    @OptIn(UnstableApi::class)
    private fun mapMedia3DashManifest(
        manifestUrl: String,
        manifest: DashManifest,
        referer: String,
        headers: Map<String, String>,
        durationSec: Long,
    ): List<UhStreamQualityVariant> {
        val mpdDurSec = manifest.durationMs.takeIf { it != C.TIME_UNSET && it > 0L }?.let { it / 1000L } ?: 0L
        val effectiveDur = if (mpdDurSec > 0L) mpdDurSec else durationSec
        val audioCandidates = ArrayList<UhStreamQualityVariant>()
        val videoCandidates = ArrayList<UhStreamQualityVariant>()
        val subtitleCandidates = ArrayList<UhExtractedSubtitleTrack>()
        val audioCodecRegex = Regex("""^(mp4a|opus|vorbis|ec-3|ac-3|flac|aac).*""", RegexOption.IGNORE_CASE)

        val period = manifest.getPeriod(0)
        for (adapt in period.adaptationSets) {
            for (rep in adapt.representations) {
                val f = rep.format
                val repId = f.id.orEmpty()
                val bw = f.bitrate.coerceAtLeast(0).toLong()
                val w = f.width.coerceAtLeast(0)
                val h = f.height.coerceAtLeast(0)
                val mime = (f.sampleMimeType ?: f.containerMimeType).orEmpty()
                val codecs = f.codecs.orEmpty()
                val lang = f.language.orEmpty().lowercase(Locale.ROOT)
                val baseUrl = rep.baseUrls.firstOrNull()?.url?.takeIf { it.isNotBlank() }
                    ?.let { resolveRelativeUrl(manifestUrl, it) ?: it }
                val segIndex = rep.index
                val periodDurUs = manifest.getPeriodDurationUs(0).takeIf { it != C.TIME_UNSET && it > 0L } ?: C.TIME_UNSET
                val segCount = if (segIndex != null && periodDurUs != C.TIME_UNSET) {
                    runCatching { segIndex.getSegmentCount(periodDurUs) }.getOrDefault(0L)
                } else {
                    0L
                }
                val isDirectBase = baseUrl != null && !baseUrl.contains(".mpd", true) && segCount <= 1L
                val targetUrl = if (isDirectBase && baseUrl != null) baseUrl else manifestUrl
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(targetUrl, headers)

                val isTextSub = adapt.type == C.TRACK_TYPE_TEXT ||
                    mime.startsWith("text/", true) || mime.contains("ttml", true) || mime.contains("vtt", true)
                if (isTextSub && baseUrl != null && !baseUrl.contains(".mpd", true)) {
                    val subExt = when {
                        mime.contains("ttml", true) || baseUrl.contains(".ttml", true) -> "ttml"
                        baseUrl.contains(".srt", true) -> "srt"
                        else -> "vtt"
                    }
                    val subLabel = f.label.orEmpty().trim().ifBlank { resolveLangDisplay(lang).ifBlank { "Subtitles" } }
                    subtitleCandidates.add(
                        UhExtractedSubtitleTrack(
                            id = "dash_sub_${subtitleCandidates.size}_$lang",
                            langCode = lang,
                            label = subLabel,
                            url = baseUrl,
                            ext = subExt,
                            isAutoGenerated = (f.roleFlags and C.ROLE_FLAG_TRANSCRIBES_DIALOG) != 0,
                            httpHeaders = headers,
                        ),
                    )
                    continue
                }

                val isAudio = adapt.type == C.TRACK_TYPE_AUDIO || mime.startsWith("audio/", true) ||
                    (w == 0 && h == 0 && !mime.startsWith("video/", true) && audioCodecRegex.matches(codecs.trim()))
                val clen = UhMediaExtractorParsers.extractClenFromUrl(targetUrl)
                val estBytes = if (clen > 0L) clen else estimateBytes(bw, effectiveDur)
                val isEst = clen <= 0L && estBytes > 0L
                val adaptRole = when {
                    (f.roleFlags and C.ROLE_FLAG_MAIN) != 0 -> "Original"
                    (f.roleFlags and C.ROLE_FLAG_DUB) != 0 -> "Dubbed"
                    (f.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 -> "Descriptive"
                    else -> ""
                }
                if (isAudio) {
                    val langName = f.label.orEmpty().trim().ifBlank { resolveLangDisplay(lang).ifBlank { "Audio Track" } }
                    val label = if (bw > 0) "$langName (${bw / 1000L} kbps)" else langName
                    val codecTag = UhMediaExtractorParsers.audioCodecLabel(codecs, if (mime.contains("webm", true)) "opus" else "m4a")
                    audioCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = label,
                            url = targetUrl,
                            bandwidthBps = bw,
                            kind = if (isDirectBase) "audio" else "audio_extract",
                            mime = if (isDirectBase) mime.ifBlank { "audio/mp4" } else "audio/x-uh-extract-m4a",
                            referer = referer,
                            headers = headers,
                            dashAudioRepId = repId,
                            contentLength = estBytes,
                            isEstimatedSize = isEst,
                            formatBadge = codecTag.uppercase(Locale.ROOT),
                            langCode = lang,
                            codec = codecTag,
                            role = adaptRole,
                            isDefault = adaptRole == "Original" || (f.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0,
                        ),
                    )
                } else if (h > 0 || mime.startsWith("video/", true) || isDirectBase) {
                    val vCodec = UhMediaExtractorParsers.codecBadge(codecs.lowercase(Locale.ROOT))
                    val fps = if (f.frameRate > 0f) f.frameRate.toInt() else 0
                    videoCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = buildQualityLabel(h, f.label.orEmpty(), "DASH Video"),
                            url = targetUrl,
                            width = w,
                            height = h,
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
                            fps = fps,
                        ),
                    )
                }
            }
        }
        return pairDashVideosAndAudios(manifestUrl, videoCandidates, audioCandidates, subtitleCandidates)
    }

    private fun pairDashVideosAndAudios(
        manifestUrl: String,
        videoCandidates: List<UhStreamQualityVariant>,
        audioCandidates: List<UhStreamQualityVariant>,
        subtitleCandidates: List<UhExtractedSubtitleTrack>,
    ): List<UhStreamQualityVariant> {
        val allRepPairs = audioCandidates
            .filter { it.dashAudioRepId.isNotBlank() }
            .distinctBy { "${it.langCode}|${it.dashAudioRepId}" }
            .map { a ->
                val baseLabel = a.label.substringBefore(" (")
                val tag = if (a.langCode.isNotBlank()) "${a.langCode}|$baseLabel" else baseLabel
                a.dashAudioRepId to tag
            }
        val bestAudio = audioCandidates.maxByOrNull { it.bandwidthBps }
        val subsList = subtitleCandidates.distinctBy { "${it.langCode}|${it.label.lowercase(Locale.ROOT)}|${it.url}" }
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

    private fun parseDashManifestRegex(
        manifestUrl: String,
        mpdXml: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> {
        val mpdDurSec = parseIsoDurationSec(
            Regex("""mediaPresentationDuration="([^"]+)"""", RegexOption.IGNORE_CASE).find(mpdXml)?.groupValues?.getOrNull(1),
        ).toLong()
        val effectiveDur = if (mpdDurSec > 0L) mpdDurSec else durationSec

        val audioCandidates = ArrayList<UhStreamQualityVariant>()
        val videoCandidates = ArrayList<UhStreamQualityVariant>()
        val subtitleCandidates = ArrayList<UhExtractedSubtitleTrack>()
        val adaptRegex = Regex("""<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>""", RegexOption.IGNORE_CASE)
        val repRegex = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
        val audioCodecRegex = Regex("""^(mp4a|opus|vorbis|ec-3|ac-3|flac|aac).*""", RegexOption.IGNORE_CASE)
        val adaptMatches = adaptRegex.findAll(mpdXml).toList()
        val blocks = if (adaptMatches.isNotEmpty()) adaptMatches.map { it.groupValues[1] to it.groupValues[2] } else listOf("" to mpdXml)

        for ((adaptAttrs, adaptBody) in blocks) {
            val adaptMime = xmlAttr(adaptAttrs, "mimeType").orEmpty()
            val adaptType = xmlAttr(adaptAttrs, "contentType").orEmpty()
            val adaptLang = xmlAttr(adaptAttrs, "lang").orEmpty().lowercase(Locale.ROOT)
            val adaptCodecs = xmlAttr(adaptAttrs, "codecs").orEmpty()
            val adaptLabel = xmlAttr(adaptAttrs, "label")?.trim().orEmpty().ifBlank { extractFirstTagText(adaptBody, "Label").orEmpty() }
            val adaptRole = extractDashRole(adaptBody)
            for (m in repRegex.findAll(adaptBody)) {
                val attrs = m.groupValues[1]
                val body = m.groupValues[2]
                val repId = xmlAttr(attrs, "id").orEmpty()
                val bw = xmlAttr(attrs, "bandwidth")?.toLongOrNull() ?: 0L
                val w = xmlAttr(attrs, "width")?.toIntOrNull() ?: 0
                val h = xmlAttr(attrs, "height")?.toIntOrNull() ?: 0
                val mime = xmlAttr(attrs, "mimeType").orEmpty().ifBlank { adaptMime }
                val codecs = xmlAttr(attrs, "codecs").orEmpty().ifBlank { adaptCodecs }
                val lang = xmlAttr(attrs, "lang").orEmpty().lowercase(Locale.ROOT).ifBlank { adaptLang }
                val repLabel = xmlAttr(attrs, "label")?.trim().orEmpty().ifBlank { adaptLabel }
                val baseUrlRaw = extractFirstTagText(body, "BaseURL")
                val hasTemplate = body.contains("<SegmentTemplate", true) || adaptBody.contains("<SegmentTemplate", true)
                val targetUrl = if (!hasTemplate && baseUrlRaw != null) {
                    resolveRelativeUrl(manifestUrl, unescapeXml(baseUrlRaw)) ?: manifestUrl
                } else manifestUrl
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(targetUrl, headers)

                val isTextSub = mime.startsWith("text/", true) || mime.contains("ttml", true) ||
                    mime.contains("vtt", true) || adaptType.equals("text", true)
                if (isTextSub && !targetUrl.contains(".mpd", true)) {
                    val subExt = when {
                        mime.contains("ttml", true) || targetUrl.contains(".ttml", true) -> "ttml"
                        targetUrl.contains(".srt", true) -> "srt"
                        else -> "vtt"
                    }
                    subtitleCandidates.add(
                        UhExtractedSubtitleTrack(
                            id = "dash_sub_${subtitleCandidates.size}_$lang",
                            langCode = lang,
                            label = repLabel.ifBlank { resolveLangDisplay(lang).ifBlank { "Subtitles" } },
                            url = targetUrl,
                            ext = subExt,
                            isAutoGenerated = false,
                            httpHeaders = headers,
                        ),
                    )
                    continue
                }
                val isDirectBase = !hasTemplate && baseUrlRaw != null && !targetUrl.contains(".mpd", true)
                val isAudio = mime.startsWith("audio/", true) || adaptType.equals("audio", true) ||
                    (w == 0 && h == 0 && !mime.startsWith("video/", true) && audioCodecRegex.matches(codecs.trim()))
                val clen = UhMediaExtractorParsers.extractClenFromUrl(targetUrl)
                val estBytes = if (clen > 0L) clen else estimateBytes(bw, effectiveDur)
                val isEst = clen <= 0L && estBytes > 0L
                if (isAudio) {
                    val langName = repLabel.ifBlank { resolveLangDisplay(lang).ifBlank { "Audio Track" } }
                    val label = if (bw > 0) "$langName (${bw / 1000L} kbps)" else langName
                    val codecTag = UhMediaExtractorParsers.audioCodecLabel(codecs, if (mime.contains("webm", true)) "opus" else "m4a")
                    audioCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = label,
                            url = targetUrl,
                            bandwidthBps = bw,
                            kind = if (isDirectBase) "audio" else "audio_extract",
                            mime = if (isDirectBase) mime.ifBlank { "audio/mp4" } else "audio/x-uh-extract-m4a",
                            referer = referer,
                            headers = headers,
                            dashAudioRepId = repId,
                            contentLength = estBytes,
                            isEstimatedSize = isEst,
                            formatBadge = codecTag.uppercase(Locale.ROOT),
                            langCode = lang,
                            codec = codecTag,
                            role = adaptRole,
                            isDefault = adaptRole == "Original",
                        ),
                    )
                } else if (h > 0 || mime.startsWith("video/", true) || isDirectBase) {
                    val vCodec = UhMediaExtractorParsers.codecBadge(codecs.lowercase(Locale.ROOT))
                    videoCandidates.add(
                        UhStreamQualityVariant(
                            id = UUID.randomUUID().toString(),
                            label = buildQualityLabel(h, repLabel, "DASH Video"),
                            url = targetUrl,
                            width = w,
                            height = h,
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
        return pairDashVideosAndAudios(manifestUrl, videoCandidates, audioCandidates, subtitleCandidates)
    }

    fun parseDashTracksForDownload(manifestUrl: String, mpdXml: String): List<DashTrackSpec> {
        val mpdDurationSec = parseIsoDurationSec(
            Regex("""mediaPresentationDuration="([^"]+)"""", RegexOption.IGNORE_CASE).find(mpdXml)?.groupValues?.getOrNull(1),
        )
        val mpdBaseUrl = extractFirstTagText(mpdXml.substringBefore("<Period", mpdXml), "BaseURL")
            ?.let { resolveRelativeUrl(manifestUrl, unescapeXml(it)) } ?: manifestUrl
        val tracks = ArrayList<DashTrackSpec>()
        val adaptRegex = Regex("""<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>""", RegexOption.IGNORE_CASE)
        val repRegex = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
        val adaptMatches = adaptRegex.findAll(mpdXml).toList()
        val blocks = if (adaptMatches.isNotEmpty()) adaptMatches.map { it.groupValues[1] to it.groupValues[2] } else listOf("" to mpdXml)

        for ((adaptAttrs, adaptBody) in blocks) {
            val adaptMime = xmlAttr(adaptAttrs, "mimeType").orEmpty()
            val adaptContentType = xmlAttr(adaptAttrs, "contentType").orEmpty()
            val adaptBase = extractFirstTagText(adaptBody.substringBefore("<Representation", adaptBody), "BaseURL")
                ?.let { resolveRelativeUrl(mpdBaseUrl, unescapeXml(it)) } ?: mpdBaseUrl
            val adaptTemplate = extractSegmentTemplate(adaptBody.substringBefore("<Representation", adaptBody))

            for (repMatch in repRegex.findAll(adaptBody)) {
                val repAttrs = repMatch.groupValues[1]
                val repBody = repMatch.groupValues[2]
                val repId = xmlAttr(repAttrs, "id").orEmpty()
                val repMime = xmlAttr(repAttrs, "mimeType").orEmpty().ifBlank { adaptMime }
                val bw = xmlAttr(repAttrs, "bandwidth")?.toLongOrNull() ?: 0L
                val h = xmlAttr(repAttrs, "height")?.toIntOrNull() ?: 0
                val repCodecs = xmlAttr(repAttrs, "codecs").orEmpty().ifBlank { xmlAttr(adaptAttrs, "codecs").orEmpty() }
                val isAudio = repMime.startsWith("audio/", true) || adaptContentType.equals("audio", true) ||
                    (h == 0 && !repMime.startsWith("video/", true) &&
                        Regex("""^(mp4a|opus|vorbis|ec-3|ac-3|flac|aac).*""", RegexOption.IGNORE_CASE).matches(repCodecs.trim()))

                val repBase = extractFirstTagText(repBody, "BaseURL")?.let { resolveRelativeUrl(adaptBase, unescapeXml(it)) }
                val segTemplate = extractSegmentTemplate(repBody) ?: adaptTemplate
                val segList = extractSegmentList(repBody, repBase ?: adaptBase, mpdDurationSec)

                val (initUrl, segs, trackDur) = when {
                    segTemplate != null -> expandSegmentTemplate(segTemplate, repBase ?: adaptBase, repId, bw, mpdDurationSec)
                    segList != null -> segList
                    repBase != null && !repBase.contains(".mpd", true) -> Triple(null, listOf(DashSegmentJob(0, repBase, 0.0, mpdDurationSec)), mpdDurationSec)
                    else -> Triple(null, emptyList(), 0.0)
                }
                if (segs.isNotEmpty()) {
                    tracks.add(DashTrackSpec(repId, isAudio, h, bw, repMime, initUrl, segs, trackDur))
                }
            }
        }
        return tracks
    }

    private data class DashSegTemplate(
        val init: String?,
        val media: String?,
        val timescale: Long,
        val duration: Long,
        val startNumber: Long,
        val timelineXml: String?,
    )

    private fun extractSegmentTemplate(xml: String): DashSegTemplate? {
        val m = Regex("""<SegmentTemplate\b([^>]*)(?:/>|>([\s\S]*?)</SegmentTemplate>)""", RegexOption.IGNORE_CASE).find(xml) ?: return null
        val attrs = m.groupValues[1]
        val body = m.groupValues.getOrNull(2).orEmpty()
        val media = xmlAttr(attrs, "media")?.let(::unescapeXml) ?: return null
        val timeline = Regex("""<SegmentTimeline\b[^>]*>([\s\S]*?)</SegmentTimeline>""", RegexOption.IGNORE_CASE).find(body)?.groupValues?.getOrNull(1)
        return DashSegTemplate(
            init = xmlAttr(attrs, "initialization")?.let(::unescapeXml),
            media = media,
            timescale = xmlAttr(attrs, "timescale")?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L,
            duration = xmlAttr(attrs, "duration")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            startNumber = xmlAttr(attrs, "startNumber")?.toLongOrNull() ?: 1L,
            timelineXml = timeline,
        )
    }

    private fun expandSegmentTemplate(
        template: DashSegTemplate,
        baseUrl: String,
        repId: String,
        bandwidth: Long,
        mpdDurationSec: Double,
    ): Triple<String?, List<DashSegmentJob>, Double> {
        val initUrl = template.init?.let { raw ->
            resolveRelativeUrl(baseUrl, substituteDashVars(raw, repId, bandwidth, template.startNumber, 0L))
        }
        val mediaTpl = template.media ?: return Triple(initUrl, emptyList(), 0.0)
        val segs = ArrayList<DashSegmentJob>()
        val scale = template.timescale.toDouble()
        var totalDurSec = 0.0

        if (!template.timelineXml.isNullOrBlank()) {
            val sRegex = Regex("""<S\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
            var currentTime = 0L
            var currentNumber = template.startNumber
            var baseOriginTime: Long? = null
            for (s in sRegex.findAll(template.timelineXml)) {
                val a = s.groupValues[1]
                val t = xmlAttr(a, "t")?.toLongOrNull()
                val d = xmlAttr(a, "d")?.toLongOrNull() ?: 0L
                val rRaw = xmlAttr(a, "r")?.toLongOrNull() ?: 0L
                if (t != null) currentTime = t
                if (baseOriginTime == null) baseOriginTime = currentTime
                val repeats = if (rRaw < 0L && d > 0L && mpdDurationSec > 0.0) {
                    val remaining = ((mpdDurationSec * template.timescale).toLong() - (currentTime - baseOriginTime)).coerceAtLeast(0L)
                    (remaining / d).coerceIn(0L, 4000L)
                } else rRaw.coerceIn(0L, 4000L)

                for (step in 0L..repeats) {
                    val startSec = ((currentTime - baseOriginTime).coerceAtLeast(0L)) / scale
                    val durSec = (d.coerceAtLeast(1L)) / scale
                    val endSec = startSec + durSec
                    resolveRelativeUrl(baseUrl, substituteDashVars(mediaTpl, repId, bandwidth, currentNumber, currentTime))?.let { url ->
                        segs.add(DashSegmentJob(segs.size, url, startSec, endSec))
                    }
                    totalDurSec = maxOf(totalDurSec, endSec)
                    currentNumber++
                    currentTime += d
                    if (segs.size >= 4000) break
                }
                if (segs.size >= 4000) break
            }
        } else if (template.duration > 0L && mpdDurationSec > 0.0) {
            val segDurSec = template.duration.toDouble() / scale
            val count = ceil(mpdDurationSec / segDurSec).toInt().coerceIn(1, 4000)
            for (i in 0 until count) {
                val startSec = i * segDurSec
                val endSec = startSec + segDurSec
                resolveRelativeUrl(baseUrl, substituteDashVars(mediaTpl, repId, bandwidth, template.startNumber + i, i * template.duration))?.let { url ->
                    segs.add(DashSegmentJob(i, url, startSec, endSec))
                }
            }
            totalDurSec = mpdDurationSec
        }
        return Triple(initUrl, segs, totalDurSec)
    }

    private fun extractSegmentList(xml: String, baseUrl: String, mpdDurationSec: Double): Triple<String?, List<DashSegmentJob>, Double>? {
        val m = Regex("""<SegmentList\b([^>]*)>([\s\S]*?)</SegmentList>""", RegexOption.IGNORE_CASE).find(xml) ?: return null
        val attrs = m.groupValues[1]
        val body = m.groupValues[2]
        val scale = xmlAttr(attrs, "timescale")?.toLongOrNull()?.coerceAtLeast(1L)?.toDouble() ?: 1.0
        val segDurRaw = xmlAttr(attrs, "duration")?.toLongOrNull() ?: 0L
        val segDurSec = if (segDurRaw > 0L) segDurRaw / scale else 0.0
        val initUrl = Regex("""<Initialization\b[^>]*sourceURL="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.getOrNull(1)?.let { resolveRelativeUrl(baseUrl, unescapeXml(it)) }
        val urls = Regex("""<SegmentURL\b[^>]*media="([^"]+)"""", RegexOption.IGNORE_CASE)
            .findAll(body)
            .mapNotNull { resolveRelativeUrl(baseUrl, unescapeXml(it.groupValues[1])) }
            .toList()
        if (urls.isEmpty()) return null
        val effPerSeg = when {
            segDurSec > 0.0 -> segDurSec
            mpdDurationSec > 0.0 -> mpdDurationSec / urls.size
            else -> 4.0
        }
        val jobs = urls.mapIndexed { idx, url ->
            DashSegmentJob(idx, url, idx * effPerSeg, (idx + 1) * effPerSeg)
        }
        return Triple(initUrl, jobs, jobs.last().endSec)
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

    private fun extractDashRole(adaptBody: String): String {
        val role = Regex("""<Role\b[^>]*value="([^"]+)"""", RegexOption.IGNORE_CASE).find(adaptBody)?.groupValues?.getOrNull(1).orEmpty().lowercase(Locale.ROOT)
        return when {
            role.contains("main") -> "Original"
            role.contains("dub") -> "Dubbed"
            role.contains("description") -> "Descriptive"
            else -> ""
        }
    }

    private fun xmlAttr(attrs: String, name: String): String? =
        Regex("""\b$name="([^"]+)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)

    private fun extractFirstTagText(xml: String, tag: String): String? =
        Regex("""<$tag\b[^>]*>([^<]+)</$tag>""", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.getOrNull(1)?.trim()

    private fun unescapeXml(raw: String): String = raw
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    private fun substituteDashVars(tpl: String, repId: String, bandwidth: Long, number: Long, time: Long): String {
        var out = tpl.replace("\$RepresentationID\$", repId).replace("\$Bandwidth\$", bandwidth.toString())
        out = Regex("""\${'$'}Number(%0(\d+)d)?\${'$'}""").replace(out) { m ->
            val w = m.groupValues.getOrNull(2)?.toIntOrNull()
            if (w != null && w > 0) String.format(Locale.US, "%0${w}d", number) else number.toString()
        }
        out = Regex("""\${'$'}Time(%0(\d+)d)?\${'$'}""").replace(out) { m ->
            val w = m.groupValues.getOrNull(2)?.toIntOrNull()
            if (w != null && w > 0) String.format(Locale.US, "%0${w}d", time) else time.toString()
        }
        return out.replace("$$", "$")
    }

    private fun parseIsoDurationSec(iso: String?): Double {
        if (iso.isNullOrBlank()) return 0.0
        val m = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""", RegexOption.IGNORE_CASE).find(iso) ?: return 0.0
        val h = m.groupValues.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val min = m.groupValues.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        val s = m.groupValues.getOrNull(3)?.toDoubleOrNull() ?: 0.0
        return h * 3600.0 + min * 60.0 + s
    }

    fun resolveRelativeUrl(baseUrl: String, rel: String): String? =
        runCatching { URI(baseUrl).resolve(rel.trim()).toString() }.getOrNull()
}
