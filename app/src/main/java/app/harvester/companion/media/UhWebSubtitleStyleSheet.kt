package app.harvester.companion.media

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

// --- Section: AdaptiveWebSubtitleSheet ---

/**
 * Adaptive Material 3 web subtitle sheet:
 * - Portrait: ModalBottomSheet using polished single-column tabs.
 * - Landscape: Centered modal panel with a compact single-row header and scrollable two-column tabs.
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
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clickable(onClick = onDismiss),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = scheme.surfaceContainerHigh,
                    contentColor = scheme.onSurface,
                    border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.92f)
                        .widthIn(min = 500.dp, max = 760.dp)
                        .fillMaxHeight(0.92f)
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

    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Tracks, 1 = Sync, 2 = Style
    var trackQuery by rememberSaveable { mutableStateOf("") }
    var syncStepMs by rememberSaveable { mutableIntStateOf(100) }

    var globalOverride by remember {
        mutableStateOf(SettingsPrefs.getBool(context, SettingsPrefs.K_WEB_SUB_OVERRIDE_ENABLED, false))
    }
    var fontScale by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 125).coerceIn(70, 200))
    }
    var textColor by remember {
        mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white"))
    }
    var bgStyle by remember {
        mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "shadow"))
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
        fontScale = 125
        textColor = "white"
        bgStyle = "shadow"
        bottomOffset = 8
        SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 125)
        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white")
        SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "shadow")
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
            .padding(horizontal = if (isLandscape) 16.dp else 18.dp)
            .padding(top = if (isLandscape) 10.dp else 0.dp, bottom = if (isLandscape) 10.dp else 16.dp),
    ) {
        if (isLandscape) {
            // Compact single-row landscape header: title/custom tag + inline tabs + Reset & Done
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(0.32f),
                ) {
                    Text(
                        text = "Subtitles",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (styleActiveHere) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = scheme.primaryContainer,
                        ) {
                            Text(
                                text = "Custom",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onPrimaryContainer,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = scheme.surfaceContainerHighest,
                    modifier = Modifier.weight(0.42f),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        SubtitleTabButton("Tracks", selectedTab == 0, compact = true, modifier = Modifier.weight(1f)) { selectedTab = 0 }
                        SubtitleTabButton("Sync", selectedTab == 1, compact = true, modifier = Modifier.weight(1f)) { selectedTab = 1 }
                        SubtitleTabButton("Style", selectedTab == 2, compact = true, modifier = Modifier.weight(1f)) { selectedTab = 2 }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { resetAllPreferences() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("Reset", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Done", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
            Spacer(Modifier.height(8.dp))
        } else {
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
            }

            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = scheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SubtitleTabButton("Tracks", selectedTab == 0, compact = false, modifier = Modifier.weight(1f)) { selectedTab = 0 }
                    SubtitleTabButton("Sync", selectedTab == 1, compact = false, modifier = Modifier.weight(1f)) { selectedTab = 1 }
                    SubtitleTabButton("Style", selectedTab == 2, compact = false, modifier = Modifier.weight(1f)) { selectedTab = 2 }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isLandscape) Modifier.weight(1f) else Modifier.heightIn(max = 420.dp)),
        ) {
            when (selectedTab) {
                0 -> SubtitleTracksTab(
                    tracks = media.subtitles,
                    activeTrack = activeSubTrack,
                    query = trackQuery,
                    onQueryChange = { trackQuery = it },
                    onSelectTrack = { idx -> UhMediaController.selectSubtitleTrack(idx) },
                    isLandscape = isLandscape,
                )
                1 -> SubtitleSyncStepperPanel(
                    delayMs = delayMs,
                    stepMs = syncStepMs,
                    isLandscape = isLandscape,
                    onStepSizeChange = { syncStepMs = it },
                    onStep = { delta -> updateDelay(delayMs + delta) },
                    onReset = { updateDelay(0) },
                    onSliderChange = { updateDelay(it) },
                )
                else -> SubtitleStylePanel(
                    host = host,
                    isPrivate = isPrivate,
                    globalOverride = globalOverride,
                    styleActiveHere = styleActiveHere,
                    fontScale = fontScale,
                    textColor = textColor,
                    bgStyle = bgStyle,
                    bottomOffset = bottomOffset,
                    isLandscape = isLandscape,
                    onToggleSiteOverride = onToggleSite,
                    onToggleGlobalOverride = onToggleGlobal,
                    onFontScaleChange = onScaleChange,
                    onTextColorChange = onColorChange,
                    onBgStyleChange = onBgChange,
                    onBottomOffsetChange = onOffsetChange,
                )
            }
        }

        if (!isLandscape) {
            Spacer(Modifier.height(12.dp))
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

private fun parseHostCsv(raw: String): Set<String> =
    raw.split(',')
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .toSet()
