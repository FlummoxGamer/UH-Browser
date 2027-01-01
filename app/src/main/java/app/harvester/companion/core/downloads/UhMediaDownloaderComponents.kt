package app.harvester.companion.core.downloads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import java.util.Locale

// --- Section: EngineSelectorAndTrackPickers ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtleTestEngineChip(
    selectedMode: UhExtractorEngineMode,
    activeResolvedEngine: String?,
    isLoading: Boolean,
    onSelectMode: (UhExtractorEngineMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val resolvedBadge = activeResolvedEngine?.takeIf { it.isNotBlank() }?.let {
        UhMediaExtractorEngine.engineDisplayBadge(it).removePrefix("Engine • ").trim()
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "ENGINE",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
            )
            if (!resolvedBadge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = scheme.secondaryContainer,
                ) {
                    Text(
                        text = "Active: $resolvedBadge",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = scheme.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth().testTag("test_engine_chip"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                UhExtractorEngineMode.entries.forEach { mode ->
                    val isSelected = selectedMode == mode
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = if (isSelected) scheme.primaryContainer else Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(9.dp))
                            .clickable(enabled = !isLoading) {
                                if (selectedMode != mode) onSelectMode(mode)
                            }
                            .testTag("engine_mode_${mode.id}"),
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 7.dp, horizontal = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioLanguagePickerSection(
    dedupedTracks: List<UhExtractedAudioTrack>,
    audioModeKey: String,
    onSelectModeKey: (String) -> Unit,
) {
    if (dedupedTracks.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(dedupedTracks.size <= 4) }
    val selectedTrack = dedupedTracks.firstOrNull { it.id == audioModeKey }
    val summaryText = when {
        dedupedTracks.size > 1 && audioModeKey == AUDIO_MODE_ALL_MKV -> "All ${dedupedTracks.size} languages (MKV)"
        selectedTrack != null -> UhMediaSelectionHelpers.displayLanguageLabelForVideo(selectedTrack)
        else -> UhMediaSelectionHelpers.displayLanguageLabelForVideo(dedupedTracks.first())
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_VIDEO_TRACKS_24),
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Audio Languages (${dedupedTracks.size})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = if (expanded) "Hide" else "Choose",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (dedupedTracks.size > 1) {
                        SmallChoiceChip(
                            label = "All Languages (MKV)",
                            selected = audioModeKey == AUDIO_MODE_ALL_MKV,
                        ) { onSelectModeKey(AUDIO_MODE_ALL_MKV) }
                    }
                    dedupedTracks.forEach { t ->
                        val langLabel = UhMediaSelectionHelpers.displayLanguageLabelForVideo(t)
                        val sz = UhMediaSelectionHelpers.formatRealSizeLabel(t.sizeBytes, t.isEstimatedSize)
                        val chipLbl = if (sz != "Unknown size") "$langLabel • $sz" else langLabel
                        SmallChoiceChip(chipLbl, audioModeKey == t.id) { onSelectModeKey(t.id) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleTracksPickerSection(
    subtitles: List<UhExtractedSubtitleTrack>,
    selectedSubIds: Set<String>,
    subModeKey: String, // SUB_MODE_ALL | SUB_MODE_PREFERRED | SUB_MODE_OFF | "custom"
    preferredTrackId: String?,
    onSelectAll: () -> Unit,
    onSelectPreferred: () -> Unit,
    onSelectOff: () -> Unit,
    onToggleSubId: (String) -> Unit,
) {
    if (subtitles.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val filteredSubs = remember(subtitles, searchQuery) {
        val needle = searchQuery.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) subtitles
        else subtitles.filter {
            it.label.lowercase(Locale.ROOT).contains(needle) ||
                it.langCode.lowercase(Locale.ROOT).contains(needle)
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_VIDEO_SUBTITLE_24),
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = "Subtitles (${selectedSubIds.size}/${subtitles.size})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (selectedSubIds.isNotEmpty()) {
                            Text(
                                text = "Converted to SRT • Embedded in MKV",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.primary,
                            )
                        }
                    }
                }
                Text(
                    text = if (expanded) "Hide list" else "Choose (${subtitles.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallChoiceChip("All (${subtitles.size})", subModeKey == SUB_MODE_ALL) { onSelectAll() }
                if (preferredTrackId != null) {
                    SmallChoiceChip("Preferred", subModeKey == SUB_MODE_PREFERRED) { onSelectPreferred() }
                }
                SmallChoiceChip("Off", subModeKey == SUB_MODE_OFF) { onSelectOff() }
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (subtitles.size > 8) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            placeholder = { Text("Search subtitle languages…") },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(
                                            painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                                            contentDescription = "Clear subtitle filter",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        filteredSubs.forEach { sub ->
                            val label = buildString {
                                append(sub.label.ifBlank { sub.langCode.uppercase(Locale.ROOT) })
                                if (sub.isAutoGenerated && !sub.label.contains("auto", true)) append(" (Auto)")
                            }
                            SmallChoiceChip(label, sub.id in selectedSubIds) { onToggleSubId(sub.id) }
                        }
                    }
                }
            }
        }
    }
}

// --- Section: SharedMaterial3ChipsAndRows ---

@Composable
internal fun SelectableModeTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) scheme.primaryContainer else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(vertical = 9.dp, horizontal = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SmallChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh,
        border = if (selected) null else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.48f)),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.5.dp),
        )
    }
}

@Composable
internal fun MediaChoiceRow(
    title: String,
    subtitle: String,
    sizeLabel: String,
    isEstimated: Boolean = false,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.5f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.82f) else scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isEstimated && sizeLabel != "Unknown size") {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.14f) else scheme.surfaceContainerHighest,
                    ) {
                        Text(
                            text = "est.",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                        )
                    }
                }
                Text(
                    text = sizeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                )
            }
        }
    }
}
