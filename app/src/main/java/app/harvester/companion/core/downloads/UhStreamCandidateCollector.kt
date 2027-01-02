package app.harvester.companion.core.downloads

import app.harvester.companion.media.UhDetectedStream
import app.harvester.companion.media.UhDetectedSubtitle
import app.harvester.companion.media.UhMediaController
import app.harvester.companion.media.UhMediaSnapshot
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

// --- Section: SniffedStreamCandidateCollectionAndItagLookup ---

internal object UhStreamCandidateCollector {

    fun collectStreamCandidates(media: UhMediaSnapshot, pageUrl: String): List<UhStreamQualityVariant> {
        val out = ArrayList<UhStreamQualityVariant>()
        fun addStream(s: UhDetectedStream) {
            val url = s.url
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
            val isVp = url.contains("/videoplayback", ignoreCase = true)
            if (s.headers.isNotEmpty() && !media.isPrivate) UhMediaStreamDownloader.recordCapturedHeaders(url, s.headers)
            val itag = s.itag.ifBlank { if (isVp) extractQueryParam(url, "itag") else "" }
            val spec = if (itag.isNotBlank()) parseItagSpec(itag) else null
            val resolvedMime = s.mime.ifBlank { if (isVp) extractQueryParam(url, "mime") else "" }.ifBlank { spec?.mime.orEmpty() }
            val clen = if (isVp) extractQueryParam(url, "clen").toLongOrNull() ?: 0L else 0L
            val resolvedLen = maxOf(s.contentLength, clen)
            val kind = when {
                spec?.isAudio == true -> "audio"
                spec != null -> "video"
                else -> classifyKind(url, s.kind, resolvedMime)
            }
            val badge = when {
                spec != null -> spec.badge
                kind == "hls" -> "HLS"
                kind == "dash" -> "DASH"
                kind == "audio" -> extensionForUrl(url).uppercase(Locale.ROOT)
                else -> if (url.contains(".webm", true) || resolvedMime.contains("webm", true)) "WEBM" else "MP4"
            }
            val resolvedHeight = when {
                spec != null -> spec.height
                s.height > 0 -> s.height
                kind == "video" -> media.videoHeight
                else -> 0
            }
            val label = when {
                s.qualityLabel.isNotBlank() -> s.qualityLabel
                spec != null -> spec.label
                kind == "hls" || kind == "dash" -> "Adaptive Video Stream"
                kind == "audio" -> s.label.ifBlank { "Original Audio" }
                resolvedHeight > 0 -> "${resolvedHeight}p"
                else -> "Original Video"
            }
            out.add(
                UhStreamQualityVariant(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    url = url,
                    width = s.width,
                    height = resolvedHeight,
                    fps = s.fps,
                    bandwidthBps = maxOf(s.bitrateBps, spec?.bitrateHintBps ?: 0L),
                    kind = kind,
                    mime = when (kind) {
                        "hls" -> "application/vnd.apple.mpegurl"
                        "dash" -> "application/dash+xml"
                        "audio" -> resolvedMime.ifBlank { "audio/mp4" }
                        else -> resolvedMime.ifBlank { if (badge == "VP9" || url.contains(".webm", true)) "video/webm" else "video/mp4" }
                    },
                    referer = s.referer.ifBlank { pageUrl },
                    headers = s.headers,
                    contentLength = resolvedLen,
                    formatBadge = badge,
                    langCode = s.langCode,
                    isVideoOnly = spec?.isMutedVideoOnly == true || s.isVideoOnly,
                    codec = s.codec.ifBlank { spec?.codec.orEmpty() },
                ),
            )
        }
        if (media.streamUrl.isNotBlank()) {
            addStream(
                UhDetectedStream(
                    url = media.streamUrl,
                    kind = "",
                    pageUrl = pageUrl,
                    referer = pageUrl,
                    headers = UhMediaStreamDownloader.capturedHeadersFor(media.streamUrl),
                    isPrivate = media.isPrivate,
                ),
            )
        }
        val extraCaptured = UhMediaController.findCapturedStreamsForPage(pageUrl, media.isPrivate)
        (media.detectedStreams + extraCaptured).asReversed().forEach(::addStream)
        return out.sortedByDescending { it.contentLength }.distinctBy { v ->
            if (v.url.contains("/videoplayback", ignoreCase = true)) {
                val it = extractQueryParam(v.url, "itag")
                val id = extractQueryParam(v.url, "id")
                if (it.isNotBlank()) "vp|$id|$it" else v.url
            } else v.url
        }
    }

