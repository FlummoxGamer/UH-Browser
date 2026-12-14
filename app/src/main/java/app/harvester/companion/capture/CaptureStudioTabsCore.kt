package app.harvester.companion.capture

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val palette = rememberCapturePalette()
    val scope = rememberCoroutineScope()
    val vpnPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            CaptureStudioEngine.startVpnMitm(context)
        } else {
            Toast.makeText(context, "VPN permission declined", Toast.LENGTH_SHORT).show()
        }
    }
    val caInstallLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        CaptureStudioEngine.refreshMitmTrustStatus(context)
    }

    fun toggleVpnMitm(enable: Boolean) {
        if (!enable) {
            CaptureStudioEngine.stopVpnMitm(context)
            return
        }
        val prep = runCatching { VpnService.prepare(context) }.getOrNull()
        if (prep != null) {
            vpnPermLauncher.launch(prep)
        } else {
            CaptureStudioEngine.startVpnMitm(context)
        }
    }

    val brain = remember(
        state.sessionId,
        state.active,
        state.networkEntries.size,
        state.mediaItems.size,
        state.subtitleTracks.size,
        state.domSnapshots.size,
        state.cookiesByHost.size,
        state.journeyNodes.size,
        state.hookEvents.size,
        state.pickedSelectors.size,
    ) {
        CaptureSiteBrain.analyze(context, state)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Live Session Control Deck
        item(key = "control_deck") {
            GlassCard(
                accentColor = if (state.active) palette.live else palette.primary,
                highlighted = true,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SciFiSignalRing(
                        active = state.active,
                        accent = palette.live,
                        size = 28.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.active) "Recording Live" else "Standby Mode",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (brain.primaryHost.isNotBlank()) brain.primaryHost else "Start capture, then browse or play media",
                            color = if (state.active) palette.live else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassActionButton(
                        label = if (state.active) "Stop" else "Start",
                        iconId = if (state.active) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_CAPTURE_RADAR_24,
                        tint = if (state.active) palette.error else palette.live,
                        filled = true,
                        onClick = {
                            if (state.active) CaptureStudioEngine.stop()
                            else CaptureStudioEngine.start(context)
                        },
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    BrainMetricTile("Requests", "${state.networkEntries.size}", palette.primary, Modifier.weight(1f)) { onJumpToExplorer("API") }
                    BrainMetricTile("Streams", "${state.mediaItems.size}", palette.live, Modifier.weight(1f)) { onJumpToExplorer("Streams") }
                    BrainMetricTile("Subtitles", "${state.subtitleTracks.size}", palette.cyan, Modifier.weight(1f)) { onJumpToExplorer("Subtitles") }
                    BrainMetricTile("Downloads", "${brain.downloadLinksCount}", palette.amber, Modifier.weight(1f)) { onJumpToExplorer("Downloads") }
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassActionButton(
                        label = "Snapshot",
                        iconId = UhIconId.UH_IC_CAPTURE_SNAPSHOT_24,
                        tint = palette.primary,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            CaptureStudioEngine.triggerActiveTabSnapshot()
                            Toast.makeText(context, "DOM snapshot requested", Toast.LENGTH_SHORT).show()
                        },
                    )
                    GlassActionButton(
                        label = "Save",
                        iconId = UhIconId.UH_IC_CAPTURE_SAVE_24,
                        tint = palette.violet,
                        enabled = state.totalCapturedCount > 0,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenSaveSession,
                    )
                    GlassActionButton(
                        label = "Export",
                        iconId = UhIconId.UH_IC_CAPTURE_EXPORT_24,
                        tint = palette.cyan,
                        enabled = state.totalCapturedCount > 0,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenExport,
                    )
                }
            }
        }

        // 2. Smart Site Brain Intelligence Card with Interactive Checklist
        item(key = "smart_brain") {
            GlassCard(accentColor = palette.cyan, highlighted = true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_BRAIN_24),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SMART SITE BRAIN",
                            color = palette.cyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                        Text(
                            text = brain.archetypeLabel,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassBadge("${brain.progressPercent}% Ready", if (brain.progressPercent >= 80) palette.live else palette.cyan)
                }

                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { brain.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                    color = if (brain.progressPercent >= 80) palette.live else palette.cyan,
                    trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Next: ${brain.nextStepHint}",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    if (brain.progressPercent >= 80 && state.totalCapturedCount > 0) {
                        GlassMicroChip(
                            label = "Export",
                            iconId = UhIconId.UH_IC_CAPTURE_EXPORT_24,
                            tint = palette.live,
                            filled = true,
                            onClick = onOpenExport,
                        )
                    }
                }

                // Detected Stack Badges
                val stackTags = buildList {
                    brain.detectedPlayers.forEach { add("Player: $it" to palette.live) }
                    brain.detectedCdns.forEach { add("CDN: $it" to palette.cyan) }
                    brain.detectedHosters.forEach { add("Hoster: $it" to palette.amber) }
                    brain.detectedWafs.forEach { add("WAF: $it" to palette.error) }
                    if (brain.serverMirrors.size >= 2) add("${brain.serverMirrors.size} Mirrors" to palette.primary)
                    if (brain.audioStreamsCount > 0) add("${brain.audioStreamsCount} Audio" to palette.live)
                    if (brain.subtitleLanguages.isNotEmpty()) add("Subs: ${brain.subtitleLanguages.take(3).joinToString(",")}" to palette.cyan)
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

                // Interactive Checklist (Missing actions shown first)
                Spacer(Modifier.height(12.dp))
                GlassSectionLabel(
                    title = if (brain.missingCount > 0) "Missing Actions (${brain.missingCount})" else "All Actions Captured",
                    trailing = "${brain.collectedCount}/${brain.totalCount}",
                )
                brain.checklist.forEach { item ->
                    val actionSpec: Triple<String, Int, () -> Unit> = when (item.id) {
                        "streams" -> if (item.collected) {
                            Triple("Streams", UhIconId.UH_IC_CAPTURE_EXPLORER_24) { onJumpToExplorer("Streams") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "Press Play on site, then Snapshot", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "home_landing", "detail_page" -> if (item.collected) {
                            Triple("DOM", UhIconId.UH_IC_CAPTURE_EXPLORER_24) { onJumpToExplorer("DOM") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "Visit page and tap Snapshot", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "search_used", "pagination_scroll", "redirects" -> if (item.collected) {
                            Triple("Journey", UhIconId.UH_IC_CAPTURE_EXPLORER_24) { onJumpToExplorer("Journey") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "Trigger action on site, then check Journey", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "subtitles" -> if (item.collected) {
                            Triple("View", UhIconId.UH_IC_CAPTURE_SUBTITLES_24) { onJumpToExplorer("Subtitles") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "Scanning page for subtitle tracks", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "downloads" -> if (item.collected) {
                            Triple("Links", UhIconId.UH_IC_CAPTURE_EXPLORER_24) { onJumpToExplorer("Downloads") }
                        } else {
                            Triple("Target", UhIconId.UH_IC_CAPTURE_PICKER_24) {
                                CaptureStudioEngine.startSelectorPicker()
                                Toast.makeText(context, "Switch to tab and tap download button", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "servers", "audio" -> if (item.collected) {
                            Triple("Explore", UhIconId.UH_IC_CAPTURE_EXPLORER_24) { onJumpToExplorer("Streams") }
                        } else {
                            Triple("Target", UhIconId.UH_IC_CAPTURE_PICKER_24) {
                                CaptureStudioEngine.startSelectorPicker()
                                Toast.makeText(context, "Tap server or mirror switcher on page", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "apis" -> if (item.collected) {
                            Triple("APIs", UhIconId.UH_IC_CAPTURE_NETWORK_24) { onJumpToExplorer("API") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "DOM snapshot requested", Toast.LENGTH_SHORT).show()
                            }
                        }
                        "auth_waf" -> if (item.collected) {
                            Triple("Storage", UhIconId.UH_IC_CAPTURE_PRIVACY_24) { onJumpToExplorer("Storage") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                            }
                        }
                        else -> if (item.collected) {
                            Triple("DOM", UhIconId.UH_IC_CAPTURE_EXPLORER_24) { onJumpToExplorer("DOM") }
                        } else {
                            Triple("Snapshot", UhIconId.UH_IC_CAPTURE_SNAPSHOT_24) {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "DOM snapshot requested", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (item.collected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(
                                1.dp,
                                if (item.collected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier.size(22.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (item.collected) "✓" else "→",
                                    color = if (item.collected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    text = item.title,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (item.count > 0) {
                                    Text("${item.count}", color = palette.live, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(
                                text = if (item.collected) item.detail else item.nextStep,
                                color = if (item.collected) MaterialTheme.colorScheme.onSurfaceVariant else palette.amber,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        GlassMicroChip(
                            label = actionSpec.first,
                            iconId = actionSpec.second,
                            tint = if (item.collected) palette.live else palette.primary,
                            onClick = actionSpec.third,
                        )
                    }
                }
            }
        }

        // 3. Controls & Shields Card
        item(key = "controls_card") {
            GlassCard(accentColor = palette.primary) {
                GlassSectionLabel("Capture Controls & Shields")
                GlassSwitchRow(
                    title = "Floating Live Pill",
                    subtitle = "Draggable mini-HUD with live telemetry & next-step hint",
                    iconId = UhIconId.UH_IC_CAPTURE_PILL_24,
                    accent = palette.cyan,
                    checked = state.floatingPillEnabled,
                    onCheckedChange = { CaptureStudioEngine.setFloatingPillEnabled(it) },
                )
                GlassSwitchRow(
                    title = "Privacy Shield",
                    subtitle = "Mask passwords, emails, login tokens & personal cookies",
                    iconId = UhIconId.UH_IC_CAPTURE_PRIVACY_24,
                    accent = palette.live,
                    checked = state.privacyShieldEnabled,
                    onCheckedChange = { CaptureStudioEngine.setPrivacyShieldEnabled(it) },
                )
                if (state.privacyShieldEnabled) {
                    GlassSwitchRow(
                        title = "Strict Privacy Mode",
                        subtitle = "Also mask challenge cookies & storage values",
                        iconId = UhIconId.UH_IC_SHIELD_LOCK_24,
                        accent = palette.amber,
                        checked = state.strictPrivacyMode,
                        onCheckedChange = { CaptureStudioEngine.setStrictPrivacyMode(it) },
                    )
                }
                GlassSwitchRow(
                    title = "Anti-Trap Shield",
                    subtitle = "Neutralize debugger loops and anti-inspection traps",
                    iconId = UhIconId.UH_IC_CAPTURE_ANTITRAP_24,
                    accent = palette.violet,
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

        // 3b. Switchable Deep Packet Capture (Local VPN MITM)
        item(key = "vpn_mitm_card") {
            val isMitmOn = state.mitmEnabled || state.mitmStatus == CaptureMitmStatus.ACTIVE || state.mitmStatus == CaptureMitmStatus.STARTING
            GlassCard(
                accentColor = if (isMitmOn) palette.live else if (state.mitmRecommendedReason != null) palette.amber else palette.cyan,
                highlighted = isMitmOn || state.mitmRecommendedReason != null,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassSectionLabel("Deep Capture · Local VPN MITM", if (isMitmOn) "ACTIVE" else "STANDBY")
                }
                if (!isMitmOn && state.mitmRecommendedReason != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.mitmRecommendedReason.orEmpty(),
                        color = palette.amber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassMicroChip(
                            label = "Enable VPN MITM",
                            iconId = UhIconId.UH_IC_CAPTURE_VPN_24,
                            tint = palette.amber,
                            filled = true,
                            onClick = { toggleVpnMitm(true) },
                        )
                        GlassMicroChip(
                            label = "Dismiss",
                            onClick = { CaptureStudioEngine.dismissMitmRecommendation(brain.primaryHost) },
                        )
                    }
                }
                GlassSwitchRow(
                    title = "Local VPN MITM Tunnel",
                    subtitle = when (state.mitmStatus) {
                        CaptureMitmStatus.ACTIVE -> "Active · ${state.mitmPacketCount} intercepted packets · TLS JA3 + stripped headers"
                        CaptureMitmStatus.STARTING -> "Initializing loopback SOCKS5 MITM tunnel…"
                        CaptureMitmStatus.ERROR -> state.mitmError ?: "Tunnel error — retry or check VPN permission"
                        CaptureMitmStatus.OFF -> "Standard browser capture is default; enable VPN MITM on protected or HTTP/3 sites"
                    },
                    iconId = UhIconId.UH_IC_CAPTURE_VPN_24,
                    accent = if (isMitmOn) palette.live else palette.cyan,
                    checked = isMitmOn,
                    onCheckedChange = { toggleVpnMitm(it) },
                )
                GlassSwitchRow(
                    title = "Auto-suggest VPN MITM on blocks",
                    subtitle = "Show escalation banner on 403/503 bot challenges or hidden headers",
                    iconId = UhIconId.UH_IC_CAPTURE_RADAR_24,
                    accent = palette.amber,
                    checked = state.mitmAutoPromptEnabled,
                    onCheckedChange = { CaptureStudioEngine.setMitmAutoPromptEnabled(it) },
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassBadge(
                        text = if (state.mitmCertTrusted) "Local CA Trusted ✓" else "Local CA Not Installed",
                        tint = if (state.mitmCertTrusted) palette.live else palette.amber,
                    )
                    if (!state.mitmCertTrusted) {
                        GlassMicroChip(
                            label = "Trust Local CA",
                            iconId = UhIconId.UH_IC_SHIELD_LOCK_24,
                            tint = palette.primary,
                            filled = true,
                            onClick = {
                                val intent = CaptureCertManager.getInstance(context).createInstallCaIntent()
                                if (intent != null) {
                                    runCatching { caInstallLauncher.launch(intent) }.onFailure {
                                        CaptureCertManager.getInstance(context).saveCaCertificateToDownloads()
                                        runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                                        Toast.makeText(context, "Saved CA to Downloads/UH/CaptureStudio — install in Security Settings", Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                        )
                        GlassMicroChip(
                            label = "Save .crt",
                            iconId = UhIconId.UH_IC_CAPTURE_EXPORT_24,
                            tint = palette.cyan,
                            onClick = {
                                val ok = CaptureCertManager.getInstance(context).saveCaCertificateToDownloads()
                                Toast.makeText(
                                    context,
                                    if (ok) "Saved to Downloads/UH/CaptureStudio/UH_Capture_Local_Root_CA.crt" else "Could not save CA cert",
                                    Toast.LENGTH_LONG,
                                ).show()
                            },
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
                GlassCard(accentColor = palette.violet) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(saved.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${saved.requestCount} req · ${saved.mediaCount} streams · ${saved.selectorCount} selectors", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        }
                        GlassMicroChip(
                            label = "Open",
                            iconId = UhIconId.UH_IC_CAPTURE_SAVE_24,
                            tint = palette.primary,
                            filled = true,
                            onClick = {
                                scope.launch {
                                    val ok = CaptureStudioEngine.loadSavedSession(context, saved.id)
                                    Toast.makeText(context, if (ok) "Session loaded" else "Could not open session", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        Spacer(Modifier.width(6.dp))
                        GlassMicroChip(
                            label = "Diff",
                            tint = palette.cyan,
                            onClick = {
                                scope.launch {
                                    CaptureStudioEngine.compareWithSavedSession(context, saved.id, saved.title)?.let(onCompareResult)
                                }
                            },
                        )
                        IconButton(
                            onClick = { scope.launch { CaptureStudioEngine.deleteSavedSession(context, saved.id) } },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(uhIconPainter(UhIconId.UH_IC_DELETE_24), contentDescription = "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrainMetricTile(label: String, value: String, tint: Color, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val nonZero = value != "0"
    Surface(
        shape = shape,
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, scheme.outline),
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, color = if (nonZero) scheme.primary else scheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(label, color = scheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 1)
        }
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
    val palette = rememberCapturePalette()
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
        // Instant Global Search + Deep Body Scan Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; if (it.isBlank()) deepHits = emptyList() },
                placeholder = { Text("Search streams, APIs, tokens, hosts…", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f),
            )
            GlassActionButton(
                label = if (searchingDeep) "…" else "Deep",
                iconId = UhIconId.UH_IC_CAPTURE_DEEP_SCAN_24,
                tint = palette.cyan,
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
                    GlassCard(accentColor = palette.cyan, highlighted = true) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            GlassBadge(hit.sourceKind, palette.cyan)
                            if (hit.jsonPath.isNotBlank()) GlassBadge(hit.jsonPath, palette.live)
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
                        GlassCard(accentColor = palette.live, highlighted = true) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlassBadge(media.kind, palette.live)
                                Text(media.host, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (media.variants.isNotEmpty()) GlassBadge("${media.variants.size} qualities", palette.cyan)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(CapturePrivacyShield.sanitizeUrl(media.url, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassMicroChip(label = "Copy", iconId = UhIconId.UH_IC_COPY_24, tint = palette.primary, onClick = { copyCaptureText(context, "Stream URL", media.url) })
                                if (!media.manifestBlobId.isNullOrBlank()) {
                                    GlassMicroChip(
                                        label = "Manifest",
                                        iconId = UhIconId.UH_IC_CAPTURE_UNPACK_24,
                                        tint = palette.cyan,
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
                        GlassCard(accentColor = palette.cyan) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_SUBTITLES_24), contentDescription = null, tint = palette.cyan, modifier = Modifier.size(16.dp))
                                GlassBadge(sub.format, palette.cyan)
                                GlassBadge(sub.normalizedLang.ifBlank { sub.language }.ifBlank { "auto" }, palette.primary)
                                Text(sub.label.ifBlank { sub.source }, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(CapturePrivacyShield.sanitizeUrl(sub.url, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassMicroChip(label = "Copy URL", iconId = UhIconId.UH_IC_COPY_24, tint = palette.primary, onClick = { copyCaptureText(context, "Subtitle URL", sub.url) })
                                if (!sub.blobId.isNullOrBlank()) {
                                    GlassMicroChip(
                                        label = "View Text",
                                        iconId = UhIconId.UH_IC_CAPTURE_UNPACK_24,
                                        tint = palette.cyan,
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
                        GlassCard(accentColor = palette.amber) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassBadge(cat, palette.amber)
                                Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(CapturePrivacyShield.sanitizeUrl(url, redact, strict), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassMicroChip(label = "Copy", iconId = UhIconId.UH_IC_COPY_24, tint = palette.primary, onClick = { copyCaptureText(context, "Download Link", url) })
                                GlassMicroChip(
                                    label = "Share",
                                    iconId = UhIconId.UH_IC_SHARE_24,
                                    tint = palette.amber,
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
                        CompactEntryCard(
                            entry = entry,
                            redact = redact,
                            strict = strict,
                            onFilterHost = { host -> query = host },
                            onClick = { onSelectEntry(entry) },
                        )
                    }
                }
            }

            if (category == "CDN") {
                item(key = "sec_cdn") { GlassSectionLabel("CDN & Edge Requests", "${filteredCdn.size}") }
                items(filteredCdn.take(60), key = { "cdn_${it.id}" }) { entry ->
                    CompactEntryCard(
                        entry = entry,
                        redact = redact,
                        strict = strict,
                        onFilterHost = { host -> query = host },
                        onClick = { onSelectEntry(entry) },
                    )
                }
            }

            if (category == "Scripts") {
                item(key = "sec_scripts") { GlassSectionLabel("Captured Scripts", "${filteredScripts.size}") }
                items(filteredScripts.take(50), key = { "js_${it.id}" }) { entry ->
                    CompactEntryCard(
                        entry = entry,
                        redact = redact,
                        strict = strict,
                        onFilterHost = { host -> query = host },
                        onClick = { onSelectEntry(entry) },
                    )
                }
            }

            if (category == "Storage") {
                item(key = "sec_cookies") { GlassSectionLabel("Cookies (${allCookies.size})") }
                items(allCookies.take(60), key = { "ck_${it.domain}_${it.name}" }) { ck ->
                    val masked = CapturePrivacyShield.maskCookieValue(ck.name, ck.value, redact, strict)
                    GlassCard(onClick = { copyCaptureText(context, ck.name, masked) }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(ck.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (CapturePrivacyShield.isChallengeCookie(ck.name)) GlassBadge("Challenge", palette.live)
                            else if (CapturePrivacyShield.isPersonalCookie(ck.name)) GlassBadge("Masked", palette.amber)
                        }
                        Text("${ck.domain} • ${masked.take(64)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (category == "DOM") {
                item(key = "sec_dom") { GlassSectionLabel("DOM Snapshots", "${state.domSnapshots.size}") }
                items(state.domSnapshots, key = { it.id }) { snap ->
                    GlassCard(accentColor = palette.cyan) {
                        Text(snap.title.ifBlank { snap.url }, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${snap.iframeUrls.size} iframes · ${snap.forms.size} forms · ${snap.localStorage.size} localStorage keys", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                        if (snap.iframeUrls.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            snap.iframeUrls.take(4).forEach { ifr ->
                                Text("iframe -> $ifr", color = palette.cyan, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            if (category == "Journey") {
                item(key = "sec_journey") { GlassSectionLabel("Navigation Journey", "${state.journeyNodes.size} hops") }
                items(state.journeyNodes.reversed().take(60), key = { it.id }) { node ->
                    GlassCard(accentColor = palette.primary) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassBadge(node.kind, palette.primary)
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
    onFilterHost: ((String) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val statusColor = when {
        entry.statusCode in 200..299 -> palette.live
        entry.statusCode in 300..399 -> palette.cyan
        entry.statusCode >= 400 -> palette.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val isPlayable = "HLS" in entry.tags || "DASH" in entry.tags || "Media" in entry.tags

    GlassCard(
        accentColor = if (isPlayable) palette.live else palette.primary,
        highlighted = isPlayable,
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassBadge(entry.method, palette.primary)
            GlassBadge(if (entry.statusCode > 0) "${entry.statusCode}" else "…", statusColor)
            Text(entry.host, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (entry.hitCount > 1) GlassBadge("${entry.hitCount}x", palette.cyan)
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
        if (entry.tags.isNotEmpty() || entry.viaVpnMitm || entry.ja3Fingerprint.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (entry.viaVpnMitm) GlassBadge("VPN-MITM", palette.cyan)
                if (entry.ja3Fingerprint.isNotBlank()) GlassBadge("JA3 ${entry.ja3Fingerprint.take(8)}", palette.amber)
                entry.tags.filterNot { it == "VPN-MITM" }.take(4).forEach { tag -> GlassBadge(tag, palette.violet) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassMicroChip(
                label = "Copy cURL",
                iconId = UhIconId.UH_IC_COPY_24,
                tint = palette.cyan,
                onClick = { copyCaptureText(context, "cURL", buildCurlCommand(entry, redact, strict)) },
            )
            if (onFilterHost != null && entry.host.isNotBlank()) {
                GlassMicroChip(
                    label = "Filter Host",
                    iconId = UhIconId.UH_IC_CAPTURE_DEEP_SCAN_24,
                    tint = palette.primary,
                    onClick = { onFilterHost(entry.host) },
                )
            }
        }
    }
}
