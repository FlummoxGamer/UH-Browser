package app.harvester.companion.core.downloads

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

// --- Section: HlsManifestModels ---

internal data class HlsKeySpec(
    val method: String,
    val keyBytes: ByteArray?,
    val explicitIv: ByteArray?,
)

internal data class HlsSegmentJob(
    val index: Int,
    val sequence: Long,
    val url: String,
    val byteRange: String?,
    val keySpec: HlsKeySpec?,
    val startSec: Double,
    val endSec: Double,
)

internal data class HlsMediaPlaylistParsed(
    val finalUrl: String,
    val mapUrl: String?,
    val mapByteRange: String?,
    val segments: List<HlsSegmentJob>,
    val totalDurationSec: Double,
    val exactByteRangeTotal: Long,
)

// --- Section: Media3HlsMasterAndMediaParser ---

@OptIn(UnstableApi::class)
internal object UhStreamHlsManifestParser {

    suspend fun parseAndSizeHlsVariants(
        hls: UhStreamQualityVariant,
        pageUrl: String,
        durationSec: Long,
        client: OkHttpClient,
    ): List<UhStreamQualityVariant> {
        val hdrs = hls.headers.ifEmpty { UhMediaStreamDownloader.capturedHeadersFor(hls.url) }
        val referer = hls.referer.ifBlank { pageUrl }
        val (finalUrl, body) = UhStreamManifestParser.fetchText(hls.url, referer, hdrs, client) ?: return emptyList()
        UhMediaStreamDownloader.cacheManifestText(hls.url, finalUrl, body)

        val playlist = runCatching {
            HlsPlaylistParser().parse(Uri.parse(finalUrl), ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))
        }.getOrNull()

