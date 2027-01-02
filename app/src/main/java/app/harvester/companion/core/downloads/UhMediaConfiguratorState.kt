package app.harvester.companion.core.downloads

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.Locale

// --- Section: MediaDurationFormatting ---

internal object UhMediaClipHelpers {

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
    initialMedia: UhExtractedMedia,
    val dlPrefs: UhDownloaderSettingsSnapshot,
    val preferredLang: String,
    initialFileBaseName: String,
) {
    var media by mutableStateOf(initialMedia)
        private set

    var activeTab by mutableIntStateOf(
        if (initialMedia.videoFormats.isEmpty() && initialMedia.audioTracks.isNotEmpty()) 1 else 0,
    )
    var showAllFormats by mutableStateOf(false)
    var containerFilter by mutableStateOf(dlPrefs.defaultContainer)
    var selectedVideo by mutableStateOf(
        UhMediaSelectionHelpers.pickDefaultVideoFormat(initialMedia.videoFormats, dlPrefs),
    )
    var selectedAudioOnly by mutableStateOf(
        UhMediaSelectionHelpers.pickDefaultAudioTracks(initialMedia.audioTracks, dlPrefs).firstOrNull()
            ?: initialMedia.audioTracks.firstOrNull(),
    )
    var audioOutputFormat by mutableStateOf(dlPrefs.defaultAudioFormat) // "auto" = lossless original
    var audioModeKey by mutableStateOf(
        run {
            val deduped = UhMediaSelectionHelpers.dedupeAudioTracksForVideoContainer(
                initialMedia.audioTracks,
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
        UhMediaSelectionHelpers.pickDefaultSubtitleTracks(initialMedia.subtitleTracks, dlPrefs, preferredLang)
            .map { it.id }
            .toSet(),
    )
    var embedChapters by mutableStateOf(initialMedia.chapters.isNotEmpty() && dlPrefs.embedThumbnailAndMetadata)
    var hasEditedName by mutableStateOf(false)
    var fileBaseName by mutableStateOf(initialFileBaseName)

    /**
     * Merges newly refined formats/subtitles from progressive extraction (Phase 2) without
     * wiping out quality, audio, subtitle, container, or filename choices made by the user.
     */
    fun updateRefinedMedia(refined: UhExtractedMedia, fallbackTitle: String = refined.title) {
        if (media == refined) return
        val prevMedia = media
        val prevVideo = selectedVideo
        val prevAudioOnly = selectedAudioOnly
        val prevAudioTrack = prevMedia.audioTracks.firstOrNull { it.id == audioModeKey }
        val prevSelectedSubTracks = prevMedia.subtitleTracks.filter { it.id in selectedSubIds }

        media = refined

        if (!hasEditedName) {
            val nextTitle = refined.title.ifBlank { fallbackTitle }
            val nextBase = sanitizeMediaFileBaseName(nextTitle.substringBeforeLast('.', nextTitle))
            if (nextBase.isNotBlank()) {
                fileBaseName = nextBase
            }
        }

        if (prevMedia.chapters.isEmpty() && refined.chapters.isNotEmpty() && dlPrefs.embedThumbnailAndMetadata) {
            embedChapters = true
        }

        val pool = filteredVideoFormats
        selectedVideo = when {
            pool.isEmpty() -> null
            prevVideo == null -> UhMediaSelectionHelpers.pickDefaultVideoFormat(pool, dlPrefs)
            else -> {
                pool.firstOrNull { it.id == prevVideo.id }
                    ?: pool.firstOrNull {
                        it.height == prevVideo.height &&
                            it.ext.equals(prevVideo.ext, ignoreCase = true) &&
                            (it.fps >= 50) == (prevVideo.fps >= 50)
                    }
                    ?: pool.firstOrNull { it.height == prevVideo.height }
                    ?: UhMediaSelectionHelpers.pickDefaultVideoFormat(pool, dlPrefs)
            }
        }

        val normLang: (String) -> String = { raw ->
            raw.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        }

        selectedAudioOnly = when {
            refined.audioTracks.isEmpty() -> null
            prevAudioOnly == null -> UhMediaSelectionHelpers.pickDefaultAudioTracks(refined.audioTracks, dlPrefs).firstOrNull()
                ?: refined.audioTracks.firstOrNull()
            else -> {
                val prevLang = normLang(prevAudioOnly.langCode)
                refined.audioTracks.firstOrNull { it.id == prevAudioOnly.id }
                    ?: refined.audioTracks.firstOrNull {
                        normLang(it.langCode) == prevLang &&
                            it.role == prevAudioOnly.role
                    }
                    ?: refined.audioTracks.firstOrNull {
                        normLang(it.langCode) == prevLang
                    }
                    ?: UhMediaSelectionHelpers.pickDefaultAudioTracks(refined.audioTracks, dlPrefs).firstOrNull()
                    ?: refined.audioTracks.firstOrNull()
            }
        }

        val dedupedVideoAudio = dedupedVideoAudioTracks
        if (audioModeKey != AUDIO_MODE_ALL_MKV) {
            val matchedTrack = when {
                dedupedVideoAudio.isEmpty() -> null
                prevAudioTrack != null -> {
                    val prevLang = normLang(prevAudioTrack.langCode)
                    dedupedVideoAudio.firstOrNull { it.id == audioModeKey }
                        ?: dedupedVideoAudio.firstOrNull {
                            normLang(it.langCode) == prevLang &&
                                it.role == prevAudioTrack.role
                        }
                        ?: dedupedVideoAudio.firstOrNull {
                            normLang(it.langCode) == prevLang
                        }
                }
                else -> dedupedVideoAudio.firstOrNull { it.id == audioModeKey }
            }
            audioModeKey = matchedTrack?.id ?: when {
                dlPrefs.downloadAllAudioLanguages && dedupedVideoAudio.size > 1 -> AUDIO_MODE_ALL_MKV
                else -> dedupedVideoAudio.firstOrNull { it.isDefault }?.id
                    ?: UhMediaSelectionHelpers.pickDefaultAudioTracks(dedupedVideoAudio, dlPrefs).firstOrNull()?.id
                    ?: dedupedVideoAudio.firstOrNull()?.id
                    ?: AUDIO_MODE_ALL_MKV
            }
        }

        selectedSubIds = when (subModeKey) {
            SUB_MODE_OFF -> emptySet()
            SUB_MODE_ALL -> refined.subtitleTracks.map { it.id }.toSet()
            SUB_MODE_PREFERRED -> UhMediaSelectionHelpers.pickDefaultSubtitleTracks(
                tracks = refined.subtitleTracks,
                prefs = dlPrefs.copy(subtitleMode = SUB_MODE_PREFERRED),
                resolvedDeviceLang = preferredLang,
            ).map { it.id }.toSet()
            else -> {
                val keptIds = prevSelectedSubTracks.mapNotNull { prevSub ->
                    val prevLang = normLang(prevSub.langCode)
                    val prevLabel = prevSub.label.trim().lowercase(Locale.ROOT)
                    refined.subtitleTracks.firstOrNull { it.id == prevSub.id }?.id
                        ?: refined.subtitleTracks.firstOrNull {
                            normLang(it.langCode) == prevLang &&
                                it.label.trim().lowercase(Locale.ROOT) == prevLabel &&
                                it.isAutoGenerated == prevSub.isAutoGenerated
                        }?.id
                        ?: refined.subtitleTracks.firstOrNull {
                            normLang(it.langCode) == prevLang &&
                                it.isAutoGenerated == prevSub.isAutoGenerated
                        }?.id
                }.toSet()
                keptIds
            }
        }
    }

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

    val effectiveSizePair: Pair<Long, Boolean>
        get() = if (resolvedTab == 1) {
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

    val canDownload: Boolean
        get() = if (resolvedTab == 0) selectedVideo != null else selectedAudioOnly != null

    fun dispatchDownload(context: Context, pageUrl: String, isPrivate: Boolean, headers: Map<String, String>): String {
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
        )
    }
}

@Composable
internal fun rememberUhMediaConfiguratorState(
    media: UhExtractedMedia,
    dlPrefs: UhDownloaderSettingsSnapshot,
    key: Any?,
    fallbackTitle: String = media.title,
): UhMediaConfiguratorState {
    val deviceLang = remember { Locale.getDefault().language.ifBlank { "en" } }
    val preferredLang = remember(dlPrefs.preferredSubtitleLang) {
        if (dlPrefs.preferredSubtitleLang == "auto") deviceLang else dlPrefs.preferredSubtitleLang
    }
    val initialName = remember(key) {
        val raw = media.title.ifBlank { fallbackTitle }
        sanitizeMediaFileBaseName(raw.substringBeforeLast('.', raw))
    }
    val state = remember(key) {
        UhMediaConfiguratorState(media, dlPrefs, preferredLang, initialName)
    }
    LaunchedEffect(media, fallbackTitle) {
        state.updateRefinedMedia(media, fallbackTitle)
    }
    return state
}
