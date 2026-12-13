package app.harvester.companion.capture

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.media.UhVideoPlayerActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// --- Section: ExportSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureExportDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val state by CaptureStudioEngine.state.collectAsState()
    val scope = rememberCoroutineScope()
    var redactSecrets by remember(state.privacyShieldEnabled) { mutableStateOf(state.privacyShieldEnabled) }
    var showAdvanced by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    val primaryFormats = remember { CaptureExportFormat.entries.filterNot { it.isAdvanced } }
    val advancedFormats = remember { CaptureExportFormat.entries.filter { it.isAdvanced } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.sheetSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_EXPORT_24),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Export Capture",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Downloads/UH/CaptureStudio/",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
                GlassBadge(
                    text = if (redactSecrets) "Shield ON" else "Raw Mode",
                    tint = if (redactSecrets) palette.live else palette.amber,
                )
            }

            // Privacy Shield Toggle Card
            GlassCard(
                accentColor = if (redactSecrets) palette.live else palette.amber,
                highlighted = redactSecrets,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_PRIVACY_24),
                        contentDescription = null,
                        tint = if (redactSecrets) palette.live else palette.amber,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Mask Personal Credentials & PII",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Masks passwords, emails, login tokens & personal cookies while preserving site challenge headers",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = redactSecrets,
                        onCheckedChange = { redactSecrets = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }

            GlassSectionLabel("Clean Formats", "User & AI Friendly")
            primaryFormats.forEach { fmt ->
                ExportOptionCard(
                    format = fmt,
                    recommended = fmt == CaptureExportFormat.SUMMARY_MD || fmt == CaptureExportFormat.COMPACT_ZIP,
                    enabled = !exporting,
                    onClick = {
                        exporting = true
                        scope.launch {
                            val savedPath = CaptureStudioEngine.exportSession(context, fmt, redactSecrets)
                            exporting = false
                            val msg = if (savedPath != null) "Saved $savedPath" else "Export failed"
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (savedPath != null) onDismiss()
                        }
                    },
                )
            }

            // Collapsible Advanced Raw Drawer
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.cardFill,
                border = BorderStroke(1.dp, palette.borderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showAdvanced = !showAdvanced },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Advanced Raw Formats (HAR & cURL)",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (showAdvanced) "Hide" else "Show",
                        color = palette.cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    advancedFormats.forEach { fmt ->
                        ExportOptionCard(
                            format = fmt,
                            recommended = false,
                            enabled = !exporting,
                            onClick = {
                                exporting = true
                                scope.launch {
                                    val savedPath = CaptureStudioEngine.exportSession(context, fmt, redactSecrets)
                                    exporting = false
                                    val msg = if (savedPath != null) "Saved $savedPath" else "Export failed"
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    if (savedPath != null) onDismiss()
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportOptionCard(
    format: CaptureExportFormat,
    recommended: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = rememberCapturePalette()
    GlassCard(
        accentColor = if (recommended) palette.cyan else palette.primary,
        highlighted = recommended,
        onClick = if (enabled) onClick else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = format.label,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (recommended) {
                        GlassBadge("Recommended", palette.cyan)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = format.subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painter = uhIconPainter(UhIconId.UH_IC_CAPTURE_EXPORT_24),
                contentDescription = "Export",
                tint = if (recommended) palette.cyan else palette.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// --- Section: NetworkEntryDetailSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkEntryDetailSheet(
    entry: CapturedNetworkEntry,
    replayResult: ReplayDiagnosticResult?,
    onOpenUnpacker: (blobId: String, title: String) -> Unit,
    onEditReplay: (CustomReplayRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val state by CaptureStudioEngine.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var bodyPreview by remember(entry.id) { mutableStateOf("") }
    var bodyLoaded by remember(entry.id) { mutableStateOf(false) }

    val redact = state.privacyShieldEnabled
    val strict = state.strictPrivacyMode

    LaunchedEffect(entry.id, tab) {
        if (tab == 2 && !bodyLoaded) {
            val raw = CaptureStudioEngine.readBlobUtf8Async(entry.bodyBlobId, 120_000)
            bodyPreview = prettyFormatIfJson(CapturePrivacyShield.sanitizeText(raw, redact, strict))
            bodyLoaded = true
        }
    }

    val isPlayableMedia = "HLS" in entry.tags || "DASH" in entry.tags || "Media" in entry.tags
    val safeReqHeaders = remember(entry.id, redact, strict) {
        CapturePrivacyShield.sanitizeHeaders(entry.reqHeaders, redact, strict)
    }
    val safeResHeaders = remember(entry.id, redact, strict) {
        CapturePrivacyShield.sanitizeHeaders(entry.resHeaders, redact, strict)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.sheetSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassBadge(entry.method, palette.primary)
                GlassBadge(
                    text = if (entry.statusCode > 0) "HTTP ${entry.statusCode}" else "Pending",
                    tint = if (entry.statusCode in 200..299) palette.live else palette.amber,
                )
                Text(
                    text = entry.host,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                Text(
                    text = CapturePrivacyShield.sanitizeUrl(entry.url, redact, strict),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassActionButton(
                    label = "Copy URL",
                    iconId = UhIconId.UH_IC_COPY_24,
                    tint = palette.primary,
                    onClick = { copyCaptureText(context, "URL", entry.url) },
                )
                GlassActionButton(
                    label = "Copy cURL",
                    iconId = UhIconId.UH_IC_CAPTURE_NETWORK_24,
                    tint = palette.cyan,
                    onClick = { copyCaptureText(context, "cURL", buildCurlCommand(entry, redact, strict)) },
                )
                if (isPlayableMedia) {
                    GlassActionButton(
                        label = "Play in UH Player",
                        iconId = UhIconId.UH_IC_PLAY_24,
                        tint = palette.live,
                        filled = true,
                        onClick = {
                            UhVideoPlayerActivity.launch(
                                context = context,
                                streamUrl = entry.url,
                                title = entry.host,
                                headers = entry.reqHeaders.filterKeys {
                                    it.equals("Referer", true) || it.equals("Origin", true) ||
                                        it.equals("User-Agent", true) || it.equals("Cookie", true)
                                },
                            )
                        },
                    )
                }
                if ("Script" in entry.tags && !entry.bodyBlobId.isNullOrBlank()) {
                    GlassActionButton(
                        label = "Unpack JS",
                        iconId = UhIconId.UH_IC_CAPTURE_UNPACK_24,
                        tint = palette.cyan,
                        onClick = { onOpenUnpacker(entry.bodyBlobId, entry.url.substringAfterLast('/').ifBlank { entry.host }) },
                    )
                }
                GlassActionButton(
                    label = "Edit & Replay",
                    iconId = UhIconId.UH_IC_CAPTURE_REPLAY_24,
                    tint = palette.violet,
                    onClick = {
                        onEditReplay(
                            CustomReplayRequest(
                                method = entry.method,
                                url = entry.url,
                                headersText = entry.reqHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" },
                                body = entry.reqBodyPreview,
                            ),
                        )
                    },
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Summary", "Headers", "Body", "Replay").forEachIndexed { idx, label ->
                    GlassFilterChip(label = label, selected = tab == idx, onClick = { tab = idx })
                }
            }
            Spacer(Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (tab) {
                    0 -> {
                        GlassCard(accentColor = palette.primary) {
                            Text("Content-Type: ${entry.contentType.ifBlank { "unknown" }}", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                            Text("Duration: ${entry.durationMs}ms · Size: ${entry.bodySizeBytes}B · Hits: ${entry.hitCount}x", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            if (entry.tags.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    entry.tags.take(6).forEach { t -> GlassBadge(t, palette.primary) }
                                }
                            }
                            if (entry.antiBotSignals.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text("Protection Signals: ${entry.antiBotSignals.joinToString(", ")}", color = palette.amber, fontSize = 12.sp)
                            }
                            if (entry.redirects.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text("Redirect Chain:", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                entry.redirects.forEach { hop ->
                                    Text("${hop.statusCode} -> ${hop.to}", color = palette.cyan, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                    1 -> {
                        GlassSectionLabel("Request Headers (${safeReqHeaders.size})")
                        GlassCard(accentColor = palette.cyan) {
                            if (safeReqHeaders.isEmpty()) Text("None recorded", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            else SyntaxHeaderList(safeReqHeaders, palette)
                        }
                        GlassSectionLabel("Response Headers (${safeResHeaders.size})")
                        GlassCard(accentColor = palette.primary) {
                            if (safeResHeaders.isEmpty()) Text("None recorded", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            else SyntaxHeaderList(safeResHeaders, palette)
                        }
                    }
                    2 -> {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            GlassMicroChip(
                                label = "Copy Body",
                                iconId = UhIconId.UH_IC_COPY_24,
                                tint = palette.cyan,
                                onClick = { if (bodyPreview.isNotBlank()) copyCaptureText(context, "Body", bodyPreview) },
                            )
                        }
                        SyntaxCodeBlock(
                            code = bodyPreview.ifBlank { "No text response body captured for this entry." },
                            palette = palette,
                            showLineNumbers = false,
                        )
                    }
                    else -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassActionButton(
                                label = "Test OkHttp Replay",
                                iconId = UhIconId.UH_IC_CAPTURE_REPLAY_24,
                                tint = palette.primary,
                                filled = true,
                                modifier = Modifier.weight(1f),
                                onClick = { CaptureStudioEngine.runReplayComparison(entry.id, detectMinimalHeaders = false) },
                            )
                            GlassActionButton(
                                label = "Find Min Headers",
                                tint = palette.cyan,
                                modifier = Modifier.weight(1f),
                                onClick = { CaptureStudioEngine.runReplayComparison(entry.id, detectMinimalHeaders = true) },
                            )
                        }
                        if (replayResult != null) {
                            GlassCard(accentColor = palette.live, highlighted = true) {
                                Text("Verdict: ${replayResult.verdict}", color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text("Browser HTTP ${replayResult.browserStatus} vs OkHttp HTTP ${replayResult.okHttpStatus} (${replayResult.okHttpDurationMs}ms)", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                                if (replayResult.requiredHeaders.isNotEmpty()) {
                                    Text("Required Headers: ${replayResult.requiredHeaders.joinToString(", ")}", color = palette.live, fontSize = 12.sp)
                                }
                                if (replayResult.minimalCurl.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    SelectionContainer {
                                        Text(replayResult.minimalCurl, color = palette.cyan, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyntaxHeaderList(headers: Map<String, String>, palette: CaptureSciFiPalette) {
    val valColor = MaterialTheme.colorScheme.onSurface
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            headers.forEach { (k, v) ->
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = palette.cyan, fontWeight = FontWeight.SemiBold)) { append(k) }
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(": ") }
                        withStyle(SpanStyle(color = valColor)) { append(v) }
                    },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

// --- Section: SyntaxTintedCodeViewerSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureCodeViewerSheet(
    title: String,
    subtitle: String,
    content: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    var wrapLines by remember { mutableStateOf(true) }
    val formatted = remember(content) { prettyFormatIfJson(content) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.sheetSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_UNPACK_24), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotBlank()) {
                        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                GlassMicroChip(
                    label = if (wrapLines) "Wrap" else "Scroll",
                    tint = palette.primary,
                    onClick = { wrapLines = !wrapLines },
                )
                IconButton(onClick = { copyCaptureText(context, title, formatted) }, modifier = Modifier.size(40.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_COPY_24), contentDescription = "Copy", tint = palette.cyan, modifier = Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = palette.borderSubtle)
            Spacer(Modifier.height(10.dp))

            val scrollMod = if (wrapLines) {
                Modifier.verticalScroll(rememberScrollState())
            } else {
                Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.codeSurface)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(16.dp))
                    .then(scrollMod)
                    .padding(12.dp),
            ) {
                val baseColor = MaterialTheme.colorScheme.onSurface
                val highlighted = remember(formatted, palette.isDark, baseColor) {
                    highlightCaptureCode(formatted.take(36_000).ifBlank { "Empty content" }, palette, baseColor, addLineNumbers = true)
                }
                SelectionContainer {
                    Text(
                        text = highlighted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SyntaxCodeBlock(
    code: String,
    palette: CaptureSciFiPalette,
    showLineNumbers: Boolean = true,
) {
    val baseColor = MaterialTheme.colorScheme.onSurface
    val highlighted = remember(code, palette.isDark, baseColor, showLineNumbers) {
        highlightCaptureCode(code.take(32_000), palette, baseColor, addLineNumbers = showLineNumbers)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.codeSurface)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        SelectionContainer {
            Text(
                text = highlighted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

private val CODE_TOKEN_REGEX = Regex(
    """("(?:\\.|[^"\\])*"\s*:)|("(?:\\.|[^"\\])*")|('(?:\\.|[^'\\])*')|(//[^\n]*)|(#EXT[A-Z0-9_-]*)|\b(const|let|var|function|return|async|await|if|else|for|while|class|import|export|from|new|try|catch|true|false|null|undefined)\b|\b(\d+(?:\.\d+)?)\b""",
)

internal fun highlightCaptureCode(
    source: String,
    palette: CaptureSciFiPalette,
    baseColor: Color,
    addLineNumbers: Boolean = false,
): AnnotatedString {
    val keyColor = palette.primary
    val strColor = baseColor.copy(alpha = 0.88f)
    val numColor = palette.primary.copy(alpha = 0.82f)
    val kwColor = palette.violet
    val commentColor = baseColor.copy(alpha = 0.45f)
    val lineNumColor = baseColor.copy(alpha = 0.34f)

    val lines = source.split('\n')
    val maxLines = 420
    val shown = if (lines.size > maxLines) lines.take(maxLines) else lines
    val padWidth = shown.size.toString().length

    return buildAnnotatedString {
        shown.forEachIndexed { idx, line ->
            if (addLineNumbers) {
                withStyle(SpanStyle(color = lineNumColor)) {
                    append("${(idx + 1).toString().padStart(padWidth)} │ ")
                }
            }
            var cursor = 0
            for (m in CODE_TOKEN_REGEX.findAll(line)) {
                if (m.range.first > cursor) {
                    withStyle(SpanStyle(color = baseColor)) {
                        append(line.substring(cursor, m.range.first))
                    }
                }
                val tokenColor = when {
                    m.groups[1] != null -> keyColor
                    m.groups[2] != null || m.groups[3] != null -> strColor
                    m.groups[4] != null -> commentColor
                    m.groups[5] != null -> palette.primary
                    m.groups[6] != null -> kwColor
                    m.groups[7] != null -> numColor
                    else -> baseColor
                }
                val weight = if (m.groups[1] != null || m.groups[5] != null || m.groups[6] != null) FontWeight.SemiBold else FontWeight.Normal
                withStyle(SpanStyle(color = tokenColor, fontWeight = weight)) {
                    append(m.value)
                }
                cursor = m.range.last + 1
            }
            if (cursor < line.length) {
                withStyle(SpanStyle(color = baseColor)) {
                    append(line.substring(cursor))
                }
            }
            if (idx < shown.lastIndex) append('\n')
        }
        if (lines.size > maxLines) {
            withStyle(SpanStyle(color = commentColor)) {
                append("\n… (${lines.size - maxLines} more lines — tap Copy for full output)")
            }
        }
    }
}

internal fun copyCaptureText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
}

internal fun prettyFormatIfJson(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return raw
    return when {
        trimmed.startsWith("{") && trimmed.endsWith("}") ->
            runCatching { JSONObject(trimmed).toString(2) }.getOrDefault(raw)
        trimmed.startsWith("[") && trimmed.endsWith("]") ->
            runCatching { JSONArray(trimmed).toString(2) }.getOrDefault(raw)
        else -> raw
    }
}
