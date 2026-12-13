package app.harvester.companion.media

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.roundToInt

private data class NativeTrackChoice(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

@androidx.annotation.OptIn(UnstableApi::class)
class UhVideoPlayerActivity : AppCompatActivity() {

    private var exoPlayer: ExoPlayer? = null
    private var manualOrientationLocked = false
    private var inPipModeState = mutableStateOf(false)
    private var videoWidthState = mutableIntStateOf(16)
    private var videoHeightState = mutableIntStateOf(9)
    private var isPlayingState = mutableStateOf(true)
    private var isBufferingState = mutableStateOf(true)
    private var errorMessageState = mutableStateOf<String?>(null)
    private var durationMsState = mutableLongStateOf(0L)
    private var positionMsState = mutableLongStateOf(0L)
    private var playbackSpeedState = mutableFloatStateOf(1f)
    private var isMutedState = mutableStateOf(false)
    private var aspectModeState = mutableStateOf("fit")
    private var audioChoicesState = mutableStateOf<List<NativeTrackChoice>>(emptyList())
    private var subtitleChoicesState = mutableStateOf<List<NativeTrackChoice>>(emptyList())
    private var currentStreamUrl = ""
    private var currentTitle = "UH Player"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        applyImmersiveFullscreen()
        if (SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_KEEP_AWAKE, true)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        aspectModeState.value = SettingsPrefs.getString(this, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, "fit")

        currentStreamUrl = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
        currentTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().trim().ifBlank { "UH Player" }
        val headersJson = intent.getStringExtra(EXTRA_HEADERS_JSON).orEmpty()
        val subtitleUrls = intent.getStringArrayListExtra(EXTRA_SUBTITLE_URLS).orEmpty()

        if (currentStreamUrl.isBlank()) {
            Toast.makeText(this, "No playable stream URL", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val player = buildPlayer(currentStreamUrl, headersJson, subtitleUrls)
        exoPlayer = player

        setContent {
            UHTheme {
                NativePlayerScreen(
                    player = player,
                    title = currentTitle,
                    streamUrl = currentStreamUrl,
                    inPip = inPipModeState.value,
                    isPlaying = isPlayingState.value,
                    isBuffering = isBufferingState.value,
                    errorMessage = errorMessageState.value,
                    durationMs = durationMsState.longValue,
                    positionMs = positionMsState.longValue,
                    videoWidth = videoWidthState.intValue,
                    videoHeight = videoHeightState.intValue,
                    playbackSpeed = playbackSpeedState.floatValue,
                    isMuted = isMutedState.value,
                    aspectMode = aspectModeState.value,
                    audioTracks = audioChoicesState.value,
                    subtitleTracks = subtitleChoicesState.value,
                    gesturesEnabled = SettingsPrefs.getBool(this, SettingsPrefs.K_VIDEO_GESTURES, true),
                    onBack = { finish() },
                    onTogglePlay = {
                        if (player.isPlaying) player.pause() else player.play()
                    },
                    onSeekTo = { ms ->
                        player.seekTo(ms.coerceAtLeast(0L))
                        positionMsState.longValue = ms.coerceAtLeast(0L)
                    },
                    onSeekRelative = { deltaMs ->
                        val next = (player.currentPosition + deltaMs).coerceAtLeast(0L)
                        player.seekTo(next)
                        positionMsState.longValue = next
                    },
                    onSetSpeed = { speed ->
                        val safe = speed.coerceIn(0.5f, 3.0f)
                        player.playbackParameters = PlaybackParameters(safe)
                        playbackSpeedState.floatValue = safe
                    },
                    onCycleAspect = {
                        aspectModeState.value = when (aspectModeState.value) {
                            "fit" -> "fill"
                            "fill" -> "stretch"
                            else -> "fit"
                        }
                    },
                    onToggleMute = {
                        val mute = !isMutedState.value
                        player.volume = if (mute) 0f else 1f
                        isMutedState.value = mute
                    },
                    onToggleRotate = { toggleOrientation() },
                    onEnterPip = { enterNativePip() },
                    onShare = { shareStreamUrl() },
                    onSelectTrack = { isSubtitle, choice ->
                        applyTrackSelection(player, isSubtitle, choice)
                    },
                    onAdjustBrightness = { delta -> adjustWindowBrightness(delta) },
                    onAdjustVolume = { delta -> adjustSystemVolume(delta) },
                )
            }
        }
    }

    private fun buildPlayer(url: String, headersJson: String, subtitleUrls: List<String>): ExoPlayer {
        val headers = LinkedHashMap<String, String>()
        if (headersJson.isNotBlank()) {
            runCatching {
                val obj = JSONObject(headersJson)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "").trim()
                    if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                }
            }
        }
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
            ?: UhHttpClient.DEFAULT_USER_AGENT
        val dsFactory = OkHttpDataSource.Factory(UhHttpClient.client)
            .setUserAgent(ua)
            .setDefaultRequestProperties(headers)
        val mediaSourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(dsFactory)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(url))
        val lower = url.lowercase()
        when {
            lower.contains(".m3u8") -> itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            lower.contains(".mpd") -> itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        if (subtitleUrls.isNotEmpty()) {
            val subConfigs = subtitleUrls.distinct().take(12).mapIndexed { idx, subUrl ->
                val subLower = subUrl.lowercase()
                val mime = when {
                    subLower.contains(".srt") -> MimeTypes.APPLICATION_SUBRIP
                    subLower.contains(".ttml") || subLower.contains(".xml") -> MimeTypes.APPLICATION_TTML
                    subLower.contains(".ass") || subLower.contains(".ssa") -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.TEXT_VTT
                }
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                    .setMimeType(mime)
                    .setLabel("Subtitle ${idx + 1}")
                    .setSelectionFlags(if (idx == 0) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
            itemBuilder.setSubtitleConfigurations(subConfigs)
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayingState.value = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBufferingState.value = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    errorMessageState.value = null
                    durationMsState.longValue = player.duration.coerceAtLeast(0L)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidthState.intValue = videoSize.width
                    videoHeightState.intValue = videoSize.height
                    if (!manualOrientationLocked &&
                        SettingsPrefs.getBool(this@UhVideoPlayerActivity, SettingsPrefs.K_VIDEO_AUTO_ROTATE, true)
                    ) {
                        requestedOrientation = if (videoSize.width > videoSize.height) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        }
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTrackLists(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                isBufferingState.value = false
                errorMessageState.value = error.localizedMessage ?: "Unable to play this stream"
            }
        })

        player.setMediaItem(itemBuilder.build())
        player.playWhenReady = true
        player.prepare()
        return player
    }

    private fun refreshTrackLists(tracks: Tracks) {
        val audio = ArrayList<NativeTrackChoice>()
        val subs = ArrayList<NativeTrackChoice>()
        tracks.groups.forEachIndexed { gIdx, group ->
            if (group.type != C.TRACK_TYPE_AUDIO && group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val lang = fmt.language?.uppercase().orEmpty()
                val label = fmt.label?.takeIf { it.isNotBlank() }
                    ?: if (lang.isNotBlank()) lang else "Track ${tIdx + 1}"
                val item = NativeTrackChoice(gIdx, tIdx, label, group.isTrackSelected(tIdx))
                if (group.type == C.TRACK_TYPE_AUDIO) audio.add(item) else subs.add(item)
            }
        }
        audioChoicesState.value = audio
        subtitleChoicesState.value = subs
    }

    private fun applyTrackSelection(player: ExoPlayer, isSubtitle: Boolean, choice: NativeTrackChoice?) {
        val trackType = if (isSubtitle) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
        val builder = player.trackSelectionParameters.buildUpon()
        if (choice == null) {
            builder.setTrackTypeDisabled(trackType, true)
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return
            builder.setTrackTypeDisabled(trackType, false)
            builder.clearOverridesOfType(trackType)
            builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun toggleOrientation() {
        manualOrientationLocked = true
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (isLand) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun enterNativePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val w = videoWidthState.intValue.coerceAtLeast(16)
        val h = videoHeightState.intValue.coerceAtLeast(9)
        val clamped = (w.toFloat() / h.toFloat()).coerceIn(0.45f, 2.35f)
        val ratio = Rational((clamped * 1000f).roundToInt(), 1000)
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build())
        }
    }

    private fun shareStreamUrl() {
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, currentTitle)
                putExtra(Intent.EXTRA_TEXT, currentStreamUrl)
            }, "Share Stream Link"))
        }
    }

    private fun adjustWindowBrightness(delta: Float): Int {
        val lp = window.attributes
        val current = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.5f
        val next = (current + delta).coerceIn(0.02f, 1f)
        lp.screenBrightness = next
        window.attributes = lp
        return (next * 100f).roundToInt()
    }

    private fun adjustSystemVolume(delta: Float): Int {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val next = (cur + (delta * max).roundToInt()).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
        return ((next.toFloat() / max.toFloat()) * 100f).roundToInt()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipModeState.value = isInPictureInPictureMode
        if (!isInPictureInPictureMode) applyImmersiveFullscreen()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (exoPlayer?.isPlaying == true && SettingsPrefs.getBool(this, SettingsPrefs.K_PIP_ENABLED, true)) {
            enterNativePip()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !inPipModeState.value) applyImmersiveFullscreen()
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode && !SettingsPrefs.getBool(this, SettingsPrefs.K_BACKGROUND_PLAY, true)) {
            exoPlayer?.pause()
        }
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_HEADERS_JSON = "extra_headers_json"
        private const val EXTRA_SUBTITLE_URLS = "extra_subtitle_urls"

        fun launch(
            context: Context,
            streamUrl: String,
            title: String = "UH Player",
            headers: Map<String, String> = emptyMap(),
            subtitleUrls: List<String> = emptyList(),
        ) {
            if (streamUrl.isBlank()) return
            val headersJson = if (headers.isEmpty()) "" else JSONObject().apply {
                headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
            }.toString()
            val intent = Intent(context, UhVideoPlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, streamUrl)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_HEADERS_JSON, headersJson)
                putStringArrayListExtra(EXTRA_SUBTITLE_URLS, ArrayList(subtitleUrls.take(12)))
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

