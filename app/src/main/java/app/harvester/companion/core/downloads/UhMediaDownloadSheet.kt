package app.harvester.companion.core.downloads

import android.content.res.Configuration
import android.webkit.CookieManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.harvester.companion.browser.TrackBrowserBlockingOverlay
import app.harvester.companion.media.UhMediaSnapshot
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
import java.util.Locale
import java.util.UUID
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: AdaptiveMediaDownloadSheet ---

/**
 * Adaptive quality-picker sheet:
 * - Portrait: Material 3 ModalBottomSheet.
 * - Landscape: floating rounded card anchored near the right edge with margins (all 4 corners clean).
 * Enforces a 12-second extractor timeout and auto-switches to the detected native stream fallback.
 * Multi-language videos default to lossless MKV containing all available audio tracks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UhMediaDownloadSheet(
    media: UhMediaSnapshot,
    pageUrl: String,
    onDismiss: () -> Unit,
) {
    TrackBrowserBlockingOverlay()

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scheme = MaterialTheme.colorScheme

    if (isLandscape) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.scrim.copy(alpha = 0.42f))
                    .clickable(onClick = onDismiss)
                    .safeDrawingPadding()
                    .padding(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = scheme.surfaceContainerHigh,
                    contentColor = scheme.onSurface,
                    tonalElevation = 6.dp,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight(0.94f)
                        .widthIn(min = 320.dp, max = 396.dp)
                        .clickable(enabled = false) {},
                ) {
                    MediaDownloadSheetBody(media, pageUrl, isLandscape = true, onDismiss = onDismiss)
                }
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            MediaDownloadSheetBody(media, pageUrl, isLandscape = false, onDismiss = onDismiss)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaDownloadSheetBody(
    media: UhMediaSnapshot,
    pageUrl: String,
    isLandscape: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme

    var loading by remember(pageUrl) { mutableStateOf(true) }
    var extracted by remember(pageUrl) { mutableStateOf<UhExtractedMedia?>(null) }
    var errorMsg by remember(pageUrl) { mutableStateOf<String?>(null) }
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Video, 1 = Audio
    var selectedVideo by remember { mutableStateOf<UhExtractedFormat?>(null) }
    var selectedAudioOnly by remember { mutableStateOf<UhExtractedAudioTrack?>(null) }
    var audioModeKey by remember { mutableStateOf(AUDIO_MODE_ALL_MKV) }
    var fileBaseName by remember(media.title) { mutableStateOf(sanitizeBaseName(media.title)) }

    val headers = remember(pageUrl, media.streamUrl) {
        buildMap {
            putAll(UhMediaStreamDownloader.capturedHeadersFor(media.streamUrl))
            if (pageUrl.isNotBlank()) putIfAbsent("Referer", pageUrl)
            val cookie = if (!media.isPrivate && pageUrl.isNotBlank()) {
                runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull().orEmpty()
            } else {
                ""
            }
            if (cookie.isNotBlank()) putIfAbsent("Cookie", cookie)
        }
    }

    val hasNativeStreams = media.streamUrl.startsWith("http", true) || media.detectedStreams.isNotEmpty()

    LaunchedEffect(pageUrl) {
        loading = true
        errorMsg = null
        val res = UhMediaExtractorEngine.extractMediaInfo(
            context = context,
            pageUrl = pageUrl,
            fallbackTitle = media.title,
            fallbackArtwork = media.artworkUrl,
            fallbackDurationSec = (media.durationMs / 1000L).coerceAtLeast(0L),
            isPrivate = media.isPrivate,
            headers = headers,
        )
        res.onSuccess { info ->
            extracted = info
            if (fileBaseName == "video" && info.title.isNotBlank()) {
                fileBaseName = sanitizeBaseName(info.title)
            }
            selectedVideo = info.videoFormats.firstOrNull()
            selectedAudioOnly = info.audioTracks.firstOrNull()
            audioModeKey = if (info.audioTracks.size > 1) AUDIO_MODE_ALL_MKV else (info.audioTracks.firstOrNull()?.id ?: AUDIO_MODE_ALL_MKV)
            if (info.videoFormats.isEmpty() && info.audioTracks.isNotEmpty()) activeTab = 1
            loading = false
        }.onFailure { err ->
            loading = false
            if (hasNativeStreams) {
                Toast.makeText(context, "Switched to detected page streams", Toast.LENGTH_SHORT).show()
                onDismiss()
                UhMediaStreamDownloader.promptDownloadFromMedia(context, media, pageUrl)
            } else {
                errorMsg = err.message ?: "Could not load download qualities for this page"
            }
        }
    }

    val allAudioTracks = extracted?.audioTracks.orEmpty()
    val chosenTracksForVideo = remember(allAudioTracks, audioModeKey) {
        if (allAudioTracks.isEmpty()) emptyList()
        else if (audioModeKey == AUDIO_MODE_ALL_MKV) allAudioTracks
        else listOfNotNull(allAudioTracks.firstOrNull { it.id == audioModeKey } ?: allAudioTracks.firstOrNull())
    }
    val useMkvForVideo = chosenTracksForVideo.size > 1
    val effectiveExt = when {
        activeTab == 1 -> selectedAudioOnly?.ext ?: "m4a"
        useMkvForVideo -> "mkv"
        else -> selectedVideo?.ext ?: "mp4"
    }
    val effectiveMime = when {
        activeTab == 1 -> selectedAudioOnly?.mime ?: "audio/mp4"
        useMkvForVideo -> "video/x-matroska"
        else -> selectedVideo?.mime ?: "video/mp4"
    }
    val effectiveSizePair: Pair<Long, Boolean> = remember(activeTab, selectedVideo, selectedAudioOnly, chosenTracksForVideo) {
        if (activeTab == 1) {
            val a = selectedAudioOnly
            (a?.sizeBytes ?: 0L) to (a?.isEstimatedSize ?: false)
        } else {
            val v = selectedVideo
            val vSz = v?.sizeBytes ?: 0L
            val aSz = if (v?.isVideoOnly == true || chosenTracksForVideo.size > 1) chosenTracksForVideo.sumOf { it.sizeBytes } else 0L
            val est = (v?.isEstimatedSize ?: false) || chosenTracksForVideo.any { it.isEstimatedSize } || (v?.isVideoOnly == true && aSz == 0L)
            (vSz + aSz) to est
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isLandscape) Modifier.fillMaxHeight() else Modifier)
            .padding(horizontal = 18.dp)
            .padding(top = if (isLandscape) 16.dp else 0.dp, bottom = 16.dp),
    ) {
        // Header
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 72.dp, height = 46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = media.artworkBitmap?.takeIf { !it.isRecycled }
                val thumbUrl = extracted?.thumbnailUrl?.ifBlank { media.artworkUrl }.orEmpty()
                when {
                    bmp != null -> Image(bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    thumbUrl.isNotBlank() && !media.isPrivate -> AsyncImage(model = thumbUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else -> Icon(painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = extracted?.title?.ifBlank { media.title } ?: media.title.ifBlank { "Download media" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaText = buildList {
                    extracted?.uploader?.takeIf { it.isNotBlank() }?.let { add(it) }
                    val durSec = extracted?.durationSec ?: (media.durationMs / 1000L)
                    if (durSec > 0L) add(formatDurationSec(durSec))
                }.joinToString(" • ")
                if (metaText.isNotBlank()) {
                    Text(metaText, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        when {
            loading -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    Text("Finding video & audio qualities…", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    if (hasNativeStreams) {
                        TextButton(onClick = {
                            onDismiss()
                            UhMediaStreamDownloader.promptDownloadFromMedia(context, media, pageUrl)
                        }) {
                            Text("Use detected streams now")
                        }
                    }
                }
            }

            extracted == null -> {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Could not read qualities for this page.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                    Text(errorMsg ?: "Try again after starting playback.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (hasNativeStreams) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    UhMediaStreamDownloader.promptDownloadFromMedia(context, media, pageUrl)
                                },
                                shape = RoundedCornerShape(10.dp),
                            ) { Text("Try detected streams") }
                        }
                        TextButton(onClick = onDismiss) { Text("Close") }
                    }
                }
            }

            else -> {
                Surface(shape = RoundedCornerShape(12.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        MediaTabChip("Video (${extracted?.videoFormats?.size ?: 0})", activeTab == 0, Modifier.weight(1f)) { activeTab = 0 }
                        MediaTabChip("Audio (${allAudioTracks.size})", activeTab == 1, Modifier.weight(1f)) { activeTab = 1 }
                    }
                }

                Spacer(Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().then(if (isLandscape) Modifier.weight(1f) else Modifier.heightIn(min = 90.dp, max = 240.dp)),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activeTab == 0) {
                        items(items = extracted?.videoFormats.orEmpty(), key = { it.id }) { fmt ->
                            val rowBytes = fmt.sizeBytes + if (fmt.isVideoOnly || chosenTracksForVideo.size > 1) chosenTracksForVideo.sumOf { it.sizeBytes } else 0L
                            val rowEst = fmt.isEstimatedSize || chosenTracksForVideo.any { it.isEstimatedSize }
                            val badge = buildList {
                                add(if (useMkvForVideo) "MKV" else fmt.ext.uppercase(Locale.ROOT))
                                if (fmt.vcodecBadge.isNotBlank()) add(fmt.vcodecBadge)
                                if (chosenTracksForVideo.size > 1) add("${chosenTracksForVideo.size} audio")
                            }.joinToString(" • ")
                            MediaFormatRow(
                                label = fmt.label,
                                subtitle = badge,
                                sizeLabel = formatBytesLabel(rowBytes, rowEst),
                                selected = selectedVideo?.id == fmt.id,
                                onClick = { selectedVideo = fmt },
                            )
                        }
                    } else {
                        items(items = allAudioTracks, key = { it.id }) { track ->
                            MediaFormatRow(
                                label = track.label,
                                subtitle = track.ext.uppercase(Locale.ROOT) + if (track.langCode.isNotBlank()) " • ${track.langCode.uppercase(Locale.ROOT)}" else "",
                                sizeLabel = formatBytesLabel(track.sizeBytes, track.isEstimatedSize),
                                selected = selectedAudioOnly?.id == track.id,
                                onClick = { selectedAudioOnly = track },
                            )
                        }
                    }
                }

                if (activeTab == 0 && allAudioTracks.size > 1) {
                    Spacer(Modifier.height(10.dp))
                    Text("AUDIO TRACKS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AudioChoiceChip("All tracks (MKV)", audioModeKey == AUDIO_MODE_ALL_MKV) { audioModeKey = AUDIO_MODE_ALL_MKV }
                        allAudioTracks.forEach { t ->
                            AudioChoiceChip(t.label.substringBefore(" ("), audioModeKey == t.id) { audioModeKey = t.id }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = fileBaseName,
                    onValueChange = { fileBaseName = it.take(80) },
                    singleLine = true,
                    label = { Text("File name") },
                    suffix = { Text(".$effectiveExt") },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        onDismiss()
                        UhMediaStreamDownloader.promptDownloadFromMedia(context, media, pageUrl)
                    }) { Text("Detected streams") }

                    val canDownload = if (activeTab == 0) selectedVideo != null else selectedAudioOnly != null
                    Button(
                        enabled = canDownload,
                        shape = RoundedCornerShape(10.dp),
                        onClick = {
                            val finalName = "${sanitizeBaseName(fileBaseName)}.$effectiveExt"
                            val taskId = UUID.randomUUID().toString()
                            val chosenVideoFormat = if (activeTab == 1) {
                                val a = selectedAudioOnly ?: return@Button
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
                                    sourceEngine = extracted?.sourceEngine ?: "ytdlp",
                                )
                            } else {
                                selectedVideo ?: return@Button
                            }
                            val tracksToMux = if (activeTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo
                            val taskUrl = UhMediaExtractorEngine.registerTask(
                                taskId = taskId,
                                meta = UhExtractorTaskMeta(
                                    pageUrl = pageUrl,
                                    videoFormat = chosenVideoFormat,
                                    selectedAudioTracks = tracksToMux,
                                    outputExt = effectiveExt,
                                    outputMime = effectiveMime,
                                    isPrivate = media.isPrivate,
                                    headers = headers,
                                ),
                            )
                            val targetDir = DownloadLocationResolver.resolveTargetDirectory(context.applicationContext)
                            val state = DownloadState(
                                url = taskUrl,
                                fileName = finalName,
                                contentType = effectiveMime,
                                contentLength = effectiveSizePair.first.takeIf { it > 0L },
                                directoryPath = targetDir,
                                referrerUrl = pageUrl,
                                private = media.isPrivate,
                            )
                            UhDownloadPromptController.handlePostNameSelection(
                                appCtx = context.applicationContext,
                                state = state,
                                isHttp = true,
                                offerAlreadyExists = true,
                            )
                            Toast.makeText(context, "Queued $finalName", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        },
                    ) {
                        val sizeLbl = formatBytesLabel(effectiveSizePair.first, effectiveSizePair.second)
                        Text(if (sizeLbl.isNotBlank()) "Download ($sizeLbl)" else "Download", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaTabChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) scheme.surfaceContainerHigh else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier.clip(RoundedCornerShape(9.dp)).clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = if (selected) scheme.onSurface else scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AudioChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun MediaFormatRow(label: String, subtitle: String, sizeLabel: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)) else null,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = if (selected) scheme.onPrimaryContainer else scheme.onSurface)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant)
            }
            if (sizeLabel.isNotBlank()) {
                Text(sizeLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
            }
        }
    }
}

private fun sanitizeBaseName(raw: String): String =
    raw.replace(Regex("""[\\/:*?"<>|]+"""), " ").replace(Regex("""\s+"""), " ").trim().take(72).ifBlank { "video" }

private fun formatDurationSec(totalSec: Long): String {
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

private fun formatBytesLabel(bytes: Long, estimated: Boolean): String {
    if (bytes <= 0L) return ""
    val prefix = if (estimated) "~" else ""
    return when {
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%s%.1f GB", prefix, bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%s%.1f MB", prefix, bytes / 1_048_576.0)
        else -> String.format(Locale.US, "%s%d KB", prefix, (bytes / 1024L).coerceAtLeast(1L))
    }
}