    fun buildExtractedAudioTracks(rawAudios: List<UhStreamQualityVariant>, durationSec: Long): List<UhExtractedAudioTrack> {
        val hasExplicitDefault = rawAudios.any { it.isDefault || it.role.equals("Original", true) }
        return rawAudios.mapIndexed { idx, a ->
            val bps = a.bandwidthBps.coerceAtLeast(0L)
            val exactBytes = a.contentLength.takeIf { it > 0L && !a.isEstimatedSize } ?: 0L
            val finalSize = exactBytes.takeIf { it > 0L } ?: a.contentLength.takeIf { it > 0L } ?: estimateBytes(bps, durationSec)
            val isEst = exactBytes <= 0L && finalSize > 0L
            val isOpus = a.codec.equals("Opus", true) || a.formatBadge.equals("OPUS", true) || a.formatBadge.equals("WEBM", true) || a.mime.contains("opus", true)
            val isMp3 = a.codec.equals("MP3", true) || a.formatBadge.equals("MP3", true) || a.mime.contains("mpeg", true)
            val targetExt = when { isOpus -> "opus"; isMp3 -> "mp3"; else -> "m4a" }
            val codecTag = a.codec.ifBlank { targetExt.uppercase(Locale.ROOT) }
            val extractVariant = a.copy(
                kind = if (a.kind == "audio" && a.url.startsWith("http", true)) "audio_extract" else a.kind,
                mime = if (targetExt == "opus") "audio/x-uh-extract-opus" else "audio/x-uh-extract-m4a",
                formatBadge = codecTag,
            )
            val kbps = (bps / 1000L).toInt()
            val realLabel = when {
                a.label.isNotBlank() && kbps > 0 && !a.label.contains("kbps", true) -> "${a.label} ($kbps kbps)"
                a.label.isNotBlank() -> a.label
                kbps > 0 -> "Original Audio • $codecTag ($kbps kbps)"
                else -> "Original Audio • $codecTag"
            }
            UhExtractedAudioTrack(
                id = "nat_a_${idx}_${a.id}",
                label = realLabel,
                langCode = a.langCode,
                directUrl = a.url,
                ext = targetExt,
                mime = extractVariant.mime,
                bitrateBps = bps,
                sizeBytes = finalSize,
                isEstimatedSize = isEst,
                isDefault = if (hasExplicitDefault) (a.isDefault || a.role.equals("Original", true)) else (idx == 0),
                httpHeaders = a.headers,
                sourceEngine = ENGINE_TIER_STREAM,
                codec = codecTag,
                role = a.role,
                nativeVariant = extractVariant,
            )
        }
    }

    fun collectAllPageAndManifestSubtitles(
        media: UhMediaSnapshot,
        pageUrl: String,
        allVariants: List<UhStreamQualityVariant>,
    ): List<UhExtractedSubtitleTrack> {
        val out = ArrayList<UhExtractedSubtitleTrack>()
        out.addAll(allVariants.flatMap { it.subtitleTracks })

        val primaryHdrs = allVariants.firstOrNull()?.headers.orEmpty()
        val capturedSubs = UhMediaController.findCapturedSubtitlesForPage(pageUrl, media.isPrivate)
        val mergedDetected: List<UhDetectedSubtitle> = buildList {
            addAll(media.detectedSubtitleTracks)
            addAll(capturedSubs)
            media.detectedSubtitles.forEach { rawUrl ->
                if (rawUrl.startsWith("http", true)) add(UhDetectedSubtitle(url = rawUrl, pageUrl = pageUrl, headers = primaryHdrs))
            }
        }
        mergedDetected.forEachIndexed { idx, sub ->
            if (!sub.url.startsWith("http", true)) return@forEachIndexed
            val low = sub.url.lowercase(Locale.ROOT)
            val subExt = when {
                sub.mime.contains("ttml", true) || low.contains("ttml") -> "ttml"
                low.contains(".ass") -> "ass"
                low.contains(".ssa") -> "ssa"
                low.contains(".srt") -> "srt"
                else -> "vtt"
            }
            val langCode = sub.langCode.ifBlank {
                extractQueryParam(sub.url, "lang").ifBlank { extractQueryParam(sub.url, "tlang") }
            }.lowercase(Locale.ROOT)
            val cleanSourceName = sub.label.trim().takeUnless {
                it.startsWith("http://", true) || it.startsWith("https://", true)
            }.orEmpty()
            val langDisplay = cleanSourceName.ifBlank {
                if (langCode.isNotBlank()) UhMediaExtractorParsers.resolveLanguageDisplay(langCode) else "Subtitles ${idx + 1}"
            }
            val isAuto = sub.isAuto || low.contains("kind=asr")
            val finalLabel = if (isAuto && !langDisplay.contains("auto", true)) "$langDisplay (Auto)" else langDisplay
            out.add(
                UhExtractedSubtitleTrack(
                    id = "nat_sub_${idx}_${langCode.ifBlank { subExt }}",
                    langCode = langCode,
                    label = finalLabel,
                    url = sub.url,
                    ext = subExt,
                    isAutoGenerated = isAuto,
                    httpHeaders = sub.headers.ifEmpty { primaryHdrs },
                ),
            )
        }
        return out.distinctBy {
            "${it.langCode.lowercase(Locale.ROOT)}|${it.label.trim().lowercase(Locale.ROOT)}|${it.isAutoGenerated}|${it.url}"
        }
    }

