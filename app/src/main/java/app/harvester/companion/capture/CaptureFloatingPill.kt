package app.harvester.companion.capture

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

// --- Section: AdaptiveSciFiGlassSystem ---

internal data class CaptureSciFiPalette(
    val isDark: Boolean,
    val primary: Color,
    val cyan: Color,
    val live: Color,
    val amber: Color,
    val violet: Color,
    val error: Color,
    val cardFill: Color,
    val cardFillElevated: Color,
    val sheetSurface: Color,
    val topSheen: Color,
    val borderSubtle: Color,
    val codeSurface: Color,
)

@Composable
internal fun isCaptureDarkSurface(): Boolean {
    val bg = MaterialTheme.colorScheme.background
    return bg.luminance() < 0.35f || isSystemInDarkTheme()
}

@Composable
internal fun rememberCapturePalette(): CaptureSciFiPalette {
    val scheme = MaterialTheme.colorScheme
    val dark = isCaptureDarkSurface()
    val primary = scheme.primary
    val cyan = if (dark) lerp(Color(0xFF22D3EE), primary, 0.22f) else lerp(Color(0xFF0284C7), primary, 0.25f)
    val live = if (dark) Color(0xFF34D399) else Color(0xFF059669)
    val amber = if (dark) Color(0xFFFBBF24) else Color(0xFFD97706)
    val violet = if (dark) lerp(Color(0xFFA78BFA), primary, 0.2f) else Color(0xFF7C3AED)
    val cardFill = if (dark) {
        lerp(scheme.surfaceContainerHigh, primary, 0.06f).copy(alpha = 0.80f)
    } else {
        lerp(scheme.surface, primary, 0.03f).copy(alpha = 0.94f)
    }
    val cardFillElevated = if (dark) {
        lerp(scheme.surfaceContainerHigh, primary, 0.12f).copy(alpha = 0.92f)
    } else {
        lerp(scheme.surface, primary, 0.06f).copy(alpha = 0.98f)
    }
    val sheetSurface = if (dark) {
        lerp(scheme.surfaceContainerHigh, primary, 0.07f)
    } else {
        lerp(scheme.background, primary, 0.02f)
    }
    val codeSurface = if (dark) {
        lerp(Color(0xFF070B14), primary, 0.06f)
    } else {
        lerp(Color(0xFFF4F7FC), primary, 0.03f)
    }
    return remember(dark, primary, scheme.surfaceContainerHigh, scheme.background, scheme.error) {
        CaptureSciFiPalette(
            isDark = dark,
            primary = primary,
            cyan = cyan,
            live = live,
            amber = amber,
            violet = violet,
            error = scheme.error,
            cardFill = cardFill,
            cardFillElevated = cardFillElevated,
            sheetSurface = sheetSurface,
            topSheen = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.72f),
            borderSubtle = if (dark) primary.copy(alpha = 0.22f) else primary.copy(alpha = 0.18f),
            codeSurface = codeSurface,
        )
    }
}

@Composable
internal fun captureStudioBackdropBrush(palette: CaptureSciFiPalette): Brush {
    val bg = MaterialTheme.colorScheme.background
    return Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to lerp(bg, palette.primary, if (palette.isDark) 0.16f else 0.07f),
            0.28f to lerp(bg, palette.cyan, if (palette.isDark) 0.05f else 0.02f),
            1.0f to bg,
        ),
    )
}

@Composable
internal fun SciFiSignalRing(
    active: Boolean,
    accent: Color,
    size: Dp = 26.dp,
) {
    val transition = rememberInfiniteTransition(label = "scifi_signal_ring")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ring_pulse",
    )
    val idleTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)

    Canvas(modifier = Modifier.size(size)) {
        val center = this.center
        val maxR = this.size.minDimension * 0.48f
        if (active) {
            val outerR = maxR * (0.45f + 0.55f * pulse)
            val outerAlpha = (1f - pulse) * 0.62f
            drawCircle(
                color = accent.copy(alpha = outerAlpha),
                radius = outerR,
                center = center,
                style = Stroke(width = 1.8.dp.toPx()),
            )
            drawCircle(
                color = accent.copy(alpha = 0.22f),
                radius = maxR * 0.58f,
                center = center,
            )
            drawCircle(
                color = accent,
                radius = maxR * 0.30f,
                center = center,
            )
        } else {
            drawCircle(
                color = idleTint,
                radius = maxR * 0.65f,
                center = center,
                style = Stroke(width = 1.4.dp.toPx()),
            )
            drawCircle(
                color = idleTint,
                radius = maxR * 0.26f,
                center = center,
            )
        }
    }
}

