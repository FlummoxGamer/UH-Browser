package app.harvester.companion.settings.video

import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.media.PlayerCustomizeDialog
import app.harvester.companion.media.PlayerSubtitleConfig
import app.harvester.companion.media.SubtitleOverlayText
import app.harvester.companion.media.UhPlaybackResumeStore
import app.harvester.companion.media.UhPlayerCustomStore
import app.harvester.companion.privacy.UhPrivacyController
import app.harvester.companion.settings.components.SettingsCategory
import app.harvester.companion.settings.components.SettingsRow
import app.harvester.companion.settings.components.SettingsSwitchRow
import app.harvester.companion.settings.components.UhSettingsCardGroup
import app.harvester.companion.settings.components.UhSettingsDivider
import app.harvester.companion.settings.components.UhSettingsScaffold
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

private enum class VideoOptionModal {
    NONE,
    DOUBLE_TAP_SKIP,
    HOLD_SPEED,
    ASPECT_MODE,
    HUD_TIMEOUT,
    SUB_FONT_SCALE,
    SUB_BG_STYLE,
    PLAYER_CUSTOMIZE,
    HIDDEN_TOOLBAR_SITES,
}

// --- Section: VideoOptionsActivity ---

class VideoOptionsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )

        setContent {
            UHTheme {
                val context = LocalContext.current
                SettingsPrefs.runDefaultsMigrationIfNeeded(context)

                var customConfig by remember { mutableStateOf(UhPlayerCustomStore.load(context)) }
                var defaultAspect by remember {
                    mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, "fit"))
                }
                var seekStepSec by remember {
                    mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, 10).coerceIn(5, 30))
                }
                var holdBoostSpeed by remember {
                    mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, "2.0"))
                }
                var subFontScale by remember {
                    mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, 100).coerceIn(70, 180))
                }
                var subBgStyle by remember {
                    mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, "none"))
                }
                var hiddenToolbarHosts by remember {
                    mutableStateOf(SettingsPrefs.getStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS))
                }
                var activeModal by remember { mutableStateOf(VideoOptionModal.NONE) }

                UhSettingsScaffold(title = "Video Options", onBack = { finish() }) {
                    // --- Section: WebVideo ---
                    SettingsCategory("Web Video")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Show Video Toolbar",
                            subtitle = "Show floating controls below playing webpage videos",
                            key = SettingsPrefs.K_VIDEO_EDGE_ASSISTANT,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_24,
                            insideCard = true,
                        )
                        VideoToolbarPreviewCard()
                        if (hiddenToolbarHosts.isNotEmpty()) {
                            UhSettingsDivider()
                            SettingsRow(
                                title = "Hidden Video Toolbar Sites",
                                subtitle = "${hiddenToolbarHosts.size} site(s) hidden — tap to restore",
                                iconRes = UhIconId.UH_IC_PG_SITE_CONTROLS_24,
                                showChevron = true,
                                insideCard = true,
                                onClick = { activeModal = VideoOptionModal.HIDDEN_TOOLBAR_SITES },
                            )
                        }
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Auto-Rotate Fullscreen Video",
                            subtitle = "Rotate wide videos to landscape and keep vertical videos in portrait",
                            key = SettingsPrefs.K_VIDEO_AUTO_ROTATE,
                            default = true,
                            iconRes = UhIconId.UH_IC_DEVICE_MOBILE_24,
                            insideCard = true,
                        )
                    }

                    // --- Section: SharedPlaybackAndGestures ---
                    SettingsCategory("Shared Playback, Gestures & PiP")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Picture-in-Picture (PiP)",
                            subtitle = "Float playing videos in a mini window with quick media controls",
                            key = SettingsPrefs.K_PIP_ENABLED,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_PIP_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Background Playback",
                            subtitle = "Keep audio playing when minimized or screen is locked",
                            key = SettingsPrefs.K_BACKGROUND_PLAY,
                            default = true,
                            iconRes = UhIconId.UH_IC_PLAY_24,
                            insideCard = true,
                            onChanged = { UhPrivacyController.applyAllToEngine(context) },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Keep Screen Awake",
                            subtitle = "Prevent the display from sleeping during video playback",
                            key = SettingsPrefs.K_VIDEO_KEEP_AWAKE,
                            default = true,
                            iconRes = UhIconId.UH_IC_SLEEP_MOON_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Vertical Edge Swipe (Brightness & Volume)",
                            subtitle = "Swipe left edge for brightness and right edge for volume in fullscreen",
                            key = SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_BRIGHTNESS_24,
                            insideCard = true,
                            onChanged = { customConfig = customConfig.copy(swipeBrVolEnabled = it) },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Double-Tap to Skip",
                            subtitle = if (customConfig.doubleTapEnabled) "On • $seekStepSec seconds per skip" else "Off",
                            iconRes = UhIconId.UH_IC_VIDEO_DOUBLE_TAP_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.DOUBLE_TAP_SKIP },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Hold to Boost Speed",
                            subtitle = if (customConfig.holdBoostEnabled) "On • ${holdBoostSpeed}x speed while holding" else "Off",
                            iconRes = UhIconId.UH_IC_VIDEO_SPEED_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.HOLD_SPEED },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Horizontal Swipe to Seek",
                            subtitle = "Drag horizontally across fullscreen videos to scrub",
                            key = SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK,
                            default = false,
                            iconRes = UhIconId.UH_IC_VIDEO_SWIPE_24,
                            insideCard = true,
                            onChanged = { customConfig = customConfig.copy(swipeSeekEnabled = it) },
                        )
                    }

                    // --- Section: NativePlayerForLocalAndDownloadedVideos ---
                    SettingsCategory("UH Native Player (Downloaded & Local Videos)")
                    UhSettingsCardGroup {
                        SettingsRow(
                            title = "Customize UH Player",
                            subtitle = "Preset: ${customConfig.preset.label} • Auto-hide: ${UhPlayerCustomStore.formatTimeoutLabel(customConfig.hudTimeoutMs)}",
                            iconRes = UhIconId.UH_IC_VIDEO_CUSTOMIZE_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.PLAYER_CUSTOMIZE },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "HUD Auto-Hide Delay",
                            subtitle = UhPlayerCustomStore.formatTimeoutLabel(customConfig.hudTimeoutMs),
                            iconRes = UhIconId.UH_IC_VIDEO_SLEEP_TIMER_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.HUD_TIMEOUT },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Subtitle Background Style",
                            subtitle = when (subBgStyle) {
                                "shadow" -> "Drop shadow — crisp readable shadow"
                                "pill" -> "Soft pill — translucent dark backdrop"
                                "solid" -> "Solid bar — opaque dark backdrop"
                                else -> "None — clean borderless text"
                            },
                            iconRes = UhIconId.UH_IC_VIDEO_SUBTITLE_STYLE_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.SUB_BG_STYLE },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Subtitle Font Size",
                            subtitle = "$subFontScale% subtitle scale",
                            iconRes = UhIconId.UH_IC_ACCESSIBILITY_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.SUB_FONT_SCALE },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Default Aspect Mode",
                            subtitle = when (defaultAspect) {
                                "fill" -> "Fill — zoom to fill screen edges"
                                "stretch" -> "Stretch — match full viewport"
                                else -> "Fit — preserve original aspect ratio"
                            },
                            iconRes = UhIconId.UH_IC_VIDEO_ASPECT_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.ASPECT_MODE },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Audio Volume Boost (up to 200%)",
                            subtitle = "Enable extra loudness gain slider in UH Native Player",
                            key = SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_AUDIO_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Remember Playback Position",
                            subtitle = "Resume downloaded and local videos from where you left off",
                            key = SettingsPrefs.K_VIDEO_RESUME_MEMORY,
                            default = true,
                            iconRes = UhIconId.IC_HISTORY,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Clear Saved Video Positions",
                            subtitle = "Reset all remembered timestamps in UH Native Player",
                            iconRes = UhIconId.UH_IC_DELETE_24,
                            insideCard = true,
                            onClick = {
                                UhPlaybackResumeStore.clearAll(context)
                                Toast.makeText(context, "Saved video positions cleared", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // --- Section: OptionDialogs ---
                when (activeModal) {
                    VideoOptionModal.DOUBLE_TAP_SKIP -> ToggleChoiceDialog(
                        title = "Double-Tap to Skip",
                        iconRes = UhIconId.UH_IC_VIDEO_DOUBLE_TAP_24,
                        toggleLabel = "Enable Double-Tap to Skip",
                        enabled = customConfig.doubleTapEnabled,
                        options = listOf("5" to "5 seconds", "10" to "10 seconds (Default)", "15" to "15 seconds", "30" to "30 seconds"),
                        selectedKey = seekStepSec.toString(),
                        onSave = { enabled, key ->
                            val sec = key.toIntOrNull() ?: 10
                            seekStepSec = sec
                            customConfig = customConfig.copy(doubleTapEnabled = enabled)
                            SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, enabled)
                            SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, sec)
                            activeModal = VideoOptionModal.NONE
                        },
                        onDismiss = { activeModal = VideoOptionModal.NONE },
                    )

                    VideoOptionModal.HOLD_SPEED -> ToggleChoiceDialog(
                        title = "Hold to Boost Speed",
                        iconRes = UhIconId.UH_IC_VIDEO_SPEED_24,
                        toggleLabel = "Enable Hold to Boost Speed",
                        enabled = customConfig.holdBoostEnabled,
                        options = listOf("1.5" to "1.5x speed", "2.0" to "2.0x speed (Default)", "2.5" to "2.5x speed", "3.0" to "3.0x speed"),
                        selectedKey = holdBoostSpeed,
                        onSave = { enabled, key ->
                            holdBoostSpeed = key
                            customConfig = customConfig.copy(holdBoostEnabled = enabled)
                            SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, enabled)
                            SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, key)
                            activeModal = VideoOptionModal.NONE
                        },
                        onDismiss = { activeModal = VideoOptionModal.NONE },
                    )

                    VideoOptionModal.ASPECT_MODE -> VideoRadioChoiceDialog(
                        title = "Default Aspect Mode",
                        iconRes = UhIconId.UH_IC_VIDEO_ASPECT_24,
                        options = listOf(
                            "fit" to "Fit — preserve original aspect ratio",
                            "fill" to "Fill — crop to fill screen edges",
                            "stretch" to "Stretch — fill entire viewport",
                        ),
                        selectedKey = defaultAspect,
                        onSelect = { key ->
                            defaultAspect = key
                            SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, key)
                            activeModal = VideoOptionModal.NONE
                        },
                        onDismiss = { activeModal = VideoOptionModal.NONE },
                    )

                    VideoOptionModal.HUD_TIMEOUT -> VideoRadioChoiceDialog(
                        title = "HUD Auto-Hide Delay",
                        iconRes = UhIconId.UH_IC_VIDEO_SLEEP_TIMER_24,
                        options = UhPlayerCustomStore.timeoutChoices.map { (ms, _) ->
                            ms.toString() to UhPlayerCustomStore.formatTimeoutLabel(ms)
                        },
                        selectedKey = customConfig.hudTimeoutMs.toString(),
                        onSelect = { key ->
                            val ms = key.toLongOrNull() ?: 3000L
                            val updated = customConfig.copy(hudTimeoutMs = ms)
                            customConfig = updated
                            UhPlayerCustomStore.save(context, updated)
                            activeModal = VideoOptionModal.NONE
                        },
                        onDismiss = { activeModal = VideoOptionModal.NONE },
                    )

                    VideoOptionModal.SUB_BG_STYLE -> SubtitleStylePreviewDialog(
                        selectedStyle = subBgStyle,
                        fontScalePercent = subFontScale,
                        onSelect = { styleId ->
                            subBgStyle = styleId
                            SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, styleId)
                            activeModal = VideoOptionModal.NONE
                        },
                        onDismiss = { activeModal = VideoOptionModal.NONE },
                    )

                    VideoOptionModal.SUB_FONT_SCALE -> {
                        var draftScale by remember(subFontScale) { mutableIntStateOf(subFontScale) }
                        AlertDialog(
                            onDismissRequest = { activeModal = VideoOptionModal.NONE },
                            icon = { Icon(uhIconPainter(UhIconId.UH_IC_ACCESSIBILITY_24), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) },
                            title = { Text("Subtitle Font Size") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(74.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Brush.linearGradient(listOf(ComposeColor(0xFF1F2A38), ComposeColor(0xFF101319)))),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        SubtitleOverlayText(
                                            text = "Sample Subtitle ($draftScale%)",
                                            config = PlayerSubtitleConfig(fontScalePercent = draftScale, bgStyle = subBgStyle),
                                            inPip = false,
                                        )
                                    }
                                    Slider(
                                        value = draftScale.toFloat(),
                                        onValueChange = { draftScale = it.roundToInt().coerceIn(70, 180) },
                                        valueRange = 70f..180f,
                                        steps = 10,
                                    )
                                }
                            },
                            dismissButton = { TextButton(onClick = { activeModal = VideoOptionModal.NONE }) { Text("Cancel") } },
                            confirmButton = {
                                TextButton(onClick = {
                                    subFontScale = draftScale
                                    SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, draftScale)
                                    activeModal = VideoOptionModal.NONE
                                }) { Text("Apply") }
                            },
                        )
                    }

                    VideoOptionModal.PLAYER_CUSTOMIZE -> PlayerCustomizeDialog(
                        initialConfig = customConfig,
                        onSave = { updated ->
                            customConfig = updated
                            UhPlayerCustomStore.save(context, updated)
                            activeModal = VideoOptionModal.NONE
                        },
                        onDismiss = { activeModal = VideoOptionModal.NONE },
                    )

                    VideoOptionModal.HIDDEN_TOOLBAR_SITES -> AlertDialog(
                        onDismissRequest = { activeModal = VideoOptionModal.NONE },
                        title = { Text("Hidden Video Toolbar Sites") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Tap a site to show the Video Toolbar there again.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                hiddenToolbarHosts.sorted().forEach { host ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                val updated = hiddenToolbarHosts - host
                                                hiddenToolbarHosts = updated
                                                SettingsPrefs.setStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS, updated)
                                                if (updated.isEmpty()) activeModal = VideoOptionModal.NONE
                                            }
                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(host, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                        Text("Restore", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                hiddenToolbarHosts = emptySet()
                                SettingsPrefs.setStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS, emptySet())
                                activeModal = VideoOptionModal.NONE
                            }) { Text("Restore All") }
                        },
                        confirmButton = { TextButton(onClick = { activeModal = VideoOptionModal.NONE }) { Text("Done") } },
                    )

                    VideoOptionModal.NONE -> Unit
                }
            }
        }
    }
}

