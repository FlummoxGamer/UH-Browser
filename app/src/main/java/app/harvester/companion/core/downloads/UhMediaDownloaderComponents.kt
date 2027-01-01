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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import app.harvester.companion.UHApp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
import java.io.File
import java.util.Locale
import java.util.UUID
import mozilla.components.browser.state.action.DownloadAction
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
    embedChapters: Boolean = media.chapters.isNotEmpty() && dlPrefs.embedThumbnailAndMetadata,
    clipStartSec: Long? = null,
    clipEndSec: Long? = null,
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
                mime = when (effectiveExt.lowercase(Locale.ROOT)) {
                    "opus" -> "audio/x-uh-extract-opus"
                    "mp3" -> "audio/mpeg"
                    else -> "audio/x-uh-extract-m4a"
                },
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
            selectedAudioTracks = if (activeTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo,
            chapters = media.chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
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
            chapters = media.chapters,
            embedChapters = embedChapters,
            clipStartSec = clipStartSec,
            clipEndSec = clipEndSec,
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

internal fun dispatchPlaylistBatchDownload(
    context: Context,
    entries: List<UhPlaylistEntry>,
    isPrivate: Boolean,
    headers: Map<String, String>,
    audioOnly: Boolean,
    targetQualityHeight: Int, // 0 = best, 1080, 720, 480, 360
    audioExt: String, // "m4a" | "opus"
    includeSubtitles: Boolean,
    embedChapters: Boolean,
    dlPrefs: UhDownloaderSettingsSnapshot,
): Int {
    val appCtx = context.applicationContext
    val components = (appCtx as? UHApp)?.components ?: return 0
    val targetDir = DownloadLocationResolver.resolveTargetDirectory(appCtx)
    val seenNames = HashSet<String>(entries.size)
    var queued = 0

    entries.forEachIndexed { idx, entry ->
        if (!entry.url.startsWith("http", true)) return@forEachIndexed
        val downloadId = UUID.randomUUID().toString()
        val ext = when {
            audioOnly -> audioExt.lowercase(Locale.ROOT).ifBlank { "m4a" }
            includeSubtitles || dlPrefs.defaultContainer.equals("mkv", true) -> "mkv"
            else -> "mp4"
        }
        val mime = UhMediaSelectionHelpers.mimeForExt(ext)
        val rawBase = sanitizeMediaFileBaseName(entry.title.ifBlank { "video_${idx + 1}" })
        var candidate = "$rawBase.$ext"
        var n = 1
        while (!seenNames.add(candidate.lowercase(Locale.ROOT)) ||
            (!targetDir.startsWith("content://") && File(targetDir, candidate).exists())
        ) {
            candidate = "$rawBase ($n).$ext"
            n++
        }

        val presetFormat = if (audioOnly) {
            UhExtractedFormat(
                id = "pl_audio_$ext",
                label = ext.uppercase(Locale.ROOT),
                formatSelector = if (ext == "opus") "bestaudio[acodec*=opus]/bestaudio/best" else "bestaudio[ext=m4a]/bestaudio/best",
                ext = ext,
                mime = mime,
                isAudioOnly = true,
            )
        } else {
            val hCap = targetQualityHeight.takeIf { it > 0 }
            val selector = if (hCap != null) {
                "bestvideo[height<=?$hCap]/best[height<=?$hCap]/best"
            } else {
                "bestvideo+bestaudio/best"
            }
            UhExtractedFormat(
                id = "pl_vid_${hCap ?: 0}",
                label = if (hCap != null) "${hCap}p" else "Best",
                formatSelector = selector,
                ext = ext,
                mime = mime,
                height = hCap ?: 0,
                isVideoOnly = true,
            )
        }
        val presetAudios = if (audioOnly) {
            listOf(
                UhExtractedAudioTrack(
                    id = "pl_audio_best",
                    label = ext.uppercase(Locale.ROOT),
                    formatSelector = presetFormat.formatSelector,
                    ext = ext,
                    mime = mime,
                    isDefault = true,
                ),
            )
        } else {
            listOf(
                UhExtractedAudioTrack(
                    id = "auto_bestaudio",
                    label = "Original Audio",
                    formatSelector = "bestaudio/best",
                    ext = "m4a",
                    mime = "audio/mp4",
                    isDefault = true,
                ),
            )
        }
        val sentinelSubs = if (!audioOnly && includeSubtitles) {
            listOf(UhExtractedSubtitleTrack(id = "__auto_batch__", langCode = "", label = "Auto", url = ""))
        } else emptyList()

        val taskUrl = UhMediaExtractorEngine.registerTask(
            taskId = downloadId,
            meta = UhExtractorTaskMeta(
                pageUrl = entry.url,
                videoFormat = presetFormat,
                selectedAudioTracks = presetAudios,
                outputExt = ext,
                outputMime = mime,
                isPrivate = isPrivate,
                headers = headers,
                selectedSubtitleTracks = sentinelSubs,
                embedThumbnailAndMetadata = dlPrefs.embedThumbnailAndMetadata,
                thumbnailUrl = entry.thumbnailUrl,
                title = entry.title,
                uploader = entry.uploader,
                concurrentFragments = dlPrefs.concurrentFragments,
                embedChapters = embedChapters,
            ),
            context = appCtx,
            downloadId = downloadId,
        )
        val state = DownloadState(
            id = downloadId,
            url = taskUrl,
            fileName = candidate,
            contentType = mime,
            directoryPath = targetDir,
            referrerUrl = entry.url,
            private = isPrivate,
        )
        components.store.dispatch(DownloadAction.AddDownloadAction(state))
        queued++
    }
    return queued
}

internal fun copyTextToClipboard(context: Context, text: String, toastMessage: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("url", text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

// --- Section: SubtitlePickerAndSharedChips ---

@Composable
internal fun SubtleTestEngineChip(
    selectedMode: UhExtractorEngineMode,
    activeResolvedEngine: String?,
    isLoading: Boolean,
    onSelectMode: (UhExtractorEngineMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val resolvedBadge = activeResolvedEngine?.takeIf { it.isNotBlank() }?.let {
        UhMediaExtractorEngine.engineDisplayBadge(it).removePrefix("Engine • ").trim()
    }
    val chipText = buildString {
        append("Test Engine: ")
        append(selectedMode.label)
        if (!resolvedBadge.isNullOrBlank() && selectedMode == UhExtractorEngineMode.AUTO) {
            append(" (").append(resolvedBadge).append(')')
        }
    }

    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = scheme.surfaceContainerHighest.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("test_engine_chip")
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = !isLoading) { menuExpanded = true },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = chipText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_CHEVRON_DOWN_24),
                    contentDescription = "Choose test engine",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            UhExtractorEngineMode.entries.forEach { mode ->
                val isSelected = selectedMode == mode
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = if (mode == UhExtractorEngineMode.AUTO) "Auto (Default)" else "${mode.label} Engine",
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                            Text(
                                text = when (mode) {
                                    UhExtractorEngineMode.AUTO -> "Runs Alpha + Beta automatically, Stream fallback"
                                    UhExtractorEngineMode.ALPHA -> "Test primary extractor only"
                                    UhExtractorEngineMode.BETA -> "Test fast fallback extractor only"
                                    UhExtractorEngineMode.STREAM -> "Test captured page stream only"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CHECK_24),
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    } else null,
                    onClick = {
                        menuExpanded = false
                        if (selectedMode != mode) onSelectMode(mode)
                    },
                    modifier = Modifier.testTag("engine_mode_${mode.id}"),
                )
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
    isEstimated: Boolean = false,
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
