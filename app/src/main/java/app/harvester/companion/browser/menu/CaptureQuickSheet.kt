package app.harvester.companion.browser.menu

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.capture.CaptureCertManager
import app.harvester.companion.capture.CaptureExportDialog
import app.harvester.companion.capture.CaptureGuideAction
import app.harvester.companion.capture.CaptureMitmStatus
import app.harvester.companion.capture.CapturePreset
import app.harvester.companion.capture.CapturePrivacyShield
import app.harvester.companion.capture.CaptureSiteBrain
import app.harvester.companion.capture.CaptureStudioEngine
import app.harvester.companion.capture.CaptureStudioGuideDialog
import app.harvester.companion.capture.GlassActionButton
import app.harvester.companion.capture.GlassBadge
import app.harvester.companion.capture.GlassCard
import app.harvester.companion.capture.GlassFilterChip
import app.harvester.companion.capture.GlassMicroChip
import app.harvester.companion.capture.GlassSectionLabel
import app.harvester.companion.capture.GlassSwitchRow
import app.harvester.companion.capture.SciFiSignalRing
import app.harvester.companion.capture.copyCaptureText
import app.harvester.companion.capture.rememberCapturePalette
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

/**
 * Minimalist UH-theme Capture Quick Sheet.
 * Uses a height-bounded LazyColumn with stable keys and decoupled navigation-bar insets
 * so swiping to the top edge never jitters or bounces inside ModalBottomSheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureQuickSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val palette = rememberCapturePalette()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val state by CaptureStudioEngine.state.collectAsState()
    var showExportDialog by remember { mutableStateOf(false) }
    var showGuideDialog by remember { mutableStateOf(false) }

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

    LaunchedEffect(Unit) {
        CaptureStudioEngine.init(context)
        CaptureStudioEngine.refreshMitmTrustStatus(context)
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

    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.84f).coerceAtLeast(360.dp)

    if (showExportDialog) {
        CaptureExportDialog(onDismiss = { showExportDialog = false })
    }

    if (showGuideDialog) {
        CaptureStudioGuideDialog(
            onDismiss = { showGuideDialog = false },
            onAction = { action ->
                when (action) {
                    CaptureGuideAction.START_RECORDING -> CaptureStudioEngine.start(context)
                    CaptureGuideAction.TOGGLE_PILL -> {
                        CaptureStudioEngine.setFloatingPillEnabled(true)
                        if (!state.active) CaptureStudioEngine.start(context)
                        Toast.makeText(context, "Floating Live Pill enabled", Toast.LENGTH_SHORT).show()
                    }
                    CaptureGuideAction.OPEN_EXPORT -> {
                        if (state.totalCapturedCount > 0) showExportDialog = true
                        else Toast.makeText(context, "Start recording first to export data", Toast.LENGTH_SHORT).show()
                    }
                    CaptureGuideAction.OPEN_BRAIN,
                    CaptureGuideAction.OPEN_EXPLORER,
                    CaptureGuideAction.OPEN_NETWORK,
                    CaptureGuideAction.OPEN_LAB,
                    -> {
                        val tabIdx = when (action) {
                            CaptureGuideAction.OPEN_EXPLORER -> 1
                            CaptureGuideAction.OPEN_NETWORK -> 2
                            CaptureGuideAction.OPEN_LAB -> 3
                            else -> 0
                        }
                        onDismiss()
                        context.startActivity(
                            Intent(context, ToolsActivity::class.java).putExtra(ToolsActivity.EXTRA_INITIAL_TAB, tabIdx),
                        )
                    }
                }
            },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                // 1. Minimalist UH Telemetry Header + Guide Icon + Live Toggle
                item(key = "quick_header") {
                    GlassCard(highlighted = state.active) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (state.active) scheme.primaryContainer else scheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_STUDIO_24),
                                    contentDescription = null,
                                    tint = if (state.active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Capture Studio",
                                        color = scheme.onSurface,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    SciFiSignalRing(active = state.active, accent = palette.liveDot, size = 14.dp)
                                }
                                Text(
                                    text = if (state.active) {
                                        "Live · ${brain.primaryHost.ifBlank { "Listening to active tab" }}"
                                    } else {
                                        "Standby · Tap Start to inspect site"
                                    },
                                    color = scheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { showGuideDialog = true },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_GUIDE_24),
                                    contentDescription = "Capture Studio Guide",
                                    tint = scheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            GlassActionButton(
                                label = if (state.active) "Stop" else "Start",
                                iconId = if (state.active) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_CAPTURE_RADAR_24,
                                tint = if (state.active) scheme.error else scheme.primary,
                                filled = true,
                                onClick = {
                                    if (state.active) CaptureStudioEngine.stop()
                                    else CaptureStudioEngine.start(context)
                                },
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            QuickStatTile("Req", state.networkEntries.size, Modifier.weight(1f))
                            QuickStatTile("Streams", state.mediaItems.size, Modifier.weight(1f))
                            QuickStatTile("Subs", state.subtitleTracks.size, Modifier.weight(1f))
                            QuickStatTile("Links", brain.downloadLinksCount, Modifier.weight(1f))
                        }

                        if (state.containsPrivateData) {
                            Spacer(Modifier.height(8.dp))
                            GlassBadge("Includes Private tab activity", scheme.onSurfaceVariant)
                        }
                    }
                }

                // 2. Smart Site Brain Next-Step Card + 1-Tap Tools
                item(key = "quick_brain") {
                    GlassCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_BRAIN_24),
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = brain.archetypeLabel,
                                color = scheme.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            GlassBadge("${brain.progressPercent}% Ready", scheme.primary)
                        }
                        Spacer(Modifier.height(7.dp))
                        LinearProgressIndicator(
                            progress = { brain.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                            color = scheme.primary,
                            trackColor = scheme.surfaceContainerHigh,
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            text = brain.nextStepHint,
                            color = scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (brain.missingLabels.isNotEmpty()) {
                            Spacer(Modifier.height(7.dp))
                            Text(
                                text = "Missing (${brain.missingCount}): ${brain.missingLabels.take(3).joinToString(" · ")}",
                                color = scheme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(9.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassMicroChip(
                                label = "Snapshot",
                                iconId = UhIconId.UH_IC_CAPTURE_SNAPSHOT_24,
                                onClick = {
                                    CaptureStudioEngine.triggerActiveTabSnapshot()
                                    Toast.makeText(context, "Page snapshot requested", Toast.LENGTH_SHORT).show()
                                },
                            )
                            GlassMicroChip(
                                label = "Pick Target",
                                iconId = UhIconId.UH_IC_CAPTURE_PICKER_24,
                                onClick = {
                                    onDismiss()
                                    CaptureStudioEngine.startSelectorPicker()
                                    Toast.makeText(context, "Tap any page element to pick selector", Toast.LENGTH_SHORT).show()
                                },
                            )
                            if (state.totalCapturedCount > 0) {
                                GlassMicroChip(
                                    label = "Export",
                                    iconId = UhIconId.UH_IC_CAPTURE_EXPORT_24,
                                    onClick = { showExportDialog = true },
                                )
                            }
                        }
                    }
                }

                // 3. Filter Preset + Shields & Floating Pill Controls
                item(key = "quick_controls") {
                    GlassCard {
                        Text(
                            text = "CAPTURE FILTER",
                            color = scheme.onSurfaceVariant,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            CapturePreset.entries.forEach { preset ->
                                GlassFilterChip(
                                    label = preset.label.substringBefore(" "),
                                    selected = state.preset == preset,
                                    onClick = { CaptureStudioEngine.setPreset(preset) },
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        GlassSwitchRow(
                            title = "Privacy Shield",
                            subtitle = "Mask passwords, emails & login tokens",
                            iconId = UhIconId.UH_IC_CAPTURE_PRIVACY_24,
                            accent = scheme.primary,
                            checked = state.privacyShieldEnabled,
                            onCheckedChange = { CaptureStudioEngine.setPrivacyShieldEnabled(it) },
                        )
                        GlassSwitchRow(
                            title = "Floating Live Pill",
                            subtitle = "3-mode draggable HUD over webpages",
                            iconId = UhIconId.UH_IC_CAPTURE_PILL_24,
                            accent = scheme.primary,
                            checked = state.floatingPillEnabled,
                            onCheckedChange = { CaptureStudioEngine.setFloatingPillEnabled(it) },
                        )
                        GlassSwitchRow(
                            title = "Anti-Trap Shield",
                            subtitle = "Neutralize debugger freeze traps while recording",
                            iconId = UhIconId.UH_IC_CAPTURE_ANTITRAP_24,
                            accent = scheme.primary,
                            checked = state.antiTrapShieldEnabled,
                            onCheckedChange = { CaptureStudioEngine.setAntiTrapShieldEnabled(it) },
                        )
                    }
                }

                // 4. Switchable Deep Packet Capture (Local VPN MITM) + CA Trust
                item(key = "quick_mitm") {
                    val isMitmOn = state.mitmEnabled || state.mitmStatus == CaptureMitmStatus.ACTIVE || state.mitmStatus == CaptureMitmStatus.STARTING
                    GlassCard(highlighted = isMitmOn || state.mitmRecommendedReason != null) {
                        if (!isMitmOn && state.mitmRecommendedReason != null) {
                            Text(
                                text = state.mitmRecommendedReason.orEmpty(),
                                color = palette.amber,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassMicroChip(
                                    label = "Switch to VPN MITM",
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
                            Spacer(Modifier.height(8.dp))
                        }
                        GlassSwitchRow(
                            title = "Local VPN MITM Mode",
                            subtitle = when (state.mitmStatus) {
                                CaptureMitmStatus.ACTIVE -> "Active · ${state.mitmPacketCount} packets (TLS JA3 + wire headers)"
                                CaptureMitmStatus.STARTING -> "Starting local packet capture tunnel…"
                                CaptureMitmStatus.ERROR -> state.mitmError ?: "Could not start VPN MITM"
                                CaptureMitmStatus.OFF -> "Escalate when standard capture hits blocks or stripped headers"
                            },
                            iconId = UhIconId.UH_IC_CAPTURE_VPN_24,
                            accent = if (isMitmOn) palette.live else palette.cyan,
                            checked = isMitmOn,
                            onCheckedChange = { toggleVpnMitm(it) },
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassBadge(
                                text = if (state.mitmCertTrusted) "Local CA Trusted ✓" else "Local CA Not Trusted",
                                tint = if (state.mitmCertTrusted) palette.live else palette.amber,
                            )
                            if (!state.mitmCertTrusted) {
                                GlassMicroChip(
                                    label = "Trust CA",
                                    iconId = UhIconId.UH_IC_SHIELD_LOCK_24,
                                    tint = palette.primary,
                                    filled = true,
                                    onClick = {
                                        val intent = CaptureCertManager.getInstance(context).createInstallCaIntent()
                                        if (intent != null) {
                                            runCatching { caInstallLauncher.launch(intent) }.onFailure {
                                                CaptureCertManager.getInstance(context).saveCaCertificateToDownloads()
                                                runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                                                Toast.makeText(context, "Saved CA to Downloads/UH/CaptureStudio — install via Security Settings", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // 5. Primary Footer Deck: Open Studio, Export, Clear
                item(key = "quick_footer") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassActionButton(
                            label = "Open Studio",
                            iconId = UhIconId.UH_IC_CAPTURE_STUDIO_24,
                            filled = true,
                            modifier = Modifier.weight(1.3f),
                            onClick = {
                                onDismiss()
                                context.startActivity(Intent(context, ToolsActivity::class.java))
                            },
                        )
                        GlassActionButton(
                            label = "Export",
                            iconId = UhIconId.UH_IC_CAPTURE_EXPORT_24,
                            enabled = state.totalCapturedCount > 0,
                            modifier = Modifier.weight(1f),
                            onClick = { showExportDialog = true },
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = scheme.surfaceVariant.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier.size(42.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    CaptureStudioEngine.reset(context)
                                    Toast.makeText(context, "Session cleared", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(42.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                    contentDescription = "Reset session",
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickStatTile(
    label: String,
    count: Int,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, scheme.outline),
        modifier = modifier.height(52.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = count.toString(),
                color = if (count > 0) scheme.primary else scheme.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
            )
            Text(
                text = label,
                color = scheme.onSurfaceVariant,
                fontSize = 10.sp,
                maxLines = 1,
            )
        }
    }
}
