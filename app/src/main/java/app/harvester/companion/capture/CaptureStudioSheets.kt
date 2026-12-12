package app.harvester.companion.capture

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// --- Section: ClipboardHelper ---

internal fun copyToClipboard(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, "$label copied", Toast.LENGTH_SHORT).show()
}

// --- Section: CaptureExportDialog ---

@Composable
fun CaptureExportDialog(
    onDismiss: () -> Unit,
    onExported: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedFormat by remember { mutableStateOf(CaptureExportFormat.SMART_ZIP) }
    var redactSecrets by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!exporting) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(22.dp),
        title = {
            Text(
                text = "Export Capture Bundle",
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CaptureExportFormat.entries.forEach { fmt ->
                    val selected = fmt == selectedFormat
                    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    val bgColor = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(bgColor)
                            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                            .clickable(enabled = !exporting) { selectedFormat = fmt }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = fmt.label,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = fmt.subtitle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Redact secrets & cookies",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Off keeps raw cookies, auth tokens, and JWTs",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = redactSecrets,
                        enabled = !exporting,
                        onCheckedChange = { redactSecrets = it },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !exporting,
                shape = RoundedCornerShape(12.dp),
                onClick = {
                    exporting = true
                    scope.launch {
                        val saved = CaptureStudioEngine.exportSession(context, selectedFormat, redactSecrets)
                        exporting = false
                        if (saved != null) {
                            Toast.makeText(context, "Saved to Downloads/$saved", Toast.LENGTH_LONG).show()
                            onExported(saved)
                            onDismiss()
                        } else {
                            Toast.makeText(context, "Export failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            ) {
                Text(if (exporting) "Exporting…" else "Save File")
            }
        },
        dismissButton = {
            TextButton(enabled = !exporting, onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

// --- Section: NetworkEntryDetailSheet ---

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NetworkEntryDetailSheet(
    entry: CapturedNetworkEntry,
    replayResult: ReplayDiagnosticResult?,
    onOpenUnpacker: (String, String) -> Unit,
    onEditReplay: (CustomReplayRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var bodyPreview by remember(entry.bodyBlobId) { mutableStateOf("") }
    LaunchedEffect(entry.bodyBlobId, entry.bodyEncoding) {
        bodyPreview = if (entry.bodyBlobId != null && entry.bodyEncoding == "utf8") {
            CaptureStudioEngine.readBlobUtf8Async(entry.bodyBlobId, 40_000)
        } else ""
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(entry.method, MaterialTheme.colorScheme.primary)
                StatusPill(
                    text = if (entry.statusCode > 0) entry.statusCode.toString() else "ERR",
                    color = statusColorFor(entry.statusCode),
                )
                Text(
                    text = "${entry.durationMs}ms · ${formatByteCount(entry.bodySizeBytes)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }

            Text(
                text = entry.url,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = { copyToClipboard(context, "URL", entry.url) },
                ) { Text("Copy URL", fontSize = 12.sp) }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = { copyToClipboard(context, "cURL", CaptureReplayEngine.buildCurlCommand(entry)) },
                ) { Text("Copy cURL", fontSize = 12.sp) }
                Button(
                    shape = RoundedCornerShape(10.dp),
                    onClick = { CaptureStudioEngine.runReplayComparison(entry.id, detectMinimalHeaders = false) },
                ) { Text("OkHttp Replay", fontSize = 12.sp) }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = { CaptureStudioEngine.runReplayComparison(entry.id, detectMinimalHeaders = true) },
                ) { Text("Minimal Headers", fontSize = 12.sp) }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        onDismiss()
                        onEditReplay(customRequestFromEntry(entry))
                    },
                ) { Text("Edit & Replay", fontSize = 12.sp) }
                if ("Script" in entry.tags && entry.bodyBlobId != null) {
                    Button(
                        shape = RoundedCornerShape(10.dp),
                        onClick = {
                            onDismiss()
                            onOpenUnpacker(entry.bodyBlobId, entry.url.substringAfterLast('/').substringBefore('?'))
                        },
                    ) { Text("Beautify & Unpack", fontSize = 12.sp) }
                }
            }

            if (replayResult != null) {
                ReplayDiagnosticCard(replayResult, context)
            }

            if (entry.antiBotSignals.isNotEmpty()) {
                InfoSectionBox("Anti-Bot Signals", entry.antiBotSignals.joinToString("\n"), Color(0xFFF59E0B))
            }

            if (entry.reqHeaders.isNotEmpty()) {
                val hdrText = entry.reqHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                InfoSectionBox("Request Headers (${entry.reqHeaders.size})", hdrText)
            }

            if (entry.reqBodyPreview.isNotBlank()) {
                InfoSectionBox("Request Body", entry.reqBodyPreview)
            }

            if (entry.resHeaders.isNotEmpty()) {
                val resText = entry.resHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                InfoSectionBox("Response Headers (${entry.resHeaders.size})", resText)
            }

            if (bodyPreview.isNotBlank()) {
                InfoSectionBox(
                    title = "Response Body${if (entry.bodyTruncated) " (truncated)" else ""}",
                    content = bodyPreview.take(12_000),
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

// --- Section: ScriptDeobfuscateSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScriptDeobfuscateSheet(
    blobId: String,
    title: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var loading by remember(blobId) { mutableStateOf(true) }
    var result by remember(blobId) { mutableStateOf<DeobfuscateResult?>(null) }
    var codeText by remember(blobId) { mutableStateOf("") }

    LaunchedEffect(blobId) {
        loading = true
        val res = CaptureStudioEngine.deobfuscateBlob(blobId)
        result = res
        codeText = if (res.unpackedBlobId != null) {
            CaptureStudioEngine.readBlobUtf8Async(res.unpackedBlobId, 80_000)
        } else {
            CaptureStudioEngine.readBlobUtf8Async(blobId, 80_000)
        }
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title.ifBlank { "Script Inspector" },
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                if (!loading && codeText.isNotBlank()) {
                    OutlinedButton(
                        shape = RoundedCornerShape(10.dp),
                        onClick = { copyToClipboard(context, "Unpacked JS", codeText) },
                    ) { Text("Copy JS", fontSize = 12.sp) }
                }
            }

            if (loading) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp))
                    Text("Beautifying & unpacking offline…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                val res = result
                if (res != null && res.error.isNotBlank()) {
                    Text(res.error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
                if (res != null && res.stages.isNotEmpty()) {
                    Text(
                        text = "Stages: ${res.stages.joinToString(" → ")}",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (res != null && (res.urls.isNotEmpty() || res.apiPaths.isNotEmpty())) {
                    val found = (res.urls.take(15) + res.apiPaths.take(15)).joinToString("\n")
                    InfoSectionBox("Extracted URLs & API Paths", found)
                }
                if (res != null && res.tokens.isNotEmpty()) {
                    InfoSectionBox("Extracted Keys & Tokens", res.tokens.take(15).joinToString("\n"))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                        .horizontalScroll(rememberScrollState())
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    Text(
                        text = codeText.take(30_000).ifBlank { "(empty)" },
                        color = MaterialTheme.colorScheme.onSurface,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

// --- Section: SharedSheetComponents ---

@Composable
internal fun ReplayDiagnosticCard(result: ReplayDiagnosticResult, context: Context) {
    val ok = result.okHttpStatus in 200..299 && result.okHttpChallengeSignals.isEmpty()
    val accent = if (ok) Color(0xFF4ADE80) else Color(0xFFF59E0B)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = result.verdict,
            color = accent,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
        )
        Text(
            text = "Browser HTTP ${result.browserStatus} vs OkHttp HTTP ${result.okHttpStatus} · ${result.okHttpDurationMs}ms · ${formatByteCount(result.okHttpBodyBytes)}",
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 11.sp,
        )
        if (result.requiredHeaders.isNotEmpty()) {
            Text(
                text = "Minimal Required Headers: ${result.requiredHeaders.joinToString(", ")}",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        } else if (result.optionalHeadersDropped.isNotEmpty()) {
            Text(
                text = "Zero headers required! (${result.optionalHeadersDropped.size} dropped safely)",
                color = Color(0xFF4ADE80),
                fontSize = 11.sp,
            )
        }
        if (result.minimalCurl.isNotBlank()) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = accent.copy(alpha = 0.2f))
            TextButton(onClick = { copyToClipboard(context, "Minimal cURL", result.minimalCurl) }) {
                Text("Copy Minimal cURL", fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun InfoSectionBox(title: String, content: String, accent: Color? = null) {
    val border = (accent ?: MaterialTheme.colorScheme.outline).copy(alpha = 0.3f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, border, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            color = accent ?: MaterialTheme.colorScheme.primary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = content,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
internal fun StatusPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(text = text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

internal fun statusColorFor(code: Int): Color = when {
    code in 200..299 -> Color(0xFF4ADE80)
    code in 300..399 -> Color(0xFF38BDF8)
    code in 400..499 -> Color(0xFFF59E0B)
    code >= 500 || code <= 0 -> Color(0xFFEF4444)
    else -> Color(0xFF94A3B8)
}

internal fun formatByteCount(bytes: Long): String = when {
    bytes >= 1_048_576L -> "%.1f MB".format(bytes / 1_048_576.0)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
