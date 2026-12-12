package app.harvester.companion.capture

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// --- Section: SubModeSegmentedBar ---

@Composable
internal fun SubModeSegmentedBar(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { onSelect(idx) }
                    .padding(vertical = 7.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// --- Section: CustomReplayEditorSheet ---

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CustomReplayEditorSheet(
    initialRequest: CustomReplayRequest,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var method by remember(initialRequest) { mutableStateOf(initialRequest.method.ifBlank { "GET" }) }
    var url by remember(initialRequest) { mutableStateOf(initialRequest.url) }
    var headersText by remember(initialRequest) { mutableStateOf(initialRequest.headersText) }
    var cookieHeader by remember(initialRequest) { mutableStateOf(initialRequest.cookieHeader) }
    var body by remember(initialRequest) { mutableStateOf(initialRequest.body) }
    var sending by remember { mutableStateOf(false) }
    var response by remember { mutableStateOf<CustomReplayResponse?>(null) }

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
            Text(
                text = "Editable Request Builder",
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD").forEach { m ->
                    FilterChipBox(label = m, selected = method == m, onClick = { method = m })
                }
            }
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Request URL", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = headersText,
                onValueChange = { headersText = it },
                label = { Text("Headers (Name: Value per line)", fontSize = 12.sp) },
                minLines = 3,
                maxLines = 6,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = cookieHeader,
                onValueChange = { cookieHeader = it },
                label = { Text("Cookie Header (optional)", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            if (method !in setOf("GET", "HEAD")) {
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Request Body", fontSize = 12.sp) },
                    minLines = 2,
                    maxLines = 6,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !sending && url.isNotBlank(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        sending = true
                        scope.launch {
                            try {
                                response = CaptureStudioEngine.runCustomReplay(
                                    CustomReplayRequest(method, url, headersText, cookieHeader, body),
                                )
                            } finally {
                                sending = false
                            }
                        }
                    },
                ) { Text(if (sending) "Sending…" else "Send via OkHttp") }
                response?.curlCommand?.takeIf { it.isNotBlank() }?.let { curl ->
                    OutlinedButton(
                        shape = RoundedCornerShape(12.dp),
                        onClick = { copyToClipboard(context, "cURL", curl) },
                    ) { Text("Copy cURL", fontSize = 12.sp) }
                }
            }

            response?.let { res ->
                val accent = if (res.error.isBlank() && res.statusCode in 200..299) Color(0xFF4ADE80) else Color(0xFFF59E0B)
                StudioCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(if (res.statusCode > 0) "HTTP ${res.statusCode}" else "ERR", accent)
                        Text("${res.durationMs}ms · ${formatByteCount(res.bodyBytes)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (res.error.isNotBlank()) {
                        Text(res.error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    if (res.resHeaders.isNotEmpty()) {
                        InfoSectionBox("Response Headers (${res.resHeaders.size})", res.resHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" })
                    }
                    if (res.bodyPreview.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.background)
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            Text(res.bodyPreview.take(12_000), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

internal fun customRequestFromEntry(entry: CapturedNetworkEntry): CustomReplayRequest {
    val cookie = entry.reqHeaders.entries.firstOrNull { it.key.equals("cookie", true) }?.value.orEmpty()
    val otherHeaders = entry.reqHeaders.entries
        .filterNot { it.key.equals("cookie", true) || it.key.equals("host", true) || it.key.equals("content-length", true) }
        .joinToString("\n") { "${it.key}: ${it.value}" }
    return CustomReplayRequest(
        method = entry.method,
        url = entry.url,
        headersText = otherHeaders,
        cookieHeader = cookie,
        body = entry.reqBodyPreview,
    )
}

// --- Section: SessionSaveAndCompareDialogs ---

@Composable
internal fun SessionSaveDialog(
    defaultTitle: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(defaultTitle) }
    var saving by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(20.dp),
        title = { Text("Save Capture Session", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Saves requests, media, subtitles, journey chain, selectors, cookies, and hooks locally (max 20 sessions).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Session Name", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        val saved = try {
                            CaptureStudioEngine.saveCurrentSession(context, title)
                        } finally {
                            saving = false
                        }
                        if (saved) {
                            Toast.makeText(context, "Session saved", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    }
                },
            ) { Text(if (saving) "Saving…" else "Save") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionCompareSheet(
    diff: SessionDiffSummary,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
            Text("Session Diff", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
            Text("${diff.leftTitle}  →  ${diff.rightTitle}", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            if (diff.addedHosts.isNotEmpty()) InfoSectionBox("Added Hosts (${diff.addedHosts.size})", diff.addedHosts.joinToString("\n"), Color(0xFF4ADE80))
            if (diff.removedHosts.isNotEmpty()) InfoSectionBox("Removed Hosts (${diff.removedHosts.size})", diff.removedHosts.joinToString("\n"), Color(0xFFEF4444))
            if (diff.addedEndpoints.isNotEmpty()) InfoSectionBox("Added Endpoints (${diff.addedEndpoints.size})", diff.addedEndpoints.joinToString("\n"), Color(0xFF4ADE80))
            if (diff.removedEndpoints.isNotEmpty()) InfoSectionBox("Removed Endpoints (${diff.removedEndpoints.size})", diff.removedEndpoints.joinToString("\n"), Color(0xFFEF4444))
            if (diff.addedMediaUrls.isNotEmpty()) InfoSectionBox("Added Media (${diff.addedMediaUrls.size})", diff.addedMediaUrls.joinToString("\n"), Color(0xFF38BDF8))
            if (diff.removedMediaUrls.isNotEmpty()) InfoSectionBox("Removed Media (${diff.removedMediaUrls.size})", diff.removedMediaUrls.joinToString("\n"), Color(0xFFEF4444))
            if (diff.addedCookies.isNotEmpty()) InfoSectionBox("Added Cookies (${diff.addedCookies.size})", diff.addedCookies.joinToString("\n"), Color(0xFFF59E0B))
            if (diff.removedCookies.isNotEmpty()) InfoSectionBox("Removed Cookies (${diff.removedCookies.size})", diff.removedCookies.joinToString("\n"), Color(0xFFEF4444))
            if (diff.addedHosts.isEmpty() && diff.removedHosts.isEmpty() && diff.addedEndpoints.isEmpty() &&
                diff.removedEndpoints.isEmpty() && diff.addedMediaUrls.isEmpty() && diff.removedMediaUrls.isEmpty() &&
                diff.addedCookies.isEmpty() && diff.removedCookies.isEmpty()
            ) {
                Text("No structural differences detected between these two sessions.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

// --- Section: SourceMapViewerSheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceMapViewerSheet(
    sourceMap: CapturedSourceMap,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var content by remember(sourceMap.blobId) { mutableStateOf("") }
    var loading by remember(sourceMap.blobId) { mutableStateOf(true) }

    LaunchedEffect(sourceMap.blobId) {
        loading = true
        content = CaptureStudioEngine.readBlobUtf8Async(sourceMap.blobId, 60_000)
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Source Map (.js.map)", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                if (!loading && content.isNotBlank()) {
                    OutlinedButton(shape = RoundedCornerShape(10.dp), onClick = { copyToClipboard(context, "Source Map", content) }) {
                        Text("Copy Map", fontSize = 12.sp)
                    }
                }
            }
            Text(sourceMap.mapUrl, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                InfoSectionBox("Source Map Preview (${sourceMap.sizeBytes / 1024} KB)", content.take(24_000))
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}
