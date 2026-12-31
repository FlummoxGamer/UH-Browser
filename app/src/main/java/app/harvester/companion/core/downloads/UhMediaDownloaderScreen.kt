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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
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

// --- Section: UhDownloaderRouteScreen ---

/**
 * Modern UH Downloader screen:
 * Displays ONLY the active scan (or clean empty state before any scan) while keeping previous
 * non-private scans in a persistent Recent Scans drawer with multi-select delete & fresh re-scan.
 */
@Composable
fun UhMediaDownloaderScreen(
    initialUrl: String? = null,
    currentTabUrl: String = "",
    isCurrentTabPrivate: Boolean = false,
    onSettingsClick: () -> Unit = {},
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val activeCard by UhMediaDownloaderSessionStore.activeCard.collectAsState()
    val recentScans by UhMediaProbeCacheAndCheckpoints.recentScans.collectAsState()
    val isScanning by UhMediaDownloaderSessionStore.isScanning.collectAsState()
    val scanningUrl by UhMediaDownloaderSessionStore.scanningUrl.collectAsState()

    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl.orEmpty()) }
    var selectedEngineMode by remember { mutableStateOf(UhExtractorEngineMode.AUTO) }
    var activeCategory by remember { mutableStateOf(LinkAssetCategory.ALL) }
    var showRecentSheet by remember { mutableStateOf(false) }
    var recentStartMultiSelect by remember { mutableStateOf(false) }
    var showDeleteActionDialog by remember { mutableStateOf(false) }
    var confirmClearAllDialog by remember { mutableStateOf(false) }

    BackHandler(onBack = onBackClick)

    LaunchedEffect(Unit) {
        UhMediaProbeCacheAndCheckpoints.ensureRecentScansLoaded(context.applicationContext)
    }

    LaunchedEffect(activeCard?.id, activeCard?.selectedEngineMode) {
        activeCard?.selectedEngineMode?.let { selectedEngineMode = it }
    }

    fun buildHeadersFor(normalized: String): Map<String, String> =
        if (!isCurrentTabPrivate && normalized.isNotBlank()) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(normalized) }.getOrNull().orEmpty()
            if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()
        } else emptyMap()

    fun triggerScan(
        targetRaw: String,
        forceRefresh: Boolean = false,
        engineMode: UhExtractorEngineMode = selectedEngineMode,
    ) {
        val normalized = UhMediaDownloaderSessionStore.normalizeInputUrl(targetRaw)
        if (normalized == null) {
            Toast.makeText(context, "Enter or paste a valid http(s) link", Toast.LENGTH_SHORT).show()
            return
        }
        urlInput = normalized
        selectedEngineMode = engineMode
        activeCategory = LinkAssetCategory.ALL
        UhMediaDownloaderSessionStore.scanUrl(
            context = context,
            rawInput = normalized,
            isPrivate = isCurrentTabPrivate,
            headers = buildHeadersFor(normalized),
            forceRefresh = forceRefresh,
            engineMode = engineMode,
        )
    }

    LaunchedEffect(initialUrl) {
        val trimmed = initialUrl?.trim().orEmpty()
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            triggerScan(trimmed, forceRefresh = false)
        }
    }

    if (showDeleteActionDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteActionDialog = false },
            title = { Text("Manage UH Downloader") },
            text = {
                Text(
                    text = if (recentScans.isNotEmpty()) {
                        "Choose whether to select specific recent scans, clear the current view, or erase all recent scans."
                    } else {
                        "Clear the active scan result from the screen?"
                    },
                )
            },
            confirmButton = {
                if (recentScans.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            showDeleteActionDialog = false
                            confirmClearAllDialog = true
                        },
                    ) { Text("Clear All", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
                } else {
                    TextButton(
                        onClick = {
                            showDeleteActionDialog = false
                            UhMediaDownloaderSessionStore.clearActiveCard()
                        },
                    ) { Text("Clear Scan", fontWeight = FontWeight.SemiBold) }
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (recentScans.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                showDeleteActionDialog = false
                                recentStartMultiSelect = true
                                showRecentSheet = true
                            },
                        ) { Text("Select Items…") }
                    }
                    TextButton(onClick = { showDeleteActionDialog = false }) { Text("Cancel") }
                }
            },
        )
    }

    if (confirmClearAllDialog) {
        AlertDialog(
            onDismissRequest = { confirmClearAllDialog = false },
            title = { Text("Clear all recent scans?") },
            text = { Text("This deletes all saved scan history and clears the active card.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearAllDialog = false
                        UhMediaProbeCacheAndCheckpoints.clearRecentScans(context)
                        UhMediaDownloaderSessionStore.clearAll()
                    },
                ) { Text("Clear All", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { confirmClearAllDialog = false }) { Text("Cancel") } },
        )
    }

    if (showRecentSheet) {
        RecentScansBottomSheet(
            items = recentScans,
            startInMultiSelect = recentStartMultiSelect,
            onDismiss = {
                showRecentSheet = false
                recentStartMultiSelect = false
            },
            onOpenRecord = { rec ->
                showRecentSheet = false
                recentStartMultiSelect = false
                urlInput = rec.inputUrl
                activeCategory = LinkAssetCategory.ALL
                UhMediaDownloaderSessionStore.selectRecentRecord(
                    context = context,
                    record = rec,
                    isPrivate = isCurrentTabPrivate,
                    headers = buildHeadersFor(rec.inputUrl),
                    forceRescan = false,
                    engineMode = selectedEngineMode,
                )
            },
            onRescanRecord = { rec ->
                showRecentSheet = false
                recentStartMultiSelect = false
                urlInput = rec.inputUrl
                activeCategory = LinkAssetCategory.ALL
                UhMediaDownloaderSessionStore.selectRecentRecord(
                    context = context,
                    record = rec,
                    isPrivate = isCurrentTabPrivate,
                    headers = buildHeadersFor(rec.inputUrl),
                    forceRescan = true,
                    engineMode = selectedEngineMode,
                )
            },
        )
    }

    UHTheme {
        val scheme = MaterialTheme.colorScheme
        Scaffold(
            containerColor = scheme.background,
            topBar = {
                UhWindowHeader(
                    title = "UH Downloader",
                    subtitle = "Download videos, audio, subtitles, images, or files",
                    onBack = onBackClick,
                    actions = {
                        IconButton(
                            onClick = {
                                recentStartMultiSelect = false
                                showRecentSheet = true
                            },
                            modifier = Modifier.testTag("uh_downloader_recent_button"),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.IC_HISTORY),
                                contentDescription = "Recent scans",
                                tint = scheme.onSurface,
                            )
                        }
                        if (activeCard != null || recentScans.isNotEmpty()) {
                            IconButton(
                                onClick = { showDeleteActionDialog = true },
                                modifier = Modifier.testTag("uh_downloader_delete_button"),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                    contentDescription = "Manage or clear scans",
                                    tint = scheme.onSurface,
                                )
                            }
                        }
                        IconButton(
                            onClick = onSettingsClick,
                            modifier = Modifier.testTag("uh_downloader_settings_button"),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_SETTINGS_24),
                                contentDescription = "UH Downloader settings",
                                tint = scheme.onSurface,
                            )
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
                            placeholder = {
                                Text(
                                    text = "Paste link (video, audio, image, PDF…)",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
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
                                Text("Paste & Scan", fontSize = 13.sp, maxLines = 1)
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
                                    Text("Scanning…", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                } else {
                                    Text("Scan Link", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }

                        val hasHttpCurrentTab = currentTabUrl.startsWith("http://", true) ||
                            currentTabUrl.startsWith("https://", true)
                        if (hasHttpCurrentTab && (activeCard == null || activeCard?.inputUrl != currentTabUrl)) {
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

                        EngineSwitcherRow(
                            selectedMode = selectedEngineMode,
                            activeResolvedEngine = activeCard?.extractedMedia?.sourceEngine,
                            isLoading = isScanning,
                            onSelectMode = { mode ->
                                selectedEngineMode = mode
                                val target = activeCard?.inputUrl ?: UhMediaDownloaderSessionStore.normalizeInputUrl(urlInput)
                                if (!target.isNullOrBlank()) {
                                    triggerScan(target, forceRefresh = false, engineMode = mode)
                                }
                            },
                        )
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

                val current = activeCard
                if (current == null) {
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
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "UH Downloader grabs videos, audio, subtitles, thumbnails, and direct files.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (recentScans.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            OutlinedButton(
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    recentStartMultiSelect = false
                                    showRecentSheet = true
                                },
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.IC_HISTORY),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Recent Scans (${recentScans.size})")
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        ActiveProbedCardView(
                            card = current,
                            activeCategory = activeCategory,
                            onSelectCategory = { activeCategory = it },
                            headersForPage = buildHeadersFor(current.resolvedUrl),
                            onRescan = { triggerScan(current.inputUrl, forceRefresh = true) },
                            onDismissCard = { UhMediaDownloaderSessionStore.clearActiveCard() },
                        )
                    }
                }
            }
        }
    }
}

