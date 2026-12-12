package app.harvester.companion.settings.tools

import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.capture.CaptureDomAndStorageTab
import app.harvester.companion.capture.CaptureExportDialog
import app.harvester.companion.capture.CaptureHooksTab
import app.harvester.companion.capture.CaptureMediaTab
import app.harvester.companion.capture.CaptureNetworkTab
import app.harvester.companion.capture.CaptureOverviewTab
import app.harvester.companion.capture.CaptureReplayLabTab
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
                var showExportDialog by remember { mutableStateOf(false) }
                var showSaveSessionDialog by remember { mutableStateOf(false) }
                var showResetConfirm by remember { mutableStateOf(false) }
                var inspectedEntry by remember { mutableStateOf<CapturedNetworkEntry?>(null) }
                var unpackTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
                var customReplayDraft by remember { mutableStateOf<CustomReplayRequest?>(null) }
                var compareDiff by remember { mutableStateOf<SessionDiffSummary?>(null) }
                var viewedSourceMap by remember { mutableStateOf<CapturedSourceMap?>(null) }

                val tabTitles = listOf(
                    "Overview",
                    "Network (${state.networkEntries.size})",
                    "Media (${state.mediaItems.size + state.subtitleTracks.size})",
                    "JS & Hooks (${state.hookEvents.size})",
                    "DOM & Cookies",
                    "Replay Lab",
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
                        shape = RoundedCornerShape(20.dp),
                        title = { Text("Clear capture session?", color = MaterialTheme.colorScheme.onSurface) },
                        text = {
                            Text(
                                "Deletes all captured requests, streams, scripts, journey hops, selectors, cookies, and temporary spool files for this session.",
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

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { finish() }) {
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
                                    if (state.active) androidx.compose.ui.graphics.Color(0xFF4ADE80)
                                    else androidx.compose.ui.graphics.Color(0xFF8A96A8),
                                ),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Capture Studio",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { showExportDialog = true },
                            enabled = state.totalCapturedCount > 0,
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DOWNLOADS_24),
                                contentDescription = "Export Bundle",
                                tint = if (state.totalCapturedCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { showResetConfirm = true }) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                contentDescription = "Reset Session",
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
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            )
                        }
                    }

                    PrimaryScrollableTabRow(
                        selectedTabIndex = selectedTab,
                        edgePadding = 10.dp,
                        containerColor = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ) {
                        tabTitles.forEachIndexed { idx, title ->
                            Tab(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                text = {
                                    Text(
                                        text = title,
                                        fontSize = 12.sp,
                                        fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Medium,
                                    )
                                },
                            )
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (selectedTab) {
                            0 -> CaptureOverviewTab(
                                state = state,
                                onOpenExport = { showExportDialog = true },
                                onOpenSaveSession = { showSaveSessionDialog = true },
                                onCompareResult = { compareDiff = it },
                                onRequestReset = { showResetConfirm = true },
                            )
                            1 -> CaptureNetworkTab(
                                state = state,
                                onSelectEntry = { inspectedEntry = it },
                            )
                            2 -> CaptureMediaTab(state = state)
                            3 -> CaptureHooksTab(
                                state = state,
                                onOpenUnpacker = { blobId, title -> unpackTarget = blobId to title },
                                onOpenSourceMap = { viewedSourceMap = it },
                            )
                            4 -> CaptureDomAndStorageTab(state = state)
                            else -> CaptureReplayLabTab(
                                state = state,
                                onOpenExport = { showExportDialog = true },
                                onOpenCustomReplay = { req -> customReplayDraft = req },
                            )
                        }
                    }
                }
            }
        }
    }
}