@UnstableApi
@Composable
private fun NativePlayerScreen(
    player: ExoPlayer,
    title: String,
    streamUrl: String,
    inPip: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    errorMessage: String?,
    durationMs: Long,
    positionMs: Long,
    videoWidth: Int,
    videoHeight: Int,
    playbackSpeed: Float,
    isMuted: Boolean,
    aspectMode: String,
    audioTracks: List<NativeTrackChoice>,
    subtitleTracks: List<NativeTrackChoice>,
    gesturesEnabled: Boolean,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekRelative: (Long) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onCycleAspect: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleRotate: () -> Unit,
    onEnterPip: () -> Unit,
    onShare: () -> Unit,
    onSelectTrack: (Boolean, NativeTrackChoice?) -> Unit,
    onAdjustBrightness: (Float) -> Int,
    onAdjustVolume: (Float) -> Int,
) {
    var hudVisible by remember { mutableStateOf(true) }
    var screenLocked by remember { mutableStateOf(false) }
    var showSpeedPicker by remember { mutableStateOf(false) }
    var showTrackPicker by remember { mutableStateOf(false) }
    var livePosMs by remember { mutableLongStateOf(positionMs) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var hudBadge by remember { mutableStateOf<String?>(null) }
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }

    LaunchedEffect(player, isPlaying, isScrubbing) {
        while (!isScrubbing) {
            livePosMs = player.currentPosition.coerceAtLeast(0L)
            delay(500L)
        }
    }

    LaunchedEffect(hudVisible, isPlaying, screenLocked, showSpeedPicker, showTrackPicker, isScrubbing) {
        if (hudVisible && isPlaying && !screenLocked && !showSpeedPicker && !showTrackPicker && !isScrubbing) {
            delay(3600L)
            hudVisible = false
        }
    }

    LaunchedEffect(hudBadge) {
        if (hudBadge != null) {
            delay(1100L)
            hudBadge = null
        }
    }

    val ratio = (videoWidth.toFloat() / videoHeight.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 3.0f)
    val surfaceModifier = when (aspectMode) {
        "stretch" -> Modifier.fillMaxSize()
        "fill" -> Modifier.fillMaxSize()
        else -> Modifier.fillMaxWidth().aspectRatio(ratio)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
            .pointerInput(screenLocked, gesturesEnabled) {
                detectTapGestures(
                    onTap = { hudVisible = !hudVisible },
                    onDoubleTap = { offset ->
                        if (screenLocked || !gesturesEnabled) return@detectTapGestures
                        val w = containerSize.width.coerceAtLeast(1)
                        when {
                            offset.x < w * 0.33f -> {
                                onSeekRelative(-10_000L)
                                hudBadge = "-10s"
                            }
                            offset.x > w * 0.67f -> {
                                onSeekRelative(10_000L)
                                hudBadge = "+10s"
                            }
                            else -> onTogglePlay()
                        }
                    },
                )
            }
            .pointerInput(screenLocked, gesturesEnabled) {
                if (screenLocked || !gesturesEnabled) return@pointerInput
                var dragStartX = 0f
                var accum = 0f
                detectVerticalDragGestures(
                    onDragStart = { pos ->
                        dragStartX = pos.x
                        accum = 0f
                    },
                    onVerticalDrag = { _, dragAmount ->
                        val h = containerSize.height.coerceAtLeast(1).toFloat()
                        accum += -dragAmount / h
                        if (kotlin.math.abs(accum) >= 0.03f) {
                            val step = accum
                            accum = 0f
                            hudBadge = if (dragStartX < containerSize.width * 0.5f) {
                                "Brightness ${onAdjustBrightness(step)}%"
                            } else {
                                "Volume ${onAdjustVolume(step)}%"
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            modifier = surfaceModifier,
            factory = { ctx ->
                SurfaceView(ctx).also { sv -> player.setVideoSurfaceView(sv) }
            },
            update = { sv ->
                player.videoScalingMode = if (aspectMode == "fill") {
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                } else {
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                }
                player.setVideoSurfaceView(sv)
            },
        )

        if (isBuffering && errorMessage == null) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(44.dp))
        }

        if (errorMessage != null && !inPip) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xCC121622),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                modifier = Modifier.padding(24.dp),
            ) {
                Column(modifier = Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Playback Error", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(errorMessage, color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(streamUrl.take(80), color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (hudBadge != null && !inPip) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xCC0D111A),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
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

        if (!inPip) {
            AnimatedVisibility(visible = hudVisible, enter = fadeIn(), exit = fadeOut()) {
                if (screenLocked) {
                    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.CenterStart) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xCC111622),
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
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_BACK_24), contentDescription = "Close", tint = Color.White)
                            }
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (videoWidth > 0 && videoHeight > 0) {
                                    Text("${videoWidth}x${videoHeight} • UH Native Player", color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp)
                                }
                            }
                            IconButton(onClick = onToggleRotate, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_DEVICE_MOBILE_24), contentDescription = "Rotate", tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = onEnterPip, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_VIDEO_24), contentDescription = "PiP", tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = onShare, modifier = Modifier.size(48.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_SHARE_24), contentDescription = "Share", tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                        }

                        // Center Transport Controls
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(26.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(shape = CircleShape, color = Color(0x990D111A), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))) {
                                IconButton(onClick = { onSeekRelative(-10_000L); hudBadge = "-10s" }, modifier = Modifier.size(52.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_REPLAY10_24), contentDescription = "-10s", tint = Color.White, modifier = Modifier.size(26.dp))
                                }
                            }
                            Surface(shape = CircleShape, color = Color(0xCC1E6BFF), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f))) {
                                IconButton(onClick = onTogglePlay, modifier = Modifier.size(64.dp)) {
                                    Icon(
                                        uhIconPainter(if (isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24),
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp),
                                    )
                                }
                            }
                            Surface(shape = CircleShape, color = Color(0x990D111A), border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))) {
                                IconButton(onClick = { onSeekRelative(10_000L); hudBadge = "+10s" }, modifier = Modifier.size(52.dp)) {
                                    Icon(uhIconPainter(UhIconId.UH_IC_MEDIA_FORWARD10_24), contentDescription = "+10s", tint = Color.White, modifier = Modifier.size(26.dp))
                                }
                            }
                        }

                        // Bottom Frosted Bar
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            val dur = durationMs.coerceAtLeast(1L)
                            val shownPosMs = if (isScrubbing) scrubPosMs else livePosMs
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(formatPlayerTime(shownPosMs), color = Color.White, fontSize = 11.sp)
                                Slider(
                                    value = (shownPosMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                                    onValueChange = { frac ->
                                        isScrubbing = true
                                        scrubPosMs = (frac * dur).toLong()
                                    },
                                    onValueChangeFinished = {
                                        livePosMs = scrubPosMs
                                        isScrubbing = false
                                        onSeekTo(scrubPosMs)
                                    },
                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = Color(0xFF4C8DFF),
                                        inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                                    ),
                                )
                                Text(formatPlayerTime(durationMs), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    GlassActionChip(label = "${playbackSpeed}x", onClick = { showSpeedPicker = true })
                                    GlassActionChip(label = aspectMode.replaceFirstChar { it.uppercase() }, onClick = onCycleAspect)
                                    GlassActionChip(
                                        label = "Tracks (${subtitleTracks.size + audioTracks.size})",
                                        onClick = { showTrackPicker = true },
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = onToggleMute, modifier = Modifier.size(48.dp)) {
                                        Icon(
                                            uhIconPainter(if (isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24),
                                            contentDescription = "Mute",
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    IconButton(onClick = { screenLocked = true; hudVisible = true }, modifier = Modifier.size(48.dp)) {
                                        Icon(uhIconPainter(UhIconId.UH_IC_LOCK_OPEN), contentDescription = "Lock", tint = Color.White, modifier = Modifier.size(20.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showSpeedPicker) {
            PlayerPickerModal(title = "Playback Speed", onDismiss = { showSpeedPicker = false }) {
                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f).forEach { speed ->
                    PickerChoiceRow(
                        label = "${speed}x",
                        selected = kotlin.math.abs(playbackSpeed - speed) < 0.05f,
                        onClick = {
                            onSetSpeed(speed)
                            showSpeedPicker = false
                        },
                    )
                }
            }
        }

        if (showTrackPicker) {
            PlayerPickerModal(title = "Subtitles & Audio", onDismiss = { showTrackPicker = false }) {
                Text("SUBTITLES", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                PickerChoiceRow(
                    label = "Off",
                    selected = subtitleTracks.none { it.selected },
                    onClick = { onSelectTrack(true, null); showTrackPicker = false },
                )
                subtitleTracks.forEach { t ->
                    PickerChoiceRow(label = t.label, selected = t.selected, onClick = { onSelectTrack(true, t); showTrackPicker = false })
                }
                Spacer(Modifier.height(12.dp))
                Text("AUDIO TRACKS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                if (audioTracks.isEmpty()) {
                    Text("Default stream audio", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                } else {
                    audioTracks.forEach { t ->
                        PickerChoiceRow(label = t.label, selected = t.selected, onClick = { onSelectTrack(false, t); showTrackPicker = false })
                    }
                }
            }
        }
    }
}

@Composable
internal fun GlassActionChip(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0x99161D2C),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun PlayerPickerModal(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xEB101522),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .clickable(enabled = false) {}
                .padding(4.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                content()
            }
        }
    }
}

@Composable
internal fun PickerChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0x444C8DFF) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) Color(0xFF9AC2FF) else Color.White,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(uhIconPainter(UhIconId.UH_IC_CHECK_24), contentDescription = null, tint = Color(0xFF9AC2FF), modifier = Modifier.size(18.dp))
        }
    }
}

internal fun formatPlayerTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
