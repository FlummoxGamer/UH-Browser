package app.harvester.companion.settings.video

import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHApp
import app.harvester.companion.media.UhPlaybackResumeStore
import app.harvester.companion.privacy.UhPrivacyController
import app.harvester.companion.settings.components.SettingsCategory
import app.harvester.companion.settings.components.SettingsRow
import app.harvester.companion.settings.components.SettingsSwitchRow
import app.harvester.companion.settings.components.UhSettingsCardGroup
import app.harvester.companion.settings.components.UhSettingsDivider
import app.harvester.companion.settings.components.UhSettingsScaffold
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId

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

                UhSettingsScaffold(
                    title = "Video Options",
                    onBack = { finish() },
                ) {
                    // --- Section: FullscreenAndGestures ---
                    SettingsCategory("Fullscreen & Gestures")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Enhanced Fullscreen Overlay",
                            subtitle = "Show clean player controls with speed, aspect, screen lock, tracks, PiP, and 1-tap UH Player switch",
                            key = SettingsPrefs.K_VIDEO_FS_OVERLAY,
                            default = true,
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
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Player Touch Gestures",
                            subtitle = "Swipe horizontally to seek, swipe left for brightness, swipe right for volume, double-tap to skip, and press-hold to speed up",
                            key = SettingsPrefs.K_VIDEO_GESTURES,
                            default = true,
                            iconRes = UhIconId.UH_IC_LIGHTNING_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Double-Tap Seek Step",
                            subtitle = "${seekStepSec} seconds per double-tap or skip button press",
                            iconRes = UhIconId.UH_IC_MEDIA_FORWARD10_24,
                            insideCard = true,
                            onClick = {
                                val next = when (seekStepSec) {
                                    5 -> 10
                                    10 -> 15
                                    15 -> 30
                                    else -> 5
                                }
                                seekStepSec = next
                                SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, next)
                            },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Hold-to-Boost Speed",
                            subtitle = "${holdBoostSpeed}x speed while pressing and holding the video",
                            iconRes = UhIconId.UH_IC_VIDEO_SPEED_24,
                            insideCard = true,
                            onClick = {
                                val next = when (holdBoostSpeed) {
                                    "1.5" -> "2.0"
                                    "2.0" -> "2.5"
                                    "2.5" -> "3.0"
                                    else -> "1.5"
                                }
                                holdBoostSpeed = next
                                SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_HOLD_BOOST_SPEED, next)
                            },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Keep Screen Awake",
                            subtitle = "Prevent the display from dimming or sleeping while video is playing",
                            key = SettingsPrefs.K_VIDEO_KEEP_AWAKE,
                            default = true,
                            iconRes = UhIconId.UH_IC_SLEEP_MOON_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Default Aspect Mode",
                            subtitle = when (defaultAspect) {
                                "fill" -> "Fill — zoom to fill screen edges"
                                "stretch" -> "Stretch — match full viewport"
                                else -> "Fit — preserve original aspect ratio"
                            },
                            iconRes = UhIconId.UH_IC_ZOOM_24,
                            insideCard = true,
                            onClick = {
                                val next = when (defaultAspect) {
                                    "fit" -> "fill"
                                    "fill" -> "stretch"
                                    else -> "fit"
                                }
                                defaultAspect = next
                                SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, next)
                            },
                        )
                    }

                    // --- Section: NativeUhPlayer ---
                    SettingsCategory("UH Native Player")
                    UhSettingsCardGroup {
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
                            subtitle = "$subFontScale% — tap to cycle subtitle size",
                            iconRes = UhIconId.UH_IC_ACCESSIBILITY_24,
                            insideCard = true,
                            onClick = {
                                val next = when {
                                    subFontScale < 90 -> 100
                                    subFontScale < 115 -> 125
                                    subFontScale < 145 -> 150
                                    subFontScale < 170 -> 175
                                    else -> 80
                                }
                                subFontScale = next
                                SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SUB_FONT_SCALE, next)
                            },
                        )
                        UhSettingsDivider()
                        SettingsRow(
                            title = "Subtitle Background Style",
                            subtitle = when (subBgStyle) {
                                "shadow" -> "Drop shadow — crisp text without box"
                                "solid" -> "Solid dark bar — maximum readability"
                                "none" -> "Minimal — clean text only"
                                else -> "Soft pill — translucent dark backdrop"
                            },
                            iconRes = UhIconId.UH_IC_APPEARANCE_24,
                            insideCard = true,
                            onClick = {
                                val next = when (subBgStyle) {
                                    "pill" -> "shadow"
                                    "shadow" -> "solid"
                                    "solid" -> "none"
                                    else -> "pill"
                                }
                                subBgStyle = next
                                SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_SUB_BG_STYLE, next)
                            },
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
                    SettingsCategory("Playback & PiP")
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
                            subtitle = "Float playing videos in a mini window when switching apps or tapping PiP",
                            key = SettingsPrefs.K_PIP_ENABLED,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_PIP_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Prefer UH Player for PiP",
                            subtitle = "Use UH Native Player for smoother floating PiP with playback buttons whenever a direct stream is available",
                            key = SettingsPrefs.K_VIDEO_PREFER_NATIVE_PIP,
                            default = true,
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
            }
        }
    }
}
