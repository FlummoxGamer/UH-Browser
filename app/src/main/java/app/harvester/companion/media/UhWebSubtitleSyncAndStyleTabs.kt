package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

// --- Section: SubtitleSyncStepperBar ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleSyncStepperPanel(
    delayMs: Int,
    stepMs: Int,
    isLandscape: Boolean = false,
    onStepSizeChange: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onReset: () -> Unit,
    onSliderChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val secFormatted = String.format(Locale.US, "%+.2f s", delayMs / 1000f)

    @Composable
    fun StepperBlock(compact: Boolean) {
        Text(
            text = if (compact) "Hold − or + to step continuously." else "Adjust subtitle timing if captions appear too early or too late. Hold − or + to step continuously.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = scheme.surfaceContainer,
            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = if (compact) 10.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                HoldRepeatStepButton(label = "−", onStep = { onStep(-stepMs) })
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (delayMs == 0) "0.00 s" else secFormatted,
                        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = when {
                            delayMs < 0 -> "Earlier (${delayMs} ms)"
                            delayMs > 0 -> "Later (+${delayMs} ms)"
                            else -> "In sync"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                HoldRepeatStepButton(label = "+", onStep = { onStep(stepMs) })
            }
        }
    }

    @Composable
    fun StepSizeAndSliderBlock(compact: Boolean) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("STEP SIZE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            OutlinedButton(
                onClick = onReset,
                enabled = delayMs != 0,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Reset", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(50, 100, 250, 500).forEach { size ->
                SubtitleChoiceChip(
                    label = "$size ms",
                    selected = stepMs == size,
                    enabled = true,
                    onClick = { onStepSizeChange(size) },
                )
            }
        }
        Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
        Slider(
            value = delayMs.toFloat(),
            onValueChange = { raw ->
                onSliderChange((raw.roundToInt() / 50 * 50).coerceIn(-5000, 5000))
            },
            valueRange = -5000f..5000f,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("-5.0 s", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            Text("0 s", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            Text("+5.0 s", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier
                    .weight(0.46f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                StepperBlock(compact = true)
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(scheme.outlineVariant.copy(alpha = 0.38f)),
            )
            Column(
                modifier = Modifier
                    .weight(0.54f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                StepSizeAndSliderBlock(compact = true)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            StepperBlock(compact = false)
            Spacer(Modifier.height(14.dp))
            StepSizeAndSliderBlock(compact = false)
        }
    }
}

@Composable
private fun HoldRepeatStepButton(
    label: String,
    onStep: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val currentOnStep by rememberUpdatedState(onStep)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = scheme.primaryContainer,
        contentColor = scheme.onPrimaryContainer,
        modifier = Modifier
            .size(width = 56.dp, height = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    currentOnStep()
                    val repeatJob = scope.launch {
                        delay(360L)
                        while (true) {
                            currentOnStep()
                            delay(110L)
                        }
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        repeatJob.cancel()
                    }
                }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onPrimaryContainer,
            )
        }
    }
}

// --- Section: SubtitleStylePanel ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleStylePanel(
    host: String,
    isPrivate: Boolean,
    globalOverride: Boolean,
    styleActiveHere: Boolean,
    fontScale: Int,
    textColor: String,
    bgStyle: String,
    bottomOffset: Int,
    isLandscape: Boolean = false,
    onToggleSiteOverride: (Boolean) -> Unit,
    onToggleGlobalOverride: (Boolean) -> Unit,
    onFontScaleChange: (Int) -> Unit,
    onTextColorChange: (String) -> Unit,
    onBgStyleChange: (String) -> Unit,
    onBottomOffsetChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    @Composable
    fun OverrideSwitchesAndPreview(previewHeightDp: Int, tight: Boolean) {
        if (!isPrivate && host.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Override subtitles on $host",
                        style = if (tight) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!tight) {
                        Text(
                            text = "Lightweight style rules for this site only",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(checked = styleActiveHere, onCheckedChange = onToggleSiteOverride)
            }
            Spacer(Modifier.height(if (tight) 4.dp else 8.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Apply on all websites by default",
                    style = if (tight) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!tight) {
                    Text(
                        text = "Off by default to keep players fast and smooth",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Switch(checked = globalOverride, onCheckedChange = onToggleGlobalOverride)
        }

        Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(previewHeightDp.dp)
                    .background(Brush.verticalGradient(listOf(scheme.scrim.copy(alpha = 0.72f), scheme.scrim.copy(alpha = 0.90f)))),
            ) {
                SubtitleOverlayText(
                    text = if (!styleActiveHere) "Site original subtitle style" else "Custom subtitle preview",
                    config = PlayerSubtitleConfig(
                        fontScalePercent = if (!styleActiveHere) 125 else fontScale,
                        bgStyle = if (!styleActiveHere) "shadow" else bgStyle,
                        textColor = if (!styleActiveHere) "white" else textColor,
                        bottomOffsetPercent = if (!styleActiveHere) 8 else bottomOffset,
                    ),
                    inPip = false,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 10.dp, vertical = (4 + (bottomOffset * 0.35f).roundToInt()).dp),
                )
            }
        }
    }

    @Composable
    fun StyleSlidersAndChips(tight: Boolean) {
        Column(modifier = Modifier.alpha(if (styleActiveHere) 1f else 0.5f)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("FONT SIZE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("$fontScale%", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value = fontScale.toFloat(),
                enabled = styleActiveHere,
                onValueChange = { onFontScaleChange((it.roundToInt() / 5 * 5).coerceIn(70, 200)) },
                valueRange = 70f..200f,
                modifier = if (tight) Modifier.height(32.dp) else Modifier,
            )

            Spacer(Modifier.height(6.dp))
            Text("TEXT COLOR", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green").forEach { (id, lbl) ->
                    SubtitleChoiceChip(lbl, textColor == id, styleActiveHere) { onTextColorChange(id) }
                }
            }

            Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
            Text("BACKGROUND STYLE", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("none" to "None", "shadow" to "Shadow", "pill" to "Soft Pill", "solid" to "Solid Bar").forEach { (id, lbl) ->
                    SubtitleChoiceChip(lbl, bgStyle == id, styleActiveHere) { onBgStyleChange(id) }
                }
            }

            Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("BOTTOM POSITION", color = scheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("$bottomOffset%", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value = bottomOffset.toFloat(),
                enabled = styleActiveHere,
                onValueChange = { onBottomOffsetChange(it.roundToInt().coerceIn(0, 35)) },
                valueRange = 0f..35f,
                modifier = if (tight) Modifier.height(32.dp) else Modifier,
            )
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier
                    .weight(0.45f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                OverrideSwitchesAndPreview(previewHeightDp = 76, tight = true)
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(scheme.outlineVariant.copy(alpha = 0.38f)),
            )
            Column(
                modifier = Modifier
                    .weight(0.55f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                StyleSlidersAndChips(tight = true)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            OverrideSwitchesAndPreview(previewHeightDp = 80, tight = false)
            Spacer(Modifier.height(14.dp))
            StyleSlidersAndChips(tight = false)
        }
    }
}

@Composable
internal fun SubtitleChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (selected) scheme.primaryContainer else scheme.surfaceContainer
    val fg = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    val border = if (selected) BorderStroke(1.dp, scheme.primary.copy(alpha = 0.6f))
    else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f))

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg,
        contentColor = fg,
        border = border,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (enabled) fg else fg.copy(alpha = 0.45f),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}
