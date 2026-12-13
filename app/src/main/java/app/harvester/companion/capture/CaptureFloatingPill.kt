package app.harvester.companion.capture

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

// --- Section: MinimalistUhCapturePalette ---

internal data class CaptureSciFiPalette(
    val isDark: Boolean,
    val primary: Color,
    val cyan: Color,
    val live: Color,
    val liveDot: Color,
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

/**
 * Strictly reflects UH Browser's active MaterialTheme surface luminance
 * (Light, Dark, or AMOLED) without letting system dark mode bleed into Light mode.
 */
@Composable
internal fun isCaptureDarkSurface(): Boolean =
    MaterialTheme.colorScheme.background.luminance() < 0.35f

@Composable
internal fun rememberCapturePalette(): CaptureSciFiPalette {
    val scheme = MaterialTheme.colorScheme
    val dark = isCaptureDarkSurface()
    val liveDot = if (dark) Color(0xFF4ADE80) else Color(0xFF16A34A)
    return remember(
        dark,
        scheme.primary,
        scheme.secondary,
        scheme.error,
        scheme.surface,
        scheme.surfaceContainerLow,
        scheme.surfaceContainer,
        scheme.surfaceContainerLowest,
        scheme.outline,
        scheme.onSurfaceVariant,
    ) {
        CaptureSciFiPalette(
            isDark = dark,
            primary = scheme.primary,
            cyan = scheme.primary,
            live = scheme.primary,
            liveDot = liveDot,
            amber = scheme.onSurfaceVariant,
            violet = scheme.secondary,
            error = scheme.error,
            cardFill = scheme.surfaceContainerLow,
            cardFillElevated = scheme.surfaceContainer,
            sheetSurface = scheme.surface,
            topSheen = scheme.outline,
            borderSubtle = scheme.outline,
            codeSurface = if (dark) scheme.surfaceContainerLowest else scheme.surfaceContainerLow,
        )
    }
}

@Composable
internal fun captureStudioBackdropBrush(palette: CaptureSciFiPalette): Brush {
    val bg = MaterialTheme.colorScheme.background
    return Brush.verticalGradient(listOf(bg, bg))
}

@Composable
internal fun SciFiSignalRing(
    active: Boolean,
    accent: Color,
    size: Dp = 20.dp,
) {
    val palette = rememberCapturePalette()
    val dotColor = if (active) palette.liveDot else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
    val transition = rememberInfiniteTransition(label = "uh_capture_dot")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dot_pulse",
    )

    Canvas(modifier = Modifier.size(size)) {
        val maxR = this.size.minDimension * 0.45f
        if (active) {
            drawCircle(
                color = dotColor.copy(alpha = (1f - pulse) * 0.35f),
                radius = maxR * (0.45f + 0.55f * pulse),
                center = center,
            )
            drawCircle(color = dotColor, radius = maxR * 0.36f, center = center)
        } else {
            drawCircle(color = dotColor, radius = maxR * 0.32f, center = center)
        }
    }
}

// --- Section: MinimalistUhPrimitives ---

