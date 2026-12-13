package app.harvester.companion.media

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import app.harvester.companion.HomeActivity
import app.harvester.companion.core.downloads.UhMediaStreamDownloader
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// --- Section: NativePlayerConfirmDialog ---

@Composable
fun SwitchToNativePlayerDialog(
    videoTitle: String,
    hasDirectStream: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                painter = uhIconPainter(UhIconId.UH_IC_OPEN_IN_APP_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
        },
        title = {
            Text(
                text = "Open in UH Player?",
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (videoTitle.isNotBlank()) {
                    Text(
                        text = videoTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (hasDirectStream) {
                        "Switch this video into the native UH Player? Playback position will continue from where you left off."
                    } else {
                        "This site uses a protected browser stream that cannot open directly outside the webpage player."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            if (hasDirectStream) {
                Button(onClick = onConfirm) {
                    Text("Confirm")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (hasDirectStream) "Cancel" else "Close")
            }
        },
    )
}

// --- Section: AdaptiveEdgeMediaChip ---

/**
 * Compact translucent edge handle positioned near the active playing webpage video.
 * Leaves website controls & fullscreen untouched; expands cleanly into quick actions:
 * Fullscreen, Open in UH Player (with confirmation popup), PiP, and UH Downloader.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun UhMediaEdgeChip(
    tabUrl: String,
    tabTitle: String,
    isHtml5Fullscreen: Boolean,
    onExitFullscreen: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? HomeActivity
    val media by UhMediaController.state.collectAsState()

    val validVideo = media.isActive &&
        media.hasVideo &&
        !media.isNativePlayer &&
        (media.updatedAtMs > 0L)

    if (!validVideo) return

    var expanded by remember { mutableStateOf(false) }
    var showNativeConfirm by remember { mutableStateOf(false) }
    var manualOffsetRatioY by remember { mutableFloatStateOf(-1f) }
    var idleDimmed by remember { mutableStateOf(false) }

    LaunchedEffect(media.tabId, media.pageUrl) {
        expanded = false
        manualOffsetRatioY = -1f
    }

    LaunchedEffect(expanded, showNativeConfirm) {
        if (expanded && !showNativeConfirm) {
            idleDimmed = false
            delay(5500L)
            expanded = false
        } else if (!expanded) {
            delay(4000L)
            idleDimmed = true
        }
    }

    val resolvedStream = remember(media.streamUrl, media.detectedStreams, tabUrl) {
        if (media.streamUrl.startsWith("http://", true) || media.streamUrl.startsWith("https://", true)) {
            media.streamUrl to (if (tabUrl.startsWith("http", true)) mapOf("Referer" to tabUrl) else emptyMap())
        } else {
            val best = media.detectedStreams.lastOrNull { it.kind == "hls" || it.kind == "dash" }
                ?: media.detectedStreams.lastOrNull()
            if (best != null) {
                val hdrs = if (best.referer.startsWith("http", true)) mapOf("Referer" to best.referer)
                else if (tabUrl.startsWith("http", true)) mapOf("Referer" to tabUrl)
                else emptyMap()
                best.url to hdrs
            } else {
                "" to emptyMap()
            }
        }
    }

    val displayTitle = media.title.ifBlank { tabTitle }.ifBlank { "Video" }
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        val maxHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(240f)
        val chipHeightPx = with(density) { 48.dp.toPx() }
        val minY = with(density) { 74.dp.toPx() }
        val maxY = (maxHeightPx - with(density) { 128.dp.toPx() } - chipHeightPx).coerceAtLeast(minY)

        val autoRatio = media.videoRect?.let { rect ->
            ((rect.top + rect.bottom) * 0.5f).coerceIn(0.18f, 0.78f)
        } ?: 0.34f
        val effectiveRatio = if (manualOffsetRatioY in 0.05f..0.95f) manualOffsetRatioY else autoRatio
        val offsetY = (effectiveRatio * maxHeightPx - chipHeightPx * 0.5f).coerceIn(minY, maxY)

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, offsetY.roundToInt()) }
                .pointerInput(maxHeightPx) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        val nextPx = (offsetY + dragAmount.y).coerceIn(minY, maxY)
                        manualOffsetRatioY = (nextPx + chipHeightPx * 0.5f) / maxHeightPx
                    }
                },
        ) {
            AnimatedVisibility(
                visible = !expanded,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
                    color = Color(0xCC11151E),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                    modifier = Modifier
                        .alpha(if (idleDimmed && !media.isPlaying) 0.55f else if (idleDimmed) 0.76f else 0.96f)
                        .clickable {
                            idleDimmed = false
                            expanded = true
                            UhMediaController.requestMediaSnapshot()
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(start = 9.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_PLAY_24),
                            contentDescription = "Media tools",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn() + slideInHorizontally { it / 2 },
                exit = fadeOut() + slideOutHorizontally { it / 2 },
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
                    color = Color(0xEB11151E),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                expanded = false
                                if (isHtml5Fullscreen) {
                                    onExitFullscreen()
                                } else {
                                    UhMediaController.toggleFullscreen()
                                }
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(
                                    if (isHtml5Fullscreen) UhIconId.UH_IC_FULLSCREEN_EXIT_24 else UhIconId.UH_IC_FULLSCREEN_24,
                                ),
                                contentDescription = if (isHtml5Fullscreen) "Exit Fullscreen" else "Fullscreen",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = {
                                showNativeConfirm = true
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_OPEN_IN_APP_24),
                                contentDescription = "Open in UH Player",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = {
                                expanded = false
                                activity?.requestWebPipOnly()
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24),
                                contentDescription = "Picture-in-Picture",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = {
                                expanded = false
                                UhMediaStreamDownloader.promptDownloadFromMedia(
                                    context = context,
                                    media = media,
                                    pageUrl = tabUrl,
                                )
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24),
                                contentDescription = "Download Video",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = { expanded = false },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                                contentDescription = "Collapse",
                                tint = Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNativeConfirm) {
        SwitchToNativePlayerDialog(
            videoTitle = displayTitle,
            hasDirectStream = resolvedStream.first.isNotBlank(),
            onDismiss = { showNativeConfirm = false },
            onConfirm = {
                showNativeConfirm = false
                expanded = false
                val (streamUrl, hdrs) = resolvedStream
                if (streamUrl.isNotBlank()) {
                    val handoffPosMs = media.positionMs
                    UhMediaController.exitWebFullscreenAndPause()
                    if (isHtml5Fullscreen) onExitFullscreen()
                    UhVideoPlayerActivity.launch(
                        context = context,
                        streamUrl = streamUrl,
                        title = displayTitle,
                        headers = hdrs,
                        subtitleUrls = media.detectedSubtitles.take(12),
                        startPositionMs = handoffPosMs,
                        syncBackOnClose = true,
                        isPrivate = media.isPrivate,
                    )
                } else {
                    Toast.makeText(context, "Unable to open this protected stream directly", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}
