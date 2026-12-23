package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.browser.TrackBrowserBlockingOverlay
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

// --- Section: WebSubtitleStyleModal ---

/**
 * Material 3 theme-adaptive web subtitle sheet with separate Tracks and Style & Sync tabs.
 * Keeps large multi-language track lists compact with search and bounded scrolling while
 * supporting global overrides, shadow-DOM injection, and one-tap per-site bypass.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun UhWebSubtitleStyleSheet(
    pageUrl: String,
    isPrivate: Boolean = false,
    onDismiss: () -> Unit,
) {
    TrackBrowserBlockingOverlay()

    val context = LocalContext.current
    val media by UhMediaController.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val host = remember(pageUrl) { UhWebVideoPrefs.normalizeHost(pageUrl) }
    val activeSubTrack = media.subtitles.firstOrNull { it.active }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Tracks, 1 = Style & Sync
    var trackQuery by remember { mutableStateOf("") }

    var overrideEnabled by remember {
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
        mutableStateOf(parseWebSubBypassHosts(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_BYPASS_HOSTS, "")))
    }

    val isBypassedHere = host.isNotBlank() && host in bypassHosts
    val styleActive = overrideEnabled && !isBypassedHere

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Subtitles",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                    )
                    val statusLabel = when {
                        activeSubTrack != null -> "Active: ${activeSubTrack.label.ifBlank { activeSubTrack.language.uppercase() }}"
                        media.subtitles.isNotEmpty() -> "Off • ${media.subtitles.size} tracks available"
                        else -> "Using page caption controls"
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (styleActive) {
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
            }

            Spacer(Modifier.height(12.dp))

            // Segmented tabs: Tracks | Style & Sync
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
                    SubtitleTabButton(
                        label = "Tracks",
                        selected = selectedTab == 0,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedTab = 0 },
                    )
                    SubtitleTabButton(
                        label = "Style & Sync",
                        selected = selectedTab == 1,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedTab = 1 },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            if (selectedTab == 0) {
                SubtitleTracksTab(
                    tracks = media.subtitles,
                    activeTrack = activeSubTrack,
                    query = trackQuery,
                    onQueryChange = { trackQuery = it },
                    onSelectTrack = { idx -> UhMediaController.selectSubtitleTrack(idx) },
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SubtitleStyleSyncTab(
                        host = host,
                        isPrivate = isPrivate,
                        overrideEnabled = overrideEnabled,
                        isBypassedHere = isBypassedHere,
                        styleActive = styleActive,
                        fontScale = fontScale,
                        textColor = textColor,
                        bgStyle = bgStyle,
                        bottomOffset = bottomOffset,
                        delayMs = delayMs,
                        onToggleOverride = { enabled ->
                            overrideEnabled = enabled
                            SettingsPrefs.setBool(context, SettingsPrefs.K_WEB_SUB_OVERRIDE_ENABLED, enabled)
                            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                        },
                        onToggleBypass = { bypass ->
                            val updated = if (bypass) bypassHosts + host else bypassHosts - host
                            bypassHosts = updated
                            SettingsPrefs.setString(
                                context,
                                SettingsPrefs.K_WEB_SUB_BYPASS_HOSTS,
                                updated.sorted().joinToString(","),
                            )
                            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                        },
                        onFontScaleChange = { snapped ->
                            fontScale = snapped
                            SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, snapped)
                            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                        },
                        onTextColorChange = { id ->
                            textColor = id
                            SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, id)
                            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                        },
                        onBgStyleChange = { id ->
                            bgStyle = id
                            SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, id)
                            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                        },
                        onBottomOffsetChange = { clamped ->
                            bottomOffset = clamped
                            SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, clamped)
                            GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                        },
                        onDelayChange = { next ->
                            delayMs = next
                            SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, next)
                            UhMediaController.setWebSubtitleDelay(next)
                        },
                    )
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
                TextButton(
                    onClick = {
                        fontScale = 100
                        textColor = "white"
                        bgStyle = "pill"
                        bottomOffset = 8
                        delayMs = 0
                        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 100)
                        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white")
                        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "pill")
                        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, 8)
                        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, 0)
                        UhMediaController.setWebSubtitleDelay(0)
                        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                    },
                ) {
                    Text("Reset All")
                }
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Done", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// --- Section: SubtitleSheetTabs ---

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
        Box(
            modifier = Modifier.padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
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
) {
    val scheme = MaterialTheme.colorScheme
    val showSearch = tracks.size > 8
    val filteredTracks = remember(tracks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) tracks
        else tracks.filter {
            it.label.lowercase().contains(q) || it.language.lowercase().contains(q)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (showSearch) {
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp, max = 300.dp),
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
                        subtitle = "This site manages caption tracks inside its player",
                        selected = false,
                        onClick = { onSelectTrack(0) },
                    )
                }
            } else {
                items(
                    items = filteredTracks,
                    key = { "sub_${it.index}_${it.language}_${it.label}" },
                ) { track ->
                    val label = track.label.ifBlank {
                        track.language.uppercase().ifBlank { "Track ${track.index + 1}" }
                    }
                    val meta = buildList {
                        if (track.language.isNotBlank() && !label.equals(track.language, ignoreCase = true)) {
                            add(track.language.uppercase())
                        }
                        if (track.kind.equals("captions", ignoreCase = true)) {
                            add("CC")
                        }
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
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitleStyleSyncTab(
    host: String,
    isPrivate: Boolean,
    overrideEnabled: Boolean,
    isBypassedHere: Boolean,
    styleActive: Boolean,
    fontScale: Int,
    textColor: String,
    bgStyle: String,
    bottomOffset: Int,
    delayMs: Int,
    onToggleOverride: (Boolean) -> Unit,
    onToggleBypass: (Boolean) -> Unit,
    onFontScaleChange: (Int) -> Unit,
    onTextColorChange: (String) -> Unit,
    onBgStyleChange: (String) -> Unit,
    onBottomOffsetChange: (Int) -> Unit,
    onDelayChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = "Override website subtitle style",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )
            Text(
                text = "Applies across frames, shadow DOM, and inline player styles",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        Switch(checked = overrideEnabled, onCheckedChange = onToggleOverride)
    }

    if (!isPrivate && host.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "Use original style on $host",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                Text(
                    text = "Keep custom style active on all other sites",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = isBypassedHere,
                enabled = overrideEnabled,
                onCheckedChange = onToggleBypass,
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    // Preview stage simulates a video frame so white/yellow/cyan captions remain legible in Light & Dark themes.
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .background(Brush.verticalGradient(listOf(Color(0xFF28303B), Color(0xFF101318)))),
        ) {
            SubtitleOverlayText(
                text = if (!styleActive) "Site original subtitle style" else "Custom web subtitle preview",
                config = PlayerSubtitleConfig(
                    fontScalePercent = if (!styleActive) 100 else fontScale,
                    bgStyle = if (!styleActive) "pill" else bgStyle,
                    textColor = if (!styleActive) "white" else textColor,
                    bottomOffsetPercent = if (!styleActive) 8 else bottomOffset,
                ),
                inPip = false,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 10.dp, vertical = (6 + (bottomOffset * 0.45f).roundToInt()).dp),
            )
        }
    }

    Spacer(Modifier.height(14.dp))
    Column(modifier = Modifier.alpha(if (styleActive) 1f else 0.5f)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("FONT SIZE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("$fontScale%", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = fontScale.toFloat(),
            enabled = styleActive,
            onValueChange = { raw ->
                val snapped = (raw.roundToInt() / 5 * 5).coerceIn(70, 200)
                onFontScaleChange(snapped)
            },
            valueRange = 70f..200f,
        )

        Spacer(Modifier.height(6.dp))
        Text("TEXT COLOR", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green").forEach { (id, lbl) ->
                SubtitleChoiceChip(
                    label = lbl,
                    selected = textColor == id,
                    enabled = styleActive,
                    onClick = { onTextColorChange(id) },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("BACKGROUND STYLE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("none" to "None", "shadow" to "Shadow", "pill" to "Soft Pill", "solid" to "Solid Bar").forEach { (id, lbl) ->
                SubtitleChoiceChip(
                    label = lbl,
                    selected = bgStyle == id,
                    enabled = styleActive,
                    onClick = { onBgStyleChange(id) },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("BOTTOM POSITION", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("$bottomOffset%", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = bottomOffset.toFloat(),
            enabled = styleActive,
            onValueChange = { raw ->
                val clamped = raw.roundToInt().coerceIn(0, 35)
                onBottomOffsetChange(clamped)
            },
            valueRange = 0f..35f,
        )
    }

    Spacer(Modifier.height(12.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("SUBTITLE DELAY SYNC", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(
            text = if (delayMs > 0) "+${delayMs}ms" else "${delayMs}ms",
            color = scheme.onSurface,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(-500 to "-500ms", -100 to "-100ms", 0 to "0ms", 100 to "+100ms", 500 to "+500ms").forEach { (delta, lbl) ->
            SubtitleChoiceChip(
                label = lbl,
                selected = delta == 0 && delayMs == 0,
                enabled = true,
                onClick = {
                    val next = if (delta == 0) 0 else (delayMs + delta).coerceIn(-5000, 5000)
                    onDelayChange(next)
                },
            )
        }
    }
    Slider(
        value = delayMs.toFloat(),
        onValueChange = { raw ->
            val snapped = (raw.roundToInt() / 50 * 50).coerceIn(-5000, 5000)
            onDelayChange(snapped)
        },
        valueRange = -5000f..5000f,
    )
}

@Composable
private fun SubtitleChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        selected -> scheme.primaryContainer
        else -> scheme.surfaceContainer
    }
    val fg = when {
        selected -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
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

private fun parseWebSubBypassHosts(raw: String): Set<String> =
    raw.split(',')
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .toSet()
