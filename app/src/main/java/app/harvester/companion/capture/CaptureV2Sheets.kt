package app.harvester.companion.capture

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UhIconId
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Script Unpacker & Formatter", color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                GlassActionButton(
                    label = "Copy",
                    iconId = UhIconId.UH_IC_COPY_24,
                    enabled = unpackedCode.isNotBlank(),
                    onClick = { copyCaptureText(context, title, unpackedCode) },
                )
            }

            val res = result
            if (res == null) {
                GlassCard {
                    Text("Unpacking string arrays, base64 calls & formatting…", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                }
            } else if (res.error.isNotBlank()) {
                GlassCard(accentColor = MaterialTheme.colorScheme.error, highlighted = true) {
                    Text(res.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
            } else {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (res.stages.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            res.stages.take(5).forEach { stage -> GlassBadge(stage, Color(0xFF38BDF8)) }
                        }
                    }
                    if (res.apiPaths.isNotEmpty()) {
                        GlassCard(accentColor = Color(0xFF34D399)) {
                            Text("Extracted API Paths (${res.apiPaths.size})", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            res.apiPaths.take(16).forEach { p ->
                                Text(p, color = Color(0xFF34D399), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                    if (res.urls.isNotEmpty()) {
                        GlassCard {
                            Text("Extracted URLs (${res.urls.size})", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            res.urls.take(12).forEach { u ->
                                Text(u, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    GlassCard {
                        SelectionContainer {
                            Text(
                                text = unpackedCode.take(40_000).ifBlank { "No formatted output" },
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
            Text("Custom Replay Lab", color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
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
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = headers,
                onValueChange = { headers = it },
                label = { Text("Headers (Key: Value per line)") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            if (method != "GET" && method != "HEAD") {
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Request Body") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            GlassActionButton(
                label = if (running) "Sending…" else "Send Request",
                iconId = UhIconId.UH_IC_RETRY_24,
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
                GlassCard(highlighted = true, accentColor = if (res.statusCode in 200..299) Color(0xFF34D399) else Color(0xFFF59E0B)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (res.error.isNotBlank()) "Error: ${res.error}" else "HTTP ${res.statusCode} · ${res.durationMs}ms · ${res.bodyBytes}B",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (res.curlCommand.isNotBlank()) {
                            TextButton(onClick = { copyCaptureText(context, "cURL", res.curlCommand) }) {
                                Text("Copy cURL")
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(
                            text = prettyFormatIfJson(res.bodyPreview).take(12_000),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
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
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(defaultTitle) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(22.dp),
        title = { Text("Save Capture Session", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Session Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        val ok = CaptureStudioEngine.saveCurrentSession(context, title)
                        Toast.makeText(context, if (ok) "Session saved" else "Save failed", Toast.LENGTH_SHORT).show()
                        onDismiss()
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionCompareSheet(
    diff: SessionDiffSummary,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
            DiffGroupCard("Added Endpoints (+${diff.addedEndpoints.size})", diff.addedEndpoints, Color(0xFF34D399))
            DiffGroupCard("Removed Endpoints (-${diff.removedEndpoints.size})", diff.removedEndpoints, MaterialTheme.colorScheme.error)
            DiffGroupCard("Added Streams (+${diff.addedMediaUrls.size})", diff.addedMediaUrls, Color(0xFF38BDF8))
            DiffGroupCard("Added Hosts (+${diff.addedHosts.size})", diff.addedHosts, MaterialTheme.colorScheme.primary)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceMapViewerSheet(
    sourceMap: CapturedSourceMap,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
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
