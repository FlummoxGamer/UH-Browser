package app.harvester.companion.settings.tools

import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.capture.CaptureBrainTab
import app.harvester.companion.capture.CaptureCodeViewerSheet
import app.harvester.companion.capture.CaptureExplorerTab
import app.harvester.companion.capture.CaptureExportDialog
import app.harvester.companion.capture.CaptureGuideAction
import app.harvester.companion.capture.CaptureLabTab
import app.harvester.companion.capture.CaptureNetworkTab
import app.harvester.companion.capture.CaptureStudioEngine
import app.harvester.companion.capture.CaptureStudioGuideDialog
import app.harvester.companion.capture.CapturedNetworkEntry
import app.harvester.companion.capture.CapturedSourceMap
import app.harvester.companion.capture.CustomReplayEditorSheet
import app.harvester.companion.capture.CustomReplayRequest
import app.harvester.companion.capture.GlassActionButton
import app.harvester.companion.capture.NetworkEntryDetailSheet
import app.harvester.companion.capture.SciFiGlassDialog
import app.harvester.companion.capture.SciFiSignalRing
import app.harvester.companion.capture.ScriptDeobfuscateSheet
import app.harvester.companion.capture.SessionCompareSheet
import app.harvester.companion.capture.SessionDiffSummary
import app.harvester.companion.capture.SessionSaveDialog
import app.harvester.companion.capture.SourceMapViewerSheet
import app.harvester.companion.capture.rememberCapturePalette
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

class ToolsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_TAB = "uh_capture_initial_tab"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        CaptureStudioEngine.init(this)
        CaptureStudioEngine.refreshSavedSessions(this)
        val startTab = intent.getIntExtra(EXTRA_INITIAL_TAB, 0).coerceIn(0, 3)

        setContent {
            UHTheme {
                val context = LocalContext.current
                val scheme = MaterialTheme.colorScheme
                val palette = rememberCapturePalette()
                val state by CaptureStudioEngine.state.collectAsState()
                var selectedTab by rememberSaveable { mutableIntStateOf(startTab) }
                var explorerCategory by rememberSaveable { mutableStateOf("All") }
                var showExportDialog by remember { mutableStateOf(false) }
                var showGuideDialog by remember { mutableStateOf(false) }
                var showSaveSessionDialog by remember { mutableStateOf(false) }
                var showResetConfirm by remember { mutableStateOf(false) }
                var inspectedEntry by remember { mutableStateOf<CapturedNetworkEntry?>(null) }
                var unpackTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
                var customReplayDraft by remember { mutableStateOf<CustomReplayRequest?>(null) }
                var compareDiff by remember { mutableStateOf<SessionDiffSummary?>(null) }
                var viewedSourceMap by remember { mutableStateOf<CapturedSourceMap?>(null) }
                var codeViewerPayload by remember { mutableStateOf<Triple<String, String, String>?>(null) }

                val studioTabs = listOf(
                    "Brain" to UhIconId.UH_IC_CAPTURE_BRAIN_24,
                    "Explorer" to UhIconId.UH_IC_CAPTURE_EXPLORER_24,
                    "Network" to UhIconId.UH_IC_CAPTURE_NETWORK_24,
                    "Lab" to UhIconId.UH_IC_CAPTURE_LAB_24,
                )

                if (showExportDialog) {
                    CaptureExportDialog(onDismiss = { showExportDialog = false })
                }

                if (showGuideDialog) {
                    CaptureStudioGuideDialog(
                        onDismiss = { showGuideDialog = false },
                        onAction = { action ->
                            when (action) {
                                CaptureGuideAction.START_RECORDING -> {
                                    CaptureStudioEngine.start(context)
                                    selectedTab = 0
                                }
                                CaptureGuideAction.TOGGLE_PILL -> {
                                    CaptureStudioEngine.setFloatingPillEnabled(true)
                                    if (!state.active) CaptureStudioEngine.start(context)
                                    Toast.makeText(context, "Floating Live Pill enabled", Toast.LENGTH_SHORT).show()
                                }
                                CaptureGuideAction.OPEN_BRAIN -> selectedTab = 0
                                CaptureGuideAction.OPEN_EXPLORER -> selectedTab = 1
                                CaptureGuideAction.OPEN_NETWORK -> selectedTab = 2
                                CaptureGuideAction.OPEN_LAB -> selectedTab = 3
                                CaptureGuideAction.OPEN_EXPORT -> {
                                    if (state.totalCapturedCount > 0) showExportDialog = true
                                    else Toast.makeText(context, "Start recording first to export data", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    )
                }

                if (showSaveSessionDialog) {
                    val defaultHost = state.networkEntries.firstOrNull { it.host.isNotBlank() }?.host ?: state.sessionId
                    SessionSaveDialog(
                        defaultTitle = defaultHost,
                        onDismiss = { showSaveSessionDialog = false },
                    )
                }

                if (showResetConfirm) {
                    SciFiGlassDialog(
                        title = "Clear capture session?",
                        subtitle = "Active telemetry & temporary disk spool",
                        iconId = UhIconId.UH_IC_DELETE_24,
                        accent = scheme.onSurface,
                        onDismiss = { showResetConfirm = false },
                        body = {
                            Text(
                                text = "Clears captured requests, streams, subtitles, scripts, selectors, cookies, and temporary spool data for the current session.",
                                color = scheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        },
                        actions = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                GlassActionButton(
                                    label = "Cancel",
                                    modifier = Modifier.weight(1f),
                                    onClick = { showResetConfirm = false },
                                )
                                GlassActionButton(
                                    label = "Clear",
                                    iconId = UhIconId.UH_IC_DELETE_24,
                                    tint = scheme.primary,
                                    filled = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        showResetConfirm = false
                                        CaptureStudioEngine.reset(context)
                                        Toast.makeText(context, "Session cleared", Toast.LENGTH_SHORT).show()
                                    },
                                )
                            }
                        },
                    )
                }

                inspectedEntry?.let { entry ->
                    NetworkEntryDetailSheet(
                        entry = entry,
                        replayResult = state.replayResults[entry.id],
                        onOpenUnpacker = { blobId, title -> unpackTarget = blobId to title },
                        onEditReplay = { req -> customReplayDraft = req },
                        onDismiss = { inspectedEntry = null },
                    )
                }

                unpackTarget?.let { (blobId, title) ->
                    ScriptDeobfuscateSheet(
                        blobId = blobId,
                        title = title,
                        onDismiss = { unpackTarget = null },
                    )
                }

                customReplayDraft?.let { draft ->
                    CustomReplayEditorSheet(
                        initialRequest = draft,
                        onDismiss = { customReplayDraft = null },
                    )
                }

                compareDiff?.let { diff ->
                    SessionCompareSheet(
                        diff = diff,
                        onDismiss = { compareDiff = null },
                    )
                }

                viewedSourceMap?.let { sm ->
                    SourceMapViewerSheet(
                        sourceMap = sm,
                        onDismiss = { viewedSourceMap = null },
                    )
                }

                codeViewerPayload?.let { (title, subtitle, body) ->
                    CaptureCodeViewerSheet(
                        title = title,
                        subtitle = subtitle,
                        content = body,
                        onDismiss = { codeViewerPayload = null },
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scheme.background)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    // Minimalist UH Top Header with Guide, Export, Clear
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { finish() }, modifier = Modifier.size(42.dp)) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_BACK_24),
                                contentDescription = "Back",
                                tint = scheme.onSurface,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (state.active) scheme.primaryContainer else scheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_STUDIO_24),
                                contentDescription = null,
                                tint = if (state.active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Capture Studio",
                                    color = scheme.onSurface,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                SciFiSignalRing(
                                    active = state.active,
                                    accent = palette.liveDot,
                                    size = 14.dp,
                                )
                            }
                            Text(
                                text = if (state.active) {
                                    "Live · ${state.networkEntries.size} req · ${state.mediaItems.size} streams · ${state.subtitleTracks.size} subs"
                                } else if (state.totalCapturedCount > 0) {
                                    "Standby · ${state.networkEntries.size} req · ${state.mediaItems.size} streams captured"
                                } else {
                                    "Smart Site Inspector"
                                },
                                color = scheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { showGuideDialog = true },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_GUIDE_24),
                                contentDescription = "Visual Guide",
                                tint = scheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { showExportDialog = true },
                            enabled = state.totalCapturedCount > 0,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_EXPORT_24),
                                contentDescription = "Export",
                                tint = if (state.totalCapturedCount > 0) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.35f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { showResetConfirm = true }, modifier = Modifier.size(40.dp)) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                contentDescription = "Clear Session",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }

                    state.busyActionLabel?.let { label ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(2.5.dp),
                                color = scheme.primary,
                                trackColor = scheme.surfaceContainerHigh,
                            )
                            Text(
                                text = label,
                                color = scheme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                    }

                    // Minimalist UH 4-Tab Navigation Rail (same layout)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, scheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            studioTabs.forEachIndexed { idx, (label, iconId) ->
                                val selected = selectedTab == idx
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) scheme.primaryContainer else ComposeColor.Transparent,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { selectedTab = idx },
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                    ) {
                                        Icon(
                                            painter = uhIconPainter(iconId),
                                            contentDescription = null,
                                            tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = label,
                                            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (selectedTab) {
                            0 -> CaptureBrainTab(
                                state = state,
                                onOpenExport = { showExportDialog = true },
                                onOpenSaveSession = { showSaveSessionDialog = true },
                                onCompareResult = { compareDiff = it },
                                onJumpToExplorer = { cat ->
                                    explorerCategory = cat
                                    selectedTab = 1
                                },
                            )
                            1 -> CaptureExplorerTab(
                                state = state,
                                initialCategory = explorerCategory,
                                onSelectEntry = { inspectedEntry = it },
                                onOpenCodeViewer = { title, sub, body ->
                                    codeViewerPayload = Triple(title, sub, body)
                                },
                            )
                            2 -> CaptureNetworkTab(
                                state = state,
                                onSelectEntry = { inspectedEntry = it },
                            )
                            else -> CaptureLabTab(
                                state = state,
                                onOpenUnpacker = { blobId, title -> unpackTarget = blobId to title },
                                onOpenSourceMap = { viewedSourceMap = it },
                                onOpenCustomReplay = { req -> customReplayDraft = req },
                            )
                        }
                    }
                }
            }
        }
    }
}
