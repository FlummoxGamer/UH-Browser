package app.harvester.companion.core.downloads

import android.content.res.Configuration
import android.webkit.CookieManager
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.harvester.companion.browser.TrackBrowserBlockingOverlay
import app.harvester.companion.media.UhMediaSnapshot
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.AsyncImage
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

// --- Section: DirectFullDetailDownloadSheet ---

/**
 * Unified UH Downloader sheet launched directly in full-detail Material 3 view from the video
 * toolbar: adapts between portrait ModalBottomSheet and landscape side Dialog with clean engine
 * tabs, deduplicated audio languages, and SRT-in-MKV subtitles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UhMediaDownloadSheet(
    media: UhMediaSnapshot,
    pageUrl: String,
    onDismiss: () -> Unit,
) {
    TrackBrowserBlockingOverlay()

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scheme = MaterialTheme.colorScheme

    if (isLandscape) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.scrim.copy(alpha = 0.44f))
                    .clickable(onClick = onDismiss)
                    .safeDrawingPadding()
                    .padding(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = scheme.surfaceContainerHigh,
                    contentColor = scheme.onSurface,
                    tonalElevation = 6.dp,
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight(0.95f)
                        .widthIn(min = 340.dp, max = 460.dp)
                        .clickable(enabled = false) {},
                ) {
                    MediaDownloadSheetBody(media, pageUrl, isLandscape = true, onDismiss = onDismiss)
                }
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            MediaDownloadSheetBody(media, pageUrl, isLandscape = false, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun MediaDownloadSheetBody(
    media: UhMediaSnapshot,
    pageUrl: String,
    isLandscape: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val dlPrefs = remember { UhDownloaderPrefs.load(context) }

    val sheetKey = "${pageUrl}|${media.streamUrl}"
    var selectedEngineMode by remember(sheetKey) { mutableStateOf(UhExtractorEngineMode.AUTO) }
    var loading by remember(sheetKey) { mutableStateOf(true) }
    var isRefining by remember(sheetKey) { mutableStateOf(false) }
    var retryNonce by remember(sheetKey) { mutableIntStateOf(0) }
    var extracted by remember(sheetKey) { mutableStateOf<UhExtractedMedia?>(null) }
    var errorMsg by remember(sheetKey) { mutableStateOf<String?>(null) }

    val headers = remember(pageUrl, media.streamUrl) {
        buildMap {
            putAll(UhMediaStreamDownloader.capturedHeadersFor(media.streamUrl))
            if (pageUrl.isNotBlank()) putIfAbsent("Referer", pageUrl)
            val cookie = if (!media.isPrivate && pageUrl.isNotBlank()) {
                runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull().orEmpty()
            } else ""
            if (cookie.isNotBlank()) putIfAbsent("Cookie", cookie)
        }
    }

    val hasNativeStreams = media.streamUrl.startsWith("http", true) || media.detectedStreams.isNotEmpty()

    LaunchedEffect(sheetKey, retryNonce, selectedEngineMode) {
        loading = true
        isRefining = false
        errorMsg = null
        extracted = null

        var lastError: String? = null
        var lastPartialMedia: UhExtractedMedia? = null
        var resolvedMedia: UhExtractedMedia? = when (selectedEngineMode) {
            UhExtractorEngineMode.STREAM -> {
                if (hasNativeStreams) {
                    UhMediaStreamDownloader.resolveNativeMediaForSheet(media, pageUrl)
                        .also { if (it == null) lastError = "Stream Engine could not parse the captured stream — try Auto or Alpha." }
                } else {
                    lastError = "No captured video stream on this page yet — play briefly or switch to Auto/Alpha."
                    null
                }
            }

            UhExtractorEngineMode.ALPHA,
            UhExtractorEngineMode.BETA -> {
                val res = UhMediaExtractorEngine.extractMediaInfo(
                    context = context,
                    pageUrl = pageUrl,
                    fallbackTitle = media.title,
                    fallbackArtwork = media.artworkUrl,
                    fallbackDurationSec = (media.durationMs / 1000L).coerceAtLeast(0L),
                    isPrivate = media.isPrivate,
                    headers = headers,
                    forceRefresh = retryNonce > 0,
                    engineMode = selectedEngineMode,
                    timeoutMs = 20_000L,
                    onPartialResult = if (selectedEngineMode == UhExtractorEngineMode.ALPHA) {
                        { partial ->
                            lastPartialMedia = partial
                            extracted = partial
                            loading = false
                            isRefining = true
                        }
                    } else null,
                )
                lastError = res.exceptionOrNull()?.message
                res.getOrNull() ?: lastPartialMedia?.takeIf { UhMediaExtractorEngine.hasUsableMedia(it) }
            }

            UhExtractorEngineMode.AUTO -> {
                if (hasNativeStreams && !UhMediaExtractorBeta.isBetaSupportedUrl(pageUrl)) {
                    coroutineScope {
                        val nativeDeferred = async {
                            UhMediaStreamDownloader.resolveNativeMediaForSheet(media, pageUrl)
                        }
                        val alphaDeferred = async {
                            UhMediaExtractorEngine.extractMediaInfo(
                                context = context,
                                pageUrl = pageUrl,
                                fallbackTitle = media.title,
                                fallbackArtwork = media.artworkUrl,
                                fallbackDurationSec = (media.durationMs / 1000L).coerceAtLeast(0L),
                                isPrivate = media.isPrivate,
                                headers = headers,
                                forceRefresh = retryNonce > 0,
                                timeoutMs = 8_500L,
                                onPartialResult = { partial ->
                                    lastPartialMedia = partial
                                    if (extracted == null) {
                                        extracted = partial
                                        loading = false
                                        isRefining = true
                                    }
                                },
                            )
                        }
                        val nativeRes = nativeDeferred.await()
                        val alphaWaitMs = if (nativeRes != null && nativeRes.videoFormats.isNotEmpty()) 2_200L else 8_500L
                        val alphaRes = withTimeoutOrNull(alphaWaitMs) { alphaDeferred.await() }
                        if (alphaDeferred.isActive) alphaDeferred.cancel()
                        lastError = alphaRes?.exceptionOrNull()?.message
                        alphaRes?.getOrNull()
                            ?: lastPartialMedia?.takeIf { UhMediaExtractorEngine.hasUsableMedia(it) }
                            ?: nativeRes
                    }
                } else {
                    val res = UhMediaExtractorEngine.extractMediaInfo(
                        context = context,
                        pageUrl = pageUrl,
                        fallbackTitle = media.title,
                        fallbackArtwork = media.artworkUrl,
                        fallbackDurationSec = (media.durationMs / 1000L).coerceAtLeast(0L),
                        isPrivate = media.isPrivate,
                        headers = headers,
                        forceRefresh = retryNonce > 0,
                        onPartialResult = { partial ->
                            lastPartialMedia = partial
                            extracted = partial
                            loading = false
                            isRefining = true
                        },
                    )
                    lastError = res.exceptionOrNull()?.message
                    res.getOrNull()
                        ?: lastPartialMedia?.takeIf { UhMediaExtractorEngine.hasUsableMedia(it) }
                        ?: if (hasNativeStreams) {
                            UhMediaStreamDownloader.resolveNativeMediaForSheet(media, pageUrl)
                        } else null
                }
            }
        }

        if (resolvedMedia != null) {
            resolvedMedia = UhMediaLinkDiscoveryHelper.probeMissingExtractedFormatSizes(resolvedMedia, headers)
            extracted = resolvedMedia
        } else if (extracted == null) {
            errorMsg = lastError ?: "Could not detect playable streams yet"
        }
        isRefining = false
        loading = false
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isLandscape) Modifier.fillMaxHeight() else Modifier),
    ) {
        val maxBodyHeight = if (isLandscape) maxHeight else (maxHeight * 0.90f).coerceAtLeast(360.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxBodyHeight)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(top = if (isLandscape) 16.dp else 0.dp, bottom = 14.dp),
        ) {
            SheetHeaderRow(
                media = media,
                extracted = extracted,
                loading = loading,
                isRefining = isRefining,
                selectedEngineMode = selectedEngineMode,
                onSelectEngineMode = { mode -> selectedEngineMode = mode },
            )

            Spacer(Modifier.height(10.dp))

            when {
                loading -> {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 2.5.dp)
                        Text(
                            text = if (selectedEngineMode == UhExtractorEngineMode.AUTO) {
                                "Finding video, audio & subtitles…"
                            } else {
                                "Scanning with ${selectedEngineMode.label} Engine…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }

                extracted == null -> {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Could not detect downloadable streams yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                        )
                        Text(
                            text = errorMsg ?: "Play the video briefly or switch engines above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { retryNonce++ }, shape = RoundedCornerShape(10.dp)) {
                                Icon(uhIconPainter(UhIconId.UH_IC_RETRY_24), contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Retry")
                            }
                            TextButton(onClick = onDismiss) { Text("Close") }
                        }
                    }
                }

                else -> {
                    val currentMedia = extracted ?: return@Column
                    if (currentMedia.isPlaylist && currentMedia.playlistEntries.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            UhPlaylistBatchSection(
                                media = currentMedia,
                                isPrivate = media.isPrivate,
                                headers = headers,
                                dlPrefs = dlPrefs,
                                context = context,
                                onQueued = onDismiss,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onDismiss) { Text("Close") }
                        }
                    } else {
                        val config = rememberUhMediaConfiguratorState(
                            media = currentMedia,
                            dlPrefs = dlPrefs,
                            key = "$sheetKey|${currentMedia.sourceEngine}",
                            fallbackTitle = media.title,
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            UhMediaUnifiedOptionsPanel(config)
                        }

                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                        Spacer(Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Cancel")
                            }
                            Button(
                                enabled = config.canDownload,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("download_sheet_confirm_button"),
                                onClick = {
                                    val finalName = config.dispatchDownload(
                                        context = context,
                                        pageUrl = pageUrl,
                                        isPrivate = media.isPrivate,
                                        headers = headers,
                                    )
                                    Toast.makeText(context, "Queued $finalName", Toast.LENGTH_SHORT).show()
                                    onDismiss()
                                },
                            ) {
                                val sizePair = config.effectiveSizePair
                                val sizeLbl = UhMediaSelectionHelpers.formatRealSizeLabel(sizePair.first, sizePair.second)
                                val extLbl = config.effectiveExt.uppercase(Locale.ROOT)
                                Text(
                                    text = "Download $extLbl • $sizeLbl",
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetHeaderRow(
    media: UhMediaSnapshot,
    extracted: UhExtractedMedia?,
    loading: Boolean,
    isRefining: Boolean,
    selectedEngineMode: UhExtractorEngineMode,
    onSelectEngineMode: (UhExtractorEngineMode) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 76.dp, height = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = media.artworkBitmap?.takeIf { !it.isRecycled }
                val thumbUrl = extracted?.thumbnailUrl?.ifBlank { media.artworkUrl }.orEmpty()
                when {
                    bmp != null -> Image(bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    thumbUrl.isNotBlank() && !media.isPrivate -> AsyncImage(model = thumbUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else -> Icon(painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                val displayTitle = extracted?.title?.takeIf { it.isNotBlank() }
                    ?: media.title.takeIf { it.isNotBlank() }
                    ?: if (loading) "Analyzing media…" else "UH Downloader"
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                val metaText = buildList {
                    extracted?.uploader?.takeIf { it.isNotBlank() }?.let { add(it) }
                    val durSec = extracted?.durationSec ?: (media.durationMs / 1000L)
                    if (durSec > 0L) add(UhMediaClipHelpers.formatCompactDuration(durSec))
                    if (isRefining) add("Refining tracks…")
                }.joinToString(" • ")
                if (metaText.isNotBlank()) {
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        SubtleTestEngineChip(
            selectedMode = selectedEngineMode,
            activeResolvedEngine = extracted?.sourceEngine,
            isLoading = loading,
            onSelectMode = onSelectEngineMode,
        )
    }
}
