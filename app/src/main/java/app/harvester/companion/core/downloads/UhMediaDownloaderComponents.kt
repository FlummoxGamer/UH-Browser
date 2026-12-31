package app.harvester.companion.core.downloads

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
import java.util.Locale
import java.util.UUID
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: SharedMediaDispatchHelpers ---

internal fun sanitizeMediaFileBaseName(raw: String): String =
    raw.replace(Regex("""[\\/:*?"<>|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(72)
        .ifBlank { "media" }

internal fun dispatchExtractedMediaDownload(
    context: Context,
    pageUrl: String,
    media: UhExtractedMedia,
    isPrivate: Boolean,
    headers: Map<String, String>,
    activeTab: Int,
    selectedVideo: UhExtractedFormat?,
    selectedAudioOnly: UhExtractedAudioTrack?,
    chosenTracksForVideo: List<UhExtractedAudioTrack>,
    chosenSubtitlesForVideo: List<UhExtractedSubtitleTrack>,
    useMkvForVideo: Boolean,
    effectiveExt: String,
    effectiveMime: String,
    effectiveSizeBytes: Long,
    fileBaseName: String,
    dlPrefs: UhDownloaderSettingsSnapshot,
): String {
    val appCtx = context.applicationContext
    val finalName = "${sanitizeMediaFileBaseName(fileBaseName)}.$effectiveExt"
    val targetDir = DownloadLocationResolver.resolveTargetDirectory(appCtx)
    val downloadId = UUID.randomUUID().toString()

    val useNativeAudio = activeTab == 1 && (selectedAudioOnly?.sourceEngine == "native" || selectedAudioOnly?.nativeVariant != null)
    val useNativeVideo = activeTab == 0 && (selectedVideo?.sourceEngine == "native" || selectedVideo?.nativeVariant != null)

    if (useNativeAudio || useNativeVideo) {
        val baseVariant = if (activeTab == 1) {
            val a = selectedAudioOnly ?: return finalName
            (a.nativeVariant ?: UhStreamQualityVariant(
                id = a.id,
                label = a.label,
                url = a.directUrl,
                kind = "audio_extract",
                mime = effectiveMime,
                referer = pageUrl,
                headers = a.httpHeaders,
                formatBadge = effectiveExt.uppercase(Locale.ROOT),
            )).copy(
                kind = "audio_extract",
                mime = if (effectiveExt.equals("opus", true)) "audio/x-uh-extract-opus" else "audio/x-uh-extract-m4a",
                formatBadge = effectiveExt.uppercase(Locale.ROOT),
            )
        } else {
            val nv = selectedVideo?.nativeVariant ?: return finalName
            val targetMime = when {
                useMkvForVideo && (nv.kind == "hls" || nv.kind == "dash") -> "video/x-matroska"
                nv.kind == "hls" -> "application/vnd.apple.mpegurl"
                nv.kind == "dash" -> "application/dash+xml"
                else -> effectiveMime
            }
            if (!useMkvForVideo && chosenTracksForVideo.size == 1) {
                val single = chosenTracksForVideo.first()
                nv.copy(
                    pairedAudioUrl = single.directUrl.ifBlank { nv.pairedAudioUrl },
                    dashAudioRepId = single.nativeVariant?.dashAudioRepId.orEmpty().ifBlank { nv.dashAudioRepId },
                    allAudioUrls = emptyList(),
                    allAudioDashRepIds = emptyList(),
                    mime = targetMime,
                )
            } else {
                nv.copy(mime = targetMime)
            }
        }

        UhMediaStreamDownloader.registerSelectedVariantWithExtras(
            variant = baseVariant,
            selectedSubtitleTracks = if (activeTab == 0) chosenSubtitlesForVideo else emptyList(),
            thumbnailUrl = media.thumbnailUrl,
            title = media.title,
            uploader = media.uploader,
            embedThumbnailAndMetadata = dlPrefs.embedThumbnailAndMetadata,
        )
        UhMediaProbeCacheAndCheckpoints.recordSourceUrlMapping(
            taskOrExtractUrl = baseVariant.url,
            realPageUrl = pageUrl,
            context = appCtx,
            isPrivate = isPrivate,
        )
        val state = DownloadState(
            id = downloadId,
            url = baseVariant.url,
            fileName = finalName,
            contentType = baseVariant.mime.ifBlank { effectiveMime },
            contentLength = effectiveSizeBytes.takeIf { it > 0L },
            directoryPath = targetDir,
            referrerUrl = baseVariant.referer.ifBlank { pageUrl },
            private = isPrivate,
        )
        UhDownloadPromptController.handlePostNameSelection(
            appCtx = appCtx,
            state = state,
            isHttp = true,
            offerAlreadyExists = true,
        )
        return finalName
    }

    val chosenVideoFormat = if (activeTab == 1) {
        val a = selectedAudioOnly ?: return finalName
        UhExtractedFormat(
            id = a.id,
            label = a.label,
            formatSelector = a.formatSelector,
            directUrl = a.directUrl,
            ext = a.ext,
            mime = a.mime,
            sizeBytes = a.sizeBytes,
            isEstimatedSize = a.isEstimatedSize,
            isAudioOnly = true,
            sourceEngine = a.sourceEngine,
            httpHeaders = a.httpHeaders,
        )
    } else {
        selectedVideo ?: return finalName
    }
    val tracksToMux = if (activeTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo
    val subsToMux = if (activeTab == 1) emptyList() else chosenSubtitlesForVideo
    val taskUrl = UhMediaExtractorEngine.registerTask(
        taskId = downloadId,
        meta = UhExtractorTaskMeta(
            pageUrl = pageUrl,
            videoFormat = chosenVideoFormat,
            selectedAudioTracks = tracksToMux,
            outputExt = effectiveExt,
            outputMime = effectiveMime,
            isPrivate = isPrivate,
            headers = headers,
            selectedSubtitleTracks = subsToMux,
            embedThumbnailAndMetadata = dlPrefs.embedThumbnailAndMetadata,
            thumbnailUrl = media.thumbnailUrl,
            title = media.title,
            uploader = media.uploader,
            concurrentFragments = dlPrefs.concurrentFragments,
        ),
        context = appCtx,
        downloadId = downloadId,
    )
    val state = DownloadState(
        id = downloadId,
        url = taskUrl,
        fileName = finalName,
        contentType = effectiveMime,
        contentLength = effectiveSizeBytes.takeIf { it > 0L },
        directoryPath = targetDir,
        referrerUrl = pageUrl,
        private = isPrivate,
    )
    UhDownloadPromptController.handlePostNameSelection(
        appCtx = appCtx,
        state = state,
        isHttp = true,
        offerAlreadyExists = true,
    )
    return finalName
}

internal fun copyTextToClipboard(context: Context, text: String, toastMessage: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("url", text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

// --- Section: SubtitlePickerAndSharedChips ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EngineSwitcherRow(
    selectedMode: UhExtractorEngineMode,
    activeResolvedEngine: String?,
    isLoading: Boolean,
    onSelectMode: (UhExtractorEngineMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "ENGINE",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
            )
            val resolvedBadge = activeResolvedEngine?.takeIf { it.isNotBlank() }?.let {
                UhMediaExtractorEngine.engineDisplayBadge(it)
            }
            if (!resolvedBadge.isNullOrBlank()) {
                Text(
                    text = "Active: $resolvedBadge",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            UhExtractorEngineMode.entries.forEach { mode ->
                val isSelected = selectedMode == mode
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) scheme.primaryContainer else scheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) scheme.primary.copy(alpha = 0.65f) else scheme.outlineVariant.copy(alpha = 0.45f),
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("engine_mode_${mode.id}")
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isLoading) {
                            if (selectedMode != mode) onSelectMode(mode)
                        },
                ) {
                    Text(
                        text = mode.label,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.5.dp),
                    )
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
    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "SUBTITLES (${selectedSubIds.size}/${subtitles.size})",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
            )
            Text(
                text = if (expanded) "Hide languages" else "Choose languages",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.primary,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallChoiceChip("All (${subtitles.size})", subModeKey == SUB_MODE_ALL) { onSelectAll() }
            if (preferredTrackId != null) {
                SmallChoiceChip("Preferred", subModeKey == SUB_MODE_PREFERRED) { onSelectPreferred() }
            }
            SmallChoiceChip("Off", subModeKey == SUB_MODE_OFF) { onSelectOff() }
        }
        if (expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                subtitles.take(24).forEach { sub ->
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

@Composable
internal fun SelectableModeTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) scheme.surfaceContainerHigh else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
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
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant.copy(alpha = 0.45f)),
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
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.5.dp),
        )
    }
}

@Composable
internal fun MediaChoiceRow(
    title: String,
    subtitle: String,
    sizeLabel: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)) else null,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 9.dp),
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
                        color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = sizeLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
            )
        }
    }
}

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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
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
