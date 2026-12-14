package app.harvester.companion.media

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

// --- Section: PlayerCustomizationModels ---

enum class PlayerPreset(
    val id: String,
    val label: String,
    val description: String,
    val hiddenButtons: Set<String>,
    val hudTimeoutMs: Long,
) {
    STANDARD(
        id = "standard",
        label = "Standard",
        description = "Clean everyday player HUD; extra tools stay one tap away in More",
        hiddenButtons = setOf(
            PlayerBtnId.SHARE,
            PlayerBtnId.QUALITY,
            PlayerBtnId.EQUALIZER,
            PlayerBtnId.AB_LOOP,
            PlayerBtnId.REPEAT,
            PlayerBtnId.AUDIO_ONLY,
            PlayerBtnId.SLEEP_TIMER,
        ),
        hudTimeoutMs = 3000L,
    ),
    PRO(
        id = "pro",
        label = "Pro",
        description = "Power-user HUD with Speed, Equalizer, A-B Loop, Repeat, Audio-Only, and Sleep shortcuts on screen",
        hiddenButtons = emptySet(),
        hudTimeoutMs = 5000L,
    ),
    CUSTOM(
        id = "custom",
        label = "Custom",
        description = "Your own visible button layout and auto-hide delay",
        hiddenButtons = emptySet(),
        hudTimeoutMs = 3000L,
    );

    companion object {
        fun fromId(id: String): PlayerPreset = when (id.trim().lowercase()) {
            "standard", "cinema", "minimal" -> STANDARD
            "pro", "power" -> PRO
            "custom" -> CUSTOM
            else -> STANDARD
        }
    }
}

object PlayerBtnId {
    const val ROTATE = "rotate"
    const val PIP = "pip"
    const val SHARE = "share"
    const val TRACKS = "tracks"
    const val QUALITY = "quality"
    const val ASPECT = "aspect"
    const val SPEED = "speed"
    const val EQUALIZER = "equalizer"
    const val AB_LOOP = "ab_loop"
    const val REPEAT = "repeat"
    const val AUDIO_ONLY = "audio_only"
    const val SLEEP_TIMER = "sleep_timer"
    const val MUTE = "mute"
    const val LOCK = "lock"
}

data class PlayerButtonOption(
    val id: String,
    val label: String,
)

data class PlayerUiCustomConfig(
    val preset: PlayerPreset = PlayerPreset.STANDARD,
    val hiddenButtons: Set<String> = PlayerPreset.STANDARD.hiddenButtons,
    val hudTimeoutMs: Long = PlayerPreset.STANDARD.hudTimeoutMs,
    val doubleTapEnabled: Boolean = true,
    val holdBoostEnabled: Boolean = true,
    val swipeSeekEnabled: Boolean = false,
    val swipeBrVolEnabled: Boolean = true,
) {
    fun isVisible(buttonId: String): Boolean = buttonId !in hiddenButtons
}

// --- Section: PlayerCustomizationPrefsStore ---

object UhPlayerCustomStore {

    val allButtonOptions = listOf(
        PlayerButtonOption(PlayerBtnId.ROTATE, "Rotate screen"),
        PlayerButtonOption(PlayerBtnId.PIP, "Picture-in-Picture"),
        PlayerButtonOption(PlayerBtnId.SHARE, "Share video"),
        PlayerButtonOption(PlayerBtnId.TRACKS, "Audio & Subtitles"),
        PlayerButtonOption(PlayerBtnId.QUALITY, "Video quality"),
        PlayerButtonOption(PlayerBtnId.ASPECT, "Aspect ratio"),
        PlayerButtonOption(PlayerBtnId.SPEED, "Playback speed"),
        PlayerButtonOption(PlayerBtnId.EQUALIZER, "Equalizer & boost"),
        PlayerButtonOption(PlayerBtnId.AB_LOOP, "A-B repeat loop"),
        PlayerButtonOption(PlayerBtnId.REPEAT, "Repeat video"),
        PlayerButtonOption(PlayerBtnId.AUDIO_ONLY, "Play as audio"),
        PlayerButtonOption(PlayerBtnId.SLEEP_TIMER, "Sleep timer"),
        PlayerButtonOption(PlayerBtnId.MUTE, "Mute audio"),
        PlayerButtonOption(PlayerBtnId.LOCK, "Screen lock"),
    )

    val timeoutChoices = listOf(
        2000L to "2s",
        3000L to "3s",
        4000L to "4s",
        5000L to "5s",
        0L to "Never",
    )