// --- Section: ActiveScanCardView ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveProbedCardView(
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

    var activeMediaTab by remember(card.id) {
        mutableIntStateOf(if (media?.videoFormats.isNullOrEmpty() && !media?.audioTracks.isNullOrEmpty()) 1 else 0)
    }
    var showAllFormats by remember(card.id) { mutableStateOf(false) }
    var containerFilter by remember(card.id) { mutableStateOf(dlPrefs.defaultContainer) }
    var selectedVideo by remember(card.id, media) {
        mutableStateOf(
            media?.videoFormats?.let { UhMediaSelectionHelpers.pickDefaultVideoFormat(it, dlPrefs) },
        )
    }
    var selectedAudio by remember(card.id, media) {
        mutableStateOf(
            media?.audioTracks?.let { tracks ->
                UhMediaSelectionHelpers.pickDefaultAudioTracks(tracks, dlPrefs).firstOrNull() ?: tracks.firstOrNull()
            },
        )
    }
    val muxableAudio = remember(media?.audioTracks) {
        media?.audioTracks.orEmpty().filterNot { it.nativeVariant?.kind == "audio_extract" && it.langCode.isBlank() }
    }
    var audioModeKey by remember(card.id, muxableAudio) {
        mutableStateOf(if (muxableAudio.size > 1) AUDIO_MODE_ALL_MKV else (muxableAudio.firstOrNull()?.id ?: AUDIO_MODE_ALL_MKV))
    }
    val deviceLang = remember { Locale.getDefault().language.ifBlank { "en" } }
    val preferredLang = remember(dlPrefs.preferredSubtitleLang) {
        if (dlPrefs.preferredSubtitleLang == "auto") deviceLang else dlPrefs.preferredSubtitleLang
    }
    val preferredSubTrack = remember(media?.subtitleTracks, preferredLang) {
        val subs = media?.subtitleTracks.orEmpty()
        subs.firstOrNull { it.langCode.substringBefore('-').equals(preferredLang.substringBefore('-'), true) }
    }
    var subModeKey by remember(card.id, media) { mutableStateOf(dlPrefs.subtitleMode) }
    var selectedSubIds by remember(card.id, media) {
        val picked = UhMediaSelectionHelpers.pickDefaultSubtitleTracks(media?.subtitleTracks.orEmpty(), dlPrefs, preferredLang)
        mutableStateOf(picked.map { it.id }.toSet())
    }
    var baseName by remember(card.id, card.title) {
        mutableStateOf(sanitizeMediaFileBaseName(card.title.substringBeforeLast('.', card.title)))
    }

    val chosenAudioTracks = remember(muxableAudio, audioModeKey) {
        if (muxableAudio.isEmpty()) emptyList()
        else if (audioModeKey == AUDIO_MODE_ALL_MKV) muxableAudio
        else listOfNotNull(muxableAudio.firstOrNull { it.id == audioModeKey } ?: muxableAudio.firstOrNull())
    }
    val chosenSubtitles = remember(media?.subtitleTracks, selectedSubIds) {
        media?.subtitleTracks.orEmpty().filter { it.id in selectedSubIds }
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
                        .size(width = 74.dp, height = 46.dp)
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
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Surface(shape = RoundedCornerShape(6.dp), color = scheme.secondaryContainer) {
                            Text(
                                text = card.sourceBadge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (dlPrefs.defaultQualityHeight > 0 && selectedVideo != null && selectedVideo!!.height in 1 until dlPrefs.defaultQualityHeight) {
                            Surface(shape = RoundedCornerShape(6.dp), color = scheme.tertiaryContainer) {
                                Text(
                                    text = "Closest lower (${selectedVideo!!.height}p)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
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

            if (media != null && (media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty())) {
                val showVideo = media.videoFormats.isNotEmpty()
                val showAudio = media.audioTracks.isNotEmpty()
                val effectiveTab = if (!showVideo && showAudio) 1 else activeMediaTab

                if (showVideo && showAudio) {
                    Surface(shape = RoundedCornerShape(10.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            SelectableModeTab("Video (${media.videoFormats.size})", effectiveTab == 0, Modifier.weight(1f)) { activeMediaTab = 0 }
                            SelectableModeTab("Audio (${media.audioTracks.size})", effectiveTab == 1, Modifier.weight(1f)) { activeMediaTab = 1 }
                        }
                    }
                }

                val filteredVideos = remember(media.videoFormats, containerFilter) {
                    when (containerFilter) {
                        "mp4" -> media.videoFormats.filter { it.ext.equals("mp4", true) }
                        "mkv" -> media.videoFormats.filter { it.ext.equals("mkv", true) || it.ext.equals("mp4", true) || it.ext.equals("webm", true) }
                        "webm" -> media.videoFormats.filter { it.ext.equals("webm", true) }
                        else -> media.videoFormats
                    }.ifEmpty { media.videoFormats }
                }
                val tieredVideos = remember(filteredVideos) { UhMediaSelectionHelpers.buildQualityTiers(filteredVideos) }
                val displayedVideos = if (showAllFormats) filteredVideos else tieredVideos

                val activePrefsForExt = dlPrefs.copy(defaultContainer = containerFilter)
                val effectiveExt = UhMediaSelectionHelpers.resolveOutputContainerExt(
                    chosenFormat = if (effectiveTab == 1) {
                        selectedAudio?.let {
                            UhExtractedFormat(id = it.id, label = it.label, ext = it.ext, mime = it.mime, isAudioOnly = true)
                        }
                    } else selectedVideo,
                    selectedAudios = if (effectiveTab == 1) listOfNotNull(selectedAudio) else chosenAudioTracks,
                    selectedSubtitles = if (effectiveTab == 1) emptyList() else chosenSubtitles,
                    prefs = activePrefsForExt,
                )
                val useMkvForVideo = effectiveTab == 0 && effectiveExt == "mkv"
                val effectiveMime = if (effectiveTab == 1 && (selectedAudio?.sourceEngine == "native" || selectedAudio?.nativeVariant != null)) {
                    if (effectiveExt == "opus") "audio/x-uh-extract-opus" else "audio/x-uh-extract-m4a"
                } else {
                    UhMediaSelectionHelpers.mimeForExt(effectiveExt)
                }

                val effectiveBytesPair = remember(effectiveTab, selectedVideo, selectedAudio, chosenAudioTracks) {
                    if (effectiveTab == 1) {
                        (selectedAudio?.sizeBytes ?: 0L) to (selectedAudio?.isEstimatedSize ?: false)
                    } else {
                        val v = selectedVideo
                        val vSz = v?.sizeBytes ?: 0L
                        val aSz = if (v?.isVideoOnly == true || chosenAudioTracks.size > 1) chosenAudioTracks.sumOf { it.sizeBytes } else 0L
                        val est = (v?.isEstimatedSize ?: false) || chosenAudioTracks.any { it.isEstimatedSize }
                        (vSz + aSz) to est
                    }
                }

                if (effectiveTab == 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            listOf("auto" to "Auto", "mp4" to "MP4", "mkv" to "MKV", "webm" to "WebM").forEach { (key, label) ->
                                if (key in setOf("auto", "mp4", "mkv") || media.videoFormats.any { it.ext.equals("webm", true) }) {
                                    SmallChoiceChip(label, containerFilter == key) { containerFilter = key }
                                }
                            }
                        }
                        if (filteredVideos.size > tieredVideos.size) {
                            Text(
                                text = if (showAllFormats) "Tiers" else "All Formats",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { showAllFormats = !showAllFormats }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }

                    displayedVideos.take(40).forEach { fmt ->
                        val rowSize = fmt.sizeBytes + if (fmt.isVideoOnly || chosenAudioTracks.size > 1) chosenAudioTracks.sumOf { it.sizeBytes } else 0L
                        val rowEst = fmt.isEstimatedSize || chosenAudioTracks.any { it.isEstimatedSize }
                        val rowExt = if (useMkvForVideo) "MKV" else fmt.ext.uppercase(Locale.ROOT)
                        val sub = listOfNotNull(
                            rowExt,
                            fmt.vcodecBadge.takeIf { it.isNotBlank() && !it.equals(fmt.ext, true) },
                            if (chosenAudioTracks.size > 1) "${chosenAudioTracks.size} audio" else null,
                        ).joinToString(" • ")
                        MediaChoiceRow(
                            title = fmt.label,
                            subtitle = sub,
                            sizeLabel = UhMediaSelectionHelpers.formatRealSizeLabel(rowSize, rowEst),
                            selected = selectedVideo?.id == fmt.id,
                            onClick = { selectedVideo = fmt },
                        )
                    }

                    if (muxableAudio.size > 1) {
                        Text("AUDIO TRACKS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallChoiceChip("All tracks (MKV)", audioModeKey == AUDIO_MODE_ALL_MKV) { audioModeKey = AUDIO_MODE_ALL_MKV }
                            muxableAudio.forEach { t ->
                                SmallChoiceChip(t.label.substringBefore(" (").substringBefore(" •"), audioModeKey == t.id) { audioModeKey = t.id }
                            }
                        }
                    }

                    SubtitleTracksPickerSection(
                        subtitles = media.subtitleTracks,
                        selectedSubIds = selectedSubIds,
                        subModeKey = subModeKey,
                        preferredTrackId = preferredSubTrack?.id,
                        onSelectAll = {
                            subModeKey = SUB_MODE_ALL
                            selectedSubIds = UhMediaSelectionHelpers.pickDefaultSubtitleTracks(
                                media.subtitleTracks,
                                dlPrefs.copy(subtitleMode = SUB_MODE_ALL),
                                preferredLang,
                            ).map { it.id }.toSet()
                        },
                        onSelectPreferred = {
                            subModeKey = SUB_MODE_PREFERRED
                            selectedSubIds = preferredSubTrack?.let { setOf(it.id) } ?: emptySet()
                        },
                        onSelectOff = {
                            subModeKey = SUB_MODE_OFF
                            selectedSubIds = emptySet()
                        },
                        onToggleSubId = { id ->
                            subModeKey = "custom"
                            selectedSubIds = if (id in selectedSubIds) selectedSubIds - id else selectedSubIds + id
                        },
                    )
                } else {
                    media.audioTracks.take(24).forEach { track ->
                        val badge = track.ext.uppercase(Locale.ROOT) + if (track.langCode.isNotBlank()) " • ${track.langCode.uppercase(Locale.ROOT)}" else ""
                        MediaChoiceRow(
                            title = track.label,
                            subtitle = badge,
                            sizeLabel = UhMediaSelectionHelpers.formatRealSizeLabel(track.sizeBytes, track.isEstimatedSize),
                            selected = selectedAudio?.id == track.id,
                            onClick = { selectedAudio = track },
                        )
                    }
                }

                if (useMkvForVideo && containerFilter != "mkv" && (chosenAudioTracks.size > 1 || chosenSubtitles.size > 1)) {
                    Text(
                        text = "Auto-switched to MKV to embed multiple audio/subtitle tracks.",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                    )
                }

                OutlinedTextField(
                    value = baseName,
                    onValueChange = { baseName = it.take(72) },
                    singleLine = true,
                    label = { Text("File name", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                    suffix = { Text(".$effectiveExt") },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                val sizeText = UhMediaSelectionHelpers.formatRealSizeLabel(effectiveBytesPair.first, effectiveBytesPair.second)
                Button(
                    enabled = if (effectiveTab == 0) selectedVideo != null else selectedAudio != null,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val finalName = dispatchExtractedMediaDownload(
                            context = context,
                            pageUrl = card.resolvedUrl,
                            media = media,
                            isPrivate = card.isPrivate,
                            headers = headersForPage,
                            activeTab = effectiveTab,
                            selectedVideo = selectedVideo,
                            selectedAudioOnly = selectedAudio,
                            chosenTracksForVideo = chosenAudioTracks,
                            chosenSubtitlesForVideo = chosenSubtitles,
                            useMkvForVideo = useMkvForVideo,
                            effectiveExt = effectiveExt,
                            effectiveMime = effectiveMime,
                            effectiveSizeBytes = effectiveBytesPair.first,
                            fileBaseName = baseName,
                            dlPrefs = dlPrefs,
                        )
                        Toast.makeText(context, "Queued $finalName", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Download .${effectiveExt.uppercase(Locale.ROOT)} • $sizeText", fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            if (card.directAssets.isNotEmpty()) {
                if (media != null && (media.videoFormats.isNotEmpty() || media.audioTracks.isNotEmpty())) {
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
                            AsyncImage(
                                model = thumb.url,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(width = 56.dp, height = 38.dp).clip(RoundedCornerShape(8.dp)),
                            )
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
                } else {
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
