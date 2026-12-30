package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

// --- Section: SubtitleTabAndTrackList ---

@Composable
internal fun SubtitleTabButton(
    label: String,
    selected: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) scheme.surfaceContainerHigh else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(
                horizontal = if (compact) 10.dp else 6.dp,
                vertical = if (compact) 6.dp else 8.dp,
            ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontSize = if (compact) 12.sp else 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SubtitleTracksTab(
    tracks: List<UhMediaTrack>,
    activeTrack: UhMediaTrack?,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelectTrack: (Int) -> Unit,
    isLandscape: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val filteredTracks = remember(tracks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) tracks
        else tracks.filter { it.label.lowercase().contains(q) || it.language.lowercase().contains(q) }
    }

    @Composable
    fun SearchInputField(bottomPadDp: Int) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            placeholder = {
                Text(
                    text = "Search ${tracks.size} languages…",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_SEARCH_24),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = bottomPadDp.dp),
        )
    }

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SubtitleTrackRow(
                    title = "Off",
                    subtitle = "Hide captions",
                    selected = tracks.isNotEmpty() && activeTrack == null,
                    onClick = { onSelectTrack(-1) },
                )
                if (tracks.isEmpty()) {
                    SubtitleTrackRow(
                        title = "Toggle player captions (CC)",
                        subtitle = "This site manages caption languages inside its player",
                        selected = false,
                        onClick = { onSelectTrack(0) },
                    )
                } else {
                    if (tracks.size > 5) {
                        SearchInputField(bottomPadDp = 0)
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = scheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val activeName = activeTrack?.label?.ifBlank { activeTrack.language.uppercase() } ?: "Off"
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "${tracks.size} subtitle tracks",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Selected: $activeName",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(scheme.outlineVariant.copy(alpha = 0.38f)),
            )

            if (tracks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "In-page player captions",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                            )
                            Text(
                                text = "Use Toggle CC on the left or open Sync and Style tabs to shift timing and customize caption appearance.",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(
                        items = filteredTracks,
                        key = { "sub_${it.index}_${it.language}_${it.label}" },
                    ) { track ->
                        TrackListItem(track = track, onSelectTrack = onSelectTrack)
                    }
                    if (filteredTracks.isEmpty()) {
                        item(key = "track_empty_search") {
                            Text(
                                text = "No tracks match \"$query\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                            )
                        }
                    }
                }
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (tracks.size > 8) {
                SearchInputField(bottomPadDp = 8)
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 104.dp, max = 328.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                item(key = "track_off") {
                    SubtitleTrackRow(
                        title = "Off",
                        subtitle = "Hide captions",
                        selected = tracks.isNotEmpty() && activeTrack == null,
                        onClick = { onSelectTrack(-1) },
                    )
                }
                if (tracks.isEmpty()) {
                    item(key = "track_toggle_cc") {
                        SubtitleTrackRow(
                            title = "Toggle player captions (CC)",
                            subtitle = "This site manages caption languages inside its player",
                            selected = false,
                            onClick = { onSelectTrack(0) },
                        )
                    }
                } else {
                    items(
                        items = filteredTracks,
                        key = { "sub_${it.index}_${it.language}_${it.label}" },
                    ) { track ->
                        TrackListItem(track = track, onSelectTrack = onSelectTrack)
                    }
                    if (filteredTracks.isEmpty()) {
                        item(key = "track_empty_search") {
                            Text(
                                text = "No tracks match \"$query\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackListItem(
    track: UhMediaTrack,
    onSelectTrack: (Int) -> Unit,
) {
    val label = track.label.ifBlank { track.language.uppercase().ifBlank { "Track ${track.index + 1}" } }
    val meta = buildList {
        if (track.language.isNotBlank() && !label.equals(track.language, ignoreCase = true)) {
            add(track.language.uppercase())
        }
        if (track.kind.equals("captions", ignoreCase = true)) add("CC")
    }.joinToString(" • ")
    SubtitleTrackRow(
        title = label,
        subtitle = meta.ifBlank { null },
        selected = track.active,
        onClick = { onSelectTrack(track.index) },
    )
}

@Composable
private fun SubtitleTrackRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_CHECK_24),
                    contentDescription = "Active",
                    tint = scheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
