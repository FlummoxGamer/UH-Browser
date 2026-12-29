package app.harvester.companion.core.downloads

import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.settings.components.UhWindowHeader
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
import java.util.Locale
import java.util.UUID
import mozilla.components.browser.state.state.content.DownloadState

// --- Section: MediaDownloaderRouteScreen ---

/**
 * Dedicated universal Media & Link Downloader screen:
 * Paste or share any link (video, audio, images, documents, or direct files), inspect
 * streams/formats with container chips and real track names, and queue downloads directly.
 * Scanned link cards remain available until cleared or the app restarts.
 */
@Composable
fun UhMediaDownloaderScreen(
    initialUrl: String? = null,
    currentTabUrl: String = "",
    isCurrentTabPrivate: Boolean = false,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val cards by UhMediaDownloaderSessionStore.cards.collectAsState()
    val isScanning by UhMediaDownloaderSessionStore.isScanning.collectAsState()
    val scanningUrl by UhMediaDownloaderSessionStore.scanningUrl.collectAsState()

    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl.orEmpty()) }
    var activeCategory by remember { mutableStateOf(LinkAssetCategory.ALL) }

    BackHandler(onBack = onBackClick)

    fun triggerScan(targetRaw: String, forceRefresh: Boolean = false) {
        val normalized = UhMediaDownloaderSessionStore.normalizeInputUrl(targetRaw)
        if (normalized == null) {
            Toast.makeText(context, "Enter or paste a valid http(s) link", Toast.LENGTH_SHORT).show()
            return
        }
        urlInput = normalized
        val headers = if (!isCurrentTabPrivate && normalized.isNotBlank()) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(normalized) }.getOrNull().orEmpty()
            if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()
        } else {
            emptyMap()
        }
        UhMediaDownloaderSessionStore.scanUrl(
            context = context,
            rawInput = normalized,
            isPrivate = isCurrentTabPrivate,
            headers = headers,
            forceRefresh = forceRefresh,
        )
    }

    LaunchedEffect(initialUrl) {
        val trimmed = initialUrl?.trim().orEmpty()
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            triggerScan(trimmed, forceRefresh = false)
        }
    }

    val filteredCards = remember(cards, activeCategory) {
        if (activeCategory == LinkAssetCategory.ALL) {
            cards
        } else {
            cards.filter { card ->
                val hasExtracted = when (activeCategory) {
                    LinkAssetCategory.VIDEO -> !card.extractedMedia?.videoFormats.isNullOrEmpty()
                    LinkAssetCategory.AUDIO -> !card.extractedMedia?.audioTracks.isNullOrEmpty()
                    else -> false
                }
                hasExtracted || card.directAssets.any { it.category == activeCategory }
            }
        }
    }

    UHTheme {
        val scheme = MaterialTheme.colorScheme
        Scaffold(
            containerColor = scheme.background,
            topBar = {
                UhWindowHeader(
                    title = "Media Downloader",
                    subtitle = "Download videos, audio, images, documents, or direct files from any link",
                    onBack = onBackClick,
                    actions = {
                        if (cards.isNotEmpty()) {
                            IconButton(onClick = { UhMediaDownloaderSessionStore.clearAll() }) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                    contentDescription = "Clear Results",
                                    tint = scheme.onSurface,
                                )
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .navigationBarsPadding(),
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = scheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            placeholder = { Text("Paste link (YouTube, video, image, PDF, APK…)") },
                            trailingIcon = {
                                if (urlInput.isNotBlank()) {
                                    IconButton(onClick = { urlInput = "" }) {
                                        Icon(
                                            painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                                            contentDescription = "Clear link",
                                            tint = scheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    val pasted = readClipboardText(context)
                                    if (pasted.isNullOrBlank()) {
                                        Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                    } else {
                                        urlInput = pasted
                                        triggerScan(pasted)
                                    }
                                },
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_COPY_24),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Paste & Scan", fontSize = 13.sp)
                            }

                            Button(
                                enabled = urlInput.isNotBlank() && !isScanning,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f),
                                onClick = { triggerScan(urlInput) },
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = scheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Scanning…", fontWeight = FontWeight.SemiBold)
                                } else {
                                    Text("Scan Link", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        val hasHttpCurrentTab = currentTabUrl.startsWith("http://", true) ||
                            currentTabUrl.startsWith("https://", true)
                        if (hasHttpCurrentTab && urlInput.isBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = scheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { triggerScan(currentTabUrl) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        painter = uhIconPainter(UhIconId.UH_IC_LINK_24),
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Scan current tab: $currentTabUrl",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                if (isScanning) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
                        if (scanningUrl.isNotBlank()) {
                            Text(
                                text = "Analyzing $scanningUrl…",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (cards.isNotEmpty()) {
                    CategoryFilterRow(
                        selected = activeCategory,
                        onSelected = { activeCategory = it },
                    )
                }

                if (filteredCards.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(scheme.surface),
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
                            text = if (cards.isEmpty()) "Paste any link to get started" else "No matching items in this category",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Supports video sites, direct files, audio, images, documents, or links shared to UH from other apps.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(items = filteredCards, key = { it.id }) { card ->
                            ProbedLinkCardView(
                                card = card,
                                activeCategory = activeCategory,
                                onRescan = { triggerScan(card.inputUrl, forceRefresh = true) },
                                onRemove = { UhMediaDownloaderSessionStore.removeCard(card.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// --- Section: LinkProberCardUi ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryFilterRow(
    selected: LinkAssetCategory,
    onSelected: (LinkAssetCategory) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LinkAssetCategory.entries.forEach { cat ->
            val isSel = cat == selected
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isSel) scheme.primaryContainer else scheme.surfaceContainer,
                border = BorderStroke(1.dp, if (isSel) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { onSelected(cat) },
            ) {
                Text(
                    text = cat.label,
                    fontSize = 12.sp,
                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSel) scheme.onPrimaryContainer else scheme.onSurface,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProbedLinkCardView(
    card: ProbedLinkCard,
    activeCategory: LinkAssetCategory,
    onRescan: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val media = card.extractedMedia

    var activeMediaTab by remember(card.id) { mutableIntStateOf(if (media?.videoFormats.isNullOrEmpty() && !media?.audioTracks.isNullOrEmpty()) 1 else 0) }
    var containerFilter by remember(card.id) { mutableStateOf("all") }
    var selectedVideo by remember(card.id, media) { mutableStateOf(media?.videoFormats?.firstOrNull()) }
    var selectedAudio by remember(card.id, media) { mutableStateOf(media?.audioTracks?.firstOrNull()) }
    var audioModeKey by remember(card.id, media) {
        val tracks = media?.audioTracks.orEmpty()
        mutableStateOf(if (tracks.size > 1) AUDIO_MODE_ALL_MKV else (tracks.firstOrNull()?.id ?: AUDIO_MODE_ALL_MKV))
    }
    var baseName by remember(card.id, card.title) {
        mutableStateOf(card.title.substringBeforeLast('.', card.title).ifBlank { "media" }.take(72))
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(width = 64.dp, height = 42.dp)
                        .clip(RoundedCornerShape(10.dp))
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
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = card.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Surface(shape = RoundedCornerShape(6.dp), color = scheme.secondaryContainer) {
                        Text(
                            text = card.sourceBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                IconButton(onClick = onRescan) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_RETRY_24),
                        contentDescription = "Rescan link",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                        contentDescription = "Remove card",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (!card.errorMessage.isNullOrBlank()) {
                Text(
                    text = card.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error,
                )
            }

            if (media != null && (media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty()) &&
                (activeCategory == LinkAssetCategory.ALL || activeCategory == LinkAssetCategory.VIDEO || activeCategory == LinkAssetCategory.AUDIO)
            ) {
                val showVideoSection = activeCategory != LinkAssetCategory.AUDIO && media.videoFormats.isNotEmpty()
                val showAudioSection = activeCategory != LinkAssetCategory.VIDEO && media.audioTracks.isNotEmpty()
                val effectiveTab = when {
                    activeCategory == LinkAssetCategory.VIDEO -> 0
                    activeCategory == LinkAssetCategory.AUDIO -> 1
                    !showVideoSection && showAudioSection -> 1
                    else -> activeMediaTab
                }

                if (showVideoSection && showAudioSection) {
                    Surface(shape = RoundedCornerShape(10.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            SelectableModeTab("Video (${media.videoFormats.size})", effectiveTab == 0, Modifier.weight(1f)) { activeMediaTab = 0 }
                            SelectableModeTab("Audio (${media.audioTracks.size})", effectiveTab == 1, Modifier.weight(1f)) { activeMediaTab = 1 }
                        }
                    }
                }

                val filteredVideos = remember(media.videoFormats, containerFilter) {
                    val raw = when (containerFilter) {
                        "mp4" -> media.videoFormats.filter { it.ext.equals("mp4", true) }
                        "mkv" -> media.videoFormats.filter { it.ext.equals("mkv", true) || it.ext.equals("mp4", true) }
                        "webm" -> media.videoFormats.filter { it.ext.equals("webm", true) }
                        else -> media.videoFormats
                    }
                    raw.distinctBy { fmt ->
                        val resKey = if (fmt.height > 0) "${fmt.height}p" else fmt.label
                        val extKey = if (containerFilter == "mkv") "mkv" else fmt.ext.lowercase(Locale.ROOT)
                        "$resKey|$extKey"
                    }
                }

                val chosenTracks = remember(media.audioTracks, audioModeKey) {
                    if (media.audioTracks.isEmpty()) emptyList()
                    else if (audioModeKey == AUDIO_MODE_ALL_MKV) media.audioTracks
                    else listOfNotNull(media.audioTracks.firstOrNull { it.id == audioModeKey } ?: media.audioTracks.firstOrNull())
                }
                val useMkv = chosenTracks.size > 1 || containerFilter == "mkv" || selectedVideo?.ext.equals("mkv", true)
                val effectiveExt = if (effectiveTab == 1) (selectedAudio?.ext ?: "m4a") else if (useMkv) "mkv" else (selectedVideo?.ext ?: "mp4")
                val effectiveMime = if (effectiveTab == 1) (selectedAudio?.mime ?: "audio/mp4") else if (useMkv) "video/x-matroska" else (selectedVideo?.mime ?: "video/mp4")

                if (effectiveTab == 0) {
                    val containers = remember(media.videoFormats, media.audioTracks) {
                        buildList {
                            add("all")
                            if (media.videoFormats.any { it.ext.equals("mp4", true) }) add("mp4")
                            if (media.videoFormats.any { it.ext.equals("mkv", true) } || media.audioTracks.size > 1) add("mkv")
                            if (media.videoFormats.any { it.ext.equals("webm", true) }) add("webm")
                        }
                    }
                    if (containers.size > 2) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            containers.forEach { key ->
                                val lbl = when (key) {
                                    "all" -> "All"
                                    "webm" -> "WebM"
                                    else -> key.uppercase(Locale.ROOT)
                                }
                                SmallFilterChip(lbl, containerFilter == key) {
                                    containerFilter = key
                                    media.videoFormats.firstOrNull {
                                        when (key) {
                                            "mp4" -> it.ext.equals("mp4", true)
                                            "mkv" -> it.ext.equals("mkv", true) || it.ext.equals("mp4", true)
                                            "webm" -> it.ext.equals("webm", true)
                                            else -> true
                                        }
                                    }?.let { selectedVideo = it }
                                }
                            }
                        }
                    }

                    filteredVideos.take(6).forEach { fmt ->
                        val rowSize = fmt.sizeBytes + if (fmt.isVideoOnly || chosenTracks.size > 1) chosenTracks.sumOf { it.sizeBytes } else 0L
                        val rowExt = if (containerFilter == "mkv" || chosenTracks.size > 1) "MKV" else fmt.ext.uppercase(Locale.ROOT)
                        ProbedRowItem(
                            title = fmt.label,
                            subtitle = listOfNotNull(rowExt, fmt.vcodecBadge.takeIf { it.isNotBlank() && !it.equals(fmt.ext, true) }).joinToString(" • "),
                            sizeLabel = formatCardBytes(rowSize, fmt.isEstimatedSize),
                            selected = selectedVideo?.id == fmt.id,
                            onClick = { selectedVideo = fmt },
                        )
                    }

                    if (media.audioTracks.size > 1) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallFilterChip("All tracks (MKV)", audioModeKey == AUDIO_MODE_ALL_MKV) { audioModeKey = AUDIO_MODE_ALL_MKV }
                            media.audioTracks.forEach { track ->
                                SmallFilterChip(track.label.substringBefore(" (").substringBefore(" •"), audioModeKey == track.id) {
                                    audioModeKey = track.id
                                }
                            }
                        }
                    }
                } else {
                    media.audioTracks.take(8).forEach { track ->
                        ProbedRowItem(
                            title = track.label,
                            subtitle = track.ext.uppercase(Locale.ROOT) + if (track.langCode.isNotBlank()) " • ${track.langCode.uppercase(Locale.ROOT)}" else "",
                            sizeLabel = formatCardBytes(track.sizeBytes, track.isEstimatedSize),
                            selected = selectedAudio?.id == track.id,
                            onClick = { selectedAudio = track },
                        )
                    }
                }

                OutlinedTextField(
                    value = baseName,
                    onValueChange = { baseName = it.take(72) },
                    singleLine = true,
                    label = { Text("File name") },
                    suffix = { Text(".$effectiveExt") },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    enabled = if (effectiveTab == 0) selectedVideo != null else selectedAudio != null,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val downloadId = UUID.randomUUID().toString()
                        val safeStem = baseName.replace(Regex("""[\\/:*?"<>|]+"""), " ").trim().ifBlank { "media" }
                        val finalName = "$safeStem.$effectiveExt"
                        val targetDir = DownloadLocationResolver.resolveTargetDirectory(context.applicationContext)
                        val chosenFormat = if (effectiveTab == 1) {
                            val a = selectedAudio ?: return@Button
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
                            selectedVideo ?: return@Button
                        }
                        val tracks = if (effectiveTab == 1) listOfNotNull(selectedAudio) else chosenTracks
                        val taskUrl = UhMediaExtractorEngine.registerTask(
                            taskId = downloadId,
                            meta = UhExtractorTaskMeta(
                                pageUrl = card.resolvedUrl,
                                videoFormat = chosenFormat,
                                selectedAudioTracks = tracks,
                                outputExt = effectiveExt,
                                outputMime = effectiveMime,
                                isPrivate = card.isPrivate,
                                headers = emptyMap(),
                            ),
                            context = context.applicationContext,
                            downloadId = downloadId,
                        )
                        val state = DownloadState(
                            id = downloadId,
                            url = taskUrl,
                            fileName = finalName,
                            contentType = effectiveMime,
                            directoryPath = targetDir,
                            referrerUrl = card.resolvedUrl,
                            private = card.isPrivate,
                        )
                        UhDownloadPromptController.handlePostNameSelection(
                            appCtx = context.applicationContext,
                            state = state,
                            isHttp = true,
                            offerAlreadyExists = true,
                        )
                        Toast.makeText(context, "Queued $finalName", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Download .$effectiveExt", fontWeight = FontWeight.SemiBold)
                }
            }

            val visibleAssets = remember(card.directAssets, activeCategory) {
                if (activeCategory == LinkAssetCategory.ALL) card.directAssets
                else card.directAssets.filter { it.category == activeCategory }
            }

            if (visibleAssets.isNotEmpty()) {
                if (media != null && (media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty())) {
                    HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (visibleAssets.size == 1) "DIRECT FILE" else "PAGE ASSETS (${visibleAssets.size})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                    )
                    if (visibleAssets.size > 1) {
                        TextButton(
                            onClick = {
                                visibleAssets.take(10).forEach { asset ->
                                    dispatchDiscoveredAssetDownload(context, asset, isPrivate = card.isPrivate)
                                }
                                Toast.makeText(context, "Queued ${visibleAssets.take(10).size} files", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Text("Download all", fontSize = 12.sp)
                        }
                    }
                }
                visibleAssets.take(15).forEach { asset ->
                    DirectAssetRow(
                        asset = asset,
                        onDownload = {
                            dispatchDiscoveredAssetDownload(context, asset, isPrivate = card.isPrivate)
                            Toast.makeText(context, "Queued ${asset.fileName}", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectAssetRow(asset: DiscoveredDirectAsset, onDownload: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val iconId = when (asset.category) {
        LinkAssetCategory.VIDEO -> UhIconId.UH_IC_FILE_VIDEO_24
        LinkAssetCategory.AUDIO -> UhIconId.UH_IC_FILE_AUDIO_24
        LinkAssetCategory.IMAGE -> UhIconId.UH_IC_FILE_IMAGE_24
        else -> UhIconId.UH_IC_FILE_DOCUMENT_24
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = uhIconPainter(iconId),
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = asset.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    asset.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                    formatCardBytes(asset.sizeBytes, estimated = false).takeIf { it.isNotBlank() },
                ).joinToString(" • ")
                if (meta.isNotBlank()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onDownload) {
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                    contentDescription = "Download ${asset.fileName}",
                    tint = scheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectableModeTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) scheme.surfaceContainerHigh else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SmallFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.clip(RoundedCornerShape(9.dp)).clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun ProbedRowItem(
    title: String,
    subtitle: String,
    sizeLabel: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)) else null,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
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
            if (sizeLabel.isNotBlank()) {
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

private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()?.trim()
}

private fun formatCardBytes(bytes: Long, estimated: Boolean): String {
    if (bytes <= 0L) return ""
    val prefix = if (estimated) "~" else ""
    return when {
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%s%.1f GB", prefix, bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%s%.1f MB", prefix, bytes / 1_048_576.0)
        else -> String.format(Locale.US, "%s%d KB", prefix, (bytes / 1024L).coerceAtLeast(1L))
    }
}
