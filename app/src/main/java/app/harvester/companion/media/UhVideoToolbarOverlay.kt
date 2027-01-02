package app.harvester.companion.media

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.HomeActivity
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.core.downloads.UhMediaDownloadSheet
import app.harvester.companion.settings.video.VideoOptionsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import java.net.URI
import kotlin.math.abs
import kotlin.math.roundToInt

// --- Section: FloatingWebVideoToolbar ---

/**
 * Always-translucent, theme-adaptive neutral monochrome floating Video Toolbar.
 * - Appears when a webpage video is playing OR recently tapped/interacted with.
 * - Hides automatically while the page is scrolling and reappears smoothly when scroll settles.
 * - Follows the active video smoothly with spring animation AND supports free hold-and-drag
 *   repositioning anywhere within safe viewport bounds.
 * - 3-dot overflow exposes Playback Speed, Aspect Mode (Fit/Fill), Audio Boost (up to 200%),
 *   Global Default memory, Mute/Unmute, Background Audio Only, Reset Position, Hide, and Video Options.
 */
@Composable
fun UhWebVideoToolbar(
    tabUrl: String,
    isBarBottom: Boolean,
    isHtml5Fullscreen: Boolean,
    surfaceTranslationYPx: Float = 0f,
    selectedTabId: String = "",
) {
    val context = LocalContext.current
    val activity = context as? HomeActivity
    val media by UhMediaController.state.collectAsState()

    val currentHost = remember(tabUrl, media.pageUrl) {
        val raw = tabUrl.ifBlank { media.pageUrl }
        runCatching { URI(raw).host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.") }.getOrDefault("")
    }

    var hiddenForSessionKey by remember { mutableStateOf("") }
    var hiddenHostsVersion by remember { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var showDownloadSheet by remember { mutableStateOf(false) }

    val sessionKey = "${media.tabId}|${media.pageUrl}"
    var hasUserDragged by remember(sessionKey) { mutableStateOf(false) }
    var dragPosX by remember(sessionKey) { mutableFloatStateOf(0f) }
    var dragPosY by remember(sessionKey) { mutableFloatStateOf(0f) }

    val isHostHidden = remember(currentHost, hiddenHostsVersion) {
        currentHost.isNotBlank() &&
            currentHost in SettingsPrefs.getStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS)
    }

    val vRect = media.videoRect
    val matchesTab = selectedTabId.isBlank() || media.tabId.isBlank() || media.tabId == selectedTabId
    val videoVisibleInViewport = if (vRect != null) {
        vRect.bottom > 0.06f &&
            vRect.top < 0.94f &&
            (vRect.right - vRect.left) > 0.14f &&
            (vRect.bottom - vRect.top) > 0.08f
    } else {
        media.videoInViewport && (media.videoReady || media.isPlaying || media.hasUserStartedPlayback)
    }

    var interactionWindowActive by remember(sessionKey) { mutableStateOf(false) }
    LaunchedEffect(media.interactedAtMs, media.isPlaying, media.isActive, media.hasVideo, menuExpanded) {
        if (!media.isActive || !media.hasVideo || media.interactedAtMs <= 0L) {
            interactionWindowActive = false
            return@LaunchedEffect
        }
        val remaining = 8_000L - (System.currentTimeMillis() - media.interactedAtMs)
        if (remaining > 0L) {
            interactionWindowActive = true
            if (!media.isPlaying && !menuExpanded) {
                delay(remaining)
                interactionWindowActive = false
            }
        } else {
            interactionWindowActive = menuExpanded
        }
    }

    val showAudioCard = !isHtml5Fullscreen &&
        media.isActive &&
        media.audioOnly &&
        !media.isNativePlayer &&
        !media.isInPipMode

    val shouldShow = !isHtml5Fullscreen &&
        !showAudioCard &&
        matchesTab &&
        media.isActive &&
        media.hasVideo &&
        !media.isNativePlayer &&
        media.updatedAtMs > 0L &&
        (media.isPlaying || interactionWindowActive || menuExpanded) &&
        !media.isScrolling &&
        videoVisibleInViewport &&
        !isHostHidden &&
        hiddenForSessionKey != sessionKey

    LaunchedEffect(shouldShow) {
        if (!shouldShow) menuExpanded = false
    }

    val scheme = MaterialTheme.colorScheme
    val pillBg = scheme.surfaceContainerHigh.copy(alpha = 0.90f)
    val pillFg = scheme.onSurface
    val pillBorder = scheme.outlineVariant.copy(alpha = 0.65f)

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(240f)
        val maxHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(240f)
        val pillWidthPx = with(density) { 176.dp.toPx() }
        val pillHeightPx = with(density) { 42.dp.toPx() }
        val edgePadPx = with(density) { 12.dp.toPx() }
        val topMinY = with(density) { if (isBarBottom) 12.dp.toPx() else 68.dp.toPx() }
        val bottomMaxY = (maxHeightPx - with(density) { if (isBarBottom) 76.dp.toPx() else 18.dp.toPx() } - pillHeightPx)
            .coerceAtLeast(topMinY)
        val maxClampX = (maxWidthPx - pillWidthPx - edgePadPx).coerceAtLeast(edgePadPx)

        val autoX = if (vRect != null) {
            (vRect.right * maxWidthPx - pillWidthPx - with(density) { 4.dp.toPx() })
                .coerceIn(edgePadPx, maxClampX)
        } else {
            maxClampX
        }
        val isWatchActionHost = currentHost.endsWith("youtube.com") || currentHost.endsWith("youtu.be")
        val videoIsTopInline = vRect != null && vRect.bottom in 0.18f..0.62f && (vRect.bottom - vRect.top) < 0.56f
        val smartBelowOffsetPx = with(density) {
            when {
                isWatchActionHost && videoIsTopInline -> 112.dp.toPx()
                videoIsTopInline -> 12.dp.toPx()
                else -> 8.dp.toPx()
            }
        }
        val topOffsetPx = surfaceTranslationYPx.coerceIn(0f, maxHeightPx * 0.5f)
        val viewportHeightPx = (maxHeightPx - topOffsetPx).coerceAtLeast(120f)
        val autoY = if (vRect != null) {
            (topOffsetPx + vRect.bottom * viewportHeightPx + smartBelowOffsetPx)
                .coerceIn(topMinY, bottomMaxY)
        } else {
            bottomMaxY
        }

        val targetOffset = if (hasUserDragged) {
            IntOffset(
                dragPosX.coerceIn(edgePadPx, maxClampX).roundToInt(),
                dragPosY.coerceIn(topMinY, bottomMaxY).roundToInt(),
            )
        } else {
            IntOffset(autoX.roundToInt(), autoY.roundToInt())
        }

        val animatedOffset by animateIntOffsetAsState(
            targetValue = targetOffset,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "video_toolbar_offset",
        )

        val renderOffset = if (hasUserDragged) targetOffset else animatedOffset

        val latestAutoX by rememberUpdatedState(autoX)
        val latestAutoY by rememberUpdatedState(autoY)

        Box(
            modifier = Modifier.offset { renderOffset },
        ) {
            AnimatedVisibility(
                visible = shouldShow,
                enter = fadeIn() + scaleIn(initialScale = 0.92f),
                exit = fadeOut() + scaleOut(targetScale = 0.92f),
            ) {
                Surface(
                    shape = RoundedCornerShape(21.dp),
                    color = pillBg,
                    contentColor = pillFg,
                    border = BorderStroke(1.dp, pillBorder),
                    shadowElevation = 6.dp,
                    modifier = Modifier.pointerInput(sessionKey, maxClampX, topMinY, bottomMaxY) {
                        detectDragGestures(
                            onDragStart = {
                                if (!hasUserDragged) {
                                    dragPosX = latestAutoX
                                    dragPosY = latestAutoY
                                    hasUserDragged = true
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragPosX = (dragPosX + dragAmount.x).coerceIn(edgePadPx, maxClampX)
                                dragPosY = (dragPosY + dragAmount.y).coerceIn(topMinY, bottomMaxY)
                            },
                        )
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = { showDownloadSheet = true },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                                contentDescription = "Download video",
                                tint = pillFg,
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        IconButton(
                            onClick = { activity?.requestWebPipOnly() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24),
                                contentDescription = "Picture-in-Picture",
                                tint = pillFg,
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        IconButton(
                            onClick = { UhMediaController.toggleFullscreen() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FULLSCREEN_24),
                                contentDescription = "Fullscreen",
                                tint = pillFg,
                                modifier = Modifier.size(19.dp),
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(UhIconId.UH_IC_MORE_24),
                                    contentDescription = "More video controls",
                                    tint = pillFg,
                                    modifier = Modifier.size(19.dp),
                                )
                            }

                            UhWebVideoOverflowMenu(
                                expanded = menuExpanded,
                                onDismiss = { menuExpanded = false },
                                media = media,
                                tabUrl = tabUrl,
                                currentHost = currentHost,
                                hasUserDragged = hasUserDragged,
                                onResetPosition = { hasUserDragged = false },
                                onHideForVideo = { hiddenForSessionKey = sessionKey },
                                onHideOnHost = {
                                    val updated = SettingsPrefs
                                        .getStringSet(context, SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS)
                                        .toMutableSet()
                                    updated.add(currentHost)
                                    SettingsPrefs.setStringSet(
                                        context,
                                        SettingsPrefs.K_VIDEO_TOOLBAR_HIDDEN_HOSTS,
                                        updated,
                                    )
                                    hiddenHostsVersion++
                                },
                                onOpenSubtitleStyle = { showSubtitleSheet = true },
                            )
                        }
                    }
                }
            }
        }

        // In-place Audio-Only Player Overlay matches the exact video bounds directly when visible;
        // falls back to a compact bottom strip only when the video actually scrolls out of view.
        if (showAudioCard) {
            val inlineSlot = vRect?.takeIf {
                it.bottom > 0.04f &&
                    it.top < 0.96f &&
                    (it.right - it.left) > 0.10f &&
                    (it.bottom - it.top) > 0.06f
            }
            if (inlineSlot != null) {
                val clampedL = inlineSlot.left.coerceIn(0f, 1f)
                val clampedT = inlineSlot.top.coerceIn(0f, 1f)
                val clampedR = inlineSlot.right.coerceIn(clampedL, 1f)
                val clampedB = inlineSlot.bottom.coerceIn(clampedT, 1f)
                val slotLeftPx = (clampedL * maxWidthPx).roundToInt()
                val rawTopPx = (topOffsetPx + clampedT * viewportHeightPx).roundToInt()
                val rawBottomPx = (topOffsetPx + clampedB * viewportHeightPx).roundToInt()
                val slotTopPx = rawTopPx.coerceIn(0, maxHeightPx.roundToInt())
                val clampedBottomPx = rawBottomPx.coerceIn(slotTopPx, maxHeightPx.roundToInt())
                val slotHeightPx = (clampedBottomPx - slotTopPx).coerceAtLeast(0)
                val slotW = with(density) { ((clampedR - clampedL) * maxWidthPx).toDp() }
                val slotH = with(density) { slotHeightPx.toDp() }
                if (slotHeightPx > 16) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(slotLeftPx, slotTopPx) }
                            .width(slotW)
                            .height(slotH)
                            .clipToBounds(),
                        contentAlignment = Alignment.Center,
                    ) {
                        UhAudioOnlyPlayerOverlay(
                            media = media,
                            currentHost = currentHost,
                            inPlace = true,
                            onReturnToVideo = { UhMediaController.exitAudioOnly() },
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp)
                        .padding(bottom = if (isBarBottom) 76.dp else 14.dp),
                ) {
                    UhAudioOnlyPlayerOverlay(
                        media = media,
                        currentHost = currentHost,
                        inPlace = false,
                        onReturnToVideo = { UhMediaController.exitAudioOnly() },
                    )
                }
            }
        }

        if (showSubtitleSheet) {
            UhWebSubtitleStyleSheet(
                pageUrl = tabUrl.ifBlank { media.pageUrl },
                isPrivate = media.isPrivate,
                onDismiss = { showSubtitleSheet = false },
            )
        }

        if (showDownloadSheet) {
            UhMediaDownloadSheet(
                media = media,
                pageUrl = tabUrl.ifBlank { media.pageUrl },
                onDismiss = { showDownloadSheet = false },
            )
        }
    }
}
