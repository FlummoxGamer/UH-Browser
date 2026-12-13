package app.harvester.companion.settings.video

import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHApp
import app.harvester.companion.media.PlayerCustomizeDialog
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
    SEEK_STEP,
    HOLD_SPEED,
    ASPECT_MODE,
    HUD_TIMEOUT,
    SUB_FONT_SCALE,
    SUB_BG_STYLE,
    PLAYER_CUSTOMIZE,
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
                    mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, "pill"))
                }
                var activeModal by remember { mutableStateOf(VideoOptionModal.NONE) }

                UhSettingsScaffold(
                    title = "Video Options",
                    onBack = { finish() },
                ) {
                    // --- Section: WebpagePlayerAndMediaAssistant ---
                    SettingsCategory("Webpage Video & Edge Assistant")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Adaptive Media Edge Assistant",
                            subtitle = "Show a compact edge handle near playing videos to toggle fullscreen, PiP, UH Player, or UH Downloader",
                            key = SettingsPrefs.K_VIDEO_EDGE_ASSISTANT,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Enhanced Fullscreen Overlay",
                            subtitle = "Replace the site's fullscreen controls with UH overlay controls instead of the site's own player",
                            key = SettingsPrefs.K_VIDEO_FS_OVERLAY,
                            default = false,
                            iconRes = UhIconId.UH_IC_FULLSCREEN_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Auto-Rotate Fullscreen Video",
                            subtitle = "Rotate wide videos to landscape automatically and keep vertical videos in portrait",
                            key = SettingsPrefs.K_VIDEO_AUTO_ROTATE,
                            default = true,
                            iconRes = UhIconId.UH_IC_DEVICE_MOBILE_24,
                            insideCard = true,
                        )
                    }

                    // --- Section: SplitTouchGestures ---
                    SettingsCategory("Player Touch Gestures")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Double-Tap to Skip",
                            subtitle = "Double-tap left or right side of the video to jump back or forward",
                            key = SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_DOUBLE_TAP_24,
                            insideCard = true,
                            onChanged = { customConfig = customConfig.copy(doubleTapEnabled = it) },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Hold Screen for Speed Boost",
                            subtitle = "Press and hold anywhere on the player to speed up temporarily",
                            key = SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_SPEED_24,
                            insideCard = true,
                            onChanged = { customConfig = customConfig.copy(holdBoostEnabled = it) },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Horizontal Swipe to Seek",
                            subtitle = "Drag horizontally across the frame to scrub forward or back",
                            key = SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK,
                            default = false,
                            iconRes = UhIconId.UH_IC_VIDEO_SWIPE_24,
                            insideCard = true,
                            onChanged = { customConfig = customConfig.copy(swipeSeekEnabled = it) },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Vertical Edge Swipe (Brightness & Volume)",
                            subtitle = "Drag vertically on the left edge for brightness and right edge for volume",
                            key = SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL,
                            default = false,
                            iconRes = UhIconId.UH_IC_VIDEO_BRIGHTNESS_24,
                            insideCard = true,
                            onChanged = { customConfig = customConfig.copy(swipeBrVolEnabled = it) },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Double-Tap Seek Step",
                            subtitle = "$seekStepSec seconds per double-tap or skip button press",
                            iconRes = UhIconId.UH_IC_MEDIA_FORWARD10_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.SEEK_STEP },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Hold-to-Boost Speed",
                            subtitle = "${holdBoostSpeed}x speed while pressing and holding the video",
                            iconRes = UhIconId.UH_IC_LIGHTNING_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.HOLD_SPEED },
                        )
                    }

                    // --- Section: NativeUhPlayer ---
                    SettingsCategory("UH Native Player")
                    UhSettingsCardGroup {
                        SettingsRow(
                            title = "Customize UH Native Player",
                            subtitle = "Preset: ${customConfig.preset.label} • HUD delay ${UhPlayerCustomStore.formatTimeoutLabel(customConfig.hudTimeoutMs)}",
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
                            title = "Keep Screen Awake",
                            subtitle = "Prevent the display from dimming or sleeping while playing video",
                            key = SettingsPrefs.K_VIDEO_KEEP_AWAKE,
                            default = true,
                            iconRes = UhIconId.UH_IC_SLEEP_MOON_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Resume Playback Memory",
                            subtitle = "Remember where you stopped watching and resume from that exact spot",
                            key = SettingsPrefs.K_VIDEO_RESUME_MEMORY,
                            default = true,
                            iconRes = UhIconId.IC_HISTORY,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Audio Volume Boost (up to 200%)",
                            subtitle = "Enable extra loudness gain slider inside the UH Native Player audio menu",
                            key = SettingsPrefs.K_VIDEO_AUDIO_BOOST_ENABLED,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_AUDIO_24,
                            insideCard = true,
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
                            title = "Subtitle Background Style",
                            subtitle = when (subBgStyle) {
                                "shadow" -> "Drop shadow — crisp text without box"
                                "solid" -> "Solid dark bar — maximum readability"
                                "none" -> "Clean text — minimal borderless captions"
                                else -> "Soft pill — translucent dark backdrop"
                            },
                            iconRes = UhIconId.UH_IC_VIDEO_SUBTITLE_STYLE_24,
                            showChevron = true,
                            insideCard = true,
                            onClick = { activeModal = VideoOptionModal.SUB_BG_STYLE },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Clear Saved Video Positions",
                            subtitle = "Reset all remembered playback timestamps in UH Native Player",
                            iconRes = UhIconId.UH_IC_DELETE_24,
                            insideCard = true,
                            onClick = {
                                UhPlaybackResumeStore.clearAll(context)
                                Toast.makeText(context, "Saved video positions cleared", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }

                    // --- Section: PlaybackAndPip ---
                    SettingsCategory("Background Play, Notifications & PiP")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Background Playback",
                            subtitle = "Keep video and audio playing when minimized or screen is off, synced with notification controls",
                            key = SettingsPrefs.K_BACKGROUND_PLAY,
                            default = true,
                            iconRes = UhIconId.UH_IC_PLAY_24,
                            insideCard = true,
                            onChanged = { UhPrivacyController.applyAllToEngine(context) },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Picture-in-Picture (PiP)",
                            subtitle = "Float playing videos in a mini window when leaving UH Browser or tapping PiP",
                            key = SettingsPrefs.K_PIP_ENABLED,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_PIP_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Prefer UH Player for PiP",
                            subtitle = "Switch automatically to UH Native Player for PiP instead of webpage Picture-in-Picture",
                            key = SettingsPrefs.K_VIDEO_PREFER_NATIVE_PIP,
                            default = false,
                            iconRes = UhIconId.UH_IC_OPEN_IN_APP_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Autoplay Videos",
                            subtitle = "Allow websites to play video and audio automatically",
                            key = SettingsPrefs.K_AUTOPLAY,
                            default = false,
                            iconRes = UhIconId.UH_IC_AUTOPLAY_24,
                            insideCard = true,
                            onChanged = {
                                (context.applicationContext as? UHApp)?.components?.sitePermissionRules?.notifyRulesChanged()
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // --- Section: Material3OptionDialogs ---

                when (activeModal) {
                    VideoOptionModal.SEEK_STEP -> {
                        VideoRadioChoiceDialog(
                            title = "Double-Tap Seek Step",
                            iconRes = UhIconId.UH_IC_MEDIA_FORWARD10_24,
                            options = listOf(
                                "5" to "5 seconds",
                                "10" to "10 seconds (Recommended)",
                                "15" to "15 seconds",
                                "30" to "30 seconds",
                            ),
                            selectedKey = seekStepSec.toString(),
                            onSelect = { key ->
                                val sec = key.toIntOrNull() ?: 10
                                seekStepSec = sec
                                SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, sec)
                                activeModal = VideoOptionModal.NONE
                            },
                            onDismiss = { activeModal = VideoOptionModal.NONE },
                        )
                    }

                    VideoOptionModal.HOLD_SPEED -> {
                        VideoRadioChoiceDialog(
                            title = "Hold-to-Boost Speed",
                            iconRes = UhIconId.UH_IC_LIGHTNING_24,
                            options = listOf(
                                "1.5" to "1.5x",
                                "2.0" to "2.0x (Recommended)",
                                "2.5" to "2.5x",
                                "3.0" to "3.0x",
                            ),
                            selectedKey = holdBoostSpeed,
                            onSelect = { key ->
                                holdBoostSpeed = key
                                SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, key)
                                activeModal = VideoOptionModal.NONE
                            },
                            onDismiss = { activeModal = VideoOptionModal.NONE },
                        )
                    }

                    VideoOptionModal.ASPECT_MODE -> {
                        VideoRadioChoiceDialog(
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
                    }

                    VideoOptionModal.HUD_TIMEOUT -> {
                        VideoRadioChoiceDialog(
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
                    }

                    VideoOptionModal.SUB_BG_STYLE -> {
                        VideoRadioChoiceDialog(
                            title = "Subtitle Background Style",
                            iconRes = UhIconId.UH_IC_VIDEO_SUBTITLE_STYLE_24,
                            options = listOf(
                                "pill" to "Soft pill — translucent dark backdrop",
                                "shadow" to "Drop shadow — crisp text without box",
                                "solid" to "Solid dark bar — maximum contrast",
                                "none" to "Clean text — minimal borderless captions",
                            ),
                            selectedKey = subBgStyle,
                            onSelect = { key ->
                                subBgStyle = key
                                SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, key)
                                activeModal = VideoOptionModal.NONE
                            },
                            onDismiss = { activeModal = VideoOptionModal.NONE },
                        )
                    }

                    VideoOptionModal.SUB_FONT_SCALE -> {
                        var draftScale by remember(subFontScale) { mutableIntStateOf(subFontScale) }
                        AlertDialog(
                            onDismissRequest = { activeModal = VideoOptionModal.NONE },
                            icon = {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_ACCESSIBILITY_24),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp),
                                )
                            },
                            title = { Text("Subtitle Font Size") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = androidx.compose.ui.graphics.Color(0xE6101319),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = "Sample Subtitle Preview ($draftScale%)",
                                            color = androidx.compose.ui.graphics.Color.White,
                                            fontSize = (15f * (draftScale / 100f)).sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(14.dp),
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
                            dismissButton = {
                                TextButton(onClick = { activeModal = VideoOptionModal.NONE }) { Text("Cancel") }
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        subFontScale = draftScale
                                        SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, draftScale)
                                        activeModal = VideoOptionModal.NONE
                                    },
                                ) {
                                    Text("Apply")
                                }
                            },
                        )
                    }

                    VideoOptionModal.PLAYER_CUSTOMIZE -> {
                        PlayerCustomizeDialog(
                            initialConfig = customConfig,
                            onSave = { updated ->
                                customConfig = updated
                                UhPlayerCustomStore.save(context, updated)
                                activeModal = VideoOptionModal.NONE
                            },
                            onDismiss = { activeModal = VideoOptionModal.NONE },
                        )
                    }

                    VideoOptionModal.NONE -> Unit
                }
            }
        }
    }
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
        icon = {
            Icon(
                painter = uhIconPainter(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
        },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                options.forEach { (key, label) ->
                    val selected = key == selectedKey
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(key) }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = { onSelect(key) })
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = label,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
