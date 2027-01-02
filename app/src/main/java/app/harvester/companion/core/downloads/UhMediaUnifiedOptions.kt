package app.harvester.companion.core.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

// --- Section: SharedFullMediaOptionsPanel ---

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

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showVideoTab && showAudioTab) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = scheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SelectableModeTab("Video (${media.videoFormats.size})", resolvedTab == 0, Modifier.weight(1f)) {
                        state.activeTab = 0
                    }
                    SelectableModeTab("Audio (${media.audioTracks.size})", resolvedTab == 1, Modifier.weight(1f)) {
                        state.activeTab = 1
                    }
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
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { state.showAllFormats = !state.showAllFormats }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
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

            AudioLanguagePickerSection(
                dedupedTracks = state.dedupedVideoAudioTracks,
                audioModeKey = state.audioModeKey,
                onSelectModeKey = { state.audioModeKey = it },
            )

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
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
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
                media.audioTracks.take(40).forEach { track ->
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
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = scheme.primaryContainer.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Using MKV container so selected audio languages & SRT subtitles embed cleanly.",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        if (resolvedTab == 0 && media.chapters.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = scheme.surfaceContainer,
                border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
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

        OutlinedTextField(
            value = state.fileBaseName,
            onValueChange = {
                state.hasEditedName = true
                state.fileBaseName = it.take(80)
            },
            singleLine = true,
            label = { Text("File name", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
            suffix = { Text(".${state.effectiveExt}") },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