// --- Section: PreviewAndDialogComponents ---

@Composable
private fun VideoToolbarPreviewCard() {
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(ComposeColor(0xFF14161A)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier.size(40.dp).clip(CircleShape).background(ComposeColor(0xFF2B2E35)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_PLAY_24), null, tint = ComposeColor(0xFF14161A), modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        Box(Modifier.fillMaxWidth(0.75f).height(9.dp).clip(CircleShape).background(ComposeColor(0xFF24272E)))
                        Box(Modifier.fillMaxWidth(0.52f).height(9.dp).clip(CircleShape).background(ComposeColor(0xFF24272E)))
                    }
                    Surface(shape = CircleShape, color = accent, shadowElevation = 4.dp) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(uhIconPainter(UhIconId.UH_IC_DOWNLOADS_24), null, tint = onAccent, modifier = Modifier.size(14.dp))
                            Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24), null, tint = onAccent, modifier = Modifier.size(14.dp))
                            Icon(uhIconPainter(UhIconId.UH_IC_FULLSCREEN_24), null, tint = onAccent, modifier = Modifier.size(14.dp))
                            Icon(uhIconPainter(UhIconId.UH_IC_MORE_24), null, tint = onAccent, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Display a floating toolbar while videos are playing for easier control",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SubtitleStylePreviewDialog(
    selectedStyle: String,
    fontScalePercent: Int,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val styles = listOf(
        Triple("none", "None (Default)", "Clean borderless text"),
        Triple("shadow", "Shadow", "Crisp drop shadow for bright scenes"),
        Triple("pill", "Soft Pill", "Translucent rounded backdrop"),
        Triple("solid", "Solid Bar", "High-contrast dark bar"),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_SUBTITLE_STYLE_24), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) },
        title = { Text("Subtitle Background Style") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                styles.forEach { (id, title, desc) ->
                    val selected = id == selectedStyle
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onSelect(id) },
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Brush.horizontalGradient(listOf(ComposeColor(0xFF2E3B4E), ComposeColor(0xFF566B82), ComposeColor(0xFF232C3A)))),
                                contentAlignment = Alignment.Center,
                            ) {
                                SubtitleOverlayText(
                                    text = "Sample subtitle preview",
                                    config = PlayerSubtitleConfig(fontScalePercent = fontScalePercent.coerceAtMost(110), bgStyle = id),
                                    inPip = false,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                    Text(desc, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                RadioButton(selected = selected, onClick = { onSelect(id) })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ToggleChoiceDialog(
    title: String,
    iconRes: Int,
    toggleLabel: String,
    enabled: Boolean,
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSave: (Boolean, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftEnabled by remember(enabled) { mutableStateOf(enabled) }
    var draftKey by remember(selectedKey) { mutableStateOf(selectedKey) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(uhIconPainter(iconRes), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { draftEnabled = !draftEnabled }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(toggleLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Switch(checked = draftEnabled, onCheckedChange = { draftEnabled = it })
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                options.forEach { (key, label) ->
                    val selected = key == draftKey
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = draftEnabled) { draftKey = key }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, enabled = draftEnabled, onClick = { draftKey = key })
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = label,
                            fontSize = 14.sp,
                            color = if (draftEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                        )
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { onSave(draftEnabled, draftKey) }) { Text("Save") } },
    )
}

@Composable
private fun VideoRadioChoiceDialog(
    title: String,
    iconRes: Int,
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(uhIconPainter(iconRes), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                options.forEach { (key, label) ->
                    val selected = key == selectedKey
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onSelect(key) }.padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = { onSelect(key) })
                        Spacer(Modifier.width(6.dp))
                        Text(label, fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
