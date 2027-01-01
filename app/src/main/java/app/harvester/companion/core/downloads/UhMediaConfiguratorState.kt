package app.harvester.companion.core.downloads

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.Locale

// --- Section: ClipRangeAndMetricsHelpers ---

internal data class ClipValidationResult(
    val isValid: Boolean,
    val startSec: Long?,
    val endSec: Long?,
    val errorText: String? = null,
)

internal object UhMediaClipHelpers {

    fun parseClipTimeSeconds(raw: String): Long? {
        val clean = raw.trim()
        if (clean.isBlank()) return null
        if (!clean.contains(':')) {
            return clean.toLongOrNull()?.takeIf { it >= 0L }
        }
        val parts = clean.split(':')
        if (parts.size !in 2..3) return null
        val nums = parts.map { it.trim().toLongOrNull() ?: return null }
        if (nums.any { it < 0L }) return null
        return when (nums.size) {
            2 -> nums[0] * 60L + nums[1]
            3 -> nums[0] * 3600L + nums[1] * 60L + nums[2]
            else -> null
        }
    }

    fun validateClipRange(
        startRaw: String,
        endRaw: String,
        durationSec: Long,
    ): ClipValidationResult {
        val startBlank = startRaw.isBlank()
        val endBlank = endRaw.isBlank()
        if (startBlank && endBlank) return ClipValidationResult(isValid = true, startSec = null, endSec = null)

        val parsedStart = if (startBlank) null else parseClipTimeSeconds(startRaw)
        if (!startBlank && parsedStart == null) {
            return ClipValidationResult(false, null, null, "Use seconds or mm:ss for start time")
        }
        val parsedEnd = if (endBlank) null else parseClipTimeSeconds(endRaw)
        if (!endBlank && parsedEnd == null) {
            return ClipValidationResult(false, null, null, "Use seconds or mm:ss for end time")
        }
        val effStart = parsedStart ?: 0L
        if (parsedEnd != null && parsedEnd <= effStart) {
            return ClipValidationResult(false, parsedStart, parsedEnd, "End time must be after start time")
        }
        if (durationSec > 0L && effStart >= durationSec) {
            return ClipValidationResult(false, parsedStart, parsedEnd, "Start time exceeds media length")
        }
        val clampedEnd = if (durationSec > 0L && parsedEnd != null) parsedEnd.coerceAtMost(durationSec) else parsedEnd
        return ClipValidationResult(isValid = true, startSec = parsedStart, endSec = clampedEnd)
    }

    fun formatCompactDuration(totalSec: Long): String {
        val safe = totalSec.coerceAtLeast(0L)
        val h = safe / 3600L
        val m = (safe % 3600L) / 60L
        val s = safe % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }
}

// --- Section: SharedMediaConfiguratorState ---

