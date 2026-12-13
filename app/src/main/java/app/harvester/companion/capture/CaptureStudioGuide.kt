package app.harvester.companion.capture

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.launch

// --- Section: GuideChapterModel ---

enum class CaptureGuideAction {
    START_RECORDING,
    OPEN_BRAIN,
    OPEN_EXPLORER,
    OPEN_NETWORK,
    OPEN_LAB,
    TOGGLE_PILL,
    OPEN_EXPORT,
}

private data class CaptureGuideChapter(
    val id: String,
    val shortTitle: String,
    val title: String,
    val summary: String,
    val bullets: List<String>,
    val iconId: Int,
    val tryLabel: String,
    val action: CaptureGuideAction,
)

private val GUIDE_CHAPTERS = listOf(
    CaptureGuideChapter(
        id = "overview",
        shortTitle = "Start",
        title = "What Capture Studio Does",
        summary = "Think of Capture Studio as a clean X-ray for any webpage. Turn it on, browse or press play on a video, and it neatly collects streams, subtitles, downloads, and web requests for you.",
        bullets = listOf(
            "Tap Start to begin recording activity on the current tab.",
            "Browse normally or play a video — Capture Studio works quietly in the background.",
            "Tap Stop anytime; nothing is uploaded anywhere and everything stays on your phone.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_STUDIO_24,
        tryLabel = "Start Recording Now",
        action = CaptureGuideAction.START_RECORDING,
    ),
    CaptureGuideChapter(
        id = "pill",
        shortTitle = "Live Pill",
        title = "3-Mode Floating Live Pill",
        summary = "While recording, a small floating pill stays on top of webpages so you never have to leave the site. Drag it anywhere and pick the size that fits best.",
        bullets = listOf(
            "Edge Dock: Tiny side tab with a green live dot when you want maximum screen space.",
            "Compact Pill: One clean bar showing request count, media count, and readiness %.",
            "Expanded HUD: Tap the pill to see the next step plus 1-tap Snap, Pick, Studio, and Stop.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_PILL_24,
        tryLabel = "Enable Floating Pill",
        action = CaptureGuideAction.TOGGLE_PILL,
    ),
    CaptureGuideChapter(
        id = "brain",
        shortTitle = "Brain",
        title = "Smart Site Brain",
        summary = "You never have to guess what to do next. Brain recognizes video players, subtitle tracks, and download pages automatically and guides you with a simple checklist.",
        bullets = listOf(
            "Readiness bar shows how much useful data has been collected so far.",
            "Each checklist item highlights missing steps and offers a 1-tap button like View, Snapshot, Journey, or Target.",
            "Saved Sessions let you archive a capture and compare changes later.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_BRAIN_24,
        tryLabel = "Open Brain Tab",
        action = CaptureGuideAction.OPEN_BRAIN,
    ),
    CaptureGuideChapter(
        id = "explorer",
        shortTitle = "Explorer",
        title = "Unified Explorer & Deep Search",
        summary = "Instead of digging through messy raw logs, Explorer sorts everything into simple tabs: Streams, Subtitles, Downloads, API, Cookies, Scripts, and Page Snapshots.",
        bullets = listOf(
            "Copy URLs or inspect parsed HLS/DASH manifests for any detected stream in 1 tap.",
            "Use the search box to filter instantly, or tap Deep to search inside response bodies.",
            "Tap any subtitle or manifest to read or copy it cleanly.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_EXPLORER_24,
        tryLabel = "Open Explorer Tab",
        action = CaptureGuideAction.OPEN_EXPLORER,
    ),
    CaptureGuideChapter(
        id = "network",
        shortTitle = "Network",
        title = "Network Inspector & 1-Tap cURL",
        summary = "See every web request the page makes in real time. Filter by type or host, group repeated calls, or copy a ready-to-run command in one tap.",
        bullets = listOf(
            "Switch between Stream view and Grouped view to spot repeating API endpoints.",
            "Use Filter Host to focus on just one server and hide background noise.",
            "Tap any request card to inspect headers, formatted JSON body, or copy cURL.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_NETWORK_24,
        tryLabel = "Open Network Tab",
        action = CaptureGuideAction.OPEN_NETWORK,
    ),
    CaptureGuideChapter(
        id = "lab",
        shortTitle = "Lab",
        title = "Replay Lab, Unpacker & Picker",
        summary = "Extra hands-on tools for power users who want to test requests, format packed scripts, or grab clean CSS selectors from a webpage.",
        bullets = listOf(
            "Replay: Edit a request's headers or body and test if it works outside the browser.",
            "Unpacker: Cleanly format minified or packed JavaScript files offline.",
            "Element Picker: Tap any button or title on the webpage to copy its selector.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_LAB_24,
        tryLabel = "Open Lab Tab",
        action = CaptureGuideAction.OPEN_LAB,
    ),
    CaptureGuideChapter(
        id = "shields",
        shortTitle = "Shields",
        title = "Privacy & Anti-Trap Shields",
        summary = "Built-in safety switches keep your personal logins protected when sharing exports and stop websites from freezing the page during inspection.",
        bullets = listOf(
            "Privacy Shield automatically masks passwords, emails, and login tokens.",
            "Strict Privacy also hides extra session cookies and browser storage values.",
            "Anti-Trap Shield stops pages from pausing with endless debugger loops.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_PRIVACY_24,
        tryLabel = "View Shields in Brain",
        action = CaptureGuideAction.OPEN_BRAIN,
    ),
    CaptureGuideChapter(
        id = "export",
        shortTitle = "Export",
        title = "Clean Exports in One Tap",
        summary = "Save your findings straight to Downloads/UH/CaptureStudio/ in clean, readable formats ready for sharing, notes, or troubleshooting.",
        bullets = listOf(
            "Summary Markdown & Compact ZIP are easy to read and share anywhere.",
            "Advanced users can expand the drawer for raw HAR logs and cURL scripts.",
            "Toggle credential masking right inside the Export sheet before saving.",
        ),
        iconId = UhIconId.UH_IC_CAPTURE_EXPORT_24,
        tryLabel = "Open Export Sheet",
        action = CaptureGuideAction.OPEN_EXPORT,
    ),
)

// --- Section: FullScreenPictureBookGuide ---

@Composable
fun CaptureStudioGuideDialog(
    onDismiss: () -> Unit,
    onAction: (CaptureGuideAction) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val pagerState = rememberPagerState(pageCount = { GUIDE_CHAPTERS.size })
    val scope = rememberCoroutineScope()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = scheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(42.dp)) {
                        Icon(
                            painter = uhIconPainter(UhIconId.UH_IC_CLOSE_24),
                            contentDescription = "Close guide",
                            tint = scheme.onSurface,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Capture Studio Guide",
                            color = scheme.onSurface,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Simple visual manual · Chapter ${pagerState.currentPage + 1} of ${GUIDE_CHAPTERS.size}",
                            color = scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                    GlassBadge(
                        text = "${pagerState.currentPage + 1}/${GUIDE_CHAPTERS.size}",
                        tint = scheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                }

                // Chapter Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    GUIDE_CHAPTERS.forEachIndexed { idx, ch ->
                        GlassFilterChip(
                            label = ch.shortTitle,
                            selected = pagerState.currentPage == idx,
                            onClick = { scope.launch { pagerState.animateScrollToPage(idx) } },
                        )
                    }
                }

                // Visual Picture-Book Pager
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { page ->
                    val chapter = GUIDE_CHAPTERS[page]
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // Visual Picture-Book Illustration Frame
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = scheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, scheme.outline),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(scheme.primaryContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = uhIconPainter(chapter.iconId),
                                            contentDescription = null,
                                            tint = scheme.onPrimaryContainer,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Text(
                                        text = "VISUAL PREVIEW",
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp,
                                    )
                                }
                                ChapterVisualPreview(chapterId = chapter.id)
                            }
                        }

                        // Simple Plain-English Explanation
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = chapter.title,
                                color = scheme.onSurface,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = chapter.summary,
                                color = scheme.onSurfaceVariant,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                            )
                        }

                        // Key Steps Card
                        GlassCard {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                chapter.bullets.forEachIndexed { idx, bullet ->
                                    Row(
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .background(scheme.primaryContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                color = scheme.onPrimaryContainer,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        Text(
                                            text = bullet,
                                            color = scheme.onSurface,
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }

                        GlassActionButton(
                            label = chapter.tryLabel,
                            iconId = chapter.iconId,
                            filled = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                onDismiss()
                                onAction(chapter.action)
                            },
                        )
                    }
                }

                // Footer Navigation Bar
                val isFirst = pagerState.currentPage == 0
                val isLast = pagerState.currentPage == GUIDE_CHAPTERS.lastIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassActionButton(
                        label = "Back",
                        enabled = !isFirst,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (!isFirst) scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        repeat(GUIDE_CHAPTERS.size) { idx ->
                            val active = idx == pagerState.currentPage
                            Box(
                                modifier = Modifier
                                    .size(width = if (active) 18.dp else 6.dp, height = 6.dp)
                                    .clip(CircleShape)
                                    .background(if (active) scheme.primary else scheme.outline),
                            )
                        }
                    }
                    GlassActionButton(
                        label = if (isLast) "Done" else "Next",
                        filled = true,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isLast) onDismiss()
                            else scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        },
                    )
                }
            }
        }
    }
}

