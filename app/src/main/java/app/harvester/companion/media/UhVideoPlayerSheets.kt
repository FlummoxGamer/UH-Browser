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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.abs

internal enum class PlayerSheetMode {
    NONE,
    TOOLS_GRID,
    SPEED,
    EQUALIZER,
    AUDIO_DELAY,
    TRACKS,
    SLEEP_TIMER,
    JUMP_TIME,
    AB_LOOP,
    ZOOM_ASPECT,
    QUALITY,
}

internal enum class GaugeMode { NONE, BRIGHTNESS, VOLUME }

// --- Section: PlayerModalHostAndToolsGrid ---

@Composable
internal fun PlayerModalHost(
    activeSheet: PlayerSheetMode,
    currentPosMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    repeatOne: Boolean,
    aspectMode: String,
    zoomScale: Float,
    qualities: List<NativeQualityChoice>,
    isAutoQuality: Boolean,
    audioTracks: List<NativeTrackChoice>,
    subtitleTracks: List<NativeTrackChoice>,
    subtitleConfig: PlayerSubtitleConfig,
    audioBoostEnabled: Boolean,
    audioBoostPercent: Int,
    audioDelayMs: Long,
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    sleepTimer: SleepTimerOption,
    abLoop: AbLoopState,
    onDismiss: () -> Unit,
    onNavigateSheet: (PlayerSheetMode) -> Unit,
    onSelectQuality: (NativeQualityChoice?) -> Unit,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onLoadLocalSubtitle: () -> Unit,
    onClearLocalSubtitle: () -> Unit,
    onUpdateSubtitleConfig: (PlayerSubtitleConfig) -> Unit,
    onSetAudioBoostPercent: (Int) -> Unit,
    onSetAudioDelayMs: (Long) -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onToggleRepeatOne: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onJumpToTime: (Long) -> Unit,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onSetAspectMode: (String) -> Unit,
    onSetZoomScale: (Float) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onShare: () -> Unit,
    onOpenCustomize: () -> Unit,
) {
    when (activeSheet) {
        PlayerSheetMode.TOOLS_GRID -> {
            PlayerPickerModal(title = "Player Tools", onDismiss = onDismiss) {
                PlayerToolsGridContent(
                    playbackSpeed = playbackSpeed,
                    eqEnabled = eqEnabled,
                    audioBoostPercent = audioBoostPercent,
                    audioDelayMs = audioDelayMs,
                    sleepTimer = sleepTimer,
                    abLoop = abLoop,
                    repeatOne = repeatOne,
                    zoomScale = zoomScale,
                    onNavigate = onNavigateSheet,
                    onToggleRepeatOne = onToggleRepeatOne,
                    onPlayAsAudio = onPlayAsAudio,
                    onShare = onShare,
                    onOpenCustomize = onOpenCustomize,
                )
            }
        }

        PlayerSheetMode.SPEED -> SpeedToolSheet(
            playbackSpeed = playbackSpeed,
            onSetSpeed = onSetSpeed,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.EQUALIZER -> EqualizerAndBoostSheet(
            eqEnabled = eqEnabled,
            eqPreset = eqPreset,
            eqBands = eqBands,
            audioBoostEnabled = audioBoostEnabled,
            audioBoostPercent = audioBoostPercent,
            onToggleEqEnabled = onToggleEqEnabled,
            onSelectEqPreset = onSelectEqPreset,
            onSetEqBandLevel = onSetEqBandLevel,
            onSetAudioBoostPercent = onSetAudioBoostPercent,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.AUDIO_DELAY -> AudioDelaySheet(
            audioDelayMs = audioDelayMs,
            onSetAudioDelayMs = onSetAudioDelayMs,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.TRACKS -> TracksAndSubtitlesSheet(
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            subtitleConfig = subtitleConfig,
            onSelectTrack = onSelectTrack,
            onLoadLocalSubtitle = onLoadLocalSubtitle,
            onClearLocalSubtitle = onClearLocalSubtitle,
            onUpdateSubtitleConfig = onUpdateSubtitleConfig,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.SLEEP_TIMER -> SleepTimerSheet(
            sleepTimer = sleepTimer,
            onSelectSleepTimer = onSelectSleepTimer,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.JUMP_TIME -> JumpToTimeSheet(
            currentPosMs = currentPosMs,
            durationMs = durationMs,
            onJumpToTime = onJumpToTime,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.AB_LOOP -> AbLoopSheet(
            currentPosMs = currentPosMs,
            abLoop = abLoop,
            onSetAbPointA = onSetAbPointA,
            onSetAbPointB = onSetAbPointB,
            onClearAbLoop = onClearAbLoop,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.ZOOM_ASPECT -> ZoomAndAspectSheet(
            aspectMode = aspectMode,
            zoomScale = zoomScale,
            onSetAspectMode = onSetAspectMode,
            onSetZoomScale = onSetZoomScale,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.QUALITY -> QualityPickerSheet(
            qualities = qualities,
            isAutoQuality = isAutoQuality,
            onSelectQuality = onSelectQuality,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.NONE -> Unit
    }
}

private data class ToolTileSpec(
    val iconId: Int,
    val label: String,
    val badge: String = "",
    val active: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
private fun PlayerToolsGridContent(
    playbackSpeed: Float,
    eqEnabled: Boolean,
    audioBoostPercent: Int,
    audioDelayMs: Long,
    sleepTimer: SleepTimerOption,
    abLoop: AbLoopState,
    repeatOne: Boolean,
    zoomScale: Float,
    onNavigate: (PlayerSheetMode) -> Unit,
    onToggleRepeatOne: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onShare: () -> Unit,
    onOpenCustomize: () -> Unit,
) {
    val tiles = listOf(
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_SPEED_24,
            label = "Speed",
            badge = UhPlayerMathHelper.formatSpeed(playbackSpeed),
            active = abs(playbackSpeed - 1f) > 0.02f,
            onClick = { onNavigate(PlayerSheetMode.SPEED) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_AUDIO_24,
            label = "Equalizer",
            badge = if (audioBoostPercent > 100) "${audioBoostPercent}%" else if (eqEnabled) "On" else "",
            active = eqEnabled || audioBoostPercent > 100,
            onClick = { onNavigate(PlayerSheetMode.EQUALIZER) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VOLUME_ON_24,
            label = "Audio Sync",
            badge = if (audioDelayMs != 0L) "${audioDelayMs}ms" else "",
            active = audioDelayMs != 0L,
            onClick = { onNavigate(PlayerSheetMode.AUDIO_DELAY) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_CAPTURE_SUBTITLES_24,
            label = "Tracks & CC",
            onClick = { onNavigate(PlayerSheetMode.TRACKS) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_SLEEP_TIMER_24,
            label = "Sleep Timer",
            badge = if (sleepTimer != SleepTimerOption.OFF) sleepTimer.label else "",
            active = sleepTimer != SleepTimerOption.OFF,
            onClick = { onNavigate(PlayerSheetMode.SLEEP_TIMER) },
        ),
        ToolTileSpec(
            iconId = UhIconId.IC_HISTORY,
            label = "Jump to Time",
            onClick = { onNavigate(PlayerSheetMode.JUMP_TIME) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_LOOP_24,
            label = "A-B Repeat",
            badge = if (abLoop.isActive) "Active" else "",
            active = abLoop.isActive,
            onClick = { onNavigate(PlayerSheetMode.AB_LOOP) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_RELOAD_24,
            label = if (repeatOne) "Repeat: One" else "Repeat: Off",
            active = repeatOne,
            onClick = onToggleRepeatOne,
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_FILE_AUDIO_24,
            label = "Play as Audio",
            onClick = onPlayAsAudio,
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_ASPECT_24,
            label = "Zoom & Fit",
            badge = if (zoomScale > 1.05f) UhPlayerMathHelper.formatZoomScale(zoomScale) else "",
            active = zoomScale > 1.05f,
            onClick = { onNavigate(PlayerSheetMode.ZOOM_ASPECT) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_SHARE_24,
            label = "Share",
            onClick = onShare,
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_CUSTOMIZE_24,
            label = "Customize",
            onClick = onOpenCustomize,
        ),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(3).forEach { rowTiles ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowTiles.forEach { tile ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (tile.active) Color.White else Color.White.copy(alpha = 0.08f),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (tile.active) Color.White else Color.White.copy(alpha = 0.14f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = tile.onClick),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(tile.iconId),
                                contentDescription = tile.label,
                                tint = if (tile.active) Color.Black else Color.White,
                                modifier = Modifier.size(21.dp),
                            )
                            Text(
                                text = tile.label,
                                color = if (tile.active) Color.Black else Color.White,
                                fontSize = 11.sp,
                                fontWeight = if (tile.active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            if (tile.badge.isNotEmpty()) {
                                Text(
                                    text = tile.badge,
                                    color = if (tile.active) Color.Black.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.65f),
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- Section: SubtitleAndGaugeComponents ---

@Composable
fun SubtitleOverlayText(
    text: String,
    config: PlayerSubtitleConfig,
    inPip: Boolean,
    modifier: Modifier = Modifier,
) {
    val baseSp = if (inPip) 11f else 16f
    val fontSizeSp = (baseSp * (config.fontScalePercent.coerceIn(70, 180) / 100f)).sp
    val bgColor = when (config.bgStyle) {
        "solid" -> Color(0xEC000000)
        "pill" -> Color(0x9E000000)
        else -> Color.Transparent
    }
    val textShadow = when (config.bgStyle) {
        "shadow" -> Shadow(color = Color.Black, offset = Offset(2f, 2f), blurRadius = 6f)
        else -> null
    }

    Surface(
        shape = RoundedCornerShape(if (config.bgStyle == "pill") 12.dp else 4.dp),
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
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xCC000000),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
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
                    .background(Color.White.copy(alpha = 0.24f)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight((percent.coerceIn(0, 100) / 100f))
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.White),
                )
            }
            Text("$percent%", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

// --- Section: SharedMonochromePlayerPrimitives ---

@Composable
internal fun MonochromeActionChip(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) Color.White else Color(0x99000000),
        border = BorderStroke(1.dp, if (active) Color.White else Color.White.copy(alpha = 0.22f)),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = if (active) Color.Black else Color.White,
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            )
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
            color = Color(0xF2121212),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .heightIn(max = 540.dp)
                .clickable(enabled = false) {}
                .padding(4.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(12.dp))
                content()
            }
        }
    }
}

@Composable
internal fun PickerChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.82f),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(uhIconPainter(UhIconId.UH_IC_CHECK_24), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}
