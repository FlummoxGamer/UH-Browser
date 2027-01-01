package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

// --- Section: SpeedAndAudioDspSheets ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedToolSheet(
    playbackSpeed: Float,
    onSetSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Playback Speed", onDismiss = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("CURRENT SPEED", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(UhPlayerMathHelper.formatSpeed(playbackSpeed), color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(6.dp))
        Slider(
            value = playbackSpeed.coerceIn(0.25f, 4.0f),
            onValueChange = { raw ->
                val snapped = (raw * 20f).roundToInt() / 20f
                onSetSpeed(snapped)
            },
            valueRange = 0.25f..4.0f,
            colors = monochromeSliderColors(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MonochromeActionChip(label = "-0.05x") { onSetSpeed((playbackSpeed - 0.05f).coerceIn(0.25f, 4.0f)) }
            MonochromeActionChip(label = "1.0x", active = abs(playbackSpeed - 1f) < 0.02f) { onSetSpeed(1.0f) }
            MonochromeActionChip(label = "+0.05x") { onSetSpeed((playbackSpeed + 0.05f).coerceIn(0.25f, 4.0f)) }
        }
        Spacer(Modifier.height(14.dp))
        Text("PRESETS", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f).forEach { sp ->
                MonochromeActionChip(
                    label = UhPlayerMathHelper.formatSpeed(sp),
                    active = abs(playbackSpeed - sp) < 0.03f,
                    onClick = { onSetSpeed(sp) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EqualizerAndBoostSheet(
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    audioBoostEnabled: Boolean,
    audioBoostPercent: Int,
    monoDownmix: Boolean,
    dialogueBoost: Boolean,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onToggleMonoDownmix: (Boolean) -> Unit,
    onToggleDialogueBoost: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Equalizer & Audio DSP", onDismiss = onDismiss) {
        AudioBoostAndEnhancementSection(
            audioBoostEnabled = audioBoostEnabled,
            audioBoostPercent = audioBoostPercent,
            monoDownmix = monoDownmix,
            dialogueBoost = dialogueBoost,
            onSetAudioBoostPercent = onSetAudioBoostPercent,
            onToggleMonoDownmix = onToggleMonoDownmix,
            onToggleDialogueBoost = onToggleDialogueBoost,
        )
        Spacer(Modifier.height(10.dp))
        EqualizerControlsSection(
            eqEnabled = eqEnabled,
            eqPreset = eqPreset,
            eqBands = eqBands,
            onToggleEqEnabled = onToggleEqEnabled,
            onSelectEqPreset = onSelectEqPreset,
            onSetEqBandLevel = onSetEqBandLevel,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioBoostAndEnhancementSection(
    audioBoostEnabled: Boolean,
    audioBoostPercent: Int,
    monoDownmix: Boolean,
    dialogueBoost: Boolean,
    onSetAudioBoostPercent: (Int) -> Unit,
    onToggleMonoDownmix: (Boolean) -> Unit,
    onToggleDialogueBoost: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (audioBoostEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "VOLUME BOOST",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (audioBoostPercent > 100) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    text = "Limiter On",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = "$audioBoostPercent%",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Slider(
                    value = audioBoostPercent.toFloat(),
                    onValueChange = { onSetAudioBoostPercent(it.roundToInt().coerceIn(100, 200)) },
                    valueRange = 100f..200f,
                    colors = monochromeSliderColors(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(100, 125, 150, 175, 200).forEach { pct ->
                        MonochromeActionChip(label = "$pct%", active = audioBoostPercent == pct) {
                            onSetAudioBoostPercent(pct)
                        }
                    }
                }
            }

            MonochromeToggleRow(
                title = "Dialogue Clarity",
                subtitle = "Emphasizes voices and trims low rumble",
                checked = dialogueBoost,
                onCheckedChange = onToggleDialogueBoost,
            )
            MonochromeToggleRow(
                title = "Mono Downmix",
                subtitle = "Combines left and right channels evenly",
                checked = monoDownmix,
                onCheckedChange = onToggleMonoDownmix,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EqualizerControlsSection(
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onToggleEqEnabled(!eqEnabled) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("5-BAND EQUALIZER", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (eqEnabled) eqPreset.label else "Bypassed",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Switch(
                    checked = eqEnabled,
                    onCheckedChange = onToggleEqEnabled,
                    colors = monochromeSwitchColors(),
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                EqPreset.entries.filter { it != EqPreset.CUSTOM }.forEach { preset ->
                    MonochromeActionChip(
                        label = preset.label,
                        active = eqEnabled && eqPreset == preset,
                        onClick = { onSelectEqPreset(preset) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            eqBands.forEach { band ->
                val dbText = String.format(java.util.Locale.US, "%+.0f dB", band.levelMb / 100f)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(band.label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, modifier = Modifier.width(48.dp))
                    Slider(
                        value = band.levelMb.toFloat(),
                        onValueChange = { onSetEqBandLevel(band.index, it.roundToInt()) },
                        valueRange = band.minMb.toFloat()..band.maxMb.toFloat(),
                        modifier = Modifier.weight(1f),
                        colors = monochromeSliderColors(),
                    )
                    Text(dbText, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(44.dp))
                }
            }
        }
    }
}

@Composable
private fun MonochromeToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = monochromeSwitchColors(),
        )
    }
}

@Composable
private fun monochromeSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
)

@Composable
internal fun AudioDelaySheet(
    audioDelayMs: Long,
    onSetAudioDelayMs: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Audio Delay Sync", onDismiss = onDismiss) {
        AudioSyncControlsSection(audioDelayMs = audioDelayMs, onSetAudioDelayMs = onSetAudioDelayMs)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSyncControlsSection(
    audioDelayMs: Long,
    onSetAudioDelayMs: (Long) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("AUDIO SYNC OFFSET", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(UhPlayerMathHelper.formatDelayMs(audioDelayMs), color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Delay or advance sound if voices drift out of sync with the video.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
    )
    Spacer(Modifier.height(6.dp))
    Slider(
        value = audioDelayMs.toFloat(),
        onValueChange = { raw ->
            val step = ((raw / 50f).roundToInt() * 50L).coerceIn(-2000L, 2000L)
            onSetAudioDelayMs(step)
        },
        valueRange = -2000f..2000f,
        colors = monochromeSliderColors(),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(-200L to "-200ms", -50L to "-50ms", 0L to "Reset", 50L to "+50ms", 200L to "+200ms").forEach { (delta, lbl) ->
            MonochromeActionChip(label = lbl, active = delta == 0L && audioDelayMs == 0L) {
                onSetAudioDelayMs(if (delta == 0L) 0L else (audioDelayMs + delta).coerceIn(-2000L, 2000L))
            }
        }
    }
}

// --- Section: TracksJumpLoopAndUtilitySheets ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TracksAndSubtitlesSheet(
    audioTracks: List<NativeTrackChoice>,
    subtitleTracks: List<NativeTrackChoice>,
    subtitleConfig: PlayerSubtitleConfig,
    audioBoostEnabled: Boolean,
    audioBoostPercent: Int,
    audioDelayMs: Long,
    monoDownmix: Boolean,
    dialogueBoost: Boolean,
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onLoadLocalSubtitle: () -> Unit,
    onClearLocalSubtitle: () -> Unit,
    onUpdateSubtitleConfig: (PlayerSubtitleConfig) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onSetAudioDelayMs: (Long) -> Unit,
    onToggleMonoDownmix: (Boolean) -> Unit,
    onToggleDialogueBoost: (Boolean) -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Audio", "Audio Set", "Subtitle", "Sub Set")

    PlayerPickerModal(title = "Tracks", onDismiss = onDismiss) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEachIndexed { idx, label ->
                MonochromeActionChip(
                    label = label,
                    active = selectedTab == idx,
                    onClick = { selectedTab = idx },
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        when (selectedTab) {
            0 -> {
                Text("AUDIO TRACKS", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                if (audioTracks.isEmpty()) {
                    Text(
                        text = "Default audio track",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    audioTracks.forEach { t ->
                        PickerChoiceRow(
                            label = t.label,
                            subtitle = t.detail,
                            selected = t.selected,
                            onClick = { onSelectTrack(false, t) },
                        )
                    }
                }
            }

            1 -> {
                AudioSyncControlsSection(
                    audioDelayMs = audioDelayMs,
                    onSetAudioDelayMs = onSetAudioDelayMs,
                )
                Spacer(Modifier.height(14.dp))
                AudioBoostAndEnhancementSection(
                    audioBoostEnabled = audioBoostEnabled,
                    audioBoostPercent = audioBoostPercent,
                    monoDownmix = monoDownmix,
                    dialogueBoost = dialogueBoost,
                    onSetAudioBoostPercent = onSetAudioBoostPercent,
                    onToggleMonoDownmix = onToggleMonoDownmix,
                    onToggleDialogueBoost = onToggleDialogueBoost,
                )
                Spacer(Modifier.height(14.dp))
                EqualizerControlsSection(
                    eqEnabled = eqEnabled,
                    eqPreset = eqPreset,
                    eqBands = eqBands,
                    onToggleEqEnabled = onToggleEqEnabled,
                    onSelectEqPreset = onSelectEqPreset,
                    onSetEqBandLevel = onSetEqBandLevel,
                )
            }

            2 -> {
                Text("SUBTITLE TRACKS", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MonochromeActionChip(label = "Load .srt / .vtt") { onDismiss(); onLoadLocalSubtitle() }
                    if (subtitleConfig.localLabel.isNotBlank()) {
                        MonochromeActionChip(label = "Clear Local", onClick = onClearLocalSubtitle)
                    }
                }
                if (subtitleConfig.localLabel.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Active file: ${subtitleConfig.localLabel}", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                PickerChoiceRow(
                    label = "Off",
                    selected = subtitleConfig.localLabel.isBlank() && subtitleTracks.none { it.selected },
                    onClick = { onClearLocalSubtitle(); onSelectTrack(true, null) },
                )
                subtitleTracks.forEach { t ->
                    PickerChoiceRow(
                        label = t.label,
                        subtitle = t.detail,
                        selected = subtitleConfig.localLabel.isBlank() && t.selected,
                        onClick = { onClearLocalSubtitle(); onSelectTrack(true, t) },
                    )
                }
            }

            3 -> {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("SUBTITLE SYNC", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(UhPlayerMathHelper.formatOffsetSeconds(subtitleConfig.offsetMs), color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Applies live to both embedded and local subtitle tracks.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
                Slider(
                    value = subtitleConfig.offsetMs.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50L).coerceIn(-5000L, 5000L)
                        onUpdateSubtitleConfig(subtitleConfig.copy(offsetMs = snapped))
                    },
                    valueRange = -5000f..5000f,
                    colors = monochromeSliderColors(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        -500L to "-500ms",
                        -100L to "-100ms",
                        -50L to "-50ms",
                        0L to "Reset",
                        50L to "+50ms",
                        100L to "+100ms",
                        500L to "+500ms",
                    ).forEach { (delta, lbl) ->
                        MonochromeActionChip(label = lbl, active = delta == 0L && subtitleConfig.offsetMs == 0L) {
                            val next = if (delta == 0L) 0L else (subtitleConfig.offsetMs + delta).coerceIn(-5000L, 5000L)
                            onUpdateSubtitleConfig(subtitleConfig.copy(offsetMs = next))
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("FONT SIZE", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("${subtitleConfig.fontScalePercent}%", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = subtitleConfig.fontScalePercent.toFloat(),
                    onValueChange = { onUpdateSubtitleConfig(subtitleConfig.copy(fontScalePercent = it.roundToInt().coerceIn(60, 200))) },
                    valueRange = 60f..200f,
                    colors = monochromeSliderColors(),
                )

                Spacer(Modifier.height(8.dp))
                Text("TEXT COLOR", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green").forEach { (id, lbl) ->
                        MonochromeActionChip(label = lbl, active = subtitleConfig.textColor == id) {
                            onUpdateSubtitleConfig(subtitleConfig.copy(textColor = id))
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("BACKGROUND STYLE", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("none" to "None", "shadow" to "Shadow", "pill" to "Soft Pill", "solid" to "Solid").forEach { (id, lbl) ->
                        MonochromeActionChip(label = lbl, active = subtitleConfig.bgStyle == id) {
                            onUpdateSubtitleConfig(subtitleConfig.copy(bgStyle = id))
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("BOTTOM POSITION", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("${subtitleConfig.bottomOffsetPercent}%", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = subtitleConfig.bottomOffsetPercent.toFloat(),
                    onValueChange = { onUpdateSubtitleConfig(subtitleConfig.copy(bottomOffsetPercent = it.roundToInt().coerceIn(0, 35))) },
                    valueRange = 0f..35f,
                    colors = monochromeSliderColors(),
                )
            }
        }
    }
}

@Composable
internal fun JumpToTimeSheet(
    currentPosMs: Long,
    durationMs: Long,
    onJumpToTime: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val initSec = (currentPosMs / 1000L).toInt().coerceAtLeast(0)
    var hours by remember { mutableIntStateOf(initSec / 3600) }
    var minutes by remember { mutableIntStateOf((initSec % 3600) / 60) }
    var seconds by remember { mutableIntStateOf(initSec % 60) }
    val maxHours = ((durationMs / 1000L) / 3600L).toInt().coerceAtLeast(2)

    PlayerPickerModal(title = "Jump to Time", onDismiss = onDismiss) {
        Text(
            text = "Duration: ${formatPlayerTime(durationMs)}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimeStepperColumn(label = "HR", value = hours, onDec = { hours = (hours - 1).coerceAtLeast(0) }, onInc = { hours = (hours + 1).coerceAtMost(maxHours) })
            Text(":", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            TimeStepperColumn(label = "MIN", value = minutes, onDec = { minutes = if (minutes > 0) minutes - 1 else 59 }, onInc = { minutes = (minutes + 1) % 60 })
            Text(":", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            TimeStepperColumn(label = "SEC", value = seconds, onDec = { seconds = if (seconds > 0) seconds - 1 else 59 }, onInc = { seconds = (seconds + 1) % 60 })
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MonochromeActionChip(label = "Start (0:00)") { onJumpToTime(0L); onDismiss() }
            MonochromeActionChip(label = "Jump Now", active = true) {
                val targetMs = ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L
                val clamped = if (durationMs > 0L) targetMs.coerceIn(0L, durationMs) else targetMs
                onJumpToTime(clamped)
                onDismiss()
            }
        }
    }
}

@Composable
private fun TimeStepperColumn(label: String, value: Int, onDec: () -> Unit, onInc: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        MonochromeActionChip(label = "+", onClick = onInc)
        Text(String.format(java.util.Locale.US, "%02d", value), color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        MonochromeActionChip(label = "-", onClick = onDec)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AbLoopSheet(
    currentPosMs: Long,
    durationMs: Long,
    abLoop: AbLoopState,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "A-B Repeat Loop", onDismiss = onDismiss) {
        val statusText = when {
            abLoop.isActive -> {
                val span = ((abLoop.pointBMs ?: 0L) - (abLoop.pointAMs ?: 0L)).coerceAtLeast(0L)
                "Looping ${formatPlayerTime(abLoop.pointAMs ?: 0L)} -> ${formatPlayerTime(abLoop.pointBMs ?: 0L)} (${formatPlayerTime(span)})"
            }
            abLoop.pointAMs != null -> "Point A set at ${formatPlayerTime(abLoop.pointAMs)} — tap Set Point B ahead to start"
            else -> "Loop any section repeatedly between Point A and Point B."
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (abLoop.isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                if (abLoop.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (abLoop.isActive) "ACTIVE LOOP" else "LOOP RANGE",
                    color = if (abLoop.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = statusText,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (durationMs > 0L) {
                    Text(
                        text = "Current: ${formatPlayerTime(currentPosMs)} / ${formatPlayerTime(durationMs)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MonochromeActionChip(
                label = abLoop.pointAMs?.let { "A: ${formatPlayerTime(it)}" } ?: "Set Point A",
                active = abLoop.pointAMs != null,
                onClick = { onSetAbPointA(currentPosMs) },
            )
            MonochromeActionChip(
                label = abLoop.pointBMs?.let { "B: ${formatPlayerTime(it)}" } ?: "Set Point B",
                active = abLoop.pointBMs != null,
                onClick = { onSetAbPointB(currentPosMs) },
            )
            if (abLoop.pointAMs != null || abLoop.pointBMs != null) {
                MonochromeActionChip(label = "Clear", onClick = onClearAbLoop)
            }
        }
    }
}

@Composable
internal fun ZoomAndAspectSheet(
    aspectMode: String,
    zoomScale: Float,
    onSetAspectMode: (String) -> Unit,
    onSetZoomScale: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Zoom & Aspect Ratio", onDismiss = onDismiss) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("FRAME ZOOM (OR PINCH VIDEO)", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(UhPlayerMathHelper.formatZoomScale(zoomScale), color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = zoomScale,
                onValueChange = { onSetZoomScale(it.coerceIn(1.0f, 3.0f)) },
                valueRange = 1.0f..3.0f,
                modifier = Modifier.weight(1f),
                colors = monochromeSliderColors(),
            )
            if (zoomScale > 1.05f) {
                Spacer(Modifier.width(8.dp))
                MonochromeActionChip(label = "1.0x") { onSetZoomScale(1.0f) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("ASPECT RATIO", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        listOf("fit" to "Fit (Original)", "fill" to "Fill (Crop)", "stretch" to "Stretch").forEach { (id, lbl) ->
            PickerChoiceRow(label = lbl, selected = aspectMode == id, onClick = { onSetAspectMode(id) })
        }
    }
}

@Composable
internal fun SleepTimerSheet(
    sleepTimer: SleepTimerOption,
    sleepRemainingSec: Long,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Sleep Timer", onDismiss = onDismiss) {
        if (sleepTimer != SleepTimerOption.OFF) {
            val statusLabel = when {
                sleepTimer == SleepTimerOption.END_OF_VIDEO -> "Playback will pause when this video finishes."
                sleepRemainingSec > 0L -> "Pausing playback in ${formatPlayerTime(sleepRemainingSec * 1000L)}"
                else -> "Active: ${sleepTimer.label}"
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = statusLabel,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
        }
        SleepTimerOption.entries.forEach { opt ->
            val subtitle = if (sleepTimer == opt && opt.minutes > 0 && sleepRemainingSec > 0L) {
                "${formatPlayerTime(sleepRemainingSec * 1000L)} remaining"
            } else ""
            PickerChoiceRow(
                label = opt.label,
                subtitle = subtitle,
                selected = sleepTimer == opt,
                onClick = { onSelectSleepTimer(opt); onDismiss() },
            )
        }
    }
}

@Composable
internal fun QualityPickerSheet(
    qualities: List<NativeQualityChoice>,
    isAutoQuality: Boolean,
    onSelectQuality: (NativeQualityChoice?) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Video Quality", onDismiss = onDismiss) {
        PickerChoiceRow(label = "Auto (Adaptive)", selected = isAutoQuality, onClick = { onSelectQuality(null); onDismiss() })
        if (qualities.isEmpty()) {
            Text("Single quality source", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
        } else {
            qualities.forEach { q ->
                PickerChoiceRow(label = q.label, selected = !isAutoQuality && q.selected, onClick = { onSelectQuality(q); onDismiss() })
            }
        }
    }
}

@Composable
private fun monochromeSliderColors() = SliderDefaults.colors(
    thumbColor = MaterialTheme.colorScheme.primary,
    activeTrackColor = MaterialTheme.colorScheme.primary,
    inactiveTrackColor = MaterialTheme.colorScheme.outline,
)
