package app.harvester.companion.media

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.HomeIntentRouter
import app.harvester.companion.settings.video.VideoOptionsActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlin.math.abs

// --- Section: AudioOnlyPlayerOverlay ---

@Composable
internal fun UhAudioOnlyPlayerOverlay(
    media: UhMediaSnapshot,
    currentHost: String,
    inPlace: Boolean,
    onReturnToVideo: () -> Unit,
) {
    val scrimColor = Color(0xFF0A0B0E)
    val contentColor = Color.White
    val subtleColor = Color.White.copy(alpha = 0.72f)
    val titleText = media.title.ifBlank { currentHost.ifBlank { "Audio only" } }

    if (inPlace) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimColor),
            contentAlignment = Alignment.Center,
        ) {
            val compactRow = maxHeight < 116.dp || maxWidth < 210.dp
            val compactColumn = !compactRow && maxHeight < 168.dp
            if (compactRow) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.White.copy(alpha = 0.16f),
                        contentColor = contentColor,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                    ) {
                        IconButton(
                            onClick = { UhMediaController.togglePlayPause() },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                painter = uhIconPainter(
                                    if (media.isPlaying) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_PLAY_24,
                                ),
                                contentDescription = if (media.isPlaying) "Pause" else "Play",
                                tint = contentColor,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.White.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onReturnToVideo),
                    ) {
                        Text(
                            text = "Video",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = contentColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = if (compactColumn) 8.dp else 12.dp,
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compactColumn) 8.dp else 11.dp),
                ) {
                    if (!compactColumn) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_VIDEO_AUDIO_24),
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.16f),
                            contentColor = contentColor,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        ) {
                            IconButton(
                                onClick = { UhMediaController.togglePlayPause() },
                                modifier = Modifier.size(if (compactColumn) 38.dp else 44.dp),
                            ) {
                                Icon(
                                    painter = uhIconPainter(
                                        if (media.isPlaying) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_PLAY_24,
                                    ),
                                    contentDescription = if (media.isPlaying) "Pause" else "Play",
                                    tint = contentColor,
                                    modifier = Modifier.size(if (compactColumn) 19.dp else 22.dp),
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.14f),
                            contentColor = contentColor,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onReturnToVideo),
                        ) {
                            Text(
                                text = "Video",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = contentColor,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = scrimColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            shadowElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    painter = uhIconPainter(UhIconId.UH_IC_VIDEO_AUDIO_24),
                    contentDescription = null,
                    tint = subtleColor,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { UhMediaController.togglePlayPause() },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        painter = uhIconPainter(
                            if (media.isPlaying) UhIconId.UH_IC_PAUSE_24 else UhIconId.UH_IC_PLAY_24,
                        ),
                        contentDescription = if (media.isPlaying) "Pause" else "Play",
                        tint = contentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onReturnToVideo),
                ) {
                    Text(
                        text = "Video",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

// --- Section: FloatingToolbarOverflowMenu ---

@Composable
internal fun UhWebVideoOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    media: UhMediaSnapshot,
    tabUrl: String,
    currentHost: String,
    hasUserDragged: Boolean,
    onResetPosition: () -> Unit,
    onHideForVideo: () -> Unit,
    onHideOnHost: () -> Unit,
    onOpenSubtitleStyle: () -> Unit,
) {
    val context = LocalContext.current
    val normalizedAspect = UhWebVideoPrefs.normalizeAspect(media.aspectMode)
    val shareTargetUrl = tabUrl.ifBlank { media.pageUrl }.trim()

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

        if (shareTargetUrl.isNotBlank()) {
            DropdownMenuItem(
                text = { Text("Share") },
                modifier = Modifier.testTag("video_overflow_share_item"),
                leadingIcon = {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_SHARE_24),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    onDismiss()
                    val shareText = if (media.title.isNotBlank() && !media.isPrivate) {
                        "${media.title}\n$shareTargetUrl"
                    } else {
                        shareTargetUrl
                    }
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        if (media.title.isNotBlank() && !media.isPrivate) {
                            putExtra(Intent.EXTRA_SUBJECT, media.title)
                        }
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    HomeIntentRouter.suppressAutoPipForContext(context, 8_000L)
                    if (media.isInPipMode) {
                        UhMediaController.pause()
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(sendIntent, "Share video"))
                    }
                },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Hide",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 2.dp),
            )
            VideoOptionChip(
                label = "This video",
                selected = false,
                onClick = {
                    onDismiss()
                    onHideForVideo()
                },
            )
            if (currentHost.isNotBlank()) {
                VideoOptionChip(
                    label = "This site",
                    selected = false,
                    onClick = {
                        onDismiss()
                        onHideOnHost()
                    },
                )
            }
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
                HomeIntentRouter.suppressAutoPipForContext(context)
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
            maxLines = 1,
            softWrap = false,
        )
    }
}
