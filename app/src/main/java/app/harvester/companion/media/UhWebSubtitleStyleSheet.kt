package app.harvester.companion.media

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.browser.TrackBrowserBlockingOverlay
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

// --- Section: AdaptiveWebSubtitleSheet ---

/**
 * Adaptive Material 3 web subtitle sheet:
 * - Portrait: ModalBottomSheet using full theme tokens.
 * - Landscape: end-anchored side panel avoiding cramped vertical clipping.
 * Includes Tracks, hold-repeat Sync stepper bar, and lightweight per-site style override.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UhWebSubtitleStyleSheet(
    pageUrl: String,
    isPrivate: Boolean = false,
    onDismiss: () -> Unit,
) {
    TrackBrowserBlockingOverlay()

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scheme = MaterialTheme.colorScheme

    if (isLandscape) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.scrim.copy(alpha = 0.42f))
                    .safeDrawingPadding()
                    .padding(16.dp)
                    .clickable(onClick = onDismiss),
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = scheme.surfaceContainerHigh,
                    contentColor = scheme.onSurface,
                    border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.86f)
                        .widthIn(min = 520.dp, max = 690.dp)
                        .fillMaxHeight(0.90f)
                        .clickable(enabled = false) {},
                ) {
                    WebSubtitleSheetContent(
                        pageUrl = pageUrl,
                        isPrivate = isPrivate,
                        isLandscape = true,
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            WebSubtitleSheetContent(
                pageUrl = pageUrl,
                isPrivate = isPrivate,
                isLandscape = false,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun WebSubtitleSheetContent(
    pageUrl: String,
    isPrivate: Boolean,
    isLandscape: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val media by UhMediaController.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val host = remember(pageUrl) { UhWebVideoPrefs.normalizeHost(pageUrl) }
    val activeSubTrack = media.subtitles.firstOrNull { it.active }

    var selectedTab by remember { mutableIntStateOf(0) } // Portrait: 0 = Tracks, 1 = Sync, 2 = Style
    var landscapeRightTab by remember { mutableIntStateOf(0) } // Landscape right col: 0 = Style, 1 = Sync
    var trackQuery by remember { mutableStateOf("") }
    var syncStepMs by remember { mutableIntStateOf(100) }

    var globalOverride by remember {
        mutableStateOf(SettingsPrefs.getBool(context, SettingsPrefs.K_WEB_SUB_OVERRIDE_ENABLED, false))
    }
    var fontScale by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 100).coerceIn(70, 200))
    }
    var textColor by remember {
        mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white"))
    }
    var bgStyle by remember {
        mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "pill"))
    }
    var bottomOffset by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, 8).coerceIn(0, 35))
    }
    var delayMs by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, 0).coerceIn(-5000, 5000))
    }
    var bypassHosts by remember {
        mutableStateOf(parseHostCsv(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_BYPASS_HOSTS, "")))
    }
    var optInHosts by remember {
        mutableStateOf(parseHostCsv(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_OPT_IN_HOSTS, "")))
    }

    val isOptedInHere = host.isNotBlank() && host in optInHosts
    val isBypassedHere = host.isNotBlank() && host in bypassHosts
    val styleActiveHere = (globalOverride && !isBypassedHere) || isOptedInHere

    fun updateDelay(nextRaw: Int) {
        val clamped = nextRaw.coerceIn(-5000, 5000)
        delayMs = clamped
        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, clamped)
        UhMediaController.setWebSubtitleDelay(clamped)
    }

    fun resetAllPreferences() {
        fontScale = 100
        textColor = "white"
        bgStyle = "pill"
        bottomOffset = 8
        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 100)
        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white")
        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "pill")
        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, 8)
        updateDelay(0)
        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
    }

    val onToggleSite: (Boolean) -> Unit = { enableHere ->
        if (host.isNotBlank()) {
            val nextOptIn = if (enableHere) optInHosts + host else optInHosts - host
            val nextBypass = if (enableHere) bypassHosts - host else bypassHosts + host
            optInHosts = nextOptIn
            bypassHosts = nextBypass
            SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_OPT_IN_HOSTS, nextOptIn.sorted().joinToString(","))
            SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BYPASS_HOSTS, nextBypass.sorted().joinToString(","))
            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
        }
    }

    val onToggleGlobal: (Boolean) -> Unit = { enabled ->
        globalOverride = enabled
        SettingsPrefs.setBool(context, SettingsPrefs.K_WEB_SUB_OVERRIDE_ENABLED, enabled)
        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
    }

    val onScaleChange: (Int) -> Unit = { snapped ->
        fontScale = snapped
        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, snapped)
        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
    }

    val onColorChange: (String) -> Unit = { id ->
        textColor = id
        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, id)
        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
    }

    val onBgChange: (String) -> Unit = { id ->
        bgStyle = id
        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, id)
        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
    }

    val onOffsetChange: (Int) -> Unit = { clamped ->
        bottomOffset = clamped
        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, clamped)
        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isLandscape) Modifier.fillMaxHeight() else Modifier)
            .padding(horizontal = 18.dp)
            .padding(top = if (isLandscape) 12.dp else 0.dp, bottom = if (isLandscape) 12.dp else 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Subtitles",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
                val statusLabel = when {
                    activeSubTrack != null -> "Active: ${activeSubTrack.label.ifBlank { activeSubTrack.language.uppercase() }}"
                    media.subtitles.isNotEmpty() -> "Off • ${media.subtitles.size} tracks available"
                    else -> "Controlled inside page player"
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (styleActiveHere) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = scheme.primaryContainer,
                    ) {
                        Text(
                            text = "Custom",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (isLandscape) {
                    TextButton(onClick = { resetAllPreferences() }) {
                        Text("Reset All")
                    }
                    Button(onClick = onDismiss, shape = RoundedCornerShape(10.dp)) {
                        Text("Done", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (isLandscape) {
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Left column: Tracks list (full available height, zero cramped scrolling)
                Column(
                    modifier = Modifier
                        .weight(0.44f)
                        .fillMaxHeight(),
                ) {
                    Text(
                        text = "TRACKS",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        SubtitleTracksTab(
                            tracks = media.subtitles,
                            activeTrack = activeSubTrack,
                            query = trackQuery,
                            onQueryChange = { trackQuery = it },
                            onSelectTrack = { idx -> UhMediaController.selectSubtitleTrack(idx) },
                            fillHeight = true,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(scheme.outlineVariant.copy(alpha = 0.4f)),
                )

                // Right column: Style & Timing Sync controls side-by-side with tracks
                Column(
                    modifier = Modifier
                        .weight(0.56f)
                        .fillMaxHeight(),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = scheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            SubtitleTabButton("Style", landscapeRightTab == 0, Modifier.weight(1f)) { landscapeRightTab = 0 }
                            SubtitleTabButton("Timing Sync", landscapeRightTab == 1, Modifier.weight(1f)) { landscapeRightTab = 1 }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (landscapeRightTab == 0) {
                            SubtitleStylePanel(
                                host = host,
                                isPrivate = isPrivate,
                                globalOverride = globalOverride,
                                styleActiveHere = styleActiveHere,
                                fontScale = fontScale,
                                textColor = textColor,
                                bgStyle = bgStyle,
                                bottomOffset = bottomOffset,
                                compact = true,
                                onToggleSiteOverride = onToggleSite,
                                onToggleGlobalOverride = onToggleGlobal,
                                onFontScaleChange = onScaleChange,
                                onTextColorChange = onColorChange,
                                onBgStyleChange = onBgChange,
                                onBottomOffsetChange = onOffsetChange,
                            )
                        } else {
                            SubtitleSyncStepperPanel(
                                delayMs = delayMs,
                                stepMs = syncStepMs,
                                onStepSizeChange = { syncStepMs = it },
                                onStep = { delta -> updateDelay(delayMs + delta) },
                                onReset = { updateDelay(0) },
                                onSliderChange = { updateDelay(it) },
                            )
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.height(12.dp))

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = scheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SubtitleTabButton("Tracks", selectedTab == 0, Modifier.weight(1f)) { selectedTab = 0 }
                    SubtitleTabButton("Sync", selectedTab == 1, Modifier.weight(1f)) { selectedTab = 1 }
                    SubtitleTabButton("Style", selectedTab == 2, Modifier.weight(1f)) { selectedTab = 2 }
                }
            }

            Spacer(Modifier.height(12.dp))

            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                when (selectedTab) {
                    0 -> SubtitleTracksTab(
                        tracks = media.subtitles,
                        activeTrack = activeSubTrack,
                        query = trackQuery,
                        onQueryChange = { trackQuery = it },
                        onSelectTrack = { idx -> UhMediaController.selectSubtitleTrack(idx) },
                        fillHeight = false,
                    )
                    1 -> Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        SubtitleSyncStepperPanel(
                            delayMs = delayMs,
                            stepMs = syncStepMs,
                            onStepSizeChange = { syncStepMs = it },
                            onStep = { delta -> updateDelay(delayMs + delta) },
                            onReset = { updateDelay(0) },
                            onSliderChange = { updateDelay(it) },
                        )
                    }
                    else -> Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        SubtitleStylePanel(
                            host = host,
                            isPrivate = isPrivate,
                            globalOverride = globalOverride,
                            styleActiveHere = styleActiveHere,
                            fontScale = fontScale,
                            textColor = textColor,
                            bgStyle = bgStyle,
                            bottomOffset = bottomOffset,
                            compact = false,
                            onToggleSiteOverride = onToggleSite,
                            onToggleGlobalOverride = onToggleGlobal,
                            onFontScaleChange = onScaleChange,
                            onTextColorChange = onColorChange,
                            onBgStyleChange = onBgChange,
                            onBottomOffsetChange = onOffsetChange,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { resetAllPreferences() }) {
                    Text("Reset All")
                }
                Button(onClick = onDismiss, shape = RoundedCornerShape(10.dp)) {
                    Text("Done", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// --- Section: SubtitleTabAndTrackList ---

@Composable
private fun SubtitleTabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) scheme.surfaceContainerHigh else Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SubtitleTracksTab(
    tracks: List<UhMediaTrack>,
    activeTrack: UhMediaTrack?,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelectTrack: (Int) -> Unit,
    fillHeight: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val filteredTracks = remember(tracks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) tracks
        else tracks.filter { it.label.lowercase().contains(q) || it.language.lowercase().contains(q) }
    }

    Column(
        modifier = if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
    ) {
        if (tracks.size > 8) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = { Text("Search ${tracks.size} languages…") },
                leadingIcon = {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_SEARCH_24),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }

        LazyColumn(
            modifier = if (fillHeight) {
                Modifier.fillMaxWidth().weight(1f)
            } else {
                Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 320.dp)
            },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "track_off") {
                SubtitleTrackRow(
                    title = "Off",
                    subtitle = "Hide captions",
                    selected = tracks.isNotEmpty() && activeTrack == null,
                    onClick = { onSelectTrack(-1) },
                )
            }
            if (tracks.isEmpty()) {
                item(key = "track_toggle_cc") {
                    SubtitleTrackRow(
                        title = "Toggle player captions (CC)",
                        subtitle = "This site manages caption languages inside its player",
                        selected = false,
                        onClick = { onSelectTrack(0) },
                    )
                }
            } else {
                items(
                    items = filteredTracks,
                    key = { "sub_${it.index}_${it.language}_${it.label}" },
                ) { track ->
                    val label = track.label.ifBlank { track.language.uppercase().ifBlank { "Track ${track.index + 1}" } }
                    val meta = buildList {
                        if (track.language.isNotBlank() && !label.equals(track.language, ignoreCase = true)) {
                            add(track.language.uppercase())
                        }
                        if (track.kind.equals("captions", ignoreCase = true)) add("CC")
                    }.joinToString(" • ")
                    SubtitleTrackRow(
                        title = label,
                        subtitle = meta.ifBlank { null },
                        selected = track.active,
                        onClick = { onSelectTrack(track.index) },
                    )
                }
                if (filteredTracks.isEmpty()) {
                    item(key = "track_empty_search") {
                        Text(
                            text = "No tracks match \"$query\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleTrackRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_CHECK_24),
                    contentDescription = "Active",
                    tint = scheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

// --- Section: SubtitleSyncStepperBar ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitleSyncStepperPanel(
    delayMs: Int,
    stepMs: Int,
    onStepSizeChange: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onReset: () -> Unit,
    onSliderChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val secFormatted = String.format(Locale.US, "%+.2f s", delayMs / 1000f)

    Text(
        text = "Adjust subtitle timing if captions appear too early or too late. Hold - or + to step continuously.",
        style = MaterialTheme.typography.bodySmall,
        color = scheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            HoldRepeatStepButton(label = "−", onStep = { onStep(-stepMs) })
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (delayMs == 0) "0.00 s" else secFormatted,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
                Text(
                    text = when {
                        delayMs < 0 -> "Earlier (${delayMs} ms)"
                        delayMs > 0 -> "Later (+${delayMs} ms)"
                        else -> "In sync"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            HoldRepeatStepButton(label = "+", onStep = { onStep(stepMs) })
        }
    }

    Spacer(Modifier.height(12.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("STEP SIZE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        OutlinedButton(
            onClick = onReset,
            enabled = delayMs != 0,
            shape = RoundedCornerShape(10.dp),
        ) {
            Text("Reset", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(50, 100, 250, 500).forEach { size ->
            SubtitleChoiceChip(
                label = "$size ms",
                selected = stepMs == size,
                enabled = true,
                onClick = { onStepSizeChange(size) },
            )
        }
    }

    Spacer(Modifier.height(14.dp))
    Slider(
        value = delayMs.toFloat(),
        onValueChange = { raw ->
            onSliderChange((raw.roundToInt() / 50 * 50).coerceIn(-5000, 5000))
        },
        valueRange = -5000f..5000f,
    )
}

@Composable
private fun HoldRepeatStepButton(
    label: String,
    onStep: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val currentOnStep by rememberUpdatedState(onStep)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = scheme.primaryContainer,
        contentColor = scheme.onPrimaryContainer,
        modifier = Modifier
            .size(width = 56.dp, height = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    currentOnStep()
                    val repeatJob = scope.launch {
                        delay(360L)
                        while (true) {
                            currentOnStep()
                            delay(110L)
                        }
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        repeatJob.cancel()
                    }
                }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onPrimaryContainer,
            )
        }
    }
}

// --- Section: SubtitleStylePanel ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitleStylePanel(
    host: String,
    isPrivate: Boolean,
    globalOverride: Boolean,
    styleActiveHere: Boolean,
    fontScale: Int,
    textColor: String,
    bgStyle: String,
    bottomOffset: Int,
    compact: Boolean = false,
    onToggleSiteOverride: (Boolean) -> Unit,
    onToggleGlobalOverride: (Boolean) -> Unit,
    onFontScaleChange: (Int) -> Unit,
    onTextColorChange: (String) -> Unit,
    onBgStyleChange: (String) -> Unit,
    onBottomOffsetChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    if (!isPrivate && host.isNotBlank()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "Override subtitles on $host",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                if (!compact) {
                    Text(
                        text = "Lightweight style rules for this site only",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Switch(checked = styleActiveHere, onCheckedChange = onToggleSiteOverride)
        }
        Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = "Apply on all websites by default",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
            )
            if (!compact) {
                Text(
                    text = "Off by default to keep players fast and smooth",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = globalOverride, onCheckedChange = onToggleGlobalOverride)
    }

    Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 62.dp else 80.dp)
                .background(Brush.verticalGradient(listOf(scheme.scrim.copy(alpha = 0.72f), scheme.scrim.copy(alpha = 0.90f)))),
        ) {
            SubtitleOverlayText(
                text = if (!styleActiveHere) "Site original subtitle style" else "Custom subtitle preview",
                config = PlayerSubtitleConfig(
                    fontScalePercent = if (!styleActiveHere) 100 else fontScale,
                    bgStyle = if (!styleActiveHere) "pill" else bgStyle,
                    textColor = if (!styleActiveHere) "white" else textColor,
                    bottomOffsetPercent = if (!styleActiveHere) 8 else bottomOffset,
                ),
                inPip = false,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 10.dp, vertical = (4 + (bottomOffset * 0.35f).roundToInt()).dp),
            )
        }
    }

    Spacer(Modifier.height(if (compact) 8.dp else 14.dp))
    Column(modifier = Modifier.alpha(if (styleActiveHere) 1f else 0.5f)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("FONT SIZE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("$fontScale%", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = fontScale.toFloat(),
            enabled = styleActiveHere,
            onValueChange = { onFontScaleChange((it.roundToInt() / 5 * 5).coerceIn(70, 200)) },
            valueRange = 70f..200f,
        )

        Spacer(Modifier.height(4.dp))
        Text("TEXT COLOR", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green").forEach { (id, lbl) ->
                SubtitleChoiceChip(lbl, textColor == id, styleActiveHere) { onTextColorChange(id) }
            }
        }

        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
        Text("BACKGROUND STYLE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("none" to "None", "shadow" to "Shadow", "pill" to "Soft Pill", "solid" to "Solid Bar").forEach { (id, lbl) ->
                SubtitleChoiceChip(lbl, bgStyle == id, styleActiveHere) { onBgStyleChange(id) }
            }
        }

        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("BOTTOM POSITION", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("$bottomOffset%", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = bottomOffset.toFloat(),
            enabled = styleActiveHere,
            onValueChange = { onBottomOffsetChange(it.roundToInt().coerceIn(0, 35)) },
            valueRange = 0f..35f,
        )
    }
}

@Composable
private fun SubtitleChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (selected) scheme.primaryContainer else scheme.surfaceContainer
    val fg = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    val border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.6f))
    else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f))

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg,
        contentColor = fg,
        border = border,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (enabled) fg else fg.copy(alpha = 0.45f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

private fun parseHostCsv(raw: String): Set<String> =
    raw.split(',')
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .toSet()
