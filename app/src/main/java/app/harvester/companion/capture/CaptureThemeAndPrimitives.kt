package app.harvester.companion.capture

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.harvester.companion.theme.uhIconPainter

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
