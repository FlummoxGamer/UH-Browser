package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.PlatformTextStyle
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
    monoDownmix: Boolean,
    dialogueBoost: Boolean,
    eqEnabled: Boolean,
    eqPreset: EqPreset,
    eqBands: List<EqBandUi>,
    sleepTimer: SleepTimerOption,
    sleepRemainingSec: Long,
    abLoop: AbLoopState,
    isOrientationLocked: Boolean,
    isLandscape: Boolean,
    onDismiss: () -> Unit,
    onNavigateSheet: (PlayerSheetMode) -> Unit,
    onSelectQuality: (NativeQualityChoice?) -> Unit,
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
    onSetSpeed: (Float) -> Unit,
    onToggleRepeatOne: () -> Unit,
    onToggleRotate: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onJumpToTime: (Long) -> Unit,
    onSetAbPointA: (Long) -> Unit,
    onSetAbPointB: (Long) -> Unit,
    onClearAbLoop: () -> Unit,
    onSetAspectMode: (String) -> Unit,
    onSetZoomScale: (Float) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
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
                    sleepRemainingSec = sleepRemainingSec,
                    abLoop = abLoop,
                    repeatOne = repeatOne,
                    aspectMode = aspectMode,
                    zoomScale = zoomScale,
                    isOrientationLocked = isOrientationLocked,
                    isLandscape = isLandscape,
                    onNavigate = onNavigateSheet,
                    onToggleRepeatOne = onToggleRepeatOne,
                    onToggleRotate = onToggleRotate,
                    onPlayAsAudio = onPlayAsAudio,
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
            monoDownmix = monoDownmix,
            dialogueBoost = dialogueBoost,
            onToggleEqEnabled = onToggleEqEnabled,
            onSelectEqPreset = onSelectEqPreset,
            onSetEqBandLevel = onSetEqBandLevel,
            onSetAudioBoostPercent = onSetAudioBoostPercent,
            onToggleMonoDownmix = onToggleMonoDownmix,
            onToggleDialogueBoost = onToggleDialogueBoost,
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
            audioBoostEnabled = audioBoostEnabled,
            audioBoostPercent = audioBoostPercent,
            audioDelayMs = audioDelayMs,
            monoDownmix = monoDownmix,
            dialogueBoost = dialogueBoost,
            eqEnabled = eqEnabled,
            eqPreset = eqPreset,
            eqBands = eqBands,
            onSelectTrack = onSelectTrack,
            onLoadLocalSubtitle = onLoadLocalSubtitle,
            onClearLocalSubtitle = onClearLocalSubtitle,
            onUpdateSubtitleConfig = onUpdateSubtitleConfig,
            onSetAudioBoostPercent = onSetAudioBoostPercent,
            onSetAudioDelayMs = onSetAudioDelayMs,
            onToggleMonoDownmix = onToggleMonoDownmix,
            onToggleDialogueBoost = onToggleDialogueBoost,
            onToggleEqEnabled = onToggleEqEnabled,
            onSelectEqPreset = onSelectEqPreset,
            onSetEqBandLevel = onSetEqBandLevel,
            onDismiss = onDismiss,
        )

        PlayerSheetMode.SLEEP_TIMER -> SleepTimerSheet(
            sleepTimer = sleepTimer,
            sleepRemainingSec = sleepRemainingSec,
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
            durationMs = durationMs,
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
    sleepRemainingSec: Long,
    abLoop: AbLoopState,
    repeatOne: Boolean,
    aspectMode: String,
    zoomScale: Float,
    isOrientationLocked: Boolean,
    isLandscape: Boolean,
    onNavigate: (PlayerSheetMode) -> Unit,
    onToggleRepeatOne: () -> Unit,
    onToggleRotate: () -> Unit,
    onPlayAsAudio: () -> Unit,
    onOpenCustomize: () -> Unit,
) {
    val aspectBadge = when (aspectMode) {
        "fill" -> "Fill"
        "stretch" -> "Stretch"
        else -> "Fit"
    }
    val zoomOrAspectBadge = if (zoomScale > 1.05f) {
        "$aspectBadge ${UhPlayerMathHelper.formatZoomScale(zoomScale)}"
    } else {
        aspectBadge
    }
    val orientationBadge = when {
        isOrientationLocked && isLandscape -> "Land"
        isOrientationLocked -> "Port"
        else -> "Auto"
    }
    val sleepBadge = when {
        sleepTimer == SleepTimerOption.END_OF_VIDEO -> "End"
        sleepTimer != SleepTimerOption.OFF && sleepRemainingSec > 0L -> "${(sleepRemainingSec + 59) / 60}m"
        sleepTimer != SleepTimerOption.OFF -> sleepTimer.label
        else -> ""
    }

    val tiles = listOf(
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_SPEED_24,
            label = "Speed",
            badge = UhPlayerMathHelper.formatSpeed(playbackSpeed),
            active = abs(playbackSpeed - 1f) > 0.02f,
            onClick = { onNavigate(PlayerSheetMode.SPEED) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_EQ_24,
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
            iconId = UhIconId.UH_IC_VIDEO_TRACKS_24,
            label = "Tracks",
            onClick = { onNavigate(PlayerSheetMode.TRACKS) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_SLEEP_TIMER_24,
            label = "Sleep Timer",
            badge = sleepBadge,
            active = sleepTimer != SleepTimerOption.OFF,
            onClick = { onNavigate(PlayerSheetMode.SLEEP_TIMER) },
        ),
        ToolTileSpec(
            iconId = UhIconId.IC_HISTORY,
            label = "Jump to Time",
            onClick = { onNavigate(PlayerSheetMode.JUMP_TIME) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_AB_LOOP_24,
            label = "A-B Loop",
            badge = if (abLoop.isActive) "Active" else if (abLoop.pointAMs != null) "Point A" else "",
            active = abLoop.isActive || abLoop.pointAMs != null,
            onClick = { onNavigate(PlayerSheetMode.AB_LOOP) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_RELOAD_24,
            label = "Repeat",
            badge = if (repeatOne) "One" else "Off",
            active = repeatOne,
            onClick = onToggleRepeatOne,
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_BG_AUDIO_24,
            label = "Bg Audio",
            onClick = onPlayAsAudio,
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_ASPECT_24,
            label = "Zoom & Fit",
            badge = zoomOrAspectBadge,
            active = zoomScale > 1.05f || aspectMode != "fit",
            onClick = { onNavigate(PlayerSheetMode.ZOOM_ASPECT) },
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_ROTATE_24,
            label = "Orientation",
            badge = orientationBadge,
            active = isOrientationLocked,
            onClick = onToggleRotate,
        ),
        ToolTileSpec(
            iconId = UhIconId.UH_IC_VIDEO_CUSTOMIZE_24,
            label = "Customize",
            onClick = onOpenCustomize,
        ),
    )

    val tileBgInactive = MaterialTheme.colorScheme.surfaceVariant
    val tileBgActive = MaterialTheme.colorScheme.primary
    val tileFgInactive = MaterialTheme.colorScheme.onSurface
    val tileFgActive = MaterialTheme.colorScheme.onPrimary
    val tileBorderInactive = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier.testTag("player_tools_grid"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tiles.chunked(3).forEach { rowTiles ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowTiles.forEach { tile ->
                    val fg = if (tile.active) tileFgActive else tileFgInactive
                    val badgeBg = if (tile.active) fg.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (tile.active) tileBgActive else tileBgInactive,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (tile.active) tileBgActive else tileBorderInactive,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 90.dp)
                            .testTag("player_tool_tile_${tile.label.lowercase().replace(' ', '_')}")
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = tile.onClick),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 6.dp, vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                painter = uhIconPainter(tile.iconId),
                                contentDescription = tile.label,
                                tint = fg,
                                modifier = Modifier.size(21.dp),
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = tile.label,
                                color = fg,
                                style = TextStyle(
                                    fontSize = 11.sp,
                                    fontWeight = if (tile.active) FontWeight.SemiBold else FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            if (tile.badge.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(badgeBg)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = tile.badge,
                                        color = fg.copy(alpha = 0.88f),
                                        style = TextStyle(
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else {
                                Spacer(Modifier.height(16.dp))
                            }
                        }
                    }
                }
                repeat(3 - rowTiles.size) {
                    Spacer(Modifier.weight(1f).fillMaxHeight())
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
    if (text.isBlank()) return
    val baseSp = if (inPip) 11f else 16f
    val fontSizeSp = (baseSp * (config.fontScalePercent.coerceIn(60, 200) / 100f)).sp
    val textColor = when (config.textColor) {
        "yellow" -> Color(0xFFFFEA61)
        "cyan" -> Color(0xFF7DF9FF)
        "green" -> Color(0xFF98FB98)
        else -> Color.White
    }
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
            color = textColor,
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
internal fun playerHudSurfaceColor(alpha: Float = 0.86f): Color {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    return if (isDark) scheme.surfaceContainerHigh.copy(alpha = alpha)
    else scheme.inverseSurface.copy(alpha = alpha)
}

@Composable
internal fun playerHudContentColor(): Color {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    return if (isDark) scheme.onSurface else scheme.inverseOnSurface
}

@Composable
internal fun playerHudActiveSurfaceColor(): Color {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    return if (isDark) scheme.primary else scheme.inversePrimary
}

@Composable
internal fun playerHudActiveContentColor(): Color {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    return if (isDark) scheme.onPrimary else scheme.inverseSurface
}

/**
 * Slim floating monochrome pill bar with icon, smooth horizontal progress track, and live percentage.
 * Supports 0..100% for brightness and seamless 0..200% for volume + speaker-safe boost.
 */
@Composable
internal fun SlimGesturePillGauge(
    mode: GaugeMode,
    percent: Int,
    maxPercent: Int = if (mode == GaugeMode.VOLUME && percent > 100) 200 else 100,
    modifier: Modifier = Modifier,
) {
    val safeMax = maxPercent.coerceAtLeast(100)
    val clamped = percent.coerceIn(0, safeMax)
    val isBoosted = mode == GaugeMode.VOLUME && clamped > 100
    val iconId = when {
        mode == GaugeMode.BRIGHTNESS -> UhIconId.UH_IC_VIDEO_BRIGHTNESS_24
        clamped == 0 -> UhIconId.UH_IC_VOLUME_OFF_24
        else -> UhIconId.UH_IC_VOLUME_ON_24
    }
    val fillFraction = (clamped.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f)
    val pillBg = playerHudSurfaceColor(alpha = 0.90f)
    val pillFg = playerHudContentColor()

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = pillBg,
        border = BorderStroke(1.dp, if (isBoosted) pillFg.copy(alpha = 0.65f) else pillFg.copy(alpha = 0.24f)),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                painter = uhIconPainter(iconId),
                contentDescription = null,
                tint = pillFg,
                modifier = Modifier.size(17.dp),
            )
            Box(
                modifier = Modifier
                    .width(126.dp)
                    .height(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(pillFg.copy(alpha = 0.22f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fillFraction)
                        .clip(RoundedCornerShape(4.dp))
                        .background(pillFg),
                )
            }
            Text(
                text = "$clamped%",
                color = pillFg,
                fontSize = 12.sp,
                fontWeight = if (isBoosted) FontWeight.Bold else FontWeight.SemiBold,
                modifier = Modifier.width(42.dp),
                textAlign = TextAlign.End,
            )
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
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

/**
 * Neutral permanent button name paired with a subtle compact state tag (e.g., "Quality · Auto", "Speed · 1.5x").
 */
@Composable
internal fun MonochromeTaggedChip(
    label: String,
    tag: String = "",
    iconId: Int? = null,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = if (active) playerHudActiveSurfaceColor() else playerHudSurfaceColor(alpha = 0.72f)
    val fg = if (active) playerHudActiveContentColor() else playerHudContentColor()
    val border = if (active) bg else fg.copy(alpha = 0.24f)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (iconId != null) {
                Icon(
                    painter = uhIconPainter(iconId),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                color = fg,
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (tag.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(fg.copy(alpha = 0.16f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = tag,
                        color = fg.copy(alpha = 0.92f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerPickerModal(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.56f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .heightIn(max = 560.dp)
                .clickable(enabled = false) {}
                .padding(4.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 18.dp, vertical = 14.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                            contentDescription = "Close $title",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                content()
            }
        }
    }
}

@Composable
internal fun PickerChoiceRow(
    label: String,
    selected: Boolean,
    subtitle: String = "",
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 13.sp,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                uhIconPainter(UhIconId.UH_IC_CHECK_24),
                contentDescription = "Selected",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
