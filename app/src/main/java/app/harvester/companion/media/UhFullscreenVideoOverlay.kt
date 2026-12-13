package app.harvester.companion.media

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import app.harvester.companion.HomeActivity
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.capture.CaptureStudioEngine
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Frosted-glass fullscreen video overlay layered on top of GeckoView during HTML5 fullscreen.
 * Supports left-edge brightness drag, right-edge volume drag, double-tap +/-10s seek,
 * playback speed, aspect fill/stretch, screen lock, manual portrait/landscape toggle,
 * subtitle & audio track switching, quick PiP, link share, and 1-tap Media3 player handoff.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun UhFullscreenVideoOverlay(
    tabUrl: String,
    tabTitle: String,
    onExitFullscreen: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? HomeActivity
    val media by UhMediaController.state.collectAsState()
    val captureState by CaptureStudioEngine.state.collectAsState()

    val gesturesEnabled = remember { SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURES, true) }
    val defaultAspect = remember { SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, "fit") }
    val seekStepSec = remember { SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_SEEK_STEP_SEC, 10).coerceIn(5, 30) }

    var hudVisible by remember { mutableStateOf(true) }
    var screenLocked by remember { mutableStateOf(false) }
    var showSpeedModal by remember { mutableStateOf(false) }
    var showTrackModal by remember { mutableStateOf(false) }
    var hudBadge by remember { mutableStateOf<String?>(null) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
    var displayPosMs by remember { mutableLongStateOf(media.positionMs) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        UhMediaController.requestMediaSnapshot()
        if (defaultAspect != "fit") {
            UhMediaController.setAspectMode(defaultAspect)
        }
    }

    LaunchedEffect(media.positionMs, media.isPlaying, isScrubbing) {
        if (!isScrubbing) {
            displayPosMs = media.positionMs
        }
        while (media.isPlaying && !isScrubbing) {
            delay(1000L)
            displayPosMs = (displayPosMs + (1000f * media.playbackRate.coerceAtLeast(0.25f)).toLong())
                .let { if (media.durationMs > 0L) it.coerceAtMost(media.durationMs) else it }
        }
    }

    LaunchedEffect(hudVisible, media.isPlaying, screenLocked, showSpeedModal, showTrackModal, isScrubbing) {
        if (hudVisible && media.isPlaying && !screenLocked && !showSpeedModal && !showTrackModal && !isScrubbing) {
            delay(3500L)
            hudVisible = false
        }
    }

    LaunchedEffect(hudBadge) {
        if (hudBadge != null) {
            delay(1100L)
            hudBadge = null
        }
    }

    val resolvedStream = remember(media.streamUrl, captureState.networkEntries.size) {
        if (media.streamUrl.startsWith("http://") || media.streamUrl.startsWith("https://")) {
            media.streamUrl to emptyMap<String, String>()
        } else {
            val captured = captureState.networkEntries.lastOrNull { entry ->
                val u = entry.url.lowercase()
                u.contains(".m3u8") || u.contains(".mpd") || u.contains(".mp4") || u.contains(".webm")
            }
            if (captured != null) {
                val hdrs = buildMap<String, String> {
                    captured.reqHeaders.forEach { (k, v) ->
                        if (k.equals("Referer", true) || k.equals("Origin", true) ||
                            k.equals("User-Agent", true) || k.equals("Cookie", true)
                        ) put(k, v)
                    }
                    if (keys.none { it.equals("Referer", true) } && tabUrl.startsWith("http")) {
                        put("Referer", tabUrl)
                    }
                }
                captured.url to hdrs
            } else {
                "" to emptyMap()
            }
        }
    }

    val capturedSubs = remember(captureState.subtitleTracks.size, captureState.networkEntries.size) {
        buildList {
            captureState.subtitleTracks.forEach { t ->
                if (t.url.startsWith("http://") || t.url.startsWith("https://")) add(t.url)
            }
            captureState.networkEntries.forEach { e ->
                val u = e.url.lowercase()
                if (u.contains(".vtt") || u.contains(".srt") || u.contains(".ttml") || u.contains(".ass")) {
                    add(e.url)
                }
            }
        }.distinct().take(12)
    }

    val displayTitle = media.title.ifBlank { tabTitle }.ifBlank { "Video" }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(screenLocked, gesturesEnabled) {
                detectTapGestures(
                    onTap = { hudVisible = !hudVisible },
                    onDoubleTap = { offset ->
                        if (screenLocked || !gesturesEnabled) return@detectTapGestures
                        val w = boxSize.width.coerceAtLeast(1)
                        when {
                            offset.x < w * 0.33f -> {
                                UhMediaController.seekRelative(-seekStepSec.toLong())
                                hudBadge = "-${seekStepSec}s"
                            }
                            offset.x > w * 0.67f -> {
                                UhMediaController.seekRelative(seekStepSec.toLong())
                                hudBadge = "+${seekStepSec}s"
                            }
                            else -> UhMediaController.togglePlayPause()
                        }
                    },
                )
            }
            .pointerInput(screenLocked, gesturesEnabled) {
                if (screenLocked || !gesturesEnabled) return@pointerInput
                var startX = 0f
                var accum = 0f
                detectVerticalDragGestures(
                    onDragStart = { p -> startX = p.x; accum = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        val h = boxSize.height.coerceAtLeast(1).toFloat()
                        accum += -dragAmount / h
                        if (abs(accum) >= 0.03f) {
                            val step = accum
                            accum = 0f
                            hudBadge = if (startX < boxSize.width * 0.5f) {
                                val pct = adjustOverlayBrightness(activity, step)
                                "Brightness $pct%"
                            } else {
                                val pct = adjustOverlayVolume(context, step)
                                "Volume $pct%"
                            }
                        }
                    },
                )
            },
    ) {
        if (hudBadge != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xCC0D111A),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Text(
                    text = hudBadge.orEmpty(),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }

        AnimatedVisibility(visible = hudVisible, enter = fadeIn(), exit = fadeOut()) {
            if (screenLocked) {
                Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.CenterStart) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xCC101522),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                    ) {
                        IconButton(onClick = { screenLocked = false }, modifier = Modifier.size(48.dp)) {
                            Icon(uhIconPainter(UhIconId.UH_IC_LOCK), contentDescription = "Unlock", tint = Color.White, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Top Frosted Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .background(Brush.verticalGradient(listOf(Color(0xB8000000), Color.Transparent)))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onExitFullscreen, modifier = Modifier.size(48.dp)) {
                            Icon(uhIconPainter(UhIconId.UH_IC_FULLSCREEN_EXIT_24), contentDescription = "Exit Fullscreen", tint = Color.White)
                        }
                        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                            Text(displayTitle, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (media.videoWidth > 0 && media.videoHeight > 0) {
                                Text("${media.videoWidth}x${media.videoHeight}", color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp)
                            }
                        }
                        IconButton(onClick = { activity?.toggleFullscreenOrientation() }, modifier = Modifier.size(48.dp)) {
                            Icon(uhIconPainter(UhIconId.UH_IC_DEVICE_MOBILE_24), contentDescription = "Rotate", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { activity?.requestVideoPipNow() }, modifier = Modifier.size(48.dp)) {
                            Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_PIP_24), contentDescription = "PiP", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = {
                                val (streamUrl, hdrs) = resolvedStream
                                if (streamUrl.isNotBlank()) {
                                    val handoffPosMs = displayPosMs.coerceAtLeast(media.positionMs)
                                    UhMediaController.exitWebFullscreenAndPause()
                                    onExitFullscreen()
                                    UhVideoPlayerActivity.launch(
                                        context = context,
                                        streamUrl = streamUrl,
                                        title = displayTitle,
                                        headers = hdrs.ifEmpty {
                                            if (tabUrl.startsWith("http")) mapOf("Referer" to tabUrl) else emptyMap()
                                        },
                                        subtitleUrls = capturedSubs,
                                        startPositionMs = handoffPosMs,
                                        syncBackOnClose = true,
                                        isPrivate = media.isPrivate,
                                    )
                                } else {
                                    Toast.makeText(context, "Open Capture Studio to hand off protected streams to UH Player", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(uhIconPainter(UhIconId.UH_IC_OPEN_IN_APP_24), contentDescription = "Open in UH Player", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = {
                                val link = resolvedStream.first.ifBlank { tabUrl }
                                if (link.isNotBlank()) {
                                    runCatching {
                                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, displayTitle)
                                            putExtra(Intent.EXTRA_TEXT, link)
                                        }, "Share Video Link"))
                                    }
                                }
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(uhIconPainter(UhIconId.UH_IC_SHARE_24), contentDescription = "Share", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }

                    // Center Transport Bar
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(26.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(shape = CircleShape, color = Color(0x990D111A), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))) {
                            IconButton(onClick = { UhMediaController.seekRelative(-seekStepSec.toLong()); hudBadge = "-${seekStepSec}s" }, modifier = Modifier.size(52.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_REPLAY10_24), contentDescription = "-${seekStepSec}s", tint = Color.White, modifier = Modifier.size(26.dp))
                            }
                        }
                        Surface(shape = CircleShape, color = Color(0xCC1E6BFF), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f))) {
                            IconButton(onClick = { UhMediaController.togglePlayPause() }, modifier = Modifier.size(64.dp)) {
                                Icon(
                                    uhIconPainter(if (media.isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24),
                                    contentDescription = if (media.isPlaying) "Pause" else "Play",
                                    tint = Color.White,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                        }
                        Surface(shape = CircleShape, color = Color(0x990D111A), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))) {
                            IconButton(onClick = { UhMediaController.seekRelative(seekStepSec.toLong()); hudBadge = "+${seekStepSec}s" }, modifier = Modifier.size(52.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_FORWARD10_24), contentDescription = "+${seekStepSec}s", tint = Color.White, modifier = Modifier.size(26.dp))
                            }
                        }
                    }

                    // Bottom Frosted Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        val dur = media.durationMs.coerceAtLeast(1L)
                        val shownPosMs = if (isScrubbing) scrubPosMs else displayPosMs
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatPlayerTime(shownPosMs), color = Color.White, fontSize = 11.sp)
                            Slider(
                                value = (shownPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                                onValueChange = { frac ->
                                    isScrubbing = true
                                    scrubPosMs = (frac * dur).toLong()
                                },
                                onValueChangeFinished = {
                                    displayPosMs = scrubPosMs
                                    isScrubbing = false
                                    UhMediaController.seekTo(scrubPosMs)
                                },
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color(0xFF4C8DFF),
                                    inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                                ),
                            )
                            Text(formatPlayerTime(media.durationMs), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                GlassActionChip(label = "${media.playbackRate}x", onClick = { showSpeedModal = true })
                                GlassActionChip(
                                    label = media.aspectMode.replaceFirstChar { it.uppercase() },
                                    onClick = {
                                        val next = when (media.aspectMode) {
                                            "fit" -> "fill"
                                            "fill" -> "stretch"
                                            else -> "fit"
                                        }
                                        UhMediaController.setAspectMode(next)
                                        hudBadge = "Aspect: ${next.replaceFirstChar { it.uppercase() }}"
                                    },
                                )
                                GlassActionChip(
                                    label = "Tracks (${media.subtitles.size + media.audioTracks.size})",
                                    onClick = {
                                        UhMediaController.requestMediaSnapshot()
                                        showTrackModal = true
                                    },
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { UhMediaController.toggleMute() }, modifier = Modifier.size(48.dp)) {
                                    Icon(
                                        uhIconPainter(if (media.isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24),
                                        contentDescription = "Mute",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(onClick = { screenLocked = true; hudVisible = true }, modifier = Modifier.size(48.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_LOCK_OPEN), contentDescription = "Lock Screen", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showSpeedModal) {
            PlayerPickerModal(title = "Playback Speed", onDismiss = { showSpeedModal = false }) {
                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f).forEach { speed ->
                    PickerChoiceRow(
                        label = "${speed}x",
                        selected = abs(media.playbackRate - speed) < 0.05f,
                        onClick = {
                            UhMediaController.setPlaybackRate(speed)
                            showSpeedModal = false
                        },
                    )
                }
            }
        }

        if (showTrackModal) {
            PlayerPickerModal(title = "Subtitles & Audio Tracks", onDismiss = { showTrackModal = false }) {
                Text("SUBTITLES", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                PickerChoiceRow(
                    label = "Off",
                    selected = media.subtitles.none { it.active },
                    onClick = { UhMediaController.selectSubtitleTrack(-1); showTrackModal = false },
                )
                media.subtitles.forEach { t ->
                    PickerChoiceRow(
                        label = if (t.language.isNotBlank()) "${t.label} (${t.language})" else t.label,
                        selected = t.active,
                        onClick = { UhMediaController.selectSubtitleTrack(t.index); showTrackModal = false },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("AUDIO TRACKS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                if (media.audioTracks.isEmpty()) {
                    Text("Managed by site player", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                } else {
                    media.audioTracks.forEach { t ->
                        PickerChoiceRow(
                            label = if (t.language.isNotBlank()) "${t.label} (${t.language})" else t.label,
                            selected = t.active,
                            onClick = { UhMediaController.selectAudioTrack(t.index); showTrackModal = false },
                        )
                    }
                }
            }
        }
    }
}

private fun adjustOverlayBrightness(activity: HomeActivity?, delta: Float): Int {
    val win = activity?.window ?: return 50
    val lp = win.attributes
    val cur = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.5f
    val next = (cur + delta).coerceIn(0.02f, 1f)
    lp.screenBrightness = next
    win.attributes = lp
    return (next * 100f).roundToInt()
}

private fun adjustOverlayVolume(context: Context, delta: Float): Int {
    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
    val next = (cur + (delta * max).roundToInt()).coerceIn(0, max)
    am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
    return ((next.toFloat() / max.toFloat()) * 100f).roundToInt()
}
