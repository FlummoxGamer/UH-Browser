package app.harvester.companion.capture

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

// --- Section: Tab3_Network ---

@Composable
fun CaptureNetworkTab(
    state: CaptureSessionState,
    onSelectEntry: (CapturedNetworkEntry) -> Unit,
) {
    val palette = rememberCapturePalette()
    var search by remember { mutableStateOf("") }
    var selectedTag by remember { mutableStateOf("All") }
    var hostFilter by remember { mutableStateOf("") }
    var clusterMode by remember { mutableStateOf(false) }

    val filters = listOf("All", "API", "HLS", "DASH", "Media", "Subtitle", "Download", "Script", "Anti-Bot", "Errors")
    val q = search.trim().lowercase()
    val hf = hostFilter.trim().lowercase()
    val redact = state.privacyShieldEnabled
    val strict = state.strictPrivacyMode

    val filteredEntries = remember(state.networkEntries, q, selectedTag, hf) {
        state.networkEntries.filter { e ->
            val tagOk = when (selectedTag) {
                "All" -> true
                "Errors" -> e.statusCode >= 400 || e.error.isNotBlank()
                else -> selectedTag in e.tags
            }
            val hostOk = hf.isEmpty() || e.host.lowercase() == hf
            val qOk = q.isEmpty() || e.url.lowercase().contains(q) || e.host.lowercase().contains(q) || e.method.lowercase().contains(q)
            tagOk && hostOk && qOk
        }
    }

    val clusters = remember(filteredEntries, clusterMode) {
        if (clusterMode) EndpointClustererAndValueTracer.clusterEndpoints(filteredEntries) else emptyList()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Filter requests by URL, host, method…", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f),
            )
            GlassFilterChip(
                label = if (clusterMode) "Grouped" else "Stream",
                selected = clusterMode,
                onClick = { clusterMode = !clusterMode },
            )
        }

        if (hostFilter.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassBadge("Host: $hostFilter", palette.cyan)
                GlassMicroChip(
                    label = "Clear Host",
                    iconId = UhIconId.UH_IC_CLOSE_24,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = { hostFilter = "" },
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            filters.forEach { tag ->
                GlassFilterChip(label = tag, selected = selectedTag == tag, onClick = { selectedTag = tag })
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (clusterMode) {
                items(clusters, key = { "${it.method}_${it.host}_${it.templatePath}" }) { c ->
                    GlassCard(
                        accentColor = palette.cyan,
                        onClick = {
                            state.networkEntries.firstOrNull { it.id == c.sampleEntryId }?.let(onSelectEntry)
                        },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            GlassBadge(c.method, palette.primary)
                            GlassBadge("${c.hitCount}x", palette.cyan)
                            Text(c.host, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("HTTP ${c.statuses.joinToString("/")}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(c.templatePath, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(6.dp))
                        GlassMicroChip(
                            label = "Filter Host",
                            iconId = UhIconId.UH_IC_CAPTURE_DEEP_SCAN_24,
                            tint = palette.primary,
                            onClick = {
                                hostFilter = c.host
                                clusterMode = false
                            },
                        )
                    }
                }
            } else if (filteredEntries.isEmpty()) {
                item(key = "net_empty") {
                    GlassCard {
                        Text("No matching network requests", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text("Browse or trigger playback while Capture Studio is active.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            } else {
                items(filteredEntries, key = { it.id }) { entry ->
                    CompactEntryCard(
                        entry = entry,
                        redact = redact,
                        strict = strict,
                        onFilterHost = { host -> hostFilter = host },
                        onClick = { onSelectEntry(entry) },
                    )
                }
            }
        }
    }
}

// --- Section: Tab4_Lab ---

@Composable
fun CaptureLabTab(
    state: CaptureSessionState,
    onOpenUnpacker: (blobId: String, title: String) -> Unit,
    onOpenSourceMap: (CapturedSourceMap) -> Unit,
    onOpenCustomReplay: (CustomReplayRequest) -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    var subTool by remember { mutableIntStateOf(0) }
    val subTools = listOf("Replay", "Unpacker", "Selectors", "Probes & Hooks")

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            subTools.forEachIndexed { idx, label ->
                GlassFilterChip(label = label, selected = subTool == idx, onClick = { subTool = idx })
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (subTool) {
                0 -> {
                    item(key = "lab_custom_replay") {
                        GlassCard(accentColor = palette.primary, highlighted = true) {
                            Text("Editable Request Replay", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text("Edit method, headers, or body and test directly with OkHttp to verify if requests work outside the browser.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            Spacer(Modifier.height(10.dp))
                            GlassActionButton(
                                label = "New Custom Request",
                                iconId = UhIconId.UH_IC_CAPTURE_REPLAY_24,
                                tint = palette.primary,
                                filled = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onOpenCustomReplay(CustomReplayRequest()) },
                            )
                        }
                    }
                    val replayCandidates = state.networkEntries.filter { "API" in it.tags || "HLS" in it.tags || "DASH" in it.tags }.take(20)
                    if (replayCandidates.isNotEmpty()) {
                        item(key = "lab_replay_hdr") { GlassSectionLabel("Quick Replay Diagnostics", "${replayCandidates.size} targets") }
                        items(replayCandidates, key = { "rep_${it.id}" }) { entry ->
                            val diag = state.replayResults[entry.id]
                            GlassCard(accentColor = palette.cyan) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    GlassBadge(entry.method, palette.primary)
                                    Text(entry.host, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(entry.url, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (diag != null) {
                                    Spacer(Modifier.height(6.dp))
                                    Text("Verdict: ${diag.verdict} (Browser ${diag.browserStatus} vs OkHttp ${diag.okHttpStatus})", color = palette.live, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GlassActionButton(
                                        label = "Test Replay",
                                        iconId = UhIconId.UH_IC_CAPTURE_REPLAY_24,
                                        tint = palette.cyan,
                                        modifier = Modifier.weight(1f),
                                        onClick = { CaptureStudioEngine.runReplayComparison(entry.id, detectMinimalHeaders = false) },
                                    )
                                    GlassActionButton(
                                        label = "Edit",
                                        iconId = UhIconId.UH_IC_CAPTURE_LAB_24,
                                        tint = palette.primary,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            onOpenCustomReplay(
                                                CustomReplayRequest(
                                                    method = entry.method,
                                                    url = entry.url,
                                                    headersText = entry.reqHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" },
                                                    body = entry.reqBodyPreview,
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                1 -> {
                    val scripts = state.networkEntries.filter { "Script" in it.tags && !it.bodyBlobId.isNullOrBlank() }.distinctBy { it.url }
                    item(key = "lab_js_hdr") { GlassSectionLabel("Offline JS Unpacker & Formatter", "${scripts.size} scripts") }
                    if (scripts.isEmpty()) {
                        item(key = "lab_js_empty") {
                            GlassCard { Text("No script bodies captured yet. Browse with Capture Studio active.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) }
                        }
                    } else {
                        items(scripts.take(30), key = { "unp_${it.id}" }) { script ->
                            val unpacked = script.bodyBlobId?.let { state.deobfuscatedByBlob[it] }
                            GlassCard(accentColor = palette.cyan) {
                                Text(script.url.substringBefore('?').substringAfterLast('/').ifBlank { script.host }, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${script.host} · ${script.bodySizeBytes}B" + if (unpacked != null) " · Unpacked (${unpacked.stages.size} stages)" else "", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                Spacer(Modifier.height(8.dp))
                                GlassActionButton(
                                    label = if (unpacked != null) "View Unpacked Code" else "Unpack & Format",
                                    iconId = UhIconId.UH_IC_CAPTURE_UNPACK_24,
                                    tint = palette.cyan,
                                    onClick = {
                                        script.bodyBlobId?.let { bid ->
                                            onOpenUnpacker(bid, script.url.substringBefore('?').substringAfterLast('/').ifBlank { script.host })
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (state.sourceMapsByUrl.isNotEmpty()) {
                        item(key = "lab_sm_hdr") { GlassSectionLabel("Source Maps", "${state.sourceMapsByUrl.size}") }
                        items(state.sourceMapsByUrl.values.toList(), key = { "sm_${it.scriptUrl}" }) { sm ->
                            GlassCard(accentColor = palette.violet, onClick = { onOpenSourceMap(sm) }) {
                                Text(sm.scriptUrl.substringAfterLast('/'), color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${sm.sizeBytes}B · Tap to inspect", color = palette.cyan, fontSize = 11.sp)
                            }
                        }
                    }
                }
                2 -> {
                    item(key = "lab_picker") {
                        GlassCard(accentColor = palette.cyan, highlighted = true) {
                            Text("Tap-to-Pick CSS Selector Workbench", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text("Launch the visual element picker on the active browser tab to generate clean CSS selectors for titles, buttons, episodes, or links.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            Spacer(Modifier.height(10.dp))
                            GlassActionButton(
                                label = "Start Element Picker",
                                iconId = UhIconId.UH_IC_CAPTURE_PICKER_24,
                                tint = palette.cyan,
                                filled = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    CaptureStudioEngine.startSelectorPicker()
                                    Toast.makeText(context, "Switch to browser tab and tap an element", Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                    items(state.pickedSelectors, key = { it.id }) { sel ->
                        GlassCard(accentColor = palette.primary) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                GlassBadge(sel.role, palette.cyan)
                                Spacer(Modifier.weight(1f))
                                Text("${sel.matchCount} matches", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                IconButton(onClick = { copyCaptureText(context, "CSS", sel.cssSelector) }, modifier = Modifier.size(38.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_COPY_24), contentDescription = "Copy", tint = palette.primary, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { CaptureStudioEngine.removePickedSelector(sel.id) }, modifier = Modifier.size(38.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_DELETE_24), contentDescription = "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                }
                            }
                            Text(sel.cssSelector, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                            if (sel.sampleText.isNotBlank()) {
                                Text("Sample: ${sel.sampleText.take(80)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                else -> {
                    if (state.segmentProbes.isNotEmpty()) {
                        item(key = "lab_probe_hdr") { GlassSectionLabel("Segment & XOR Probes", "${state.segmentProbes.size}") }
                        items(state.segmentProbes, key = { "prb_${it.url}" }) { probe ->
                            GlassCard(accentColor = palette.amber) {
                                Text("${probe.host} — ${probe.classification}", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text("Magic: ${probe.magicHex} · Entropy: ${"%.2f".format(probe.entropy)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                if (probe.derivedXorKeyHex.isNotBlank()) {
                                    Text("Derived XOR Key: ${probe.derivedXorKeyHex} (${probe.derivedXorAscii})", color = palette.live, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                    item(key = "lab_hooks_hdr") { GlassSectionLabel("Runtime Hooks (Crypto, WASM, WS, Decode)", "${state.hookEvents.size}") }
                    if (state.hookEvents.isEmpty()) {
                        item(key = "lab_hooks_empty") {
                            GlassCard { Text("No runtime hooks recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) }
                        }
                    } else {
                        items(state.hookEvents.take(50), key = { it.id }) { hook ->
                            GlassCard(accentColor = palette.violet) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GlassBadge(hook.category, palette.violet)
                                    Text(hook.summary, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = CapturePrivacyShield.sanitizeText(hook.preview, state.privacyShieldEnabled, state.strictPrivacyMode).take(220),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