// --- Section: LiveMiniaturePreviews ---

@Composable
private fun ChapterVisualPreview(chapterId: String) {
    val scheme = MaterialTheme.colorScheme
    val palette = rememberCapturePalette()
    when (chapterId) {
        "overview" -> {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = scheme.surface,
                border = BorderStroke(1.dp, scheme.outline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SciFiSignalRing(active = true, accent = palette.liveDot, size = 16.dp)
                        Text("Recording Live · example.com", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        GlassBadge("LIVE", scheme.primary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Brain", "Explorer", "Network", "Lab").forEachIndexed { idx, tab ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (idx == 0) scheme.primaryContainer else scheme.surfaceContainerLow,
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(modifier = Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(tab, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = if (idx == 0) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }

        "pill" -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("1. Edge Dock", color = scheme.onSurfaceVariant, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        Surface(
                            shape = RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp),
                            color = scheme.surfaceContainer,
                            border = BorderStroke(1.dp, scheme.outline),
                        ) {
                            Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                SciFiSignalRing(active = true, accent = palette.liveDot, size = 12.dp)
                                Icon(uhIconPainter(UhIconId.UH_IC_CHEVRON_RIGHT_24), contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
                        Text("2. Compact Pill", color = scheme.onSurfaceVariant, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = scheme.surfaceContainer,
                            border = BorderStroke(1.dp, scheme.outline),
                        ) {
                            Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SciFiSignalRing(active = true, accent = palette.liveDot, size = 12.dp)
                                Text("14 req · 2 media · 80%", color = scheme.onSurface, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("3. Expanded Mini-HUD", color = scheme.onSurfaceVariant, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surface,
                        border = BorderStroke(1.dp, scheme.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SciFiSignalRing(active = true, accent = palette.liveDot, size = 13.dp)
                                Text("Video Streaming Site", color = scheme.onSurface, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text("80%", color = scheme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            LinearProgressIndicator(progress = { 0.8f }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)), color = scheme.primary, trackColor = scheme.surfaceContainerHigh)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("Snap", "Pick", "Studio", "Stop").forEach { lbl ->
                                    Surface(shape = RoundedCornerShape(8.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.weight(1f)) {
                                        Box(modifier = Modifier.padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                                            Text(lbl, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        "brain" -> {
            Surface(shape = RoundedCornerShape(14.dp), color = scheme.surface, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Media Streaming Page", color = scheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        GlassBadge("85% Ready", scheme.primary)
                    }
                    LinearProgressIndicator(progress = { 0.85f }, modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)), color = scheme.primary, trackColor = scheme.surfaceContainerHigh)
                    PreviewChecklistRow(done = true, title = "Video Streams Found (2)", action = "Streams")
                    PreviewChecklistRow(done = true, title = "Subtitles Found (EN, ES)", action = "View")
                    PreviewChecklistRow(done = false, title = "Page Snapshot", action = "Snapshot")
                }
            }
        }

        "explorer" -> {
            Surface(shape = RoundedCornerShape(14.dp), color = scheme.surface, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Streams", "Subtitles", "Downloads", "API").forEachIndexed { i, t ->
                            GlassBadge(t, if (i == 0) scheme.primary else scheme.onSurfaceVariant)
                        }
                    }
                    Surface(shape = RoundedCornerShape(10.dp), color = scheme.surfaceContainerLow, border = BorderStroke(1.dp, scheme.outline)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlassBadge("HLS", scheme.primary)
                                Text("cdn.video-stream.net", color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                GlassBadge("4Q", scheme.onSurfaceVariant)
                            }
                            Text("https://cdn.video-stream.net/master.m3u8", color = scheme.onSurfaceVariant, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        "network" -> {
            Surface(shape = RoundedCornerShape(14.dp), color = scheme.surface, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassBadge("GET", scheme.primary)
                        GlassBadge("200", scheme.primary)
                        Text("api.example.com/v2/playlist", color = scheme.onSurface, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassBadge("Copy cURL", scheme.primary)
                        GlassBadge("Filter Host", scheme.onSurfaceVariant)
                        GlassBadge("Grouped", scheme.onSurfaceVariant)
                    }
                }
            }
        }

        "lab" -> {
            Surface(shape = RoundedCornerShape(14.dp), color = scheme.surface, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Triple(UhIconId.UH_IC_CAPTURE_REPLAY_24, "Replay", "Test headers"),
                        Triple(UhIconId.UH_IC_CAPTURE_UNPACK_24, "Unpack", "Format JS"),
                        Triple(UhIconId.UH_IC_CAPTURE_PICKER_24, "Picker", "Tap element"),
                    ).forEach { (ic, title, sub) ->
                        Surface(shape = RoundedCornerShape(10.dp), color = scheme.surfaceContainerLow, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.weight(1f)) {
                            Column(modifier = Modifier.padding(9.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(uhIconPainter(ic), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                                Text(title, color = scheme.onSurface, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(sub, color = scheme.onSurfaceVariant, fontSize = 9.sp)
                            }
                        }
                    }
                }
            }
        }

        "shields" -> {
            Surface(shape = RoundedCornerShape(14.dp), color = scheme.surface, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_PRIVACY_24), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                        Text("token=••••••••••  (Masked)", color = scheme.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        GlassBadge("Shield ON", scheme.primary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_ANTITRAP_24), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                        Text("Anti-Trap Shield active · No page freezes", color = scheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
            }
        }

        else -> {
            Surface(shape = RoundedCornerShape(14.dp), color = scheme.surface, border = BorderStroke(1.dp, scheme.outline), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf(
                        "Summary Report (.md)" to "Recommended",
                        "Compact Bundle (.zip)" to "Recommended",
                        "Raw HAR & cURL" to "Advanced",
                    ).forEach { (name, tag) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_EXPORT_24), contentDescription = null, tint = scheme.primary, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(name, color = scheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            GlassBadge(tag, if (tag == "Recommended") scheme.primary else scheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewChecklistRow(done: Boolean, title: String, action: String) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(if (done) scheme.primaryContainer else scheme.surfaceContainerHigh)
                .border(1.dp, if (done) scheme.primary.copy(alpha = 0.5f) else scheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (done) "✓" else "→", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (done) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
        }
        Text(title, color = scheme.onSurface, fontSize = 11.sp, modifier = Modifier.weight(1f))
        GlassBadge(action, if (done) scheme.primary else scheme.onSurfaceVariant)
    }
}
