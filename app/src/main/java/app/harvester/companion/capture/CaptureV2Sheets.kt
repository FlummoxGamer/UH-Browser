package app.harvester.companion.capture

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import kotlinx.coroutines.launch

// --- Section: ScriptDeobfuscateSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptDeobfuscateSheet(
    blobId: String,
    title: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    var result by remember(blobId) { mutableStateOf<DeobfuscateResult?>(null) }
    var unpackedCode by remember(blobId) { mutableStateOf("") }

    LaunchedEffect(blobId) {
        val res = CaptureStudioEngine.deobfuscateBlob(blobId)
        result = res
        if (!res.unpackedBlobId.isNullOrBlank()) {
            unpackedCode = CaptureStudioEngine.readBlobUtf8Async(res.unpackedBlobId, 160_000)
        }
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.cyan.copy(alpha = 0.18f))
                        .border(1.dp, palette.cyan.copy(alpha = 0.48f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_UNPACK_24), contentDescription = null, tint = palette.cyan, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Script Unpacker & Formatter", color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                GlassMicroChip(
                    label = "Copy",
                    iconId = UhIconId.UH_IC_COPY_24,
                    tint = palette.cyan,
                    onClick = { if (unpackedCode.isNotBlank()) copyCaptureText(context, title, unpackedCode) },
                )
            }

            val res = result
            if (res == null) {
                GlassCard(accentColor = palette.cyan) {
                    Text("Unpacking string arrays, base64 calls & formatting…", color = palette.cyan, fontSize = 13.sp)
                }
            } else if (res.error.isNotBlank()) {
                GlassCard(accentColor = palette.error, highlighted = true) {
                    Text(res.error, color = palette.error, fontSize = 13.sp)
                }
            } else {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (res.stages.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            res.stages.take(5).forEach { stage -> GlassBadge(stage, palette.cyan) }
                        }
                    }
                    if (res.apiPaths.isNotEmpty()) {
                        GlassCard(accentColor = palette.live) {
                            Text("Extracted API Paths (${res.apiPaths.size})", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            res.apiPaths.take(16).forEach { p ->
                                Text(p, color = palette.live, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                    if (res.urls.isNotEmpty()) {
                        GlassCard(accentColor = palette.primary) {
                            Text("Extracted URLs (${res.urls.size})", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            res.urls.take(12).forEach { u ->
                                Text(u, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    SyntaxCodeBlock(
                        code = unpackedCode.take(36_000).ifBlank { "No formatted output" },
                        palette = palette,
                        showLineNumbers = true,
                    )
                }
            }
        }
    }
}

// --- Section: CustomReplayEditorSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomReplayEditorSheet(
    initialRequest: CustomReplayRequest,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val scope = rememberCoroutineScope()
    var method by remember { mutableStateOf(initialRequest.method.ifBlank { "GET" }) }
    var url by remember { mutableStateOf(initialRequest.url) }
    var headers by remember { mutableStateOf(initialRequest.headersText) }
    var body by remember { mutableStateOf(initialRequest.body) }
    var response by remember { mutableStateOf<CustomReplayResponse?>(null) }
    var running by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.sheetSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.primary.copy(alpha = 0.18f))
                        .border(1.dp, palette.primary.copy(alpha = 0.48f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(uhIconPainter(UhIconId.UH_IC_CAPTURE_REPLAY_24), contentDescription = null, tint = palette.primary, modifier = Modifier.size(18.dp))
                }
                Text("Custom Replay Lab", color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("GET", "POST", "PUT", "DELETE", "HEAD").forEach { m ->
                    GlassFilterChip(label = m, selected = method == m, onClick = { method = m })
                }
            }
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Request URL") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = headers,
                onValueChange = { headers = it },
                label = { Text("Headers (Key: Value per line)") },
                minLines = 3,
                maxLines = 6,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            if (method != "GET" && method != "HEAD") {
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Request Body") },
                    minLines = 2,
                    maxLines = 5,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            GlassActionButton(
                label = if (running) "Sending…" else "Send Request",
                iconId = UhIconId.UH_IC_CAPTURE_REPLAY_24,
                tint = palette.primary,
                filled = true,
                enabled = !running && url.startsWith("http"),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    running = true
                    scope.launch {
                        response = CaptureStudioEngine.runCustomReplay(
                            CustomReplayRequest(method = method, url = url.trim(), headersText = headers, body = body),
                        )
                        running = false
                    }
                },
            )
            response?.let { res ->
                GlassCard(highlighted = true, accentColor = if (res.statusCode in 200..299) palette.live else palette.amber) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (res.error.isNotBlank()) "Error: ${res.error}" else "HTTP ${res.statusCode} · ${res.durationMs}ms · ${res.bodyBytes}B",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (res.curlCommand.isNotBlank()) {
                            GlassMicroChip(
                                label = "Copy cURL",
                                iconId = UhIconId.UH_IC_COPY_24,
                                tint = palette.cyan,
                                onClick = { copyCaptureText(context, "cURL", res.curlCommand) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SyntaxCodeBlock(
                        code = prettyFormatIfJson(res.bodyPreview).take(12_000),
                        palette = palette,
                        showLineNumbers = false,
                    )
                }
            }
        }
    }
}

// --- Section: SessionSaveCompareAndSourceMapSheets ---

@Composable
fun SessionSaveDialog(
    defaultTitle: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = rememberCapturePalette()
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(defaultTitle) }

    SciFiGlassDialog(
        title = "Save Capture Session",
        subtitle = "Archive snapshot to local vault for reload or diff",
        iconId = UhIconId.UH_IC_CAPTURE_SAVE_24,
        accent = palette.violet,
        onDismiss = onDismiss,
        body = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Session Name") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassActionButton(
                    label = "Cancel",
                    tint = palette.primary,
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                GlassActionButton(
                    label = "Save",
                    iconId = UhIconId.UH_IC_CAPTURE_SAVE_24,
                    tint = palette.violet,
                    filled = true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        scope.launch {
                            val ok = CaptureStudioEngine.saveCurrentSession(context, title)
                            Toast.makeText(context, if (ok) "Session saved" else "Save failed", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    },
                )
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionCompareSheet(
    diff: SessionDiffSummary,
    onDismiss: () -> Unit,
) {
    val palette = rememberCapturePalette()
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
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Session Comparison", color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text("${diff.leftTitle} -> ${diff.rightTitle}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            DiffGroupCard("Added Endpoints (+${diff.addedEndpoints.size})", diff.addedEndpoints, palette.live)
            DiffGroupCard("Removed Endpoints (-${diff.removedEndpoints.size})", diff.removedEndpoints, palette.error)
            DiffGroupCard("Added Streams (+${diff.addedMediaUrls.size})", diff.addedMediaUrls, palette.cyan)
            DiffGroupCard("Added Hosts (+${diff.addedHosts.size})", diff.addedHosts, palette.primary)
        }
    }
}

@Composable
private fun DiffGroupCard(title: String, items: List<String>, tint: Color) {
    GlassCard(accentColor = tint) {
        Text(title, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        if (items.isEmpty()) {
            Text("No changes", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        } else {
            items.take(20).forEach { item ->
                Text(item, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun SourceMapViewerSheet(
    sourceMap: CapturedSourceMap,
    onDismiss: () -> Unit,
) {
    var text by remember(sourceMap.blobId) { mutableStateOf("") }
    LaunchedEffect(sourceMap.blobId) {
        text = CaptureStudioEngine.readBlobUtf8Async(sourceMap.blobId, 120_000)
    }
    CaptureCodeViewerSheet(
        title = "Source Map",
        subtitle = sourceMap.scriptUrl,
        content = text.ifBlank { "Source map (${sourceMap.sizeBytes}B) not available in temporary spool." },
        onDismiss = onDismiss,
    )
}
