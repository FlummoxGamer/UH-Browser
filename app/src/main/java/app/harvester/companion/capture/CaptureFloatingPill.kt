package app.harvester.companion.capture

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

// --- Section: ThreeStateFloatingLivePill ---

enum class FloatingPillDisplayMode {
    MINIMIZED_DOCK,
    COMPACT_PILL,
    EXPANDED_HUD,
}

/**
 * 3-state minimalist UH Floating Live Pill rendered directly inside [HomeActivity]'s top-level Compose
 * layer (no sub-window Popup), so Android SurfaceView z-ordering never hides or misaligns it over webpages
 * and non-pill touches pass seamlessly through to GeckoView.
 */
@Composable
fun CaptureFloatingPill(
    modifier: Modifier = Modifier,
) {
    val state by CaptureStudioEngine.state.collectAsState()
    if (!state.active || !state.floatingPillEnabled) return

    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val palette = rememberCapturePalette()
    val brain = remember(
        state.sessionId,
        state.active,
        state.networkEntries.size,
        state.mediaItems.size,
        state.subtitleTracks.size,
        state.domSnapshots.size,
        state.cookiesByHost.size,
        state.journeyNodes.size,
        state.hookEvents.size,
        state.pickedSelectors.size,
    ) {
        CaptureSiteBrain.analyze(context, state)
    }

    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val screenW = with(density) { config.screenWidthDp.dp.toPx() }
    val screenH = with(density) { config.screenHeightDp.dp.toPx() } + statusTopPx + navBottomPx
    val edgeMargin = with(density) { 8.dp.toPx() }
    val topMargin = statusTopPx + with(density) { 12.dp.toPx() }
    val bottomMargin = navBottomPx + with(density) { 78.dp.toPx() }

    var pillSize by remember { mutableStateOf(IntSize(420, 110)) }
    var mode by remember { mutableStateOf(FloatingPillDisplayMode.COMPACT_PILL) }
    var dockedRight by remember { mutableStateOf(true) }
    var offsetX by remember {
        mutableFloatStateOf((screenW - with(density) { 220.dp.toPx() }).coerceAtLeast(edgeMargin))
    }
    var offsetY by remember { mutableFloatStateOf(statusTopPx + with(density) { 72.dp.toPx() }) }

    val minX = if (mode == FloatingPillDisplayMode.MINIMIZED_DOCK) 0f else edgeMargin
    val maxX = if (mode == FloatingPillDisplayMode.MINIMIZED_DOCK) {
        (screenW - pillSize.width).coerceAtLeast(0f)
    } else {
        (screenW - pillSize.width - edgeMargin).coerceAtLeast(minX)
    }
    val minY = topMargin
    val maxY = (screenH - pillSize.height - bottomMargin).coerceAtLeast(minY)

    val effectiveX = when (mode) {
        FloatingPillDisplayMode.MINIMIZED_DOCK -> if (dockedRight) maxX else 0f
        else -> offsetX.coerceIn(minX, maxX)
    }
    val effectiveY = offsetY.coerceIn(minY, maxY)

    Box(
        modifier = modifier
            .zIndex(24f)
            .offset { IntOffset(effectiveX.roundToInt(), effectiveY.roundToInt()) }
            .onSizeChanged { pillSize = it }
            .pointerInput(mode, screenW, screenH, pillSize, minX, maxX, minY, maxY) {
                detectDragGestures(
                    onDragEnd = {
                        val centerX = offsetX + pillSize.width / 2f
                        dockedRight = centerX >= screenW / 2f
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        offsetX = (offsetX + dragAmount.x).coerceIn(minX, maxX)
                        offsetY = (offsetY + dragAmount.y).coerceIn(minY, maxY)
                    },
                )
            },
    ) {
        AnimatedContent(
            targetState = mode,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
            label = "capture_pill_mode",
        ) { currentMode ->
            when (currentMode) {
                FloatingPillDisplayMode.MINIMIZED_DOCK -> {
                    val dockShape = if (dockedRight) {
                        RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp)
                    } else {
                        RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp)
                    }
                    Surface(
                        shape = dockShape,
                        color = scheme.surfaceContainer,
                        border = BorderStroke(1.dp, scheme.outline),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .clip(dockShape)
                            .clickable { mode = FloatingPillDisplayMode.COMPACT_PILL },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            SciFiSignalRing(active = true, accent = palette.liveDot, size = 14.dp)
                            Icon(
                                painter = uhIconPainter(
                                    if (dockedRight) UhIconId.UH_IC_BACK_24 else UhIconId.UH_IC_CHEVRON_RIGHT_24,
                                ),
                                contentDescription = "Restore pill",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }

                FloatingPillDisplayMode.COMPACT_PILL -> {
                    val pillShape = RoundedCornerShape(20.dp)
                    Surface(
                        shape = pillShape,
                        color = scheme.surfaceContainer,
                        border = BorderStroke(1.dp, scheme.outline),
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .clip(pillShape)
                            .clickable { mode = FloatingPillDisplayMode.EXPANDED_HUD },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SciFiSignalRing(active = true, accent = palette.liveDot, size = 15.dp)
                            if (state.mitmEnabled) {
                                GlassBadge("VPN", scheme.primary)
                            }
                            Text(
                                text = "${state.networkEntries.size} req · ${state.mediaItems.size} media · ${brain.progressPercent}%",
                                color = scheme.onSurface,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(scheme.surfaceContainerHigh)
                                    .clickable {
                                        dockedRight = (offsetX + pillSize.width / 2f) >= screenW / 2f
                                        mode = FloatingPillDisplayMode.MINIMIZED_DOCK
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_MINIMIZE_24),
                                    contentDescription = "Minimize to edge",
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }

                FloatingPillDisplayMode.EXPANDED_HUD -> {
                    val cardShape = RoundedCornerShape(18.dp)
                    Surface(
                        shape = cardShape,
                        color = scheme.surface,
                        border = BorderStroke(1.dp, scheme.outline),
                        shadowElevation = 10.dp,
                        modifier = Modifier.widthIn(min = 248.dp, max = 300.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                SciFiSignalRing(active = true, accent = palette.liveDot, size = 16.dp)
                                Text(
                                    text = brain.archetypeLabel,
                                    color = scheme.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (state.mitmEnabled) {
                                    GlassBadge("MITM", scheme.primary)
                                }
                                Text(
                                    text = "${brain.progressPercent}%",
                                    color = scheme.primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                PillSmallIcon(
                                    iconId = UhIconId.UH_IC_MINIMIZE_24,
                                    contentDesc = "Minimize to edge",
                                    onClick = {
                                        dockedRight = (offsetX + pillSize.width / 2f) >= screenW / 2f
                                        mode = FloatingPillDisplayMode.MINIMIZED_DOCK
                                    },
                                )
                                PillSmallIcon(
                                    iconId = UhIconId.UH_IC_CLOSE_24,
                                    contentDesc = "Collapse pill",
                                    onClick = { mode = FloatingPillDisplayMode.COMPACT_PILL },
                                )
                            }

                            LinearProgressIndicator(
                                progress = { brain.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = scheme.primary,
                                trackColor = scheme.surfaceContainerHigh,
                            )

                            if (brain.missingLabels.isNotEmpty()) {
                                Text(
                                    text = "Missing (${brain.missingCount}): ${brain.missingLabels.take(2).joinToString(" · ")}",
                                    color = scheme.primary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Text(
                                text = brain.nextStepHint,
                                color = scheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PillActionIcon(
                                    iconId = UhIconId.UH_IC_CAPTURE_SNAPSHOT_24,
                                    label = "Snap",
                                    destructive = false,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        CaptureStudioEngine.triggerActiveTabSnapshot()
                                        Toast.makeText(context, "Page snapshot captured", Toast.LENGTH_SHORT).show()
                                    },
                                )
                                PillActionIcon(
                                    iconId = UhIconId.UH_IC_CAPTURE_PICKER_24,
                                    label = "Pick",
                                    destructive = false,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        mode = FloatingPillDisplayMode.COMPACT_PILL
                                        CaptureStudioEngine.startSelectorPicker()
                                        Toast.makeText(context, "Tap an element on page", Toast.LENGTH_SHORT).show()
                                    },
                                )
                                PillActionIcon(
                                    iconId = UhIconId.UH_IC_CAPTURE_STUDIO_24,
                                    label = "Studio",
                                    destructive = false,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        mode = FloatingPillDisplayMode.COMPACT_PILL
                                        context.startActivity(Intent(context, ToolsActivity::class.java))
                                    },
                                )
                                PillActionIcon(
                                    iconId = UhIconId.UH_IC_PAUSE_24,
                                    label = "Stop",
                                    destructive = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        mode = FloatingPillDisplayMode.COMPACT_PILL
                                        CaptureStudioEngine.stop()
                                        Toast.makeText(context, "Capture stopped", Toast.LENGTH_SHORT).show()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PillSmallIcon(
    iconId: Int,
    contentDesc: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = uhIconPainter(iconId),
            contentDescription = contentDesc,
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(13.dp),
        )
    }
}

@Composable
private fun PillActionIcon(
    iconId: Int,
    label: String,
    destructive: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val bg = if (destructive) scheme.errorContainer else scheme.surfaceContainerHigh
    val fg = if (destructive) scheme.onErrorContainer else scheme.onSurface
    Surface(
        shape = shape,
        color = bg,
        border = BorderStroke(1.dp, if (destructive) scheme.error.copy(alpha = 0.35f) else scheme.outline),
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                painter = uhIconPainter(iconId),
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                color = fg,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}