        if (playlist is HlsMultivariantPlaylist ||
            body.contains("#EXT-X-STREAM-INF", ignoreCase = true) ||
            body.contains("#EXT-X-MEDIA:", ignoreCase = true)
        ) {
            val rawList = parseHlsMasterPlaylistText(finalUrl, body, referer, hdrs, durationSec)
            return enrichHlsVariantSizes(rawList, pageUrl, durationSec, client)
        }
        if (playlist is HlsMediaPlaylist || body.contains("#EXTINF:", ignoreCase = true)) {
            val parsed = parseHlsMediaPlaylist(finalUrl, body, referer, hdrs, client, fetchKeys = false)
            val resolved = resolveHlsPlaylistSize(parsed, hls.bandwidthBps, durationSec, referer, hdrs, client)
            return listOf(
                hls.copy(
                    url = finalUrl,
                    contentLength = resolved.first.takeIf { it > 0L } ?: hls.contentLength,
                    isEstimatedSize = if (resolved.first > 0L) resolved.second else hls.isEstimatedSize,
                ),
            )
        }
        return emptyList()
    }

    private suspend fun enrichHlsVariantSizes(
        variants: List<UhStreamQualityVariant>,
        pageUrl: String,
        durationSec: Long,
        client: OkHttpClient,
    ): List<UhStreamQualityVariant> = withTimeoutOrNull(4_500L) {
        coroutineScope {
            val topNeedSize = variants
                .withIndex()
                .filter { (_, v) -> !v.isAudioTrack || v.contentLength <= 0L }
                .take(8)
            val sizeResults = topNeedSize.map { (idx, v) ->
                async(Dispatchers.IO) {
                    val hdrs = v.headers.ifEmpty { UhMediaStreamDownloader.capturedHeadersFor(v.url) }
                    val referer = v.referer.ifBlank { pageUrl }
                    val fetched = UhStreamManifestParser.fetchText(v.url, referer, hdrs, client) ?: return@async idx to null
                    UhMediaStreamDownloader.cacheManifestText(v.url, fetched.first, fetched.second)
                    if (!fetched.second.contains("#EXTINF:", ignoreCase = true)) return@async idx to null
                    val parsed = parseHlsMediaPlaylist(fetched.first, fetched.second, referer, hdrs, client, fetchKeys = false)
                    val sz = resolveHlsPlaylistSize(parsed, v.bandwidthBps, durationSec, referer, hdrs, client)
                    idx to sz
                }
            }.awaitAll().toMap()

            variants.mapIndexed { idx, v ->
                val resolved = sizeResults[idx]
                if (resolved != null && resolved.first > 0L) {
                    v.copy(contentLength = resolved.first, isEstimatedSize = resolved.second)
                } else {
                    v
                }
            }
        }
    } ?: variants

    private fun resolveHlsPlaylistSize(
        parsed: HlsMediaPlaylistParsed,
        bandwidthBps: Long,
        fallbackDurationSec: Long,
        referer: String,
        headers: Map<String, String>,
        client: OkHttpClient,
    ): Pair<Long, Boolean> {
        if (parsed.exactByteRangeTotal > 0L) return parsed.exactByteRangeTotal to false
        val effDurSec = parsed.totalDurationSec.takeIf { it > 0.0 }?.toLong() ?: fallbackDurationSec
        if (bandwidthBps > 0L && effDurSec > 0L) {
            return UhStreamManifestParser.estimateBytes(bandwidthBps, effDurSec) to true
        }
        if (parsed.segments.isNotEmpty()) {
            val sampled = UhStreamManifestParser.sampleAverageSegmentSize(
                urls = parsed.segments.map { it.url },
                referer = referer,
                headers = headers,
                client = client,
            )
            if (sampled > 0L) {
                return (sampled * parsed.segments.size) to true
            }
        }
        return 0L to false
    }

    fun parseHlsMasterPlaylistText(
        masterUrl: String,
        playlistText: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> {
        val parsed = runCatching {
            HlsPlaylistParser().parse(Uri.parse(masterUrl), ByteArrayInputStream(playlistText.toByteArray(Charsets.UTF_8)))
        }.getOrNull() as? HlsMultivariantPlaylist

        if (parsed != null) {
            val out = ArrayList<UhStreamQualityVariant>()
            val audioGroups = LinkedHashMap<String, String>()
            val audioGroupLists = LinkedHashMap<String, MutableList<Pair<String, String>>>()
            val allDiscoveredAudios = ArrayList<Pair<String, String>>()
            val discoveredSubtitles = ArrayList<UhExtractedSubtitleTrack>()
            var defaultAudioUrl = ""

            for (sub in parsed.subtitles) {
                val resolved = sub.url?.toString()?.takeIf { it.isNotBlank() } ?: continue
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolved, headers)
                val lang = sub.format.language.orEmpty().lowercase(Locale.ROOT)
                val rawName = sub.name.trim().ifBlank { sub.format.label.orEmpty().trim() }
                val exactLabel = rawName.ifBlank { UhStreamManifestParser.resolveLangDisplay(lang).ifBlank { "Subtitles" } }
                val isAuto = rawName.contains("auto", true) || (sub.format.roleFlags and C.ROLE_FLAG_TRANSCRIBES_DIALOG) != 0
                val subExt = when {
                    resolved.contains(".srt", true) -> "srt"
                    resolved.contains(".ass", true) -> "ass"
                    resolved.contains(".ttml", true) -> "ttml"
                    else -> "vtt"
                }
                if (discoveredSubtitles.none { it.url == resolved }) {
                    discoveredSubtitles.add(
                        UhExtractedSubtitleTrack(
                            id = "hls_sub_${discoveredSubtitles.size}_$lang",
                            langCode = lang,
                            label = exactLabel,
                            url = resolved,
                            ext = subExt,
                            isAutoGenerated = isAuto,
                            httpHeaders = headers,
                        ),
                    )
                }
            }

            for (aud in parsed.audios) {
                val resolved = aud.url?.toString()?.takeIf { it.isNotBlank() } ?: continue
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolved, headers)
                val groupId = aud.groupId
                val lang = aud.format.language.orEmpty().lowercase(Locale.ROOT)
                val rawName = aud.name.trim().ifBlank { aud.format.label.orEmpty().trim() }
                val label = rawName.ifBlank { UhStreamManifestParser.resolveLangDisplay(lang).ifBlank { "Audio Track" } }
                val isDefault = (aud.format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0
                val role = when {
                    (aud.format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 -> "Descriptive"
                    (aud.format.roleFlags and C.ROLE_FLAG_DUB) != 0 -> "Dubbed"
                    isDefault || (aud.format.roleFlags and C.ROLE_FLAG_MAIN) != 0 -> "Original"
                    else -> ""
                }
                val tag = if (lang.isNotBlank()) "$lang|$label" else label
                if (groupId.isNotBlank()) {
                    if (!audioGroups.containsKey(groupId) || isDefault) audioGroups[groupId] = resolved
                    audioGroupLists.getOrPut(groupId) { ArrayList() }.let { grp ->
                        if (grp.none { it.first == resolved }) grp.add(resolved to tag)
                    }
                }
                if (allDiscoveredAudios.none { it.first == resolved }) allDiscoveredAudios.add(resolved to tag)
                if (defaultAudioUrl.isBlank() || isDefault) defaultAudioUrl = resolved
                val codecTag = UhMediaExtractorParsers.audioCodecLabel(aud.format.codecs.orEmpty(), "m4a")
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = label,
                        url = resolved,
                        bandwidthBps = aud.format.bitrate.takeIf { it > 0 }?.toLong() ?: 0L,
                        kind = "audio_extract",
                        mime = if (codecTag == "Opus") "audio/x-uh-extract-opus" else "audio/x-uh-extract-m4a",
                        referer = referer,
                        headers = headers,
                        formatBadge = codecTag.uppercase(Locale.ROOT),
                        langCode = lang,
                        codec = codecTag,
                        role = role,
                        isDefault = isDefault,
                    ),
                )
            }

            for (v in parsed.variants) {
                val resolvedUrl = v.url.toString()
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolvedUrl, headers)
                val fmt = v.format
                val bw = when {
                    fmt.averageBitrate > 0 -> fmt.averageBitrate.toLong()
                    fmt.peakBitrate > 0 -> fmt.peakBitrate.toLong()
                    fmt.bitrate > 0 -> fmt.bitrate.toLong()
                    else -> 0L
                }
                val width = fmt.width.coerceAtLeast(0)
                val height = fmt.height.coerceAtLeast(0)
                val fps = if (fmt.frameRate > 0f) fmt.frameRate.toInt() else 0
                val codecs = fmt.codecs.orEmpty().lowercase(Locale.ROOT)
                val audioGroup = v.audioGroupId.orEmpty()
                val groupAudios = audioGroupLists[audioGroup].orEmpty().ifEmpty { allDiscoveredAudios }
                val pairedAudio = audioGroups[audioGroup] ?: defaultAudioUrl
                val isMultiAudio = groupAudios.size > 1
                val estBytes = UhStreamManifestParser.estimateBytes(bw, durationSec)
                val codecBadge = when {
                    codecs.contains("av01") -> "AV1"
                    codecs.contains("vp9") || codecs.contains("vp09") -> "VP9"
                    codecs.contains("hvc") || codecs.contains("hev") -> "HEVC"
                    codecs.contains("avc") -> "H.264"
                    else -> if (isMultiAudio) "MKV" else "HLS"
                }
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = UhStreamManifestParser.buildQualityLabel(height, fmt.label.orEmpty(), "HLS Video"),
                        url = resolvedUrl,
                        width = width,
                        height = height,
                        fps = fps,
                        bandwidthBps = bw,
                        kind = "hls",
                        mime = if (isMultiAudio) "video/x-matroska" else "application/vnd.apple.mpegurl",
                        referer = referer,
                        headers = headers,
                        pairedAudioUrl = pairedAudio,
                        contentLength = estBytes,
                        isEstimatedSize = estBytes > 0L,
                        formatBadge = if (isMultiAudio) "MKV" else codecBadge,
                        allAudioUrls = if (isMultiAudio) groupAudios.toList() else emptyList(),
                        subtitleTracks = discoveredSubtitles.toList(),
                        codec = codecBadge,
                    ),
                )
            }
            if (out.isNotEmpty()) return out
        }
        return parseHlsMasterPlaylistFallback(masterUrl, playlistText, referer, headers, durationSec)
    }

    fun parseHlsMediaPlaylist(
        playlistUrl: String,
        playlistText: String,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        fetchKeys: Boolean = true,
    ): HlsMediaPlaylistParsed {
        if (playlistText.contains("METHOD=SAMPLE-AES", ignoreCase = true)) {
            throw IOException("Protected stream (SAMPLE-AES) cannot be downloaded")
        }
        val mediaPlaylist = runCatching {
            HlsPlaylistParser().parse(Uri.parse(playlistUrl), ByteArrayInputStream(playlistText.toByteArray(Charsets.UTF_8)))
        }.getOrNull() as? HlsMediaPlaylist

        if (mediaPlaylist != null && mediaPlaylist.segments.isNotEmpty()) {
            if (mediaPlaylist.protectionSchemes != null) {
                throw IOException("Protected DRM stream cannot be downloaded")
            }
            val keyCache = HashMap<String, ByteArray>()
            val jobs = ArrayList<HlsSegmentJob>(mediaPlaylist.segments.size)
            var mapUrl: String? = null
            var mapByteRange: String? = null
            var exactByteRangeTotal = 0L

            mediaPlaylist.segments.forEachIndexed { idx, seg ->
                if (idx == 0 && seg.initializationSegment != null) {
                    val initSeg = seg.initializationSegment!!
                    mapUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, initSeg.url)
                    if (initSeg.byteRangeLength > 0L && initSeg.byteRangeLength != C.LENGTH_UNSET.toLong()) {
                        val off = initSeg.byteRangeOffset.coerceAtLeast(0L)
                        mapByteRange = "bytes=$off-${off + initSeg.byteRangeLength - 1L}"
                    }
                }
                val segUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, seg.url) ?: return@forEachIndexed
                val byteRange = if (seg.byteRangeLength > 0L && seg.byteRangeLength != C.LENGTH_UNSET.toLong() && seg.byteRangeOffset >= 0L) {
                    exactByteRangeTotal += seg.byteRangeLength
                    "bytes=${seg.byteRangeOffset}-${seg.byteRangeOffset + seg.byteRangeLength - 1L}"
                } else null

                val keySpec = if (fetchKeys && !seg.fullSegmentEncryptionKeyUri.isNullOrBlank()) {
                    val resolvedKeyUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, seg.fullSegmentEncryptionKeyUri!!)
                    val keyBytes = resolvedKeyUrl?.let { ku ->
                        keyCache.getOrPut(ku) {
                            UhStreamManifestParser.fetchBytes(ku, referer, headers, client)
                                ?: throw IOException("Could not download HLS AES-128 key")
                        }
                    }
                    val ivHex = seg.encryptionIV?.removePrefix("0x")?.removePrefix("0X")
                    HlsKeySpec("AES-128", keyBytes, ivHex?.let(::hexTo16Bytes))
                } else null

                val startSec = seg.relativeStartTimeUs.coerceAtLeast(0L) / 1_000_000.0
                val durSec = (seg.durationUs.takeIf { it > 0L } ?: 4_000_000L) / 1_000_000.0
                jobs.add(
                    HlsSegmentJob(
                        index = jobs.size,
                        sequence = mediaPlaylist.mediaSequence + idx,
                        url = segUrl,
                        byteRange = byteRange,
                        keySpec = keySpec,
                        startSec = startSec,
                        endSec = startSec + durSec,
                    ),
                )
            }
            val totalDurSec = (mediaPlaylist.durationUs.coerceAtLeast(0L) / 1_000_000.0)
                .takeIf { it > 0.0 } ?: (jobs.lastOrNull()?.endSec ?: 0.0)
            return HlsMediaPlaylistParsed(
                finalUrl = playlistUrl,
                mapUrl = mapUrl,
                mapByteRange = mapByteRange,
                segments = jobs,
                totalDurationSec = totalDurSec,
                exactByteRangeTotal = exactByteRangeTotal,
            )
        }
        return parseHlsMediaPlaylistFallback(playlistUrl, playlistText, referer, headers, client, fetchKeys)
    }

    // --- Section: FallbackPlaylistParsers ---

    private fun parseHlsMasterPlaylistFallback(
        masterUrl: String,
        playlistText: String,
        referer: String,
        headers: Map<String, String>,
        durationSec: Long,
    ): List<UhStreamQualityVariant> {
        val lines = playlistText.replace("\r\n", "\n").split('\n')
        val out = ArrayList<UhStreamQualityVariant>()
        val audioGroups = LinkedHashMap<String, String>()
        val audioGroupLists = LinkedHashMap<String, MutableList<Pair<String, String>>>()
        val allDiscoveredAudios = ArrayList<Pair<String, String>>()
        val discoveredSubtitles = ArrayList<UhExtractedSubtitleTrack>()
        var defaultAudioUrl = ""

        for (raw in lines) {
            val line = raw.trim()
            if (!line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) continue
            val isAudio = line.contains("TYPE=AUDIO", ignoreCase = true)
            val isSubs = line.contains("TYPE=SUBTITLES", ignoreCase = true)
            if (!isAudio && !isSubs) continue
            val resolved = attr(line, "URI")?.let { UhStreamManifestParser.resolveRelativeUrl(masterUrl, it) } ?: continue
            val groupId = attr(line, "GROUP-ID").orEmpty()
            val lang = attr(line, "LANGUAGE").orEmpty().lowercase(Locale.ROOT)
            val rawName = attr(line, "NAME").orEmpty().trim()
            val chars = attr(line, "CHARACTERISTICS").orEmpty().lowercase(Locale.ROOT)
            val label = rawName.ifBlank { UhStreamManifestParser.resolveLangDisplay(lang).ifBlank { if (isSubs) "Subtitles" else "Audio Track" } }
            if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolved, headers)

            if (isSubs) {
                val subExt = when {
                    resolved.contains(".srt", true) -> "srt"
                    resolved.contains(".ass", true) -> "ass"
                    resolved.contains(".ttml", true) -> "ttml"
                    else -> "vtt"
                }
                val isAuto = rawName.contains("auto", true) || chars.contains("transcrib", true)
                if (discoveredSubtitles.none { it.url == resolved }) {
                    discoveredSubtitles.add(
                        UhExtractedSubtitleTrack(
                            id = "hls_sub_${discoveredSubtitles.size}_$lang",
                            langCode = lang,
                            label = label,
                            url = resolved,
                            ext = subExt,
                            isAutoGenerated = isAuto,
                            httpHeaders = headers,
                        ),
                    )
                }
                continue
            }

            val isDefault = line.contains("DEFAULT=YES", ignoreCase = true)
            val role = when {
                chars.contains("describes-video", true) -> "Descriptive"
                isDefault -> "Original"
                else -> ""
            }
            val tag = if (lang.isNotBlank()) "$lang|$label" else label
            if (groupId.isNotBlank()) {
                if (!audioGroups.containsKey(groupId) || isDefault) audioGroups[groupId] = resolved
                audioGroupLists.getOrPut(groupId) { ArrayList() }.let { grp ->
                    if (grp.none { it.first == resolved }) grp.add(resolved to tag)
                }
            }
            if (allDiscoveredAudios.none { it.first == resolved }) allDiscoveredAudios.add(resolved to tag)
            if (defaultAudioUrl.isBlank() || isDefault) defaultAudioUrl = resolved
            out.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    url = resolved,
                    kind = "audio_extract",
                    mime = "audio/x-uh-extract-m4a",
                    referer = referer,
                    headers = headers,
                    formatBadge = "M4A",
                    langCode = lang,
                    codec = "M4A",
                    role = role,
                    isDefault = isDefault,
                ),
            )
        }

        var pendingInf: String? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                pendingInf = line
            } else if (pendingInf != null && !line.startsWith('#')) {
                val attrs = pendingInf
                pendingInf = null
                val resolvedUrl = UhStreamManifestParser.resolveRelativeUrl(masterUrl, line) ?: continue
                if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolvedUrl, headers)
                val bw = numAttr(attrs, "AVERAGE-BANDWIDTH").takeIf { it > 0L } ?: numAttr(attrs, "BANDWIDTH")
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(attrs)
                val width = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val height = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                val audioGroup = attr(attrs, "AUDIO").orEmpty()
                val groupAudios = audioGroupLists[audioGroup].orEmpty().ifEmpty { allDiscoveredAudios }
                val pairedAudio = audioGroups[audioGroup] ?: defaultAudioUrl
                val isMultiAudio = groupAudios.size > 1
                val estBytes = UhStreamManifestParser.estimateBytes(bw, durationSec)
                out.add(
                    UhStreamQualityVariant(
                        id = UUID.randomUUID().toString(),
                        label = UhStreamManifestParser.buildQualityLabel(height, attr(attrs, "NAME").orEmpty(), "HLS Video"),
                        url = resolvedUrl,
                        width = width,
                        height = height,
                        bandwidthBps = bw,
                        kind = "hls",
                        mime = if (isMultiAudio) "video/x-matroska" else "application/vnd.apple.mpegurl",
                        referer = referer,
                        headers = headers,
                        pairedAudioUrl = pairedAudio,
                        contentLength = estBytes,
                        isEstimatedSize = estBytes > 0L,
                        formatBadge = if (isMultiAudio) "MKV" else "HLS",
                        allAudioUrls = if (isMultiAudio) groupAudios.toList() else emptyList(),
                        subtitleTracks = discoveredSubtitles.toList(),
                        codec = if (isMultiAudio) "MKV" else "HLS",
                    ),
                )
            }
        }
        return out
    }

    private fun parseHlsMediaPlaylistFallback(
        playlistUrl: String,
        playlistText: String,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        fetchKeys: Boolean,
    ): HlsMediaPlaylistParsed {
        val lines = playlistText.replace("\r\n", "\n").split('\n')
        var mediaSequence = 0L
        var mapUrl: String? = null
        var mapByteRange: String? = null
        var currentKeySpec: HlsKeySpec? = null
        var pendingByteRange: String? = null
        var pendingByteRangeLen = 0L
        var pendingDuration = 0.0
        var elapsedSec = 0.0
        var exactByteRangeTotal = 0L
        var lastByteRangeEnd = 0L
        val keyCache = HashMap<String, ByteArray>()
        val jobs = ArrayList<HlsSegmentJob>()

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) -> mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                line.startsWith("#EXTINF:", true) -> pendingDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                line.startsWith("#EXT-X-MAP:", true) -> {
                    mapUrl = attr(line, "URI")?.let { UhStreamManifestParser.resolveRelativeUrl(playlistUrl, it) }
                    attr(line, "BYTERANGE")?.let { mapByteRange = UhStreamManifestParser.parseHlsByteRangeHeader(it, 0L).first }
                }
                line.startsWith("#EXT-X-KEY:", true) && fetchKeys -> {
                    val method = Regex("""METHOD=([A-Z0-9-]+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT) ?: "NONE"
                    if (method == "NONE") currentKeySpec = null
                    else if (method == "AES-128") {
                        val keyUrl = attr(line, "URI")?.let { UhStreamManifestParser.resolveRelativeUrl(playlistUrl, it) }
                        val ivHex = Regex("""IV=0x([0-9a-fA-F]+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                        val keyBytes = keyUrl?.let { ku ->
                            keyCache.getOrPut(ku) {
                                UhStreamManifestParser.fetchBytes(ku, referer, headers, client)
                                    ?: throw IOException("Could not download HLS AES-128 key")
                            }
                        }
                        currentKeySpec = HlsKeySpec(method, keyBytes, ivHex?.let(::hexTo16Bytes))
                    } else throw IOException("Protected stream ($method) cannot be downloaded")
                }
                line.startsWith("#EXT-X-BYTERANGE:", true) -> {
                    val spec = line.substringAfter(':').trim()
                    val (hdr, nextEnd) = UhStreamManifestParser.parseHlsByteRangeHeader(spec, lastByteRangeEnd)
                    pendingByteRange = hdr
                    pendingByteRangeLen = spec.substringBefore('@').toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    lastByteRangeEnd = nextEnd
                }
                !line.startsWith('#') -> {
                    val segUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, line) ?: continue
                    val idx = jobs.size
                    val dur = if (pendingDuration > 0.0) pendingDuration else 4.0
                    jobs.add(HlsSegmentJob(idx, mediaSequence + idx, segUrl, pendingByteRange, currentKeySpec, elapsedSec, elapsedSec + dur))
                    exactByteRangeTotal += pendingByteRangeLen
                    elapsedSec += pendingDuration
                    pendingByteRange = null
                    pendingByteRangeLen = 0L
                    pendingDuration = 0.0
                }
            }
        }
        return HlsMediaPlaylistParsed(playlistUrl, mapUrl, mapByteRange, jobs, elapsedSec, exactByteRangeTotal)
    }

    private fun hexTo16Bytes(hex: String): ByteArray {
        val clean = hex.trim().padStart(32, '0').takeLast(32)
        return ByteArray(16) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private fun attr(line: String, name: String): String? =
        Regex("""$name="([^"]+)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)

    private fun numAttr(line: String, name: String): Long =
        Regex("""\b$name=(\d+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
}
