package app.harvester.companion.core.downloads

import android.content.Context
import android.widget.Toast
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage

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
    var audioOnly by rememberSaveable { mutableStateOf(false) }
    var targetHeight by rememberSaveable { mutableIntStateOf(dlPrefs.defaultQualityHeight.takeIf { it > 0 } ?: 720) }
    var audioExt by rememberSaveable { mutableStateOf(if (dlPrefs.defaultAudioFormat == "opus") "opus" else "m4a") }
    var includeSubs by rememberSaveable { mutableStateOf(dlPrefs.subtitleMode != SUB_MODE_OFF) }
    var embedChapters by rememberSaveable { mutableStateOf(dlPrefs.embedThumbnailAndMetadata) }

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
                    modifier = Modifier.semantics { heading() },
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
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("playlist_batch_download_button"),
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
