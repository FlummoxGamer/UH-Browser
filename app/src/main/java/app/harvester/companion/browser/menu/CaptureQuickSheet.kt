package app.harvester.companion.browser.menu

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.capture.CaptureExportDialog
import app.harvester.companion.capture.CapturePreset
import app.harvester.companion.capture.CapturePrivacyShield
import app.harvester.companion.capture.CaptureSiteBrain
import app.harvester.companion.capture.CaptureStudioEngine
import app.harvester.companion.capture.GlassActionButton
import app.harvester.companion.capture.GlassBadge
import app.harvester.companion.capture.GlassCard
import app.harvester.companion.capture.GlassFilterChip
import app.harvester.companion.capture.GlassMicroChip
import app.harvester.companion.capture.GlassSectionLabel
import app.harvester.companion.capture.GlassSwitchRow
import app.harvester.companion.capture.SciFiSignalRing
import app.harvester.companion.capture.copyCaptureText
import app.harvester.companion.capture.isCaptureDarkSurface
import app.harvester.companion.capture.rememberCapturePalette
import app.harvester.companion.media.UhVideoPlayerActivity
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureQuickSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val state by CaptureStudioEngine.state.collectAsState()
    var showExportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        CaptureStudioEngine.init(context)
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

    if (showExportDialog) {
        CaptureExportDialog(onDismiss = { showExportDialog = false })
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.sheetSurface,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 18.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                // 1. Adaptive Sci-Fi Telemetry Header + Live Toggle
                GlassCard(
                    accentColor = if (state.active) palette.live else palette.primary,
                    highlighted = true,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            (if (state.active) palette.live else palette.primary).copy(alpha = 0.24f),
                                            palette.cyan.copy(alpha = 0.14f),
                                        ),
                                    ),
                                )
                                .border(
                                    1.dp,
                                    (if (state.active) palette.live else palette.primary).copy(alpha = 0.55f),
                                    RoundedCornerShape(12.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_STUDIO_24),
                                contentDescription = null,
                                tint = if (state.active) palette.live else palette.primary,
                                modifier = Modifier.size(21.dp),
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
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                SciFiSignalRing(active = state.active, accent = palette.live, size = 16.dp)
                            }
                            Text(
                                text = if (state.active) {
                                    "LIVE • ${brain.primaryHost.ifBlank { "Listening to active tab" }}"
                                } else {
                                    "Standby • Tap Start to inspect site"
                                },
                                color = if (state.active) palette.live else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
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

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        QuickStatPill("Req", state.networkEntries.size, palette.primary, Modifier.weight(1f))
                        QuickStatPill("Streams", state.mediaItems.size, palette.live, Modifier.weight(1f))
                        QuickStatPill("Subs", state.subtitleTracks.size, palette.cyan, Modifier.weight(1f))
                        QuickStatPill("Links", brain.downloadLinksCount, palette.amber, Modifier.weight(1f))
                    }

                    if (state.containsPrivateData) {
                        Spacer(Modifier.height(8.dp))
                        GlassBadge("Includes Private tab activity", palette.amber)
                    }
                }

                // 2. Smart Site Brain Next-Step Card + 1-Tap Tools
                GlassCard(accentColor = palette.cyan, highlighted = true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_BRAIN_24),
                            contentDescription = null,
                            tint = palette.cyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = brain.archetypeLabel,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        GlassBadge("${brain.progressPercent}% Ready", if (brain.progressPercent >= 80) palette.live else palette.cyan)
                    }
                    Spacer(Modifier.height(7.dp))
                    LinearProgressIndicator(
                        progress = { brain.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = if (brain.progressPercent >= 80) palette.live else palette.cyan,
                        trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                    )
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = brain.nextStepHint,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(9.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassMicroChip(
                            label = "Snapshot",
                            iconId = UhIconId.UH_IC_CAPTURE_SNAPSHOT_24,
                            tint = palette.primary,
                            onClick = {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "DOM snapshot requested", Toast.LENGTH_SHORT).show()
                            },
                        )
                        GlassMicroChip(
                            label = "Pick Target",
                            iconId = UhIconId.UH_IC_CAPTURE_PICKER_24,
                            tint = palette.cyan,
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
                                tint = palette.live,
                                onClick = { showExportDialog = true },
                            )
                        }
                    }
                }

                // 3. Quick Play & Copy Stream Cards (when streams are detected)
                if (state.mediaItems.isNotEmpty()) {
                    GlassSectionLabel("Detected Streams", "${state.mediaItems.size} ready")
                    state.mediaItems.take(3).forEach { media ->
                        GlassCard(accentColor = palette.live) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                GlassBadge(media.kind, palette.live)
                                Text(
                                    text = media.host,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (media.variants.isNotEmpty()) {
                                    GlassBadge("${media.variants.size}Q", palette.cyan)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = CapturePrivacyShield.sanitizeUrl(media.url, state.privacyShieldEnabled, state.strictPrivacyMode),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(7.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassMicroChip(
                                    label = "Play in UH Player",
                                    iconId = UhIconId.UH_IC_PLAY_24,
                                    tint = palette.live,
                                    filled = true,
                                    onClick = {
                                        val hdrs = buildMap {
                                            if (media.referer.isNotBlank()) put("Referer", media.referer)
                                            if (media.origin.isNotBlank()) put("Origin", media.origin)
                                        }
                                        onDismiss()
                                        UhVideoPlayerActivity.launch(
                                            context = context,
                                            streamUrl = media.url,
                                            title = media.host,
                                            headers = hdrs,
                                            subtitleUrls = state.subtitleTracks.map { it.url }.take(8),
                                        )
                                    },
                                )
                                GlassMicroChip(
                                    label = "Copy",
                                    iconId = UhIconId.UH_IC_COPY_24,
                                    tint = palette.primary,
                                    onClick = { copyCaptureText(context, "Stream URL", media.url) },
                                )
                            }
                        }
                    }
                }

                // 4. Filter Preset + Shields & Floating Pill Controls
                GlassCard(accentColor = palette.primary) {
                    Text(
                        text = "CAPTURE FILTER",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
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
                        accent = palette.live,
                        checked = state.privacyShieldEnabled,
                        onCheckedChange = { CaptureStudioEngine.setPrivacyShieldEnabled(it) },
                    )
                    GlassSwitchRow(
                        title = "Floating Live Pill",
                        subtitle = "Draggable mini-HUD with next-step & actions",
                        iconId = UhIconId.UH_IC_CAPTURE_PILL_24,
                        accent = palette.cyan,
                        checked = state.floatingPillEnabled,
                        onCheckedChange = { CaptureStudioEngine.setFloatingPillEnabled(it) },
                    )
                    GlassSwitchRow(
                        title = "Anti-Trap Shield",
                        subtitle = "Neutralize debugger freeze traps while recording",
                        iconId = UhIconId.UH_IC_CAPTURE_ANTITRAP_24,
                        accent = palette.violet,
                        checked = state.antiTrapShieldEnabled,
                        onCheckedChange = { CaptureStudioEngine.setAntiTrapShieldEnabled(it) },
                    )
                }

                // 5. Primary Footer Deck: Open Studio, Export, Clear
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassActionButton(
                        label = "Open Studio",
                        iconId = UhIconId.UH_IC_CAPTURE_STUDIO_24,
                        tint = palette.primary,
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
                        tint = palette.cyan,
                        enabled = state.totalCapturedCount > 0,
                        modifier = Modifier.weight(1f),
                        onClick = { showExportDialog = true },
                    )
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.error.copy(alpha = 0.14f))
                            .border(1.dp, palette.error.copy(alpha = 0.36f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconButton(
                            onClick = {
                                CaptureStudioEngine.reset(context)
                                Toast.makeText(context, "Session cleared", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_DELETE_24),
                                contentDescription = "Reset session",
                                tint = palette.error,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickStatPill(
    label: String,
    count: Int,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val dark = isCaptureDarkSurface()
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(tint.copy(alpha = if (dark) 0.20f else 0.12f), tint.copy(alpha = if (dark) 0.08f else 0.04f)),
                ),
            )
            .border(1.dp, tint.copy(alpha = if (dark) 0.38f else 0.24f), shape)
            .padding(vertical = 7.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(count.toString(), color = tint, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, maxLines = 1)
    }
}
