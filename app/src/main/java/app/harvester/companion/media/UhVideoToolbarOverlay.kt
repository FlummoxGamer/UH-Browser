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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
    val videoVisibleInViewport = vRect != null &&
        vRect.bottom > 0.06f &&
        vRect.top < 0.94f &&
        (vRect.right - vRect.left) > 0.14f &&
        (vRect.bottom - vRect.top) > 0.08f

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
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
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
        val autoY = if (vRect != null) {
            (vRect.bottom * maxHeightPx + smartBelowOffsetPx)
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

        // In-place Audio-Only Player Overlay replaces the video slot directly when visible;
        // falls back to a compact bottom strip when the user scrolls away or switches tabs.
        if (showAudioCard) {
            val inlineSlot = vRect?.takeIf { videoVisibleInViewport && !media.isScrolling }
            if (inlineSlot != null) {
                val slotLeftPx = (inlineSlot.left * maxWidthPx).roundToInt()
                val slotTopPx = (inlineSlot.top * maxHeightPx).roundToInt()
                val slotW = with(density) { ((inlineSlot.right - inlineSlot.left) * maxWidthPx).toDp() }
                val slotH = with(density) { ((inlineSlot.bottom - inlineSlot.top) * maxHeightPx).toDp() }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(slotLeftPx, slotTopPx) }
                        .width(slotW.coerceAtLeast(180.dp))
                        .height(slotH.coerceAtLeast(136.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    UhAudioOnlyPlayerOverlay(
                        media = media,
                        currentHost = currentHost,
                        inPlace = true,
                        onReturnToVideo = { UhMediaController.exitAudioOnly() },
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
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

// --- Section: AudioOnlyPlayerOverlay ---

@Composable
private fun UhAudioOnlyPlayerOverlay(
    media: UhMediaSnapshot,
    currentHost: String,
    inPlace: Boolean,
    onReturnToVideo: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val artwork = media.artworkBitmap?.takeIf { !it.isRecycled }
    val subtitleText = media.artist.ifBlank { currentHost.ifBlank { "Audio mode" } }
    val durationMs = media.durationMs
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    val liveProgress = if (durationMs > 0L) {
        (media.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val sliderValue = if (isScrubbing) scrubValue else liveProgress

    Surface(
        shape = RoundedCornerShape(if (inPlace) 0.dp else 16.dp),
        color = if (inPlace) scheme.surfaceContainerLowest else scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        border = if (inPlace) null else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.6f)),
        shadowElevation = if (inPlace) 0.dp else 6.dp,
        modifier = if (inPlace) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = if (inPlace) 10.dp else 8.dp),
            verticalArrangement = if (inPlace) Arrangement.Center else Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(if (inPlace) 48.dp else 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    if (artwork != null) {
                        Image(
                            bitmap = artwork.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_VIDEO_AUDIO_24),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = media.title.ifBlank { "Audio playing" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$subtitleText • Audio only",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { UhMediaController.toggleMute() },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        painter = uhIconPainter(
                            if (media.isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24,
                        ),
                        contentDescription = if (media.isMuted) "Unmute" else "Mute",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                TextButton(onClick = onReturnToVideo) {
                    Text(
                        text = "Video",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (durationMs > 0L) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = formatAudioTime(
                            if (isScrubbing) (scrubValue * durationMs).toLong() else media.positionMs,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Slider(
                        value = sliderValue,
                        onValueChange = {
                            isScrubbing = true
                            scrubValue = it
                        },
                        onValueChangeFinished = {
                            val targetMs = (scrubValue * durationMs).toLong()
                            isScrubbing = false
                            UhMediaController.seekTo(targetMs)
                        },
                        modifier = Modifier.weight(1f).height(26.dp),
                    )
                    Text(
                        text = formatAudioTime(durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { UhMediaController.seekRelative(-10L) }) {
                    Text("-10s", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.primary,
                    contentColor = scheme.onPrimary,
                ) {
                    IconButton(
                        onClick = { UhMediaController.togglePlayPause() },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            painter = uhIconPainter(
                                if (media.isPlaying) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_PLAY_24,
                            ),
                            contentDescription = if (media.isPlaying) "Pause" else "Play",
                            tint = scheme.onPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { UhMediaController.seekRelative(10L) }) {
                    Text("+10s", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun formatAudioTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%d:%02d", m, s)
}

// --- Section: FloatingToolbarOverflowMenu ---

@Composable
private fun UhWebVideoOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    media: UhMediaSnapshot,
    currentHost: String,
    hasUserDragged: Boolean,
    onResetPosition: () -> Unit,
    onHideForVideo: () -> Unit,
    onHideOnHost: () -> Unit,
    onOpenSubtitleStyle: () -> Unit,
) {
    val context = LocalContext.current
    val normalizedAspect = UhWebVideoPrefs.normalizeAspect(media.aspectMode)

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Playback Speed",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { rate ->
                    val active = abs(media.playbackRate - rate) < 0.05f
                    VideoOptionChip(
                        label = if (rate == 1.0f) "1x" else "${rate}x",
                        selected = active,
                        onClick = {
                            UhMediaController.setPlaybackRate(rate)
                            onDismiss()
                        },
                    )
                }
            }

            Text(
                text = "Aspect Mode",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("fit" to "Fit", "fill" to "Fill").forEach { (key, label) ->
                    VideoOptionChip(
                        label = label,
                        selected = normalizedAspect == key,
                        onClick = {
                            UhMediaController.setAspectMode(key)
                            onDismiss()
                        },
                    )
                }
            }

            Text(
                text = if (media.audioBoostSupported) "Audio Boost" else "Audio Boost (site-restricted)",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(100, 125, 150, 200).forEach { pct ->
                    VideoOptionChip(
                        label = "${pct}%",
                        selected = media.audioBoostPercent == pct,
                        enabled = media.audioBoostSupported || pct == 100,
                        onClick = {
                            UhMediaController.setWebAudioBoost(pct)
                            onDismiss()
                        },
                    )
                }
            }
        }

        if (!media.isPrivate) {
            DropdownMenuItem(
                text = { Text("Save speed & aspect for all sites", fontSize = 13.sp) },
                onClick = {
                    UhMediaController.setPlaybackRate(media.playbackRate, applyGlobally = true)
                    UhMediaController.setAspectMode(normalizedAspect, applyGlobally = true)
                    Toast.makeText(context, "Saved as default for all sites", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        DropdownMenuItem(
            text = { Text(if (media.isMuted) "Unmute video" else "Mute video") },
            leadingIcon = {
                Icon(
                    painter = uhIconPainter(
                        if (media.isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24,
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            onClick = {
                onDismiss()
                UhMediaController.toggleMute()
            },
        )
        DropdownMenuItem(
            text = {
                Text(if (media.audioOnly) "Exit background audio mode" else "Background audio only")
            },
            leadingIcon = {
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_AUDIO_24),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            onClick = {
                onDismiss()
                UhMediaController.toggleAudioOnly()
            },
        )
        if (hasUserDragged) {
            DropdownMenuItem(
                text = { Text("Reset toolbar position") },
                onClick = {
                    onDismiss()
                    onResetPosition()
                },
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        DropdownMenuItem(
            text = { Text("Hide for this video") },
            onClick = {
                onDismiss()
                onHideForVideo()
            },
        )
        if (currentHost.isNotBlank()) {
            DropdownMenuItem(
                text = { Text("Hide on $currentHost") },
                onClick = {
                    onDismiss()
                    onHideOnHost()
                },
            )
        }
        DropdownMenuItem(
            text = { Text("Web Subtitle Style") },
            leadingIcon = {
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_SUBTITLE_24),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            onClick = {
                onDismiss()
                onOpenSubtitleStyle()
            },
        )
        DropdownMenuItem(
            text = { Text("Video Options") },
            onClick = {
                onDismiss()
                context.startActivity(Intent(context, VideoOptionsActivity::class.java))
            },
        )
    }
}

@Composable
internal fun VideoOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val chipBg = when {
        selected -> MaterialTheme.colorScheme.onSurface
        enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
    }
    val chipFg = when {
        selected -> MaterialTheme.colorScheme.surface
        enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(chipBg)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = chipFg,
        )
    }
}
