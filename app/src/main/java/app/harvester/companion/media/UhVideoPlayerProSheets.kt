package app.harvester.companion.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.graphics.Color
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
            Text("CURRENT SPEED", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(UhPlayerMathHelper.formatSpeed(playbackSpeed), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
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
        Text("PRESETS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Equalizer & Audio Boost", onDismiss = onDismiss) {
        if (audioBoostEnabled) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("VOLUME BOOST", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("$audioBoostPercent%", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value = audioBoostPercent.toFloat(),
                onValueChange = { onSetAudioBoostPercent(it.roundToInt()) },
                valueRange = 100f..200f,
                steps = 9,
                colors = monochromeSliderColors(),
            )
            Spacer(Modifier.height(10.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("5-BAND EQUALIZER", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Switch(
                checked = eqEnabled,
                onCheckedChange = onToggleEqEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = Color.White,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color.White.copy(alpha = 0.22f),
                ),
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
        Spacer(Modifier.height(12.dp))
        eqBands.forEach { band ->
            val dbText = String.format(java.util.Locale.US, "%+.0f dB", band.levelMb / 100f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(band.label, color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, modifier = Modifier.width(48.dp))
                Slider(
                    value = band.levelMb.toFloat(),
                    onValueChange = { onSetEqBandLevel(band.index, it.roundToInt()) },
                    valueRange = band.minMb.toFloat()..band.maxMb.toFloat(),
                    modifier = Modifier.weight(1f),
                    colors = monochromeSliderColors(),
                )
                Text(dbText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(44.dp))
            }
        }
    }
}

@Composable
internal fun AudioDelaySheet(
    audioDelayMs: Long,
    onSetAudioDelayMs: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Audio Delay Sync", onDismiss = onDismiss) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("AUDIO OFFSET", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(UhPlayerMathHelper.formatDelayMs(audioDelayMs), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Delay or advance audio relative to video if sound feels slightly out of sync.",
            color = Color.White.copy(alpha = 0.68f),
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(10.dp))
        Slider(
            value = audioDelayMs.toFloat(),
            onValueChange = { raw ->
                val step = ((raw / 50f).roundToInt() * 50L).coerceIn(-2000L, 2000L)
                onSetAudioDelayMs(step)
            },
            valueRange = -2000f..2000f,
            colors = monochromeSliderColors(),
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(-200L to "-200ms", -50L to "-50ms", 0L to "Reset", 50L to "+50ms", 200L to "+200ms").forEach { (delta, lbl) ->
                MonochromeActionChip(label = lbl, active = delta == 0L && audioDelayMs == 0L) {
                    onSetAudioDelayMs(if (delta == 0L) 0L else (audioDelayMs + delta).coerceIn(-2000L, 2000L))
                }
            }
        }
    }
}

// --- Section: TracksJumpLoopAndUtilitySheets ---

@Composable
internal fun TracksAndSubtitlesSheet(
    audioTracks: List<NativeTrackChoice>,
    subtitleTracks: List<NativeTrackChoice>,
    subtitleConfig: PlayerSubtitleConfig,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onLoadLocalSubtitle: () -> Unit,
    onClearLocalSubtitle: () -> Unit,
    onUpdateSubtitleConfig: (PlayerSubtitleConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Audio & Subtitles", onDismiss = onDismiss) {
        Text("AUDIO TRACKS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        if (audioTracks.isEmpty()) {
            Text("Default audio track", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
        } else {
            audioTracks.forEach { t ->
                PickerChoiceRow(label = t.label, selected = t.selected, onClick = { onSelectTrack(false, t) })
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("SUBTITLES", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MonochromeActionChip(label = "Load .srt / .vtt") { onDismiss(); onLoadLocalSubtitle() }
            if (subtitleConfig.localLabel.isNotBlank()) {
                MonochromeActionChip(label = "Clear Local", onClick = onClearLocalSubtitle)
            }
        }
        if (subtitleConfig.localLabel.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("Active file: ${subtitleConfig.localLabel}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                selected = subtitleConfig.localLabel.isBlank() && t.selected,
                onClick = { onClearLocalSubtitle(); onSelectTrack(true, t) },
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("SUBTITLE DELAY", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(UhPlayerMathHelper.formatOffsetSeconds(subtitleConfig.offsetMs), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(-500L to "-0.5s", -100L to "-0.1s", 0L to "0.0s", 100L to "+0.1s", 500L to "+0.5s").forEach { (delta, lbl) ->
                MonochromeActionChip(label = lbl) {
                    val next = if (delta == 0L) 0L else (subtitleConfig.offsetMs + delta).coerceIn(-5000L, 5000L)
                    onUpdateSubtitleConfig(subtitleConfig.copy(offsetMs = next))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("FONT SIZE", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("${subtitleConfig.fontScalePercent}%", color = Color.White, fontSize = 12.sp)
        }
        Slider(
            value = subtitleConfig.fontScalePercent.toFloat(),
            onValueChange = { onUpdateSubtitleConfig(subtitleConfig.copy(fontScalePercent = it.roundToInt().coerceIn(70, 180))) },
            valueRange = 70f..180f,
            colors = monochromeSliderColors(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("none" to "None", "shadow" to "Shadow", "pill" to "Pill", "solid" to "Solid").forEach { (id, lbl) ->
                MonochromeActionChip(label = lbl, active = subtitleConfig.bgStyle == id) {
                    onUpdateSubtitleConfig(subtitleConfig.copy(bgStyle = id))
                }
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
            color = Color.White.copy(alpha = 0.68f),
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimeStepperColumn(label = "HR", value = hours, onDec = { hours = (hours - 1).coerceAtLeast(0) }, onInc = { hours = (hours + 1).coerceAtMost(maxHours) })
            Text(":", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            TimeStepperColumn(label = "MIN", value = minutes, onDec = { minutes = if (minutes > 0) minutes - 1 else 59 }, onInc = { minutes = (minutes + 1) % 60 })
            Text(":", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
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
        Text(label, color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        MonochromeActionChip(label = "+", onClick = onInc)
        Text(String.format(java.util.Locale.US, "%02d", value), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        MonochromeActionChip(label = "-", onClick = onDec)
    }
}

@Composable
internal fun AbLoopSheet(
    currentPosMs: Long,
    abLoop: AbLoopState,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "A-B Repeat Loop", onDismiss = onDismiss) {
        Text(
            text = "Loop any section repeatedly between Point A and Point B.",
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            Text("FRAME ZOOM (OR PINCH VIDEO)", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(UhPlayerMathHelper.formatZoomScale(zoomScale), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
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
        Text("ASPECT RATIO", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        listOf("fit" to "Fit (Original)", "fill" to "Fill (Crop)", "16:9" to "16:9", "4:3" to "4:3", "stretch" to "Stretch").forEach { (id, lbl) ->
            PickerChoiceRow(label = lbl, selected = aspectMode == id, onClick = { onSetAspectMode(id) })
        }
    }
}

@Composable
internal fun SleepTimerSheet(
    sleepTimer: SleepTimerOption,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerPickerModal(title = "Sleep Timer", onDismiss = onDismiss) {
        SleepTimerOption.entries.forEach { opt ->
            PickerChoiceRow(label = opt.label, selected = sleepTimer == opt, onClick = { onSelectSleepTimer(opt); onDismiss() })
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
            Text("Single quality source", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
        } else {
            qualities.forEach { q ->
                PickerChoiceRow(label = q.label, selected = !isAutoQuality && q.selected, onClick = { onSelectQuality(q); onDismiss() })
            }
        }
    }
}

@Composable
private fun monochromeSliderColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Color.White,
    inactiveTrackColor = Color.White.copy(alpha = 0.24f),
)
