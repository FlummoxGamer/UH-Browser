package app.harvester.companion.core.downloads

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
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
            val distinctLangs = media.audioTracks.mapNotNull { t ->
                t.langCode.lowercase(Locale.ROOT).substringBefore('-').takeIf { it.isNotBlank() }
            }.distinct()
            val multiLangOrRole = distinctLangs.size > 1 ||
                media.audioTracks.count { it.role.isNotBlank() } > 1 && media.audioTracks.map { it.role }.distinct().size > 1
            if (multiLangOrRole && dlPrefs.defaultContainer != "mp4") {
                AUDIO_MODE_ALL_MKV
            } else {
                UhMediaSelectionHelpers.pickDefaultAudioTracks(media.audioTracks, dlPrefs).firstOrNull()?.id
                    ?: media.audioTracks.firstOrNull()?.id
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
    var trimExpanded by mutableStateOf(false)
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

    val chosenTracksForVideo: List<UhExtractedAudioTrack>
        get() = when {
            media.audioTracks.isEmpty() -> emptyList()
            audioModeKey == AUDIO_MODE_ALL_MKV -> media.audioTracks
            else -> listOfNotNull(media.audioTracks.firstOrNull { it.id == audioModeKey } ?: media.audioTracks.firstOrNull())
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
            val aSz = if (v?.isVideoOnly == true || chosenTracksForVideo.size > 1) chosenTracksForVideo.sumOf { it.sizeBytes } else 0L
            val est = (v?.isEstimatedSize ?: false) || chosenTracksForVideo.any { it.isEstimatedSize }
            (vSz + aSz) to est
        }

    val clipValidation: ClipValidationResult
        get() = UhMediaClipHelpers.validateClipRange(clipStartRaw, clipEndRaw, media.durationSec)

    val canDownload: Boolean
        get() = clipValidation.isValid && (if (resolvedTab == 0) selectedVideo != null else selectedAudioOnly != null)

    fun dispatchDownload(context: Context, pageUrl: String, isPrivate: Boolean, headers: Map<String, String>): String {
        val clip = clipValidation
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
            clipStartSec = clip.startSec,
            clipEndSec = clip.endSec,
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
    val initialName = remember(key, media.title, fallbackTitle) {
        sanitizeMediaFileBaseName(media.title.ifBlank { fallbackTitle }.substringBeforeLast('.', media.title.ifBlank { fallbackTitle }))
    }
    return remember(key, media) {
        UhMediaConfiguratorState(media, dlPrefs, preferredLang, initialName)
    }
}

// --- Section: SharedQuickPresetsAndFullOptions ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UhMediaQuickPresetsRow(
    state: UhMediaConfiguratorState,
) {
    val media = state.media
    val scheme = MaterialTheme.colorScheme
    val topVideos = remember(media.videoFormats) {
        UhMediaSelectionHelpers.buildQualityTiers(media.videoFormats).take(3)
    }
    val topAudio = remember(media.audioTracks, state.dlPrefs) {
        UhMediaSelectionHelpers.pickDefaultAudioTracks(media.audioTracks, state.dlPrefs).firstOrNull()
            ?: media.audioTracks.firstOrNull()
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        topVideos.forEach { fmt ->
            val selected = state.resolvedTab == 0 && state.selectedVideo?.id == fmt.id
            val audioSz = if (fmt.isVideoOnly || state.chosenTracksForVideo.size > 1) {
                state.chosenTracksForVideo.sumOf { it.sizeBytes }
            } else 0L
            val est = fmt.isEstimatedSize || state.chosenTracksForVideo.any { it.isEstimatedSize }
            val sz = UhMediaSelectionHelpers.formatRealSizeLabel(fmt.sizeBytes + audioSz, est)
            SmallChoiceChip(
                label = if (sz != "Unknown size") "${fmt.label} • $sz" else fmt.label,
                selected = selected,
            ) {
                state.activeTab = 0
                state.selectedVideo = fmt
            }
        }
        if (topAudio != null) {
            val selected = state.resolvedTab == 1 && state.selectedAudioOnly?.id == topAudio.id
            val sz = UhMediaSelectionHelpers.formatRealSizeLabel(topAudio.sizeBytes, topAudio.isEstimatedSize)
            val extLabel = topAudio.ext.uppercase(Locale.ROOT)
            SmallChoiceChip(
                label = if (sz != "Unknown size") "Audio $extLabel • $sz" else "Audio $extLabel",
                selected = selected,
            ) {
                state.activeTab = 1
                state.selectedAudioOnly = topAudio
            }
        }
    }
    if (media.subtitleTracks.isNotEmpty() && state.chosenSubsForVideo.isNotEmpty() && state.resolvedTab == 0) {
        Text(
            text = "Includes ${state.chosenSubsForVideo.size} subtitle track(s) • ${state.effectiveExt.uppercase(Locale.ROOT)}",
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UhMediaUnifiedOptionsPanel(
    state: UhMediaConfiguratorState,
) {
    val scheme = MaterialTheme.colorScheme
    val media = state.media
    val showVideoTab = media.videoFormats.isNotEmpty()
    val showAudioTab = media.audioTracks.isNotEmpty()
    val resolvedTab = state.resolvedTab
    val preferredSubTrack = remember(media.subtitleTracks, state.preferredLang) {
        media.subtitleTracks.firstOrNull {
            it.langCode.substringBefore('-').equals(state.preferredLang.substringBefore('-'), true)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showVideoTab && showAudioTab) {
            Surface(shape = RoundedCornerShape(10.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SelectableModeTab("Video (${media.videoFormats.size})", resolvedTab == 0, Modifier.weight(1f)) { state.activeTab = 0 }
                    SelectableModeTab("Audio (${media.audioTracks.size})", resolvedTab == 1, Modifier.weight(1f)) { state.activeTab = 1 }
                }
            }
        }

        if (resolvedTab == 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    state.availableContainers.forEach { key ->
                        val chipLabel = when (key) {
                            "auto" -> "Auto"
                            "webm" -> "WebM"
                            else -> key.uppercase(Locale.ROOT)
                        }
                        SmallChoiceChip(chipLabel, state.containerFilter == key) { state.containerFilter = key }
                    }
                }
                if (state.filteredVideoFormats.size > state.tieredVideoFormats.size) {
                    Text(
                        text = if (state.showAllFormats) "Tiers" else "All Formats",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { state.showAllFormats = !state.showAllFormats }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.displayedVideoFormats.take(40).forEach { fmt ->
                    val rowBytes = fmt.sizeBytes + if (fmt.isVideoOnly || state.chosenTracksForVideo.size > 1) {
                        state.chosenTracksForVideo.sumOf { it.sizeBytes }
                    } else 0L
                    val rowEst = fmt.isEstimatedSize || state.chosenTracksForVideo.any { it.isEstimatedSize }
                    val rowExt = if (state.useMkvForVideo) "MKV" else fmt.ext.uppercase(Locale.ROOT)
                    val badge = listOfNotNull(
                        rowExt,
                        fmt.vcodecBadge.takeIf { it.isNotBlank() && !it.equals(fmt.ext, true) },
                        if (state.chosenTracksForVideo.size > 1) "${state.chosenTracksForVideo.size} audio" else null,
                    ).joinToString(" • ")
                    MediaChoiceRow(
                        title = fmt.label,
                        subtitle = badge,
                        sizeLabel = UhMediaSelectionHelpers.formatRealSizeLabel(rowBytes, rowEst),
                        isEstimated = rowEst,
                        selected = state.selectedVideo?.id == fmt.id,
                        onClick = { state.selectedVideo = fmt },
                    )
                }
            }

            if (media.audioTracks.isNotEmpty()) {
                Text(
                    text = "AUDIO TRACKS (${media.audioTracks.size})",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (media.audioTracks.size > 1) {
                        SmallChoiceChip("All tracks (MKV)", state.audioModeKey == AUDIO_MODE_ALL_MKV) {
                            state.audioModeKey = AUDIO_MODE_ALL_MKV
                        }
                    }
                    media.audioTracks.forEach { t ->
                        SmallChoiceChip(t.label, state.audioModeKey == t.id) { state.audioModeKey = t.id }
                    }
                }
            }

            SubtitleTracksPickerSection(
                subtitles = media.subtitleTracks,
                selectedSubIds = state.selectedSubIds,
                subModeKey = state.subModeKey,
                preferredTrackId = preferredSubTrack?.id,
                onSelectAll = {
                    state.subModeKey = SUB_MODE_ALL
                    state.selectedSubIds = UhMediaSelectionHelpers.pickDefaultSubtitleTracks(
                        media.subtitleTracks,
                        state.dlPrefs.copy(subtitleMode = SUB_MODE_ALL),
                        state.preferredLang,
                    ).map { it.id }.toSet()
                },
                onSelectPreferred = {
                    state.subModeKey = SUB_MODE_PREFERRED
                    state.selectedSubIds = preferredSubTrack?.let { setOf(it.id) } ?: emptySet()
                },
                onSelectOff = {
                    state.subModeKey = SUB_MODE_OFF
                    state.selectedSubIds = emptySet()
                },
                onToggleSubId = { id ->
                    state.subModeKey = "custom"
                    state.selectedSubIds = if (id in state.selectedSubIds) state.selectedSubIds - id else state.selectedSubIds + id
                },
            )
        } else {
            Text(
                text = "AUDIO OUTPUT",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val origExt = state.selectedAudioOnly?.ext?.uppercase(Locale.ROOT).orEmpty().ifBlank { "M4A/Opus" }
                SmallChoiceChip("Original lossless ($origExt)", state.audioOutputFormat == "auto") {
                    state.audioOutputFormat = "auto"
                }
                SmallChoiceChip("M4A", state.audioOutputFormat == "m4a") { state.audioOutputFormat = "m4a" }
                SmallChoiceChip("Opus", state.audioOutputFormat == "opus") { state.audioOutputFormat = "opus" }
                SmallChoiceChip("MP3", state.audioOutputFormat == "mp3") { state.audioOutputFormat = "mp3" }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                media.audioTracks.take(24).forEach { track ->
                    val badge = listOfNotNull(
                        track.ext.uppercase(Locale.ROOT),
                        track.codec.takeIf { it.isNotBlank() && !it.equals(track.ext, true) },
                        track.langCode.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT),
                    ).joinToString(" • ")
                    MediaChoiceRow(
                        title = track.label,
                        subtitle = badge,
                        sizeLabel = UhMediaSelectionHelpers.formatRealSizeLabel(track.sizeBytes, track.isEstimatedSize),
                        isEstimated = track.isEstimatedSize,
                        selected = state.selectedAudioOnly?.id == track.id,
                        onClick = { state.selectedAudioOnly = track },
                    )
                }
            }
        }

        if (state.useMkvForVideo && state.containerFilter != "mkv" && (state.chosenTracksForVideo.size > 1 || state.chosenSubsForVideo.isNotEmpty())) {
            Text(
                text = "Auto-switched to MKV so selected audio & styled subtitle tracks embed cleanly.",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
            )
        }

        if (resolvedTab == 0 && media.chapters.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = scheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Embed Chapters (${media.chapters.size})",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Adds chapter markers inside the saved video",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.embedChapters,
                        onCheckedChange = { state.embedChapters = it },
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = scheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { state.trimExpanded = !state.trimExpanded },
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val rangeSummary = if (state.clipValidation.startSec != null || state.clipValidation.endSec != null) {
                        val s = state.clipValidation.startSec?.let { UhMediaClipHelpers.formatCompactDuration(it) } ?: "0:00"
                        val e = state.clipValidation.endSec?.let { UhMediaClipHelpers.formatCompactDuration(it) } ?: "End"
                        "Trim clip ($s – $e)"
                    } else {
                        "Trim clip (Optional)"
                    }
                    Text(rangeSummary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_CHEVRON_DOWN_24),
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                AnimatedVisibility(visible = state.trimExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.clipStartRaw,
                                onValueChange = { state.clipStartRaw = it.take(12) },
                                singleLine = true,
                                label = { Text("Start (mm:ss)") },
                                placeholder = { Text("0:00") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                modifier = Modifier.weight(1f).testTag("clip_start_input"),
                            )
                            OutlinedTextField(
                                value = state.clipEndRaw,
                                onValueChange = { state.clipEndRaw = it.take(12) },
                                singleLine = true,
                                label = { Text("End (mm:ss)") },
                                placeholder = {
                                    Text(if (media.durationSec > 0L) UhMediaClipHelpers.formatCompactDuration(media.durationSec) else "End")
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                modifier = Modifier.weight(1f).testTag("clip_end_input"),
                            )
                        }
                        state.clipValidation.errorText?.let { err ->
                            Text(err, style = MaterialTheme.typography.labelSmall, color = scheme.error)
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = state.fileBaseName,
            onValueChange = {
                state.hasEditedName = true
                state.fileBaseName = it.take(80)
            },
            singleLine = true,
            label = { Text("File name", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
            suffix = { Text(".${state.effectiveExt}") },
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// --- Section: PlaylistBatchQueueSection ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UhPlaylistBatchSection(
    media: UhExtractedMedia,
    isPrivate: Boolean,
    headers: Map<String, String>,
    dlPrefs: UhDownloaderSettingsSnapshot,
    context: Context,
    onQueued: () -> Unit = {},
) {
    if (!media.isPlaylist || media.playlistEntries.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    var selectedIds by remember(media.pageUrl, media.playlistEntries) {
        mutableStateOf(media.playlistEntries.map { it.id }.toSet())
    }
    var audioOnly by remember { mutableStateOf(false) }
    var targetHeight by remember { mutableIntStateOf(dlPrefs.defaultQualityHeight.takeIf { it > 0 } ?: 720) }
    var audioExt by remember { mutableStateOf(if (dlPrefs.defaultAudioFormat == "opus") "opus" else "m4a") }
    var includeSubs by remember { mutableStateOf(dlPrefs.subtitleMode != SUB_MODE_OFF) }
    var embedChapters by remember { mutableStateOf(dlPrefs.embedThumbnailAndMetadata) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = media.playlistTitle.ifBlank { "Playlist Queue" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${selectedIds.size} of ${media.playlistEntries.size} selected",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = {
                    selectedIds = if (selectedIds.size == media.playlistEntries.size) emptySet()
                    else media.playlistEntries.map { it.id }.toSet()
                },
            ) {
                Text(if (selectedIds.size == media.playlistEntries.size) "Clear all" else "Select all")
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0 to "Best Video", 1080 to "1080p", 720 to "720p", 480 to "480p").forEach { (h, lbl) ->
                SmallChoiceChip(lbl, !audioOnly && targetHeight == h) {
                    audioOnly = false
                    targetHeight = h
                }
            }
            SmallChoiceChip("Audio M4A", audioOnly && audioExt == "m4a") {
                audioOnly = true
                audioExt = "m4a"
            }
            SmallChoiceChip("Audio Opus", audioOnly && audioExt == "opus") {
                audioOnly = true
                audioExt = "opus"
            }
            if (!audioOnly) {
                SmallChoiceChip("Subtitles", includeSubs) { includeSubs = !includeSubs }
                SmallChoiceChip("Chapters", embedChapters) { embedChapters = !embedChapters }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp),
            contentPadding = PaddingValues(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(items = media.playlistEntries, key = { it.id }) { entry ->
                val checked = entry.id in selectedIds
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (checked) scheme.primaryContainer.copy(alpha = 0.55f) else scheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            selectedIds = if (checked) selectedIds - entry.id else selectedIds + entry.id
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { on ->
                                selectedIds = if (on) selectedIds + entry.id else selectedIds - entry.id
                            },
                        )
                        Box(
                            modifier = Modifier
                                .size(width = 48.dp, height = 34.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(scheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (entry.thumbnailUrl.isNotBlank() && !isPrivate) {
                                AsyncImage(
                                    model = entry.thumbnailUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_FILE_VIDEO_24),
                                    contentDescription = null,
                                    tint = scheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(
                                entry.uploader.takeIf { it.isNotBlank() },
                                entry.durationSec.takeIf { it > 0L }?.let { UhMediaClipHelpers.formatCompactDuration(it) },
                            ).joinToString(" • ")
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        Button(
            enabled = selectedIds.isNotEmpty(),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().testTag("playlist_batch_download_button"),
            onClick = {
                val chosen = media.playlistEntries.filter { it.id in selectedIds }
                val count = dispatchPlaylistBatchDownload(
                    context = context,
                    entries = chosen,
                    isPrivate = isPrivate,
                    headers = headers,
                    audioOnly = audioOnly,
                    targetQualityHeight = targetHeight,
                    audioExt = audioExt,
                    includeSubtitles = includeSubs,
                    embedChapters = embedChapters,
                    dlPrefs = dlPrefs,
                )
                Toast.makeText(context, "Queued $count item(s) for download", Toast.LENGTH_SHORT).show()
                onQueued()
            },
        ) {
            Text(
                text = "Download Selected (${selectedIds.size})",
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}
