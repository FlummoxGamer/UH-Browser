package app.harvester.companion.core.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage

// --- Section: PersistentRecentScansModal ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecentScansBottomSheet(
    items: List<RecentScanRecord>,
    startInMultiSelect: Boolean,
    onDismiss: () -> Unit,
    onOpenRecord: (RecentScanRecord) -> Unit,
    onRescanRecord: (RecentScanRecord) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var multiSelect by remember(startInMultiSelect) { mutableStateOf(startInMultiSelect) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmClearAll by remember { mutableStateOf(false) }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Clear all recent scans?") },
            text = { Text("This removes your saved recent scan links from UH Downloader.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearAll = false
                        UhMediaProbeCacheAndCheckpoints.clearRecentScans(context)
                        UhMediaDownloaderSessionStore.clearAll()
                        selectedIds = emptySet()
                        multiSelect = false
                        onDismiss()
                    },
                ) { Text("Clear All", color = scheme.error, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") } },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Recent Scans",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "${items.size} saved • Private tabs excluded",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (items.isNotEmpty()) {
                    if (multiSelect) {
                        if (selectedIds.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    UhMediaProbeCacheAndCheckpoints.removeRecentScans(context, selectedIds)
                                    selectedIds = emptySet()
                                    multiSelect = false
                                },
                            ) {
                                Text("Delete (${selectedIds.size})", color = scheme.error, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        TextButton(onClick = { confirmClearAll = true }) {
                            Text("Clear All", color = scheme.error)
                        }
                        TextButton(onClick = {
                            multiSelect = false
                            selectedIds = emptySet()
                        }) { Text("Done") }
                    } else {
                        TextButton(onClick = { multiSelect = true }) { Text("Select") }
                        IconButton(onClick = { confirmClearAll = true }) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                contentDescription = "Clear all recent scans",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No recent scans yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = items, key = { it.id }) { rec ->
                        val checked = rec.id in selectedIds
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (checked) scheme.primaryContainer.copy(alpha = 0.65f) else scheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    if (multiSelect) {
                                        selectedIds = if (checked) selectedIds - rec.id else selectedIds + rec.id
                                    } else {
                                        onOpenRecord(rec)
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (multiSelect) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { on ->
                                            selectedIds = if (on) selectedIds + rec.id else selectedIds - rec.id
                                        },
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(width = 56.dp, height = 40.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(scheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (rec.thumbnailUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = rec.thumbnailUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Icon(
                                            painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                                            contentDescription = null,
                                            tint = scheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rec.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(5.dp),
                                            color = scheme.secondaryContainer,
                                        ) {
                                            Text(
                                                text = rec.mediaTypeBadge,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = scheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                        Text(
                                            text = rec.subtitle.ifBlank { rec.inputUrl },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (!multiSelect) {
                                    IconButton(
                                        onClick = { copyTextToClipboard(context, rec.inputUrl, "Link copied") },
                                    ) {
                                        Icon(
                                            painter = uhIconPainter(UhIconId.UH_IC_COPY_24),
                                            contentDescription = "Copy original link",
                                            tint = scheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRescanRecord(rec) },
                                    ) {
                                        Icon(
                                            painter = uhIconPainter(UhIconId.UH_IC_RETRY_24),
                                            contentDescription = "Re-scan fresh links",
                                            tint = scheme.primary,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