    fun load(context: Context): PlayerUiCustomConfig {
        SettingsPrefs.runDefaultsMigrationIfNeeded(context)
        val presetId = SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_PLAYER_PRESET, PlayerPreset.STANDARD.id)
        val preset = PlayerPreset.fromId(presetId)
        val storedHidden = SettingsPrefs.getStringSet(context, SettingsPrefs.K_VIDEO_PLAYER_HIDDEN_BTNS)
        val hidden = if (preset == PlayerPreset.CUSTOM) {
            storedHidden
        } else {
            preset.hiddenButtons
        }
        val rawTimeout = SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_HUD_TIMEOUT_MS, preset.hudTimeoutMs.toInt()).toLong()
        val timeout = if (rawTimeout <= 0L) 0L else rawTimeout.coerceIn(2000L, 5000L)
        return PlayerUiCustomConfig(
            preset = preset,
            hiddenButtons = hidden,
            hudTimeoutMs = timeout,
            doubleTapEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, true),
            holdBoostEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, true),
            swipeSeekEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK, false),
            swipeBrVolEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL, true),
        )
    }

    fun save(context: Context, config: PlayerUiCustomConfig) {
        val safeTimeout = if (config.hudTimeoutMs <= 0L) 0 else config.hudTimeoutMs.toInt().coerceIn(2000, 5000)
        SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_PLAYER_PRESET, config.preset.id)
        SettingsPrefs.setStringSet(context, SettingsPrefs.K_VIDEO_PLAYER_HIDDEN_BTNS, config.hiddenButtons)
        SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_HUD_TIMEOUT_MS, safeTimeout)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, config.doubleTapEnabled)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, config.holdBoostEnabled)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK, config.swipeSeekEnabled)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL, config.swipeBrVolEnabled)
    }

    fun formatTimeoutLabel(ms: Long): String {
        if (ms <= 0L) return "Never (stay open)"
        val sec = ms / 1000L
        return if (sec == 1L) "1 second" else "$sec seconds"
    }
}

// --- Section: SharedPlayerCustomizeDialog ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerCustomizeDialog(
    initialConfig: PlayerUiCustomConfig,
    onSave: (PlayerUiCustomConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var preset by remember(initialConfig) { mutableStateOf(initialConfig.preset) }
    var hiddenButtons by remember(initialConfig) { mutableStateOf(initialConfig.hiddenButtons) }
    var hudTimeoutMs by remember(initialConfig) { mutableLongStateOf(initialConfig.hudTimeoutMs) }

    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.onSurface,
        selectedLabelColor = MaterialTheme.colorScheme.surface,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_CUSTOMIZE_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(26.dp),
            )
        },
        title = { Text("Customize UH Player") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "LAYOUT PRESET",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PlayerPreset.entries.forEach { option ->
                        FilterChip(
                            selected = preset == option,
                            colors = chipColors,
                            onClick = {
                                preset = option
                                if (option != PlayerPreset.CUSTOM) {
                                    hiddenButtons = option.hiddenButtons
                                    hudTimeoutMs = option.hudTimeoutMs
                                }
                            },
                            label = { Text(option.label) },
                        )
                    }
                }
                Text(
                    text = preset.description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = "HUD AUTO-HIDE DELAY",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UhPlayerCustomStore.timeoutChoices.forEach { (ms, label) ->
                        FilterChip(
                            selected = hudTimeoutMs == ms,
                            colors = chipColors,
                            onClick = {
                                hudTimeoutMs = ms
                                if (preset != PlayerPreset.CUSTOM && ms != preset.hudTimeoutMs) {
                                    preset = PlayerPreset.CUSTOM
                                }
                            },
                            label = { Text(label) },
                        )
                    }
                }

                Text(
                    text = "ON-SCREEN HUD CONTROLS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        UhPlayerCustomStore.allButtonOptions.forEach { btn ->
                            val isShown = btn.id !in hiddenButtons
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val nextHidden = hiddenButtons.toMutableSet()
                                        if (isShown) nextHidden.add(btn.id) else nextHidden.remove(btn.id)
                                        hiddenButtons = nextHidden
                                        preset = PlayerPreset.CUSTOM
                                    }
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(btn.label, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = isShown,
                                    onCheckedChange = { checked ->
                                        val nextHidden = hiddenButtons.toMutableSet()
                                        if (checked) nextHidden.remove(btn.id) else nextHidden.add(btn.id)
                                        hiddenButtons = nextHidden
                                        preset = PlayerPreset.CUSTOM
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        initialConfig.copy(
                            preset = preset,
                            hiddenButtons = hiddenButtons,
                            hudTimeoutMs = hudTimeoutMs,
                        ),
                    )
                },
            ) {
                Text("Save Layout")
            }
        },
    )
}