@Stable
internal class UhMediaConfiguratorState(
    val media: UhExtractedMedia,
    val dlPrefs: UhDownloaderSettingsSnapshot,
    val preferredLang: String,
    initialFileBaseName: String,
    val playerPositionSec: Long = 0L,
) {
    var activeTab by mutableIntStateOf(
        if (media.videoFormats.isEmpty() && media.audioTracks.isNotEmpty()) 1 else 0,
    )
    var showAllFormats by mutableStateOf(false)
    var containerFilter by mutableStateOf(dlPrefs.defaultContainer)
    var selectedVideo by mutableStateOf(
        UhMediaSelectionHelpers.pickDefaultVideoFormat(media.videoFormats, dlPrefs),
    )
    var selectedAudioOnly by mutableStateOf(
        UhMediaSelectionHelpers.pickDefaultAudioTracks(media.audioTracks, dlPrefs).firstOrNull()
            ?: media.audioTracks.firstOrNull(),
    )
    var audioOutputFormat by mutableStateOf(dlPrefs.defaultAudioFormat) // "auto" = lossless original
    var audioModeKey by mutableStateOf(
        run {
            val deduped = UhMediaSelectionHelpers.dedupeAudioTracksForVideoContainer(
                media.audioTracks,
                if (dlPrefs.defaultContainer == "webm") "webm" else "mp4",
            )
            if (dlPrefs.downloadAllAudioLanguages && deduped.size > 1) {
                AUDIO_MODE_ALL_MKV
            } else {
                deduped.firstOrNull { it.isDefault }?.id
                    ?: UhMediaSelectionHelpers.pickDefaultAudioTracks(deduped, dlPrefs).firstOrNull()?.id
                    ?: deduped.firstOrNull()?.id
                    ?: AUDIO_MODE_ALL_MKV
            }
        },
    )
    var subModeKey by mutableStateOf(dlPrefs.subtitleMode)
    var selectedSubIds by mutableStateOf(
        UhMediaSelectionHelpers.pickDefaultSubtitleTracks(media.subtitleTracks, dlPrefs, preferredLang)
            .map { it.id }
            .toSet(),
    )
    var embedChapters by mutableStateOf(media.chapters.isNotEmpty() && dlPrefs.embedThumbnailAndMetadata)
    var showTrimDialog by mutableStateOf(false)
    var clipStartRaw by mutableStateOf("")
    var clipEndRaw by mutableStateOf("")
    var hasEditedName by mutableStateOf(false)
    var fileBaseName by mutableStateOf(initialFileBaseName)

    val resolvedTab: Int
        get() = when {
            media.videoFormats.isEmpty() && media.audioTracks.isNotEmpty() -> 1
            media.audioTracks.isEmpty() -> 0
            else -> activeTab
        }

    /** Deduplicated to 1 container-compatible best track per (canonicalLanguage, role) for Video mode. */
    val dedupedVideoAudioTracks: List<UhExtractedAudioTrack>
        get() {
            val tentativeExt = when {
                selectedSubIds.isNotEmpty() -> "mkv"
                containerFilter in setOf("mp4", "webm", "mkv") -> containerFilter
                else -> selectedVideo?.ext?.lowercase(Locale.ROOT)?.takeIf { it in setOf("mp4", "webm", "mkv") } ?: "mp4"
            }
            return UhMediaSelectionHelpers.dedupeAudioTracksForVideoContainer(media.audioTracks, tentativeExt)
        }

    val chosenTracksForVideo: List<UhExtractedAudioTrack>
        get() {
            val pool = dedupedVideoAudioTracks
            return when {
                pool.isEmpty() -> emptyList()
                audioModeKey == AUDIO_MODE_ALL_MKV -> pool
                else -> listOfNotNull(
                    pool.firstOrNull { it.id == audioModeKey }
                        ?: media.audioTracks.firstOrNull { it.id == audioModeKey }
                        ?: pool.firstOrNull(),
                )
            }
        }

    val chosenSubsForVideo: List<UhExtractedSubtitleTrack>
        get() = media.subtitleTracks.filter { it.id in selectedSubIds }

    val availableContainers: List<String>
        get() = buildList {
            add("auto")
            if (media.videoFormats.any { it.ext.equals("mp4", true) }) add("mp4")
            add("mkv")
            if (media.videoFormats.any { it.ext.equals("webm", true) }) add("webm")
        }.distinct()

    val filteredVideoFormats: List<UhExtractedFormat>
        get() = when (containerFilter) {
            "mp4" -> media.videoFormats.filter { it.ext.equals("mp4", true) }
            "webm" -> media.videoFormats.filter { it.ext.equals("webm", true) }
            else -> media.videoFormats
        }.ifEmpty { media.videoFormats }

    val tieredVideoFormats: List<UhExtractedFormat>
        get() = UhMediaSelectionHelpers.buildQualityTiers(filteredVideoFormats)

    val displayedVideoFormats: List<UhExtractedFormat>
        get() = if (showAllFormats) filteredVideoFormats else tieredVideoFormats

    val effectiveExt: String
        get() = UhMediaSelectionHelpers.resolveOutputContainerExt(
            chosenFormat = if (resolvedTab == 1) {
                selectedAudioOnly?.let { UhExtractedFormat(id = it.id, label = it.label, ext = it.ext, mime = it.mime, isAudioOnly = true) }
            } else selectedVideo,
            selectedAudios = if (resolvedTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo,
            selectedSubtitles = if (resolvedTab == 1) emptyList() else chosenSubsForVideo,
            prefs = dlPrefs.copy(defaultContainer = containerFilter, defaultAudioFormat = audioOutputFormat),
        )

    val useMkvForVideo: Boolean
        get() = resolvedTab == 0 && effectiveExt == "mkv"

    val effectiveMime: String
        get() = if (resolvedTab == 1 && (selectedAudioOnly?.sourceEngine == "native" || selectedAudioOnly?.nativeVariant != null)) {
            when (effectiveExt.lowercase(Locale.ROOT)) {
                "opus" -> "audio/x-uh-extract-opus"
                "mp3" -> "audio/mpeg"
                else -> "audio/x-uh-extract-m4a"
            }
        } else {
            UhMediaSelectionHelpers.mimeForExt(effectiveExt)
        }

    val clipValidation: ClipValidationResult
        get() = if (clipTrimCapability == ClipTrimCapability.SEGMENT_RANGE) {
            UhMediaClipHelpers.validateClipRange(clipStartRaw, clipEndRaw, media.durationSec)
        } else {
            ClipValidationResult(isValid = true, startSec = null, endSec = null)
        }

    val clipTrimCapability: ClipTrimCapability
        get() = UhMediaSelectionHelpers.resolveClipTrimCapability(selectedVideo, resolvedTab, selectedAudioOnly)

    val effectiveSizePair: Pair<Long, Boolean>
        get() {
            val basePair = if (resolvedTab == 1) {
                (selectedAudioOnly?.sizeBytes ?: 0L) to (selectedAudioOnly?.isEstimatedSize ?: false)
            } else {
                val v = selectedVideo
                val vSz = v?.sizeBytes ?: 0L
                val aSz = if (v?.isVideoOnly == true || chosenTracksForVideo.size > 1) {
                    chosenTracksForVideo.sumOf { it.sizeBytes }
                } else 0L
                val est = (v?.isEstimatedSize ?: false) || chosenTracksForVideo.any { it.isEstimatedSize }
                (vSz + aSz) to est
            }
            val clip = clipValidation
            val isClipped = clip.isValid && (clip.startSec != null || clip.endSec != null)
            if (isClipped && media.durationSec > 0L && basePair.first > 0L && clipTrimCapability == ClipTrimCapability.SEGMENT_RANGE) {
                val cStart = (clip.startSec ?: 0L).coerceAtLeast(0L)
                val cEnd = (clip.endSec ?: media.durationSec).coerceIn(cStart + 1L, media.durationSec)
                val ratio = ((cEnd - cStart).toDouble() / media.durationSec.toDouble()).coerceIn(0.02, 1.0)
                return ((basePair.first.toDouble() * ratio).toLong().coerceAtLeast(64L * 1024L)) to true
            }
            return basePair
        }

    val canDownload: Boolean
        get() = clipValidation.isValid && (if (resolvedTab == 0) selectedVideo != null else selectedAudioOnly != null)

    fun dispatchDownload(context: Context, pageUrl: String, isPrivate: Boolean, headers: Map<String, String>): String {
        val clip = clipValidation
        val allowTrim = clipTrimCapability == ClipTrimCapability.SEGMENT_RANGE
        return dispatchExtractedMediaDownload(
            context = context,
            pageUrl = pageUrl,
            media = media,
            isPrivate = isPrivate,
            headers = headers,
            activeTab = resolvedTab,
            selectedVideo = selectedVideo,
            selectedAudioOnly = selectedAudioOnly,
            chosenTracksForVideo = chosenTracksForVideo,
            chosenSubtitlesForVideo = chosenSubsForVideo,
            useMkvForVideo = useMkvForVideo,
            effectiveExt = effectiveExt,
            effectiveMime = effectiveMime,
            effectiveSizeBytes = effectiveSizePair.first,
            fileBaseName = fileBaseName,
            dlPrefs = dlPrefs.copy(defaultAudioFormat = audioOutputFormat),
            embedChapters = embedChapters,
            clipStartSec = if (allowTrim) clip.startSec else null,
            clipEndSec = if (allowTrim) clip.endSec else null,
        )
    }
}

@Composable
internal fun rememberUhMediaConfiguratorState(
    media: UhExtractedMedia,
    dlPrefs: UhDownloaderSettingsSnapshot,
    key: Any?,
    fallbackTitle: String = media.title,
    playerPositionSec: Long = 0L,
): UhMediaConfiguratorState {
    val deviceLang = remember { Locale.getDefault().language.ifBlank { "en" } }
    val preferredLang = remember(dlPrefs.preferredSubtitleLang) {
        if (dlPrefs.preferredSubtitleLang == "auto") deviceLang else dlPrefs.preferredSubtitleLang
    }
    val initialName = remember(key, media.title, fallbackTitle) {
        sanitizeMediaFileBaseName(media.title.ifBlank { fallbackTitle }.substringBeforeLast('.', media.title.ifBlank { fallbackTitle }))
    }
    return remember(key, media) {
        UhMediaConfiguratorState(media, dlPrefs, preferredLang, initialName, playerPositionSec)
    }
}
