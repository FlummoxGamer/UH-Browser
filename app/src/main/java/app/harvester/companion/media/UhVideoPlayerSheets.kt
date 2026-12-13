package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PlayerSheetMode { NONE, QUALITY, AUDIO, SUBTITLES, TOOLS }

internal enum class GaugeMode { NONE, BRIGHTNESS, VOLUME }

// --- Section: PlayerModalHost ---

@Composable
internal fun PlayerModalHost(
    activeSheet: PlayerSheetMode,
    accent: Color,
    currentPosMs: Long,
    playbackSpeed: Float,
    zoomScale: Float,
    qualities: List<NativeQualityChoice>,
    isAutoQuality: Boolean,
    audioTracks: List<NativeTrackChoice>,
    subtitleTracks: List<NativeTrackChoice>,
    subtitleConfig: PlayerSubtitleConfig,
    audioBoostEnabled: Boolean,
    audioBoostPercent: Int,
    sleepTimer: SleepTimerOption,
    abLoop: AbLoopState,
    onDismiss: () -> Unit,
    onSelectQuality: (NativeQualityChoice?) -> Unit,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onLoadLocalSubtitle: () -> Unit,
    onClearLocalSubtitle: () -> Unit,
    onUpdateSubtitleConfig: (PlayerSubtitleConfig) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onSetZoomScale: (Float) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onOpenCustomize: () -> Unit,
) {
    when (activeSheet) {
        PlayerSheetMode.QUALITY -> {
            PlayerPickerModal(title = "Video Quality", onDismiss = onDismiss) {
                PickerChoiceRow(
                    label = "Auto (Adaptive)",
                    selected = isAutoQuality,
                    onClick = { onSelectQuality(null); onDismiss() },
                )
                if (qualities.isEmpty()) {
                    Text(
                        "Single quality stream",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                    )
                } else {
                    qualities.forEach { q ->
                        PickerChoiceRow(
                            label = q.label,
                            selected = !isAutoQuality && q.selected,
                            onClick = { onSelectQuality(q); onDismiss() },
                        )
                    }
                }
            }
        }

        PlayerSheetMode.AUDIO -> {
            PlayerPickerModal(title = "Audio & Volume Boost", onDismiss = onDismiss) {
                Text("AUDIO TRACKS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                if (audioTracks.isEmpty()) {
                    Text("Default stream audio", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                } else {
                    audioTracks.forEach { t ->
                        PickerChoiceRow(
                            label = t.label,
                            selected = t.selected,
                            onClick = { onSelectTrack(false, t); onDismiss() },
                        )
                    }
                }
                if (audioBoostEnabled) {
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("VOLUME BOOST", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text("${audioBoostPercent}%", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Slider(
                        value = audioBoostPercent.toFloat(),
                        onValueChange = { onSetAudioBoostPercent(it.roundToInt()) },
                        valueRange = 100f..200f,
                        steps = 9,
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = accent),
                    )
                }
            }
        }

        PlayerSheetMode.SUBTITLES -> {
            PlayerPickerModal(title = "Subtitles & Sync", onDismiss = onDismiss) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassActionChip(label = "Load .srt / .vtt File", onClick = {
                        onDismiss()
                        onLoadLocalSubtitle()
                    })
                    if (subtitleConfig.localLabel.isNotBlank()) {
                        GlassActionChip(label = "Remove Local", onClick = onClearLocalSubtitle)
                    }
                }
                if (subtitleConfig.localLabel.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Loaded: ${subtitleConfig.localLabel}", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(10.dp))
                Text("TRACKS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                PickerChoiceRow(
                    label = "Off",
                    selected = subtitleConfig.localLabel.isBlank() && subtitleTracks.none { it.selected },
                    onClick = { onClearLocalSubtitle(); onSelectTrack(true, null); onDismiss() },
                )
                subtitleTracks.forEach { t ->
                    PickerChoiceRow(
                        label = t.label,
                        selected = subtitleConfig.localLabel.isBlank() && t.selected,
                        onClick = { onClearLocalSubtitle(); onSelectTrack(true, t); onDismiss() },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("SYNC OFFSET", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(UhPlayerMathHelper.formatOffsetSeconds(subtitleConfig.offsetMs), color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-500L to "-0.5s", -100L to "-0.1s", 0L to "0.0s", 100L to "+0.1s", 500L to "+0.5s").forEach { (delta, lbl) ->
                        GlassActionChip(label = lbl) {
                            val next = if (delta == 0L) 0L else (subtitleConfig.offsetMs + delta).coerceIn(-5000L, 5000L)
                            onUpdateSubtitleConfig(subtitleConfig.copy(offsetMs = next))
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("FONT SIZE", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("${subtitleConfig.fontScalePercent}%", color = Color.White, fontSize = 12.sp)
                }
                Slider(
                    value = subtitleConfig.fontScalePercent.toFloat(),
                    onValueChange = { onUpdateSubtitleConfig(subtitleConfig.copy(fontScalePercent = it.roundToInt().coerceIn(70, 180))) },
                    valueRange = 70f..180f,
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = accent),
                )
                Text("BACKGROUND STYLE", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("pill" to "Pill", "shadow" to "Shadow", "solid" to "Solid", "none" to "None").forEach { (id, lbl) ->
                        val sel = subtitleConfig.bgStyle == id
                        GlassActionChip(label = if (sel) "• $lbl" else lbl) {
                            onUpdateSubtitleConfig(subtitleConfig.copy(bgStyle = id))
                        }
                    }
                }
            }
        }

        PlayerSheetMode.TOOLS -> {
            PlayerPickerModal(title = "Speed, Timer & Layout", onDismiss = onDismiss) {
                Text("PLAYBACK SPEED", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f).forEach { sp ->
                        GlassActionChip(label = if (abs(playbackSpeed - sp) < 0.05f) "• ${sp}x" else "${sp}x") { onSetSpeed(sp) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1.5f, 2.0f, 2.5f, 3.0f).forEach { sp ->
                        GlassActionChip(label = if (abs(playbackSpeed - sp) < 0.05f) "• ${sp}x" else "${sp}x") { onSetSpeed(sp) }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text("A-B LOOP", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassActionChip(label = abLoop.pointAMs?.let { "A: ${formatPlayerTime(it)}" } ?: "Set A") {
                        onSetAbPointA(currentPosMs)
                    }
                    GlassActionChip(label = abLoop.pointBMs?.let { "B: ${formatPlayerTime(it)}" } ?: "Set B") {
                        onSetAbPointB(currentPosMs)
                    }
                    if (abLoop.pointAMs != null || abLoop.pointBMs != null) {
                        GlassActionChip(label = "Clear", onClick = onClearAbLoop)
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("FRAME ZOOM", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(UhPlayerMathHelper.formatZoomScale(zoomScale), color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(
                        value = zoomScale,
                        onValueChange = { onSetZoomScale(it.coerceIn(1.0f, 3.0f)) },
                        valueRange = 1.0f..3.0f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = accent),
                    )
                    if (zoomScale > 1.05f) {
                        Spacer(Modifier.width(8.dp))
                        GlassActionChip(label = "1.0x") { onSetZoomScale(1.0f) }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("SLEEP TIMER", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                SleepTimerOption.entries.forEach { opt ->
                    PickerChoiceRow(
                        label = opt.label,
                        selected = sleepTimer == opt,
                        onClick = { onSelectSleepTimer(opt); onDismiss() },
                    )
                }

                Spacer(Modifier.height(12.dp))
                GlassActionChip(label = "Customize Player Buttons & Preset") {
                    onDismiss()
                    onOpenCustomize()
                }
            }
        }

        PlayerSheetMode.NONE -> Unit
    }
}

// --- Section: SubtitleAndGaugeComponents ---

@Composable
internal fun SubtitleOverlayText(
    text: String,
    config: PlayerSubtitleConfig,
    inPip: Boolean,
    modifier: Modifier = Modifier,
) {
    val baseSp = if (inPip) 11f else 16f
    val fontSizeSp = (baseSp * (config.fontScalePercent.coerceIn(70, 180) / 100f)).sp
    val bgColor = when (config.bgStyle) {
        "solid" -> Color(0xE6000000)
        "pill" -> Color(0xA6000000)
        else -> Color.Transparent
    }
    val textShadow = if (config.bgStyle == "shadow" || config.bgStyle == "none") {
        Shadow(color = Color.Black, offset = Offset(1.5f, 1.5f), blurRadius = 4f)
    } else null

    Surface(
        shape = RoundedCornerShape(if (config.bgStyle == "pill") 10.dp else 4.dp),
        color = bgColor,
        modifier = modifier,
    ) {
        Text(
            text = text,
            color = Color.White,
            style = TextStyle(
                fontSize = fontSizeSp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                shadow = textShadow,
                lineHeight = (fontSizeSp.value * 1.25f).sp,
            ),
            modifier = Modifier.padding(
                horizontal = if (bgColor == Color.Transparent) 4.dp else 12.dp,
                vertical = if (bgColor == Color.Transparent) 2.dp else 6.dp,
            ),
        )
    }
}

@Composable
internal fun VerticalGestureGauge(
    mode: GaugeMode,
    percent: Int,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xCC11141B),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = uhIconPainter(
                    if (mode == GaugeMode.BRIGHTNESS) UhIconId.UH_IC_VIDEO_BRIGHTNESS_24 else UhIconId.UH_IC_VOLUME_ON_24,
                ),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height(104.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = 0.22f)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight((percent.coerceIn(0, 100) / 100f))
                        .clip(RoundedCornerShape(4.dp))
                        .background(accent),
                )
            }
            Text("$percent%", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

// --- Section: SharedPlayerUiPrimitives ---

@Composable
internal fun GlassActionChip(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0x9911141B),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
            Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun PlayerPickerModal(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xF212151C),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .heightIn(max = 520.dp)
                .clickable(enabled = false) {}
                .padding(4.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                content()
            }
        }
    }
}

@Composable
internal fun PickerChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.85f),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(uhIconPainter(UhIconId.UH_IC_CHECK_24), contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
        }
    }
}
