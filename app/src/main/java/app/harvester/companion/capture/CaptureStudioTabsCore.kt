package app.harvester.companion.capture

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// --- Section: OverviewTabWithJourneyAndSessions ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CaptureOverviewTab(
    state: CaptureSessionState,
    onOpenExport: () -> Unit,
    onOpenSaveSession: () -> Unit,
    onCompareResult: (SessionDiffSummary) -> Unit,
    onRequestReset: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subMode by rememberSaveable { mutableIntStateOf(0) } // 0 = Summary, 1 = Journey, 2 = Sessions
    val intel = remember(state.networkEntries, state.mediaItems, state.domSnapshots, state.cookiesByHost, state.hookEvents) {
        CaptureAnalyzer.synthesizeIntelligence(state)
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        SubModeSegmentedBar(
            options = listOf("Summary", "Journey (${state.journeyNodes.size})", "Sessions (${state.savedSessions.size})"),
            selectedIndex = subMode,
            onSelect = { subMode = it },
        )
        Spacer(modifier = Modifier.height(10.dp))

        when (subMode) {
            0 -> Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StudioCard {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(if (state.active) Color(0xFF4ADE80) else Color(0xFF8A96A8)))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (state.active) "Recording Live" else "Idle (0% Overhead)", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Text("Spool ${formatByteCount(state.spoolBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                    Text("Session ${state.sessionId} · ${state.deduplicatedCount} dupes · ${state.filteredNoiseCount} noise skipped", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    if (state.containsPrivateData) {
                        Text("Includes telemetry captured from Private tabs", color = Color(0xFFF59E0B), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { if (state.active) CaptureStudioEngine.stop() else CaptureStudioEngine.start(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = if (state.active) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text(if (state.active) "Stop" else "Start Capture") }
                        OutlinedButton(
                            onClick = {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "DOM & Storage snapshot requested", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("Snapshot") }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenExport, enabled = state.totalCapturedCount > 0, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                            Text("Export")
                        }
                        OutlinedButton(onClick = onOpenSaveSession, enabled = state.totalCapturedCount > 0, shape = RoundedCornerShape(12.dp)) {
                            Text("Save")
                        }
                        OutlinedButton(onClick = onRequestReset, shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Text("Reset")
                        }
                    }
                }

                FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip("Requests", state.networkEntries.size.toString(), MaterialTheme.colorScheme.primary)
                    MetricChip("Streams", state.mediaItems.size.toString(), Color(0xFF4ADE80))
                    MetricChip("Subtitles", state.subtitleTracks.size.toString(), Color(0xFF38BDF8))
                    MetricChip("Hooks", state.hookEvents.size.toString(), Color(0xFFA78BFA))
                    MetricChip("Journey", state.journeyNodes.size.toString(), Color(0xFFF59E0B))
                    MetricChip("Selectors", state.pickedSelectors.size.toString(), Color(0xFFFB7185))
                }

                if (intel.primaryHosts.isNotEmpty() || intel.antiBotFindings.isNotEmpty()) {
                    StudioCard {
                        Text("Site Intelligence Summary", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        if (intel.primaryHosts.isNotEmpty()) Text("Hosts: ${intel.primaryHosts.joinToString(", ")}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (intel.playersDetected.isNotEmpty()) Text("Players: ${intel.playersDetected.joinToString(", ")}", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        if (intel.antiBotFindings.isNotEmpty()) Text("Anti-Bot: ${intel.antiBotFindings.joinToString(" · ")}", fontSize = 12.sp, color = Color(0xFFF59E0B), fontWeight = FontWeight.Medium)
                    }
                }

                StudioCard {
                    Text("Noise & Deduplication Preset", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CapturePreset.entries.forEach { preset ->
                            FilterChipBox(label = preset.label, selected = state.preset == preset, onClick = { CaptureStudioEngine.setPreset(preset) })
                        }
                    }
                    Text(state.preset.summary, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                StudioCard {
                    ToggleRow(
                        title = "Floating Live Pill",
                        subtitle = "Compact draggable counter & quick selector picker over pages",
                        checked = state.floatingPillEnabled,
                        onCheckedChange = { CaptureStudioEngine.setFloatingPillEnabled(it) },
                    )
                    ToggleRow(
                        title = "Anti-Trap Shield (Optional)",
                        subtitle = "Neutralizes debugger freeze loops only while recording (OFF by default)",
                        checked = state.antiTrapShieldEnabled,
                        onCheckedChange = { CaptureStudioEngine.setAntiTrapShieldEnabled(it) },
                    )
                }

                StudioCard {
                    Text("Pro Capture Modules", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CaptureModule.entries.forEach { mod ->
                            FilterChipBox(label = mod.label, selected = mod in state.enabledModules, onClick = { CaptureStudioEngine.setModuleEnabled(mod, mod !in state.enabledModules) })
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            1 -> {
                if (state.journeyNodes.isEmpty()) {
                    EmptyTabNotice("No navigation hops recorded yet. Start Capture and navigate through pages, redirects, forms, and players to map the full chain.")
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                        itemsIndexed(state.journeyNodes, key = { _, n -> n.id }) { idx, node ->
                            val badgeColor = when (node.kind) {
                                "STREAM_FOUND", "DOWNLOAD_FOUND" -> Color(0xFF4ADE80)
                                "REDIRECT" -> Color(0xFFF59E0B)
                                "IFRAME_LOAD", "POPUP" -> Color(0xFFA78BFA)
                                "FORM_SUBMIT" -> Color(0xFFFB7185)
                                else -> Color(0xFF38BDF8)
                            }
                            StudioCard(modifier = Modifier.clickable { copyToClipboard(context, "Hop URL", node.toUrl.ifBlank { node.fromUrl }) }) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("#${idx + 1}", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    StatusPill(node.kind, badgeColor)
                                    if (node.statusCode > 0) StatusPill("HTTP ${node.statusCode}", statusColorFor(node.statusCode))
                                    if (node.frameId > 0) StatusPill("Frame ${node.frameId}", Color(0xFF94A3B8))
                                }
                                if (node.fromUrl.isNotBlank()) {
                                    Text("From: ${node.fromUrl}", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (node.toUrl.isNotBlank()) {
                                    Text("To: ${node.toUrl}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (node.detail.isNotBlank()) {
                                    Text(node.detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
                Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onOpenSaveSession,
                        enabled = state.totalCapturedCount > 0,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Save Current Session to History") }
                    if (state.savedSessions.isEmpty()) {
                        EmptyTabNotice("No saved sessions yet. Tap Save Current Session to archive up to 20 site captures locally for reopening or side-by-side comparison.")
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                            items(state.savedSessions, key = { it.id }) { sav ->
                                StudioCard {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(sav.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(fmt.format(Date(sav.savedAtMs)), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("${sav.primaryHost} · ${sav.requestCount} req · ${sav.mediaCount} media · ${sav.journeyCount} hops · ${sav.selectorCount} sel", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    val actionsEnabled = state.busyActionLabel == null
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            enabled = actionsEnabled,
                                            shape = RoundedCornerShape(8.dp),
                                            onClick = {
                                                scope.launch {
                                                    val ok = CaptureStudioEngine.loadSavedSession(context, sav.id)
                                                    Toast.makeText(context, if (ok) "Loaded '${sav.title}' (paused)" else "Load failed", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                        ) { Text("Reopen", fontSize = 11.sp) }
                                        OutlinedButton(
                                            enabled = actionsEnabled,
                                            shape = RoundedCornerShape(8.dp),
                                            onClick = {
                                                scope.launch {
                                                    val diff = CaptureStudioEngine.compareWithSavedSession(context, sav.id, sav.title)
                                                    if (diff != null) onCompareResult(diff)
                                                }
                                            },
                                        ) { Text("Compare", fontSize = 11.sp) }
                                        OutlinedButton(
                                            enabled = actionsEnabled,
                                            shape = RoundedCornerShape(8.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            onClick = { scope.launch { CaptureStudioEngine.deleteSavedSession(context, sav.id) } },
                                        ) { Text("Delete", fontSize = 11.sp) }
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

// --- Section: NetworkTabWithTracerAndEndpoints ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CaptureNetworkTab(
    state: CaptureSessionState,
    onSelectEntry: (CapturedNetworkEntry) -> Unit,
) {
    val context = LocalContext.current
    var subMode by rememberSaveable { mutableIntStateOf(0) } // 0 = Requests, 1 = Value Tracer, 2 = Endpoints
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var traceQuery by remember { mutableStateOf("") }
    var traceHits by remember { mutableStateOf<List<ValueTraceHit>>(emptyList()) }
    var tracing by remember { mutableStateOf(false) }
    val filters = listOf("All", "API", "HLS/DASH", "Script", "Download", "Subtitle", "Anti-Bot", "Errors")

    LaunchedEffect(traceQuery, subMode, state.networkEntries.size, state.hookEvents.size, state.domSnapshots.size, state.cookiesByHost.size) {
        if (subMode == 1 && traceQuery.trim().length >= 2) {
            tracing = true
            try {
                traceHits = CaptureStudioEngine.traceValue(traceQuery)
            } finally {
                tracing = false
            }
        } else if (traceQuery.trim().length < 2) {
            traceHits = emptyList()
            tracing = false
        }
    }

    val filtered = remember(state.networkEntries, query, filter) {
        val q = query.trim().lowercase()
        state.networkEntries.filter { e ->
            val matchTag = when (filter) {
                "All" -> true
                "API" -> "API" in e.tags || "JSON" in e.tags
                "HLS/DASH" -> "HLS" in e.tags || "DASH" in e.tags || "Media" in e.tags
                "Script" -> "Script" in e.tags
                "Download" -> "Download" in e.tags || e.isAttachmentDownload
                "Subtitle" -> "Subtitle" in e.tags
                "Anti-Bot" -> "Anti-Bot" in e.tags || e.antiBotSignals.isNotEmpty()
                "Errors" -> e.statusCode >= 400 || e.statusCode <= 0 || e.error.isNotBlank()
                else -> true
            }
            val matchQuery = q.isEmpty() || e.url.lowercase().contains(q) || e.method.lowercase().contains(q) || e.host.lowercase().contains(q)
            matchTag && matchQuery
        }
    }

    val clusters = remember(state.networkEntries) {
        EndpointClustererAndValueTracer.clusterEndpoints(state.networkEntries)
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        SubModeSegmentedBar(
            options = listOf("Requests", "Value Tracer", "Endpoints (${clusters.size})"),
            selectedIndex = subMode,
            onSelect = { subMode = it },
        )
        Spacer(modifier = Modifier.height(8.dp))

        when (subMode) {
            0 -> {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Filter URL, host, method…", fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filters.forEach { f -> FilterChipBox(label = f, selected = filter == f, onClick = { filter = f }) }
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    EmptyTabNotice("No matching requests captured yet. Start Capture and browse your target site.")
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                        items(filtered, key = { it.id }) { entry ->
                            StudioCard(modifier = Modifier.clickable { onSelectEntry(entry) }) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        StatusPill(entry.method, MaterialTheme.colorScheme.primary)
                                        StatusPill(if (entry.statusCode > 0) entry.statusCode.toString() else "ERR", statusColorFor(entry.statusCode))
                                        if (entry.hitCount > 1) StatusPill("×${entry.hitCount}", Color(0xFF94A3B8))
                                        if (entry.isAttachmentDownload) StatusPill("ATTACHMENT", Color(0xFF4ADE80))
                                        entry.tags.take(2).forEach { t -> StatusPill(t, Color(0xFF38BDF8)) }
                                    }
                                    Text(formatByteCount(entry.bodySizeBytes), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                                }
                                Text(entry.url, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            1 -> {
                OutlinedTextField(
                    value = traceQuery,
                    onValueChange = { traceQuery = it },
                    placeholder = { Text("Trace any title, token, video ID, or URL across all data…", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (traceQuery.trim().length < 2) {
                    EmptyTabNotice("Type at least 2 characters to trace where a value appears across JSON bodies (with exact $.path), headers, cookies, storage, IndexedDB, hooks, and DOM.")
                } else if (tracing) {
                    EmptyTabNotice("Searching captured bodies, headers, hooks, and storage…")
                } else if (traceHits.isEmpty()) {
                    EmptyTabNotice("No matches found for \"$traceQuery\".")
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                        itemsIndexed(
                            items = traceHits,
                            key = { idx, hit -> "${hit.sourceKind}|${hit.location}|${hit.jsonPath}|$idx" },
                        ) { _, hit ->
                            StudioCard(modifier = Modifier.clickable {
                                val linked = hit.entryId?.let { id -> state.networkEntries.firstOrNull { it.id == id } }
                                if (linked != null) onSelectEntry(linked)
                                else copyToClipboard(context, hit.jsonPath.ifBlank { hit.sourceKind }, hit.snippet)
                            }) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    StatusPill(hit.sourceKind, Color(0xFF38BDF8))
                                    if (hit.jsonPath.isNotBlank()) StatusPill(hit.jsonPath, Color(0xFF4ADE80))
                                }
                                Text(hit.location, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                                Text(hit.snippet, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            else -> {
                if (clusters.isEmpty()) {
                    EmptyTabNotice("No parameterized API/route clusters yet.")
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                        items(clusters, key = { "${it.method}|${it.host}|${it.templatePath}" }) { c ->
                            StudioCard(modifier = Modifier.clickable {
                                state.networkEntries.firstOrNull { it.id == c.sampleEntryId }?.let(onSelectEntry)
                            }) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        StatusPill(c.method, MaterialTheme.colorScheme.primary)
                                        StatusPill("×${c.hitCount}", Color(0xFF38BDF8))
                                        c.statuses.take(2).forEach { st -> StatusPill(st.toString(), statusColorFor(st)) }
                                    }
                                    Text(c.host, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(c.templatePath, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- Section: MediaTabWithSplitPairsAndXor ---

@Composable
internal fun CaptureMediaTab(state: CaptureSessionState) {
    val context = LocalContext.current
    if (state.mediaItems.isEmpty() && state.subtitleTracks.isEmpty() && state.segmentProbes.isEmpty() && state.splitManifestPairs.isEmpty()) {
        EmptyTabNotice("No HLS/DASH manifests, split A/V pairs, subtitles, or segment probes yet.")
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 20.dp),
    ) {
        if (state.splitManifestPairs.isNotEmpty()) {
            item { Text("Split Audio + Video Stream Pairs (${state.splitManifestPairs.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            itemsIndexed(state.splitManifestPairs, key = { idx, p -> "pair_${idx}_${p.videoUrl}" }) { _, pair ->
                StudioCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusPill("SPLIT A/V", Color(0xFFA78BFA))
                        if (pair.audioLanguage.isNotBlank()) StatusPill(pair.audioLanguage.uppercase(), Color(0xFF38BDF8))
                        Text(pair.audioLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    }
                    Text("Video: ${pair.videoUrl}", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("Audio: ${pair.audioUrl}", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = { copyToClipboard(context, "Video URL", pair.videoUrl) }) { Text("Copy Video", fontSize = 11.sp) }
                        OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = { copyToClipboard(context, "Audio URL", pair.audioUrl) }) { Text("Copy Audio", fontSize = 11.sp) }
                    }
                }
            }
        }

        if (state.segmentProbes.isNotEmpty()) {
            item { Text("First-Segment Sniffer & Repeating-XOR Analyzer", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            itemsIndexed(state.segmentProbes, key = { idx, p -> "seg_${idx}_${p.url}" }) { _, probe ->
                val warn = probe.classification.contains("Disguised", true) || probe.classification.contains("Encrypted", true) || probe.derivedXorKeyHex.isNotBlank()
                StudioCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(probe.classification, if (warn) Color(0xFFF59E0B) else Color(0xFF4ADE80))
                        Text(probe.host, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(probe.notes, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                    if (probe.derivedXorKeyHex.isNotBlank()) {
                        Row(modifier = Modifier.fillMaxWidth().clickable { copyToClipboard(context, "XOR Key", probe.derivedXorKeyHex) }, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill("XOR KEY", Color(0xFF4ADE80))
                            Text("0x${probe.derivedXorKeyHex} (${probe.derivedXorAscii})", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF4ADE80))
                        }
                        Text(probe.xorNote, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Magic: ${probe.magicHex.take(28)} · Entropy: ${"%.2f".format(probe.entropy)}", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        if (state.mediaItems.isNotEmpty()) {
            item { Text("Manifests & Streams (${state.mediaItems.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            items(state.mediaItems, key = { it.id }) { m ->
                StudioCard {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(m.kind, Color(0xFF4ADE80))
                        OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = { copyToClipboard(context, "Stream URL", m.url) }) { Text("Copy URL", fontSize = 11.sp) }
                    }
                    Text(m.url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (m.referer.isNotBlank()) Text("Referer: ${m.referer}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (m.encryptionMethod.isNotBlank()) Text("Encryption: ${m.encryptionMethod} · Key: ${m.encryptionKeyUri}", fontSize = 11.sp, color = Color(0xFFF59E0B))
                    if (m.drmKeySystem.isNotBlank() || m.psshBase64.isNotBlank()) Text("DRM/EME (Read-Only): ${m.drmKeySystem} · PSSH: ${m.psshBase64.take(56)}", fontSize = 11.sp, color = Color(0xFFEF4444))
                    m.variants.take(5).forEach { v -> Text("• ${v.label} ${v.codecs}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }

        if (state.subtitleTracks.isNotEmpty()) {
            item { Text("Subtitle Tracks (${state.subtitleTracks.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            items(state.subtitleTracks, key = { it.id }) { s ->
                StudioCard(modifier = Modifier.clickable { copyToClipboard(context, "Subtitle URL", s.url) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(s.format, Color(0xFF38BDF8))
                        val langBadge = s.normalizedLang.ifBlank { s.language }
                        if (langBadge.isNotBlank()) StatusPill(langBadge.uppercase(), MaterialTheme.colorScheme.primary)
                        Text(s.label.ifBlank { s.source }, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(s.url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// --- Section: SharedTabPrimitives ---

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun StudioCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
internal fun MetricChip(label: String, value: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(value, color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp)
    }
}

@Composable
internal fun FilterChipBox(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val border = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun EmptyTabNotice(text: String) {
    Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
        Text(text = text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
}
