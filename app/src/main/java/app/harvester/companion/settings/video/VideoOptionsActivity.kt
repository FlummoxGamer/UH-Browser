package app.harvester.companion.settings.video

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHApp
import app.harvester.companion.privacy.UhPrivacyController
import app.harvester.companion.settings.components.SettingsCategory
import app.harvester.companion.settings.components.SettingsRow
import app.harvester.companion.settings.components.SettingsSwitchRow
import app.harvester.companion.settings.components.UhSettingsCardGroup
import app.harvester.companion.settings.components.UhSettingsDivider
import app.harvester.companion.settings.components.UhSettingsScaffold
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId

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

                UhSettingsScaffold(
                    title = "Video Options",
                    onBack = { finish() },
                ) {
                    SettingsCategory("Fullscreen & Player Controls")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Enhanced Fullscreen Overlay",
                            subtitle = "Show frosted player HUD with speed, aspect, screen lock, tracks, PiP, and UH Player handoff",
                            key = SettingsPrefs.K_VIDEO_FS_OVERLAY,
                            default = true,
                            iconRes = UhIconId.UH_IC_FULLSCREEN_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Auto-Rotate Fullscreen Video",
                            subtitle = "Rotate wide videos to landscape automatically and keep vertical shorts in portrait",
                            key = SettingsPrefs.K_VIDEO_AUTO_ROTATE,
                            default = true,
                            iconRes = UhIconId.UH_IC_DEVICE_MOBILE_24,
                            insideCard = true,
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Fullscreen Touch Gestures",
                            subtitle = "Swipe left for brightness, swipe right for volume, and double-tap edges to seek ±10s",
                            key = SettingsPrefs.K_VIDEO_GESTURES,
                            default = true,
                            iconRes = UhIconId.UH_IC_LIGHTNING_24,
                            insideCard = true,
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

                    SettingsCategory("Playback & Media Controls")
                    UhSettingsCardGroup {
                        SettingsSwitchRow(
                            title = "Background Playback",
                            subtitle = "Keep video and audio playing when minimized or screen is off, with notification & lock-screen player",
                            key = SettingsPrefs.K_BACKGROUND_PLAY,
                            default = true,
                            iconRes = UhIconId.UH_IC_PLAY_24,
                            insideCard = true,
                            onChanged = { UhPrivacyController.applyAllToEngine(context) },
                        )
                        UhSettingsDivider()
                        SettingsSwitchRow(
                            title = "Picture-in-Picture (PiP)",
                            subtitle = "Float playing fullscreen videos in a mini window when switching apps",
                            key = SettingsPrefs.K_PIP_ENABLED,
                            default = true,
                            iconRes = UhIconId.UH_IC_VIDEO_24,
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
