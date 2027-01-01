package app.harvester.companion.core.downloads

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
import java.util.Locale

// --- Section: ActiveScanCardView ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActiveProbedCardView(
    card: ProbedLinkCard,
    activeCategory: LinkAssetCategory,
    onSelectCategory: (LinkAssetCategory) -> Unit,
    headersForPage: Map<String, String>,
    onRescan: () -> Unit,
    onDismissCard: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val dlPrefs = remember { UhDownloaderPrefs.load(context) }
    val media = card.extractedMedia
    val hasPlayableMedia = media != null && (media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty())
    val hasPlaylist = media != null && media.isPlaylist && media.playlistEntries.isNotEmpty()

    val config = if (hasPlayableMedia && media != null) {
        rememberUhMediaConfiguratorState(
            media = media,
            dlPrefs = dlPrefs,
            key = "${card.id}|${media.sourceEngine}",
            fallbackTitle = card.title,
        )
    } else null

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(width = 76.dp, height = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    if (card.thumbnailUrl.isNotBlank() && !card.isPrivate) {
                        AsyncImage(
                            model = card.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = card.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Surface(shape = RoundedCornerShape(6.dp), color = scheme.secondaryContainer) {
                            Text(
                                text = card.sourceBadge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        val chosenH = config?.selectedVideo?.height ?: 0
                        if (dlPrefs.defaultQualityHeight > 0 && chosenH in 1 until dlPrefs.defaultQualityHeight) {
                            Surface(shape = RoundedCornerShape(6.dp), color = scheme.tertiaryContainer) {
                                Text(
                                    text = "Closest lower (${chosenH}p)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = onRescan) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_RETRY_24),
                        contentDescription = "Refresh scan",
                        tint = scheme.primary,
                        modifier = Modifier.size(19.dp),
                    )
                }
                IconButton(onClick = onDismissCard) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                        contentDescription = "Dismiss card",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (!card.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.errorContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = card.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = onRescan, shape = RoundedCornerShape(8.dp)) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_RETRY_24),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("Retry", fontSize = 12.sp)
                        }
                    }
                }
            }

            if (hasPlaylist && media != null) {
                UhPlaylistBatchSection(
                    media = media,
                    isPrivate = card.isPrivate,
                    headers = headersForPage,
                    dlPrefs = dlPrefs,
                    context = context,
                )
            } else if (config != null) {
                UhMediaUnifiedOptionsPanel(config)

                val sizePair = config.effectiveSizePair
                val sizeText = UhMediaSelectionHelpers.formatRealSizeLabel(sizePair.first, sizePair.second)
                Button(
                    enabled = config.canDownload,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("downloader_screen_download_button"),
                    onClick = {
                        val finalName = config.dispatchDownload(
                            context = context,
                            pageUrl = card.resolvedUrl,
                            isPrivate = card.isPrivate,
                            headers = headersForPage,
                        )
                        Toast.makeText(context, "Queued $finalName", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text(
                        text = "Download ${config.effectiveExt.uppercase(Locale.ROOT)} • $sizeText",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            if (card.directAssets.isNotEmpty()) {
                DirectAssetsSection(
                    card = card,
                    hasPrimaryMedia = hasPlayableMedia || hasPlaylist,
                    activeCategory = activeCategory,
                    onSelectCategory = onSelectCategory,
                    headersForPage = headersForPage,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DirectAssetsSection(
    card: ProbedLinkCard,
    hasPrimaryMedia: Boolean,
    activeCategory: LinkAssetCategory,
    onSelectCategory: (LinkAssetCategory) -> Unit,
    headersForPage: Map<String, String>,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    if (hasPrimaryMedia) {
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
        val thumb = card.directAssets.first()
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = scheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!card.isPrivate) {
                    AsyncImage(
                        model = thumb.url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(width = 56.dp, height = 38.dp).clip(RoundedCornerShape(8.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(width = 56.dp, height = 38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(scheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_FILE_IMAGE_24),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Video Thumbnail", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "${thumb.ext.uppercase(Locale.ROOT)} • ${UhMediaSelectionHelpers.formatRealSizeLabel(thumb.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = {
                    dispatchDiscoveredAssetDownload(context, thumb, isPrivate = card.isPrivate, headers = headersForPage)
                    Toast.makeText(context, "Queued ${thumb.fileName}", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                        contentDescription = "Download Video Thumbnail",
                        tint = scheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        return
    }

    val nonEmptyCats = remember(card.directAssets) {
        listOf(LinkAssetCategory.ALL) + LinkAssetCategory.entries.filter { c ->
            c != LinkAssetCategory.ALL && card.directAssets.any { it.category == c }
        }
    }
    if (nonEmptyCats.size > 2) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            nonEmptyCats.forEach { cat ->
                SmallChoiceChip(cat.label, activeCategory == cat) { onSelectCategory(cat) }
            }
        }
    }
    val visible = remember(card.directAssets, activeCategory) {
        if (activeCategory == LinkAssetCategory.ALL) card.directAssets
        else card.directAssets.filter { it.category == activeCategory }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (visible.size == 1) "DIRECT FILE" else "DISCOVERED FILES (${visible.size})",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurfaceVariant,
        )
        if (visible.size > 1) {
            TextButton(onClick = {
                visible.take(10).forEach {
                    dispatchDiscoveredAssetDownload(context, it, isPrivate = card.isPrivate, headers = headersForPage)
                }
                Toast.makeText(context, "Queued ${visible.take(10).size} files", Toast.LENGTH_SHORT).show()
            }) { Text("Download all", fontSize = 12.sp) }
        }
    }
    visible.take(15).forEach { asset ->
        val iconId = when (asset.category) {
            LinkAssetCategory.VIDEO -> UhIconId.UH_IC_FILE_VIDEO_24
            LinkAssetCategory.AUDIO -> UhIconId.UH_IC_FILE_AUDIO_24
            LinkAssetCategory.IMAGE -> UhIconId.UH_IC_FILE_IMAGE_24
            else -> UhIconId.UH_IC_FILE_DOCUMENT_24
        }
        Surface(shape = RoundedCornerShape(12.dp), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(uhIconPainter(iconId), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(asset.fileName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val meta = "${asset.ext.uppercase(Locale.ROOT)} • ${UhMediaSelectionHelpers.formatRealSizeLabel(asset.sizeBytes)}"
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                IconButton(onClick = {
                    dispatchDiscoveredAssetDownload(context, asset, isPrivate = card.isPrivate, headers = headersForPage)
                    Toast.makeText(context, "Queued ${asset.fileName}", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24), contentDescription = "Download", tint = scheme.primary, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

// --- Section: EmptyStateAndClipboardHelper ---

@Composable
internal fun EmptyDownloaderPlaceholder(
    recentCount: Int,
    onOpenRecent: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(32.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Paste or scan any link",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "UH Downloader grabs videos, playlists, audio, subtitles, thumbnails, and direct files.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (recentCount > 0) {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onOpenRecent,
            ) {
                Icon(
                    painter = uhIconPainter(UhIconId.IC_HISTORY),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Recent Scans ($recentCount)")
            }
        }
    }
}

internal fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()?.trim()
}
