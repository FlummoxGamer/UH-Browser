package app.harvester.companion.core.downloads

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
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

// --- Section: HlsMasterAndMediaParser ---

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

        if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true) ||
            body.contains("#EXT-X-MEDIA:", ignoreCase = true)
        ) {
            val rawList = parseHlsMasterPlaylistText(finalUrl, body, referer, hdrs, durationSec)
            return enrichHlsVariantSizes(rawList, pageUrl, durationSec, client)
        }
        if (body.contains("#EXTINF:", ignoreCase = true)) {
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

    @OptIn(UnstableApi::class)
    fun parseHlsMasterPlaylistText(
        masterUrl: String,
        playlistText: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
    ): List<UhStreamQualityVariant> {
        val media3Parsed = runCatching {
            val parsed = HlsPlaylistParser().parse(Uri.parse(masterUrl), playlistText.byteInputStream())
            parsed as? HlsMultivariantPlaylist
        }.getOrNull()
        if (media3Parsed != null && (media3Parsed.variants.isNotEmpty() || media3Parsed.audios.isNotEmpty())) {
            val mapped = mapMedia3MultivariantPlaylist(
                masterUrl = masterUrl,
                playlist = media3Parsed,
                referer = referer,
                headers = headers,
                durationSec = durationSec,
            )
            if (mapped.isNotEmpty()) return mapped
        }
        return parseHlsMasterPlaylistLines(masterUrl, playlistText, referer, headers, durationSec)
    }

    @OptIn(UnstableApi::class)
    private fun mapMedia3MultivariantPlaylist(
        masterUrl: String,
        playlist: HlsMultivariantPlaylist,
        referer: String,
        headers: Map<String, String>,
        durationSec: Long,
    ): List<UhStreamQualityVariant> {
        val out = ArrayList<UhStreamQualityVariant>()
        val audioGroups = LinkedHashMap<String, String>()
        val audioGroupLists = LinkedHashMap<String, MutableList<Pair<String, String>>>()
        val allDiscoveredAudios = ArrayList<Pair<String, String>>()
        val discoveredSubtitles = ArrayList<UhExtractedSubtitleTrack>()
        var defaultAudioUrl = ""

        playlist.subtitles.forEach { sub ->
            val resolved = sub.url?.toString()
                ?.let { UhStreamManifestParser.resolveRelativeUrl(masterUrl, it) ?: it }
                ?: return@forEach
            if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolved, headers)
            val lang = sub.format.language.orEmpty().trim().lowercase(Locale.ROOT)
            val rawName = (sub.name.ifBlank { sub.format.label.orEmpty() }).trim()
            val displayLang = UhStreamManifestParser.resolveLangDisplay(lang)
            val cleanName = rawName.ifBlank { displayLang.ifBlank { "Subtitles" } }
            val isAuto = rawName.contains("auto", true) ||
                (sub.format.roleFlags and C.ROLE_FLAG_TRANSCRIBES_DIALOG) != 0
            val finalLabel = if (isAuto && !cleanName.contains("auto", true)) "$cleanName (Auto)" else cleanName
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
                        label = finalLabel,
                        url = resolved,
                        ext = subExt,
                        isAutoGenerated = isAuto,
                        httpHeaders = headers,
                    ),
                )
            }
        }

        playlist.audios.forEach { aud ->
            val resolved = aud.url?.toString()
                ?.let { UhStreamManifestParser.resolveRelativeUrl(masterUrl, it) ?: it }
                ?: return@forEach
            if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolved, headers)
            val lang = aud.format.language.orEmpty().trim().lowercase(Locale.ROOT)
            val rawName = (aud.name.ifBlank { aud.format.label.orEmpty() }).trim()
            val displayLang = UhStreamManifestParser.resolveLangDisplay(lang)
            val cleanLabel = rawName.ifBlank { displayLang.ifBlank { "Audio Track" } }
            val isDefault = (aud.format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0
            val role = when {
                (aud.format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 -> "Descriptive"
                isDefault -> "Original"
                else -> ""
            }
            val groupId = aud.groupId.orEmpty()
            val tag = if (lang.isNotBlank()) "$lang|$cleanLabel" else cleanLabel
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
                    label = cleanLabel,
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

        playlist.variants.forEach { v ->
            val resolvedUrl = UhStreamManifestParser.resolveRelativeUrl(masterUrl, v.url.toString())
                ?: v.url.toString()
            if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolvedUrl, headers)
            val f = v.format
            val bw = when {
                f.averageBitrate > 0 -> f.averageBitrate.toLong()
                f.peakBitrate > 0 -> f.peakBitrate.toLong()
                f.bitrate > 0 -> f.bitrate.toLong()
                else -> 0L
            }
            val width = f.width.coerceAtLeast(0)
            val height = f.height.coerceAtLeast(0)
            val fps = if (f.frameRate > 0f) f.frameRate.toInt() else 0
            val codecs = f.codecs.orEmpty().lowercase(Locale.ROOT)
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
                    label = UhStreamManifestParser.buildQualityLabel(height, f.label.orEmpty(), "HLS Video"),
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
                    formatBadge = if (isMultiAudio) "MKV" else codecBadge,
                    allAudioUrls = if (isMultiAudio) groupAudios.toList() else emptyList(),
                    subtitleTracks = discoveredSubtitles.toList(),
                    codec = codecBadge,
                    fps = fps,
                ),
            )
        }
        return out
    }

    private fun parseHlsMasterPlaylistLines(
        masterUrl: String,
        playlistText: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
        durationSec: Long = 0L,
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

            val uri = attr(line, "URI")
            val resolved = uri?.let { UhStreamManifestParser.resolveRelativeUrl(masterUrl, it) } ?: continue
            val groupId = attr(line, "GROUP-ID").orEmpty()
            val lang = attr(line, "LANGUAGE").orEmpty().lowercase(Locale.ROOT)
            val rawName = attr(line, "NAME").orEmpty().trim()
            val chars = attr(line, "CHARACTERISTICS").orEmpty().lowercase(Locale.ROOT)
            val displayLang = UhStreamManifestParser.resolveLangDisplay(lang)
            val label = rawName.ifBlank { displayLang.ifBlank { if (isSubs) "Subtitles" else "Audio Track" } }
            if (headers.isNotEmpty()) UhMediaStreamDownloader.recordCapturedHeaders(resolved, headers)

            if (isSubs) {
                val subExt = when {
                    resolved.contains(".srt", true) -> "srt"
                    resolved.contains(".ass", true) -> "ass"
                    resolved.contains(".ttml", true) -> "ttml"
                    else -> "vtt"
                }
                val isAuto = rawName.contains("auto", true) || chars.contains("transcrib", true)
                val finalLabel = if (isAuto && !label.contains("auto", true)) "$label (Auto)" else label
                if (discoveredSubtitles.none { it.url == resolved }) {
                    discoveredSubtitles.add(
                        UhExtractedSubtitleTrack(
                            id = "hls_sub_${discoveredSubtitles.size}_$lang",
                            langCode = lang,
                            label = finalLabel,
                            url = resolved,
                            ext = subExt,
                            isAutoGenerated = isAuto,
                            httpHeaders = headers,
                        ),
                    )
                }
                continue
            }

            val role = when {
                chars.contains("describes-video", true) -> "Descriptive"
                line.contains("DEFAULT=YES", ignoreCase = true) -> "Original"
                else -> ""
            }
            val tag = if (lang.isNotBlank()) "$lang|$label" else label
            val isDefault = line.contains("DEFAULT=YES", ignoreCase = true)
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
                val avgBw = numAttr(attrs, "AVERAGE-BANDWIDTH")
                val peakBw = numAttr(attrs, "BANDWIDTH")
                val bw = if (avgBw > 0L) avgBw else peakBw
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(attrs)
                val width = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val height = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                val name = attr(attrs, "NAME").orEmpty()
                val codecs = attr(attrs, "CODECS").orEmpty().lowercase(Locale.ROOT)
                val audioGroup = attr(attrs, "AUDIO").orEmpty()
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
                        label = UhStreamManifestParser.buildQualityLabel(height, name, "HLS Video"),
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
                        formatBadge = if (isMultiAudio) "MKV" else codecBadge,
                        allAudioUrls = if (isMultiAudio) groupAudios.toList() else emptyList(),
                        subtitleTracks = discoveredSubtitles.toList(),
                        codec = codecBadge,
                    ),
                )
            }
        }
        return out
    }

    @OptIn(UnstableApi::class)
    fun parseHlsMediaPlaylist(
        playlistUrl: String,
        playlistText: String,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        fetchKeys: Boolean = true,
    ): HlsMediaPlaylistParsed {
        val media3Parsed = runCatching {
            val parsed = HlsPlaylistParser().parse(Uri.parse(playlistUrl), playlistText.byteInputStream())
            parsed as? HlsMediaPlaylist
        }.getOrNull()
        if (media3Parsed != null && media3Parsed.segments.isNotEmpty()) {
            val mapped = mapMedia3MediaPlaylist(
                playlistUrl = playlistUrl,
                playlist = media3Parsed,
                referer = referer,
                headers = headers,
                client = client,
                fetchKeys = fetchKeys,
            )
            if (mapped != null) return mapped
        }
        return parseHlsMediaPlaylistLines(playlistUrl, playlistText, referer, headers, client, fetchKeys)
    }

    @OptIn(UnstableApi::class)
    private fun mapMedia3MediaPlaylist(
        playlistUrl: String,
        playlist: HlsMediaPlaylist,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        fetchKeys: Boolean,
    ): HlsMediaPlaylistParsed? {
        val jobs = ArrayList<HlsSegmentJob>(playlist.segments.size)
        val keyCache = HashMap<String, ByteArray>()
        var mapUrl: String? = null
        var mapByteRange: String? = null
        var exactByteRangeTotal = 0L

        playlist.segments.forEachIndexed { idx, seg ->
            if (mapUrl == null && seg.initializationSegment != null) {
                val initSeg = seg.initializationSegment!!
                mapUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, initSeg.url)
                if (initSeg.byteRangeLength > 0L && initSeg.byteRangeOffset >= 0L) {
                    val end = initSeg.byteRangeOffset + initSeg.byteRangeLength - 1L
                    mapByteRange = "bytes=${initSeg.byteRangeOffset}-$end"
                }
            }
            val segUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, seg.url) ?: return@forEachIndexed
            val segKeySpec: HlsKeySpec? = if (fetchKeys && !seg.fullSegmentEncryptionKeyUri.isNullOrBlank()) {
                val keyUri = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, seg.fullSegmentEncryptionKeyUri!!)
                    ?: return null
                val keyBytes = keyCache.getOrPut(keyUri) {
                    UhStreamManifestParser.fetchBytes(keyUri, referer, headers, client)
                        ?: throw IOException("Could not download HLS AES-128 key")
                }
                val ivHex = seg.encryptionIV?.removePrefix("0x")?.removePrefix("0X")
                HlsKeySpec(
                    method = "AES-128",
                    keyBytes = keyBytes,
                    explicitIv = ivHex?.takeIf { it.isNotBlank() }?.let(::hexTo16Bytes),
                )
            } else {
                null
            }
            val byteRangeHdr = if (seg.byteRangeLength > 0L && seg.byteRangeOffset >= 0L) {
                exactByteRangeTotal += seg.byteRangeLength
                val end = seg.byteRangeOffset + seg.byteRangeLength - 1L
                "bytes=${seg.byteRangeOffset}-$end"
            } else {
                null
            }
            val startSec = seg.relativeStartTimeUs.coerceAtLeast(0L) / 1_000_000.0
            val durSec = (seg.durationUs.takeIf { it > 0L } ?: 4_000_000L) / 1_000_000.0
            jobs.add(
                HlsSegmentJob(
                    index = idx,
                    sequence = playlist.mediaSequence + idx,
                    url = segUrl,
                    byteRange = byteRangeHdr,
                    keySpec = segKeySpec,
                    startSec = startSec,
                    endSec = startSec + durSec,
                ),
            )
        }
        if (jobs.isEmpty()) return null
        val totalDur = playlist.durationUs.takeIf { it > 0L }?.let { it / 1_000_000.0 } ?: (jobs.last().endSec)
        return HlsMediaPlaylistParsed(
            finalUrl = playlistUrl,
            mapUrl = mapUrl,
            mapByteRange = mapByteRange,
            segments = jobs,
            totalDurationSec = totalDur,
            exactByteRangeTotal = exactByteRangeTotal,
        )
    }

    private fun parseHlsMediaPlaylistLines(
        playlistUrl: String,
        playlistText: String,
        referer: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        fetchKeys: Boolean = true,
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
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                        ?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val uri = attr(line, "URI")
                    mapUrl = uri?.let { UhStreamManifestParser.resolveRelativeUrl(playlistUrl, it) }
                    val br = attr(line, "BYTERANGE")
                    if (br != null) {
                        mapByteRange = UhStreamManifestParser.parseHlsByteRangeHeader(br, 0L).first
                    }
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    if (!fetchKeys) continue
                    val method = Regex("""METHOD=([A-Z0-9-]+)""", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT) ?: "NONE"
                    if (method == "NONE") {
                        currentKeySpec = null
                    } else if (method == "AES-128") {
                        val keyUrl = attr(line, "URI")?.let { UhStreamManifestParser.resolveRelativeUrl(playlistUrl, it) }
                        val ivHex = Regex("""IV=0x([0-9a-fA-F]+)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)
                        val keyBytes = keyUrl?.let { ku ->
                            keyCache.getOrPut(ku) {
                                UhStreamManifestParser.fetchBytes(ku, referer, headers, client)
                                    ?: throw IOException("Could not download HLS AES-128 key")
                            }
                        }
                        currentKeySpec = HlsKeySpec(method, keyBytes, ivHex?.let(::hexTo16Bytes))
                    } else {
                        throw IOException("Protected stream ($method) cannot be downloaded")
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    val spec = line.substringAfter(':').trim()
                    val (hdr, nextEnd) = UhStreamManifestParser.parseHlsByteRangeHeader(spec, lastByteRangeEnd)
                    pendingByteRange = hdr
                    pendingByteRangeLen = spec.substringBefore('@').toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    lastByteRangeEnd = nextEnd
                }
                !line.startsWith('#') -> {
                    val segUrl = UhStreamManifestParser.resolveRelativeUrl(playlistUrl, line)
                    if (segUrl != null) {
                        val idx = jobs.size
                        val startSec = elapsedSec
                        val dur = if (pendingDuration > 0.0) pendingDuration else 4.0
                        val endSec = startSec + dur
                        jobs.add(
                            HlsSegmentJob(
                                index = idx,
                                sequence = mediaSequence + idx,
                                url = segUrl,
                                byteRange = pendingByteRange,
                                keySpec = currentKeySpec,
                                startSec = startSec,
                                endSec = endSec,
                            ),
                        )
                        exactByteRangeTotal += pendingByteRangeLen
                        elapsedSec += pendingDuration
                        pendingByteRange = null
                        pendingByteRangeLen = 0L
                        pendingDuration = 0.0
                    }
                }
            }
        }
        return HlsMediaPlaylistParsed(
            finalUrl = playlistUrl,
            mapUrl = mapUrl,
            mapByteRange = mapByteRange,
            segments = jobs,
            totalDurationSec = elapsedSec,
            exactByteRangeTotal = exactByteRangeTotal,
        )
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
