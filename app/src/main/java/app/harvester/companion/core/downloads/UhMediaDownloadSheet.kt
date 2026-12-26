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
 * Adaptive quality-picker sheet for downloading web videos and audio:
 * - Portrait: ModalBottomSheet using full M3 theme tokens.
 * - Landscape: end-anchored side panel keeping the full list scannable.
 * Automatically falls back to the direct HLS/DASH stream downloader if extraction
 * cannot handle a custom or login-gated browser stream.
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
                    .clickable(onClick = onDismiss),
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                    color = scheme.surfaceContainerHigh,
                    contentColor = scheme.onSurface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(380.dp)
                        .safeDrawingPadding()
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
    var selectedFormat by remember { mutableStateOf<UhExtractedFormat?>(null) }
    var fileBaseName by remember(media.title) {
        mutableStateOf(sanitizeBaseName(media.title))
    }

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

    LaunchedEffect(pageUrl) {
        loading = true
        errorMsg = null
        val res = UhMediaExtractorEngine.extractMediaInfo(
            context = context,
            pageUrl = pageUrl,
            fallbackTitle = media.title,
            fallbackArtwork = media.artworkUrl,
            isPrivate = media.isPrivate,
            headers = headers,
        )
        res.onSuccess { info ->
            extracted = info
            if (fileBaseName == "video" && info.title.isNotBlank()) {
                fileBaseName = sanitizeBaseName(info.title)
            }
            selectedFormat = info.videoFormats.firstOrNull() ?: info.audioFormats.firstOrNull()
            if (info.videoFormats.isEmpty() && info.audioFormats.isNotEmpty()) activeTab = 1
        }.onFailure { err ->
            errorMsg = err.message ?: "Could not load download qualities for this page"
        }
        loading = false
    }

    val currentList = remember(extracted, activeTab) {
        val info = extracted ?: return@remember emptyList()
        if (activeTab == 0) info.videoFormats else info.audioFormats
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isLandscape) Modifier.fillMaxHeight() else Modifier)
            .padding(horizontal = 18.dp)
            .padding(top = if (isLandscape) 16.dp else 0.dp, bottom = 16.dp),
    ) {
        // Header with thumbnail, title, uploader & duration
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
                    bmp != null -> Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    thumbUrl.isNotBlank() && !media.isPrivate -> AsyncImage(
                        model = thumbUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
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
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        when {
            loading -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    Text(
                        text = "Finding available video & audio qualities…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            extracted == null -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Couldn't read all qualities directly for this link.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = errorMsg ?: "You can try capturing the detected stream directly instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                onDismiss()
                                UhMediaStreamDownloader.promptDownloadFromMedia(context, media, pageUrl)
                            },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Try direct stream")
                        }
                        TextButton(onClick = onDismiss) { Text("Close") }
                    }
                }
            }

            else -> {
                // Segmented Video | Audio tabs
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MediaTabChip("Video (${extracted?.videoFormats?.size ?: 0})", activeTab == 0, Modifier.weight(1f)) {
                            activeTab = 0
                            selectedFormat = extracted?.videoFormats?.firstOrNull()
                        }
                        MediaTabChip("Audio (${extracted?.audioFormats?.size ?: 0})", activeTab == 1, Modifier.weight(1f)) {
                            activeTab = 1
                            selectedFormat = extracted?.audioFormats?.firstOrNull()
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isLandscape) Modifier.weight(1f) else Modifier.heightIn(min = 100.dp, max = 280.dp)),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(items = currentList, key = { it.id }) { fmt ->
                        FormatOptionRow(
                            format = fmt,
                            selected = selectedFormat?.id == fmt.id,
                            onClick = { selectedFormat = fmt },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                val extSuffix = selectedFormat?.ext ?: "mp4"
                OutlinedTextField(
                    value = fileBaseName,
                    onValueChange = { fileBaseName = it.take(80) },
                    singleLine = true,
                    label = { Text("File name") },
                    suffix = { Text(".$extSuffix") },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        onDismiss()
                        UhMediaStreamDownloader.promptDownloadFromMedia(context, media, pageUrl)
                    }) {
                        Text("Stream fallback")
                    }
                    Button(
                        enabled = selectedFormat != null,
                        shape = RoundedCornerShape(10.dp),
                        onClick = {
                            val chosen = selectedFormat ?: return@Button
                            val finalName = "${sanitizeBaseName(fileBaseName)}.${chosen.ext}"
                            val taskId = UUID.randomUUID().toString()
                            val taskUrl = UhMediaExtractorEngine.registerTask(
                                taskId = taskId,
                                meta = UhExtractorTaskMeta(
                                    pageUrl = pageUrl,
                                    format = chosen,
                                    isPrivate = media.isPrivate,
                                    headers = headers,
                                ),
                            )
                            val targetDir = DownloadLocationResolver.resolveTargetDirectory(context.applicationContext)
                            val state = DownloadState(
                                url = taskUrl,
                                fileName = finalName,
                                contentType = chosen.mime,
                                contentLength = chosen.sizeBytes.takeIf { it > 0L },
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
                        val sizeLbl = selectedFormat?.let { formatBytesLabel(it.sizeBytes, it.isEstimatedSize) }.orEmpty()
                        Text(
                            text = if (sizeLbl.isNotBlank()) "Download ($sizeLbl)" else "Download",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaTabChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) scheme.surfaceContainerHigh else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FormatOptionRow(
    format: UhExtractedFormat,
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
                val badge = buildList {
                    add(format.ext.uppercase(Locale.ROOT))
                    if (format.vcodecBadge.isNotBlank()) add(format.vcodecBadge)
                    if (format.needsMux) add("Merged")
                }.joinToString(" • ")
                Text(
                    text = format.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                )
                Text(
                    text = badge,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                )
            }
            val sizeText = formatBytesLabel(format.sizeBytes, format.isEstimatedSize)
            if (sizeText.isNotBlank()) {
                Text(
                    text = sizeText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun sanitizeBaseName(raw: String): String =
    raw.replace(Regex("""[\\/:*?"<>|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(72)
        .ifBlank { "video" }

private fun formatDurationSec(totalSec: Long): String {
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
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