@Composable
internal fun GlassCard(
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = rememberCapturePalette()
    val shape = RoundedCornerShape(18.dp)
    val baseFill = if (highlighted) palette.cardFillElevated else palette.cardFill
    val borderBrush = Brush.linearGradient(
        colors = if (highlighted) {
            listOf(
                accentColor.copy(alpha = if (palette.isDark) 0.78f else 0.55f),
                palette.cyan.copy(alpha = if (palette.isDark) 0.35f else 0.22f),
                accentColor.copy(alpha = if (palette.isDark) 0.48f else 0.30f),
            )
        } else {
            listOf(
                palette.topSheen,
                accentColor.copy(alpha = if (palette.isDark) 0.22f else 0.14f),
                MaterialTheme.colorScheme.onSurface.copy(alpha = if (palette.isDark) 0.08f else 0.07f),
            )
        },
    )
    val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier

    Surface(
        shape = shape,
        color = baseFill,
        border = BorderStroke(if (highlighted) 1.2.dp else 1.dp, borderBrush),
        shadowElevation = if (palette.isDark) 0.dp else 3.dp,
        modifier = modifier.clip(shape).then(clickMod),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            accentColor.copy(alpha = if (highlighted) (if (palette.isDark) 0.16f else 0.08f) else (if (palette.isDark) 0.05f else 0.02f)),
                            Color.Transparent,
                        ),
                    ),
                ),
        ) {
            // Subtle top specular hairline sheen
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                accentColor.copy(alpha = if (highlighted) 0.50f else 0.22f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun GlassBadge(
    text: String,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    val dark = isCaptureDarkSurface()
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = tint.copy(alpha = if (dark) 0.18f else 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = if (dark) 0.42f else 0.30f)),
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
    val palette = rememberCapturePalette()
    val bg = if (selected) accent.copy(alpha = if (palette.isDark) 0.26f else 0.16f)
    else palette.cardFill
    val borderBrush = if (selected) {
        Brush.horizontalGradient(listOf(accent.copy(alpha = 0.78f), palette.cyan.copy(alpha = 0.55f)))
    } else {
        Brush.horizontalGradient(listOf(palette.borderSubtle, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)))
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = BorderStroke(1.dp, borderBrush),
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
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}

@Composable
internal fun GlassMicroChip(
    label: String,
    iconId: Int? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val dark = isCaptureDarkSurface()
    val shape = RoundedCornerShape(10.dp)
    val bg = if (filled) tint else tint.copy(alpha = if (dark) 0.16f else 0.11f)
    val fg = if (filled) Color.White else tint
    Surface(
        shape = shape,
        color = bg,
        border = if (filled) null else BorderStroke(1.dp, tint.copy(alpha = if (dark) 0.40f else 0.28f)),
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (iconId != null) {
                Icon(
                    painter = uhIconPainter(iconId),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = label,
                color = fg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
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
    val palette = rememberCapturePalette()
    val shape = RoundedCornerShape(14.dp)
    val fg = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        filled -> Color.White
        else -> tint
    }
    val fillBrush = when {
        !enabled -> Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.35f),
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.35f),
            ),
        )
        filled -> Brush.horizontalGradient(
            listOf(tint, lerp(tint, palette.cyan, 0.26f)),
        )
        else -> Brush.horizontalGradient(
            listOf(tint.copy(alpha = if (palette.isDark) 0.18f else 0.11f), tint.copy(alpha = if (palette.isDark) 0.10f else 0.06f)),
        )
    }
    val borderBrush = Brush.horizontalGradient(
        listOf(
            tint.copy(alpha = if (enabled) (if (filled) 0.85f else 0.48f) else 0.14f),
            lerp(tint, palette.cyan, 0.4f).copy(alpha = if (enabled) 0.35f else 0.10f),
        ),
    )

    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(fillBrush)
            .border(1.dp, borderBrush, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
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
internal fun GlassSwitchRow(
    title: String,
    subtitle: String,
    iconId: Int,
    accent: Color,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = rememberCapturePalette()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accent.copy(alpha = if (checked) 0.20f else 0.10f))
                .border(1.dp, accent.copy(alpha = if (checked) 0.48f else 0.20f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = uhIconPainter(iconId),
                contentDescription = null,
                tint = if (checked) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accent,
                uncheckedBorderColor = palette.borderSubtle,
            ),
        )
    }
}

@Composable
internal fun GlassSectionLabel(title: String, trailing: String = "") {
    val palette = rememberCapturePalette()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 12.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Brush.verticalGradient(listOf(palette.primary, palette.cyan))),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = title.uppercase(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.9.sp,
            modifier = Modifier.weight(1f),
        )
        if (trailing.isNotBlank()) {
            Text(
                text = trailing,
                color = palette.cyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
internal fun SciFiGlassDialog(
    title: String,
    subtitle: String = "",
    iconId: Int,
    accent: Color = MaterialTheme.colorScheme.primary,
    onDismiss: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
    actions: @Composable () -> Unit,
) {
    val palette = rememberCapturePalette()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = palette.sheetSurface,
            border = BorderStroke(
                1.2.dp,
                Brush.linearGradient(
                    listOf(accent.copy(alpha = 0.72f), palette.cyan.copy(alpha = 0.28f), accent.copy(alpha = 0.40f)),
                ),
            ),
            shadowElevation = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(accent.copy(alpha = if (palette.isDark) 0.14f else 0.06f), Color.Transparent),
                        ),
                    )
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.18f))
                            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = uhIconPainter(iconId),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                body()
                actions()
            }
        }
    }
}