@Composable
internal fun GlassCard(
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val fill = if (highlighted) scheme.surfaceContainer else scheme.surfaceContainerLow
    val borderColor = if (highlighted) scheme.primary.copy(alpha = 0.45f) else scheme.outline
    val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier

    Surface(
        shape = shape,
        color = fill,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.clip(shape).then(clickMod),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
    val scheme = MaterialTheme.colorScheme
    val isError = tint == scheme.error
    val isAccent = tint == scheme.primary
    val bg = when {
        isError -> scheme.errorContainer
        isAccent -> scheme.primaryContainer
        else -> scheme.surfaceContainerHigh
    }
    val fg = when {
        isError -> scheme.onErrorContainer
        isAccent -> scheme.onPrimaryContainer
        else -> scheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
    ) {
        Text(
            text = text,
            color = fg,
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
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Surface(
        shape = shape,
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, if (selected) scheme.primary.copy(alpha = 0.55f) else scheme.outline),
        modifier = Modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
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
    val scheme = MaterialTheme.colorScheme
    val isError = tint == scheme.error
    val shape = RoundedCornerShape(10.dp)
    val bg = when {
        filled && isError -> scheme.error
        filled -> scheme.primary
        isError -> scheme.errorContainer
        else -> scheme.surfaceContainerHigh
    }
    val fg = when {
        filled && isError -> scheme.onError
        filled -> scheme.onPrimary
        isError -> scheme.onErrorContainer
        else -> scheme.onSurface
    }
    Surface(
        shape = shape,
        color = bg,
        border = if (filled) null else BorderStroke(1.dp, scheme.outline),
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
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
    val scheme = MaterialTheme.colorScheme
    val isError = tint == scheme.error
    val shape = RoundedCornerShape(12.dp)
    val bg = when {
        !enabled -> scheme.surfaceContainerHigh.copy(alpha = 0.55f)
        filled && isError -> scheme.error
        filled -> scheme.primary
        isError -> scheme.errorContainer
        else -> scheme.surfaceContainerHigh
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.45f)
        filled && isError -> scheme.onError
        filled -> scheme.onPrimary
        isError -> scheme.onErrorContainer
        else -> scheme.onSurface
    }
    val border = if (!filled && enabled) BorderStroke(1.dp, scheme.outline) else null

    Surface(
        shape = shape,
        color = bg,
        border = border,
        modifier = modifier
            .heightIn(min = 42.dp)
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (iconId != null) {
                Icon(
                    painter = uhIconPainter(iconId),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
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
    val scheme = MaterialTheme.colorScheme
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
                .background(if (checked) scheme.primaryContainer else scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = uhIconPainter(iconId),
                contentDescription = null,
                tint = if (checked) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = scheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = scheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onPrimary,
                checkedTrackColor = scheme.primary,
                uncheckedBorderColor = scheme.outline,
            ),
        )
    }
}

@Composable
internal fun GlassSectionLabel(title: String, trailing: String = "") {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(),
            color = scheme.onSurfaceVariant,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.weight(1f),
        )
        if (trailing.isNotBlank()) {
            Text(
                text = trailing,
                color = scheme.primary,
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
    val scheme = MaterialTheme.colorScheme
    val isError = accent == scheme.error
    val iconBg = if (isError) scheme.errorContainer else scheme.primaryContainer
    val iconFg = if (isError) scheme.onErrorContainer else scheme.onPrimaryContainer

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.outline),
            shadowElevation = 8.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(iconBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = uhIconPainter(iconId),
                            contentDescription = null,
                            tint = iconFg,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            color = scheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                color = scheme.onSurfaceVariant,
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

// --- Section: ThreeStateFloatingLivePill ---

enum class FloatingPillDisplayMode {
    MINIMIZED_DOCK,
    COMPACT_PILL,
    EXPANDED_HUD,
}

/**
 * 3-state minimalist UH Floating Live Pill rendered in a non-focusable top Popup window
 * so it stays cleanly above hardware SurfaceView webpages while leaving webpage touches unobstructed.
 * Modes: Minimized Edge Dock <-> Compact Live Pill <-> Expanded Mini-HUD.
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
    val screenW = with(density) { config.screenWidthDp.dp.toPx() }
    val screenH = with(density) { config.screenHeightDp.dp.toPx() }
    val edgeMargin = with(density) { 8.dp.toPx() }
    val topMargin = with(density) { 44.dp.toPx() }
    val bottomMargin = with(density) { 84.dp.toPx() }

    var pillSize by remember { mutableStateOf(IntSize(420, 120)) }
    var mode by remember { mutableStateOf(FloatingPillDisplayMode.COMPACT_PILL) }
    var dockedRight by remember { mutableStateOf(true) }
    var offsetX by remember { mutableFloatStateOf((screenW - with(density) { 210.dp.toPx() }).coerceAtLeast(edgeMargin)) }
    var offsetY by remember { mutableFloatStateOf(with(density) { 92.dp.toPx() }) }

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

    Popup(
        alignment = Alignment.TopStart,
        offset = IntOffset(effectiveX.roundToInt(), effectiveY.roundToInt()),
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
        val popupView = LocalView.current
        Box(
            modifier = modifier
                .onSizeChanged { pillSize = it }
                .pointerInput(mode, screenW, screenH, pillSize) {
                    val loc = IntArray(2)
                    var anchorScreenX = 0f
                    var anchorScreenY = 0f
                    var startX = 0f
                    var startY = 0f
                    detectDragGestures(
                        onDragStart = { startLocal ->
                            popupView.getLocationOnScreen(loc)
                            anchorScreenX = loc[0] + startLocal.x
                            anchorScreenY = loc[1] + startLocal.y
                            startX = effectiveX
                            startY = effectiveY
                        },
                        onDragEnd = {
                            val centerX = offsetX + pillSize.width / 2f
                            dockedRight = centerX >= screenW / 2f
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            popupView.getLocationOnScreen(loc)
                            val curScreenX = loc[0] + change.position.x
                            val curScreenY = loc[1] + change.position.y
                            offsetX = (startX + (curScreenX - anchorScreenX)).coerceIn(minX, maxX)
                            offsetY = (startY + (curScreenY - anchorScreenY)).coerceIn(minY, maxY)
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
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SciFiSignalRing(active = true, accent = palette.liveDot, size = 15.dp)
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
                            modifier = Modifier.widthIn(min = 240.dp, max = 288.dp),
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
