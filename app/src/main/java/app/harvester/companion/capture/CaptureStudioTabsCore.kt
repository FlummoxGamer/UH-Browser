package app.harvester.companion.capture

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.harvester.companion.media.UhVideoPlayerActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.launch

// --- Section: Tab1_SmartBrain ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CaptureBrainTab(
    state: CaptureSessionState,
    onOpenExport: () -> Unit,
    onOpenSaveSession: () -> Unit,
    onCompareResult: (SessionDiffSummary) -> Unit,
    onJumpToExplorer: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val brain = remember(
        state.active,
        state.networkEntries.size,
        state.mediaItems.size,
        state.subtitleTracks.size,
        state.domSnapshots.size,
        state.cookiesByHost.size,
        state.journeyNodes.size,
    ) {
        CaptureSiteBrain.analyze(context, state)
    }

    val liveGreen = Color(0xFF34D399)
    val accentCyan = Color(0xFF38BDF8)
    val amber = Color(0xFFF59E0B)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Live Session Control Deck
        item(key = "control_deck") {
            GlassCard(
                accentColor = if (state.active) liveGreen else MaterialTheme.colorScheme.primary,
                highlighted = state.active,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (state.active) liveGreen else MaterialTheme.colorScheme.onSurfaceVariant),
                            )
                            Text(
                                text = if (state.active) "Recording Live" else "Standby",
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (brain.primaryHost.isNotBlank()) brain.primaryHost else "Start capture, then browse or play media",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassActionButton(
                        label = if (state.active) "Stop" else "Start",
                        iconId = if (state.active) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_PLAY_24,
                        tint = if (state.active) MaterialTheme.colorScheme.error else liveGreen,
                        filled = true,
                        onClick = {
                            if (state.active) CaptureStudioEngine.stop()
                            else CaptureStudioEngine.start(context)
                        },
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    BrainMetricTile("Requests", "${state.networkEntries.size}", MaterialTheme.colorScheme.primary, Modifier.weight(1f)) { onJumpToExplorer("API") }
                    BrainMetricTile("Streams", "${state.mediaItems.size}", liveGreen, Modifier.weight(1f)) { onJumpToExplorer("Streams") }
                    BrainMetricTile("Subtitles", "${state.subtitleTracks.size}", accentCyan, Modifier.weight(1f)) { onJumpToExplorer("Subtitles") }
                    BrainMetricTile("Downloads", "${brain.downloadLinksCount}", amber, Modifier.weight(1f)) { onJumpToExplorer("Downloads") }
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassActionButton(
                        label = "Snapshot",
                        iconId = UhIconId.UH_IC_CAMERA_24,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            CaptureStudioEngine.triggerActiveTabSnapshot()
                            Toast.makeText(context, "DOM snapshot requested", Toast.LENGTH_SHORT).show()
                        },
                    )
                    GlassActionButton(
                        label = "Save",
                        iconId = UhIconId.UH_IC_STORAGE_24,
                        enabled = state.totalCapturedCount > 0,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenSaveSession,
                    )
                    GlassActionButton(
                        label = "Export",
                        iconId = UhIconId.UH_IC_DOWNLOADS_24,
                        tint = accentCyan,
                        enabled = state.totalCapturedCount > 0,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenExport,
                    )
                }
            }
        }

        // 2. Smart Site Brain Intelligence Card
        item(key = "smart_brain") {
            GlassCard(accentColor = accentCyan, highlighted = true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SMART SITE BRAIN",
                            color = accentCyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = brain.archetypeLabel,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    GlassBadge("${brain.progressPercent}% Ready", if (brain.progressPercent >= 80) liveGreen else accentCyan)
                }

                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { brain.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                    color = if (brain.progressPercent >= 80) liveGreen else accentCyan,
                    trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Next Step: ${brain.nextStepHint}",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )

                // Detected Stack Chips
                val stackTags = buildList {
                    brain.detectedPlayers.forEach { add("Player: $it" to liveGreen) }
                    brain.detectedCdns.forEach { add("CDN: $it" to accentCyan) }
                    brain.detectedHosters.forEach { add("Hoster: $it" to amber) }
                    brain.detectedWafs.forEach { add("WAF: $it" to MaterialTheme.colorScheme.error) }
                    if (brain.serverMirrors.size >= 2) add("${brain.serverMirrors.size} Mirrors" to MaterialTheme.colorScheme.primary)
                    if (brain.audioStreamsCount > 0) add("${brain.audioStreamsCount} Audio" to liveGreen)
                    if (brain.subtitleLanguages.isNotEmpty()) add("Subs: ${brain.subtitleLanguages.take(3).joinToString(",")}" to accentCyan)
                }
                if (stackTags.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        stackTags.take(12).forEach { (label, tint) -> GlassBadge(label, tint) }
                    }
                }

                Spacer(Modifier.height(12.dp))
                brain.checklist.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (item.collected) liveGreen.copy(alpha = 0.18f) else amber.copy(alpha = 0.18f),
                            modifier = Modifier.size(22.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (item.collected) "✓" else "→",
                                    color = if (item.collected) liveGreen else amber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = item.title,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (item.count > 0) {
                                    Text("${item.count}", color = liveGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(
                                text = if (item.collected) item.detail else item.nextStep,
                                color = if (item.collected) MaterialTheme.colorScheme.onSurfaceVariant else amber,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }

        // 3. Controls & Privacy Shield Card
        item(key = "controls_card") {
            GlassCard {
                GlassSectionLabel("Capture Controls & Privacy")
                BrainToggleRow(
                    title = "Floating Live Pill",
                    subtitle = "Show draggable HUD pill with live count & next-step hint while browsing",
                    checked = state.floatingPillEnabled,
                    onCheckedChange = { CaptureStudioEngine.setFloatingPillEnabled(it) },
                )
                BrainToggleRow(
                    title = "Privacy Shield (Default ON)",
                    subtitle = "Mask passwords, emails, login tokens & personal cookies in capture and exports",
                    checked = state.privacyShieldEnabled,
                    onCheckedChange = { CaptureStudioEngine.setPrivacyShieldEnabled(it) },
                )
                if (state.privacyShieldEnabled) {
                    BrainToggleRow(
                        title = "Strict Privacy Mode",
                        subtitle = "Also mask challenge cookies & storage values for maximum sanitization",
                        checked = state.strictPrivacyMode,
                        onCheckedChange = { CaptureStudioEngine.setStrictPrivacyMode(it) },
                    )
                }
                BrainToggleRow(
                    title = "Anti-Trap Shield",
                    subtitle = "Neutralize debugger loops and anti-inspection traps on pages",
                    checked = state.antiTrapShieldEnabled,
                    onCheckedChange = { CaptureStudioEngine.setAntiTrapShieldEnabled(it) },
                )
                Spacer(Modifier.height(8.dp))
                Text("Capture Filter", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapturePreset.entries.forEach { preset ->
                        GlassFilterChip(
                            label = preset.label.substringBefore(" "),
                            selected = state.preset == preset,
                            onClick = { CaptureStudioEngine.setPreset(preset) },
                        )
                    }
                }
            }
        }

        // 4. Saved Sessions Archive
        if (state.savedSessions.isNotEmpty()) {
            item(key = "saved_header") {
                GlassSectionLabel("Saved Sessions", "${state.savedSessions.size} archived")
            }
            items(state.savedSessions, key = { it.id }) { saved ->
                GlassCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(saved.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${saved.requestCount} req · ${saved.mediaCount} streams · ${saved.selectorCount} selectors", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        }
                        GlassFilterChip(
                            label = "Open",
                            selected = true,
                            onClick = {
                                scope.launch {
                                    val ok = CaptureStudioEngine.loadSavedSession(context, saved.id)
                                    Toast.makeText(context, if (ok) "Session loaded" else "Could not open session", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        Spacer(Modifier.width(6.dp))
                        GlassFilterChip(
                            label = "Diff",
                            selected = false,
                            onClick = {
                                scope.launch {
                                    CaptureStudioEngine.compareWithSavedSession(context, saved.id, saved.title)?.let(onCompareResult)
                                }
                            },
                        )
                        IconButton(
                            onClick = { scope.launch { CaptureStudioEngine.deleteSavedSession(context, saved.id) } },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(uhIconPainter(UhIconId.UH_IC_DELETE_24), contentDescription = "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrainMetricTile(label: String, value: String, tint: Color, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = tint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
        modifier = modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, color = tint, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun BrainToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// --- Section: Tab2_UnifiedExplorer ---

@Composable
fun CaptureExplorerTab(
    state: CaptureSessionState,
    initialCategory: String,
    onSelectEntry: (CapturedNetworkEntry) -> Unit,
    onOpenCodeViewer: (title: String, subtitle: String, content: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var category by remember(initialCategory) { mutableStateOf(initialCategory.ifBlank { "All" }) }
    var deepHits by remember { mutableStateOf<List<ValueTraceHit>>(emptyList()) }
    var searchingDeep by remember { mutableStateOf(false) }

    val categories = listOf("All", "Streams", "Subtitles", "Downloads", "API", "CDN", "Storage", "Scripts", "DOM", "Journey")
    val q = query.trim().lowercase()
    val redact = state.privacyShieldEnabled
    val strict = state.strictPrivacyMode

    val downloads = remember(state.networkEntries.size, state.domSnapshots.size) {
        val seen = LinkedHashMap<String, Triple<String, String, String>>()
        state.networkEntries.filter { "Download" in it.tags || it.isAttachmentDownload }.forEach { e ->
            seen.putIfAbsent(e.url, Triple("Network", e.contentDisposition.ifBlank { e.host }, e.url))
        }
        state.domSnapshots.forEach { snap ->
            snap.classifiedDownloads.forEach { d ->
                seen.putIfAbsent(d.href, Triple(d.category, d.text.ifBlank { d.category }, d.href))
            }
        }
        seen.values.toList()
    }

    val filteredMedia = remember(state.mediaItems, q) {
        state.mediaItems.filter { q.isEmpty() || it.url.lowercase().contains(q) || it.host.lowercase().contains(q) || it.kind.lowercase().contains(q) }
    }
    val filteredSubs = remember(state.subtitleTracks, q) {
        state.subtitleTracks.filter { q.isEmpty() || it.url.lowercase().contains(q) || it.language.lowercase().contains(q) || it.normalizedLang.lowercase().contains(q) || it.label.lowercase().contains(q) }
    }
    val filteredDownloads = remember(downloads, q) {
        downloads.filter { q.isEmpty() || it.first.lowercase().contains(q) || it.second.lowercase().contains(q) || it.third.lowercase().contains(q) }
    }
    val filteredApis = remember(state.networkEntries, q) {
        state.networkEntries.filter { "API" in it.tags && (q.isEmpty() || it.url.lowercase().contains(q) || it.host.lowercase().contains(q)) }
    }
    val filteredCdn = remember(state.networkEntries, q) {
        state.networkEntries.filter { e ->
            val u = e.url.lowercase()
            val isCdn = u.contains("cdn") || u.contains("cloudfront") || u.contains("akamai") || u.contains("fastly") || u.contains("b-cdn") || e.resHeaders.keys.any { it.equals("cf-ray", true) }
            isCdn && (q.isEmpty() || u.contains(q) || e.host.lowercase().contains(q))
        }
    }
    val filteredScripts = remember(state.networkEntries, q) {
        state.networkEntries.filter { "Script" in it.tags && (q.isEmpty() || it.url.lowercase().contains(q) || it.host.lowercase().contains(q)) }
    }
    val allCookies = remember(state.cookiesByHost, q) {
        state.cookiesByHost.values.flatten().filter { q.isEmpty() || it.name.lowercase().contains(q) || it.domain.lowercase().contains(q) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Instant Global Search + Deep Body Trace Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; if (it.isBlank()) deepHits = emptyList() },
                placeholder = { Text("Search streams, APIs, tokens, headers…", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f),
            )
            GlassActionButton(
                label = if (searchingDeep) "…" else "Deep",
                iconId = UhIconId.UH_IC_SEARCH_24,
                enabled = query.trim().length >= 3 && !searchingDeep,
                onClick = {
                    searchingDeep = true
                    scope.launch {
                        deepHits = CaptureStudioEngine.traceValue(query.trim())
                        searchingDeep = false
                        if (deepHits.isEmpty()) Toast.makeText(context, "No deep body matches", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }

        // Category Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            categories.forEach { cat ->
                GlassFilterChip(label = cat, selected = category == cat, onClick = { category = cat })
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (deepHits.isNotEmpty()) {
                item(key = "deep_hits_hdr") { GlassSectionLabel("Deep Body & JSON Matches", "${deepHits.size} hits") }
                items(deepHits.take(20), key = { "${it.sourceKind}_${it.location}_${it.jsonPath}_${it.snippet.hashCode()}" }) { hit ->
                    GlassCard(accentColor = Color(0xFF38BDF8), highlighted = true) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            GlassBadge(hit.sourceKind, Color(0xFF38BDF8))
                            if (hit.jsonPath.isNotBlank()) GlassBadge(hit.jsonPath, Color(0xFF34D399))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(hit.location, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(CapturePrivacyShield.sanitizeText(hit.snippet, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (category == "All" || category == "Streams") {
                if (filteredMedia.isNotEmpty()) {
                    item(key = "sec_streams") { GlassSectionLabel("Video & Audio Streams", "${filteredMedia.size}") }
                    items(filteredMedia, key = { "stream_${it.id}_${it.url}" }) { media ->
                        GlassCard(accentColor = Color(0xFF34D399)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlassBadge(media.kind, Color(0xFF34D399))
                                Text(media.host, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (media.variants.isNotEmpty()) GlassBadge("${media.variants.size} qualities", Color(0xFF38BDF8))
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(CapturePrivacyShield.sanitizeUrl(media.url, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassActionButton(
                                    label = "Play",
                                    iconId = UhIconId.UH_IC_PLAY_24,
                                    tint = Color(0xFF34D399),
                                    filled = true,
                                    onClick = {
                                        val hdrs = buildMap {
                                            if (media.referer.isNotBlank()) put("Referer", media.referer)
                                            if (media.origin.isNotBlank()) put("Origin", media.origin)
                                        }
                                        UhVideoPlayerActivity.launch(
                                            context = context,
                                            streamUrl = media.url,
                                            title = media.host,
                                            headers = hdrs,
                                            subtitleUrls = state.subtitleTracks.map { it.url }.take(8),
                                        )
                                    },
                                )
                                GlassActionButton(label = "Copy", iconId = UhIconId.UH_IC_COPY_24, onClick = { copyCaptureText(context, "Stream URL", media.url) })
                                if (!media.manifestBlobId.isNullOrBlank()) {
                                    GlassActionButton(
                                        label = "Manifest",
                                        iconId = UhIconId.IC_CODE,
                                        onClick = {
                                            scope.launch {
                                                val txt = CaptureStudioEngine.readBlobUtf8Async(media.manifestBlobId, 80_000)
                                                onOpenCodeViewer("${media.kind} Manifest", media.url, txt)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (category == "All" || category == "Subtitles") {
                if (filteredSubs.isNotEmpty()) {
                    item(key = "sec_subs") { GlassSectionLabel("Subtitle Tracks", "${filteredSubs.size}") }
                    items(filteredSubs, key = { "sub_${it.id}_${it.url}" }) { sub ->
                        GlassCard(accentColor = Color(0xFF38BDF8)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlassBadge(sub.format, Color(0xFF38BDF8))
                                GlassBadge(sub.normalizedLang.ifBlank { sub.language }.ifBlank { "auto" }, MaterialTheme.colorScheme.primary)
                                Text(sub.label.ifBlank { sub.source }, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(CapturePrivacyShield.sanitizeUrl(sub.url, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassActionButton(label = "Copy URL", iconId = UhIconId.UH_IC_COPY_24, onClick = { copyCaptureText(context, "Subtitle URL", sub.url) })
                                if (!sub.blobId.isNullOrBlank()) {
                                    GlassActionButton(
                                        label = "View Text",
                                        iconId = UhIconId.IC_CODE,
                                        onClick = {
                                            scope.launch {
                                                val txt = CaptureStudioEngine.readBlobUtf8Async(sub.blobId, 80_000)
                                                onOpenCodeViewer("Subtitle (${sub.format})", sub.url, txt)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (category == "All" || category == "Downloads") {
                if (filteredDownloads.isNotEmpty()) {
                    item(key = "sec_dl") { GlassSectionLabel("Download & Hoster Links", "${filteredDownloads.size}") }
                    items(filteredDownloads, key = { "dl_${it.third}" }) { (cat, label, url) ->
                        GlassCard(accentColor = Color(0xFFF59E0B)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassBadge(cat, Color(0xFFF59E0B))
                                Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(CapturePrivacyShield.sanitizeUrl(url, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassActionButton(label = "Copy", iconId = UhIconId.UH_IC_COPY_24, onClick = { copyCaptureText(context, "Download Link", url) })
                                GlassActionButton(
                                    label = "Share",
                                    iconId = UhIconId.UH_IC_SHARE_24,
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, url)
                                            }, "Share Link"))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (category == "All" || category == "API") {
                if (filteredApis.isNotEmpty()) {
                    item(key = "sec_api") { GlassSectionLabel("API Endpoints", "${filteredApis.size}") }
                    items(filteredApis.take(if (category == "All") 12 else 60), key = { "api_${it.id}" }) { entry ->
                        CompactEntryCard(entry, redact, strict, onClick = { onSelectEntry(entry) })
                    }
                }
            }

            if (category == "CDN") {
                item(key = "sec_cdn") { GlassSectionLabel("CDN & Edge Requests", "${filteredCdn.size}") }
                items(filteredCdn.take(60), key = { "cdn_${it.id}" }) { entry ->
                    CompactEntryCard(entry, redact, strict, onClick = { onSelectEntry(entry) })
                }
            }

            if (category == "Scripts") {
                item(key = "sec_scripts") { GlassSectionLabel("Captured Scripts", "${filteredScripts.size}") }
                items(filteredScripts.take(50), key = { "js_${it.id}" }) { entry ->
                    CompactEntryCard(entry, redact, strict, onClick = { onSelectEntry(entry) })
                }
            }

            if (category == "Storage") {
                item(key = "sec_cookies") { GlassSectionLabel("Cookies (${allCookies.size})") }
                items(allCookies.take(60), key = { "ck_${it.domain}_${it.name}" }) { ck ->
                    val masked = CapturePrivacyShield.maskCookieValue(ck.name, ck.value, redact, strict)
                    GlassCard(onClick = { copyCaptureText(context, ck.name, masked) }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(ck.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (CapturePrivacyShield.isChallengeCookie(ck.name)) GlassBadge("Challenge", Color(0xFF34D399))
                            else if (CapturePrivacyShield.isPersonalCookie(ck.name)) GlassBadge("Masked", Color(0xFFF59E0B))
                        }
                        Text("${ck.domain} • ${masked.take(64)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (category == "DOM") {
                item(key = "sec_dom") { GlassSectionLabel("DOM Snapshots", "${state.domSnapshots.size}") }
                items(state.domSnapshots, key = { it.id }) { snap ->
                    GlassCard {
                        Text(snap.title.ifBlank { snap.url }, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${snap.iframeUrls.size} iframes · ${snap.forms.size} forms · ${snap.localStorage.size} localStorage keys", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        if (snap.iframeUrls.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            snap.iframeUrls.take(4).forEach { ifr ->
                                Text("iframe -> $ifr", color = Color(0xFF38BDF8), fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            if (category == "Journey") {
                item(key = "sec_journey") { GlassSectionLabel("Navigation Journey", "${state.journeyNodes.size} hops") }
                items(state.journeyNodes.reversed().take(60), key = { it.id }) { node ->
                    GlassCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassBadge(node.kind, MaterialTheme.colorScheme.primary)
                            Text(node.detail.ifBlank { "HTTP ${node.statusCode}" }, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(CapturePrivacyShield.sanitizeUrl(node.toUrl.ifBlank { node.fromUrl }, redact, strict), color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (state.totalCapturedCount == 0) {
                item(key = "empty_explorer") {
                    GlassCard {
                        Text("Nothing captured yet", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text("Start capture in the Brain tab, browse a site or play a video, and every stream, subtitle, API, download & cookie will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactEntryCard(
    entry: CapturedNetworkEntry,
    redact: Boolean,
    strict: Boolean,
    onClick: () -> Unit,
) {
    val statusColor = when {
        entry.statusCode in 200..299 -> Color(0xFF34D399)
        entry.statusCode in 300..399 -> Color(0xFF38BDF8)
        entry.statusCode >= 400 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    GlassCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassBadge(entry.method, MaterialTheme.colorScheme.primary)
            GlassBadge(if (entry.statusCode > 0) "${entry.statusCode}" else "…", statusColor)
            Text(entry.host, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (entry.hitCount > 1) GlassBadge("${entry.hitCount}x", Color(0xFF38BDF8))
            Text("${entry.durationMs}ms", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = CapturePrivacyShield.sanitizeUrl(entry.url, redact, strict),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (entry.tags.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                entry.tags.take(4).forEach { tag -> GlassBadge(tag, MaterialTheme.colorScheme.secondary) }
            }
        }
    }
}