    fun classifyKind(url: String, kindHint: String, mime: String): String {
        val low = url.lowercase(Locale.ROOT)
        val m = mime.lowercase(Locale.ROOT)
        return when {
            kindHint == "hls" || low.contains(".m3u8") || m.contains("mpegurl") -> "hls"
            kindHint == "dash" || low.contains(".mpd") || m.contains("dash+xml") -> "dash"
            kindHint == "audio" || m.startsWith("audio/") || low.contains(".m4a") || low.contains(".mp3") || low.contains(".ogg") -> "audio"
            else -> "video"
        }
    }

    fun estimateBytes(bps: Long, durationSec: Long): Long = if (bps > 0L && durationSec > 0L) (bps * durationSec) / 8L else 0L

    fun extensionForUrl(url: String): String = when {
        url.contains(".mp3", true) -> "mp3"
        url.contains(".ogg", true) || url.contains(".opus", true) -> "ogg"
        url.contains(".webm", true) -> "webm"
        else -> "m4a"
    }

    fun sanitizeVideoFileName(title: String, ext: String): String {
        val cleaned = title.replace(Regex("""[\\/:*?"<>|]+"""), " ").replace(Regex("""\s+"""), " ").trim().take(80).ifBlank { "video_${System.currentTimeMillis()}" }
        return if (cleaned.endsWith(".$ext", ignoreCase = true)) cleaned else "$cleaned.$ext"
    }

    private fun extractQueryParam(url: String, key: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return ""
        for (pair in url.substring(qIdx + 1).substringBefore('#').split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq).equals(key, ignoreCase = true)) {
                return runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault(pair.substring(eq + 1))
            }
        }
        return ""
    }

    private data class ItagSpec(
        val height: Int,
        val label: String,
        val isAudio: Boolean,
        val mime: String,
        val badge: String,
        val isMutedVideoOnly: Boolean = false,
        val bitrateHintBps: Long = 0L,
        val codec: String = "",
    )

    private fun parseItagSpec(itag: String): ItagSpec? = when (itag.trim()) {
        "18" -> ItagSpec(360, "360p", false, "video/mp4", "H.264")
        "22" -> ItagSpec(720, "720p", false, "video/mp4", "H.264")
        "37" -> ItagSpec(1080, "1080p", false, "video/mp4", "H.264")
        "134" -> ItagSpec(360, "360p", false, "video/mp4", "H.264", true)
        "135" -> ItagSpec(480, "480p", false, "video/mp4", "H.264", true)
        "136" -> ItagSpec(720, "720p", false, "video/mp4", "H.264", true)
        "137" -> ItagSpec(1080, "1080p", false, "video/mp4", "H.264", true)
        "298" -> ItagSpec(720, "720p60", false, "video/mp4", "H.264", true)
        "299" -> ItagSpec(1080, "1080p60", false, "video/mp4", "H.264", true)
        "243" -> ItagSpec(360, "360p", false, "video/webm", "VP9", true)
        "244" -> ItagSpec(480, "480p", false, "video/webm", "VP9", true)
        "247" -> ItagSpec(720, "720p", false, "video/webm", "VP9", true)
        "248" -> ItagSpec(1080, "1080p", false, "video/webm", "VP9", true)
        "271" -> ItagSpec(1440, "1440p", false, "video/webm", "VP9", true)
        "313" -> ItagSpec(2160, "2160p", false, "video/webm", "VP9", true)
        "397" -> ItagSpec(480, "480p", false, "video/mp4", "AV1", true)
        "398" -> ItagSpec(720, "720p60", false, "video/mp4", "AV1", true)
        "399" -> ItagSpec(1080, "1080p60", false, "video/mp4", "AV1", true)
        "401" -> ItagSpec(2160, "2160p60", false, "video/mp4", "AV1", true)
        "139" -> ItagSpec(0, "Original Audio • M4A", true, "audio/mp4", "M4A", bitrateHintBps = 48_000L, codec = "M4A")
        "140" -> ItagSpec(0, "Original Audio • M4A", true, "audio/mp4", "M4A", bitrateHintBps = 128_000L, codec = "M4A")
        "249" -> ItagSpec(0, "Original Audio • Opus", true, "audio/webm", "Opus", bitrateHintBps = 50_000L, codec = "Opus")
        "250" -> ItagSpec(0, "Original Audio • Opus", true, "audio/webm", "Opus", bitrateHintBps = 70_000L, codec = "Opus")
        "251" -> ItagSpec(0, "Original Audio • Opus", true, "audio/webm", "Opus", bitrateHintBps = 160_000L, codec = "Opus")
        else -> null
    }
}
