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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import app.harvester.companion.capture.CaptureLabTab
import app.harvester.companion.capture.CaptureNetworkTab
import app.harvester.companion.capture.CaptureStudioEngine
import app.harvester.companion.capture.CapturedNetworkEntry
import app.harvester.companion.capture.CapturedSourceMap
import app.harvester.companion.capture.CustomReplayEditorSheet
import app.harvester.companion.capture.CustomReplayRequest
import app.harvester.companion.capture.NetworkEntryDetailSheet
import app.harvester.companion.capture.ScriptDeobfuscateSheet
import app.harvester.companion.capture.SessionCompareSheet
import app.harvester.companion.capture.SessionDiffSummary
import app.harvester.companion.capture.SessionSaveDialog
import app.harvester.companion.capture.SourceMapViewerSheet
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

class ToolsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        CaptureStudioEngine.init(this)
        CaptureStudioEngine.refreshSavedSessions(this)

        setContent {
            UHTheme {
                val context = LocalContext.current
                val state by CaptureStudioEngine.state.collectAsState()
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }
                var explorerCategory by rememberSaveable { mutableStateOf("All") }
                var showExportDialog by remember { mutableStateOf(false) }
                var showSaveSessionDialog by remember { mutableStateOf(false) }
                var showResetConfirm by remember { mutableStateOf(false) }
                var inspectedEntry by remember { mutableStateOf<CapturedNetworkEntry?>(null) }
                var unpackTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
                var customReplayDraft by remember { mutableStateOf<CustomReplayRequest?>(null) }
                var compareDiff by remember { mutableStateOf<SessionDiffSummary?>(null) }
                var viewedSourceMap by remember { mutableStateOf<CapturedSourceMap?>(null) }
                var codeViewerPayload by remember { mutableStateOf<Triple<String, String, String>?>(null) }

                val tabLabels = listOf(
                    "Brain",
                    "Explorer",
                    "Network",
                    "Lab",
                )

                if (showExportDialog) {
                    CaptureExportDialog(onDismiss = { showExportDialog = false })
                }

                if (showSaveSessionDialog) {
                    val defaultHost = state.networkEntries.firstOrNull { it.host.isNotBlank() }?.host ?: state.sessionId
                    SessionSaveDialog(
                        defaultTitle = defaultHost,
                        onDismiss = { showSaveSessionDialog = false },
                    )
                }

                if (showResetConfirm) {
                    AlertDialog(
                        onDismissRequest = { showResetConfirm = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(22.dp),
                        title = { Text("Clear capture session?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
                        text = {
                            Text(
                                "Clears captured requests, streams, subtitles, scripts, selectors, cookies, and temporary spool data for the current session.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showResetConfirm = false
                                    CaptureStudioEngine.reset(context)
                                    Toast.makeText(context, "Session cleared", Toast.LENGTH_SHORT).show()
                                },
                            ) { Text("Clear", color = MaterialTheme.colorScheme.error) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showResetConfirm = false }) { Text("Cancel") }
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
                        .background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    // Futuristic Compact Top HUD Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { finish() }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_BACK_24),
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.active) ComposeColor(0xFF34D399)
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Capture Studio",
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (state.active) "${state.networkEntries.size} requests · ${state.mediaItems.size} streams" else "Smart Site Inspector",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { showExportDialog = true },
                            enabled = state.totalCapturedCount > 0,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DOWNLOADS_24),
                                contentDescription = "Export",
                                tint = if (state.totalCapturedCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        }
                        IconButton(onClick = { showResetConfirm = true }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                contentDescription = "Clear Session",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    state.busyActionLabel?.let { label ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = label,
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                    }

                    // Clean 4-Tab Frosted Segmented Navigation Bar
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            tabLabels.forEachIndexed { idx, label ->
                                val selected = selectedTab == idx
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else ComposeColor.Transparent,
                                    border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)) else null,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 42.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { selectedTab = idx },
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                                        Text(
                                            text = label,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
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