internal fun buildCurlCommand(entry: CapturedNetworkEntry, redact: Boolean, strict: Boolean): String {
    val safeUrl = CapturePrivacyShield.sanitizeUrl(entry.url, redact, strict).replace("'", "'\\''")
    val safeHeaders = CapturePrivacyShield.sanitizeHeaders(entry.reqHeaders, redact, strict)
    val sb = StringBuilder("curl -X ${entry.method} '$safeUrl'")
    safeHeaders.entries.take(18).forEach { (k, v) ->
        val safeV = v.replace("'", "'\\''")
        sb.append(" \\\n  -H '$k: $safeV'")
    }
    if (entry.reqBodyPreview.isNotBlank() && entry.method != "GET" && entry.method != "HEAD") {
        val safeBody = CapturePrivacyShield.sanitizeText(entry.reqBodyPreview, redact, strict).replace("'", "'\\''")
        sb.append(" \\\n  --data-raw '$safeBody'")
    }
    return sb.toString()
}

// --- Section: CaptureFloatingPill ---

/**
 * Draggable Adaptive Sci-Fi Glass mini-HUD shown over the browser while Capture Studio is active.
 * Tap to expand Smart Site Brain status, next-step hint, and 1-tap Snapshot / Target / Studio / Stop controls.
 */
@Composable
fun CaptureFloatingPill(
    modifier: Modifier = Modifier,
) {
    val state by CaptureStudioEngine.state.collectAsState()
    if (!state.active || !state.floatingPillEnabled) return

    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val brain = remember(
        state.sessionId,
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
    val maxX = with(density) { (config.screenWidthDp.dp - 184.dp).coerceAtLeast(12.dp).toPx() }
    val maxY = with(density) { (config.screenHeightDp.dp - 200.dp).coerceAtLeast(64.dp).toPx() }
    val initX = with(density) { (config.screenWidthDp.dp - 196.dp).coerceAtLeast(12.dp).toPx() }
    val initY = with(density) { 86.dp.toPx() }

    var offsetX by remember { mutableFloatStateOf(initX) }
    var offsetY by remember { mutableFloatStateOf(initY) }
    var expanded by remember { mutableStateOf(false) }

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
            color = palette.cardFillElevated,
            border = BorderStroke(
                1.2.dp,
                Brush.linearGradient(
                    listOf(palette.primary.copy(alpha = 0.78f), palette.cyan.copy(alpha = 0.65f), palette.live.copy(alpha = 0.55f)),
                ),
            ),
            shadowElevation = 10.dp,
            modifier = Modifier
                .widthIn(max = 296.dp)
                .clip(RoundedCornerShape(20.dp))
                .clickable { expanded = !expanded },
        ) {
            Column(
                modifier = Modifier
                    .background(
                        Brush.verticalGradient(
                            listOf(palette.primary.copy(alpha = if (palette.isDark) 0.16f else 0.08f), Color.Transparent),
                        ),
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    SciFiSignalRing(active = true, accent = palette.live, size = 18.dp)
                    Text(
                        text = "${state.networkEntries.size} req · ${state.mediaItems.size} media · ${brain.progressPercent}%",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                AnimatedVisibility(visible = expanded) {
                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_BRAIN_24),
                                contentDescription = null,
                                tint = palette.cyan,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = brain.archetypeLabel,
                                color = palette.cyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = brain.nextStepHint,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(9.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CAPTURE_SNAPSHOT_24,
                                tint = palette.primary,
                                contentDesc = "Snapshot",
                                onClick = {
                                    CaptureStudioEngine.triggerActiveTabSnapshot()
                                    Toast.makeText(context, "Page snapshot captured", Toast.LENGTH_SHORT).show()
                                },
                            )
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CAPTURE_PICKER_24,
                                tint = palette.cyan,
                                contentDesc = "Pick selector",
                                onClick = {
                                    expanded = false
                                    CaptureStudioEngine.startSelectorPicker()
                                    Toast.makeText(context, "Tap an element on page", Toast.LENGTH_SHORT).show()
                                },
                            )
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CAPTURE_STUDIO_24,
                                tint = palette.live,
                                contentDesc = "Open Studio",
                                onClick = {
                                    expanded = false
                                    context.startActivity(Intent(context, ToolsActivity::class.java))
                                },
                            )
                            PillActionIcon(
                                iconId = UhIconId.UH_IC_CLOSE_24,
                                tint = palette.error,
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
        color = tint.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.42f)),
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
