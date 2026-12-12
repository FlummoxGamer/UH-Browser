package app.harvester.companion.capture

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.settings.tools.ToolsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.roundToInt

// --- Section: CaptureFloatingPill ---

/**
 * Optional draggable live overlay pill shown while Capture Studio is actively recording.
 * Only consumes pointer events on its own compact surface so normal browsing stays untouched.
 */
@Composable
fun CaptureFloatingPill(
    modifier: Modifier = Modifier,
) {
    val state by CaptureStudioEngine.state.collectAsState()
    if (!state.active || !state.floatingPillEnabled) return

    val context = LocalContext.current
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val maxX = with(density) { (config.screenWidthDp.dp - 170.dp).coerceAtLeast(16.dp).toPx() }
    val maxY = with(density) { (config.screenHeightDp.dp - 180.dp).coerceAtLeast(64.dp).toPx() }
    val initX = with(density) { (config.screenWidthDp.dp - 178.dp).coerceAtLeast(12.dp).toPx() }
    val initY = with(density) { 88.dp.toPx() }

    var offsetX by remember { mutableFloatStateOf(initX) }
    var offsetY by remember { mutableFloatStateOf(initY) }
    var expanded by remember { mutableStateOf(false) }

    val pulseTransition = rememberInfiniteTransition(label = "cap_pill_pulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
        label = "cap_dot_alpha",
    )

    val liveGreen = Color(0xFF4ADE80)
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
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
            shadowElevation = 6.dp,
            modifier = Modifier
                .border(1.dp, liveGreen.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                .clickable { expanded = !expanded },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(liveGreen),
                )
                Text(
                    text = "${state.networkEntries.size} req · ${state.mediaItems.size} media",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )

                AnimatedVisibility(visible = expanded) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Spacer(modifier = Modifier.width(2.dp))
                        PillActionIcon(
                            iconId = UhIconId.UH_IC_CAMERA_24,
                            tint = MaterialTheme.colorScheme.primary,
                            contentDesc = "Snapshot page",
                            onClick = {
                                CaptureStudioEngine.triggerActiveTabSnapshot()
                                Toast.makeText(context, "DOM snapshot triggered", Toast.LENGTH_SHORT).show()
                            },
                        )
                        PillActionIcon(
                            iconId = UhIconId.UH_IC_CAT_CUSTOM_RULES_24,
                            tint = Color(0xFF38BDF8),
                            contentDesc = "Pick CSS selector",
                            onClick = {
                                expanded = false
                                CaptureStudioEngine.startSelectorPicker()
                                Toast.makeText(context, "Tap any page element to pick selector", Toast.LENGTH_SHORT).show()
                            },
                        )
                        PillActionIcon(
                            iconId = UhIconId.UH_IC_DEVTOOLS_24,
                            tint = MaterialTheme.colorScheme.onSurface,
                            contentDesc = "Open Capture Studio",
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

@Composable
private fun PillActionIcon(
    iconId: Int,
    tint: Color,
    contentDesc: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.14f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = uhIconPainter(iconId),
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(15.dp),
        )
    }
}
