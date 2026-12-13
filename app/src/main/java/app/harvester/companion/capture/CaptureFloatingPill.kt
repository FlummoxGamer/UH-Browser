package app.harvester.companion.capture

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

// --- Section: SharedFrostedGlassPrimitives ---

@Composable
internal fun isCaptureDarkSurface(): Boolean {
    val bg = MaterialTheme.colorScheme.background
    return bg.luminance() < 0.35f || isSystemInDarkTheme()
}

@Composable
internal fun GlassCard(
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = isCaptureDarkSurface()
    val shape = RoundedCornerShape(18.dp)
    val baseFill = if (dark) {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (highlighted) 0.88f else 0.76f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = if (highlighted) 0.96f else 0.90f)
    }
    val borderColor = if (highlighted) {
        accentColor.copy(alpha = if (dark) 0.52f else 0.40f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.12f else 0.10f)
    }
    val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier

    Surface(
        shape = shape,
        color = baseFill,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = if (dark) 0.dp else 2.dp,
        modifier = modifier.clip(shape).then(clickMod),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            accentColor.copy(alpha = if (highlighted) 0.10f else 0.03f),
                            Color.Transparent,
                        )
                    )
                )
                .padding(14.dp),
            content = content,
        )
    }
}

@Composable
internal fun GlassBadge(
    text: String,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.30f)),
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun GlassFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val dark = isCaptureDarkSurface()
    val bg = if (selected) accent.copy(alpha = if (dark) 0.24f else 0.15f)
    else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (dark) 0.55f else 0.72f)
    val border = if (selected) accent.copy(alpha = 0.6f)
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

@Composable
internal fun GlassActionButton(
    label: String,
    iconId: Int? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    filled: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val bg = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.4f)
        filled -> tint
        else -> tint.copy(alpha = 0.13f)
    }
    val fg = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        filled -> Color.White
        else -> tint
    }
    Surface(
        shape = shape,
        color = bg,
        border = if (filled) null else BorderStroke(1.dp, tint.copy(alpha = if (enabled) 0.34f else 0.12f)),
        modifier = modifier
            .heightIn(min = 46.dp)
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (iconId != null) {
                Icon(
                    painter = uhIconPainter(iconId),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(7.dp))
            }
            Text(
                text = label,
                color = fg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun GlassSectionLabel(title: String, trailing: String = "") {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.weight(1f),
        )
        if (trailing.isNotBlank()) {
            Text(
                text = trailing,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

// --- Section: CaptureFloatingPill ---

/**
 * Draggable frosted-glass live HUD pill shown over the browser while Capture Studio is active.
 * Toggleable ON/OFF in Capture Studio Brain tab, with live Smart Site Brain progress & next-step hint.
 */
@Composable
fun CaptureFloatingPill(
    modifier: Modifier = Modifier,
) {
    val state by CaptureStudioEngine.state.collectAsState()
    if (!state.active || !state.floatingPillEnabled) return

    val context = LocalContext.current
    val brain = remember(
        state.networkEntries.size,
        state.mediaItems.size,
        state.subtitleTracks.size,
        state.domSnapshots.size,
        state.cookiesByHost.size,
    ) {
        CaptureSiteBrain.analyze(context, state)
    }

    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val maxX = with(density) { (config.screenWidthDp.dp - 175.dp).coerceAtLeast(12.dp).toPx() }
    val maxY = with(density) { (config.screenHeightDp.dp - 200.dp).coerceAtLeast(64.dp).toPx() }
    val initX = with(density) { (config.screenWidthDp.dp - 188.dp).coerceAtLeast(12.dp).toPx() }
    val initY = with(density) { 86.dp.toPx() }

    var offsetX by remember { mutableFloatStateOf(initX) }
    var offsetY by remember { mutableFloatStateOf(initY) }
    var expanded by remember { mutableStateOf(false) }

    val pulse = rememberInfiniteTransition(label = "cap_pill_pulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "cap_dot",
    )

    val liveCyan = Color(0xFF22D3EE)
    val liveGreen = Color(0xFF34D399)
    val clampedX = offsetX.coerceIn(8f, maxX)
    val clampedY = offsetY.coerceIn(16f, maxY)

    Box(
        modifier = modifier
            .statusBarsPadding()
            .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
            .pointerInput(maxX, maxY) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX = (offsetX + dragAmount.x).coerceIn(8f, maxX)
                    offsetY = (offsetY + dragAmount.y).coerceIn(16f, maxY)
                }
            },
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
            border = BorderStroke(1.dp, liveCyan.copy(alpha = 0.45f)),
            shadowElevation = 8.dp,
            modifier = Modifier
                .widthIn(max = 285.dp)
                .clip(RoundedCornerShape(20.dp))
                .clickable { expanded = !expanded },
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .alpha(dotAlpha)
                            .clip(CircleShape)
                            .background(liveGreen),
                    )
                    Text(
                        text = "${state.networkEntries.size} req · ${state.mediaItems.size} media · ${brain.progressPercent}%",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                AnimatedVisibility(visible = expanded) {
                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        Text(
                            text = brain.archetypeLabel,
                            color = liveCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = brain.nextStepHint,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CAMERA_24,
                                tint = MaterialTheme.colorScheme.primary,
                                contentDesc = "Snapshot",
                                onClick = {
                                    CaptureStudioEngine.triggerActiveTabSnapshot()
                                    Toast.makeText(context, "Page snapshot captured", Toast.LENGTH_SHORT).show()
                                },
                            )
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CAT_CUSTOM_RULES_24,
                                tint = liveCyan,
                                contentDesc = "Pick selector",
                                onClick = {
                                    expanded = false
                                    CaptureStudioEngine.startSelectorPicker()
                                    Toast.makeText(context, "Tap an element on page", Toast.LENGTH_SHORT).show()
                                },
                            )
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_DEVTOOLS_24,
                                tint = MaterialTheme.colorScheme.onSurface,
                                contentDesc = "Open Studio",
                                onClick = {
                                    expanded = false
                                    context.startActivity(Intent(context, ToolsActivity::class.java))
                                },
                            )
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CLOSE_24,
                                tint = MaterialTheme.colorScheme.error,
                                contentDesc = "Stop capture",
                                onClick = {
                                    expanded = false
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

@Composable
private fun PillActionIcon(
    iconId: Int,
    tint: Color,
    contentDesc: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = tint.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.32f)),
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = uhIconPainter(iconId),
                contentDescription = contentDesc,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
