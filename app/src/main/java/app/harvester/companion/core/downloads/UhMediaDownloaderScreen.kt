package app.harvester.companion.core.downloads

import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.settings.components.UhWindowHeader
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

// --- Section: UhDownloaderRouteScreen ---

/**
 * Unified UH Downloader hub screen: cohesive Material 3 card layout matching the in-player sheet,
 * with link input, M3 engine selector, persistent Recent Scans drawer, and full option parity.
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

    var urlInput by rememberSaveable(initialUrl) { mutableStateOf(initialUrl.orEmpty()) }
    var selectedEngineModeId by rememberSaveable { mutableStateOf(UhExtractorEngineMode.AUTO.id) }
    val selectedEngineMode = UhExtractorEngineMode.entries.firstOrNull { it.id == selectedEngineModeId } ?: UhExtractorEngineMode.AUTO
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
        activeCard?.selectedEngineMode?.let { selectedEngineModeId = it.id }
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
        selectedEngineModeId = engineMode.id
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
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                UhWindowHeader(
                    title = "UH Downloader",
                    subtitle = "Download videos, audio, subtitles, playlists, or files",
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
                    .consumeWindowInsets(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = scheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = "Paste link (video, playlist, audio, image, PDF…)",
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
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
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
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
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
                                shape = RoundedCornerShape(12.dp),
                                color = scheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { triggerScan(currentTabUrl) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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

                        SubtleTestEngineChip(
                            selectedMode = selectedEngineMode,
                            activeResolvedEngine = activeCard?.extractedMedia?.sourceEngine,
                            isLoading = isScanning,
                            onSelectMode = { mode ->
                                selectedEngineModeId = mode.id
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
                        modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(horizontal = 4.dp),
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
                Box(modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    if (current == null) {
                        EmptyDownloaderPlaceholder(
                            recentCount = recentScans.size,
                            onOpenRecent = {
                                recentStartMultiSelect = false
                                showRecentSheet = true
                            },
                        )
                    } else {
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
