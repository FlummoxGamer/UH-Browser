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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

// --- Section: AdaptiveMediaDownloadSheet ---

/**
 * Unified UH Downloader quick-pick sheet launched from the browser video toolbar:
 * - Portrait: Material 3 ModalBottomSheet.
 * - Landscape: floating rounded card anchored near the right edge with margins.
 * Honors UhDownloaderPrefs (quality fallback, container auto-MKV, audio/subtitle defaults) and
 * seamlessly routes native HLS/DASH/MP4 or extractor downloads.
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
                    .background(scheme.scrim.copy(alpha = 0.42f))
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
                        .fillMaxHeight(0.94f)
                        .widthIn(min = 320.dp, max = 420.dp)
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

@OptIn(ExperimentalLayoutApi::class)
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
    var retryNonce by remember(sheetKey) { mutableIntStateOf(0) }
    var extracted by remember(sheetKey) { mutableStateOf<UhExtractedMedia?>(null) }
    var errorMsg by remember(sheetKey) { mutableStateOf<String?>(null) }
    var activeTab by remember(sheetKey) { mutableIntStateOf(0) }
    var showAllFormats by remember(sheetKey) { mutableStateOf(false) }
    var containerFilter by remember(sheetKey) { mutableStateOf(dlPrefs.defaultContainer) }
    var selectedVideo by remember(sheetKey) { mutableStateOf<UhExtractedFormat?>(null) }
    var selectedAudioOnly by remember(sheetKey) { mutableStateOf<UhExtractedAudioTrack?>(null) }
    var audioModeKey by remember(sheetKey) { mutableStateOf(AUDIO_MODE_ALL_MKV) }
    var subModeKey by remember(sheetKey) { mutableStateOf(dlPrefs.subtitleMode) }
    var selectedSubIds by remember(sheetKey) { mutableStateOf<Set<String>>(emptySet()) }
    var hasEditedName by remember(sheetKey) { mutableStateOf(false) }
    var fileBaseName by remember(sheetKey) { mutableStateOf(sanitizeMediaFileBaseName(media.title)) }

    val deviceLang = remember { Locale.getDefault().language.ifBlank { "en" } }
    val preferredLang = remember(dlPrefs.preferredSubtitleLang) {
        if (dlPrefs.preferredSubtitleLang == "auto") deviceLang else dlPrefs.preferredSubtitleLang
    }

    LaunchedEffect(media.title, sheetKey) {
        val cleanIncoming = media.title.trim()
        if (!hasEditedName &&
            extracted == null &&
            cleanIncoming.isNotBlank() &&
            !cleanIncoming.equals("Video", ignoreCase = true) &&
            !cleanIncoming.startsWith("Playing on ", ignoreCase = true)
        ) {
            fileBaseName = sanitizeMediaFileBaseName(cleanIncoming)
        }
    }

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
        errorMsg = null
        extracted = null

        var lastError: String? = null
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
                )
                lastError = res.exceptionOrNull()?.message
                res.getOrNull()
            }

            UhExtractorEngineMode.AUTO -> {
                if (hasNativeStreams && !UhMediaExtractorEngine.isYouTubeUrl(pageUrl)) {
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
                                timeoutMs = 7_500L,
                            )
                        }
                        val nativeRes = nativeDeferred.await()
                        val alphaWaitMs = if (nativeRes != null && nativeRes.videoFormats.isNotEmpty()) 2_200L else 7_500L
                        val alphaRes = withTimeoutOrNull(alphaWaitMs) { alphaDeferred.await() }
                        if (alphaDeferred.isActive) alphaDeferred.cancel()
                        lastError = alphaRes?.exceptionOrNull()?.message
                        alphaRes?.getOrNull() ?: nativeRes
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
                    )
                    lastError = res.exceptionOrNull()?.message
                    res.getOrNull() ?: if (hasNativeStreams) {
                        UhMediaStreamDownloader.resolveNativeMediaForSheet(media, pageUrl)
                    } else null
                }
            }
        }

        if (resolvedMedia != null) {
            resolvedMedia = UhMediaLinkDiscoveryHelper.probeMissingExtractedFormatSizes(resolvedMedia, headers)
            extracted = resolvedMedia
            val resolvedTitle = resolvedMedia.title.trim()
            if (!hasEditedName && resolvedTitle.isNotBlank() && !resolvedTitle.equals("Video", ignoreCase = true)) {
                fileBaseName = sanitizeMediaFileBaseName(resolvedTitle)
            }
            containerFilter = dlPrefs.defaultContainer
            showAllFormats = false
            selectedVideo = UhMediaSelectionHelpers.pickDefaultVideoFormat(resolvedMedia.videoFormats, dlPrefs)
            selectedAudioOnly = UhMediaSelectionHelpers.pickDefaultAudioTracks(resolvedMedia.audioTracks, dlPrefs)
                .firstOrNull() ?: resolvedMedia.audioTracks.firstOrNull()
            val muxableAudio = resolvedMedia.audioTracks.filterNot {
                it.nativeVariant?.kind == "audio_extract" && it.langCode.isBlank()
            }
            audioModeKey = if (muxableAudio.size > 1) AUDIO_MODE_ALL_MKV else (muxableAudio.firstOrNull()?.id ?: AUDIO_MODE_ALL_MKV)
            subModeKey = dlPrefs.subtitleMode
            selectedSubIds = UhMediaSelectionHelpers.pickDefaultSubtitleTracks(
                resolvedMedia.subtitleTracks,
                dlPrefs,
                preferredLang,
            ).map { it.id }.toSet()
            activeTab = if (resolvedMedia.videoFormats.isEmpty() && resolvedMedia.audioTracks.isNotEmpty()) 1 else 0
        } else {
            errorMsg = lastError ?: "Could not detect playable streams yet"
        }
        loading = false
    }

    val allVideoFormats = extracted?.videoFormats.orEmpty()
    val allAudioTracks = extracted?.audioTracks.orEmpty()
    val allSubtitles = extracted?.subtitleTracks.orEmpty()
    val muxableAudioTracks = remember(allAudioTracks) {
        allAudioTracks.filterNot { it.nativeVariant?.kind == "audio_extract" && it.langCode.isBlank() }
    }
    val preferredSubTrack = remember(allSubtitles, preferredLang) {
        allSubtitles.firstOrNull { it.langCode.substringBefore('-').equals(preferredLang.substringBefore('-'), true) }
    }
    val availableContainers = remember(allVideoFormats, muxableAudioTracks, allSubtitles) {
        buildList {
            add("auto")
            if (allVideoFormats.any { it.ext.equals("mp4", true) }) add("mp4")
            add("mkv")
            if (allVideoFormats.any { it.ext.equals("webm", true) }) add("webm")
        }.distinct()
    }
    val filteredVideoFormats = remember(allVideoFormats, containerFilter) {
        when (containerFilter) {
            "mp4" -> allVideoFormats.filter { it.ext.equals("mp4", true) }
            "mkv" -> allVideoFormats
            "webm" -> allVideoFormats.filter { it.ext.equals("webm", true) }
            else -> allVideoFormats
        }.ifEmpty { allVideoFormats }
    }
    val tieredVideos = remember(filteredVideoFormats) { UhMediaSelectionHelpers.buildQualityTiers(filteredVideoFormats) }
    val displayedVideos = if (showAllFormats) filteredVideoFormats else tieredVideos

    val chosenTracksForVideo = remember(muxableAudioTracks, audioModeKey) {
        if (muxableAudioTracks.isEmpty()) emptyList()
        else if (audioModeKey == AUDIO_MODE_ALL_MKV) muxableAudioTracks
        else listOfNotNull(muxableAudioTracks.firstOrNull { it.id == audioModeKey } ?: muxableAudioTracks.firstOrNull())
    }
    val chosenSubsForVideo = remember(allSubtitles, selectedSubIds) {
        allSubtitles.filter { it.id in selectedSubIds }
    }
    val effectiveExt = UhMediaSelectionHelpers.resolveOutputContainerExt(
        chosenFormat = if (activeTab == 1) {
            selectedAudioOnly?.let { UhExtractedFormat(id = it.id, label = it.label, ext = it.ext, mime = it.mime, isAudioOnly = true) }
        } else selectedVideo,
        selectedAudios = if (activeTab == 1) listOfNotNull(selectedAudioOnly) else chosenTracksForVideo,
        selectedSubtitles = if (activeTab == 1) emptyList() else chosenSubsForVideo,
        prefs = dlPrefs.copy(defaultContainer = containerFilter),
    )
    val useMkvForVideo = activeTab == 0 && effectiveExt == "mkv"
    val effectiveMime = if (activeTab == 1 && (selectedAudioOnly?.sourceEngine == "native" || selectedAudioOnly?.nativeVariant != null)) {
        if (effectiveExt == "opus") "audio/x-uh-extract-opus" else "audio/x-uh-extract-m4a"
    } else {
        UhMediaSelectionHelpers.mimeForExt(effectiveExt)
    }
    val effectiveSizePair: Pair<Long, Boolean> = remember(activeTab, selectedVideo, selectedAudioOnly, chosenTracksForVideo) {
        if (activeTab == 1) {
            (selectedAudioOnly?.sizeBytes ?: 0L) to (selectedAudioOnly?.isEstimatedSize ?: false)
        } else {
            val v = selectedVideo
            val vSz = v?.sizeBytes ?: 0L
            val aSz = if (v?.isVideoOnly == true || chosenTracksForVideo.size > 1) chosenTracksForVideo.sumOf { it.sizeBytes } else 0L
            val est = (v?.isEstimatedSize ?: false) || chosenTracksForVideo.any { it.isEstimatedSize }
            (vSz + aSz) to est
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isLandscape) Modifier.fillMaxHeight() else Modifier),
    ) {
        val maxBodyHeight = if (isLandscape) maxHeight else (maxHeight * 0.88f).coerceAtLeast(320.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxBodyHeight)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(top = if (isLandscape) 16.dp else 0.dp, bottom = 14.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(width = 72.dp, height = 46.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = media.artworkBitmap?.takeIf { !it.isRecycled }
                    val thumbUrl = extracted?.thumbnailUrl?.ifBlank { media.artworkUrl }.orEmpty()
                    when {
                        bmp != null -> Image(bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        thumbUrl.isNotBlank() && !media.isPrivate -> AsyncImage(model = thumbUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else -> Icon(painter = uhIconPainter(UhIconId.UH_IC_FILE_DOWNLOAD_24), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(20.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val displayTitle = extracted?.title?.takeIf { it.isNotBlank() }
                        ?: media.title.takeIf { it.isNotBlank() }
                        ?: if (loading) "Loading title…" else "UH Downloader"
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val metaText = buildList {
                        extracted?.uploader?.takeIf { it.isNotBlank() }?.let { add(it) }
                        val durSec = extracted?.durationSec ?: (media.durationMs / 1000L)
                        if (durSec > 0L) add(formatDurationSec(durSec))
                    }.joinToString(" • ")
                    if (metaText.isNotBlank()) {
                        Text(metaText, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            EngineSwitcherRow(
                selectedMode = selectedEngineMode,
                activeResolvedEngine = extracted?.sourceEngine,
                isLoading = loading,
                onSelectMode = { mode ->
                    selectedEngineMode = mode
                },
            )

            Spacer(Modifier.height(10.dp))

            when {
                loading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                        Text(
                            text = if (selectedEngineMode == UhExtractorEngineMode.AUTO) {
                                "Finding video, audio & subtitles…"
                            } else {
                                "Checking with ${selectedEngineMode.label} Engine…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }

                extracted == null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Could not detect downloadable streams yet.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                        Text(errorMsg ?: "Start playing the video briefly or try another engine above.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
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
                    val showAudioTab = allAudioTracks.isNotEmpty()
                    val showVideoTab = allVideoFormats.isNotEmpty()
                    val resolvedTab = if (!showVideoTab && showAudioTab) 1 else if (!showAudioTab) 0 else activeTab

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showVideoTab && showAudioTab) {
                            Surface(shape = RoundedCornerShape(12.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                                Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SelectableModeTab("Video (${allVideoFormats.size})", resolvedTab == 0, Modifier.weight(1f)) { activeTab = 0 }
                                    SelectableModeTab("Audio (${allAudioTracks.size})", resolvedTab == 1, Modifier.weight(1f)) { activeTab = 1 }
                                }
                            }
                        }

                        if (resolvedTab == 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                    availableContainers.forEach { key ->
                                        val chipLabel = when (key) {
                                            "auto" -> "Auto"
                                            "webm" -> "WebM"
                                            else -> key.uppercase(Locale.ROOT)
                                        }
                                        SmallChoiceChip(chipLabel, containerFilter == key) { containerFilter = key }
                                    }
                                }
                                if (filteredVideoFormats.size > tieredVideos.size) {
                                    Text(
                                        text = if (showAllFormats) "Tiers" else "All Formats",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.primary,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { showAllFormats = !showAllFormats }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                displayedVideos.forEach { fmt ->
                                    val rowBytes = fmt.sizeBytes + if (fmt.isVideoOnly || chosenTracksForVideo.size > 1) chosenTracksForVideo.sumOf { it.sizeBytes } else 0L
                                    val rowEst = fmt.isEstimatedSize || chosenTracksForVideo.any { it.isEstimatedSize }
                                    val rowExt = if (useMkvForVideo) "MKV" else fmt.ext.uppercase(Locale.ROOT)
                                    val badge = listOfNotNull(
                                        rowExt,
                                        fmt.vcodecBadge.takeIf { it.isNotBlank() && !it.equals(fmt.ext, true) },
                                        if (chosenTracksForVideo.size > 1) "${chosenTracksForVideo.size} audio" else null,
                                    ).joinToString(" • ")
                                    MediaChoiceRow(
                                        title = fmt.label,
                                        subtitle = badge,
                                        sizeLabel = UhMediaSelectionHelpers.formatRealSizeLabel(rowBytes, rowEst),
                                        selected = selectedVideo?.id == fmt.id,
                                        onClick = { selectedVideo = fmt },
                                    )
                                }
                            }

                            if (muxableAudioTracks.size > 1) {
                                Text("AUDIO TRACKS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SmallChoiceChip("All tracks (MKV)", audioModeKey == AUDIO_MODE_ALL_MKV) { audioModeKey = AUDIO_MODE_ALL_MKV }
                                    muxableAudioTracks.forEach { t ->
                                        SmallChoiceChip(t.label.substringBefore(" (").substringBefore(" •"), audioModeKey == t.id) { audioModeKey = t.id }
                                    }
                                }
                            }

                            if (allSubtitles.isNotEmpty()) {
                                SubtitleTracksPickerSection(
                                    subtitles = allSubtitles,
                                    selectedSubIds = selectedSubIds,
                                    subModeKey = subModeKey,
                                    preferredTrackId = preferredSubTrack?.id,
                                    onSelectAll = {
                                        subModeKey = SUB_MODE_ALL
                                        selectedSubIds = UhMediaSelectionHelpers.pickDefaultSubtitleTracks(
                                            allSubtitles,
                                            dlPrefs.copy(subtitleMode = SUB_MODE_ALL),
                                            preferredLang,
                                        ).map { it.id }.toSet()
                                    },
                                    onSelectPreferred = {
                                        subModeKey = SUB_MODE_PREFERRED
                                        selectedSubIds = preferredSubTrack?.let { setOf(it.id) } ?: emptySet()
                                    },
                                    onSelectOff = {
                                        subModeKey = SUB_MODE_OFF
                                        selectedSubIds = emptySet()
                                    },
                                    onToggleSubId = { id ->
                                        subModeKey = "custom"
                                        selectedSubIds = if (id in selectedSubIds) selectedSubIds - id else selectedSubIds + id
                                    },
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                allAudioTracks.forEach { track ->
                                    val badge = track.ext.uppercase(Locale.ROOT) + if (track.langCode.isNotBlank()) " • ${track.langCode.uppercase(Locale.ROOT)}" else ""
                                    MediaChoiceRow(
                                        title = track.label,
                                        subtitle = badge,
                                        sizeLabel = UhMediaSelectionHelpers.formatRealSizeLabel(track.sizeBytes, track.isEstimatedSize),
                                        selected = selectedAudioOnly?.id == track.id,
                                        onClick = { selectedAudioOnly = track },
                                    )
                                }
                            }
                        }

                        if (useMkvForVideo && containerFilter != "mkv" && (chosenTracksForVideo.size > 1 || chosenSubsForVideo.isNotEmpty())) {
                            Text(
                                text = "Auto-switched to MKV to keep audio & subtitle tracks cleanly.",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.primary,
                            )
                        }

                        OutlinedTextField(
                            value = fileBaseName,
                            onValueChange = {
                                hasEditedName = true
                                fileBaseName = it.take(80)
                            },
                            singleLine = true,
                            label = { Text("File name", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                            suffix = { Text(".$effectiveExt") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(2.dp))
                    }

                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(8.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                        Spacer(Modifier.width(8.dp))
                        val canDownload = if (resolvedTab == 0) selectedVideo != null else selectedAudioOnly != null
                        Button(
                            enabled = canDownload,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("download_sheet_confirm_button"),
                            onClick = {
                                val currentMedia = extracted ?: return@Button
                                val finalName = dispatchExtractedMediaDownload(
                                    context = context,
                                    pageUrl = pageUrl,
                                    media = currentMedia,
                                    isPrivate = media.isPrivate,
                                    headers = headers,
                                    activeTab = resolvedTab,
                                    selectedVideo = selectedVideo,
                                    selectedAudioOnly = selectedAudioOnly,
                                    chosenTracksForVideo = chosenTracksForVideo,
                                    chosenSubtitlesForVideo = chosenSubsForVideo,
                                    useMkvForVideo = useMkvForVideo,
                                    effectiveExt = effectiveExt,
                                    effectiveMime = effectiveMime,
                                    effectiveSizeBytes = effectiveSizePair.first,
                                    fileBaseName = fileBaseName,
                                    dlPrefs = dlPrefs,
                                )
                                Toast.makeText(context, "Queued $finalName", Toast.LENGTH_SHORT).show()
                                onDismiss()
                            },
                        ) {
                            val sizeLbl = UhMediaSelectionHelpers.formatRealSizeLabel(effectiveSizePair.first, effectiveSizePair.second)
                            Text("Download ($sizeLbl)", fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

private fun formatDurationSec(totalSec: Long): String {
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}
